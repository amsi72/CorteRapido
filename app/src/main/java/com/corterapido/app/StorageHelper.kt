package com.corterapido.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File

data class SavedFileResult(
    val displayPath: String,
    val contentUri: Uri?,
    val localFilePath: String?
)

object StorageHelper {

    private const val PREFS_NAME = "corte_rapido_prefs"
    private const val KEY_OUTPUT_TREE_URI = "output_tree_uri"

    fun saveOutputFolderUri(context: Context, treeUri: Uri) {
        try {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        } catch (_: Exception) {
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_OUTPUT_TREE_URI, treeUri.toString())
            .apply()
    }

    fun getOutputFolderUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_OUTPUT_TREE_URI, null)
        return raw?.let { Uri.parse(it) }
    }

    fun getFolderDisplayName(context: Context): String {
        val uri = getOutputFolderUri(context) ?: return context.getString(R.string.folder_default_name)
        return try {
            val docId = DocumentsContract.getTreeDocumentId(uri)
            val cleaned = docId.substringAfter(':', docId)
            if (cleaned.isBlank()) context.getString(R.string.folder_custom_name) else cleaned
        } catch (_: Exception) {
            context.getString(R.string.folder_custom_name)
        }
    }

    fun getDefaultMoviesDir(context: Context): File {
        val moviesDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        if (!moviesDir.exists()) {
            moviesDir.mkdirs()
        }
        return moviesDir
    }

    fun prepareWorkFile(context: Context, fileName: String): File {
        val hasCustomFolder = getOutputFolderUri(context) != null
        val dir = if (hasCustomFolder) context.cacheDir else getDefaultMoviesDir(context)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, fileName)
    }

    fun readFileSizeBytes(context: Context, uri: Uri): Long {
        if (uri.scheme == "file") {
            return uri.path?.let { File(it).length() } ?: 0L
        }
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) {
                    val sz = c.getLong(0)
                    if (sz > 0L) return sz
                }
            }
        } catch (_: Exception) {
        }
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.coerceAtLeast(0L) } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    fun getBaseNameWithoutExtension(context: Context, uri: Uri): String {
        val rawName = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        } ?: "video"
        val base = rawName.substringBeforeLast('.')
        return base.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "video" }
    }

    fun buildCompressedFileName(
        context: Context,
        uri: Uri,
        config: CompressionConfig,
        plan: ResolvedCompressionPlan? = null
    ): String {
        val base = getBaseNameWithoutExtension(context, uri)
        val resTag = plan?.targetHeight?.let { "${it}p" } ?: "orig"
        val rendered = config.fileNamePattern
            .replace("{name}", base)
            .replace("{preset}", config.presetTag())
            .replace("{codec}", config.codec.tag)
            .replace("{res}", resTag)
            .replace("{time}", System.currentTimeMillis().toString())
            .replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
            .trim('_')
            .ifBlank { "${base}_comprimido" }
        return "${rendered}_${System.currentTimeMillis() % 10000}.mp4"
    }

    fun finalizeFile(context: Context, workFile: File, fileName: String): Result<String> {
        return finalizeFileWithUri(context, workFile, fileName).map { it.displayPath }
    }

    fun finalizeFileWithUri(context: Context, workFile: File, fileName: String): Result<SavedFileResult> {
        val treeUri = getOutputFolderUri(context)
            ?: return Result.success(
                SavedFileResult(
                    displayPath = workFile.absolutePath,
                    contentUri = null,
                    localFilePath = workFile.absolutePath
                )
            )

        var createdUri: Uri? = null
        return try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            val docUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                "video/mp4",
                fileName
            ) ?: throw IllegalStateException("Não foi possível criar arquivo na pasta escolhida.")
            createdUri = docUri

            context.contentResolver.openOutputStream(docUri)?.use { out ->
                workFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            } ?: throw IllegalStateException("Não foi possível gravar na pasta escolhida.")

            workFile.delete()
            Result.success(
                SavedFileResult(
                    displayPath = "${getFolderDisplayName(context)}/$fileName",
                    contentUri = docUri,
                    localFilePath = null
                )
            )
        } catch (_: Exception) {
            createdUri?.let { orphan ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, orphan) }
            }
            try {
                val fallback = File(getDefaultMoviesDir(context), fileName)
                if (workFile.absolutePath != fallback.absolutePath) {
                    workFile.copyTo(fallback, overwrite = true)
                    workFile.delete()
                }
                Result.success(
                    SavedFileResult(
                        displayPath = fallback.absolutePath,
                        contentUri = null,
                        localFilePath = fallback.absolutePath
                    )
                )
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}
