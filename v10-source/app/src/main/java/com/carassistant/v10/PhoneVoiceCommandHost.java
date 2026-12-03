package com.carassistant.v10;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.widget.Toast;

import com.carassistant.v10.voice.MediaSearchUriBuilder;
import com.carassistant.v10.voice.VoiceCommandParser;
import com.carassistant.v10.voice.VoiceCommandRouter;

import java.util.List;
import java.util.Locale;

/** Executes voice commands on the phone display without creating an Android Auto projection. */
final class PhoneVoiceCommandHost implements VoiceCommandRouter.Host {
    private final Activity activity;
    private final PackageManager packageManager;

    PhoneVoiceCommandHost(Activity activity) {
        this.activity = activity;
        this.packageManager = activity.getPackageManager();
    }

    @Override public String openApp(String spokenName, VoiceCommandParser.TargetScreen targetScreen) {
        AppEntry app = findApp(spokenName);
        if (app == null || !launch(app.component, null)) return null;
        return app.label;
    }

    @Override public String openVoiceTask(String category, String query, String explicitProvider,
                                          VoiceCommandParser.TargetScreen targetScreen) {
        ComponentName selected = null;
        String label = null;
        if (explicitProvider != null && !explicitProvider.trim().isEmpty()) {
            AppEntry app = findApp(explicitProvider);
            if (app != null) {
                selected = app.component;
                label = app.label;
            }
        }
        if (selected == null) {
            String settingsCategory = "nearby".equals(category) ? "navigation" : category;
            selected = V10SessionStore.getDefaultVoiceApp(activity, settingsCategory);
            if (selected != null) label = appLabel(selected);
        }
        if (selected == null) {
            String[] candidates;
            if ("navigation".equals(category) || "nearby".equals(category)) {
                candidates = new String[]{"Google Maps", "Vietmap", "Navitel", "Maps"};
            } else if ("music".equals(category)) {
                candidates = new String[]{"Zing MP3", "Spotify", "YouTube Music", "NhacCuaTui"};
            } else if ("video".equals(category)) {
                candidates = new String[]{"YouTube"};
            } else {
                candidates = new String[]{"VTV Go", "FPT Play", "TV"};
            }
            for (String candidate : candidates) {
                AppEntry app = findApp(candidate);
                if (app != null) {
                    selected = app.component;
                    label = app.label;
                    break;
                }
            }
        }
        if (selected == null) return null;

        String uri = null;
        if (query != null && !query.trim().isEmpty()) {
            if ("music".equals(category) || "video".equals(category)) {
                uri = MediaSearchUriBuilder.build(selected.getPackageName(), query.trim(), category);
                if (uri == null) return null;
            } else if ("navigation".equals(category) || "nearby".equals(category)) {
                String encoded = Uri.encode(query.trim());
                uri = "com.google.android.apps.maps".equals(selected.getPackageName())
                        ? ("nearby".equals(category) ? "geo:0,0?q=" + encoded
                        : "google.navigation:q=" + encoded)
                        : "geo:0,0?q=" + encoded;
            }
        }
        if (uri != null && ("music".equals(category) || "video".equals(category))) {
            activity.getSharedPreferences("phone_voice_autoplay", Activity.MODE_PRIVATE).edit()
                    .putString("target_package", selected.getPackageName())
                    .putString("query", query.trim())
                    .putString("phase", "search")
                    .putInt("target_display_id", 0)
                    .putLong("started_at", System.currentTimeMillis())
                    .putBoolean("mini_engine_active", false)
                    .putBoolean("accessibility_selection_done", false)
                    .putLong("search_submitted_at", 0L)
                    .putInt("youtube_history_stage", 0)
                    .apply();
        }
        if (!launch(selected, uri)) {
            activity.getSharedPreferences("phone_voice_autoplay", Activity.MODE_PRIVATE).edit()
                    .putString("phase", "").remove("query").remove("target_package").apply();
            return null;
        }
        if (uri != null && ("music".equals(category) || "video".equals(category))) {
            MediaPlaybackAccessibilityService.requestPhoneVoiceAutomation();
        }
        return label == null ? selected.getPackageName() : label;
    }

    @Override public String expandPane(boolean leftPane) { return null; }

    @Override public void showAppPicker() {
        Toast.makeText(activity, "Danh sách ứng dụng có thể mở từ Cài đặt trên điện thoại.",
                Toast.LENGTH_SHORT).show();
    }

    @Override public void goHome() {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { activity.startActivity(home); } catch (RuntimeException ignored) { }
    }

    private boolean launch(ComponentName component, String uri) {
        if (component == null) return false;
        if (uri != null && !uri.trim().isEmpty()) {
            try {
                Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                        .setPackage(component.getPackageName())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (view.resolveActivity(packageManager) != null) {
                    activity.startActivity(view);
                    return true;
                }
            } catch (RuntimeException ignored) { }
        }
        Intent launch = packageManager.getLaunchIntentForPackage(component.getPackageName());
        if (launch == null) return false;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { activity.startActivity(launch); return true; }
        catch (RuntimeException error) { return false; }
    }

    private String appLabel(ComponentName component) {
        if (component == null) return null;
        try {
            return packageManager.getApplicationLabel(
                    packageManager.getApplicationInfo(component.getPackageName(), 0)).toString();
        } catch (PackageManager.NameNotFoundException error) {
            return component.getPackageName();
        }
    }

    private AppEntry findApp(String spokenName) {
        String query = VoiceCommandParser.normalize(spokenName);
        if (query.isEmpty()) return null;
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = packageManager.queryIntentActivities(launcher, 0);
        AppEntry best = null;
        int bestScore = 0;
        int secondScore = 0;
        for (ResolveInfo info : apps) {
            if (info.activityInfo == null || activity.getPackageName().equals(info.activityInfo.packageName)) continue;
            String label = info.loadLabel(packageManager).toString();
            String normalized = VoiceCommandParser.normalize(label);
            String pkg = info.activityInfo.packageName.toLowerCase(Locale.ROOT);
            int score = 0;
            if (normalized.equals(query)) score = 130;
            else if (normalized.length() >= 4 && query.contains(normalized)) score = 100;
            else if (query.length() >= 4 && normalized.contains(query)) score = 90;
            if (query.contains("youtube music") && MediaSearchUriBuilder.isYouTubeMusicPackage(pkg)) score = 125;
            if (query.equals("youtube") && pkg.contains("youtube")) score = Math.max(score, 115);
            if (query.contains("spotify") && pkg.contains("spotify")) score = Math.max(score, 125);
            if (query.contains("zing mp3") && pkg.contains("zing")) score = Math.max(score, 125);
            if (query.contains("vietmap") && pkg.contains("vietmap")) score = Math.max(score, 125);
            if (score > bestScore) {
                secondScore = bestScore;
                bestScore = score;
                best = new AppEntry(new ComponentName(info.activityInfo.packageName,
                        info.activityInfo.name), label);
            } else if (score > secondScore) {
                secondScore = score;
            }
        }
        if (bestScore < 60 || (bestScore < 80 && bestScore - secondScore < 6)) return null;
        return best;
    }

    private static final class AppEntry {
        final ComponentName component;
        final String label;
        AppEntry(ComponentName component, String label) {
            this.component = component;
            this.label = label;
        }
    }
}
