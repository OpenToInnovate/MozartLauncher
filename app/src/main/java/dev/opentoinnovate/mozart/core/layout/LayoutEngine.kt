package dev.opentoinnovate.mozart.core.layout

import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import dev.opentoinnovate.mozart.core.state.HomeViewMode
import dev.opentoinnovate.mozart.core.state.IconShape
import dev.opentoinnovate.mozart.core.state.MotionTelemetry
import dev.opentoinnovate.mozart.core.state.NotificationItem
import dev.opentoinnovate.mozart.core.state.ThemePalette
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin Niagara-inspired layout, Alphabet Wave math, viewport-culling, and hit-testing engine.
 * Zero Android dependencies and zero per-frame object allocations during rendering.
 */
class LayoutEngine {

    interface RenderSink {
        fun beginOverlay() {}

        fun drawRect(
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            cornerRadius: Float,
            borderWidth: Float,
            shadowSoftness: Float,
            fillColor: FloatArray,
            fillAlphaScale: Float = 1f,
            borderColor: FloatArray = TRANSPARENT,
            borderAlphaScale: Float = 1f,
            mode: Float = 0f
        )

        fun drawIcon(
            appId: String,
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            cornerRadius: Float,
            alpha: Float = 1f
        )

        fun drawText(
            text: String,
            x: Float,
            y: Float,
            sizePx: Float,
            color: FloatArray,
            alphaScale: Float = 1f,
            bold: Boolean = false,
            maxWidthPx: Float = 0f,
            alignCenterX: Float? = null,
            scale: Float = 1f
        )
    }

    sealed interface HitTarget {
        data object None : HitTarget
        data object LockClock : HitTarget
        data object NotificationPermissionPill : HitTarget
        data object OpenSelfAppInfo : HitTarget
        data class NotificationCard(val index: Int, val item: NotificationItem) : HitTarget
        data object UnlockArea : HitTarget

        data object LockButton : HitTarget
        data class CameraButton(val centerX: Float = 0f, val centerY: Float = 0f, val sizePx: Float = 0f) : HitTarget
        data object ClearAllNotifications : HitTarget
        data object ClearNonFavoriteNotifications : HitTarget
        data object SettingsIcon : HitTarget
        data object FavoritesBackPill : HitTarget
        data class AppRow(
            val index: Int,
            val app: AppEntry,
            val isFavoriteList: Boolean,
            val iconCenterX: Float = 0f,
            val iconCenterY: Float = 0f,
            val iconSizePx: Float = 0f
        ) : HitTarget
        data class AppFavoriteToggle(val app: AppEntry) : HitTarget
        data class InlineNotification(val item: NotificationItem) : HitTarget
        data class WaveItem(val symbol: Char, val targetScrollPx: Float) : HitTarget

        // App Pop-Up targets
        data object PopupScrim : HitTarget
        data class PopupToggleFavorite(val app: AppEntry) : HitTarget
        data class PopupClearAppNotifications(val app: AppEntry) : HitTarget
        data class PopupShortcut(val shortcut: AppShortcutItem) : HitTarget
        data class PopupNotification(val item: NotificationItem) : HitTarget
        data class PopupAppInfo(val app: AppEntry) : HitTarget
        data class PopupUninstall(val app: AppEntry) : HitTarget
    }

    data class Metrics(
        val width: Float,
        val height: Float,
        val density: Float,
        val topInset: Float,
        val bottomInset: Float,
        val imeInset: Float
    ) {
        fun dp(v: Float): Float = v * density
    }

    data class SceneInput(
        val metrics: Metrics,
        val palette: ThemePalette,
        val clock: ClockSnapshot,
        val homeMode: HomeViewMode,
        val apps: List<AppEntry>,
        val favorites: List<AppEntry>,
        val favoriteIds: Set<String>,
        val notifications: List<NotificationItem>,
        val notificationAccessGranted: Boolean,
        val unlockProgress: Float,
        val scrollOffsetPx: Float,
        val pressedAppId: String?,
        val pressProgress: Float,
        val waveSymbol: Char?,
        val waveFingerY: Float,
        val waveProgress: Float,
        val popupApp: AppEntry?,
        val popupIsFavorite: Boolean,
        val popupShortcuts: List<AppShortcutItem>,
        val popupProgress: Float,
        val showDiagnostics: Boolean,
        val telemetry: MotionTelemetry,
        val nowMillis: Long,
        val notifSwipeOffsetForKey: (String) -> Float,
        val scrollEnergy: Float = 0f,
        val scrollDir: Float = 0f,
        val focusYNorm: Float = 0.38f,
        val iconShape: IconShape = IconShape.CIRCLE,
        val launchAppId: String? = null,
        val launchProgress: Float = 0f,
        val isPlayStoreDistribution: Boolean = false
    )

    fun maxScrollPx(input: SceneInput): Float {
        val m = input.metrics
        if (m.height <= 0f) return 0f
        return when (input.homeMode) {
            HomeViewMode.FAVORITES -> {
                val contentH = computeFavoritesContentHeight(input)
                val viewportH = (favoritesBottomY(m) - favoritesTopY(m)).coerceAtLeast(1f)
                max(0f, contentH - viewportH)
            }
            HomeViewMode.ALL_APPS -> {
                val viewportH = (allAppsBottomY(m) - allAppsTopY(m)).coerceAtLeast(1f)
                val contentH = input.apps.size * m.dp(ROW_HEIGHT_DP)
                max(0f, contentH - viewportH)
            }
        }
    }

    fun emitScene(input: SceneInput, sink: RenderSink) {
        val m = input.metrics
        if (m.width <= 0f || m.height <= 0f) return

        val unlock = input.unlockProgress.coerceIn(0f, 1f)

        // 1. Lock Screen Layer (clock + notifications + unlock handle; ambient backdrop drawn by Kinetic Field pass)
        if (unlock < 0.995f) {
            val lockAlpha = (1f - unlock * 1.45f).coerceIn(0f, 1f)
            val lockShiftY = -unlock * m.dp(64f)
            if (lockAlpha > 0.005f) {
                emitLockLayer(input, lockAlpha, lockShiftY, sink)
            }
        }

        // 2. Home Layer (Frameless Favorites / All Apps + Alphabet Wave / Pop-Up + Scroll Settings Gear)
        if (unlock > 0.005f) {
            val homeAlpha = ((unlock - 0.12f) / 0.88f).coerceIn(0f, 1f)
            val homeShiftY = (1f - unlock) * m.dp(56f)
            if (homeAlpha > 0.005f) {
                emitHomeLayer(input, homeAlpha, homeShiftY, sink)
            }
        }

        // 3. Hidden-by-default FPS / Idle Diagnostics Pill
        if (input.showDiagnostics) {
            emitDiagnosticsPill(input, sink)
        }
    }

    private fun emitLockLayer(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val centerX = m.width * 0.5f
        val leftPad = m.dp(24f)

        val clockY = m.topInset + m.dp(66f) + shiftY
        sink.drawText(
            text = input.clock.timeText,
            x = leftPad,
            y = clockY,
            sizePx = m.dp(74f),
            color = p.textPrimary,
            alphaScale = alpha,
            bold = true
        )

        val dateY = clockY + m.dp(84f)
        sink.drawText(
            text = input.clock.dateText,
            x = leftPad,
            y = dateY,
            sizePx = m.dp(15f),
            color = p.textSecondary,
            alphaScale = alpha,
            bold = true
        )

        // Sleek horizontal warm-brass Swiss accent rule beneath date
        sink.drawRect(
            x = leftPad,
            y = dateY + m.dp(24f),
            w = m.dp(48f),
            h = m.dp(2.5f),
            cornerRadius = m.dp(1.25f),
            borderWidth = 0f,
            shadowSoftness = 0f,
            fillColor = p.accent,
            fillAlphaScale = alpha * 0.9f
        )

        val stackTop = lockNotifStackTop(m) + shiftY
        val cardW = m.width - m.dp(36f)
        val cardX = m.dp(18f)
        val cardH = m.dp(NOTIF_CARD_HEIGHT_DP)
        val gap = m.dp(NOTIF_CARD_GAP_DP)
        val maxCards = maxVisibleNotifs(m, stackTop)

        if (!input.notificationAccessGranted) {
            emitNotificationPermissionCard(cardX, stackTop, cardW, alpha, p, m, input.isPlayStoreDistribution, sink)
        } else if (input.notifications.isNotEmpty()) {
            if (input.notifications.any { it.isClearable }) {
                val clearW = m.dp(LOCK_CLEAR_W_DP)
                val clearH = m.dp(LOCK_CLEAR_H_DP)
                emitClearAllPill(
                    x = cardX + cardW - clearW,
                    y = stackTop - m.dp(LOCK_CLEAR_TOP_OFFSET_DP),
                    w = clearW,
                    h = clearH,
                    alpha = alpha,
                    p = p,
                    m = m,
                    sink = sink
                )
            }
            val visibleCount = min(maxCards, input.notifications.size)
            for (i in 0 until visibleCount) {
                val item = input.notifications[i]
                val swipeX = input.notifSwipeOffsetForKey(item.key)
                val dismissFade = (1f - abs(swipeX) / (cardW * 0.55f)).coerceIn(0f, 1f)
                val cardAlpha = alpha * dismissFade
                if (cardAlpha <= 0.01f) continue

                val cy = stackTop + i * (cardH + gap)
                val cx = cardX + swipeX

                sink.drawRect(
                    x = cx,
                    y = cy,
                    w = cardW,
                    h = cardH,
                    cornerRadius = m.dp(20f),
                    borderWidth = 0f,
                    shadowSoftness = m.dp(12f),
                    fillColor = NOTIF_RIBBON_BG,
                    fillAlphaScale = cardAlpha,
                    borderColor = p.accentBright,
                    borderAlphaScale = 0f,
                    mode = 1f
                )
                sink.drawRect(
                    x = cx + m.dp(10f),
                    y = cy + m.dp(14f),
                    w = m.dp(2.5f),
                    h = cardH - m.dp(28f),
                    cornerRadius = m.dp(1.25f),
                    borderWidth = 0f,
                    shadowSoftness = 0f,
                    fillColor = p.accent,
                    fillAlphaScale = cardAlpha * 0.92f
                )

                val textLeft = cx + m.dp(22f)
                val textMaxW = cardW - m.dp(38f)
                val headerText = if (item.appName.isNotEmpty()) {
                    "${item.appName} · ${formatRelativeTime(item.postTimeMillis, input.nowMillis)}"
                } else {
                    formatRelativeTime(item.postTimeMillis, input.nowMillis)
                }

                sink.drawText(
                    text = headerText,
                    x = textLeft,
                    y = cy + m.dp(10f),
                    sizePx = m.dp(12.5f),
                    color = p.accent,
                    alphaScale = cardAlpha,
                    bold = true,
                    maxWidthPx = textMaxW
                )

                if (item.title.isNotEmpty()) {
                    sink.drawText(
                        text = item.title,
                        x = textLeft,
                        y = cy + m.dp(29f),
                        sizePx = m.dp(15.5f),
                        color = p.textPrimary,
                        alphaScale = cardAlpha,
                        bold = true,
                        maxWidthPx = textMaxW
                    )
                }

                if (item.text.isNotEmpty()) {
                    sink.drawText(
                        text = item.text,
                        x = textLeft,
                        y = cy + m.dp(52f),
                        sizePx = m.dp(14f),
                        color = BRIGHT_BODY,
                        alphaScale = cardAlpha,
                        bold = false,
                        maxWidthPx = textMaxW
                    )
                }
            }
        }

        // Bottom swipe-up unlock handle
        val handleW = m.dp(44f)
        val handleH = m.dp(4.5f)
        val handleY = m.height - m.bottomInset - m.dp(22f) + shiftY * 0.5f
        sink.drawRect(
            x = centerX - handleW * 0.5f,
            y = handleY,
            w = handleW,
            h = handleH,
            cornerRadius = handleH * 0.5f,
            borderWidth = 0f,
            shadowSoftness = 0f,
            fillColor = p.textMuted,
            fillAlphaScale = alpha * 0.7f
        )
        sink.drawText(
            text = "Swipe up to unlock",
            x = centerX,
            y = handleY - m.dp(22f),
            sizePx = m.dp(11.5f),
            color = p.textMuted,
            alphaScale = alpha * 0.85f,
            alignCenterX = centerX
        )
    }

