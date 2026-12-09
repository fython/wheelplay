package com.shilapi.xcertplay.projection

import android.view.Surface
import com.shilapi.xcertplay.media.CompressedVideoFrame
import com.shilapi.xcertplay.media.VideoCodec

/** Android host port. A source receives this port from the composition layer, never a WebSession.
 * Only one ingress kind is enabled per output. Stop the producer before closing the output.
 */
internal interface ProjectionVideoOutput : AutoCloseable {
    /** Publish a prepared output. Existing outputs are active by default; desktop outputs opt in. */
    fun activate() = Unit
    val hasFrame: Boolean get() = false
    val hasPublishedFrame: Boolean get() = false
    val failure: Throwable? get() = null
    val surface: Surface
    /** ISO-BMFF avcC/hvcC configuration; returns a revision required by every subsequent frame. */
    fun configure(codec: VideoCodec, codecData: ByteArray, requestKeyframe: () -> Unit): Long
    /** Complete Annex-B access unit; borrowed for this call, retained by asynchronous consumers. PTS is microseconds. */
    fun frame(formatRevision: Long, frame: CompressedVideoFrame, ptsUs: Long): Boolean
    /** Complete composed ARGB snapshot. The output copies it before returning and coalesces pending snapshots. */
    fun framebuffer(snapshot: ProjectionFramebuffer.Snapshot): Boolean
}
