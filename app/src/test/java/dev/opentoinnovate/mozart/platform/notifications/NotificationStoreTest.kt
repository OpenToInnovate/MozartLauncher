package dev.opentoinnovate.mozart.platform.notifications

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationStoreTest {

    private fun raw(
        key: String,
        pkg: String = "com.example.chat",
        app: String = "Chat",
        title: String = "Message",
        text: String = "Hello",
        time: Long = 1000L,
        clearable: Boolean = true,
        ongoing: Boolean = false,
        isSummary: Boolean = false,
        groupKey: String = ""
    ) = NotificationStore.RawNotification(
        key = key,
        packageName = pkg,
        appName = app,
        title = title,
        text = text,
        postTimeMillis = time,
        isClearable = clearable,
        isOngoing = ongoing,
        isGroupSummary = isSummary,
        groupKey = groupKey
    )

    @Test
    fun excludesSelfBlankAndRedundantGroupSummaries() {
        val items = listOf(
            raw("self", pkg = "dev.opentoinnovate.mozart", time = 5000L),
            raw("blank", title = "   ", text = "", time = 4000L),
            raw("summary", pkg = "com.mail", title = "3 new emails", isSummary = true, groupKey = "inbox", time = 3500L),
            raw("child1", pkg = "com.mail", title = "Alice", text = "Lunch?", isSummary = false, groupKey = "inbox", time = 3000L),
            raw("soloSummary", pkg = "com.news", title = "Breaking", isSummary = true, groupKey = "feed", time = 2500L)
        )

        val filtered = NotificationStore.filterAndSort(items, selfPackageName = "dev.opentoinnovate.mozart")
        assertEquals(listOf("child1", "soloSummary"), filtered.map { it.key })
    }

    @Test
    fun sortsNonOngoingNewestFirst() {
        val items = listOf(
            raw("old", time = 100L, ongoing = false),
            raw("ongoingNew", time = 9999L, ongoing = true),
            raw("new", time = 500L, ongoing = false)
        )

        val sorted = NotificationStore.filterAndSort(items)
        assertEquals(listOf("new", "old", "ongoingNew"), sorted.map { it.key })
    }

    @Test
    fun storeUpsertAndRemoveUpdatesSnapshot() {
        val store = NotificationStore()
        store.setSelfPackage("dev.opentoinnovate.mozart")

        store.upsert(raw("k1", title = "First", time = 100L))
        store.upsert(raw("k2", title = "Second", time = 200L))
        assertEquals(listOf("k2", "k1"), store.snapshot.map { it.key })

        store.dismiss("k2")
        assertEquals(listOf("k1"), store.snapshot.map { it.key })
    }

    @Test
    fun batchDismissClearsPackageNonFavoritesAndAllClearableOnly() {
        val store = NotificationStore()
        store.setSelfPackage("dev.opentoinnovate.mozart")
        val canceledKeys = ArrayList<String>()
        store.attachCancelHandler { canceledKeys.add(it) }

        store.replaceAll(
            listOf(
                raw("fav1", pkg = "com.fav", time = 500L, clearable = true),
                raw("favSummary", pkg = "com.fav", time = 450L, clearable = true, isSummary = true, groupKey = "g"),
                raw("favPinned", pkg = "com.fav", time = 400L, clearable = false, ongoing = true),
                raw("other1", pkg = "com.other1", time = 300L, clearable = true),
                raw("other2", pkg = "com.other2", time = 200L, clearable = true),
                raw("otherPinned", pkg = "com.other3", time = 100L, clearable = false, ongoing = true)
            )
        )

        // 1. Clear all for favorite package "com.fav" (preserves ongoing non-clearable)
        store.dismissPackage("com.fav")
        assertEquals(listOf("fav1", "favSummary"), canceledKeys)
        assertEquals(listOf("other1", "other2", "favPinned", "otherPinned"), store.snapshot.map { it.key })

        // 2. Clear all non-favorite clearable alerts on Home
        canceledKeys.clear()
        store.dismissPackagesExcluding(setOf("com.fav"))
        assertEquals(listOf("other1", "other2"), canceledKeys)
        assertEquals(listOf("favPinned", "otherPinned"), store.snapshot.map { it.key })

        // 3. Re-add a clearable alert and verify dismissAllClearable clears only clearable
        canceledKeys.clear()
        store.upsert(raw("temp", pkg = "com.temp", time = 600L, clearable = true))
        store.dismissAllClearable()
        assertEquals(listOf("temp"), canceledKeys)
        assertEquals(listOf("favPinned", "otherPinned"), store.snapshot.map { it.key })
    }
}
