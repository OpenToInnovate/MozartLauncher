package dev.opentoinnovate.mozart.core.render

import dev.opentoinnovate.mozart.core.layout.LayoutEngine
import dev.opentoinnovate.mozart.core.motion.Spring1D
import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import dev.opentoinnovate.mozart.core.state.FavoritesStore
import dev.opentoinnovate.mozart.core.state.HomeViewMode
import dev.opentoinnovate.mozart.core.state.IconShape
import dev.opentoinnovate.mozart.core.state.MotionStyle
import dev.opentoinnovate.mozart.core.state.MotionTelemetry
import dev.opentoinnovate.mozart.core.state.NotificationItem
import dev.opentoinnovate.mozart.core.state.ThemePalette
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Render-thread scene controller coordinating LayoutEngine, Niagara Favorites/Wave/Pop-ups,
 * spring/fling physics, GPU texture atlases, and 2-layer instanced RenderBatch draw calls.
 */
class MozartGpuScene(
    initialUnlockProgress: Float = 1f,
    initialIconShape: IconShape = IconShape.CIRCLE,
    initialMotionStyle: MotionStyle = MotionStyle.CAUSTIC_SILK,
    private val isPlayStoreDistribution: Boolean = false,
    private val favoritesStore: FavoritesStore,
    private val onFavoritesChanged: (FavoritesStore) -> Unit,
    private val onNotificationDismissReady: (String) -> Unit,
    private val onLaunchAppReady: (appId: String, iconCenterX: Float, iconCenterY: Float, iconSizePx: Float) -> Unit = { _, _, _, _ -> }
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
    private val waveSpring = Spring1D(
        value = 0f,
        target = 0f,
        stiffness = 580f,
        dampingRatio = 0.88f
    )
    private val waveFingerYSpring = Spring1D(
        value = 0f,
        target = 0f,
        stiffness = 820f,
        dampingRatio = 0.92f,
        valueEpsilon = 0.5f,
        velocityEpsilon = 6f
    )
    private val popupSpring = Spring1D(
        value = 0f,
        target = 0f,
        stiffness = 560f,
        dampingRatio = 0.90f
    )
    private val scrollEnergySpring = Spring1D(
        value = 0f,
        target = 0f,
        stiffness = 210f,
        dampingRatio = 0.92f,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.01f
    )
    private val scrollDirSpring = Spring1D(
        value = 0f,
        target = 0f,
        stiffness = 170f,
        dampingRatio = 0.94f,
        valueEpsilon = 0.004f,
        velocityEpsilon = 0.02f
    )
    private val focusYNormSpring = Spring1D(
        value = 0.38f,
        target = 0.38f,
        stiffness = 240f,
        dampingRatio = 0.94f,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.01f
    )
    private val notifHeatSpring = Spring1D(
        value = 0f,
        target = 0f,
        stiffness = 160f,
        dampingRatio = 0.94f,
        valueEpsilon = 0.003f,
        velocityEpsilon = 0.01f
    )

    private val notifSwipeSprings = HashMap<String, Spring1D>()
    private val pendingDismissKeys = HashSet<String>()

    private var scrollOffsetPx = 0f
    private var scrollVelocityPx = 0f
    private var waveScrollTargetPx: Float? = null
    private var isDraggingScroll = false
    private var isDraggingUnlock = false
    private var draggingNotifKey: String? = null

    private var metrics = LayoutEngine.Metrics(0f, 0f, 3f, 0f, 0f, 0f)
    private var palette = ThemePalette.darkGlass()
    private var clock = ClockSnapshot("00:00", "", 0L)
    private var homeMode = HomeViewMode.FAVORITES
    private var apps: List<AppEntry> = emptyList()
    private var favorites: List<AppEntry> = emptyList()
    private var favoriteIds: Set<String> = emptySet()
    private var notifications: List<NotificationItem> = emptyList()
    private var notificationAccessGranted = false
    private var pressedAppId: String? = null
    private var waveSymbol: Char? = null
    private var popupApp: AppEntry? = null
    private var popupShortcuts: List<AppShortcutItem> = emptyList()
    private var showDiagnostics = false
    private var iconShape: IconShape = initialIconShape
    private var motionStyle: MotionStyle = initialMotionStyle
    private var previewPhaseBoost = 0f
    private var previewPhaseAccum = 0f
    private var launchAppId: String? = null
    private var launchOriginX = 0f
    private var launchOriginY = 0f
    private var launchIconSize = 0f
    private var launchElapsedSec = 0f
    private var launchProgress = 0f
    private var launchFired = false

    @Volatile
    var latestHitTestInput: LayoutEngine.SceneInput? = null
        private set

    override fun onGlCreated(atlas: GpuTextureAtlas, batch: RenderBatch) = Unit

    override fun onViewportChanged(width: Int, height: Int) {
        metrics = metrics.copy(width = width.toFloat(), height = height.toFloat())
        clampScrollToBounds()
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    override fun onGlDestroyed() = Unit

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
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun updateApps(newApps: List<AppEntry>) {
        apps = newApps
        if (favoritesStore.seedDefaultsIfNeeded(newApps)) {
            onFavoritesChanged(favoritesStore)
        }
        refreshFavoritesCache()
        clampScrollToBounds()
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun updateNotifications(items: List<NotificationItem>, accessGranted: Boolean) {
        notifications = items
        notificationAccessGranted = accessGranted
        val activeKeys = items.mapTo(HashSet()) { it.key }
        notifSwipeSprings.keys.retainAll(activeKeys)
        pendingDismissKeys.retainAll(activeKeys)
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun setHomeMode(mode: HomeViewMode) {
        if (homeMode != mode) {
            homeMode = mode
            scrollOffsetPx = 0f
            scrollVelocityPx = 0f
            waveScrollTargetPx = null
            scrollEnergySpring.animateTo(0f)
            scrollDirSpring.animateTo(0f)
            focusYNormSpring.animateTo(0.38f)
        }
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun toggleDiagnostics(): Boolean {
        showDiagnostics = !showDiagnostics
        return showDiagnostics
    }

    fun setIconShape(shape: IconShape) {
        if (iconShape != shape) {
            iconShape = shape
            publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
        }
    }

    fun currentIconShape(): IconShape = iconShape

    fun setMotionStyle(style: MotionStyle) {
        motionStyle = style
    }

    fun currentMotionStyle(): MotionStyle = motionStyle

    fun triggerMotionPreviewPulse() {
        scrollEnergySpring.snapTo(0.85f)
        scrollEnergySpring.animateTo(0f)
        scrollDirSpring.snapTo(0.75f)
        scrollDirSpring.animateTo(0f)
        focusYNormSpring.animateTo(0.42f)
        previewPhaseBoost = 0.65f
    }

    fun triggerAppLaunch(appId: String, originX: Float, originY: Float, iconSizePx: Float) {
        launchAppId = appId
        launchOriginX = originX
        launchOriginY = originY
        launchIconSize = iconSizePx
        launchElapsedSec = 0.001f
        launchProgress = 0.01f
        launchFired = false
        pressedAppId = null
        pressSpring.snapTo(0f)
    }

    fun resetLaunchAnimation() {
        if (launchAppId != null || launchProgress != 0f) {
            launchAppId = null
            launchElapsedSec = 0f
            launchProgress = 0f
            launchFired = false
            publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
        }
    }

    fun setLockedImmediate(locked: Boolean) {
        val target = if (locked) 0f else 1f
        unlockSpring.snapTo(target)
        isDraggingUnlock = false
        scrollVelocityPx = 0f
        waveScrollTargetPx = null
        if (locked) {
            scrollOffsetPx = 0f
            popupApp = null
            popupShortcuts = emptyList()
            popupSpring.snapTo(0f)
            waveSymbol = null
            waveSpring.snapTo(0f)
        }
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun animateUnlock(unlocked: Boolean, velocityNormPerSec: Float = 0f) {
        isDraggingUnlock = false
        unlockSpring.animateTo(if (unlocked) 1f else 0f)
        if (velocityNormPerSec != 0f) {
            unlockSpring.velocity = velocityNormPerSec
        }
        if (!unlocked) {
            popupApp = null
            popupShortcuts = emptyList()
            popupSpring.animateTo(0f)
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
        waveScrollTargetPx = null
    }

    fun dragScrollBy(deltaPx: Float, touchY: Float = -1f) {
        isDraggingScroll = true
        val maxScroll = layout.maxScrollPx(buildSceneInput(MotionTelemetry(false, 0, 0, 0)))
        val raw = scrollOffsetPx + deltaPx
        scrollOffsetPx = when {
            raw < 0f -> raw * 0.35f
            raw > maxScroll -> maxScroll + (raw - maxScroll) * 0.35f
            else -> raw
        }
        scrollEnergySpring.animateTo((abs(deltaPx) / 22f).coerceIn(0.35f, 1f))
        scrollDirSpring.animateTo((deltaPx / 18f).coerceIn(-1f, 1f))
        if (touchY >= 0f && metrics.height > 0f) {
            focusYNormSpring.animateTo((touchY / metrics.height).coerceIn(0.22f, 0.72f))
        }
    }

    fun flingScroll(velocityPxPerSec: Float) {
        isDraggingScroll = false
        scrollVelocityPx = velocityPxPerSec
        scrollEnergySpring.animateTo((abs(velocityPxPerSec) / 2100f).coerceIn(0f, 1f))
        scrollDirSpring.animateTo((velocityPxPerSec / 1800f).coerceIn(-1f, 1f))
        if (abs(velocityPxPerSec) < 120f) {
            focusYNormSpring.animateTo(0.38f)
        }
    }

    fun updateWave(symbol: Char?, fingerY: Float, targetScrollPx: Float) {
        if (symbol == null) {
            waveSymbol = null
            waveSpring.animateTo(0f)
            isDraggingScroll = false
        } else {
            val startingFresh = waveSymbol == null && waveSpring.value < 0.05f
            if (startingFresh) {
                waveFingerYSpring.snapTo(fingerY)
            } else {
                waveFingerYSpring.animateTo(fingerY)
            }
            waveSymbol = symbol
            waveSpring.animateTo(1f)
            isDraggingScroll = true
            scrollVelocityPx = 0f
            if (symbol == '★') {
                waveScrollTargetPx = null
                if (homeMode != HomeViewMode.FAVORITES) {
                    homeMode = HomeViewMode.FAVORITES
                    scrollOffsetPx = 0f
                }
            } else {
                if (homeMode != HomeViewMode.ALL_APPS) {
                    homeMode = HomeViewMode.ALL_APPS
                }
                waveScrollTargetPx = targetScrollPx
            }
        }
        publishHitTestSnapshot(MotionTelemetry(false, 0, 0, 0))
    }

    fun openPopup(app: AppEntry) {
        popupApp = app
        popupShortcuts = emptyList()
        popupSpring.animateTo(1f)
        pressedAppId = null
        pressSpring.snapTo(0f)
        publishHitTestSnapshot(MotionTelemetry(false, 0, 0, 0))
    }

    fun updatePopupShortcuts(appId: String, shortcuts: List<AppShortcutItem>) {
        if (popupApp?.id == appId) {
            popupShortcuts = shortcuts
            publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
        }
    }

    fun closePopup() {
        if (popupApp != null) {
            popupSpring.animateTo(0f)
        }
    }

    fun toggleFavorite(app: AppEntry) {
        favoritesStore.toggle(app.id)
        refreshFavoritesCache()
        onFavoritesChanged(favoritesStore)
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
    }

    fun pinFavoriteId(appId: String) {
        if (favoritesStore.pin(appId)) {
            refreshFavoritesCache()
            onFavoritesChanged(favoritesStore)
            publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
        }
    }

    fun unpinFavoriteId(appId: String) {
        if (favoritesStore.unpin(appId)) {
            refreshFavoritesCache()
            onFavoritesChanged(favoritesStore)
            publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
        }
    }

    fun syncFavoritesFromStore() {
        refreshFavoritesCache()
        publishHitTestSnapshot(MotionTelemetry(true, 0, 0, 0))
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
        val threshold = (metrics.width - metrics.dp(48f)) * 0.34f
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

        if (!isDraggingUnlock && unlockSpring.step(dtSeconds)) {
            moving = true
        }

        if (pressSpring.step(dtSeconds)) {
            moving = true
        } else if (pressSpring.target == 0f && pressSpring.isSettled) {
            pressedAppId = null
        }

        if (waveSpring.step(dtSeconds)) {
            moving = true
        }
        if (waveFingerYSpring.step(dtSeconds)) {
            moving = true
        }

        if (popupSpring.step(dtSeconds)) {
            moving = true
        } else if (popupSpring.target == 0f && popupSpring.isSettled) {
            popupApp = null
            popupShortcuts = emptyList()
        }

        val waveTarget = waveScrollTargetPx
        if (waveTarget != null) {
            val diff = waveTarget - scrollOffsetPx
            if (abs(diff) <= 0.8f) {
                scrollOffsetPx = waveTarget
                if (waveSymbol == null) {
                    waveScrollTargetPx = null
                }
            } else {
                val factor = 1f - exp(-22f * dtSeconds)
                scrollOffsetPx += diff * factor
                moving = true
            }
        } else if (stepScrollPhysics(dtSeconds)) {
            moving = true
        }

        if (stepNotificationSwipes(dtSeconds)) {
            moving = true
        }

        if (!isDraggingScroll) {
            val speed = abs(scrollVelocityPx)
            val energyTarget = if (waveSymbol != null) 0.45f else (speed / 2100f).coerceIn(0f, 1f)
            val dirTarget = (scrollVelocityPx / 1800f).coerceIn(-1f, 1f)
            scrollEnergySpring.animateTo(energyTarget)
            scrollDirSpring.animateTo(dirTarget)
            if (speed < 40f && waveSymbol == null) {
                focusYNormSpring.animateTo(0.38f)
            }
        }

        val hasNotifFocus = notifications.isNotEmpty() &&
            homeMode == HomeViewMode.FAVORITES &&
            scrollEnergySpring.value > 0.03f
        notifHeatSpring.animateTo(if (hasNotifFocus) 1f else 0f)

        if (scrollEnergySpring.step(dtSeconds)) moving = true
        if (scrollDirSpring.step(dtSeconds)) moving = true
        if (focusYNormSpring.step(dtSeconds)) moving = true
        if (notifHeatSpring.step(dtSeconds)) moving = true

        if (isDraggingScroll || isDraggingUnlock || draggingNotifKey != null || waveSymbol != null) {
            moving = true
        }

        val activeLaunchId = launchAppId
        if (activeLaunchId != null) {
            launchElapsedSec += dtSeconds
            val rawT = (launchElapsedSec / LAUNCH_DURATION_SEC).coerceIn(0f, 1f)
            launchProgress = 1f - (1f - rawT) * (1f - rawT)
            if (!launchFired && launchElapsedSec >= LAUNCH_DISPATCH_SEC) {
                launchFired = true
                onLaunchAppReady(activeLaunchId, launchOriginX, launchOriginY, launchIconSize)
            }
            if (launchElapsedSec >= LAUNCH_TIMEOUT_SEC) {
                launchAppId = null
                launchElapsedSec = 0f
                launchProgress = 0f
                launchFired = false
            } else {
                moving = true
            }
        }

        if (previewPhaseBoost > 0.004f) {
            previewPhaseAccum += previewPhaseBoost * dtSeconds * 2.2f
            previewPhaseBoost *= exp(-2.8f * dtSeconds)
            moving = true
        } else {
            previewPhaseBoost = 0f
        }

        val scrollPhase = scrollOffsetPx / max(metrics.height, 600f) + previewPhaseAccum
        val normLaunchX = if (metrics.width > 0f) (launchOriginX / metrics.width).coerceIn(0f, 1f) else 0.5f
        val normLaunchY = if (metrics.height > 0f) (launchOriginY / metrics.height).coerceIn(0f, 1f) else 0.5f
        batch.setKineticField(
            scrollPhase = scrollPhase,
            scrollEnergy = scrollEnergySpring.value,
            scrollDir = scrollDirSpring.value,
            focusY = focusYNormSpring.value,
            unlock = unlockSpring.value,
            notifHeat = notifHeatSpring.value,
            accent = palette.accent,
            launchOriginX = normLaunchX,
            launchOriginY = normLaunchY,
            launchProgress = launchProgress,
            motionStyle = motionStyle.id.toFloat()
        )

        val input = buildSceneInput(telemetry)
        latestHitTestInput = input

        val sink = object : LayoutEngine.RenderSink {
            override fun beginOverlay() {
                batch.beginOverlay()
            }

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
                borderAlphaScale: Float,
                mode: Float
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
                    borderAlphaScale = borderAlphaScale,
                    mode = mode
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
                alignCenterX: Float?,
                scale: Float
            ) {
                val region = atlas.getOrCreateText(text, sizePx, bold, maxWidthPx) ?: return
                val s = scale.coerceIn(0.4f, 3f)
                val w = region.drawWidth * s
                val h = region.drawHeight * s
                val drawX = if (alignCenterX != null) {
                    alignCenterX - w * 0.5f
                } else {
                    x
                }
                batch.pushTextQuad(
                    x = drawX,
                    y = y,
                    w = w,
                    h = h,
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

    private fun refreshFavoritesCache() {
        favorites = favoritesStore.resolve(apps)
        favoriteIds = favoritesStore.favoriteIds().toHashSet()
    }

    private fun stepScrollPhysics(dt: Float): Boolean {
        if (isDraggingScroll) return false
        val maxScroll = layout.maxScrollPx(buildSceneInput(MotionTelemetry(false, 0, 0, 0)))
        var moving = false

        if (abs(scrollVelocityPx) > 8f) {
            scrollOffsetPx += scrollVelocityPx * dt
            val friction = if (scrollOffsetPx < 0f || scrollOffsetPx > maxScroll) 14f else 4.2f
            scrollVelocityPx *= exp(-friction * dt)
            moving = true
        } else {
            scrollVelocityPx = 0f
        }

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
        val maxScroll = layout.maxScrollPx(buildSceneInput(MotionTelemetry(true, 0, 0, 0)))
        scrollOffsetPx = scrollOffsetPx.coerceIn(0f, maxScroll)
    }

    private fun publishHitTestSnapshot(telemetry: MotionTelemetry) {
        latestHitTestInput = buildSceneInput(telemetry)
    }

    private fun buildSceneInput(telemetry: MotionTelemetry): LayoutEngine.SceneInput {
        val curPopupApp = popupApp
        return LayoutEngine.SceneInput(
            metrics = metrics,
            palette = palette,
            clock = clock,
            homeMode = homeMode,
            apps = apps,
            favorites = favorites,
            favoriteIds = favoriteIds,
            notifications = notifications,
            notificationAccessGranted = notificationAccessGranted,
            unlockProgress = unlockSpring.value,
            scrollOffsetPx = scrollOffsetPx,
            pressedAppId = pressedAppId,
            pressProgress = pressSpring.value,
            waveSymbol = waveSymbol,
            waveFingerY = waveFingerYSpring.value,
            waveProgress = waveSpring.value,
            popupApp = curPopupApp,
            popupIsFavorite = curPopupApp != null && favoriteIds.contains(curPopupApp.id),
            popupShortcuts = popupShortcuts,
            popupProgress = popupSpring.value,
            showDiagnostics = showDiagnostics,
            telemetry = telemetry,
            nowMillis = System.currentTimeMillis(),
            notifSwipeOffsetForKey = { key -> notifSwipeSprings[key]?.value ?: 0f },
            scrollEnergy = scrollEnergySpring.value,
            scrollDir = scrollDirSpring.value,
            focusYNorm = focusYNormSpring.value,
            iconShape = iconShape,
            launchAppId = launchAppId,
            launchProgress = launchProgress,
            isPlayStoreDistribution = isPlayStoreDistribution
        )
    }

    companion object {
        private const val LAUNCH_DURATION_SEC = 0.155f
        private const val LAUNCH_DISPATCH_SEC = 0.115f
        private const val LAUNCH_TIMEOUT_SEC = 0.38f
    }
}
