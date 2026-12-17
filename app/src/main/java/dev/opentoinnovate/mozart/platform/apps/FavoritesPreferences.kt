package dev.opentoinnovate.mozart.platform.apps

import android.content.Context
import dev.opentoinnovate.mozart.core.state.FavoritesStore

/**
 * SharedPreferences persistence for Niagara-style pinned favorite app IDs.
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

    companion object {
        private const val PREFS_NAME = "mozart_favorites"
        private const val KEY_SEEDED = "seeded"
        private const val KEY_IDS = "ids"
    }
}
