package com.corterapido.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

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

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val rawTag = json.optString("tag_name", "").trim()
            val htmlUrl = json.optString("html_url", RELEASES_PAGE)
            if (rawTag.isBlank()) {
                return@withContext UpdateCheckResult.UpToDate(currentVersion)
            }

            var apkDownloadUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        val dl = asset.optString("browser_download_url", "").trim()
                        if (dl.isNotBlank()) {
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

    suspend fun downloadAndInstallUpdate(
        context: Context,
        apkUrl: String?,
        releaseUrl: String,
        onStatus: (String) -> Unit
    ) {
        if (apkUrl.isNullOrBlank()) {
            withContext(Dispatchers.Main) {
                openBrowserFallback(context, releaseUrl)
            }
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            withContext(Dispatchers.Main) {
                onStatus(context.getString(R.string.update_install_permission_hint))
                try {
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(permIntent)
                } catch (_: Exception) {
                    openBrowserFallback(context, releaseUrl)
                }
            }
            return
        }

        withContext(Dispatchers.Main) {
            onStatus(context.getString(R.string.update_downloading))
        }

        val apkFile = withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                val updatesDir = File(context.cacheDir, "updates")
                if (!updatesDir.exists()) updatesDir.mkdirs()
                updatesDir.listFiles()?.forEach { old ->
                    if (old.name.endsWith(".apk", ignoreCase = true)) old.delete()
                }

                val targetFile = File(updatesDir, "corte-rapido-update.apk")
                connection = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "CorteRapido-Android")
                }

                if (connection.responseCode !in 200..299) {
                    return@withContext null
                }

                connection.inputStream.use { input ->
                    targetFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                if (targetFile.exists() && targetFile.length() > 0L) targetFile else null
            } catch (_: Exception) {
                null
            } finally {
                connection?.disconnect()
            }
        }

        withContext(Dispatchers.Main) {
            if (apkFile == null) {
                onStatus(context.getString(R.string.update_download_failed))
                openBrowserFallback(context, releaseUrl)
                return@withContext
            }

            try {
                val apkUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
            } catch (_: Exception) {
                onStatus(context.getString(R.string.update_download_failed))
                openBrowserFallback(context, releaseUrl)
            }
        }
    }

    private fun openBrowserFallback(context: Context, url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun isNewerVersion(latest: String, current: String): Boolean {
        val latestParts = latest.split(".").mapNotNull { it.toIntOrNull() }
        val currentParts = current.split(".").mapNotNull { it.toIntOrNull() }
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
