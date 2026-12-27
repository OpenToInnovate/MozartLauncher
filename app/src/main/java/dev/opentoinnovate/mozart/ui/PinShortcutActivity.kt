package dev.opentoinnovate.mozart.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.LauncherApps
import android.os.Bundle
import dev.opentoinnovate.mozart.platform.apps.AppRepository
import dev.opentoinnovate.mozart.platform.apps.FavoritesPreferences
import dev.opentoinnovate.mozart.platform.apps.PinnedShortcutBus

/**
 * Transparent confirmation dialog activity handling [LauncherApps.ACTION_CONFIRM_PIN_SHORTCUT]
 * requests from browsers (Chrome "Add to Home screen" / Web Apps) and other apps.
 */
class PinShortcutActivity : Activity() {

    private var activeDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val launcherApps = getSystemService(LauncherApps::class.java)
        val pinRequest = runCatching { launcherApps?.getPinItemRequest(intent) }.getOrNull()
        val shortcut = pinRequest?.shortcutInfo

        if (pinRequest == null ||
            !pinRequest.isValid ||
            pinRequest.requestType != LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT ||
            shortcut == null
        ) {
            finish()
            return
        }

        val label = (shortcut.shortLabel ?: shortcut.longLabel)
            ?.toString()
            ?.trim()
            .orEmpty()
            .ifEmpty { shortcut.`package` }

        val iconDrawable = runCatching {
            launcherApps?.getShortcutIconDrawable(shortcut, resources.displayMetrics.densityDpi)
        }.getOrNull()

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Add to Home Screen")
            .apply {
                if (iconDrawable != null) {
                    setIcon(iconDrawable)
                }
            }
            .setMessage("Add \"$label\" to Mozart Launcher Favorites and All Apps?")
            .setPositiveButton("Add") { _, _ ->
                val accepted = runCatching { pinRequest.accept() }.getOrDefault(false)
                if (accepted) {
                    val entryId = AppRepository.pinnedShortcutEntryId(
                        packageName = shortcut.`package`,
                        shortcutId = shortcut.id,
                        userHash = shortcut.userHandle.hashCode()
                    )
                    FavoritesPreferences(this).addFavoriteId(entryId)
                    PinnedShortcutBus.notifyShortcutPinned(entryId)
                }
                finish()
            }
            .setNegativeButton("Cancel") { _, _ ->
                finish()
            }
            .setOnCancelListener {
                finish()
            }
            .create()

        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
            }
            if (!isFinishing) {
                finish()
            }
        }
        activeDialog = dialog
        dialog.show()
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        super.onDestroy()
    }
}
