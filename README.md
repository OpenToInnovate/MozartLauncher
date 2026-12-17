# MozartLauncher

A minimalistic, GPU-first Android application launcher built around a custom **OpenGL ES 3.0 + EGL14** renderer, combining **Niagara-style one-handed ergonomics** with strict **0 FPS idle / up to 120 FPS active** motion.

**[Promo Page & Screenshots](https://opentoinnovate.github.io/MozartLauncher/)** · **[1-Click Download APK](https://opentoinnovate.github.io/MozartLauncher/MozartHome-latest.apk)** · **[Milestones](docs/MILESTONES.md)** *(auto-built by CI on every push to `main`)*

## Screenshots

| Lock Screen (`0 FPS · IDLE`) | Favorites, Inline Alerts & Alphabet Wave | Instant Search & Math (`120 FPS`) |
| :---: | :---: | :---: |
| <img src="docs/screenshots/lock-screen.png" width="240" alt="Lock screen clock and notifications at 0 FPS idle" /> | <img src="docs/screenshots/home-launcher.png" width="240" alt="Niagara-style Favorites list with inline notifications and Gaussian Alphabet Wave" /> | <img src="docs/screenshots/search-active.png" width="240" alt="Instant search and arithmetic evaluator with 120 FPS telemetry HUD" /> |

> *Tip: Long-press the lock-screen clock to toggle the hidden `0 FPS · IDLE` / `120 FPS` telemetry pill.*

## Core Design & Features

- **GPU-1st Renderer:** Every card, hairline border, shadow, icon squircle, and text glyph is drawn via instanced GLSL 300 es SDF shaders in 2–3 draw calls per frame.
- **Up to 120fps Active / Strict 0fps Idle:** A demand-driven `Choreographer` frame scheduler runs at the display's maximum refresh rate (120Hz/144Hz) only while gestures or springs are active. Once settled, zero VSync callbacks are scheduled and `Surface.setFrameRate(0f)` hints LTPO displays to drop refresh rate. Minute clock ticks render strictly 1 frame and return immediately to 0fps.
- **Niagara-Inspired UX:**
  - **Pinned Favorites & Inline Notifications:** Frequently used apps live in an ergonomic vertical home list with live notifications nested directly beneath each app (tap to open, swipe horizontally to dismiss).
  - **Gaussian Alphabet Wave (`★ A–Z`):** Slide your thumb along the right-edge strip to curve letters in a 120fps wave and jump immediately to any app section.
  - **Swipe-Right / Long-Press App Pop-ups:** Pin/unpin favorites, launch real Android app shortcuts, view app alerts, or open App Info / Uninstall.
  - **Instant Search & Math:** Bottom-right Search button opens live app filtering plus built-in arithmetic evaluation (e.g., `42 * 3` → `= 126`).
  - **Lock Screen Clock:** Minimal GPU clock and notification stack over translucent OLED dark glass with 120fps swipe-up unlock.
- **Android 10+ with Android 12/13+ Progressive Enhancements:** `minSdk = 29`, `targetSdk = 34` (`compileSdk = 35`). Supports Material You dynamic accents on Android 12+ (API 31+) and predictive back (`OnBackInvokedDispatcher`) on Android 13+ (API 33+).

## Building

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug
```

CI builds a consistently V1+V2 signed, unminified, zero-permission release APK (`dev.opentoinnovate.mozarthome`) and publishes it directly to GitHub Releases and GitHub Pages on every push to `main`. See [docs/MILESTONES.md](docs/MILESTONES.md) for verified device install invariants.
