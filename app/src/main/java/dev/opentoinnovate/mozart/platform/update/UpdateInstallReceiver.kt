package dev.opentoinnovate.mozart.platform.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/**
 * Receives commit results from Android's [PackageInstaller.Session] and forwards
 * exact system status codes and error diagnostics back to the UI.
 */
class UpdateInstallReceiver : BroadcastReceiver() {

    sealed interface InstallOutcome {
        data object PendingConfirmation : InstallOutcome
        data object Success : InstallOutcome
        data object Canceled : InstallOutcome
        data class Failure(
            val statusCode: Int,
            val statusName: String,
            val message: String
        ) : InstallOutcome
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent == null) {
                    listener?.invoke(
                        InstallOutcome.Failure(
                            statusCode = status,
                            statusName = "PENDING_ACTION_MISSING",
                            message = message.ifBlank { "System confirmation intent missing" }
                        )
                    )
                    return
                }
                val launched = runCatching {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirmIntent)
                }
                if (launched.isSuccess) {
                    listener?.invoke(InstallOutcome.PendingConfirmation)
                } else {
                    val err = launched.exceptionOrNull()?.message ?: "Unable to launch installer confirmation"
                    listener?.invoke(
                        InstallOutcome.Failure(
                            statusCode = status,
                            statusName = "CONFIRM_LAUNCH_FAILED",
                            message = err
                        )
                    )
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                listener?.invoke(InstallOutcome.Success)
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                listener?.invoke(InstallOutcome.Canceled)
            }

            else -> {
                listener?.invoke(
                    InstallOutcome.Failure(
                        statusCode = status,
                        statusName = statusCodeName(status),
                        message = message.ifBlank { "Installer rejected update without extra details" }
                    )
                )
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "dev.opentoinnovate.mozartlauncher.action.UPDATE_INSTALL_RESULT"

        @Volatile
        var listener: ((InstallOutcome) -> Unit)? = null

        fun statusCodeName(status: Int): String = when (status) {
            PackageInstaller.STATUS_FAILURE -> "STATUS_FAILURE"
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "STATUS_FAILURE_BLOCKED"
            PackageInstaller.STATUS_FAILURE_ABORTED -> "STATUS_FAILURE_ABORTED"
            PackageInstaller.STATUS_FAILURE_INVALID -> "STATUS_FAILURE_INVALID"
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "STATUS_FAILURE_CONFLICT"
            PackageInstaller.STATUS_FAILURE_STORAGE -> "STATUS_FAILURE_STORAGE"
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "STATUS_FAILURE_INCOMPATIBLE"
            else -> "STATUS_$status"
        }
    }
}
