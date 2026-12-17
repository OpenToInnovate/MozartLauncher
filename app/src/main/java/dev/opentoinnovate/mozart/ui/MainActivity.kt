package dev.opentoinnovate.mozart.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.opentoinnovate.mozart.core.render.EglSurfaceRenderer
import dev.opentoinnovate.mozart.core.render.MozartGpuScene
import dev.opentoinnovate.mozart.core.state.AppEntry
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import dev.opentoinnovate.mozart.core.state.NotificationItem
import dev.opentoinnovate.mozart.platform.apps.AppRepository
import dev.opentoinnovate.mozart.platform.theme.DynamicThemeProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var scene: MozartGpuScene
    private lateinit var renderer: EglSurfaceRenderer
    private lateinit var surfaceView: MozartSurfaceView
    private lateinit var searchBridge: EditText
    private lateinit var appRepository: AppRepository

    private var backInvokedCallback: Any? = null
    private var lastFilteredTopApp: AppEntry? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        configureEdgeToEdgeAndRefreshRate()
        DynamicThemeProvider.applyWindowEffects(window, windowManager)

        val keyguardManager = getSystemService(KeyguardManager::class.java)
        val startLocked = keyguardManager?.isKeyguardLocked == true

        scene = MozartGpuScene(
            initialUnlockProgress = if (startLocked) 0f else 1f,
            onNotificationDismissReady = { _ -> }
        )
        renderer = EglSurfaceRenderer(scene)
        renderer.setTargetRefreshRate(detectMaxRefreshRate())

        surfaceView = MozartSurfaceView(
            context = this,
            scene = scene,
            renderer = renderer,
            callbacks = object : MozartSurfaceView.Callbacks {
                override fun onLaunchApp(app: AppEntry) {
                    hideSearchIme()
                    appRepository.launch(app.id)
                }

                override fun onFocusSearch() {
                    focusSearchIme()
                }

                override fun onClearSearch() {
                    searchBridge.setText("")
                    renderer.postToRenderThread { scene.updateSearch("", true) }
                    renderer.requestFrame()
                }

                override fun onRequestNotificationAccess() = Unit
                override fun onOpenNotification(item: NotificationItem) = Unit

                override fun onUnlockRequested() {
                    val km = getSystemService(KeyguardManager::class.java)
                    if (km?.isKeyguardLocked == true) {
                        km.requestDismissKeyguard(this@MainActivity, null)
                    }
                }
            }
        )

        // Zero-draw 1x1 EditText IME bridge for native keyboard search without Android Views UI
        searchBridge = EditText(this).apply {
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
                    renderer.postToRenderThread {
                        scene.updateSearch(q, focused)
                        lastFilteredTopApp = scene.latestHitTestInput?.filteredApps?.firstOrNull()
                    }
                    renderer.requestFrame()
                }
            })
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                    val topApp = scene.latestHitTestInput?.filteredApps?.firstOrNull() ?: lastFilteredTopApp
                    if (topApp != null) {
                        hideSearchIme()
                        appRepository.launch(topApp.id)
                    }
                    true
                } else {
                    false
                }
            }
            setOnFocusChangeListener { _, focused ->
                renderer.postToRenderThread {
                    scene.updateSearch(text?.toString().orEmpty(), focused)
                }
                renderer.requestFrame()
            }
        }

        val root = FrameLayout(this).apply {
            addView(
                surfaceView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                searchBridge,
                FrameLayout.LayoutParams(1, 1, Gravity.BOTTOM or Gravity.START)
            )
        }
        setContentView(root)

        setupInsetsListener(root)
        registerPredictiveBack()

        val palette = DynamicThemeProvider.buildPalette(this)
        val initialClock = buildClockSnapshot()
        renderer.postToRenderThread {
            scene.updatePalette(palette)
            scene.updateClock(initialClock)
            scene.updateDisplayConfig(resources.displayMetrics.density, 0f, 0f, 0f)
        }

        appRepository = AppRepository(
            context = this,
            onAppsUpdated = { apps ->
                renderer.postToRenderThread { scene.updateApps(apps) }
                renderer.requestFrame()
            },
            onIconReady = { appId, bitmap ->
                renderer.atlas.putIconBitmap(appId, bitmap)
                renderer.requestFrame()
            }
        )
        appRepository.start()
    }

    override fun onResume() {
        super.onResume()
        val palette = DynamicThemeProvider.buildPalette(this)
        val clock = buildClockSnapshot()
        renderer.setTargetRefreshRate(detectMaxRefreshRate())
        renderer.postToRenderThread {
            scene.updatePalette(palette)
            scene.updateClock(clock)
        }
        renderer.requestFrame()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            hideSearchIme()
            if (searchBridge.text.isNotEmpty()) {
                searchBridge.setText("")
            }
            renderer.postToRenderThread {
                scene.updateSearch("", false)
                scene.animateUnlock(true)
            }
            renderer.requestFrame()
        }
    }

    @Deprecated("Fallback for Android 10-12")
    override fun onBackPressed() {
        if (!handleBackAction()) {
            // Home launcher stays on home screen rather than finishing
        }
    }

    override fun onDestroy() {
        unregisterPredictiveBack()
        appRepository.destroy()
        renderer.release()
        super.onDestroy()
    }

    private fun handleBackAction(): Boolean {
        if (searchBridge.text.isNotEmpty() || searchBridge.hasFocus()) {
            hideSearchIme()
            searchBridge.setText("")
            renderer.postToRenderThread { scene.updateSearch("", false) }
            renderer.requestFrame()
            return true
        }
        return false
    }

    private fun focusSearchIme() {
        searchBridge.requestFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(searchBridge, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSearchIme() {
        searchBridge.clearFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(searchBridge.windowToken, 0)
    }

    private fun setupInsetsListener(root: View) {
        root.setOnApplyWindowInsetsListener { _, insets ->
            val density = resources.displayMetrics.density
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                renderer.postToRenderThread {
                    scene.updateDisplayConfig(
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
                renderer.postToRenderThread {
                    scene.updateDisplayConfig(density, top, bottom, 0f)
                }
            }
            renderer.requestFrame()
            insets
        }
        root.requestApplyInsets()
    }

    private fun configureEdgeToEdgeAndRefreshRate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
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

        // Negotiate highest refresh rate mode matching current resolution (120Hz / 144Hz)
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay
        } ?: return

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
    }

    private fun detectMaxRefreshRate(): Float {
        val dm = getSystemService(DisplayManager::class.java)
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: return 60f
        return display.supportedModes.maxOfOrNull { it.refreshRate } ?: display.refreshRate
    }

    private fun registerPredictiveBack() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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

    private fun unregisterPredictiveBack() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val cb = backInvokedCallback as? OnBackInvokedCallback ?: return
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
            backInvokedCallback = null
        }
    }

    private fun buildClockSnapshot(): ClockSnapshot {
        val now = Date()
        val is24 = android.text.format.DateFormat.is24HourFormat(this)
        val timeFmt = SimpleDateFormat(if (is24) "HH:mm" else "h:mm", Locale.getDefault())
        val dateFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
        return ClockSnapshot(
            timeText = timeFmt.format(now),
            dateText = dateFmt.format(now),
            minuteKey = System.currentTimeMillis() / 60_000L
        )
    }
}