    private fun emitHomeLayer(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val lp = input.launchProgress.coerceIn(0f, 1f)
        val uiAlpha = if (lp > 0.001f) alpha * (1f - lp) * (1f - lp) else alpha

        when (input.homeMode) {
            HomeViewMode.FAVORITES -> emitFavoritesHome(input, alpha, uiAlpha, shiftY, sink)
            HomeViewMode.ALL_APPS -> emitAllAppsHome(input, alpha, uiAlpha, shiftY, sink)
        }

        if (input.homeMode == HomeViewMode.FAVORITES) {
            emitScrollSettingsIcon(input, uiAlpha, shiftY, sink)
        }

        if (input.apps.isNotEmpty()) {
            emitAlphabetWaveRail(input, uiAlpha, shiftY, sink)
        }

        // Overlay layer (rendered strictly on top of all base icons and labels)
        val hasBubble = input.waveSymbol != null && input.waveProgress > 0.05f && lp <= 0.001f
        val hasPopup = input.popupApp != null && input.popupProgress > 0.01f && lp <= 0.001f

        if (hasBubble || hasPopup) {
            sink.beginOverlay()
            if (hasBubble) {
                emitWaveBubble(input, uiAlpha, shiftY, sink)
            }
            if (hasPopup) {
                emitAppPopup(input, uiAlpha * input.popupProgress, sink)
            }
        }
    }

