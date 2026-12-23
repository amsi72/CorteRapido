package com.corterapido.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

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
                val encoderFactory = DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder()
                            .setBitrate(plan.videoBitrateBps)
                            .build()
                    )
                    .setEnableFallback(true)
                    .build()
                builder
                    .setVideoMimeType(plan.mimeType)
                    .setEncoderFactory(encoderFactory)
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

            val latch = CountDownLatch(1)
            val errorRef = AtomicReference<Throwable?>(null)
            val mainHandler = Handler(Looper.getMainLooper())
            val transformerRef = AtomicReference<Transformer?>(null)

            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    onProgress(100)
                    latch.countDown()
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    errorRef.set(exportException)
                    latch.countDown()
                }
            }

            mainHandler.post {
                try {
                    val transformer = buildTransformer(context, plan, listener)
                    transformerRef.set(transformer)
                    transformer.start(editedItem, outputPath)
                } catch (t: Throwable) {
                    errorRef.set(t)
                    latch.countDown()
                }
            }

            val progressHolder = ProgressHolder()
            try {
                while (latch.count > 0) {
                    mainHandler.post {
                        val transformer = transformerRef.get() ?: return@post
                        val state = transformer.getProgress(progressHolder)
                        if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                            onProgress(progressHolder.progress)
                        }
                    }
                    Thread.sleep(100)
                }
            } catch (ie: InterruptedException) {
                mainHandler.post { runCatching { transformerRef.get()?.cancel() } }
                Thread.currentThread().interrupt()
                return@withContext Result.failure(ie)
            }

            val error = errorRef.get()
            if (error != null) {
                Result.failure(
                    IllegalStateException(
                        context.getString(R.string.compress_hardware_error, error.localizedMessage ?: "codec"),
                        error
                    )
                )
            } else {
                Result.success(outputPath)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
