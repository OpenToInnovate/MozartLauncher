package dev.opentoinnovate.mozart.core.motion

import dev.opentoinnovate.mozart.core.state.MotionTelemetry

/** Platform abstraction for VSync delivery (Choreographer on Android, fake clock in JVM tests). */
interface VSyncDriver {
    fun postFrame(callback: (frameTimeNanos: Long) -> Unit)
    fun cancel()
}

/** Notified only when motion transitions between 0 FPS idle and active rendering. */
fun interface MotionRateListener {
    fun onMotionStateChanged(isMoving: Boolean)
}

/**
 * Demand-driven VSync frame scheduler enforcing strict 0 FPS idle and up to display max FPS active.
 *
 * - Multiple [requestFrame] calls before the next VSync coalesce into a single draw.
 * - VSync callbacks stop completely the instant [onDrawFrame] returns `false`.
 * - Waking from 0 FPS idle seeds `dt` from the target refresh rate so animations never jump.
 */
class FrameScheduler(
    private val vsyncDriver: VSyncDriver,
    private val targetRefreshHzProvider: () -> Float,
    private val nanoTimeProvider: () -> Long = System::nanoTime,
    private val motionRateListener: MotionRateListener? = null,
    private val onDrawFrame: (dtSeconds: Float) -> Boolean
) {
    private var frameRequested = false
    private var isMoving = false
    private var lastFrameTimeNanos = 0L
    private var renderedFrames = 0L

    private var windowStartNanos = 0L
    private var windowFrames = 0
    private var currentFps = 0
    private var lastFrameMicros = 0L

    private val vsyncCallback: (Long) -> Unit = { frameTimeNanos ->
        onVsync(frameTimeNanos)
    }

    /** Schedules a frame on the next VSync if not already pending. */
    fun requestFrame() {
        if (frameRequested) return
        frameRequested = true
        if (!isMoving) {
            isMoving = true
            motionRateListener?.onMotionStateChanged(true)
        }
        vsyncDriver.postFrame(vsyncCallback)
    }

    /** Cancels any pending VSync callback (e.g. when surface is destroyed) and resets to idle. */
    fun cancelPending() {
        frameRequested = false
        lastFrameTimeNanos = 0L
        windowStartNanos = 0L
        windowFrames = 0
        currentFps = 0
        if (isMoving) {
            isMoving = false
            motionRateListener?.onMotionStateChanged(false)
        }
        vsyncDriver.cancel()
    }

    fun telemetry(): MotionTelemetry = MotionTelemetry(
        isIdle = !isMoving && !frameRequested,
        fps = if (isMoving) currentFps else 0,
        renderedFrames = renderedFrames,
        lastFrameMicros = lastFrameMicros
    )

    private fun onVsync(frameTimeNanos: Long) {
        frameRequested = false

        val targetHz = targetRefreshHzProvider().coerceIn(30f, 240f)
        val dtSeconds = if (lastFrameTimeNanos == 0L || frameTimeNanos <= lastFrameTimeNanos) {
            1f / targetHz
        } else {
            ((frameTimeNanos - lastFrameTimeNanos) / 1_000_000_000.0).toFloat()
                .coerceIn(1f / 240f, 1f / 20f)
        }
        lastFrameTimeNanos = frameTimeNanos

        if (windowStartNanos == 0L) {
            windowStartNanos = frameTimeNanos
        }
        windowFrames++
        val windowElapsed = frameTimeNanos - windowStartNanos
        if (windowElapsed >= 250_000_000L) {
            currentFps = ((windowFrames * 1_000_000_000.0) / windowElapsed).toInt()
                .coerceAtLeast(1)
            windowStartNanos = frameTimeNanos
            windowFrames = 0
        } else if (currentFps == 0) {
            currentFps = targetHz.toInt()
        }

        val cpuStart = nanoTimeProvider()
        val needsAnotherFrame = onDrawFrame(dtSeconds)
        lastFrameMicros = ((nanoTimeProvider() - cpuStart) / 1_000L).coerceAtLeast(0L)
        renderedFrames++

        if (needsAnotherFrame || frameRequested) {
            if (!frameRequested) {
                frameRequested = true
                vsyncDriver.postFrame(vsyncCallback)
            }
            if (!isMoving) {
                isMoving = true
                motionRateListener?.onMotionStateChanged(true)
            }
        } else {
            lastFrameTimeNanos = 0L
            windowStartNanos = 0L
            windowFrames = 0
            currentFps = 0
            if (isMoving) {
                isMoving = false
                motionRateListener?.onMotionStateChanged(false)
            }
        }
    }
}
