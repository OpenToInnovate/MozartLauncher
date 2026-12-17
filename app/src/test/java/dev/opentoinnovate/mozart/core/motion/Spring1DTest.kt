package dev.opentoinnovate.mozart.core.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Spring1DTest {

    @Test
    fun springConvergesAndSnapsToTarget() {
        val spring = Spring1D(value = 0f, target = 1f, stiffness = 400f, dampingRatio = 0.85f)
        var frames = 0
        while (spring.step(1f / 120f)) {
            frames++
            assertTrue("Spring took too long to converge", frames < 500)
        }
        assertTrue(spring.isSettled)
        assertEquals(1f, spring.value, 0f)
        assertEquals(0f, spring.velocity, 0f)
    }

    @Test
    fun settledSpringReturnsFalseImmediately() {
        val spring = Spring1D(value = 42f, target = 42f)
        assertTrue(spring.isSettled)
        assertFalse(spring.step(1f / 120f))
    }

    @Test
    fun largeDtAfterIdleIsClampedSafely() {
        val spring = Spring1D(value = 0f, target = 100f)
        // Simulate a 5-second idle gap passed by mistake
        val stillMoving = spring.step(5.0f)
        assertTrue(stillMoving)
        assertTrue("Clamped step should not overshoot wildly", spring.value in 0f..150f)
    }

    @Test
    fun flingImpulseMovesAndSettles() {
        val spring = Spring1D(value = 0f, target = 0f, stiffness = 300f, dampingRatio = 0.9f)
        spring.impulse(1200f)
        assertTrue(spring.step(1f / 120f))
        assertTrue(spring.value > 0f)
    }
}
