package com.carassistant.mediaimlang;

import android.content.ComponentName;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.List;

/**
 * Observes real third-party media sessions. A paused session with metadata is still
 * a real media app session and must retain priority over the silent fallback.
 */
public final class MediaSessionWatcherService extends NotificationListenerService {
    private static final String TAG = "MediaImLangWatcher";
    private MediaSessionManager manager;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean lastExternalSessionPresent;
    private long noExternalSessionSince;
    private static final long POLL_INTERVAL_MS = 750L;
    private static final long ABSENCE_CONFIRM_MS = 5000L;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            boolean externalSessionPresent = false;
            boolean inspectionSucceeded = false;
            try {
                List<MediaController> sessions = manager.getActiveSessions(
                        new ComponentName(MediaSessionWatcherService.this, MediaSessionWatcherService.class));
                inspectionSucceeded = true;
                for (MediaController controller : sessions) {
                    if (getPackageName().equals(controller.getPackageName())
                            || "com.carassistant.v10".equals(controller.getPackageName())
                            || "com.google.android.projection.gearhead".equals(controller.getPackageName())) continue;
                    PlaybackState state = controller.getPlaybackState();
                    if (state == null) continue;
                    int playback = state.getState();
                    // PLAYING/BUFFERING/CONNECTING must win even while metadata is
                    // temporarily empty during checkpoint restore. PAUSED sessions
                    // still require metadata so stale empty sessions do not block fallback.
                    boolean activelyPlaying = playback == PlaybackState.STATE_PLAYING
                            || playback == PlaybackState.STATE_BUFFERING
                            || playback == PlaybackState.STATE_CONNECTING
                            || playback == PlaybackState.STATE_FAST_FORWARDING
                            || playback == PlaybackState.STATE_REWINDING;
                    MediaMetadata metadata = controller.getMetadata();
                    boolean hasMediaData = metadata != null
                            && (metadata.containsKey(MediaMetadata.METADATA_KEY_TITLE)
                            || metadata.containsKey(MediaMetadata.METADATA_KEY_ARTIST)
                            || metadata.containsKey(MediaMetadata.METADATA_KEY_MEDIA_ID)
                            || metadata.containsKey(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
                    boolean pausedWithMediaData = playback == PlaybackState.STATE_PAUSED && hasMediaData;
                    if (activelyPlaying || pausedWithMediaData) {
                        externalSessionPresent = true;
                        break;
                    }
                }
            } catch (SecurityException error) {
                Log.w(TAG, "Notification access is not granted; cannot inspect other media sessions", error);
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to inspect active media sessions", error);
            }

            // A failed query is unknown, not proof that no real media exists.
            // Never release priority on SecurityException/temporary system-server errors.
            if (inspectionSucceeded && externalSessionPresent) {
                noExternalSessionSince = 0L;
                if (!lastExternalSessionPresent) {
                    lastExternalSessionPresent = true;
                    Log.i(TAG, "External media session detected; immediately taking priority");
                    SilentMediaBrowserService.setExternalMediaSessionPresent(true);
                }
            } else if (inspectionSucceeded) {
                if (noExternalSessionSince == 0L) noExternalSessionSince = android.os.SystemClock.elapsedRealtime();
                long absentFor = android.os.SystemClock.elapsedRealtime() - noExternalSessionSince;
                if (lastExternalSessionPresent && absentFor >= ABSENCE_CONFIRM_MS) {
                    lastExternalSessionPresent = false;
                    Log.i(TAG, "External media session absent continuously for " + absentFor + "ms");
                    SilentMediaBrowserService.setExternalMediaSessionPresent(false);
                }
            }
            handler.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        manager = getSystemService(MediaSessionManager.class);
        lastExternalSessionPresent = false;
        noExternalSessionSince = 0L;
        handler.removeCallbacks(poll);
        // Inspect existing real sessions before allowing the silent fallback to start.
        poll.run();
        SilentMediaBrowserService.onSessionAccessReady();
        Log.i(TAG, "Notification listener connected; external MediaSession monitoring started");
    }

    @Override public void onListenerDisconnected() {
        handler.removeCallbacks(poll);
        lastExternalSessionPresent = false;
        noExternalSessionSince = 0L;
        SilentMediaBrowserService.onSessionAccessLost();
        super.onListenerDisconnected();
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        // Session state, not notification churn, is the source of truth.
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(poll);
        super.onDestroy();
    }
}
