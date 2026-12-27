package dev.opentoinnovate.mozart.ui

import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.opentoinnovate.mozart.BuildConfig
import dev.opentoinnovate.mozart.core.render.EglSurfaceRenderer
import dev.opentoinnovate.mozart.core.render.MozartGpuScene
import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.AppShortcutItem
import dev.opentoinnovate.mozart.core.state.FavoritesStore
import dev.opentoinnovate.mozart.core.state.HomeViewMode
import dev.opentoinnovate.mozart.core.state.IconShape
import dev.opentoinnovate.mozart.core.state.MotionStyle
import dev.opentoinnovate.mozart.core.state.NotificationItem
import dev.opentoinnovate.mozart.core.state.ThemePalette
import dev.opentoinnovate.mozart.platform.apps.AppRepository
import dev.opentoinnovate.mozart.platform.apps.FavoritesPreferences
import dev.opentoinnovate.mozart.platform.apps.PinnedShortcutBus
import dev.opentoinnovate.mozart.platform.lock.LockScreenController
import dev.opentoinnovate.mozart.platform.notifications.MozartNotificationListener
import dev.opentoinnovate.mozart.platform.notifications.NotificationStore
import dev.opentoinnovate.mozart.platform.theme.DynamicThemeProvider

class MainActivity : Activity() {

    private var scene: MozartGpuScene? = null
    private var renderer: EglSurfaceRenderer? = null
    private var surfaceView: MozartSurfaceView? = null
    private var errorOverlay: TextView? = null
    private var appRepository: AppRepository? = null
    private var lockController: LockScreenController? = null
    private var favoritesPrefs: FavoritesPreferences? = null
    private var favoritesStore: FavoritesStore? = null
    private var activeSettingsDialog: AlertDialog? = null

    private var backInvokedCallback: Any? = null
    private var lastMinuteKey: Long = -1L

    private val pinnedShortcutListener: (String) -> Unit = { entryId ->
        renderer?.postToRenderThread {
            scene?.pinFavoriteId(entryId)
        }
        appRepository?.reload()
        renderer?.requestFrame()
    }

