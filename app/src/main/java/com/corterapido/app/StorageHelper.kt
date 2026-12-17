package com.corterapido.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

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

    fun finalizeFile(context: Context, workFile: File, fileName: String): Result<String> {
        val treeUri = getOutputFolderUri(context)
            ?: return Result.success(workFile.absolutePath)

        return try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            val createdUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                "video/mp4",
                fileName
            ) ?: throw IllegalStateException("Não foi possível criar arquivo na pasta escolhida.")

            context.contentResolver.openOutputStream(createdUri)?.use { out ->
                workFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            } ?: throw IllegalStateException("Não foi possível gravar na pasta escolhida.")

            workFile.delete()
            Result.success("${getFolderDisplayName(context)}/$fileName")
        } catch (_: Exception) {
            // Fallback seguro para pasta Movies padrão caso permissão SAF tenha expirado
            try {
                val fallback = File(getDefaultMoviesDir(context), fileName)
                if (workFile.absolutePath != fallback.absolutePath) {
                    workFile.copyTo(fallback, overwrite = true)
                    workFile.delete()
                }
                Result.success(fallback.absolutePath)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}
