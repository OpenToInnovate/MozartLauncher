package dev.opentoinnovate.mozart.core.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoritesStoreTest {

    private fun app(id: String, label: String, pkg: String) =
        AppEntry(id, label, pkg, "Main", 0)

    @Test
    fun seedsEssentialDefaultsOnFirstLaunchAndPersistsOrder() {
        val store = FavoritesStore()
        val apps = listOf(
            app("calc", "Calculator", "com.android.calculator2"),
            app("cam", "Camera", "com.android.camera2"),
            app("chrome", "Chrome", "com.android.chrome"),
            app("msg", "Messages", "com.google.android.apps.messaging"),
            app("phone", "Phone", "com.google.android.dialer"),
            app("term", "Terminal", "com.example.term")
        )

        assertTrue(store.seedDefaultsIfNeeded(apps))
        // Should not re-seed once seeded
        assertFalse(store.seedDefaultsIfNeeded(apps))

        val resolved = store.resolve(apps)
        assertTrue(resolved.any { it.id == "phone" })
        assertTrue(resolved.any { it.id == "msg" })
        assertTrue(resolved.any { it.id == "chrome" })
        assertTrue(resolved.any { it.id == "cam" })
    }

    @Test
    fun togglePinsAndUnpinsAppCleanly() {
        val store = FavoritesStore(initialIds = listOf("a"), initialSeeded = true)
        assertTrue(store.isFavorite("a"))

        assertTrue(store.toggle("b"))
        assertEquals(listOf("a", "b"), store.favoriteIds())

        assertFalse(store.toggle("a"))
        assertEquals(listOf("b"), store.favoriteIds())
    }

    @Test
    fun pinAndUnpinShortcutsIdempotently() {
        val store = FavoritesStore(initialIds = listOf("a"), initialSeeded = true)
        assertTrue(store.pin("shortcut:com.android.chrome/web1#0"))
        assertFalse(store.pin("shortcut:com.android.chrome/web1#0"))
        assertEquals(listOf("a", "shortcut:com.android.chrome/web1#0"), store.favoriteIds())

        assertTrue(store.unpin("shortcut:com.android.chrome/web1#0"))
        assertFalse(store.unpin("shortcut:com.android.chrome/web1#0"))
        assertEquals(listOf("a"), store.favoriteIds())
    }
}
