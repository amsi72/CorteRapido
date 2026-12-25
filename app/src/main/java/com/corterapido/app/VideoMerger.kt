package com.corterapido.app

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VideoMerger(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun merge(
        inputUris: List<Uri>,
        outputPath: String,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long? = null,
        removeSilence: Boolean = false,
        cropConfig: CropConfig? = null,
        compressionConfig: CompressionConfig? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val silenceRemover = SilenceRemover(context)
            val hasTimeFilter = rangeStartMs > 0L || (rangeEndMs != null && rangeEndMs > 0L)
            if (inputUris.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Selecione pelo menos um vídeo."))
            }
            val plan = compressionConfig?.resolveForVideos(context, inputUris)
            val items = mutableListOf<EditedMediaItem>()

            for (uri in inputUris) {
                val cropEffect = cropConfig?.toMedia3Crop(context, uri)
                val effects = VideoCompressor.buildVideoEffects(cropEffect, plan)
                val durationMs = if (hasTimeFilter || removeSilence) silenceRemover.readDurationMs(uri) else 0L

                val segments = if (durationMs > 0L && (hasTimeFilter || removeSilence)) {
                    val (safeStart, safeEnd) = SilenceRemover.resolveEffectiveRange(durationMs, rangeStartMs, rangeEndMs)
                    if (removeSilence) {
                        silenceRemover.detectNonSilentSegmentsInRange(
                            uri = uri,
                            durationMs = durationMs,
                            rangeStartMs = safeStart,
                            rangeEndMs = safeEnd
                        )
                    } else {
                        listOf(safeStart to safeEnd)
                    }
                } else if ((removeSilence || hasTimeFilter) && durationMs <= 0L) {
                    return@withContext Result.failure(IllegalStateException("Não foi possível ler a duração de um dos vídeos."))
                } else {
                    listOf(0L to 0L)
                }

                for ((segStart, segEnd) in segments) {
                    val mediaBuilder = MediaItem.Builder().setUri(uri)
                    if (durationMs > 0L && segEnd > segStart && (segStart > 0L || segEnd < durationMs)) {
                        val clipConfig = MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(segStart)
                            .setEndPositionMs(segEnd)
                            .build()
                        mediaBuilder.setClippingConfiguration(clipConfig)
                    }
                    val builder = EditedMediaItem.Builder(mediaBuilder.build())
                    if (plan?.removeAudio == true) {
                        builder.setRemoveAudio(true)
                    }
                    if (effects.isNotEmpty()) {
                        builder.setEffects(Effects(emptyList(), effects))
                    }
                    items.add(builder.build())
                }
            }

            if (items.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Nenhum trecho com áudio detectado acima do limite."))
            }

            val sequence = EditedMediaItemSequence.Builder(items).build()
            val composition = Composition.Builder(sequence).build()

            TransformerRunner.run(
                context = context,
                plan = plan,
                outputPath = outputPath,
                onProgress = onProgress
            ) { transformer ->
                transformer.start(composition, outputPath)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
