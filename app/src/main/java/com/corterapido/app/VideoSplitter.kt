package com.corterapido.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil
import kotlin.math.min

class VideoSplitter(private val context: Context) {

    suspend fun split(
        inputUri: Uri,
        segmentDurationSec: Int,
        outputDir: File,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long? = null,
        removeSilence: Boolean = false,
        cropConfig: CropConfig? = null,
        compressionConfig: CompressionConfig? = null,
        onSegmentProgress: (currentPart: Int, totalParts: Int, overallPercent: Int) -> Unit = { _, _, _ -> }
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        var preparedTempFile: File? = null
        val createdFiles = mutableListOf<File>()
        try {
            if (segmentDurationSec <= 0) {
                return@withContext Result.failure(IllegalArgumentException("Duração deve ser maior que zero."))
            }

            val originalDurationMs = readDurationMs(inputUri)
            if (originalDurationMs <= 0L) {
                return@withContext Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo."))
            }

            if (!outputDir.exists()) {
                outputDir.mkdirs()
            }

            val (safeStart, safeEnd) = SilenceRemover.resolveEffectiveRange(originalDurationMs, rangeStartMs, rangeEndMs)

            val splitSourceUri: Uri
            val splitStartMs: Long
            val splitEndMs: Long
            val splitCropConfig: CropConfig?
            val progressBase: Int
            val progressScale: Double

            if (removeSilence) {
                val tempFile = File(context.cacheDir, "split_prep_${System.currentTimeMillis()}.mp4")
                preparedTempFile = tempFile
                val silenceRemover = SilenceRemover(context)
                val prepResult = silenceRemover.removeSilence(
                    inputUri = inputUri,
                    outputPath = tempFile.absolutePath,
                    rangeStartMs = safeStart,
                    rangeEndMs = safeEnd,
                    cropConfig = cropConfig,
                    compressionConfig = null,
                    onProgress = { prepProgress ->
                        onSegmentProgress(1, 1, (prepProgress * 0.5).toInt().coerceIn(0, 50))
                    }
                )
                prepResult.getOrElse { error ->
                    return@withContext Result.failure(error)
                }

                splitSourceUri = Uri.fromFile(tempFile)
                val preparedDurationMs = readDurationMs(splitSourceUri)
                if (preparedDurationMs <= 0L) {
                    return@withContext Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo processado."))
                }
                splitStartMs = 0L
                splitEndMs = preparedDurationMs
                splitCropConfig = null
                progressBase = 50
                progressScale = 0.5
            } else {
                splitSourceUri = inputUri
                splitStartMs = safeStart
                splitEndMs = safeEnd
                splitCropConfig = cropConfig
                progressBase = 0
                progressScale = 1.0
            }

            val effectiveDurationMs = splitEndMs - splitStartMs
            if (effectiveDurationMs <= 0L) {
                return@withContext Result.failure(IllegalStateException("Intervalo de vídeo inválido para divisão."))
            }

            val segmentMs = segmentDurationSec * 1000L
            val totalParts = ceil(effectiveDurationMs.toDouble() / segmentMs.toDouble()).toInt().coerceAtLeast(1)
            val timestamp = System.currentTimeMillis()
            val trimmer = VideoTrimmer(context)
            val outputFiles = mutableListOf<String>()

            for (i in 0 until totalParts) {
                currentCoroutineContext().ensureActive()
                val partStartMs = splitStartMs + (i * segmentMs)
                val partEndMs = min(partStartMs + segmentMs, splitEndMs)
                if (partEndMs - partStartMs < 100L) break

                val outFile = File(outputDir, "parte_${i + 1}_$timestamp.mp4")
                createdFiles.add(outFile)
                val result = trimmer.trim(
                    inputUri = splitSourceUri,
                    startMs = partStartMs,
                    endMs = partEndMs,
                    outputPath = outFile.absolutePath,
                    cropConfig = splitCropConfig,
                    compressionConfig = compressionConfig,
                    onProgress = { partProgress ->
                        val rawOverall = ((i * 100) + partProgress) / totalParts
                        val scaled = progressBase + (rawOverall * progressScale).toInt()
                        onSegmentProgress(i + 1, totalParts, scaled.coerceIn(0, 100))
                    }
                )

                val savedPath = result.getOrElse { error ->
                    createdFiles.forEach { runCatching { if (it.exists()) it.delete() } }
                    return@withContext Result.failure(error)
                }
                outputFiles.add(savedPath)
            }

            if (outputFiles.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Intervalo de vídeo inválido para divisão."))
            }

            Result.success(outputFiles)
        } catch (ce: CancellationException) {
            createdFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            throw ce
        } catch (e: Exception) {
            createdFiles.forEach { runCatching { if (it.exists()) it.delete() } }
            Result.failure(e)
        } finally {
            preparedTempFile?.let {
                runCatching { if (it.exists()) it.delete() }
            }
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
            runCatching { retriever.release() }
        }
    }
}
