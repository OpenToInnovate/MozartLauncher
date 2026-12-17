package dev.opentoinnovate.mozart.core.layout

import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import dev.opentoinnovate.mozart.core.state.HomeViewMode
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
        data object OpenSelfAppInfo : HitTarget
        data class NotificationCard(val index: Int, val item: NotificationItem) : HitTarget
        data object UnlockArea : HitTarget

        data object LockButton : HitTarget
        data object SwitchHomePill : HitTarget
        data object UpdatePill : HitTarget
        data object FavoritesBackPill : HitTarget
        data class AppRow(val index: Int, val app: AppEntry, val isFavoriteList: Boolean) : HitTarget
        data class AppFavoriteToggle(val app: AppEntry) : HitTarget
        data class InlineNotification(val item: NotificationItem) : HitTarget
        data object SearchFab : HitTarget
        data object SearchPill : HitTarget
        data object ClearSearchButton : HitTarget
        data class WaveItem(val symbol: Char, val targetScrollPx: Float) : HitTarget

        // App Pop-Up targets
        data object PopupScrim : HitTarget
        data class PopupToggleFavorite(val app: AppEntry) : HitTarget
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
        val filteredApps: List<AppEntry>,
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
        val searchQuery: String,
        val mathResult: String?,
        val isSearchFocused: Boolean,
        val showDiagnostics: Boolean,
        val telemetry: MotionTelemetry,
        val nowMillis: Long,
        val notifSwipeOffsetForKey: (String) -> Float,
        val hasAvailableUpdate: Boolean = false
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
            HomeViewMode.SEARCH -> {
                val topY = searchListTopY(m, input.mathResult != null)
                val viewportH = (searchListBottomY(m) - topY).coerceAtLeast(1f)
                val contentH = input.filteredApps.size * m.dp(ROW_HEIGHT_DP)
                max(0f, contentH - viewportH)
            }
        }
    }

    fun emitScene(input: SceneInput, sink: RenderSink) {
        val m = input.metrics
        if (m.width <= 0f || m.height <= 0f) return

        val p = input.palette
        val unlock = input.unlockProgress.coerceIn(0f, 1f)

        // 1. Background translucent glass scrim interpolating smoothly between LOCKED and HOME
        reusableScrim[0] = lerp(p.scrimLocked[0], p.scrimHome[0], unlock)
        reusableScrim[1] = lerp(p.scrimLocked[1], p.scrimHome[1], unlock)
        reusableScrim[2] = lerp(p.scrimLocked[2], p.scrimHome[2], unlock)
        reusableScrim[3] = lerp(p.scrimLocked[3], p.scrimHome[3], unlock)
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

        // 3. Home Layer (Niagara Favorites / All Apps + Alphabet Wave / Search + Math / Pop-Up)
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
            emitNotificationPermissionCard(cardX, stackTop, cardW, alpha, p, m, sink)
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
                    cornerRadius = m.dp(14f),
                    borderWidth = m.dp(1f),
                    shadowSoftness = m.dp(10f),
                    fillColor = p.glassSurface,
                    fillAlphaScale = cardAlpha,
                    borderColor = p.hairlineBorder,
                    borderAlphaScale = cardAlpha
                )
                sink.drawRect(
                    x = cx + m.dp(8f),
                    y = cy + m.dp(12f),
                    w = m.dp(3f),
                    h = cardH - m.dp(24f),
                    cornerRadius = m.dp(1.5f),
                    borderWidth = 0f,
                    shadowSoftness = 0f,
                    fillColor = p.accent,
                    fillAlphaScale = cardAlpha * 0.9f
                )

                val textLeft = cx + m.dp(20f)
                val textMaxW = cardW - m.dp(36f)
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
        when (input.homeMode) {
            HomeViewMode.FAVORITES -> emitFavoritesHome(input, alpha, shiftY, sink)
            HomeViewMode.ALL_APPS -> emitAllAppsHome(input, alpha, shiftY, sink)
            HomeViewMode.SEARCH -> emitSearchHome(input, alpha, shiftY, sink)
        }

        if (input.homeMode != HomeViewMode.SEARCH) {
            emitHomeSwitchPill(input, alpha, shiftY, sink)
            emitUpdatePill(input, alpha, shiftY, sink)
        }

        if (input.homeMode != HomeViewMode.SEARCH && input.apps.isNotEmpty()) {
            emitAlphabetWaveRail(input, alpha, shiftY, sink)
            emitSearchFab(input, alpha, shiftY, sink)
        }

        // Overlay layer (rendered strictly on top of all base icons and labels)
        val hasBubble = input.homeMode != HomeViewMode.SEARCH &&
            input.waveSymbol != null &&
            input.waveProgress > 0.05f
        val hasPopup = input.popupApp != null && input.popupProgress > 0.01f

        if (hasBubble || hasPopup) {
            sink.beginOverlay()
            if (hasBubble) {
                emitWaveBubble(input, alpha, shiftY, sink)
            }
            if (hasPopup) {
                emitAppPopup(input, alpha * input.popupProgress, sink)
            }
        }
    }

    private fun emitFavoritesHome(
        input: SceneInput,
        alpha: Float,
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
            fillAlphaScale = alpha * 0.9f
        )
        sink.drawText(
            text = input.clock.timeText,
            x = m.dp(28f),
            y = headerTop,
            sizePx = m.dp(42f),
            color = p.textPrimary,
            alphaScale = alpha,
            bold = true
        )
        sink.drawText(
            text = input.clock.dateText,
            x = m.dp(29f),
            y = headerTop + m.dp(49f),
            sizePx = m.dp(14f),
            color = p.textSecondary,
            alphaScale = alpha,
            bold = true
        )

        emitLockPill(m, p, alpha, m.topInset + m.dp(16f) + shiftY, sink)

        val listTop = favoritesTopY(m) + shiftY
        val listBottom = favoritesBottomY(m) + shiftY
        val rowH = m.dp(ROW_HEIGHT_DP)
        val inlineH = m.dp(INLINE_NOTIF_HEIGHT_DP)
        val iconSize = m.dp(40f)
        val rowLeft = m.dp(16f)
        val rowW = m.width - m.dp(66f)

        // Subtle horizontal hairline divider above pinned apps
        sink.drawRect(
            x = rowLeft,
            y = listTop - m.dp(8f),
            w = rowW,
            h = m.dp(1f),
            cornerRadius = 0f,
            borderWidth = 0f,
            shadowSoftness = 0f,
            fillColor = p.hairlineBorder,
            fillAlphaScale = alpha
        )

        var cursorY = listTop - input.scrollOffsetPx

        if (input.favorites.isEmpty()) {
            val hint = if (input.apps.isEmpty()) "Loading apps..." else "Tap ☆ in A–Z or hold any app to pin"
            sink.drawText(
                text = hint,
                x = m.dp(24f),
                y = listTop + m.dp(20f),
                sizePx = m.dp(14.5f),
                color = p.textMuted,
                alphaScale = alpha,
                maxWidthPx = rowW
            )
        } else {
            for (app in input.favorites) {
                val rowAlpha = edgeFadeAlpha(cursorY, rowH, listTop, listBottom) * alpha
                if (rowAlpha > 0.01f) {
                    if (app.id != input.pressedAppId) {
                        sink.drawRect(
                            x = rowLeft,
                            y = cursorY + m.dp(3f),
                            w = rowW,
                            h = rowH - m.dp(6f),
                            cornerRadius = m.dp(12f),
                            borderWidth = m.dp(1f),
                            shadowSoftness = 0f,
                            fillColor = p.glassSurface,
                            fillAlphaScale = rowAlpha * 0.65f,
                            borderColor = p.hairlineBorder,
                            borderAlphaScale = rowAlpha * 0.65f
                        )
                    }
                    emitAppRowVisual(
                        app = app,
                        rowLeft = rowLeft,
                        rowTop = cursorY,
                        rowW = rowW,
                        rowH = rowH,
                        iconX = rowLeft + m.dp(8f),
                        iconSize = iconSize,
                        labelX = rowLeft + m.dp(62f),
                        gutterLetter = null,
                        showFavoriteStar = false,
                        isFavorite = true,
                        alpha = rowAlpha,
                        input = input,
                        sink = sink
                    )
                }
                cursorY += rowH

                var shownForApp = 0
                for (notif in input.notifications) {
                    if (notif.packageName != app.packageName) continue
                    if (shownForApp >= MAX_INLINE_PER_APP) break
                    shownForApp++

                    val nAlpha = edgeFadeAlpha(cursorY, inlineH, listTop, listBottom) * alpha
                    if (nAlpha > 0.01f) {
                        val swipeX = input.notifSwipeOffsetForKey(notif.key)
                        val swipeFade = (1f - abs(swipeX) / (rowW * 0.55f)).coerceIn(0f, 1f)
                        val finalAlpha = nAlpha * swipeFade
                        if (finalAlpha > 0.01f) {
                            val nx = rowLeft + m.dp(58f) + swipeX
                            val nw = rowW - m.dp(58f)
                            sink.drawRect(
                                x = nx,
                                y = cursorY + m.dp(2f),
                                w = m.dp(3f),
                                h = inlineH - m.dp(10f),
                                cornerRadius = m.dp(1.5f),
                                borderWidth = 0f,
                                shadowSoftness = 0f,
                                fillColor = p.accent,
                                fillAlphaScale = finalAlpha * 0.85f
                            )
                            val titleLine = if (notif.title.isNotEmpty()) notif.title else notif.appName
                            sink.drawText(
                                text = "$titleLine · ${formatRelativeTime(notif.postTimeMillis, input.nowMillis)}",
                                x = nx + m.dp(11f),
                                y = cursorY + m.dp(1f),
                                sizePx = m.dp(13f),
                                color = p.textPrimary,
                                alphaScale = finalAlpha,
                                bold = true,
                                maxWidthPx = nw - m.dp(14f)
                            )
                            if (notif.text.isNotEmpty()) {
                                sink.drawText(
                                    text = notif.text,
                                    x = nx + m.dp(11f),
                                    y = cursorY + m.dp(19f),
                                    sizePx = m.dp(12f),
                                    color = p.textSecondary,
                                    alphaScale = finalAlpha,
                                    bold = false,
                                    maxWidthPx = nw - m.dp(14f)
                                )
                            }
                        }
                    }
                    cursorY += inlineH
                }
            }
        }

        if (!input.notificationAccessGranted) {
            val pillH = m.dp(PERM_CARD_HEIGHT_DP)
            val cardAlpha = edgeFadeAlpha(cursorY + m.dp(10f), pillH, listTop, listBottom) * alpha
            if (cardAlpha > 0.01f) {
                emitNotificationPermissionCard(
                    x = m.dp(18f),
                    y = cursorY + m.dp(10f),
                    w = m.width - m.dp(74f),
                    alpha = cardAlpha,
                    p = p,
                    m = m,
                    sink = sink
                )
            }
        } else {
            var otherCount = 0
            for (notif in input.notifications) {
                if (isPackageInFavorites(notif.packageName, input.favorites)) continue
                if (otherCount >= MAX_OTHER_HOME_NOTIFS) break
                if (otherCount == 0) cursorY += m.dp(10f)
                otherCount++

                val cardH = m.dp(58f)
                val nAlpha = edgeFadeAlpha(cursorY, cardH, listTop, listBottom) * alpha
                if (nAlpha > 0.01f) {
                    val swipeX = input.notifSwipeOffsetForKey(notif.key)
                    val swipeFade = (1f - abs(swipeX) / (rowW * 0.55f)).coerceIn(0f, 1f)
                    val finalAlpha = nAlpha * swipeFade
                    if (finalAlpha > 0.01f) {
                        val cx = m.dp(18f) + swipeX
                        val cw = m.width - m.dp(74f)
                        sink.drawRect(
                            x = cx,
                            y = cursorY,
                            w = cw,
                            h = cardH - m.dp(6f),
                            cornerRadius = m.dp(16f),
                            borderWidth = m.dp(1f),
                            shadowSoftness = m.dp(6f),
                            fillColor = p.glassSurface,
                            fillAlphaScale = finalAlpha,
                            borderColor = p.hairlineBorder,
                            borderAlphaScale = finalAlpha
                        )
                        val title = if (notif.title.isNotEmpty()) "${notif.appName} · ${notif.title}" else notif.appName
                        sink.drawText(
                            text = title,
                            x = cx + m.dp(14f),
                            y = cursorY + m.dp(7f),
                            sizePx = m.dp(12.5f),
                            color = p.accent,
                            alphaScale = finalAlpha,
                            bold = true,
                            maxWidthPx = cw - m.dp(28f)
                        )
                        if (notif.text.isNotEmpty()) {
                            sink.drawText(
                                text = notif.text,
                                x = cx + m.dp(14f),
                                y = cursorY + m.dp(25f),
                                sizePx = m.dp(12.5f),
                                color = p.textSecondary,
                                alphaScale = finalAlpha,
                                maxWidthPx = cw - m.dp(28f)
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
        alpha: Float,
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
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha
        )
        sink.drawText(
            text = "★ Favorites",
            x = m.dp(18f) + backW * 0.5f,
            y = headerY + m.dp(9f),
            sizePx = m.dp(12.5f),
            color = p.accent,
            alphaScale = alpha,
            bold = true,
            alignCenterX = m.dp(18f) + backW * 0.5f
        )

        emitLockPill(m, p, alpha, headerY, sink)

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
                alphaScale = alpha,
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
        val rowW = m.width - m.dp(66f)

        for (i in firstIdx..lastIdx) {
            val rowTop = listTop + i * rowH - scrollY
            if (rowTop + rowH < listTop || rowTop + rowH * 0.45f > listBottom) continue

            val rowAlpha = edgeFadeAlpha(rowTop, rowH, listTop, listBottom) * alpha
            if (rowAlpha <= 0.01f) continue

            val app = apps[i]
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
                sink = sink
            )
        }
    }

    private fun emitSearchHome(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val headerY = m.topInset + m.dp(14f) + shiftY

        val backW = m.dp(92f)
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
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha
        )
        sink.drawText(
            text = "Close",
            x = m.dp(18f) + backW * 0.5f,
            y = headerY + m.dp(9f),
            sizePx = m.dp(12.5f),
            color = p.textSecondary,
            alphaScale = alpha,
            bold = true,
            alignCenterX = m.dp(18f) + backW * 0.5f
        )

        emitLockPill(m, p, alpha, headerY, sink)

        val mathRes = input.mathResult
        if (mathRes != null) {
            val mathY = m.topInset + m.dp(62f) + shiftY
            val mathH = m.dp(56f)
            val mathW = m.width - m.dp(36f)
            sink.drawRect(
                x = m.dp(18f),
                y = mathY,
                w = mathW,
                h = mathH,
                cornerRadius = m.dp(18f),
                borderWidth = m.dp(1f),
                shadowSoftness = m.dp(8f),
                fillColor = p.glassElevated,
                fillAlphaScale = alpha,
                borderColor = p.accent,
                borderAlphaScale = alpha * 0.55f
            )
            sink.drawText(
                text = "= $mathRes",
                x = m.dp(36f),
                y = mathY + m.dp(14f),
                sizePx = m.dp(22f),
                color = p.accent,
                alphaScale = alpha,
                bold = true,
                maxWidthPx = mathW - m.dp(36f)
            )
        }

        val listTop = searchListTopY(m, mathRes != null) + shiftY
        val listBottom = searchListBottomY(m) + shiftY
        val rowH = m.dp(ROW_HEIGHT_DP)
        val apps = input.filteredApps

        if (apps.isEmpty() && mathRes == null) {
            val msg = if (input.searchQuery.isNotEmpty()) "No matching apps" else "Type to search apps or calculate"
            sink.drawText(
                text = msg,
                x = m.width * 0.5f,
                y = (listTop + listBottom) * 0.45f,
                sizePx = m.dp(14.5f),
                color = p.textMuted,
                alphaScale = alpha,
                alignCenterX = m.width * 0.5f
            )
        } else if (apps.isNotEmpty()) {
            val scrollY = input.scrollOffsetPx
            val firstIdx = floor(scrollY / rowH).toInt().coerceIn(0, apps.size - 1)
            val visibleRows = floor((listBottom - listTop) / rowH).toInt() + 2
            val lastIdx = (firstIdx + visibleRows).coerceAtMost(apps.size - 1)
            val iconSize = m.dp(40f)
            val rowLeft = m.dp(16f)
            val rowW = m.width - m.dp(32f)

            for (i in firstIdx..lastIdx) {
                val rowTop = listTop + i * rowH - scrollY
                if (rowTop + rowH < listTop || rowTop + rowH * 0.45f > listBottom) continue
                val rowAlpha = edgeFadeAlpha(rowTop, rowH, listTop, listBottom) * alpha
                if (rowAlpha <= 0.01f) continue

                val app = apps[i]
                emitAppRowVisual(
                    app = app,
                    rowLeft = rowLeft,
                    rowTop = rowTop,
                    rowW = rowW,
                    rowH = rowH,
                    iconX = rowLeft + m.dp(8f),
                    iconSize = iconSize,
                    labelX = rowLeft + m.dp(62f),
                    gutterLetter = null,
                    showFavoriteStar = true,
                    isFavorite = input.favoriteIds.contains(app.id),
                    alpha = rowAlpha,
                    input = input,
                    sink = sink
                )
            }
        }

        emitSearchPill(input, alpha, shiftY, sink)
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
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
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
                alphaScale = alpha * 0.95f,
                bold = true,
                alignCenterX = rowLeft + m.dp(12f)
            )
        }

        val scaledIcon = iconSize * scale
        val drawIconX = iconX + (iconSize - scaledIcon) * 0.5f
        val drawIconY = rowTop + (rowH - scaledIcon) * 0.5f
        sink.drawIcon(
            appId = app.id,
            x = drawIconX,
            y = drawIconY,
            w = scaledIcon,
            h = scaledIcon,
            cornerRadius = m.dp(11f) * scale,
            alpha = alpha
        )

        val rightReserved = if (showFavoriteStar) m.dp(46f) else m.dp(8f)
        sink.drawText(
            text = app.label,
            x = labelX,
            y = rowTop + (rowH - m.dp(20f)) * 0.5f,
            sizePx = m.dp(16f),
            color = p.textPrimary,
            alphaScale = alpha,
            bold = false,
            maxWidthPx = (rowLeft + rowW - rightReserved) - labelX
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
                    fillAlphaScale = alpha * 0.7f,
                    borderColor = p.accent,
                    borderAlphaScale = alpha * 0.45f
                )
            }
            sink.drawText(
                text = if (isFavorite) "★" else "☆",
                x = starX + starSize * 0.5f,
                y = starY + m.dp(7f),
                sizePx = m.dp(16.5f),
                color = if (isFavorite) p.accent else p.textSecondary,
                alphaScale = alpha * if (isFavorite) 1f else 0.75f,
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
        val railW = m.dp(30f)
        val baseRailX = m.width - m.dp(36f)
        val railTop = waveRailTopY(m) + shiftY
        val railH = waveRailHeight(m)
        val step = railH / WAVE_SYMBOLS.length

        // Chamfered matte carbon rail track so right-edge letters are crisp over any wallpaper
        sink.drawRect(
            x = baseRailX,
            y = railTop - m.dp(8f),
            w = railW,
            h = railH + m.dp(16f),
            cornerRadius = m.dp(10f),
            borderWidth = m.dp(1f),
            shadowSoftness = m.dp(6f),
            fillColor = RAIL_BG,
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha * 1.15f
        )

        for (i in WAVE_SYMBOLS.indices) {
            val ch = WAVE_SYMBOLS[i]
            val itemY = railTop + i * step
            val itemCenterY = itemY + step * 0.5f
            val peakFactor = wavePeakFactor(itemCenterY, input.waveFingerY + shiftY, input.waveProgress, m.density)
            val waveShift = -36f * m.density * peakFactor
            val isActive = input.waveSymbol == ch ||
                (input.homeMode == HomeViewMode.FAVORITES && ch == '★' && input.waveSymbol == null)

            val sizeDp = lerp(if (isActive) 13f else 11.5f, 16.5f, peakFactor)
            val sizePx = m.dp(sizeDp)
            val textY = itemCenterY - sizePx * 0.56f

            sink.drawText(
                text = ch.toString(),
                x = baseRailX + railW * 0.5f + waveShift,
                y = textY,
                sizePx = sizePx,
                color = if (isActive || peakFactor > 0.35f) p.accent else p.textPrimary,
                alphaScale = alpha * lerp(if (isActive) 1f else 0.90f, 1f, peakFactor),
                bold = true,
                alignCenterX = baseRailX + railW * 0.5f + waveShift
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
        val baseRailX = m.width - m.dp(36f)
        val railTop = waveRailTopY(m) + shiftY
        val railH = waveRailHeight(m)

        val bubbleSize = m.dp(58f)
        val bubbleX = baseRailX - m.dp(46f) - bubbleSize
        val bubbleY = (input.waveFingerY + shiftY - bubbleSize * 0.5f)
            .coerceIn(railTop - m.dp(8f), railTop + railH - bubbleSize + m.dp(8f))

        sink.drawRect(
            x = bubbleX,
            y = bubbleY,
            w = bubbleSize,
            h = bubbleSize,
            cornerRadius = m.dp(14f),
            borderWidth = m.dp(1.5f),
            shadowSoftness = m.dp(14f),
            fillColor = POPUP_CARD_BG,
            fillAlphaScale = alpha * input.waveProgress,
            borderColor = p.accent,
            borderAlphaScale = alpha * input.waveProgress * 0.85f
        )
        sink.drawText(
            text = active.toString(),
            x = bubbleX + bubbleSize * 0.5f,
            y = bubbleY + m.dp(13f),
            sizePx = m.dp(25f),
            color = p.accent,
            alphaScale = alpha * input.waveProgress,
            bold = true,
            alignCenterX = bubbleX + bubbleSize * 0.5f
        )
    }

    private fun emitHomeSwitchPill(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val pillW = m.dp(74f)
        val pillH = m.dp(42f)
        val pillX = homeSwitchLeftX(m)
        val pillY = homeSwitchTopY(m) + shiftY

        sink.drawRect(
            x = pillX,
            y = pillY,
            w = pillW,
            h = pillH,
            cornerRadius = m.dp(12f),
            borderWidth = m.dp(1f),
            shadowSoftness = m.dp(10f),
            fillColor = p.glassSurface,
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha
        )
        sink.drawText(
            text = "Home",
            x = pillX + pillW * 0.5f,
            y = pillY + m.dp(12.5f),
            sizePx = m.dp(13f),
            color = p.textSecondary,
            alphaScale = alpha,
            bold = true,
            alignCenterX = pillX + pillW * 0.5f
        )
    }

    private fun emitUpdatePill(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val pillW = m.dp(82f)
        val pillH = m.dp(42f)
        val pillX = updatePillLeftX(m)
        val pillY = updatePillTopY(m) + shiftY
        val hasUpdate = input.hasAvailableUpdate

        sink.drawRect(
            x = pillX,
            y = pillY,
            w = pillW,
            h = pillH,
            cornerRadius = m.dp(12f),
            borderWidth = m.dp(1f),
            shadowSoftness = m.dp(10f),
            fillColor = if (hasUpdate) p.glassElevated else p.glassSurface,
            fillAlphaScale = alpha,
            borderColor = if (hasUpdate) p.accent else p.hairlineBorder,
            borderAlphaScale = if (hasUpdate) alpha * 0.65f else alpha
        )
        sink.drawText(
            text = if (hasUpdate) "Update •" else "Update",
            x = pillX + pillW * 0.5f,
            y = pillY + m.dp(12.5f),
            sizePx = m.dp(13f),
            color = if (hasUpdate) p.accent else p.textSecondary,
            alphaScale = alpha,
            bold = true,
            alignCenterX = pillX + pillW * 0.5f
        )
    }

    private fun emitSearchFab(
        input: SceneInput,
        alpha: Float,
        shiftY: Float,
        sink: RenderSink
    ) {
        val m = input.metrics
        val p = input.palette
        val fabW = m.dp(88f)
        val fabH = m.dp(42f)
        val fabX = searchFabLeftX(m)
        val fabY = searchFabTopY(m) + shiftY

        sink.drawRect(
            x = fabX,
            y = fabY,
            w = fabW,
            h = fabH,
            cornerRadius = m.dp(12f),
            borderWidth = 0f,
            shadowSoftness = m.dp(12f),
            fillColor = p.textPrimary,
            fillAlphaScale = alpha
        )
        sink.drawText(
            text = "Search",
            x = fabX + fabW * 0.5f,
            y = fabY + m.dp(12f),
            sizePx = m.dp(13.5f),
            color = CARBON_INK,
            alphaScale = alpha,
            bold = true,
            alignCenterX = fabX + fabW * 0.5f
        )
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
            borderAlphaScale = alpha * if (input.isSearchFocused || input.searchQuery.isNotEmpty()) 0.7f else 1f
        )

        val hasQuery = input.searchQuery.isNotEmpty()
        val label = if (hasQuery) input.searchQuery else "Search apps or math (e.g. 42*3)"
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
        sink.drawIcon(app.id, cardX + m.dp(18f), cy, m.dp(44f), m.dp(44f), m.dp(12f), alpha)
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
            label = "Uninstall",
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

    private fun emitLockPill(
        m: Metrics,
        p: ThemePalette,
        alpha: Float,
        y: Float,
        sink: RenderSink
    ) {
        val lockW = m.dp(54f)
        val lockH = m.dp(34f)
        val lockX = m.width - m.dp(18f) - lockW
        sink.drawRect(
            x = lockX,
            y = y,
            w = lockW,
            h = lockH,
            cornerRadius = lockH * 0.5f,
            borderWidth = m.dp(1f),
            shadowSoftness = 0f,
            fillColor = p.glassSurface,
            fillAlphaScale = alpha,
            borderColor = p.hairlineBorder,
            borderAlphaScale = alpha
        )
        sink.drawText(
            text = "Lock",
            x = lockX + lockW * 0.5f,
            y = y + m.dp(9f),
            sizePx = m.dp(12f),
            color = p.textSecondary,
            alphaScale = alpha,
            bold = true,
            alignCenterX = lockX + lockW * 0.5f
        )
    }

    private fun emitNotificationPermissionCard(
        x: Float,
        y: Float,
        w: Float,
        alpha: Float,
        p: ThemePalette,
        m: Metrics,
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
        sink.drawText(
            text = "Android 13+: tap Settings first, then Unlock (⋮ → Allow restricted)",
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
        val homeCenterX = (m.dp(140f) + (m.width - m.dp(82f))) * 0.5f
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
            val clockTop = m.topInset + m.dp(56f)
            val clockBottom = clockTop + m.dp(124f)
            if (y in clockTop..clockBottom && x in m.dp(16f)..(m.width * 0.85f)) {
                return HitTarget.LockClock
            }
            val stackTop = lockNotifStackTop(m)
            val cardX = m.dp(18f)
            val cardW = m.width - m.dp(36f)
            if (!input.notificationAccessGranted) {
                return hitTestPermissionCard(cardX, stackTop, cardW, m, x, y) ?: HitTarget.UnlockArea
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
        val lockW = m.dp(54f)
        val lockH = m.dp(34f)
        val lockX = m.width - m.dp(18f) - lockW
        if (x in lockX..(lockX + lockW) && y in lockY..(lockY + lockH)) {
            return HitTarget.LockButton
        }

        if (input.homeMode != HomeViewMode.FAVORITES) {
            val backW = if (input.homeMode == HomeViewMode.ALL_APPS) m.dp(116f) else m.dp(92f)
            if (x in m.dp(18f)..(m.dp(18f) + backW) && y in lockY..(lockY + lockH)) {
                return HitTarget.FavoritesBackPill
            }
        }

        if (input.homeMode != HomeViewMode.SEARCH) {
            val homeW = m.dp(74f)
            val homeH = m.dp(42f)
            val homeX = homeSwitchLeftX(m)
            val homeY = homeSwitchTopY(m)
            if (x in homeX..(homeX + homeW) && y in homeY..(homeY + homeH)) {
                return HitTarget.SwitchHomePill
            }

            val updW = m.dp(82f)
            val updH = m.dp(42f)
            val updX = updatePillLeftX(m)
            val updY = updatePillTopY(m)
            if (x in updX..(updX + updW) && y in updY..(updY + updH)) {
                return HitTarget.UpdatePill
            }

            val fabW = m.dp(88f)
            val fabH = m.dp(42f)
            val fabX = searchFabLeftX(m)
            val fabY = searchFabTopY(m)
            if (x in fabX..(fabX + fabW) && y in fabY..(fabY + fabH)) {
                return HitTarget.SearchFab
            }

            if (input.apps.isNotEmpty() && x >= m.width - m.dp(48f)) {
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
        }

        return when (input.homeMode) {
            HomeViewMode.FAVORITES -> hitTestFavorites(input, x, y)
            HomeViewMode.ALL_APPS -> hitTestAllApps(input, x, y)
            HomeViewMode.SEARCH -> hitTestSearch(input, x, y)
        }
    }

    private fun hitTestPermissionCard(
        cardX: Float,
        cardY: Float,
        cardW: Float,
        m: Metrics,
        x: Float,
        y: Float
    ): HitTarget? {
        val cardH = m.dp(PERM_CARD_HEIGHT_DP)
        if (x !in cardX..(cardX + cardW) || y !in cardY..(cardY + cardH)) return null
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
        var cursorY = listTop - input.scrollOffsetPx

        for ((idx, app) in input.favorites.withIndex()) {
            if (y in cursorY..(cursorY + rowH) && x < m.width - m.dp(48f)) {
                return HitTarget.AppRow(idx, app, isFavoriteList = true)
            }
            cursorY += rowH

            var shown = 0
            for (notif in input.notifications) {
                if (notif.packageName != app.packageName) continue
                if (shown >= MAX_INLINE_PER_APP) break
                shown++
                if (y in cursorY..(cursorY + inlineH) && x in m.dp(70f)..(m.width - m.dp(48f))) {
                    return HitTarget.InlineNotification(notif)
                }
                cursorY += inlineH
            }
        }

        if (!input.notificationAccessGranted) {
            val permHit = hitTestPermissionCard(
                cardX = m.dp(18f),
                cardY = cursorY + m.dp(10f),
                cardW = m.width - m.dp(74f),
                m = m,
                x = x,
                y = y
            )
            if (permHit != null) return permHit
        } else {
            var otherCount = 0
            for (notif in input.notifications) {
                if (isPackageInFavorites(notif.packageName, input.favorites)) continue
                if (otherCount >= MAX_OTHER_HOME_NOTIFS) break
                if (otherCount == 0) cursorY += m.dp(10f)
                otherCount++
                val cardH = m.dp(58f)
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
        if (y !in listTop..listBottom || input.apps.isEmpty() || x >= m.width - m.dp(48f)) {
            return HitTarget.None
        }
        val rowH = m.dp(ROW_HEIGHT_DP)
        val idx = floor((y - listTop + input.scrollOffsetPx) / rowH).toInt()
        if (idx in input.apps.indices) {
            val app = input.apps[idx]
            val rowLeft = m.dp(14f)
            val rowW = m.width - m.dp(66f)
            val starX = rowLeft + rowW - m.dp(40f)
            if (x >= starX) {
                return HitTarget.AppFavoriteToggle(app)
            }
            return HitTarget.AppRow(idx, app, isFavoriteList = false)
        }
        return HitTarget.None
    }

    private fun hitTestSearch(input: SceneInput, x: Float, y: Float): HitTarget {
        val m = input.metrics
        val searchX = m.dp(18f)
        val searchW = m.width - m.dp(36f)
        val searchH = m.dp(SEARCH_PILL_HEIGHT_DP)
        val searchY = searchPillTopY(m)
        if (x in searchX..(searchX + searchW) && y in searchY..(searchY + searchH)) {
            if (input.searchQuery.isNotEmpty()) {
                val clearX = searchX + searchW - m.dp(48f)
                if (x >= clearX) return HitTarget.ClearSearchButton
            }
            return HitTarget.SearchPill
        }

        val listTop = searchListTopY(m, input.mathResult != null)
        val listBottom = searchListBottomY(m)
        if (y in listTop..listBottom && input.filteredApps.isNotEmpty()) {
            val idx = floor((y - listTop + input.scrollOffsetPx) / m.dp(ROW_HEIGHT_DP)).toInt()
            if (idx in input.filteredApps.indices) {
                val app = input.filteredApps[idx]
                val rowLeft = m.dp(16f)
                val rowW = m.width - m.dp(32f)
                val starX = rowLeft + rowW - m.dp(42f)
                if (x >= starX) {
                    return HitTarget.AppFavoriteToggle(app)
                }
                return HitTarget.AppRow(idx, app, isFavoriteList = false)
            }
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

        for (shortcut in input.popupShortcuts) {
            if (y in cy..(cy + itemH)) return HitTarget.PopupShortcut(shortcut)
            cy += itemH + m.dp(8f)
        }

        var nShown = 0
        for (notif in input.notifications) {
            if (notif.packageName != app.packageName) continue
            if (nShown >= 2) break
            nShown++
            if (y in cy..(cy + itemH)) return HitTarget.PopupNotification(notif)
            cy += itemH + m.dp(8f)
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
            var shown = 0
            for (notif in input.notifications) {
                if (notif.packageName == app.packageName && shown < MAX_INLINE_PER_APP) {
                    shown++
                    h += m.dp(INLINE_NOTIF_HEIGHT_DP)
                }
            }
        }
        if (!input.notificationAccessGranted) {
            h += m.dp(PERM_CARD_HEIGHT_DP + 16f)
        } else {
            var other = 0
            for (notif in input.notifications) {
                if (!isPackageInFavorites(notif.packageName, input.favorites) && other < MAX_OTHER_HOME_NOTIFS) {
                    if (other == 0) h += m.dp(10f)
                    other++
                    h += m.dp(58f)
                }
            }
        }
        return h
    }

    private fun computePopupHeight(input: SceneInput): Float {
        val m = input.metrics
        var rows = 2 + input.popupShortcuts.size
        var nShown = 0
        val pkg = input.popupApp?.packageName
        if (pkg != null) {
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
            if (fav.packageName == pkg) return true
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

    private fun favoritesTopY(m: Metrics): Float = m.topInset + m.dp(108f)
    private fun favoritesBottomY(m: Metrics): Float = searchFabTopY(m) - m.dp(12f)
    private fun allAppsTopY(m: Metrics): Float = m.topInset + m.dp(64f)
    private fun allAppsBottomY(m: Metrics): Float = searchFabTopY(m) - m.dp(12f)

    private fun searchPillTopY(m: Metrics): Float {
        val bottomPad = max(m.bottomInset, m.imeInset)
        return m.height - bottomPad - m.dp(SEARCH_PILL_HEIGHT_DP + 14f)
    }

    private fun searchListTopY(m: Metrics, hasMath: Boolean): Float =
        m.topInset + m.dp(if (hasMath) 128f else 64f)

    private fun searchListBottomY(m: Metrics): Float = searchPillTopY(m) - m.dp(10f)

    private fun homeSwitchLeftX(m: Metrics): Float = m.dp(18f)
    private fun homeSwitchTopY(m: Metrics): Float = searchFabTopY(m)
    private fun updatePillLeftX(m: Metrics): Float = m.dp(100f)
    private fun updatePillTopY(m: Metrics): Float = searchFabTopY(m)

    private fun searchFabLeftX(m: Metrics): Float = m.width - m.dp(108f)
    private fun searchFabTopY(m: Metrics): Float = m.height - m.bottomInset - m.dp(58f)

    private fun waveRailTopY(m: Metrics): Float = m.topInset + m.dp(88f)
    private fun waveRailHeight(m: Metrics): Float =
        (searchFabTopY(m) - m.dp(20f) - waveRailTopY(m)).coerceAtLeast(m.dp(180f))

    private val reusableScrim = FloatArray(4)
    private val reusablePopupScrim = FloatArray(4)
    private val reusableFavBg = FloatArray(4)

    companion object {
        const val ROW_HEIGHT_DP = 56f
        const val INLINE_NOTIF_HEIGHT_DP = 40f
        private const val SEARCH_PILL_HEIGHT_DP = 50f
        private const val NOTIF_CARD_HEIGHT_DP = 74f
        private const val NOTIF_CARD_GAP_DP = 10f
        private const val POPUP_ROW_DP = 50f
        private const val PERM_CARD_HEIGHT_DP = 104f
        private const val MAX_INLINE_PER_APP = 2
        private const val MAX_OTHER_HOME_NOTIFS = 2
        const val WAVE_SYMBOLS = "★ABCDEFGHIJKLMNOPQRSTUVWXYZ"

        private val TRANSPARENT = floatArrayOf(0f, 0f, 0f, 0f)
        private val CARBON_INK = floatArrayOf(0.07f, 0.07f, 0.06f, 1.0f)
        private val RAIL_BG = floatArrayOf(0.08f, 0.08f, 0.07f, 0.82f)
        private val POPUP_CARD_BG = floatArrayOf(0.09f, 0.09f, 0.08f, 0.98f)
        private val POPUP_ROW_BG = floatArrayOf(0.16f, 0.15f, 0.13f, 0.96f)
        private val POPUP_BORDER = floatArrayOf(0.95f, 0.93f, 0.89f, 0.20f)

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

        fun wavePeakFactor(
            itemCenterY: Float,
            fingerY: Float,
            waveProgress: Float,
            density: Float
        ): Float {
            if (waveProgress <= 0.005f) return 0f
            val dist = itemCenterY - fingerY
            val sigma = 54f * density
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
        ): Float = -36f * density * wavePeakFactor(itemCenterY, fingerY, waveProgress, density)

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
