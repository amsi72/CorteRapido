package com.corterapido.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.LruCache
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Motor dedicado de scrubbing para o JogWheel.
 * Decodifica quadros em thread separada (MediaExtractor + MediaCodec -> ImageReader YUV_420_888),
 * converte com downsampling (máx. 540px) já aplicando rotação e mantém cache circular em RAM
 * para avanço sequencial sem flush e retrocesso imediato do cache.
 */
class VideoScrubEngine(
    private val context: Context,
    private val onFrameReady: (ptsUs: Long, bitmap: Bitmap) -> Unit,
    private val onFallbackNeeded: (targetUs: Long) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var currentUri: Uri? = null
    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private var imageReader: ImageReader? = null
    private var videoTrackIndex = -1
    private var durationUs = 0L
    private var srcWidth = 0
    private var srcHeight = 0
    private var rotationDegrees = 0
    private var frameStepUs = DEFAULT_FRAME_US
    private var lastDecodedPtsUs = -1L
    private var inputEos = false
    private var outputEos = false
    private var isOpen = false
    private var openFailed = false

    private val frameCache = object : LruCache<Long, Bitmap>(MAX_CACHE_FRAMES) {
        override fun sizeOf(key: Long, value: Bitmap): Int = 1
    }
    private val cachedKeys = ArrayList<Long>(MAX_CACHE_FRAMES + 8)
    private val cacheLock = Any()

    @Volatile
    private var pendingTargetUs: Long = -1L
    private val workerBusy = AtomicBoolean(false)
    private val sessionGen = AtomicInteger(0)

    private val bufferInfo = MediaCodec.BufferInfo()
    private var reusablePixels: IntArray? = null

    fun bindSource(uri: Uri?, fpsHint: Int = 30) {
        val safeFps = fpsHint.coerceIn(10, 120)
        frameStepUs = (1_000_000L / safeFps).coerceAtLeast(8_333L)
        if (uri == currentUri && (isOpen || openFailed)) return

        sessionGen.incrementAndGet()
        pendingTargetUs = -1L
        currentUri = uri
        openFailed = false
        clearCache()

        if (uri == null) {
            workerHandler?.post { closeDecoderLocked() }
            return
        }
        ensureWorker()
        val myGen = sessionGen.get()
        workerHandler?.post {
            if (myGen != sessionGen.get()) return@post
            closeDecoderLocked()
            openDecoderLocked(uri)
        }
    }

    fun requestFrame(targetUs: Long) {
        val uri = currentUri ?: run {
            onFallbackNeeded(targetUs)
            return
        }
        if (openFailed) {
            onFallbackNeeded(targetUs)
            return
        }
        val clampedUs = targetUs.coerceAtLeast(0L)

        // 1) Consulta imediata ao cache RAM para resposta de 0ms (principalmente ao retroceder).
        findBestCachedFrame(clampedUs, frameStepUs)?.let { (ptsUs, bmp) ->
            onFrameReady(ptsUs, bmp)
            return
        }

        pendingTargetUs = clampedUs
        if (workerBusy.compareAndSet(false, true)) {
            ensureWorker()
            val myGen = sessionGen.get()
            workerHandler?.post {
                processPendingLoop(uri, myGen)
            }
        }
    }

    fun release() {
        sessionGen.incrementAndGet()
        pendingTargetUs = -1L
        currentUri = null
        clearCache()
        val thread = workerThread
        val handler = workerHandler
        workerThread = null
        workerHandler = null
        if (handler != null) {
            handler.removeCallbacksAndMessages(null)
            handler.post {
                closeDecoderLocked()
                thread?.quitSafely()
            }
        } else {
            thread?.quitSafely()
        }
    }

    private fun ensureWorker() {
        if (workerThread != null && workerHandler != null) return
        val thread = HandlerThread("VideoScrubEngine").apply { start() }
        workerThread = thread
        workerHandler = Handler(thread.looper)
    }

    private fun processPendingLoop(uri: Uri, myGen: Int) {
        try {
            while (myGen == sessionGen.get()) {
                val targetUs = pendingTargetUs
                if (targetUs < 0L) break
                pendingTargetUs = -1L

                if (!isOpen) {
                    if (openFailed) {
                        postFallback(targetUs, myGen)
                        continue
                    }
                    if (!openDecoderLocked(uri)) {
                        openFailed = true
                        postFallback(targetUs, myGen)
                        continue
                    }
                }

                // Checa cache novamente antes de decodificar.
                val cached = findBestCachedFrame(targetUs, frameStepUs)
                if (cached != null) {
                    postFrame(cached.first, cached.second, myGen)
                    continue
                }

                val safeTargetUs = if (durationUs > 0L) targetUs.coerceIn(0L, durationUs) else targetUs.coerceAtLeast(0L)
                val delivered = decodeToTargetLocked(safeTargetUs, myGen)
                if (!delivered) {
                    postFallback(safeTargetUs, myGen)
                }
            }
        } catch (_: Throwable) {
            openFailed = true
            val pending = pendingTargetUs
            if (pending >= 0L) {
                pendingTargetUs = -1L
                postFallback(pending, myGen)
            }
        } finally {
            workerBusy.set(false)
            // Se chegou uma nova requisição enquanto estávamos saindo, re-agenda.
            if (myGen == sessionGen.get() && pendingTargetUs >= 0L && currentUri == uri && !openFailed) {
                if (workerBusy.compareAndSet(false, true)) {
                    workerHandler?.post { processPendingLoop(uri, myGen) }
                }
            }
        }
    }

    private fun openDecoderLocked(uri: Uri): Boolean {
        return try {
            val ext = MediaExtractor()
            ext.setDataSource(context, uri, null)

            var trackIdx = -1
            var selectedFormat: MediaFormat? = null
            var mime = ""
            for (i in 0 until ext.trackCount) {
                val fmt = ext.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (trackMime.startsWith("video/")) {
                    trackIdx = i
                    selectedFormat = fmt
                    mime = trackMime
                    break
                }
            }
            if (trackIdx < 0 || selectedFormat == null) {
                ext.release()
                return false
            }

            ext.selectTrack(trackIdx)
            val width = selectedFormat.getInteger(MediaFormat.KEY_WIDTH)
            val height = selectedFormat.getInteger(MediaFormat.KEY_HEIGHT)
            if (width <= 0 || height <= 0) {
                ext.release()
                return false
            }

            durationUs = if (selectedFormat.containsKey(MediaFormat.KEY_DURATION)) {
                selectedFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
            } else {
                0L
            }

            if (selectedFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                val fps = runCatching { selectedFormat.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                    .getOrElse { runCatching { selectedFormat.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30f) }
                if (fps in 10f..120f) {
                    frameStepUs = (1_000_000f / fps).roundToInt().toLong().coerceAtLeast(8_333L)
                }
            }

            rotationDegrees = resolveRotation(selectedFormat, uri)

            // ImageReader garante layout YUV_420_888 padronizado entre todos os fabricantes.
            val reader = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 2)
            selectedFormat.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )

            val dec = MediaCodec.createDecoderByType(mime)
            dec.configure(selectedFormat, reader.surface, null, 0)
            dec.start()

            extractor = ext
            codec = dec
            imageReader = reader
            videoTrackIndex = trackIdx
            srcWidth = width
            srcHeight = height
            lastDecodedPtsUs = -1L
            inputEos = false
            outputEos = false
            isOpen = true
            true
        } catch (_: Throwable) {
            closeDecoderLocked()
            false
        }
    }

    private fun resolveRotation(format: MediaFormat, uri: Uri): Int {
        if (format.containsKey(MediaFormat.KEY_ROTATION)) {
            return normalizeRotation(format.getInteger(MediaFormat.KEY_ROTATION))
        }
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, uri)
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            normalizeRotation(rot)
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun closeDecoderLocked() {
        isOpen = false
        videoTrackIndex = -1
        lastDecodedPtsUs = -1L
        inputEos = false
        outputEos = false
        reusablePixels = null
        codec?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        codec = null
        imageReader?.let { runCatching { it.close() } }
        imageReader = null
        extractor?.let { runCatching { it.release() } }
        extractor = null
    }

    private fun decodeToTargetLocked(targetUs: Long, myGen: Int): Boolean {
        val ext = extractor ?: return false
        val dec = codec ?: return false
        val reader = imageReader ?: return false

        val sequential = shouldSequentialDecode(lastDecodedPtsUs, targetUs, FORWARD_SEQUENTIAL_LIMIT_US)
        if (!sequential || inputEos || outputEos) {
            // Drain qualquer imagem residual antes do flush.
            drainImagesQuietly(reader)
            ext.seekTo(targetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            dec.flush()
            inputEos = false
            outputEos = false
            lastDecodedPtsUs = -1L
        }

        val toleranceUs = (frameStepUs / 2L).coerceAtLeast(8_000L)
        val cacheWindowStartUs = (targetUs - PREFILL_CACHE_WINDOW_US).coerceAtLeast(0L)
        var bestBitmap: Bitmap? = null
        var bestPtsUs = -1L
        var bestDistUs = Long.MAX_VALUE
        var iterations = 0

        while (myGen == sessionGen.get() && iterations < MAX_DECODE_ITERATIONS) {
            iterations++

            // Se o usuário já mudou de alvo durante um salto longo, aborta para ir ao novo alvo.
            if (pendingTargetUs >= 0L && abs(pendingTargetUs - targetUs) > frameStepUs * 3L) {
                if (bestBitmap != null && bestPtsUs >= 0L) {
                    putCachedFrame(bestPtsUs, bestBitmap)
                    postFrame(bestPtsUs, bestBitmap, myGen)
                    return true
                }
                return true
            }

            if (!inputEos) {
                val inIdx = dec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                if (inIdx >= 0) {
                    val buf = dec.getInputBuffer(inIdx)
                    if (buf != null) {
                        val sampleSize = ext.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            val sampleTime = ext.sampleTime.coerceAtLeast(0L)
                            dec.queueInputBuffer(inIdx, 0, sampleSize, sampleTime, 0)
                            ext.advance()
                        }
                    }
                }
            }

            val outIdx = dec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
            if (outIdx >= 0) {
                val ptsUs = bufferInfo.presentationTimeUs.coerceAtLeast(0L)
                val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                if (isEos) outputEos = true

                val dist = abs(ptsUs - targetUs)
                val isTargetFrame = (ptsUs + toleranceUs >= targetUs) || isEos
                val shouldCacheIntermediate = ptsUs in cacheWindowStartUs..(targetUs + toleranceUs)
                val render = isTargetFrame || shouldCacheIntermediate

                dec.releaseOutputBuffer(outIdx, render)
                if (render) {
                    val img = acquireLatestImageWait(reader)
                    if (img != null) {
                        try {
                            val bmp = imageToScaledBitmap(img, MAX_PREVIEW_EDGE_PX, rotationDegrees)
                            if (bmp != null) {
                                lastDecodedPtsUs = ptsUs
                                putCachedFrame(ptsUs, bmp)
                                if (dist < bestDistUs) {
                                    bestDistUs = dist
                                    bestPtsUs = ptsUs
                                    bestBitmap = bmp
                                }
                            }
                        } finally {
                            img.close()
                        }
                    }
                } else {
                    lastDecodedPtsUs = ptsUs
                }

                if (isTargetFrame && bestBitmap != null) {
                    postFrame(bestPtsUs, bestBitmap, myGen)
                    return true
                }
                if (isEos) break
            } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (inputEos && bestBitmap != null) {
                    postFrame(bestPtsUs, bestBitmap, myGen)
                    return true
                }
            }
        }

        if (bestBitmap != null && bestPtsUs >= 0L) {
            postFrame(bestPtsUs, bestBitmap, myGen)
            return true
        }
        return false
    }

    private fun drainImagesQuietly(reader: ImageReader) {
        while (true) {
            val img = try {
                reader.acquireNextImage()
            } catch (_: Throwable) {
                null
            } ?: break
            img.close()
        }
    }

    private fun acquireLatestImageWait(reader: ImageReader): Image? {
        for (attempt in 0 until 6) {
            val img = try {
                reader.acquireLatestImage()
            } catch (_: Throwable) {
                null
            }
            if (img != null) return img
            if (attempt < 5) {
                try {
                    Thread.sleep(2L)
                } catch (_: InterruptedException) {
                    return null
                }
            }
        }
        return null
    }

    private fun imageToScaledBitmap(image: Image, maxEdgePx: Int, rotation: Int): Bitmap? {
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0) return null

        val (scaledW, scaledH) = computeScaledSize(w, h, maxEdgePx)
        val outW = if (rotation == 90 || rotation == 270) scaledH else scaledW
        val outH = if (rotation == 90 || rotation == 270) scaledW else scaledH

        val total = outW * outH
        val pixels = reusablePixels?.takeIf { it.size >= total } ?: IntArray(total).also { reusablePixels = it }

        val planes = image.planes
        if (planes.size < 3) return null
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val yRowStride = planes[0].rowStride
        val yPixStride = planes[0].pixelStride
        val uRowStride = planes[1].rowStride
        val uPixStride = planes[1].pixelStride
        val vRowStride = planes[2].rowStride
        val vPixStride = planes[2].pixelStride
        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        val scaleX = w.toFloat() / scaledW.toFloat()
        val scaleY = h.toFloat() / scaledH.toFloat()

        for (dy in 0 until scaledH) {
            val sy = (dy * scaleY).toInt().coerceIn(0, h - 1)
            val uvY = sy shr 1
            for (dx in 0 until scaledW) {
                val sx = (dx * scaleX).toInt().coerceIn(0, w - 1)
                val uvX = sx shr 1

                val yIdx = sy * yRowStride + sx * yPixStride
                val uIdx = uvY * uRowStride + uvX * uPixStride
                val vIdx = uvY * vRowStride + uvX * vPixStride

                val yVal = if (yIdx in 0 until yLimit) (yBuf.get(yIdx).toInt() and 0xFF) else 0
                val uVal = if (uIdx in 0 until uLimit) (uBuf.get(uIdx).toInt() and 0xFF) - 128 else 0
                val vVal = if (vIdx in 0 until vLimit) (vBuf.get(vIdx).toInt() and 0xFF) - 128 else 0

                val c = (yVal - 16).coerceAtLeast(0) * 298
                val r = ((c + 409 * vVal + 128) shr 8).coerceIn(0, 255)
                val g = ((c - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
                val b = ((c + 516 * uVal + 128) shr 8).coerceIn(0, 255)
                val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

                val dstIndex = when (rotation) {
                    90 -> dx * outW + (scaledH - 1 - dy)
                    180 -> (scaledH - 1 - dy) * outW + (scaledW - 1 - dx)
                    270 -> (scaledW - 1 - dx) * outW + dy
                    else -> dy * outW + dx
                }
                pixels[dstIndex] = argb
            }
        }

        return Bitmap.createBitmap(pixels, 0, outW, outW, outH, Bitmap.Config.ARGB_8888)
    }

    private fun putCachedFrame(ptsUs: Long, bitmap: Bitmap) {
        val key = bucketKey(ptsUs, frameStepUs)
        synchronized(cacheLock) {
            if (frameCache.get(key) == null) {
                cachedKeys.add(key)
                if (cachedKeys.size > MAX_CACHE_FRAMES * 2) {
                    cachedKeys.removeAll { frameCache.get(it) == null }
                }
            }
            frameCache.put(key, bitmap)
        }
    }

    private fun findBestCachedFrame(targetUs: Long, stepUs: Long): Pair<Long, Bitmap>? {
        val targetKey = bucketKey(targetUs, stepUs)
        synchronized(cacheLock) {
            frameCache.get(targetKey)?.let { return targetUs to it }
            val maxDiffKeys = 1L
            var bestKey = -1L
            var bestDiff = Long.MAX_VALUE
            var bestBmp: Bitmap? = null
            for (k in cachedKeys) {
                val diff = abs(k - targetKey)
                if (diff <= maxDiffKeys && diff < bestDiff) {
                    val bmp = frameCache.get(k)
                    if (bmp != null) {
                        bestDiff = diff
                        bestKey = k
                        bestBmp = bmp
                    }
                }
            }
            if (bestBmp != null && bestKey >= 0L) {
                return (bestKey * max(8_000L, stepUs / 2L)) to bestBmp
            }
        }
        return null
    }

    private fun clearCache() {
        synchronized(cacheLock) {
            frameCache.evictAll()
            cachedKeys.clear()
        }
    }

    private fun postFrame(ptsUs: Long, bitmap: Bitmap, myGen: Int) {
        mainHandler.post {
            if (myGen != sessionGen.get()) return@post
            onFrameReady(ptsUs, bitmap)
        }
    }

    private fun postFallback(targetUs: Long, myGen: Int) {
        mainHandler.post {
            if (myGen != sessionGen.get()) return@post
            onFallbackNeeded(targetUs)
        }
    }

    companion object {
        private const val DEFAULT_FRAME_US = 33_333L
        private const val MAX_CACHE_FRAMES = 40
        private const val MAX_PREVIEW_EDGE_PX = 540
        private const val FORWARD_SEQUENTIAL_LIMIT_US = 2_500_000L
        private const val PREFILL_CACHE_WINDOW_US = 1_200_000L
        private const val DEQUEUE_TIMEOUT_US = 8_000L
        private const val MAX_DECODE_ITERATIONS = 420

        internal fun normalizeRotation(degrees: Int): Int {
            val normalized = ((degrees % 360) + 360) % 360
            return when {
                normalized in 45..134 -> 90
                normalized in 135..224 -> 180
                normalized in 225..314 -> 270
                else -> 0
            }
        }

        internal fun computeScaledSize(srcWidth: Int, srcHeight: Int, maxEdgePx: Int): Pair<Int, Int> {
            if (srcWidth <= 0 || srcHeight <= 0) return 2 to 2
            val maxDim = max(srcWidth, srcHeight)
            val safeCap = maxEdgePx.coerceAtLeast(16)
            val scale = if (maxDim > safeCap) safeCap.toFloat() / maxDim.toFloat() else 1f
            val w = ((srcWidth * scale).roundToInt() and 0xFFFE).coerceAtLeast(2)
            val h = ((srcHeight * scale).roundToInt() and 0xFFFE).coerceAtLeast(2)
            return min(w, srcWidth.coerceAtLeast(2)) to min(h, srcHeight.coerceAtLeast(2))
        }

        internal fun shouldSequentialDecode(
            lastDecodedPtsUs: Long,
            targetUs: Long,
            maxForwardDeltaUs: Long = FORWARD_SEQUENTIAL_LIMIT_US
        ): Boolean {
            if (lastDecodedPtsUs < 0L) return false
            val delta = targetUs - lastDecodedPtsUs
            return delta in 0L..maxForwardDeltaUs
        }

        internal fun bucketKey(ptsUs: Long, frameStepUs: Long): Long {
            val bucketUs = max(8_000L, frameStepUs / 2L)
            return (ptsUs.coerceAtLeast(0L) + bucketUs / 2L) / bucketUs
        }
    }
}
