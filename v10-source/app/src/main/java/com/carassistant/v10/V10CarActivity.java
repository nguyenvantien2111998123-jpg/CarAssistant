
package com.carassistant.v10;

import android.Manifest;
import android.content.ComponentName;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.os.Build;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.content.Intent;
import android.net.Uri;
import android.content.pm.ResolveInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.carassistant.v10.voice.MediaSearchUriBuilder;
import com.carassistant.v10.voice.VoiceAssistantController;
import com.carassistant.v10.voice.VoiceCommandRouter;
import com.carassistant.v10.voice.VoiceCommandParser;

import com.google.android.apps.auto.sdk.CarActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class V10CarActivity
        extends CarActivity {
    private static volatile V10CarActivity activeCarActivity;

    private final BroadcastReceiver wynDisplaySettingsReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!resumed) return;
            updateMediaCard(MediaSessionBridge.getSnapshot());
            updateFloatingTouchWarningIcon();
            MediaSessionBridge.onWynDisplaySettingsChanged();
        }
    };

    public static void notifyWynWarningChanged() {
        V10CarActivity activity = activeCarActivity;
        if (activity != null) activity.handler.post(activity::updateWynWarningViews);
    }

    /** Called when phone-side media recovery has a task ready for the AA projection pane. */
    public static void notifyMediaProjectionReady() {
        V10CarActivity activity = activeCarActivity;
        if (activity != null) activity.handler.post(activity::projectReadyMediaOnSecondaryDisplay);
    }

    private boolean projectReadyMediaOnSecondaryDisplay() {
        if (!resumed || rightPaneSession == null) return false;
        android.content.SharedPreferences prefs =
                getSharedPreferences("media_autoplay", MODE_PRIVATE);
        if (!prefs.getBoolean("media_projection_ready", false)) return false;

        String packageName = prefs.getString("media_projection_package",
                MediaSessionBridge.getCheckpointPackage(this));
        if (TextUtils.isEmpty(packageName)) return false;

        ComponentName component = ComponentName.unflattenFromString(
                prefs.getString("media_projection_component", ""));
        if (component == null || !packageName.equals(component.getPackageName())) {
            component = MediaSessionBridge.getCheckpointTaskComponent(this);
        }
        if (component == null || !packageName.equals(component.getPackageName())) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
            component = launch == null ? null : launch.getComponent();
        }
        if (component == null || !packageName.equals(component.getPackageName())) {
            Log.w("CarAssistantMediaResume",
                    "Media recovery is ready but no launchable task component exists for " + packageName);
            return false;
        }

        // The visible pane was prewarmed on AA connection. Move the existing phone
        // task into that already-created display instead of showing a blank cold-start pane.
        launchActiveMediaProjection(component);
        prefs.edit().putBoolean("media_projection_ready", false)
                .remove("media_projection_package")
                .remove("media_projection_component")
                .apply();
        Log.i("CarAssistantMediaResume", "READY_MEDIA_PROJECTED_ON_V10 package="
                + packageName + "; display=" + rightPaneSession.getDisplayId()
                + "; result=" + prefs.getString("media_projection_result", "unknown"));
        return true;
    }

    private void updateWynWarningViews() {
        if (!resumed) return;
        updateMediaCard(MediaSessionBridge.getSnapshot());
        updateFloatingTouchWarningIcon();
    }

    private final Handler handler =
            new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private FrameLayout projectionLayer;
    private V10DualPaneHome dualPaneHome;
    private LinearLayout launcherLayer;
    private LinearLayout dashboard;
    private LinearLayout appPanel;
    private LinearLayout dock;
    private TextureView textureView;
    private TextureView rightTextureView;
    private V10ProjectionSession session;
    private CarAssistantKeyboardController keyboardController;
    private FrameLayout appProjectionLayer;
    private TextureView appTextureView;
    private V10ProjectionSession backgroundSession;
    private V10ProjectionSession rightPaneSession;
    private ComponentName activeRightPaneTarget;
    private ComponentName activeBackgroundTarget;
    private TextView dashboardVoiceButton;
    private ImageView mediaArtwork;
    private Bitmap mediaArtworkBitmap;
    private boolean mediaArtworkBitmapOwned;
    private Bitmap floatingTouchIconBitmap;
    private TextView mediaTitle;
    private TextView mediaArtist;
    private LinearLayout mediaCard;
    private LinearLayout dashboardSidebar;
    private final Runnable drivingChromeAutoHide = this::hideDrivingChrome;
    private final MediaSessionBridge.Listener mediaSessionListener = this::updateMediaCard;
    private TextView floatingVoiceButton;
    private TextView voiceTranscriptView;
    private VoiceAssistantController voiceAssistantController;
    private MiniAccessEngine miniAccessEngine;

    private TextView floatingTouchKey;
    private LinearLayout floatingMenu;
    private FrameLayout taskSwitcherLayer;
    private LinearLayout taskSwitcherList;
    private static final class ProjectedTaskEntry {
        final ComponentName component; final V10ProjectionSession owner; final int displayIndex;
        ProjectedTaskEntry(ComponentName component, V10ProjectionSession owner, int displayIndex) {
            this.component = component; this.owner = owner; this.displayIndex = displayIndex;
        }
    }
    private final ArrayList<ProjectedTaskEntry> projectedTaskHistory = new ArrayList<>();
    private V10ProjectionSession activeInputSession;

    private boolean floatingDragging;
    private float floatingDownRawX;
    private float floatingDownRawY;
    private int floatingStartX;
    private int floatingStartY;
    private long floatingDownTime;

    private TextView clock;
    private TextView date;

    private boolean resumed;

    private ComponentName activeTarget;

    // Remember which Home pane supplied the task currently expanded on Display 2.
    private static final String RETURN_PANE_TARGET = "fullscreen_return_pane_target";
    private static final String RETURN_PANE_LEFT = "fullscreen_return_pane_left";
    private ComponentName fullscreenReturnTarget;
    private boolean fullscreenReturnLeft;
    private boolean fullscreenPaneActive;
    private boolean fullscreenPaneLeft;

    // Voice commands launched from Home follow the pane most recently touched/selected.
    // Default to the larger right pane until the user interacts with either pane.
    private boolean activeVoiceLeftPane;

    private final ArrayList<AppInfo> apps =
            new ArrayList<>();

    private final Runnable clockTicker =
            new Runnable() {
                @Override
                public void run() {
                    updateClock();

                    if (resumed) {
                        handler.postDelayed(
                                this,
                                1000);
                    }
                }
            };

    private final Runnable targetPoller =
            new Runnable() {
                @Override
                public void run() {
                    if (!resumed) {
                        return;
                    }

                    ComponentName target = V10SessionStore.getTarget(V10CarActivity.this);
                    if (target != null && !target.equals(activeTarget)) launchProjection(target);

                    ComponentName backgroundTarget = V10SessionStore.getBackgroundTarget(V10CarActivity.this);
                    if (backgroundTarget != null && !backgroundTarget.equals(activeBackgroundTarget)) {
                        launchBackgroundProjection(backgroundTarget);
                    } else if (backgroundTarget == null && activeBackgroundTarget != null) {
                        stopBackgroundProjection();
                    }

                    ComponentName rightPaneTarget = V10SessionStore.getRightPaneTarget(V10CarActivity.this);
                    if (rightPaneTarget != null && !rightPaneTarget.equals(activeRightPaneTarget)) {
                        launchRightPaneProjection(rightPaneTarget);
                    } else if (rightPaneTarget == null && activeRightPaneTarget != null) {
                        stopRightPaneProjection();
                    }

                    handler.postDelayed(
                            this,
                            500);
                }
            };

    private void applyChrome() {
        try {
            getCarUiController()
                    .getStatusBarController()
                    .hideAppHeader();

            getCarUiController()
                    .getMenuController()
                    .hideMenuButton();

        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public void onCreate(
            Bundle state) {

        setTheme(
                R.style.Theme_AACast);

        super.onCreate(state);

        setIgnoreConfigChanges(-1);

        V10SessionStore
                .setCurrentActivity(this);
        V10SessionStore.markCarActivityOpened(this);

        IntentFilter wynSettingsFilter =
                new IntentFilter("com.carassistant.v10.ACTION_WYN_DISPLAY_SETTINGS_CHANGED");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(wynDisplaySettingsReceiver, wynSettingsFilter,
                    Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(wynDisplaySettingsReceiver, wynSettingsFilter);
        }

        applyChrome();

    }

    @Override
    public void onResume() {

        super.onResume();

        resumed = true;
        activeCarActivity = this;
        Log.i("GeminiCommandTrace", "V10CarActivity.onResume - Android Auto CarAsistant entry active");
        GeminiCommandLogCapture.onCarActivityResumed();

        applyChrome();

        if (root == null) {
            buildUi();
            attachProjection();
        }
        MediaSessionBridge.addListener(mediaSessionListener);
        updateMediaCard(MediaSessionBridge.getSnapshot());

        if (voiceAssistantController == null) {
            voiceAssistantController = new VoiceAssistantController(
                    this,
                    (listening, status, transcript, showTranscript) -> {
                        String icon = listening ? "🔴" : "🎙";
                        float scale = listening ? 1.10f : 1.0f;
                        if (dashboardVoiceButton != null) {
                            dashboardVoiceButton.setText(icon);
                            dashboardVoiceButton.setContentDescription(status);
                            dashboardVoiceButton.setScaleX(scale);
                            dashboardVoiceButton.setScaleY(scale);
                            dashboardVoiceButton.setAlpha(listening ? 0.82f : 1.0f);
                        }
                        if (floatingVoiceButton != null) {
                            floatingVoiceButton.setText(icon);
                            floatingVoiceButton.setContentDescription(status);
                            floatingVoiceButton.setScaleX(scale);
                            floatingVoiceButton.setScaleY(scale);
                            floatingVoiceButton.setAlpha(listening ? 0.82f : 1.0f);
                        }
                        if (voiceTranscriptView != null) {
                            String words = transcript == null ? "" : transcript.trim();
                            voiceTranscriptView.setText(words);
                            voiceTranscriptView.setVisibility(showTranscript && !words.isEmpty()
                                    ? View.VISIBLE : View.GONE);
                            if (showTranscript && !words.isEmpty()) {
                                voiceTranscriptView.setSelected(true);
                                voiceTranscriptView.bringToFront();
                            }
                        }
                    },
                    new VoiceCommandRouter(new VoiceCommandRouter.Host() {
                        @Override
                        public String openApp(String spokenName, VoiceCommandParser.TargetScreen targetScreen) {
                            return openAppByVoice(spokenName, targetScreen);
                        }

                        @Override
                        public String openVoiceTask(String category, String query, String explicitProvider, VoiceCommandParser.TargetScreen targetScreen) {
                            if ("navigation".equals(category) || "nearby".equals(category)) {
                                AppInfo selectedApp = null;
                                if (explicitProvider != null && !explicitProvider.trim().isEmpty()) {
                                    selectedApp = findAppByVoice(explicitProvider);
                                } else {
                                    ComponentName configured = V10SessionStore.getDefaultVoiceApp(
                                            V10CarActivity.this, "navigation");
                                    if (configured != null) {
                                        selectedApp = findAppByVoice(appLabelForComponent(configured));
                                        if (selectedApp == null) {
                                            for (AppInfo app : apps) {
                                                if (configured.getPackageName().equals(app.component.getPackageName())) {
                                                    selectedApp = app;
                                                    break;
                                                }
                                            }
                                        }
                                    } else {
                                        String[] candidates = new String[]{"Google Maps", "Vietmap", "Navitel", "Maps"};
                                        for (String candidate : candidates) {
                                            selectedApp = findAppByVoice(candidate);
                                            if (selectedApp != null) break;
                                        }
                                    }
                                }
                                if (selectedApp == null) return null;
                                V10ProjectionSession targetSession = launchVoiceProjection(selectedApp.component, targetScreen, true);
                                if (query != null && !query.trim().isEmpty() && targetSession != null) {
                                    String mapUri = buildMapUri(selectedApp.component, query,
                                            "nearby".equals(category));
                                    if (mapUri != null) {
                                        dispatchVoiceViewIntent(targetSession,
                                                selectedApp.component.getPackageName(), mapUri);
                                    }
                                }
                                return selectedApp.name;
                            }

                            if ("music".equals(category) || "video".equals(category)) {
                                ComponentName selected = null;
                                String selectedLabel = null;

                                // Media must be visible on the car-side secondary projection display
                                // (session/display 1), not the hidden ImageReader-only virtual display.
                                if (explicitProvider != null && !explicitProvider.trim().isEmpty()) {
                                    String normalizedProvider = VoiceCommandParser.normalize(explicitProvider);
                                    if ("youtube".equals(normalizedProvider)) {
                                        // "on YouTube" is the generic video-provider wording. Respect the
                                        // user's configured video app even when it is ReVanced/Morphe or
                                        // another selected variant; don't pick an arbitrary installed copy.
                                        ComponentName configured = V10SessionStore.getDefaultVoiceApp(
                                                V10CarActivity.this, "video");
                                        if (configured == null) {
                                            configured = V10SessionStore.getDefaultVoiceApp(
                                                    V10CarActivity.this, category);
                                        }
                                        if (configured != null) {
                                            selected = configured;
                                            selectedLabel = appLabelForComponent(configured);
                                        } else {
                                            AppInfo explicitApp = findAppByVoice("youtube");
                                            if (explicitApp == null) return null;
                                            selected = explicitApp.component;
                                            selectedLabel = explicitApp.name;
                                        }
                                    } else {
                                        // Explicit names such as YouTube Music Morphe, YouTube Morphe,
                                        // YouTube ReVanced and Zing MP3 resolve to that exact installed app.
                                        AppInfo explicitApp = findAppByVoice(explicitProvider);
                                        if (explicitApp == null) return null;
                                        selected = explicitApp.component;
                                        selectedLabel = explicitApp.name;
                                    }
                                } else {
                                    selected = V10SessionStore.getDefaultVoiceApp(
                                            V10CarActivity.this, category);
                                    if (selected != null) {
                                        selectedLabel = appLabelForComponent(selected);
                                    } else {
                                        String[] candidates = "music".equals(category)
                                                ? new String[]{"Zing MP3", "Spotify", "YouTube Music", "NhacCuaTui"}
                                                : new String[]{"YouTube"};
                                        for (String candidate : candidates) {
                                            AppInfo app = findAppByVoice(candidate);
                                            if (app != null) {
                                                selected = app.component;
                                                selectedLabel = app.name;
                                                break;
                                            }
                                        }
                                    }
                                }

                                if (selected == null) return null;
                                String mediaUri = null;
                                if (query != null && !query.trim().isEmpty()) {
                                    mediaUri = MediaSearchUriBuilder.build(
                                            selected.getPackageName(), query.trim(), category);
                                    if (mediaUri == null) return null;
                                }

                                // Launch and search on the same active pane/session. The proven
                                // fullscreen MiniAccess pipeline remains unchanged.
                                V10ProjectionSession targetSession = launchVoiceProjection(selected, targetScreen, false);
                                if (mediaUri != null && targetSession != null) {
                                    dispatchVoiceMediaSearch(targetSession, selected, mediaUri, query.trim());
                                }
                                return selectedLabel == null ? selected.getPackageName() : selectedLabel;
                            }
                            if ("tv".equals(category)) {
                                AppInfo selectedApp = null;
                                if (explicitProvider != null && !explicitProvider.trim().isEmpty()) {
                                    selectedApp = findAppByVoice(explicitProvider);
                                } else {
                                    ComponentName configured = V10SessionStore.getDefaultVoiceApp(
                                            V10CarActivity.this, "tv");
                                    if (configured != null) {
                                        for (AppInfo app : apps) {
                                            if (configured.getPackageName().equals(app.component.getPackageName())) {
                                                selectedApp = app;
                                                break;
                                            }
                                        }
                                    } else {
                                        String[] candidates = new String[]{"VTV Go", "FPT Play", "TV"};
                                        for (String candidate : candidates) {
                                            selectedApp = findAppByVoice(candidate);
                                            if (selectedApp != null) break;
                                        }
                                    }
                                }
                                if (selectedApp == null) return null;
                                V10ProjectionSession targetSession = launchVoiceProjection(selectedApp.component, targetScreen, false);
                                if (query != null && !query.trim().isEmpty() && targetSession != null) {
                                    dispatchVoiceSearchIntent(targetSession,
                                            selectedApp.component.getPackageName(), query);
                                }
                                return selectedApp.name;
                            }

                            if (explicitProvider != null && !explicitProvider.trim().isEmpty()) {
                                return openAppByVoice(explicitProvider, targetScreen);
                            }

                            ComponentName configured = V10SessionStore.getDefaultVoiceApp(
                                    V10CarActivity.this, category);
                            if (configured != null) {
                                launchVoiceProjection(configured, targetScreen, false);
                                return appLabelForComponent(configured);
                            }

                            String[] candidates;
                            if ("navigation".equals(category)) {
                                candidates = new String[]{"Google Maps", "Vietmap", "Navitel", "Maps"};
                            } else {
                                candidates = new String[]{"VTV Go", "FPT Play", "TV"};
                            }
                            for (String candidate : candidates) {
                                String opened = openAppByVoice(candidate, targetScreen);
                                if (opened != null) return opened;
                            }
                            return null;
                        }

                        @Override
                        public String expandPane(boolean leftPane) {
                            ComponentName component = leftPane ? activeBackgroundTarget : activeRightPaneTarget;
                            if (component == null) return null;
                            expandPaneToFullscreen(leftPane, component);
                            return appLabelForComponent(component);
                        }

                        @Override
                        public void showAppPicker() {
                            V10CarActivity.this.showApps();
                        }

                        @Override
                        public void goHome() {
                            V10CarActivity.this.returnToLauncher();
                        }
                    }));
        }

        if (V10SessionStore.consumePendingSteeringVoice()) {
            Log.i("CarAssistantSteering", "Delivering queued double-NEXT voice request after AA activity resume");
            handleSteeringVoice();
        }

        loadApps();
        refreshPaneAppChoices();
        rebuildDock();

        handler.removeCallbacks(
                clockTicker);

        handler.removeCallbacks(
                targetPoller);

        handler.post(clockTicker);
        handler.post(targetPoller);

        ComponentName backgroundTarget = V10SessionStore.getBackgroundTarget(this);
        if (backgroundTarget != null) launchBackgroundProjection(backgroundTarget);
        ComponentName rightPaneTarget = V10SessionStore.getRightPaneTarget(this);
        if (rightPaneTarget != null) launchRightPaneProjection(rightPaneTarget);

        android.content.SharedPreferences restorePrefs =
                getSharedPreferences("media_autoplay", MODE_PRIVATE);
        boolean pendingMediaRestore =
                restorePrefs.getBoolean("pending_projection_restore", false);
        boolean headlessMediaAlreadyApplied =
                "headless_media_applied".equals(restorePrefs.getString("phase", ""));
        boolean headlessContentRestoreRequested =
                restorePrefs.getBoolean("content_restore_requested", false);
        boolean mediaProjectionReady =
                restorePrefs.getBoolean("media_projection_ready", false);
        boolean mediaCardLaunch = getIntent() != null
                && getIntent().getBooleanExtra("com.carassistant.v10.OPEN_ACTIVE_MEDIA", false);
        if (mediaCardLaunch && getIntent() != null) {
            getIntent().removeExtra("com.carassistant.v10.OPEN_ACTIVE_MEDIA");
        }
        ComponentName target = V10SessionStore.getTarget(this);
        ComponentName checkpointTask = MediaSessionBridge.getCheckpointTaskComponent(this);
        String checkpointPackage = MediaSessionBridge.getCheckpointPackage(this);
        if (mediaCardLaunch) {
            // A media-card click must resolve the active/checkpointed source package,
            // rather than blindly reopening a stale app-picker target.
            openActiveMediaOnProjection();
        } else if (mediaProjectionReady) {
            // Recovery has already restored the app on phone display 0. Move that
            // same task into the prewarmed right pane as soon as CarAsistant opens.
            if (!projectReadyMediaOnSecondaryDisplay()) {
                Log.w("CarAssistantMediaResume",
                        "Media projection readiness is pending; retain it for the next V10 attach");
            }
        } else if (pendingMediaRestore && checkpointTask != null
                && checkpointPackage != null
                && checkpointPackage.equals(checkpointTask.getPackageName())) {
            // Recreate the saved task only on V10's secondary virtual display.
            // Never open the source app on the phone's default display after reboot.
            launchActiveMediaProjection(checkpointTask);
            if (headlessMediaAlreadyApplied) {
                clearPendingMediaRestore();
            } else if (!headlessContentRestoreRequested) {
                startMediaRestoreWaiter();
                restoreCheckpointContentOnProjection(checkpointTask);
            }
        } else if (target != null) {
            launchProjection(target);
        } else if (pendingMediaRestore && checkpointPackage != null) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(checkpointPackage);
            if (launch != null && launch.getComponent() != null) {
                launchActiveMediaProjection(launch.getComponent());
                if (headlessMediaAlreadyApplied) {
                    clearPendingMediaRestore();
                } else if (!headlessContentRestoreRequested) {
                    startMediaRestoreWaiter();
                    restoreCheckpointContentOnProjection(launch.getComponent());
                }
            }
        }

    }


    private void buildUi() {
        root=new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);

        // Independent app projection is the bottom layer.
        // The existing dashboard is added after it and remains above it.
        projectionLayer=new FrameLayout(this);
        // Home contains two independent app surfaces: Display 1 (30%) and Display 1.1 (70%).
        projectionLayer.setVisibility(View.VISIBLE);
        root.addView(projectionLayer, new FrameLayout.LayoutParams(-1,-1));
        float initialPaneRatio = getSharedPreferences("v10_session", MODE_PRIVATE)
                .getFloat("home_pane_ratio", 0.30f);
        dualPaneHome = new V10DualPaneHome(this, new V10DualPaneHome.Listener() {
            @Override public void onAppSelected(boolean leftPane, ComponentName component) {
                activeVoiceLeftPane = leftPane;
                if (leftPane) launchBackgroundProjection(component);
                else launchRightPaneProjection(component);
            }
            @Override public void onExpandRequested(boolean leftPane, ComponentName component) {
                activeVoiceLeftPane = leftPane;
                if (dualPaneHome != null && dualPaneHome.isFullscreenPane()
                        && dualPaneHome.isFullscreenLeftPane() == leftPane) {
                    returnToLauncher();
                } else {
                    expandPaneToFullscreen(leftPane, component);
                }
            }
            @Override public void onRatioChanged(float ratio) {
                getSharedPreferences("v10_session", MODE_PRIVATE).edit()
                        .putFloat("home_pane_ratio", ratio).apply();
            }
        }, initialPaneRatio);
        projectionLayer.addView(dualPaneHome, new FrameLayout.LayoutParams(-1, -1));

        // Independent second projection surface, controlled only by APP CHỌN.
        appProjectionLayer = new FrameLayout(this);
        appProjectionLayer.setVisibility(View.GONE);
        // Retained as an inert compatibility container; fullscreen apps now use a Home pane surface.

        launcherLayer=new LinearLayout(this);
        launcherLayer.setOrientation(LinearLayout.VERTICAL);
        launcherLayer.setPadding(dp(18),dp(12),dp(18),dp(8));
        launcherLayer.setBackgroundColor(Color.TRANSPARENT);
        root.addView(
                launcherLayer,
                new FrameLayout.LayoutParams(-1,-1));

        buildDashboard();
        buildAppPanel();

        // Transcript overlay sits above the existing UI but does not intercept touch.
        voiceTranscriptView = new TextView(this);
        voiceTranscriptView.setTextColor(Color.WHITE);
        voiceTranscriptView.setTextSize(19);
        voiceTranscriptView.setGravity(Gravity.CENTER);
        voiceTranscriptView.setSingleLine(true);
        voiceTranscriptView.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        voiceTranscriptView.setMarqueeRepeatLimit(-1);
        voiceTranscriptView.setSelected(true);
        voiceTranscriptView.setPadding(dp(18), dp(8), dp(18), dp(8));
        voiceTranscriptView.setClickable(false);
        voiceTranscriptView.setFocusable(false);
        GradientDrawable transcriptBg = new GradientDrawable();
        transcriptBg.setColor(Color.rgb(12, 20, 25));
        transcriptBg.setCornerRadius(dp(18));
        transcriptBg.setStroke(dp(2), Color.rgb(70, 190, 150));
        voiceTranscriptView.setBackground(transcriptBg);
        voiceTranscriptView.setElevation(dp(40));
        voiceTranscriptView.setVisibility(View.GONE);
        FrameLayout.LayoutParams transcriptParams = new FrameLayout.LayoutParams(
                dp(420), dp(54), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        transcriptParams.setMargins(dp(12), dp(18), dp(12), 0);
        root.addView(voiceTranscriptView, transcriptParams);

        setContentView(root);
    }



    private void buildDashboard() {
        dashboard = new LinearLayout(this);
        dashboard.setOrientation(LinearLayout.HORIZONTAL);
        dashboard.setGravity(Gravity.CENTER_VERTICAL);
        dashboard.setBackgroundColor(Color.TRANSPARENT);
        launcherLayer.addView(dashboard, new LinearLayout.LayoutParams(-1, -1));

        // Root overlay keeps the sidebar accessible above Display 2 projections.
        dashboardSidebar = new LinearLayout(this);
        dashboardSidebar.setOrientation(LinearLayout.VERTICAL);
        dashboardSidebar.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        dashboardSidebar.setPadding(dp(3), dp(3), dp(3), dp(3));
        GradientDrawable sidebarBg = new GradientDrawable();
        sidebarBg.setColor(Color.argb(92, 8, 14, 20));
        sidebarBg.setCornerRadius(dp(16));
        sidebarBg.setStroke(dp(1), Color.argb(70, 190, 215, 235));
        dashboardSidebar.setBackground(sidebarBg);
        dashboardSidebar.setElevation(dp(26));

        TextView choose = sidebarButton("▦");
        choose.setTextSize(22);
        choose.setContentDescription("Mở danh sách ứng dụng");
        choose.setOnClickListener(v -> {
            showApps();
            scheduleDrivingChromeAutoHide();
        });
        dashboardSidebar.addView(choose, sidebarButtonParams());

        dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        dashboardSidebar.addView(dock, new LinearLayout.LayoutParams(-1, 0, 1f));

        TextView voice = sidebarButton("🎙");
        voice.setTextSize(18);
        voice.setContentDescription("Kích hoạt trợ lý giọng nói");
        voice.setOnClickListener(v -> {
            activateVoiceAssistant();
            scheduleDrivingChromeAutoHide();
        });
        dashboardVoiceButton = voice;
        dashboardSidebar.addView(voice, sidebarFixedButtonParams());

        TextView tasks = sidebarButton("▣");
        tasks.setTextSize(22);
        tasks.setContentDescription("Các task đang hoạt động trên màn hình phụ");
        tasks.setOnClickListener(v -> {
            showTaskSwitcher();
            scheduleDrivingChromeAutoHide();
        });
        dashboardSidebar.addView(tasks, sidebarFixedButtonParams());

        FrameLayout.LayoutParams sidebarParams = new FrameLayout.LayoutParams(
                dp(64), -1, Gravity.START | Gravity.CENTER_VERTICAL);
        sidebarParams.setMargins(dp(8), dp(12), 0, dp(12));
        root.addView(dashboardSidebar, sidebarParams);
        dashboardSidebar.setVisibility(View.GONE);

        FrameLayout main = new FrameLayout(this);
        dashboard.addView(main, new LinearLayout.LayoutParams(0, -1, 1f));

        mediaCard = card();
        mediaCard.setOrientation(LinearLayout.HORIZONTAL);
        mediaCard.setGravity(Gravity.CENTER_VERTICAL);
        mediaCard.setPadding(dp(8), dp(5), dp(8), dp(5));
        GradientDrawable mediaBg = new GradientDrawable();
        mediaBg.setColor(Color.argb(142, 22, 27, 33));
        mediaBg.setCornerRadius(dp(18));
        mediaBg.setStroke(dp(1), Color.argb(95, 185, 205, 225));
        mediaCard.setBackground(mediaBg);
        mediaCard.setElevation(dp(8));

        mediaArtwork = new ImageView(this);
        mediaArtwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mediaArtwork.setContentDescription("Ảnh bìa media");
        mediaArtwork.setBackgroundColor(Color.rgb(34, 42, 50));
        mediaCard.addView(mediaArtwork, new LinearLayout.LayoutParams(dp(54), dp(54)));

        LinearLayout mediaInfo = new LinearLayout(this);
        mediaInfo.setOrientation(LinearLayout.VERTICAL);
        mediaInfo.setGravity(Gravity.CENTER_VERTICAL);
        mediaInfo.setPadding(dp(10), 0, dp(6), 0);
        mediaCard.addView(mediaInfo, new LinearLayout.LayoutParams(dp(150), -1));

        mediaTitle = text("Chưa có media đang phát", 14, Color.WHITE);
        mediaTitle.setSingleLine(true);
        mediaTitle.setEllipsize(TextUtils.TruncateAt.END);
        mediaInfo.addView(mediaTitle, new LinearLayout.LayoutParams(-1, dp(25)));

        mediaArtist = text("Mở YouTube, Zing MP3 hoặc ứng dụng nghe nhạc", 11, Color.LTGRAY);
        mediaArtist.setSingleLine(true);
        mediaArtist.setEllipsize(TextUtils.TruncateAt.END);
        mediaInfo.addView(mediaArtist, new LinearLayout.LayoutParams(-1, dp(20)));

        TextView rewind = buttonText("↶15");
        rewind.setTextSize(10);
        rewind.setContentDescription("Tua lùi 15 giây");
        mediaCard.addView(rewind, new LinearLayout.LayoutParams(dp(40), dp(48)));
        rewind.setOnClickListener(v -> {
            if (ensureMediaAccess()) MediaSessionBridge.seekBy(-15000L);
        });

        TextView forward = buttonText("15↷");
        forward.setTextSize(10);
        forward.setContentDescription("Tua tới 15 giây");
        mediaCard.addView(forward, new LinearLayout.LayoutParams(dp(40), dp(48)));
        forward.setOnClickListener(v -> {
            if (ensureMediaAccess()) MediaSessionBridge.seekBy(15000L);
        });

        View.OnClickListener openPlayer = v -> openActiveMediaOnProjection();
        mediaArtwork.setOnClickListener(openPlayer);
        mediaTitle.setOnClickListener(openPlayer);
        mediaArtist.setOnClickListener(openPlayer);
        mediaCard.setOnClickListener(openPlayer);

        FrameLayout mediaBottomArea = new FrameLayout(this);
        main.addView(mediaBottomArea, new FrameLayout.LayoutParams(-1, dp(88), Gravity.BOTTOM));
        FrameLayout.LayoutParams mediaParams = new FrameLayout.LayoutParams(
                -2, dp(78), Gravity.END | Gravity.BOTTOM);
        mediaParams.setMargins(0, 0, dp(8), dp(4));
        mediaBottomArea.addView(mediaCard, mediaParams);
    }

    /** Called from the Android Auto media card and the steering-key bridge. */
    public void handleOpenActiveMediaOnProjection() {
        handler.post(this::openActiveMediaOnProjection);
    }

    private void clearPendingMediaRestore() {
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putBoolean("pending_projection_restore", false)
                .remove("target_package").remove("query").remove("phase")
                .remove("target_display_id").remove("started_at")
                .remove("search_submitted_at").remove("content_restore_requested").apply();
    }

    private void openActiveMediaOnProjection() {
        if (!ensureMediaAccess()) return;
        MediaSessionBridge.Snapshot state = MediaSessionBridge.getSnapshot();
        String packageName = state == null || TextUtils.isEmpty(state.packageName)
                ? MediaSessionBridge.getCheckpointPackage(this) : state.packageName;
        if (TextUtils.isEmpty(packageName)) {
            Toast.makeText(this, "Chưa có ứng dụng media được lưu để khôi phục.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ComponentName component = MediaSessionBridge.getCheckpointTaskComponent(this);
            if (component == null || !packageName.equals(component.getPackageName())) {
                Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
                component = launch == null ? null : launch.getComponent();
            }
            if (component == null) {
                Toast.makeText(this, "Không tìm thấy màn hình mở của ứng dụng media.",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            android.content.SharedPreferences restorePrefs =
                    getSharedPreferences("media_autoplay", MODE_PRIVATE);
            boolean pendingRestore = restorePrefs.getBoolean("pending_projection_restore", false);
            boolean alreadyApplied = "headless_media_applied".equals(
                    restorePrefs.getString("phase", ""));
            boolean contentAlreadyRequested =
                    restorePrefs.getBoolean("content_restore_requested", false);
            launchActiveMediaProjection(component);
            if (pendingRestore && alreadyApplied) {
                clearPendingMediaRestore();
            } else if (pendingRestore && !contentAlreadyRequested) {
                startMediaRestoreWaiter();
                restoreCheckpointContentOnProjection(component);
            }
        } catch (RuntimeException error) {
            Log.w("CarAssistantMediaResume", "Cannot restore saved media task on projection", error);
            Toast.makeText(this, "Không thể mở ứng dụng media trên màn hình phụ.",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** Keep the checkpoint applier alive until the source publishes its restored MediaSession. */
    private void startMediaRestoreWaiter() {
        String savedPackage = MediaSessionBridge.getCheckpointPackage(this);
        String savedTitle = MediaSessionBridge.getCheckpointTitle(this);
        String savedArtist = MediaSessionBridge.getCheckpointArtist(this);
        String savedQuery = TextUtils.isEmpty(savedTitle) ? ""
                : (TextUtils.isEmpty(savedArtist)
                || savedTitle.toLowerCase(Locale.ROOT).contains(savedArtist.toLowerCase(Locale.ROOT))
                ? savedTitle : savedTitle + " " + savedArtist);
        getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                .putBoolean("pending_projection_restore", true)
                .putString("target_package", savedPackage)
                .putString("query", savedQuery)
                .putString("phase", "await_projection")
                .putInt("target_display_id", -1)
                .putLong("started_at", System.currentTimeMillis())
                .putBoolean("mini_engine_active", false)
                .apply();
        Intent restore = new Intent(this, MediaAutoRestoreService.class)
                .setAction(MediaAutoRestoreService.ACTION_RESTORE);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(restore);
            else startService(restore);
        } catch (RuntimeException error) {
            Log.w("CarAssistantMediaResume", "Cannot start checkpoint waiter", error);
        }
    }

    /**
     * Restore the exact saved content only after the secondary display has a live task.
     * A valid source URI is preferred; title search is the fallback and is targeted at
     * the projection display, never display 0.
     */
    private void restoreCheckpointContentOnProjection(ComponentName target) {
        if (target == null || session == null) return;
        android.content.SharedPreferences prefs =
                getSharedPreferences("media_autoplay", MODE_PRIVATE);
        if (!prefs.getBoolean("pending_projection_restore", false)) return;
        final long deadline = SystemClock.uptimeMillis() + 12000L;
        Runnable restore = new Runnable() {
            @Override public void run() {
                if (session == null || !target.equals(activeTarget)) return;
                if (prefs.getBoolean("content_restore_requested", false)
                        || "headless_media_applied".equals(prefs.getString("phase", ""))) {
                    if ("headless_media_applied".equals(prefs.getString("phase", ""))) {
                        clearPendingMediaRestore();
                    }
                    return;
                }
                if (!session.isActive() || !session.isTaskLaunched()
                        || session.getDisplayId() <= 0) {
                    if (SystemClock.uptimeMillis() < deadline) handler.postDelayed(this, 250L);
                    else Log.w("CarAssistantMediaResume",
                            "Projection task not ready; saved media content remains pending");
                    return;
                }
                String uri = MediaSessionBridge.getCheckpointMediaUri(V10CarActivity.this);
                String savedTitle = MediaSessionBridge.getCheckpointTitle(V10CarActivity.this);
                String savedArtist = MediaSessionBridge.getCheckpointArtist(V10CarActivity.this);
                String query = TextUtils.isEmpty(savedTitle) ? ""
                        : (TextUtils.isEmpty(savedArtist)
                        || savedTitle.toLowerCase(Locale.ROOT).contains(savedArtist.toLowerCase(Locale.ROOT))
                        ? savedTitle : savedTitle + " " + savedArtist);
                if (!TextUtils.isEmpty(uri)) {
                    prefs.edit()
                            .putBoolean("content_restore_requested", true)
                            .putString("target_package", target.getPackageName())
                            .putString("query", query)
                            .putString("phase", "checkpoint_uri")
                            .putInt("target_display_id", session.getDisplayId())
                            .putLong("started_at", System.currentTimeMillis())
                            .putBoolean("mini_engine_active", false)
                            .apply();
                    boolean accepted = session.launchCheckpointUriOnDisplay(
                            target.getPackageName(), uri);
                    Log.i("CarAssistantMediaResume", "Restored saved media URI on display "
                            + session.getDisplayId() + "; accepted=" + accepted);
                } else if (!TextUtils.isEmpty(query)) {
                    prefs.edit()
                            .putBoolean("content_restore_requested", true)
                            .putString("target_package", target.getPackageName())
                            .putString("query", query)
                            .putString("phase", "search")
                            .putInt("target_display_id", session.getDisplayId())
                            .putLong("started_at", System.currentTimeMillis())
                            .putBoolean("mini_engine_active", false)
                            .apply();
                    session.launchSearchIntentOnDisplay(target.getPackageName(), query);
                    if (miniAccessEngine != null) miniAccessEngine.start();
                    Log.i("CarAssistantMediaResume", "Requested saved-title search on projection display "
                            + session.getDisplayId());
                }
            }
        };
        handler.postDelayed(restore, 900L);
    }

    private boolean ensureMediaAccess() {
        if (MediaSessionBridge.hasAccess(this)) return true;
        Toast.makeText(this,
                "Hãy bật quyền Notification Access cho CarAsistant để đồng bộ media",
                Toast.LENGTH_LONG).show();
        MediaSessionBridge.requestAccess(this);
        return false;
    }

    /** Replace the card image first, then release only the bitmap owned by this Activity. */
    private void replaceMediaArtwork(Bitmap replacement, boolean replacementOwned) {
        if (mediaArtwork == null) return;
        Bitmap previous = mediaArtworkBitmap;
        boolean previousOwned = mediaArtworkBitmapOwned;
        if (replacement != null && !replacement.isRecycled()) {
            mediaArtwork.setImageBitmap(replacement);
            mediaArtworkBitmap = replacement;
            mediaArtworkBitmapOwned = replacementOwned;
        } else {
            mediaArtwork.setImageDrawable(null);
            mediaArtworkBitmap = null;
            mediaArtworkBitmapOwned = false;
        }
        if (previousOwned && previous != null && previous != replacement && !previous.isRecycled()) {
            previous.recycle();
        }
    }

    private void updateMediaCard(MediaSessionBridge.Snapshot state) {
        if (mediaTitle == null || mediaArtist == null) return;
        if (!MediaSessionBridge.hasAccess(this)) {
            mediaTitle.setText("Bật quyền media");
            mediaArtist.setText("Chạm để cấp quyền đồng bộ trình phát");
            if (mediaArtwork != null) {
                Bitmap warningOnly = WynWarningStore.composeMediaArtwork(null, getConfiguredMediaOverlayPercent(), getConfiguredMediaOverlayXPercent(), getConfiguredMediaOverlayYPercent());
                replaceMediaArtwork(warningOnly, warningOnly != null);
            }
            return;
        }
        if (state == null || TextUtils.isEmpty(state.packageName)) {
            mediaTitle.setText("Chưa có media đang phát");
            mediaArtist.setText("Mở YouTube, Zing MP3 hoặc ứng dụng nghe nhạc");
            if (mediaArtwork != null) {
                Bitmap warningOnly = WynWarningStore.composeMediaArtwork(null, getConfiguredMediaOverlayPercent(), getConfiguredMediaOverlayXPercent(), getConfiguredMediaOverlayYPercent());
                if (warningOnly != null) mediaArtwork.setImageBitmap(warningOnly);
                else mediaArtwork.setImageDrawable(null);
            }
            return;
        }
        mediaTitle.setText(TextUtils.isEmpty(state.title) ? "Đang phát media" : state.title);
        mediaArtist.setText(TextUtils.isEmpty(state.artist) ? state.packageName : state.artist);
        if (mediaArtwork != null) {
            Bitmap artwork = WynWarningStore.composeMediaArtwork(state.artwork, getConfiguredMediaOverlayPercent(), getConfiguredMediaOverlayXPercent(), getConfiguredMediaOverlayYPercent());
            replaceMediaArtwork(artwork, artwork != null && artwork != state.artwork);
        }
    }

    private void buildAppPanel() {

        appPanel =
                new LinearLayout(this);

        appPanel.setOrientation(
                LinearLayout.VERTICAL);

        // Opaque selector surface prevents the projected app texture from visually
        // swallowing the app list while APP CHỌN is open.
        appPanel.setBackgroundColor(Color.rgb(7, 9, 12));
        appPanel.setElevation(dp(24));

        appPanel.setVisibility(
                View.GONE);

        launcherLayer.addView(
                appPanel,
                new LinearLayout.LayoutParams(
                        -1,
                        -1));

        LinearLayout header =
                new LinearLayout(this);

        header.setGravity(
                Gravity.CENTER_VERTICAL);

        TextView back =
                buttonText("BACK");

        back.setOnClickListener(
                v -> hideApps());

        header.addView(
                back,
                new LinearLayout.LayoutParams(
                        dp(90),
                        dp(58)));

        TextView title = text("APPLICATIONS", 18, Color.WHITE);
        title.setGravity(Gravity.CENTER);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(58), 1));

        appPanel.addView(header);

        ScrollView scroll =
                new ScrollView(this);

        GridLayout grid =
                new GridLayout(this);

        grid.setColumnCount(4);

        grid.setUseDefaultMargins(false);

        scroll.addView(grid);

        appPanel.addView(
                scroll,
                new LinearLayout.LayoutParams(
                        -1,
                        0,
                        1));

        rebuildAppGrid(grid);
    }

    private void rebuildAppGrid(
            GridLayout grid) {

        grid.removeAllViews();

        for (AppInfo app : apps) {

            LinearLayout tile =
                    appTile(app);

            GridLayout.LayoutParams params =
                    new GridLayout.LayoutParams();

            params.width = 0;
            params.height = dp(105);

            params.columnSpec =
                    GridLayout.spec(
                            GridLayout.UNDEFINED,
                            1f);

            params.setMargins(
                    dp(5),
                    dp(5),
                    dp(5),
                    dp(5));

            grid.addView(
                    tile,
                    params);
        }
    }

    private void loadApps() {

        apps.clear();

        Intent intent =
                new Intent(
                        Intent.ACTION_MAIN);

        intent.addCategory(
                Intent.CATEGORY_LAUNCHER);

        List<ResolveInfo> result =
                getPackageManager()
                        .queryIntentActivities(
                                intent,
                                0);

        for (ResolveInfo info :
                result) {

            String pkg =
                    info.activityInfo
                            .packageName;

            if (getPackageName()
                    .equals(pkg)) {
                continue;
            }

            ComponentName component =
                    new ComponentName(
                            pkg,
                            info.activityInfo
                                    .name);

            CharSequence label =
                    info.loadLabel(
                            getPackageManager());

            String name =
                    label == null
                            ? pkg
                            : label.toString();

            apps.add(
                    new AppInfo(
                            component,
                            name));
        }

        Collections.sort(
                apps,
                new Comparator<AppInfo>() {
                    @Override
                    public int compare(
                            AppInfo a,
                            AppInfo b) {

                        return a.name
                                .compareToIgnoreCase(
                                        b.name);
                    }
                });

        // appPanel children are: header, selected-app label, then the
        // ScrollView. Do not assume the list is child index 1: that is the
        // label, so the grid otherwise stays empty after loadApps().
        if (appPanel != null) {
            for (int i = 0; i < appPanel.getChildCount(); i++) {
                View child = appPanel.getChildAt(i);
                if (!(child instanceof ScrollView)) continue;
                View inside = ((ScrollView) child).getChildAt(0);
                if (inside instanceof GridLayout) {
                    rebuildAppGrid((GridLayout) inside);
                    break;
                }
            }
        }
    }

    private void refreshPaneAppChoices() {
        if (dualPaneHome == null) return;
        ArrayList<V10DualPaneHome.PaneApp> all = new ArrayList<>();
        for (AppInfo app : apps) {
            all.add(new V10DualPaneHome.PaneApp(
                    app.component, app.name, getRealAppIcon(app.component.getPackageName())));
        }
        ArrayList<V10DualPaneHome.PaneApp> allowed = new ArrayList<>();
        for (ComponentName selected : V10SessionStore.getLeftPaneAllowedApps(this)) {
            for (V10DualPaneHome.PaneApp app : all) {
                if (selected.getPackageName().equals(app.component.getPackageName())) {
                    allowed.add(app);
                    break;
                }
            }
        }
        dualPaneHome.setLeftApps(allowed);
        dualPaneHome.setRightApps(all);
    }


    private void rebuildDock() {
        if (dock == null) return;
        dock.removeAllViews();
        ArrayList<AppInfo> favorites = getQuickLaunchApps();
        for (AppInfo app : favorites) {
            dock.addView(quickLaunchTile(app), sidebarQuickParams());
        }
    }

    private ArrayList<AppInfo> getQuickLaunchApps() {
        ArrayList<AppInfo> out = new ArrayList<>();
        ArrayList<ComponentName> configured = V10SessionStore.getQuickLaunchApps(this);
        for (ComponentName component : configured) {
            if (component == null) continue;
            for (AppInfo app : apps) {
                if (component.getPackageName().equals(app.component.getPackageName())) {
                    out.add(app);
                    break;
                }
            }
            if (out.size() == 3) break;
        }
        return out;
    }

    private LinearLayout quickLaunchTile(AppInfo app) {
        LinearLayout t=new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g=new GradientDrawable();
        g.setColor(Color.rgb(22,27,33));
        g.setCornerRadius(dp(14));
        t.setBackground(g);
        ImageView i=new ImageView(this);
        Drawable d=getRealAppIcon(app.component.getPackageName());
        if(d!=null)i.setImageDrawable(d);
        i.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        t.addView(i,new LinearLayout.LayoutParams(dp(30),dp(30)));
        TextView n=text(app.name,7,Color.WHITE);
        n.setGravity(Gravity.CENTER);
        n.setMaxLines(1);
        t.addView(n,new LinearLayout.LayoutParams(-1,dp(16)));
        t.setOnClickListener(v->launchProjection(app.component));
        return t;
    }

    private Drawable getRealAppIcon(String packageName) {
        try {
            PackageManager pm=getPackageManager();
            ApplicationInfo i=pm.getApplicationInfo(packageName,0);
            return i.loadIcon(pm);
        } catch(Exception e) {
            return null;
        }
    }



    private LinearLayout appTile(AppInfo app) {
        LinearLayout t=new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        GradientDrawable g=new GradientDrawable();
        g.setColor(Color.rgb(22,27,33));
        g.setCornerRadius(dp(16));
        t.setBackground(g);
        ImageView i=new ImageView(this);
        Drawable d=getRealAppIcon(app.component.getPackageName());
        if(d!=null)i.setImageDrawable(d);
        i.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        t.addView(i,new LinearLayout.LayoutParams(-1,dp(64)));
        TextView n=text(app.name,12,Color.WHITE);
        n.setGravity(Gravity.CENTER);
        n.setMaxLines(2);
        t.addView(n,new LinearLayout.LayoutParams(-1,dp(38)));
        // Selecting an app starts projection immediately; the picker and Home UI
        // are hidden by launchProjection() while display 2 takes over.
        t.setOnClickListener(v -> launchProjection(app.component));
        return t;
    }


    private void attachProjection() {
        if (dualPaneHome == null) return;

        // Only two visible projection surfaces remain: region 1 (index 0)
        // and region 1.1 (index 1). Fullscreen is a layout change on either one.
        textureView = dualPaneHome.getLeftTextureView();
        backgroundSession = new V10ProjectionSession(this, 0);
        backgroundSession.attachTextureView(textureView);
        View.OnTouchListener leftInputListener =
                new V10InputController(backgroundSession).createListener();
        textureView.setOnTouchListener((view, event) -> {
            scheduleDrivingChromeAutoHide();
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                activeVoiceLeftPane = true;
                activeInputSession = backgroundSession;
                if (keyboardController != null) keyboardController.setPreferredSession(backgroundSession);
            }
            return leftInputListener.onTouch(view, event);
        });

        rightTextureView = dualPaneHome.getRightTextureView();
        rightPaneSession = new V10ProjectionSession(this, 1);
        rightPaneSession.attachTextureView(rightTextureView);
        View.OnTouchListener rightInputListener =
                new V10InputController(rightPaneSession).createListener();
        rightTextureView.setOnTouchListener((view, event) -> {
            scheduleDrivingChromeAutoHide();
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                activeVoiceLeftPane = false;
                activeInputSession = rightPaneSession;
                if (keyboardController != null) keyboardController.setPreferredSession(rightPaneSession);
            }
            return rightInputListener.onTouch(view, event);
        });

        // Alias used by existing media/search/task code; no third visible display is created.
        session = rightPaneSession;
        appTextureView = rightTextureView;
        miniAccessEngine = new MiniAccessEngine(this, rightTextureView, rightPaneSession);

        createFloatingTouchKey();
        keyboardController = new CarAssistantKeyboardController(root, backgroundSession, rightPaneSession, null);
        keyboardController.start();
    }

private void launchActiveMediaProjection(ComponentName component) {
    if (keyboardController != null) keyboardController.hide();
    if (component == null || rightPaneSession == null) return;

    activeRightPaneTarget = component;
    V10SessionStore.setRightPaneTarget(this, component);
    if (dualPaneHome != null) {
        dualPaneHome.setPaneTarget(false, component, appLabelForComponent(component));
    }
    // Reuse the exact checkpointed task, moving it from the hidden media sink
    // to region 1.1 rather than creating a duplicate app task.
    rightPaneSession.restoreMediaTask(component);
    expandPaneToFullscreen(false, component);
}

private void launchProjection(ComponentName component) {
    scheduleDrivingChromeAutoHide();
    if (keyboardController != null) keyboardController.hide();
    if (component == null) return;

    // If a pane is already fullscreen, keep using that same pane. Global app
    // selection from Home defaults to region 1.1.
    boolean leftPane = fullscreenPaneActive && fullscreenPaneLeft;
    if (leftPane) launchBackgroundProjection(component);
    else launchRightPaneProjection(component);
    expandPaneToFullscreen(leftPane, component);
}

/**
 * Wait until the selected app is attached to display 2 before sending its search URI.
 * Some media apps otherwise reuse an existing phone task during the initial launch race.
 */
private void dispatchMediaSearchOnProjection(ComponentName target, String uri, String query) {
    if (target == null || uri == null || query == null || session == null) return;
    final long deadline = SystemClock.uptimeMillis() + 5000L;
    Runnable dispatch = new Runnable() {
        @Override public void run() {
            if (session == null || !target.equals(activeTarget)) return;
            if (!session.isActive() || session.getDisplayId() <= 0) {
                if (SystemClock.uptimeMillis() < deadline) {
                    handler.postDelayed(this, 250L);
                } else {
                    Toast.makeText(V10CarActivity.this,
                            "Không thể mở kết quả tìm kiếm trên màn hình chiếu.",
                            Toast.LENGTH_SHORT).show();
                }
                return;
            }

            SharedPreferences mediaPrefs = getSharedPreferences("media_autoplay", MODE_PRIVATE);
            // Keep the existing AccessibilityService as first attempt, but no longer
            // require it: MiniAccessEngine provides an OCR + display-targeted tap fallback.
            mediaPrefs.edit()
                    .putString("target_package", target.getPackageName())
                    .putString("query", query)
                    .putString("phase", "search")
                    .putInt("target_display_id", session.getDisplayId())
                    .putLong("started_at", System.currentTimeMillis())
                    .putBoolean("mini_engine_active", false)
                    .apply();

            // Delay a little after the launcher intent so the provider's own task is
            // already on the target display; ACTION_VIEW then starts an independent task there.
            boolean accepted = session.launchMediaViewIntentOnDisplay(target.getPackageName(), uri);
            if (!accepted) {
                getSharedPreferences("media_autoplay", MODE_PRIVATE).edit()
                        .remove("target_package").remove("query")
                        .remove("phase").remove("target_display_id").remove("started_at")
                        .putBoolean("mini_engine_active", false).apply();
            } else if (miniAccessEngine != null) {
                miniAccessEngine.start();
            }
        }
    };
    handler.postDelayed(dispatch, 650L);
}private void launchBackgroundProjection(ComponentName component) {
    if (component == null || backgroundSession == null) return;
    activeBackgroundTarget = component;
    activeInputSession = backgroundSession;
    rememberProjectedTask(component, backgroundSession, 0);
    V10SessionStore.setBackgroundTarget(this, component);
    projectionLayer.setVisibility(isHomeScreen() ? View.VISIBLE : View.GONE);
    if (dualPaneHome != null) {
        dualPaneHome.setPaneTarget(true, component, appLabelForComponent(component));
    }
    backgroundSession.setTarget(component);
}
private void stopBackgroundProjection() {
    if (backgroundSession != null) backgroundSession.setTarget(null);
    V10SessionStore.setBackgroundTarget(this, null);
    activeBackgroundTarget = null;
    if (dualPaneHome != null) dualPaneHome.setPaneTarget(true, null, "MÀN HÌNH PHỤ 1");
}
private void launchRightPaneProjection(ComponentName component) {
    if (component == null || rightPaneSession == null) return;
    activeRightPaneTarget = component;
    activeInputSession = rightPaneSession;
    rememberProjectedTask(component, rightPaneSession, 1);
    V10SessionStore.setRightPaneTarget(this, component);
    projectionLayer.setVisibility(isHomeScreen() ? View.VISIBLE : View.GONE);
    if (dualPaneHome != null) {
        dualPaneHome.setPaneTarget(false, component, appLabelForComponent(component));
    }
    rightPaneSession.setTarget(component);
}
private void stopRightPaneProjection() {
    if (rightPaneSession != null) rightPaneSession.setTarget(null);
    V10SessionStore.setRightPaneTarget(this, null);
    activeRightPaneTarget = null;
    if (dualPaneHome != null) dualPaneHome.setPaneTarget(false, null, "MÀN HÌNH PHỤ 1.1");
}

/**
 * Routes voice-launched apps to the currently active projection surface.
 * On Home this is the last touched/selected 30% or 70% pane. While fullscreen
 * projection is visible, commands continue using the existing fullscreen session.
 */
private V10ProjectionSession launchVoiceProjection(ComponentName component) {
    return launchVoiceProjection(component, VoiceCommandParser.TargetScreen.AUTO, false);
}

private V10ProjectionSession launchVoiceProjection(ComponentName component,
        VoiceCommandParser.TargetScreen requestedTarget, boolean navigationDefaultLeft) {
    if (component == null) return null;
    VoiceCommandParser.TargetScreen target = requestedTarget == null
            ? VoiceCommandParser.TargetScreen.AUTO : requestedTarget;

    // AUTO preserves the current fullscreen Display 2 context. On Home, defaults
    // are deterministic: navigation on the left pane, all other commands right.
    boolean fullscreenVisible = fullscreenPaneActive
            && dualPaneHome != null && dualPaneHome.isFullscreenPane();
    if (target == VoiceCommandParser.TargetScreen.AUTO && fullscreenVisible) {
        launchProjection(component);
        return session;
    }
    if (target == VoiceCommandParser.TargetScreen.FULLSCREEN) {
        launchProjection(component);
        return session;
    }
    if (fullscreenVisible) returnToLauncher();

    if (target == VoiceCommandParser.TargetScreen.AUTO) {
        target = navigationDefaultLeft
                ? VoiceCommandParser.TargetScreen.LEFT : VoiceCommandParser.TargetScreen.RIGHT;
    }
    if (isHomeScreen() && dualPaneHome != null) {
        dualPaneHome.closePickers();
        if (target == VoiceCommandParser.TargetScreen.LEFT) {
            launchBackgroundProjection(component);
            return backgroundSession;
        }
        launchRightPaneProjection(component);
        return rightPaneSession;
    }
    launchProjection(component);
    return session;
}

/** Sends a VIEW URI after the selected pane has finished attaching its task. */
private void dispatchVoiceViewIntent(V10ProjectionSession targetSession,
                                     String packageName, String uri) {
    if (targetSession == null || packageName == null || uri == null) return;
    final long deadline = SystemClock.uptimeMillis() + 5000L;
    Runnable dispatch = new Runnable() {
        @Override public void run() {
            if (targetSession.isActive()
                    && targetSession.launchViewIntentOnDisplay(packageName, uri)) return;
            if (SystemClock.uptimeMillis() < deadline) {
                handler.postDelayed(this, 200L);
            } else {
                Toast.makeText(V10CarActivity.this,
                        "Không thể gửi yêu cầu đến ứng dụng trên vùng màn hình đang chọn.",
                        Toast.LENGTH_SHORT).show();
            }
        }
    };
    handler.post(dispatch);
}

/** Sends a media search to the active pane; fullscreen keeps the proven MiniAccess flow. */
private void dispatchVoiceMediaSearch(V10ProjectionSession targetSession,
                                      ComponentName target, String uri, String query) {
    if (targetSession == null || target == null || uri == null || query == null) return;
    if (targetSession == rightPaneSession && fullscreenPaneActive
            && !fullscreenPaneLeft && target.equals(activeTarget)) {
        dispatchMediaSearchOnProjection(target, uri, query);
        return;
    }
    final long deadline = SystemClock.uptimeMillis() + 5000L;
    Runnable dispatch = new Runnable() {
        @Override public void run() {
            if (targetSession.isActive()
                    && targetSession.launchMediaViewIntentOnDisplay(target.getPackageName(), uri)) return;
            if (SystemClock.uptimeMillis() < deadline) {
                handler.postDelayed(this, 200L);
            } else {
                Toast.makeText(V10CarActivity.this,
                        "Không thể mở nội dung tìm kiếm trên vùng màn hình đang chọn.",
                        Toast.LENGTH_SHORT).show();
            }
        }
    };
    handler.post(dispatch);
}

/** Sends an ACTION_SEARCH request after the active projection session is ready. */
private void dispatchVoiceSearchIntent(V10ProjectionSession targetSession,
                                       String packageName, String query) {
    if (targetSession == null || packageName == null || query == null || query.trim().isEmpty()) return;
    final long deadline = SystemClock.uptimeMillis() + 5000L;
    Runnable dispatch = new Runnable() {
        @Override public void run() {
            if (targetSession.isActive()
                    && targetSession.launchSearchIntentOnDisplay(packageName, query)) return;
            if (SystemClock.uptimeMillis() < deadline) {
                handler.postDelayed(this, 200L);
            } else {
                Toast.makeText(V10CarActivity.this,
                        "Ứng dụng chưa sẵn sàng nhận yêu cầu tìm kiếm.",
                        Toast.LENGTH_SHORT).show();
            }
        }
    };
    handler.post(dispatch);
}
private void expandPaneToFullscreen(boolean leftPane, ComponentName component) {
    if (component == null || dualPaneHome == null) return;
    V10ProjectionSession paneSession = leftPane ? backgroundSession : rightPaneSession;
    if (paneSession == null) return;
    if (keyboardController != null) keyboardController.hide();

    // Fullscreen is strictly a layout operation. Keep the app task on its
    // original pane display; do not move-stack/relaunch it to a third display.
    fullscreenPaneActive = true;
    fullscreenPaneLeft = leftPane;
    activeTarget = component;
    session = paneSession;
    activeInputSession = paneSession;
    activeVoiceLeftPane = leftPane;
    V10SessionStore.setTarget(this, component);
    if (keyboardController != null) keyboardController.setPreferredSession(paneSession);

    dualPaneHome.setFullscreenPane(leftPane);
    projectionLayer.setVisibility(View.VISIBLE);
    appProjectionLayer.setVisibility(View.GONE);
    launcherLayer.setVisibility(View.GONE);
    if (floatingVoiceButton != null) {
        floatingVoiceButton.setVisibility(View.VISIBLE);
        floatingVoiceButton.bringToFront();
    }
    rememberProjectedTask(component, paneSession, leftPane ? 0 : 1);
}

/** Fullscreen no longer transfers tasks; clear only the legacy return marker. */
private void restoreExpandedPaneTask() {
    fullscreenReturnTarget = null;
    getSharedPreferences("v10_session", MODE_PRIVATE).edit()
            .remove(RETURN_PANE_TARGET).remove(RETURN_PANE_LEFT).apply();
}

private boolean isHomeScreen() {
    return launcherLayer != null
            && launcherLayer.getVisibility() == View.VISIBLE
            && dashboard != null
            && dashboard.getVisibility() == View.VISIBLE
            && appPanel != null
            && appPanel.getVisibility() != View.VISIBLE;
}

    private void returnToLauncher() {
        if (keyboardController != null) keyboardController.hide();

        V10SessionStore.clearTarget(this);
        activeTarget = null;
        fullscreenPaneActive = false;
        fullscreenPaneLeft = false;
        restoreExpandedPaneTask();

        if (dualPaneHome != null) {
            dualPaneHome.restoreSplitLayout();
            dualPaneHome.closePickers();
        }
        appProjectionLayer.setVisibility(View.GONE);
        projectionLayer.setVisibility(View.VISIBLE);
        launcherLayer.setVisibility(View.VISIBLE);
        dashboard.setVisibility(View.VISIBLE);
        appPanel.setVisibility(View.GONE);
        if (floatingVoiceButton != null) floatingVoiceButton.setVisibility(View.GONE);

        // Both pane tasks remain attached; Home simply restores the 3:7 layout.
        session = rightPaneSession;
        if (activeInputSession == null || !activeInputSession.isActive()) {
            activeInputSession = rightPaneSession;
        }
        if (keyboardController != null && activeInputSession != null) {
            keyboardController.setPreferredSession(activeInputSession);
        }
    }

private void showApps() {

    // The global vertical app chooser always targets region 1.1, regardless
    // of which pane was previously fullscreen.
    fullscreenPaneActive = false;
    fullscreenPaneLeft = false;
    if (dualPaneHome != null) dualPaneHome.restoreSplitLayout();

    scheduleDrivingChromeAutoHide();
    if (keyboardController != null) keyboardController.hide();

    if (floatingVoiceButton != null) floatingVoiceButton.setVisibility(View.GONE);

    /*
     * V10.4 V4
     *
     * APPS is a real Android Auto-side application
     * selector.
     *
     * It works from:
     *
     * 1. Dashboard
     * 2. Active projection
     *
     * Therefore the launcher layer is explicitly
     * restored before displaying Applications.
     */

    if (launcherLayer == null
            || appPanel == null
            || dashboard == null) {

        return;
    }

    /*
     * Hide the projected application while the
     * application selector is visible.
     *
     * The projection session itself is intentionally
     * kept alive. If another application is selected,
     * V10ProjectionSession.setTarget() will detect the
     * changed target and recreate the display.
     */
    // Both projection surfaces must stay behind the selector. TextureView content can
    // otherwise visually compete with the transparent launcher hierarchy on some devices.
    if (dualPaneHome != null) dualPaneHome.closePickers();
    projectionLayer.setVisibility(View.GONE);
    appProjectionLayer.setVisibility(View.GONE);

    launcherLayer.setVisibility(View.VISIBLE);
    dashboard.setVisibility(View.GONE);
    appPanel.setVisibility(View.VISIBLE);

    // Force a deterministic foreground order whenever the selector opens.
    launcherLayer.bringToFront();
    appPanel.bringToFront();
    appPanel.setElevation(dp(24));
    appPanel.invalidate();
    launcherLayer.invalidate();
    if (dashboardSidebar != null && dashboardSidebar.getVisibility() == View.VISIBLE) {
        dashboardSidebar.bringToFront();
    }
    if (floatingMenu != null) floatingMenu.bringToFront();
    keepFloatingTouchKeyVisible();

    loadApps();
}


private void hideApps() {

    if (appPanel == null
            || dashboard == null
            || launcherLayer == null) {

        return;
    }

    // Closing APP CHỌN returns to the single Home composition:
    // display 1 behind the dashboard; display 2 hidden until chosen again.
    returnToLauncher();
}


    private int getConfiguredTouchWidthPx() {
        int widthDp = getSharedPreferences("wyn_display_settings", MODE_PRIVATE)
                .getInt("touch_width_dp", 78);
        widthDp = Math.max(48, Math.min(120, widthDp));
        return dp(widthDp);
    }

    private int getConfiguredMediaOverlayPercent() {
        return Math.max(20, Math.min(80, getSharedPreferences(
                "wyn_display_settings", MODE_PRIVATE).getInt("media_overlay_percent", 52)));
    }

    private int getConfiguredMediaOverlayXPercent() {
        return Math.max(0, Math.min(100, getSharedPreferences(
                "wyn_display_settings", MODE_PRIVATE).getInt("media_overlay_x_percent", 50)));
    }

    private int getConfiguredMediaOverlayYPercent() {
        return Math.max(0, Math.min(100, getSharedPreferences(
                "wyn_display_settings", MODE_PRIVATE).getInt("media_overlay_y_percent", 50)));
    }

    private void updateFloatingTouchWarningIcon() {
        if (floatingTouchKey == null) return;
        Bitmap icon = WynWarningStore.makeTouchIcon();
        Bitmap previousIcon = floatingTouchIconBitmap;
        int configuredWidth = getConfiguredTouchWidthPx();
        ViewGroup.LayoutParams raw = floatingTouchKey.getLayoutParams();
        if (icon == null) {
            GradientDrawable base = new GradientDrawable();
            base.setShape(GradientDrawable.OVAL);
            base.setColor(Color.rgb(25, 35, 45));
            base.setStroke(dp(2), Color.rgb(80, 170, 230));
            floatingTouchKey.setBackground(base);
            floatingTouchKey.setText("●");
            floatingTouchIconBitmap = null;
            if (previousIcon != null && !previousIcon.isRecycled()) previousIcon.recycle();
            if (raw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) raw;
                params.width = configuredWidth;
                params.height = configuredWidth;
                floatingTouchKey.setLayoutParams(params);
            }
            return;
        }

        // Use the original popup's complete aspect ratio. No circular mask, crop,
        // opaque plate or border is applied, so transparent popup pixels stay transparent.
        BitmapDrawable image = new BitmapDrawable(getResources(), icon);
        image.setGravity(Gravity.FILL);
        floatingTouchKey.setBackground(image);
        floatingTouchIconBitmap = icon;
        if (previousIcon != null && previousIcon != icon && !previousIcon.isRecycled()) {
            previousIcon.recycle();
        }
        floatingTouchKey.setText("");
        floatingTouchKey.setContentDescription(
                "Popup cảnh báo WYN đầy đủ; giữ để về Home, kéo để di chuyển");

        if (raw instanceof FrameLayout.LayoutParams) {
            int width = configuredWidth;
            float ratio = icon.getHeight() / (float) Math.max(1, icon.getWidth());
            int height = Math.max(dp(48), Math.round(width * ratio));
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) raw;
            params.width = width;
            params.height = height;
            if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                params.rightMargin = Math.max(0, Math.min(params.rightMargin,
                        Math.max(0, root.getWidth() - width)));
                params.topMargin = Math.max(0, Math.min(params.topMargin,
                        Math.max(0, root.getHeight() - height)));
            }
            floatingTouchKey.setLayoutParams(params);
        }
    }

    private void createFloatingTouchKey() {
    if (floatingTouchKey != null) return;
    floatingTouchKey = new TextView(this);
    floatingTouchKey.setText("●");
    floatingTouchKey.setTextColor(Color.WHITE);
    floatingTouchKey.setTextSize(22);
    floatingTouchKey.setGravity(Gravity.CENTER);
    GradientDrawable bg = new GradientDrawable();
    bg.setShape(GradientDrawable.OVAL);
    bg.setColor(Color.rgb(25, 35, 45));
    bg.setStroke(dp(2), Color.rgb(80, 170, 230));
    floatingTouchKey.setBackground(bg);
    floatingTouchKey.setElevation(dp(60));
    SharedPreferences prefs = getSharedPreferences("v10_floating_key", MODE_PRIVATE);
    int initialTouchSize = getConfiguredTouchWidthPx();
    FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
            initialTouchSize, initialTouchSize, Gravity.TOP | Gravity.END);
    int savedX = prefs.getInt("x", dp(18));
    int savedY = prefs.getInt("y", dp(120));
    params.setMargins(0, savedY, savedX, 0);
    root.addView(floatingTouchKey, params);
    updateFloatingTouchWarningIcon();
    floatingTouchKey.setOnTouchListener(
                (view, event) -> {
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            floatingDragging = false;
                            floatingDownRawX = event.getRawX();
                            floatingDownRawY = event.getRawY();
                            floatingDownTime = SystemClock.uptimeMillis();
                            ViewGroup.LayoutParams lp = view.getLayoutParams();
                            if (lp instanceof FrameLayout.LayoutParams) {
                                FrameLayout.LayoutParams fp = (FrameLayout.LayoutParams) lp;
                                floatingStartX = fp.rightMargin;
                                floatingStartY = fp.topMargin;
                            }
                            return true;

                        case MotionEvent.ACTION_MOVE:
                            float dx = event.getRawX() - floatingDownRawX;
                            float dy = event.getRawY() - floatingDownRawY;
                            if (!floatingDragging
                                    && Math.hypot(dx, dy)
                                    > ViewConfiguration.get(this).getScaledTouchSlop()) {
                                floatingDragging = true;
                            }
                            if (floatingDragging) {
                                // The floating key is a child of root, so clamp its margins
                                // against the same coordinate space used by its FrameLayout.LayoutParams.
                                int width = root.getWidth();
                                int height = root.getHeight();
                                int keyWidth = view.getWidth() > 0 ? view.getWidth() : dp(58);
                                int keyHeight = view.getHeight() > 0 ? view.getHeight() : dp(58);
                                int right = Math.round(floatingStartX - dx);
                                int top = Math.round(floatingStartY + dy);
                                right = Math.max(0, Math.min(Math.max(0, width - keyWidth), right));
                                top = Math.max(0, Math.min(Math.max(0, height - keyHeight), top));
                                FrameLayout.LayoutParams fp =
                                        (FrameLayout.LayoutParams) view.getLayoutParams();
                                fp.rightMargin = right;
                                fp.topMargin = top;
                                view.setLayoutParams(fp);
                                positionFloatingMenuNearTouchKey();
                            }
                            return true;

                        case MotionEvent.ACTION_UP:
                            if (floatingDragging) {
                                FrameLayout.LayoutParams fp =
                                        (FrameLayout.LayoutParams) view.getLayoutParams();
                                prefs.edit()
                                        .putInt("x", fp.rightMargin)
                                        .putInt("y", fp.topMargin)
                                        .apply();
                                floatingDragging = false;
                                return true;
                            }
                            long held = SystemClock.uptimeMillis() - floatingDownTime;
                            if (held >= ViewConfiguration.getLongPressTimeout()) {
                                handleControlHome();
                                hideDrivingChrome();
                            } else {
                                showFloatingMenu();
                            }
                            view.performClick();
                            return true;

                        case MotionEvent.ACTION_CANCEL:
                            floatingDragging = false;
                            return true;

                        default:
                            return true;
                    }
                });;
    keepFloatingTouchKeyVisible();
    root.post(this::keepFloatingTouchKeyVisible);

    floatingVoiceButton = new TextView(this);
    floatingVoiceButton.setText("🎙");
    floatingVoiceButton.setTextColor(Color.WHITE);
    floatingVoiceButton.setTextSize(22);
    floatingVoiceButton.setGravity(Gravity.CENTER);
    floatingVoiceButton.setContentDescription("Kích hoạt trợ lý giọng nói");
    GradientDrawable voiceBg = new GradientDrawable();
    voiceBg.setShape(GradientDrawable.OVAL);
    voiceBg.setColor(Color.rgb(25, 35, 45));
    voiceBg.setStroke(dp(2), Color.rgb(80, 190, 150));
    floatingVoiceButton.setBackground(voiceBg);
    floatingVoiceButton.setElevation(dp(12));
    FrameLayout.LayoutParams voiceParams = new FrameLayout.LayoutParams(
            dp(58), dp(58), Gravity.BOTTOM | Gravity.START);
    voiceParams.setMargins(dp(18), 0, 0, dp(18));
    root.addView(floatingVoiceButton, voiceParams);
    floatingVoiceButton.setVisibility(View.GONE);
    floatingVoiceButton.setOnClickListener(v -> activateVoiceAssistant());
}

