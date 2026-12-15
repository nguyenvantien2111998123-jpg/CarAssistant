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
            setStatus("Đã dừng kiểm tra AAP theo yêu cầu người dùng.");
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        } else startProbe();
        return START_NOT_STICKY;
    }

    private void startProbe() {
        if (session != null && !session.isClosed()) { setStatus("Quá trình kiểm tra bắt tay AAP đang chạy."); return; }
        UsbManager usb = (UsbManager) getSystemService(USB_SERVICE);
        UsbAccessory accessory = null;
        UsbAccessory[] accessories = usb == null ? null : usb.getAccessoryList();
        if (accessories != null) for (UsbAccessory candidate : accessories) {
            if (AareUsbAccessoryTransport.isSupportedAccessory(candidate)) { accessory = candidate; break; }
        }
        if (accessory == null) {
            setStatus("Hiện hệ thống chưa cung cấp thiết bị AOA Android Auto được hỗ trợ.");
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return;
        }
        if (!usb.hasPermission(accessory)) {
            setStatus("Chưa được cấp quyền truy cập thiết bị USB. Hãy cấp quyền rồi bắt đầu kiểm tra lại.");
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return;
        }
        final AareUsbAccessoryTransport transport;
        try { transport = new AareUsbAccessoryTransport(usb, accessory); }
        catch (Exception e) {
            setStatus("Không thể mở kết nối USB: " + message(e));
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return;
        }
        final String peerKey = "usb:" + safe(accessory.getManufacturer()) + "|" + safe(accessory.getModel());
        final PhoneIdentity identity;
        try { identity = new AapIdentityStore(this).loadOrCreate(); }
        catch (Exception e) {
            transport.close(); setStatus("Không thể tạo danh tính AAP trên thiết bị: " + message(e));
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
                for (aap_protobuf.service.ServiceOuterClass.Service service : response.getChannelsList()) ids.add(String.valueOf(service.getId()));
                setStatus("Đã thiết lập TLS và dò tìm dịch vụ AAP thành công. Số kênh của đầu xe: " + response.getChannelsCount()
                        + " [" + android.text.TextUtils.join(", ", ids) + "]. Bài kiểm tra này chưa mở kênh trình chiếu.");
                appendLog("Đã nhận kết quả dò tìm dịch vụ: " + response.getChannelsCount() + " channels");
                return Collections.emptyList();
            }
            @Override public void onRunning(AapSession active) {
                setStatus("Phiên điều khiển AAP ĐANG CHẠY. Bắt tay USB/AAP thành công; bài kiểm tra này chưa bật các kênh hình ảnh/âm thanh/đầu vào.");
            }
            @Override public void onAudioFocus(AapSession active, AudioFocusNotification notification) {}
            @Override public void onNavFocus(AapSession active, NavFocusNotification notification) {}
            @Override public void onCallAvailability(AapSession active, boolean available) {}
            @Override public void onClosed(AapSession active, String reason, Throwable error) {
                PinRefusal refusal = active.getPinRefusal();
                if (refusal != null) {
                    prefs().edit().putString(KEY_PENDING_PEER, refusal.getPeerKey())
                            .putString(KEY_PENDING_FINGERPRINT, refusal.getFingerprint()).apply();
                    setStatus("Chứng chỉ đầu xe chưa được tin cậy. SHA-256: " + refusal.getFingerprint()
                            + ". Hãy xác minh dấu vân tay trước khi chọn Tin cậy và thử lại.");
                } else if (active.getCertificateRefusal() != null) {
                    setStatus("Đầu xe từ chối danh tính TLS tự ký của điện thoại. Đầu xe nguyên bản này có thể yêu cầu chứng chỉ điện thoại được cấp phép riêng; ứng dụng không tìm cách vượt qua cơ chế xác thực.");
                } else setStatus("Phiên AAP đã đóng: " + reason);
                appendLog("Closed: " + reason + "; error=" + message(error));
                stopForeground(STOP_FOREGROUND_REMOVE); stopSelf();
            }
        };
        Function0<Long> clock = new Function0<Long>() { @Override public Long invoke() { return System.nanoTime(); } };
        SessionOptions options = new SessionOptions(false, pins, peerKey, false, clock, false);
        session = new AapSession(transport, identity,
                new PhoneDescription(Build.MODEL, "CarAsistant Standalone", null, null, null, null),
                callbacks, log, options);
        setStatus("Đã mở luồng USB. Đang chờ đầu xe bắt tay phiên bản AAP/TLS…");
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
                .setContentTitle("Kết nối AAP của CarAsistant")
                .setContentText("Đang kiểm tra giao thức trình chiếu qua USB").setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIFICATION_ID, notification);
    }
    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Kết nối với xe", NotificationManager.IMPORTANCE_LOW));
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
        return value == null ? "Chưa bắt đầu kiểm tra AAP." : value;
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
            prefs.edit().putString(KEY_STATUS, "Không có chứng chỉ đầu xe nào đang chờ xác nhận tin cậy.").apply();
            return;
        }
        new AapHeadUnitPinStore(context).add(peer, fingerprint);
        prefs.edit().remove(KEY_PENDING_PEER).remove(KEY_PENDING_FINGERPRINT)
                .putString(KEY_STATUS, "Đã lưu dấu vân tay chứng chỉ đầu xe. Đang kết nối lại để xác minh…").apply();
        start(context);
    }
}
