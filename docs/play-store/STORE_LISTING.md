# Mozart Launcher — Google Play Console Launch Pack

Use these ready-to-paste values and assets when submitting Mozart Launcher to Google Play Console.

## App Identity
- **App name:** `Mozart Launcher`
- **Package name (`applicationId`):** `dev.opentoinnovate.mozarthome` *(permanent once published on Google Play)*
- **Default language:** English (United States)
- **App or game:** App
- **Free or paid:** Free
- **Category:** Personalization
- **Target API (`play` flavor):** Android 16 (API 36), `minSdk` 29 (Android 10)
- **Bundle file:** `MozartLauncher-v0.2.0-b<N>-play.aab` (attached to each [GitHub Release](https://github.com/OpenToInnovate/MozartLauncher/releases/latest))

## Store Listing Copy

### Short Description (78 / 80 chars)
```
GPU-first minimalist launcher: 120 Hz OpenGL shaders, 0 FPS idle, 0 tracking.
```

### Full Description
```
Mozart Launcher is a minimalist, GPU-first Android home screen built directly on OpenGL ES 3.0. Designed to stay completely silent at rest and come alive the instant you touch the glass, it runs up to 120 Hz while scrolling and drops strictly to 0 FPS when idle.

HIGHLIGHTS
• 0 FPS Idle, 120 Hz Active — Critically damped spring physics wake the GPU only during interaction and halt frame updates once settled.
• 5 Expressive OpenGL Motion Shaders — Choose between Caustic Silk, Aurora Ribbons, Nebula Vortex, Prism Lattice, and Harmonic Ripples.
• Fast Warp-Ignition App Launch — 155ms radial GLSL shockwave and expanding icon halo on every app launch.
• Interactive HSV Colour Wheel — Pick any accent hue and brightness in Settings to retint shaders, notifications, wave highlights, and halos live.
• Clean Alphabet Wave — Bright white A–Z rail with smooth Gaussian magnification and quick jumping.
• Inline & Non-Favorite Notifications — Borderless velvety ribbons under your Favorites plus dedicated Clear All actions on Favorites pop-ups, Home, and the Lock screen.
• Circle Icons Default + Shape Picker — Switch cleanly between Circle, Squircle, Rounded, and Square icon shapes.
• Top-Right Camera & Lock Shortcuts — Crisp vector SDF icons built directly in shaders.
• Zero Tracking, Zero Ads, Zero Internet Permission — No accounts, no telemetry, no third-party SDKs. Everything runs 100% on-device.

PRIVACY
Mozart Launcher declares zero <uses-permission> entries—including no INTERNET permission. Optional Notification Access is used solely in-memory on your device to display and dismiss active notifications.
```

## Legal & URLs
- **Privacy Policy URL:** `https://opentoinnovate.github.io/MozartLauncher/privacy.html`
- **Website:** `https://opentoinnovate.github.io/MozartLauncher/`
- **Source / Support:** `https://github.com/OpenToInnovate/MozartLauncher/issues`

## Graphics Assets
- **App icon (512 × 512 px):** `docs/play-store/icon-512x512.png`
- **Feature graphic (1024 × 500 px):** `docs/play-store/feature-graphic-1024x500.png`
- **Phone screenshots (3 ready):**
  - `docs/screenshots/lock-screen.png`
  - `docs/screenshots/home-launcher.png`
  - `docs/screenshots/kinetic-vfx.png`

## App Content Questionnaire Answers
- **Ads:** No, my app does not contain ads.
- **App access:** All functionality is available without special access / login.
- **Data safety:**
  - Does your app collect or share any of the required user data types? **No.**
  - (Zero `INTERNET` permission, zero analytics, zero remote servers.)
- **Content rating (IARC):** Utility / Personalization launcher — no violence, gambling, social chat, or user-generated content (rates Everyone / PEGI 3).
- **Target audience:** 13+ (or 18+) to avoid unnecessary Families Policy review.
- **Government / Financial / Health:** No to all.

## Notification Listener Reviewer Note
> Mozart Launcher includes an optional `NotificationListenerService` (`MozartNotificationListener`) so users can read and dismiss active notifications directly on the Home and Lock screens. Before navigating to Android's Notification Access settings, the app displays an explicit in-app disclosure dialog. The app has **zero `INTERNET` permission** and **never** logs, stores persistently, or transmits notification content off-device.

## Release Checklist
1. Create app in Google Play Console → upload `MozartLauncher-v0.2.0-b<N>-play.aab` to **Internal testing** first.
2. Verify 1-tap Notification Access works without Android 13+ Restricted Settings.
3. If using a Personal developer account created after Nov 2023, promote to **Closed testing**, invite 15–20 testers (buffer above 12 minimum), keep 12+ opted in for **14 consecutive days**, then submit the **Production Access** questionnaire.
4. Keep an offline backup of your upload keystore (`CN=MozartHome`).
