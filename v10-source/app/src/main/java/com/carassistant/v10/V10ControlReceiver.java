package com.carassistant.v10;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.view.KeyEvent;

import java.util.LinkedHashMap;
import java.util.Map;

public final class V10ControlReceiver
        extends BroadcastReceiver {

    public static final String ACTION =
            "com.carassistant.v10.CONTROL";
    public static final String EXTRA_COMMAND =
            "command";

    private static final String ACTION_STEERING_RAW_MEDIA_KEY =
            "com.carassistant.v10.STEERING_RAW_MEDIA_KEY";
    private static volatile SteeringWheelMediaKeyHandler rawKeyObserver;

    // Policy observes PASS_TO_USER before the foreground app receives the key.
    // If that app does not consume it, Android may later deliver the same event
    // through MediaSessionService. Suppress that duplicate physical event.
    private static final Object RAW_EVENT_LOCK = new Object();
    private static final LinkedHashMap<String, Long> RECENT_RAW_EVENTS =
            new LinkedHashMap<String, Long>(32, 0.75f, true);
    private static final long RAW_EVENT_DEDUPE_WINDOW_MS = 1500L;

    private static boolean isDuplicateRawEvent(Intent intent) {
        KeyEvent event;
        try {
            event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        } catch (RuntimeException error) {
            return false;
        }
        if (event == null) return false;

        String key = event.getDeviceId() + ":" + event.getKeyCode() + ":"
                + event.getAction() + ":" + event.getDownTime() + ":"
                + event.getEventTime() + ":" + event.getRepeatCount();
        long now = android.os.SystemClock.uptimeMillis();
        synchronized (RAW_EVENT_LOCK) {
            java.util.Iterator<Map.Entry<String, Long>> iterator =
                    RECENT_RAW_EVENTS.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, Long> entry = iterator.next();
                if (now - entry.getValue() > RAW_EVENT_DEDUPE_WINDOW_MS) {
                    iterator.remove();
                }
            }
            if (RECENT_RAW_EVENTS.containsKey(key)) return true;
            RECENT_RAW_EVENTS.put(key, now);
            while (RECENT_RAW_EVENTS.size() > 64) {
                String eldest = RECENT_RAW_EVENTS.keySet().iterator().next();
                RECENT_RAW_EVENTS.remove(eldest);
            }
            return false;
        }
    }

    private static SteeringWheelMediaKeyHandler getRawKeyObserver(Context context) {
        SteeringWheelMediaKeyHandler current = rawKeyObserver;
        if (current != null) return current;
        synchronized (V10ControlReceiver.class) {
            if (rawKeyObserver == null) {
                Context app = context.getApplicationContext();
                rawKeyObserver = new SteeringWheelMediaKeyHandler(
                        new SteeringWheelMediaKeyHandler.Actions() {
                            // SystemMediaKeyHooks consumes the original event after
                            // relaying it here, so this is the single owner for all gestures.
                            @Override public void onNext() { MediaSessionBridge.skipNext(); }
                            @Override public void onPrevious() { MediaSessionBridge.skipPrevious(); }
                            @Override public void onSeekForward() { MediaSessionBridge.seekBy(15000L); }
                            @Override public void onSeekBackward() { MediaSessionBridge.seekBy(-15000L); }
                            @Override public void onVoiceAssistant() {
                                Intent voice = new Intent("com.carassistant.v10.STEERING_VOICE")
                                        .setPackage(app.getPackageName());
                                app.sendBroadcast(voice);
                            }
                        });
            }
            return rawKeyObserver;
        }
    }

    private static void startPhoneVoiceAssistant(Context context, BroadcastReceiver.PendingResult pendingResult) {
        final String activityName = context.getPackageName() + "/.V10DashboardActivity";
        final String extraName = V10DashboardActivity.EXTRA_START_PHONE_VOICE;
        final long launchRequestedAt = System.currentTimeMillis();
        context.getSharedPreferences("phone_voice_autoplay", Context.MODE_PRIVATE).edit()
                .putString("assistant_state", "LAUNCH_REQUESTED")
                .putLong("assistant_state_at", launchRequestedAt)
                .putLong("assistant_launch_requested_at", launchRequestedAt)
                .remove("assistant_listening_at").apply();
        RootShellSession.EXEC.execute(() -> {
            RootShellSession shell = new RootShellSession();
            boolean launched = false;
            try {
                String output = shell.run(10, "am start -W --user 0 --display 0 -n " + activityName
                        + " --ez " + extraName + " true -f 0x10000000");
                launched = output != null && output.contains("Status: ok")
                        && !output.contains("Error:") && !output.contains("Exception");
                Log.i("CarAssistantSteering", "PHONE_VOICE_ACTIVITY_LAUNCH_RESULT=" + launched
                        + "; output=" + output);
            } catch (RuntimeException rootError) {
                Log.w("CarAssistantSteering", "Phone voice launch with display targeting failed", rootError);
            }
            if (!launched) {
                try {
                    String output = shell.run(10, "am start -W --user 0 -n " + activityName
                            + " --ez " + extraName + " true -f 0x10000000");
                    launched = output != null && output.contains("Status: ok")
                            && !output.contains("Error:") && !output.contains("Exception");
                    Log.i("CarAssistantSteering", "PHONE_VOICE_ACTIVITY_FALLBACK_RESULT=" + launched
                            + "; output=" + output);
                } catch (RuntimeException fallbackError) {
                    Log.w("CarAssistantSteering", "Phone voice launch fallback failed", fallbackError);
                }
            }
            if (launched) {
                long deadline = android.os.SystemClock.elapsedRealtime() + 10000L;
                String assistantState = "STARTING";
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    android.content.SharedPreferences voiceState =
                            context.getSharedPreferences("phone_voice_autoplay", Context.MODE_PRIVATE);
                    long listeningAt = voiceState.getLong("assistant_listening_at", 0L);
                    assistantState = listeningAt >= launchRequestedAt ? "LISTENING"
                            : voiceState.getString("assistant_state", "STARTING");
                    if ("LISTENING".equals(assistantState)
                            || "WAITING_PERMISSION".equals(assistantState)
                            || "MIC_PERMISSION_DENIED".equals(assistantState)
                            || "NEEDS_ATTENTION".equals(assistantState)) break;
                    android.os.SystemClock.sleep(250L);
                }
                if ("LISTENING".equals(assistantState)) {
                    Log.i("CarAssistantSteering", "PHONE_VOICE_ASSISTANT_READY; SpeechRecognizer is listening");
                } else {
                    Log.w("CarAssistantSteering", "PHONE_VOICE_ACTIVITY_OPENED_BUT_LISTENING_NOT_CONFIRMED; state="
                            + assistantState + "; check microphone permission or speech service");
                }
            }
            if (!launched) {
                try {
                    Intent fallback = new Intent(context, V10DashboardActivity.class)
                            .putExtra(extraName, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    context.startActivity(fallback);
                    Log.i("CarAssistantSteering", "PHONE_VOICE_ACTIVITY_APP_CONTEXT_FALLBACK_SENT");
                } catch (RuntimeException launchError) {
                    Log.e("CarAssistantSteering", "PHONE_VOICE_ACTIVITY_LAUNCH_FAILED", launchError);
                }
            }
            shell.destroy();
            if (pendingResult != null) pendingResult.finish();
        });
    }

    @Override
    public void onReceive(
            Context context,
            Intent intent) {

        if (intent == null) {
            return;
        }

        String action = intent.getAction();
        if (ACTION_STEERING_RAW_MEDIA_KEY.equals(action)) {
            if (isDuplicateRawEvent(intent)) {
                Log.d("CarAssistantSteering", "Ignored duplicate raw media key");
                return;
            }
            KeyEvent observed = null;
            try { observed = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT); }
            catch (RuntimeException ignored) { }
            if (observed != null) {
                Log.i("CarAssistantSteering", "DIAG_RAW_KEY code="
                        + KeyEvent.keyCodeToString(observed.getKeyCode())
                        + " action=" + (observed.getAction() == KeyEvent.ACTION_DOWN ? "DOWN" : "UP")
                        + " repeat=" + observed.getRepeatCount()
                        + " device=" + observed.getDeviceId()
                        + " eventTime=" + observed.getEventTime());
            } else {
                Log.w("CarAssistantSteering", "DIAG_RAW_KEY missing KeyEvent extra");
            }
            getRawKeyObserver(context).handle(intent);
            return;
        }
        if ("com.carassistant.v10.STEERING_VOICE".equals(action)) {
            Log.i("CarAssistantSteering", "DIAG_STEERING_VOICE received");
            V10CarActivity activity = V10SessionStore.getCurrentActivity();
            if (!V10SessionStore.hasCarActivityOpenedThisSession(context)) {
                Log.i("CarAssistantSteering", "DIAG_PHONE_VOICE_FALLBACK; AA activity not opened this session");
                startPhoneVoiceAssistant(context, goAsync());
            } else if (activity != null) {
                activity.handleSteeringVoice();
            } else {
                V10SessionStore.requestPendingSteeringVoice();
                Log.w("CarAssistantSteering", "DIAG_STEERING_VOICE_QUEUED_NO_CAR_ACTIVITY; "
                        + "AA mode was already initialized in this session");
            }
            return;
        }
        if ("com.carassistant.v10.STEERING_MEDIA_NEXT".equals(action)) {
            Log.i("CarAssistantSteering", "Receiver got STEERING_MEDIA_NEXT");
            MediaSessionBridge.skipNext();
            return;
        }
        if ("com.carassistant.v10.STEERING_MEDIA_PREVIOUS".equals(action)) {
            Log.i("CarAssistantSteering", "Receiver got STEERING_MEDIA_PREVIOUS");
            MediaSessionBridge.skipPrevious();
            return;
        }
        if ("com.carassistant.v10.STEERING_MEDIA_SEEK".equals(action)) {
            int direction = intent.getIntExtra("direction", 0);
            Log.i("CarAssistantSteering", "Receiver got STEERING_MEDIA_SEEK direction=" + direction);
            if (direction != 0) MediaSessionBridge.seekBy(direction > 0 ? 15000L : -15000L);
            return;
        }

        if (!ACTION.equals(action)) {
            return;
        }

        String command =
                intent.getStringExtra(
                        EXTRA_COMMAND);

        if (command == null) {
            return;
        }

        command =
                command.trim()
                        .toLowerCase();

        V10CarActivity activity =
                V10SessionStore
                        .getCurrentActivity();

        if (activity == null) {
            return;
        }

        switch (command) {

            case "back":
                activity.handleControlBack();
                break;

            case "home":
                activity.handleControlHome();
                break;

            case "recents":
                activity.handleControlRecents();
                break;

            case "apps":
                activity.handleControlApps();
                break;

            default:
                break;
        }
    }
}
