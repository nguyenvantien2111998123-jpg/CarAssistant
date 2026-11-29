package com.carassistant.mediaimlang;

import android.content.ComponentName;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Observes third-party MediaSessions using Android's session and controller callbacks.
 * A paused session with metadata is still a real media app session and retains priority
 * over the silent fallback. No timer-based polling is used.
 */
public final class MediaSessionWatcherService extends NotificationListenerService {
    private static final String TAG = "MediaImLangWatcher";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<MediaSession.Token, MediaController> controllers = new HashMap<>();
    private final Map<MediaSession.Token, MediaController.Callback> callbacks = new HashMap<>();

    private MediaSessionManager manager;
    private MediaSessionManager.OnActiveSessionsChangedListener sessionsChangedListener;
    private boolean lastExternalSessionPresent;
    private boolean listenerRegistered;

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        manager = getSystemService(MediaSessionManager.class);
        if (manager == null) {
            Log.e(TAG, "MediaSessionManager unavailable; automatic fallback monitoring disabled");
            SilentMediaBrowserService.onSessionAccessLost();
            return;
        }

        sessionsChangedListener = sessions -> handler.post(() -> updateObservedSessions(sessions));
        try {
            manager.addOnActiveSessionsChangedListener(
                    sessionsChangedListener,
                    new ComponentName(this, MediaSessionWatcherService.class),
                    handler);
            listenerRegistered = true;
            refreshActiveSessions();
            SilentMediaBrowserService.onSessionAccessReady();
            Log.i(TAG, "Notification listener connected; callback-based MediaSession monitoring started");
        } catch (SecurityException | RuntimeException error) {
            Log.e(TAG, "Unable to register active MediaSession listener", error);
            unregisterSessionObservers();
            SilentMediaBrowserService.onSessionAccessLost();
        }
    }

    private void refreshActiveSessions() {
        if (manager == null) return;
        try {
            updateObservedSessions(manager.getActiveSessions(
                    new ComponentName(this, MediaSessionWatcherService.class)));
        } catch (SecurityException | RuntimeException error) {
            Log.e(TAG, "Unable to read active MediaSessions", error);
            publishExternalSessionState(false);
        }
    }

    private void updateObservedSessions(List<MediaController> activeSessions) {
        if (activeSessions == null) activeSessions = new ArrayList<>();

        Set<MediaSession.Token> activeTokens = new HashSet<>();
        for (MediaController controller : activeSessions) {
            if (controller == null || isOwnOrSystemSession(controller.getPackageName())) continue;

            MediaSession.Token token = controller.getSessionToken();
            activeTokens.add(token);
            if (callbacks.containsKey(token)) {
                controllers.put(token, controller);
                continue;
            }

            MediaController.Callback callback = new MediaController.Callback() {
                @Override public void onPlaybackStateChanged(PlaybackState state) {
                    handler.post(MediaSessionWatcherService.this::evaluateExternalSessions);
                }

                @Override public void onMetadataChanged(MediaMetadata metadata) {
                    handler.post(MediaSessionWatcherService.this::evaluateExternalSessions);
                }

                @Override public void onSessionDestroyed() {
                    handler.post(MediaSessionWatcherService.this::refreshActiveSessions);
                }
            };
            try {
                controller.registerCallback(callback, handler);
                controllers.put(token, controller);
                callbacks.put(token, callback);
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to observe MediaSession from " + controller.getPackageName(), error);
            }
        }

        List<MediaSession.Token> removed = new ArrayList<>();
        for (MediaSession.Token token : callbacks.keySet()) {
            if (!activeTokens.contains(token)) removed.add(token);
        }
        for (MediaSession.Token token : removed) {
            MediaController controller = controllers.remove(token);
            MediaController.Callback callback = callbacks.remove(token);
            if (controller != null && callback != null) {
                try { controller.unregisterCallback(callback); }
                catch (RuntimeException error) {
                    Log.w(TAG, "Unable to unregister stale MediaSession callback", error);
                }
            }
        }
        evaluateExternalSessions();
    }

    private void evaluateExternalSessions() {
        boolean externalPresent = false;
        for (MediaController controller : controllers.values()) {
            try {
                PlaybackState state = controller.getPlaybackState();
                if (state == null) continue;
                int playback = state.getState();
                boolean liveState = playback == PlaybackState.STATE_PLAYING
                        || playback == PlaybackState.STATE_PAUSED
                        || playback == PlaybackState.STATE_BUFFERING
                        || playback == PlaybackState.STATE_CONNECTING
                        || playback == PlaybackState.STATE_FAST_FORWARDING
                        || playback == PlaybackState.STATE_REWINDING;
                MediaMetadata metadata = controller.getMetadata();
                boolean hasMediaData = metadata != null
                        && (metadata.containsKey(MediaMetadata.METADATA_KEY_TITLE)
                        || metadata.containsKey(MediaMetadata.METADATA_KEY_ARTIST)
                        || metadata.containsKey(MediaMetadata.METADATA_KEY_MEDIA_ID));
                if (liveState && hasMediaData) {
                    externalPresent = true;
                    break;
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to read observed MediaSession state", error);
            }
        }
        publishExternalSessionState(externalPresent);
    }

    private void publishExternalSessionState(boolean present) {
        if (present == lastExternalSessionPresent) return;
        lastExternalSessionPresent = present;
        Log.i(TAG, "External media session present=" + present);
        SilentMediaBrowserService.setExternalMediaSessionPresent(present);
    }

    private boolean isOwnOrSystemSession(String packageName) {
        return getPackageName().equals(packageName)
                || "com.carassistant.v10".equals(packageName)
                || "com.google.android.projection.gearhead".equals(packageName);
    }

    private void unregisterSessionObservers() {
        if (manager != null && listenerRegistered && sessionsChangedListener != null) {
            try { manager.removeOnActiveSessionsChangedListener(sessionsChangedListener); }
            catch (RuntimeException error) {
                Log.w(TAG, "Unable to remove active-session listener", error);
            }
        }
        listenerRegistered = false;
        sessionsChangedListener = null;
        for (Map.Entry<MediaSession.Token, MediaController.Callback> entry
                : new ArrayList<>(callbacks.entrySet())) {
            MediaController controller = controllers.get(entry.getKey());
            if (controller != null) {
                try { controller.unregisterCallback(entry.getValue()); }
                catch (RuntimeException error) {
                    Log.w(TAG, "Unable to unregister MediaSession callback", error);
                }
            }
        }
        callbacks.clear();
        controllers.clear();
    }

    @Override public void onListenerDisconnected() {
        handler.removeCallbacksAndMessages(null);
        unregisterSessionObservers();
        lastExternalSessionPresent = false;
        SilentMediaBrowserService.onSessionAccessLost();
        super.onListenerDisconnected();
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        // Notification churn is intentionally ignored; MediaSession callbacks are authoritative.
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        unregisterSessionObservers();
        super.onDestroy();
    }
}