    private fun emitFavoritesHome(
        input: SceneInput,
        baseAlpha: Float,
        uiAlpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette

        val headerTop = m.topInset + m.dp(18f) + shiftY
        sink.drawRect(
            x = m.dp(16f),
            y = headerTop + m.dp(5f),
            w = m.dp(3f),
            h = m.dp(62f),
            cornerRadius = m.dp(1.5f),
            borderWidth = 0f,
            shadowSoftness = 0f,
            fillColor = p.accent,
            fillAlphaScale = uiAlpha * 0.9f
        )
        sink.drawText(
            text = input.clock.timeText,
            x = m.dp(28f),
            y = headerTop,
            sizePx = m.dp(42f),
            color = p.textPrimary,
            alphaScale = uiAlpha,
            bold = true
        )
        sink.drawText(
            text = input.clock.dateText,
            x = m.dp(29f),
            y = headerTop + m.dp(49f),
            sizePx = m.dp(14f),
            color = p.textSecondary,
            alphaScale = uiAlpha,
            bold = true
        )

        emitTopActionIcons(m, p, uiAlpha, m.topInset + m.dp(16f) + shiftY, sink)

        val listTop = favoritesTopY(m) + shiftY
        val listBottom = favoritesBottomY(m) + shiftY
        val viewportH = (listBottom - listTop).coerceAtLeast(1f)
        val focusY = listTop + viewportH * input.focusYNorm.coerceIn(0.15f, 0.85f)
        val rowH = m.dp(ROW_HEIGHT_DP)
        val inlineH = m.dp(INLINE_NOTIF_HEIGHT_DP)
        val iconSize = m.dp(40f)
        val rowLeft = m.dp(16f)
        val rowW = m.width - m.dp(70f)

        var cursorY = listTop - input.scrollOffsetPx

        if (input.favorites.isEmpty()) {
            val hint = if (input.apps.isEmpty()) "Loading apps..." else "Tap ☆ in A–Z or hold any app to pin"
            sink.drawText(
                text = hint,
                x = m.dp(24f),
                y = listTop + m.dp(20f),
                sizePx = m.dp(14.5f),
                color = p.textMuted,
                alphaScale = uiAlpha,
                maxWidthPx = rowW
            )
        } else {
            for (app in input.favorites) {
                val isLaunched = app.id == input.launchAppId && input.launchProgress > 0.001f
                val rowAlpha = edgeFadeAlpha(cursorY, rowH, listTop, listBottom) *
                    (if (isLaunched) baseAlpha else uiAlpha)
                if (rowAlpha > 0.01f) {
                    val rowCenterY = cursorY + rowH * 0.5f
                    val lens = focalLensWeight(rowCenterY, focusY, viewportH)
                    val lensScale = favoriteRowScale(rowCenterY, focusY, viewportH, input.scrollEnergy)
                    val depthShiftX = m.dp(10f) * lens * input.scrollEnergy
                    val labelAlpha = lerp(0.84f, 1.0f, lens * input.scrollEnergy + (1f - input.scrollEnergy))

                    if (!isLaunched && input.scrollEnergy > 0.04f && lens > 0.35f) {
                        val tickH = m.dp(18f) * (0.65f + 0.35f * lens)
                        sink.drawRect(
                            x = rowLeft - m.dp(5f) + depthShiftX * 0.35f,
                            y = rowCenterY - tickH * 0.5f,
                            w = m.dp(2.5f),
                            h = tickH,
                            cornerRadius = m.dp(1.25f),
                            borderWidth = 0f,
                            shadowSoftness = m.dp(4f),
                            fillColor = p.accent,
                            fillAlphaScale = rowAlpha * input.scrollEnergy * lens
                        )
                    }

                    emitAppRowVisual(
                        app = app,
                        rowLeft = rowLeft + depthShiftX,
                        rowTop = cursorY,
                        rowW = rowW - depthShiftX,
                        rowH = rowH,
                        iconX = rowLeft + m.dp(6f) + depthShiftX,
                        iconSize = iconSize,
                        labelX = rowLeft + m.dp(60f) + depthShiftX,
                        gutterLetter = null,
                        showFavoriteStar = false,
                        isFavorite = true,
                        alpha = rowAlpha,
                        input = input,
                        sink = sink,
                        lensScale = lensScale,
                        labelAlphaScale = if (isLaunched) uiAlpha else labelAlpha,
                        isLaunched = isLaunched
                    )
                }
                cursorY += rowH

                var shownForApp = 0
                if (!app.isPinnedShortcut) {
                    for (notif in input.notifications) {
                        if (notif.packageName != app.packageName) continue
                        if (shownForApp >= MAX_INLINE_PER_APP) break
                        shownForApp++

                    val nAlpha = edgeFadeAlpha(cursorY, inlineH, listTop, listBottom) * uiAlpha
                    if (nAlpha > 0.01f) {
                        val swipeX = input.notifSwipeOffsetForKey(notif.key)
                        val swipeFade = (1f - abs(swipeX) / (rowW * 0.55f)).coerceIn(0f, 1f)
                        val finalAlpha = nAlpha * swipeFade
                        if (finalAlpha > 0.01f) {
                            val cardCenterY = cursorY + inlineH * 0.5f
                            val lens = focalLensWeight(cardCenterY, focusY, viewportH)
                            val notifScale = notifFocusScale(cardCenterY, focusY, viewportH, input.scrollEnergy)
                            val textZoom = 1f + (notifScale - 1f) * 0.65f
                            val depthShiftX = m.dp(14f) * lens * input.scrollEnergy
                            val baseW = rowW - m.dp(56f)
                            val baseH = inlineH - m.dp(6f)
                            val nx = rowLeft + m.dp(54f) + depthShiftX + swipeX

                            // Un-boxed inline notification: subtle borderless spotlight veil only when gliding through focus
                            if (input.scrollEnergy > 0.04f && lens > 0.25f) {
                                val sw = baseW * notifScale
                                val sh = baseH * notifScale
                                val vx = nx - (sw - baseW) * 0.08f
                                val vy = cursorY + m.dp(3f) - (sh - baseH) * 0.5f
                                sink.drawRect(
                                    x = vx,
                                    y = vy,
                                    w = sw,
                                    h = sh,
                                    cornerRadius = m.dp(16f),
                                    borderWidth = 0f,
                                    shadowSoftness = m.dp(10f * lens),
                                    fillColor = NOTIF_RIBBON_BG,
                                    fillAlphaScale = finalAlpha * 0.45f * lens * input.scrollEnergy,
                                    borderColor = p.accentBright,
                                    borderAlphaScale = 0f,
                                    mode = 1f
                                )
                            }

                            val threadH = m.dp(34f) * (1f + (notifScale - 1f) * 0.5f)
                            sink.drawRect(
                                x = nx + m.dp(4f),
                                y = cardCenterY - threadH * 0.5f,
                                w = m.dp(2.5f),
                                h = threadH,
                                cornerRadius = m.dp(1.25f),
                                borderWidth = 0f,
                                shadowSoftness = m.dp(4f * lens * input.scrollEnergy),
                                fillColor = p.accent,
                                fillAlphaScale = finalAlpha * (0.78f + 0.22f * lens)
                            )
                            val titleLine = if (notif.title.isNotEmpty()) notif.title else notif.appName
                            val textLeft = nx + m.dp(15f)
                            val baseTextW = baseW - m.dp(18f)
                            sink.drawText(
                                text = "$titleLine · ${formatRelativeTime(notif.postTimeMillis, input.nowMillis)}",
                                x = textLeft,
                                y = cardCenterY - m.dp(18f) * textZoom,
                                sizePx = m.dp(14.5f),
                                color = p.textPrimary,
                                alphaScale = finalAlpha,
                                bold = true,
                                maxWidthPx = baseTextW,
                                scale = textZoom
                            )
                            if (notif.text.isNotEmpty()) {
                                sink.drawText(
                                    text = notif.text,
                                    x = textLeft,
                                    y = cardCenterY + m.dp(2f) * textZoom,
                                    sizePx = m.dp(13.5f),
                                    color = BRIGHT_BODY,
                                    alphaScale = finalAlpha,
                                    bold = false,
                                    maxWidthPx = baseTextW,
                                    scale = textZoom
                                )
                            }
                        }
                    }
                    cursorY += inlineH
                    }
                }
            }
        }

        if (!input.notificationAccessGranted) {
            val pillH = m.dp(PERM_CARD_HEIGHT_DP)
            val cardAlpha = edgeFadeAlpha(cursorY + m.dp(10f), pillH, listTop, listBottom) * uiAlpha
            if (cardAlpha > 0.01f) {
                emitNotificationPermissionCard(
                    x = m.dp(18f),
                    y = cursorY + m.dp(10f),
                    w = m.width - m.dp(74f),
                    alpha = cardAlpha,
                    p = p,
                    m = m,
                    isPlayStore = input.isPlayStoreDistribution,
                    sink = sink
                )
            }
        } else {
            var otherCount = 0
            for (notif in input.notifications) {
                if (isPackageInFavorites(notif.packageName, input.favorites)) continue
                if (otherCount >= MAX_OTHER_HOME_NOTIFS) break
                if (otherCount == 0) {
                    val hdrH = m.dp(NOTIF_SECTION_HEADER_DP)
                    val hdrAlpha = edgeFadeAlpha(cursorY, hdrH, listTop, listBottom) * uiAlpha
                    if (hdrAlpha > 0.01f) {
                        sink.drawRect(
                            x = m.dp(18f),
                            y = cursorY + m.dp(15f),
                            w = m.dp(4f),
                            h = m.dp(4f),
                            cornerRadius = m.dp(2f),
                            borderWidth = 0f,
                            shadowSoftness = 0f,
                            fillColor = p.accent,
                            fillAlphaScale = hdrAlpha * 0.9f
                        )
                        sink.drawText(
                            text = "NOTIFICATIONS",
                            x = m.dp(28f),
                            y = cursorY + m.dp(9f),
                            sizePx = m.dp(11f),
                            color = p.textMuted,
                            alphaScale = hdrAlpha * 0.9f,
                            bold = true
                        )
                        if (hasClearableOtherNotifications(input)) {
                            val clearW = m.dp(HOME_CLEAR_W_DP)
                            val clearH = m.dp(HOME_CLEAR_H_DP)
                            emitClearAllPill(
                                x = m.width - m.dp(56f) - clearW,
                                y = cursorY + m.dp(5f),
                                w = clearW,
                                h = clearH,
                                alpha = hdrAlpha,
                                p = p,
                                m = m,
                                sink = sink
                            )
                        }
                    }
                    cursorY += hdrH
                }
                otherCount++

                val cardH = m.dp(OTHER_NOTIF_CARD_HEIGHT_DP)
                val nAlpha = edgeFadeAlpha(cursorY, cardH, listTop, listBottom) * uiAlpha
                if (nAlpha > 0.01f) {
                    val swipeX = input.notifSwipeOffsetForKey(notif.key)
                    val swipeFade = (1f - abs(swipeX) / (rowW * 0.55f)).coerceIn(0f, 1f)
                    val finalAlpha = nAlpha * swipeFade
                    if (finalAlpha > 0.01f) {
                        val cardCenterY = cursorY + cardH * 0.5f
                        val lens = focalLensWeight(cardCenterY, focusY, viewportH)
                        val notifScale = notifFocusScale(cardCenterY, focusY, viewportH, input.scrollEnergy)
                        val textZoom = 1f + (notifScale - 1f) * 0.65f
                        val depthShiftX = m.dp(14f) * lens * input.scrollEnergy
                        val baseW = m.width - m.dp(74f)
                        val baseH = cardH - m.dp(8f)
                        val cw = baseW * notifScale
                        val ch = baseH * notifScale
                        val cx = m.dp(18f) + depthShiftX + swipeX - (cw - baseW) * 0.12f
                        val cy = cursorY + m.dp(2f) - (ch - baseH) * 0.5f

                        sink.drawRect(
                            x = cx,
                            y = cy,
                            w = cw,
                            h = ch,
                            cornerRadius = m.dp(20f),
                            borderWidth = 0f,
                            shadowSoftness = m.dp(10f + 14f * lens * input.scrollEnergy),
                            fillColor = NOTIF_RIBBON_BG,
                            fillAlphaScale = finalAlpha * lerp(0.68f, 0.96f, lens * input.scrollEnergy),
                            borderColor = p.accentBright,
                            borderAlphaScale = 0f,
                            mode = 1f
                        )
                        sink.drawRect(
                            x = cx + m.dp(8f),
                            y = cy + m.dp(12f),
                            w = m.dp(2.5f),
                            h = ch - m.dp(24f),
                            cornerRadius = m.dp(1.25f),
                            borderWidth = 0f,
                            shadowSoftness = 0f,
                            fillColor = p.accent,
                            fillAlphaScale = finalAlpha * (0.78f + 0.22f * lens)
                        )
                        val appHeader = if (notif.title.isNotEmpty()) {
                            "${notif.appName} · ${formatRelativeTime(notif.postTimeMillis, input.nowMillis)}"
                        } else {
                            formatRelativeTime(notif.postTimeMillis, input.nowMillis)
                        }
                        val textLeft = cx + m.dp(19f)
                        val baseTextW = baseW - m.dp(32f)
                        sink.drawText(
                            text = appHeader,
                            x = textLeft,
                            y = cy + m.dp(8f) * textZoom,
                            sizePx = m.dp(12.5f),
                            color = p.accent,
                            alphaScale = finalAlpha,
                            bold = true,
                            maxWidthPx = baseTextW,
                            scale = textZoom
                        )
                        if (notif.title.isNotEmpty()) {
                            sink.drawText(
                                text = notif.title,
                                x = textLeft,
                                y = cy + m.dp(25f) * textZoom,
                                sizePx = m.dp(15.5f),
                                color = p.textPrimary,
                                alphaScale = finalAlpha,
                                bold = true,
                                maxWidthPx = baseTextW,
                                scale = textZoom
                            )
                        }
                        if (notif.text.isNotEmpty()) {
                            sink.drawText(
                                text = notif.text,
                                x = textLeft,
                                y = cy + m.dp(45f) * textZoom,
                                sizePx = m.dp(14f),
                                color = BRIGHT_BODY,
                                alphaScale = finalAlpha,
                                bold = false,
                                maxWidthPx = baseTextW,
                                scale = textZoom
                            )
                        }
                    }
                }
                cursorY += cardH
            }
        }
    }

