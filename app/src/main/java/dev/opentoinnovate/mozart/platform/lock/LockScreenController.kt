package dev.opentoinnovate.mozart.platform.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.text.format.DateFormat
import dev.opentoinnovate.mozart.core.state.ClockSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages minute-boundary clock snapshots (rendering 1 frame/min when idle)
 * and Android Keyguard / screen-off lock-state transitions.
 */
class LockScreenController(
    private val context: Context,
    private val onClockUpdated: (ClockSnapshot) -> Unit,
    private val onScreenLocked: () -> Unit,
    private val onKeyguardDismissed: () -> Unit
) {
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> onClockUpdated(currentClockSnapshot())

                Intent.ACTION_SCREEN_OFF -> {
                    onClockUpdated(currentClockSnapshot())
                    onScreenLocked()
                }

                Intent.ACTION_SCREEN_ON -> {
                    onClockUpdated(currentClockSnapshot())
                }

                Intent.ACTION_USER_PRESENT -> {
                    onKeyguardDismissed()
                }
            }
        }
    }

    fun start() {
        if (!registered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
            registered = true
        }
        onClockUpdated(currentClockSnapshot())
    }

    fun stop() {
        if (registered) {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered
            }
            registered = false
        }
    }

    fun currentClockSnapshot(): ClockSnapshot {
        val now = Date()
        val is24 = DateFormat.is24HourFormat(context)
        val timeFmt = SimpleDateFormat(if (is24) "HH:mm" else "h:mm", Locale.getDefault())
        val dateFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
        return ClockSnapshot(
            timeText = timeFmt.format(now),
            dateText = dateFmt.format(now),
            minuteKey = System.currentTimeMillis() / 60_000L
        )
    }

    fun isKeyguardLocked(): Boolean {
        val km = context.getSystemService(KeyguardManager::class.java)
        return km?.isKeyguardLocked == true
    }

    fun requestUnlock(activity: Activity, onUnlocked: () -> Unit = {}) {
        val km = activity.getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) {
            km.requestDismissKeyguard(
                activity,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        onUnlocked()
                    }
                }
            )
        } else {
            onUnlocked()
        }
    }
}
