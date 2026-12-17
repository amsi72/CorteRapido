package com.corterapido.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil
import kotlin.math.min

class VideoSplitter(private val context: Context) {

    suspend fun split(
        inputUri: Uri,
        segmentDurationSec: Int,
        outputDir: File,
        cropConfig: CropConfig? = null,
        onSegmentProgress: (currentPart: Int, totalParts: Int, overallPercent: Int) -> Unit = { _, _, _ -> }
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            if (segmentDurationSec <= 0) {
                return@withContext Result.failure(IllegalArgumentException("Duração deve ser maior que zero."))
            }

            val durationMs = readDurationMs(inputUri)
            if (durationMs <= 0L) {
                return@withContext Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo."))
            }

            if (!outputDir.exists()) {
                outputDir.mkdirs()
            }

            val segmentMs = segmentDurationSec * 1000L
            val totalParts = ceil(durationMs.toDouble() / segmentMs.toDouble()).toInt().coerceAtLeast(1)
            val timestamp = System.currentTimeMillis()
            val trimmer = VideoTrimmer(context)
            val outputFiles = mutableListOf<String>()

            for (i in 0 until totalParts) {
                val startMs = i * segmentMs
                val endMs = min((i + 1) * segmentMs, durationMs)
                if (endMs <= startMs) break

                val outFile = File(outputDir, "parte_${i + 1}_$timestamp.mp4")
                val result = trimmer.trim(
                    inputUri = inputUri,
                    startMs = startMs,
                    endMs = endMs,
                    outputPath = outFile.absolutePath,
                    cropConfig = cropConfig,
                    onProgress = { partProgress ->
                        val overall = ((i * 100) + partProgress) / totalParts
                        onSegmentProgress(i + 1, totalParts, overall.coerceIn(0, 100))
                    }
                )

                val savedPath = result.getOrElse { error ->
                    return@withContext Result.failure(error)
                }
                outputFiles.add(savedPath)
            }

            Result.success(outputFiles)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun readDurationMs(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            retriever.release()
        }
    }
}