    private fun emitAllAppsHome(
        input: SceneInput,
        baseAlpha: Float,
        uiAlpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val headerY = m.topInset + m.dp(14f) + shiftY

        val backW = m.dp(116f)
        val backH = m.dp(34f)
        sink.drawRect(
            x = m.dp(18f),
            y = headerY,
            w = backW,
            h = backH,
            cornerRadius = backH * 0.5f,
            borderWidth = m.dp(1f),
            shadowSoftness = 0f,
            fillColor = p.glassSurface,
            fillAlphaScale = uiAlpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = uiAlpha
        )
        sink.drawText(
            text = "★ Favorites",
            x = m.dp(18f) + backW * 0.5f,
            y = headerY + m.dp(9f),
            sizePx = m.dp(12.5f),
            color = p.accent,
            alphaScale = uiAlpha,
            bold = true,
            alignCenterX = m.dp(18f) + backW * 0.5f
        )

        emitTopActionIcons(m, p, uiAlpha, headerY, sink)

        val listTop = allAppsTopY(m) + shiftY
        val listBottom = allAppsBottomY(m) + shiftY
        val rowH = m.dp(ROW_HEIGHT_DP)
        val apps = input.apps

        if (apps.isEmpty()) {
            sink.drawText(
                text = "Loading apps...",
                x = m.width * 0.5f,
                y = (listTop + listBottom) * 0.45f,
                sizePx = m.dp(15f),
                color = p.textMuted,
                alphaScale = uiAlpha,
                alignCenterX = m.width * 0.5f
            )
            return
        }

        val scrollY = input.scrollOffsetPx
        val firstIdx = floor(scrollY / rowH).toInt().coerceIn(0, apps.size - 1)
        val visibleRows = floor((listBottom - listTop) / rowH).toInt() + 2
        val lastIdx = (firstIdx + visibleRows).coerceAtMost(apps.size - 1)

        val iconSize = m.dp(40f)
        val rowLeft = m.dp(14f)
        val rowW = m.width - m.dp(70f)

        for (i in firstIdx..lastIdx) {
            val rowTop = listTop + i * rowH - scrollY
            if (rowTop + rowH < listTop || rowTop + rowH * 0.45f > listBottom) continue

            val app = apps[i]
            val isLaunched = app.id == input.launchAppId && input.launchProgress > 0.001f
            val rowAlpha = edgeFadeAlpha(rowTop, rowH, listTop, listBottom) *
                (if (isLaunched) baseAlpha else uiAlpha)
            if (rowAlpha <= 0.01f) continue

            val curLetter = sectionLetter(app)
            val prevLetter = if (i > 0) sectionLetter(apps[i - 1]) else null
            val gutterLetter = if (curLetter != prevLetter) curLetter.toString() else null

            emitAppRowVisual(
                app = app,
                rowLeft = rowLeft,
                rowTop = rowTop,
                rowW = rowW,
                rowH = rowH,
                iconX = rowLeft + m.dp(28f),
                iconSize = iconSize,
                labelX = rowLeft + m.dp(82f),
                gutterLetter = gutterLetter,
                showFavoriteStar = true,
                isFavorite = input.favoriteIds.contains(app.id),
                alpha = rowAlpha,
                input = input,
                sink = sink,
                labelAlphaScale = if (isLaunched) uiAlpha else 1f,
                isLaunched = isLaunched
            )
        }
    }

    private fun emitAppRowVisual(
        app: AppEntry,
        rowLeft: Float,
        rowTop: Float,
        rowW: Float,
        rowH: Float,
        iconX: Float,
        iconSize: Float,
        labelX: Float,
        gutterLetter: String?,
        showFavoriteStar: Boolean,
        isFavorite: Boolean,
        alpha: Float,
        input: SceneInput,
        sink: RenderSink,
        lensScale: Float = 1f,
        labelAlphaScale: Float = 1f,
        isLaunched: Boolean = false
    ) {
        val m = input.metrics
        val p = input.palette
        val isPressed = app.id == input.pressedAppId && !isLaunched
        val pressScale = if (isPressed) 1f - 0.025f * input.pressProgress else 1f
        val lp = if (isLaunched) input.launchProgress.coerceIn(0f, 1f) else 0f
        val launchScale = if (isLaunched) 1f + 0.42f * lp else 1f
        val scale = pressScale * lensScale * launchScale

        if (isPressed && input.pressProgress > 0.01f) {
            sink.drawRect(
                x = rowLeft,
                y = rowTop + m.dp(4f),
                w = rowW,
                h = rowH - m.dp(8f),
                cornerRadius = m.dp(16f),
                borderWidth = 0f,
                shadowSoftness = 0f,
                fillColor = p.glassElevated,
                fillAlphaScale = alpha * input.pressProgress * 0.85f
            )
        }

        if (gutterLetter != null) {
            sink.drawText(
                text = gutterLetter,
                x = rowLeft + m.dp(10f),
                y = rowTop + (rowH - m.dp(16f)) * 0.5f,
                sizePx = m.dp(13f),
                color = p.accent,
                alphaScale = alpha * labelAlphaScale * 0.95f,
                bold = true,
                alignCenterX = rowLeft + m.dp(12f)
            )
        }

        val scaledIcon = iconSize * scale
        val drawIconX = iconX + (iconSize - scaledIcon) * 0.5f
        val drawIconY = rowTop + (rowH - scaledIcon) * 0.5f
        val iconAlpha = if (isLaunched && lp > 0.85f) {
            alpha * (1f - ((lp - 0.85f) / 0.15f)).coerceIn(0f, 1f)
        } else {
            alpha
        }
        if (isLaunched && lp > 0.001f) {
            val haloExpand = m.dp(14f) * lp
            val haloSize = scaledIcon + haloExpand
            val haloAlpha = iconAlpha * (1f - lp * 0.5f)
            sink.drawRect(
                x = drawIconX - haloExpand * 0.5f,
                y = drawIconY - haloExpand * 0.5f,
                w = haloSize,
                h = haloSize,
                cornerRadius = haloSize * input.iconShape.radiusFraction,
                borderWidth = m.dp(2f),
                shadowSoftness = m.dp(14f),
                fillColor = TRANSPARENT,
                fillAlphaScale = 0f,
                borderColor = p.accentBright,
                borderAlphaScale = haloAlpha
            )
        }
        sink.drawIcon(
            appId = app.id,
            x = drawIconX,
            y = drawIconY,
            w = scaledIcon,
            h = scaledIcon,
            cornerRadius = scaledIcon * input.iconShape.radiusFraction,
            alpha = iconAlpha
        )

        val rightReserved = if (showFavoriteStar) m.dp(46f) else m.dp(8f)
        val invariantLabelW = (m.width - m.dp(70f) - m.dp(60f) - rightReserved).coerceAtLeast(m.dp(120f))
        sink.drawText(
            text = app.label,
            x = labelX,
            y = rowTop + (rowH - m.dp(20f)) * 0.5f,
            sizePx = m.dp(16f),
            color = p.textPrimary,
            alphaScale = alpha * labelAlphaScale,
            bold = false,
            maxWidthPx = invariantLabelW
        )

        if (showFavoriteStar) {
            val starSize = m.dp(34f)
            val starX = rowLeft + rowW - starSize - m.dp(2f)
            val starY = rowTop + (rowH - starSize) * 0.5f
            if (isFavorite) {
                sink.drawRect(
                    x = starX,
                    y = starY,
                    w = starSize,
                    h = starSize,
                    cornerRadius = starSize * 0.5f,
                    borderWidth = m.dp(1f),
                    shadowSoftness = 0f,
                    fillColor = p.glassElevated,
                    fillAlphaScale = alpha * labelAlphaScale * 0.7f,
                    borderColor = p.accent,
                    borderAlphaScale = alpha * labelAlphaScale * 0.45f
                )
            }
            sink.drawText(
                text = if (isFavorite) "★" else "☆",
                x = starX + starSize * 0.5f,
                y = starY + m.dp(7f),
                sizePx = m.dp(16.5f),
                color = if (isFavorite) p.accent else p.textSecondary,
                alphaScale = alpha * labelAlphaScale * if (isFavorite) 1f else 0.75f,
                bold = true,
                alignCenterX = starX + starSize * 0.5f
            )
        }
    }

    private fun emitAlphabetWaveRail(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val railW = m.dp(34f)
        val baseRailX = m.width - m.dp(38f)
        val railTop = waveRailTopY(m) + shiftY
        val railH = waveRailHeight(m)
        val step = railH / WAVE_SYMBOLS.length

        sink.drawRect(
            x = baseRailX,
            y = railTop - m.dp(8f),
            w = railW,
            h = railH + m.dp(16f),
            cornerRadius = m.dp(12f),
            borderWidth = m.dp(1f),
            shadowSoftness = m.dp(8f),
            fillColor = RAIL_BG,
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha * 1.2f
        )

        val fingerY = input.waveFingerY + shiftY
        val sigma = 58f * m.density
        val rasterSizePx = m.dp(24f)

        for (i in WAVE_SYMBOLS.indices) {
            val ch = WAVE_SYMBOLS[i]
            val itemY = railTop + i * step
            val itemCenterY = itemY + step * 0.5f
            val peakFactor = wavePeakFactor(itemCenterY, fingerY, input.waveProgress, m.density)
            val waveShift = -44f * m.density * peakFactor
            val dist = itemCenterY - fingerY
            val spreadY = if (input.waveProgress > 0.005f) {
                (dist / sigma) * exp(-(dist * dist) / (2f * sigma * sigma)) * m.dp(14f) * input.waveProgress
            } else {
                0f
            }
            val isActive = input.waveSymbol == ch ||
                (input.homeMode == HomeViewMode.FAVORITES && ch == '★' && input.waveSymbol == null)

            val baseDp = if (isActive || ch == '★') 15.5f else 14f
            val textScale = lerp(baseDp / 24f, 1f, peakFactor)
            val drawnSizePx = rasterSizePx * textScale
            val textY = itemCenterY + spreadY - drawnSizePx * 0.56f

            sink.drawText(
                text = ch.toString(),
                x = baseRailX + railW * 0.5f + waveShift,
                y = textY,
                sizePx = rasterSizePx,
                color = if (isActive || peakFactor > 0.35f) p.accentBright else PURE_WHITE,
                alphaScale = alpha,
                bold = true,
                alignCenterX = baseRailX + railW * 0.5f + waveShift,
                scale = textScale
            )
        }
    }

