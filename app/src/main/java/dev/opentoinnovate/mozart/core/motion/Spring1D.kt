package dev.opentoinnovate.mozart.core.motion

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Sub-stepped damped harmonic spring solver with strict convergence thresholds so animations
 * always settle cleanly and return the renderer to 0 FPS idle.
 */
class Spring1D(
    var value: Float = 0f,
    var target: Float = 0f,
    var velocity: Float = 0f,
    val stiffness: Float = 420f,
    val dampingRatio: Float = 0.88f,
    val valueEpsilon: Float = 0.002f,
    val velocityEpsilon: Float = 0.02f
) {
    /** True when the spring is resting at [target] with zero velocity. */
    val isSettled: Boolean
        get() = velocity == 0f && value == target

    /** Snaps immediately to [newValue] and clears velocity. */
    fun snapTo(newValue: Float) {
        value = newValue
        target = newValue
        velocity = 0f
    }

    /** Sets a new target without clearing existing velocity. */
    fun animateTo(newTarget: Float) {
        target = newTarget
    }

    /** Applies an instantaneous velocity impulse (e.g. from a fling gesture). */
    fun impulse(deltaVelocity: Float) {
        velocity += deltaVelocity
    }

    /**
     * Advances the spring by [dtSeconds].
     *
     * @return `true` if the spring is still moving and needs another frame, `false` once settled.
     */
    fun step(dtSeconds: Float): Boolean {
        if (isSettled) return false

        val clampedDt = dtSeconds.coerceIn(0f, MAX_DT)
        if (clampedDt <= 0f) return true

        val dampingCoeff = 2f * dampingRatio * sqrt(stiffness)
        var remaining = clampedDt
        while (remaining > 0f) {
            val h = if (remaining > SUB_STEP) SUB_STEP else remaining
            val displacement = value - target
            val accel = -stiffness * displacement - dampingCoeff * velocity
            velocity += accel * h
            value += velocity * h
            remaining -= h
        }

        if (abs(value - target) <= valueEpsilon && abs(velocity) <= velocityEpsilon) {
            value = target
            velocity = 0f
            return false
        }
        return true
    }

    companion object {
        private const val MAX_DT = 1f / 30f
        private const val SUB_STEP = 1f / 240f
    }
}
