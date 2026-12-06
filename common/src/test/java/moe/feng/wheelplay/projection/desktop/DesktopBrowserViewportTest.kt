package moe.feng.wheelplay.projection.desktop

import com.shilapi.xcertplay.web.WebSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DesktopBrowserViewportTest {
    @Test fun tallPhoneViewportsAreAcceptedAndExtremeRatiosStillRejected() {
        assertTrue(WebSession.reportBrowserViewport(390, 844, 1.0))
        assertTrue(WebSession.reportBrowserViewport(1170, 2532, 3.0))
        assertEquals(WebSession.BrowserViewport(1170, 2532, 3.0), WebSession.currentBrowserDisplay)
        assertTrue(WebSession.reportBrowserViewport(320, 1280))
        assertFalse(WebSession.reportBrowserViewport(320, 1282))
        assertFalse(WebSession.reportBrowserViewport(1282, 320))
    }

    @Test fun scaleIsReplayedAndRetainedWhileDisabledAndInvalidReportsDoNotReplaceIt() {
        val events = mutableListOf<WebSession.BrowserViewport?>()
        WebSession.setAdaptiveBrowserSize(true)
        assertTrue(WebSession.reportBrowserViewport(1280, 720, 2.0))
        val subscription = WebSession.subscribeBrowserDisplay { events += it }
        try {
            assertEquals(WebSession.BrowserViewport(1280, 720, 2.0), events.last())
            assertEquals(1280 to 720, WebSession.currentBrowserViewport)
            for (scale in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY))
                assertFalse(WebSession.reportBrowserViewport(1280, 720, scale))
            assertEquals(1, events.size)
            assertEquals(2.0, WebSession.currentBrowserDisplay!!.scale, 0.0)
            WebSession.setAdaptiveBrowserSize(false)
            assertNull(events.last())
            val count = events.size
            assertTrue(WebSession.reportBrowserViewport(1280, 720, 1.5))
            assertEquals(count, events.size)
            WebSession.setAdaptiveBrowserSize(true)
            assertEquals(WebSession.BrowserViewport(1280, 720, 1.5), events.last())
            assertTrue(WebSession.reportBrowserViewport(1280, 720))
            assertEquals(1.0, events.last()!!.scale, 0.0)
        } finally { subscription.close() }
        val count = events.size
        WebSession.reportBrowserViewport(1280, 720, 2.0)
        assertEquals(count, events.size)
    }
}
