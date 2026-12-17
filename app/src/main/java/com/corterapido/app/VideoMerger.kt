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
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

class VideoMerger(private val context: Context) {

    @OptIn(UnstableApi::class)
    suspend fun merge(
        inputUris: List<Uri>,
        outputPath: String,
        cropConfig: CropConfig? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val items = inputUris.map { uri ->
                val builder = EditedMediaItem.Builder(MediaItem.fromUri(uri))
                val cropEffect = cropConfig?.toMedia3Crop(context, uri)
                if (cropEffect != null) {
                    builder.setEffects(Effects(emptyList(), listOf(cropEffect)))
                }
                builder.build()
            }

            val sequence = EditedMediaItemSequence.Builder(items).build()
            val composition = Composition.Builder(sequence).build()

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
                val transformer = Transformer.Builder(context)
                    .addListener(listener)
                    .build()
                transformerRef.set(transformer)
                transformer.start(composition, outputPath)
            }

            val progressHolder = ProgressHolder()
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
