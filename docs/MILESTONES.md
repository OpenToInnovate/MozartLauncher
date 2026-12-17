# Mozart Launcher — Engineering Milestones

## Milestone 1: Verified Clean Sideload (`v0.2.0-b16` / `3ead9dc`)

**Status:** Verified installing cleanly on **Sony Xperia 1 III (XQ-BC52, Android 13)** on 2026-12-17.

### Release Reference
- **Tag / Release:** `v0.2.0-b16` (`versionCode = 216`)
- **Commit:** `3ead9dc`
- **APK Size / SHA-256:** `2,302,143` bytes (`2.20 MB`), `d17aaa6fb4a3a777858793695f625caa39d9b520f838734738b9d5ae1c2f8c70`
- **Download:** [`MozartHome-v0.2.0-b16.apk`](https://github.com/OpenToInnovate/MozartLauncher/releases/download/v0.2.0-b16/MozartHome-v0.2.0-b16.apk)

### Non-Regression Invariants (Must Preserve for All Future Releases)
1. **Package Identity:** `dev.opentoinnovate.mozarthome` (`minSdk = 29`, `targetSdk = 34`, `compileSdk = 35`).
2. **Signing Identity (DO NOT ROTATE):**
   - Keystore: Persistent RSA-2048 JKS in GitHub Secrets (`MOZART_KEYSTORE_BASE64`, alias `mozarthome`).
   - Certificate DN: `CN=MozartHome, O=OpenToInnovate, C=US`
   - SHA-256 Fingerprint: `4b:f0:1e:89:68:53:5f:a2:9d:53:e5:9f:90:03:dc:d7:fb:4f:0c:f2:48:c1:07:22:7f:7e:4f:a1:99:92:83:00`
   - Validity Start: `2024-01-01` (backdated before device wall clock to avoid clock-skew rejection).
   - Signature Schemes: **V1 + V2** (`enableV1Signing = true`, `enableV2Signing = true`, `enableV3Signing = false`). Keep this exact key across all future releases so upgrades install cleanly in place.
3. **Manifest Invariant:** Zero `<uses-permission>` declarations. Do **not** combine `REQUEST_INSTALL_PACKAGES` or `INTERNET` with `CATEGORY_HOME` + `BIND_NOTIFICATION_LISTENER_SERVICE`.
4. **Build & Packaging Invariants:**
   - `isMinifyEnabled = false` and `isShrinkResources = false` (unminified DEX, 4-byte `zipalign` verified).
   - Standard `mipmap-xxhdpi` raster PNG fallback icons (`ic_launcher.png`, `ic_launcher_round.png`) alongside adaptive icon XMLs referencing `@drawable/ic_launcher_fg` directly (no `evenOdd` monochrome vector drawable).

---

## Next Milestone: Android 13 Notification Access & Inline Handling
- Unlock / grant Android 13 Restricted Settings notification access cleanly and verify inline notifications on Home & Lock Screen.
