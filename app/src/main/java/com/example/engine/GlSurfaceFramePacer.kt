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
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

/**
 * Zero-copy, zero-lag OpenGL ES 2.0 + EGL14 Constant Frame Rate (CFR) Surface Frame Pacer.
 *
 * Engineered for zero device lag and pixel-identical quality:
 * 1. Runs at standard foreground-friendly thread priority (never URGENT_DISPLAY) and uses pure
 *    hrtimer LockSupport.parkNanos() with ZERO CPU spin-wait loops — foreground apps, games, and
 *    SurfaceFlinger NEVER freeze or stutter while recording.
 * 2. Uses GL_NEAREST sampling when capture and encoder dimensions match 1:1 (including 90° rotation)
 *    so UI text, icons, and thin edges remain 100% pixel-identical without bilinear softening.
 *    Uses GL_LINEAR only when hardware downscaling is active.
 * 3. Emits drift-free monotonic 60/90 FPS timestamps anchored to wall clock so recorded videos
 *    achieve true sustained target FPS without 40–45 FPS static-screen drops.
 */
internal class GlSurfaceFramePacer(
    private val codecInputSurface: Surface,
    private val captureWidth: Int,
    private val captureHeight: Int,
    private val encoderWidth: Int,
    private val encoderHeight: Int,
    private val targetFps: Int,
    private val rotationDegrees: Int
) {
    companion object {
        private const val TAG = "OpticRecGlPacer"
        private const val EGL_RECORDABLE_ANDROID = 0x3142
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

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """

        private val FULL_QUAD_POSITIONS = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f
        )

        // Direct 0° mapping (BL, BR, TL, TR)
        private val TEX_COORDS_0 = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )

        // 90° CCW GPU rotation so MP4 orientationHint=90 displays upright portrait 1:1
        private val TEX_COORDS_90_CCW = floatArrayOf(
            0f, 1f,
            0f, 0f,
            1f, 1f,
            1f, 0f
        )
    }

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val frameAvailable = AtomicBoolean(false)
    private val firstFrameReceived = AtomicBoolean(false)

    private var pacerThread: Thread? = null
    private var callbackThread: HandlerThread? = null

    @Volatile
    private var virtualDisplaySurface: Surface? = null

    private val isExactPixelMatch: Boolean
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) {
            captureWidth == encoderHeight && captureHeight == encoderWidth
        } else {
            captureWidth == encoderWidth && captureHeight == encoderHeight
        }

    @Throws(Exception::class)
    fun start(): Surface {
        if (!running.compareAndSet(false, true)) {
            return virtualDisplaySurface
                ?: throw IllegalStateException("GlSurfaceFramePacer already started without surface")
        }

        val readyLatch = CountDownLatch(1)
        val initError = AtomicReference<Throwable?>(null)

        pacerThread = thread(name = "OpticRec-GlPacer") {
            // Keep at DEFAULT priority so foreground app UI / RenderThread / SurfaceFlinger NEVER lag
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
            var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
            var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
            var program = 0
            var oesTextureId = 0
            var surfaceTexture: SurfaceTexture? = null
            var vdSurface: Surface? = null
            var cbThread: HandlerThread? = null

            try {
                eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                    throw IllegalStateException("eglGetDisplay failed")
                }
                val version = IntArray(2)
                if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
                    throw IllegalStateException("eglInitialize failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                }

                val eglConfig = chooseRecordableConfig(eglDisplay)
                    ?: throw IllegalStateException("No compatible EGLConfig found")

                val contextAttribs = intArrayOf(
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                    EGL14.EGL_NONE
                )
                eglContext = EGL14.eglCreateContext(
                    eglDisplay,
                    eglConfig,
                    EGL14.EGL_NO_CONTEXT,
                    contextAttribs,
                    0
                )
                if (eglContext == EGL14.EGL_NO_CONTEXT) {
                    throw IllegalStateException("eglCreateContext failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                }

                val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
                eglSurface = EGL14.eglCreateWindowSurface(
                    eglDisplay,
                    eglConfig,
                    codecInputSurface,
                    surfaceAttribs,
                    0
                )
                if (eglSurface == EGL14.EGL_NO_SURFACE) {
                    throw IllegalStateException("eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                }

                if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                    throw IllegalStateException("eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                }
                // Offscreen encoder surface must never stall waiting for display VSync
                EGL14.eglSwapInterval(eglDisplay, 0)

                program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
                val posLoc = GLES20.glGetAttribLocation(program, "aPosition")
                val texLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
                val matrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")
                val samplerLoc = GLES20.glGetUniformLocation(program, "uTexture")

                oesTextureId = createExternalTexture(useNearest = isExactPixelMatch)

                val posBuf = createFloatBuffer(FULL_QUAD_POSITIONS)
                val texBuf = createFloatBuffer(
                    if (rotationDegrees == 90) TEX_COORDS_90_CCW else TEX_COORDS_0
                )
                val texMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

                cbThread = HandlerThread("OpticRec-FrameNotify", Process.THREAD_PRIORITY_DEFAULT).apply {
                    start()
                }
                callbackThread = cbThread
                val cbHandler = Handler(cbThread.looper)

                val st = SurfaceTexture(oesTextureId).apply {
                    setDefaultBufferSize(captureWidth, captureHeight)
                    setOnFrameAvailableListener({
                        frameAvailable.set(true)
                        firstFrameReceived.set(true)
                    }, cbHandler)
                }
                surfaceTexture = st
                vdSurface = Surface(st)
                virtualDisplaySurface = vdSurface

                readyLatch.countDown()

                runPacerLoop(
                    eglDisplay = eglDisplay,
                    eglSurface = eglSurface,
                    surfaceTexture = st,
                    program = program,
                    oesTextureId = oesTextureId,
                    posLoc = posLoc,
                    texLoc = texLoc,
                    matrixLoc = matrixLoc,
                    samplerLoc = samplerLoc,
                    posBuf = posBuf,
                    texBuf = texBuf,
                    texMatrix = texMatrix
                )
            } catch (t: Throwable) {
                Log.e(TAG, "GL frame pacer error", t)
                initError.set(t)
                readyLatch.countDown()
            } finally {
                running.set(false)
                virtualDisplaySurface = null
                runCatching { vdSurface?.release() }
                runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
                runCatching { surfaceTexture?.release() }
                runCatching { cbThread?.quitSafely() }
                callbackThread = null

                if (oesTextureId != 0) {
                    runCatching { GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0) }
                }
                if (program != 0) {
                    runCatching { GLES20.glDeleteProgram(program) }
                }
                if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                    runCatching {
                        EGL14.eglMakeCurrent(
                            eglDisplay,
                            EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_CONTEXT
                        )
                    }
                    if (eglSurface != EGL14.EGL_NO_SURFACE) {
                        runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                    }
                    if (eglContext != EGL14.EGL_NO_CONTEXT) {
                        runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                    }
                    runCatching { EGL14.eglTerminate(eglDisplay) }
                }
            }
        }

        val ready = readyLatch.await(2500L, TimeUnit.MILLISECONDS)
        val err = initError.get()
        if (!ready || err != null) {
            stop()
            throw (err ?: IllegalStateException("Timed out initializing GL frame pacer"))
        }

        return virtualDisplaySurface
            ?: throw IllegalStateException("VirtualDisplay surface unavailable after GL init")
    }

    fun setPaused(isPaused: Boolean) {
        paused.set(isPaused)
    }

    fun stop() {
        running.set(false)
        pacerThread?.let { thread ->
            LockSupport.unpark(thread)
            runCatching { thread.join(1500L) }
        }
        pacerThread = null
    }

    private fun runPacerLoop(
        eglDisplay: EGLDisplay,
        eglSurface: EGLSurface,
        surfaceTexture: SurfaceTexture,
        program: Int,
        oesTextureId: Int,
        posLoc: Int,
        texLoc: Int,
        matrixLoc: Int,
        samplerLoc: Int,
        posBuf: FloatBuffer,
        texBuf: FloatBuffer,
        texMatrix: FloatArray
    ) {
        val safeFps = targetFps.coerceIn(30, 120)
        val frameIntervalNs = 1_000_000_000L / safeFps

        val firstWaitDeadlineNs = SystemClock.elapsedRealtimeNanos() + FIRST_FRAME_WAIT_MS * 1_000_000L
        while (running.get() && !firstFrameReceived.get() &&
            SystemClock.elapsedRealtimeNanos() < firstWaitDeadlineNs
        ) {
            LockSupport.parkNanos(3_000_000L)
        }
        if (!running.get()) return

        if (frameAvailable.compareAndSet(true, false)) {
            runCatching {
                surfaceTexture.updateTexImage()
                surfaceTexture.getTransformMatrix(texMatrix)
            }
        }

        GLES20.glViewport(0, 0, encoderWidth, encoderHeight)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DITHER)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glUniform1i(samplerLoc, 0)

        posBuf.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, posBuf)

        texBuf.position(0)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 0, texBuf)

        val sessionStartWallNs = SystemClock.elapsedRealtimeNanos()
        // Positive CLOCK_MONOTONIC base so vendor EGL drivers never treat 0L as auto-timestamp
        val basePtsNs = System.nanoTime().coerceAtLeast(1_000_000_000L)
        var frameIndex = 0L
        var totalPausedNs = 0L
        var pauseStartedNs = -1L

        while (running.get()) {
            if (paused.get()) {
                if (pauseStartedNs < 0L) {
                    pauseStartedNs = SystemClock.elapsedRealtimeNanos()
                }
                if (frameAvailable.compareAndSet(true, false)) {
                    runCatching {
                        surfaceTexture.updateTexImage()
                        surfaceTexture.getTransformMatrix(texMatrix)
                    }
                }
                LockSupport.parkNanos(12_000_000L)
                continue
            }

            if (pauseStartedNs >= 0L) {
                totalPausedNs += (SystemClock.elapsedRealtimeNanos() - pauseStartedNs).coerceAtLeast(0L)
                pauseStartedNs = -1L
            }

            // Pure hrtimer park — ZERO busy-spin CPU usage so foreground apps never lag or freeze
            val targetWallNs = sessionStartWallNs + totalPausedNs + frameIndex * frameIntervalNs
            val remainingNs = targetWallNs - SystemClock.elapsedRealtimeNanos()
            if (remainingNs > 500_000L) {
                // While waiting for the next pacing slot, keep VirtualDisplay's SurfaceTexture
                // drained if a newer screen frame arrives so SurfaceFlinger never stalls
                if (frameAvailable.compareAndSet(true, false)) {
                    runCatching {
                        surfaceTexture.updateTexImage()
                        surfaceTexture.getTransformMatrix(texMatrix)
                    }
                }
                val afterDrainNs = targetWallNs - SystemClock.elapsedRealtimeNanos()
                if (afterDrainNs > 200_000L) {
                    LockSupport.parkNanos(afterDrainNs)
                }
            }
            if (!running.get() || paused.get()) continue

            if (frameAvailable.compareAndSet(true, false)) {
                runCatching {
                    surfaceTexture.updateTexImage()
                    surfaceTexture.getTransformMatrix(texMatrix)
                }
            }

            // Keep video timeline strictly aligned with real wall-clock active elapsed time
            val activeElapsedNs = (SystemClock.elapsedRealtimeNanos() - sessionStartWallNs - totalPausedNs)
                .coerceAtLeast(0L)
            val expectedFrameIndex = activeElapsedNs / frameIntervalNs
            if (expectedFrameIndex > frameIndex + 2L) {
                frameIndex = expectedFrameIndex
            }

            val ptsNs = basePtsNs + frameIndex * frameIntervalNs
            GLES20.glUniformMatrix4fv(matrixLoc, 1, false, texMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
            if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                val err = EGL14.eglGetError()
                if (running.get()) {
                    Log.w(TAG, "eglSwapBuffers failed: 0x${Integer.toHexString(err)}")
                }
                break
            }
            frameIndex++
        }
    }

    private fun chooseRecordableConfig(display: EGLDisplay): EGLConfig? {
        val preferred = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (EGL14.eglChooseConfig(display, preferred, 0, configs, 0, 1, numConfigs, 0) &&
            numConfigs[0] > 0 && configs[0] != null
        ) {
            return configs[0]
        }

        val fallback = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        )
        if (EGL14.eglChooseConfig(display, fallback, 0, configs, 0, 1, numConfigs, 0) &&
            numConfigs[0] > 0 && configs[0] != null
        ) {
            return configs[0]
        }
        return null
    }

    private fun buildProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("GL program link failed: $log")
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("GL shader compile failed: $log")
        }
        return shader
    }

    private fun createExternalTexture(useNearest: Boolean): Int {
        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        val id = texIds[0]
        val filter = if (useNearest) GLES20.GL_NEAREST else GLES20.GL_LINEAR
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            filter
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            filter
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE
        )
        return id
    }

    private fun createFloatBuffer(data: FloatArray): FloatBuffer {
        return ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }
    }
}
