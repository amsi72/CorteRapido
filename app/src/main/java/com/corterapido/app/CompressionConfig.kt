package com.corterapido.app

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MimeTypes
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class CompressionPreset(val defaultScale: Float, val defaultMaxHeight: Int) {
    HIGH(0.75f, 1080),
    MEDIUM(0.50f, 720),
    LOW(0.30f, 480),
    TARGET_SIZE(0.50f, 0)
}

enum class VideoCodecOption(val mimeType: String, val label: String, val tag: String) {
    H264(MimeTypes.VIDEO_H264, "H.264 (AVC)", "h264"),
    H265(MimeTypes.VIDEO_H265, "H.265 (HEVC)", "hevc"),
    AV1(MimeTypes.VIDEO_AV1, "AV1", "av1")
}

data class ResolvedCompressionPlan(
    val videoBitrateBps: Int,
    val targetHeight: Int?,
    val targetFps: Int?,
    val mimeType: String,
    val removeAudio: Boolean,
    val estimatedBytes: Long,
    val warningMessage: String? = null,
    val audioBitrateBps: Int = 128_000
)

data class CompressionConfig(
    val preset: CompressionPreset = CompressionPreset.MEDIUM,
    val targetSizeMb: Float = 10f,
    val codec: VideoCodecOption = VideoCodecOption.H264,
    val maxHeight: Int = RESOLUTION_AUTO, // 0 = auto, -1 = manter original, >0 = limite em px
    val targetFps: Int = 0, // 0 = original / auto
    val audioBitrateKbps: Int = 128,
    val removeAudio: Boolean = false,
    val autoAdjust: Boolean = true,
    val highScale: Float = 0.75f,
    val mediumScale: Float = 0.50f,
    val lowScale: Float = 0.30f,
    val fileNamePattern: String = "{name}_{preset}_{codec}",
    val deleteOriginalAfter: Boolean = false
) {
    companion object {
        const val RESOLUTION_AUTO = 0
        const val RESOLUTION_KEEP_ORIGINAL = -1
        private const val MAX_VIDEO_BITRATE_BPS = 50_000_000L
        private const val MIN_VIDEO_BITRATE_BPS = 180_000L
    }

    fun effectiveScale(): Float = when (preset) {
        CompressionPreset.HIGH -> highScale.coerceIn(0.15f, 0.95f)
        CompressionPreset.MEDIUM -> mediumScale.coerceIn(0.10f, 0.85f)
        CompressionPreset.LOW -> lowScale.coerceIn(0.05f, 0.70f)
        CompressionPreset.TARGET_SIZE -> 0.50f
    }

    fun presetTag(): String = when (preset) {
        CompressionPreset.HIGH -> "alta"
        CompressionPreset.MEDIUM -> "media"
        CompressionPreset.LOW -> "baixa"
        CompressionPreset.TARGET_SIZE -> "${(if (targetSizeMb.isFinite()) targetSizeMb else 10f).roundToInt()}mb"
    }

    fun resolveForVideos(context: Context, uris: List<Uri>): ResolvedCompressionPlan {
        if (uris.size <= 1) {
            return resolveForVideo(context, uris.first())
        }
        var totalDurationMs = 0L
        var totalFileBytes = 0L
        var maxOrientedH = 0
        var maxFps = 0
        var weightedBitrateNum = 0.0
        var weightedDurationSec = 0.0

        for (uri in uris) {
            val retriever = MediaMetadataRetriever()
            var dMs = 0L
            var br = 0
            var w = 0
            var h = 0
            var rot = 0
            var fps = 30
            try {
                retriever.setDataSource(context, uri)
                dMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                br = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
                w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                fps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                    ?.toFloatOrNull()?.roundToInt() ?: 30
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }
            val orientedH = if (rot == 90 || rot == 270) w else h
            if (orientedH > maxOrientedH) maxOrientedH = orientedH
            if (fps > maxFps) maxFps = fps
            totalDurationMs += dMs.coerceAtLeast(0L)
            val fBytes = StorageHelper.readFileSizeBytes(context, uri)
            totalFileBytes += fBytes.coerceAtLeast(0L)
            val clipSec = max(1.0, dMs / 1000.0)
            val clipBr = if (br > 0) br.toDouble() else if (fBytes > 0L) (fBytes * 8.0) / clipSec else 4_000_000.0
            weightedBitrateNum += clipBr * clipSec
            weightedDurationSec += clipSec
        }
        val avgBitrate = if (weightedDurationSec > 0.0) {
            (weightedBitrateNum / weightedDurationSec).coerceIn(MIN_VIDEO_BITRATE_BPS.toDouble(), MAX_VIDEO_BITRATE_BPS.toDouble()).toLong()
        } else 4_000_000L

        return buildPlan(
            context = context,
            durationMs = totalDurationMs,
            fileBytes = totalFileBytes,
            rawSrcBitrate = avgBitrate,
            orientedH = maxOrientedH,
            srcFps = if (maxFps > 0) maxFps else 30
        )
    }

    fun resolveForVideo(context: Context, uri: Uri): ResolvedCompressionPlan {
        val retriever = MediaMetadataRetriever()
        var durationMs = 0L
        var srcBitrate = 0L
        var srcW = 0
        var srcH = 0
        var rot = 0
        var srcFps = 30
        try {
            retriever.setDataSource(context, uri)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            srcBitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            srcW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            srcH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            srcFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()?.roundToInt() ?: 30
        } catch (_: Exception) {
        } finally {
            runCatching { retriever.release() }
        }

        val orientedH = if (rot == 90 || rot == 270) srcW else srcH
        val fileBytes = StorageHelper.readFileSizeBytes(context, uri)
        return buildPlan(context, durationMs, fileBytes, srcBitrate, orientedH, if (srcFps > 0) srcFps else 30)
    }

    private fun buildPlan(
        context: Context,
        durationMs: Long,
        fileBytes: Long,
        rawSrcBitrate: Long,
        orientedH: Int,
        srcFps: Int
    ): ResolvedCompressionPlan {
        val durationSec = if (durationMs > 0L) max(1.0, durationMs / 1000.0) else 0.0
        var srcBitrate = rawSrcBitrate
        if (srcBitrate <= 0L && fileBytes > 0L && durationSec > 0.0) {
            srcBitrate = ((fileBytes * 8.0) / durationSec)
                .coerceIn(MIN_VIDEO_BITRATE_BPS.toDouble(), MAX_VIDEO_BITRATE_BPS.toDouble()).toLong()
        }
        if (srcBitrate <= 0L) {
            srcBitrate = 4_000_000L
        }

        val audioBps = if (removeAudio) 0 else audioBitrateKbps.coerceIn(32, 320) * 1000
        val codecFactor = when (codec) {
            VideoCodecOption.H264 -> 1.0
            VideoCodecOption.H265 -> 0.72
            VideoCodecOption.AV1 -> 0.60
        }

        var desiredVideoBps: Long
        var warning: String? = null
        val srcVideoBps = max(MIN_VIDEO_BITRATE_BPS, srcBitrate - audioBps)
        if (preset == CompressionPreset.TARGET_SIZE && durationSec > 0.0) {
            val safeTargetMb = if (targetSizeMb.isFinite()) targetSizeMb.coerceIn(0.5f, 500f) else 10f
            val targetBytes = (safeTargetMb.toDouble() * 1024.0 * 1024.0 * 0.94)
            val totalBps = ((targetBytes * 8.0) / durationSec)
                .coerceIn(0.0, MAX_VIDEO_BITRATE_BPS.toDouble()).toLong()
            desiredVideoBps = min(totalBps - audioBps, srcVideoBps)
            if (desiredVideoBps < MIN_VIDEO_BITRATE_BPS) {
                desiredVideoBps = MIN_VIDEO_BITRATE_BPS
                warning = context.getString(R.string.compress_target_too_small_warn)
            }
        } else {
            val base = max(400_000L, srcVideoBps).toDouble()
            desiredVideoBps = (base * effectiveScale() * codecFactor)
                .coerceIn(MIN_VIDEO_BITRATE_BPS.toDouble(), MAX_VIDEO_BITRATE_BPS.toDouble()).toLong()
        }
        desiredVideoBps = desiredVideoBps.coerceIn(MIN_VIDEO_BITRATE_BPS, MAX_VIDEO_BITRATE_BPS)

        val keepOriginalRes = maxHeight == RESOLUTION_KEEP_ORIGINAL
        var finalHeight: Int? = if (maxHeight > 0 && (orientedH <= 0 || maxHeight < orientedH)) maxHeight else null
        var finalFps: Int? = if (targetFps > 0 && targetFps < srcFps) targetFps else null

        if (autoAdjust) {
            if (!keepOriginalRes && finalHeight == null && orientedH > 0) {
                val suggestedHeight = when {
                    desiredVideoBps < 450_000L -> 360
                    desiredVideoBps < 900_000L -> 480
                    desiredVideoBps < 2_200_000L -> 720
                    preset == CompressionPreset.LOW -> min(orientedH, 480)
                    preset == CompressionPreset.MEDIUM -> min(orientedH, 720)
                    preset == CompressionPreset.HIGH -> min(orientedH, 1080)
                    else -> orientedH
                }
                if (suggestedHeight < orientedH) {
                    finalHeight = suggestedHeight
                }
            }
            if (finalFps == null && srcFps > 30 && desiredVideoBps < 2_500_000L) {
                finalFps = 30
            } else if (finalFps == null && srcFps > 24 && desiredVideoBps < 550_000L) {
                finalFps = 24
            }
        } else if (!keepOriginalRes && finalHeight == null && preset != CompressionPreset.TARGET_SIZE && orientedH > 0) {
            val presetCap = preset.defaultMaxHeight
            if (presetCap > 0 && presetCap < orientedH) {
                finalHeight = presetCap
            }
        }

        val supportedCodec = if (CompressionPrefs.isCodecSupported(codec)) codec else VideoCodecOption.H264
        val estSec = if (durationSec > 0.0) durationSec else 1.0
        val estimatedBytes = (((desiredVideoBps + audioBps.toLong()) * estSec) / 8.0).toLong()

        return ResolvedCompressionPlan(
            videoBitrateBps = desiredVideoBps.toInt(),
            targetHeight = finalHeight,
            targetFps = finalFps,
            mimeType = supportedCodec.mimeType,
            removeAudio = removeAudio,
            estimatedBytes = estimatedBytes,
            warningMessage = warning,
            audioBitrateBps = audioBps
        )
    }
}

