package com.corterapido.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

sealed class UpdateCheckResult {
    data class UpdateAvailable(
        val latestVersion: String,
        val releaseUrl: String,
        val apkUrl: String?
    ) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

object UpdateChecker {

    private const val LATEST_RELEASE_API = "https://api.github.com/repos/amsi72/CorteRapido/releases/latest"
    private const val RELEASES_PAGE = "https://github.com/amsi72/CorteRapido/releases"
    private const val MAX_APK_SIZE_BYTES = 150L * 1024L * 1024L
    private const val MAX_JSON_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_REDIRECTS = 5

    internal fun isHttpsUrl(urlString: String): Boolean {
        return try {
            val parsed = URL(urlString)
            parsed.protocol.equals("https", ignoreCase = true) && !parsed.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    internal fun isTrustedGitHubUrl(urlString: String): Boolean {
        return try {
            val parsed = URL(urlString)
            if (!parsed.protocol.equals("https", ignoreCase = true)) return false
            val host = parsed.host.lowercase()
            host == "github.com" ||
                host == "api.github.com" ||
                host == "raw.githubusercontent.com" ||
                host.endsWith(".githubusercontent.com")
        } catch (_: Exception) {
            false
        }
    }

    suspend fun checkForUpdates(currentVersion: String): UpdateCheckResult = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(LATEST_RELEASE_API)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "CorteRapido-Android")
            }

            val code = connection.responseCode
            if (code == 404) {
                return@withContext UpdateCheckResult.UpToDate(currentVersion)
            }
            if (code !in 200..299) {
                return@withContext UpdateCheckResult.Error("HTTP $code")
            }

            val body = readBoundedText(connection, MAX_JSON_RESPONSE_BYTES)
                ?: return@withContext UpdateCheckResult.Error("Resposta inválida")
            val json = JSONObject(body)
            val rawTag = json.optString("tag_name", "").trim()
            val rawHtmlUrl = json.optString("html_url", RELEASES_PAGE).trim()
            val htmlUrl = if (isTrustedGitHubUrl(rawHtmlUrl)) rawHtmlUrl else RELEASES_PAGE
            if (rawTag.isBlank()) {
                return@withContext UpdateCheckResult.UpToDate(currentVersion)
            }

