package com.carassistant.mediaimlang;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Installs the three real 30-minute silent MP4 files bundled in the APK.
 * No on-device MediaCodec encoding is performed during playback startup.
 */
final class SilentMp4Factory {
    private static final String TAG = "MediaImLangMp4";
    private static final String[] ASSETS = {
            "silent/track01.mp4",
            "silent/track02.mp4",
            "silent/track03.mp4"
    };
    private static final String[] FILES = {
            "media-im-lang-track-01.mp4",
            "media-im-lang-track-02.mp4",
            "media-im-lang-track-03.mp4"
    };
    private static final long MIN_DURATION_MS = 1_799_000L;

    static List<File> getPlaylist(Context context) throws Exception {
        File directory = new File(context.getFilesDir(), "media-im-lang");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Cannot create private media directory");
        }

        List<File> result = new ArrayList<>(ASSETS.length);
        for (int i = 0; i < ASSETS.length; i++) {
            File target = new File(directory, FILES[i]);
            if (!isValidMp4(target)) {
                File temporary = new File(directory, FILES[i] + ".tmp");
                if (temporary.exists()) temporary.delete();
                copyAsset(context, ASSETS[i], temporary);
                if (!isValidMp4(temporary)) {
                    temporary.delete();
                    throw new IllegalStateException("Bundled MP4 " + (i + 1)
                            + " is invalid or shorter than 30 minutes");
                }
                if (target.exists() && !target.delete()) {
                    temporary.delete();
                    throw new IllegalStateException("Cannot replace cached MP4 " + (i + 1));
                }
                if (!temporary.renameTo(target)) {
                    temporary.delete();
                    throw new IllegalStateException("Cannot install MP4 " + (i + 1));
                }
            }
            result.add(target);
            Log.i(TAG, "Bundled MP4 ready track=" + (i + 1)
                    + ", bytes=" + target.length());
        }

        if (result.size() != 3) {
            throw new IllegalStateException("Expected exactly 3 bundled MP4 tracks");
        }
        return Collections.unmodifiableList(result);
    }

    private static void copyAsset(Context context, String asset, File destination)
            throws Exception {
        try (InputStream input = context.getAssets().open(asset);
             FileOutputStream output = new FileOutputStream(destination, false)) {
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > 0) output.write(buffer, 0, count);
            }
            output.getFD().sync();
        }
    }

    private static boolean isValidMp4(File file) {
        if (file == null || !file.isFile() || file.length() < 1024L) return false;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            String duration = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION);
            return duration != null && Long.parseLong(duration) >= MIN_DURATION_MS;
        } catch (Exception error) {
            Log.w(TAG, "Invalid silent MP4: " + file, error);
            return false;
        } finally {
            try { retriever.release(); } catch (RuntimeException ignored) { }
        }
    }

    private SilentMp4Factory() { }
}
