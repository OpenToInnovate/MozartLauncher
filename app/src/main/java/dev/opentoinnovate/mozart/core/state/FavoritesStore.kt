package dev.opentoinnovate.mozart.core.state

/**
 * Pure Kotlin ordered favorites manager with sensible first-launch seeding.
 */
class FavoritesStore(
    initialIds: List<String> = emptyList(),
    initialSeeded: Boolean = false
) {
    private val orderedIds = LinkedHashSet<String>(initialIds)
    var hasSeeded: Boolean = initialSeeded
        private set

    fun favoriteIds(): List<String> = orderedIds.toList()

    fun isFavorite(appId: String): Boolean = orderedIds.contains(appId)

    /**
     * Toggles [appId] in favorites. Returns `true` if now pinned, `false` if unpinned.
     */
    fun toggle(appId: String): Boolean {
        hasSeeded = true
        return if (orderedIds.contains(appId)) {
            orderedIds.remove(appId)
            false
        } else {
            orderedIds.add(appId)
            true
        }
    }

    fun pin(appId: String): Boolean {
        hasSeeded = true
        return orderedIds.add(appId)
    }

    fun unpin(appId: String): Boolean = orderedIds.remove(appId)

    fun replaceAll(ids: List<String>, seeded: Boolean = true) {
        orderedIds.clear()
        orderedIds.addAll(ids)
        hasSeeded = seeded
    }

    /**
     * Seeds default Niagara-style essentials on first launch when no favorites have been saved yet.
     * Returns `true` if defaults were seeded.
     */
    fun seedDefaultsIfNeeded(allApps: List<AppEntry>, maxSeeds: Int = 7): Boolean {
        if (hasSeeded || orderedIds.isNotEmpty() || allApps.isEmpty()) return false
        hasSeeded = true

        val chosen = LinkedHashSet<String>()
        for (keywords in ESSENTIAL_KEYWORDS) {
            if (chosen.size >= maxSeeds) break
            val match = allApps.firstOrNull { app ->
                !chosen.contains(app.id) && keywords.any { kw ->
                    app.sortKey.contains(kw) || app.packageName.lowercase().contains(kw)
                }
            }
            if (match != null) {
                chosen.add(match.id)
            }
        }

        if (chosen.isEmpty()) {
            for (app in allApps.take(maxSeeds.coerceAtMost(6))) {
                chosen.add(app.id)
            }
        }

        orderedIds.addAll(chosen)
        return true
    }

    fun resolve(allApps: List<AppEntry>): List<AppEntry> {
        if (orderedIds.isEmpty() || allApps.isEmpty()) return emptyList()
        val byId = HashMap<String, AppEntry>(allApps.size)
        for (app in allApps) {
            byId[app.id] = app
        }
        val out = ArrayList<AppEntry>(orderedIds.size)
        for (id in orderedIds) {
            byId[id]?.let { out.add(it) }
        }
        return out
    }

    companion object {
        private val ESSENTIAL_KEYWORDS = listOf(
            listOf("phone", "dialer", "contacts"),
            listOf("message", "sms", "whatsapp", "telegram", "signal"),
            listOf("chrome", "browser", "firefox", "brave", "edge"),
            listOf("camera"),
            listOf("gmail", "mail", "outlook"),
            listOf("calendar"),
            listOf("maps", "navigation"),
            listOf("settings")
        )
    }
}
