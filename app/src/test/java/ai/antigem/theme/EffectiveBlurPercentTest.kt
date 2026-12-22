package ai.antigem.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The glass pipeline blurs the whole window every frame at full resolution, so the blur radius is the one lever the
 * app has over its cost. Performance mode halves it. These tests pin the arithmetic so a future change cannot
 * silently make performance mode a no-op (the earlier shape of this bug: the setting existed and nothing read it).
 */
class EffectiveBlurPercentTest {

    @Test
    fun `without performance mode the strength is used as is`() {
        assertEquals(100, effectiveBlurPercent(100, performanceMode = false))
        assertEquals(45, effectiveBlurPercent(45, performanceMode = false))
        assertEquals(160, effectiveBlurPercent(160, performanceMode = false))
    }

    @Test
    fun `performance mode halves the radius`() {
        assertEquals(50, effectiveBlurPercent(100, performanceMode = true))
        assertEquals(80, effectiveBlurPercent(160, performanceMode = true))
        assertEquals(22, effectiveBlurPercent(45, performanceMode = true))
    }

    /** A blur radius of 0 would turn the glass off; performance mode must only soften it. */
    @Test
    fun `performance mode never reaches zero`() {
        assertTrue(effectiveBlurPercent(1, performanceMode = true) >= 1)
        assertTrue(effectiveBlurPercent(0, performanceMode = true) >= 1)
    }

    @Test
    fun `a strength outside the presets is clamped`() {
        assertEquals(160, effectiveBlurPercent(999, performanceMode = false))
        assertEquals(0, effectiveBlurPercent(-10, performanceMode = false))
    }

    /** The point of the feature: performance mode is strictly cheaper than the same strength without it. */
    @Test
    fun `performance mode is strictly cheaper for every preset`() {
        for (strength in GlassStrength.entries) {
            val full = effectiveBlurPercent(strength.percent, performanceMode = false)
            val cheap = effectiveBlurPercent(strength.percent, performanceMode = true)
            assertTrue("$strength: $cheap must be below $full", cheap < full)
        }
    }
}
