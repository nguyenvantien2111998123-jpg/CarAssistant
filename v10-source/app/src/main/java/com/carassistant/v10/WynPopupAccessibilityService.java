package com.carassistant.v10;

import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * WYN phase owner. The 30-second timer starts only after Accessibility observes
 * WYN's foreground MainActivity/content and confirms that WYN remains foreground.
 */
public final class WynPopupAccessibilityService extends MediaPlaybackAccessibilityService {
    private static final String TAG = "CarAsistantWYN";
    private static final String WYN_PACKAGE = "com.wynauto.wyn";
    private static final long HOME_DELAY_MS = 30000L;
    private static final long HOME_CONFIRM_DELAY_MS = 1200L;

    private static volatile WynPopupAccessibilityService instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean homeTimerScheduled;
    private boolean homeActionRequested;
    private boolean homeConfirmationScheduled;

    private final Runnable confirmHomeScreen = () -> {
        homeConfirmationScheduled = false;
        if (!isWaitingForWynHome()) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        boolean wynForeground = root != null && root.getPackageName() != null
                && WYN_PACKAGE.contentEquals(root.getPackageName());
        if (root != null) root.recycle();
        if (!wynForeground) {
            Log.d(TAG, "WYN home confirmation deferred: WYN is not active foreground window");
            return;
        }

        long now = SystemClock.elapsedRealtime();
        long deadline = now + HOME_DELAY_MS;
        boolean saved = getSharedPreferences("wyn_auto_start", MODE_PRIVATE).edit()
                .putBoolean("waiting_for_home_screen", false)
                .putBoolean("background_after_load", true)
                .putLong("launch_accepted_elapsed", now)
                .putLong("home_deadline_elapsed", deadline)
                .putLong("home_at", System.currentTimeMillis() + HOME_DELAY_MS)
                .commit();
        if (!saved) {
            Log.e(TAG, "Could not persist WYN home-ready deadline");
            return;
        }
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("automation_owner", "WYN_ACTIVE").commit();
        Log.i(TAG, "WYN_MAIN_SCREEN_CONFIRMED; 30-second timer starts now");
        scheduleHomeTimer(HOME_DELAY_MS);
    };

    private final Runnable homeTimer = () -> {
        homeTimerScheduled = false;
        if (!isWynActive() || homeActionRequested) return;
        android.content.SharedPreferences prefs =
                getSharedPreferences("wyn_auto_start", MODE_PRIVATE);
        long acceptedAt = prefs.getLong("launch_accepted_elapsed", 0L);
        long deadline = prefs.getLong("home_deadline_elapsed", 0L);
        long now = SystemClock.elapsedRealtime();
        if (acceptedAt <= 0L || deadline <= 0L || now < acceptedAt) {
            Log.e(TAG, "Invalid WYN timer state; refusing stale Home action");
            clearFlow();
            return;
        }
        long remaining = deadline - now;
        if (remaining > 0L) {
            scheduleHomeTimer(remaining);
            return;
        }
        homeActionRequested = true;
        if (performGlobalAction(GLOBAL_ACTION_HOME)) {
            Log.i(TAG, "WYN_HOME_30S elapsedSinceMainScreenMs=" + (now - acceptedAt));
            handoffToMediaAfterHome();
            return;
        }
        new Thread(() -> {
            RootShellSession shell = new RootShellSession();
            try {
                shell.run(5, "input keyevent 3");
                Log.i(TAG, "WYN_HOME_30S root fallback accepted");
            } catch (Throwable error) {
                Log.e(TAG, "WYN Home root fallback failed", error);
            } finally {
                shell.destroy();
                main.post(this::handoffToMediaAfterHome);
            }
        }, "CarAsistant-WYN-Home").start();
    };

