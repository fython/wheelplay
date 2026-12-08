package moe.feng.wheelplay.projection.desktop

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.media.HeapVideoFrame
import com.shilapi.xcertplay.media.ProjectionAvcStream
import com.shilapi.xcertplay.media.VideoCodec
import com.shilapi.xcertplay.projection.*
import com.shilapi.xcertplay.web.StreamTechnology
import moe.feng.wheelplay.AirPlayPersistence
import java.util.concurrent.atomic.AtomicBoolean

/** The desktop source requires API 29. The helper writes directly into the hardware encoder. */
@SuppressLint("NewApi")
internal class DesktopVideoOutput private constructor(
    private val browser: BrowserProjectionVideo,
    private val codec: MediaCodec,
    override val surface: Surface,
) : ProjectionVideoOutput by browser {
    private val stopped = AtomicBoolean()
    private val keyframeRequested = AtomicBoolean(true)
    @Volatile override var failure: Throwable? = null
        private set
    @Volatile private var releaseFailure: Throwable? = null
    private val worker = Thread(::drain, "desktop-video-encoder").apply { isDaemon = true }
    override val hasFrame get() = failure == null && browser.hasFrame
    override val hasPublishedFrame get() = failure == null && browser.hasPublishedFrame

    init { worker.start() }

    override fun activate() {
        browser.activate()
        keyframeRequested.set(true)
    }

    private fun drain() {
        val parser = ProjectionAvcStream()
        var revision = 0L
        var configured: ByteArray? = null
        fun consume(bytes: ByteArray, pts: Long) {
            val frame = parser.accept(bytes, pts)
            val next = parser.configuration
            if (next != null && configured !== next) {
                revision = browser.configure(VideoCodec.H264, next) { keyframeRequested.set(true) }
                configured = next
            }
            if (frame != null) browser.frame(revision, HeapVideoFrame(frame.bytes), frame.ptsUs)
        }
        try {
            val info = MediaCodec.BufferInfo()
            while (!stopped.get()) {
                if (keyframeRequested.getAndSet(false)) codec.setParameters(Bundle().apply {
                    putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                })
                when (val index = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = codec.outputFormat
                        val csd = (0..1).mapNotNull { format.getByteBuffer("csd-$it")?.duplicate() }
                            .fold(ByteArray(0)) { bytes, buffer -> bytes + ByteArray(buffer.remaining()).also { buffer.get(it) } }
                        if (csd.isNotEmpty()) consume(csd, 0)
                    }
                    else -> if (index >= 0) {
                        try {
                            check(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) { "Desktop encoder ended unexpectedly" }
                            if (info.size > 0) {
                                val buffer = checkNotNull(codec.getOutputBuffer(index)).duplicate()
                                buffer.position(info.offset); buffer.limit(info.offset + info.size)
                                consume(ByteArray(info.size).also { buffer.get(it) }, info.presentationTimeUs)
                            }
                        } finally { codec.releaseOutputBuffer(index, false) }
                    }
                }
            }
        } catch (error: Throwable) {
            if (!stopped.get()) {
                failure = error
                Log.e(TAG, "Desktop hardware encoding failed", error)
            }
        }
    }

    override fun close() {
        // The source calls close only after its helper has detached this input Surface.
        stopped.set(true)
        check(Thread.currentThread() !== worker) { "Cannot close encoder from its drain thread" }
        worker.join(5_000)
        check(!worker.isAlive) { "Desktop encoder drain did not stop" }
        synchronized(this) {
            releaseFailure?.let { throw it }
            if (released) return
            var error: Throwable? = null
            fun release(block: () -> Unit) {
                try { block() } catch (next: Throwable) { if (error == null) error = next else error!!.addSuppressed(next) }
            }
            release { codec.stop() }
            release { codec.release() }
            release { surface.release() }
            release { browser.close() }
            error?.let { releaseFailure = it; throw it }
            released = true
        }
    }
    private var released = false

    companion object {
        private const val TAG = "DesktopVideoEncoder"
        private const val MIME = "video/avc"

        fun create(context: Context, config: DesktopDisplayConfig): ProjectionVideoOutput {
            // Compatibility mode must bypass encoding, including when preparing a resized output.
            if (AirPlayPersistence.loadStreamTechnology(context) == StreamTechnology.JPEG)
                return BrowserProjectionVideo(context, config.width, config.height,
                    VideoIngressKind.SURFACE, activateImmediately = false)
            val requestedFps = AirPlayPersistence.loadFps(context)
            val candidates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
                it.isEncoder && it.isHardwareAccelerated && it.supportedTypes.any { type -> type.equals(MIME, true) }
            }
            for (candidate in candidates) {
                val caps = candidate.getCapabilitiesForType(MIME)
                if (MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface !in caps.colorFormats) continue
                val video = caps.videoCapabilities ?: continue
                val fps = listOf(requestedFps, 30).distinct().firstOrNull {
                    video.areSizeAndRateSupported(config.width, config.height, it.toDouble())
                } ?: continue
                var codec: MediaCodec? = null
                var surface: Surface? = null
                var browser: BrowserProjectionVideo? = null
                var started = false
                try {
                    val format = MediaFormat.createVideoFormat(MIME, config.width, config.height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, video.bitrateRange.clamp(
                            (config.width.toLong() * config.height * fps / 10).coerceIn(2_000_000, 24_000_000).toInt()))
                        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                        setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        // Keep static desktops recoverable when a viewer joins or requests an IDR.
                        setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
                        if (caps.encoderCapabilities?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true)
                            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    }
                    codec = MediaCodec.createByCodecName(candidate.name)
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    surface = codec.createInputSurface()
                    browser = BrowserProjectionVideo(context, config.width, config.height,
                        VideoIngressKind.ENCODED, activateImmediately = false)
                    browser.setProcessorName(candidate.name)
                    codec.start(); started = true
                    Log.i(TAG, "${candidate.name} ${config.width}x${config.height} @ $fps fps, hardware Surface -> H.264")
                    return DesktopVideoOutput(browser, codec, surface)
                } catch (error: Throwable) {
                    var cleanup: Throwable? = null
                    fun release(block: () -> Unit) {
                        try { block() } catch (next: Throwable) { if (cleanup == null) cleanup = next else cleanup!!.addSuppressed(next) }
                    }
                    if (started) release { codec?.stop() }
                    release { codec?.release() }; release { surface?.release() }; release { browser?.close() }
                    if (cleanup != null) {
                        cleanup!!.addSuppressed(error)
                        throw ProjectionCleanupException("Desktop encoder preparation cleanup failed", cleanup!!)
                    }
                    if (error !is Exception) throw error
                    if (generateSequence<Throwable>(error) { it.cause }.any { it is ProjectionCleanupException }) throw error
                    Log.w(TAG, "Cannot prepare ${candidate.name}; trying another hardware encoder", error)
                }
            }
            Log.w(TAG, "No usable hardware AVC encoder for ${config.width}x${config.height}; using images")
            return BrowserProjectionVideo(context, config.width, config.height,
                VideoIngressKind.SURFACE, activateImmediately = false)
        }
    }
}
