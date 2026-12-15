package com.carassistant.standalone;

import android.app.Activity;
import com.carassistant.standalone.usb.AareUsbAccessoryTransport;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.HashMap;
import java.util.Map;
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
    private TextView aapStatus;
    private boolean usbReceiverRegistered;
    private boolean diagnosticsRunning;
    private final Handler usbHandler = new Handler(Looper.getMainLooper());
    private static final long USB_POLL_MS = 2000L;
    private static final String PREFS = "usb_diagnostics";
    private static final String LOG_KEY = "events";
    private static final int MAX_LOG_CHARS = 24000;
    private String lastUsbEvent = "Chưa ghi nhận sự kiện USB nào.";
    private String lastSnapshot = "";
    private final Runnable usbPoll = new Runnable() {
        @Override public void run() {
            if (!diagnosticsRunning) return;
            sampleUsbState("POLL");
            usbHandler.postDelayed(this, USB_POLL_MS);
        }
    };

    private final BroadcastReceiver usbPermissionReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                recordUsbEvent("BROADCAST USB_DEVICE_ATTACHED"
                        + (device == null ? "" : " vid=" + device.getVendorId() + " pid=" + device.getProductId()));
                sampleUsbState("DEVICE_ATTACHED");
                return;
            }
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                recordUsbEvent("BROADCAST USB_DEVICE_DETACHED"
                        + (device == null ? "" : " vid=" + device.getVendorId() + " pid=" + device.getProductId()));
                sampleUsbState("DEVICE_DETACHED");
                return;
            }
            if (UsbManager.ACTION_USB_ACCESSORY_ATTACHED.equals(action)) {
                selectedAccessory = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY);
                recordUsbEvent("BROADCAST ACCESSORY_ATTACHED");
                refreshUsbAccessoryStatus();
                return;
            }
            if (UsbManager.ACTION_USB_ACCESSORY_DETACHED.equals(action)) {
                selectedAccessory = null;
                recordUsbEvent("BROADCAST ACCESSORY_DETACHED");
                if (usbStatus != null) usbStatus.setText("Thiết bị phụ kiện USB đã ngắt kết nối. Không có luồng dữ liệu nào được mở.");
                return;
            }
            if (!ACTION_USB_PERMISSION.equals(action)) return;
            boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_ĐÃ CẤP, false);
            UsbAccessory accessory = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY);
            if (accessory != null) selectedAccessory = accessory;
            recordUsbEvent(granted ? "BROADCAST PERMISSION_GRANTED" : "BROADCAST PERMISSION_DENIED");
            if (usbStatus != null) {
                usbStatus.setText(granted
                        ? "Quyền USB: ĐÃ CẤP cho kết nối này. Luồng USB vẫn đóng; AAP chưa được khởi chạy."
                        : "Quyền USB: BỊ TỪ CHỐI. Luồng USB chưa được mở.");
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

        root.addView(text("NỀN TẢNG KẾT NỐI Ô TÔ", 11, ACCENT, true));
        TextView title = text("CarAsistant", 30, PRIMARY, true);
        title.setPadding(0, dp(8), 0, 0);
        root.addView(title);
        TextView subtitle = text("Bản độc lập · HyperOS", 15, MUTED, false);
        subtitle.setPadding(0, dp(4), 0, dp(22));
        root.addView(subtitle);

        root.addView(section("Giai đoạn phát triển", "Giai đoạn 3 — Kiểm tra bắt tay giao thức AAP (AARE)"));
        root.addView(section("Kết nối với xe", "Chưa kết nối · Bộ điều hợp AAP chưa được triển khai"));
        root.addView(section("Kết nối USB / AOA", "Bộ truyền tải USB dựa trên AARE · chủ động mở/đóng kết nối"));

        usbStatus = text("Thiết bị USB: chưa kiểm tra", 13, MUTED, false);
        usbStatus.setPadding(0, dp(4), 0, dp(8));
        root.addView(usbStatus);
        usbEvents = text(lastUsbEvent, 12, MUTED, false);
        usbEvents.setPadding(0, dp(2), 0, dp(10));
        root.addView(usbEvents);
        Button usbCheck = new Button(this);
        usbCheck.setText("Kiểm tra thiết bị USB");
        usbCheck.setAllCaps(false);
        usbCheck.setOnClickListener(v -> refreshUsbAccessoryStatus());
        root.addView(usbCheck);

        Button usbPermission = new Button(this);
        usbPermission.setText("Yêu cầu quyền truy cập USB");
        usbPermission.setAllCaps(false);
        usbPermission.setOnClickListener(v -> requestUsbPermission());
        root.addView(usbPermission);
        Button exportUsbLog = new Button(this);
        exportUsbLog.setText("Xuất nhật ký chẩn đoán USB");
        exportUsbLog.setAllCaps(false);
        exportUsbLog.setOnClickListener(v -> exportUsbLog());
        root.addView(exportUsbLog);

        root.addView(section("Giao thức AAP", "Đã tích hợp lõi AARE · chỉ kiểm tra bắt tay"));
        aapStatus = text(AapHandshakeService.status(this), 13, MUTED, false);
        aapStatus.setPadding(0, dp(4), 0, dp(8));
        root.addView(aapStatus);

        Button startAap = new Button(this);
        startAap.setText("Bắt đầu kiểm tra bắt tay AAP");
        startAap.setAllCaps(false);
        startAap.setOnClickListener(v -> confirmBắt đầuAap());
        root.addView(startAap);

        Button trustAap = new Button(this);
        trustAap.setText("Tin cậy chứng chỉ của đầu xe và thử lại");
        trustAap.setAllCaps(false);
        trustAap.setOnClickListener(v -> confirmTrustAap());
        root.addView(trustAap);

        Button stopAap = new Button(this);
        stopAap.setText("Dừng kết nối AAP");
        stopAap.setAllCaps(false);
        stopAap.setOnClickListener(v -> {
            AapHandshakeService.stop(this);
            refreshAapStatus();
        });
        root.addView(stopAap);

        Button exportAapLog = new Button(this);
        exportAapLog.setText("Xuất nhật ký chẩn đoán AAP");
        exportAapLog.setAllCaps(false);
        exportAapLog.setOnClickListener(v -> exportAapLog());
        root.addView(exportAapLog);

        usbStatus.setText("Thiết bị USB: chưa kiểm tra. Phát hiện thiết bị và cấp quyền là hai bước riêng biệt; ở giai đoạn này ứng dụng chưa mở luồng USB.");
        root.addView(section("Bộ xử lý đa phương tiện", "Chưa khởi tạo · không can thiệp phiên phát đa phương tiện"));
        root.addView(section("Trợ lý giọng nói", "Chưa khởi tạo · chưa yêu cầu quyền sử dụng micrô"));
        root.addView(section("Quyền riêng tư", "Không root · không LSPosed · không Shizuku · không lớp phủ · không truy cập ứng dụng ngân hàng"));

        TextView device = text("Thiết bị: " + Build.MANUFACTURER + " " + Build.MODEL
                + "\nPhiên bản Android: " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nỨng dụng: " + BuildConfig.VERSION_NAME, 12, MUTED, false);
        device.setPadding(0, dp(24), 0, 0);
        root.addView(device);
        TextView note = text("Bản APK nền tảng để kiểm tra trên thiết bị thật. Tính năng trình chiếu, điều khiển đa phương tiện và trợ lý giọng nói chỉ được bổ sung sau khi các mô-đun tương ứng vượt qua kiểm thử riêng.",
                13, MUTED, false);
        note.setPadding(0, dp(18), 0, 0);
        root.addView(note);
        setContentView(scroll);
    }

    @Override protected void onBắt đầu() {
        super.onBắt đầu();
        if (!usbReceiverRegistered) {
            IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
            filter.addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED);
            filter.addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
            filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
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
        diagnosticsRunning = true;
        sampleUsbState("RESUME");
        usbHandler.removeCallbacks(usbPoll);
        usbHandler.postDelayed(usbPoll, USB_POLL_MS);
    }

    @Override protected void onPause() {
        diagnosticsRunning = false;
        usbHandler.removeCallbacks(usbPoll);
        super.onPause();
    }

    @Override protected void onStop() {
        if (usbReceiverRegistered) {
            unregisterReceiver(usbPermissionReceiver);
            usbReceiverRegistered = false;
        }
        super.onStop();
    }

    private void recordUsbEvent(String event) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
                .format(new Date()) + " | " + event;
        lastUsbEvent = "Sự kiện USB gần nhất: " + line;
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String old = prefs.getString(LOG_KEY, "");
        String combined = old.isEmpty() ? line : old + "\n" + line;
        if (combined.length() > MAX_LOG_CHARS) combined = combined.substring(combined.length() - MAX_LOG_CHARS);
        prefs.edit().putString(LOG_KEY, combined).apply();
        if (usbEvents != null) usbEvents.setText(lastUsbEvent);
    }

    private void sampleUsbState(String source) {
        if (usbManager == null) {
            recordUsbEvent(source + " | USB_SERVICE_UNAVAILABLE");
            return;
        }
        UsbAccessory[] accessories = usbManager.getAccessoryList();
        HashMap<String, UsbDevice> devices = usbManager.getDeviceList();
        StringBuilder snapshot = new StringBuilder();
        snapshot.append(source).append(" | ACCESSORY_COUNT=").append(accessories == null ? 0 : accessories.length);
        if (accessories != null) {
            for (UsbAccessory accessory : accessories) {
                snapshot.append(" | ACCESSORY=")
                        .append(accessory.getManufacturer()).append("/")
                        .append(accessory.getModel()).append("/")
                        .append(accessory.getVersion())
                        .append(" permission=").append(usbManager.hasPermission(accessory));
            }
        }
        snapshot.append(" | HOST_DEVICE_COUNT=").append(devices == null ? 0 : devices.size());
        if (devices != null) {
            for (Map.Entry<String, UsbDevice> entry : devices.entrySet()) {
                UsbDevice device = entry.getValue();
                snapshot.append(" | DEVICE=").append(entry.getKey())
                        .append(" vid=").append(device.getVendorId())
                        .append(" pid=").append(device.getProductId())
                        .append(" class=").append(device.getDeviceClass())
                        .append(" permission=").append(usbManager.hasPermission(device));
            }
        }
        String value = snapshot.toString();
        if (!value.equals(lastSnapshot)) {
            lastSnapshot = value;
            recordUsbEvent("STATE_CHANGE | " + value);
        }
        updateUsbStatus(accessories, devices);
        refreshAapStatus();
    }

    private void refreshUsbAccessoryStatus() {
        sampleUsbState("MANUAL_CHECK");
    }

    private void updateUsbStatus(UsbAccessory[] accessories, HashMap<String, UsbDevice> devices) {
        int accessoryCount = accessories == null ? 0 : accessories.length;
        int deviceCount = devices == null ? 0 : devices.size();
        if (accessoryCount == 0) {
            selectedAccessory = null;
            usbStatus.setText("Thiết bị AOA: KHÔNG ĐƯỢC HỆ THỐNG CUNG CẤP\nSố thiết bị USB Host: " + deviceCount
                    + "\nÝ nghĩa: hiện không có thiết bị AOA nào trong danh sách; điều này không đồng nghĩa với việc cáp USB đã bị rút.");
            return;
        }
        selectedAccessory = accessories[0];
        boolean granted = usbManager.hasPermission(selectedAccessory);
        usbStatus.setText("Thiết bị AOA: ĐÃ PHÁT HIỆN\nNhà sản xuất: " + selectedAccessory.getManufacturer()
                + "\nMẫu thiết bị: " + selectedAccessory.getModel()
                + "\nPhiên bản: " + selectedAccessory.getVersion()
                + "\nQuyền truy cập: " + (granted ? "ĐÃ CẤP" : "CHƯA CẤP")
                + "\nSố thiết bị USB Host: " + deviceCount
                + "\nLuồng USB: ĐANG ĐÓNG (chỉ chẩn đoán thụ động)");
    }

    private void refreshAapStatus() {
        if (aapStatus != null) aapStatus.setText(AapHandshakeService.status(this));
    }

    private void confirmBắt đầuAap() {
        refreshUsbAccessoryStatus();
        if (selectedAccessory == null) {
            usbStatus.setText("Hiện hệ thống chưa cung cấp thiết bị AOA của Android Auto. Hãy kết nối lại USB rồi kiểm tra lần nữa.");
            return;
        }
        if (!AareUsbAccessoryTransport.isSupportedAccessory(selectedAccessory)) {
            usbStatus.setText("Mẫu thiết bị AOA không được hỗ trợ: " + selectedAccessory.getModel());
            return;
        }
        if (!usbManager.hasPermission(selectedAccessory)) {
            requestUsbPermission();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Bắt đầu bắt tay AAP")
                .setMessage("Thao tác này sẽ mở luồng USB và bắt đầu quá trình bắt tay AAP. Ứng dụng sử dụng chứng chỉ điện thoại tự ký; một số đầu màn hình nguyên bản có thể từ chối chứng chỉ này. Bài kiểm tra không bật kênh trình chiếu hoặc phản chiếu màn hình điện thoại.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Bắt đầu", (dialog, which) -> {
                    AapHandshakeService.start(this);
                    refreshAapStatus();
                })
                .show();
    }

    private void confirmTrustAap() {
        String fingerprint = AapHandshakeService.pendingFingerprint(this);
        if (fingerprint == null || fingerprint.isEmpty()) {
            refreshAapStatus();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Tin cậy chứng chỉ đầu xe?")
                .setMessage("Dấu vân tay SHA-256:\n" + fingerprint + "\n\nChỉ tin cậy chứng chỉ này nếu bạn đã xác minh dấu vân tay với nhà sản xuất đầu xe hoặc nguồn đáng tin cậy khác. Khi xác nhận, ứng dụng sẽ lưu dấu vân tay và thử bắt tay AAP lại.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Tin cậy và thử lại", (dialog, which) -> {
                    AapHandshakeService.trustPendingAndRestart(this);
                    refreshAapStatus();
                })
                .show();
    }

    private void exportAapLog() {
        String log = getSharedPreferences("aap_probe", MODE_PRIVATE).getString("log", "");
        if (log == null || log.isEmpty()) log = "Chưa có sự kiện chẩn đoán AAP nào được ghi nhận.";
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "Chẩn đoán AAP của CarAsistant");
        send.putExtra(Intent.EXTRA_TEXT, "Nhật ký chẩn đoán AAP — CarAsistant Standalone\nThiết bị: " + Build.MANUFACTURER + " " + Build.MODEL + "\nỨng dụng: " + BuildConfig.VERSION_NAME + "\n\n" + log);
        startActivity(Intent.createChooser(send, "Chia sẻ nhật ký chẩn đoán AAP"));
    }

    private void exportUsbLog() {
        String log = getSharedPreferences(PREFS, MODE_PRIVATE).getString(LOG_KEY, "");
        if (log.isEmpty()) log = "Chưa có sự kiện chẩn đoán USB nào được ghi nhận.";
        String report = "Nhật ký chẩn đoán USB — CarAsistant Standalone\n"
                + "Thiết bị: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "Phiên bản Android: " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "Ứng dụng: " + BuildConfig.VERSION_NAME + "\n\n" + log;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "Chẩn đoán USB của CarAsistant");
        send.putExtra(Intent.EXTRA_TEXT, report);
        startActivity(Intent.createChooser(send, "Chia sẻ nhật ký chẩn đoán USB"));
    }

    private void requestUsbPermission() {
        if (usbManager == null) {
            usbStatus.setText("Dịch vụ USB không khả dụng trên thiết bị này.");
            return;
        }
        if (selectedAccessory == null) {
            refreshUsbAccessoryStatus();
            if (selectedAccessory == null) return;
        }
        if (usbManager.hasPermission(selectedAccessory)) {
            usbStatus.setText("Kết nối này đã được cấp quyền USB. Luồng USB vẫn đang đóng.");
            return;
        }
        Intent callback = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags |= PendingIntent.FLAG_MUTABLE;
        PendingIntent permissionResult = PendingIntent.getBroadcast(this, 7102, callback, flags);
        usbStatus.setText("Đang chờ Android xác nhận quyền USB… chưa có luồng dữ liệu nào được mở.");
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
