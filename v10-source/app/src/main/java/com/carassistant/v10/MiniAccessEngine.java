package com.carassistant.v10;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.TextureView;

import com.carassistant.v10.voice.VoiceCommandParser;
import com.google.android.gms.tasks.Task;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;


/**
 * CarAsistant-owned visual fallback for media selection on the projected display.
 *
 * The existing AccessibilityService gets a short first chance. If it has not
 * selected a result, this engine OCRs the TextureView that renders the virtual
 * display and injects a tap through the same display-specific root input path
 * used by projection touch. It never captures or taps the phone's main display.
 */
public final class MiniAccessEngine {
    private static final String TAG = "CarAsstMiniAccess";
    private static final String PREFS = "media_autoplay";
    private static final long ACCESSIBILITY_GRACE_MS = 1800L;
    private static final long RETRY_MS = 750L;
    private static final long MAX_PENDING_MS = 30000L;
    private static final int MAX_ATTEMPTS = 28;

    private final Context context;
    private final TextureView projectedView;
    private final V10ProjectionSession projectionSession;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TextRecognizer recognizer =
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);

    private boolean running;
    private boolean inFlight;
    private boolean ownsPendingRequest;
    private int attempts;
    private String expectedPackage = "";
    private String expectedQuery = "";

    public MiniAccessEngine(Context context, TextureView projectedView,
                            V10ProjectionSession projectionSession) {
        this.context = context.getApplicationContext();
        this.projectedView = projectedView;
        this.projectionSession = projectionSession;
    }

    /** Begin fallback after giving the system accessibility path time to work. */
    public void start() {
        stop();
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        expectedPackage = prefs.getString("target_package", "");
        expectedQuery = prefs.getString("query", "");
        // Media restore is owned exclusively by MediaPlaybackAccessibilityService.
        // The projected-display OCR fallback belongs to a different interaction path
        // and must never race the phone-display restore sequence.
        if ("MEDIA_RESTORE".equals(prefs.getString("automation_owner", "IDLE"))
                || expectedPackage.isEmpty() || expectedQuery.trim().isEmpty()
                || !"search".equals(prefs.getString("phase", ""))) {
            return;
        }
        running = true;
        attempts = 0;
        handler.postDelayed(scanTask, ACCESSIBILITY_GRACE_MS);
    }

    public void stop() {
        running = false;
        inFlight = false;
        handler.removeCallbacks(scanTask);
        releaseOwnership();
    }

    public void close() {
        stop();
        recognizer.close();
    }

    private final Runnable scanTask = new Runnable() {
        @Override public void run() {
            if (!running || inFlight) return;

            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (isHandoffOwned(prefs)) {
                stop();
                Log.i(TAG, "Visual media automation stopped: Home/WYN owns Accessibility");
                return;
            }
            String packageName = prefs.getString("target_package", "");
            String query = prefs.getString("query", "");
            String phase = prefs.getString("phase", "");
            long startedAt = prefs.getLong("started_at", 0L);
            int expectedDisplayId = prefs.getInt("target_display_id", -1);

            // Own both projected-display phases: result selection and Play action.
            if (!expectedPackage.equals(packageName) || !expectedQuery.equals(query)
                    || !("search".equals(phase) || "play".equals(phase))) {
                stop();
                return;
            }
            if (startedAt <= 0L || System.currentTimeMillis() - startedAt > MAX_PENDING_MS
                    || attempts >= MAX_ATTEMPTS) {
                Log.w(TAG, "Visual selection stopped: timeout/no matching result");
                stop();
                return;
            }
            if (projectionSession == null || !projectionSession.isActive()
                    || projectionSession.getDisplayId() != expectedDisplayId
                    || projectedView == null || !projectedView.isAvailable()
                    || projectedView.getWidth() < 1 || projectedView.getHeight() < 1) {
                scheduleRetry();
                return;
            }

            // Claim only after the system AccessibilityService has had its grace period.
            prefs.edit().putBoolean("mini_engine_active", true).apply();
            ownsPendingRequest = true;
            Bitmap bitmap;
            try {
                bitmap = projectedView.getBitmap();
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not capture projected TextureView", error);
                scheduleRetry();
                return;
            }
            if (bitmap == null) {
                scheduleRetry();
                return;
            }

            attempts++;
            inFlight = true;
            Task<Text> task;
            try {
                task = recognizer.process(InputImage.fromBitmap(bitmap, 0));
            } catch (RuntimeException error) {
                inFlight = false;
                bitmap.recycle();
                Log.w(TAG, "OCR could not process projected frame", error);
                scheduleRetry();
                return;
            }
            task.addOnSuccessListener(text -> {
                inFlight = false;
                if (!running) return;
                SharedPreferences current = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String currentPhase = current.getString("phase", "");
                Candidate candidate = "search".equals(currentPhase)
                        ? findCandidate(text, expectedQuery, bitmap.getWidth(), bitmap.getHeight())
                        : findPlayCandidate(text, bitmap.getWidth(), bitmap.getHeight());
                if (candidate != null && requestStillPending(expectedDisplayId)) {
                    if ("search".equals(currentPhase)) {
                        Log.i(TAG, "OCR selected projected search result; next scan locates Play");
                        projectionSession.tap(candidate.x, candidate.y);
                        current.edit().putString("phase", "play")
                                .putBoolean("mini_engine_active", true).apply();
                        ownsPendingRequest = true;
                        scheduleRetry();
                    } else {
                        Log.i(TAG, "OCR found projected Play control; sending Play tap");
                        projectionSession.tap(candidate.x, candidate.y);
                        current.edit().putString("phase", "await_session")
                                .putBoolean("mini_engine_active", false)
                                .putBoolean("accessibility_selection_done", true).apply();
                        ownsPendingRequest = false;
                        running = false;
                        handler.removeCallbacks(scanTask);
                    }
                } else {
                    scheduleRetry();
                }
            }).addOnFailureListener(error -> {
                inFlight = false;
                if (running) {
                    Log.w(TAG, "Projected OCR attempt failed", error);
                    scheduleRetry();
                }
            }).addOnCompleteListener(done -> {
                if (!bitmap.isRecycled()) bitmap.recycle();
            });
        }
    };

    private boolean requestStillPending(int expectedDisplayId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (isHandoffOwned(prefs)) return false;
        return expectedPackage.equals(prefs.getString("target_package", ""))
                && expectedQuery.equals(prefs.getString("query", ""))
                && ("search".equals(prefs.getString("phase", ""))
                    || "play".equals(prefs.getString("phase", "")))
                && expectedDisplayId == prefs.getInt("target_display_id", -1)
                && projectionSession != null && projectionSession.isActive()
                && projectionSession.getDisplayId() == expectedDisplayId;
    }

    private static boolean isHandoffOwned(SharedPreferences prefs) {
        String owner = prefs.getString("automation_owner", "IDLE");
        return "HOME_HANDOFF".equals(owner) || "WYN_LOADING".equals(owner)
                || "WYN_ACTIVE".equals(owner);
    }

    private void scheduleRetry() {
        if (!running) return;
        handler.removeCallbacks(scanTask);
        handler.postDelayed(scanTask, RETRY_MS);
    }

    private void releaseOwnership() {
        if (!ownsPendingRequest) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("mini_engine_active", false).apply();
        ownsPendingRequest = false;
    }

    private static Candidate findCandidate(Text recognized, String query,
                                           int imageWidth, int imageHeight) {
        String normalizedQuery = VoiceCommandParser.normalize(query);
        String[] tokens = normalizedQuery.split("\\s+");
        int usefulTokens = 0;
        for (String token : tokens) if (token.length() >= 2) usefulTokens++;
        int requiredMatches = usefulTokens <= 1 ? 1 : 2;
        Candidate best = null;

        for (Text.TextBlock block : recognized.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                Rect bounds = line.getBoundingBox();
                if (bounds == null || bounds.centerY() < imageHeight * 0.17f) continue;
                String lineText = VoiceCommandParser.normalize(line.getText());
                if (lineText.isEmpty()) continue;
                int matches = 0;
                for (String token : tokens) {
                    if (token.length() >= 2 && lineText.contains(token)) matches++;
                }
                if (matches < requiredMatches) continue;

                // Prefer more query-token matches, then the first plausible result below
                // the search toolbar. Tapping the recognized title is safer than guessing
                // the center of a whole card or clicking generic text such as "Play".
                int score = matches * 1000 - bounds.centerY();
                if (best == null || score > best.score) {
                    best = new Candidate(bounds.centerX(), bounds.centerY(), score, line.getText());
                }
            }
        }
        if (best != null) {
            Log.i(TAG, "OCR candidate text='" + best.text + "' score=" + best.score
                    + " frame=" + imageWidth + "x" + imageHeight);
        }
        return best;
    }

    private static Candidate findPlayCandidate(Text recognized, int imageWidth, int imageHeight) {
        Candidate best = null;
        for (Text.TextBlock block : recognized.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                Rect bounds = line.getBoundingBox();
                if (bounds == null) continue;
                String value = VoiceCommandParser.normalize(line.getText());
                boolean playLabel = value.equals("play") || value.equals("phat")
                        || value.equals("phat nhac") || value.equals("tiep tuc")
                        || value.equals("resume") || value.equals("reproducir")
                        || value.equals("lecture");
                if (!playLabel) continue;
                if (bounds.width() < imageWidth * 0.025f
                        || bounds.centerY() < imageHeight * 0.12f
                        || bounds.centerY() > imageHeight * 0.92f) continue;
                int score = bounds.width() * 2 - Math.abs(bounds.centerY() - imageHeight / 2);
                if (best == null || score > best.score) {
                    best = new Candidate(bounds.centerX(), bounds.centerY(), score, line.getText());
                }
            }
        }
        if (best != null) Log.i(TAG, "OCR Play candidate='" + best.text + "'");
        return best;
    }

    private static final class Candidate {
        final float x;
        final float y;
        final int score;
        final String text;

        Candidate(float x, float y, int score, String text) {
            this.x = x;
            this.y = y;
            this.score = score;
            this.text = text;
        }
    }
}