private void showFloatingMenu() {
    if (dashboardSidebar != null) {
        dashboardSidebar.setVisibility(View.VISIBLE);
        dashboardSidebar.bringToFront();
    }

    if (floatingMenu == null) {
        floatingMenu = new LinearLayout(this);
        floatingMenu.setOrientation(LinearLayout.HORIZONTAL);
        floatingMenu.setGravity(Gravity.CENTER);
        floatingMenu.setPadding(dp(6), dp(6), dp(6), dp(6));

        GradientDrawable menuBg = new GradientDrawable();
        menuBg.setColor(Color.argb(112, 15, 20, 26));
        menuBg.setCornerRadius(dp(18));
        menuBg.setStroke(dp(1), Color.argb(90, 190, 215, 235));
        floatingMenu.setBackground(menuBg);
        floatingMenu.setElevation(dp(28));

        addFloatingMenuButton("‹", "Back", () -> {
            handleControlBack();
            hideFloatingMenu();
            scheduleDrivingChromeAutoHide();
        });

        addFloatingMenuButton("⌂", "Home", () -> {
            handleControlHome();
            hideFloatingMenu();
            scheduleDrivingChromeAutoHide();
        });

        addFloatingMenuButton("▣", "Tasks", () -> {
            hideFloatingMenu();
            showTaskSwitcher();
            scheduleDrivingChromeAutoHide();
        });

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                -2, -2, Gravity.TOP | Gravity.END);
        root.addView(floatingMenu, params);
    }

    floatingMenu.setVisibility(View.VISIBLE);
    positionFloatingMenuNearTouchKey();
    root.post(this::positionFloatingMenuNearTouchKey);
    floatingMenu.bringToFront();
    keepFloatingTouchKeyVisible();
    scheduleDrivingChromeAutoHide();
}

