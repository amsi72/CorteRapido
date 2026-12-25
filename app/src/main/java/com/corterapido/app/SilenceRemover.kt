package com.corterapido.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.coroutines.CoroutineContext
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
                paddingMs = paddingMs,
                callerContext = currentCoroutineContext()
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

    fun detectNonSilentSegmentsInRange(
        uri: Uri,
        durationMs: Long,
        rangeStartMs: Long = 0L,
        rangeEndMs: Long? = null,
        thresholdDb: Double = -35.0,
        minSilenceMs: Long = 500L,
        paddingMs: Long = 120L,
        minKeepMs: Long = 150L,
        callerContext: CoroutineContext? = null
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
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                audioFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            }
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
            var pcmEncoding = if (
                android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                audioFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
            ) {
                audioFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }
            val stopReadUs = (safeEnd + 500L) * 1000L
            var idleIterations = 0
            val maxIdleIterations = 300

            while (!outputDone) {
                if (callerContext != null && !callerContext.isActive) {
                    throw CancellationException("Análise de silêncio cancelada.")
                }

                var progressed = false
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        progressed = true
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            val sampleTimeUs = extractor.sampleTime
                            if (sampleSize < 0 || (sampleTimeUs >= 0L && sampleTimeUs > stopReadUs)) {
                                codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val safeTimeUs = sampleTimeUs.coerceAtLeast(0L)
                                codec.queueInputBuffer(inputIndex, 0, sampleSize, safeTimeUs, 0)
                                extractor.advance()
                            }
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        }
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (
                            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                            newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outputIndex >= 0 -> {
                        progressed = true
                        val outputBuffer = codec.getOutputBuffer(outputIndex)
                        if (outputBuffer != null && bufferInfo.size > 0) {
                            val offset = bufferInfo.offset
                            val end = offset + bufferInfo.size
                            if (offset >= 0 && end <= outputBuffer.capacity() && end >= offset) {
                                outputBuffer.clear()
                                outputBuffer.limit(end)
                                outputBuffer.position(offset)
                                val slice = outputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN)
                                val (sampleCount, rmsNormalized) = computeNormalizedRms(slice, pcmEncoding)
                                if (sampleCount > 0) {
                                    val db = if (rmsNormalized > 1e-6) 20.0 * log10(rmsNormalized) else -96.0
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
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                if (progressed) {
                    idleIterations = 0
                } else {
                    idleIterations++
                    if (idleIterations >= maxIdleIterations) {
                        outputDone = true
                    }
                }
            }
        } finally {
            codec?.let {
                runCatching { it.stop() }
                runCatching { it.release() }
            }
            runCatching { extractor.release() }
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
                if (curEnd - curStart >= minKeepMs) {
                    merged.add(curStart to curEnd)
                }
                curStart = nextStart
                curEnd = nextEnd
            }
        }
        if (curEnd - curStart >= minKeepMs) {
            merged.add(curStart to curEnd)
        }

        return merged
    }

    private fun computeNormalizedRms(slice: java.nio.ByteBuffer, pcmEncoding: Int): Pair<Int, Double> {
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floatBuf = slice.asFloatBuffer()
                val count = floatBuf.remaining()
                if (count <= 0) return 0 to 0.0
                var sumSq = 0.0
                for (i in 0 until count) {
                    val s = floatBuf.get(i).toDouble()
                    if (s.isFinite()) sumSq += s * s
                }
                count to sqrt(sumSq / count)
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val count = slice.remaining()
                if (count <= 0) return 0 to 0.0
                var sumSq = 0.0
                for (i in 0 until count) {
                    val s = ((slice.get(i).toInt() and 0xFF) - 128) / 128.0
                    sumSq += s * s
                }
                count to sqrt(sumSq / count)
            }
            else -> {
                val shortBuf = slice.asShortBuffer()
                val count = shortBuf.remaining()
                if (count <= 0) return 0 to 0.0
                var sumSq = 0.0
                for (i in 0 until count) {
                    val s = shortBuf.get(i).toDouble() / 32768.0
                    sumSq += s * s
                }
                count to sqrt(sumSq / count)
            }
        }
    }

    fun readDurationMs(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }
}