    private val notificationListener: (List<NotificationItem>) -> Unit = { items ->
        val accessGranted = MozartNotificationListener.isNotificationAccessEnabled(this)
        renderer?.postToRenderThread {
            scene?.updateNotifications(items, accessGranted)
        }
        renderer?.requestFrame()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val favStore = FavoritesStore().also { favoritesStore = it }
        val favPrefs = FavoritesPreferences(this).also {
            it.loadInto(favStore)
            favoritesPrefs = it
        }
        val savedIconShape = favPrefs.loadIconShape()
        val savedMotionStyle = favPrefs.loadMotionStyle()
        val savedAccentArgb = favPrefs.loadAccentColor()

        NotificationStore.shared.setSelfPackage(packageName)

        val keyguardManager = getSystemService(KeyguardManager::class.java)
        val startLocked = keyguardManager?.isKeyguardLocked == true

        val createdScene = MozartGpuScene(
            initialUnlockProgress = if (startLocked) 0f else 1f,
            initialIconShape = savedIconShape,
            initialMotionStyle = savedMotionStyle,
            isPlayStoreDistribution = BuildConfig.IS_PLAY_STORE,
            favoritesStore = favStore,
            onFavoritesChanged = { store ->
                favPrefs.save(store)
            },
            onNotificationDismissReady = { key ->
                NotificationStore.shared.dismiss(key)
            },
            onLaunchAppReady = { appId, cx, cy, size ->
                runOnUiThread {
                    val (sourceBounds, opts) = buildLaunchBoundsAndOptions(cx, cy, size)
                    appRepository?.launch(appId, sourceBounds, opts)
                }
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
                override fun onLaunchApp(
                    app: AppEntry,
                    iconCenterX: Float,
                    iconCenterY: Float,
                    iconSizePx: Float
                ) {
                    createdRenderer.postToRenderThread {
                        createdScene.triggerAppLaunch(app.id, iconCenterX, iconCenterY, iconSizePx)
                    }
                    createdRenderer.requestFrame()
                }

                override fun onLaunchShortcut(shortcut: AppShortcutItem) {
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
                    if (app.isPinnedShortcut) {
                        appRepository?.removePinnedShortcut(app)
                        createdRenderer.postToRenderThread {
                            createdScene.unpinFavoriteId(app.id)
                        }
                        createdRenderer.requestFrame()
                    } else {
                        appRepository?.requestUninstall(app.packageName)
                    }
                }

                override fun onRequestNotificationAccess() {
                    if (BuildConfig.IS_PLAY_STORE) {
                        showNotificationDisclosureDialog()
                    } else {
                        MozartNotificationListener.openNotificationAccessSettings(this@MainActivity)
                    }
                }

                override fun onOpenSelfAppInfo() {
                    appRepository?.openAppInfo(packageName)
                }

                override fun onOpenSettings() {
                    showSettingsDialog()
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

                override fun onOpenCamera(centerX: Float, centerY: Float, sizePx: Float) {
                    val (sourceBounds, opts) = buildLaunchBoundsAndOptions(centerX, centerY, sizePx)
                    appRepository?.openCamera(sourceBounds, opts)
                }

                override fun onClearAppNotifications(packageName: String) {
                    NotificationStore.shared.dismissPackage(packageName)
                }

                override fun onClearNonFavoriteNotifications(favoritePackages: Set<String>) {
                    NotificationStore.shared.dismissPackagesExcluding(favoritePackages)
                }

                override fun onClearAllNotifications() {
                    NotificationStore.shared.dismissAllClearable()
                }
            }
        ).also { surfaceView = it }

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

        val palette = DynamicThemeProvider.buildPalette(this, savedAccentArgb)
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
        PinnedShortcutBus.addListener(pinnedShortcutListener)
        createdLockController.start()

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

        val palette = DynamicThemeProvider.buildPalette(this, favoritesPrefs?.loadAccentColor())
        val clock = lc.currentClockSnapshot()
        lastMinuteKey = clock.minuteKey
        val accessGranted = MozartNotificationListener.isNotificationAccessEnabled(this)
        val isLocked = lc.isKeyguardLocked()

        r.setTargetRefreshRate(detectMaxRefreshRate())
        favoritesStore?.let { store -> favoritesPrefs?.loadInto(store) }
        appRepository?.reload()
        r.postToRenderThread {
            s.resetLaunchAnimation()
            s.syncFavoritesFromStore()
            s.updatePalette(palette)
            s.updateClock(clock)
            s.updateNotifications(NotificationStore.shared.snapshot, accessGranted)
            if (isLocked) {
                s.setLockedImmediate(true)
            }
        }
        r.requestFrame()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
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

    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Fallback for Android 10-12; API 33+ uses OnBackInvokedCallback")
    override fun onBackPressed() {
        handleBackAction()
    }

    override fun onDestroy() {
        unregisterPredictiveBack()
        activeSettingsDialog?.dismiss()
        activeSettingsDialog = null
        NotificationStore.shared.removeListener(notificationListener)
        PinnedShortcutBus.removeListener(pinnedShortcutListener)
        lockController?.stop()
        appRepository?.destroy()
        renderer?.release()
        super.onDestroy()
    }

    private fun showSettingsDialog() {
        activeSettingsDialog?.dismiss()
        val currentShape = scene?.currentIconShape() ?: favoritesPrefs?.loadIconShape() ?: IconShape.CIRCLE
        val currentMotion = scene?.currentMotionStyle() ?: favoritesPrefs?.loadMotionStyle() ?: MotionStyle.CAUSTIC_SILK
        val savedAccent = favoritesPrefs?.loadAccentColor()
        val accentSummary = savedAccent?.let { ThemePalette.formatHex(it) } ?: "Default Brass"

        val entries = ArrayList<Pair<String, () -> Unit>>()
        entries.add("Theme Color: $accentSummary" to { showColorWheelDialog() })
        entries.add("Motion VFX: ${currentMotion.displayName}" to { showMotionStyleDialog() })
        entries.add("Icon Shape: ${currentShape.displayName}" to { showIconShapeDialog() })
        entries.add("Default Home Launcher" to { appRepository?.openHomeSettings() })
        entries.add(
            "Notification Access" to {
                if (BuildConfig.IS_PLAY_STORE) {
                    showNotificationDisclosureDialog()
                } else {
                    MozartNotificationListener.openNotificationAccessSettings(this)
                }
            }
        )
        if (!BuildConfig.IS_PLAY_STORE) {
            entries.add("App Info (Restricted Settings)" to { appRepository?.openAppInfo(packageName) })
            entries.add(
                "Check for Updates (GitHub)" to {
                    try {
                        val intent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/OpenToInnovate/MozartLauncher/releases/latest")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(intent)
                    } catch (_: Throwable) {
                        // No browser available
                    }
                }
            )
        }
        entries.add(
            "Toggle FPS Telemetry HUD" to {
                renderer?.postToRenderThread { scene?.toggleDiagnostics() }
                renderer?.requestFrame()
            }
        )

        val labels = Array(entries.size) { i -> entries[i].first }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Mozart Launcher Settings")
            .setItems(labels) { _, which ->
                entries[which].second.invoke()
            }
            .setNegativeButton("Close", null)
            .create()
        dialog.setOnDismissListener {
            if (activeSettingsDialog === dialog) {
                activeSettingsDialog = null
            }
        }
        dialog.show()
        activeSettingsDialog = dialog
    }

    private fun showNotificationDisclosureDialog() {
        activeSettingsDialog?.dismiss()
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Notification Access")
            .setMessage(
                "Mozart Launcher uses Android Notification Access solely to display and dismiss your notifications on the Home and Lock screens.\n\n" +
                    "• 100% on-device — this app has zero Internet permission\n" +
                    "• Notification content is never stored, logged, or sent anywhere\n" +
                    "• You can revoke access anytime in Android Settings"
            )
            .setPositiveButton("Continue to Settings") { _, _ ->
                MozartNotificationListener.openNotificationAccessSettings(this)
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener {
            if (activeSettingsDialog === dialog) {
                activeSettingsDialog = null
            }
        }
        dialog.show()
        activeSettingsDialog = dialog
    }

    private fun showColorWheelDialog() {
        activeSettingsDialog?.dismiss()
        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density + 0.5f).toInt()

        val originalAccent = favoritesPrefs?.loadAccentColor()
        val defaultBrassArgb = Color.rgb(227, 181, 117)
        var selectedArgb = originalAccent ?: defaultBrassArgb
        var committed = false

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20f), dp(14f), dp(20f), dp(8f))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10f))
        }
        val previewSwatchBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(selectedArgb)
            setStroke(dp(1.5f), Color.argb(180, 255, 255, 255))
        }
        val previewSwatch = View(this).apply {
            background = previewSwatchBg
        }
        val hexLabel = TextView(this).apply {
            text = ThemePalette.formatHex(selectedArgb)
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(dp(12f), 0, 0, 0)
        }
        headerRow.addView(previewSwatch, LinearLayout.LayoutParams(dp(26f), dp(26f)))
        headerRow.addView(hexLabel)
        container.addView(headerRow)

        val wheel = ColorWheelView(this).apply {
            setColor(selectedArgb)
        }
        container.addView(wheel, LinearLayout.LayoutParams(dp(220f), dp(220f)))

        val brightLabel = TextView(this).apply {
            text = "Brightness"
            textSize = 12f
            setTextColor(Color.argb(190, 255, 255, 255))
            gravity = Gravity.START
            setPadding(dp(4f), dp(8f), dp(4f), dp(2f))
        }
        container.addView(
            brightLabel,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val initialProgress = ((wheel.getCurrentValue() - 0.35f) / 0.65f * 100f).toInt().coerceIn(0, 100)
        val brightnessBar = SeekBar(this).apply {
            max = 100
            progress = initialProgress
        }
        container.addView(
            brightnessBar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        fun applyLiveColor(argb: Int) {
            selectedArgb = argb or 0xFF000000.toInt()
            previewSwatchBg.setColor(selectedArgb)
            hexLabel.text = ThemePalette.formatHex(selectedArgb)
            val livePalette = ThemePalette.fromArgb(selectedArgb)
            renderer?.postToRenderThread { scene?.updatePalette(livePalette) }
            renderer?.requestFrame()
        }

        wheel.onColorChanged = { argb ->
            applyLiveColor(argb)
        }

        brightnessBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val v = 0.35f + (progress / 100f) * 0.65f
                    wheel.setValue(v)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        val swatchColors = intArrayOf(
            0xFFE2B475.toInt(), // Burnished Brass
            0xFF38E8FF.toInt(), // Electric Cyan
            0xFF34E59B.toInt(), // Emerald Pulse
            0xFFB278FF.toInt(), // Ultraviolet
            0xFFFF5277.toInt(), // Crimson Rose
            0xFFFF9248.toInt()  // Solar Amber
        )
        val swatchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12f), 0, dp(4f))
        }
        for (swatchColor in swatchColors) {
            val dotBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(swatchColor)
                setStroke(dp(1f), Color.argb(140, 255, 255, 255))
            }
            val dot = View(this).apply {
                background = dotBg
                setOnClickListener {
                    wheel.setColor(swatchColor)
                    val p = ((wheel.getCurrentValue() - 0.35f) / 0.65f * 100f).toInt().coerceIn(0, 100)
                    brightnessBar.progress = p
                    applyLiveColor(swatchColor)
                }
            }
            val lp = LinearLayout.LayoutParams(dp(28f), dp(28f)).apply {
                setMargins(dp(6f), 0, dp(6f), 0)
            }
            swatchRow.addView(dot, lp)
        }
        container.addView(swatchRow)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Theme Color")
            .setView(container)
            .setPositiveButton("Apply") { _, _ ->
                committed = true
                favoritesPrefs?.saveAccentColor(selectedArgb)
                val palette = DynamicThemeProvider.buildPalette(this, selectedArgb)
                renderer?.postToRenderThread { scene?.updatePalette(palette) }
                renderer?.requestFrame()
            }
            .setNeutralButton("Default") { _, _ ->
                committed = true
                favoritesPrefs?.saveAccentColor(null)
                val palette = DynamicThemeProvider.buildPalette(this, null)
                renderer?.postToRenderThread { scene?.updatePalette(palette) }
                renderer?.requestFrame()
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener {
            if (!committed) {
                val reverted = DynamicThemeProvider.buildPalette(this, originalAccent)
                renderer?.postToRenderThread { scene?.updatePalette(reverted) }
                renderer?.requestFrame()
            }
            if (activeSettingsDialog === dialog) {
                activeSettingsDialog = null
            }
        }
        dialog.show()
        activeSettingsDialog = dialog
    }

    private fun showMotionStyleDialog() {
        activeSettingsDialog?.dismiss()
        val styles = MotionStyle.entries
        val current = scene?.currentMotionStyle() ?: favoritesPrefs?.loadMotionStyle() ?: MotionStyle.CAUSTIC_SILK
        val currentIndex = styles.indexOf(current).coerceAtLeast(0)
        val labels = Array(styles.size) { i -> "${styles[i].displayName} — ${styles[i].subtitle}" }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("OpenGL Motion VFX")
            .setSingleChoiceItems(labels, currentIndex) { dlg, which ->
                val chosen = styles[which]
                favoritesPrefs?.saveMotionStyle(chosen)
                renderer?.postToRenderThread {
                    scene?.setMotionStyle(chosen)
                    scene?.triggerMotionPreviewPulse()
                }
                renderer?.requestFrame()
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener {
            if (activeSettingsDialog === dialog) {
                activeSettingsDialog = null
            }
        }
        dialog.show()
        activeSettingsDialog = dialog
    }

    private fun showIconShapeDialog() {
        activeSettingsDialog?.dismiss()
        val shapes = IconShape.entries
        val current = scene?.currentIconShape() ?: favoritesPrefs?.loadIconShape() ?: IconShape.CIRCLE
        val currentIndex = shapes.indexOf(current).coerceAtLeast(0)
        val labels = Array(shapes.size) { i -> shapes[i].displayName }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Icon Shape")
            .setSingleChoiceItems(labels, currentIndex) { dlg, which ->
                val chosen = shapes[which]
                favoritesPrefs?.saveIconShape(chosen)
                renderer?.postToRenderThread { scene?.setIconShape(chosen) }
                renderer?.requestFrame()
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnDismissListener {
            if (activeSettingsDialog === dialog) {
                activeSettingsDialog = null
            }
        }
        dialog.show()
        activeSettingsDialog = dialog
    }

    private fun buildLaunchBoundsAndOptions(cx: Float, cy: Float, size: Float): Pair<Rect, Bundle?> {
        val half = (size * 0.5f).toInt().coerceAtLeast(16)
        val left = (cx - half).toInt().coerceAtLeast(0)
        val top = (cy - half).toInt().coerceAtLeast(0)
        val bounds = Rect(left, top, left + half * 2, top + half * 2)
        val opts = surfaceView?.let {
            ActivityOptions.makeScaleUpAnimation(it, left, top, half * 2, half * 2).toBundle()
        }
        return bounds to opts
    }

    private fun handleBackAction(): Boolean {
        val snapshot = scene?.latestHitTestInput
        if (snapshot?.popupApp != null) {
            renderer?.postToRenderThread { scene?.closePopup() }
            renderer?.requestFrame()
            return true
        }
        if (snapshot?.homeMode == HomeViewMode.ALL_APPS) {
            renderer?.postToRenderThread { scene?.setHomeMode(HomeViewMode.FAVORITES) }
            renderer?.requestFrame()
            return true
        }
        return false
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
    }
}
