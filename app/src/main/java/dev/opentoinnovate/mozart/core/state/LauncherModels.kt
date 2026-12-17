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
            accent: FloatArray = floatArrayOf(0.56f, 0.78f, 1.0f, 1.0f)
        ): ThemePalette = ThemePalette(
            accent = accent,
            glassSurface = floatArrayOf(0.08f, 0.09f, 0.12f, 0.62f),
            glassElevated = floatArrayOf(0.13f, 0.15f, 0.20f, 0.84f),
            hairlineBorder = floatArrayOf(1.0f, 1.0f, 1.0f, 0.12f),
            scrimLocked = floatArrayOf(0.02f, 0.03f, 0.05f, 0.62f),
            scrimHome = floatArrayOf(0.02f, 0.03f, 0.05f, 0.44f),
            textPrimary = floatArrayOf(0.96f, 0.97f, 0.99f, 1.0f),
            textSecondary = floatArrayOf(0.75f, 0.79f, 0.86f, 0.88f),
            textMuted = floatArrayOf(0.56f, 0.61f, 0.69f, 0.68f)
        )
    }
}
