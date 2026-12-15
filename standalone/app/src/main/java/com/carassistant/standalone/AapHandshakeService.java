package com.carassistant.standalone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.IBinder;

import aap_protobuf.service.control.message.AudioFocusNotificationOuterClass.AudioFocusNotification;
import aap_protobuf.service.control.message.ByeByeReasonOuterClass.ByeByeReason;
import aap_protobuf.service.control.message.NavFocusNotificationOuterClass.NavFocusNotification;
import aap_protobuf.service.control.message.ServiceDiscoveryResponseOuterClass.ServiceDiscoveryResponse;
import aap_protobuf.service.ServiceOuterClass.Service;
import net.prototux.aare.aap.AapLog;
import net.prototux.aare.aap.AapSession;
import net.prototux.aare.aap.PhoneDescription;
import net.prototux.aare.aap.PhoneIdentity;
import net.prototux.aare.aap.PinRefusal;
import net.prototux.aare.aap.ServiceChannel;
import net.prototux.aare.aap.SessionOptions;
import com.carassistant.standalone.usb.AareUsbAccessoryTransport;
import kotlin.jvm.functions.Function0;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class AapHandshakeService extends Service {
    private static final String CHANNEL = "carassistant_aap";
    private static final int NOTIFICATION_ID = 2301;
    private static final String ACTION_START = "com.carassistant.standalone.action.AAP_START";
    private static final String ACTION_STOP = "com.carassistant.standalone.action.AAP_STOP";
    private static final String PREFS = "aap_probe";
    private static final String KEY_STATUS = "status";
    private static final String KEY_LOG = "log";
    private static final String KEY_PENDING_PEER = "pending_peer";
    private static final String KEY_PENDING_FINGERPRINT = "pending_fingerprint";
    private static final int MAX_LOG_CHARS = 12000;
    private AapSession session;

    @Override public void onCreate() { super.onCreate(); createNotificationChannel(); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            if (session != null && !session.isClosed()) session.stop(ByeByeReason.USER_SELECTION);
            setStatus("AAP probe stopped by user.");
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        } else startProbe();
        return START_NOT_STICKY;
    }

    private void startProbe() {
        if (session != null && !session.isClosed()) { setStatus("AAP handshake probe is already running."); return; }
        UsbManager usb = (UsbManager) getSystemService(USB_SERVICE);
        UsbAccessory accessory = null;
        UsbAccessory[] accessories = usb == null ? null : usb.getAccessoryList();
        if (accessories != null) for (UsbAccessory candidate : accessories) {
            if (AareUsbAccessoryTransport.isSupportedAccessory(candidate)) { accessory = candidate; break; }
        }
        if (accessory == null) {
            setStatus("No supported Android Auto AOA accessory is currently exposed.");
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return;
        }
        if (!usb.hasPermission(accessory)) {
            setStatus("USB accessory permission is not granted. Grant USB access, then start the probe again.");
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return;
        }
        final AareUsbAccessoryTransport transport;
        try { transport = new AareUsbAccessoryTransport(usb, accessory); }
        catch (Exception e) {
            setStatus("USB transport open failed: " + message(e));
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return;
        }
        final String peerKey = "usb:" + safe(accessory.getManufacturer()) + "|" + safe(accessory.getModel());
        final PhoneIdentity identity;
        try { identity = new AapIdentityStore(this).loadOrCreate(); }
        catch (Exception e) {
            transport.close(); setStatus("Local AAP identity could not be created: " + message(e));
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return;
        }
        final AapHeadUnitPinStore pins = new AapHeadUnitPinStore(this);
        AapLog log = new AapLog() {
            @Override public void d(String msg) { appendLog("D " + msg); }
            @Override public void i(String msg) { appendLog("I " + msg); }
            @Override public void w(String msg, Throwable error) { appendLog("W " + msg + " " + message(error)); }
            @Override public void e(String msg, Throwable error) { appendLog("E " + msg + " " + message(error)); }
        };
        AapSession.Callbacks callbacks = new AapSession.Callbacks() {
            @Override public List<ServiceChannel> onServiceDiscovery(AapSession active, ServiceDiscoveryResponse response) {
                List<String> ids = new ArrayList<>();
                for (Service service : response.getChannelsList()) ids.add(String.valueOf(service.getId()));
                setStatus("AAP TLS and service discovery succeeded. Receiver channels: " + response.getChannelsCount()
                        + " [" + android.text.TextUtils.join(", ", ids) + "]. No projection channels opened in this probe.");
                appendLog("Service discovery received: " + response.getChannelsCount() + " channels");
                return Collections.emptyList();
            }
            @Override public void onRunning(AapSession active) {
                setStatus("AAP control session RUNNING. USB/AAP handshake succeeded; video/audio/input channels are not enabled in this probe.");
            }
            @Override public void onAudioFocus(AapSession active, AudioFocusNotification notification) {}
            @Override public void onNavFocus(AapSession active, NavFocusNotification notification) {}
            @Override public void onCallAvailability(AapSession active, boolean available) {}
            @Override public void onClosed(AapSession active, String reason, Throwable error) {
                PinRefusal refusal = active.getPinRefusal();
                if (refusal != null) {
                    prefs().edit().putString(KEY_PENDING_PEER, refusal.getPeerKey())
                            .putString(KEY_PENDING_FINGERPRINT, refusal.getFingerprint()).apply();
                    setStatus("Receiver certificate is not trusted. SHA-256: " + refusal.getFingerprint()
                            + ". Verify the fingerprint before using Trust and retry.");
                } else if (active.getCertificateRefusal() != null) {
                    setStatus("Receiver refused the phone's self-signed TLS identity. This factory head unit may require its own authorized phone certificate; no bypass is attempted.");
                } else setStatus("AAP session closed: " + reason);
                appendLog("Closed: " + reason + "; error=" + message(error));
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf();
            }
        };
        Function0<Long> clock = new Function0<Long>() { @Override public Long invoke() { return System.nanoTime(); } };
        SessionOptions options = new SessionOptions(false, pins, peerKey, false, clock, false);
        session = new AapSession(transport, identity,
                new PhoneDescription(Build.MODEL, "CarAsistant Standalone", null, null, null, null),
                callbacks, log, options);
        setStatus("USB stream opened. Waiting for AAP version/TLS handshake from receiver…");
        appendLog("Probe started: " + transport.getName());
        session.start();
    }

    @Override public void onDestroy() {
        if (session != null && !session.isClosed()) session.stop(ByeByeReason.USER_SELECTION);
        session = null;
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }

    private void startAsForeground() {
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("CarAsistant AAP connection")
                .setContentText("Testing USB projection protocol").setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIFICATION_ID, notification);
    }
    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Car connection", NotificationManager.IMPORTANCE_LOW));
        }
    }
    private void setStatus(String value) { prefs().edit().putString(KEY_STATUS, value).apply(); }
    private void appendLog(String value) {
        String old = prefs().getString(KEY_LOG, "");
        if (old == null) old = "";
        String merged = old + "\n" + System.currentTimeMillis() + " | " + value;
        if (merged.length() > MAX_LOG_CHARS) merged = merged.substring(merged.length() - MAX_LOG_CHARS);
        prefs().edit().putString(KEY_LOG, merged).apply();
    }
    private android.content.SharedPreferences prefs() { return getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    private static String safe(String value) { return value == null ? "" : value; }
    private static String message(Throwable error) { return error == null ? "" : String.valueOf(error.getMessage()); }

    public static String status(Context context) {
        String value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STATUS, null);
        return value == null ? "AAP probe has not been started." : value;
    }
    public static String pendingFingerprint(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PENDING_FINGERPRINT, null);
    }
    public static void start(Context context) {
        Intent intent = new Intent(context, AapHandshakeService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent); else context.startService(intent);
    }
    public static void stop(Context context) {
        Intent intent = new Intent(context, AapHandshakeService.class).setAction(ACTION_STOP);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent); else context.startService(intent);
    }
    public static void trustPendingAndRestart(Context context) {
        android.content.SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String peer = prefs.getString(KEY_PENDING_PEER, null);
        String fingerprint = prefs.getString(KEY_PENDING_FINGERPRINT, null);
        if (peer == null || peer.trim().isEmpty() || fingerprint == null || fingerprint.trim().isEmpty()) {
            prefs.edit().putString(KEY_STATUS, "There is no pending receiver certificate to trust.").apply();
            return;
        }
        new AapHeadUnitPinStore(context).add(peer, fingerprint);
        prefs.edit().remove(KEY_PENDING_PEER).remove(KEY_PENDING_FINGERPRINT)
                .putString(KEY_STATUS, "Receiver certificate pin saved. Reconnecting to verify it…").apply();
        start(context);
    }
}
