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
}
