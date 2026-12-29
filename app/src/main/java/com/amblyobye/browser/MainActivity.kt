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
    private val surfaceLock = Any()
    private lateinit var settings: TherapySettings

    private var cachedBrowserTexId: Int = 0
    private var browserSurfaceTexture: SurfaceTexture? = null
    private var browserSurface: Surface? = null
    private var browserVirtualDisplay: VirtualDisplay? = null
    private var browserPresentation: VrBrowserPresentation? = null
    private val browserFrameAvailable = AtomicBoolean(false)
    private val browserTexMatrix = FloatArray(16)

    private var controlSurfaceTexture: SurfaceTexture? = null
    private var controlSurface: Surface? = null
    private var controlVirtualDisplay: VirtualDisplay? = null
    private var controlPresentation: VrControlPresentation? = null
    private val controlFrameAvailable = AtomicBoolean(false)
    private val controlTexMatrix = FloatArray(16)

    @Volatile
    private var isActivityPaused = false

    private var sessionSeconds = 0
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (!isActivityPaused && settings.therapyEnabled) {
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
        NativeBridge.nativeStart(this)
        mainHandler.postDelayed(timerRunnable, 1000L)
    }

    override fun onResume() {
        super.onResume()
        isActivityPaused = false
        NativeBridge.nativeResume()
        browserPresentation?.resumeWebView()
    }

    override fun onPause() {
        isActivityPaused = true
        browserPresentation?.pauseWebView()
        NativeBridge.nativePause()
        super.onPause()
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
            if (isFinishing || isDestroyed) return@post
            cachedBrowserTexId = browserTexId
            setupVirtualDisplays(browserTexId, controlTexId)
        }
    }

    // Called from native OpenXR render thread via JNI on every rendered frame
    @Suppress("unused")
    fun updateSurfaceTextures() {
        synchronized(surfaceLock) {
            if (browserFrameAvailable.compareAndSet(true, false)) {
                try {
                    browserSurfaceTexture?.let { st ->
                        st.updateTexImage()
                        st.getTransformMatrix(browserTexMatrix)
                        NativeBridge.nativeSetSurfaceTexMatrix(0, browserTexMatrix)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "browser updateTexImage failed: ${e.message}")
                }
            }
            if (controlFrameAvailable.compareAndSet(true, false)) {
                try {
                    controlSurfaceTexture?.let { st ->
                        st.updateTexImage()
                        st.getTransformMatrix(controlTexMatrix)
                        NativeBridge.nativeSetSurfaceTexMatrix(1, controlTexMatrix)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "control updateTexImage failed: ${e.message}")
                }
            }
        }
    }

    // Called from native OpenXR render thread via JNI
    @Suppress("unused")
    fun onPointerEvent(target: Int, action: Int, normX: Float, normY: Float) {
        mainHandler.post {
            if (isFinishing || isDestroyed) return@post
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
            if (isFinishing || isDestroyed) return@post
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
        setupBrowserVirtualDisplay(browserTexId, settings.lastUrl)
        setupControlVirtualDisplay(controlTexId)
    }

    private fun setupBrowserVirtualDisplay(browserTexId: Int, initialUrl: String) {
        teardownBrowserVirtualDisplay()
        if (browserTexId == 0 || isFinishing || isDestroyed) return

        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

        // Try requested resolution first, gracefully falling back if device rejects high-res VirtualDisplay
        val presetsToTry = when (settings.resolutionPreset) {
            TherapySettings.RES_4K -> listOf(TherapySettings.RES_4K, TherapySettings.RES_2K, TherapySettings.RES_1080P)
            TherapySettings.RES_2K -> listOf(TherapySettings.RES_2K, TherapySettings.RES_1080P)
            else -> listOf(TherapySettings.RES_1080P)
        }

        for (preset in presetsToTry) {
            settings.resolutionPreset = preset
            val width = settings.browserWidth()
            val height = settings.browserHeight()
            val dpi = settings.browserDpi()
            var localSt: SurfaceTexture? = null
            var localSurf: Surface? = null
            var localVd: VirtualDisplay? = null
            var assigned = false
            try {
                val st = SurfaceTexture(browserTexId).apply {
                    setDefaultBufferSize(width, height)
                    setOnFrameAvailableListener { browserFrameAvailable.set(true) }
                }
                localSt = st
                val surf = Surface(st)
                localSurf = surf
                val vd = dm.createVirtualDisplay(
                    "AmblyoByeBrowserDisplay",
                    width,
                    height,
                    dpi,
                    surf,
                    flags
                )
                localVd = vd
                val display = vd?.display
                if (display == null) {
                    runCatching { vd?.release() }
                    runCatching { surf.release() }
                    runCatching { st.release() }
                    continue
                }

                synchronized(surfaceLock) {
                    browserSurfaceTexture = st
                    browserSurface = surf
                    browserVirtualDisplay = vd
                    browserFrameAvailable.set(false)
                }
                assigned = true

                browserPresentation = VrBrowserPresentation(
                    context = this,
                    display = display,
                    displayWidth = width,
                    displayHeight = height,
                    initialUrl = initialUrl,
                    desktopMode = settings.desktopMode,
                    onUrlChanged = { url ->
                        settings.lastUrl = url
                        settings.save(this)
                        controlPresentation?.setCurrentUrl(url)
                    },
                    onEditableFieldFocused = { currentText ->
                        NativeBridge.nativeSetControlPanelVisible(true)
                        controlPresentation?.openWebKeyboard(currentText)
                    }
                ).also { it.show() }

                settings.save(this)
                controlPresentation?.updateResolutionLabel()
                Log.i(TAG, "Browser VirtualDisplay created: ${width}x${height} @ ${dpi}dpi")
                return
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to create ${width}x${height} browser VirtualDisplay, trying fallback", e)
                if (assigned) {
                    teardownBrowserVirtualDisplay()
                } else {
                    runCatching { localVd?.release() }
                    runCatching { localSurf?.release() }
                    runCatching { localSt?.release() }
                }
            }
        }
        Log.e(TAG, "Failed to create browser VirtualDisplay at all supported resolutions")
    }

    private fun setupControlVirtualDisplay(controlTexId: Int) {
        if (controlTexId == 0 || isFinishing || isDestroyed) return
        var localSt: SurfaceTexture? = null
        var localSurf: Surface? = null
        var localVd: VirtualDisplay? = null
        var assigned = false
        try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY

            val st = SurfaceTexture(controlTexId).apply {
                setDefaultBufferSize(VrControlPresentation.WIDTH, VrControlPresentation.HEIGHT)
                setOnFrameAvailableListener { controlFrameAvailable.set(true) }
            }
            localSt = st
            val surf = Surface(st)
            localSurf = surf
            val vd = dm.createVirtualDisplay(
                "AmblyoByeControlDisplay",
                VrControlPresentation.WIDTH,
                VrControlPresentation.HEIGHT,
                220,
                surf,
                flags
            )
            localVd = vd

            synchronized(surfaceLock) {
                controlSurfaceTexture = st
                controlSurface = surf
                controlVirtualDisplay = vd
                controlFrameAvailable.set(false)
            }
            assigned = true

            vd?.display?.let { display ->
                controlPresentation = VrControlPresentation(
                    context = this,
                    display = display,
                    settings = settings,
                    listener = this
                ).also { it.show() }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to setup control virtual display", e)
            if (!assigned) {
                runCatching { localVd?.release() }
                runCatching { localSurf?.release() }
                runCatching { localSt?.release() }
            }
        }
    }

    private fun teardownBrowserVirtualDisplay() {
        runCatching { browserPresentation?.destroyWebView() }
        runCatching { browserPresentation?.dismiss() }
        browserPresentation = null
        synchronized(surfaceLock) {
            browserFrameAvailable.set(false)
            runCatching { browserVirtualDisplay?.release() }
            browserVirtualDisplay = null
            runCatching { browserSurface?.release() }
            browserSurface = null
            runCatching { browserSurfaceTexture?.release() }
            browserSurfaceTexture = null
        }
    }

    private fun teardownVirtualDisplays() {
        teardownBrowserVirtualDisplay()

        runCatching { controlPresentation?.dismiss() }
        controlPresentation = null
        synchronized(surfaceLock) {
            controlFrameAvailable.set(false)
            runCatching { controlVirtualDisplay?.release() }
            controlVirtualDisplay = null
            runCatching { controlSurface?.release() }
            controlSurface = null
            runCatching { controlSurfaceTexture?.release() }
            controlSurfaceTexture = null
        }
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

    override fun onCycleResolution() {
        val currentUrl = browserPresentation?.getCurrentUrl() ?: settings.lastUrl
        settings.resolutionPreset = when (settings.resolutionPreset) {
            TherapySettings.RES_4K -> TherapySettings.RES_2K
            TherapySettings.RES_2K -> TherapySettings.RES_1080P
            else -> TherapySettings.RES_4K
        }
        settings.save(this)
        controlPresentation?.updateResolutionLabel()
        if (cachedBrowserTexId != 0) {
            setupBrowserVirtualDisplay(cachedBrowserTexId, currentUrl)
        }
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
