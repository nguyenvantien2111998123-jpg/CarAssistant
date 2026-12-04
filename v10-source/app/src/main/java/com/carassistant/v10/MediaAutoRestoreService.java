package com.carassistant.v10;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;

/**
 * Phone-display media recovery.
 *
 * After Android Auto's connected notification remains stable, launch the saved
 * source app on the phone's default display. The phone AccessibilityService
 * searches/selects the saved item and the MediaSession checkpoint is applied
 * only after the source reports the matching item. No V10 Display 2 or
 * HeadlessProjectionHost is created by this recovery path.
 */
public final class MediaAutoRestoreService extends Service {
    public static final String ACTION_RESTORE =
            "com.carassistant.v10.action.RESTORE_MEDIA_ON_AA_CONNECT";
    public static final String ACTION_AA_DISCONNECTED =
            "com.carassistant.v10.action.AA_DISCONNECTED";
    public static final String ACTION_BEGIN_AFTER_WYN =
            "com.carassistant.v10.action.BEGIN_MEDIA_AFTER_WYN";
    public static final String ACTION_WYN_LAUNCH_ACCEPTED =
            "com.carassistant.v10.action.WYN_LAUNCH_ACCEPTED";

    private static final String TAG = "CarAssistantMediaResume";
    private static final String CHANNEL = "carassistant_media_restore";
    private static final int NOTIFICATION_ID = 4038;
    private static final long INITIAL_SETTLE_MS = 2500L;
    private static final long AA_CONNECTION_POLL_MS = 1000L;
    private static final long SESSION_RETRY_MS = 500L;
    private static final long RESTORE_DEADLINE_MS = 15000L;
    private static final int MAX_LAUNCH_ATTEMPTS = 3;

    private static volatile MediaAutoRestoreService instance;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final RootShellSession launchShell = new RootShellSession();

    private String expectedPackage;
    private ComponentName expectedComponent;
    private long restoreStartedAt;
    private long lastLaunchAt;
    private int launchAttempts;
    private boolean launchInFlight;
    private boolean launchAccepted;
    private boolean completed;
    private boolean connectionStabilized;
    private boolean mediaRecoveryFinished;
    private boolean wynHomeScheduled;
    private boolean finishHomeInFlight;

    private final Runnable restoreDeadline = () -> {
        if (mediaRecoveryFinished || restoreStartedAt == 0L) return;
        long elapsed = SystemClock.elapsedRealtime() - restoreStartedAt;
        Log.w(TAG, "MEDIA_RESTORE_DEADLINE elapsedMs=" + elapsed
                + "; ending restore and sending final Home without further verification");
        finishMediaRecovery("restore_deadline_15s");
    };

    private final Runnable disconnectMonitor = new Runnable() {
        @Override public void run() {
            boolean connected = getSharedPreferences("carassistant_media_resume", MODE_PRIVATE)
                    .getBoolean("aa_connected", false);
            if (!connected) {
                handler.removeCallbacks(restoreAttempt);
                handler.removeCallbacks(connectionStabilizer);
                handler.removeCallbacks(restoreDeadline);
                handler.removeCallbacks(wynHomeAfter30Seconds);
                wynHomeScheduled = false;
                V10PaneWarmupHost.releaseIfHeadless(MediaAutoRestoreService.this);
                stopForeground(true);
                stopSelf();
                Log.i(TAG, "AA connected notification removed; phone-side recovery stopped");
                return;
            }
            handler.postDelayed(this, AA_CONNECTION_POLL_MS);
        }
    };

    private final Runnable connectionStabilizer = new Runnable() {
        @Override public void run() {
            boolean connected = getSharedPreferences("carassistant_media_resume", MODE_PRIVATE)
                    .getBoolean("aa_connected", false);
            if (!connected) {
                Log.i(TAG, "AA notification did not remain present for stabilization window");
                stopForeground(true);
                stopSelf();
                return;
            }
            connectionStabilized = true;
            Log.i(TAG, "AA connection stable; starting checkpoint media restore before WYN");
            beginMediaRecoveryBeforeWyn();
        }
    };

