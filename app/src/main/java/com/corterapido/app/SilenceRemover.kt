package com.corterapido.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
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
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class SilenceRemover(private val context: Context) {

    companion object {
        fun resolveEffectiveRange(
            durationMs: Long,
            rangeStartMs: Long,
            rangeEndMs: Long?
        ): Pair<Long, Long> {
            if (durationMs <= 0L) return 0L to 0L
            val hasCustomEnd = rangeEndMs != null && rangeEndMs > 0L
            if (!hasCustomEnd && rangeStartMs <= 0L) return 0L to durationMs
            val effectiveStart = if (rangeStartMs >= durationMs) 0L else rangeStartMs.coerceAtLeast(0L)
            val effectiveEnd = if (hasCustomEnd) rangeEndMs!!.coerceAtMost(durationMs) else durationMs
            return if (effectiveEnd > effectiveStart) effectiveStart to effectiveEnd else 0L to durationMs
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun removeSilence(
        inputUri: Uri,
        outputPath: String,
        thresholdDb: Double = -35.0,
        minSilenceMs: Long = 500L,
        paddingMs: Long = 120L,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long? = null,
        cropConfig: CropConfig? = null,
        compressionConfig: CompressionConfig? = null,
        onProgress: (Int) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val durationMs = readDurationMs(inputUri)
            if (durationMs <= 0L) {
                return@withContext Result.failure(IllegalStateException("Não foi possível ler a duração do vídeo."))
            }

            val (safeStart, safeEnd) = resolveEffectiveRange(durationMs, rangeStartMs, rangeEndMs)
            val segments = detectNonSilentSegmentsInRange(
                uri = inputUri,
                durationMs = durationMs,
                rangeStartMs = safeStart,
                rangeEndMs = safeEnd,
                thresholdDb = thresholdDb,
                minSilenceMs = minSilenceMs,
                paddingMs = paddingMs
            )

            if (segments.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Nenhum trecho com áudio detectado acima do limite."))
            }

            val plan = compressionConfig?.resolveForVideo(context, inputUri)
            val cropEffect = cropConfig?.toMedia3Crop(context, inputUri)
            val effects = VideoCompressor.buildVideoEffects(cropEffect, plan)
            val editedItems = segments.map { (segStart, segEnd) ->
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

    fun detectNonSilentSegmentsInRange(
        uri: Uri,
        durationMs: Long,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long? = null,
        thresholdDb: Double = -35.0,
        minSilenceMs: Long = 500L,
        paddingMs: Long = 120L
    ): List<Pair<Long, Long>> {
        val (safeStart, safeEnd) = resolveEffectiveRange(durationMs, rangeStartMs, rangeEndMs)
        if (safeEnd <= safeStart) return emptyList()

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val loudWindows = mutableListOf<Pair<Long, Long>>()

        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = format
                    break
                }
            }

            if (audioTrackIndex == -1 || audioFormat == null) {
                return listOf(safeStart to safeEnd)
            }

            extractor.selectTrack(audioTrackIndex)
            if (safeStart > 0L) {
                extractor.seekTo(safeStart * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return listOf(safeStart to safeEnd)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var sampleRate = if (audioFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                44100
            }
            var channelCount = if (audioFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }
            val stopReadUs = (safeEnd + 500L) * 1000L

            while (!outputDone) {
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            val sampleTimeUs = extractor.sampleTime
                            if (sampleSize < 0 || (sampleTimeUs > stopReadUs)) {
                                codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inputIndex, 0, sampleSize, sampleTimeUs, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outputIndex >= 0 -> {
                        val outputBuffer = codec.getOutputBuffer(outputIndex)
                        if (outputBuffer != null && bufferInfo.size > 0) {
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            val shortBuffer = outputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val sampleCount = shortBuffer.remaining()
                            if (sampleCount > 0) {
                                var sumSq = 0.0
                                for (i in 0 until sampleCount) {
                                    val s = shortBuffer.get(i).toDouble()
                                    sumSq += s * s
                                }
                                val rms = sqrt(sumSq / sampleCount)
                                val db = if (rms > 1.0) 20.0 * log10(rms / 32768.0) else -96.0
                                val rawStartMs = (bufferInfo.presentationTimeUs / 1000L).coerceAtLeast(0L)
                                val frames = sampleCount.toDouble() / max(1, channelCount)
                                val chunkMs = ((frames / max(1, sampleRate)) * 1000.0).toLong().coerceAtLeast(20L)
                                val winStart = max(safeStart, rawStartMs)
                                val winEnd = min(safeEnd, rawStartMs + chunkMs)
                                if (db >= thresholdDb && winEnd > winStart) {
                                    loudWindows.add(winStart to winEnd)
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
            extractor.release()
        }

        if (loudWindows.isEmpty()) return emptyList()

        val merged = mutableListOf<Pair<Long, Long>>()
        var curStart = max(safeStart, loudWindows[0].first - paddingMs)
        var curEnd = min(safeEnd, loudWindows[0].second + paddingMs)

        for (i in 1 until loudWindows.size) {
            val nextStart = max(safeStart, loudWindows[i].first - paddingMs)
            val nextEnd = min(safeEnd, loudWindows[i].second + paddingMs)
            if (nextStart - curEnd <= minSilenceMs) {
                curEnd = max(curEnd, nextEnd)
            } else {
                if (curEnd - curStart >= 150L) {
                    merged.add(curStart to curEnd)
                }
                curStart = nextStart
                curEnd = nextEnd
            }
        }
        if (curEnd - curStart >= 150L) {
            merged.add(curStart to curEnd)
        }

        return merged
    }

    fun readDurationMs(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            retriever.release()
        }
    }
}
