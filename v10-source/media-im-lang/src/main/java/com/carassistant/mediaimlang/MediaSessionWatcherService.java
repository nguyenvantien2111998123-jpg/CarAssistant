package com.carassistant.mediaimlang;

import android.content.ComponentName;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.HandlerThread;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.List;

/** Monitors third-party MediaSession state off the main thread. */
public final class MediaSessionWatcherService extends NotificationListenerService {
    private static final String TAG = "MediaImLangWatcher";
    private static final long POLL_INTERVAL_MS = 5000L;

    static final int STATE_UNKNOWN = 0;
    static final int STATE_ABSENT = 1;
    static final int STATE_PRESENT = 2;
    private static volatile int lastKnownState = STATE_UNKNOWN;

    private MediaSessionManager manager;
    private HandlerThread workerThread;
    private Handler worker;
    private MediaSessionManager.OnActiveSessionsChangedListener sessionsListener;
    private int lastReportedState = -1;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            scanSessions();
            Handler current = worker;
            if (current != null) current.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    static int getLastKnownState() { return lastKnownState; }

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        manager = getSystemService(MediaSessionManager.class);
        startWorker();
        lastReportedState = -1;
        if (manager == null || worker == null) {
            reportState(STATE_UNKNOWN);
            Log.w(TAG, "MediaSessionManager unavailable; auto-play remains gated");
            return;
        }

        sessionsListener = controllers -> {
            Handler current = worker;
            if (current != null) current.post(this::scanSessions);
        };
        try {
            manager.addOnActiveSessionsChangedListener(
                    sessionsListener,
                    new ComponentName(this, MediaSessionWatcherService.class),
                    worker);
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to register active-session listener", error);
            reportState(STATE_UNKNOWN);
        }
        worker.removeCallbacks(poll);
        worker.post(poll);
        Log.i(TAG, "MediaSession monitor running on worker thread");
    }

    private void startWorker() {
        stopWorker();
        workerThread = new HandlerThread("MediaImLangSessionMonitor");
        workerThread.start();
        worker = new Handler(workerThread.getLooper());
    }

    private void scanSessions() {
        MediaSessionManager currentManager = manager;
        if (currentManager == null) {
            reportState(STATE_UNKNOWN);
            return;
        }
        final int nextState;
        try {
            List<MediaController> sessions = currentManager.getActiveSessions(
                    new ComponentName(this, MediaSessionWatcherService.class));
            nextState = classifySessions(sessions);
        } catch (SecurityException error) {
            Log.w(TAG, "Notification access lost while querying MediaSessions", error);
            reportState(STATE_UNKNOWN);
            return;
        } catch (RuntimeException error) {
            Log.w(TAG, "MediaSession query failed; safe UNKNOWN state", error);
            reportState(STATE_UNKNOWN);
            return;
        }
        reportState(nextState);
    }

    private int classifySessions(List<MediaController> sessions) {
        if (sessions == null) return STATE_ABSENT;
        for (MediaController controller : sessions) {
            if (controller == null) continue;
            String packageName = controller.getPackageName();
            if (getPackageName().equals(packageName)
                    || "com.carassistant.v10".equals(packageName)
                    || "com.google.android.projection.gearhead".equals(packageName)) continue;
            try {
                PlaybackState playbackState = controller.getPlaybackState();
                if (playbackState == null) continue;
                int value = playbackState.getState();
                if (value == PlaybackState.STATE_PLAYING || value == PlaybackState.STATE_PAUSED) {
                    Log.d(TAG, "External media priority: package=" + packageName + ", state=" + value);
                    return STATE_PRESENT;
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to read a MediaSession; scan is UNKNOWN", error);
                return STATE_UNKNOWN;
            }
        }
        return STATE_ABSENT;
    }

    private void reportState(int state) {
        lastKnownState = state;
        if (state == lastReportedState) return;
        lastReportedState = state;
        Log.i(TAG, "External MediaSession state="
                + (state == STATE_PRESENT ? "PRESENT"
                : state == STATE_ABSENT ? "ABSENT" : "UNKNOWN"));
        SilentMediaBrowserService.setExternalMediaState(state);
    }

    @Override public void onListenerDisconnected() {
        reportState(STATE_UNKNOWN);
        stopWorker();
        manager = null;
        super.onListenerDisconnected();
        Log.w(TAG, "Notification listener disconnected; auto-play gated");
    }

    private void stopWorker() {
        Handler currentWorker = worker;
        MediaSessionManager currentManager = manager;
        if (currentWorker != null) currentWorker.removeCallbacksAndMessages(null);
        if (currentManager != null && sessionsListener != null) {
            try {
                currentManager.removeOnActiveSessionsChangedListener(sessionsListener);
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to unregister active-session listener", error);
            }
        }
        sessionsListener = null;
        worker = null;
        HandlerThread currentThread = workerThread;
        workerThread = null;
        if (currentThread != null) currentThread.quitSafely();
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        // Notification churn is not the source of truth; MediaSession state is.
    }

    @Override public void onDestroy() {
        reportState(STATE_UNKNOWN);
        stopWorker();
        manager = null;
        super.onDestroy();
    }
}