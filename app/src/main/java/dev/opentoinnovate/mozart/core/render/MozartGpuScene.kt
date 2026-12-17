package dev.opentoinnovate.mozart.core.render

import dev.opentoinnovate.mozart.core.layout.LayoutEngine
import dev.opentoinnovate.mozart.core.motion.Spring1D
import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import dev.opentoinnovate.mozart.core.state.MotionTelemetry
import dev.opentoinnovate.mozart.core.state.NotificationItem
import dev.opentoinnovate.mozart.core.state.ThemePalette
import kotlin.math.abs
import kotlin.math.exp

/**
 * Render-thread scene controller coordinating LayoutEngine, spring/fling physics,
 * GPU texture atlases, and instanced RenderBatch draw calls.
 */
class MozartGpuScene(
    initialUnlockProgress: Float = 1f,
    private val onNotificationDismissReady: (String) -> Unit
) : EglSurfaceRenderer.SceneCallbacks {

    private val layout = LayoutEngine()

    private val unlockSpring = Spring1D(
        value = initialUnlockProgress,
        target = initialUnlockProgress,
        stiffness = 460f,
        dampingRatio = 0.92f,
        valueEpsilon = 0.0015f,
        velocityEpsilon = 0.01f
    )
    private val pressSpring = Spring1D(
        value = 0f,
        target = 0f,
        stiffness = 700f,
        dampingRatio = 0.95f
    )
    private val notifSwipeSprings = HashMap<String, Spring1D>()
    private val pendingDismissKeys = HashSet<String>()

    // Scroll + inertial fling state
    private var scrollOffsetPx = 0f
    private var scrollVelocityPx = 0f
    private var isDraggingScroll = false
    private var isDraggingUnlock = false
    private var draggingNotifKey: String? = null
    private var activeScrubLetter: Char? = null

    private var metrics = LayoutEngine.Metrics(0f, 0f, 3f, 0f, 0f, 0f)
    private var palette = ThemePalette.darkGlass()
    private var clock = ClockSnapshot("00:00", "", 0L)
    private var apps: List<AppEntry> = emptyList()
    private var filteredApps: List<AppEntry> = emptyList()
    private var notifications: List<NotificationItem> = emptyList()
    private var notificationAccessGranted = false
    private var searchQuery = ""
    private var isSearchFocused = false
    private var pressedAppId: String? = null
    private var showDiagnostics = false

    // Thread-safe immutable snapshot for UI-thread hit testing
    @Volatile
    var latestHitTestInput: LayoutEngine.SceneInput? = null
        private set

    override fun onGlCreated(atlas: GpuTextureAtlas, batch: RenderBatch) {
        // Atlases are initialized by EglSurfaceRenderer before this callback
    }

    override fun onViewportChanged(width: Int, height: Int) {
        metrics = metrics.copy(width = width.toFloat(), height = height.toFloat())
        clampScrollToBounds()
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    override fun onGlDestroyed() {
        // Nothing extra outside atlas/batch
    }

    fun updateDisplayConfig(density: Float, topInset: Float, bottomInset: Float, imeInset: Float) {
        metrics = metrics.copy(
            density = density,
            topInset = topInset,
            bottomInset = bottomInset,
            imeInset = imeInset
        )
        clampScrollToBounds()
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun updatePalette(newPalette: ThemePalette) {
        palette = newPalette
    }

    fun updateClock(snapshot: ClockSnapshot) {
        clock = snapshot
    }

    fun updateApps(newApps: List<AppEntry>) {
        apps = newApps
        filteredApps = LayoutEngine.filterApps(newApps, searchQuery)
        clampScrollToBounds()
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun updateNotifications(items: List<NotificationItem>, accessGranted: Boolean) {
        notifications = items
        notificationAccessGranted = accessGranted
        // Prune swipe springs for removed notifications
        val activeKeys = items.mapTo(HashSet()) { it.key }
        notifSwipeSprings.keys.retainAll(activeKeys)
        pendingDismissKeys.retainAll(activeKeys)
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun updateSearch(query: String, focused: Boolean) {
        if (searchQuery != query) {
            searchQuery = query
            filteredApps = LayoutEngine.filterApps(apps, query)
            scrollOffsetPx = 0f
            scrollVelocityPx = 0f
        }
        isSearchFocused = focused
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun toggleDiagnostics(): Boolean {
        showDiagnostics = !showDiagnostics
        return showDiagnostics
    }

    fun setLockedImmediate(locked: Boolean) {
        val target = if (locked) 0f else 1f
        unlockSpring.snapTo(target)
        isDraggingUnlock = false
        scrollVelocityPx = 0f
        if (locked) {
            scrollOffsetPx = 0f
        }
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun animateUnlock(unlocked: Boolean, velocityNormPerSec: Float = 0f) {
        isDraggingUnlock = false
        unlockSpring.animateTo(if (unlocked) 1f else 0f)
        if (velocityNormPerSec != 0f) {
            unlockSpring.velocity = velocityNormPerSec
        }
    }

    fun beginUnlockDrag() {
        isDraggingUnlock = true
        unlockSpring.velocity = 0f
    }

    fun dragUnlockBy(deltaProgress: Float) {
        isDraggingUnlock = true
        val next = (unlockSpring.value + deltaProgress).coerceIn(0f, 1f)
        unlockSpring.snapTo(next)
    }

    fun setPressedApp(appId: String?) {
        if (appId != null) {
            pressedAppId = appId
            pressSpring.animateTo(1f)
        } else {
            pressSpring.animateTo(0f)
        }
    }

    fun beginScrollDrag() {
        isDraggingScroll = true
        scrollVelocityPx = 0f
    }

    fun dragScrollBy(deltaPx: Float) {
        isDraggingScroll = true
        val maxScroll = layout.maxScrollPx(metrics, filteredApps.size)
        val raw = scrollOffsetPx + deltaPx
        scrollOffsetPx = when {
            raw < 0f -> raw * 0.35f
            raw > maxScroll -> maxScroll + (raw - maxScroll) * 0.35f
            else -> raw
        }
    }

    fun flingScroll(velocityPxPerSec: Float) {
        isDraggingScroll = false
        scrollVelocityPx = velocityPxPerSec
    }

    fun scrubTo(letter: Char?, targetScrollPx: Float) {
        activeScrubLetter = letter
        isDraggingScroll = letter != null
        scrollVelocityPx = 0f
        if (letter != null) {
            scrollOffsetPx = targetScrollPx
        }
    }

    fun beginNotifDrag(key: String) {
        draggingNotifKey = key
        notifSwipeSprings.getOrPut(key) { Spring1D(0f, 0f, stiffness = 420f, dampingRatio = 0.85f) }
    }

    fun dragNotif(key: String, offsetX: Float) {
        draggingNotifKey = key
        val spring = notifSwipeSprings.getOrPut(key) {
            Spring1D(0f, 0f, stiffness = 420f, dampingRatio = 0.85f)
        }
        spring.snapTo(offsetX)
    }

    fun releaseNotif(key: String, velocityX: Float, clearable: Boolean) {
        if (draggingNotifKey == key) {
            draggingNotifKey = null
        }
        val spring = notifSwipeSprings[key] ?: return
        val threshold = (metrics.width - metrics.dp(36f)) * 0.34f
        val shouldDismiss = clearable && (abs(spring.value) > threshold || abs(velocityX) > 950f)
        if (shouldDismiss) {
            val dir = if (abs(velocityX) > 200f) {
                if (velocityX >= 0f) 1f else -1f
            } else {
                if (spring.value >= 0f) 1f else -1f
            }
            spring.velocity = velocityX
            spring.animateTo(dir * metrics.width)
            pendingDismissKeys.add(key)
        } else {
            spring.velocity = velocityX
            spring.animateTo(0f)
        }
    }

    override fun onDrawScene(
        dtSeconds: Float,
        atlas: GpuTextureAtlas,
        batch: RenderBatch,
        telemetry: MotionTelemetry
    ): Boolean {
        var moving = false

        if (!isDraggingUnlock) {
            if (unlockSpring.step(dtSeconds)) moving = true
        }

        if (pressSpring.step(dtSeconds)) {
            moving = true
        } else if (pressSpring.target == 0f && pressSpring.isSettled) {
            pressedAppId = null
        }

        if (stepScrollPhysics(dtSeconds)) {
            moving = true
        }

        if (stepNotificationSwipes(dtSeconds)) {
            moving = true
        }

        if (isDraggingScroll || isDraggingUnlock || draggingNotifKey != null || activeScrubLetter != null) {
            moving = true
        }

        val input = buildSceneInput(telemetry)
        latestHitTestInput = input

        val sink = object : LayoutEngine.RenderSink {
            override fun drawRect(
                x: Float,
                y: Float,
                w: Float,
                h: Float,
                cornerRadius: Float,
                borderWidth: Float,
                shadowSoftness: Float,
                fillColor: FloatArray,
                fillAlphaScale: Float,
                borderColor: FloatArray,
                borderAlphaScale: Float
            ) {
                batch.pushRect(
                    x = x,
                    y = y,
                    w = w,
                    h = h,
                    cornerRadius = cornerRadius,
                    borderWidth = borderWidth,
                    shadowSoftness = shadowSoftness,
                    fillColor = fillColor,
                    fillAlphaScale = fillAlphaScale,
                    borderColor = borderColor,
                    borderAlphaScale = borderAlphaScale
                )
            }

            override fun drawIcon(
                appId: String,
                x: Float,
                y: Float,
                w: Float,
                h: Float,
                cornerRadius: Float,
                alpha: Float
            ) {
                val region = atlas.getIconRegion(appId)
                if (region != null) {
                    batch.pushIconQuad(
                        x = x,
                        y = y,
                        w = w,
                        h = h,
                        u0 = region.u0,
                        v0 = region.v0,
                        u1 = region.u1,
                        v1 = region.v1,
                        cornerRadius = cornerRadius,
                        alpha = alpha
                    )
                } else {
                    batch.pushRect(
                        x = x,
                        y = y,
                        w = w,
                        h = h,
                        cornerRadius = cornerRadius,
                        borderWidth = 0f,
                        shadowSoftness = 0f,
                        fillColor = palette.glassElevated,
                        fillAlphaScale = alpha
                    )
                }
            }

            override fun drawText(
                text: String,
                x: Float,
                y: Float,
                sizePx: Float,
                color: FloatArray,
                alphaScale: Float,
                bold: Boolean,
                maxWidthPx: Float,
                alignCenterX: Float?
            ) {
                val region = atlas.getOrCreateText(text, sizePx, bold, maxWidthPx) ?: return
                val drawX = if (alignCenterX != null) {
                    alignCenterX - region.drawWidth * 0.5f
                } else {
                    x
                }
                batch.pushTextQuad(
                    x = drawX,
                    y = y,
                    w = region.drawWidth,
                    h = region.drawHeight,
                    u0 = region.region.u0,
                    v0 = region.region.v0,
                    u1 = region.region.u1,
                    v1 = region.region.v1,
                    color = color,
                    alphaScale = alphaScale
                )
            }
        }

        layout.emitScene(input, sink)
        return moving
    }

    private fun stepScrollPhysics(dt: Float): Boolean {
        if (isDraggingScroll) return false
        val maxScroll = layout.maxScrollPx(metrics, filteredApps.size)
        var moving = false

        if (abs(scrollVelocityPx) > 8f) {
            scrollOffsetPx += scrollVelocityPx * dt
            val friction = if (scrollOffsetPx < 0f || scrollOffsetPx > maxScroll) 14f else 4.2f
            scrollVelocityPx *= exp(-friction * dt)
            moving = true
        } else {
            scrollVelocityPx = 0f
        }

        // Rubber-band settle back inside [0..maxScroll]
        if (scrollOffsetPx < 0f) {
            scrollOffsetPx *= exp(-16f * dt)
            if (abs(scrollOffsetPx) < 0.5f) {
                scrollOffsetPx = 0f
                scrollVelocityPx = 0f
            } else {
                moving = true
            }
        } else if (scrollOffsetPx > maxScroll) {
            val overshoot = scrollOffsetPx - maxScroll
            val damped = overshoot * exp(-16f * dt)
            if (abs(damped) < 0.5f) {
                scrollOffsetPx = maxScroll
                scrollVelocityPx = 0f
            } else {
                scrollOffsetPx = maxScroll + damped
                moving = true
            }
        }

        return moving
    }

    private fun stepNotificationSwipes(dt: Float): Boolean {
        var moving = false
        val toDismissNow = ArrayList<String>()
        val iter = notifSwipeSprings.entries.iterator()
        while (iter.hasNext()) {
            val (key, spring) = iter.next()
            if (draggingNotifKey == key) continue
            if (spring.step(dt)) {
                moving = true
            } else if (pendingDismissKeys.remove(key)) {
                toDismissNow.add(key)
                iter.remove()
            } else if (spring.target == 0f && spring.isSettled) {
                iter.remove()
            }
        }
        for (key in toDismissNow) {
            onNotificationDismissReady(key)
        }
        return moving
    }

    private fun clampScrollToBounds() {
        val maxScroll = layout.maxScrollPx(metrics, filteredApps.size)
        scrollOffsetPx = scrollOffsetPx.coerceIn(0f, maxScroll)
    }

    private fun publishHitTestSnapshot(telemetry: MotionTelemetry) {
        latestHitTestInput = buildSceneInput(telemetry)
    }

    private fun buildSceneInput(telemetry: MotionTelemetry): LayoutEngine.SceneInput {
        return LayoutEngine.SceneInput(
            metrics = metrics,
            palette = palette,
            clock = clock,
            apps = apps,
            filteredApps = filteredApps,
            notifications = notifications,
            notificationAccessGranted = notificationAccessGranted,
            unlockProgress = unlockSpring.value,
            scrollOffsetPx = scrollOffsetPx,
            pressedAppId = pressedAppId,
            pressProgress = pressSpring.value,
            activeScrubLetter = activeScrubLetter,
            searchQuery = searchQuery,
            isSearchFocused = isSearchFocused,
            showDiagnostics = showDiagnostics,
            telemetry = telemetry,
            nowMillis = System.currentTimeMillis(),
            notifSwipeOffsetForKey = { key -> notifSwipeSprings[key]?.value ?: 0f }
        )
    }
}
