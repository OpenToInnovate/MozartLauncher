package dev.opentoinnovate.mozart.core.render

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import dev.opentoinnovate.mozart.core.motion.FrameScheduler
import dev.opentoinnovate.mozart.core.motion.MotionRateListener
import dev.opentoinnovate.mozart.core.motion.VSyncDriver
import dev.opentoinnovate.mozart.core.state.MotionTelemetry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Dedicated GLES 3.0 + EGL14 renderer running on a display-priority thread.
 *
 * Crash-hardened for Android 10-15:
 * - Uses EGL_OPENGL_ES2_BIT in eglChooseConfig (widely supported across Mali/Adreno/PowerVR)
 *   while requesting EGL_CONTEXT_CLIENT_VERSION = 3, with safe RGBA->RGB config fallback.
 * - Synchronously tears down the EGLSurface in [onSurfaceDestroyed] before returning to BLAST.
 * - Catches any EGL/GL failure and forwards it to [onRenderError] rather than killing the process.
 */
class EglSurfaceRenderer(
    private val sceneCallbacks: SceneCallbacks,
    private val onRenderError: (Throwable) -> Unit = {}
) {
    interface SceneCallbacks {
        fun onGlCreated(atlas: GpuTextureAtlas, batch: RenderBatch)
        fun onViewportChanged(width: Int, height: Int)
        fun onDrawScene(dtSeconds: Float, atlas: GpuTextureAtlas, batch: RenderBatch, telemetry: MotionTelemetry): Boolean
        fun onGlDestroyed()
    }

    private val renderThread = HandlerThread("MozartRenderThread", Process.THREAD_PRIORITY_DISPLAY).apply {
        start()
    }
    private val renderHandler = Handler(renderThread.looper)

    @Volatile
    var targetRefreshHz: Float = 60f
        private set

    @Volatile
    private var released = false

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglConfig: EGLConfig? = null

    private var currentSurface: Surface? = null
    private var viewportWidth = 0
    private var viewportHeight = 0

    val atlas = GpuTextureAtlas()
    private val batch = RenderBatch()

    private var choreographer: Choreographer? = null
    private var activeFrameCallback: Choreographer.FrameCallback? = null

    private val vsyncDriver = object : VSyncDriver {
        override fun postFrame(callback: (Long) -> Unit) {
            if (released) return
            val ch = choreographer ?: Choreographer.getInstance().also { choreographer = it }
            val fc = Choreographer.FrameCallback { frameTimeNanos ->
                activeFrameCallback = null
                callback(frameTimeNanos)
            }
            activeFrameCallback = fc
            ch.postFrameCallback(fc)
        }

        override fun cancel() {
            val ch = choreographer ?: return
            activeFrameCallback?.let { ch.removeFrameCallback(it) }
            activeFrameCallback = null
        }
    }

    private val motionRateListener = MotionRateListener { isMoving ->
        applySurfaceFrameRate(isMoving)
    }

    private val scheduler = FrameScheduler(
        vsyncDriver = vsyncDriver,
        targetRefreshHzProvider = { targetRefreshHz },
        motionRateListener = motionRateListener
    ) { dtSeconds ->
        drawOneFrame(dtSeconds)
    }

    fun setTargetRefreshRate(hz: Float) {
        targetRefreshHz = hz.coerceIn(30f, 240f)
    }

    fun postToRenderThread(action: () -> Unit) {
        if (released) return
        renderHandler.post {
            if (!released) {
                try {
                    action()
                } catch (t: Throwable) {
                    handleRenderFailure("postToRenderThread", t)
                }
            }
        }
    }

    fun requestFrame() {
        if (released) return
        renderHandler.post {
            if (!released && eglSurface != EGL14.EGL_NO_SURFACE) {
                scheduler.requestFrame()
            }
        }
    }

    fun onSurfaceAvailable(surface: Surface, width: Int, height: Int) {
        if (released) return
        renderHandler.post {
            if (released || !surface.isValid) return@post
            try {
                currentSurface = surface
                viewportWidth = width.coerceAtLeast(1)
                viewportHeight = height.coerceAtLeast(1)
                initEglIfNeeded()
                if (createWindowSurface(surface)) {
                    makeCurrent()
                    GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
                    GLES30.glEnable(GLES30.GL_BLEND)
                    GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                    sceneCallbacks.onViewportChanged(viewportWidth, viewportHeight)
                    scheduler.requestFrame()
                }
            } catch (t: Throwable) {
                handleRenderFailure("onSurfaceAvailable", t)
            }
        }
    }

    fun onSurfaceSizeChanged(width: Int, height: Int) {
        if (released) return
        renderHandler.post {
            if (released) return@post
            try {
                viewportWidth = width.coerceAtLeast(1)
                viewportHeight = height.coerceAtLeast(1)
                if (eglSurface != EGL14.EGL_NO_SURFACE && currentSurface?.isValid == true) {
                    makeCurrent()
                    GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
                    sceneCallbacks.onViewportChanged(viewportWidth, viewportHeight)
                    scheduler.requestFrame()
                }
            } catch (t: Throwable) {
                handleRenderFailure("onSurfaceSizeChanged", t)
            }
        }
    }

    /**
     * Synchronously waits for the render thread to detach and destroy the EGL window surface
     * before Android 13+ BLAST frees the underlying native buffer.
     */
    fun onSurfaceDestroyed() {
        if (released) return
        val latch = CountDownLatch(1)
        val posted = renderHandler.post {
            try {
                scheduler.cancelPending()
                destroyWindowSurface()
                currentSurface = null
            } catch (t: Throwable) {
                Log.w(TAG, "Error during surface teardown", t)
            } finally {
                latch.countDown()
            }
        }
        if (posted) {
            try {
                latch.await(1500L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun release() {
        if (released) return
        released = true
        renderHandler.post {
            try {
                scheduler.cancelPending()
                destroyWindowSurface()
                currentSurface = null
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    makeCurrentNothing()
                    atlas.releaseAll()
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglTerminate(eglDisplay)
                    eglDisplay = EGL14.EGL_NO_DISPLAY
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Error releasing EGL", t)
            } finally {
                renderThread.quitSafely()
            }
        }
    }

    private fun drawOneFrame(dtSeconds: Float): Boolean {
        val surface = currentSurface
        if (released || eglSurface == EGL14.EGL_NO_SURFACE || surface == null || !surface.isValid ||
            viewportWidth <= 0 || viewportHeight <= 0
        ) {
            return false
        }
        return try {
            if (!makeCurrent()) return false
            atlas.flushPendingIcons()
            batch.beginFrame()

            val telemetry = scheduler.telemetry()
            val needsAnother = sceneCallbacks.onDrawScene(dtSeconds, atlas, batch, telemetry)

            // Premultiplied transparent clear so the Android live wallpaper shows cleanly underneath
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

            batch.flush(
                viewportWidth = viewportWidth.toFloat(),
                viewportHeight = viewportHeight.toFloat(),
                iconTextureId = atlas.iconTextureId,
                textTextureId = atlas.textTextureId
            )

            if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                val err = EGL14.eglGetError()
                if (err == EGL14.EGL_BAD_SURFACE || err == EGL14.EGL_CONTEXT_LOST) {
                    Log.w(TAG, "eglSwapBuffers returned 0x${Integer.toHexString(err)}")
                    return false
                }
            }
            needsAnother
        } catch (t: Throwable) {
            handleRenderFailure("drawOneFrame", t)
            false
        }
    }

    private fun applySurfaceFrameRate(isMoving: Boolean) {
        val surface = currentSurface ?: return
        if (!surface.isValid) return
        val desiredHz = if (isMoving) targetRefreshHz else 0f
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surface.setFrameRate(
                    desiredHz,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                @Suppress("DEPRECATION")
                surface.setFrameRate(desiredHz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "setFrameRate skipped", t)
        }
    }

    private fun initEglIfNeeded() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) return

        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            throw IllegalStateException("eglGetDisplay failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
        }
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw IllegalStateException("eglInitialize failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
        }

        // Request EGL_OPENGL_ES2_BIT in config matching (universally advertised across GPUs)
        // and create an OpenGL ES 3.0 context via EGL_CONTEXT_CLIENT_VERSION = 3.
        val chosen = chooseConfig(alphaSize = 8)
            ?: chooseConfig(alphaSize = 0)
            ?: throw IllegalStateException("No matching EGL config (err=0x${Integer.toHexString(EGL14.eglGetError())})")
        eglConfig = chosen

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL14.EGL_NONE
        )
        eglContext = EGL14.eglCreateContext(eglDisplay, chosen, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            throw IllegalStateException("eglCreateContext(ES 3) failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
        }
    }

    private fun chooseConfig(alphaSize: Int): EGLConfig? {
        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, alphaSize,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(16)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, configs.size, numConfigs, 0)) {
            return null
        }
        val count = numConfigs[0].coerceAtMost(configs.size)
        for (i in 0 until count) {
            configs[i]?.let { return it }
        }
        return null
    }

    private fun createWindowSurface(surface: Surface): Boolean {
        destroyWindowSurface()
        if (!surface.isValid) return false
        val config = eglConfig ?: return false
        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, surfaceAttribs, 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            Log.e(TAG, "eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return false
        }
        if (!makeCurrent()) {
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            eglSurface = EGL14.EGL_NO_SURFACE
            return false
        }
        batch.initGl()
        atlas.initGl()
        sceneCallbacks.onGlCreated(atlas, batch)
        return true
    }

    private fun destroyWindowSurface() {
        if (eglSurface != EGL14.EGL_NO_SURFACE) {
            if (makeCurrent()) {
                batch.releaseGl()
                atlas.releaseGl()
                sceneCallbacks.onGlDestroyed()
            }
            makeCurrentNothing()
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            eglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    private fun makeCurrent(): Boolean {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE || eglContext == EGL14.EGL_NO_CONTEXT) {
            return false
        }
        return EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    private fun makeCurrentNothing() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(
                eglDisplay,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT
            )
        }
    }

    private fun handleRenderFailure(where: String, error: Throwable) {
        Log.e(TAG, "Render failure in $where", error)
        scheduler.cancelPending()
        onRenderError(error)
    }

    companion object {
        private const val TAG = "MozartRender"
    }
}
