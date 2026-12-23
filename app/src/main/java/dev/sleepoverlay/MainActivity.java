package dev.sleepoverlay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Clean, high-contrast e-ink interface for Global Sleep Overlay. */
public final class MainActivity extends Activity {
    private static final int REQ_PICK_PNG = 1001;

    private OverlayConfig cfg;
    private OverlayCompositor localCompositor;
    private ExecutorService bgExecutor;
    private LinearLayout root;
    private final Map<String, Bitmap> thumbCache = new HashMap<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        cfg = new OverlayConfig(this);
        localCompositor = new OverlayCompositor();
        bgExecutor = Executors.newSingleThreadExecutor();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        root.setPadding(p, dp(24), p, dp(28));
        scroll.addView(root);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
    }

    @Override
    protected void onDestroy() {
        if (bgExecutor != null) bgExecutor.shutdownNow();
        clearThumbCache();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_PNG && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) {
                importPngs(uris);
            }
        }
    }

    private void render() {
        root.removeAllViews();

        boolean hasFiles = Environment.isExternalStorageManager();
        boolean hasService = SleepOverlayService.instance != null;
        boolean screenshotOn = cfg.isScreenshotEnabled();
        List<File> pngs = OverlayCompositor.listOverlayPngs(cfg.overlayDir());
        pruneThumbCache(pngs);

        // If the selected file was deleted externally, fall back cleanly to Shuffle
        String selectedName = cfg.selectedFile();
        if (!selectedName.isEmpty() && !new File(cfg.overlayDir(), selectedName).isFile()) {
            cfg.setSelectedFile("");
            selectedName = "";
        }

        // Header
        TextView title = makeText("Sleep Overlay", 24, true);
        root.addView(title);
        String modeSummary = screenshotOn ? "Screenshot + Overlay" : "White Background Only";
        String svcSummary = hasService ? "Auto-update active" : "Auto-update off";
        TextView subtitle = makeText(modeSummary + "  •  " + svcSummary, 14, false);
        subtitle.setTextColor(Color.rgb(70, 70, 70));
        subtitle.setPadding(0, dp(4), 0, dp(16));
        root.addView(subtitle);

        // Setup prompt (only shown when required permissions/service aren't enabled)
        if (!hasFiles || !hasService) {
            LinearLayout setup = cardBox(dp(1), Color.BLACK);
            setup.addView(sectionTitle("Setup Required", 4));
            if (!hasFiles) {
                TextView filesNote = makeText(
                        "Grant All Files Access so Sleep Overlay can update the hidden sleep screen image that Boox reads.",
                        13, false);
                filesNote.setTextColor(Color.rgb(60, 60, 60));
                filesNote.setPadding(0, 0, 0, dp(8));
                setup.addView(filesNote);
                LinearLayout.LayoutParams btnLp = marginBottom(hasService ? 0 : 12);
                setup.addView(styledButton("Grant All Files Access", true, () -> {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                }), btnLp);
            }
            if (!hasService) {
                TextView setupNote = makeText(
                        screenshotOn
                                ? "Enable Global Sleep Overlay in Accessibility settings to capture screenshots automatically."
                                : "Enable Global Sleep Overlay in Accessibility settings to rotate images automatically when sleeping.",
                        13, false);
                setupNote.setTextColor(Color.rgb(60, 60, 60));
                setupNote.setPadding(0, 0, 0, dp(8));
                setup.addView(setupNote);
                setup.addView(styledButton("Open Accessibility Settings", hasFiles, () ->
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
            }
            root.addView(setup, marginBottom(16));
        }

        // Background Mode + Fit card
        LinearLayout controls = cardBox(dp(1), Color.BLACK);
        controls.addView(sectionTitle("Background Mode", 8));

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.addView(segmentButton("Screenshot", screenshotOn, () -> {
            if (!cfg.isScreenshotEnabled()) {
                cfg.setScreenshotEnabled(true);
                applySleepScreenUpdate(true, "Screenshot overlay enabled");
                render();
            }
        }), weightedParams(0, 4));
        modeRow.addView(segmentButton("White BG", !screenshotOn, () -> {
            if (cfg.isScreenshotEnabled()) {
                cfg.setScreenshotEnabled(false);
                applySleepScreenUpdate(true, "Using white background");
                render();
            }
        }), weightedParams(4, 0));
        controls.addView(modeRow, marginBottom(8));

        TextView modeHint = makeText(
                screenshotOn
                        ? "Takes a screenshot and places your PNG over it when sleeping."
                        : "Skips screenshots and places your original PNG on a plain white background.",
                13, false);
        modeHint.setTextColor(Color.rgb(70, 70, 70));
        modeHint.setPadding(0, 0, 0, dp(14));
        controls.addView(modeHint);

        // Divider
        View divider = new View(this);
        divider.setBackgroundColor(Color.rgb(210, 210, 210));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        divLp.bottomMargin = dp(14);
        controls.addView(divider, divLp);

        controls.addView(sectionTitle("Image Fit", 8));
        OverlayLayout.FitMode currentFit = cfg.fitMode();
        LinearLayout fitRow = new LinearLayout(this);
        fitRow.setOrientation(LinearLayout.HORIZONTAL);
        OverlayLayout.FitMode[] modes = OverlayLayout.FitMode.values();
        for (int i = 0; i < modes.length; i++) {
            OverlayLayout.FitMode m = modes[i];
            int leftMargin = (i == 0) ? 0 : dp(3);
            int rightMargin = (i == modes.length - 1) ? 0 : dp(3);
            fitRow.addView(segmentButton(m.shortLabel, m == currentFit, () -> {
                if (cfg.fitMode() != m) {
                    cfg.setFitMode(m);
                    applySleepScreenUpdate(true, "Fit: " + m.shortLabel);
                    render();
                }
            }), weightedParamsPx(leftMargin, rightMargin));
        }
        controls.addView(fitRow, marginBottom(8));

        TextView fitHint = makeText(currentFit.hint, 13, false);
        fitHint.setTextColor(Color.rgb(70, 70, 70));
        controls.addView(fitHint);
        root.addView(controls, marginBottom(16));

        // Overlay Images card
        LinearLayout imagesCard = cardBox(dp(1), Color.BLACK);

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView imgTitle = makeText("Overlay Images (" + pngs.size() + ")", 16, true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, -2, 1f);
        headerRow.addView(imgTitle, titleLp);

        Button addBtn = compactButton("+ Add PNG", true, this::openPngPicker);
        headerRow.addView(addBtn);
        imagesCard.addView(headerRow, marginBottom(12));

        if (pngs.isEmpty()) {
            TextView empty = makeText(
                    "No overlay images yet.\nTap \"+ Add PNG\" to import transparent PNG files. Images stay inside app data and won't appear in your Gallery.",
                    14, false);
            empty.setTextColor(Color.rgb(75, 75, 75));
            empty.setPadding(dp(4), dp(10), dp(4), dp(10));
            imagesCard.addView(empty);
        } else {
            if (pngs.size() >= 2) {
                boolean shuffleActive = selectedName.isEmpty();
                imagesCard.addView(shuffleRow(shuffleActive, pngs.size(), () -> {
                    cfg.setSelectedFile("");
                    applySleepScreenUpdate(true, "Shuffle enabled");
                    render();
                }), marginBottom(8));
            }
            for (int i = 0; i < pngs.size(); i++) {
                File f = pngs.get(i);
                boolean active = (pngs.size() == 1 && selectedName.isEmpty())
                        || f.getName().equals(selectedName);
                View row = imageRow(f, active);
                imagesCard.addView(row, i == pngs.size() - 1 ? new LinearLayout.LayoutParams(-1, -2) : marginBottom(8));
            }
        }
        root.addView(imagesCard);
    }

    private void openPngPicker() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("image/png");
        pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(pick, REQ_PICK_PNG);
    }

    private View shuffleRow(boolean selected, int count, Runnable onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(12), dp(12), dp(12));
        row.setBackground(borderedBg(selected ? Color.rgb(242, 242, 242) : Color.WHITE,
                selected ? dp(2) : dp(1), selected ? Color.BLACK : Color.rgb(180, 180, 180), dp(4)));
        row.setOnClickListener(v -> onClick.run());

        TextView badge = makeText(selected ? "✓" : "↻", 16, true);
        badge.setGravity(Gravity.CENTER);
        badge.setTextColor(selected ? Color.WHITE : Color.BLACK);
        badge.setBackground(borderedBg(selected ? Color.BLACK : Color.WHITE, dp(1), Color.BLACK, dp(4)));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        badgeLp.rightMargin = dp(12);
        row.addView(badge, badgeLp);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.addView(makeText("Shuffle (Random)", 14, selected));
        TextView sub = makeText(
                selected ? "Active  •  Rotates through " + count + " images" : "Rotates through all " + count + " images",
                12, false);
        sub.setTextColor(Color.rgb(75, 75, 75));
        textCol.addView(sub);
        row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    private View imageRow(File file, boolean selected) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        row.setBackground(borderedBg(selected ? Color.rgb(242, 242, 242) : Color.WHITE,
                selected ? dp(2) : dp(1), selected ? Color.BLACK : Color.rgb(180, 180, 180), dp(4)));

        row.setOnClickListener(v -> {
            cfg.setSelectedFile(file.getName());
            applySleepScreenUpdate(true, "Selected " + OverlayLayout.stripPngExtension(file.getName()));
            render();
        });

        // Thumbnail preview on white frame
        ImageView thumb = new ImageView(this);
        thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
        thumb.setBackground(borderedBg(Color.WHITE, dp(1), Color.rgb(180, 180, 180), dp(2)));
        thumb.setPadding(dp(2), dp(2), dp(2), dp(2));
        LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(dp(44), dp(58));
        thumbLp.rightMargin = dp(12);
        row.addView(thumb, thumbLp);
        bindThumbnail(thumb, file);

        // Name + status/size
        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        String nameText = OverlayLayout.stripPngExtension(file.getName());
        TextView nameTv = makeText(nameText, 14, selected);
        nameTv.setMaxLines(2);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(nameTv);

        String sizeText = OverlayLayout.formatFileSize(file.length());
        String meta = selected ? "✓ Selected  •  " + sizeText : sizeText;
        TextView metaTv = makeText(meta, 12, selected);
        metaTv.setTextColor(selected ? Color.BLACK : Color.rgb(80, 80, 80));
        metaTv.setPadding(0, dp(2), 0, 0);
        textCol.addView(metaTv);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1f);
        colLp.rightMargin = dp(8);
        row.addView(textCol, colLp);

        // Remove button
        Button removeBtn = compactButton("Remove", false, () -> confirmRemove(file));
        removeBtn.setContentDescription("Remove " + nameText);
        row.addView(removeBtn);

        return row;
    }

    private void confirmRemove(File file) {
        String name = OverlayLayout.stripPngExtension(file.getName());
        new AlertDialog.Builder(this)
                .setTitle("Remove image?")
                .setMessage("\"" + name + "\" will be removed from Sleep Overlay.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove", (d, w) -> removeOverlay(file))
                .show();
    }

    private void removeOverlay(File file) {
        boolean wasSelected = file.getName().equals(cfg.selectedFile());
        boolean deleted = !file.exists() || file.delete();
        if (!deleted) {
            Toast.makeText(this, "Could not remove image", Toast.LENGTH_SHORT).show();
            return;
        }
        String key = thumbKey(file);
        Bitmap old = thumbCache.remove(key);
        if (old != null && !old.isRecycled()) old.recycle();

        if (wasSelected) {
            cfg.setSelectedFile("");
        }
        Toast.makeText(this, "Removed " + OverlayLayout.stripPngExtension(file.getName()), Toast.LENGTH_SHORT).show();

        List<File> remaining = OverlayCompositor.listOverlayPngs(cfg.overlayDir());
        if (!remaining.isEmpty()) {
            applySleepScreenUpdate(true, null);
        }
        render();
    }

    private void importPngs(List<Uri> uris) {
        bgExecutor.execute(() -> {
            File dir = cfg.overlayDir();
            int added = 0;
            String lastAddedName = null;
            int failed = 0;

            for (Uri uri : uris) {
                File tmp = null;
                try {
                    String rawName = resolveDisplayName(uri);
                    String cleanName = OverlayLayout.sanitizeFileName(rawName, System.currentTimeMillis());
                    File dst = uniqueDestFile(dir, cleanName);
                    tmp = new File(dir, ".import_" + System.nanoTime() + ".tmp");
                    try (InputStream in = getContentResolver().openInputStream(uri);
                         FileOutputStream out = new FileOutputStream(tmp)) {
                        if (in == null) {
                            failed++;
                            continue;
                        }
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    if (!OverlayCompositor.isValidImageFile(tmp)) {
                        tmp.delete();
                        failed++;
                        continue;
                    }
                    if (!tmp.renameTo(dst)) {
                        tmp.delete();
                        failed++;
                        continue;
                    }
                    tmp = null;
                    added++;
                    lastAddedName = dst.getName();
                } catch (Exception e) {
                    if (tmp != null) tmp.delete();
                    failed++;
                }
            }

            final int fAdded = added;
            final int fFailed = failed;
            final String fLast = lastAddedName;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (fAdded > 0) {
                    // Auto-select the imported image if there was none selected and user imported a single image
                    if (fAdded == 1 && fLast != null && OverlayCompositor.listOverlayPngs(cfg.overlayDir()).size() == 1) {
                        cfg.setSelectedFile(fLast);
                    }
                    String msg = fAdded == 1
                            ? "Added " + OverlayLayout.stripPngExtension(fLast)
                            : "Added " + fAdded + " images";
                    if (fFailed > 0) msg += " (" + fFailed + " skipped)";
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                    applySleepScreenUpdate(true, null);
                } else {
                    Toast.makeText(this, "Could not import selected file(s)", Toast.LENGTH_SHORT).show();
                }
                render();
            });
        });
    }

    private File uniqueDestFile(File dir, String cleanName) {
        File dst = new File(dir, cleanName);
        if (!dst.exists()) return dst;
        String stem = OverlayLayout.stripPngExtension(cleanName);
        int idx = 2;
        while (dst.exists()) {
            dst = new File(dir, stem + " (" + idx + ").png");
            idx++;
        }
        return dst;
    }

    private String resolveDisplayName(Uri uri) {
        String fallback = "overlay_" + System.currentTimeMillis() + ".png";
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String raw = c.getString(0);
                if (raw != null && !raw.trim().isEmpty()) {
                    return raw.trim();
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }

    private void applySleepScreenUpdate(boolean forceApply, String toastMsg) {
        if (toastMsg != null) {
            Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show();
        }
        SleepOverlayService svc = SleepOverlayService.instance;
        if (svc != null) {
            svc.triggerUpdate(forceApply, null);
            return;
        }
        // Even without the Accessibility service running, White Background mode still works directly!
        if (!cfg.isScreenshotEnabled()) {
            bgExecutor.execute(() -> {
                File overlay = localCompositor.pickOverlay(cfg);
                String status = OverlayCompositor.renderWhiteAndSave(
                        MainActivity.this, overlay, cfg, forceApply);
                cfg.recordStatus(status);
            });
        }
    }

    private void bindThumbnail(ImageView iv, File file) {
        String key = thumbKey(file);
        iv.setTag(key);
        Bitmap cached = thumbCache.get(key);
        if (cached != null && !cached.isRecycled()) {
            iv.setImageBitmap(cached);
            return;
        }
        int tw = dp(44);
        int th = dp(58);
        bgExecutor.execute(() -> {
            Bitmap bmp = OverlayCompositor.decodeThumbnail(file, tw, th);
            if (bmp == null) return;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    bmp.recycle();
                    return;
                }
                Bitmap existing = thumbCache.put(key, bmp);
                if (existing != null && existing != bmp && !existing.isRecycled()) {
                    existing.recycle();
                }
                if (key.equals(iv.getTag())) {
                    iv.setImageBitmap(bmp);
                }
            });
        });
    }

    private String thumbKey(File f) {
        return f.getAbsolutePath() + ":" + f.length() + ":" + f.lastModified();
    }

    private void pruneThumbCache(List<File> activeFiles) {
        Set<String> keep = new HashSet<>();
        for (File f : activeFiles) keep.add(thumbKey(f));
        List<String> drop = new ArrayList<>();
        for (String k : thumbCache.keySet()) {
            if (!keep.contains(k)) drop.add(k);
        }
        for (String k : drop) {
            Bitmap b = thumbCache.remove(k);
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    private void clearThumbCache() {
        for (Bitmap b : thumbCache.values()) {
            if (b != null && !b.isRecycled()) b.recycle();
        }
        thumbCache.clear();
    }

    // --- UI helpers ---

    private LinearLayout cardBox(int strokePx, int strokeColor) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        l.setPadding(p, p, p, p);
        l.setBackground(borderedBg(Color.WHITE, strokePx, strokeColor, dp(6)));
        return l;
    }

    private TextView sectionTitle(String text, int bottomDp) {
        TextView tv = makeText(text, 16, true);
        tv.setPadding(0, 0, 0, dp(bottomDp));
        return tv;
    }

    private Button styledButton(String text, boolean filled, Runnable onClick) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(14);
        b.setTypeface(filled ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setTextColor(filled ? Color.WHITE : Color.BLACK);
        b.setBackground(borderedBg(filled ? Color.BLACK : Color.WHITE, dp(1), Color.BLACK, dp(4)));
        b.setPadding(dp(12), dp(10), dp(12), dp(10));
        b.setMinHeight(dp(44));
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private Button segmentButton(String text, boolean active, Runnable onClick) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(13);
        b.setSingleLine(true);
        b.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setTextColor(active ? Color.WHITE : Color.BLACK);
        b.setBackground(borderedBg(active ? Color.BLACK : Color.WHITE, dp(1), Color.BLACK, dp(4)));
        b.setPadding(dp(4), dp(8), dp(4), dp(8));
        b.setMinHeight(dp(40));
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private Button compactButton(String text, boolean filled, Runnable onClick) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(13);
        b.setSingleLine(true);
        b.setTypeface(filled ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        b.setTextColor(filled ? Color.WHITE : Color.BLACK);
        b.setBackground(borderedBg(filled ? Color.BLACK : Color.WHITE, dp(1), Color.BLACK, dp(4)));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setMinHeight(dp(36));
        b.setMinimumHeight(dp(36));
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private GradientDrawable borderedBg(int fillColor, int strokePx, int strokeColor, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setStroke(strokePx, strokeColor);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    private TextView makeText(String text, int sp, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(Color.BLACK);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private LinearLayout.LayoutParams marginBottom(int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private LinearLayout.LayoutParams weightedParams(int leftDp, int rightDp) {
        return weightedParamsPx(dp(leftDp), dp(rightDp));
    }

    private LinearLayout.LayoutParams weightedParamsPx(int leftPx, int rightPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.leftMargin = leftPx;
        lp.rightMargin = rightPx;
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