    private fun emitWaveBubble(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val active = input.waveSymbol ?: return
        val m = input.metrics
        val p = input.palette
        val baseRailX = m.width - m.dp(38f)
        val railTop = waveRailTopY(m) + shiftY
        val railH = waveRailHeight(m)

        val bubbleSize = m.dp(62f)
        val bubbleX = baseRailX - m.dp(50f) - bubbleSize
        val bubbleY = (input.waveFingerY + shiftY - bubbleSize * 0.5f)
            .coerceIn(railTop - m.dp(8f), railTop + railH - bubbleSize + m.dp(8f))

        sink.drawRect(
            x = bubbleX,
            y = bubbleY,
            w = bubbleSize,
            h = bubbleSize,
            cornerRadius = m.dp(16f),
            borderWidth = m.dp(1.5f),
            shadowSoftness = m.dp(14f),
            fillColor = POPUP_CARD_BG,
            fillAlphaScale = alpha * input.waveProgress,
            borderColor = p.accentBright,
            borderAlphaScale = alpha * input.waveProgress * 0.9f
        )
        sink.drawText(
            text = active.toString(),
            x = bubbleX + bubbleSize * 0.5f,
            y = bubbleY + m.dp(14f),
            sizePx = m.dp(27f),
            color = p.accentBright,
            alphaScale = alpha * input.waveProgress,
            bold = true,
            alignCenterX = bubbleX + bubbleSize * 0.5f
        )
    }

    private fun emitScrollSettingsIcon(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val reveal = settingsReveal(input)
        if (reveal <= 0.02f) return
        val m = input.metrics
        val p = input.palette
        val baseSize = m.dp(SETTINGS_ICON_DP)
        val scale = lerp(0.75f, 1f, reveal)
        val drawSize = baseSize * scale
        val baseX = m.dp(18f)
        val baseY = settingsIconTopY(m) + (1f - reveal) * m.dp(16f) + shiftY
        val cx = baseX + baseSize * 0.5f
        val cy = baseY + baseSize * 0.5f

        sink.drawRect(
            x = cx - drawSize * 0.5f,
            y = cy - drawSize * 0.5f,
            w = drawSize,
            h = drawSize,
            cornerRadius = reveal * 0.9f,
            borderWidth = 0f,
            shadowSoftness = 0f,
            fillColor = p.accent,
            fillAlphaScale = alpha * reveal,
            borderColor = p.glassElevated,
            borderAlphaScale = alpha * reveal * 0.92f,
            mode = 3f
        )
    }

    private fun emitAppPopup(
        input: SceneInput,
        alpha: Float,
        sink: RenderSink
    ) {
        val app = input.popupApp ?: return
        val m = input.metrics
        val p = input.palette

        reusablePopupScrim[0] = 0.01f
        reusablePopupScrim[1] = 0.02f
        reusablePopupScrim[2] = 0.04f
        reusablePopupScrim[3] = 0.74f * alpha
        sink.drawRect(0f, 0f, m.width, m.height, 0f, 0f, 0f, reusablePopupScrim)

        val cardX = m.dp(22f)
        val cardW = m.width - m.dp(44f)
        val cardH = computePopupHeight(input)
        val cardY = ((m.height - cardH) * 0.45f) + (1f - input.popupProgress) * m.dp(20f)

        sink.drawRect(
            x = cardX,
            y = cardY,
            w = cardW,
            h = cardH,
            cornerRadius = m.dp(16f),
            borderWidth = m.dp(1.2f),
            shadowSoftness = m.dp(24f),
            fillColor = POPUP_CARD_BG,
            fillAlphaScale = alpha,
            borderColor = POPUP_BORDER,
            borderAlphaScale = alpha
        )

        var cy = cardY + m.dp(18f)
        val popIconSize = m.dp(44f)
        sink.drawIcon(
            app.id,
            cardX + m.dp(18f),
            cy,
            popIconSize,
            popIconSize,
            popIconSize * input.iconShape.radiusFraction,
            alpha
        )
        sink.drawText(
            text = app.label,
            x = cardX + m.dp(74f),
            y = cy + m.dp(10f),
            sizePx = m.dp(19f),
            color = p.textPrimary,
            alphaScale = alpha,
            bold = true,
            maxWidthPx = cardW - m.dp(96f)
        )
        cy += m.dp(60f)

        // Prominent accented Favorite / Unfavorite button
        val itemH = m.dp(POPUP_ROW_DP)
        val favLabel = if (input.popupIsFavorite) "★  Remove from Favorites" else "☆  Add to Favorites"
        reusableFavBg[0] = p.accent[0]
        reusableFavBg[1] = p.accent[1]
        reusableFavBg[2] = p.accent[2]
        reusableFavBg[3] = 0.18f
        emitPopupRow(
            x = cardX + m.dp(14f),
            y = cy,
            w = cardW - m.dp(28f),
            h = itemH,
            label = favLabel,
            color = p.accent,
            fill = reusableFavBg,
            border = p.accent,
            alpha = alpha,
            m = m,
            sink = sink
        )
        cy += itemH + m.dp(8f)

        val clearableCount = popupClearableCount(input)
        if (clearableCount > 0) {
            emitPopupRow(
                x = cardX + m.dp(14f),
                y = cy,
                w = cardW - m.dp(28f),
                h = itemH,
                label = "Clear all notifications ($clearableCount)",
                color = p.accent,
                fill = POPUP_ROW_BG,
                border = p.accent,
                alpha = alpha,
                m = m,
                sink = sink
            )
            cy += itemH + m.dp(8f)
        }

        for (shortcut in input.popupShortcuts) {
            emitPopupRow(
                x = cardX + m.dp(14f),
                y = cy,
                w = cardW - m.dp(28f),
                h = itemH,
                label = shortcut.shortLabel,
                color = p.textPrimary,
                fill = POPUP_ROW_BG,
                border = TRANSPARENT,
                alpha = alpha,
                m = m,
                sink = sink
            )
            cy += itemH + m.dp(8f)
        }

        var nShown = 0
        if (!app.isPinnedShortcut) {
            for (notif in input.notifications) {
                if (notif.packageName != app.packageName) continue
                if (nShown >= 2) break
                nShown++
                val label = notif.title.ifEmpty { notif.text }
                emitPopupRow(
                    x = cardX + m.dp(14f),
                    y = cy,
                    w = cardW - m.dp(28f),
                    h = itemH,
                    label = "Alert: $label",
                    color = p.textSecondary,
                    fill = POPUP_ROW_BG,
                    border = TRANSPARENT,
                    alpha = alpha,
                    m = m,
                    sink = sink
                )
                cy += itemH + m.dp(8f)
            }
        }

        val halfW = (cardW - m.dp(36f)) * 0.5f
        emitPopupRow(
            x = cardX + m.dp(14f),
            y = cy,
            w = halfW,
            h = itemH,
            label = "App info",
            color = p.textPrimary,
            fill = POPUP_ROW_BG,
            border = TRANSPARENT,
            alpha = alpha,
            m = m,
            sink = sink,
            centered = true
        )
        emitPopupRow(
            x = cardX + m.dp(22f) + halfW,
            y = cy,
            w = halfW,
            h = itemH,
            label = if (app.isPinnedShortcut) "Remove" else "Uninstall",
            color = p.textSecondary,
            fill = POPUP_ROW_BG,
            border = TRANSPARENT,
            alpha = alpha,
            m = m,
            sink = sink,
            centered = true
        )
    }

    private fun emitPopupRow(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        label: String,
        color: FloatArray,
        fill: FloatArray,
        border: FloatArray,
        alpha: Float,
        m: Metrics,
        sink: RenderSink,
        centered: Boolean = false
    ) {
        sink.drawRect(
            x = x,
            y = y,
            w = w,
            h = h,
            cornerRadius = m.dp(10f),
            borderWidth = if (border[3] > 0f) m.dp(1f) else 0f,
            shadowSoftness = 0f,
            fillColor = fill,
            fillAlphaScale = alpha,
            borderColor = border,
            borderAlphaScale = alpha * 0.55f
        )
        sink.drawText(
            text = label,
            x = if (centered) x + w * 0.5f else x + m.dp(16f),
            y = y + m.dp(14f),
            sizePx = m.dp(15f),
            color = color,
            alphaScale = alpha,
            bold = true,
            maxWidthPx = w - m.dp(28f),
            alignCenterX = if (centered) x + w * 0.5f else null
        )
    }

    private fun emitTopActionIcons(
        m: Metrics,
        p: ThemePalette,
        alpha: Float,
        y: Float,
        sink: RenderSink
    ) {
        val iconSize = m.dp(LOCK_ICON_DP)
        val lockX = m.width - m.dp(18f) - iconSize
        val cameraX = lockX - m.dp(CAMERA_LOCK_GAP_DP) - iconSize
        emitHeaderGlyphIcon(cameraX, y, iconSize, 4f, p, alpha, sink)
        emitHeaderGlyphIcon(lockX, y, iconSize, 2f, p, alpha, sink)
    }

    private fun emitHeaderGlyphIcon(
        x: Float,
        y: Float,
        size: Float,
        mode: Float,
        p: ThemePalette,
        alpha: Float,
        sink: RenderSink
    ) {
        sink.drawRect(
            x = x,
            y = y,
            w = size,
            h = size,
            cornerRadius = size * 0.5f,
            borderWidth = 0f,
            shadowSoftness = 0f,
            fillColor = p.textSecondary,
            fillAlphaScale = alpha * 0.92f,
            borderColor = p.glassSurface,
            borderAlphaScale = alpha * 0.85f,
            mode = mode
        )
    }

