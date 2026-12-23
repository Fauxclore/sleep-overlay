package dev.sleepoverlay;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import java.io.File;
import java.io.IOException;

/** Persistent configuration and storage paths for Sleep Overlay. */
final class OverlayConfig {
    private static final String PREFS = "sleep_overlay_prefs";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_FIT_MODE = "fit_mode";
    private static final String KEY_SELECTED_FILE = "selected_file";
    private static final String KEY_APPLIED_PATH = "applied_path";
    private static final String KEY_LAST_SIGNATURE = "last_signature";
    private static final String KEY_LAST_STATUS = "last_status";
    private static final String KEY_LAST_TIME = "last_time";

    private static final String OVERLAYS_DIR_NAME = "overlays";
    /**
     * Hidden dotfile inside Pictures/: Boox's com.onyx receiver copies any broadcast path into
     * /storage/emulated/0/Pictures/<basename> (and refuses to read Android/data/, creating a 0-byte
     * file, nor overwrite if the destination already exists). Writing directly to this single
     * dotfile keeps updates in place while MediaStore/Gallery skip dotfiles completely.
     */
    private static final String EXPORT_FILE_NAME = ".sleep_overlay.png";

    static final long DEBOUNCE_MS = 900L;
    static final long MIN_SCREENSHOT_INTERVAL_MS = 1100L;

    private final SharedPreferences prefs;
    private final File overlayDir;
    private final File exportFile;

    OverlayConfig(Context c) {
        Context app = c.getApplicationContext();
        this.prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.overlayDir = new File(app.getFilesDir(), OVERLAYS_DIR_NAME);
        File picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
        this.exportFile = new File(picturesDir, EXPORT_FILE_NAME);
        ensureFolderReady(this.overlayDir);
    }

    static void ensureFolderReady(File dir) {
        if (dir == null) return;
        if (!dir.exists()) {
            dir.mkdirs();
        }
        if (dir.isDirectory()) {
            File nomedia = new File(dir, ".nomedia");
            if (!nomedia.exists()) {
                try {
                    nomedia.createNewFile();
                } catch (IOException ignored) {}
            }
        }
    }

    File overlayDir() {
        ensureFolderReady(overlayDir);
        return overlayDir;
    }

    File exportFile() {
        File parent = exportFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        return exportFile;
    }

    String exportPath() {
        return exportFile.getAbsolutePath();
    }

    /**
     * When true, captures a screenshot and places the overlay PNG on top.
     * When false, skips screenshots and places the overlay PNG on a white background.
     */
    boolean isScreenshotEnabled() {
        return prefs.getBoolean(KEY_ENABLED, true);
    }

    void setScreenshotEnabled(boolean v) {
        prefs.edit().putBoolean(KEY_ENABLED, v).apply();
    }

    OverlayLayout.FitMode fitMode() {
        return OverlayLayout.FitMode.fromKey(prefs.getString(KEY_FIT_MODE, OverlayLayout.FitMode.FILL.key));
    }

    void setFitMode(OverlayLayout.FitMode mode) {
        prefs.edit().putString(KEY_FIT_MODE, mode.key).apply();
    }

    /** Returns the selected overlay file name inside overlayDir, or empty string for Shuffle (random). */
    String selectedFile() {
        String s = prefs.getString(KEY_SELECTED_FILE, "");
        if (s == null || s.trim().isEmpty()) return "";
        return new File(s.trim()).getName();
    }

    void setSelectedFile(String nameOrPath) {
        String clean = (nameOrPath == null || nameOrPath.trim().isEmpty())
                ? ""
                : new File(nameOrPath.trim()).getName();
        prefs.edit().putString(KEY_SELECTED_FILE, clean).apply();
    }

    String appliedPath() {
        return prefs.getString(KEY_APPLIED_PATH, "");
    }

    void setAppliedPath(String path) {
        prefs.edit().putString(KEY_APPLIED_PATH, path == null ? "" : path).apply();
    }

    String lastSignature() {
        return prefs.getString(KEY_LAST_SIGNATURE, "");
    }

    void setLastSignature(String sig) {
        prefs.edit().putString(KEY_LAST_SIGNATURE, sig == null ? "" : sig).apply();
    }

    String lastStatus() {
        return prefs.getString(KEY_LAST_STATUS, "Idle");
    }

    long lastTime() {
        return prefs.getLong(KEY_LAST_TIME, 0L);
    }

    void recordStatus(String status) {
        prefs.edit()
                .putString(KEY_LAST_STATUS, status)
                .putLong(KEY_LAST_TIME, System.currentTimeMillis())
                .apply();
    }
}
