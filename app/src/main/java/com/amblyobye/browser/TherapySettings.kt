package com.amblyobye.browser

import android.content.Context

data class TherapySettings(
    var therapyEnabled: Boolean = DEFAULT_THERAPY_ENABLED,
    var eyeBias: Float = DEFAULT_EYE_BIAS,
    var blobScale: Float = DEFAULT_BLOB_SCALE,
    var blobGray: Float = DEFAULT_BLOB_GRAY,
    var blobTimerSec: Float = DEFAULT_BLOB_TIMER_SEC,
    var blobSoftness: Float = DEFAULT_BLOB_SOFTNESS,
    var screenWidthMeters: Float = DEFAULT_SCREEN_WIDTH_METERS,
    var desktopMode: Boolean = DEFAULT_DESKTOP_MODE,
    var lastUrl: String = DEFAULT_URL
) {
    fun clampInPlace(): TherapySettings {
        eyeBias = coerceFiniteIn(eyeBias, MIN_EYE_BIAS, MAX_EYE_BIAS, DEFAULT_EYE_BIAS)
        blobScale = coerceFiniteIn(blobScale, MIN_BLOB_SCALE, MAX_BLOB_SCALE, DEFAULT_BLOB_SCALE)
        blobGray = coerceFiniteIn(blobGray, MIN_BLOB_GRAY, MAX_BLOB_GRAY, DEFAULT_BLOB_GRAY)
        blobTimerSec = coerceFiniteIn(blobTimerSec, MIN_BLOB_TIMER_SEC, MAX_BLOB_TIMER_SEC, DEFAULT_BLOB_TIMER_SEC)
        blobSoftness = coerceFiniteIn(blobSoftness, MIN_BLOB_SOFTNESS, MAX_BLOB_SOFTNESS, DEFAULT_BLOB_SOFTNESS)
        screenWidthMeters = coerceFiniteIn(
            screenWidthMeters,
            MIN_SCREEN_WIDTH_METERS,
            MAX_SCREEN_WIDTH_METERS,
            DEFAULT_SCREEN_WIDTH_METERS
        )
        lastUrl = sanitizeUrl(lastUrl)
        return this
    }

    fun resetTherapyDefaults() {
        therapyEnabled = DEFAULT_THERAPY_ENABLED
        eyeBias = DEFAULT_EYE_BIAS
        blobScale = DEFAULT_BLOB_SCALE
        blobGray = DEFAULT_BLOB_GRAY
        blobTimerSec = DEFAULT_BLOB_TIMER_SEC
        blobSoftness = DEFAULT_BLOB_SOFTNESS
        screenWidthMeters = DEFAULT_SCREEN_WIDTH_METERS
    }

    fun save(context: Context) {
        clampInPlace()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("therapyEnabled", therapyEnabled)
            .putFloat("eyeBias", eyeBias)
            .putFloat("blobScale", blobScale)
            .putFloat("blobGray", blobGray)
            .putFloat("blobTimerSec", blobTimerSec)
            .putFloat("blobSoftness", blobSoftness)
            .putFloat("screenWidthMeters", screenWidthMeters)
            .putBoolean("desktopMode", desktopMode)
            .putString("lastUrl", lastUrl)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "amblyobye_browser_prefs"

        const val DEFAULT_THERAPY_ENABLED = true
        const val DEFAULT_EYE_BIAS = 0.50f
        const val DEFAULT_BLOB_SCALE = 2.0f
        const val DEFAULT_BLOB_GRAY = 70f
        const val DEFAULT_BLOB_TIMER_SEC = 5.0f
        const val DEFAULT_BLOB_SOFTNESS = 0.03f
        const val DEFAULT_SCREEN_WIDTH_METERS = 2.6f
        const val DEFAULT_DESKTOP_MODE = true
        const val DEFAULT_URL = "https://www.youtube.com"

        const val MIN_EYE_BIAS = 0.0f
        const val MAX_EYE_BIAS = 1.0f
        const val MIN_BLOB_SCALE = 0.5f
        const val MAX_BLOB_SCALE = 6.0f
        const val MIN_BLOB_GRAY = 0.0f
        const val MAX_BLOB_GRAY = 255.0f
        const val MIN_BLOB_TIMER_SEC = 1.0f
        const val MAX_BLOB_TIMER_SEC = 30.0f
        const val MIN_BLOB_SOFTNESS = 0.0f
        const val MAX_BLOB_SOFTNESS = 0.15f
        const val MIN_SCREEN_WIDTH_METERS = 1.5f
        const val MAX_SCREEN_WIDTH_METERS = 4.0f

        fun coerceFiniteIn(value: Float, min: Float, max: Float, fallback: Float): Float {
            if (!value.isFinite()) return fallback
            return value.coerceIn(min, max)
        }

        fun sanitizeUrl(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            return if (trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true)
            ) {
                trimmed
            } else {
                DEFAULT_URL
            }
        }

        fun load(context: Context): TherapySettings {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return TherapySettings(
                therapyEnabled = prefs.getBoolean("therapyEnabled", DEFAULT_THERAPY_ENABLED),
                eyeBias = prefs.getFloat("eyeBias", DEFAULT_EYE_BIAS),
                blobScale = prefs.getFloat("blobScale", DEFAULT_BLOB_SCALE),
                blobGray = prefs.getFloat("blobGray", DEFAULT_BLOB_GRAY),
                blobTimerSec = prefs.getFloat("blobTimerSec", DEFAULT_BLOB_TIMER_SEC),
                blobSoftness = prefs.getFloat("blobSoftness", DEFAULT_BLOB_SOFTNESS),
                screenWidthMeters = prefs.getFloat("screenWidthMeters", DEFAULT_SCREEN_WIDTH_METERS),
                desktopMode = prefs.getBoolean("desktopMode", DEFAULT_DESKTOP_MODE),
                lastUrl = prefs.getString("lastUrl", DEFAULT_URL) ?: DEFAULT_URL
            ).clampInPlace()
        }
    }
}