object CompressionPrefs {
    private const val PREFS_NAME = "corte_rapido_compression"
    private const val KEY_PRESET = "preset"
    private const val KEY_TARGET_MB = "target_mb"
    private const val KEY_CODEC = "codec"
    private const val KEY_MAX_HEIGHT = "max_height"
    private const val KEY_TARGET_FPS = "target_fps"
    private const val KEY_AUDIO_KBPS = "audio_kbps"
    private const val KEY_REMOVE_AUDIO = "remove_audio"
    private const val KEY_AUTO_ADJUST = "auto_adjust"
    private const val KEY_HIGH_SCALE = "high_scale"
    private const val KEY_MEDIUM_SCALE = "medium_scale"
    private const val KEY_LOW_SCALE = "low_scale"
    private const val KEY_FILENAME_PATTERN = "filename_pattern"
    private const val KEY_DELETE_ORIGINAL = "delete_original"
    private const val KEY_TOTAL_SAVED_BYTES = "total_saved_bytes"
    private const val KEY_QUICK_TARGETS = "quick_targets_csv"

    fun load(context: Context): CompressionConfig {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val presetIdx = p.getInt(KEY_PRESET, CompressionPreset.MEDIUM.ordinal)
            .coerceIn(0, CompressionPreset.entries.lastIndex)
        val codecIdx = p.getInt(KEY_CODEC, VideoCodecOption.H264.ordinal)
            .coerceIn(0, VideoCodecOption.entries.lastIndex)
        val chosenCodec = VideoCodecOption.entries[codecIdx]
        val safeCodec = if (isCodecSupported(chosenCodec)) chosenCodec else VideoCodecOption.H264
        return CompressionConfig(
            preset = CompressionPreset.entries[presetIdx],
            targetSizeMb = p.getFloat(KEY_TARGET_MB, 10f).coerceIn(1f, 500f),
            codec = safeCodec,
            maxHeight = p.getInt(KEY_MAX_HEIGHT, 0),
            targetFps = p.getInt(KEY_TARGET_FPS, 0),
            audioBitrateKbps = p.getInt(KEY_AUDIO_KBPS, 128),
            removeAudio = p.getBoolean(KEY_REMOVE_AUDIO, false),
            autoAdjust = p.getBoolean(KEY_AUTO_ADJUST, true),
            highScale = p.getFloat(KEY_HIGH_SCALE, 0.75f).coerceIn(0.15f, 0.95f),
            mediumScale = p.getFloat(KEY_MEDIUM_SCALE, 0.50f).coerceIn(0.10f, 0.85f),
            lowScale = p.getFloat(KEY_LOW_SCALE, 0.30f).coerceIn(0.05f, 0.70f),
            fileNamePattern = p.getString(KEY_FILENAME_PATTERN, "{name}_{preset}_{codec}") ?: "{name}_{preset}_{codec}",
            deleteOriginalAfter = p.getBoolean(KEY_DELETE_ORIGINAL, false)
        )
    }

