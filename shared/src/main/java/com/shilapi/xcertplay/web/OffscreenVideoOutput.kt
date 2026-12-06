package com.shilapi.xcertplay.web

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A decoder Surface independent of an Activity window. All GL work stays on one thread. */
class OffscreenVideoOutput(
    private val width: Int,
    private val height: Int,
    private val wanted: () -> Boolean,
    private val encoding: () -> ImageEncodingOptions = { ImageEncodingOptions() },
    private val publish: (ByteArray, ImageFormat, Int) -> Unit,
    private val intervalMillis: () -> Long = { 66L },
) : Closeable {
    // Allocate before starting the GL thread: a failed large allocation must not strand a
    // consumer whose constructor never returned, especially while preparing a replacement.
    private val pixels = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
    private val vertices = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }
    private val matrix = FloatArray(16)
    private val thread = HandlerThread("wheelplay-video").apply { start() }
    private val handler = Handler(thread.looper)
    private val closed = AtomicBoolean(false)
    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private var buffer = EGL14.EGL_NO_SURFACE
    private var texture: SurfaceTexture? = null
    private var program = 0
    private var textureId = 0
    private var bitmap: Bitmap? = null
    lateinit var surface: Surface
        private set
    @Volatile private var hasImage = false
    val hasFrame: Boolean get() = hasImage && !closed.get()
    private var hadViewer = false
    private var encodedOptions: ImageEncodingOptions? = null
    private val encoder = ImageFrameEncoder()
    private val publisher = FramePublishScheduler(
        now = SystemClock::elapsedRealtime,
        wanted = { !closed.get() && wanted() },
        post = { task, delay -> handler.postDelayed(task, delay) },
        remove = { handler.removeCallbacks(it) },
        publish = ::draw,
        currentIntervalMillis = intervalMillis,
    )
    private val viewerCheck = object : Runnable {
        override fun run() {
            if (closed.get()) return
            val viewing = wanted()
            // A newly connected browser also gets a static screen with no new decoder output.
            val nextEncoding = encoding()
            if (viewing && hasImage && (!hadViewer || nextEncoding != encodedOptions)) publisher.request()
            // A disconnect/reconnect can happen between viewer checks. Pending output must
            // resume even if this poll never observed the short interval without a viewer.
            if (viewing) publisher.resume()
            hadViewer = viewing
            handler.postDelayed(this, 200)
        }
    }

    init {
        val ready = CountDownLatch(1)
        var failure: Throwable? = null
        handler.post {
            try { initialize() } catch (error: Throwable) { failure = error; release() }
            finally { ready.countDown() }
        }
        if (!ready.await(10, TimeUnit.SECONDS)) {
            closeAndAwait(); error("Offscreen video initialization timed out")
        }
        failure?.let { closeAndAwait(); throw IllegalStateException("Offscreen video unavailable", it) }
    }

    private fun initialize() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
        val configs = arrayOfNulls<EGLConfig>(1)
        val attributes = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0)
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        buffer = EGL14.eglCreatePbufferSurface(display, configs[0],
            intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, buffer, buffer, context))
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0); textureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        // glReadPixels starts at the bottom. This flip makes its first row the top of the bitmap.
        val vertex = shader(GLES20.GL_VERTEX_SHADER, """
            attribute vec2 p; uniform mat4 transform; varying vec2 uv;
            void main() { gl_Position=vec4(p,0.,1.);
              uv=(transform*vec4((p.x+1.)*.5,(1.-p.y)*.5,0.,1.)).xy; }
        """.trimIndent())
        val fragment = shader(GLES20.GL_FRAGMENT_SHADER, """
            #extension GL_OES_EGL_image_external : require
            precision mediump float; uniform samplerExternalOES image; varying vec2 uv;
            void main() { gl_FragColor=texture2D(image,uv); }
        """.trimIndent())
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex); GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        GLES20.glDeleteShader(vertex); GLES20.glDeleteShader(fragment)
        val linked = IntArray(1); GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { GLES20.glGetProgramInfoLog(program) }
        bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        texture = SurfaceTexture(textureId).apply {
            setDefaultBufferSize(width, height)
            setOnFrameAvailableListener({ consumeFrame() }, handler)
        }
        surface = Surface(texture)
        handler.post(viewerCheck)
    }

    private fun shader(type: Int, source: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, source); GLES20.glCompileShader(id)
        val compiled = IntArray(1); GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, compiled, 0)
        check(compiled[0] != 0) { GLES20.glGetShaderInfoLog(id) }
        return id
    }

    private fun consumeFrame() {
        if (closed.get()) return
        try {
            // Drain every decoder notification, even when output is throttled or nobody is viewing.
            (texture ?: return).updateTexImage()
            hasImage = true
            publisher.request()
        } catch (error: Exception) {
            Log.e("WheelPlay", "Offscreen frame consumption failed", error)
        }
    }

    private fun draw() {
        if (closed.get()) return
        try {
            val input = texture ?: return
            input.getTransformMatrix(matrix)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "image"), 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "transform"), 1, false, matrix, 0)
            val position = GLES20.glGetAttribLocation(program, "p")
            vertices.position(0)
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            pixels.clear()
            GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            pixels.rewind()
            val frame = bitmap ?: return
            frame.copyPixelsFromBuffer(pixels)
            val options = encoding()
            val (bytes, actualFormat) = encoder.encode(options) { format, quality, output ->
                frame.compress(format.compression, quality, output)
            }
            // Compare future polls with what this frame sampled, even if preferences changed
            // between the previous poll and this draw. Failed WebP still counts as sampled.
            encodedOptions = options
            publish(bytes, actualFormat, options.quality)
        } catch (error: Exception) {
            Log.e("WheelPlay", "Offscreen frame failed", error)
        }
    }

    @Volatile private var releaseFailure: Throwable? = null

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        handler.post {
            try { release() } catch (failure: Throwable) { releaseFailure = failure }
            finally { thread.quitSafely() }
        }
    }

    /** Call only after the producer has stopped writing to surface. */
    fun closeAndAwait() {
        close()
        check(Thread.currentThread() !== thread) { "Cannot await own GL thread" }
        thread.join(5_000)
        if (thread.isAlive) throw com.shilapi.xcertplay.projection.ProjectionCleanupException("Offscreen output did not stop")
        releaseFailure?.let { throw com.shilapi.xcertplay.projection.ProjectionCleanupException("Offscreen release failed", it) }
    }

    private fun release() {
        publisher.close()
        handler.removeCallbacks(viewerCheck)
        if (::surface.isInitialized) surface.release()
        texture?.release(); texture = null
        bitmap?.recycle(); bitmap = null
        if (display != EGL14.EGL_NO_DISPLAY) {
            if (program != 0) GLES20.glDeleteProgram(program)
            if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, buffer)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display); display = EGL14.EGL_NO_DISPLAY
        }
    }
}
