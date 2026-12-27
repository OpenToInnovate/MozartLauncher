package dev.opentoinnovate.mozart.platform.apps

import android.content.Context
import dev.opentoinnovate.mozart.core.state.FavoritesStore
import dev.opentoinnovate.mozart.core.state.IconShape
import dev.opentoinnovate.mozart.core.state.MotionStyle

/**
 * SharedPreferences persistence for Niagara-style pinned favorite app IDs and visual customization.
 */
class FavoritesPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadInto(store: FavoritesStore) {
        val seeded = prefs.getBoolean(KEY_SEEDED, false)
        val raw = prefs.getString(KEY_IDS, "").orEmpty()
        val ids = if (raw.isEmpty()) emptyList() else raw.split('\n').filter { it.isNotEmpty() }
        store.replaceAll(ids, seeded)
    }

    fun save(store: FavoritesStore) {
        prefs.edit()
            .putBoolean(KEY_SEEDED, store.hasSeeded)
            .putString(KEY_IDS, store.favoriteIds().joinToString("\n"))
            .apply()
    }

    fun addFavoriteId(appId: String) {
        val raw = prefs.getString(KEY_IDS, "").orEmpty()
        val ids = LinkedHashSet<String>()
        if (raw.isNotEmpty()) {
            ids.addAll(raw.split('\n').filter { it.isNotEmpty() })
        }
        ids.add(appId)
        prefs.edit()
            .putBoolean(KEY_SEEDED, true)
            .putString(KEY_IDS, ids.joinToString("\n"))
            .apply()
    }

    fun loadIconShape(): IconShape {
        val raw = prefs.getString(KEY_ICON_SHAPE, IconShape.CIRCLE.name)
        return IconShape.entries.firstOrNull { it.name == raw } ?: IconShape.CIRCLE
    }

    fun saveIconShape(shape: IconShape) {
        prefs.edit()
            .putString(KEY_ICON_SHAPE, shape.name)
            .apply()
    }

    fun loadAccentColor(): Int? {
        return if (prefs.contains(KEY_ACCENT_COLOR)) prefs.getInt(KEY_ACCENT_COLOR, 0) else null
    }

    fun saveAccentColor(argb: Int?) {
        val editor = prefs.edit()
        if (argb == null) {
            editor.remove(KEY_ACCENT_COLOR)
        } else {
            editor.putInt(KEY_ACCENT_COLOR, argb or 0xFF000000.toInt())
        }
        editor.apply()
    }

    fun loadMotionStyle(): MotionStyle {
        val raw = prefs.getString(KEY_MOTION_STYLE, MotionStyle.CAUSTIC_SILK.name)
        return MotionStyle.entries.firstOrNull { it.name == raw } ?: MotionStyle.CAUSTIC_SILK
    }

    fun saveMotionStyle(style: MotionStyle) {
        prefs.edit()
            .putString(KEY_MOTION_STYLE, style.name)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "mozart_favorites"
        private const val KEY_SEEDED = "seeded"
        private const val KEY_IDS = "ids"
        private const val KEY_ICON_SHAPE = "icon_shape"
        private const val KEY_ACCENT_COLOR = "accent_color"
        private const val KEY_MOTION_STYLE = "motion_style"
    }
}
