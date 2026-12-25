package com.corterapido.app

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class VideoCompressor(private val context: Context) {

    companion object {
        @OptIn(UnstableApi::class)
        fun buildVideoEffects(
            cropEffect: Effect?,
            plan: ResolvedCompressionPlan?
        ): List<Effect> {
            val list = mutableListOf<Effect>()
            if (cropEffect != null) list.add(cropEffect)
            if (plan != null) {
                plan.targetHeight?.let { h ->
                    if (h > 0) list.add(Presentation.createForHeight(h))
                }
                plan.targetFps?.let { fps ->
                    if (fps > 0) list.add(FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat()))
                }
            }
            return list
        }

        @OptIn(UnstableApi::class)
        fun buildTransformer(
            context: Context,
            plan: ResolvedCompressionPlan?,
            listener: Transformer.Listener
        ): Transformer {
            val decoderFactory = DefaultDecoderFactory.Builder(context)
                .setEnableDecoderFallback(true)
                .build()
            val assetLoaderFactory = DefaultAssetLoaderFactory(
                context,
                decoderFactory,
                Clock.DEFAULT
            )
            val builder = Transformer.Builder(context)
                .setAssetLoaderFactory(assetLoaderFactory)
                .addListener(listener)
            if (plan != null) {
                val encoderBuilder = DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder()
                            .setBitrate(plan.videoBitrateBps)
                            .build()
                    )
                    .setEnableFallback(true)
                if (!plan.removeAudio && plan.audioBitrateBps > 0) {
                    encoderBuilder.setRequestedAudioEncoderSettings(
                        AudioEncoderSettings.Builder()
                            .setBitrate(plan.audioBitrateBps)
                            .build()
                    )
                }
                builder
                    .setVideoMimeType(plan.mimeType)
                    .setEncoderFactory(encoderBuilder.build())
                if (!plan.removeAudio) {
                    builder.setAudioMimeType(MimeTypes.AUDIO_AAC)
                }
            }
            return builder.build()
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun compress(
        inputUri: Uri,
        outputPath: String,
        compressionConfig: CompressionConfig,
        cropConfig: CropConfig? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val plan = compressionConfig.resolveForVideo(context, inputUri)
            val cropEffect = cropConfig?.toMedia3Crop(context, inputUri)
            val effects = buildVideoEffects(cropEffect, plan)

            val mediaItem = MediaItem.fromUri(inputUri)
            val editedBuilder = EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(plan.removeAudio)
            if (effects.isNotEmpty()) {
                editedBuilder.setEffects(Effects(emptyList(), effects))
            }
            val editedItem = editedBuilder.build()

            val result = TransformerRunner.run(
                context = context,
                plan = plan,
                outputPath = outputPath,
                onProgress = onProgress
            ) { transformer ->
                transformer.start(editedItem, outputPath)
            }
            result.fold(
                onSuccess = { Result.success(it) },
                onFailure = { error ->
                    Result.failure(
                        IllegalStateException(
                            context.getString(R.string.compress_hardware_error, error.localizedMessage ?: "codec"),
                            error
                        )
                    )
                }
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
