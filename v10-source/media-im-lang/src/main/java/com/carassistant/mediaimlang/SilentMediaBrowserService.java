package com.carassistant.mediaimlang;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.browse.MediaBrowser;
import android.media.session.MediaSession;
import android.media.session.MediaSession.QueueItem;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.media.MediaBrowserService;
import android.util.Log;
import android.view.KeyEvent;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A persistent silent MediaSession backed by three 30-minute MP4 playlist items.
 * The AAC stream contains digital zeroes only and the MediaPlayer output is muted.
 */
public final class SilentMediaBrowserService extends MediaBrowserService {
    private static final String TAG = "MediaImLang";
    private static final String CHANNEL = "media_im_lang";
    private static final int NOTIFICATION_ID = 6103;
    private static final String ROOT_ID = "media_im_lang_root";
    private static final long TRACK_DURATION_MS = 30L * 60L * 1000L;
    private static final long SEEK_STEP_MS = 15000L;
    private static final long PREPARE_TIMEOUT_MS = 15000L;
    private static final long STEERING_DOUBLE_CLICK_MS = 350L;
    private static final long STEERING_LONG_PRESS_MS = 500L;
    private static final long STEERING_SEEK_INTERVAL_MS = 1000L;
    private static final String CARASSISTANT_PACKAGE = "com.carassistant.v10";
    private static final String ACTION_CARASSISTANT_VOICE =
            "com.carassistant.v10.STEERING_VOICE";
    private static final String ACTION_NOTIFICATION_PLAY =
            "com.carassistant.mediaimlang.action.NOTIFICATION_PLAY";
    private static final String ACTION_NOTIFICATION_PAUSE =
            "com.carassistant.mediaimlang.action.NOTIFICATION_PAUSE";
    private static final String ACTION_NOTIFICATION_NEXT =
            "com.carassistant.mediaimlang.action.NOTIFICATION_NEXT";
    private static final String ACTION_NOTIFICATION_PREVIOUS =
            "com.carassistant.mediaimlang.action.NOTIFICATION_PREVIOUS";

