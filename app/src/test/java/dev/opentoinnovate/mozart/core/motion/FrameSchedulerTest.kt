package dev.opentoinnovate.mozart.core.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSchedulerTest {

    private class FakeVSyncDriver : VSyncDriver {
        var pendingCallback: ((Long) -> Unit)? = null
        var postCount = 0
        var cancelCount = 0

        override fun postFrame(callback: (Long) -> Unit) {
            postCount++
            pendingCallback = callback
        }

        override fun cancel() {
            cancelCount++
            pendingCallback = null
        }

        fun stepVsync(timeNanos: Long): Boolean {
            val cb = pendingCallback ?: return false
            pendingCallback = null
            cb(timeNanos)
            return true
        }
    }

    @Test
    fun strictZeroFpsWhenIdle() {
        val vsync = FakeVSyncDriver()
        val rateChanges = mutableListOf<Boolean>()
        var framesRemaining = 0

        val scheduler = FrameScheduler(
            vsyncDriver = vsync,
            targetRefreshHzProvider = { 120f },
            motionRateListener = { rateChanges.add(it) }
        ) {
            framesRemaining > 0 && (--framesRemaining > 0)
        }

        // Single-frame draw (like a minute clock tick)
        framesRemaining = 0
        scheduler.requestFrame()
        assertEquals(listOf(true), rateChanges)
        assertTrue(vsync.stepVsync(1_000_000_000L))

        // Immediately idle with zero pending VSyncs
        assertEquals(null, vsync.pendingCallback)
        assertEquals(listOf(true, false), rateChanges)
        assertTrue(scheduler.telemetry().isIdle)
        assertEquals(0, scheduler.telemetry().fps)
        assertEquals(1L, scheduler.telemetry().renderedFrames)

        // Advance 60 seconds without requests: zero VSync callbacks should fire
        var t = 1_000_000_000L
        repeat(60 * 120) {
            t += 8_333_333L
            assertFalse(vsync.stepVsync(t))
        }
        assertEquals(1L, scheduler.telemetry().renderedFrames)
        assertEquals(1, vsync.postCount)
    }

    @Test
    fun activeMotionRunsAt120FpsThenDropsToZeroFpsWhenSettled() {
        val vsync = FakeVSyncDriver()
        val rateChanges = mutableListOf<Boolean>()
        val spring = Spring1D(value = 0f, target = 500f, stiffness = 450f, dampingRatio = 0.9f)
        val dts = mutableListOf<Float>()

        val scheduler = FrameScheduler(
            vsyncDriver = vsync,
            targetRefreshHzProvider = { 120f },
            motionRateListener = { rateChanges.add(it) }
        ) { dt ->
            dts.add(dt)
            spring.step(dt)
        }

        scheduler.requestFrame()
        var now = 10_000_000_000L
        val frameNanos = 8_333_333L // 120Hz
        while (vsync.stepVsync(now)) {
            now += frameNanos
        }

        assertTrue(spring.isSettled)
        assertTrue(scheduler.telemetry().isIdle)
        assertEquals(0, scheduler.telemetry().fps)
        assertEquals(listOf(true, false), rateChanges)
        assertTrue("Expected multi-frame spring animation", dts.size > 10)
        assertEquals(1f / 120f, dts.first(), 0.0001f)
    }

    @Test
    fun multipleRequestsBeforeVsyncCoalesceIntoSingleFrame() {
        val vsync = FakeVSyncDriver()
        var drawCount = 0
        val scheduler = FrameScheduler(
            vsyncDriver = vsync,
            targetRefreshHzProvider = { 120f }
        ) {
            drawCount++
            false
        }

        repeat(10) { scheduler.requestFrame() }
        assertEquals(1, vsync.postCount)
        assertTrue(vsync.stepVsync(1_000_000L))
        assertEquals(1, drawCount)
        assertEquals(null, vsync.pendingCallback)
    }
}
