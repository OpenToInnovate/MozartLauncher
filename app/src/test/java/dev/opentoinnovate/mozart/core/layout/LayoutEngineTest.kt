package dev.opentoinnovate.mozart.core.layout

import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import dev.opentoinnovate.mozart.core.state.HomeViewMode
import dev.opentoinnovate.mozart.core.state.IconShape
import dev.opentoinnovate.mozart.core.state.MotionStyle
import dev.opentoinnovate.mozart.core.state.MotionTelemetry
import dev.opentoinnovate.mozart.core.state.NotificationItem
import dev.opentoinnovate.mozart.core.state.ThemePalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutEngineTest {

    private class RecordingSink : LayoutEngine.RenderSink {
        val rects = ArrayList<String>()
        val rectModes = ArrayList<Float>()
        val rectBorderWidths = ArrayList<Float>()
        val rectBorderColors = ArrayList<FloatArray>()
        val icons = ArrayList<String>()
        val iconSizes = ArrayList<Float>()
        val iconRadii = ArrayList<Float>()
        val texts = ArrayList<String>()
        val textColors = ArrayList<FloatArray>()
        var overlayStarted = false
        var overlayTexts = ArrayList<String>()

        override fun beginOverlay() {
            overlayStarted = true
        }

        override fun drawRect(
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            cornerRadius: Float,
            borderWidth: Float,
            shadowSoftness: Float,
            fillColor: FloatArray,
            fillAlphaScale: Float,
            borderColor: FloatArray,
            borderAlphaScale: Float,
            mode: Float
        ) {
            rects.add("rect($x,$y,$w,$h)")
            rectModes.add(mode)
            rectBorderWidths.add(borderWidth)
            rectBorderColors.add(borderColor.copyOf())
        }

        override fun drawIcon(
            appId: String,
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            cornerRadius: Float,
            alpha: Float
        ) {
            icons.add(appId)
            iconSizes.add(w)
            iconRadii.add(cornerRadius)
        }

        override fun drawText(
            text: String,
            x: Float,
            y: Float,
            sizePx: Float,
            color: FloatArray,
            alphaScale: Float,
            bold: Boolean,
            maxWidthPx: Float,
            alignCenterX: Float?,
            scale: Float
        ) {
            texts.add(text)
            textColors.add(color.copyOf())
            if (overlayStarted) overlayTexts.add(text)
        }
    }

    private val engine = LayoutEngine()
    private val metrics = LayoutEngine.Metrics(
        width = 1080f,
        height = 2400f,
        density = 3f,
        topInset = 96f,
        bottomInset = 72f,
        imeInset = 0f
    )
    private val palette = ThemePalette.darkGlass()
    private val clock = ClockSnapshot("12:34", "Thu, Dec 17", 1L)

    private fun sampleApps(count: Int): List<AppEntry> = (0 until count).map { i ->
        val letter = ('A' + (i % 26))
        AppEntry(
            id = "app-$i",
            label = "$letter App $i",
            packageName = "com.example.app$i",
            className = "Main",
            userHash = 0
        )
    }.sortedBy { it.sortKey }

    private fun baseInput(
        mode: HomeViewMode = HomeViewMode.FAVORITES,
        apps: List<AppEntry> = sampleApps(20),
        favorites: List<AppEntry> = apps.take(4),
        notifications: List<NotificationItem> = emptyList(),
        unlockProgress: Float = 1f,
        scrollOffsetPx: Float = 0f,
        scrollEnergy: Float = 0f,
        scrollDir: Float = 0f,
        focusYNorm: Float = 0.38f,
        showDiagnostics: Boolean = false,
        notificationAccessGranted: Boolean = true
    ) = LayoutEngine.SceneInput(
        metrics = metrics,
        palette = palette,
        clock = clock,
        homeMode = mode,
        apps = apps,
        favorites = favorites,
        favoriteIds = favorites.mapTo(HashSet()) { it.id },
        notifications = notifications,
        notificationAccessGranted = notificationAccessGranted,
        unlockProgress = unlockProgress,
        scrollOffsetPx = scrollOffsetPx,
        pressedAppId = null,
        pressProgress = 0f,
        waveSymbol = null,
        waveFingerY = 0f,
        waveProgress = 0f,
        popupApp = null,
        popupIsFavorite = false,
        popupShortcuts = emptyList(),
        popupProgress = 0f,
        showDiagnostics = showDiagnostics,
        telemetry = MotionTelemetry(isIdle = true, fps = 0, renderedFrames = 1, lastFrameMicros = 200),
        nowMillis = 10_000L,
        notifSwipeOffsetForKey = { 0f },
        scrollEnergy = scrollEnergy,
        scrollDir = scrollDir,
        focusYNorm = focusYNorm
    )

    @Test
    fun allAppsListCullsOffscreenAppsAndSupportsOneTapFavoriteToggle() {
        val apps = sampleApps(200)
        val sink = RecordingSink()
        val input = baseInput(mode = HomeViewMode.ALL_APPS, apps = apps, favorites = apps.take(5))

        engine.emitScene(input, sink)

        assertTrue("Expected culled icon count < 20, was ${sink.icons.size}", sink.icons.size in 8..16)
        assertFalse(sink.texts.any { it.contains("FPS") })

        // Tapping the star button on row 0 returns AppFavoriteToggle
        val starX = metrics.width - metrics.dp(70f) - metrics.dp(10f)
        val row0Y = metrics.topInset + metrics.dp(64f + 28f)
        val hit = engine.hitTest(input, starX, row0Y)
        assertTrue(hit is LayoutEngine.HitTarget.AppFavoriteToggle)
    }

    @Test
    fun favoritesHomeAndNotificationsAreBorderlessAndZoomWithScroll() {
        val apps = sampleApps(6)
        val favs = listOf(apps[0], apps[1])
        val notifs = listOf(
            NotificationItem("k1", apps[0].packageName, apps[0].label, "Alice", "On my way!", 9_000L, true, false),
            NotificationItem("k2", apps[4].packageName, apps[4].label, "Build", "Passed!", 9_500L, true, false)
        )
        val sink = RecordingSink()
        val input = baseInput(mode = HomeViewMode.FAVORITES, apps = apps, favorites = favs, notifications = notifs)

        engine.emitScene(input, sink)

        assertEquals(listOf(apps[0].id, apps[1].id), sink.icons)
        assertTrue(sink.texts.any { it.contains("Alice") })
        assertTrue(sink.texts.contains("On my way!"))
        assertTrue(sink.texts.contains("NOTIFICATIONS"))
        // Section notification ribbon uses borderless velvety mode 1 (borderWidth == 0f)
        val mode1Idx = sink.rectModes.indexOfFirst { it == 1f }
        assertTrue(mode1Idx >= 0)
        assertEquals(0f, sink.rectBorderWidths[mode1Idx], 1e-4f)
        assertTrue(sink.rectModes.contains(2f))
        assertFalse(sink.rects.any { it.contains("${metrics.width - metrics.dp(70f)}") })

        val inlineY = metrics.topInset + metrics.dp(104f + LayoutEngine.ROW_HEIGHT_DP + 18f)
        val hit = engine.hitTest(input, 400f, inlineY)
        assertTrue(hit is LayoutEngine.HitTarget.InlineNotification)

        // Notification focal zoom scales stronger than idle
        assertEquals(1.0f, LayoutEngine.notifFocusScale(600f, 600f, 1500f, 0f), 1e-4f)
        val zoomedNotif = LayoutEngine.notifFocusScale(600f, 600f, 1500f, 1f)
        assertTrue("Notification focus zoom should exceed 1.10 ($zoomedNotif)", zoomedNotif > 1.10f && zoomedNotif <= 1.16f)
    }

    @Test
    fun iconShapeDefaultsToCircleAndRespectsSquarePreference() {
        val apps = sampleApps(4)
        val circleSink = RecordingSink()
        engine.emitScene(baseInput(mode = HomeViewMode.FAVORITES, apps = apps, favorites = apps.take(2)), circleSink)
        assertEquals(circleSink.iconSizes[0] * 0.50f, circleSink.iconRadii[0], 1e-3f)

        val squareSink = RecordingSink()
        engine.emitScene(
            baseInput(mode = HomeViewMode.FAVORITES, apps = apps, favorites = apps.take(2)).copy(iconShape = IconShape.SQUARE),
            squareSink
        )
        assertEquals(squareSink.iconSizes[0] * IconShape.SQUARE.radiusFraction, squareSink.iconRadii[0], 1e-3f)
    }

    @Test
    fun launchAnimationReturnsIconBoundsAndPopsLaunchedIcon() {
        val apps = sampleApps(4)
        val favs = apps.take(2)
        val input = baseInput(mode = HomeViewMode.FAVORITES, apps = apps, favorites = favs)
        val hit = engine.hitTest(input, metrics.dp(50f), metrics.topInset + metrics.dp(104f + 28f))
        assertTrue(hit is LayoutEngine.HitTarget.AppRow)
        val rowHit = hit as LayoutEngine.HitTarget.AppRow
        assertTrue(rowHit.iconCenterX > 0f && rowHit.iconCenterY > 0f && rowHit.iconSizePx > 0f)

        val launchSink = RecordingSink()
        engine.emitScene(input.copy(launchAppId = favs[0].id, launchProgress = 0.8f), launchSink)
        assertTrue("Launched icon should burst larger than 40dp", launchSink.iconSizes[0] > metrics.dp(50f))
    }

    @Test
    fun gaussianAlphabetWaveCurvesAroundFingerAndResetsWhenIdle() {
        assertEquals(0f, LayoutEngine.waveOffsetPx(500f, 500f, 0f, 3f), 1e-4f)
        val peak = LayoutEngine.waveOffsetPx(500f, 500f, 1f, 3f)
        val neighbor = LayoutEngine.waveOffsetPx(620f, 500f, 1f, 3f)
        assertTrue("Peak bend should push left", peak < -100f)
        assertTrue("Neighbor should bend less than peak", neighbor > peak && neighbor < 0f)
    }

    @Test
    fun appPopupRendersInOverlayLayerAboveBaseIcons() {
        val apps = sampleApps(10)
        val sink = RecordingSink()
        val input = baseInput(mode = HomeViewMode.ALL_APPS, apps = apps).copy(
            popupApp = apps[0],
            popupShortcuts = listOf(AppShortcutItem("s1", apps[0].packageName, "Compose", 0)),
            popupProgress = 1f
        )

        engine.emitScene(input, sink)

        assertTrue(sink.overlayStarted)
        assertTrue(sink.overlayTexts.any { it.contains("Favorites") })
        assertTrue(sink.overlayTexts.contains("Compose"))
    }

    @Test
    fun android13NotificationPermissionCardExposesSettingsAndUnlockButtons() {
        val input = baseInput(unlockProgress = 0f, notificationAccessGranted = false)
        val stackTop = metrics.topInset + metrics.dp(202f)
        val btnY = stackTop + metrics.dp(72f)

        assertEquals(
            LayoutEngine.HitTarget.NotificationPermissionPill,
            engine.hitTest(input, metrics.width * 0.28f, btnY)
        )
        assertEquals(
            LayoutEngine.HitTarget.OpenSelfAppInfo,
            engine.hitTest(input, metrics.width * 0.72f, btnY)
        )
    }

    @Test
    fun diagnosticsPillRendersOnlyWhenEnabled() {
        val sink = RecordingSink()
        val input = baseInput(mode = HomeViewMode.FAVORITES, apps = emptyList(), favorites = emptyList(), unlockProgress = 0f, showDiagnostics = true)
        engine.emitScene(input, sink)
        assertTrue(sink.texts.contains("0 FPS · IDLE"))
        assertTrue(sink.texts.contains("12:34"))
    }

    @Test
    fun filterAppsPrioritizesPrefixMatches() {
        val apps = listOf(
            AppEntry("1", "My Calendar", "a", "a", 0),
            AppEntry("2", "Calculator", "b", "b", 0),
            AppEntry("3", "Camera", "c", "c", 0)
        )
        val result = LayoutEngine.filterApps(apps, "cal")
        assertEquals(listOf("Calculator", "My Calendar"), result.map { it.label })
    }

    @Test
    fun lockIconReplacesTextPillsAndSettingsGearRevealsOnlyOnScroll() {
        val apps = sampleApps(6)
        val favs = listOf(apps[0], apps[1])
        val idleInput = baseInput(mode = HomeViewMode.FAVORITES, apps = apps, favorites = favs)
        val idleSink = RecordingSink()
        engine.emitScene(idleInput, idleSink)

        // No Search, Home, Update, or text "Lock" buttons on Home
        assertFalse(idleSink.texts.contains("Search"))
        assertFalse(idleSink.texts.contains("Home"))
        assertFalse(idleSink.texts.contains("Update"))
        assertFalse(idleSink.texts.contains("Lock"))
        assertTrue(idleSink.rectModes.contains(2f))
        assertFalse(idleSink.rectModes.contains(3f))

        // Lock SDF icon hit-tests cleanly at top-right
        val lockHitX = metrics.width - metrics.dp(33f)
        val lockHitY = metrics.topInset + metrics.dp(31f)
        assertEquals(LayoutEngine.HitTarget.LockButton, engine.hitTest(idleInput, lockHitX, lockHitY))

        // Settings gear is NOT hittable at rest at top of Favorites
        val gearX = metrics.dp(35f)
        val gearY = metrics.height - metrics.bottomInset - metrics.dp(35f)
        assertFalse(engine.hitTest(idleInput, gearX, gearY) is LayoutEngine.HitTarget.SettingsIcon)

        // Even with 2 favorites, Home allows smooth downward scroll to reveal Settings
        assertTrue(engine.maxScrollPx(idleInput) >= metrics.dp(80f))

        // Scrolled down: SDF Settings gear icon (mode 3) renders and hit-tests in bottom-left corner
        val scrolledInput = idleInput.copy(scrollOffsetPx = metrics.dp(80f))
        val scrolledSink = RecordingSink()
        engine.emitScene(scrolledInput, scrolledSink)
        assertTrue(scrolledSink.rectModes.contains(3f))
        assertEquals(LayoutEngine.HitTarget.SettingsIcon, engine.hitTest(scrolledInput, gearX, gearY))
    }

    @Test
    fun kineticScrollLensGentlyZoomsFocusedRowAndResetsAtIdle() {
        assertEquals(1.0f, LayoutEngine.favoriteRowScale(600f, 600f, 1500f, 0f), 1e-4f)
        val focusedScale = LayoutEngine.favoriteRowScale(600f, 600f, 1500f, 1f)
        val offFocusScale = LayoutEngine.favoriteRowScale(1400f, 600f, 1500f, 1f)
        assertTrue("Focused row should gently zoom in ($focusedScale)", focusedScale > 1.0f && focusedScale <= 1.12f)
        assertTrue("Distant row should gently recede ($offFocusScale)", offFocusScale < 1.0f && offFocusScale >= 0.95f)
    }

    @Test
    fun customAccentThemePropagatesToWaveAndLaunchHalo() {
        val cyanArgb = 0xFF00E5FF.toInt()
        val cyanPalette = ThemePalette.fromArgb(cyanArgb)
        val apps = sampleApps(6)
        val favs = listOf(apps[0], apps[1])

        val waveSink = RecordingSink()
        val waveInput = baseInput(mode = HomeViewMode.ALL_APPS, apps = apps, favorites = favs).copy(
            palette = cyanPalette,
            waveSymbol = 'A',
            waveFingerY = metrics.height * 0.35f,
            waveProgress = 1f,
            launchAppId = apps[0].id,
            launchProgress = 0.4f
        )
        engine.emitScene(waveInput, waveSink)

        val aIdx = waveSink.texts.indexOf("A")
        assertTrue(aIdx >= 0)
        val aColor = waveSink.textColors[aIdx]
        assertTrue("Expected cyan-tinted accent (blue > 0.9f, red < 0.6f), got r=${aColor[0]}, b=${aColor[2]}", aColor[2] > 0.9f && aColor[0] < 0.6f)

        assertTrue(
            "Launch halo border should adopt custom cyan accentBright",
            waveSink.rectBorderColors.any { it[2] > 0.9f && it[0] < 0.6f }
        )
    }

    @Test
    fun motionStylesHaveUniqueIdsAndFivePresets() {
        val styles = MotionStyle.entries
        assertEquals(5, styles.size)
        assertEquals(setOf(0, 1, 2, 3, 4), styles.mapTo(HashSet()) { it.id })
    }

    @Test
    fun cameraShortcutIconSitsBesideLockIconWithClearSeparation() {
        val apps = sampleApps(4)
        val input = baseInput(mode = HomeViewMode.FAVORITES, apps = apps, favorites = apps.take(2))
        val sink = RecordingSink()
        engine.emitScene(input, sink)

        // Both mode 2 (Lock) and mode 4 (Camera) SDF glyph circles render on Home
        assertTrue(sink.rectModes.contains(2f))
        assertTrue(sink.rectModes.contains(4f))

        val iconY = metrics.topInset + metrics.dp(16f + 15f)
        val lockX = metrics.width - metrics.dp(18f + 15f)
        val cameraX = metrics.width - metrics.dp(18f + 30f + 20f + 15f)
        val gapMidX = metrics.width - metrics.dp(18f + 30f + 10f)

        assertEquals(LayoutEngine.HitTarget.LockButton, engine.hitTest(input, lockX, iconY))
        val camHit = engine.hitTest(input, cameraX, iconY)
        assertTrue("Expected CameraButton hit, was $camHit", camHit is LayoutEngine.HitTarget.CameraButton)
        assertEquals(metrics.dp(30f), (camHit as LayoutEngine.HitTarget.CameraButton).sizePx, 0.5f)
        assertFalse(
            "Gap midpoint should not trigger Lock or Camera accidentally",
            engine.hitTest(input, gapMidX, iconY) is LayoutEngine.HitTarget.LockButton ||
                engine.hitTest(input, gapMidX, iconY) is LayoutEngine.HitTarget.CameraButton
        )
    }

    @Test
    fun clearAllNotificationsAppearsInFavoritePopupHomeNonFavHeaderAndLockScreen() {
        val apps = sampleApps(6)
        val favs = listOf(apps[0])
        val notifs = listOf(
            NotificationItem("favClear", apps[0].packageName, apps[0].label, "Alice", "Hello", 9_000L, true, false),
            NotificationItem("favOngoing", apps[0].packageName, apps[0].label, "Ongoing", "Call", 8_000L, false, true),
            NotificationItem("otherClear", apps[3].packageName, apps[3].label, "News", "Update", 7_000L, true, false)
        )

        // 1. Long-press favorite popup shows "Clear all notifications (1)" and hit-tests cleanly
        val popupInput = baseInput(
            mode = HomeViewMode.FAVORITES,
            apps = apps,
            favorites = favs,
            notifications = notifs
        ).copy(popupApp = apps[0], popupIsFavorite = true, popupProgress = 1f)
        val popupSink = RecordingSink()
        engine.emitScene(popupInput, popupSink)
        assertTrue(popupSink.overlayTexts.contains("Clear all notifications (1)"))
        val cardY = ((metrics.height - metrics.dp(92f + 5 * 58f + 10f)) * 0.45f)
        val popupClearHit = engine.hitTest(popupInput, metrics.width * 0.5f, cardY + metrics.dp(78f + 58f + 25f))
        assertEquals(LayoutEngine.HitTarget.PopupClearAppNotifications(apps[0]), popupClearHit)

        // 2. Home non-favorite NOTIFICATIONS section renders "Clear all" pill and hit-tests cleanly
        val homeInput = baseInput(
            mode = HomeViewMode.FAVORITES,
            apps = apps,
            favorites = favs,
            notifications = notifs
        )
        val homeSink = RecordingSink()
        engine.emitScene(homeInput, homeSink)
        assertTrue(homeSink.texts.contains("Clear all"))
        val headerY = metrics.topInset + metrics.dp(104f + LayoutEngine.ROW_HEIGHT_DP + 2f * LayoutEngine.INLINE_NOTIF_HEIGHT_DP + 16f)
        val homeClearX = metrics.width - metrics.dp(56f + 37f)
        assertEquals(
            LayoutEngine.HitTarget.ClearNonFavoriteNotifications,
            engine.hitTest(homeInput, homeClearX, headerY)
        )

        // 3. Lock Screen renders "Clear all" pill above notification stack and hit-tests cleanly
        val lockInput = homeInput.copy(unlockProgress = 0f)
        val lockSink = RecordingSink()
        engine.emitScene(lockInput, lockSink)
        assertTrue(lockSink.texts.contains("Clear all"))
        val lockClearX = metrics.width - metrics.dp(18f + 40f)
        val lockClearY = metrics.topInset + metrics.dp(202f - 32f + 13f)
        assertEquals(
            LayoutEngine.HitTarget.ClearAllNotifications,
            engine.hitTest(lockInput, lockClearX, lockClearY)
        )
    }

    @Test
    fun playStoreDistributionShowsSingleButtonOnDeviceNotificationCard() {
        val input = baseInput(unlockProgress = 0f, notificationAccessGranted = false)
            .copy(isPlayStoreDistribution = true)
        val sink = RecordingSink()
        engine.emitScene(input, sink)

        assertTrue(sink.texts.contains("Grant Notification Access"))
        assertFalse(sink.texts.contains("2. Unlock (⋮)"))

        val stackTop = metrics.topInset + metrics.dp(202f)
        val btnY = stackTop + metrics.dp(72f)
        assertEquals(
            LayoutEngine.HitTarget.NotificationPermissionPill,
            engine.hitTest(input, metrics.width * 0.28f, btnY)
        )
        assertEquals(
            LayoutEngine.HitTarget.NotificationPermissionPill,
            engine.hitTest(input, metrics.width * 0.72f, btnY)
        )
    }

    @Test
    fun pinnedWebAppShortcutShowsRemoveInsteadOfUninstallAndAvoidsDuplicateHostAlerts() {
        val webApp = AppEntry(
            id = "shortcut:com.android.chrome/myweb#0",
            label = "My Web App",
            packageName = "com.android.chrome",
            className = "myweb",
            userHash = 0,
            isPinnedShortcut = true,
            shortcutId = "myweb"
        )
        val chromeNotif = NotificationItem(
            key = "chrome1",
            packageName = "com.android.chrome",
            appName = "Chrome",
            title = "Download complete",
            text = "report.pdf",
            postTimeMillis = 9_500L,
            isClearable = true,
            isOngoing = false
        )

        val homeInput = baseInput(
            mode = HomeViewMode.FAVORITES,
            apps = listOf(webApp),
            favorites = listOf(webApp),
            notifications = listOf(chromeNotif)
        )
        val homeSink = RecordingSink()
        engine.emitScene(homeInput, homeSink)

        // Chrome's notification appears under NOTIFICATIONS (not duplicated as inline under the web app)
        assertTrue(homeSink.texts.contains("NOTIFICATIONS"))
        assertEquals(1, homeSink.texts.count { it == "report.pdf" })

        // Long-pressing the pinned web app shows "Remove" instead of "Uninstall" and hides Chrome alerts
        val popupInput = homeInput.copy(popupApp = webApp, popupIsFavorite = true, popupProgress = 1f)
        val popupSink = RecordingSink()
        engine.emitScene(popupInput, popupSink)
        assertTrue(popupSink.overlayTexts.contains("Remove"))
        assertFalse(popupSink.overlayTexts.contains("Uninstall"))
        assertFalse(popupSink.overlayTexts.any { it.contains("Clear all notifications") })
    }
}