    fun save(context: Context, cfg: CompressionConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_PRESET, cfg.preset.ordinal)
            .putFloat(KEY_TARGET_MB, cfg.targetSizeMb.coerceIn(1f, 500f))
            .putInt(KEY_CODEC, cfg.codec.ordinal)
            .putInt(KEY_MAX_HEIGHT, cfg.maxHeight)
            .putInt(KEY_TARGET_FPS, cfg.targetFps)
            .putInt(KEY_AUDIO_KBPS, cfg.audioBitrateKbps)
            .putBoolean(KEY_REMOVE_AUDIO, cfg.removeAudio)
            .putBoolean(KEY_AUTO_ADJUST, cfg.autoAdjust)
            .putFloat(KEY_HIGH_SCALE, cfg.highScale.coerceIn(0.15f, 0.95f))
            .putFloat(KEY_MEDIUM_SCALE, cfg.mediumScale.coerceIn(0.10f, 0.85f))
            .putFloat(KEY_LOW_SCALE, cfg.lowScale.coerceIn(0.05f, 0.70f))
            .putString(KEY_FILENAME_PATTERN, cfg.fileNamePattern.ifBlank { "{name}_{preset}_{codec}" })
            .putBoolean(KEY_DELETE_ORIGINAL, cfg.deleteOriginalAfter)
            .apply()
    }

    fun getQuickTargetsMb(context: Context): List<Int> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_QUICK_TARGETS, "10,16,25") ?: "10,16,25"
        val parsed = raw.split(",").mapNotNull { it.trim().toIntOrNull()?.coerceIn(1, 500) }
        return if (parsed.size >= 3) parsed.take(3) else listOf(10, 16, 25)
    }

    fun saveQuickTargetsMb(context: Context, values: List<Int>) {
        val clean = values.map { it.coerceIn(1, 500) }.joinToString(",")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_QUICK_TARGETS, clean).apply()
    }

    fun addSavedBytes(context: Context, deltaBytes: Long) {
        if (deltaBytes <= 0L) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = prefs.getLong(KEY_TOTAL_SAVED_BYTES, 0L)
        prefs.edit().putLong(KEY_TOTAL_SAVED_BYTES, current + deltaBytes).apply()
    }

    fun getTotalSavedBytes(context: Context): Long {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_TOTAL_SAVED_BYTES, 0L)
    }

    fun resetTotalSavedBytes(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putLong(KEY_TOTAL_SAVED_BYTES, 0L).apply()
    }

    fun isCodecSupported(codec: VideoCodecOption): Boolean {
        if (codec == VideoCodecOption.H264) return true
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                if (!info.isEncoder) return@any false
                val lower = info.name.lowercase()
                val isSoftware = lower.startsWith("omx.google.") || lower.startsWith("c2.android.")
                !isSoftware && info.supportedTypes.any { it.equals(codec.mimeType, ignoreCase = true) }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun availableCodecs(): List<VideoCodecOption> = VideoCodecOption.entries.filter { isCodecSupported(it) }

    fun sliderProgressToMb(progress: Int, maxProgress: Int = 100, minMb: Float = 1f, maxMb: Float = 200f): Float {
        if (maxProgress <= 0 || !minMb.isFinite() || !maxMb.isFinite() || minMb <= 0f || maxMb <= minMb) {
            return if (minMb.isFinite() && minMb > 0f) minMb else 1f
        }
        val frac = (progress.toFloat() / maxProgress.toFloat()).coerceIn(0f, 1f)
        val logMin = ln(minMb.toDouble())
        val logMax = ln(maxMb.toDouble())
        return exp(logMin + frac * (logMax - logMin)).toFloat()
    }

    fun mbToSliderProgress(mb: Float, maxProgress: Int = 100, minMb: Float = 1f, maxMb: Float = 200f): Int {
        if (maxProgress <= 0 || !minMb.isFinite() || !maxMb.isFinite() || minMb <= 0f || maxMb <= minMb) {
            return 0
        }
        val safeMb = if (mb.isFinite()) mb else minMb
        val clamped = safeMb.coerceIn(minMb, maxMb)
        val logMin = ln(minMb.toDouble())
        val logMax = ln(maxMb.toDouble())
        val frac = ((ln(clamped.toDouble()) - logMin) / (logMax - logMin)).coerceIn(0.0, 1.0)
        return (frac * maxProgress).roundToInt()
    }

    fun formatBytes(bytes: Long): String {
        val safe = max(0L, bytes)
        return when {
            safe >= 1024L * 1024L * 1024L -> String.format("%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
            safe >= 1024L * 1024L -> String.format("%.1f MB", safe / (1024.0 * 1024.0))
            safe >= 1024L -> String.format("%.0f KB", safe / 1024.0)
            else -> "$safe B"
        }
    }
}
