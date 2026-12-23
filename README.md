# Global Sleep Overlay

A lightweight, zero-dependency Android 11+ utility that brings transparent PNG lockscreen overlays globally to **Onyx Boox** e-ink devices—not just inside a single reader app.

## Features

- **Hidden storage (out of Gallery):** Overlay PNGs live inside app-private storage (`files/overlays/`). The generated sleep screen image is written in place to a single hidden dotfile (`/storage/emulated/0/Pictures/.sleep_overlay.png`) so Boox's `OnyxDaydreamService` can read updates directly while MediaStore/Gallery skip it completely.
- **Two background modes:**
  - **Screenshot:** Captures your current screen via Android's `AccessibilityService` when idle or going to sleep and layers your transparent PNG on top.
  - **White BG:** Skips taking screenshots completely and renders your original PNG onto a clean white background (works even without the Accessibility service enabled).
- **Easy image management:** Import one or multiple transparent PNGs at once, preview thumbnails in the list, pick a specific image or **Shuffle (Random)**, and remove images anytime.
- **Fit modes:** `Fill`, `Fit`, `Center`, and `Stretch`.
- **E-ink friendly UI:** High-contrast black-on-white controls with zero animations.

## Supported E-Ink Models

Requires **Android 11 (API 30) or newer** (`AccessibilityService.takeScreenshot()`). Automatic sleep-screen handoff uses Boox's `onyx.action.SCREENSAVER` broadcast (`com.onyx`).

**Tested:**
- **Onyx Boox C69_M_STAR** (Star Education / Faust 5, Android 11, firmware `3.2.2-bridge`)

## Setup

1. Install the APK (`./gradlew assembleDebug` or `adb install -r app-debug.apk`).
2. Tap **+ Add PNG** in the app to import one or more transparent `.png` files.
3. Grant **All Files Access** (so the app can update `/storage/emulated/0/Pictures/.sleep_overlay.png` in place) and enable **Global Sleep Overlay** in **Settings › Accessibility** for automatic screenshot overlays and random image rotation on sleep.

```sh
adb shell appops set dev.sleepoverlay MANAGE_EXTERNAL_STORAGE allow
adb shell dumpsys deviceidle whitelist +dev.sleepoverlay
```

## Building & Testing

Requires JDK 17 and Android SDK (`platforms;android-35`):

```sh
./gradlew testDebugUnitTest assembleDebug
```
