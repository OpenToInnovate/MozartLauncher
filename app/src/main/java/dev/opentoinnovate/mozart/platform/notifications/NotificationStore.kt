package dev.opentoinnovate.mozart.platform.notifications

import android.app.PendingIntent
import dev.opentoinnovate.mozart.core.state.NotificationItem
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Thread-safe store holding active notifications and their launch [PendingIntent]s.
 */
class NotificationStore {

    data class RawNotification(
        val key: String,
        val packageName: String,
        val appName: String,
        val title: String,
        val text: String,
        val postTimeMillis: Long,
        val isClearable: Boolean,
        val isOngoing: Boolean,
        val isGroupSummary: Boolean,
        val groupKey: String,
        val contentIntent: PendingIntent? = null
    )

    private val lock = Any()
    private val rawByKey = LinkedHashMap<String, RawNotification>()
    private val intentByKey = HashMap<String, PendingIntent>()
    private var selfPackageName: String = ""

    @Volatile
    private var cancelCallback: ((String) -> Unit)? = null

    @Volatile
    var snapshot: List<NotificationItem> = emptyList()
        private set

    private val listeners = CopyOnWriteArrayList<(List<NotificationItem>) -> Unit>()

    fun setSelfPackage(packageName: String) {
        selfPackageName = packageName
    }

    fun attachCancelHandler(handler: ((String) -> Unit)?) {
        cancelCallback = handler
    }

    fun addListener(listener: (List<NotificationItem>) -> Unit) {
        listeners.addIfAbsent(listener)
        listener(snapshot)
    }

    fun removeListener(listener: (List<NotificationItem>) -> Unit) {
        listeners.remove(listener)
    }

    fun replaceAll(rawList: List<RawNotification>) {
        val next = synchronized(lock) {
            rawByKey.clear()
            intentByKey.clear()
            for (raw in rawList) {
                rawByKey[raw.key] = raw
                raw.contentIntent?.let { intentByKey[raw.key] = it }
            }
            rebuildLocked()
        }
        dispatch(next)
    }

    fun upsert(raw: RawNotification) {
        val next = synchronized(lock) {
            rawByKey[raw.key] = raw
            if (raw.contentIntent != null) {
                intentByKey[raw.key] = raw.contentIntent
            } else {
                intentByKey.remove(raw.key)
            }
            rebuildLocked()
        }
        dispatch(next)
    }

    fun remove(key: String) {
        val next = synchronized(lock) {
            if (rawByKey.remove(key) == null) return@synchronized null
            intentByKey.remove(key)
            rebuildLocked()
        }
        if (next != null) dispatch(next)
    }

    fun clear() {
        val next = synchronized(lock) {
            rawByKey.clear()
            intentByKey.clear()
            emptyList<NotificationItem>().also { snapshot = it }
        }
        dispatch(next)
    }

    fun dismiss(key: String) {
        cancelCallback?.invoke(key)
        remove(key)
    }

    fun dismissPackage(packageName: String) {
        dismissMatching { it.isClearable && it.packageName == packageName }
    }

    fun dismissPackagesExcluding(excludedPackages: Set<String>) {
        dismissMatching { it.isClearable && !excludedPackages.contains(it.packageName) }
    }

    fun dismissAllClearable() {
        dismissMatching { it.isClearable }
    }

    private fun dismissMatching(predicate: (RawNotification) -> Boolean) {
        val removedKeys = ArrayList<String>()
        val next = synchronized(lock) {
            for (raw in rawByKey.values) {
                if (predicate(raw)) {
                    removedKeys.add(raw.key)
                }
            }
            if (removedKeys.isEmpty()) return@synchronized null
            for (key in removedKeys) {
                rawByKey.remove(key)
                intentByKey.remove(key)
            }
            rebuildLocked()
        }
        val cancel = cancelCallback
        if (cancel != null) {
            for (key in removedKeys) {
                cancel.invoke(key)
            }
        }
        if (next != null) dispatch(next)
    }

    fun getContentIntent(key: String): PendingIntent? = synchronized(lock) {
        intentByKey[key]
    }

    private fun rebuildLocked(): List<NotificationItem> {
        val filtered = filterAndSort(rawByKey.values.toList(), selfPackageName)
        snapshot = filtered
        return filtered
    }

    private fun dispatch(items: List<NotificationItem>) {
        for (listener in listeners) {
            listener(items)
        }
    }

    companion object {
        val shared = NotificationStore()

        fun filterAndSort(
            rawItems: List<RawNotification>,
            selfPackageName: String = ""
        ): List<NotificationItem> {
            // Track groups that have non-summary child notifications
            val groupsWithChildren = HashSet<String>()
            for (raw in rawItems) {
                if (raw.packageName == selfPackageName) continue
                if (!raw.isGroupSummary && raw.groupKey.isNotEmpty()) {
                    groupsWithChildren.add("${raw.packageName}|${raw.groupKey}")
                }
            }

            val result = ArrayList<NotificationItem>(rawItems.size)
            for (raw in rawItems) {
                if (raw.packageName == selfPackageName) continue
                if (raw.title.isBlank() && raw.text.isBlank()) continue
                if (raw.isGroupSummary && raw.groupKey.isNotEmpty() &&
                    groupsWithChildren.contains("${raw.packageName}|${raw.groupKey}")
                ) {
                    continue
                }
                result.add(
                    NotificationItem(
                        key = raw.key,
                        packageName = raw.packageName,
                        appName = raw.appName,
                        title = raw.title,
                        text = raw.text,
                        postTimeMillis = raw.postTimeMillis,
                        isClearable = raw.isClearable,
                        isOngoing = raw.isOngoing
                    )
                )
            }

            result.sortWith(
                compareBy<NotificationItem> { it.isOngoing }
                    .thenByDescending { it.postTimeMillis }
            )
            return result
        }
    }
}