    private static volatile SilentMediaBrowserService instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService playlistExecutor = Executors.newSingleThreadExecutor();
    private MediaSession session;
    private MediaPlayer player;
    private List<File> playlist = Collections.emptyList();
    private int currentTrackIndex;
    private boolean externalSessionPresent;
    private boolean windowRunning;
    private boolean playlistPreparing;
    private boolean playlistStartAttempted;
    private boolean playerPrepared;
    private boolean playerPreparing;
    private int pendingTrackIndex = -1;
    private long pendingPositionMs;
    private String pendingReason;
    private boolean pendingManualRequest;
    private boolean pauseRequested;
    private boolean userPaused;
    private Runnable autoStartTask;
    private String statusMessage = "Đang chờ phát playlist";
    private long playbackStartedAt;
    private Runnable prepareTimeoutTask;
    private int steeringPressedKey = KeyEvent.KEYCODE_UNKNOWN;
    private boolean steeringLongPressStarted;
    private boolean steeringSecondNextTap;
    private boolean steeringNextPending;
    private long steeringLastNextUp;
    private Runnable steeringLongPressTask;
    private Runnable steeringSeekRepeatTask;
    private final Runnable pendingSteeringNext = () -> {
        if (!steeringNextPending) return;
        steeringNextPending = false;
        requestNextTrack("Steering wheel single NEXT");
    };
    private final Runnable playbackProgress = new Runnable() {
        @Override public void run() {
            if (!windowRunning || player == null) return;
            try {
                if (player.isPlaying()) {
                    // Keep the MediaSession playback heartbeat at the #42 cadence so
                    // Android Auto continues routing steering-wheel transport keys.
                    // This is local player-state publishing, not active-session polling.
                    publishPlaybackState(PlaybackState.STATE_PLAYING);
                    handler.postDelayed(this, 1000L);
                } else {
                    windowRunning = false;
                    playlistStartAttempted = false;
                    setPausedState();
                    updateNotification("Phát đã dừng; có thể bấm Play để tiếp tục");
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Playback progress update failed", error);
                windowRunning = false;
                playlistStartAttempted = false;
                setPausedState();
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        createChannel();
        session = new MediaSession(this, "MediaImLangSession");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() {
                handler.post(() -> resumeOrStart("Android Auto play command", true));
            }
            @Override public void onPlayFromMediaId(String mediaId, Bundle extras) {
                if (mediaId != null && mediaId.startsWith("silent_")) {
                    int index = parseTrackIndex(mediaId);
                    handler.post(() -> playTrack(index, 0L, "Android Auto selected playlist item", true));
                }
            }
            @Override public void onPrepareFromMediaId(String mediaId, Bundle extras) {
                Log.i(TAG, "Android Auto prepared playlist item=" + mediaId);
            }
            @Override public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                KeyEvent event = mediaButtonIntent == null ? null
                        : mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (event == null) return super.onMediaButtonEvent(mediaButtonIntent);
                int key = event.getKeyCode();
                if (key == KeyEvent.KEYCODE_MEDIA_NEXT
                        || key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                    handleSteeringNextKey(event);
                    return true;
                }
                if (key == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                        || key == KeyEvent.KEYCODE_MEDIA_REWIND) {
                    handleSteeringPreviousKey(event);
                    return true;
                }
                return super.onMediaButtonEvent(mediaButtonIntent);
            }
            @Override public void onPause() { handler.post(() -> pauseSilent("Android Auto pause command", true)); }
            @Override public void onStop() { handler.post(() -> pauseSilent("Android Auto stop command", true)); }
            @Override public void onSkipToNext() {
                handler.post(() -> handleSteeringNextTap("MediaSession NEXT"));
            }
            @Override public void onSkipToPrevious() {
                handler.post(() -> requestPreviousTrack("MediaSession PREVIOUS"));
            }
            @Override public void onSkipToQueueItem(long id) {
                handler.post(() -> playTrack((int) id, 0L, "MediaSession queue item", true));
            }
            @Override public void onSeekTo(long position) {
                handler.post(() -> seekTo(position));
            }
            @Override public void onFastForward() {
                handler.post(() -> seekBy(SEEK_STEP_MS));
            }
            @Override public void onRewind() {
                handler.post(() -> seekBy(-SEEK_STEP_MS));
            }
        });
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setMetadata(new android.media.MediaMetadata.Builder()
                .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, "Media Im Lặng")
                .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, "CarAsistant")
                .putString(android.media.MediaMetadata.METADATA_KEY_ALBUM, "Playlist media nền")
                .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, TRACK_DURATION_MS)
                .build());
        // Publish a paused-but-active session immediately so Android Auto can discover
        // the media app before the first MP4 has finished preparing.
        session.setActive(true);
        setSessionToken(session.getSessionToken());
        publishQueue();
        setPausedState();
        startForeground(NOTIFICATION_ID, buildNotification());
        // Android Auto may bind this MediaBrowserService without calling onStartCommand.
        // Start playback from the bind-created service too, after checking other sessions.
        scheduleAutoStart(2200L, "MediaBrowserService connected");
        Log.i(TAG, "Persistent playlist MediaSession created; 3 bundled 30-minute silent MP4 tracks");
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_NOTIFICATION_PLAY.equals(action)) {
            handler.post(() -> resumeOrStart("phone media notification play button", true));
            return Service.START_STICKY;
        }
        if (ACTION_NOTIFICATION_PAUSE.equals(action)) {
            handler.post(() -> pauseSilent("phone media notification pause button", true));
            return Service.START_STICKY;
        }
        if (ACTION_NOTIFICATION_NEXT.equals(action)) {
            handler.post(() -> requestNextTrack("phone media notification next button"));
            return Service.START_STICKY;
        }
        if (ACTION_NOTIFICATION_PREVIOUS.equals(action)) {
            handler.post(() -> requestPreviousTrack("phone media notification previous button"));
            return Service.START_STICKY;
        }
        if (intent != null && "com.carassistant.v10.ACTION_AA_DISCONNECTED".equals(action)) {
            pauseSilent("Android Auto disconnected", false);
            stopForeground(true);
            stopSelf();
            return Service.START_NOT_STICKY;
        }
        scheduleAutoStart(1800L, "service started");
        return Service.START_STICKY;
    }

    @Override public BrowserRoot onGetRoot(String clientPackageName, int clientUid, Bundle rootHints) {
        return new BrowserRoot(ROOT_ID, null);
    }

    @Override public void onLoadChildren(String parentId, Result<List<MediaBrowser.MediaItem>> result) {
        if (!ROOT_ID.equals(parentId)) {
            result.sendResult(Collections.emptyList());
            return;
        }
        java.util.ArrayList<MediaBrowser.MediaItem> items = new java.util.ArrayList<>(3);
        for (int i = 1; i <= 3; i++) {
            android.media.MediaDescription description = new android.media.MediaDescription.Builder()
                    .setMediaId(String.format(java.util.Locale.US, "silent_%02d", i))
                    .setTitle(String.format(java.util.Locale.US, "Media Im Lặng · %02d/03", i))
                    .setSubtitle("30 phút · Không âm thanh")
                    .setDescription("MP4 im lặng, dữ liệu số 0, không có tone hoặc tần số nghe được")
                    .build();
            items.add(new MediaBrowser.MediaItem(description, MediaBrowser.MediaItem.FLAG_PLAYABLE));
        }
        result.sendResult(items);
    }

    static void onSessionAccessReady() {
        SilentMediaBrowserService service = instance;
        if (service != null) service.handler.post(() -> {
            if (service.externalSessionPresent || service.userPaused) return;
            service.pauseRequested = false;
            service.scheduleAutoStart(0L, "media-session access ready");
        });
    }

    private void scheduleAutoStart(long delayMs, String reason) {
        if (autoStartTask != null) handler.removeCallbacks(autoStartTask);
        autoStartTask = () -> {
            autoStartTask = null;
            if (externalSessionPresent || userPaused || playlistStartAttempted
                    || playlistPreparing || windowRunning) return;
            if (hasExternalSessionNow()) {
                onExternalSessionChanged(true);
            } else {
                resumeOrStart(reason, false);
            }
        };
        handler.postDelayed(autoStartTask, delayMs);
    }

    static void setExternalMediaSessionPresent(boolean present) {
        SilentMediaBrowserService service = instance;
        if (service != null) service.onExternalSessionChanged(present);
    }

    static void onSessionAccessLost() {
        SilentMediaBrowserService service = instance;
        if (service != null) service.handler.post(() -> {
            service.externalSessionPresent = false;
            service.pauseSilent("notification access disconnected", false);
            service.handler.removeCallbacks(service.playbackProgress);
            service.releasePlayer();
            // Rebinding monitoring may resume automatic playback, but must not
            // override an explicit user pause.
            service.playlistStartAttempted = false;
            // pauseSilent() already leaves the session active when no external
            // session is present. Do not deactivate/reactivate it back-to-back:
            // that creates needless MediaSession state churn during listener recovery.
            service.statusMessage = "Cần bật quyền Truy cập thông báo để tự phát an toàn";
            service.updateNotification(service.statusMessage);
            Log.w(TAG, "Media session monitoring unavailable; session kept active, auto-play gated");
        });
    }

    private boolean hasSessionAccess() {
        if (Build.VERSION.SDK_INT < 27) return false;
        NotificationManager manager = getSystemService(NotificationManager.class);
        return manager != null && manager.isNotificationListenerAccessGranted(
                new ComponentName(this, MediaSessionWatcherService.class));
    }

    /**
     * If Notification Access is unavailable, use Android's coarse active-audio signal
     * as a safe fallback: start only when no music playback is currently audible.
     * Full paused-session priority still requires Notification Access.
     */
    private boolean hasExternalSessionNow() {
        if (hasSessionAccess()) {
            try {
                android.media.session.MediaSessionManager manager =
                        getSystemService(android.media.session.MediaSessionManager.class);
                if (manager != null) {
                    List<android.media.session.MediaController> controllers =
                            manager.getActiveSessions(new ComponentName(
                                    this, MediaSessionWatcherService.class));
                    for (android.media.session.MediaController controller : controllers) {
                        String packageName = controller.getPackageName();
                        if (getPackageName().equals(packageName)
                                || "com.carassistant.v10".equals(packageName)
                                || "com.google.android.projection.gearhead".equals(packageName)) {
                            continue;
                        }
                        PlaybackState state = controller.getPlaybackState();
                        if (state == null) continue;
                        int value = state.getState();
                        boolean live = value == PlaybackState.STATE_PLAYING
                                || value == PlaybackState.STATE_PAUSED
                                || value == PlaybackState.STATE_BUFFERING
                                || value == PlaybackState.STATE_CONNECTING
                                || value == PlaybackState.STATE_FAST_FORWARDING
                                || value == PlaybackState.STATE_REWINDING;
                        android.media.MediaMetadata metadata = controller.getMetadata();
                        boolean hasMetadata = metadata != null
                                && (metadata.containsKey(android.media.MediaMetadata.METADATA_KEY_TITLE)
                                || metadata.containsKey(android.media.MediaMetadata.METADATA_KEY_ARTIST)
                                || metadata.containsKey(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID));
                        if (live && hasMetadata) return true;
                    }
                    return false;
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to inspect external MediaSessions during service bind", error);
            }
        }
        AudioManager audio = getSystemService(AudioManager.class);
        return audio != null && audio.isMusicActive();
    }

    private boolean canAutoStart() {
        if (externalSessionPresent) return false;
        if (hasSessionAccess()) return true;
        AudioManager audio = getSystemService(AudioManager.class);
        return audio != null && !audio.isMusicActive();
    }

    private void onExternalSessionChanged(boolean present) {
        if (externalSessionPresent == present) return;
        externalSessionPresent = present;
        Log.i(TAG, "External media session present=" + present);
        if (present) {
            pauseRequested = true;
            pauseSilent("real media session has priority", false);
            releasePlayer();
            if (session != null) session.setActive(false);
            stopForeground(true);
            return;
        }

        playlistStartAttempted = false;
        pauseRequested = false;
        if (session != null) session.setActive(true);
        statusMessage = "Không còn ứng dụng media khác; đang khởi động playlist";
        showMediaNotification();
        handler.postDelayed(() -> {
            if (!externalSessionPresent && !userPaused && !windowRunning) {
                if (pendingTrackIndex >= 0) {
                    int target = pendingTrackIndex;
                    long position = pendingPositionMs;
                    String reason = pendingReason == null ? "resume pending playlist command" : pendingReason;
                    boolean manual = pendingManualRequest;
                    clearPendingTrack();
                    playTrack(target, position, reason, manual);
                } else {
                    resumeOrStart("last external media session disappeared", false);
                }
            }
        }, 700L);
    }

    private void resumeOrStart(String reason, boolean manualRequest) {
        if (externalSessionPresent) return;
        if (manualRequest) {
            pauseRequested = false;
            userPaused = false;
        } else if (userPaused) {
            return;
        }
        if (windowRunning) {
            try {
                if (player != null && player.isPlaying()) return;
            } catch (RuntimeException ignored) { }
            windowRunning = false;
            playlistStartAttempted = false;
            handler.removeCallbacks(playbackProgress);
            setPausedState();
        }
        if (!manualRequest && !canAutoStart()) {
            statusMessage = hasSessionAccess()
                    ? "Đang ưu tiên ứng dụng media khác"
                    : "Đang có âm thanh khác; cần quyền Truy cập thông báo để nhận diện cả media tạm dừng";
            updateNotification(statusMessage);
            Log.w(TAG, "Silent playlist withheld: external audio or media priority check");
            return;
        }
        if (player != null && playerPreparing) {
            statusMessage = "Đang chuẩn bị file MP4 im lặng";
            updateNotification(statusMessage);
            return;
        }
        if (player != null && playerPrepared) {
            try {
                player.start();
                windowRunning = true;
                playbackStartedAt = SystemClock.elapsedRealtime();
                statusMessage = "Đang phát playlist";
                publishPlaybackState(PlaybackState.STATE_PLAYING);
                startPlaybackProgressUpdates();
                showMediaNotification();
                Log.i(TAG, "Silent playlist resumed at track=" + (currentTrackIndex + 1)
                        + ", positionMs=" + safeCurrentPosition());
                return;
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to resume current silent track; preparing again", error);
                releasePlayer();
            }
        } else if (player != null) {
            releasePlayer();
        }
        playTrack(currentTrackIndex, 0L, reason, manualRequest);
    }

    private void playTrack(int index, long positionMs, String reason, boolean manualRequest) {
        if (externalSessionPresent) return;
        if (manualRequest) {
            userPaused = false;
            pauseRequested = false;
        } else if (userPaused) return;
        if (!manualRequest && !canAutoStart()) {
            statusMessage = hasSessionAccess()
                    ? "Đang ưu tiên ứng dụng media khác"
                    : "Đang có âm thanh khác; cần quyền Truy cập thông báo để nhận diện cả media tạm dừng";
            updateNotification(statusMessage);
            return;
        }
        if (playlist.isEmpty()) {
            pendingTrackIndex = Math.floorMod(index, 3);
            pendingPositionMs = Math.max(0L, positionMs);
            pendingReason = reason;
            pendingManualRequest = manualRequest;
            if (playlistPreparing) {
                statusMessage = "Đang nạp 3 MP4 có sẵn trong ứng dụng";
                updateNotification(statusMessage);
                return;
            }
            playlistPreparing = true;
            playlistStartAttempted = true;
            statusMessage = "Đang nạp 3 MP4 có sẵn trong ứng dụng";
            updateNotification(statusMessage);
            playlistExecutor.execute(() -> {
                try {
                    List<File> generated = SilentMp4Factory.getPlaylist(this);
                    handler.post(() -> {
                        playlist = generated;
                        playlistPreparing = false;
                        statusMessage = "Đã nạp đủ 3 MP4, đang khởi tạo trình phát";
                        updateNotification(statusMessage);
                        if (!externalSessionPresent) {
                            int target = pendingTrackIndex >= 0 ? pendingTrackIndex : index;
                            long targetPosition = pendingPositionMs;
                            String targetReason = pendingReason == null ? reason : pendingReason;
                            boolean targetManual = pendingTrackIndex >= 0
                                    ? pendingManualRequest : manualRequest;
                            clearPendingTrack();
                            playTrack(target, targetPosition, targetReason, targetManual);
                        }
                    });
                } catch (Exception error) {
                    Log.e(TAG, "Unable to prepare silent MP4 playlist", error);
                    handler.post(() -> {
                        playlistPreparing = false;
                        playlistStartAttempted = false;
                        clearPendingTrack();
                        statusMessage = "Lỗi nạp playlist MP4: " + error.getClass().getSimpleName()
                                + " - " + String.valueOf(error.getMessage());
                        updateNotification(statusMessage);
                    });
                }
            });
            return;
        }
        try {
            if (playlist.isEmpty()) throw new IllegalStateException("Silent playlist is empty");
            currentTrackIndex = Math.floorMod(index, playlist.size());
            File source = playlist.get(currentTrackIndex);
            releasePlayer();
            final MediaPlayer candidate = new MediaPlayer();
            player = candidate;
            playerPrepared = false;
            playerPreparing = true;
            candidate.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            candidate.setVolume(0f, 0f);
            candidate.setDataSource(source.getAbsolutePath());
            candidate.setOnPreparedListener(mediaPlayer -> {
                if (player != candidate) return;
                if (prepareTimeoutTask != null) {
                    handler.removeCallbacks(prepareTimeoutTask);
                    prepareTimeoutTask = null;
                }
                playerPreparing = false;
                playerPrepared = true;
                if (externalSessionPresent) {
                    releasePlayer();
                    return;
                }
                if (pauseRequested) {
                    windowRunning = false;
                    statusMessage = "Đã tạm dừng trước khi MP4 sẵn sàng";
                    setPausedState();
                    Log.i(TAG, "Prepared MP4 kept paused because Pause was requested during prepare");
                    return;
                }
                long target = Math.max(0L, Math.min(positionMs, TRACK_DURATION_MS));
                try {
                    if (target > 0L) mediaPlayer.seekTo((int) target);
                    mediaPlayer.start();
                    if (!mediaPlayer.isPlaying()) {
                        throw new IllegalStateException("MediaPlayer.start returned without active playback");
                    }
                } catch (RuntimeException startError) {
                    windowRunning = false;
                    playlistStartAttempted = false;
                    statusMessage = "Không phát được MP4: " + startError.getClass().getSimpleName()
                            + " - " + String.valueOf(startError.getMessage());
                    Log.e(TAG, "MediaPlayer prepared but failed to enter PLAYING state", startError);
                    updateNotification(statusMessage);
                    releasePlayer();
                    if (session != null) session.setActive(false);
                    setPausedState();
                    return;
                }
                windowRunning = true;
                playlistStartAttempted = true;
                statusMessage = "Đang phát playlist";
                playbackStartedAt = SystemClock.elapsedRealtime();
                updateMetadata();
                session.setActive(true);
                publishPlaybackState(PlaybackState.STATE_PLAYING);
                startPlaybackProgressUpdates();
                showMediaNotification();
                Log.i(TAG, "SILENT_PLAYBACK_CONFIRMED isPlaying=true track="
                        + (currentTrackIndex + 1) + "/" + playlist.size()
                        + ", durationMs=" + TRACK_DURATION_MS
                        + ", positionMs=" + target + ", reason=" + reason);
            });
            candidate.setOnCompletionListener(mediaPlayer -> {
                if (player != candidate) return;
                handler.removeCallbacks(playbackProgress);
                Log.i(TAG, "Silent playlist track completed; advancing automatically");
                playTrack((currentTrackIndex + 1) % playlistSize(), 0L, "automatic playlist advance", false);
            });
            candidate.setOnErrorListener((mediaPlayer, what, extra) -> {
                if (player != candidate) return true;
                handler.removeCallbacks(playbackProgress);
                Log.e(TAG, "Silent playlist playback error what=" + what + " extra=" + extra);
                windowRunning = false;
                playlistStartAttempted = false;
                statusMessage = "Lỗi giải mã MP4 (what=" + what + ", extra=" + extra + ")";
                updateNotification(statusMessage);
                releasePlayer();
                if (session != null) session.setActive(false);
                setPausedState();
                return true;
            });
            prepareTimeoutTask = () -> {
                if (player == candidate && playerPreparing) {
                    Log.e(TAG, "MediaPlayer prepare timed out after " + PREPARE_TIMEOUT_MS + "ms");
                    playlistStartAttempted = false;
                    statusMessage = "MP4 không chuẩn bị xong sau 15 giây; có thể thử Play lại";
                    releasePlayer();
                    setPausedState();
                    updateNotification(statusMessage);
                }
                prepareTimeoutTask = null;
            };
            handler.postDelayed(prepareTimeoutTask, PREPARE_TIMEOUT_MS);
            candidate.prepareAsync();
        } catch (Exception error) {
            playerPreparing = false;
            playerPrepared = false;
            Log.e(TAG, "Unable to create or play silent playlist", error);
            playlistStartAttempted = false;
            statusMessage = "Không tạo/phát được MP4: " + error.getClass().getSimpleName()
                    + " - " + String.valueOf(error.getMessage());
            updateNotification(statusMessage);
            setPausedState();
        }
    }

    private int requestedTrackIndex() {
        return playlistPreparing && pendingTrackIndex >= 0
                ? pendingTrackIndex : currentTrackIndex;
    }

    /**
     * Fallback steering gesture recognition for cases where Android Auto sends
     * transport events directly to this MediaSession instead of CarAsistant's mirror.
     * A single NEXT is delayed by the double-click window; a double NEXT opens
     * CarAsistant voice without advancing the silent playlist.
     */
    private void handleSteeringNextTap(String reason) {
        long now = android.os.SystemClock.uptimeMillis();
        if (steeringNextPending && now - steeringLastNextUp <= STEERING_DOUBLE_CLICK_MS) {
            handler.removeCallbacks(pendingSteeringNext);
            steeringNextPending = false;
            steeringSecondNextTap();
            return;
        }
        steeringNextPending = true;
        steeringLastNextUp = now;
        handler.removeCallbacks(pendingSteeringNext);
        handler.postDelayed(pendingSteeringNext, STEERING_DOUBLE_CLICK_MS);
        Log.i(TAG, "Steering NEXT tap pending for double-click window: " + reason);
    }

    private void steeringSecondNextTap() {
        Log.i(TAG, "Steering double NEXT -> request CarAsistant voice assistant");
        sendBroadcast(new Intent(ACTION_CARASSISTANT_VOICE).setPackage(CARASSISTANT_PACKAGE));
    }

    private void handleSteeringNextKey(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() != 0 || steeringPressedKey != KeyEvent.KEYCODE_UNKNOWN) return;
            steeringSecondNextTap = steeringNextPending
                    && android.os.SystemClock.uptimeMillis() - steeringLastNextUp
                    <= STEERING_DOUBLE_CLICK_MS;
            if (steeringSecondNextTap) {
                handler.removeCallbacks(pendingSteeringNext);
                steeringNextPending = false;
            }
            steeringPressedKey = event.getKeyCode();
            steeringLongPressStarted = false;
            steeringLongPressTask = () -> startSteeringLongPress(steeringPressedKey);
            handler.postDelayed(steeringLongPressTask, STEERING_LONG_PRESS_MS);
            return;
        }
        if (event.getAction() != KeyEvent.ACTION_UP
                || steeringPressedKey == KeyEvent.KEYCODE_UNKNOWN) return;
        cancelSteeringLongPress();
        boolean wasLong = steeringLongPressStarted;
        steeringPressedKey = KeyEvent.KEYCODE_UNKNOWN;
        steeringLongPressStarted = false;
        if (wasLong) {
            steeringSecondNextTap = false;
        } else if (steeringSecondNextTap) {
            steeringSecondNextTap = false;
            steeringSecondNextTap();
        } else {
            handleSteeringNextTap("raw media-button NEXT");
        }
    }

    private void handleSteeringPreviousKey(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() != 0 || steeringPressedKey != KeyEvent.KEYCODE_UNKNOWN) return;
            steeringPressedKey = event.getKeyCode();
            steeringLongPressStarted = false;
            steeringLongPressTask = () -> startSteeringLongPress(steeringPressedKey);
            handler.postDelayed(steeringLongPressTask, STEERING_LONG_PRESS_MS);
            return;
        }
        if (event.getAction() != KeyEvent.ACTION_UP
                || steeringPressedKey == KeyEvent.KEYCODE_UNKNOWN) return;
        cancelSteeringLongPress();
        boolean wasLong = steeringLongPressStarted;
        steeringPressedKey = KeyEvent.KEYCODE_UNKNOWN;
        steeringLongPressStarted = false;
        if (!wasLong) requestPreviousTrack("Steering wheel PREVIOUS");
    }

    private void startSteeringLongPress(int key) {
        if (key == KeyEvent.KEYCODE_UNKNOWN || steeringPressedKey != key
                || steeringLongPressStarted) return;
        steeringLongPressStarted = true;
        long offset = (key == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                || key == KeyEvent.KEYCODE_MEDIA_REWIND) ? -SEEK_STEP_MS : SEEK_STEP_MS;
        seekBy(offset);
        steeringSeekRepeatTask = new Runnable() {
            @Override public void run() {
                if (steeringPressedKey != key || !steeringLongPressStarted) return;
                seekBy(offset);
                handler.postDelayed(this, STEERING_SEEK_INTERVAL_MS);
            }
        };
        handler.postDelayed(steeringSeekRepeatTask, STEERING_SEEK_INTERVAL_MS);
    }

    private void cancelSteeringLongPress() {
        if (steeringLongPressTask != null) handler.removeCallbacks(steeringLongPressTask);
        if (steeringSeekRepeatTask != null) handler.removeCallbacks(steeringSeekRepeatTask);
        steeringLongPressTask = null;
        steeringSeekRepeatTask = null;
    }

    private void requestNextTrack(String reason) {
        pauseRequested = false;
        int base = requestedTrackIndex();
        playTrack((base + 1) % 3, 0L, reason, true);
    }

    private void requestPreviousTrack(String reason) {
        pauseRequested = false;
        int base = requestedTrackIndex();
        playTrack((base + 2) % 3, 0L, reason, true);
    }

    private void clearPendingTrack() {
        pendingTrackIndex = -1;
        pendingPositionMs = 0L;
        pendingReason = null;
        pendingManualRequest = false;
    }

    private void pauseSilent(String reason, boolean userInitiated) {
        pauseRequested = true;
        if (userInitiated) userPaused = true;
        handler.removeCallbacks(playbackProgress);
        boolean wasRunning = windowRunning;
        if (player != null) {
            try { if (player.isPlaying()) player.pause(); } catch (RuntimeException ignored) { }
        }
        windowRunning = false;
        if (wasRunning) {
            setPausedState();
            Log.i(TAG, "Silent playlist paused: " + reason + ", positionMs=" + safeCurrentPosition());
        }
        if (session != null) session.setActive(!externalSessionPresent);
        if (!externalSessionPresent) showMediaNotification();
    }

    private void startPlaybackProgressUpdates() {
        handler.removeCallbacks(playbackProgress);
        handler.postDelayed(playbackProgress, 1000L);
    }

    private void seekBy(long offsetMs) {
        long target = Math.max(0L, Math.min(TRACK_DURATION_MS, safeCurrentPosition() + offsetMs));
        seekTo(target);
    }

    private void seekTo(long positionMs) {
        if (player == null) return;
        long target = Math.max(0L, Math.min(TRACK_DURATION_MS, positionMs));
        try {
            player.seekTo((int) target);
            publishPlaybackState(windowRunning
                    ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED);
            Log.i(TAG, "Silent playlist seek track=" + (currentTrackIndex + 1)
                    + ", positionMs=" + target);
        } catch (RuntimeException error) {
            Log.w(TAG, "Silent playlist seek rejected", error);
        }
    }

    private long safeCurrentPosition() {
        if (player == null) return 0L;
        try { return Math.max(0L, player.getCurrentPosition()); }
        catch (RuntimeException ignored) { return 0L; }
    }

    private int playlistSize() { return playlist == null || playlist.isEmpty() ? 3 : playlist.size(); }

    private int parseTrackIndex(String mediaId) {
        try { return Math.max(0, Integer.parseInt(mediaId.substring("silent_".length())) - 1); }
        catch (RuntimeException ignored) { return 0; }
    }

    private void publishQueue() {
        if (session == null) return;
        java.util.ArrayList<QueueItem> queue = new java.util.ArrayList<>(3);
        for (int i = 0; i < 3; i++) {
            android.media.MediaDescription description = new android.media.MediaDescription.Builder()
                    .setMediaId(String.format(java.util.Locale.US, "silent_%02d", i + 1))
                    .setTitle(String.format(java.util.Locale.US, "Media Im Lặng · %02d/03", i + 1))
                    .setSubtitle("30 phút · Không âm thanh")
                    .build();
            queue.add(new QueueItem(description, i));
        }
        session.setQueueTitle("Playlist Media Im Lặng · 3 bài");
        session.setQueue(queue);
        Log.i(TAG, "MediaSession queue published items=" + queue.size());
    }

    private void updateMetadata() {
        if (session == null) return;
        String title = String.format(java.util.Locale.US, "Media Im Lặng · %02d/%02d",
                currentTrackIndex + 1, playlistSize());
        session.setMetadata(new android.media.MediaMetadata.Builder()
                .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, "CarAsistant")
                .putString(android.media.MediaMetadata.METADATA_KEY_ALBUM, "Playlist media nền")
                .putString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID,
                        "silent_" + String.format(java.util.Locale.US, "%02d", currentTrackIndex + 1))
                .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, TRACK_DURATION_MS)
                .putLong(android.media.MediaMetadata.METADATA_KEY_TRACK_NUMBER, currentTrackIndex + 1)
                .putLong(android.media.MediaMetadata.METADATA_KEY_NUM_TRACKS, playlistSize())
                .build());
    }

    private void publishPlaybackState(int state) {
        if (session == null) return;
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
                | PlaybackState.ACTION_PLAY_FROM_MEDIA_ID | PlaybackState.ACTION_PREPARE_FROM_MEDIA_ID
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD
                | PlaybackState.ACTION_REWIND;
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(state, safeCurrentPosition(), state == PlaybackState.STATE_PLAYING ? 1f : 0f,
                        SystemClock.elapsedRealtime())
                .setBufferedPosition(TRACK_DURATION_MS)
                .setActiveQueueItemId(currentTrackIndex)
                .build());
    }

    private void setPausedState() {
        if (session != null) {
            session.setActive(!externalSessionPresent);
            updateMetadata();
            publishPlaybackState(PlaybackState.STATE_PAUSED);
            if (!externalSessionPresent) showMediaNotification();
        }
    }

    private void releasePlayer() {
        handler.removeCallbacks(playbackProgress);
        if (prepareTimeoutTask != null) {
            handler.removeCallbacks(prepareTimeoutTask);
            prepareTimeoutTask = null;
        }
        playerPrepared = false;
        playerPreparing = false;
        if (player != null) {
            try { player.setOnPreparedListener(null); } catch (RuntimeException ignored) { }
            try { player.setOnCompletionListener(null); } catch (RuntimeException ignored) { }
            try { player.setOnErrorListener(null); } catch (RuntimeException ignored) { }
            try { player.stop(); } catch (RuntimeException ignored) { }
            try { player.release(); } catch (RuntimeException ignored) { }
            player = null;
        }
        windowRunning = false;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "Media Im Lặng", NotificationManager.IMPORTANCE_LOW));
        }
    }

    private PendingIntent notificationAction(String action, int requestCode) {
        Intent intent = new Intent(this, SilentMediaBrowserService.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this, requestCode, intent, flags);
    }

    private Notification buildNotification() {
        boolean playing = windowRunning;
        Notification.Action primaryAction = new Notification.Action.Builder(
                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                playing ? "Tạm dừng" : "Phát",
                notificationAction(playing ? ACTION_NOTIFICATION_PAUSE : ACTION_NOTIFICATION_PLAY,
                        playing ? 6105 : 6104))
                .build();

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        builder.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Media Im Lặng")
                .setContentText(playing
                        ? String.format(java.util.Locale.US, "Đang phát playlist · %02d/03",
                                currentTrackIndex + 1)
                        : statusMessage)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_previous, "Trước",
                        notificationAction(ACTION_NOTIFICATION_PREVIOUS, 6106)).build())
                .addAction(primaryAction)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_next, "Tiếp",
                        notificationAction(ACTION_NOTIFICATION_NEXT, 6107)).build());

        if (session != null) {
            builder.setStyle(new Notification.MediaStyle()
                    .setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }
        return builder.build();
    }

    private void showMediaNotification() {
        if (externalSessionPresent) {
            stopForeground(true);
            return;
        }
        startForeground(NOTIFICATION_ID, buildNotification());
    }

    private void updateNotification(String text) {
        if (externalSessionPresent) {
            stopForeground(true);
            return;
        }
        statusMessage = text == null || text.trim().isEmpty()
                ? "Đã tạm dừng · Playlist media nền" : text;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification());
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        cancelSteeringLongPress();
        steeringNextPending = false;
        autoStartTask = null;
        playlistExecutor.shutdownNow();
        releasePlayer();
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        instance = null;
        super.onDestroy();
    }
}
