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
            val firstUri = inputUris.firstOrNull()
                ?: return@withContext Result.failure(IllegalArgumentException("Selecione pelo menos um vídeo."))
            val plan = compressionConfig?.resolveForVideo(context, firstUri)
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
                } else if (removeSilence && durationMs <= 0L) {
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
                    transformer.start(composition, outputPath)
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