    @Override public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "WYN readiness observer connected");
        if (isWynActive()) scheduleHomeTimer(1L);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        super.onAccessibilityEvent(event);
        if (event == null || event.getPackageName() == null) return;
        String packageName = event.getPackageName().toString();
        if (!WYN_PACKAGE.equals(packageName)) return;
        if (!isWaitingForWynHome()) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return;
        if (!homeConfirmationScheduled) {
            homeConfirmationScheduled = true;
            main.postDelayed(confirmHomeScreen, HOME_CONFIRM_DELAY_MS);
        }
    }

    private boolean isWaitingForWynHome() {
        return getSharedPreferences("wyn_auto_start", MODE_PRIVATE)
                .getBoolean("enabled", true)
                && getSharedPreferences("wyn_auto_start", MODE_PRIVATE)
                .getBoolean("waiting_for_home_screen", false)
                && "WYN_LOADING".equals(getSharedPreferences("media_autoplay", MODE_PRIVATE)
                .getString("automation_owner", "IDLE"));
    }

    private boolean isWynActive() {
        return getSharedPreferences("wyn_auto_start", MODE_PRIVATE)
                .getBoolean("enabled", true)
                && getSharedPreferences("wyn_auto_start", MODE_PRIVATE)
                .getBoolean("background_after_load", false)
                && "WYN_ACTIVE".equals(getSharedPreferences("media_autoplay", MODE_PRIVATE)
                .getString("automation_owner", "IDLE"));
    }

    private void scheduleHomeTimer(long delay) {
        if (homeTimerScheduled || !isWynActive()) return;
        homeTimerScheduled = true;
        main.postDelayed(homeTimer, Math.max(1L, delay));
    }

    private void handoffToMediaAfterHome() {
        main.removeCallbacks(homeTimer);
        main.removeCallbacks(confirmHomeScreen);
        homeTimerScheduled = false;
        homeConfirmationScheduled = false;
        homeActionRequested = false;
        getSharedPreferences("wyn_auto_start", MODE_PRIVATE).edit()
                .putBoolean("background_after_load", false)
                .putBoolean("waiting_for_home_screen", false)
                .remove("launch_requested_elapsed")
                .remove("launch_accepted_elapsed")
                .remove("home_deadline_elapsed")
                .remove("home_at")
                .commit();
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("automation_owner", "MEDIA_START_PENDING")
                .commit();
        Log.i(TAG, "WYN_HOME_SENT; waiting exactly 1000ms before checkpoint media restore");
        main.postDelayed(() -> {
            Intent begin = new Intent(this, MediaAutoRestoreService.class)
                    .setAction(MediaAutoRestoreService.ACTION_BEGIN_AFTER_WYN);
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(begin);
                else startService(begin);
                Log.i(TAG, "MEDIA_RESTORE_STARTED_AFTER_WYN_HOME delayMs=1000");
            } catch (RuntimeException error) {
                Log.e(TAG, "Could not start media restore after WYN Home", error);
            }
        }, 1000L);
    }

    private void clearFlow() {
        main.removeCallbacks(homeTimer);
        main.removeCallbacks(confirmHomeScreen);
        homeTimerScheduled = false;
        homeConfirmationScheduled = false;
        homeActionRequested = false;
        getSharedPreferences("wyn_auto_start", MODE_PRIVATE).edit()
                .putBoolean("background_after_load", false)
                .putBoolean("waiting_for_home_screen", false)
                .remove("launch_requested_elapsed")
                .remove("launch_accepted_elapsed")
                .remove("home_deadline_elapsed")
                .remove("home_at")
                .commit();
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("automation_owner", "IDLE")
                .putBoolean("home_wyn_receiver_claimed", false)
                .commit();
        Log.i(TAG, "SEQUENTIAL_MEDIA_WYN_FLOW_COMPLETE");
    }

    @Override public void onInterrupt() {
        super.onInterrupt();
        // Persisted WYN deadline is resumed if Android reconnects the service.
    }

    @Override public void onDestroy() {
        main.removeCallbacks(homeTimer);
        main.removeCallbacks(confirmHomeScreen);
        homeTimerScheduled = false;
        homeConfirmationScheduled = false;
        if (instance == this) instance = null;
        super.onDestroy();
    }
}