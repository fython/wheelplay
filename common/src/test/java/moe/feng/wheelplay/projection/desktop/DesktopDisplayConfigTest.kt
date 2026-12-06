package moe.feng.wheelplay.projection.desktop

import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopDisplayConfigTest {
    @Test fun scaleMapsToBaseDensityWithRoundingAndSupportedBounds() {
        for ((scale, dpi) in listOf(.5 to 80, 1.0 to 160, 1.25 to 200, 1.5 to 240, 2.0 to 320,
            1.333 to 213, .1 to 72, 10.0 to 640)) assertEquals(dpi, DesktopDisplayConfig.dpiForScale(scale))
        for (scale in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY))
            assertThrows(IllegalArgumentException::class.java) { DesktopDisplayConfig.dpiForScale(scale) }
    }

    @Test fun browserDimensionsAreEvenBoundedAndPreserveDensityAndAspect() {
        assertEquals(DesktopDisplayConfig(1920, 1080, 240), DesktopDisplayConfig.forViewport(1920, 1080, 240))
        assertEquals(DesktopDisplayConfig(3840, 2160, 320), DesktopDisplayConfig.forViewport(7680, 4320, 320))
        assertEquals(DesktopDisplayConfig(2160, 3840, 160), DesktopDisplayConfig.forViewport(4320, 7680, 160))
        assertEquals(DesktopDisplayConfig(2880, 2880), DesktopDisplayConfig.forViewport(8192, 8192, 160))
        for ((w, h) in listOf(1365 to 767, 8192 to 2048, 4096 to 8192, 320 to 320)) {
            val config = DesktopDisplayConfig.forViewport(w, h, 240)
            assertEquals(0, config.width % 2); assertEquals(0, config.height % 2)
            assertEquals(240, config.dpi)
            assertTrue(config.width.toLong() * config.height <= DesktopDisplayConfig.MAX_PIXELS)
            assertEquals(w.toDouble() / h, config.width.toDouble() / config.height, .01)
        }
    }
    @Test fun acceptsDisplayLimitsInEitherOrientation() {
        DesktopDisplayConfig(320, 320, 72)
        DesktopDisplayConfig(3840, 2160, 640)
        DesktopDisplayConfig(2160, 3840, 160)
    }

    @Test fun rejectsInvalidDimensionsDensityAndExcessivePixelCount() {
        for ((width, height, dpi) in listOf(
            Triple(0, 720, 160), Triple(1280, -1, 160), Triple(319, 720, 160),
            Triple(1280, 3841, 160), Triple(3840, 2161, 160), Triple(3840, 3840, 160),
            Triple(Int.MAX_VALUE, Int.MAX_VALUE, 160), Triple(1280, 720, 71), Triple(1280, 720, 641),
        )) {
            assertThrows(IllegalArgumentException::class.java) { DesktopDisplayConfig(width, height, dpi) }
        }
    }
}