    private final Runnable wynHomeAfter30Seconds = () -> {
        wynHomeScheduled = false;
        if (!connectionStabilized) return;
        Log.i(TAG, "WYN_30S_ELAPSED; sending Home after media restore has already finished");
        RootShellSession.EXEC.execute(() -> {
            boolean homeSent = false;
            try {
                launchShell.run(5, "input keyevent 3");
                homeSent = true;
            } catch (RuntimeException error) {
                Log.w(TAG, "WYN Home keyevent failed; trying Android HOME intent", error);
                try {
                    launchShell.run(5,
                            "am start -a android.intent.action.MAIN -c android.intent.category.HOME");
                    homeSent = true;
                } catch (RuntimeException fallbackError) {
                    Log.e(TAG, "WYN Home fallback also failed", fallbackError);
                }
            }
            final boolean sent = homeSent;
            handler.post(() -> {
                Log.i(TAG, "WYN_HOME_RESULT sent=" + sent
                        + "; WYN phase complete after media-first startup");
            });
        });
    };

    private static final long WYN_WAIT_MS = 30000L;
    private static final long WYN_POST_HOME_DELAY_MS = 1000L;

    // Media restore is intentionally unlocked immediately after AA connection stabilizes.
    private boolean mediaPhaseUnlocked;

    private void beginMediaRecoveryBeforeWyn() {
        if (mediaRecoveryFinished || restoreStartedAt != 0L) return;
        mediaPhaseUnlocked = true;
        Log.i(TAG, "MEDIA_PHASE_STARTED; WYN will launch only after media attempt and final Home");
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("automation_owner", "MEDIA_RESTORE")
                .putString("phase", "waiting_for_phone_app")
                .apply();
        Log.i(TAG, "WYN_HOME_CONFIRMED; 1000ms post-Home delay elapsed; starting checkpoint restore");
        if (TextUtils.isEmpty(expectedPackage)) {
            finishMediaRecovery("no_real_media_checkpoint");
        } else {
            beginRestoreDeadline();
            handler.post(restoreAttempt);
        }
    }

