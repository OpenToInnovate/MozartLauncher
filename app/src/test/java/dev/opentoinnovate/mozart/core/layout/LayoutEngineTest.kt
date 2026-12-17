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
            borderAlphaScale: Float
        ) {
            rects.add("rect($x,$y,$w,$h)")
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
        filteredApps = apps,
        notifications = notifications,
        notificationAccessGranted = notificationAccessGranted,
        unlockProgress = unlockProgress,
        scrollOffsetPx = 0f,
        pressedAppId = null,
        pressProgress = 0f,
        waveSymbol = null,
        waveFingerY = 0f,
        waveProgress = 0f,
        popupApp = null,
        popupIsFavorite = false,
        popupShortcuts = emptyList(),
        popupProgress = 0f,
        searchQuery = "",
        mathResult = null,
        isSearchFocused = false,
        showDiagnostics = showDiagnostics,
        telemetry = MotionTelemetry(isIdle = true, fps = 0, renderedFrames = 1, lastFrameMicros = 200),
        nowMillis = 10_000L,
        notifSwipeOffsetForKey = { 0f }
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
    fun favoritesHomeRendersInlineNotificationsUnderPinnedApp() {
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

        val inlineY = metrics.topInset + metrics.dp(108f + LayoutEngine.ROW_HEIGHT_DP + 15f)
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
    fun bottomLeftHomeSwitchPillHitTestsCleanlyWithoutOverlappingSearchFab() {
        val sink = RecordingSink()
        val input = baseInput(mode = HomeViewMode.FAVORITES)
        engine.emitScene(input, sink)

        assertTrue(sink.texts.contains("Home"))
        assertTrue(sink.texts.contains("Update"))
        assertTrue(sink.texts.contains("Search"))

        val y = metrics.height - metrics.bottomInset - metrics.dp(36f)
        assertEquals(
            LayoutEngine.HitTarget.SwitchHomePill,
            engine.hitTest(input, metrics.dp(50f), y)
        )
        assertEquals(
            LayoutEngine.HitTarget.UpdatePill,
            engine.hitTest(input, metrics.dp(138f), y)
        )
        assertEquals(
            LayoutEngine.HitTarget.SearchFab,
            engine.hitTest(input, metrics.width - metrics.dp(60f), y)
        )

        val updateSink = RecordingSink()
        engine.emitScene(input.copy(hasAvailableUpdate = true), updateSink)
        assertTrue(updateSink.texts.contains("Update •"))
    }
}
