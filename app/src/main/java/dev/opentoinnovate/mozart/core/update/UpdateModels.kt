package dev.opentoinnovate.mozart.core.update

data class RemoteBuildInfo(
    val version: String,
    val versionCode: Long,
    val buildNumber: Int,
    val commit: String,
    val apkFile: String,
    val apkBytes: Long,
    val apkKb: Int,
    val apkSha256: String,
    val releaseUrl: String
)

object UpdateInfoParser {
    const val PAGES_BASE_URL = "https://opentoinnovate.github.io/MozartLauncher"
    const val BUILD_INFO_URL = "$PAGES_BASE_URL/build-info.json"

    fun parse(json: String): RemoteBuildInfo? {
        val apkFile = extractString(json, "apkFile")?.takeIf { it.isNotBlank() } ?: return null
        val versionCode = extractLong(json, "versionCode") ?: return null
        val version = extractString(json, "version") ?: "0.2.0"
        val buildNumber = extractLong(json, "buildNumber")?.toInt() ?: 0
        val commit = extractString(json, "commit").orEmpty()
        val apkBytes = extractLong(json, "apkBytes") ?: 0L
        val apkKb = extractLong(json, "apkKb")?.toInt() ?: ((apkBytes / 1024L).toInt())
        val apkSha256 = extractString(json, "apkSha256").orEmpty()
        val releaseUrl = extractString(json, "releaseUrl").orEmpty()

        return RemoteBuildInfo(
            version = version,
            versionCode = versionCode,
            buildNumber = buildNumber,
            commit = commit,
            apkFile = apkFile,
            apkBytes = apkBytes,
            apkKb = apkKb,
            apkSha256 = apkSha256,
            releaseUrl = releaseUrl
        )
    }

    fun pagesDownloadUrl(info: RemoteBuildInfo, basePagesUrl: String = PAGES_BASE_URL): String {
        val base = basePagesUrl.trimEnd('/')
        return "$base/${info.apkFile}?v=${info.versionCode}"
    }

    fun downloadUrl(info: RemoteBuildInfo, basePagesUrl: String = PAGES_BASE_URL): String {
        return info.releaseUrl.ifBlank { pagesDownloadUrl(info, basePagesUrl) }
    }

    fun isNewer(remote: RemoteBuildInfo, installedVersionCode: Long): Boolean {
        return remote.versionCode > installedVersionCode
    }

    private fun extractString(json: String, key: String): String? {
        val regex = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        val raw = regex.find(json)?.groupValues?.getOrNull(1) ?: return null
        return raw.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\/", "/")
    }

    private fun extractLong(json: String, key: String): Long? {
        val regex = Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+)""")
        return regex.find(json)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }
}
