package com.example.engine

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Hardware-accelerated OpenGL ES 3.0 (with automatic ES 2.0 fallback) GPU Frame Compositor.
 *
 * Powers three studio capabilities with zero CPU busy-spinning:
 * 1. Event-driven 90° Hardware Rotation (unlocks 1:1 native portrait capture on landscape VPUs).
 * 2. CFR Sync Lock (`enforceConstantFrameRate`): paces frames at strict `1_000_000_000L / targetFps`
 *    intervals so desktop video editors (Premiere, DaVinci, Final Cut) never drift A/V sync.
 * 3. GPU Text Clarity (`enableSharpnessBoost`): subtle 5-tap unsharp mask shader tuned for 480 DPI OLED UIs.
 *
 * Uses a single unified monotonic clock (`SystemClock.elapsedRealtimeNanos()`) throughout.
 */
internal class GlSurfaceFramePacer(
    private val codecInputSurface: Surface,
    private val captureWidth: Int,
    private val captureHeight: Int,
    private val encoderWidth: Int,
    private val encoderHeight: Int,
    private val targetFps: Int,
    private val rotationDegrees: Int,
    private val enforceConstantFrameRate: Boolean = false,
    private val enableSharpnessBoost: Boolean = false
) {
    companion object {
        private const val TAG = "OpticRecGlCompositor"
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val EGL_OPENGL_ES3_BIT = 0x0040
        private const val FIRST_FRAME_WAIT_MS = 450L

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTexMatrix * aTexCoord).xy;
            }
        """

        private const val FRAGMENT_SHADER_PASSTHROUGH = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """

        // Subtle 5-tap GPU unsharp mask (strength = 0.28) keeps 480 DPI text crisp without haloing
        private const val FRAGMENT_SHADER_SHARP = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            uniform vec2 uTexelSize;
            void main() {
                vec4 c = texture2D(sTexture, vTexCoord);
                vec4 n = texture2D(sTexture, vTexCoord + vec2(0.0, uTexelSize.y));
                vec4 s = texture2D(sTexture, vTexCoord - vec2(0.0, uTexelSize.y));
                vec4 e = texture2D(sTexture, vTexCoord + vec2(uTexelSize.x, 0.0));
                vec4 w = texture2D(sTexture, vTexCoord - vec2(uTexelSize.x, 0.0));
                vec4 blur = (n + s + e + w) * 0.25;
                vec3 sharp = clamp(c.rgb + (c.rgb - blur.rgb) * 0.28, 0.0, 1.0);
                gl_FragColor = vec4(sharp, c.a);
            }
        """

        private val FULL_QUAD = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f
        )

        private val TEX_COORDS_0 = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )

        // Rotates portrait input 90° CCW into landscape encoder buffer; MP4 orientationHint=90 restores upright playback
        private val TEX_COORDS_90 = floatArrayOf(
            1f, 0f,
            1f, 1f,
            0f, 0f,
            0f, 1f
        )
    }

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val frameLock = ReentrantLock()
    private val frameSignal = frameLock.newCondition()
    private var frameAvailable = false

    private var callbackThread: HandlerThread? = null
    private var renderThread: Thread? = null

    @Volatile
    private var virtualDisplaySurface: Surface? = null

    @Volatile
    var isGlEs3Active: Boolean = false
        private set

    fun start(): Surface {
        check(running.compareAndSet(false, true)) { "GlSurfaceFramePacer already started" }

        val readyLatch = CountDownLatch(1)
        val initError = AtomicReference<Throwable?>(null)

        val cbThread = HandlerThread("OpticRec-GlFrameCb", Process.THREAD_PRIORITY_DISPLAY).apply {
            start()
        }
        callbackThread = cbThread
        val cbHandler = Handler(cbThread.looper)

        renderThread = thread(name = "OpticRec-GlCompositor") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
            var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
            var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
            var surfaceTexture: SurfaceTexture? = null
            var inputSurface: Surface? = null
            var textureId = 0
            var programId = 0

            try {
                val eglState = initEgl(codecInputSurface)
                eglDisplay = eglState.first
                eglContext = eglState.second
                eglSurface = eglState.third

                val useNearest =
                    (captureWidth == encoderWidth && captureHeight == encoderHeight) ||
                        (captureWidth == encoderHeight && captureHeight == encoderWidth)
                textureId = createExternalOesTexture(useNearest = useNearest && !enableSharpnessBoost)

                val fragSrc = if (enableSharpnessBoost) FRAGMENT_SHADER_SHARP else FRAGMENT_SHADER_PASSTHROUGH
                programId = buildProgram(VERTEX_SHADER, fragSrc)

                val st = SurfaceTexture(textureId).apply {
                    setDefaultBufferSize(captureWidth, captureHeight)
                    setOnFrameAvailableListener({
                        frameLock.withLock {
                            frameAvailable = true
                            frameSignal.signalAll()
                        }
                    }, cbHandler)
                }
                surfaceTexture = st
                val surf = Surface(st)
                inputSurface = surf
                virtualDisplaySurface = surf
                readyLatch.countDown()

                runRenderLoop(
                    eglDisplay = eglDisplay,
                    eglSurface = eglSurface,
                    surfaceTexture = st,
                    textureId = textureId,
                    programId = programId
                )
            } catch (t: Throwable) {
                Log.e(TAG, "GL compositor error", t)
                initError.set(t)
                readyLatch.countDown()
            } finally {
                runCatching { inputSurface?.release() }
                runCatching { surfaceTexture?.release() }
                if (programId != 0) runCatching { GLES20.glDeleteProgram(programId) }
                if (textureId != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(textureId), 0) }
                releaseEgl(eglDisplay, eglContext, eglSurface)
                virtualDisplaySurface = null
            }
        }

        if (!readyLatch.await(3_000L, TimeUnit.MILLISECONDS)) {
            stopAndRelease()
            throw IllegalStateException("Timed out initializing GLES compositor")
        }
        initError.get()?.let { err ->
            stopAndRelease()
            throw IllegalStateException("GLES compositor failed: ${err.message}", err)
        }
        return virtualDisplaySurface ?: throw IllegalStateException("GLES input surface missing")
    }

    fun setPaused(isPaused: Boolean) {
        paused.set(isPaused)
        frameLock.withLock { frameSignal.signalAll() }
    }

    fun stopAndRelease() {
        running.set(false)
        paused.set(false)
        frameLock.withLock { frameSignal.signalAll() }
        runCatching { renderThread?.join(2_000L) }
        renderThread = null
        runCatching { callbackThread?.quitSafely() }
        callbackThread = null
    }

    private fun runRenderLoop(
        eglDisplay: EGLDisplay,
        eglSurface: EGLSurface,
        surfaceTexture: SurfaceTexture,
        textureId: Int,
        programId: Int
    ) {
        val posHandle = GLES20.glGetAttribLocation(programId, "aPosition")
        val texHandle = GLES20.glGetAttribLocation(programId, "aTexCoord")
        val texMatrixHandle = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        val texelSizeHandle = if (enableSharpnessBoost) {
            GLES20.glGetUniformLocation(programId, "uTexelSize")
        } else {
            -1
        }

        val vertexBuf = toFloatBuffer(FULL_QUAD)
        val texBuf = toFloatBuffer(if (rotationDegrees == 90) TEX_COORDS_90 else TEX_COORDS_0)
        val stMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

        val safeFps = targetFps.coerceIn(30, 120)
        val frameIntervalNs = 1_000_000_000L / safeFps.toLong()
        val minIntervalNs = if (enforceConstantFrameRate) {
            frameIntervalNs
        } else {
            (frameIntervalNs * 88L) / 100L
        }
        val idleKeepaliveNs = if (enforceConstantFrameRate) frameIntervalNs else 250_000_000L

        GLES20.glViewport(0, 0, encoderWidth, encoderHeight)

        var hasReceivedFirstFrame = false
        var wasPaused = false
        var pauseStartedNs = 0L
        var totalPausedNs = 0L
        var firstDrawRealNs = 0L
        var lastEncodedPtsNs = -1L
        var lastDrawRealNs = 0L
        var cfrFrameIndex = 0L

        // Wait briefly for the first VirtualDisplay frame before presenting
        val firstDeadlineNs = SystemClock.elapsedRealtimeNanos() + FIRST_FRAME_WAIT_MS * 1_000_000L
        frameLock.withLock {
            while (running.get() && !frameAvailable) {
                val remain = firstDeadlineNs - SystemClock.elapsedRealtimeNanos()
                if (remain <= 0L) break
                runCatching { frameSignal.awaitNanos(remain) }
            }
        }

        while (running.get()) {
            if (paused.get()) {
                if (!wasPaused) {
                    wasPaused = true
                    pauseStartedNs = SystemClock.elapsedRealtimeNanos()
                }
                var pending = false
                frameLock.withLock {
                    if (frameAvailable) {
                        frameAvailable = false
                        pending = true
                    } else if (running.get() && paused.get()) {
                        runCatching { frameSignal.await(80L, TimeUnit.MILLISECONDS) }
                    }
                }
                if (pending) {
                    runCatching { surfaceTexture.updateTexImage() }
                }
                continue
            }

            if (wasPaused) {
                wasPaused = false
                if (pauseStartedNs > 0L) {
                    totalPausedNs += (SystemClock.elapsedRealtimeNanos() - pauseStartedNs).coerceAtLeast(0L)
                    pauseStartedNs = 0L
                }
                lastDrawRealNs = 0L
            }

            // Pure Condition wait — ZERO CPU busy-spinning
            var gotFreshFrame = false
            frameLock.withLock {
                if (!frameAvailable && running.get() && !paused.get()) {
                    val waitNs = if (hasReceivedFirstFrame && lastDrawRealNs > 0L) {
                        val nextTargetRealNs = if (enforceConstantFrameRate) {
                            firstDrawRealNs + totalPausedNs + cfrFrameIndex * frameIntervalNs
                        } else {
                            lastDrawRealNs + idleKeepaliveNs
                        }
                        (nextTargetRealNs - SystemClock.elapsedRealtimeNanos()).coerceIn(1_000_000L, idleKeepaliveNs)
                    } else {
                        idleKeepaliveNs
                    }
                    runCatching { frameSignal.awaitNanos(waitNs) }
                }
                if (frameAvailable) {
                    frameAvailable = false
                    gotFreshFrame = true
                }
            }

            if (!running.get() || paused.get()) continue

            val nowRealNs = SystemClock.elapsedRealtimeNanos()

            if (gotFreshFrame) {
                runCatching {
                    surfaceTexture.updateTexImage()
                    surfaceTexture.getTransformMatrix(stMatrix)
                    hasReceivedFirstFrame = true
                }
            }

            if (!hasReceivedFirstFrame) continue

            // Throttle excess bursts beyond target FPS without busy-spinning
            if (lastDrawRealNs > 0L && !enforceConstantFrameRate) {
                val sinceLast = nowRealNs - lastDrawRealNs
                if (sinceLast < minIntervalNs) {
                    val sleepNs = (minIntervalNs - sinceLast).coerceAtMost(frameIntervalNs)
                    frameLock.withLock {
                        if (running.get() && !paused.get()) {
                            runCatching { frameSignal.awaitNanos(sleepNs) }
                        }
                    }
                    if (!running.get() || paused.get()) continue
                }
            }

            val drawRealNs = SystemClock.elapsedRealtimeNanos()
            if (firstDrawRealNs == 0L) {
                firstDrawRealNs = drawRealNs
            }

            val targetPtsNs = if (enforceConstantFrameRate) {
                val pts = cfrFrameIndex * frameIntervalNs
                cfrFrameIndex++
                pts
            } else {
                val rawPts = (drawRealNs - firstDrawRealNs - totalPausedNs).coerceAtLeast(0L)
                if (lastEncodedPtsNs >= 0L && rawPts <= lastEncodedPtsNs) {
                    lastEncodedPtsNs + 1_000_000L
                } else {
                    rawPts
                }
            }

            drawFrame(
                programId = programId,
                posHandle = posHandle,
                texHandle = texHandle,
                texMatrixHandle = texMatrixHandle,
                texelSizeHandle = texelSizeHandle,
                textureId = textureId,
                vertexBuf = vertexBuf,
                texBuf = texBuf,
                stMatrix = stMatrix
            )

            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, targetPtsNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            lastEncodedPtsNs = targetPtsNs
            lastDrawRealNs = drawRealNs
        }
    }

    private fun drawFrame(
        programId: Int,
        posHandle: Int,
        texHandle: Int,
        texMatrixHandle: Int,
        texelSizeHandle: Int,
        textureId: Int,
        vertexBuf: FloatBuffer,
        texBuf: FloatBuffer,
        stMatrix: FloatArray
    ) {
        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

        GLES20.glUniformMatrix4fv(texMatrixHandle, 1, false, stMatrix, 0)
        if (texelSizeHandle >= 0) {
            GLES20.glUniform2f(texelSizeHandle, 1.0f / captureWidth.coerceAtLeast(1), 1.0f / captureHeight.coerceAtLeast(1))
        }

        GLES20.glEnableVertexAttribArray(posHandle)
        GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)
        GLES20.glEnableVertexAttribArray(texHandle)
        GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, 0, texBuf)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(posHandle)
        GLES20.glDisableVertexAttribArray(texHandle)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    private fun initEgl(surface: Surface): Triple<EGLDisplay, EGLContext, EGLSurface> {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "Unable to get EGL14 display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "Unable to initialize EGL14" }

        // Prefer OpenGL ES 3.0; seamlessly fall back to ES 2.0 if unsupported
        val es3Config = chooseEglConfig(display, EGL_OPENGL_ES3_BIT)
        val config: EGLConfig
        val context: EGLContext
        if (es3Config != null) {
            val es3Ctx = EGL14.eglCreateContext(
                display, es3Config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0
            )
            if (es3Ctx != null && es3Ctx != EGL14.EGL_NO_CONTEXT) {
                config = es3Config
                context = es3Ctx
                isGlEs3Active = true
            } else {
                val es2Cfg = chooseEglConfig(display, EGL14.EGL_OPENGL_ES2_BIT)
                    ?: throw IllegalStateException("No matching EGL config")
                config = es2Cfg
                context = EGL14.eglCreateContext(
                    display, config, EGL14.EGL_NO_CONTEXT,
                    intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
                )
                isGlEs3Active = false
            }
        } else {
            config = chooseEglConfig(display, EGL14.EGL_OPENGL_ES2_BIT)
                ?: throw IllegalStateException("No matching EGL config")
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            isGlEs3Active = false
        }

        check(context != EGL14.EGL_NO_CONTEXT) { "Failed to create EGLContext" }
        val eglSurface = EGL14.eglCreateWindowSurface(
            display, config, surface, intArrayOf(EGL14.EGL_NONE), 0
        )
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "Failed to create EGLWindowSurface" }
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }
        return Triple(display, context, eglSurface)
    }

    private fun chooseEglConfig(display: EGLDisplay, renderableBit: Int): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, renderableBit,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        return if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            configs[0]
        } else {
            null
        }
    }

    private fun releaseEgl(display: EGLDisplay, context: EGLContext, surface: EGLSurface) {
        if (display != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            if (surface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(display, surface) }
            if (context != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(display, context) }
            runCatching { EGL14.eglTerminate(display) }
        }
    }

    private fun createExternalOesTexture(useNearest: Boolean): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val id = ids[0]
        val filter = if (useNearest) GLES20.GL_NEAREST else GLES20.GL_LINEAR
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, filter)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, filter)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        return id
    }

    private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        check(linkStatus[0] == GLES20.GL_TRUE) { "GLES program link failed: ${GLES20.glGetProgramInfoLog(program)}" }
        return program
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] == GLES20.GL_TRUE) { "GLES shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private fun toFloatBuffer(data: FloatArray): FloatBuffer {
        return ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(data)
            .apply { position(0) }
    }
}
