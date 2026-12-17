package dev.opentoinnovate.mozart.platform.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import dev.opentoinnovate.mozart.core.update.RemoteBuildInfo
import dev.opentoinnovate.mozart.core.update.UpdateInfoParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Checks GitHub Pages / Releases metadata, downloads signed Mozart APK updates with
 * SHA-256 verification, and commits them directly via [PackageInstaller.Session].
 */
class MozartUpdater(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MozartUpdater").apply { isDaemon = true }
    }

    fun checkForUpdate(onResult: (Result<RemoteBuildInfo>) -> Unit) {
        if (ioExecutor.isShutdown) return
        ioExecutor.execute {
            val result = runCatching {
                val url = "${UpdateInfoParser.BUILD_INFO_URL}?t=${System.currentTimeMillis()}"
                val json = fetchText(url)
                UpdateInfoParser.parse(json)
                    ?: throw IOException("Unable to parse remote build-info.json")
            }
            mainHandler.post { onResult(result) }
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return runCatching {
            appContext.packageManager.canRequestPackageInstalls()
        }.getOrDefault(false)
    }

    fun openUnknownSourcesSettings() {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }
    }

    fun downloadAndInstall(
        info: RemoteBuildInfo,
        onProgress: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (ioExecutor.isShutdown) return
        ioExecutor.execute {
            try {
                mainHandler.post {
                    onProgress("Downloading v${info.version}-b${info.buildNumber} (${info.apkKb} KB)...")
                }

                val targetFile = File(appContext.cacheDir, "mozart-update.apk")
                val primaryUrl = UpdateInfoParser.downloadUrl(info)
                val fallbackUrl = UpdateInfoParser.pagesDownloadUrl(info)

                val sha256Hex = try {
                    downloadWithSha256(primaryUrl, targetFile)
                } catch (primaryErr: Throwable) {
                    if (fallbackUrl != primaryUrl) {
                        downloadWithSha256(fallbackUrl, targetFile)
                    } else {
                        throw primaryErr
                    }
                }

                if (targetFile.length() <= 0L) {
                    throw IOException("Downloaded APK is empty")
                }

                if (info.apkSha256.isNotBlank() &&
                    !sha256Hex.equals(info.apkSha256.trim(), ignoreCase = true)
                ) {
                    targetFile.delete()
                    throw IOException(
                        "SHA-256 mismatch (expected ${info.apkSha256.take(12)}…, got ${sha256Hex.take(12)}…)"
                    )
                }

                mainHandler.post { onProgress("Preparing PackageInstaller session...") }
                commitInstallSession(targetFile)
            } catch (t: Throwable) {
                val msg = "${t.javaClass.simpleName}: ${t.message ?: "Update failed"}"
                mainHandler.post { onError(msg) }
            }
        }
    }

    fun destroy() {
        ioExecutor.shutdownNow()
    }

    private fun commitInstallSession(apkFile: File) {
        val packageInstaller = appContext.packageManager.packageInstaller

        // Clear any stale abandoned sessions held by this package before starting a fresh one.
        runCatching {
            for (existing in packageInstaller.mySessions) {
                packageInstaller.abandonSession(existing.sessionId)
            }
        }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(appContext.packageName)
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            setSize(apkFile.length())
        }

        val sessionId = packageInstaller.createSession(params)
        var session: PackageInstaller.Session? = null
        try {
            session = packageInstaller.openSession(sessionId)
            session.openWrite("mozart_update.apk", 0L, apkFile.length()).use { out ->
                apkFile.inputStream().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                }
                session.fsync(out)
            }

            val callbackIntent = Intent(appContext, UpdateInstallReceiver::class.java).apply {
                action = UpdateInstallReceiver.ACTION_INSTALL_RESULT
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            val pendingIntent = PendingIntent.getBroadcast(appContext, sessionId, callbackIntent, flags)
            session.commit(pendingIntent.intentSender)
        } catch (t: Throwable) {
            runCatching { session?.abandon() }
            throw t
        } finally {
            runCatching { session?.close() }
        }
    }

    private fun fetchText(urlString: String): String {
        val conn = openConnectionFollowingRedirects(urlString)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code fetching build-info.json")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadWithSha256(urlString: String, targetFile: File): String {
        if (targetFile.exists()) targetFile.delete()
        val conn = openConnectionFollowingRedirects(urlString)
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code downloading APK")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                FileOutputStream(targetFile).use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                    }
                    out.flush()
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnectionFollowingRedirects(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "MozartLauncher-Updater")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirect without Location header")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IOException("Too many redirects")
    }

    companion object {
        fun installedInfo(context: Context): Pair<Long, String> {
            return runCatching {
                val pm = context.packageManager
                val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(context.packageName, 0)
                }
                val code = pkgInfo.longVersionCode
                val name = pkgInfo.versionName ?: "0.1.0"
                code to name
            }.getOrDefault(0L to "unknown")
        }
    }
}
