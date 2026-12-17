# MozartLauncher

A minimalistic, GPU-first Android application launcher built around a custom **OpenGL ES 3.0 + EGL14** renderer, combining **Niagara-style one-handed ergonomics** with strict **0 FPS idle / up to 120 FPS active** motion.

**[Promo Page & Screenshots](https://opentoinnovate.github.io/MozartLauncher/)** · **[1-Click Download APK](https://opentoinnovate.github.io/MozartLauncher/MozartLauncher-latest.apk)** · **[Milestones](docs/MILESTONES.md)** *(auto-built by CI on every push to `main`)*

## Screenshots

| Lock Screen (`0 FPS · IDLE`) | Frameless Home (`0 FPS · IDLE`) | Kinetic Scroll VFX (`120 FPS`) |
| :---: | :---: | :---: |
| <img src="docs/screenshots/lock-screen.png" width="240" alt="Lock screen clock and sculpted specular notifications at 0 FPS idle" /> | <img src="docs/screenshots/home-launcher.png" width="240" alt="Frameless Favorites list with inline specular notifications, SDF padlock icon, and Alphabet Wave" /> | <img src="docs/screenshots/kinetic-vfx.png" width="240" alt="GLES 3.0 kinetic scroll VFX with caustic waves, focal zoom, and scroll-revealed Settings gear at 120 FPS" /> |

> *Tip: Long-press the lock-screen clock to toggle the hidden `0 FPS · IDLE` / `120 FPS` telemetry pill.*

## Core Design & Features

- **GPU-1st Renderer:** Full-screen GLSL 300 es `KINETIC_FIELD_FRAGMENT` + 4-mode instanced `SDF_RECT_FRAGMENT` draw volumetric caustic scroll fields, sculpted anisotropic specular notification glass, the top-right SDF padlock, rotating scroll-revealed Settings gear, icons, and text glyphs with zero per-frame allocations.
- **Up to 120fps Active / Strict 0fps Idle:** A demand-driven `Choreographer` frame scheduler runs at the display's maximum refresh rate (120Hz/144Hz) only while gestures or springs are active. Once settled, zero VSync callbacks are scheduled and `Surface.setFrameRate(0f)` hints LTPO displays to drop refresh rate. Minute clock ticks render strictly 1 frame and return immediately to 0fps.
- **Minimal Frameless Home UX:**
  - **Frameless Favorites & Sculpted Notifications:** Pinned Favorites sit cleanly without card borders while inline and section notifications glow in sculpted specular glass (tap to open, swipe horizontally to dismiss) with subtle focal lens zoom (`+8.5%` max) and velocity meridian VFX during scroll.
  - **Gaussian Alphabet Wave (`★ A–Z`):** Slide your thumb along the right-edge strip to curve letters in a 120fps wave and jump immediately to any app section.
  - **Swipe-Right / Long-Press App Pop-ups:** Pin/unpin favorites, launch real Android app shortcuts, view app alerts, or open App Info / Uninstall.
  - **Scroll-Revealed Settings & Compact SDF Lock:** Top-right SDF padlock locks cleanly; scrolling down on Home reveals a rotating bottom-left SDF Settings gear (Default Home, Notification Access, Updates, FPS HUD) with zero static bottom buttons.
  - **Lock Screen Clock:** Editorial warm carbon & brass clock and notification stack with 120fps swipe-up unlock.
- **Android 10+ with Android 12/13+ Progressive Enhancements:** `minSdk = 29`, `targetSdk = 34` (`compileSdk = 35`). Supports Material You dynamic accents on Android 12+ (API 31+) and predictive back (`OnBackInvokedDispatcher`) on Android 13+ (API 33+).

## Building

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug
```

CI builds a consistently V1+V2 signed, unminified, zero-permission release APK (`dev.opentoinnovate.mozarthome`) and publishes it directly to GitHub Releases and GitHub Pages on every push to `main`. See [docs/MILESTONES.md](docs/MILESTONES.md) for verified device install invariants.
