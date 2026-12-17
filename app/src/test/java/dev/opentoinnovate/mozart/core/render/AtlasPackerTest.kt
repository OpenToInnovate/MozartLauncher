package dev.opentoinnovate.mozart.core.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AtlasPackerTest {

    @Test
    fun allocatesNonOverlappingRegionsAndComputesUvs() {
        val packer = AtlasPacker(128, 128)
        val r1 = packer.allocate(60, 40, padding = 1)
        val r2 = packer.allocate(60, 40, padding = 1)
        val r3 = packer.allocate(60, 40, padding = 1)

        assertNotNull(r1)
        assertNotNull(r2)
        assertNotNull(r3)

        r1!!; r2!!; r3!!
        // r1 and r2 fit on row 1; r3 wraps to row 2
        assertEquals(1, r1.x)
        assertEquals(1, r1.y)
        assertEquals(63, r2.x)
        assertEquals(1, r2.y)
        assertEquals(1, r3.x)
        assertTrue(r3.y >= r1.y + r1.height + 2)
        assertEquals(1f / 128f, r1.u0, 1e-6f)
        assertEquals(61f / 128f, r1.u1, 1e-6f)
    }

    @Test
    fun returnsNullWhenFullAndRecoversOnReset() {
        val packer = AtlasPacker(64, 64)
        assertNotNull(packer.allocate(60, 60, padding = 1))
        assertNull(packer.allocate(10, 10, padding = 1))

        packer.reset()
        assertEquals(0f, packer.utilization, 1e-6f)
        assertNotNull(packer.allocate(60, 60, padding = 1))
    }
}