private void keepFloatingTouchKeyVisible() {
    if (root == null || floatingTouchKey == null
            || floatingTouchKey.getParent() != root) return;
    floatingTouchKey.setVisibility(View.VISIBLE);
    floatingTouchKey.setElevation(dp(60));
    floatingTouchKey.bringToFront();
}

private void positionFloatingMenuNearTouchKey() {
    if (root == null || floatingTouchKey == null || floatingMenu == null
            || floatingMenu.getVisibility() != View.VISIBLE) return;
    if (root.getWidth() <= 0 || root.getHeight() <= 0) {
        root.post(this::positionFloatingMenuNearTouchKey);
        return;
    }

    ViewGroup.LayoutParams keyRaw = floatingTouchKey.getLayoutParams();
    ViewGroup.LayoutParams menuRaw = floatingMenu.getLayoutParams();
    if (!(keyRaw instanceof FrameLayout.LayoutParams)
            || !(menuRaw instanceof FrameLayout.LayoutParams)) return;

    FrameLayout.LayoutParams key = (FrameLayout.LayoutParams) keyRaw;
    FrameLayout.LayoutParams menu = (FrameLayout.LayoutParams) menuRaw;
    int rootWidth = root.getWidth();
    int rootHeight = root.getHeight();
    int keySize = floatingTouchKey.getWidth() > 0
            ? floatingTouchKey.getWidth() : dp(58);
    int gap = dp(8);

    floatingMenu.measure(
            View.MeasureSpec.makeMeasureSpec(rootWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(rootHeight, View.MeasureSpec.AT_MOST));
    int menuWidth = Math.min(rootWidth, floatingMenu.getMeasuredWidth());
    int menuHeight = Math.min(rootHeight, floatingMenu.getMeasuredHeight());
    if (menuWidth <= 0 || menuHeight <= 0) return;

    // Prefer the menu immediately left of the key. If the key is dragged
    // near the left edge, flip the menu to the right of the key.
    int keyLeft = rootWidth - key.rightMargin - keySize;
    int menuLeft = keyLeft - gap - menuWidth;
    if (menuLeft < 0) {
        menuLeft = Math.min(rootWidth - menuWidth, keyLeft + keySize + gap);
    }
    menuLeft = Math.max(0, Math.min(rootWidth - menuWidth, menuLeft));

    int menuTop = key.topMargin + (keySize - menuHeight) / 2;
    menuTop = Math.max(0, Math.min(rootHeight - menuHeight, menuTop));

    menu.gravity = Gravity.TOP | Gravity.END;
    menu.rightMargin = rootWidth - menuLeft - menuWidth;
    menu.topMargin = menuTop;
    floatingMenu.setLayoutParams(menu);
}

private void scheduleDrivingChromeAutoHide() {
    if ((dashboardSidebar == null || dashboardSidebar.getVisibility() != View.VISIBLE)
            && floatingMenu == null) return;
    handler.removeCallbacks(drivingChromeAutoHide);
    handler.postDelayed(drivingChromeAutoHide, 5000L);
}

private void hideDrivingChrome() {
    handler.removeCallbacks(drivingChromeAutoHide);
    if (dashboardSidebar != null) dashboardSidebar.setVisibility(View.GONE);
    hideFloatingMenu();
    // The floating touch key is the persistent entry point and must never auto-hide.
    keepFloatingTouchKeyVisible();
}

private void addFloatingMenuButton(String glyph, String label, Runnable action) {
    TextView button = new TextView(this);
    button.setText(glyph);
    button.setContentDescription(label);
    button.setTextColor(Color.WHITE);
    button.setTextSize(24);
    button.setGravity(Gravity.CENTER);
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(Color.argb(92, 28, 38, 48));
    bg.setCornerRadius(dp(10));
    button.setBackground(bg);
    button.setPadding(dp(10), 0, dp(10), 0);
    button.setOnClickListener(v -> action.run());
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(52), dp(52));
    params.setMargins(dp(3), 0, dp(3), 0);
    floatingMenu.addView(button, params);
}

