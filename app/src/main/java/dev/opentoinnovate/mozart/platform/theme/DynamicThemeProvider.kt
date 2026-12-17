package dev.opentoinnovate.mozart.platform.theme

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.Window
import android.view.WindowManager
import dev.opentoinnovate.mozart.core.state.ThemePalette

/**
 * Provides a translucent OLED dark-glass palette with Android 12+ (API 31+)
 * dynamic wallpaper accent and cross-window blur-behind enhancements.
 */
object DynamicThemeProvider {

    fun buildPalette(context: Context): ThemePalette {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return try {
                val colorInt = context.getColor(android.R.color.system_accent1_200)
                val accent = floatArrayOf(
                    Color.red(colorInt) / 255f,
                    Color.green(colorInt) / 255f,
                    Color.blue(colorInt) / 255f,
                    1f
                )
                ThemePalette.darkGlass(accent = accent)
            } catch (_: Throwable) {
                ThemePalette.darkGlass()
            }
        }
        return ThemePalette.darkGlass()
    }

    fun applyWindowEffects(window: Window, windowManager: WindowManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val blurSupported = try {
                windowManager.isCrossWindowBlurEnabled
            } catch (_: Throwable) {
                false
            }
            if (blurSupported) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                val lp = window.attributes
                lp.blurBehindRadius = 36
                window.attributes = lp
            }
        }
    }
}
