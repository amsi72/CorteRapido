package com.corterapido.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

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
            val cropEffect = cropConfig.toMedia3Crop(context, inputUri)
                ?: return@withContext Result.failure(IllegalArgumentException("Selecione uma área ou formato de enquadramento válido."))

            val plan = compressionConfig?.resolveForVideo(context, inputUri)
            val effects = VideoCompressor.buildVideoEffects(cropEffect, plan)
            val mediaItem = MediaItem.fromUri(inputUri)
            val editedBuilder = EditedMediaItem.Builder(mediaItem)
                .setEffects(Effects(emptyList(), effects))
            if (plan?.removeAudio == true) {
                editedBuilder.setRemoveAudio(true)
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
                    val transformer = VideoCompressor.buildTransformer(context, plan, listener)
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
                Result.failure(error)
            } else {
                Result.success(outputPath)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