private void hideFloatingMenu() {
    if (floatingMenu == null) return;
    root.removeView(floatingMenu);
    floatingMenu = null;
}

private void rememberProjectedTask(ComponentName component, V10ProjectionSession owner, int displayIndex) {
    if (component == null || owner == null) return;
    // One shared task list: an app is represented once regardless of which
    // projection surface currently owns its task. Ownership stays internal.
    for (int i = projectedTaskHistory.size() - 1; i >= 0; i--) {
        if (component.equals(projectedTaskHistory.get(i).component)) projectedTaskHistory.remove(i);
    }
    projectedTaskHistory.add(0, new ProjectedTaskEntry(component, owner, displayIndex));
    while (projectedTaskHistory.size() > 12) projectedTaskHistory.remove(projectedTaskHistory.size() - 1);
}

private void showTaskSwitcher() {
    scheduleDrivingChromeAutoHide();
    if (root == null) return;
    if (taskSwitcherLayer != null) { root.removeView(taskSwitcherLayer); taskSwitcherLayer = null; }
    taskSwitcherLayer = new FrameLayout(this);
    taskSwitcherLayer.setBackgroundColor(Color.rgb(10, 14, 19));
    taskSwitcherLayer.setElevation(dp(40));
    LinearLayout panel = new LinearLayout(this);
    panel.setOrientation(LinearLayout.VERTICAL);
    panel.setPadding(dp(18), dp(14), dp(18), dp(14));
    TextView heading = text("TASK ĐANG CHIẾU", 18, Color.WHITE);
    heading.setGravity(Gravity.CENTER_VERTICAL);
    panel.addView(heading, new LinearLayout.LayoutParams(-1, dp(48)));
    TextView close = text("✕", 22, Color.WHITE);
    close.setGravity(Gravity.CENTER);
    close.setContentDescription("Đóng danh sách task");
    panel.addView(close, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP | Gravity.END));
    close.setOnClickListener(v -> hideTaskSwitcher());
    ScrollView scroll = new ScrollView(this);
    taskSwitcherList = new LinearLayout(this);
    taskSwitcherList.setOrientation(LinearLayout.VERTICAL);
    scroll.addView(taskSwitcherList, new ScrollView.LayoutParams(-1, -2));
    panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
    if (activeBackgroundTarget != null && backgroundSession != null) rememberProjectedTask(activeBackgroundTarget, backgroundSession, 0);
    if (activeRightPaneTarget != null && rightPaneSession != null) rememberProjectedTask(activeRightPaneTarget, rightPaneSession, 1);
    if (activeTarget != null && session != null) rememberProjectedTask(activeTarget, session, fullscreenPaneLeft ? 0 : 1);
    if (projectedTaskHistory.isEmpty()) {
        TextView empty = text("Chưa có task nào đang chiếu.", 14, Color.LTGRAY);
        empty.setGravity(Gravity.CENTER);
        taskSwitcherList.addView(empty, new LinearLayout.LayoutParams(-1, dp(100)));
    } else {
        for (ProjectedTaskEntry entry : new ArrayList<>(projectedTaskHistory)) addProjectedTaskRow(entry);
    }
    taskSwitcherLayer.addView(panel, new FrameLayout.LayoutParams(-1, -1));
    root.addView(taskSwitcherLayer, new FrameLayout.LayoutParams(-1, -1));
    taskSwitcherLayer.bringToFront();
    keepFloatingTouchKeyVisible();
}

