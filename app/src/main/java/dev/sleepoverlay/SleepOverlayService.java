package dev.sleepoverlay;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Watches screen changes across all apps, updates Boox's sleep screen image in place:
 * - Screenshot mode ON: captures the screen via Android 11 AccessibilityService and overlays the PNG.
 * - Screenshot mode OFF: skips taking screenshots and places the original PNG on a white background.
 */
public final class SleepOverlayService extends AccessibilityService {
    private static final String ACTION_ONYX_GOING_TO_SLEEP = "com.onyx.action.ONYX_SYSTEM_GOING_TO_SLEEP";
    private static final String PKG_ONYX_SYSTEM = "com.onyx";
    private static final long IN_FLIGHT_STALE_MS = 8000L;

    static volatile SleepOverlayService instance;

    private Handler mainHandler;
    private ExecutorService ioExecutor;
    private OverlayConfig cfg;
    private OverlayCompositor compositor;
    private PowerManager powerManager;

    private volatile boolean destroyed = false;
    private volatile boolean sleeping = false;
    private volatile boolean dirty = true;
    private volatile long lastScreenshotMs = 0L;
    private volatile long captureStartedMs = 0L;
    private final AtomicBoolean captureInFlight = new AtomicBoolean(false);

    private final Runnable debouncedUpdate = () -> {
        if (cfg != null && cfg.isScreenshotEnabled()) {
            requestCaptureWithCallback(false, false, null);
        }
    };

    private final BroadcastReceiver powerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent == null ? null : intent.getAction();
            if (ACTION_ONYX_GOING_TO_SLEEP.equals(action) || Intent.ACTION_SCREEN_OFF.equals(action)) {
                sleeping = true;
                mainHandler.removeCallbacks(debouncedUpdate);
                if (ACTION_ONYX_GOING_TO_SLEEP.equals(action) && cfg != null) {
                    if (cfg.isScreenshotEnabled() && dirty) {
                        requestCaptureWithCallback(true, false, null);
                    } else if (!cfg.isScreenshotEnabled() && cfg.selectedFile().isEmpty()) {
                        requestWhiteRender(false, null);
                    }
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                sleeping = false;
                dirty = true;
                if (cfg != null) {
                    if (cfg.isScreenshotEnabled()) {
                        scheduleDebounced(600L);
                    } else if (cfg.selectedFile().isEmpty()) {
                        // In white-background Shuffle mode, prepare the next random image while interactive.
                        requestWhiteRender(false, null);
                    }
                }
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        destroyed = false;
        instance = this;
        mainHandler = new Handler(Looper.getMainLooper());
        ioExecutor = Executors.newSingleThreadExecutor();
        cfg = new OverlayConfig(this);
        compositor = new OverlayCompositor();
        powerManager = getSystemService(PowerManager.class);

        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_ONYX_GOING_TO_SLEEP);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(powerReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(powerReceiver, filter);
        }

        if (cfg.isScreenshotEnabled()) {
            scheduleDebounced(400L);
        } else {
            requestWhiteRender(false, null);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (destroyed || event == null || cfg == null || !cfg.isScreenshotEnabled()) return;
        if (sleeping || (powerManager != null && !powerManager.isInteractive())) return;

        CharSequence pkgCs = event.getPackageName();
        CharSequence clsCs = event.getClassName();
        if (PKG_ONYX_SYSTEM.contentEquals(pkgCs) && clsCs != null) {
            String cls = clsCs.toString();
            if (cls.contains("Dream") || cls.contains("Standby")) return;
        }

        dirty = true;
        scheduleDebounced(OverlayConfig.DEBOUNCE_MS);
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        destroyed = true;
        if (instance == this) instance = null;
        try {
            unregisterReceiver(powerReceiver);
        } catch (Exception ignored) {}
        if (mainHandler != null) mainHandler.removeCallbacksAndMessages(null);
        if (ioExecutor != null) ioExecutor.shutdownNow();
        super.onDestroy();
    }

    /** Triggers an immediate sleep-screen update using the current mode (screenshot or white background). */
    void triggerUpdate(boolean forceApply, Runnable onDone) {
        if (destroyed || mainHandler == null || cfg == null) {
            notifyDone(onDone);
            return;
        }
        mainHandler.post(() -> {
            dirty = true;
            if (!cfg.isScreenshotEnabled()) {
                mainHandler.removeCallbacks(debouncedUpdate);
                requestWhiteRender(forceApply, onDone);
                return;
            }
            long wait = Math.max(0L, OverlayConfig.MIN_SCREENSHOT_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastScreenshotMs));
            mainHandler.postDelayed(() -> requestCaptureWithCallback(true, forceApply, onDone), wait);
        });
    }

