package com.shilapi.xcertplay.projection

import com.shilapi.xcertplay.media.HeapVideoFrame
import com.shilapi.xcertplay.media.VideoCodec
import com.shilapi.xcertplay.web.WebVideoSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class BrowserProjectionVideoTest {
    @Test fun compressedFramesWithoutRenderedOutputDoNotCompleteStartup() {
        BrowserProjectionVideo(RuntimeEnvironment.getApplication(), 320, 320, VideoIngressKind.ENCODED).use { output ->
            val config = byteArrayOf(1, 0x64, 0, 0x20, -1, -31, 0, 4, 0x67, 0x64, 0, 0x20, 1, 0, 2, 0x68, 1)
            val revision = output.configure(VideoCodec.H264, config) {}
            repeat(3) {
                assertTrue(output.frame(revision, HeapVideoFrame(byteArrayOf(0, 0, 0, 1, 0x65)), it * 1000L))
            }
            // The test decoder produces no Surface image: accepted bytes must not
            // disable the desktop's first-frame watchdog or enable input.
            assertFalse(output.hasFrame)
            assertFalse(output.hasPublishedFrame)

            val encoded = ReflectionHelpers.getField<WebVideoSource>(output, "encoded")
            // Model the acknowledgement received only after a browser displays RTC.
            ReflectionHelpers.setField(encoded, "displayed", true)
            assertTrue(output.hasFrame)
            assertTrue(output.hasPublishedFrame)
            encoded.detach()
            assertFalse(output.hasFrame)
            assertFalse(output.hasPublishedFrame)
        }
    }
}
