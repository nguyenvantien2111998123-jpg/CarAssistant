package com.carassistant.v10;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/** Launches WYN, then delegates the fixed 30-second timer and Home to the foreground service. */
public final class WynAutoStartReceiver extends BroadcastReceiver {
    private static final String ACTION = "com.carassistant.v10.ACTION_AUTO_BACKGROUND_WYN";
    private static final String TAG = "CarAsistantWYN";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        android.content.SharedPreferences flow =
                context.getSharedPreferences("media_autoplay", Context.MODE_PRIVATE);
        if (!"WYN_START_PENDING".equals(flow.getString("automation_owner", "IDLE"))) {
            Log.w(TAG, "Rejecting WYN launch: flow owner is not WYN_START_PENDING");
            return;
        }

        if (!context.getSharedPreferences("wyn_auto_start", Context.MODE_PRIVATE)
                .getBoolean("enabled", true)) {
            Log.i(TAG, "WYN automation disabled; skip WYN and start media restore");
            flow.edit().putString("automation_owner", "MEDIA_START_PENDING").commit();
            startMediaRestoreNow(context);
            return;
        }

        flow.edit().putString("automation_owner", "WYN_LOADING").commit();
        context.getSharedPreferences("wyn_auto_start", Context.MODE_PRIVATE).edit()
                .putBoolean("background_after_load", false)
                .putBoolean("waiting_for_home_screen", false)
                .remove("launch_requested_elapsed")
                .remove("launch_accepted_elapsed")
                .remove("home_deadline_elapsed")
                .remove("home_at")
                .commit();
        RootShellSession.EXEC.execute(() -> {
            RootShellSession shell = new RootShellSession();
            boolean launched = false;
            String output = "";
            try {
                output = shell.run(5,
                        "am start --user 0 --display 0 "
                                + "-n 'com.wynauto.wyn/com.wynauto.wyn.MainActivity'");
                launched = isLaunchConfirmed(output);
                Log.i(TAG, "WYN explicit launch result=" + launched + "; output=" + output);
            } catch (RuntimeException firstError) {
                Log.w(TAG, "WYN explicit Activity launch failed; trying launcher intent", firstError);
            }

            if (!launched) {
                try {
                    output = shell.run(5,
                            "am start --user 0 --display 0 "
                                    + "-a android.intent.action.MAIN "
                                    + "-c android.intent.category.LAUNCHER "
                                    + "-p com.wynauto.wyn");
                    launched = isLaunchConfirmed(output);
                    Log.i(TAG, "WYN launcher fallback result=" + launched + "; output=" + output);
                } catch (RuntimeException fallbackError) {
                    Log.e(TAG, "WYN launcher fallback failed", fallbackError);
                }
            }
            shell.destroy();

            if (launched) {
                flow.edit().putString("automation_owner", "WYN_ACTIVE").commit();
                Log.i(TAG, "WYN_LAUNCH_CONFIRMED; start 30000ms timer only after ActivityManager confirms launch");
                startMediaTimer(context);
            } else {
                flow.edit().putString("automation_owner", "MEDIA_START_PENDING").commit();
                Log.e(TAG, "WYN_LAUNCH_FAILED; do not start the 30-second timer; continue media restore");
                startMediaRestoreNow(context);
            }
        });
    }

    private static boolean isLaunchConfirmed(String output) {
        return output != null
                && (output.contains("Starting: Intent")
                    || output.contains("Warning: Activity not started"))
                && !output.contains("Error:") && !output.contains("Exception");
    }

    private static void startMediaRestoreNow(Context context) {
        Intent begin = new Intent(context, MediaAutoRestoreService.class)
                .setAction(MediaAutoRestoreService.ACTION_BEGIN_AFTER_WYN);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(begin);
            else context.startService(begin);
        } catch (RuntimeException error) {
            Log.e(TAG, "Could not start media restore after skipping WYN", error);
        }
    }

    private static void startMediaTimer(Context context) {
        Intent accepted = new Intent(context, MediaAutoRestoreService.class)
                .setAction(MediaAutoRestoreService.ACTION_WYN_LAUNCH_ACCEPTED);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(accepted);
            else context.startService(accepted);
        } catch (RuntimeException error) {
            Log.e(TAG, "Could not hand WYN timer to foreground service", error);
        }
    }
}