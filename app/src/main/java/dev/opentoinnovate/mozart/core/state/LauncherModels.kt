package dev.opentoinnovate.mozart.core.state

data class AppEntry(
    val id: String,
    val label: String,
    val packageName: String,
    val className: String,
    val userHash: Int,
    val sortKey: String = label.lowercase(),
    val isPinnedShortcut: Boolean = false,
    val shortcutId: String? = null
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
    ALL_APPS
}

enum class IconShape(val displayName: String, val radiusFraction: Float) {
    CIRCLE("Circle", 0.50f),
    SQUIRCLE("Squircle", 0.30f),
    ROUNDED("Rounded", 0.18f),
    SQUARE("Square", 0.04f)
}

enum class MotionStyle(val id: Int, val displayName: String, val subtitle: String) {
    CAUSTIC_SILK(0, "Caustic Silk", "Liquid caustics & velocity meridian"),
    AURORA_RIBBONS(1, "Aurora Ribbons", "Flowing polar curtains & spectral shimmer"),
    NEBULA_VORTEX(2, "Nebula Vortex", "Swirling logarithmic spiral & orbital halo"),
    PRISM_LATTICE(3, "Prism Lattice", "Optical perspective grid & scan pulses"),
    HARMONIC_RIPPLES(4, "Harmonic Ripples", "Acoustic multi-source wave interference")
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
    val accentBright: FloatArray,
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
            accentBright = floatArrayOf(
                accent[0] * 0.55f + 0.45f,
                accent[1] * 0.55f + 0.45f,
                accent[2] * 0.55f + 0.45f,
                1.0f
            ),
            glassSurface = floatArrayOf(
                0.085f + accent[0] * 0.03f,
                0.085f + accent[1] * 0.03f,
                0.075f + accent[2] * 0.03f,
                0.78f
            ),
            glassElevated = floatArrayOf(
                0.145f + accent[0] * 0.035f,
                0.135f + accent[1] * 0.035f,
                0.115f + accent[2] * 0.035f,
                0.92f
            ),
            hairlineBorder = floatArrayOf(0.95f, 0.93f, 0.89f, 0.16f),
            scrimLocked = floatArrayOf(0.04f, 0.04f, 0.03f, 0.74f),
            scrimHome = floatArrayOf(0.04f, 0.04f, 0.03f, 0.56f),
            textPrimary = floatArrayOf(0.96f, 0.95f, 0.92f, 1.0f),
            textSecondary = floatArrayOf(0.73f, 0.70f, 0.65f, 0.92f),
            textMuted = floatArrayOf(0.54f, 0.52f, 0.47f, 0.78f)
        )

        fun fromArgb(argb: Int): ThemePalette {
            val accent = floatArrayOf(
                ((argb ushr 16) and 0xFF) / 255f,
                ((argb ushr 8) and 0xFF) / 255f,
                (argb and 0xFF) / 255f,
                1.0f
            )
            return darkGlass(accent = accent)
        }

        fun formatHex(argb: Int): String = String.format("#%06X", argb and 0xFFFFFF)
    }
}
