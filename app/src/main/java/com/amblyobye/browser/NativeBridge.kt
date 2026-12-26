package com.amblyobye.browser

object NativeBridge {
    init {
        System.loadLibrary("openxr_loader")
        System.loadLibrary("amblyobye_vr")
    }

    external fun nativeStart(activity: MainActivity)
    external fun nativeStop()
    external fun nativePause()
    external fun nativeResume()
    external fun nativeUpdateTherapyParams(
        enabled: Boolean,
        eyeBias: Float,
        blobScale: Float,
        blobGray: Float,
        blobTimerSec: Float,
        blobSoftness: Float,
        screenWidthMeters: Float
    )
    external fun nativeUpdateResolutionConfig(
        browserTexWidth: Int,
        browserTexHeight: Int,
        xrRenderScale: Float
    )
    external fun nativeSetControlPanelVisible(visible: Boolean)
    external fun nativeRecenterScreen()
}