    private fun emitClearAllPill(
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        alpha: Float,
        p: ThemePalette,
        m: Metrics,
        sink: RenderSink
    ) {
        sink.drawRect(
            x = x,
            y = y,
            w = w,
            h = h,
            cornerRadius = h * 0.5f,
            borderWidth = m.dp(0.8f),
            shadowSoftness = 0f,
            fillColor = p.glassSurface,
            fillAlphaScale = alpha * 0.88f,
            borderColor = p.accent,
            borderAlphaScale = alpha * 0.45f
        )
        sink.drawText(
            text = "Clear all",
            x = x + w * 0.5f,
            y = y + (h - m.dp(13.5f)) * 0.5f,
            sizePx = m.dp(11.5f),
            color = p.accent,
            alphaScale = alpha,
            bold = true,
            alignCenterX = x + w * 0.5f
        )
    }

    private fun emitNotificationPermissionCard(
        x: Float,
        y: Float,
        w: Float,
        alpha: Float,
        p: ThemePalette,
        m: Metrics,
        isPlayStore: Boolean,
        sink: RenderSink
    ) {
        val cardH = m.dp(PERM_CARD_HEIGHT_DP)
        sink.drawRect(
            x = x,
            y = y,
            w = w,
            h = cardH,
            cornerRadius = m.dp(16f),
            borderWidth = m.dp(1f),
            shadowSoftness = m.dp(10f),
            fillColor = p.glassSurface,
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha
        )
        sink.drawText(
            text = "Enable notification access",
            x = x + m.dp(16f),
            y = y + m.dp(11f),
            sizePx = m.dp(14.5f),
            color = p.accent,
            alphaScale = alpha,
            bold = true,
            maxWidthPx = w - m.dp(32f)
        )
        val subtitle = if (isPlayStore) {
            "Show alerts on Home & Lock · 100% on-device, zero Internet"
        } else {
            "Android 13+: tap Settings first, then Unlock (⋮ → Allow restricted)"
        }
        sink.drawText(
            text = subtitle,
            x = x + m.dp(16f),
            y = y + m.dp(31f),
            sizePx = m.dp(11.5f),
            color = p.textSecondary,
            alphaScale = alpha,
            bold = false,
            maxWidthPx = w - m.dp(32f)
        )

        val btnY = y + m.dp(56f)
        val btnH = m.dp(36f)
        if (isPlayStore) {
            val fullW = w - m.dp(32f)
            val leftX = x + m.dp(16f)
            sink.drawRect(
                x = leftX,
                y = btnY,
                w = fullW,
                h = btnH,
                cornerRadius = m.dp(10f),
                borderWidth = m.dp(1f),
                shadowSoftness = 0f,
                fillColor = p.glassElevated,
                fillAlphaScale = alpha,
                borderColor = p.accent,
                borderAlphaScale = alpha * 0.55f
            )
            sink.drawText(
                text = "Grant Notification Access",
                x = leftX + fullW * 0.5f,
                y = btnY + m.dp(9f),
                sizePx = m.dp(12.5f),
                color = p.accent,
                alphaScale = alpha,
                bold = true,
                alignCenterX = leftX + fullW * 0.5f
            )
            return
        }

        val btnW = (w - m.dp(40f)) * 0.5f
        val leftX = x + m.dp(16f)
        val rightX = leftX + btnW + m.dp(8f)

        sink.drawRect(
            x = leftX,
            y = btnY,
            w = btnW,
            h = btnH,
            cornerRadius = m.dp(10f),
            borderWidth = m.dp(1f),
            shadowSoftness = 0f,
            fillColor = p.glassElevated,
            fillAlphaScale = alpha,
            borderColor = p.accent,
            borderAlphaScale = alpha * 0.5f
        )
        sink.drawText(
            text = "1. Settings",
            x = leftX + btnW * 0.5f,
            y = btnY + m.dp(9f),
            sizePx = m.dp(12.5f),
            color = p.accent,
            alphaScale = alpha,
            bold = true,
            alignCenterX = leftX + btnW * 0.5f
        )

        sink.drawRect(
            x = rightX,
            y = btnY,
            w = btnW,
            h = btnH,
            cornerRadius = m.dp(10f),
            borderWidth = m.dp(1f),
            shadowSoftness = 0f,
            fillColor = p.glassElevated,
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha
        )
        sink.drawText(
            text = "2. Unlock (⋮)",
            x = rightX + btnW * 0.5f,
            y = btnY + m.dp(9f),
            sizePx = m.dp(12.5f),
            color = p.textPrimary,
            alphaScale = alpha,
            bold = true,
            alignCenterX = rightX + btnW * 0.5f
        )
    }

    private fun emitDiagnosticsPill(input: SceneInput, sink: RenderSink) {
        val m = input.metrics
        val p = input.palette
        val t = input.telemetry
        val text = if (t.isIdle) {
            "0 FPS · IDLE"
        } else {
            val tenths = (t.lastFrameMicros / 100L).coerceAtLeast(1L)
            "${t.fps} FPS · ${tenths / 10}.${tenths % 10}ms"
        }
        val pillW = m.dp(116f)
        val pillH = m.dp(22f)
        val homeCenterX = (m.dp(140f) + (m.width - m.dp(120f))) * 0.5f
        val centerX = lerp(m.width * 0.5f, homeCenterX, input.unlockProgress.coerceIn(0f, 1f))
        val pillX = centerX - pillW * 0.5f
        val pillY = m.topInset + lerp(m.dp(6f), m.dp(18f), input.unlockProgress.coerceIn(0f, 1f))
        sink.drawRect(
            x = pillX,
            y = pillY,
            w = pillW,
            h = pillH,
            cornerRadius = pillH * 0.5f,
            borderWidth = m.dp(1f),
            shadowSoftness = 0f,
            fillColor = p.glassElevated,
            fillAlphaScale = 0.9f,
            borderColor = if (t.isIdle) p.hairlineBorder else p.accent,
            borderAlphaScale = 0.8f
        )
        sink.drawText(
            text = text,
            x = centerX,
            y = pillY + m.dp(4f),
            sizePx = m.dp(10.5f),
            color = if (t.isIdle) p.textMuted else p.accent,
            bold = true,
            alignCenterX = centerX
        )
    }

    fun hitTest(input: SceneInput, x: Float, y: Float): HitTarget {
        val m = input.metrics

        if (input.unlockProgress < 0.5f) {
            val stackTop = lockNotifStackTop(m)
            val cardX = m.dp(18f)
            val cardW = m.width - m.dp(36f)
            if (input.notificationAccessGranted && input.notifications.any { it.isClearable }) {
                val clearW = m.dp(LOCK_CLEAR_W_DP)
                val clearH = m.dp(LOCK_CLEAR_H_DP)
                val clearX = cardX + cardW - clearW
                val clearY = stackTop - m.dp(LOCK_CLEAR_TOP_OFFSET_DP)
                val pad = m.dp(8f)
                if (x in (clearX - pad)..(clearX + clearW + pad) &&
                    y in (clearY - pad)..(clearY + clearH + pad)
                ) {
                    return HitTarget.ClearAllNotifications
                }
            }
            val clockTop = m.topInset + m.dp(56f)
            val clockBottom = clockTop + m.dp(124f)
            if (y in clockTop..clockBottom && x in m.dp(16f)..(m.width * 0.85f)) {
                return HitTarget.LockClock
            }
            if (!input.notificationAccessGranted) {
                return hitTestPermissionCard(cardX, stackTop, cardW, m, x, y, input.isPlayStoreDistribution)
                    ?: HitTarget.UnlockArea
            } else if (input.notifications.isNotEmpty()) {
                val cardH = m.dp(NOTIF_CARD_HEIGHT_DP)
                val gap = m.dp(NOTIF_CARD_GAP_DP)
                val maxCards = min(maxVisibleNotifs(m, stackTop), input.notifications.size)
                for (i in 0 until maxCards) {
                    val cy = stackTop + i * (cardH + gap)
                    if (x in cardX..(cardX + cardW) && y in cy..(cy + cardH)) {
                        return HitTarget.NotificationCard(i, input.notifications[i])
                    }
                }
            }
            return HitTarget.UnlockArea
        }

        if (input.popupApp != null && input.popupProgress > 0.5f) {
            return hitTestPopup(input, x, y)
        }

        val lockY = m.topInset + if (input.homeMode == HomeViewMode.FAVORITES) m.dp(16f) else m.dp(14f)
        val iconSize = m.dp(LOCK_ICON_DP)
        val lockX = m.width - m.dp(18f) - iconSize
        val cameraX = lockX - m.dp(CAMERA_LOCK_GAP_DP) - iconSize
        val topIconPad = m.dp(6f)
        if (y in (lockY - topIconPad)..(lockY + iconSize + topIconPad)) {
            if (x in (lockX - topIconPad)..(lockX + iconSize + topIconPad)) {
                return HitTarget.LockButton
            }
            if (x in (cameraX - topIconPad)..(cameraX + iconSize + topIconPad)) {
                return HitTarget.CameraButton(
                    centerX = cameraX + iconSize * 0.5f,
                    centerY = lockY + iconSize * 0.5f,
                    sizePx = iconSize
                )
            }
        }

        if (input.homeMode != HomeViewMode.FAVORITES) {
            val backW = m.dp(116f)
            val backH = m.dp(34f)
            if (x in m.dp(18f)..(m.dp(18f) + backW) && y in lockY..(lockY + backH)) {
                return HitTarget.FavoritesBackPill
            }
        }

        if (input.homeMode == HomeViewMode.FAVORITES && settingsReveal(input) > 0.25f) {
            val gearSize = m.dp(SETTINGS_ICON_DP)
            val gearX = m.dp(18f)
            val gearY = settingsIconTopY(m)
            val pad = m.dp(6f)
            if (x in (gearX - pad)..(gearX + gearSize + pad) &&
                y in (gearY - pad)..(gearY + gearSize + pad)
            ) {
                return HitTarget.SettingsIcon
            }
        }

        if (input.apps.isNotEmpty() && x >= m.width - m.dp(50f)) {
            val railTop = waveRailTopY(m)
            val railH = waveRailHeight(m)
            if (y in (railTop - m.dp(14f))..(railTop + railH + m.dp(14f))) {
                val frac = ((y - railTop) / railH).coerceIn(0f, 0.9999f)
                val symbol = WAVE_SYMBOLS[(frac * WAVE_SYMBOLS.length).toInt()]
                val scrollTarget = if (symbol == '★') {
                    0f
                } else {
                    val idx = findFirstAppIndexForLetter(input.apps, symbol)
                    val viewportH = (allAppsBottomY(m) - allAppsTopY(m)).coerceAtLeast(1f)
                    val maxAll = max(0f, input.apps.size * m.dp(ROW_HEIGHT_DP) - viewportH)
                    (idx * m.dp(ROW_HEIGHT_DP)).coerceIn(0f, maxAll)
                }
                return HitTarget.WaveItem(symbol, scrollTarget)
            }
        }

        return when (input.homeMode) {
            HomeViewMode.FAVORITES -> hitTestFavorites(input, x, y)
            HomeViewMode.ALL_APPS -> hitTestAllApps(input, x, y)
        }
    }

