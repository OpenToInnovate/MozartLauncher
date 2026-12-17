package dev.opentoinnovate.mozart.core.layout

import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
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

    @Test
    fun homeListCullsOffscreenApps() {
        val apps = sampleApps(200)
        val sink = RecordingSink()
        val input = LayoutEngine.SceneInput(
            metrics = metrics,
            palette = palette,
            clock = clock,
            apps = apps,
            filteredApps = apps,
            notifications = emptyList(),
            notificationAccessGranted = true,
            unlockProgress = 1f,
            scrollOffsetPx = 0f,
            pressedAppId = null,
            pressProgress = 0f,
            activeScrubLetter = null,
            searchQuery = "",
            isSearchFocused = false,
            showDiagnostics = false,
            telemetry = MotionTelemetry(isIdle = true, fps = 0, renderedFrames = 1, lastFrameMicros = 200),
            nowMillis = 10_000L,
            notifSwipeOffsetForKey = { 0f }
        )

        engine.emitScene(input, sink)

        assertTrue("Expected culled icon count < 20, was ${sink.icons.size}", sink.icons.size in 8..16)
        assertFalse(sink.texts.any { it.contains("FPS") })
    }

    @Test
    fun diagnosticsPillRendersOnlyWhenEnabled() {
        val sink = RecordingSink()
        val input = LayoutEngine.SceneInput(
            metrics = metrics,
            palette = palette,
            clock = clock,
            apps = emptyList(),
            filteredApps = emptyList(),
            notifications = emptyList(),
            notificationAccessGranted = true,
            unlockProgress = 0f,
            scrollOffsetPx = 0f,
            pressedAppId = null,
            pressProgress = 0f,
            activeScrubLetter = null,
            searchQuery = "",
            isSearchFocused = false,
            showDiagnostics = true,
            telemetry = MotionTelemetry(isIdle = true, fps = 0, renderedFrames = 1, lastFrameMicros = 100),
            nowMillis = 10_000L,
            notifSwipeOffsetForKey = { 0f }
        )

        engine.emitScene(input, sink)
        assertTrue(sink.texts.contains("0 FPS · IDLE"))
        assertTrue(sink.texts.contains("12:34"))
    }

    @Test
    fun hitTestsHomeAndLockTargetsAccurately() {
        val apps = sampleApps(20)
        val notifs = listOf(
            NotificationItem("k1", "com.msg", "Messages", "Hi", "Ready?", 9_000L, true, false)
        )
        val lockedInput = LayoutEngine.SceneInput(
            metrics = metrics,
            palette = palette,
            clock = clock,
            apps = apps,
            filteredApps = apps,
            notifications = notifs,
            notificationAccessGranted = true,
            unlockProgress = 0f,
            scrollOffsetPx = 0f,
            pressedAppId = null,
            pressProgress = 0f,
            activeScrubLetter = null,
            searchQuery = "",
            isSearchFocused = false,
            showDiagnostics = false,
            telemetry = MotionTelemetry(true, 0, 1, 0),
            nowMillis = 10_000L,
            notifSwipeOffsetForKey = { 0f }
        )

        val clockHit = engine.hitTest(lockedInput, 540f, metrics.topInset + metrics.dp(95f))
        assertEquals(LayoutEngine.HitTarget.LockClock, clockHit)

        val notifHit = engine.hitTest(lockedInput, 540f, metrics.topInset + metrics.dp(230f))
        assertTrue(notifHit is LayoutEngine.HitTarget.NotificationCard)

        val homeInput = lockedInput.copy(unlockProgress = 1f)
        val appHit = engine.hitTest(homeInput, 300f, metrics.topInset + metrics.dp(90f))
        assertTrue(appHit is LayoutEngine.HitTarget.AppRow)
        assertEquals(0, (appHit as LayoutEngine.HitTarget.AppRow).index)

        val searchHit = engine.hitTest(homeInput, 300f, metrics.height - metrics.bottomInset - metrics.dp(35f))
        assertEquals(LayoutEngine.HitTarget.SearchPill, searchHit)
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