    private void scheduleDebounced(long delayMs) {
        if (destroyed || mainHandler == null || cfg == null || !cfg.isScreenshotEnabled()) return;
        mainHandler.removeCallbacks(debouncedUpdate);
        mainHandler.postDelayed(debouncedUpdate, delayMs);
    }

    private void requestWhiteRender(boolean forceApply, Runnable onDone) {
        if (destroyed || ioExecutor == null || cfg == null || compositor == null) {
            notifyDone(onDone);
            return;
        }
        ioExecutor.execute(() -> {
            try {
                if (!destroyed) {
                    File overlay = compositor.pickOverlay(cfg);
                    String status = OverlayCompositor.renderWhiteAndSave(
                            SleepOverlayService.this, overlay, cfg, forceApply);
                    dirty = false;
                    cfg.recordStatus(status);
                }
            } catch (Throwable t) {
                if (!destroyed) cfg.recordStatus("White render failed: " + t.getMessage());
            } finally {
                notifyDone(onDone);
            }
        });
    }

    private void requestCaptureWithCallback(boolean urgent, boolean forceApply, Runnable onDone) {
        if (destroyed || cfg == null || !cfg.isScreenshotEnabled()) {
            notifyDone(onDone);
            return;
        }
        if (!urgent && (sleeping || (powerManager != null && !powerManager.isInteractive()))) {
            notifyDone(onDone);
            return;
        }

        long now = SystemClock.elapsedRealtime();
        long since = now - lastScreenshotMs;
        if (since < OverlayConfig.MIN_SCREENSHOT_INTERVAL_MS) {
            if (!urgent) {
                scheduleDebounced(OverlayConfig.MIN_SCREENSHOT_INTERVAL_MS - since + 50L);
            }
            notifyDone(onDone);
            return;
        }

        if (captureInFlight.get() && (now - captureStartedMs) > IN_FLIGHT_STALE_MS) {
            captureInFlight.set(false);
        }
        if (!captureInFlight.compareAndSet(false, true)) {
            notifyDone(onDone);
            return;
        }

        lastScreenshotMs = now;
        captureStartedMs = now;
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, ioExecutor, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    Bitmap swCopy = null;
                    try {
                        if (!destroyed && result != null) {
                            HardwareBuffer hb = result.getHardwareBuffer();
                            if (hb != null) {
                                try {
                                    ColorSpace cs = result.getColorSpace();
                                    Bitmap hw = Bitmap.wrapHardwareBuffer(hb, cs);
                                    if (hw != null) {
                                        try {
                                            swCopy = hw.copy(Bitmap.Config.ARGB_8888, true);
                                        } finally {
                                            hw.recycle();
                                        }
                                    }
                                } finally {
                                    hb.close();
                                }
                            }
                        }
                        if (!destroyed) {
                            File overlay = compositor.pickOverlay(cfg);
                            String status = OverlayCompositor.compositeAndSave(
                                    SleepOverlayService.this, swCopy, overlay, cfg, forceApply);
                            swCopy = null;
                            dirty = false;
                            cfg.recordStatus(status);
                        }
                    } catch (Throwable t) {
                        if (swCopy != null) swCopy.recycle();
                        if (!destroyed) cfg.recordStatus("Process failed: " + t.getMessage());
                    } finally {
                        if (swCopy != null && !swCopy.isRecycled()) swCopy.recycle();
                        captureInFlight.set(false);
                        notifyDone(onDone);
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    if (!destroyed) cfg.recordStatus("Screenshot error " + errorCode);
                    captureInFlight.set(false);
                    notifyDone(onDone);
                }
            });
        } catch (Throwable t) {
            if (!destroyed) cfg.recordStatus("Capture failed: " + t.getMessage());
            captureInFlight.set(false);
            notifyDone(onDone);
        }
    }

    private void notifyDone(Runnable onDone) {
        if (onDone != null && !destroyed && mainHandler != null) {
            mainHandler.post(onDone);
        }
    }
}
