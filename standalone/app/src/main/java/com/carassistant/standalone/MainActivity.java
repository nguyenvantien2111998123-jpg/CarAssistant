package com.carassistant.standalone;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Stage-one shell. Unimplemented adapters are explicitly shown as unavailable. */
public final class MainActivity extends Activity {
    private static final int BACKGROUND = Color.rgb(12, 18, 28);
    private static final int PANEL = Color.rgb(24, 34, 48);
    private static final int PRIMARY = Color.rgb(230, 238, 248);
    private static final int MUTED = Color.rgb(153, 169, 188);
    private static final int ACCENT = Color.rgb(83, 167, 255);
    private static final String ACTION_USB_PERMISSION = "com.carassistant.standalone.debug.USB_PERMISSION";

    private UsbManager usbManager;
    private UsbAccessory selectedAccessory;
    private TextView usbStatus;
    private TextView usbEvents;
    private boolean usbReceiverRegistered;
    private String lastUsbEvent = "No USB attach/detach event observed in this app session.";

    private final BroadcastReceiver usbPermissionReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (UsbManager.ACTION_USB_ACCESSORY_ATTACHED.equals(action)) {
                selectedAccessory = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY);
                recordUsbEvent("ACCESSORY ATTACHED broadcast received");
                refreshUsbAccessoryStatus();
                return;
            }
            if (UsbManager.ACTION_USB_ACCESSORY_DETACHED.equals(action)) {
                selectedAccessory = null;
                recordUsbEvent("ACCESSORY DETACHED broadcast received");
                if (usbStatus != null) usbStatus.setText("USB accessory detached. No stream was opened.");
                return;
            }
            if (!ACTION_USB_PERMISSION.equals(action)) return;
            boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            UsbAccessory accessory = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY);
            if (accessory != null) selectedAccessory = accessory;
            recordUsbEvent(granted ? "USB permission granted" : "USB permission denied");
            if (usbStatus != null) {
                usbStatus.setText(granted
                        ? "USB permission: GRANTED for this connection. Transport is still closed; AAP is not started."
                        : "USB permission: DENIED. No USB stream was opened.");
            }
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        usbManager = (UsbManager) getSystemService(USB_SERVICE);
        getWindow().setStatusBarColor(BACKGROUND);
        getWindow().setNavigationBarColor(BACKGROUND);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(28), dp(22), dp(28));
        scroll.addView(root);

        root.addView(text("UNIVERSAL VEHICLE PLATFORM", 11, ACCENT, true));
        TextView title = text("CarAsistant", 30, PRIMARY, true);
        title.setPadding(0, dp(8), 0, 0);
        root.addView(title);
        TextView subtitle = text("Standalone · HyperOS edition", 15, MUTED, false);
        subtitle.setPadding(0, dp(4), 0, dp(22));
        root.addView(subtitle);

        root.addView(section("Development stage", "Stage 1 — independent app foundation"));
        root.addView(section("Vehicle connection", "Not connected · AAP adapter is not implemented yet"));
        root.addView(section("USB / AOA transport", "Stage 2.2 · passive USB lifecycle diagnostics"));

        usbStatus = text("USB accessory: not checked", 13, MUTED, false);
        usbStatus.setPadding(0, dp(4), 0, dp(8));
        root.addView(usbStatus);
        usbEvents = text(lastUsbEvent, 12, MUTED, false);
        usbEvents.setPadding(0, dp(2), 0, dp(10));
        root.addView(usbEvents);
        Button usbCheck = new Button(this);
        usbCheck.setText("Check USB accessory");
        usbCheck.setAllCaps(false);
        usbCheck.setOnClickListener(v -> refreshUsbAccessoryStatus());
        root.addView(usbCheck);

        Button usbPermission = new Button(this);
        usbPermission.setText("Request USB access permission");
        usbPermission.setAllCaps(false);
        usbPermission.setOnClickListener(v -> requestUsbPermission());
        root.addView(usbPermission);
        usbStatus.setText("USB accessory: not checked. Detection and permission are separate; this app never opens the USB stream in this stage.");
        root.addView(section("Media engine", "Not initialized · no media session is intercepted"));
        root.addView(section("Voice assistant", "Not initialized · microphone permission is not requested"));
        root.addView(section("Privacy", "No root · no LSPosed · no Shizuku · no overlay · no banking-app access"));

        TextView device = text("Device: " + Build.MANUFACTURER + " " + Build.MODEL
                + "\nAndroid: " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nApp: " + BuildConfig.VERSION_NAME, 12, MUTED, false);
        device.setPadding(0, dp(24), 0, 0);
        root.addView(device);
        TextView note = text("Foundation APK for real-device validation. Projection, media control and voice will be added only after their adapters pass separate tests.",
                13, MUTED, false);
        note.setPadding(0, dp(18), 0, 0);
        root.addView(note);
        setContentView(scroll);
    }

    @Override protected void onStart() {
        super.onStart();
        if (!usbReceiverRegistered) {
            IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
            filter.addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED);
            filter.addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(usbPermissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(usbPermissionReceiver, filter);
            }
            usbReceiverRegistered = true;
        }
    }

    @Override protected void onResume() {
        super.onResume();
        refreshUsbAccessoryStatus();
    }

    @Override protected void onStop() {
        if (usbReceiverRegistered) {
            unregisterReceiver(usbPermissionReceiver);
            usbReceiverRegistered = false;
        }
        super.onStop();
    }

    private void recordUsbEvent(String event) {
        lastUsbEvent = "Last USB event: " + new SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(new Date()) + " — " + event;
        if (usbEvents != null) usbEvents.setText(lastUsbEvent);
    }

    private void refreshUsbAccessoryStatus() {
        if (usbManager == null) {
            usbStatus.setText("USB service unavailable on this device.");
            selectedAccessory = null;
            return;
        }
        UsbAccessory[] accessories = usbManager.getAccessoryList();
        if (accessories == null || accessories.length == 0) {
            selectedAccessory = null;
            usbStatus.setText("No USB accessory is currently exposed to this app. This does not prove the cable or receiver is faulty.");
            return;
        }
        selectedAccessory = accessories[0];
        boolean granted = usbManager.hasPermission(selectedAccessory);
        usbStatus.setText("USB accessory detected\nManufacturer: " + selectedAccessory.getManufacturer()
                + "\nModel: " + selectedAccessory.getModel()
                + "\nVersion: " + selectedAccessory.getVersion()
                + "\nApp permission: " + (granted ? "GRANTED" : "NOT GRANTED")
                + "\nUSB stream: CLOSED (safe probe)");
    }

    private void requestUsbPermission() {
        if (usbManager == null) {
            usbStatus.setText("USB service unavailable on this device.");
            return;
        }
        if (selectedAccessory == null) {
            refreshUsbAccessoryStatus();
            if (selectedAccessory == null) return;
        }
        if (usbManager.hasPermission(selectedAccessory)) {
            usbStatus.setText("USB permission is already GRANTED for this connection. USB stream remains CLOSED.");
            return;
        }
        Intent callback = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags |= PendingIntent.FLAG_MUTABLE;
        PendingIntent permissionResult = PendingIntent.getBroadcast(this, 7102, callback, flags);
        usbStatus.setText("Waiting for Android USB permission decision… no data stream is opened.");
        usbManager.requestPermission(selectedAccessory, permissionResult);
    }

    private View section(String heading, String value) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackgroundColor(PANEL);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(10);
        card.setLayoutParams(params);
        card.addView(text(heading, 15, PRIMARY, true));
        TextView body = text(value, 13, MUTED, false);
        body.setPadding(0, dp(6), 0, 0);
        card.addView(body);
        return card;
    }

    private TextView text(String value, int sizeSp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setGravity(Gravity.START);
        if (bold) view.setTypeface(null, android.graphics.Typeface.BOLD);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
