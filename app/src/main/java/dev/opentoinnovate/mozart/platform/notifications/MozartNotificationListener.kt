package dev.opentoinnovate.mozart.platform.notifications

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

class MozartNotificationListener : NotificationListenerService() {

    private val appLabelCache = ConcurrentHashMap<String, String>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationStore.shared.setSelfPackage(packageName)
        NotificationStore.shared.attachCancelHandler { key ->
            try {
                cancelNotification(key)
            } catch (_: Throwable) {
                // Ignore if service disconnected mid-gesture
            }
        }
        syncAllActive()
    }

    override fun onListenerDisconnected() {
        NotificationStore.shared.attachCancelHandler(null)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        NotificationStore.shared.upsert(toRawNotification(item))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        NotificationStore.shared.remove(item.key)
    }

    private fun syncAllActive() {
        val active = try {
            activeNotifications
        } catch (_: Throwable) {
            null
        } ?: return

        val rawList = ArrayList<NotificationStore.RawNotification>(active.size)
        for (sbn in active) {
            rawList.add(toRawNotification(sbn))
        }
        NotificationStore.shared.replaceAll(rawList)
    }

    private fun toRawNotification(sbn: StatusBarNotification): NotificationStore.RawNotification {
        val n = sbn.notification
        val extras = n.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val text = bigText.ifEmpty {
            extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        }

        val isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0

        return NotificationStore.RawNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = resolveAppName(sbn.packageName),
            title = title,
            text = text,
            postTimeMillis = sbn.postTime,
            isClearable = sbn.isClearable,
            isOngoing = sbn.isOngoing,
            isGroupSummary = isGroupSummary,
            groupKey = sbn.groupKey.orEmpty(),
            contentIntent = n.contentIntent
        )
    }

    private fun resolveAppName(pkg: String): String {
        appLabelCache[pkg]?.let { return it }
        val resolved = try {
            val pm = packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            pm.getApplicationLabel(info).toString().trim()
        } catch (_: Throwable) {
            pkg
        }
        val clean = resolved.ifEmpty { pkg }
        appLabelCache[pkg] = clean
        return clean
    }

    companion object {
        fun isNotificationAccessEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val component = ComponentName(context, MozartNotificationListener::class.java)
            return enabled.split(':').any { entry ->
                ComponentName.unflattenFromString(entry) == component
            }
        }

        fun openNotificationAccessSettings(context: Context) {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
