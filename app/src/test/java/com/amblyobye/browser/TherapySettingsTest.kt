package com.amblyobye.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TherapySettingsTest {

    @Test
    fun coerceFiniteIn_handlesNonFiniteAndOutOfBounds() {
        assertEquals(0.5f, TherapySettings.coerceFiniteIn(Float.NaN, 0f, 1f, 0.5f), 0f)
        assertEquals(0.5f, TherapySettings.coerceFiniteIn(Float.POSITIVE_INFINITY, 0f, 1f, 0.5f), 0f)
        assertEquals(0.5f, TherapySettings.coerceFiniteIn(Float.NEGATIVE_INFINITY, 0f, 1f, 0.5f), 0f)
        assertEquals(0f, TherapySettings.coerceFiniteIn(-3f, 0f, 1f, 0.5f), 0f)
        assertEquals(1f, TherapySettings.coerceFiniteIn(5f, 0f, 1f, 0.5f), 0f)
        assertEquals(0.35f, TherapySettings.coerceFiniteIn(0.35f, 0f, 1f, 0.5f), 0f)
    }

    @Test
    fun clampInPlace_sanitizesCorruptedFieldsAndDangerousUrl() {
        val settings = TherapySettings(
            eyeBias = Float.NaN,
            blobScale = -10f,
            blobGray = 999f,
            blobTimerSec = 0f,
            blobSoftness = Float.POSITIVE_INFINITY,
            screenWidthMeters = 100f,
            lastUrl = "javascript:alert(1)"
        ).clampInPlace()

        assertEquals(TherapySettings.DEFAULT_EYE_BIAS, settings.eyeBias, 0f)
        assertEquals(TherapySettings.MIN_BLOB_SCALE, settings.blobScale, 0f)
        assertEquals(TherapySettings.MAX_BLOB_GRAY, settings.blobGray, 0f)
        assertEquals(TherapySettings.MIN_BLOB_TIMER_SEC, settings.blobTimerSec, 0f)
        assertEquals(TherapySettings.DEFAULT_BLOB_SOFTNESS, settings.blobSoftness, 0f)
        assertEquals(TherapySettings.MAX_SCREEN_WIDTH_METERS, settings.screenWidthMeters, 0f)
        assertEquals(TherapySettings.DEFAULT_URL, settings.lastUrl)
    }

    @Test
    fun sanitizeUrl_enforcesHttpAndHttpsOnly() {
        assertEquals("https://www.youtube.com/watch?v=1", TherapySettings.sanitizeUrl("  https://www.youtube.com/watch?v=1  "))
        assertEquals("http://example.com", TherapySettings.sanitizeUrl("http://example.com"))
        assertEquals(TherapySettings.DEFAULT_URL, TherapySettings.sanitizeUrl("file:///etc/passwd"))
        assertEquals(TherapySettings.DEFAULT_URL, TherapySettings.sanitizeUrl("content://media/external"))
        assertEquals(TherapySettings.DEFAULT_URL, TherapySettings.sanitizeUrl("data:text/html,hi"))
        assertEquals(TherapySettings.DEFAULT_URL, TherapySettings.sanitizeUrl(""))
        assertEquals(TherapySettings.DEFAULT_URL, TherapySettings.sanitizeUrl(null))
    }

    @Test
    fun resetTherapyDefaults_restoresAllTherapyFields() {
        val settings = TherapySettings(
            therapyEnabled = false,
            eyeBias = 0.8f,
            blobScale = 5.0f,
            blobGray = 200f,
            blobTimerSec = 20f,
            blobSoftness = 0.12f,
            screenWidthMeters = 3.8f
        )
        settings.resetTherapyDefaults()

        assertTrue(settings.therapyEnabled)
        assertEquals(TherapySettings.DEFAULT_EYE_BIAS, settings.eyeBias, 0f)
        assertEquals(TherapySettings.DEFAULT_BLOB_SCALE, settings.blobScale, 0f)
        assertEquals(TherapySettings.DEFAULT_BLOB_GRAY, settings.blobGray, 0f)
        assertEquals(TherapySettings.DEFAULT_BLOB_TIMER_SEC, settings.blobTimerSec, 0f)
        assertEquals(TherapySettings.DEFAULT_BLOB_SOFTNESS, settings.blobSoftness, 0f)
        assertEquals(TherapySettings.DEFAULT_SCREEN_WIDTH_METERS, settings.screenWidthMeters, 0f)
    }
}
