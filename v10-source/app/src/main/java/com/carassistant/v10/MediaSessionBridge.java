package com.carassistant.v10;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reads the active phone media session so the CarAsistant dashboard can mirror
 * the currently playing app and send transport commands to that session.
 * The user must explicitly grant Notification Access in Android settings.
 */
public final class MediaSessionBridge extends NotificationListenerService {
    private static final String TAG = "CarAssistantMedia";
    private static final String RESUME_PREFS = "carassistant_media_resume";
    private static final String LAST_PACKAGE = "last_media_package";
    // Silent Media remains a normal live MediaSession, but is never a checkpoint source.
    private static final String NON_RESTORABLE_MEDIA_PACKAGE = "com.carassistant.mediaimlang";
    // A single rolling checkpoint: frequent durable writes keep abrupt-power-loss recovery close to real time.
    private static final long CHECKPOINT_INTERVAL_MS = 5_000L;
    private static final String CHECKPOINT_PACKAGE = "checkpoint_package";
    private static final String CHECKPOINT_TASK_COMPONENT = "checkpoint_task_component";
    private static final String CHECKPOINT_TITLE = "checkpoint_title";
    private static final String CHECKPOINT_ARTIST = "checkpoint_artist";
    private static final String CHECKPOINT_MEDIA_ID = "checkpoint_media_id";
    private static final String CHECKPOINT_MEDIA_URI = "checkpoint_media_uri";
    private static final String CHECKPOINT_DURATION = "checkpoint_duration";
    private static final String CHECKPOINT_POSITION = "checkpoint_position";
    private static final String CHECKPOINT_PLAYING = "checkpoint_playing";
    private static final String CHECKPOINT_UPDATED_AT = "checkpoint_updated_at";
    private static final String CHECKPOINT_SPEED = "checkpoint_speed";
    private static final String CHECKPOINT_ELAPSED_REALTIME = "checkpoint_elapsed_realtime";
    private static final String GEARHEAD_PACKAGE = "com.google.android.projection.gearhead";
    private static final String AA_TRIGGER_PREF = "last_aa_notification_restore";
    private static final String AA_TRIGGER_ELAPSED_PREF = "last_aa_notification_restore_elapsed";
    private static final String AA_CONNECTED_PREF = "aa_connected";
    private static final String AA_NOTIFICATION_ID_PREF = "aa_notification_id";
    private static final String AA_NOTIFICATION_TAG_PREF = "aa_notification_tag";
    private static final long AA_TRIGGER_COOLDOWN_MS = 90000L;
    public static final String ACTION_VOICE_ASSISTANT =
            "com.carassistant.v10.MEDIA_VOICE_ASSISTANT";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    // Durable checkpoint I/O must never block the main thread used by AA/media callbacks.
    private static final ExecutorService CHECKPOINT_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "CarAsistant-MediaCheckpoint");
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicBoolean CHECKPOINT_SAVE_QUEUED = new AtomicBoolean(false);

    private static volatile Snapshot snapshot = Snapshot.empty();
    private static volatile MediaSessionBridge instance;

    public static void onWynWarningChanged() {
        MediaSessionBridge service = instance;
        final long queuedAt = SystemClock.elapsedRealtime();
        if (service != null) MAIN.post(() -> {
            Log.i(TAG, "WYN artwork update dequeuedMs=" + (SystemClock.elapsedRealtime() - queuedAt));
            service.updateMirrorSession(snapshot);
        });
    }

    public static void onWynDisplaySettingsChanged() {
        MediaSessionBridge service = instance;
        if (service != null) MAIN.post(() -> service.updateMirrorSession(snapshot));
    }

    private int getWynMediaOverlayPercent() {
        return Math.max(20, Math.min(80, getSharedPreferences(
                "wyn_display_settings", Context.MODE_PRIVATE).getInt("media_overlay_percent", 52)));
    }

    private int getWynMediaOverlayXPercent() {
        return Math.max(0, Math.min(100, getSharedPreferences(
                "wyn_display_settings", Context.MODE_PRIVATE).getInt("media_overlay_x_percent", 50)));
    }

    private int getWynMediaOverlayYPercent() {
        return Math.max(0, Math.min(100, getSharedPreferences(
                "wyn_display_settings", Context.MODE_PRIVATE).getInt("media_overlay_y_percent", 50)));
    }
    private static volatile MediaController activeController;
    private static volatile MediaController checkpointController;
    private static volatile long lastCheckpointPosition;
    private static volatile long lastCheckpointDuration;
    private MediaSession mirrorSession;
    // Cache expensive composed artwork and avoid republishing unchanged metadata.
    private String lastMirrorMetadataKey;
    private String lastMirrorPlaybackKey;
    private String lastMirrorArtworkKey;
    private Bitmap lastMirrorArtwork;
    private SteeringWheelMediaKeyHandler steeringKeyHandler;
    private MediaSessionManager manager;
    private MediaSessionManager.OnActiveSessionsChangedListener sessionsListener;
    private MediaController.Callback controllerCallback;
    private final Runnable checkpointTask = new Runnable() {
        @Override public void run() {
            requestCheckpointSave();
            if (manager != null) MAIN.postDelayed(this, CHECKPOINT_INTERVAL_MS);
        }
    };

    // Session state can change without an active-session-list callback (for example,
    // YouTube starts playing while Silent Media remains published). Poll the manager
    // briefly so the mirror switches to the newly playing source without AA Home/reopen.
    private final Runnable activeSessionRefreshTask = new Runnable() {
        @Override public void run() {
            if (manager == null) return;
            refreshFromManager();
            MAIN.postDelayed(this, 5000L);
        }
    };

    public interface Listener {
        void onMediaChanged(Snapshot snapshot);
    }

    public static final class Snapshot {
        public final String title;
        public final String artist;
        public final String packageName;
        public final Bitmap artwork;
        public final boolean playing;
        public final long duration;
        public final long position;

        private Snapshot(String title, String artist, String packageName, Bitmap artwork,
                         boolean playing, long duration, long position) {
            this.title = title;
            this.artist = artist;
            this.packageName = packageName;
            this.artwork = artwork;
            this.playing = playing;
            this.duration = duration;
            this.position = position;
        }

        static Snapshot empty() {
            return new Snapshot("", "", "", null, false, 0L, 0L);
        }
    }

    public static void addListener(Listener listener) {
        if (listener == null) return;
        LISTENERS.addIfAbsent(listener);
        MAIN.post(() -> listener.onMediaChanged(snapshot));
    }

    public static void removeListener(Listener listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    public static Snapshot getSnapshot() {
        return snapshot;
    }

    /** Coalesce checkpoint requests and perform synchronous preference I/O off the main thread. */
    private void requestCheckpointSave() {
        if (!CHECKPOINT_SAVE_QUEUED.compareAndSet(false, true)) return;
        CHECKPOINT_EXECUTOR.execute(() -> {
            try {
                requestCheckpointSave();
            } finally {
                CHECKPOINT_SAVE_QUEUED.set(false);
            }
        });
    }

    /**
     * Persist one rolling media checkpoint every five seconds. The same preference keys
     * are overwritten on each run, so only the newest checkpoint is retained.
     */
    private void saveCurrentCheckpoint() {
        MediaController controller = activeController;
        if (controller == null) return; // Keep the last valid checkpoint if the player disappears.
        try {
            MediaMetadata metadata = controller.getMetadata();
            PlaybackState state = controller.getPlaybackState();
            String packageName = controller.getPackageName();
            if (NON_RESTORABLE_MEDIA_PACKAGE.equals(packageName)) {
                Log.d(TAG, "Media Im Lang remains a live media session; skipping restore checkpoint");
                return;
            }
            String savedPackage = getCheckpointPackage(this);
            boolean sameSavedSource = TextUtils.isEmpty(savedPackage)
                    || savedPackage.equals(packageName);
            boolean hasCurrentPlaybackState = state != null
                    && state.getState() != PlaybackState.STATE_NONE
                    && state.getState() != PlaybackState.STATE_STOPPED;
            // During listener rebind/reboot, an unrelated idle session can be selected
            // temporarily while the checkpointed app is still publishing its session.
            // Keep the durable source checkpoint until that app returns or another app
            // actually becomes the active playing source.
            if (!sameSavedSource && !hasCurrentPlaybackState) {
                Log.d(TAG, "Keeping checkpoint for " + savedPackage
                        + "; ignoring transient session " + packageName);
                return;
            }
            String title = metadata == null ? "" :
                    metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = metadata == null ? "" :
                    metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(artist) && metadata != null) {
                artist = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            }
            String mediaId = metadata == null ? "" :
                    safeMetadataString(metadata, MediaMetadata.METADATA_KEY_MEDIA_ID);
            String mediaUri = metadata == null ? "" :
                    safeMetadataString(metadata, MediaMetadata.METADATA_KEY_MEDIA_URI);
            // Do not replace a valid rolling checkpoint with a transient empty session.
            if (TextUtils.isEmpty(title) && TextUtils.isEmpty(mediaId)
                    && TextUtils.isEmpty(mediaUri)) {
                Log.d(TAG, "Keeping last complete checkpoint; current session has no media identity");
                return;
            }
            long duration = metadata == null ? 0L :
                    Math.max(0L, metadata.getLong(MediaMetadata.METADATA_KEY_DURATION));
            long position = state == null ? 0L : Math.max(0L, state.getPosition());
            if (state != null && state.getState() == PlaybackState.STATE_PLAYING
                    && state.getPlaybackSpeed() > 0f && state.getLastPositionUpdateTime() > 0L) {
                long stateAge = Math.max(0L, android.os.SystemClock.elapsedRealtime()
                        - state.getLastPositionUpdateTime());
                position += (long) (stateAge * state.getPlaybackSpeed());
            }
            lastCheckpointPosition = position;
            lastCheckpointDuration = duration;
            ComponentName projectedTask = V10SessionStore.getTarget(this);
            String taskComponent = projectedTask != null
                    && packageName.equals(projectedTask.getPackageName())
                    ? projectedTask.flattenToString() : "";
            if (TextUtils.isEmpty(taskComponent)) {
                try {
                    Intent launchIntent = getPackageManager().getLaunchIntentForPackage(packageName);
                    if (launchIntent != null && launchIntent.getComponent() != null) {
                        taskComponent = launchIntent.getComponent().flattenToString();
                    }
                } catch (RuntimeException ignored) { }
            }
            boolean playing = state != null
                    && state.getState() == PlaybackState.STATE_PLAYING;
            float speed = playing && state != null ? state.getPlaybackSpeed() : 0f;
            // commit() makes this five-second rolling checkpoint durable before the next interval.
            getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE).edit()
                    .putString(LAST_PACKAGE, packageName)
                    .putString(CHECKPOINT_PACKAGE, packageName)
                    .putString(CHECKPOINT_TASK_COMPONENT, taskComponent)
                    .putString(CHECKPOINT_TITLE, title == null ? "" : title)
                    .putString(CHECKPOINT_ARTIST, artist == null ? "" : artist)
                    .putString(CHECKPOINT_MEDIA_ID, mediaId)
                    .putString(CHECKPOINT_MEDIA_URI, mediaUri)
                    .putLong(CHECKPOINT_DURATION, duration)
                    .putLong(CHECKPOINT_POSITION, position)
                    .putBoolean(CHECKPOINT_PLAYING, playing)
                    .putFloat(CHECKPOINT_SPEED, speed)
                    .putLong(CHECKPOINT_ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime())
                    .putLong(CHECKPOINT_UPDATED_AT, System.currentTimeMillis())
                    .commit();
            Log.d(TAG, "Saved rolling checkpoint for " + packageName
                    + " at " + position + "ms; playing=" + playing);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not save media checkpoint", error);
        }
    }

    /** Package of the last media app with a published session, persisted across AA reconnects. */
    public static String getLastKnownPackage(Context context) {
        if (context == null) return null;
        String value = context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
                .getString(LAST_PACKAGE, null);
        return TextUtils.isEmpty(value) || NON_RESTORABLE_MEDIA_PACKAGE.equals(value) ? null : value;
    }

    /** Exact app Activity previously projected by V10, when it belongs to the saved media package. */
    public static ComponentName getCheckpointTaskComponent(Context context) {
        if (context == null) return null;
        String value = context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
                .getString(CHECKPOINT_TASK_COMPONENT, null);
        if (TextUtils.isEmpty(value)) return null;
        ComponentName component = ComponentName.unflattenFromString(value);
        return component;
    }

    /** Stable content identifier supplied by the source MediaSession, when available. */
    public static String getCheckpointMediaId(Context context) {
        if (context == null) return null;
        String value = context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
                .getString(CHECKPOINT_MEDIA_ID, null);
        return TextUtils.isEmpty(value) ? null : value;
    }

    /** Deep link supplied by the source MediaSession, when available. */
    public static String getCheckpointMediaUri(Context context) {
        if (context == null) return null;
        String value = context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
                .getString(CHECKPOINT_MEDIA_URI, null);
        return TextUtils.isEmpty(value) ? null : value;
    }

    public static String getCheckpointTitle(Context context) {
        if (context == null) return null;
        String value = context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
                .getString(CHECKPOINT_TITLE, null);
        return TextUtils.isEmpty(value) ? null : value;
    }

    public static String getCheckpointArtist(Context context) {
        if (context == null) return null;
        String value = context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
                .getString(CHECKPOINT_ARTIST, null);
        return TextUtils.isEmpty(value) ? null : value;
    }

    private static String safeMetadataString(MediaMetadata metadata, String key) {
        try {
            String value = metadata.getString(key);
            return value == null ? "" : value;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    /** Package associated with the newest complete checkpoint. */
    public static String getCheckpointPackage(Context context) {
        if (context == null) return null;
        String value = context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
                .getString(CHECKPOINT_PACKAGE, null);
        return TextUtils.isEmpty(value) || NON_RESTORABLE_MEDIA_PACKAGE.equals(value) ? null : value;
    }

    /**
     * Reconstruct the checkpoint position after abrupt power loss. Since the player
     * stops when the phone loses power, extrapolation is capped to one checkpoint
     * interval; time spent with the phone powered off must never advance the track.
     */
    private static long getAdjustedCheckpointPosition(Context context) {
        android.content.SharedPreferences prefs =
                context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE);
        long position = Math.max(0L, prefs.getLong(CHECKPOINT_POSITION, 0L));
        long duration = Math.max(0L, prefs.getLong(CHECKPOINT_DURATION, 0L));
        boolean wasPlaying = prefs.getBoolean(CHECKPOINT_PLAYING, false);
        long savedElapsed = prefs.getLong(CHECKPOINT_ELAPSED_REALTIME, 0L);
        float speed = prefs.getFloat(CHECKPOINT_SPEED, 1f);
        long nowElapsed = android.os.SystemClock.elapsedRealtime();
        // elapsedRealtime resets on reboot. Only extrapolate within the same boot;
        // never count time when the car has been off and the phone had no power.
        if (wasPlaying && savedElapsed > 0L && nowElapsed >= savedElapsed && speed > 0f) {
            long elapsed = Math.min(nowElapsed - savedElapsed, CHECKPOINT_INTERVAL_MS);
            position += (long) (elapsed * speed);
        }
        return duration > 0L ? Math.min(position, duration) : position;
    }

    /**
     * A package match alone is insufficient: many players publish a session before
     * restoring the selected track. Wait until the saved item identity is visible so
     * the old seek position cannot be applied to a different song/video.
     */
    private static boolean matchesSavedMediaIdentity(
            android.content.SharedPreferences prefs, MediaMetadata current) {
        if (current == null) return false;
        String expectedId = prefs.getString(CHECKPOINT_MEDIA_ID, "");
        String expectedUri = prefs.getString(CHECKPOINT_MEDIA_URI, "");
        String expectedTitle = prefs.getString(CHECKPOINT_TITLE, "");
        String expectedArtist = prefs.getString(CHECKPOINT_ARTIST, "");
        String actualId = safeMetadataString(current, MediaMetadata.METADATA_KEY_MEDIA_ID);
        String actualUri = safeMetadataString(current, MediaMetadata.METADATA_KEY_MEDIA_URI);
        String actualTitle = safeMetadataString(current, MediaMetadata.METADATA_KEY_TITLE);
        String actualArtist = safeMetadataString(current, MediaMetadata.METADATA_KEY_ARTIST);
        boolean exactIdMatch = !TextUtils.isEmpty(expectedId)
                && !TextUtils.isEmpty(actualId) && expectedId.equals(actualId);
        if (exactIdMatch) return true;

        boolean exactUriMatch = !TextUtils.isEmpty(expectedUri)
                && !TextUtils.isEmpty(actualUri) && expectedUri.equals(actualUri);
        if (exactUriMatch) return true;

        // Some players (notably alternate YouTube clients) regenerate media IDs/URIs
        // when reopening the same item. Do not wait for the 15-second failure timeout
        // when the restored title and artist still identify the saved content.
        if (!TextUtils.isEmpty(expectedTitle)
                && !TextUtils.isEmpty(actualTitle)
                && expectedTitle.trim().equalsIgnoreCase(actualTitle.trim())) {
            boolean artistMatches = TextUtils.isEmpty(expectedArtist)
                    || (!TextUtils.isEmpty(actualArtist)
                    && expectedArtist.trim().equalsIgnoreCase(actualArtist.trim()));
            if (artistMatches) {
                if ((!TextUtils.isEmpty(expectedId) && !TextUtils.isEmpty(actualId))
                        || (!TextUtils.isEmpty(expectedUri) && !TextUtils.isEmpty(actualUri))) {
                    Log.i(TAG, "Checkpoint media matched by title/artist fallback; "
                            + "source regenerated media ID or URI");
                }
                return true;
            }
        }
        // An empty checkpoint identity must never match an arbitrary session.
        return false;
    }

    /** True only when the saved source package is publishing the exact saved media item. */
    public static boolean isCheckpointMediaReady(Context context, String expectedPackage) {
        if (context == null || TextUtils.isEmpty(expectedPackage)) return false;
        MediaController controller = checkpointController;
        if (controller == null || !expectedPackage.equals(controller.getPackageName())) {
            controller = activeController;
        }
        if (controller == null || !expectedPackage.equals(controller.getPackageName())) return false;
        android.content.SharedPreferences prefs =
                context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE);
        try {
            return matchesSavedMediaIdentity(prefs, controller.getMetadata());
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not verify checkpoint media identity", error);
            return false;
        }
    }

    /**
     * Apply the saved position and explicit autoplay preference to the matching player.
     * A command being accepted by MediaSession IPC is not proof that the player restored.
     * Return true only after the source session reports the requested state and position.
     */
    public static boolean applyCheckpoint(Context context, String expectedPackage, boolean autoplay) {
        if (context == null || TextUtils.isEmpty(expectedPackage)) return false;
        MediaController controller = checkpointController;
        if (controller == null || !expectedPackage.equals(controller.getPackageName())) {
            controller = activeController;
        }
        if (controller == null || !expectedPackage.equals(controller.getPackageName())) return false;
        try {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE);
            MediaMetadata currentMetadata = controller.getMetadata();
            if (!matchesSavedMediaIdentity(prefs, currentMetadata)) {
                Log.i(TAG, "Waiting for the exact checkpointed media item before seeking; source="
                        + expectedPackage);
                return false;
            }

            long position = getAdjustedCheckpointPosition(context);
            long duration = Math.max(0L, prefs.getLong(CHECKPOINT_DURATION, 0L));
            long targetPosition = duration > 0L ? Math.min(position, duration) : position;
            PlaybackState state = controller.getPlaybackState();
            boolean desiredStateReached = state != null && (autoplay
                    ? state.getState() == PlaybackState.STATE_PLAYING
                    : state.getState() == PlaybackState.STATE_PAUSED);
            long actualPosition = state == null ? -1L : state.getPosition();
            long positionTolerance = 8000L;
            boolean positionReached = actualPosition >= 0L
                    && Math.abs(actualPosition - targetPosition) <= positionTolerance;

            if (desiredStateReached && positionReached) {
                prefs.edit().remove("restore_command_package")
                        .remove("restore_command_identity")
                        .remove("restore_command_at").apply();
                Log.i(TAG, "Verified checkpoint state and position; autoplay=" + autoplay
                        + ", position=" + actualPosition);
                return true;
            }

            String identity = safeMetadataString(currentMetadata,
                    MediaMetadata.METADATA_KEY_MEDIA_ID);
            if (TextUtils.isEmpty(identity)) {
                identity = safeMetadataString(currentMetadata, MediaMetadata.METADATA_KEY_MEDIA_URI);
            }
            if (TextUtils.isEmpty(identity)) {
                identity = safeMetadataString(currentMetadata, MediaMetadata.METADATA_KEY_TITLE);
            }
            String previousPackage = prefs.getString("restore_command_package", "");
            String previousIdentity = prefs.getString("restore_command_identity", "");
            long previousCommandAt = prefs.getLong("restore_command_at", 0L);
            long now = android.os.SystemClock.elapsedRealtime();
            boolean identityChanged = !expectedPackage.equals(previousPackage)
                    || !identity.equals(previousIdentity);
            boolean retryCommand = identityChanged || previousCommandAt <= 0L
                    || now < previousCommandAt || now - previousCommandAt >= 2000L;
            if (retryCommand) {
                controller.getTransportControls().seekTo(targetPosition);
                if (autoplay) controller.getTransportControls().play();
                else controller.getTransportControls().pause();
                prefs.edit()
                        .putString("restore_command_package", expectedPackage)
                        .putString("restore_command_identity", identity)
                        .putLong("restore_command_at", now)
                        .apply();
                Log.i(TAG, "Sent checkpoint transport commands; awaiting source confirmation"
                        + ", autoplay=" + autoplay + ", position=" + targetPosition);
            }
            return false;
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not apply media checkpoint", error);
            return false;
        }
    }

    /**
     * True as soon as the exact checkpointed item reports the requested PLAY/PAUSE
     * state. WYN can start at this point while seek-position verification continues.
     */
    public static boolean isCheckpointPlaybackStateReached(
            Context context, String expectedPackage, boolean autoplay) {
        if (context == null || TextUtils.isEmpty(expectedPackage)
                ) return false;
        MediaController controller = checkpointController;
        if (controller == null || !expectedPackage.equals(controller.getPackageName())) {
            controller = activeController;
        }
        if (controller == null || !expectedPackage.equals(controller.getPackageName())) return false;
        try {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE);
            if (!matchesSavedMediaIdentity(prefs, controller.getMetadata())) return false;
            PlaybackState state = controller.getPlaybackState();
            if (state == null) return false;
            return autoplay
                    ? state.getState() == PlaybackState.STATE_PLAYING
                    : state.getState() == PlaybackState.STATE_PAUSED;
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not verify checkpoint playback state", error);
            return false;
        }
    }

    /**
     * Resume only the saved media app's session. Never send Play to an unrelated
     * player that happened to become active while Android Auto was reconnecting.
     */
    public static boolean resumePackage(String expectedPackage) {
        if (TextUtils.isEmpty(expectedPackage)) return false;
        MediaController controller = activeController;
        if (controller == null || !expectedPackage.equals(controller.getPackageName())) return false;
        PlaybackState state = controller.getPlaybackState();
        if (state != null && state.getState() == PlaybackState.STATE_PLAYING) return true;
        try {
            controller.getTransportControls().play();
            Log.i(TAG, "Requested resume for last media package " + expectedPackage);
            return true;
        } catch (RuntimeException error) {
            Log.w(TAG, "Last media session rejected Play", error);
            return false;
        }
    }

    public static boolean hasAccess(Context context) {
        String enabled = Settings.Secure.getString(
                context.getContentResolver(), "enabled_notification_listeners");
        if (TextUtils.isEmpty(enabled)) return false;
        String expected = new ComponentName(context, MediaSessionBridge.class).flattenToString();
        for (String item : enabled.split(":")) {
            ComponentName parsed = ComponentName.unflattenFromString(item);
            if (parsed != null && expected.equals(parsed.flattenToString())) return true;
        }
        return false;
    }

    public static void requestAccess(Context context) {
        try {
            Intent intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot open Notification Access settings", error);
        }
    }

    public static void play() {
        MediaController controller = activeController;
        if (controller == null) return;
        try {
            controller.getTransportControls().play();
        } catch (RuntimeException error) {
            Log.w(TAG, "Active media session rejected Play", error);
        }
    }

    public static void pause() {
        MediaController controller = activeController;
        if (controller == null) return;
        try {
            controller.getTransportControls().pause();
        } catch (RuntimeException error) {
            Log.w(TAG, "Active media session rejected Pause", error);
        }
    }

    public static void togglePlayPause() {
        MediaController controller = activeController;
        if (controller == null) return;
        PlaybackState state = controller.getPlaybackState();
        if (state != null && state.getState() == PlaybackState.STATE_PLAYING) {
            controller.getTransportControls().pause();
        } else {
            controller.getTransportControls().play();
        }
    }

    public static void skipNext() {
        MediaController controller = getSteeringController();
        logSteeringTarget("NEXT", controller);
        if (controller != null) {
            try {
                controller.getTransportControls().skipToNext();
            } catch (RuntimeException error) {
                Log.w(TAG, "Steering NEXT rejected by " + controller.getPackageName(), error);
            }
        }
    }

    public static void skipPrevious() {
        MediaController controller = getSteeringController();
        logSteeringTarget("PREVIOUS", controller);
        if (controller != null) {
            try {
                controller.getTransportControls().skipToPrevious();
            } catch (RuntimeException error) {
                Log.w(TAG, "Steering PREVIOUS rejected by " + controller.getPackageName(), error);
            }
        }
    }

    private static void logSteeringTarget(String action, MediaController controller) {
        if (controller == null) {
            Log.w(TAG, "STEERING " + action + " received by CarAsistant Media but no source session is active");
            return;
        }
        try {
            MediaMetadata metadata = controller.getMetadata();
            PlaybackState state = controller.getPlaybackState();
            String title = metadata == null ? "" :
                    metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
            Log.i(TAG, "STEERING " + action + " routed by CarAsistant Media"
                    + " source=" + controller.getPackageName()
                    + " title=" + (title == null ? "" : title)
                    + " playbackState=" + (state == null ? "null" : state.getState()));
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not inspect steering target for " + action, error);
        }
    }

    /**
     * Prefer a real content session for steering actions. If no real app or
     * checkpoint session exists, fall back to Media Im Lang's playable silent playlist.
     */
    /** Steering keys always target the currently selected ordinary media session. */
    private static MediaController getSteeringController() {
        return activeController;
    }

    /** Seek the active real media session to an absolute position in milliseconds. */
    public static void seekTo(long positionMs) {
        MediaController controller = getSteeringController();
        if (controller == null) return;
        long target = Math.max(0L, positionMs);
        MediaMetadata metadata = controller.getMetadata();
        long duration = metadata == null ? 0L
                : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
        if (duration > 0L) target = Math.min(target, duration);
        try {
            controller.getTransportControls().seekTo(target);
        } catch (RuntimeException error) {
            Log.w(TAG, "Active media session rejected seek request", error);
        }
    }

    /** Seek the active media session by a relative offset in milliseconds. */
    public static void seekBy(long offsetMs) {
        MediaController controller = getSteeringController();
        if (controller == null || offsetMs == 0L) return;
        PlaybackState state = controller.getPlaybackState();
        if (state == null) return;
        seekTo(Math.max(0L, state.getPosition() + offsetMs));
    }

    private void ensureMirrorSession() {
        if (mirrorSession != null) return;
        mirrorSession = new MediaSession(this, "CarAsistant Media Controller");
        mirrorSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        steeringKeyHandler = new SteeringWheelMediaKeyHandler(
                new SteeringWheelMediaKeyHandler.Actions() {
                    @Override public void onNext() { MediaSessionBridge.skipNext(); }
                    @Override public void onPrevious() { MediaSessionBridge.skipPrevious(); }
                    @Override public void onSeekForward() { MediaSessionBridge.seekBy(15000L); }
                    @Override public void onSeekBackward() { MediaSessionBridge.seekBy(-15000L); }
                    @Override public void onVoiceAssistant() {
                        // Double-NEXT is a CarAsistant assistant gesture, not a media
                        // transport command. It must remain available even during the brief
                        // gap where Silent Media or a source app has no selected controller.
                        Log.i(TAG, "STEERING double-NEXT -> CarAsistant voice assistant");
                        Intent intent = new Intent("com.carassistant.v10.STEERING_VOICE")
                                .setPackage(getPackageName());
                        sendBroadcast(intent);
                    }
                });
        mirrorSession.setCallback(new MediaSession.Callback() {
            @Override public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                if (steeringKeyHandler != null
                        && steeringKeyHandler.handle(mediaButtonIntent)) return true;
                return super.onMediaButtonEvent(mediaButtonIntent);
            }
            @Override public void onPlay() { MediaSessionBridge.play(); }
            @Override public void onPause() { MediaSessionBridge.pause(); }
            @Override public void onSkipToNext() {
                Log.i(TAG, "CarAsistant MediaSession callback: onSkipToNext -> unified gesture handler");
                if (steeringKeyHandler != null) {
                    steeringKeyHandler.handleTransportTap(android.view.KeyEvent.KEYCODE_MEDIA_NEXT);
                }
            }
            @Override public void onSkipToPrevious() {
                Log.i(TAG, "CarAsistant MediaSession callback: onSkipToPrevious -> unified gesture handler");
                if (steeringKeyHandler != null) {
                    steeringKeyHandler.handleTransportTap(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                }
            }
            @Override public void onFastForward() {
                Log.i(TAG, "CarAsistant MediaSession callback: onFastForward");
                MediaSessionBridge.seekBy(15000L);
            }
            @Override public void onRewind() {
                Log.i(TAG, "CarAsistant MediaSession callback: onRewind");
                MediaSessionBridge.seekBy(-15000L);
            }
            @Override public void onSeekTo(long position) { MediaSessionBridge.seekTo(position); }
            @Override public void onStop() { MediaSessionBridge.pause(); }
            @Override public void onCustomAction(String action, Bundle extras) {
                if (ACTION_VOICE_ASSISTANT.equals(action)) {
                    Intent intent = new Intent("com.carassistant.v10.STEERING_VOICE")
                            .setPackage(getPackageName());
                    sendBroadcast(intent);
                }
            }
        }, MAIN);
    }

    private void updateMirrorSession(Snapshot state) {
        MediaSession session = mirrorSession;
        if (session == null) return;
        boolean hasPlayer = state != null && !TextUtils.isEmpty(state.packageName);
        if (!hasPlayer) {
            String savedPackage = getCheckpointPackage(this);
            String savedTitle = savedPackage == null ? null : getCheckpointTitle(this);
            String savedArtist = savedPackage == null ? null : getCheckpointArtist(this);
            android.content.SharedPreferences prefs =
                    getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE);
            long savedDuration = Math.max(0L, prefs.getLong(CHECKPOINT_DURATION, 0L));
            long savedPosition = getAdjustedCheckpointPosition(this);
            Bitmap previousArtwork = lastMirrorArtwork;
            Bitmap warning = WynWarningStore.getWarning();
            Bitmap artwork = warning == null ? null : getCachedMirrorArtwork(null, warning);
            String title = !TextUtils.isEmpty(savedTitle) ? savedTitle : "CarAsistant Media";
            String artist = !TextUtils.isEmpty(savedArtist) ? savedArtist
                    : (!TextUtils.isEmpty(savedPackage) ? savedPackage : "Trình điều khiển media");
            String album = TextUtils.isEmpty(savedPackage) ? "CarAsistant" : savedPackage;
            String metadataKey = title + "|" + artist + "|" + album + "|" + savedDuration
                    + "|" + (artwork == null ? 0 : System.identityHashCode(artwork));
            if (!metadataKey.equals(lastMirrorMetadataKey)) {
                MediaMetadata.Builder metadata = new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                        .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, savedDuration);
                if (artwork != null) {
                    metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
                            .putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
                            .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, artwork);
                }
                long metadataStartedAt = SystemClock.elapsedRealtime();
                session.setMetadata(metadata.build());
                Log.i(TAG, "WYN artwork metadata published hasPlayer=false elapsedMs="
                        + (SystemClock.elapsedRealtime() - metadataStartedAt));
                lastMirrorMetadataKey = metadataKey;
                retireReplacedMirrorArtwork(previousArtwork);
            }
            String playbackKey = "false|" + savedPosition + "|" + savedDuration;
            if (!playbackKey.equals(lastMirrorPlaybackKey)) {
                session.setPlaybackState(buildMirrorPlaybackState(false, savedPosition, savedDuration));
                lastMirrorPlaybackKey = playbackKey;
            }
            if (!session.isActive()) session.setActive(true);
            return;
        }

        Bitmap previousArtwork = lastMirrorArtwork;
        Bitmap artwork = getCachedMirrorArtwork(state.artwork, WynWarningStore.getWarning());
        String title = TextUtils.isEmpty(state.title) ? "Đang phát media" : state.title;
        String artist = TextUtils.isEmpty(state.artist) ? state.packageName : state.artist;
        String metadataKey = title + "|" + artist + "|" + state.packageName + "|"
                + Math.max(0L, state.duration) + "|"
                + (artwork == null ? 0 : System.identityHashCode(artwork));
        if (!metadataKey.equals(lastMirrorMetadataKey)) {
            MediaMetadata.Builder metadata = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, state.packageName)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(0L, state.duration));
            if (artwork != null) {
                metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
                        .putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
                        .putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, artwork);
            }
            long metadataStartedAt = SystemClock.elapsedRealtime();
            session.setMetadata(metadata.build());
            Log.i(TAG, "WYN artwork metadata published hasPlayer=true elapsedMs="
                    + (SystemClock.elapsedRealtime() - metadataStartedAt));
            lastMirrorMetadataKey = metadataKey;
            retireReplacedMirrorArtwork(previousArtwork);
        }

        long position = Math.max(0L, state.position);
        long duration = Math.max(0L, state.duration);
        String playbackKey = state.playing + "|" + position + "|" + duration;
        if (!playbackKey.equals(lastMirrorPlaybackKey)) {
            session.setPlaybackState(buildMirrorPlaybackState(state.playing, position, duration));
            lastMirrorPlaybackKey = playbackKey;
        }
        if (!session.isActive()) session.setActive(true);
    }

    /** Compose the 512px WYN/media bitmap only when its source or layout actually changes. */
    private Bitmap getCachedMirrorArtwork(Bitmap media, Bitmap warning) {
        int overlay = getWynMediaOverlayPercent();
        int x = getWynMediaOverlayXPercent();
        int y = getWynMediaOverlayYPercent();
        String key = System.identityHashCode(media) + "|" + System.identityHashCode(warning)
                + "|" + overlay + "|" + x + "|" + y;
        if (key.equals(lastMirrorArtworkKey)) return lastMirrorArtwork;
        Bitmap composed = WynWarningStore.composeMediaArtwork(media, overlay, x, y);
        Bitmap replacement = safeMirrorArtwork(composed);
        // composeMediaArtwork returns the source media bitmap unchanged when there is
        // no WYN overlay. Never recycle that caller-owned media artwork.
        if (composed != null && composed != media && !composed.isRecycled()) {
            composed.recycle();
        }
        lastMirrorArtwork = replacement;
        lastMirrorArtworkKey = key;
        return lastMirrorArtwork;
    }

    private PlaybackState buildMirrorPlaybackState(boolean playing, long position, long duration) {
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD
                | PlaybackState.ACTION_REWIND;
        return new PlaybackState.Builder()
                .setActions(actions)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        duration > 0L ? Math.min(position, duration) : position,
                        playing ? 1f : 0f)
                .addCustomAction(new PlaybackState.CustomAction.Builder(
                        ACTION_VOICE_ASSISTANT, "Trợ lý giọng nói CarAsistant",
                        android.R.drawable.ic_btn_speak_now).build())
                .build();
    }

    private static Bitmap safeMirrorArtwork(Bitmap source) {
        if (source == null || source.isRecycled()) return null;
        try {
            int width = source.getWidth();
            int height = source.getHeight();
            if (width <= 384 && height <= 384) {
                return source.copy(Bitmap.Config.ARGB_8888, true);
            }
            float scale = Math.min(384f / width, 384f / height);
            return Bitmap.createScaledBitmap(source,
                    Math.max(1, Math.round(width * scale)),
                    Math.max(1, Math.round(height * scale)), true);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not prepare mirrored media artwork", error);
            return null;
        }
    }

    /**
     * Keep the previous MediaSession artwork alive briefly after publishing its
     * replacement, then release it. This bounds retained frames without recycling
     * a bitmap while Gearhead may still be reading the just-replaced metadata.
     */
    private void retireReplacedMirrorArtwork(Bitmap previous) {
        if (previous == null || previous == lastMirrorArtwork || previous.isRecycled()) return;
        MAIN.postDelayed(() -> {
            if (previous != lastMirrorArtwork && !previous.isRecycled()) {
                previous.recycle();
            }
        }, 2000L);
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        ensureMirrorSession();
        // Publish the CarAsistant controller before querying source sessions. This closes
        // the startup race in which Gearhead discovers a phone player before our mirror.
        updateMirrorSession(snapshot);
        try {
            manager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (manager == null) return;
            sessionsListener = controllers -> refreshControllers(controllers);
            manager.addOnActiveSessionsChangedListener(
                    sessionsListener, new ComponentName(this, MediaSessionBridge.class));
            refreshControllers(manager.getActiveSessions(
                    new ComponentName(this, MediaSessionBridge.class)));
            updateMirrorSession(snapshot);
            // NotificationListenerService is rebound by Android after reboot.
            // If AA's connected notification is already present, process it once.
            try {
                StatusBarNotification[] active = getActiveNotifications();
                if (active != null) {
                    for (StatusBarNotification notification : active) {
                        handleAndroidAutoConnectionNotification(notification);
                    }
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not inspect active Android Auto notifications", error);
            }
            MAIN.removeCallbacks(checkpointTask);
            MAIN.removeCallbacks(activeSessionRefreshTask);
            saveCurrentCheckpoint();
            MAIN.postDelayed(checkpointTask, CHECKPOINT_INTERVAL_MS);
            MAIN.postDelayed(activeSessionRefreshTask, 5000L);
            Log.i(TAG, "Notification access connected; durable media checkpoint scheduled every 5 seconds");
        } catch (SecurityException error) {
            Log.w(TAG, "Notification access is not granted", error);
        } catch (RuntimeException error) {
            Log.w(TAG, "Cannot read active media sessions", error);
        }
    }

    @Override
    public void onListenerDisconnected() {
        MAIN.removeCallbacks(checkpointTask);
        MAIN.removeCallbacks(activeSessionRefreshTask);
        if (manager != null && sessionsListener != null) {
            try { manager.removeOnActiveSessionsChangedListener(sessionsListener); }
            catch (RuntimeException ignored) { }
        }
        manager = null;
        sessionsListener = null;
        // Keep our own MediaSession alive across NotificationListener rebinds. Releasing it
        // here creates a window where Gearhead falls back to the source app's generic card.
        saveCurrentCheckpoint();
        clearActiveController();
        updateMirrorSession(Snapshot.empty());
        super.onListenerDisconnected();
    }

    @Override
    public void onDestroy() {
        MAIN.removeCallbacks(checkpointTask);
        MAIN.removeCallbacks(activeSessionRefreshTask);
        releaseMirrorSession();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    private void releaseMirrorSession() {
        if (steeringKeyHandler != null) {
            steeringKeyHandler.dispose();
            steeringKeyHandler = null;
        }
        MediaSession session = mirrorSession;
        mirrorSession = null;
        lastMirrorMetadataKey = null;
        lastMirrorPlaybackKey = null;
        lastMirrorArtworkKey = null;
        Bitmap artworkToRelease = lastMirrorArtwork;
        lastMirrorArtwork = null;
        if (session != null) {
            try {
                session.setActive(false);
                session.release();
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not release mirrored media session", error);
            }
        }
        if (artworkToRelease != null && !artworkToRelease.isRecycled()) {
            MAIN.postDelayed(() -> {
                if (!artworkToRelease.isRecycled()) artworkToRelease.recycle();
            }, 2000L);
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        handleAndroidAutoConnectionNotification(sbn);
        refreshFromManager();
    }

    /**
     * Android Auto's phone-side notification is the single reconnect signal.
     * USB power/data state and Gearhead Activity lifecycle are deliberately not used.
     */
    private void handleAndroidAutoConnectionNotification(StatusBarNotification sbn) {
        if (sbn == null || !GEARHEAD_PACKAGE.equals(sbn.getPackageName())) return;
        Notification notification = sbn.getNotification();
        if (notification == null || notification.extras == null) return;

        Bundle extras = notification.extras;
        StringBuilder content = new StringBuilder();
        appendNotificationText(content, extras.getCharSequence(Notification.EXTRA_TITLE));
        appendNotificationText(content, extras.getCharSequence(Notification.EXTRA_TEXT));
        appendNotificationText(content, extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        appendNotificationText(content, extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        appendNotificationText(content, extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        String message = content.toString().toLowerCase(java.util.Locale.ROOT);
        if (!isAndroidAutoConnectedNotification(sbn, message)) return;

        android.content.SharedPreferences prefs = getSharedPreferences(
                RESUME_PREFS, Context.MODE_PRIVATE);
        boolean wasConnected = prefs.getBoolean(AA_CONNECTED_PREF, false);
        if (!wasConnected) {
            V10SessionStore.resetCarActivityOpened(this);
            Log.i(TAG, "New Android Auto connection; reset CarAsistant AA-open session flag");
        }
        prefs.edit().putBoolean(AA_CONNECTED_PREF, true)
                .putInt(AA_NOTIFICATION_ID_PREF, sbn.getId())
                .putString(AA_NOTIFICATION_TAG_PREF, sbn.getTag() == null ? "" : sbn.getTag())
                .apply();
        long now = System.currentTimeMillis();
        long nowElapsed = android.os.SystemClock.elapsedRealtime();
        long previous = prefs.getLong(AA_TRIGGER_PREF, 0L);
        long previousElapsed = prefs.getLong(AA_TRIGGER_ELAPSED_PREF, 0L);
        // elapsedRealtime resets on reboot. Do not let the previous boot's
        // 90-second notification debounce suppress the first AA reconnect.
        boolean sameBoot = previousElapsed > 0L && nowElapsed >= previousElapsed;
        if (sameBoot && previous > 0L && now - previous < AA_TRIGGER_COOLDOWN_MS) return;

        Intent restore = new Intent(this, MediaAutoRestoreService.class)
                .setAction(MediaAutoRestoreService.ACTION_RESTORE);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(restore);
            else startService(restore);
            prefs.edit().putLong(AA_TRIGGER_PREF, now)
                    .putLong(AA_TRIGGER_ELAPSED_PREF, nowElapsed).apply();
            Log.i(TAG, "Android Auto connected notification detected; media restore requested: "
                    + message);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not start media restore after Android Auto notification", error);
        }
    }

    private static boolean isAndroidAutoConnectedNotification(
            StatusBarNotification sbn, String message) {
        if (sbn == null || message == null) return false;
        String normalized = message.toLowerCase(java.util.Locale.ROOT);
        boolean disconnected = normalized.contains("disconnected")
                || normalized.contains("not connected")
                || normalized.contains("đã ngắt kết nối")
                || normalized.contains("mất kết nối")
                || normalized.contains("connection lost")
                || normalized.contains("ngắt kết nối");
        if (disconnected) return false;

        boolean connectedPhrase = normalized.contains("connected")
                || normalized.contains("đã kết nối")
                || normalized.contains("connecté")
                || normalized.contains("verbunden")
                || normalized.contains("đang kết nối")
                || normalized.contains("kết nối với ô tô")
                || normalized.contains("car connected");
        if (connectedPhrase) return true;

        // Some Gearhead releases/locales publish the active projection as an
        // ongoing "Android Auto" notification without a translatable Connected label.
        Notification notification = sbn.getNotification();
        CharSequence title = notification == null || notification.extras == null ? null
                : notification.extras.getCharSequence(Notification.EXTRA_TITLE);
        String titleText = title == null ? "" : title.toString().toLowerCase(java.util.Locale.ROOT);
        boolean androidAutoTitle = titleText.contains("android auto");
        boolean ongoingService = notification != null && sbn.isOngoing()
                && Notification.CATEGORY_SERVICE.equals(notification.category);
        return androidAutoTitle && (sbn.isOngoing() || ongoingService);
    }

    private static void appendNotificationText(StringBuilder target, CharSequence value) {
        if (value == null || value.length() == 0) return;
        if (target.length() > 0) target.append(' ');
        target.append(value);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn != null && GEARHEAD_PACKAGE.equals(sbn.getPackageName())) {
            android.content.SharedPreferences prefs =
                    getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE);
            int expectedId = prefs.getInt(AA_NOTIFICATION_ID_PREF, -1);
            String expectedTag = prefs.getString(AA_NOTIFICATION_TAG_PREF, "");
            String removedTag = sbn.getTag() == null ? "" : sbn.getTag();
            // Gearhead posts several unrelated notifications. Only removal of the
            // exact notification previously classified as its connected-state signal
            // may stop the headless display owner.
            if (sbn.getId() == expectedId && removedTag.equals(expectedTag)) {
                boolean replacementStillActive = false;
                try {
                    StatusBarNotification[] active = getActiveNotifications();
                    if (active != null) {
                        for (StatusBarNotification candidate : active) {
                            if (candidate == null || !GEARHEAD_PACKAGE.equals(candidate.getPackageName())) continue;
                            Notification n = candidate.getNotification();
                            if (n == null || n.extras == null) continue;
                            StringBuilder text = new StringBuilder();
                            appendNotificationText(text, n.extras.getCharSequence(Notification.EXTRA_TITLE));
                            appendNotificationText(text, n.extras.getCharSequence(Notification.EXTRA_TEXT));
                            appendNotificationText(text, n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
                            if (isAndroidAutoConnectedNotification(candidate, text.toString())) {
                                replacementStillActive = true;
                                prefs.edit().putBoolean(AA_CONNECTED_PREF, true)
                                        .putInt(AA_NOTIFICATION_ID_PREF, candidate.getId())
                                        .putString(AA_NOTIFICATION_TAG_PREF,
                                                candidate.getTag() == null ? "" : candidate.getTag())
                                        .apply();
                                break;
                            }
                        }
                    }
                } catch (RuntimeException error) {
                    Log.w(TAG, "Could not re-check Android Auto notification after removal", error);
                }
                if (!replacementStillActive) {
                    prefs.edit().putBoolean(AA_CONNECTED_PREF, false)
                            .remove(AA_TRIGGER_PREF)
                            .remove(AA_TRIGGER_ELAPSED_PREF)
                            .remove(AA_NOTIFICATION_ID_PREF)
                            .remove(AA_NOTIFICATION_TAG_PREF)
                            .apply();
                    V10SessionStore.resetCarActivityOpened(this);
                    Log.i(TAG, "Android Auto connection notification removed; no replacement remains; reset AA-open flag");
                } else {
                    Log.i(TAG, "Android Auto connection notification replaced; keeping AA session active");
                }
            }
        }
        refreshFromManager();
    }

    private void refreshFromManager() {
        if (manager == null) return;
        try {
            refreshControllers(manager.getActiveSessions(
                    new ComponentName(this, MediaSessionBridge.class)));
        } catch (RuntimeException error) {
            Log.d(TAG, "Active session refresh deferred", error);
        }
    }

    private static boolean hasMediaIdentity(MediaMetadata metadata) {
        if (metadata == null) return false;
        return !TextUtils.isEmpty(safeMetadataString(metadata, MediaMetadata.METADATA_KEY_TITLE))
                || !TextUtils.isEmpty(safeMetadataString(metadata, MediaMetadata.METADATA_KEY_DISPLAY_TITLE))
                || !TextUtils.isEmpty(safeMetadataString(metadata, MediaMetadata.METADATA_KEY_MEDIA_ID))
                || !TextUtils.isEmpty(safeMetadataString(metadata, MediaMetadata.METADATA_KEY_MEDIA_URI));
    }

    private static boolean isUsableMirrorSession(MediaController controller) {
        if (controller == null) return false;
        try {
            PlaybackState state = controller.getPlaybackState();
            if (state == null || !hasMediaIdentity(controller.getMetadata())) return false;
            int value = state.getState();
            return value == PlaybackState.STATE_PLAYING
                    || value == PlaybackState.STATE_PAUSED
                    || value == PlaybackState.STATE_BUFFERING
                    || value == PlaybackState.STATE_CONNECTING
                    || value == PlaybackState.STATE_FAST_FORWARDING
                    || value == PlaybackState.STATE_REWINDING
                    || value == PlaybackState.STATE_SKIPPING_TO_PREVIOUS
                    || value == PlaybackState.STATE_SKIPPING_TO_NEXT;
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not inspect media mirror session", error);
            return false;
        }
    }

    /** All external players follow one uniform MediaSession selection path. */
    /** All media apps use the same PLAYING/PAUSED and metadata selection rules. */
    private static boolean isUsableExternalSession(MediaController controller) {
        return isUsableMirrorSession(controller);
    }

    private void refreshControllers(List<MediaController> controllers) {
        MediaController chosen = null;
        MediaController checkpointCandidate = null;
        MediaController playingCandidate = null;
        MediaController activeCandidate = null;
        String checkpointPackage = getCheckpointPackage(this);
        if (checkpointPackage == null) checkpointPackage = getLastKnownPackage(this);

        if (controllers != null) {
            for (MediaController candidate : controllers) {
                if (candidate == null || getPackageName().equals(candidate.getPackageName())) continue;
                if (!isUsableExternalSession(candidate)) continue;

                String candidatePackage = candidate.getPackageName();
                PlaybackState candidateState = candidate.getPlaybackState();
                if (checkpointPackage != null && checkpointPackage.equals(candidatePackage)) {
                    checkpointCandidate = candidate;
                }
                if (playingCandidate == null && candidateState != null
                        && candidateState.getState() == PlaybackState.STATE_PLAYING) {
                    playingCandidate = candidate;
                }
                if (activeCandidate == null) activeCandidate = candidate;
            }
        }

        // Prefer an actually PLAYING source. If all sources are PAUSED, preserve the
        // priority order returned by MediaSessionManager (activeCandidate is its first
        // usable controller). Persisted package/checkpoint values are for restoration,
        // not authority to take steering keys from the currently prioritized session.
        String selectionReason;
        if (playingCandidate != null) {
            chosen = playingCandidate;
            selectionReason = "playing-session";
        } else {
            chosen = activeCandidate;
            selectionReason = "media-session-manager-priority";
        }
        Log.i(TAG, "Media controller selection reason=" + selectionReason
                + ", selected=" + (chosen == null ? "none" : chosen.getPackageName())
                + ", checkpoint=" + (checkpointCandidate == null
                        ? "none" : checkpointCandidate.getPackageName()));

        MediaController previous = activeController;
        if (previous != chosen) {
            Log.i(TAG, "Active media controller changed: "
                    + (previous == null ? "none" : previous.getPackageName())
                    + " -> " + (chosen == null ? "none" : chosen.getPackageName()));
            if (previous != null && controllerCallback != null) {
                try { previous.unregisterCallback(controllerCallback); }
                catch (RuntimeException ignored) { }
            }
            activeController = chosen;
            controllerCallback = null;
            if (chosen != null) {
                final MediaController selectedController = chosen;
                controllerCallback = new MediaController.Callback() {
                    @Override public void onMetadataChanged(MediaMetadata metadata) {
                        publish(selectedController);
                        if (selectedController == activeController) requestCheckpointSave();
                        MediaAutoRestoreService.notifyMediaSessionsChanged();
                    }
                    @Override public void onPlaybackStateChanged(PlaybackState state) {
                        publish(selectedController);
                        if (selectedController == activeController) requestCheckpointSave();
                        MediaAutoRestoreService.notifyMediaSessionsChanged();
                    }
                    @Override public void onSessionDestroyed() {
                        refreshFromManager();
                    }
                };
                try { selectedController.registerCallback(controllerCallback, MAIN); }
                catch (RuntimeException error) { Log.w(TAG, "Cannot observe media controller", error); }
            }
        }
        checkpointController = checkpointCandidate;
        publish(chosen);
        MediaAutoRestoreService.notifyMediaSessionsChanged();
    }

    private void publish(MediaController controller) {
        if (controller == null) {
            snapshot = Snapshot.empty();
        } else {
            try {
                getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE).edit()
                        .putString(LAST_PACKAGE, controller.getPackageName()).apply();
            } catch (RuntimeException error) {
                Log.d(TAG, "Could not persist last media package", error);
            }
            MediaMetadata metadata = controller.getMetadata();
            PlaybackState state = controller.getPlaybackState();
            String title = metadata == null ? "" : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = metadata == null ? "" : metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(artist) && metadata != null) {
                artist = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            }
            Bitmap artwork = null;
            if (metadata != null) {
                artwork = metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                if (artwork == null) artwork = metadata.getBitmap(MediaMetadata.METADATA_KEY_ART);
                if (artwork == null) artwork = metadata.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            }
            long duration = metadata == null ? 0L
                    : metadata.getLong(MediaMetadata.METADATA_KEY_DURATION);
            long position = state == null ? 0L : Math.max(0L, state.getPosition());
            boolean playing = state != null && state.getState() == PlaybackState.STATE_PLAYING;
            snapshot = new Snapshot(
                    TextUtils.isEmpty(title) ? "Đang phát media" : title,
                    TextUtils.isEmpty(artist) ? controller.getPackageName() : artist,
                    controller.getPackageName(), artwork, playing, duration, position);
        }
        Snapshot latest = snapshot;
        MAIN.post(() -> {
            updateMirrorSession(latest);
            for (Listener listener : LISTENERS) {
                try { listener.onMediaChanged(latest); }
                catch (RuntimeException error) { Log.w(TAG, "Media UI callback failed", error); }
            }
        });
    }

    private void clearActiveController() {
        MediaController previous = activeController;
        if (previous != null && controllerCallback != null) {
            try { previous.unregisterCallback(controllerCallback); }
            catch (RuntimeException ignored) { }
        }
        activeController = null;
        controllerCallback = null;
        publish(null);
    }
}
