package dev.opentoinnovate.mozart.platform.theme

import android.content.Context
import android.graphics.Color
import android.os.Build
import dev.opentoinnovate.mozart.core.state.ThemePalette

/**
 * Provides a matte Warm Carbon & Burnished Brass palette, gently blending
 * Android 12+ (API 31+) dynamic wallpaper accent color into burnished brass.
 */
object DynamicThemeProvider {

    fun buildPalette(context: Context, customAccentArgb: Int? = null): ThemePalette {
        if (customAccentArgb != null) {
            return ThemePalette.fromArgb(customAccentArgb)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return runCatching {
                val colorInt = context.getColor(android.R.color.system_accent1_200)
                val sysR = Color.red(colorInt) / 255f
                val sysG = Color.green(colorInt) / 255f
                val sysB = Color.blue(colorInt) / 255f
                // Blend 60% burnished brass (#E2B475) + 40% system Material You accent
                val accent = floatArrayOf(
                    0.89f * 0.60f + sysR * 0.40f,
                    0.71f * 0.60f + sysG * 0.40f,
                    0.46f * 0.60f + sysB * 0.40f,
                    1f
                )
                ThemePalette.darkGlass(accent = accent)
            }.getOrElse {
                ThemePalette.darkGlass()
            }
        }
        return ThemePalette.darkGlass()
    }
}