private void addProjectedTaskRow(ProjectedTaskEntry entry) {
    if (taskSwitcherList == null || entry == null || entry.component == null) return;
    ComponentName component = entry.component;
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(12), dp(6), dp(6), dp(6));
    GradientDrawable bg = new GradientDrawable();
    boolean active = entry.owner != null && entry.owner.isActive()
            && component.equals(entry.owner == backgroundSession ? activeBackgroundTarget
            : entry.owner == rightPaneSession ? activeRightPaneTarget : activeTarget);
    bg.setColor(active ? Color.rgb(35, 65, 83) : Color.rgb(27, 34, 42));
    bg.setCornerRadius(dp(12));
    row.setBackground(bg);
    TextView name = text(appLabelForComponent(component), 15, Color.WHITE);
    name.setGravity(Gravity.CENTER_VERTICAL);
    name.setMaxLines(2);
    row.addView(name, new LinearLayout.LayoutParams(0, dp(58), 1f));
    name.setOnClickListener(v -> {
        hideTaskSwitcher();
        if (entry.displayIndex == 0) {
            activeVoiceLeftPane = true;
            launchBackgroundProjection(component);
            if (fullscreenPaneActive) expandPaneToFullscreen(true, component);
        } else if (entry.displayIndex == 1) {
            activeVoiceLeftPane = false;
            launchRightPaneProjection(component);
            if (fullscreenPaneActive) expandPaneToFullscreen(false, component);
        } else {
            activeVoiceLeftPane = false;
            launchRightPaneProjection(component);
            expandPaneToFullscreen(false, component);
        }
    });
    TextView remove = text("×", 28, Color.WHITE);
    remove.setGravity(Gravity.CENTER);
    remove.setContentDescription("Đóng task " + appLabelForComponent(component));
    GradientDrawable closeBg = new GradientDrawable();
    closeBg.setShape(GradientDrawable.OVAL);
    closeBg.setColor(Color.rgb(180, 54, 54));
    remove.setBackground(closeBg);
    LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(dp(42), dp(42));
    closeParams.setMargins(dp(8), 0, 0, 0);
    row.addView(remove, closeParams);
    remove.setOnClickListener(v -> closeProjectedTask(entry));
    LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
    rowParams.setMargins(0, dp(4), 0, dp(4));
    taskSwitcherList.addView(row, rowParams);
}

