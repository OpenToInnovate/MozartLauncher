package dev.opentoinnovate.mozart.platform.theme

import android.content.Context
import android.graphics.Color
import android.os.Build
import dev.opentoinnovate.mozart.core.state.ThemePalette

/**
 * Provides a translucent OLED dark-glass palette with Android 12+ (API 31+)
 * dynamic wallpaper accent color extraction.
 */
object DynamicThemeProvider {

    fun buildPalette(context: Context): ThemePalette {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return runCatching {
                val colorInt = context.getColor(android.R.color.system_accent1_200)
                val accent = floatArrayOf(
                    Color.red(colorInt) / 255f,
                    Color.green(colorInt) / 255f,
                    Color.blue(colorInt) / 255f,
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