    private fun hitTestPermissionCard(
        cardX: Float,
        cardY: Float,
        cardW: Float,
        m: Metrics,
        x: Float,
        y: Float,
        isPlayStore: Boolean
    ): HitTarget? {
        val cardH = m.dp(PERM_CARD_HEIGHT_DP)
        if (x !in cardX..(cardX + cardW) || y !in cardY..(cardY + cardH)) return null
        if (isPlayStore) {
            return HitTarget.NotificationPermissionPill
        }
        val btnW = (cardW - m.dp(40f)) * 0.5f
        val leftX = cardX + m.dp(16f)
        val rightX = leftX + btnW + m.dp(8f)
        return if (x >= rightX - m.dp(4f)) {
            HitTarget.OpenSelfAppInfo
        } else {
            HitTarget.NotificationPermissionPill
        }
    }

    private fun hitTestFavorites(input: SceneInput, x: Float, y: Float): HitTarget {
        val m = input.metrics
        val listTop = favoritesTopY(m)
        val listBottom = favoritesBottomY(m)
        if (y !in listTop..listBottom) return HitTarget.None

        val rowH = m.dp(ROW_HEIGHT_DP)
        val inlineH = m.dp(INLINE_NOTIF_HEIGHT_DP)
        val iconSize = m.dp(40f)
        val rowLeft = m.dp(16f)
        var cursorY = listTop - input.scrollOffsetPx

        for ((idx, app) in input.favorites.withIndex()) {
            if (y in cursorY..(cursorY + rowH) && x < m.width - m.dp(50f)) {
                return HitTarget.AppRow(
                    index = idx,
                    app = app,
                    isFavoriteList = true,
                    iconCenterX = rowLeft + m.dp(6f) + iconSize * 0.5f,
                    iconCenterY = cursorY + rowH * 0.5f,
                    iconSizePx = iconSize
                )
            }
            cursorY += rowH

            var shown = 0
            if (!app.isPinnedShortcut) {
                for (notif in input.notifications) {
                    if (notif.packageName != app.packageName) continue
                    if (shown >= MAX_INLINE_PER_APP) break
                    shown++
                    if (y in cursorY..(cursorY + inlineH) && x in m.dp(66f)..(m.width - m.dp(50f))) {
                        return HitTarget.InlineNotification(notif)
                    }
                    cursorY += inlineH
                }
            }
        }

        if (!input.notificationAccessGranted) {
            val permHit = hitTestPermissionCard(
                cardX = m.dp(18f),
                cardY = cursorY + m.dp(10f),
                cardW = m.width - m.dp(74f),
                m = m,
                x = x,
                y = y,
                isPlayStore = input.isPlayStoreDistribution
            )
            if (permHit != null) return permHit
        } else {
            var otherCount = 0
            for (notif in input.notifications) {
                if (isPackageInFavorites(notif.packageName, input.favorites)) continue
                if (otherCount >= MAX_OTHER_HOME_NOTIFS) break
                if (otherCount == 0) {
                    val hdrH = m.dp(NOTIF_SECTION_HEADER_DP)
                    if (hasClearableOtherNotifications(input)) {
                        val clearW = m.dp(HOME_CLEAR_W_DP)
                        val clearX = m.width - m.dp(56f) - clearW
                        if (x in (clearX - m.dp(8f))..(clearX + clearW + m.dp(6f)) &&
                            y in (cursorY - m.dp(4f))..(cursorY + hdrH + m.dp(4f))
                        ) {
                            return HitTarget.ClearNonFavoriteNotifications
                        }
                    }
                    cursorY += hdrH
                }
                otherCount++
                val cardH = m.dp(OTHER_NOTIF_CARD_HEIGHT_DP)
                if (y in cursorY..(cursorY + cardH) && x in m.dp(18f)..(m.width - m.dp(54f))) {
                    return HitTarget.InlineNotification(notif)
                }
                cursorY += cardH
            }
        }
        return HitTarget.None
    }

    private fun hitTestAllApps(input: SceneInput, x: Float, y: Float): HitTarget {
        val m = input.metrics
        val listTop = allAppsTopY(m)
        val listBottom = allAppsBottomY(m)
        if (y !in listTop..listBottom || input.apps.isEmpty() || x >= m.width - m.dp(50f)) {
            return HitTarget.None
        }
        val rowH = m.dp(ROW_HEIGHT_DP)
        val idx = floor((y - listTop + input.scrollOffsetPx) / rowH).toInt()
        if (idx in input.apps.indices) {
            val app = input.apps[idx]
            val rowLeft = m.dp(14f)
            val rowW = m.width - m.dp(70f)
            val starX = rowLeft + rowW - m.dp(40f)
            if (x >= starX) {
                return HitTarget.AppFavoriteToggle(app)
            }
            val iconSize = m.dp(40f)
            val rowTop = listTop + idx * rowH - input.scrollOffsetPx
            return HitTarget.AppRow(
                index = idx,
                app = app,
                isFavoriteList = false,
                iconCenterX = rowLeft + m.dp(28f) + iconSize * 0.5f,
                iconCenterY = rowTop + rowH * 0.5f,
                iconSizePx = iconSize
            )
        }
        return HitTarget.None
    }

    private fun hitTestPopup(input: SceneInput, x: Float, y: Float): HitTarget {
        val app = input.popupApp ?: return HitTarget.PopupScrim
        val m = input.metrics
        val cardX = m.dp(22f)
        val cardW = m.width - m.dp(44f)
        val cardH = computePopupHeight(input)
        val cardY = (m.height - cardH) * 0.45f
        if (x !in cardX..(cardX + cardW) || y !in cardY..(cardY + cardH)) {
            return HitTarget.PopupScrim
        }

        var cy = cardY + m.dp(78f)
        val itemH = m.dp(POPUP_ROW_DP)
        if (y in cy..(cy + itemH)) return HitTarget.PopupToggleFavorite(app)
        cy += itemH + m.dp(8f)

        if (popupClearableCount(input) > 0) {
            if (y in cy..(cy + itemH)) return HitTarget.PopupClearAppNotifications(app)
            cy += itemH + m.dp(8f)
        }

        for (shortcut in input.popupShortcuts) {
            if (y in cy..(cy + itemH)) return HitTarget.PopupShortcut(shortcut)
            cy += itemH + m.dp(8f)
        }

        var nShown = 0
        if (!app.isPinnedShortcut) {
            for (notif in input.notifications) {
                if (notif.packageName != app.packageName) continue
                if (nShown >= 2) break
                nShown++
                if (y in cy..(cy + itemH)) return HitTarget.PopupNotification(notif)
                cy += itemH + m.dp(8f)
            }
        }

        if (y in cy..(cy + itemH)) {
            val halfW = (cardW - m.dp(36f)) * 0.5f
            return if (x < cardX + m.dp(18f) + halfW) {
                HitTarget.PopupAppInfo(app)
            } else {
                HitTarget.PopupUninstall(app)
            }
        }
        return HitTarget.None
    }

    private fun computeFavoritesContentHeight(input: SceneInput): Float {
        val m = input.metrics
        var h = 0f
        for (app in input.favorites) {
            h += m.dp(ROW_HEIGHT_DP)
            if (!app.isPinnedShortcut) {
                var shown = 0
                for (notif in input.notifications) {
                    if (notif.packageName == app.packageName && shown < MAX_INLINE_PER_APP) {
                        shown++
                        h += m.dp(INLINE_NOTIF_HEIGHT_DP)
                    }
                }
            }
        }
        if (!input.notificationAccessGranted) {
            h += m.dp(PERM_CARD_HEIGHT_DP + 16f)
        } else {
            var other = 0
            for (notif in input.notifications) {
                if (!isPackageInFavorites(notif.packageName, input.favorites) && other < MAX_OTHER_HOME_NOTIFS) {
                    if (other == 0) h += m.dp(NOTIF_SECTION_HEADER_DP)
                    other++
                    h += m.dp(OTHER_NOTIF_CARD_HEIGHT_DP)
                }
            }
        }
        val viewportH = (favoritesBottomY(m) - favoritesTopY(m)).coerceAtLeast(1f)
        return max(h + m.dp(MIN_SCROLL_OVERSHOOT_DP), viewportH + m.dp(MIN_SCROLL_OVERSHOOT_DP))
    }

