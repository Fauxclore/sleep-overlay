package dev.sleepoverlay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AtomicFile;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Picks overlay PNGs, composites them onto a screenshot or white canvas, and writes the sleep PNG atomically. */
final class OverlayCompositor {
    private static final Random RNG = new Random();
    private volatile File lastPicked;

    static List<File> listOverlayPngs(File dir) {
        List<File> out = new ArrayList<>();
        if (dir == null) return out;
        File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".png")) {
                out.add(f);
            }
        }
        Collections.sort(out, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    static File resolveSelectedFile(OverlayConfig cfg) {
        String name = cfg.selectedFile();
        if (name.isEmpty()) return null;
        File f = new File(cfg.overlayDir(), name);
        return f.isFile() ? f : null;
    }

    File pickOverlay(OverlayConfig cfg) {
        File specific = resolveSelectedFile(cfg);
        if (specific != null) {
            lastPicked = specific;
            return specific;
        }
        List<File> all = listOverlayPngs(cfg.overlayDir());
        if (all.isEmpty()) return null;
        if (all.size() == 1) {
            lastPicked = all.get(0);
            return lastPicked;
        }
        List<File> candidates = new ArrayList<>(all.size());
        for (File f : all) {
            if (!f.equals(lastPicked)) candidates.add(f);
        }
        if (candidates.isEmpty()) candidates = all;
        lastPicked = candidates.get(RNG.nextInt(candidates.size()));
        return lastPicked;
    }

    static int[] screenSize(Context c) {
        try {
            WindowManager wm = c.getSystemService(WindowManager.class);
            if (wm != null) {
                Rect bounds = wm.getMaximumWindowMetrics().getBounds();
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return new int[]{bounds.width(), bounds.height()};
                }
            }
        } catch (Throwable ignored) {}
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        return new int[]{Math.max(1, dm.widthPixels), Math.max(1, dm.heightPixels)};
    }

    static String whiteSignature(File overlayFile, OverlayLayout.FitMode mode, int w, int h) {
        return "white|" + overlayFile.getName() + "|" + overlayFile.length() + "|" + overlayFile.lastModified()
                + "|" + mode.key + "|" + w + "x" + h;
    }

    static String renderWhiteAndSave(Context c, File overlayFile, OverlayConfig cfg, boolean forceApply) {
        if (overlayFile == null || !overlayFile.isFile()) {
            return "No overlay PNG added";
        }
        int[] sz = screenSize(c);
        int w = sz[0];
        int h = sz[1];
        File outFile = cfg.exportFile();
        String sig = whiteSignature(overlayFile, cfg.fitMode(), w, h);

        if (!forceApply && outFile.isFile()
                && sig.equals(cfg.lastSignature())
                && outFile.getAbsolutePath().equals(cfg.appliedPath())) {
            return "OK (white): " + overlayFile.getName();
        }

        Bitmap white = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        white.eraseColor(Color.WHITE);
        String status = compositeAndSave(c, white, overlayFile, cfg, forceApply);
        if (status.startsWith("OK:")) {
            cfg.setLastSignature(sig);
            return "OK (white): " + overlayFile.getName();
        }
        return status;
    }

    static String compositeAndSave(Context c, Bitmap background, File overlayFile, OverlayConfig cfg, boolean forceApply) {
        if (background == null) return "Background bitmap null";
        if (overlayFile == null || !overlayFile.isFile()) {
            background.recycle();
            return "No overlay PNG added";
        }

        int w = background.getWidth();
        int h = background.getHeight();
        Bitmap overlay = decodeOverlay(overlayFile, w, h);
        if (overlay == null) {
            background.recycle();
            return "Failed to decode: " + overlayFile.getName();
        }

        try {
            Canvas canvas = new Canvas(background);
            RectF dst = OverlayLayout.computeBounds(
                    overlay.getWidth(), overlay.getHeight(), w, h, cfg.fitMode()).toRectF();
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            canvas.drawBitmap(overlay, null, dst, paint);
        } finally {
            overlay.recycle();
        }

        File outFile = cfg.exportFile();
        boolean existedBefore = outFile.isFile() && outFile.length() > 0;
        AtomicFile atomic = new AtomicFile(outFile);
        FileOutputStream fos = null;
        try {
            fos = atomic.startWrite();
            if (!background.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                throw new IOException("PNG compress returned false");
            }
            atomic.finishWrite(fos);
        } catch (Exception e) {
            if (fos != null) atomic.failWrite(fos);
            return "Save failed: " + e.getMessage();
        } finally {
            background.recycle();
        }

        cfg.setLastSignature("");
        if (forceApply || !existedBefore || !outFile.getAbsolutePath().equals(cfg.appliedPath())) {
            if (OnyxSleep.apply(c, outFile)) {
                cfg.setAppliedPath(outFile.getAbsolutePath());
            }
        }
        return "OK: " + overlayFile.getName();
    }

    static boolean isValidImageFile(File f) {
        if (f == null || !f.isFile()) return false;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        return bounds.outWidth > 0 && bounds.outHeight > 0;
    }

    static Bitmap decodeThumbnail(File f, int targetW, int targetH) {
        if (f == null || !f.isFile()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
    }

    private static Bitmap decodeOverlay(File f, int targetW, int targetH) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
    }
}
