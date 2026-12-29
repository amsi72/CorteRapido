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
        assertEquals(67L, MainActivity.computeFrameStepMs(15))
        assertEquals(100L, MainActivity.computeFrameStepMs(5))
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
        assertEquals(180L, JogWheelView.HOLD_INITIAL_DELAY_MS)
        assertEquals(50L, JogWheelView.HOLD_REPEAT_INTERVAL_MS)
        assertEquals(-1, JogWheelView.resolveEdgeZoneDirection(10f, 300f, 40f))
        assertEquals(-1, JogWheelView.resolveEdgeZoneDirection(40f, 300f, 40f))
        assertEquals(0, JogWheelView.resolveEdgeZoneDirection(150f, 300f, 40f))
        assertEquals(1, JogWheelView.resolveEdgeZoneDirection(260f, 300f, 40f))
        assertEquals(1, JogWheelView.resolveEdgeZoneDirection(299f, 300f, 40f))
        assertEquals(0, JogWheelView.resolveEdgeZoneDirection(10f, 0f, 40f))
    }

    @Test
    fun jogWheelHoldAccelerationAndVelocityMultipliers() {
        assertEquals(1, JogWheelView.computeHoldFramesPerStep(0))
        assertEquals(1, JogWheelView.computeHoldFramesPerStep(15))
        assertEquals(2, JogWheelView.computeHoldFramesPerStep(16))
        assertEquals(2, JogWheelView.computeHoldFramesPerStep(39))
        assertEquals(3, JogWheelView.computeHoldFramesPerStep(40))

        assertEquals(1, JogWheelView.computeDragFrameMultiplier(1.0f, 2f))
        assertEquals(1, JogWheelView.computeDragFrameMultiplier(2.2f, 2f))
        assertEquals(2, JogWheelView.computeDragFrameMultiplier(3.0f, 2f))
    }

    @Test
    fun videoScrubEngineHelpersWork() {
        assertEquals(0, VideoScrubEngine.normalizeRotation(0))
        assertEquals(90, VideoScrubEngine.normalizeRotation(90))
        assertEquals(180, VideoScrubEngine.normalizeRotation(180))
        assertEquals(270, VideoScrubEngine.normalizeRotation(-90))

        assertEquals(540 to 304, VideoScrubEngine.computeScaledSize(1920, 1080, 540))
        assertEquals(304 to 540, VideoScrubEngine.computeScaledSize(1080, 1920, 540))
        assertEquals(320 to 240, VideoScrubEngine.computeScaledSize(320, 240, 540))

        assertFalse(VideoScrubEngine.shouldSequentialDecode(-1L, 500_000L))
        assertTrue(VideoScrubEngine.shouldSequentialDecode(500_000L, 533_333L))
        assertFalse(VideoScrubEngine.shouldSequentialDecode(500_000L, 466_666L))
        assertFalse(VideoScrubEngine.shouldSequentialDecode(500_000L, 5_000_000L))
        assertTrue(VideoScrubEngine.bucketKey(1_000_000L, 33_333L) == VideoScrubEngine.bucketKey(1_001_000L, 33_333L))
    }

    @Test
    fun singleFrameTargetAdvancesAndRewindsAcrossFpsAndAudioClockCollision() {
        // +1 frame from 15.000s (PTS 15_000_000 us): probes +2 ms -> 15_002 ms (< next frame on any <=240fps video)
        assertEquals(
            15_002L,
            MainActivity.computeSingleFrameTargetMs(
                direction = 1,
                currentPosMs = 15_000L,
                playerCurrentPosMs = 15_000L,
                lastRenderedPtsUs = 15_000_000L,
                observedDeltaUs = 33_367L,
                nominalStepMs = 33L,
                maxPosMs = 60_000L
            )
        )
        // +1 frame when paused audio clock happens to sit at 15_002 ms: shifts to 15_003 ms so ExoPlayer doesn't short-circuit
        assertEquals(
            15_003L,
            MainActivity.computeSingleFrameTargetMs(
                direction = 1,
                currentPosMs = 15_000L,
                playerCurrentPosMs = 15_002L,
                lastRenderedPtsUs = 15_000_000L,
                observedDeltaUs = 33_333L,
                nominalStepMs = 33L,
                maxPosMs = 60_000L
            )
        )
        // -1 frame at 60fps (16_667 us): lands inside (14_966.7, 14_983.3] -> 14_979 ms
        val back60 = MainActivity.computeSingleFrameTargetMs(
            direction = -1,
            currentPosMs = 15_000L,
            playerCurrentPosMs = 15_000L,
            lastRenderedPtsUs = 15_000_000L,
            observedDeltaUs = 16_667L,
            nominalStepMs = 33L,
            maxPosMs = 60_000L
        )
        assertTrue(back60 in 14_967L..14_983L)

        // -1 frame at 29.97fps (33_367 us): lands inside (14_933.3, 14_966.6] -> 14_958 ms
        val back2997 = MainActivity.computeSingleFrameTargetMs(
            direction = -1,
            currentPosMs = 15_000L,
            playerCurrentPosMs = 15_000L,
            lastRenderedPtsUs = 15_000_000L,
            observedDeltaUs = 33_367L,
            nominalStepMs = 33L,
            maxPosMs = 60_000L
        )
        assertTrue(back2997 in 14_934L..14_966L)

        // -1 frame at 15fps low-light VFR (66_667 us): lands inside (14_866.7, 14_933.3] -> 14_916 ms
        val back15 = MainActivity.computeSingleFrameTargetMs(
            direction = -1,
            currentPosMs = 15_000L,
            playerCurrentPosMs = 15_000L,
            lastRenderedPtsUs = 15_000_000L,
            observedDeltaUs = 66_667L,
            nominalStepMs = 33L,
            maxPosMs = 60_000L
        )
        assertTrue(back15 in 14_867L..14_933L)

        // VFR backward retry doubles back-offset cleanly
        val backRetry = MainActivity.computeSingleFrameTargetMs(
            direction = -1,
            currentPosMs = 15_000L,
            playerCurrentPosMs = 15_000L,
            lastRenderedPtsUs = 15_000_000L,
            observedDeltaUs = 66_667L,
            nominalStepMs = 33L,
            maxPosMs = 60_000L,
            retryMultiplier = 2
        )
        assertTrue(backRetry < back15)
    }

    @Test
    fun updaterPreReleaseVersionComparisonAndRedirects() {
        assertEquals(false, UpdateChecker.isNewerVersion("1.8-rc2", "1.8"))
        assertEquals(true, UpdateChecker.isNewerVersion("1.9", "1.8-rc2"))
        assertEquals(true, UpdateChecker.isNewerVersion("v1.9", "1.8"))
        assertEquals(false, UpdateChecker.isNewerVersion("1.8+build1", "1.8"))
        assertEquals(true, UpdateChecker.isNewerVersion("2.0", "1.9"))

        assertTrue(UpdateChecker.isTrustedRedirectUrl("https://objects.githubusercontent.com/github-production-release-asset/app.apk"))
        assertTrue(UpdateChecker.isTrustedRedirectUrl("https://productionresultssa1.blob.core.windows.net/actions-results/app.apk"))
        assertTrue(UpdateChecker.isTrustedRedirectUrl("https://github-production-release-asset-2e65be.s3.amazonaws.com/123/app.apk"))
        assertFalse(UpdateChecker.isTrustedRedirectUrl("https://attacker-bucket.s3.amazonaws.com/app.apk"))
        assertFalse(UpdateChecker.isTrustedRedirectUrl("http://objects.githubusercontent.com/app.apk"))
    }

    @Test
    fun compressionSliderGuardsInvalidBounds() {
        assertEquals(1f, CompressionPrefs.sliderProgressToMb(50, maxProgress = 0))
        assertEquals(10f, CompressionPrefs.sliderProgressToMb(50, minMb = 10f, maxMb = 5f))
        assertEquals(0, CompressionPrefs.mbToSliderProgress(Float.NaN, maxProgress = 100, minMb = 1f, maxMb = 200f))
        assertEquals(0, CompressionPrefs.mbToSliderProgress(10f, maxProgress = 0))
    }
}
