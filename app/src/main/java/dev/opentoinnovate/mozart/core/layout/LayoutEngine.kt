package dev.opentoinnovate.mozart.core.layout

import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import dev.opentoinnovate.mozart.core.state.MotionTelemetry
import dev.opentoinnovate.mozart.core.state.NotificationItem
import dev.opentoinnovate.mozart.core.state.ThemePalette
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin layout, viewport-culling, and hit-testing engine.
 * Zero Android dependencies and zero per-frame object allocations during rendering.
 */
class LayoutEngine {

    interface RenderSink {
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
            borderAlphaScale: Float = 1f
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
            alignCenterX: Float? = null
        )
    }

    sealed interface HitTarget {
        data object None : HitTarget
        data object LockClock : HitTarget
        data object NotificationPermissionPill : HitTarget
        data class NotificationCard(val index: Int, val item: NotificationItem) : HitTarget
        data object UnlockArea : HitTarget
        data object HeaderAlertsPill : HitTarget
        data object LockButton : HitTarget
        data class AppRow(val index: Int, val app: AppEntry) : HitTarget
        data object SearchPill : HitTarget
        data object ClearSearchButton : HitTarget
        data class ScrubberLetter(val letter: Char, val targetScrollPx: Float) : HitTarget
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
        val apps: List<AppEntry>,
        val filteredApps: List<AppEntry>,
        val notifications: List<NotificationItem>,
        val notificationAccessGranted: Boolean,
        val unlockProgress: Float,
        val scrollOffsetPx: Float,
        val pressedAppId: String?,
        val pressProgress: Float,
        val activeScrubLetter: Char?,
        val searchQuery: String,
        val isSearchFocused: Boolean,
        val showDiagnostics: Boolean,
        val telemetry: MotionTelemetry,
        val nowMillis: Long,
        val notifSwipeOffsetForKey: (String) -> Float
    )

    fun maxScrollPx(metrics: Metrics, itemCount: Int): Float {
        if (itemCount <= 0 || metrics.height <= 0f) return 0f
        val listTop = listTopY(metrics)
        val listBottom = listBottomY(metrics)
        val viewportH = (listBottom - listTop).coerceAtLeast(1f)
        val contentH = itemCount * metrics.dp(ROW_HEIGHT_DP)
        return max(0f, contentH - viewportH)
    }

    fun emitScene(input: SceneInput, sink: RenderSink) {
        val m = input.metrics
        if (m.width <= 0f || m.height <= 0f) return

        val p = input.palette
        val unlock = input.unlockProgress.coerceIn(0f, 1f)

        // 1. Background translucent glass scrim interpolating smoothly between LOCKED and HOME
        val scrimR = lerp(p.scrimLocked[0], p.scrimHome[0], unlock)
        val scrimG = lerp(p.scrimLocked[1], p.scrimHome[1], unlock)
        val scrimB = lerp(p.scrimLocked[2], p.scrimHome[2], unlock)
        val scrimA = lerp(p.scrimLocked[3], p.scrimHome[3], unlock)
        reusableScrim[0] = scrimR
        reusableScrim[1] = scrimG
        reusableScrim[2] = scrimB
        reusableScrim[3] = scrimA
        sink.drawRect(
            x = 0f,
            y = 0f,
            w = m.width,
            h = m.height,
            cornerRadius = 0f,
            borderWidth = 0f,
            shadowSoftness = 0f,
            fillColor = reusableScrim
        )

        // 2. Lock Screen Layer (clock + notifications + unlock handle)
        if (unlock < 0.995f) {
            val lockAlpha = (1f - unlock * 1.45f).coerceIn(0f, 1f)
            val lockShiftY = -unlock * m.dp(64f)
            if (lockAlpha > 0.005f) {
                emitLockLayer(input, lockAlpha, lockShiftY, sink)
            }
        }

        // 3. Home / App Launcher Layer (header + culled app list + scrubber + search pill)
        if (unlock > 0.005f) {
            val homeAlpha = ((unlock - 0.12f) / 0.88f).coerceIn(0f, 1f)
            val homeShiftY = (1f - unlock) * m.dp(56f)
            if (homeAlpha > 0.005f) {
                emitHomeLayer(input, homeAlpha, homeShiftY, sink)
            }
        }

        // 4. Hidden-by-default FPS / Idle Diagnostics Pill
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

        val clockY = m.topInset + m.dp(72f) + shiftY
        sink.drawText(
            text = input.clock.timeText,
            x = centerX,
            y = clockY,
            sizePx = m.dp(74f),
            color = p.textPrimary,
            alphaScale = alpha,
            bold = false,
            alignCenterX = centerX
        )

        val dateY = clockY + m.dp(86f)
        sink.drawText(
            text = input.clock.dateText,
            x = centerX,
            y = dateY,
            sizePx = m.dp(15f),
            color = p.textSecondary,
            alphaScale = alpha,
            bold = true,
            alignCenterX = centerX
        )

        val stackTop = lockNotifStackTop(m) + shiftY
        val cardW = m.width - m.dp(36f)
        val cardX = m.dp(18f)
        val cardH = m.dp(NOTIF_CARD_HEIGHT_DP)
        val gap = m.dp(NOTIF_CARD_GAP_DP)
        val maxCards = maxVisibleNotifs(m, stackTop)

        if (!input.notificationAccessGranted) {
            val pillH = m.dp(60f)
            sink.drawRect(
                x = cardX,
                y = stackTop,
                w = cardW,
                h = pillH,
                cornerRadius = m.dp(20f),
                borderWidth = m.dp(1f),
                shadowSoftness = m.dp(10f),
                fillColor = p.glassSurface,
                fillAlphaScale = alpha,
                borderColor = p.hairlineBorder,
                borderAlphaScale = alpha
            )
            sink.drawText(
                text = "Enable notification access",
                x = cardX + m.dp(18f),
                y = stackTop + m.dp(12f),
                sizePx = m.dp(14.5f),
                color = p.accent,
                alphaScale = alpha,
                bold = true,
                maxWidthPx = cardW - m.dp(36f)
            )
            sink.drawText(
                text = "Tap to show live alerts on the lock screen",
                x = cardX + m.dp(18f),
                y = stackTop + m.dp(33f),
                sizePx = m.dp(12.5f),
                color = p.textSecondary,
                alphaScale = alpha,
                bold = false,
                maxWidthPx = cardW - m.dp(36f)
            )
        } else if (input.notifications.isNotEmpty()) {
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
                    borderWidth = m.dp(1f),
                    shadowSoftness = m.dp(10f),
                    fillColor = p.glassSurface,
                    fillAlphaScale = cardAlpha,
                    borderColor = p.hairlineBorder,
                    borderAlphaScale = cardAlpha
                )

                val textLeft = cx + m.dp(16f)
                val textMaxW = cardW - m.dp(32f)
                val headerText = if (item.appName.isNotEmpty()) {
                    "${item.appName} · ${formatRelativeTime(item.postTimeMillis, input.nowMillis)}"
                } else {
                    formatRelativeTime(item.postTimeMillis, input.nowMillis)
                }

                sink.drawText(
                    text = headerText,
                    x = textLeft,
                    y = cy + m.dp(10f),
                    sizePx = m.dp(11.5f),
                    color = p.accent,
                    alphaScale = cardAlpha,
                    bold = true,
                    maxWidthPx = textMaxW
                )

                if (item.title.isNotEmpty()) {
                    sink.drawText(
                        text = item.title,
                        x = textLeft,
                        y = cy + m.dp(27f),
                        sizePx = m.dp(14.5f),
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
                        y = cy + m.dp(47f),
                        sizePx = m.dp(13f),
                        color = p.textSecondary,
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
        val m = input.metrics
        val p = input.palette

        // Top minimal header
        val headerY = m.topInset + m.dp(10f) + shiftY
        sink.drawText(
            text = input.clock.timeText,
            x = m.dp(20f),
            y = headerY + m.dp(4f),
            sizePx = m.dp(22f),
            color = p.textPrimary,
            alphaScale = alpha,
            bold = true
        )
        sink.drawText(
            text = input.clock.dateText,
            x = m.dp(20f),
            y = headerY + m.dp(29f),
            sizePx = m.dp(12.5f),
            color = p.textMuted,
            alphaScale = alpha
        )

        // Lock button pill on top-right
        val lockBtnSize = m.dp(36f)
        val lockBtnX = m.width - m.dp(18f) - lockBtnSize
        val lockBtnY = headerY + m.dp(4f)
        sink.drawRect(
            x = lockBtnX,
            y = lockBtnY,
            w = lockBtnSize,
            h = lockBtnSize,
            cornerRadius = lockBtnSize * 0.5f,
            borderWidth = m.dp(1f),
            shadowSoftness = 0f,
            fillColor = p.glassSurface,
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha
        )
        sink.drawText(
            text = "Lock",
            x = lockBtnX + lockBtnSize * 0.5f,
            y = lockBtnY + m.dp(11f),
            sizePx = m.dp(11f),
            color = p.textSecondary,
            alphaScale = alpha,
            bold = true,
            alignCenterX = lockBtnX + lockBtnSize * 0.5f
        )

        // Notification summary pill next to lock button
        val notifCount = input.notifications.size
        val pillLabel = when {
            !input.notificationAccessGranted -> "Alerts off"
            notifCount == 0 -> "0 alerts"
            notifCount == 1 -> "1 alert"
            else -> "$notifCount alerts"
        }
        val pillW = m.dp(76f)
        val pillH = m.dp(36f)
        val pillX = lockBtnX - m.dp(8f) - pillW
        val pillY = lockBtnY
        sink.drawRect(
            x = pillX,
            y = pillY,
            w = pillW,
            h = pillH,
            cornerRadius = pillH * 0.5f,
            borderWidth = m.dp(1f),
            shadowSoftness = 0f,
            fillColor = p.glassSurface,
            fillAlphaScale = alpha,
            borderColor = if (notifCount > 0) p.accent else p.hairlineBorder,
            borderAlphaScale = alpha * if (notifCount > 0) 0.45f else 1f
        )
        sink.drawText(
            text = pillLabel,
            x = pillX + pillW * 0.5f,
            y = pillY + m.dp(11f),
            sizePx = m.dp(11.5f),
            color = if (notifCount > 0) p.accent else p.textSecondary,
            alphaScale = alpha,
            bold = true,
            alignCenterX = pillX + pillW * 0.5f
        )

        // Viewport-culled app list
        val listTop = listTopY(m) + shiftY
        val listBottom = listBottomY(m) + shiftY
        val rowH = m.dp(ROW_HEIGHT_DP)
        val apps = input.filteredApps

        if (apps.isEmpty()) {
            val msg = if (input.searchQuery.isNotEmpty()) "No matching apps" else "Loading apps..."
            sink.drawText(
                text = msg,
                x = m.width * 0.5f,
                y = (listTop + listBottom) * 0.45f,
                sizePx = m.dp(15f),
                color = p.textMuted,
                alphaScale = alpha,
                alignCenterX = m.width * 0.5f
            )
        } else {
            val scrollY = input.scrollOffsetPx
            val firstIdx = floor(scrollY / rowH).toInt().coerceIn(0, apps.size - 1)
            val visibleRows = floor((listBottom - listTop) / rowH).toInt() + 2
            val lastIdx = (firstIdx + visibleRows).coerceAtMost(apps.size - 1)

            val iconSize = m.dp(40f)
            val rowLeft = m.dp(16f)
            val rowW = m.width - m.dp(48f)

            for (i in firstIdx..lastIdx) {
                val rowTop = listTop + i * rowH - scrollY
                if (rowTop + rowH < listTop || rowTop + rowH * 0.45f > listBottom) continue

                // Smoothly fade rows before the header and floating search pill
                val topFade = ((rowTop + rowH * 0.55f - listTop) / m.dp(20f)).coerceIn(0f, 1f)
                val botFade = ((listBottom - (rowTop + rowH * 0.72f)) / m.dp(22f)).coerceIn(0f, 1f)
                val rowAlpha = alpha * min(topFade, botFade)
                if (rowAlpha <= 0.01f) continue

                val app = apps[i]
                val isPressed = app.id == input.pressedAppId
                val scale = if (isPressed) 1f - 0.025f * input.pressProgress else 1f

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
                        fillAlphaScale = rowAlpha * input.pressProgress * 0.85f
                    )
                }

                val scaledIcon = iconSize * scale
                val iconX = rowLeft + m.dp(8f) + (iconSize - scaledIcon) * 0.5f
                val iconY = rowTop + (rowH - scaledIcon) * 0.5f
                sink.drawIcon(
                    appId = app.id,
                    x = iconX,
                    y = iconY,
                    w = scaledIcon,
                    h = scaledIcon,
                    cornerRadius = m.dp(11f) * scale,
                    alpha = rowAlpha
                )

                val labelX = rowLeft + m.dp(60f)
                val labelMaxW = rowW - m.dp(68f)
                sink.drawText(
                    text = app.label,
                    x = labelX,
                    y = rowTop + (rowH - m.dp(20f)) * 0.5f,
                    sizePx = m.dp(16f),
                    color = p.textPrimary,
                    alphaScale = rowAlpha,
                    bold = false,
                    maxWidthPx = labelMaxW
                )
            }
        }

        // A-Z Quick Scrub Rail (when not searching)
        if (input.searchQuery.isEmpty() && apps.size > 8) {
            emitScrubberRail(input, alpha, listTop, listBottom, sink)
        }

        // Floating Bottom Search Pill
        emitSearchPill(input, alpha, shiftY, sink)
    }

    private fun emitScrubberRail(
        input: SceneInput,
        alpha: Float,
        listTop: Float,
        listBottom: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val railW = m.dp(22f)
        val railX = m.width - m.dp(26f)
        val railTop = listTop + m.dp(12f)
        val railH = (listBottom - listTop - m.dp(24f)).coerceAtLeast(m.dp(100f))
        val step = railH / SCRUBBER_LETTERS.length

        for (i in SCRUBBER_LETTERS.indices) {
            val ch = SCRUBBER_LETTERS[i]
            val isActive = input.activeScrubLetter == ch
            sink.drawText(
                text = ch.toString(),
                x = railX + railW * 0.5f,
                y = railTop + i * step,
                sizePx = m.dp(if (isActive) 11.5f else 9.5f),
                color = if (isActive) p.accent else p.textMuted,
                alphaScale = alpha * if (isActive) 1f else 0.72f,
                bold = isActive,
                alignCenterX = railX + railW * 0.5f
            )
        }

        val active = input.activeScrubLetter
        if (active != null) {
            val idx = SCRUBBER_LETTERS.indexOf(active).coerceAtLeast(0)
            val bubbleSize = m.dp(50f)
            val bubbleX = railX - m.dp(14f) - bubbleSize
            val bubbleY = (railTop + idx * step - bubbleSize * 0.35f)
                .coerceIn(listTop, listBottom - bubbleSize)

            sink.drawRect(
                x = bubbleX,
                y = bubbleY,
                w = bubbleSize,
                h = bubbleSize,
                cornerRadius = bubbleSize * 0.5f,
                borderWidth = m.dp(1f),
                shadowSoftness = m.dp(10f),
                fillColor = p.glassElevated,
                fillAlphaScale = alpha,
                borderColor = p.accent,
                borderAlphaScale = alpha * 0.6f
            )
            sink.drawText(
                text = active.toString(),
                x = bubbleX + bubbleSize * 0.5f,
                y = bubbleY + m.dp(11f),
                sizePx = m.dp(22f),
                color = p.accent,
                alphaScale = alpha,
                bold = true,
                alignCenterX = bubbleX + bubbleSize * 0.5f
            )
        }
    }

    private fun emitSearchPill(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val pillX = m.dp(18f)
        val pillW = m.width - m.dp(36f)
        val pillH = m.dp(SEARCH_PILL_HEIGHT_DP)
        val pillY = searchPillTopY(m) + shiftY

        sink.drawRect(
            x = pillX,
            y = pillY,
            w = pillW,
            h = pillH,
            cornerRadius = pillH * 0.5f,
            borderWidth = m.dp(1f),
            shadowSoftness = m.dp(12f),
            fillColor = p.glassElevated,
            fillAlphaScale = alpha,
            borderColor = if (input.isSearchFocused || input.searchQuery.isNotEmpty()) p.accent else p.hairlineBorder,
            borderAlphaScale = alpha * if (input.isSearchFocused || input.searchQuery.isNotEmpty()) 0.65f else 1f
        )

        val hasQuery = input.searchQuery.isNotEmpty()
        val label = if (hasQuery) input.searchQuery else "Search apps"
        sink.drawText(
            text = label,
            x = pillX + m.dp(20f),
            y = pillY + m.dp(15f),
            sizePx = m.dp(15f),
            color = if (hasQuery) p.textPrimary else p.textMuted,
            alphaScale = alpha,
            bold = hasQuery,
            maxWidthPx = pillW - m.dp(if (hasQuery) 76f else 40f)
        )

        if (hasQuery) {
            val clearSize = m.dp(30f)
            val clearX = pillX + pillW - m.dp(12f) - clearSize
            val clearY = pillY + (pillH - clearSize) * 0.5f
            sink.drawRect(
                x = clearX,
                y = clearY,
                w = clearSize,
                h = clearSize,
                cornerRadius = clearSize * 0.5f,
                borderWidth = 0f,
                shadowSoftness = 0f,
                fillColor = p.glassSurface,
                fillAlphaScale = alpha
            )
            sink.drawText(
                text = "×",
                x = clearX + clearSize * 0.5f,
                y = clearY + m.dp(4f),
                sizePx = m.dp(17f),
                color = p.textPrimary,
                alphaScale = alpha,
                bold = true,
                alignCenterX = clearX + clearSize * 0.5f
            )
        }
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
        val homeCenterX = (m.dp(92f) + (m.width - m.dp(146f))) * 0.5f
        val centerX = lerp(m.width * 0.5f, homeCenterX, input.unlockProgress.coerceIn(0f, 1f))
        val pillX = centerX - pillW * 0.5f
        val pillY = m.topInset + lerp(m.dp(6f), m.dp(17f), input.unlockProgress.coerceIn(0f, 1f))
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
            val clockTop = m.topInset + m.dp(60f)
            val clockBottom = clockTop + m.dp(120f)
            if (y in clockTop..clockBottom && x in (m.width * 0.15f)..(m.width * 0.85f)) {
                return HitTarget.LockClock
            }

            val stackTop = lockNotifStackTop(m)
            val cardX = m.dp(18f)
            val cardW = m.width - m.dp(36f)
            if (!input.notificationAccessGranted) {
                val pillH = m.dp(60f)
                if (x in cardX..(cardX + cardW) && y in stackTop..(stackTop + pillH)) {
                    return HitTarget.NotificationPermissionPill
                }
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

        // Home mode hit testing
        val headerY = m.topInset + m.dp(10f)
        val lockBtnSize = m.dp(36f)
        val lockBtnX = m.width - m.dp(18f) - lockBtnSize
        val lockBtnY = headerY + m.dp(4f)
        if (x in lockBtnX..(lockBtnX + lockBtnSize) && y in lockBtnY..(lockBtnY + lockBtnSize)) {
            return HitTarget.LockButton
        }

        val pillW = m.dp(76f)
        val pillH = m.dp(36f)
        val pillX = lockBtnX - m.dp(8f) - pillW
        if (x in pillX..(pillX + pillW) && y in lockBtnY..(lockBtnY + pillH)) {
            return HitTarget.HeaderAlertsPill
        }

        // Search pill & Clear button
        val searchX = m.dp(18f)
        val searchW = m.width - m.dp(36f)
        val searchH = m.dp(SEARCH_PILL_HEIGHT_DP)
        val searchY = searchPillTopY(m)
        if (x in searchX..(searchX + searchW) && y in searchY..(searchY + searchH)) {
            if (input.searchQuery.isNotEmpty()) {
                val clearSize = m.dp(36f)
                val clearX = searchX + searchW - m.dp(12f) - clearSize
                if (x >= clearX) {
                    return HitTarget.ClearSearchButton
                }
            }
            return HitTarget.SearchPill
        }

        // Scrubber rail on right edge
        val listTop = listTopY(m)
        val listBottom = listBottomY(m)
        if (input.searchQuery.isEmpty() && input.filteredApps.size > 8 &&
            x >= m.width - m.dp(34f) && y in listTop..listBottom
        ) {
            val railTop = listTop + m.dp(12f)
            val railH = (listBottom - listTop - m.dp(24f)).coerceAtLeast(m.dp(100f))
            val fraction = ((y - railTop) / railH).coerceIn(0f, 0.9999f)
            val letter = SCRUBBER_LETTERS[(fraction * SCRUBBER_LETTERS.length).toInt()]
            val targetIdx = findFirstAppIndexForLetter(input.filteredApps, letter)
            val targetScroll = (targetIdx * m.dp(ROW_HEIGHT_DP))
                .coerceIn(0f, maxScrollPx(m, input.filteredApps.size))
            return HitTarget.ScrubberLetter(letter, targetScroll)
        }

        // App rows
        if (y in listTop..listBottom && input.filteredApps.isNotEmpty()) {
            val rowH = m.dp(ROW_HEIGHT_DP)
            val index = floor((y - listTop + input.scrollOffsetPx) / rowH).toInt()
            if (index in input.filteredApps.indices) {
                return HitTarget.AppRow(index, input.filteredApps[index])
            }
        }

        return HitTarget.None
    }

    private fun lockNotifStackTop(m: Metrics): Float = m.topInset + m.dp(202f)

    private fun maxVisibleNotifs(m: Metrics, stackTop: Float): Int {
        val available = m.height - m.bottomInset - m.dp(62f) - stackTop
        val unit = m.dp(NOTIF_CARD_HEIGHT_DP + NOTIF_CARD_GAP_DP)
        return floor(available / unit).toInt().coerceIn(0, 5)
    }

    private fun listTopY(m: Metrics): Float = m.topInset + m.dp(68f)

    private fun searchPillTopY(m: Metrics): Float {
        val bottomPad = max(m.bottomInset, m.imeInset)
        return m.height - bottomPad - m.dp(SEARCH_PILL_HEIGHT_DP + 14f)
    }

    private fun listBottomY(m: Metrics): Float = searchPillTopY(m) - m.dp(10f)

    private val reusableScrim = FloatArray(4)

    companion object {
        const val ROW_HEIGHT_DP = 58f
        private const val SEARCH_PILL_HEIGHT_DP = 50f
        private const val NOTIF_CARD_HEIGHT_DP = 74f
        private const val NOTIF_CARD_GAP_DP = 10f
        private const val SCRUBBER_LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"

        private val TRANSPARENT = floatArrayOf(0f, 0f, 0f, 0f)

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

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