private void closeProjectedTask(ProjectedTaskEntry entry) {
    if (entry == null || entry.component == null || entry.owner == null) return;
    ComponentName component = entry.component;
    boolean activeLeft = entry.owner == backgroundSession && component.equals(activeBackgroundTarget);
    boolean activeRight = entry.owner == rightPaneSession && component.equals(activeRightPaneTarget);
    entry.owner.closeTaskOnDisplay(component, closed -> {
        if (!closed) {
            Toast.makeText(this, "Không thể đóng task; CarAsistant giữ nguyên phiên chiếu.", Toast.LENGTH_LONG).show();
            return;
        }
        projectedTaskHistory.remove(entry);
        if (activeLeft) {
            stopBackgroundProjection();
            if (component.equals(activeTarget)) {
                activeTarget = null;
                V10SessionStore.clearTarget(this);
            }
            if (activeInputSession == backgroundSession) activeInputSession = null;
            hideTaskSwitcher();
            if (dualPaneHome != null) dualPaneHome.openPicker(true);
            return;
        }
        if (activeRight) {
            stopRightPaneProjection();
            if (component.equals(activeTarget)) {
                activeTarget = null;
                V10SessionStore.clearTarget(this);
            }
            if (activeInputSession == rightPaneSession) activeInputSession = null;
            hideTaskSwitcher();
            if (dualPaneHome != null) dualPaneHome.openPicker(false);
            return;
        }
        showTaskSwitcher();
    });
}