    private final Runnable restoreAttempt = new Runnable() {
        @Override public void run() {
            if (!mediaPhaseUnlocked) {
                Log.d(TAG, "MEDIA_RESTORE_BLOCKED; AA media-first phase has not been unlocked");
                return;
            }
            if (completed || !connectionStabilized) return;
            if (TextUtils.isEmpty(expectedPackage)) {
                finishMediaRecovery("no_real_media_checkpoint");
                return;
            }
            if (!getSharedPreferences("carassistant_media_resume", MODE_PRIVATE)
                    .getBoolean("aa_connected", false)) {
                Log.i(TAG, "AA is no longer connected; refusing media recovery");
                return;
            }

            if (!launchAccepted) {
                if (!launchInFlight) launchSourceAppOnPhone();
                return;
            }

            if (MediaSessionBridge.isCheckpointMediaReady(
                    MediaAutoRestoreService.this, expectedPackage)) {
                boolean autoplay = getSharedPreferences("media_autoplay", MODE_PRIVATE)
                        .getBoolean("enabled", true);
                boolean positionRestoreComplete = MediaSessionBridge.applyCheckpoint(
                        MediaAutoRestoreService.this, expectedPackage, autoplay);

                // Return Home immediately once the saved item, seek position and
                // requested PLAY/PAUSE state are all restored. No background verifier.
                if (positionRestoreComplete) {
                    completed = true;
                    getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                            .putString("phase", "verified_phone_restore_complete")
                            .putBoolean("content_restore_requested", false)
                            .putBoolean("pending_projection_restore", false)
                            .remove("target_package")
                            .remove("query")
                            .remove("target_display_id")
                            .remove("started_at")
                            .remove("search_submitted_at")
                            .remove("youtube_history_stage")
                            .apply();
                    finishMediaRecovery("restore_success");
                    Log.i(TAG, "VERIFIED_PHONE_RESTORE source=" + expectedPackage
                            + ", requestedState=" + (autoplay ? "PLAY" : "PAUSE")
                            + "; Home sent immediately after checkpoint restore");
                    return;
                }
            }

            long elapsed = restoreStartedAt == 0L ? 0L
                    : SystemClock.elapsedRealtime() - restoreStartedAt;
            long remaining = RESTORE_DEADLINE_MS - elapsed;
            if (remaining > 0L) {
                handler.postDelayed(this, Math.min(SESSION_RETRY_MS, remaining));
            } else {
                finishMediaRecovery("restore_deadline_15s");
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        createNotificationChannel();
        startForeground(NOTIFICATION_ID, buildNotification(
                "Đang chờ Android Auto ổn định"));
    }

    /** Called by MediaSessionBridge when active sessions or source metadata change. */
    public static void notifyMediaSessionsChanged() {
        MediaAutoRestoreService service = instance;
        if (service != null) service.handler.post(service.restoreAttempt);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "CarAsistant media controller", NotificationManager.IMPORTANCE_LOW));
        }
    }

    private Notification buildNotification(String message) {
        if (Build.VERSION.SDK_INT >= 26) {
            return new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_aacast)
                    .setContentTitle("CarAsistant Media")
                    .setContentText(message)
                    .setOngoing(true)
                    .build();
        }
        return new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_aacast)
                .setContentTitle("CarAsistant Media")
                .setContentText(message)
                .setOngoing(true)
                .build();
    }

    private void updateForegroundStatus(String message) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification(message));
    }

    /**
     * Stop phone-side search/play automation when the restore finishes or the
     * 15-second deadline expires. No background checkpoint verification continues.
     */
    private void markAccessibilityRestoreComplete(String reason) {
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("phase", "restore_finished_" + reason)
                .putBoolean("content_restore_requested", false)
                .putBoolean("pending_projection_restore", false)
                .putBoolean("mini_engine_active", false)
                .putString("automation_owner", "HOME_HANDOFF")
                .putBoolean("accessibility_selection_done", true)
                .remove("target_package")
                .remove("query")
                .remove("target_display_id")
                .remove("started_at")
                .remove("search_submitted_at")
                .remove("youtube_history_stage")
                .apply();
        MediaPlaybackAccessibilityService.stopAutomationForHandoff();
        Log.i(TAG, "PHONE_AUTOMATION_STOPPED reason=" + reason
                + "; checkpoint recovery is finished");
    }

    /** Send Home after the media attempt, then publish the projection-ready state. */
    private void finishMediaRecovery(String reason) {
        if (mediaRecoveryFinished || finishHomeInFlight) return;
        mediaRecoveryFinished = true;
        finishHomeInFlight = true;
        completed = true;
        handler.removeCallbacks(restoreAttempt);
        handler.removeCallbacks(restoreDeadline);
        handler.removeCallbacks(wynHomeAfter30Seconds);
        markAccessibilityRestoreComplete(reason);
        updateForegroundStatus("Đưa ứng dụng media về nền");

        // Always send Home after the restore attempt, including timeout/failure paths.
        // This backgrounds the source task without force-stopping or removing it.
        RootShellSession.EXEC.execute(() -> {
            long homeStartedAt = SystemClock.elapsedRealtime();
            boolean homeSent = false;
            try {
                launchShell.run(5, "input keyevent 3");
                homeSent = true;
            } catch (RuntimeException error) {
                Log.w(TAG, "Final media Home keyevent failed; trying Android HOME intent", error);
                try {
                    launchShell.run(5,
                            "am start -a android.intent.action.MAIN -c android.intent.category.HOME");
                    homeSent = true;
                } catch (RuntimeException fallbackError) {
                    Log.e(TAG, "Final media Home fallback also failed", fallbackError);
                }
            }

            long homeCompletedAt = SystemClock.elapsedRealtime();
            Log.i(TAG, "MEDIA_HOME_COMPLETED; homeCommandMs="
                    + (homeCompletedAt - homeStartedAt) + "; homeSent=" + homeSent);
            final boolean sent = homeSent;
            handler.post(() -> completeMediaRecoveryAfterHome(reason, sent));
        });
    }

    /** Launch WYN after AA media-projection readiness has been published to V10CarActivity. */
    private void launchWynAfterProjectionReady(String reason) {
        RootShellSession.EXEC.execute(() -> {
            boolean aaStillConnected = getSharedPreferences("carassistant_media_resume", MODE_PRIVATE)
                    .getBoolean("aa_connected", false);
            boolean wynEnabled = getSharedPreferences("wyn_auto_start", MODE_PRIVATE)
                    .getBoolean("enabled", true);
            boolean launched = aaStillConnected && wynEnabled && launchWynInCurrentShell();
            if (!aaStillConnected || !wynEnabled) {
                Log.i(TAG, "WYN launch skipped; aaConnected=" + aaStillConnected
                        + "; wynEnabled=" + wynEnabled);
            }
            final boolean launchConfirmed = launched;
            handler.post(() -> {
                if (launchConfirmed && getSharedPreferences("carassistant_media_resume", MODE_PRIVATE)
                        .getBoolean("aa_connected", false)) {
                    getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                            .putString("automation_owner", "WYN_ACTIVE").commit();
                    wynHomeScheduled = true;
                    handler.removeCallbacks(wynHomeAfter30Seconds);
                    handler.postDelayed(wynHomeAfter30Seconds, WYN_WAIT_MS);
                    Log.i(TAG, "WYN_LAUNCH_ACCEPTED; starting exact 30000ms Home timer; reason="
                            + reason);
                } else if (!launchConfirmed) {
                    Log.w(TAG, "WYN_NOT_LAUNCHED_AFTER_MEDIA; no 30-second timer will be started");
                }
            });
        });
    }

    /** Launch WYN in the already-running RootShellSession task, without another queue hop. */
    private boolean launchWynInCurrentShell() {
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("automation_owner", "WYN_LOADING").commit();
        getSharedPreferences("wyn_auto_start", MODE_PRIVATE).edit()
                .putBoolean("background_after_load", false)
                .putBoolean("waiting_for_home_screen", false)
                .remove("launch_requested_elapsed")
                .remove("launch_accepted_elapsed")
                .remove("home_deadline_elapsed")
                .remove("home_at")
                .commit();

        boolean launched = false;
        String output = "";
        try {
            output = launchShell.run(5,
                    "am start --user 0 --display 0 "
                            + "-n 'com.wynauto.wyn/com.wynauto.wyn.MainActivity'");
            launched = isWynLaunchConfirmed(output);
            Log.i(TAG, "WYN same-shell explicit launch result=" + launched + "; output=" + output);
        } catch (RuntimeException firstError) {
            Log.w(TAG, "WYN same-shell explicit Activity launch failed; trying launcher intent",
                    firstError);
        }

        if (!launched) {
            try {
                output = launchShell.run(5,
                        "am start --user 0 --display 0 "
                                + "-a android.intent.action.MAIN "
                                + "-c android.intent.category.LAUNCHER "
                                + "-p com.wynauto.wyn");
                launched = isWynLaunchConfirmed(output);
                Log.i(TAG, "WYN same-shell launcher fallback result=" + launched
                        + "; output=" + output);
            } catch (RuntimeException fallbackError) {
                Log.e(TAG, "WYN same-shell launcher fallback failed", fallbackError);
            }
        }

        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("automation_owner", launched ? "WYN_ACTIVE" : "WYN_LAUNCH_FAILED")
                .commit();
        if (launched) {
            Log.i(TAG, "WYN_LAUNCH_CONFIRMED_IN_MEDIA_SHELL");
        }
        return launched;
    }

    private static boolean isWynLaunchConfirmed(String output) {
        return output != null
                && (output.contains("Starting: Intent")
                    || output.contains("Warning: Activity not started"))
                && !output.contains("Error:") && !output.contains("Exception");
    }

    private void completeMediaRecoveryAfterHome(String reason, boolean homeSent) {
        finishHomeInFlight = false;
        android.content.SharedPreferences.Editor projection =
                getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                        .putBoolean("media_projection_ready", !TextUtils.isEmpty(expectedPackage))
                        .putString("media_projection_result", reason)
                        .putLong("media_projection_ready_at", System.currentTimeMillis())
                        .putBoolean("pending_projection_restore", false)
                        .putBoolean("content_restore_requested", false);
        if (!TextUtils.isEmpty(expectedPackage)) {
            ComponentName component = expectedComponent;
            if (component == null) {
                component = MediaSessionBridge.getCheckpointTaskComponent(this);
            }
            if (component == null) {
                Intent launch = getPackageManager().getLaunchIntentForPackage(expectedPackage);
                component = launch == null ? null : launch.getComponent();
            }
            projection.putString("media_projection_package", expectedPackage);
            if (component != null && expectedPackage.equals(component.getPackageName())) {
                projection.putString("media_projection_component", component.flattenToString());
            } else {
                projection.remove("media_projection_component");
            }
        } else {
            projection.remove("media_projection_package")
                    .remove("media_projection_component");
        }
        projection.commit();

        updateForegroundStatus("Đã kết thúc khôi phục media");
        V10CarActivity.notifyMediaProjectionReady();
        Log.i(TAG, "MEDIA_RECOVERY_FINISHED reason=" + reason
                + "; projectionReady=" + !TextUtils.isEmpty(expectedPackage)
                + "; finalHomeSent=" + homeSent
                + "; source task remains in background");

        // Preserve the established order: publish media projection readiness to
        // the AA activity first, then launch WYN. This prevents the late projection
        // callback from racing with WYN's popup capture/display initialization.
        if (getSharedPreferences("carassistant_media_resume", MODE_PRIVATE)
                .getBoolean("aa_connected", false)) {
            getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                    .putString("automation_owner", "WYN_START_PENDING").commit();
            launchWynAfterProjectionReady(reason);
        }
    }

    private void beginRestoreDeadline() {
        if (restoreStartedAt != 0L || mediaRecoveryFinished) return;
        restoreStartedAt = SystemClock.elapsedRealtime();
        handler.removeCallbacks(restoreDeadline);
        handler.postDelayed(restoreDeadline, RESTORE_DEADLINE_MS);
        Log.i(TAG, "MEDIA_RESTORE_TIMER_STARTED maxMs=" + RESTORE_DEADLINE_MS
                + "; source=" + expectedPackage + "; startsAt=restore_phase_entry");
    }

    private void launchSourceAppOnPhone() {
        if (launchAttempts >= MAX_LAUNCH_ATTEMPTS) {
            Log.e(TAG, "Phone source launch exhausted retries for " + expectedPackage);
            finishMediaRecovery("source_launch_retries_exhausted");
            return;
        }

        Intent launchIntent = getPackageManager().getLaunchIntentForPackage(expectedPackage);
        expectedComponent = launchIntent == null ? null : launchIntent.getComponent();
        if (expectedComponent == null) {
            expectedComponent = MediaSessionBridge.getCheckpointTaskComponent(this);
        }
        if (expectedComponent == null
                || !expectedPackage.equals(expectedComponent.getPackageName())) {
            Log.e(TAG, "No launchable source Activity for " + expectedPackage);
            finishMediaRecovery("source_activity_unavailable");
            return;
        }

        launchAttempts++;
        lastLaunchAt = SystemClock.elapsedRealtime();
        launchInFlight = true;

        // The source app is about to be brought back to the phone for Accessibility.
        // Invalidate only V10's cached Display 2 task marker so the next media-card
        // tap re-checks/moves the real phone task instead of assuming it is still there.
        V10DisplayController.get(this, HeadlessProjectionHost.DISPLAY_INDEX).markNotLaunched();

        String query = joinTitleArtist(MediaSessionBridge.getCheckpointTitle(this),
                MediaSessionBridge.getCheckpointArtist(this));
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("target_package", expectedPackage)
                .putString("query", query)
                .putString("phase", TextUtils.isEmpty(query) ? "await_session" : "search")
                .putInt("target_display_id", 0)
                .putLong("started_at", System.currentTimeMillis())
                .putLong("search_submitted_at", 0L)
                .putInt("youtube_history_stage", 0)
                .putBoolean("mini_engine_active", false)
                .putBoolean("content_restore_requested", true)
                .putBoolean("pending_projection_restore", false)
                .apply();

        updateForegroundStatus("Đang mở " + expectedPackage + " trên màn hình điện thoại");
        final ComponentName component = expectedComponent;
        final int userId = android.os.Process.myUid() / 100000;
        RootShellSession.EXEC.execute(() -> {
            boolean accepted = false;
            String output = "";
            try {
                String command = "am start --user " + userId + " --display 0 -n '"
                        + component.flattenToString() + "'";
                output = launchShell.run(12, command);
                accepted = true;
            } catch (RuntimeException error) {
                Log.w(TAG, "Root launch on phone display failed for " + expectedPackage, error);
            }
            final boolean launchResult = accepted;
            final String launchOutput = output;
            handler.post(() -> {
                launchInFlight = false;
                launchAccepted = launchResult;
                if (launchResult) {
                    Log.i(TAG, "Source app launched on phone display 0: "
                            + component.flattenToString() + " output=" + launchOutput);
                    handler.postDelayed(restoreAttempt, SESSION_RETRY_MS);
                } else if (launchAttempts < MAX_LAUNCH_ATTEMPTS) {
                    long delay = Math.max(1000L,
                            5000L - (SystemClock.elapsedRealtime() - lastLaunchAt));
                    handler.postDelayed(restoreAttempt, delay);
                } else {
                    Log.e(TAG, "Source app launch failed after all retries; checkpoint retained");
                    finishMediaRecovery("source_launch_failed");
                }
            });
        });
    }

    private static String joinTitleArtist(String title, String artist) {
        if (TextUtils.isEmpty(title)) return "";
        if (TextUtils.isEmpty(artist) || title.toLowerCase(java.util.Locale.ROOT)
                .contains(artist.toLowerCase(java.util.Locale.ROOT))) return title;
        return title + " " + artist;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_RESTORE : intent.getAction();
        if (ACTION_WYN_LAUNCH_ACCEPTED.equals(action)) {
            if (!connectionStabilized || wynHomeScheduled) {
                Log.w(TAG, "Ignoring WYN launch acknowledgement; flow is not ready or timer exists");
                return START_STICKY;
            }
            getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                    .putString("automation_owner", "WYN_ACTIVE").commit();
            wynHomeScheduled = true;
            Log.i(TAG, "WYN_LAUNCH_ACCEPTED; starting exact 30000ms Home timer");
            handler.postDelayed(wynHomeAfter30Seconds, WYN_WAIT_MS);
            return START_STICKY;
        }
        if (ACTION_BEGIN_AFTER_WYN.equals(action)) {
            if (!connectionStabilized) {
                Log.w(TAG, "Media start requested before AA connection stabilized; ignoring");
                return START_STICKY;
            }
            beginMediaRecoveryBeforeWyn();
            return START_STICKY;
        }
        if (ACTION_AA_DISCONNECTED.equals(action)) {
            getSharedPreferences("carassistant_media_resume", MODE_PRIVATE).edit()
                    .putBoolean("aa_connected", false).apply();
            handler.removeCallbacks(restoreAttempt);
            handler.removeCallbacks(disconnectMonitor);
            handler.removeCallbacks(connectionStabilizer);
            handler.removeCallbacks(restoreDeadline);
            handler.removeCallbacks(wynHomeAfter30Seconds);
            wynHomeScheduled = false;
            V10PaneWarmupHost.releaseIfHeadless(this);
            stopForeground(true);
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        handler.removeCallbacks(restoreAttempt);
        handler.removeCallbacks(disconnectMonitor);
        handler.removeCallbacks(connectionStabilizer);
        completed = false;
        connectionStabilized = false;
        mediaRecoveryFinished = false;
        mediaPhaseUnlocked = false;
        wynHomeScheduled = false;
        finishHomeInFlight = false;
        handler.removeCallbacks(wynHomeAfter30Seconds);
        boolean paneWarm = V10PaneWarmupHost.start(this);
        Log.i(TAG, "Visible media pane prewarm at AA connect=" + paneWarm);
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putBoolean("media_projection_ready", false)
                .putString("automation_owner", "MEDIA_RESTORE")
                .putBoolean("home_wyn_receiver_claimed", false)
                .remove("media_projection_package")
                .remove("media_projection_component")
                .apply();
        launchInFlight = false;
        launchAccepted = false;
        launchAttempts = 0;
        lastLaunchAt = 0L;
        restoreStartedAt = 0L;
        handler.removeCallbacks(restoreDeadline);

        expectedPackage = MediaSessionBridge.getCheckpointPackage(this);
        if (TextUtils.isEmpty(expectedPackage)) {
            expectedPackage = MediaSessionBridge.getLastKnownPackage(this);
        }
        // Defensive guard for checkpoints written by older builds: the silent helper
        // must never be launched by the content-restore workflow.
        if ("com.carassistant.mediaimlang".equals(expectedPackage)) {
            Log.i(TAG, "Ignoring legacy Media Im Lang restore checkpoint");
            expectedPackage = null;
        }

        if (TextUtils.isEmpty(expectedPackage) || getPackageName().equals(expectedPackage)
                || !expectedPackage.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) {
            // No media checkpoint: do not synthesize playback. End this workflow
            // cleanly; the independent completion receiver handles WYN afterward.
            expectedPackage = null;
            Log.i(TAG, "No media checkpoint; media recovery has nothing to restore");
            updateForegroundStatus("Không có media cần khôi phục");
            handler.post(disconnectMonitor);
            handler.postDelayed(connectionStabilizer, INITIAL_SETTLE_MS);
            return START_STICKY;
        }

        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putString("phase", "waiting_for_phone_app")
                .putBoolean("pending_projection_restore", false)
                .putBoolean("content_restore_requested", false)
                .remove("target_package")
                .remove("query")
                .remove("target_display_id")
                .remove("search_submitted_at")
                .remove("youtube_history_stage")
                .apply();

        updateForegroundStatus("Đang chờ Android Auto ổn định trước khi mở ứng dụng nguồn");
        handler.post(disconnectMonitor);
        handler.postDelayed(connectionStabilizer, INITIAL_SETTLE_MS);
        Log.i(TAG, "AA reconnect received; waiting 2.5 seconds of stable notification, then "
                + "restore source media on phone display 0 before launching WYN: source="
                + expectedPackage);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(restoreAttempt);
        handler.removeCallbacks(disconnectMonitor);
        handler.removeCallbacks(connectionStabilizer);
        handler.removeCallbacks(restoreDeadline);
        handler.removeCallbacks(wynHomeAfter30Seconds);
        launchShell.destroy();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
