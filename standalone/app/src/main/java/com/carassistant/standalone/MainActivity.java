package com.carassistant.standalone;

import android.app.Activity;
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

/** Stage-one shell. Unimplemented adapters are explicitly shown as unavailable. */
public final class MainActivity extends Activity {
    private static final int BACKGROUND = Color.rgb(12, 18, 28);
    private static final int PANEL = Color.rgb(24, 34, 48);
    private static final int PRIMARY = Color.rgb(230, 238, 248);
    private static final int MUTED = Color.rgb(153, 169, 188);
    private static final int ACCENT = Color.rgb(83, 167, 255);

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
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
        root.addView(section("USB / AOA transport", "Stage 2 probe · read-only accessory detection"));

        TextView usbStatus = text("USB accessory: not checked", 13, MUTED, false);
        usbStatus.setPadding(0, dp(4), 0, dp(8));
        root.addView(usbStatus);
        Button usbCheck = new Button(this);
        usbCheck.setText("Check USB accessory");
        usbCheck.setAllCaps(false);
        usbCheck.setOnClickListener(v -> {
            UsbManager usb = (UsbManager) getSystemService(USB_SERVICE);
            if (usb == null) {
                usbStatus.setText("USB accessory: USB service unavailable");
                return;
            }
            UsbAccessory[] accessories = usb.getAccessoryList();
            if (accessories == null || accessories.length == 0) {
                usbStatus.setText("USB accessory: none exposed to this app. This does not prove the cable or head unit is faulty.");
                return;
            }
            StringBuilder result = new StringBuilder("USB accessories detected: ").append(accessories.length);
            for (UsbAccessory accessory : accessories) {
                result.append("\\nManufacturer: ").append(accessory.getManufacturer())
                        .append("\\nModel: ").append(accessory.getModel())
                        .append("\\nVersion: ").append(accessory.getVersion());
            }
            usbStatus.setText(result.toString());
        });
        root.addView(usbCheck);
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