private void hideTaskSwitcher() {
    if (taskSwitcherLayer == null) return;
    root.removeView(taskSwitcherLayer);
    taskSwitcherLayer = null;
    taskSwitcherList = null;
}

    public void handleControlBack() {

        if (appPanel != null
                && appPanel
                        .getVisibility()
                == View.VISIBLE) {

            hideApps();

            return;
        }

        V10ProjectionSession target = activeInputSession;
        if (target == null || !target.isActive()) target = activeVoiceLeftPane ? backgroundSession : rightPaneSession;
        if (target == null || !target.isActive()) target = session;
        if (target != null && target.isActive()) target.back();
    }

    public void handleControlHome() {

        returnToLauncher();
    }

    public void handleControlRecents() { showTaskSwitcher(); }

    public void handleControlApps() {

        showApps();
    }

    @Override
    public void onBackPressed() {

        if (appPanel != null
                && appPanel
                        .getVisibility()
                == View.VISIBLE) {

            hideApps();

            return;
        }

        V10ProjectionSession target = activeInputSession;
        if (target == null || !target.isActive()) target = activeVoiceLeftPane ? backgroundSession : rightPaneSession;
        if (target == null || !target.isActive()) target = session;
        if (target != null && target.isActive()) { target.back(); return; }

        super.onBackPressed();
    }

    /** Called by the LSPosed steering-key bridge when Next is double-pressed. */
    public void handleSteeringVoice() {
        handler.post(this::startVoiceAssistantFromSteering);
    }

    private void startVoiceAssistantFromSteering() {
        if (voiceAssistantController == null) {
            Toast.makeText(this, "Trợ lý giọng nói chưa sẵn sàng.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Intent permissionIntent = new Intent(this, V10SettingsActivity.class);
            permissionIntent.putExtra(V10SettingsActivity.EXTRA_REQUEST_MICROPHONE, true);
            permissionIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(permissionIntent);
            return;
        }
        // Steering-wheel double-Next is a start command, never a toggle/cancel command.
        voiceAssistantController.startListening();
    }

    private void activateVoiceAssistant() {
        if (voiceAssistantController == null) {
            Toast.makeText(this, "Trợ lý giọng nói chưa sẵn sàng.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            Intent permissionIntent = new Intent(this, V10SettingsActivity.class);
            permissionIntent.putExtra(V10SettingsActivity.EXTRA_REQUEST_MICROPHONE, true);
            permissionIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(permissionIntent);
            return;
        }
        voiceAssistantController.toggleListening();
    }

    private String buildMapUri(ComponentName component, String query, boolean nearby) {
        if (component == null || query == null || query.trim().isEmpty()) return null;
        String encoded = Uri.encode(query.trim());
        if ("com.google.android.apps.maps".equals(component.getPackageName())) {
            if (nearby) return "geo:0,0?q=" + encoded;
            return "google.navigation:q=" + encoded;
        }
        // Many navigation apps accept geo: search intents; the target app may still
        // require confirmation or may not implement this generic Android URI.
        return "geo:0,0?q=" + encoded;
    }

    private String appLabelForComponent(ComponentName component) {
        if (component == null) return null;
        for (AppInfo app : apps) {
            if (component.getPackageName().equals(app.component.getPackageName())) return app.name;
        }
        return component.getPackageName();
    }

    private AppInfo findAppByVoice(String spokenName) {
        String query = VoiceCommandParser.normalize(spokenName);
        if (query.isEmpty()) return null;

        // Repair common Vietnamese speech-to-text substitutions for navigation app names.
        // Keep this dictionary narrow: it must not turn arbitrary speech into an app launch.
        if (query.equals("vietmep like") || query.equals("vietmap like")
                || query.equals("vietmep live") || query.equals("vietmap life")) {
            query = "vietmap live";
        }

        AppInfo best = null;
        int bestScore = 0;
        int secondBestScore = 0;
        for (AppInfo app : apps) {
            String label = VoiceCommandParser.normalize(app.name);
            String pkg = app.component.getPackageName().toLowerCase(Locale.ROOT);
            int score = 0;

            if (label.equals(query)) score = 130;
            else if (label.length() >= 4 && query.contains(label)) score = 100;
            else if (query.length() >= 4 && label.contains(query)) score = 90;

            // Prefer the exact requested app family before generic YouTube matching.
            if (query.contains("morphe") && pkg.contains("morphe")) score = Math.max(score, 140);
            if (query.contains("revanced") && pkg.contains("revanced")) score = Math.max(score, 140);
            if (query.contains("youtube music")) {
                boolean musicPackage = com.carassistant.v10.voice.MediaSearchUriBuilder
                        .isYouTubeMusicPackage(pkg);
                if (musicPackage) score = Math.max(score, 125);
                else if (pkg.contains("youtube")) score = Math.max(score, 65);
            } else if (query.equals("youtube") && pkg.contains("youtube")) {
                score = Math.max(score, 115);
            }
            if ((query.equals("maps") || query.equals("google maps"))
                    && (pkg.equals("com.google.android.apps.maps") || label.contains("maps"))) {
                score = Math.max(score, 120);
            }
            if (query.contains("spotify") && pkg.contains("spotify")) score = Math.max(score, 125);
            if (query.contains("zing mp3") && (pkg.contains("zing") || label.contains("zing mp3"))) {
                score = Math.max(score, 125);
            }
            if (query.contains("vietmap") && (pkg.contains("vietmap") || label.contains("vietmap"))) {
                score = Math.max(score, 125);
            }
            if (query.contains("navitel") && (pkg.contains("navitel") || label.contains("navitel"))) {
                score = Math.max(score, 125);
            }

            // Conservative fuzzy fallback for ASR typos (e.g. "vietmep like" ->
            // "vietmap live"). Require a high whole-label similarity and a clear winner.
            if (score < 60 && label.length() >= 5 && query.length() >= 5) {
                int similarity = VoiceCommandParser.nameSimilarityPercent(query, label);
                if (similarity >= 82) score = 60 + similarity - 82;
            }

            if (score > bestScore) {
                secondBestScore = bestScore;
                bestScore = score;
                best = app;
            } else if (score > secondBestScore) {
                secondBestScore = score;
            }
        }

        // Exact and explicit package-family matches win normally. For fuzzy-only
        // matches, require a margin so similarly named apps are not guessed.
        if (best == null || bestScore < 60) return null;
        if (bestScore < 80 && bestScore - secondBestScore < 6) return null;
        return best;
    }


    private String openAppByVoice(String spokenName) {
        return openAppByVoice(spokenName, VoiceCommandParser.TargetScreen.AUTO);
    }

    private String openAppByVoice(String spokenName, VoiceCommandParser.TargetScreen targetScreen) {
        AppInfo best = findAppByVoice(spokenName);
        if (best == null) return null;
        launchVoiceProjection(best.component, targetScreen, false);
        return best.name;
    }

    @Override
    public void onPause() {

        MediaSessionBridge.removeListener(mediaSessionListener);
        if (activeCarActivity == this) activeCarActivity = null;

        if (keyboardController != null) keyboardController.hide();
        if (voiceAssistantController != null) voiceAssistantController.cancelListening();
        resumed = false;

        handler.removeCallbacks(
                clockTicker);

        handler.removeCallbacks(
                targetPoller);

        super.onPause();

    }

    @Override
    public void onStop() {

        resumed = false;

        handler.removeCallbacks(
                clockTicker);

        handler.removeCallbacks(
                targetPoller);

        /* Display Core V1: Activity stop is not task close. */
        super.onStop();
    }

    @Override
    public void onDestroy() {

        try { unregisterReceiver(wynDisplaySettingsReceiver); }
        catch (IllegalArgumentException ignored) { }
        if (mediaArtwork != null) mediaArtwork.setImageDrawable(null);
        if (mediaArtworkBitmapOwned && mediaArtworkBitmap != null
                && !mediaArtworkBitmap.isRecycled()) mediaArtworkBitmap.recycle();
        mediaArtworkBitmap = null;
        mediaArtworkBitmapOwned = false;
        if (floatingTouchKey != null) floatingTouchKey.setBackground(null);
        if (floatingTouchIconBitmap != null && !floatingTouchIconBitmap.isRecycled()) {
            floatingTouchIconBitmap.recycle();
        }
        floatingTouchIconBitmap = null;
        hideTaskSwitcher();
        hideFloatingMenu();
        if (miniAccessEngine != null) {
            miniAccessEngine.close();
            miniAccessEngine = null;
        }
        handler.removeCallbacks(drivingChromeAutoHide);
        if (keyboardController != null) {
            keyboardController.stop();
            keyboardController = null;
        }
        resumed = false;


        handler.removeCallbacks(
                clockTicker);

        handler.removeCallbacks(
                targetPoller);

        if (voiceAssistantController != null) {
            voiceAssistantController.destroy();
            voiceAssistantController = null;
        }

        if (session != null && session != backgroundSession && session != rightPaneSession) {
            session.destroy();
        }
        session = null;
        if (backgroundSession != null) { backgroundSession.destroy(); backgroundSession = null; }
        if (rightPaneSession != null) { rightPaneSession.destroy(); rightPaneSession = null; }

        V10SessionStore
                .clearCurrentActivity(
                        this);

        root = null;
        textureView = null;
        rightTextureView = null;
        appTextureView = null;
        dualPaneHome = null;
        appProjectionLayer = null;
        projectionLayer = null;
        launcherLayer = null;
        dashboard = null;
        appPanel = null;
        dock = null;
        dashboardSidebar = null;
        floatingMenu = null;

        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(
            boolean hasFocus,
            boolean touchMode) {

        super.onWindowFocusChanged(
                hasFocus,
                touchMode);

        if (hasFocus) {
            applyChrome();
        }
    }

    private void updateClock() {

        if (clock == null
                || date == null) {
            return;
        }

        Date now =
                new Date();

        clock.setText(
                new SimpleDateFormat(
                        "HH:mm",
                        Locale.getDefault())
                        .format(now));

        date.setText(
                new SimpleDateFormat(
                        "EEEE, dd MMMM",
                        Locale.getDefault())
                        .format(now));
    }


    private LinearLayout.LayoutParams sidebarButtonParams() {
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(48));
        p.setMargins(dp(1),dp(2),dp(1),dp(2));
        return p;
    }

    private LinearLayout.LayoutParams sidebarFixedButtonParams() {
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(48));
        p.setMargins(dp(1),dp(2),dp(1),dp(2));
        return p;
    }

    private LinearLayout.LayoutParams sidebarQuickParams() {
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(54));
        p.setMargins(dp(1),dp(2),dp(1),dp(2));
        return p;
    }

    private TextView sidebarButton(String value) {
        TextView v = buttonText(value);
        v.setTextSize(9);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(2), dp(2), dp(2), dp(2));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(82, 29, 35, 42));
        bg.setCornerRadius(dp(12));
        v.setBackground(bg);
        return v;
    }

    private TextView circleButton(String value) {
        TextView v=text(value,15,Color.WHITE);
        v.setGravity(Gravity.CENTER);
        GradientDrawable g=new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(Color.rgb(22,27,33));
        g.setStroke(dp(2),Color.rgb(70,150,210));
        v.setBackground(g);
        return v;
    }

    private LinearLayout card() {

        LinearLayout box =
                new LinearLayout(this);

        box.setOrientation(
                LinearLayout.VERTICAL);

        box.setPadding(
                dp(14),
                dp(10),
                dp(14),
                dp(10));

        GradientDrawable bg =
                new GradientDrawable();

        bg.setColor(
                Color.rgb(
                        22,
                        27,
                        33));

        bg.setCornerRadius(
                dp(18));

        box.setBackground(bg);

        LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(
                        -1,
                        -1);

        p.setMargins(
                dp(4),
                dp(4),
                dp(4),
                dp(4));

        box.setLayoutParams(p);

        return box;
    }

        private TextView buttonText(
            String value) {

        TextView view =
                text(
                        value,
                        13,
                        Color.WHITE);

        view.setGravity(
                Gravity.CENTER);

        GradientDrawable bg =
                new GradientDrawable();

        bg.setColor(
                Color.rgb(
                        29,
                        35,
                        42));

        bg.setCornerRadius(
                dp(16));

        view.setBackground(bg);

        return view;
    }

    private TextView text(
            String value,
            float size,
            int color) {

        TextView view =
                new TextView(this);

        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);

        return view;
    }

            private int dp(
            float value) {

        return Math.round(
                value *
                getResources()
                        .getDisplayMetrics()
                        .density);
    }

    private static final class AppInfo {

        final ComponentName component;

        final String name;

        AppInfo(
                ComponentName component,
                String name) {

            this.component = component;
            this.name = name;
        }
    }
}
