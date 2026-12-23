package dev.sleepoverlay;

import android.graphics.RectF;

import java.util.Locale;

/** Computes destination bounds for placing an overlay image onto a screen canvas. */
public final class OverlayLayout {

    public enum FitMode {
        FILL("fill", "Fill (crop edges)", "Fill", "Crops edges to fill the screen"),
        FIT("fit", "Fit (show whole)", "Fit", "Fits the whole image inside the screen"),
        CENTER("center", "Center (1:1)", "Center", "Keeps original size centered on screen"),
        STRETCH("stretch", "Stretch", "Stretch", "Stretches to match the exact screen size");

        public final String key;
        public final String label;
        public final String shortLabel;
        public final String hint;

        FitMode(String key, String label, String shortLabel, String hint) {
            this.key = key;
            this.label = label;
            this.shortLabel = shortLabel;
            this.hint = hint;
        }

        public static FitMode fromKey(String key) {
            if (key != null) {
                for (FitMode m : values()) {
                    if (m.key.equalsIgnoreCase(key)) return m;
                }
            }
            return FILL;
        }
    }

    public static final class Bounds {
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;

        Bounds(float left, float top, float right, float bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public float width() { return right - left; }
        public float height() { return bottom - top; }

        public RectF toRectF() {
            return new RectF(left, top, right, bottom);
        }
    }

    private OverlayLayout() {}

    public static Bounds computeBounds(int srcW, int srcH, int dstW, int dstH, FitMode mode) {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) {
            return new Bounds(0f, 0f, Math.max(0, dstW), Math.max(0, dstH));
        }
        switch (mode) {
            case STRETCH:
                return new Bounds(0f, 0f, dstW, dstH);
            case FIT: {
                float scale = Math.min((float) dstW / srcW, (float) dstH / srcH);
                float w = srcW * scale;
                float h = srcH * scale;
                float left = (dstW - w) / 2f;
                float top = (dstH - h) / 2f;
                return new Bounds(left, top, left + w, top + h);
            }
            case CENTER: {
                float left = (dstW - srcW) / 2f;
                float top = (dstH - srcH) / 2f;
                return new Bounds(left, top, left + srcW, top + srcH);
            }
            case FILL:
            default: {
                float scale = Math.max((float) dstW / srcW, (float) dstH / srcH);
                float w = srcW * scale;
                float h = srcH * scale;
                float left = (dstW - w) / 2f;
                float top = (dstH - h) / 2f;
                return new Bounds(left, top, left + w, top + h);
            }
        }
    }

    public static String stripPngExtension(String name) {
        if (name == null) return "";
        if (name.toLowerCase(Locale.ROOT).endsWith(".png")) {
            return name.substring(0, name.length() - 4);
        }
        return name;
    }

    public static String formatFileSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        long kb = Math.round(bytes / 1024.0);
        if (kb < 1024L) return kb + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    public static String sanitizeFileName(String raw, long fallbackTimestamp) {
        if (raw == null || raw.trim().isEmpty()) {
            return "overlay_" + fallbackTimestamp + ".png";
        }
        String clean = raw.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        if (clean.isEmpty()) {
            return "overlay_" + fallbackTimestamp + ".png";
        }
        return clean.toLowerCase(Locale.ROOT).endsWith(".png") ? clean : clean + ".png";
    }
}
