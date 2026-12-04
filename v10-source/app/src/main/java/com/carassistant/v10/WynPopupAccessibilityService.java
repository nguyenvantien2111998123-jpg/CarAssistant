package com.carassistant.v10;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.text.Normalizer;
import java.util.Locale;

/** Detects WYN's actual dashboard from accessible labels, then backgrounds WYN. */
public final class WynPopupAccessibilityService extends MediaPlaybackAccessibilityService {
    private static final String TAG = "CarAsistantWYN";
    private static final String WYN_PACKAGE = "com.wynauto.wyn";
    private static final long POLL_INTERVAL_MS = 750L;
    private static final int REQUIRED_STABLE_READS = 3;
    private static final int REQUIRED_MARKERS = 2;
    private static final int MAX_NODE_VISITS = 600;
    private static final int MAX_NODE_DEPTH = 14;

    private static volatile WynPopupAccessibilityService instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int stableDashboardReads;
    private boolean pollScheduled;
    private boolean homeActionRequested;

    private final Runnable dashboardPoll = () -> {
        pollScheduled = false;
        if (!isWaitingForWynHome() || homeActionRequested) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            stableDashboardReads = 0;
            scheduleDashboardPoll(POLL_INTERVAL_MS);
            return;
        }

        boolean wynForeground = root.getPackageName() != null
                && WYN_PACKAGE.contentEquals(root.getPackageName());
        int markerMask = wynForeground ? findDashboardMarkers(root, 0, new int[]{0}) : 0;
        root.recycle();

        int markerCount = Integer.bitCount(markerMask);
        if (!wynForeground || markerCount < REQUIRED_MARKERS) {
            stableDashboardReads = 0;
            Log.d(TAG, "WYN dashboard not ready; foreground=" + wynForeground
                    + "; markerMask=" + markerMask + "; markerCount=" + markerCount);
            scheduleDashboardPoll(POLL_INTERVAL_MS);
            return;
        }

        stableDashboardReads++;
        Log.i(TAG, "WYN dashboard candidate markerMask=" + markerMask
                + "; stableRead=" + stableDashboardReads + "/" + REQUIRED_STABLE_READS);
        if (stableDashboardReads < REQUIRED_STABLE_READS) {
            scheduleDashboardPoll(POLL_INTERVAL_MS);
            return;
        }

        homeActionRequested = true;
        Log.i(TAG, "WYN_MAIN_SCREEN_CONFIRMED markers=" + markerMask
                + "; sending Home immediately");
        sendHomeAndKeepWynAlive();
    };

    @Override public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "WYN dashboard observer connected");
        if (isWaitingForWynHome()) scheduleDashboardPoll(100L);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        super.onAccessibilityEvent(event);
        if (event == null || event.getPackageName() == null
                || !WYN_PACKAGE.contentEquals(event.getPackageName())
                || !isWaitingForWynHome()) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return;
        stableDashboardReads = 0;
        scheduleDashboardPoll(150L);
    }

    private boolean isWaitingForWynHome() {
        return getSharedPreferences("wyn_auto_start", MODE_PRIVATE)
                .getBoolean("enabled", true)
                && getSharedPreferences("wyn_auto_start", MODE_PRIVATE)
                .getBoolean("waiting_for_home_screen", false)
                && "WYN_LOADING".equals(getSharedPreferences("media_autoplay", MODE_PRIVATE)
                .getString("automation_owner", "IDLE"));
    }

    private void scheduleDashboardPoll(long delayMs) {
        if (pollScheduled || homeActionRequested || !isWaitingForWynHome()) return;
        pollScheduled = true;
        main.postDelayed(dashboardPoll, Math.max(50L, delayMs));
    }

    // Marker bits: 1=Độ dốc, 2=Độ nghiêng, 4=Cân bằng.
    // Flutter may expose visible labels through text or contentDescription.
    private int findDashboardMarkers(AccessibilityNodeInfo node, int depth, int[] visits) {
        if (node == null || depth > MAX_NODE_DEPTH || visits[0]++ >= MAX_NODE_VISITS) {
            return 0;
        }
        int mask = markerFor(node.getText()) | markerFor(node.getContentDescription());
        for (int i = 0; i < node.getChildCount() && visits[0] < MAX_NODE_VISITS; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                mask |= findDashboardMarkers(child, depth + 1, visits);
                child.recycle();
                if (mask == 7) break;
            }
        }
        return mask;
    }

    private static int markerFor(CharSequence value) {
        if (value == null || value.length() == 0) return 0;
        String normalized = Normalizer.normalize(value.toString().toLowerCase(Locale.ROOT),
                Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replace('đ', 'd');
        int mask = 0;
        if (normalized.contains("do doc")) mask |= 1;
        if (normalized.contains("do nghieng")) mask |= 2;
        if (normalized.contains("can bang")) mask |= 4;
        return mask;
    }

    private void sendHomeAndKeepWynAlive() {
        if (performGlobalAction(GLOBAL_ACTION_HOME)) {
            finishWynFlow(true, "accessibility_global_home");
            return;
        }
        new Thread(() -> {
            RootShellSession shell = new RootShellSession();
            boolean sent = false;
            try {
                shell.run(5, "input keyevent 3");
                sent = true;
            } catch (Throwable error) {
                Log.e(TAG, "WYN Home root fallback failed", error);
            } finally {
                shell.destroy();
            }
            final boolean homeSent = sent;
            main.post(() -> finishWynFlow(homeSent, "root_home_fallback"));
        }, "CarAsistant-WYN-Home").start();
    }

    private void finishWynFlow(boolean homeSent, String method) {
        main.removeCallbacks(dashboardPoll);
        pollScheduled = false;
        stableDashboardReads = 0;
        homeActionRequested = false;
        if (homeSent) {
            long now = System.currentTimeMillis();
            getSharedPreferences("wyn_auto_start", MODE_PRIVATE).edit()
                    .putBoolean("waiting_for_home_screen", false)
                    .putBoolean("background_after_load", true)
                    .putLong("main_screen_confirmed_at", now)
                    .putLong("backgrounded_at", now)
                    .commit();
            getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                    .putString("automation_owner", "WYN_BACKGROUND").commit();
            Log.i(TAG, "WYN_HOME_SENT after dashboard confirmation; method=" + method
                    + "; WYN task retained in background");
        } else {
            Log.e(TAG, "WYN_HOME_FAILED after dashboard confirmation; retrying Home");
            homeActionRequested = true;
            main.postDelayed(this::sendHomeAndKeepWynAlive, 1000L);
        }
    }

    @Override public void onInterrupt() { super.onInterrupt(); }

    @Override public void onDestroy() {
        main.removeCallbacks(dashboardPoll);
        pollScheduled = false;
        if (instance == this) instance = null;
        super.onDestroy();
    }
}