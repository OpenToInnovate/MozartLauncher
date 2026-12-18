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
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import dev.opentoinnovate.mozart.core.state.HomeViewMode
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
        fun onLaunchApp(app: AppEntry, iconCenterX: Float, iconCenterY: Float, iconSizePx: Float)
        fun onLaunchShortcut(shortcut: AppShortcutItem)
        fun onOpenAppPopup(app: AppEntry)
        fun onOpenAppInfo(app: AppEntry)
        fun onUninstallApp(app: AppEntry)
        fun onRequestNotificationAccess()
        fun onOpenSelfAppInfo()
        fun onOpenSettings()
        fun onOpenNotification(item: NotificationItem)
        fun onUnlockRequested()
        fun onOpenCamera(centerX: Float, centerY: Float, sizePx: Float)
        fun onClearAppNotifications(packageName: String)
        fun onClearNonFavoriteNotifications(favoritePackages: Set<String>)
        fun onClearAllNotifications()
    }

    private enum class GestureMode {
        NONE,
        UNLOCK_DRAG,
        LIST_SCROLL,
        NOTIF_SWIPE,
        WAVE
    }

    private val layout = LayoutEngine()
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()

    private var velocityTracker: VelocityTracker? = null
    private var gestureMode = GestureMode.NONE
    private var downTarget: LayoutEngine.HitTarget = LayoutEngine.HitTarget.None
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var hasMoved = false
    private var longPressTriggered = false
    private var lastWaveSymbol: Char? = null

    private val longPressRunnable = Runnable {
        if (hasMoved) return@Runnable
        when (val t = downTarget) {
            is LayoutEngine.HitTarget.LockClock -> {
                longPressTriggered = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                renderer.postToRenderThread { scene.toggleDiagnostics() }
                renderer.requestFrame()
            }
            is LayoutEngine.HitTarget.AppRow -> {
                longPressTriggered = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                callbacks.onOpenAppPopup(t.app)
            }
            else -> Unit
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
                lastY = y
                hasMoved = false
                longPressTriggered = false
                gestureMode = GestureMode.NONE
                downTarget = layout.hitTest(snapshot, x, y)

                when (val t = downTarget) {
                    is LayoutEngine.HitTarget.AppRow -> {
                        renderer.postToRenderThread { scene.setPressedApp(t.app.id) }
                        renderer.requestFrame()
                        postDelayed(longPressRunnable, longPressTimeout)
                    }
                    is LayoutEngine.HitTarget.WaveItem -> {
                        gestureMode = GestureMode.WAVE
                        hasMoved = true
                        lastWaveSymbol = t.symbol
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        renderer.postToRenderThread { scene.updateWave(t.symbol, y, t.targetScrollPx) }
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
                lastY = y

                if (gestureMode == GestureMode.WAVE) {
                    val waveHit = layout.hitTest(snapshot, width - 8f, y)
                    if (waveHit is LayoutEngine.HitTarget.WaveItem) {
                        if (waveHit.symbol != lastWaveSymbol) {
                            lastWaveSymbol = waveHit.symbol
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        renderer.postToRenderThread {
                            scene.updateWave(waveHit.symbol, y, waveHit.targetScrollPx)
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
                    } else if (snapshot.popupApp != null && snapshot.popupProgress > 0.5f) {
                        // Ignore drags while modal popup is open
                        return true
                    } else {
                        val t = downTarget
                        if (t is LayoutEngine.HitTarget.InlineNotification && abs(dx) > abs(dy) * 1.15f) {
                            gestureMode = GestureMode.NOTIF_SWIPE
                            renderer.postToRenderThread { scene.beginNotifDrag(t.item.key) }
                        } else if (t is LayoutEngine.HitTarget.AppRow && dx > abs(dy) * 1.35f) {
                            // Niagara signature swipe-right on an app opens its Pop-Up menu
                            longPressTriggered = true
                            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            callbacks.onOpenAppPopup(t.app)
                            gestureMode = GestureMode.NONE
                        } else {
                            gestureMode = GestureMode.LIST_SCROLL
                            renderer.postToRenderThread { scene.beginScrollDrag() }
                        }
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
                        renderer.postToRenderThread { scene.dragScrollBy(-stepY, y) }
                        renderer.requestFrame()
                    }
                    GestureMode.NOTIF_SWIPE -> {
                        val key = when (val t = downTarget) {
                            is LayoutEngine.HitTarget.NotificationCard -> t.item.key
                            is LayoutEngine.HitTarget.InlineNotification -> t.item.key
                            else -> null
                        }
                        if (key != null) {
                            renderer.postToRenderThread { scene.dragNotif(key, dx) }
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
                    GestureMode.WAVE -> {
                        lastWaveSymbol = null
                        renderer.postToRenderThread { scene.updateWave(null, y, 0f) }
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
                        val (key, clearable) = when (val t = downTarget) {
                            is LayoutEngine.HitTarget.NotificationCard -> t.item.key to t.item.isClearable
                            is LayoutEngine.HitTarget.InlineNotification -> t.item.key to t.item.isClearable
                            else -> null to false
                        }
                        if (key != null) {
                            renderer.postToRenderThread {
                                scene.releaseNotif(key, if (isCancel) 0f else vx, clearable)
                            }
                            renderer.requestFrame()
                        }
                    }
                    GestureMode.NONE -> {
                        renderer.postToRenderThread { scene.setPressedApp(null) }
                        renderer.requestFrame()
                        if (!isCancel && !hasMoved && !longPressTriggered) {
                            handleTap(snapshot, downTarget)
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

    private fun handleTap(snapshot: LayoutEngine.SceneInput, target: LayoutEngine.HitTarget) {
        when (target) {
            is LayoutEngine.HitTarget.AppRow -> {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                callbacks.onLaunchApp(
                    target.app,
                    target.iconCenterX,
                    target.iconCenterY,
                    target.iconSizePx
                )
            }
            is LayoutEngine.HitTarget.AppFavoriteToggle -> {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                renderer.postToRenderThread { scene.toggleFavorite(target.app) }
                renderer.requestFrame()
            }
            is LayoutEngine.HitTarget.InlineNotification -> callbacks.onOpenNotification(target.item)
            LayoutEngine.HitTarget.FavoritesBackPill -> {
                renderer.postToRenderThread { scene.setHomeMode(HomeViewMode.FAVORITES) }
                renderer.requestFrame()
            }
            LayoutEngine.HitTarget.LockButton -> {
                renderer.postToRenderThread { scene.animateUnlock(false) }
                renderer.requestFrame()
            }
            is LayoutEngine.HitTarget.CameraButton -> {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                callbacks.onOpenCamera(target.centerX, target.centerY, target.sizePx)
            }
            LayoutEngine.HitTarget.ClearAllNotifications -> {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                callbacks.onClearAllNotifications()
            }
            LayoutEngine.HitTarget.ClearNonFavoriteNotifications -> {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                callbacks.onClearNonFavoriteNotifications(
                    snapshot.favorites.mapTo(HashSet()) { it.packageName }
                )
            }
            LayoutEngine.HitTarget.SettingsIcon -> callbacks.onOpenSettings()
            LayoutEngine.HitTarget.NotificationPermissionPill -> callbacks.onRequestNotificationAccess()
            LayoutEngine.HitTarget.OpenSelfAppInfo -> callbacks.onOpenSelfAppInfo()
            is LayoutEngine.HitTarget.NotificationCard -> callbacks.onOpenNotification(target.item)

            // App Pop-Up Actions
            LayoutEngine.HitTarget.PopupScrim -> {
                renderer.postToRenderThread { scene.closePopup() }
                renderer.requestFrame()
            }
            is LayoutEngine.HitTarget.PopupToggleFavorite -> {
                renderer.postToRenderThread {
                    scene.toggleFavorite(target.app)
                    scene.closePopup()
                }
                renderer.requestFrame()
            }
            is LayoutEngine.HitTarget.PopupClearAppNotifications -> {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                renderer.postToRenderThread { scene.closePopup() }
                renderer.requestFrame()
                callbacks.onClearAppNotifications(target.app.packageName)
            }
            is LayoutEngine.HitTarget.PopupShortcut -> {
                renderer.postToRenderThread { scene.closePopup() }
                renderer.requestFrame()
                callbacks.onLaunchShortcut(target.shortcut)
            }
            is LayoutEngine.HitTarget.PopupNotification -> {
                renderer.postToRenderThread { scene.closePopup() }
                renderer.requestFrame()
                callbacks.onOpenNotification(target.item)
            }
            is LayoutEngine.HitTarget.PopupAppInfo -> {
                renderer.postToRenderThread { scene.closePopup() }
                renderer.requestFrame()
                callbacks.onOpenAppInfo(target.app)
            }
            is LayoutEngine.HitTarget.PopupUninstall -> {
                renderer.postToRenderThread { scene.closePopup() }
                renderer.requestFrame()
                callbacks.onUninstallApp(target.app)
            }

            is LayoutEngine.HitTarget.WaveItem,
            LayoutEngine.HitTarget.LockClock,
            LayoutEngine.HitTarget.UnlockArea,
            LayoutEngine.HitTarget.None -> Unit
        }
    }
}
