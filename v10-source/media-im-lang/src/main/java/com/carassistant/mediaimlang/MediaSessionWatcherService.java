package com.carassistant.mediaimlang;

import android.content.ComponentName;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.HandlerThread;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Monitors third-party MediaSession state off the main thread. */
public final class MediaSessionWatcherService extends NotificationListenerService {
    private static final String TAG = "MediaImLangWatcher";
    private static final long POLL_INTERVAL_MS = 5000L;

    static final int STATE_UNKNOWN = 0;
    static final int STATE_ABSENT = 1;
    static final int STATE_PRESENT = 2;
    private static volatile int lastKnownState = STATE_UNKNOWN;

    private volatile MediaSessionManager manager;
    private HandlerThread workerThread;
    private volatile Handler worker;
    private MediaSessionManager.OnActiveSessionsChangedListener sessionsListener;
    private final Map<MediaSession.Token, ControllerRegistration> controllerCallbacks = new java.util.HashMap<>();
    private volatile int lastReportedState = -1;

    private static final class ControllerRegistration {
        final MediaController controller;
        final MediaController.Callback callback;

        ControllerRegistration(MediaController controller, MediaController.Callback callback) {
            this.controller = controller;
            this.callback = callback;
        }
    }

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
            Log.w(TAG, "Unable to register active-session listener; polling remains enabled", error);
            reportState(STATE_UNKNOWN);
        }
        worker.removeCallbacks(poll);
        worker.post(poll);
        Log.i(TAG, "MediaSession monitor running on worker thread with callbacks and polling fallback");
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
        final List<MediaController> sessions;
        try {
            sessions = currentManager.getActiveSessions(
                    new ComponentName(this, MediaSessionWatcherService.class));
        } catch (SecurityException error) {
            Log.w(TAG, "Notification access lost while querying MediaSessions", error);
            reportState(STATE_UNKNOWN);
            return;
        } catch (RuntimeException error) {
            Log.w(TAG, "MediaSession query failed; safe UNKNOWN state", error);
            reportState(STATE_UNKNOWN);
            return;
        }

        updateControllerCallbacks(sessions);
        reportState(classifySessions(sessions));
    }

    private void updateControllerCallbacks(List<MediaController> sessions) {
        Set<MediaSession.Token> currentTokens = new HashSet<>();
        synchronized (controllerCallbacks) {
            if (sessions != null) {
                for (MediaController controller : sessions) {
                    if (controller == null) continue;
                    try {
                        if (isInternalSession(controller)) continue;
                        MediaSession.Token token = controller.getSessionToken();
                        if (token == null) continue;
                        currentTokens.add(token);
                        if (controllerCallbacks.containsKey(token)) continue;

                        MediaController.Callback callback = new MediaController.Callback() {
                            @Override public void onPlaybackStateChanged(PlaybackState state) {
                                Handler current = worker;
                                if (current != null) current.post(MediaSessionWatcherService.this::scanSessions);
                            }

                            @Override public void onSessionDestroyed() {
                                Handler current = worker;
                                if (current != null) current.post(MediaSessionWatcherService.this::scanSessions);
                            }
                        };
                        controller.registerCallback(callback, worker);
                        controllerCallbacks.put(token, new ControllerRegistration(controller, callback));
                    } catch (RuntimeException error) {
                        Log.w(TAG, "Unable to register/read one MediaController; polling fallback remains active", error);
                    }
                }
            }

            java.util.Iterator<Map.Entry<MediaSession.Token, ControllerRegistration>> iterator =
                    controllerCallbacks.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<MediaSession.Token, ControllerRegistration> entry = iterator.next();
                if (!currentTokens.contains(entry.getKey())) {
                    unregister(entry.getValue());
                    iterator.remove();
                }
            }
        }
    }

    private void unregister(ControllerRegistration registration) {
        try {
            registration.controller.unregisterCallback(registration.callback);
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to unregister MediaController callback", error);
        }
    }

    private boolean isInternalSession(MediaController controller) {
        String packageName = controller.getPackageName();
        return getPackageName().equals(packageName)
                || "com.carassistant.v10".equals(packageName)
                || "com.google.android.projection.gearhead".equals(packageName);
    }

    private int classifySessions(List<MediaController> sessions) {
        if (sessions == null) return STATE_ABSENT;
        for (MediaController controller : sessions) {
            if (controller == null) continue;
            try {
                if (isInternalSession(controller)) continue;
                PlaybackState playbackState = controller.getPlaybackState();
                if (playbackState == null) continue;
                int value = playbackState.getState();
                // Buffering/connecting are treated as a short transition lock so the
                // silent player cannot restart while a real app is beginning playback.
                boolean requiresPriority = value == PlaybackState.STATE_PLAYING
                        || value == PlaybackState.STATE_PAUSED
                        || value == PlaybackState.STATE_BUFFERING
                        || value == PlaybackState.STATE_CONNECTING
                        || value == PlaybackState.STATE_FAST_FORWARDING
                        || value == PlaybackState.STATE_REWINDING;
                if (requiresPriority) {
                    Log.d(TAG, "External media priority: package=" + controller.getPackageName()
                            + ", state=" + value);
                    return STATE_PRESENT;
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to read a MediaSession; scan is UNKNOWN", error);
                return STATE_UNKNOWN;
            }
        }
        return STATE_ABSENT;
    }

    private synchronized void reportState(int state) {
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
        synchronized (controllerCallbacks) {
            for (ControllerRegistration registration : controllerCallbacks.values()) {
                unregister(registration);
            }
            controllerCallbacks.clear();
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