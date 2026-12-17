package dev.opentoinnovate.mozart.core.layout

import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import dev.opentoinnovate.mozart.core.state.HomeViewMode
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
        val icons = ArrayList<String>()
        val texts = ArrayList<String>()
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
            alignCenterX: Float?
        ) {
            texts.add(text)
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
        val starX = metrics.width - metrics.dp(66f) - metrics.dp(10f)
        val row0Y = metrics.topInset + metrics.dp(64f + 28f)
        val hit = engine.hitTest(input, starX, row0Y)
        assertTrue(hit is LayoutEngine.HitTarget.AppFavoriteToggle)
    }

    @Test
    fun favoritesHomeIsFramelessAndUsesSpecularGlassForNotifications() {
        val apps = sampleApps(6)
        val favs = listOf(apps[0], apps[1])
        val notifs = listOf(
            NotificationItem("k1", apps[0].packageName, apps[0].label, "Alice", "On my way!", 9_000L, true, false)
        )
        val sink = RecordingSink()
        val input = baseInput(mode = HomeViewMode.FAVORITES, apps = apps, favorites = favs, notifications = notifs)

        engine.emitScene(input, sink)

        assertEquals(listOf(apps[0].id, apps[1].id), sink.icons)
        assertTrue(sink.texts.any { it.contains("Alice") })
        assertTrue(sink.texts.contains("On my way!"))
        // Frameless favorites: only lock icon (mode 2), inline notif glass (mode 1), inline bar (0), and clock accent bar (0)
        assertTrue(sink.rectModes.contains(1f))
        assertTrue(sink.rectModes.contains(2f))
        assertFalse(sink.rects.any { it.contains("${metrics.width - metrics.dp(66f)}") })

        val inlineY = metrics.topInset + metrics.dp(104f + LayoutEngine.ROW_HEIGHT_DP + 18f)
        val hit = engine.hitTest(input, 400f, inlineY)
        assertTrue(hit is LayoutEngine.HitTarget.InlineNotification)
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
}