    private fun popupClearableCount(input: SceneInput): Int {
        val popupApp = input.popupApp ?: return 0
        if (popupApp.isPinnedShortcut) return 0
        val pkg = popupApp.packageName
        var count = 0
        for (notif in input.notifications) {
            if (notif.packageName == pkg && notif.isClearable) count++
        }
        return count
    }

    private fun hasClearableOtherNotifications(input: SceneInput): Boolean {
        for (notif in input.notifications) {
            if (notif.isClearable && !isPackageInFavorites(notif.packageName, input.favorites)) {
                return true
            }
        }
        return false
    }

    private fun computePopupHeight(input: SceneInput): Float {
        val m = input.metrics
        var rows = 2 + input.popupShortcuts.size + if (popupClearableCount(input) > 0) 1 else 0
        var nShown = 0
        val popupApp = input.popupApp
        if (popupApp != null && !popupApp.isPinnedShortcut) {
            val pkg = popupApp.packageName
            for (notif in input.notifications) {
                if (notif.packageName == pkg && nShown < 2) {
                    nShown++
                    rows++
                }
            }
        }
        return m.dp(92f) + rows * (m.dp(POPUP_ROW_DP) + m.dp(8f)) + m.dp(10f)
    }

    private fun edgeFadeAlpha(rowTop: Float, rowH: Float, listTop: Float, listBottom: Float): Float {
        if (rowTop + rowH < listTop || rowTop + rowH * 0.45f > listBottom) return 0f
        val topFade = ((rowTop + rowH * 0.55f - listTop) / (rowH * 0.35f)).coerceIn(0f, 1f)
        val botFade = ((listBottom - (rowTop + rowH * 0.72f)) / (rowH * 0.38f)).coerceIn(0f, 1f)
        return min(topFade, botFade)
    }

    private fun isPackageInFavorites(pkg: String, favorites: List<AppEntry>): Boolean {
        for (fav in favorites) {
            if (!fav.isPinnedShortcut && fav.packageName == pkg) return true
        }
        return false
    }

    private fun sectionLetter(app: AppEntry): Char {
        val first = app.sortKey.firstOrNull()?.uppercaseChar() ?: '#'
        return if (first in 'A'..'Z') first else '#'
    }

    private fun lockNotifStackTop(m: Metrics): Float = m.topInset + m.dp(202f)

    private fun maxVisibleNotifs(m: Metrics, stackTop: Float): Int {
        val available = m.height - m.bottomInset - m.dp(62f) - stackTop
        val unit = m.dp(NOTIF_CARD_HEIGHT_DP + NOTIF_CARD_GAP_DP)
        return floor(available / unit).toInt().coerceIn(0, 5)
    }

    private fun settingsReveal(input: SceneInput): Float {
        val m = input.metrics
        return ((input.scrollOffsetPx - m.dp(16f)) / m.dp(48f)).coerceIn(0f, 1f)
    }

    private fun settingsIconTopY(m: Metrics): Float = m.height - m.bottomInset - m.dp(18f + SETTINGS_ICON_DP)

    private fun favoritesTopY(m: Metrics): Float = m.topInset + m.dp(104f)
    private fun favoritesBottomY(m: Metrics): Float = m.height - m.bottomInset - m.dp(18f)
    private fun allAppsTopY(m: Metrics): Float = m.topInset + m.dp(64f)
    private fun allAppsBottomY(m: Metrics): Float = m.height - m.bottomInset - m.dp(18f)

    private fun waveRailTopY(m: Metrics): Float = m.topInset + m.dp(88f)
    private fun waveRailHeight(m: Metrics): Float =
        (m.height - m.bottomInset - m.dp(24f) - waveRailTopY(m)).coerceAtLeast(m.dp(180f))

    private val reusablePopupScrim = FloatArray(4)
    private val reusableFavBg = FloatArray(4)

    companion object {
        const val ROW_HEIGHT_DP = 56f
        const val INLINE_NOTIF_HEIGHT_DP = 56f
        private const val OTHER_NOTIF_CARD_HEIGHT_DP = 76f
        private const val NOTIF_SECTION_HEADER_DP = 34f
        private const val HOME_CLEAR_W_DP = 74f
        private const val HOME_CLEAR_H_DP = 24f
        private const val LOCK_CLEAR_W_DP = 80f
        private const val LOCK_CLEAR_H_DP = 26f
        private const val LOCK_CLEAR_TOP_OFFSET_DP = 32f
        private const val MIN_SCROLL_OVERSHOOT_DP = 92f
        private const val LOCK_ICON_DP = 30f
        private const val CAMERA_LOCK_GAP_DP = 20f
        private const val SETTINGS_ICON_DP = 34f
        private const val NOTIF_CARD_HEIGHT_DP = 84f
        private const val NOTIF_CARD_GAP_DP = 10f
        private const val POPUP_ROW_DP = 50f
        private const val PERM_CARD_HEIGHT_DP = 104f
        private const val MAX_INLINE_PER_APP = 2
        private const val MAX_OTHER_HOME_NOTIFS = 8
        const val WAVE_SYMBOLS = "★ABCDEFGHIJKLMNOPQRSTUVWXYZ"

        private val TRANSPARENT = floatArrayOf(0f, 0f, 0f, 0f)
        private val RAIL_BG = floatArrayOf(0.08f, 0.08f, 0.07f, 0.86f)
        private val NOTIF_RIBBON_BG = floatArrayOf(0.11f, 0.105f, 0.095f, 0.82f)
        private val BRIGHT_BODY = floatArrayOf(0.84f, 0.81f, 0.76f, 0.96f)
        private val PURE_WHITE = floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f)
        private val POPUP_CARD_BG = floatArrayOf(0.09f, 0.09f, 0.08f, 0.98f)
        private val POPUP_ROW_BG = floatArrayOf(0.16f, 0.15f, 0.13f, 0.96f)
        private val POPUP_BORDER = floatArrayOf(0.95f, 0.93f, 0.89f, 0.20f)

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

        fun focalLensWeight(centerY: Float, focusY: Float, viewportH: Float): Float {
            val sigma = (viewportH * 0.22f).coerceAtLeast(1f)
            val dist = centerY - focusY
            return exp(-(dist * dist) / (2f * sigma * sigma))
        }

        fun favoriteRowScale(
            centerY: Float,
            focusY: Float,
            viewportH: Float,
            scrollEnergy: Float
        ): Float {
            val e = scrollEnergy.coerceIn(0f, 1f)
            if (e <= 0.001f) return 1f
            val lens = focalLensWeight(centerY, focusY, viewportH)
            return 1f + (0.085f * lens - 0.035f * (1f - lens)) * e
        }

        fun notifFocusScale(
            centerY: Float,
            focusY: Float,
            viewportH: Float,
            scrollEnergy: Float
        ): Float {
            val e = scrollEnergy.coerceIn(0f, 1f)
            if (e <= 0.001f) return 1f
            val lens = focalLensWeight(centerY, focusY, viewportH)
            return 1f + (0.14f * lens - 0.04f * (1f - lens)) * e
        }

        fun wavePeakFactor(
            itemCenterY: Float,
            fingerY: Float,
            waveProgress: Float,
            density: Float
        ): Float {
            if (waveProgress <= 0.005f) return 0f
            val dist = itemCenterY - fingerY
            val sigma = 58f * density
            return waveProgress * exp(-(dist * dist) / (2f * sigma * sigma))
        }

        /**
         * Niagara signature Gaussian Alphabet Wave horizontal bend (px to the left).
         */
        fun waveOffsetPx(
            itemCenterY: Float,
            fingerY: Float,
            waveProgress: Float,
            density: Float
        ): Float = -44f * density * wavePeakFactor(itemCenterY, fingerY, waveProgress, density)

        fun filterApps(apps: List<AppEntry>, query: String): List<AppEntry> {
            val trimmed = query.trim().lowercase()
            if (trimmed.isEmpty()) return apps
            val prefix = ArrayList<AppEntry>()
            val contains = ArrayList<AppEntry>()
            for (app in apps) {
                if (app.sortKey.startsWith(trimmed)) {
                    prefix.add(app)
                } else if (app.sortKey.contains(trimmed)) {
                    contains.add(app)
                }
            }
            prefix.addAll(contains)
            return prefix
        }

        fun findFirstAppIndexForLetter(apps: List<AppEntry>, letter: Char): Int {
            val target = letter.lowercaseChar()
            for (i in apps.indices) {
                val first = apps[i].sortKey.firstOrNull() ?: continue
                if (first >= target) return i
            }
            return (apps.size - 1).coerceAtLeast(0)
        }

        fun formatRelativeTime(postTimeMillis: Long, nowMillis: Long): String {
            if (postTimeMillis <= 0L || nowMillis <= postTimeMillis) return "now"
            val diffMin = (nowMillis - postTimeMillis) / 60_000L
            return when {
                diffMin < 1L -> "now"
                diffMin < 60L -> "${diffMin}m"
                diffMin < 1440L -> "${diffMin / 60L}h"
                else -> "${diffMin / 1440L}d"
            }
        }
    }
}
