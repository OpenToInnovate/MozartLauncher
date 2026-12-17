package dev.opentoinnovate.mozart.core.state

data class AppEntry(
    val id: String,
    val label: String,
    val packageName: String,
    val className: String,
    val userHash: Int,
    val sortKey: String = label.lowercase()
)

data class AppShortcutItem(
    val id: String,
    val packageName: String,
    val shortLabel: String,
    val userHash: Int
)

data class NotificationItem(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postTimeMillis: Long,
    val isClearable: Boolean,
    val isOngoing: Boolean
)

data class ClockSnapshot(
    val timeText: String,
    val dateText: String,
    val minuteKey: Long
)

enum class HomeViewMode {
    FAVORITES,
    ALL_APPS,
    SEARCH
}

data class MotionTelemetry(
    val isIdle: Boolean,
    val fps: Int,
    val renderedFrames: Long,
    val lastFrameMicros: Long
)

/**
 * RGBA color palette (0f..1f straight alpha; converted to premultiplied in shaders).
 */
data class ThemePalette(
    val accent: FloatArray,
    val glassSurface: FloatArray,
    val glassElevated: FloatArray,
    val hairlineBorder: FloatArray,
    val scrimLocked: FloatArray,
    val scrimHome: FloatArray,
    val textPrimary: FloatArray,
    val textSecondary: FloatArray,
    val textMuted: FloatArray
) {
    companion object {
        fun darkGlass(
            accent: FloatArray = floatArrayOf(0.89f, 0.71f, 0.46f, 1.0f)
        ): ThemePalette = ThemePalette(
            accent = accent,
            glassSurface = floatArrayOf(0.09f, 0.09f, 0.08f, 0.78f),
            glassElevated = floatArrayOf(0.15f, 0.14f, 0.12f, 0.92f),
            hairlineBorder = floatArrayOf(0.95f, 0.93f, 0.89f, 0.16f),
            scrimLocked = floatArrayOf(0.04f, 0.04f, 0.03f, 0.74f),
            scrimHome = floatArrayOf(0.04f, 0.04f, 0.03f, 0.56f),
            textPrimary = floatArrayOf(0.96f, 0.95f, 0.92f, 1.0f),
            textSecondary = floatArrayOf(0.73f, 0.70f, 0.65f, 0.92f),
            textMuted = floatArrayOf(0.54f, 0.52f, 0.47f, 0.78f)
        )
    }
}
