package com.amblyobye.browser

import android.app.Activity
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceView
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity(), VrControlPresentation.ControlListener {

    companion object {
        private const val TAG = "AmblyoByeBrowser"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var settings: TherapySettings

    private var browserSurfaceTexture: SurfaceTexture? = null
    private var browserSurface: Surface? = null
    private var browserVirtualDisplay: VirtualDisplay? = null
    private var browserPresentation: VrBrowserPresentation? = null
    private val browserFrameAvailable = AtomicBoolean(false)

    private var controlSurfaceTexture: SurfaceTexture? = null
    private var controlSurface: Surface? = null
    private var controlVirtualDisplay: VirtualDisplay? = null
    private var controlPresentation: VrControlPresentation? = null
    private val controlFrameAvailable = AtomicBoolean(false)

    private var sessionSeconds = 0
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (settings.therapyEnabled) {
                sessionSeconds++
                controlPresentation?.updateSessionSeconds(sessionSeconds)
            }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Attach a lightweight SurfaceView so Quest WindowManager grants full VR window focus
        setContentView(SurfaceView(this))

        settings = TherapySettings.load(this)
        pushSettingsToNative()
        pushResolutionToNative()
        NativeBridge.nativeStart(this)
        mainHandler.postDelayed(timerRunnable, 1000L)
    }

    override fun onResume() {
        super.onResume()
        NativeBridge.nativeResume()
    }

    override fun onPause() {
        super.onPause()
        NativeBridge.nativePause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(timerRunnable)
        NativeBridge.nativeStop()
        teardownVirtualDisplays()
        super.onDestroy()
    }

    // Called from native OpenXR render thread via JNI
    @Suppress("unused")
    fun onNativeTexturesCreated(browserTexId: Int, controlTexId: Int) {
        Log.i(TAG, "Native external textures created: browser=$browserTexId control=$controlTexId")
        mainHandler.post {
            setupVirtualDisplays(browserTexId, controlTexId)
        }
    }

    // Called from native OpenXR render thread via JNI on every frame
    @Suppress("unused")
    fun updateSurfaceTextures() {
        if (browserFrameAvailable.compareAndSet(true, false)) {
            try {
                browserSurfaceTexture?.updateTexImage()
            } catch (e: Exception) {
                Log.w(TAG, "browser updateTexImage failed: ${e.message}")
            }
        }
        if (controlFrameAvailable.compareAndSet(true, false)) {
            try {
                controlSurfaceTexture?.updateTexImage()
            } catch (e: Exception) {
                Log.w(TAG, "control updateTexImage failed: ${e.message}")
            }
        }
    }

    // Called from native OpenXR render thread via JNI
    @Suppress("unused")
    fun onPointerEvent(target: Int, action: Int, normX: Float, normY: Float) {
        mainHandler.post {
            if (target == 0) {
                browserPresentation?.injectPointer(action, normX, normY)
            } else {
                controlPresentation?.injectPointer(action, normX, normY)
            }
        }
    }

    // Called from native OpenXR render thread via JNI
    @Suppress("unused")
    fun onScrollEvent(target: Int, deltaX: Float, deltaY: Float) {
        mainHandler.post {
            if (target == 0) {
                browserPresentation?.injectScroll(deltaX, deltaY)
            }
        }
    }

    // Called from native OpenXR render thread via JNI
    @Suppress("unused")
    fun onControlPanelToggled(visible: Boolean) {
        Log.i(TAG, "Control panel visibility: $visible")
    }

    private fun setupVirtualDisplays(browserTexId: Int, controlTexId: Int) {
        teardownVirtualDisplays()

        try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            // Use PRESENTATION | OWN_CONTENT_ONLY (never VIRTUAL_DISPLAY_FLAG_PUBLIC, which requires system permission)
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

            // 1. Main Browser VirtualDisplay (1080p / 2K / 4K configurable)
            val res = settings.videoResolution
            browserSurfaceTexture = SurfaceTexture(browserTexId).apply {
                setDefaultBufferSize(res.width, res.height)
                setOnFrameAvailableListener { browserFrameAvailable.set(true) }
            }
            browserSurface = Surface(browserSurfaceTexture)
            browserVirtualDisplay = dm.createVirtualDisplay(
                "AmblyoByeBrowserDisplay",
                res.width,
                res.height,
                res.densityDpi,
                browserSurface,
                flags
            )
            attachBrowserPresentation(settings.lastUrl, res)

            // 2. Control & Therapy Panel VirtualDisplay (1400x640)
            controlSurfaceTexture = SurfaceTexture(controlTexId).apply {
                setDefaultBufferSize(VrControlPresentation.WIDTH, VrControlPresentation.HEIGHT)
                setOnFrameAvailableListener { controlFrameAvailable.set(true) }
            }
            controlSurface = Surface(controlSurfaceTexture)
            controlVirtualDisplay = dm.createVirtualDisplay(
                "AmblyoByeControlDisplay",
                VrControlPresentation.WIDTH,
                VrControlPresentation.HEIGHT,
                220,
                controlSurface,
                flags
            )
            controlVirtualDisplay?.display?.let { display ->
                controlPresentation = VrControlPresentation(
                    context = this,
                    display = display,
                    settings = settings,
                    listener = this
                ).also { it.show() }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to setup virtual displays", e)
        }
    }

    private fun attachBrowserPresentation(url: String, res: VideoResolution) {
        browserVirtualDisplay?.display?.let { display ->
            browserPresentation = VrBrowserPresentation(
                context = this,
                display = display,
                initialUrl = url,
                desktopMode = settings.desktopMode,
                renderWidth = res.width,
                renderHeight = res.height,
                onUrlChanged = { changedUrl ->
                    settings.lastUrl = changedUrl
                    settings.save(this)
                    controlPresentation?.setCurrentUrl(changedUrl)
                },
                onEditableFieldFocused = { currentText ->
                    NativeBridge.nativeSetControlPanelVisible(true)
                    controlPresentation?.openWebKeyboard(currentText)
                }
            ).also { it.show() }
        }
    }

    private fun applyBrowserResolution(res: VideoResolution) {
        val currentUrl = browserPresentation?.getCurrentUrl() ?: settings.lastUrl
        Log.i(TAG, "Switching browser resolution to ${res.label} (${res.width}x${res.height} @ ${res.densityDpi}dpi, XR ${res.xrRenderScale}x)")

        try {
            browserPresentation?.destroyWebView()
            browserPresentation?.dismiss()
            browserPresentation = null

            // Resize existing SurfaceTexture & VirtualDisplay in-place so GL external texture stays bound safely
            browserSurfaceTexture?.setDefaultBufferSize(res.width, res.height)
            browserVirtualDisplay?.resize(res.width, res.height, res.densityDpi)

            attachBrowserPresentation(currentUrl, res)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to resize browser virtual display to ${res.label}", e)
        }

        pushResolutionToNative()
    }

    private fun teardownVirtualDisplays() {
        browserPresentation?.destroyWebView()
        browserPresentation?.dismiss()
        browserPresentation = null
        browserVirtualDisplay?.release()
        browserVirtualDisplay = null
        browserSurface?.release()
        browserSurface = null
        browserSurfaceTexture?.release()
        browserSurfaceTexture = null

        controlPresentation?.dismiss()
        controlPresentation = null
        controlVirtualDisplay?.release()
        controlVirtualDisplay = null
        controlSurface?.release()
        controlSurface = null
        controlSurfaceTexture?.release()
        controlSurfaceTexture = null
    }

    private fun pushSettingsToNative() {
        NativeBridge.nativeUpdateTherapyParams(
            enabled = settings.therapyEnabled,
            eyeBias = settings.eyeBias,
            blobScale = settings.blobScale,
            blobGray = settings.blobGray,
            blobTimerSec = settings.blobTimerSec,
            blobSoftness = settings.blobSoftness,
            screenWidthMeters = settings.screenWidthMeters
        )
    }

    private fun pushResolutionToNative() {
        val res = settings.videoResolution
        NativeBridge.nativeUpdateResolutionConfig(
            browserTexWidth = res.width,
            browserTexHeight = res.height,
            xrRenderScale = res.xrRenderScale
        )
    }

    override fun onNavigateUrl(urlOrQuery: String) {
        browserPresentation?.loadUrlOrSearch(urlOrQuery)
    }

    override fun onBack() {
        browserPresentation?.goBack()
    }

    override fun onForward() {
        browserPresentation?.goForward()
    }

    override fun onReload() {
        browserPresentation?.reload()
    }

    override fun onToggleDesktopMode(desktop: Boolean) {
        browserPresentation?.setDesktopMode(desktop)
    }

    override fun onResolutionChanged(resolution: VideoResolution) {
        settings.videoResolution = resolution
        settings.save(this)
        applyBrowserResolution(resolution)
    }

    override fun onHidePanel() {
        NativeBridge.nativeSetControlPanelVisible(false)
    }

    override fun onRecenterScreen() {
        NativeBridge.nativeRecenterScreen()
    }

    override fun onSettingsChanged(settings: TherapySettings) {
        settings.save(this)
        pushSettingsToNative()
    }

    override fun onWebTypeText(text: String) {
        browserPresentation?.typeTextIntoWeb(text)
    }

    override fun onWebBackspace() {
        browserPresentation?.backspaceInWeb()
    }

    override fun onWebClearInput() {
        browserPresentation?.clearWebInput()
    }

    override fun onWebSubmitEnter() {
        browserPresentation?.submitWebEnter()
    }
}
