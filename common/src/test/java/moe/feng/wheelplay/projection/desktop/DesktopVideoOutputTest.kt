package moe.feng.wheelplay.projection.desktop

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import com.shilapi.xcertplay.web.StreamTechnology
import com.shilapi.xcertplay.web.WebSession
import moe.feng.wheelplay.AirPlayPersistence
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [DesktopVideoOutputTest.CodecList::class])
class DesktopVideoOutputTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Implements(MediaCodecList::class)
    class CodecList {
        @Implementation fun __constructor__(kind: Int) { queries++ }
        @Implementation fun getCodecInfos(): Array<MediaCodecInfo> = emptyArray()

        companion object { var queries = 0 }
    }

    @Before fun reset() { CodecList.queries = 0 }
    @After fun cleanup() { WebSession.stop() }

    @Test fun jpegPreferenceBypassesCodecsAndKeepsResizedOutputsStagedUntilActivation() {
        AirPlayPersistence.saveStreamTechnology(app, StreamTechnology.JPEG)
        for (config in listOf(DesktopDisplayConfig(640, 480), DesktopDisplayConfig(480, 640))) {
            val before = WebSession.mediaSnapshot().videoEpoch
            DesktopVideoOutput.create(app, config).use { output ->
                assertEquals("Compatibility mode must not query or allocate codecs", 0, CodecList.queries)
                assertTrue(output.surface.isValid)
                assertEquals(before, WebSession.mediaSnapshot().videoEpoch)
                output.activate()
                val media = WebSession.mediaSnapshot()
                assertTrue(media.videoEpoch > before)
                assertEquals(config.width, media.width)
                assertEquals(config.height, media.height)
                assertNull("Image output must not advertise a WebRTC source", media.source)
            }
        }
    }

    @Test fun reopeningWithWebRtcPreferenceStillChecksHardwareEncodersAndFallsBackWithoutOne() {
        AirPlayPersistence.saveStreamTechnology(app, StreamTechnology.JPEG)
        DesktopVideoOutput.create(app, DesktopDisplayConfig(640, 480)).close()
        assertEquals(0, CodecList.queries)

        AirPlayPersistence.saveStreamTechnology(app, StreamTechnology.WEBRTC)
        DesktopVideoOutput.create(app, DesktopDisplayConfig(640, 480)).use { output ->
            assertEquals(1, CodecList.queries)
            assertTrue(output.surface.isValid)
            output.activate()
            assertNull(WebSession.mediaSnapshot().source)
        }
    }
}
