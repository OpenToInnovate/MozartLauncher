package dev.opentoinnovate.mozart.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.VelocityTracker
import android.view.ViewConfiguration
import dev.opentoinnovate.mozart.core.layout.LayoutEngine
import dev.opentoinnovate.mozart.core.render.EglSurfaceRenderer
import dev.opentoinnovate.mozart.core.render.MozartGpuScene
import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.NotificationItem
import kotlin.math.abs

@SuppressLint("ViewConstructor")
class MozartSurfaceView(
    context: Context,
    private val scene: MozartGpuScene,
    private val renderer: EglSurfaceRenderer,
    private val callbacks: Callbacks
) : SurfaceView(context), SurfaceHolder.Callback {

    interface Callbacks {
        fun onLaunchApp(app: AppEntry)
        fun onFocusSearch()
        fun onClearSearch()
        fun onRequestNotificationAccess()
        fun onOpenNotification(item: NotificationItem)
        fun onUnlockRequested()
    }

    private enum class GestureMode {
        NONE,
        UNLOCK_DRAG,
        LIST_SCROLL,
        NOTIF_SWIPE,
        SCRUB
    }

    private val layout = LayoutEngine()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()

    private var velocityTracker: VelocityTracker? = null
    private var gestureMode = GestureMode.NONE
    private var downTarget: LayoutEngine.HitTarget = LayoutEngine.HitTarget.None
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var hasMoved = false
    private var longPressTriggered = false

    private val longPressRunnable = Runnable {
        if (!hasMoved && downTarget is LayoutEngine.HitTarget.LockClock) {
            longPressTriggered = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            renderer.postToRenderThread {
                scene.toggleDiagnostics()
            }
            renderer.requestFrame()
        }
    }

    init {
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        renderer.onSurfaceAvailable(holder.surface, width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        renderer.onSurfaceSizeChanged(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        renderer.onSurfaceDestroyed()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val snapshot = scene.latestHitTestInput ?: return true
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                downX = x
                downY = y
                lastX = x
                lastY = y
                hasMoved = false
                longPressTriggered = false
                gestureMode = GestureMode.NONE
                downTarget = layout.hitTest(snapshot, x, y)

                when (val t = downTarget) {
                    is LayoutEngine.HitTarget.AppRow -> {
                        renderer.postToRenderThread { scene.setPressedApp(t.app.id) }
                        renderer.requestFrame()
                    }
                    is LayoutEngine.HitTarget.ScrubberLetter -> {
                        gestureMode = GestureMode.SCRUB
                        hasMoved = true
                        renderer.postToRenderThread { scene.scrubTo(t.letter, t.targetScrollPx) }
                        renderer.requestFrame()
                    }
                    is LayoutEngine.HitTarget.LockClock -> {
                        postDelayed(longPressRunnable, longPressTimeout)
                    }
                    else -> Unit
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = x - downX
                val dy = y - downY
                val stepY = y - lastY
                lastX = x
                lastY = y

                if (gestureMode == GestureMode.SCRUB) {
                    val scrubHit = layout.hitTest(snapshot, width - 8f, y)
                    if (scrubHit is LayoutEngine.HitTarget.ScrubberLetter) {
                        renderer.postToRenderThread {
                            scene.scrubTo(scrubHit.letter, scrubHit.targetScrollPx)
                        }
                        renderer.requestFrame()
                    }
                    return true
                }

                if (!hasMoved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    hasMoved = true
                    removeCallbacks(longPressRunnable)
                    renderer.postToRenderThread { scene.setPressedApp(null) }

                    if (snapshot.unlockProgress < 0.5f) {
                        val t = downTarget
                        if (t is LayoutEngine.HitTarget.NotificationCard && abs(dx) > abs(dy) * 1.15f) {
                            gestureMode = GestureMode.NOTIF_SWIPE
                            renderer.postToRenderThread { scene.beginNotifDrag(t.item.key) }
                        } else {
                            gestureMode = GestureMode.UNLOCK_DRAG
                            renderer.postToRenderThread { scene.beginUnlockDrag() }
                        }
                    } else {
                        gestureMode = GestureMode.LIST_SCROLL
                        renderer.postToRenderThread { scene.beginScrollDrag() }
                    }
                }

                when (gestureMode) {
                    GestureMode.UNLOCK_DRAG -> {
                        val dragSpan = (height * 0.45f).coerceAtLeast(240f)
                        val delta = -stepY / dragSpan
                        renderer.postToRenderThread { scene.dragUnlockBy(delta) }
                        renderer.requestFrame()
                    }
                    GestureMode.LIST_SCROLL -> {
                        renderer.postToRenderThread { scene.dragScrollBy(-stepY) }
                        renderer.requestFrame()
                    }
                    GestureMode.NOTIF_SWIPE -> {
                        val t = downTarget as? LayoutEngine.HitTarget.NotificationCard
                        if (t != null) {
                            renderer.postToRenderThread { scene.dragNotif(t.item.key, dx) }
                            renderer.requestFrame()
                        }
                    }
                    else -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                val tracker = velocityTracker
                tracker?.addMovement(event)
                tracker?.computeCurrentVelocity(1000)
                val vx = tracker?.xVelocity ?: 0f
                val vy = tracker?.yVelocity ?: 0f
                tracker?.recycle()
                velocityTracker = null

                val isCancel = event.actionMasked == MotionEvent.ACTION_CANCEL
                when (gestureMode) {
                    GestureMode.SCRUB -> {
                        renderer.postToRenderThread { scene.scrubTo(null, 0f) }
                        renderer.requestFrame()
                    }
                    GestureMode.UNLOCK_DRAG -> {
                        val dragSpan = (height * 0.45f).coerceAtLeast(240f)
                        val velNorm = -vy / dragSpan
                        val currentProgress = scene.latestHitTestInput?.unlockProgress ?: snapshot.unlockProgress
                        val shouldUnlock = !isCancel && (currentProgress > 0.28f || vy < -750f)
                        renderer.postToRenderThread { scene.animateUnlock(shouldUnlock, velNorm) }
                        renderer.requestFrame()
                        if (shouldUnlock) {
                            callbacks.onUnlockRequested()
                        }
                    }
                    GestureMode.LIST_SCROLL -> {
                        renderer.postToRenderThread { scene.flingScroll(-vy) }
                        renderer.requestFrame()
                    }
                    GestureMode.NOTIF_SWIPE -> {
                        val t = downTarget as? LayoutEngine.HitTarget.NotificationCard
                        if (t != null) {
                            renderer.postToRenderThread {
                                scene.releaseNotif(t.item.key, if (isCancel) 0f else vx, t.item.isClearable)
                            }
                            renderer.requestFrame()
                        }
                    }
                    GestureMode.NONE -> {
                        renderer.postToRenderThread { scene.setPressedApp(null) }
                        renderer.requestFrame()
                        if (!isCancel && !hasMoved && !longPressTriggered) {
                            handleTap(downTarget)
                        }
                    }
                }

                gestureMode = GestureMode.NONE
                downTarget = LayoutEngine.HitTarget.None
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleTap(target: LayoutEngine.HitTarget) {
        when (target) {
            is LayoutEngine.HitTarget.AppRow -> callbacks.onLaunchApp(target.app)
            LayoutEngine.HitTarget.SearchPill -> callbacks.onFocusSearch()
            LayoutEngine.HitTarget.ClearSearchButton -> callbacks.onClearSearch()
            LayoutEngine.HitTarget.LockButton,
            LayoutEngine.HitTarget.HeaderAlertsPill -> {
                renderer.postToRenderThread { scene.animateUnlock(false) }
                renderer.requestFrame()
            }
            LayoutEngine.HitTarget.NotificationPermissionPill -> callbacks.onRequestNotificationAccess()
            is LayoutEngine.HitTarget.NotificationCard -> callbacks.onOpenNotification(target.item)
            LayoutEngine.HitTarget.LockClock,
            LayoutEngine.HitTarget.UnlockArea,
            is LayoutEngine.HitTarget.ScrubberLetter,
            LayoutEngine.HitTarget.None -> Unit
        }
    }
}
