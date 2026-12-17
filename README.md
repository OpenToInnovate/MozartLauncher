# MozartLauncher

A minimalistic, GPU-first Android application launcher built around a custom **OpenGL ES 3.0 + EGL14** renderer.

**[Promo Page & Screenshots](https://opentoinnovate.github.io/MozartLauncher/)** · **[1-Click Download APK](https://opentoinnovate.github.io/MozartLauncher/MozartLauncher-latest.apk)** *(auto-built by CI on every push to `main`)*

## Screenshots

| Lock Screen (`0 FPS · IDLE`) | Application Launcher | Live Search (`120 FPS`) |
| :---: | :---: | :---: |
| <img src="docs/screenshots/lock-screen.png" width="240" alt="Lock screen clock and notifications at 0 FPS idle" /> | <img src="docs/screenshots/home-launcher.png" width="240" alt="Minimal application launcher with A-Z scrubber and search pill" /> | <img src="docs/screenshots/search-active.png" width="240" alt="Live app search with 120 FPS telemetry HUD" /> |

> *Note: The `0 FPS · IDLE` / `120 FPS` telemetry pill is hidden by default and can be toggled by long-pressing the lock-screen clock.*

## Core Design

- **GPU-1st Renderer:** Every card, hairline border, shadow, icon squircle, and text glyph is drawn via instanced GLSL 300 es SDF shaders in 2–3 draw calls per frame.
- **Up to 120fps Active / Strict 0fps Idle:** A demand-driven `Choreographer` frame scheduler runs at the display's maximum refresh rate (120Hz/144Hz) only while gestures or springs are active. Once settled, zero VSync callbacks are scheduled and `Surface.setFrameRate(0f)` hints LTPO displays to drop refresh rate. Minute clock ticks render strictly 1 frame and return immediately to 0fps.
- **Focused Feature Set (v1):**
  - **App Launcher:** Alphabetical app list with 120fps spring scrolling, A–Z quick-scrub index, and instant live search.
  - **Notifications:** Live system notifications via `NotificationListenerService` (tap to open, swipe horizontally to dismiss).
  - **Lock Screen Clock:** Minimal GPU-rendered clock and notifications over translucent OLED dark glass (`setShowWhenLocked` + `KeyguardManager` dismiss on swipe-up unlock).
- **Android 10+ with Android 12/13+ Progressive Enhancements:** `minSdk = 29`, `targetSdk = 35`. Uses hardware wallpaper blur-behind and dynamic accent color on Android 12+ (API 31+), and predictive back (`OnBackInvokedDispatcher`) on Android 13+ (API 33+).

## Building

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk` (also published by GitHub Actions on every push to `main`).

## Device Setup

1. Install the debug APK (`adb install -r app/build/outputs/apk/debug/app-debug.apk`).
2. Press Home and choose **Mozart** as your default Home app.
3. Tap the **Enable notification access** pill (or go to *Settings → Apps → Special app access → Notification access*) to allow live notifications on the lock screen and launcher header.
4. *(Optional)* Long-press the lock-screen clock to toggle the `0 FPS · IDLE` / `120 FPS` telemetry pill.
