package com.amblyobye.browser

import android.content.Context

data class TherapySettings(
    var therapyEnabled: Boolean = true,
    var eyeBias: Float = 0.50f,         // 0.0 = Left eye sees 100%, 0.5 = 50/50 balanced, 1.0 = Right eye sees 100%
    var blobScale: Float = 2.0f,        // Gradient noise frequency (0.5 .. 6.0)
    var blobGray: Float = 70f,          // 0 .. 255 grayscale color of occlusion blobs
    var blobTimerSec: Float = 5.0f,     // Seconds between blob pattern shifts (1.0 .. 30.0)
    var blobSoftness: Float = 0.03f,    // Smooth edge width (0.00 .. 0.15)
    var screenWidthMeters: Float = 2.6f,// VR Cinema screen width (1.5 .. 4.0 m)
    var desktopMode: Boolean = true,
    var resolutionPreset: Int = RES_2K, // 0 = 1080p, 1 = 2K QHD (safe default), 2 = 4K UHD
    var lastUrl: String = "https://www.youtube.com"
) {
    fun browserWidth(): Int = when (resolutionPreset) {
        RES_1080P -> 1920
        RES_2K -> 2560
        else -> 3840
    }

    fun browserHeight(): Int = when (resolutionPreset) {
        RES_1080P -> 1080
        RES_2K -> 1440
        else -> 2160
    }

    fun browserDpi(): Int = when (resolutionPreset) {
        RES_1080P -> 200
        RES_2K -> 240
        else -> 320 // 2.0x HiDPI on 3840x2160 -> 1920x1080 CSS viewport with native 4K video pixels
    }

    fun resolutionLabel(): String = when (resolutionPreset) {
        RES_1080P -> "畫質：1080P"
        RES_2K -> "畫質：2K"
        else -> "畫質：4K"
    }

    fun save(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt("prefsVersion", CURRENT_PREFS_VERSION)
            .putBoolean("therapyEnabled", therapyEnabled)
            .putFloat("eyeBias", eyeBias)
            .putFloat("blobScale", blobScale)
            .putFloat("blobGray", blobGray)
            .putFloat("blobTimerSec", blobTimerSec)
            .putFloat("blobSoftness", blobSoftness)
            .putFloat("screenWidthMeters", screenWidthMeters)
            .putBoolean("desktopMode", desktopMode)
            .putInt("resolutionPreset", resolutionPreset)
            .putString("lastUrl", lastUrl)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "amblyobye_browser_prefs"
        private const val CURRENT_PREFS_VERSION = 2
        const val RES_1080P = 0
        const val RES_2K = 1
        const val RES_4K = 2

        fun load(context: Context): TherapySettings {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedVersion = prefs.getInt("prefsVersion", 1)
            val rawPreset = if (savedVersion < CURRENT_PREFS_VERSION) {
                RES_2K
            } else {
                prefs.getInt("resolutionPreset", RES_2K)
            }
            return TherapySettings(
                therapyEnabled = prefs.getBoolean("therapyEnabled", true),
                eyeBias = prefs.getFloat("eyeBias", 0.50f).coerceIn(0f, 1f),
                blobScale = prefs.getFloat("blobScale", 2.0f).coerceIn(0.5f, 6.0f),
                blobGray = prefs.getFloat("blobGray", 70f).coerceIn(0f, 255f),
                blobTimerSec = prefs.getFloat("blobTimerSec", 5.0f).coerceIn(1f, 30f),
                blobSoftness = prefs.getFloat("blobSoftness", 0.03f).coerceIn(0f, 0.15f),
                screenWidthMeters = prefs.getFloat("screenWidthMeters", 2.6f).coerceIn(1.5f, 4.0f),
                desktopMode = prefs.getBoolean("desktopMode", true),
                resolutionPreset = rawPreset.coerceIn(RES_1080P, RES_4K),
                lastUrl = prefs.getString("lastUrl", "https://www.youtube.com")
                    ?: "https://www.youtube.com"
            )
        }
    }
}
