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

class VideoCropper(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun crop(
        inputUri: Uri,
        outputPath: String,
        cropConfig: CropConfig,
        compressionConfig: CompressionConfig? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (!cropConfig.isActive()) {
                return@withContext Result.failure(IllegalArgumentException("Selecione uma área ou formato de enquadramento válido."))
            }
            val cropEffect = cropConfig.toMedia3Crop(context, inputUri)
            if (cropEffect == null && cropConfig.preset == CropPreset.FREE) {
                return@withContext Result.failure(IllegalArgumentException("Selecione uma área ou formato de enquadramento válido."))
            }

            val plan = compressionConfig?.resolveForVideo(context, inputUri)
            val effects = VideoCompressor.buildVideoEffects(cropEffect, plan)
            val mediaItem = MediaItem.fromUri(inputUri)
            val editedBuilder = EditedMediaItem.Builder(mediaItem)
            if (effects.isNotEmpty()) {
                editedBuilder.setEffects(Effects(emptyList(), effects))
            }
            if (plan?.removeAudio == true) {
                editedBuilder.setRemoveAudio(true)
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
