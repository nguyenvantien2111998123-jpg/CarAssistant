package com.carassistant.v10;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

/** Launches WYN only after the media phase has completed Home + 1 second. */
public final class WynAutoStartReceiver extends BroadcastReceiver {
    private static final String ACTION = "com.carassistant.v10.ACTION_AUTO_BACKGROUND_WYN";
    private static final String TAG = "CarAsistantWYN";

    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        android.content.SharedPreferences flow =
                context.getSharedPreferences("media_autoplay", Context.MODE_PRIVATE);
        if (!"HOME_HANDOFF".equals(flow.getString("automation_owner", "IDLE"))) {
            Log.w(TAG, "Rejecting WYN launch: media/Home handoff is not owner");
            return;
        }
        if (!context.getSharedPreferences("wyn_auto_start", Context.MODE_PRIVATE)
                .getBoolean("enabled", true)) {
            flow.edit().putString("automation_owner", "IDLE")
                    .putBoolean("home_wyn_receiver_claimed", false).commit();
            Log.i(TAG, "WYN automation disabled in CarAsistant settings; skipping WYN launch");
            return;
        }
        flow.edit().putString("automation_owner", "WYN_LOADING").commit();
        context.getSharedPreferences("wyn_auto_start", Context.MODE_PRIVATE).edit()
                .putBoolean("background_after_load", false)
                .putBoolean("waiting_for_home_screen", true)
                .putLong("launch_requested_elapsed", SystemClock.elapsedRealtime())
                .remove("home_deadline_elapsed")
                .remove("launch_accepted_elapsed")
                .remove("home_at")
                .commit();

        final PendingResult pending = goAsync();
        new Thread(() -> {
            RootShellSession shell = new RootShellSession();
            try {
                String output = shell.run(8,
                        "am start --user 0 --display 0 -n 'com.wynauto.wyn/.MainActivity'");
                Log.i(TAG, "WYN_LAUNCH_COMMAND_ACCEPTED; waiting for Accessibility to confirm "
                        + "WYN main screen; output=" + output);
                pending.setResultCode(Activity.RESULT_OK);
            } catch (Throwable error) {
                flow.edit().putString("automation_owner", "IDLE").commit();
                context.getSharedPreferences("wyn_auto_start", Context.MODE_PRIVATE).edit()
                        .putBoolean("waiting_for_home_screen", false).commit();
                pending.setResultCode(Activity.RESULT_CANCELED);
                Log.e(TAG, "WYN launch failed; sequential flow aborted", error);
            } finally {
                shell.destroy();
                pending.finish();
            }
        }, "CarAsistant-WYN-Launch").start();
    }
}