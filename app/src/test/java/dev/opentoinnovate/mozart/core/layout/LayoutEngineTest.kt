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
        showDiagnostics: Boolean = false
    ) = LayoutEngine.SceneInput(
        metrics = metrics,
        palette = palette,
        clock = clock,
        homeMode = mode,
        apps = apps,
        favorites = favorites,
        filteredApps = apps,
        notifications = notifications,
        notificationAccessGranted = true,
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
    fun allAppsListCullsOffscreenApps() {
        val apps = sampleApps(200)
        val sink = RecordingSink()
        val input = baseInput(mode = HomeViewMode.ALL_APPS, apps = apps, favorites = apps.take(5))

        engine.emitScene(input, sink)

        assertTrue("Expected culled icon count < 20, was ${sink.icons.size}", sink.icons.size in 8..16)
        assertFalse(sink.texts.any { it.contains("FPS") })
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

        // Hit-test inline notification right under favorite #0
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
    fun diagnosticsPillRendersOnlyWhenEnabled() {
        val sink = RecordingSink()
        val input = baseInput(mode = HomeViewMode.FAVORITES, apps = emptyList(), favorites = emptyList(), unlockProgress = 0f, showDiagnostics = true)
        engine.emitScene(input, sink)
        assertTrue(sink.texts.contains("0 FPS · IDLE"))
        assertTrue(sink.texts.contains("12:34"))
    }

    @Test
    fun hitTestsLockScreenFavoritesWaveSearchAndPopup() {
        val apps = sampleApps(20)
        val notifs = listOf(
            NotificationItem("k1", "com.msg", "Messages", "Hi", "Ready?", 9_000L, true, false)
        )
        val lockedInput = baseInput(apps = apps, favorites = apps.take(4), notifications = notifs, unlockProgress = 0f)
        assertEquals(
            LayoutEngine.HitTarget.LockClock,
            engine.hitTest(lockedInput, 540f, metrics.topInset + metrics.dp(95f))
        )
        assertTrue(engine.hitTest(lockedInput, 540f, metrics.topInset + metrics.dp(230f)) is LayoutEngine.HitTarget.NotificationCard)

        val favInput = lockedInput.copy(unlockProgress = 1f, homeMode = HomeViewMode.FAVORITES)
        assertTrue(engine.hitTest(favInput, 300f, metrics.topInset + metrics.dp(120f)) is LayoutEngine.HitTarget.AppRow)
        assertEquals(
            LayoutEngine.HitTarget.SearchFab,
            engine.hitTest(favInput, metrics.width - metrics.dp(50f), metrics.height - metrics.bottomInset - metrics.dp(36f))
        )
        assertTrue(engine.hitTest(favInput, metrics.width - 10f, 1000f) is LayoutEngine.HitTarget.WaveItem)

        val popupInput = favInput.copy(
            popupApp = apps[0],
            popupShortcuts = listOf(AppShortcutItem("s1", apps[0].packageName, "Compose", 0)),
            popupProgress = 1f
        )
        assertEquals(LayoutEngine.HitTarget.PopupScrim, engine.hitTest(popupInput, 10f, 10f))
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
}
