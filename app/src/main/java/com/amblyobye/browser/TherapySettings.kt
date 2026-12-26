package com.amblyobye.browser

import android.content.Context

enum class VideoResolution(
    val id: Int,
    val label: String,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val xrRenderScale: Float
) {
    FHD_1080P(0, "1080p", 1920, 1080, 240, 1.00f),
    QHD_2K(1, "2K", 2560, 1440, 320, 1.25f),
    UHD_4K(2, "4K", 3840, 2160, 480, 1.35f);

    fun next(): VideoResolution = when (this) {
        FHD_1080P -> QHD_2K
        QHD_2K -> UHD_4K
        UHD_4K -> FHD_1080P
    }

    companion object {
        fun fromId(id: Int): VideoResolution =
            values().firstOrNull { it.id == id } ?: FHD_1080P
    }
}

data class TherapySettings(
    var therapyEnabled: Boolean = true,
    var eyeBias: Float = 0.50f,         // 0.0 = Left eye sees 100%, 0.5 = 50/50 balanced, 1.0 = Right eye sees 100%
    var blobScale: Float = 2.0f,        // Gradient noise frequency (0.5 .. 6.0)
    var blobGray: Float = 70f,          // 0 .. 255 grayscale color of occlusion blobs
    var blobTimerSec: Float = 5.0f,     // Seconds between blob pattern shifts (1.0 .. 30.0)
    var blobSoftness: Float = 0.03f,    // Smooth edge width (0.00 .. 0.15)
    var screenWidthMeters: Float = 2.6f,// VR Cinema screen width (1.5 .. 4.0 m)
    var desktopMode: Boolean = true,
    var videoResolution: VideoResolution = VideoResolution.FHD_1080P,
    var lastUrl: String = "https://www.youtube.com"
) {
    fun save(context: Context) {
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
            .putInt("videoResolution", videoResolution.id)
            .putString("lastUrl", lastUrl)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "amblyobye_browser_prefs"

        fun load(context: Context): TherapySettings {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return TherapySettings(
                therapyEnabled = prefs.getBoolean("therapyEnabled", true),
                eyeBias = prefs.getFloat("eyeBias", 0.50f).coerceIn(0f, 1f),
                blobScale = prefs.getFloat("blobScale", 2.0f).coerceIn(0.5f, 6.0f),
                blobGray = prefs.getFloat("blobGray", 70f).coerceIn(0f, 255f),
                blobTimerSec = prefs.getFloat("blobTimerSec", 5.0f).coerceIn(1f, 30f),
                blobSoftness = prefs.getFloat("blobSoftness", 0.03f).coerceIn(0f, 0.15f),
                screenWidthMeters = prefs.getFloat("screenWidthMeters", 2.6f).coerceIn(1.5f, 4.0f),
                desktopMode = prefs.getBoolean("desktopMode", true),
                videoResolution = VideoResolution.fromId(
                    prefs.getInt("videoResolution", VideoResolution.FHD_1080P.id)
                ),
                lastUrl = prefs.getString("lastUrl", "https://www.youtube.com")
                    ?: "https://www.youtube.com"
            )
        }
    }
}
