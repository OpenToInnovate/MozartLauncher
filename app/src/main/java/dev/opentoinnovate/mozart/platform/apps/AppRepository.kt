package dev.opentoinnovate.mozart.platform.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import android.provider.MediaStore
import android.provider.Settings
import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Discovers launchable applications across user profiles via [LauncherApps],
 * rasterizes icons asynchronously for the GPU texture atlas, loads app shortcuts,
 * and launches apps/shortcuts.
 */
class AppRepository(
    context: Context,
    private val onAppsUpdated: (List<AppEntry>) -> Unit,
    private val onIconReady: (appId: String, bitmap: Bitmap) -> Unit
) {
    private val appContext = context.applicationContext
    private val launcherApps = appContext.getSystemService(LauncherApps::class.java)
    private val userManager = appContext.getSystemService(UserManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MozartAppLoader").apply { isDaemon = true }
    }

    private val componentMap = ConcurrentHashMap<String, Pair<ComponentName, UserHandle>>()
    private val userByHash = ConcurrentHashMap<Int, UserHandle>()
    private val iconCache = ConcurrentHashMap<String, Bitmap>()
    private val densityDpi = appContext.resources.displayMetrics.densityDpi

    @Volatile
    private var cameraAppId: String? = null

    private var registered = false

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = reload()
        override fun onPackageAdded(packageName: String, user: UserHandle) = reload()
        override fun onPackageChanged(packageName: String, user: UserHandle) = reload()
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()
    }

    fun start() {
        if (!registered) {
            runCatching { launcherApps?.registerCallback(callback, mainHandler) }
            registered = true
        }
        reload()
    }

    fun stop() {
        if (registered) {
            runCatching { launcherApps?.unregisterCallback(callback) }
            registered = false
        }
    }

    fun destroy() {
        stop()
        ioExecutor.shutdownNow()
    }

    fun reload() {
        if (ioExecutor.isShutdown) return
        ioExecutor.execute {
            val entries = ArrayList<AppEntry>()
            val infoList = ArrayList<Pair<String, LauncherActivityInfo>>()
            val profiles = userManager?.userProfiles ?: emptyList()

            for (user in profiles) {
                userByHash[user.hashCode()] = user
                val activities = try {
                    launcherApps?.getActivityList(null, user) ?: emptyList()
                } catch (_: SecurityException) {
                    emptyList()
                }
                for (info in activities) {
                    val comp = info.componentName
                    if (comp.packageName == appContext.packageName) continue
                    val userHash = user.hashCode()
                    val id = "${comp.flattenToShortString()}#$userHash"
                    val label = info.label?.toString()?.trim().orEmpty().ifEmpty { comp.packageName }
                    entries.add(
                        AppEntry(
                            id = id,
                            label = label,
                            packageName = comp.packageName,
                            className = comp.className,
                            userHash = userHash,
                            sortKey = label.lowercase()
                        )
                    )
                    componentMap[id] = comp to user
                    infoList.add(id to info)
                }
            }

            entries.sortWith(compareBy<AppEntry> { it.sortKey }.thenBy { it.packageName })
            cameraAppId = selectCameraAppId(entries)
            onAppsUpdated(entries)

            for ((id, info) in infoList) {
                val existing = iconCache[id]
                if (existing != null && !existing.isRecycled) {
                    onIconReady(id, existing)
                    continue
                }
                try {
                    val drawable = info.getBadgedIcon(densityDpi)
                    val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    if (drawable is AdaptiveIconDrawable) {
                        val pad = ICON_PX / 4
                        drawable.background?.let { bg ->
                            bg.setBounds(-pad, -pad, ICON_PX + pad, ICON_PX + pad)
                            bg.draw(canvas)
                        }
                        drawable.foreground?.let { fg ->
                            fg.setBounds(-pad, -pad, ICON_PX + pad, ICON_PX + pad)
                            fg.draw(canvas)
                        }
                    } else {
                        drawable.setBounds(0, 0, ICON_PX, ICON_PX)
                        drawable.draw(canvas)
                    }
                    iconCache[id] = bmp
                    onIconReady(id, bmp)
                } catch (_: Throwable) {
                    // Ignore malformed package icons gracefully
                }
            }
        }
    }

    fun launch(appId: String, sourceBounds: Rect? = null, optionsBundle: Bundle? = null): Boolean {
        val target = componentMap[appId] ?: return false
        return try {
            launcherApps?.startMainActivity(target.first, target.second, sourceBounds, optionsBundle)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openCamera(sourceBounds: Rect? = null, optionsBundle: Bundle? = null): Boolean {
        val stillIntent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openedIntent = runCatching {
            appContext.startActivity(stillIntent, optionsBundle)
        }.isSuccess
        if (openedIntent) return true

        val fallbackId = cameraAppId
        if (fallbackId != null && launch(fallbackId, sourceBounds, optionsBundle)) {
            return true
        }

        val captureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            appContext.startActivity(captureIntent, optionsBundle)
        }.isSuccess
    }

    private fun selectCameraAppId(entries: List<AppEntry>): String? {
        val preferredPackages = setOf(
            "com.sonyericsson.android.camera",
            "com.sonymobile.photopro",
            "com.google.android.GoogleCamera",
            "com.sec.android.app.camera",
            "com.android.camera",
            "com.android.camera2"
        )
        return entries.firstOrNull { it.packageName in preferredPackages }?.id
            ?: entries.firstOrNull {
                val label = it.sortKey.trim()
                label == "camera" || label == "photography pro"
            }?.id
            ?: entries.firstOrNull { it.packageName.contains("camera", ignoreCase = true) }?.id
    }

    fun loadShortcutsAsync(app: AppEntry, onLoaded: (List<AppShortcutItem>) -> Unit) {
        if (ioExecutor.isShutdown) return
        ioExecutor.execute {
            val user = userByHash[app.userHash]
            if (user == null || launcherApps == null) {
                onLoaded(emptyList())
                return@execute
            }
            val list = try {
                if (!launcherApps.hasShortcutHostPermission()) {
                    emptyList()
                } else {
                    val query = LauncherApps.ShortcutQuery()
                        .setPackage(app.packageName)
                        .setQueryFlags(
                            LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                                LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
                        )
                    launcherApps.getShortcuts(query, user)
                        ?.take(MAX_SHORTCUTS)
                        ?.mapNotNull { info ->
                            val label = (info.shortLabel ?: info.longLabel)?.toString()?.trim().orEmpty()
                            if (label.isEmpty()) null
                            else AppShortcutItem(info.id, app.packageName, label, app.userHash)
                        } ?: emptyList()
                }
            } catch (_: Throwable) {
                emptyList()
            }
            onLoaded(list)
        }
    }

    fun launchShortcut(shortcut: AppShortcutItem): Boolean {
        val user = userByHash[shortcut.userHash] ?: return false
        return try {
            launcherApps?.startShortcut(shortcut.packageName, shortcut.id, null, null, user)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun openAppInfo(packageName: String) {
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }
    }

    fun openHomeSettings() {
        val opened = runCatching {
            val intent = Intent(Settings.ACTION_HOME_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }.isSuccess
        if (!opened) {
            runCatching {
                val fallback = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(fallback)
            }
        }
    }

    fun requestUninstall(packageName: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_DELETE).apply {
                data = Uri.fromParts("package", packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }
    }

    companion object {
        private const val ICON_PX = 128
        private const val MAX_SHORTCUTS = 3
    }
}