            var apkDownloadUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true) && !name.contains("unsigned", ignoreCase = true)) {
                        val dl = asset.optString("browser_download_url", "").trim()
                        if (dl.isNotBlank() && isTrustedGitHubUrl(dl)) {
                            apkDownloadUrl = dl
                            break
                        }
                    }
                }
            }

            val latestClean = rawTag.removePrefix("v").removePrefix("V")
            val currentClean = currentVersion.removePrefix("v").removePrefix("V")

            if (isNewerVersion(latestClean, currentClean)) {
                UpdateCheckResult.UpdateAvailable(latestClean, htmlUrl, apkDownloadUrl)
            } else {
                UpdateCheckResult.UpToDate(currentClean)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.localizedMessage ?: "Erro de conexão")
        } finally {
            connection?.disconnect()
        }
    }

    private val downloadMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun downloadAndInstallUpdate(
        context: Context,
        apkUrl: String?,
        releaseUrl: String,
        onStatus: (String) -> Unit
    ) {
        val appContext = context.applicationContext
        val safeReleaseUrl = if (isTrustedGitHubUrl(releaseUrl)) releaseUrl else RELEASES_PAGE
        val validatedApkUrl = apkUrl?.takeIf { it.isNotBlank() && isTrustedGitHubUrl(it) }
        if (validatedApkUrl == null) {
            withContext(Dispatchers.Main) {
                openBrowserFallback(appContext, safeReleaseUrl)
            }
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appContext.packageManager.canRequestPackageInstalls()) {
            withContext(Dispatchers.Main) {
                onStatus(appContext.getString(R.string.update_install_permission_hint))
                try {
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${appContext.packageName}")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appContext.startActivity(permIntent)
                } catch (_: Exception) {
                    openBrowserFallback(appContext, safeReleaseUrl)
                }
            }
            return
        }

        if (!downloadMutex.tryLock()) return
        try {
            withContext(Dispatchers.Main) {
                onStatus(appContext.getString(R.string.update_downloading))
            }

            val apkFile = withContext(Dispatchers.IO) {
                var activeConn: HttpURLConnection? = null
                var targetFile: File? = null
                try {
                    var currentUrl: String = validatedApkUrl
                    var redirects = 0
                    while (redirects < MAX_REDIRECTS) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (!isTrustedRedirectUrl(currentUrl)) return@withContext null
                        val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            instanceFollowRedirects = false
                            connectTimeout = 15_000
                            readTimeout = 30_000
                            setRequestProperty("Accept", "application/octet-stream")
                            setRequestProperty("User-Agent", "CorteRapido-Android")
                        }
                        val code = try {
                            conn.responseCode
                        } catch (t: Throwable) {
                            runCatching { conn.disconnect() }
                            throw t
                        }
                        if (code in 300..399) {
                            val location = conn.getHeaderField("Location")
                            runCatching { conn.disconnect() }
                            if (location.isNullOrBlank()) return@withContext null
                            val resolved = URL(URL(currentUrl), location).toString()
                            if (!isTrustedRedirectUrl(resolved)) return@withContext null
                            currentUrl = resolved
                            redirects++
                        } else {
                            activeConn = conn
                            break
                        }
                    }

                    val conn = activeConn ?: return@withContext null
                    if (conn.responseCode !in 200..299) {
                        return@withContext null
                    }
                    if (conn.contentLengthLong > MAX_APK_SIZE_BYTES) {
                        return@withContext null
                    }

                    val updatesDir = File(appContext.cacheDir, "updates")
                    if (!updatesDir.exists()) updatesDir.mkdirs()
                    updatesDir.listFiles()?.forEach { old ->
                        if (old.name.endsWith(".apk", ignoreCase = true)) runCatching { old.delete() }
                    }

                    val outFile = File(updatesDir, "corte-rapido-update.apk")
                    targetFile = outFile

                    var totalRead = 0L
                    conn.inputStream.use { input ->
                        outFile.outputStream().use { output ->
                            val buffer = ByteArray(16_384)
                            while (true) {
                                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                totalRead += read
                                if (totalRead > MAX_APK_SIZE_BYTES) {
                                    throw IllegalStateException("APK excede limite permitido")
                                }
                                output.write(buffer, 0, read)
                            }
                            output.flush()
                        }
                    }

                    if (!outFile.exists() || outFile.length() <= 0L) {
                        runCatching { outFile.delete() }
                        return@withContext null
                    }

                    if (!validateDownloadedApk(appContext, outFile)) {
                        runCatching { outFile.delete() }
                        return@withContext null
                    }

                    outFile
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    targetFile?.let { runCatching { it.delete() } }
                    throw ce
                } catch (_: Exception) {
                    targetFile?.let { runCatching { it.delete() } }
                    null
                } finally {
                    runCatching { activeConn?.disconnect() }
                }
            }

            withContext(Dispatchers.Main) {
                if (apkFile == null) {
                    onStatus(appContext.getString(R.string.update_download_failed))
                    openBrowserFallback(appContext, safeReleaseUrl)
                    return@withContext
                }

                try {
                    val apkUri = FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.fileprovider",
                        apkFile
                    )
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(apkUri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    appContext.startActivity(installIntent)
                } catch (_: Exception) {
                    onStatus(appContext.getString(R.string.update_download_failed))
                    openBrowserFallback(appContext, safeReleaseUrl)
                }
            }
        } finally {
            downloadMutex.unlock()
        }
    }

    internal fun isTrustedRedirectUrl(url: String): Boolean {
        if (isTrustedGitHubUrl(url)) return true
        return try {
            val parsed = URL(url)
            if (!parsed.protocol.equals("https", ignoreCase = true)) return false
            val host = parsed.host.lowercase()
            host == "objects.githubusercontent.com" ||
                host == "release-assets.githubusercontent.com" ||
                host == "github-releases.githubusercontent.com" ||
                host.endsWith(".githubusercontent.com") ||
                host.endsWith(".blob.core.windows.net") ||
                (host.endsWith(".s3.amazonaws.com") && host.contains("github-production-release-asset"))
        } catch (_: Exception) {
            false
        }
    }

    private fun validateDownloadedApk(context: Context, apkFile: File): Boolean {
        return try {
            val pm = context.packageManager
            val archiveInfo = loadArchivePackageInfo(pm, apkFile.absolutePath) ?: return false
            if (archiveInfo.packageName != context.packageName) return false

            val installedInfo = loadInstalledPackageInfo(pm, context.packageName) ?: return false
            val archiveCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
            val installedCode = PackageInfoCompat.getLongVersionCode(installedInfo)
            if (archiveCode <= installedCode) return false

            val installedDigests = extractSigningSha256Digests(installedInfo)
            val archiveDigests = extractSigningSha256Digests(archiveInfo)
            if (installedDigests.isEmpty() || archiveDigests.isEmpty()) return false

            val hasMultiple = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                (installedInfo.signingInfo?.hasMultipleSigners() == true || archiveInfo.signingInfo?.hasMultipleSigners() == true)
            if (hasMultiple) {
                archiveDigests == installedDigests
            } else {
                installedDigests.intersect(archiveDigests).isNotEmpty()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun loadArchivePackageInfo(pm: PackageManager, apkPath: String): PackageInfo? {
        val primary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkPath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && primary != null && primary.signingInfo == null) {
            @Suppress("DEPRECATION")
            val legacy = pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
            if (legacy != null) return legacy
        }
        return primary
    }

    private fun loadInstalledPackageInfo(pm: PackageManager, packageName: String): PackageInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractSigningSha256Digests(info: PackageInfo): Set<String> {
        val rawSignatures: List<ByteArray> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && info.signingInfo != null) {
            val signingInfo = info.signingInfo!!
            val certs = if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
            certs?.map { it.toByteArray() } ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.map { it.toByteArray() } ?: emptyList()
        }

        if (rawSignatures.isEmpty()) return emptySet()

        val md = MessageDigest.getInstance("SHA-256")
        return rawSignatures.map { bytes ->
            md.digest(bytes).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun readBoundedText(conn: HttpURLConnection, maxBytes: Int): String? {
        if (conn.contentLengthLong > maxBytes.toLong()) return null
        val out = ByteArrayOutputStream()
        conn.inputStream.use { input ->
            val buffer = ByteArray(8_192)
            var total = 0
            while (true) {
                if (Thread.currentThread().isInterrupted) return null
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun openBrowserFallback(context: Context, url: String) {
        if (!isHttpsUrl(url)) return
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    internal fun isNewerVersion(latest: String, current: String): Boolean {
        val latestCore = latest.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
        val currentCore = current.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
        val latestParts = latestCore.split(".").mapNotNull { it.filter { c -> c.isDigit() }.toIntOrNull() }
        val currentParts = currentCore.split(".").mapNotNull { it.filter { c -> c.isDigit() }.toIntOrNull() }
        if (latestParts.isEmpty() || currentParts.isEmpty()) return false
        val maxLen = maxOf(latestParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l > c) return true
            if (l < c) return false
        }
        return false
    }
}
