package dev.opentoinnovate.mozart.ui

import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.opentoinnovate.mozart.core.render.EglSurfaceRenderer
import dev.opentoinnovate.mozart.core.render.MozartGpuScene
import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import dev.opentoinnovate.mozart.core.state.FavoritesStore
import dev.opentoinnovate.mozart.core.state.HomeViewMode
import dev.opentoinnovate.mozart.core.state.NotificationItem
import dev.opentoinnovate.mozart.core.update.RemoteBuildInfo
import dev.opentoinnovate.mozart.core.update.UpdateInfoParser
import dev.opentoinnovate.mozart.platform.apps.AppRepository
import dev.opentoinnovate.mozart.platform.apps.FavoritesPreferences
import dev.opentoinnovate.mozart.platform.lock.LockScreenController
import dev.opentoinnovate.mozart.platform.notifications.MozartNotificationListener
import dev.opentoinnovate.mozart.platform.notifications.NotificationStore
import dev.opentoinnovate.mozart.platform.theme.DynamicThemeProvider
import dev.opentoinnovate.mozart.platform.update.MozartUpdater
import dev.opentoinnovate.mozart.platform.update.UpdateInstallReceiver

class MainActivity : Activity() {

    private var scene: MozartGpuScene? = null
    private var renderer: EglSurfaceRenderer? = null
    private var surfaceView: MozartSurfaceView? = null
    private var searchBridge: EditText? = null
    private var errorOverlay: TextView? = null
    private var appRepository: AppRepository? = null
    private var lockController: LockScreenController? = null
    private var favoritesPrefs: FavoritesPreferences? = null
    private var updater: MozartUpdater? = null
    private var activeUpdateDialog: AlertDialog? = null
    private var cachedRemoteBuild: RemoteBuildInfo? = null
    private var lastSilentUpdateCheckMs: Long = 0L

    private var backInvokedCallback: Any? = null
    private var lastFilteredTopApp: AppEntry? = null
    private var lastMinuteKey: Long = -1L

