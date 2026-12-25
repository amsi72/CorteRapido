package com.corterapido.app

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VideoTrimmer(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun trim(
        inputUri: Uri,
        startMs: Long,
        endMs: Long,
        outputPath: String,
        cropConfig: CropConfig? = null,
        compressionConfig: CompressionConfig? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (startMs < 0L || endMs <= startMs) {
                return@withContext Result.failure(IllegalArgumentException("Intervalo de tempo inválido."))
            }
            val clippingConfiguration = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs)
                .setEndPositionMs(endMs)
                .build()

            val mediaItem = MediaItem.Builder()
                .setUri(inputUri)
                .setClippingConfiguration(clippingConfiguration)
                .build()

            val plan = compressionConfig?.resolveForVideo(context, inputUri)
            val cropEffect = cropConfig?.toMedia3Crop(context, inputUri)
            val effects = VideoCompressor.buildVideoEffects(cropEffect, plan)
            val editedBuilder = EditedMediaItem.Builder(mediaItem)
            if (plan?.removeAudio == true) {
                editedBuilder.setRemoveAudio(true)
            }
            if (effects.isNotEmpty()) {
                editedBuilder.setEffects(Effects(emptyList(), effects))
            }
            val editedItem = editedBuilder.build()

            TransformerRunner.run(
                context = context,
                plan = plan,
                outputPath = outputPath,
                onProgress = onProgress
            ) { transformer ->
                transformer.start(editedItem, outputPath)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
