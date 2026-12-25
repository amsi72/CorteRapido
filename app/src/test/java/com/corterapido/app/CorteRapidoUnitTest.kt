package com.corterapido.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorteRapidoUnitTest {

    @Test
    fun updateCheckerValidatesVersionsAndTrustedUrls() {
        assertTrue(UpdateChecker.isNewerVersion("1.1", "1.0"))
        assertTrue(UpdateChecker.isNewerVersion("1.1.1", "1.1"))
        assertFalse(UpdateChecker.isNewerVersion("1.1", "1.1"))
        assertFalse(UpdateChecker.isNewerVersion("1.0", "1.1"))

        assertTrue(UpdateChecker.isTrustedGitHubUrl("https://github.com/amsi72/CorteRapido/releases/download/1.1/app.apk"))
        assertTrue(UpdateChecker.isTrustedGitHubUrl("https://objects.githubusercontent.com/file.apk"))
        assertFalse(UpdateChecker.isTrustedGitHubUrl("http://github.com/amsi72/CorteRapido/releases"))
        assertFalse(UpdateChecker.isTrustedGitHubUrl("https://malicious.example.com/app.apk"))
        assertTrue(UpdateChecker.isHttpsUrl("https://example.com/ok"))
        assertFalse(UpdateChecker.isHttpsUrl("http://example.com/no"))
    }

    @Test
    fun silenceRemoverResolvesEffectiveRangeSafely() {
        assertEquals(0L to 0L, SilenceRemover.resolveEffectiveRange(0L, 0L, null))
        assertEquals(0L to 10_000L, SilenceRemover.resolveEffectiveRange(10_000L, 0L, null))
        assertEquals(2_000L to 8_000L, SilenceRemover.resolveEffectiveRange(10_000L, 2_000L, 8_000L))
        assertEquals(2_000L to 10_000L, SilenceRemover.resolveEffectiveRange(10_000L, 2_000L, 20_000L))
        assertEquals(0L to 10_000L, SilenceRemover.resolveEffectiveRange(10_000L, 9_000L, 5_000L))
    }

    @Test
    fun cropConfigActiveStateWorks() {
        assertFalse(CropConfig(preset = CropPreset.ORIGINAL).isActive())
        assertFalse(CropConfig(preset = CropPreset.FREE, leftPercent = 0f, rightPercent = 100f, topPercent = 0f, bottomPercent = 100f).isActive())
        assertTrue(CropConfig(preset = CropPreset.FREE, leftPercent = 10f, rightPercent = 90f, topPercent = 0f, bottomPercent = 100f).isActive())
        assertTrue(CropConfig(preset = CropPreset.VERTICAL_9_16).isActive())
    }

    @Test
    fun compressionPrefsSliderAndFormatBytes() {
        val mb = CompressionPrefs.sliderProgressToMb(50)
        val back = CompressionPrefs.mbToSliderProgress(mb)
        assertTrue(kotlin.math.abs(back - 50) <= 1)
        assertEquals("0 B", CompressionPrefs.formatBytes(-10L))
        assertTrue(CompressionPrefs.formatBytes(2L * 1024L * 1024L).contains("MB"))
    }

    @Test
    fun segmentRemoverNormalizesAndComputesKeptSegments() {
        val kept = SegmentRemover.computeKeptSegments(
            durationMs = 60_000L,
            removedRanges = listOf(10_000L to 20_000L, 18_000L to 25_000L, 40_000L to 45_000L)
        )
        assertEquals(
            listOf(0L to 10_000L, 25_000L to 40_000L, 45_000L to 60_000L),
            kept
        )
        assertEquals(40_000L, SegmentRemover.computeFinalDurationMs(60_000L, listOf(10_000L to 20_000L, 18_000L to 25_000L, 40_000L to 45_000L)))

        val edgeCut = SegmentRemover.computeKeptSegments(
            durationMs = 30_000L,
            removedRanges = listOf(0L to 5_000L, 25_000L to 35_000L)
        )
        assertEquals(listOf(5_000L to 25_000L), edgeCut)

        val fullCut = SegmentRemover.computeKeptSegments(
            durationMs = 10_000L,
            removedRanges = listOf(0L to 10_000L)
        )
        assertTrue(fullCut.isEmpty())

        val clippedRange = SegmentRemover.computeKeptSegments(
            durationMs = 60_000L,
            removedRanges = listOf(10_000L to 20_000L),
            rangeStartMs = 5_000L,
            rangeEndMs = 30_000L
        )
        assertEquals(listOf(5_000L to 10_000L, 20_000L to 30_000L), clippedRange)
    }

    @Test
    fun frameStepMsMatchesFpsBounds() {
        assertEquals(33L, MainActivity.computeFrameStepMs(30))
        assertEquals(17L, MainActivity.computeFrameStepMs(60))
        assertEquals(42L, MainActivity.computeFrameStepMs(24))
        assertEquals(67L, MainActivity.computeFrameStepMs(5))
        assertEquals(8L, MainActivity.computeFrameStepMs(240))
    }

    @Test
    fun jogWheelConsumeDragStepsHandlesForwardBackwardAndRemainder() {
        val (s1, r1) = JogWheelView.consumeDragSteps(25f, 10f)
        assertEquals(2, s1)
        assertEquals(5f, r1, 0.001f)

        val (s2, r2) = JogWheelView.consumeDragSteps(-34f, 10f)
        assertEquals(-3, s2)
        assertEquals(-4f, r2, 0.001f)

        val (s3, r3) = JogWheelView.consumeDragSteps(8f, 10f)
        assertEquals(0, s3)
        assertEquals(8f, r3, 0.001f)

        val (s4, r4) = JogWheelView.consumeDragSteps(12f, 0f)
        assertEquals(0, s4)
        assertEquals(0f, r4, 0.001f)
    }

    @Test
    fun jogWheelEdgeZonesAndHoldTiming() {
        assertEquals(220L, JogWheelView.HOLD_INITIAL_DELAY_MS)
        assertEquals(50L, JogWheelView.HOLD_REPEAT_INTERVAL_MS)
        assertEquals(-1, JogWheelView.resolveEdgeZoneDirection(10f, 300f, 40f))
        assertEquals(-1, JogWheelView.resolveEdgeZoneDirection(40f, 300f, 40f))
        assertEquals(0, JogWheelView.resolveEdgeZoneDirection(150f, 300f, 40f))
        assertEquals(1, JogWheelView.resolveEdgeZoneDirection(260f, 300f, 40f))
        assertEquals(1, JogWheelView.resolveEdgeZoneDirection(299f, 300f, 40f))
        assertEquals(0, JogWheelView.resolveEdgeZoneDirection(10f, 0f, 40f))
    }

    @Test
    fun updaterPreReleaseVersionComparison() {
        assertEquals(false, UpdateChecker.isNewerVersion("1.8-rc2", "1.8"))
        assertEquals(true, UpdateChecker.isNewerVersion("1.9", "1.8-rc2"))
        assertEquals(true, UpdateChecker.isNewerVersion("v1.9", "1.8"))
        assertEquals(false, UpdateChecker.isNewerVersion("1.8+build1", "1.8"))
    }

    @Test
    fun compressionSliderGuardsInvalidBounds() {
        assertEquals(1f, CompressionPrefs.sliderProgressToMb(50, maxProgress = 0))
        assertEquals(10f, CompressionPrefs.sliderProgressToMb(50, minMb = 10f, maxMb = 5f))
        assertEquals(0, CompressionPrefs.mbToSliderProgress(Float.NaN, maxProgress = 100, minMb = 1f, maxMb = 200f))
        assertEquals(0, CompressionPrefs.mbToSliderProgress(10f, maxProgress = 0))
    }
}