    private val notificationListener: (List<NotificationItem>) -> Unit = { items ->
        val accessGranted = MozartNotificationListener.isNotificationAccessEnabled(this)
        renderer?.postToRenderThread {
            scene?.updateNotifications(items, accessGranted)
        }
        renderer?.requestFrame()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val favStore = FavoritesStore()
        val favPrefs = FavoritesPreferences(this).also {
            it.loadInto(favStore)
            favoritesPrefs = it
        }

        NotificationStore.shared.setSelfPackage(packageName)

        val keyguardManager = getSystemService(KeyguardManager::class.java)
        val startLocked = keyguardManager?.isKeyguardLocked == true

        val createdScene = MozartGpuScene(
            initialUnlockProgress = if (startLocked) 0f else 1f,
            favoritesStore = favStore,
            onFavoritesChanged = { store ->
                favPrefs.save(store)
            },
            onNotificationDismissReady = { key ->
                NotificationStore.shared.dismiss(key)
            }
        ).also { scene = it }

        val createdRenderer = EglSurfaceRenderer(
            sceneCallbacks = createdScene,
            onRenderError = { error -> showRenderErrorFallback(error) }
        ).also {
            renderer = it
            it.setTargetRefreshRate(detectMaxRefreshRate())
        }

        val createdLockController = LockScreenController(
            context = this,
            onClockUpdated = { snapshot ->
                if (snapshot.minuteKey != lastMinuteKey) {
                    lastMinuteKey = snapshot.minuteKey
                    createdRenderer.postToRenderThread { createdScene.updateClock(snapshot) }
                    createdRenderer.requestFrame()
                }
            },
            onScreenLocked = {
                hideSearchIme()
                createdRenderer.postToRenderThread { createdScene.setLockedImmediate(true) }
                createdRenderer.requestFrame()
            },
            onKeyguardDismissed = {
                createdRenderer.postToRenderThread { createdScene.animateUnlock(true) }
                createdRenderer.requestFrame()
            }
        ).also { lockController = it }

        val createdSurfaceView = MozartSurfaceView(
            context = this,
            scene = createdScene,
            renderer = createdRenderer,
            callbacks = object : MozartSurfaceView.Callbacks {
                override fun onLaunchApp(app: AppEntry) {
                    hideSearchIme()
                    appRepository?.launch(app.id)
                }

                override fun onLaunchShortcut(shortcut: AppShortcutItem) {
                    hideSearchIme()
                    appRepository?.launchShortcut(shortcut)
                }

                override fun onOpenAppPopup(app: AppEntry) {
                    createdRenderer.postToRenderThread { createdScene.openPopup(app) }
                    createdRenderer.requestFrame()
                    appRepository?.loadShortcutsAsync(app) { shortcuts ->
                        createdRenderer.postToRenderThread {
                            createdScene.updatePopupShortcuts(app.id, shortcuts)
                        }
                        createdRenderer.requestFrame()
                    }
                }

                override fun onOpenAppInfo(app: AppEntry) {
                    appRepository?.openAppInfo(app.packageName)
                }

                override fun onUninstallApp(app: AppEntry) {
                    appRepository?.requestUninstall(app.packageName)
                }

                override fun onFocusSearch() {
                    createdRenderer.postToRenderThread { createdScene.setHomeMode(HomeViewMode.SEARCH) }
                    createdRenderer.requestFrame()
                    focusSearchIme()
                }

                override fun onExitSearch() {
                    exitSearchMode()
                }

                override fun onClearSearch() {
                    searchBridge?.setText("")
                    createdRenderer.postToRenderThread { createdScene.updateSearch("", true) }
                    createdRenderer.requestFrame()
                }

                override fun onRequestNotificationAccess() {
                    MozartNotificationListener.openNotificationAccessSettings(this@MainActivity)
                }

                override fun onOpenSelfAppInfo() {
                    appRepository?.openAppInfo(packageName)
                }

                override fun onOpenHomeSettings() {
                    appRepository?.openHomeSettings()
                }

                override fun onOpenUpdater() {
                    showUpdaterDialog()
                }

                override fun onOpenNotification(item: NotificationItem) {
                    val pi = NotificationStore.shared.getContentIntent(item.key) ?: return
                    createdLockController.requestUnlock(this@MainActivity) {
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                val opts = ActivityOptions.makeBasic()
                                    .setPendingIntentBackgroundActivityStartMode(
                                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                                    )
                                pi.send(opts.toBundle())
                            } else {
                                pi.send()
                            }
                        } catch (_: Throwable) {
                            // PendingIntent canceled or expired
                        }
                    }
                }

                override fun onUnlockRequested() {
                    createdLockController.requestUnlock(this@MainActivity)
                }
            }
        ).also { surfaceView = it }

        val createdSearchBridge = EditText(this).apply {
            alpha = 0f
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.TRANSPARENT)
            isCursorVisible = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString().orEmpty()
                    val focused = hasFocus()
                    createdRenderer.postToRenderThread {
                        if (q.isNotEmpty() || focused) {
                            createdScene.updateSearch(q, focused)
                        }
                        lastFilteredTopApp = createdScene.latestHitTestInput?.filteredApps?.firstOrNull()
                    }
                    createdRenderer.requestFrame()
                }
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                    val topApp = createdScene.latestHitTestInput?.filteredApps?.firstOrNull() ?: lastFilteredTopApp
                    if (topApp != null) {
                        hideSearchIme()
                        appRepository?.launch(topApp.id)
                    }
                    true
                } else {
                    false
                }
            }
            setOnFocusChangeListener { _, focused ->
                val curText = text?.toString().orEmpty()
                createdRenderer.postToRenderThread {
                    if (focused || curText.isNotEmpty()) {
                        createdScene.updateSearch(curText, focused)
                    }
                }
                createdRenderer.requestFrame()
            }
        }.also { searchBridge = it }

        val createdErrorOverlay = TextView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.argb(235, 10, 12, 18))
            setTextColor(Color.rgb(245, 247, 250))
            textSize = 13f
            setPadding(48, 96, 48, 48)
        }.also { errorOverlay = it }

        val root = FrameLayout(this).apply {
            addView(
                createdSurfaceView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                createdSearchBridge,
                FrameLayout.LayoutParams(1, 1, Gravity.BOTTOM or Gravity.START)
            )
            addView(
                createdErrorOverlay,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        setContentView(root)

        configureEdgeToEdgeAndRefreshRate()
        setupInsetsListener(root)
        registerPredictiveBack()

        val palette = DynamicThemeProvider.buildPalette(this)
        val initialClock = createdLockController.currentClockSnapshot()
        lastMinuteKey = initialClock.minuteKey
        val accessGranted = MozartNotificationListener.isNotificationAccessEnabled(this)

        createdRenderer.postToRenderThread {
            createdScene.updatePalette(palette)
            createdScene.updateClock(initialClock)
            createdScene.updateNotifications(NotificationStore.shared.snapshot, accessGranted)
            createdScene.updateDisplayConfig(resources.displayMetrics.density, 0f, 0f, 0f)
        }

        NotificationStore.shared.addListener(notificationListener)
        createdLockController.start()
        updater = MozartUpdater(this)

        appRepository = AppRepository(
            context = this,
            onAppsUpdated = { apps ->
                createdRenderer.postToRenderThread { createdScene.updateApps(apps) }
                createdRenderer.requestFrame()
            },
            onIconReady = { appId, bitmap ->
                createdRenderer.atlas.putIconBitmap(appId, bitmap)
                createdRenderer.requestFrame()
            }
        ).also { it.start() }
    }

    override fun onResume() {
        super.onResume()
        val r = renderer ?: return
        val s = scene ?: return
        val lc = lockController ?: return

        val palette = DynamicThemeProvider.buildPalette(this)
        val clock = lc.currentClockSnapshot()
        lastMinuteKey = clock.minuteKey
        val accessGranted = MozartNotificationListener.isNotificationAccessEnabled(this)
        val isLocked = lc.isKeyguardLocked()

        r.setTargetRefreshRate(detectMaxRefreshRate())
        r.postToRenderThread {
            s.updatePalette(palette)
            s.updateClock(clock)
            s.updateNotifications(NotificationStore.shared.snapshot, accessGranted)
            if (isLocked) {
                s.setLockedImmediate(true)
            }
        }
        r.requestFrame()
        maybeCheckUpdatesInBackground()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            hideSearchIme()
            searchBridge?.setText("")
            val r = renderer ?: return
            val s = scene ?: return
            r.postToRenderThread {
                s.closePopup()
                s.setHomeMode(HomeViewMode.FAVORITES)
                s.animateUnlock(true)
            }
            r.requestFrame()
        }
    }

    @Deprecated("Fallback for Android 10-12")
    override fun onBackPressed() {
        handleBackAction()
    }

    override fun onDestroy() {
        unregisterPredictiveBack()
        NotificationStore.shared.removeListener(notificationListener)
        UpdateInstallReceiver.listener = null
        activeUpdateDialog?.dismiss()
        activeUpdateDialog = null
        updater?.destroy()
        lockController?.stop()
        appRepository?.destroy()
        renderer?.release()
        super.onDestroy()
    }

    private fun maybeCheckUpdatesInBackground() {
        val now = System.currentTimeMillis()
        if (now - lastSilentUpdateCheckMs < UPDATE_CHECK_INTERVAL_MS) return
        lastSilentUpdateCheckMs = now
        val currentUpdater = updater ?: return
        val (installedCode, _) = MozartUpdater.installedInfo(this)
        currentUpdater.checkForUpdate { res ->
            res.onSuccess { remote ->
                cachedRemoteBuild = remote
                val newer = UpdateInfoParser.isNewer(remote, installedCode)
                if (newer) {
                    renderer?.postToRenderThread { scene?.setHasAvailableUpdate(true) }
                    renderer?.requestFrame()
                }
            }
        }
    }

    private fun showUpdaterDialog() {
        val currentUpdater = updater ?: return
        val (installedCode, installedName) = MozartUpdater.installedInfo(this)

        activeUpdateDialog?.dismiss()

        val initialText = "Installed: v$installedName (code $installedCode)\n\n" +
            "Checking latest GitHub release..."

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Mozart Updates")
            .setMessage(initialText)
            .setPositiveButton("Install Update", null)
            .setNeutralButton("Switch Home") { _, _ ->
                appRepository?.openHomeSettings()
            }
            .setNegativeButton("Close", null)
            .create()

        dialog.setOnDismissListener {
            if (UpdateInstallReceiver.listener != null) {
                UpdateInstallReceiver.listener = null
            }
            if (activeUpdateDialog === dialog) {
                activeUpdateDialog = null
            }
        }

        dialog.show()
        activeUpdateDialog = dialog

        val installBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        installBtn?.isEnabled = false
        var installing = false

        fun bindAction(remote: RemoteBuildInfo) {
            if (installing) return
            val isNewer = UpdateInfoParser.isNewer(remote, installedCode)
            val statusLine = if (isNewer) {
                "Update available: v${remote.version}-b${remote.buildNumber} (code ${remote.versionCode}, ${remote.apkKb} KB)\nCommit: ${remote.commit}"
            } else {
                "You are on the latest build (remote v${remote.version}-b${remote.buildNumber}, code ${remote.versionCode})."
            }
            dialog.setMessage(
                "Installed: v$installedName (code $installedCode)\n$statusLine\n\n" +
                    "Uses Android PackageInstaller with SHA-256 verification and full error reporting."
            )
            installBtn?.text = if (isNewer) "Install v${remote.version}-b${remote.buildNumber}" else "Reinstall"
            installBtn?.isEnabled = true

            installBtn?.setOnClickListener {
                if (!currentUpdater.canRequestPackageInstalls()) {
                    dialog.setMessage(
                        "Permission needed:\nAllow \"Install unknown apps\" for Mozart in the screen about to open, then tap Install again."
                    )
                    currentUpdater.openUnknownSourcesSettings()
                    return@setOnClickListener
                }

                installing = true
                installBtn.isEnabled = false
                UpdateInstallReceiver.listener = { outcome ->
                    runOnUiThread {
                        if (!dialog.isShowing) return@runOnUiThread
                        when (outcome) {
                            UpdateInstallReceiver.InstallOutcome.PendingConfirmation -> {
                                dialog.setMessage(
                                    "Confirm the system update prompt.\n\nIf Android blocks replacing an active Home app, tap \"Switch Home\" below first."
                                )
                            }
                            UpdateInstallReceiver.InstallOutcome.Success -> {
                                installing = false
                                dialog.setMessage("Update installed cleanly.")
                                renderer?.postToRenderThread { scene?.setHasAvailableUpdate(false) }
                                renderer?.requestFrame()
                            }
                            UpdateInstallReceiver.InstallOutcome.Canceled -> {
                                installing = false
                                dialog.setMessage("Update canceled by user or system prompt.")
                                installBtn.isEnabled = true
                            }
                            is UpdateInstallReceiver.InstallOutcome.Failure -> {
                                installing = false
                                dialog.setMessage(
                                    "Install failed (${outcome.statusName}, code ${outcome.statusCode}):\n${outcome.message}\n\n" +
                                        "Tip: Tap \"Switch Home\" to step off Default Home temporarily, then retry."
                                )
                                installBtn.isEnabled = true
                            }
                        }
                    }
                }

                currentUpdater.downloadAndInstall(
                    info = remote,
                    onProgress = { msg ->
                        if (dialog.isShowing) dialog.setMessage(msg)
                    },
                    onError = { err ->
                        installing = false
                        if (dialog.isShowing) {
                            dialog.setMessage("Download / session error:\n$err")
                            installBtn.isEnabled = true
                        }
                    }
                )
            }
        }

        val cached = cachedRemoteBuild
        if (cached != null) {
            bindAction(cached)
        }

        currentUpdater.checkForUpdate { res ->
            if (!dialog.isShowing) return@checkForUpdate
            res.onSuccess { remote ->
                cachedRemoteBuild = remote
                val newer = UpdateInfoParser.isNewer(remote, installedCode)
                renderer?.postToRenderThread { scene?.setHasAvailableUpdate(newer) }
                renderer?.requestFrame()
                bindAction(remote)
            }.onFailure { err ->
                if (cached == null) {
                    dialog.setMessage(
                        "Installed: v$installedName (code $installedCode)\n\n" +
                            "Could not check GitHub Pages:\n${err.message ?: err.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    private fun handleBackAction(): Boolean {
        val snapshot = scene?.latestHitTestInput
        if (snapshot?.popupApp != null) {
            renderer?.postToRenderThread { scene?.closePopup() }
            renderer?.requestFrame()
            return true
        }
        if (snapshot?.homeMode == HomeViewMode.SEARCH ||
            searchBridge?.text?.isNotEmpty() == true ||
            searchBridge?.hasFocus() == true
        ) {
            exitSearchMode()
            return true
        }
        if (snapshot?.homeMode == HomeViewMode.ALL_APPS) {
            renderer?.postToRenderThread { scene?.setHomeMode(HomeViewMode.FAVORITES) }
            renderer?.requestFrame()
            return true
        }
        return false
    }

    private fun exitSearchMode() {
        hideSearchIme()
        searchBridge?.setText("")
        renderer?.postToRenderThread { scene?.setHomeMode(HomeViewMode.FAVORITES) }
        renderer?.requestFrame()
    }

    private fun focusSearchIme() {
        val sb = searchBridge ?: return
        sb.requestFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(sb, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSearchIme() {
        val sb = searchBridge ?: return
        sb.clearFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(sb.windowToken, 0)
    }

    private fun setupInsetsListener(root: View) {
        root.setOnApplyWindowInsetsListener { _, insets ->
            val density = resources.displayMetrics.density
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                renderer?.postToRenderThread {
                    scene?.updateDisplayConfig(
                        density = density,
                        topInset = sys.top.toFloat(),
                        bottomInset = sys.bottom.toFloat(),
                        imeInset = ime.bottom.toFloat()
                    )
                }
            } else {
                @Suppress("DEPRECATION")
                val top = insets.systemWindowInsetTop.toFloat()
                @Suppress("DEPRECATION")
                val bottom = insets.systemWindowInsetBottom.toFloat()
                renderer?.postToRenderThread {
                    scene?.updateDisplayConfig(density, top, bottom, 0f)
                }
            }
            renderer?.requestFrame()
            insets
        }
        root.requestApplyInsets()
    }

    private fun configureEdgeToEdgeAndRefreshRate() {
        runCatching {
            setShowWhenLocked(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                @Suppress("DEPRECATION")
                window.setDecorFitsSystemWindows(false)
                window.insetsController?.setSystemBarsAppearance(
                    0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    )
            }

            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return@runCatching

            val currentMode = display.mode
            val bestMode = display.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }

            if (bestMode != null && bestMode.modeId != currentMode.modeId) {
                val lp = window.attributes
                lp.preferredDisplayModeId = bestMode.modeId
                window.attributes = lp
            }
        }.onFailure { t ->
            Log.w(TAG, "Non-fatal window configuration issue", t)
        }
    }

    private fun detectMaxRefreshRate(): Float = runCatching {
        val dm = getSystemService(DisplayManager::class.java)
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: return@runCatching 60f
        display.supportedModes.maxOfOrNull { it.refreshRate } ?: display.refreshRate
    }.getOrDefault(60f)

    private fun registerPredictiveBack() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val cb = OnBackInvokedCallback {
                    handleBackAction()
                }
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    cb
                )
                backInvokedCallback = cb
            }
        }
    }

    private fun unregisterPredictiveBack() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val cb = backInvokedCallback as? OnBackInvokedCallback ?: return@runCatching
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
                backInvokedCallback = null
            }
        }
    }

    private fun showRenderErrorFallback(error: Throwable) {
        runOnUiThread {
            errorOverlay?.apply {
                text = "Mozart Renderer Error:\n${error.javaClass.simpleName}: ${error.message}\n\n" +
                    Log.getStackTraceString(error).take(1600)
                visibility = View.VISIBLE
            }
        }
    }

    companion object {
        private const val TAG = "MozartMain"
        private const val UPDATE_CHECK_INTERVAL_MS = 15 * 60 * 1000L
    }
}
