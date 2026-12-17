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
import android.view.Choreographer
import android.view.Surface
import dev.opentoinnovate.mozart.core.motion.FrameScheduler
import dev.opentoinnovate.mozart.core.motion.MotionRateListener
import dev.opentoinnovate.mozart.core.motion.VSyncDriver
import dev.opentoinnovate.mozart.core.state.MotionTelemetry

/**
 * Dedicated GLES 3.0 + EGL14 renderer running on a display-priority thread.
 *
 * Implements strict demand-driven rendering:
 * - Posts Choreographer VSync callbacks only when requested or while animations are active.
 * - Drops immediately to 0 FPS (0 VSync wakeups, Surface.setFrameRate(0f)) when settled.
 */
class EglSurfaceRenderer(
    private val sceneCallbacks: SceneCallbacks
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
        renderHandler.post(action)
    }

    fun requestFrame() {
        renderHandler.post {
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                scheduler.requestFrame()
            }
        }
    }

    fun onSurfaceAvailable(surface: Surface, width: Int, height: Int) {
        renderHandler.post {
            currentSurface = surface
            viewportWidth = width
            viewportHeight = height
            initEglIfNeeded()
            createWindowSurface(surface)
            makeCurrent()
            GLES30.glViewport(0, 0, width, height)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            sceneCallbacks.onViewportChanged(width, height)
            scheduler.requestFrame()
        }
    }

    fun onSurfaceSizeChanged(width: Int, height: Int) {
        renderHandler.post {
            viewportWidth = width
            viewportHeight = height
            if (eglSurface != EGL14.EGL_NO_SURFACE) {
                makeCurrent()
                GLES30.glViewport(0, 0, width, height)
                sceneCallbacks.onViewportChanged(width, height)
                scheduler.requestFrame()
            }
        }
    }

    fun onSurfaceDestroyed() {
        renderHandler.post {
            scheduler.cancelPending()
            destroyWindowSurface()
            currentSurface = null
        }
    }

    fun release() {
        renderHandler.post {
            scheduler.cancelPending()
            destroyWindowSurface()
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
            renderThread.quitSafely()
        }
    }

    private fun drawOneFrame(dtSeconds: Float): Boolean {
        if (eglSurface == EGL14.EGL_NO_SURFACE || viewportWidth <= 0 || viewportHeight <= 0) {
            return false
        }
        makeCurrent()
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

        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        return needsAnother
    }

    private fun applySurfaceFrameRate(isMoving: Boolean) {
        val surface = currentSurface ?: return
        if (!surface.isValid) return
        val desiredHz = if (isMoving) targetRefreshHz else 0f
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
    }

    private fun initEglIfNeeded() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) return

        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
        val chosen = configs[0] ?: throw IllegalStateException("No matching EGL ES 3.0 config")
        eglConfig = chosen

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL14.EGL_NONE
        )
        eglContext = EGL14.eglCreateContext(eglDisplay, chosen, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            throw IllegalStateException("Failed to create EGL ES 3.0 context")
        }
    }

    private fun createWindowSurface(surface: Surface) {
        destroyWindowSurface()
        val config = eglConfig ?: return
        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, surfaceAttribs, 0)
        makeCurrent()
        batch.initGl()
        atlas.initGl()
        sceneCallbacks.onGlCreated(atlas, batch)
    }

    private fun destroyWindowSurface() {
        if (eglSurface != EGL14.EGL_NO_SURFACE) {
            makeCurrent()
            batch.releaseGl()
            atlas.releaseGl()
            sceneCallbacks.onGlDestroyed()
            makeCurrentNothing()
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            eglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    private fun makeCurrent() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        }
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
}
