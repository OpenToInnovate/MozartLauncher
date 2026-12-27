package dev.opentoinnovate.mozart.platform.apps

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Lightweight in-process notifier so [dev.opentoinnovate.mozart.ui.PinShortcutActivity]
 * can notify a live launcher instance immediately after a shortcut pin is accepted.
 */
object PinnedShortcutBus {
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun addListener(listener: (String) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (String) -> Unit) {
        listeners.remove(listener)
    }

    fun notifyShortcutPinned(entryId: String) {
        for (listener in listeners) {
            listener(entryId)
        }
    }
}
