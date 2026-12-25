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
import kotlin.math.max
import kotlin.math.min

class SegmentRemover(private val context: Context) {

    companion object {
        const val MIN_SEGMENT_MS = 100L

        /**
         * Normalizes and merges overlapping or adjacent removed intervals inside [0, durationMs].
         */
        fun normalizeRemovedRanges(
            durationMs: Long,
            removedRanges: List<Pair<Long, Long>>
        ): List<Pair<Long, Long>> {
            if (durationMs <= 0L || removedRanges.isEmpty()) return emptyList()
            val clamped = removedRanges
                .mapNotNull { (rawStart, rawEnd) ->
                    val s = rawStart.coerceIn(0L, durationMs)
                    val e = rawEnd.coerceIn(0L, durationMs)
                    if (e - s >= MIN_SEGMENT_MS) s to e else null
                }
                .sortedWith(compareBy<Pair<Long, Long>> { it.first }.thenBy { it.second })

            if (clamped.isEmpty()) return emptyList()
            val merged = mutableListOf<Pair<Long, Long>>()
            var curStart = clamped[0].first
            var curEnd = clamped[0].second
            for (i in 1 until clamped.size) {
                val (nextStart, nextEnd) = clamped[i]
                if (nextStart <= curEnd) {
                    curEnd = max(curEnd, nextEnd)
                } else {
                    merged.add(curStart to curEnd)
                    curStart = nextStart
                    curEnd = nextEnd
                }
            }
            merged.add(curStart to curEnd)
            return merged
        }

        /**
         * Subtracts [removedRanges] from the effective [rangeStartMs, rangeEndMs] window and
         * returns the sorted kept segments to be magnetically concatenated.
         */
        fun computeKeptSegments(
            durationMs: Long,
            removedRanges: List<Pair<Long, Long>>,
            rangeStartMs: Long = 0L,
            rangeEndMs: Long? = null
        ): List<Pair<Long, Long>> {
            if (durationMs <= 0L) return emptyList()
            val (safeStart, safeEnd) = SilenceRemover.resolveEffectiveRange(durationMs, rangeStartMs, rangeEndMs)
            if (safeEnd - safeStart < MIN_SEGMENT_MS) return emptyList()

            val mergedRemoved = normalizeRemovedRanges(durationMs, removedRanges)
            if (mergedRemoved.isEmpty()) {
                return listOf(safeStart to safeEnd)
            }

            val kept = mutableListOf<Pair<Long, Long>>()
            var cursor = safeStart
            for ((remStart, remEnd) in mergedRemoved) {
                if (remEnd <= cursor) continue
                if (remStart >= safeEnd) break
                val cutStart = max(remStart, cursor)
                val cutEnd = min(remEnd, safeEnd)
                if (cutStart - cursor >= MIN_SEGMENT_MS) {
                    kept.add(cursor to cutStart)
                }
                cursor = max(cursor, cutEnd)
            }
            if (safeEnd - cursor >= MIN_SEGMENT_MS) {
                kept.add(cursor to safeEnd)
            }
            return kept
        }

        /**
         * Returns the total final duration (in ms) after applying the effective range and removing
         * [removedRanges].
         */
        fun computeFinalDurationMs(
            durationMs: Long,
            removedRanges: List<Pair<Long, Long>>,
            rangeStartMs: Long = 0L,
            rangeEndMs: Long? = null
        ): Long {
            return computeKeptSegments(durationMs, removedRanges, rangeStartMs, rangeEndMs)
                .sumOf { (s, e) -> (e - s).coerceAtLeast(0L) }
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun removeSegments(
        inputUri: Uri,
        outputPath: String,
        removedRanges: List<Pair<Long, Long>>,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long? = null,
        removeSilence: Boolean = false,
        cropConfig: CropConfig? = null,
        compressionConfig: CompressionConfig? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val silenceRemover = SilenceRemover(context)
            val durationMs = silenceRemover.readDurationMs(inputUri)
            if (durationMs <= 0L) {
                return@withContext Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo."))
            }

            val keptBase = computeKeptSegments(
                durationMs = durationMs,
                removedRanges = removedRanges,
                rangeStartMs = rangeStartMs,
                rangeEndMs = rangeEndMs
            )
            if (keptBase.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Nenhum trecho restante após as remoções."))
            }

            val finalSegments = if (removeSilence) {
                val nonSilent = mutableListOf<Pair<Long, Long>>()
                for ((segStart, segEnd) in keptBase) {
                    val detected = silenceRemover.detectNonSilentSegmentsInRange(
                        uri = inputUri,
                        durationMs = durationMs,
                        rangeStartMs = segStart,
                        rangeEndMs = segEnd
                    )
                    nonSilent.addAll(detected)
                }
                nonSilent.filter { (s, e) -> e - s >= MIN_SEGMENT_MS }
            } else {
                keptBase
            }

            if (finalSegments.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Nenhum trecho com áudio detectado acima do limite."))
            }

            val plan = compressionConfig?.resolveForVideo(context, inputUri)
            val cropEffect = cropConfig?.toMedia3Crop(context, inputUri)
            val effects = VideoCompressor.buildVideoEffects(cropEffect, plan)

            val editedItems = finalSegments.map { (segStart, segEnd) ->
                val mediaBuilder = MediaItem.Builder().setUri(inputUri)
                if (segStart > 0L || segEnd < durationMs) {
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
                builder.build()
            }

            val sequence = EditedMediaItemSequence.Builder(editedItems).build()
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
