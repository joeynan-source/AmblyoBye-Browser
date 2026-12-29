package com.amblyobye.browser

import android.app.Presentation
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale

class VrControlPresentation(
    context: Context,
    display: Display,
    private val settings: TherapySettings,
    private val listener: ControlListener
) : Presentation(context, display) {

    interface ControlListener {
        fun onNavigateUrl(urlOrQuery: String)
        fun onBack()
        fun onForward()
        fun onReload()
        fun onToggleDesktopMode(desktop: Boolean)
        fun onCycleResolution()
        fun onHidePanel()
        fun onRecenterScreen()
        fun onSettingsChanged(settings: TherapySettings)
        fun onWebTypeText(text: String)
        fun onWebBackspace()
        fun onWebClearInput()
        fun onWebSubmitEnter()
    }

    private enum class KeyboardTarget { URL_BAR, WEB_INPUT }

    companion object {
        const val WIDTH = 1400
        const val HEIGHT = 640
    }

    private lateinit var tvUrlInput: TextView
    private lateinit var tvSessionTime: TextView
    private lateinit var btnDesktopMode: Button
    private lateinit var btnResolution: Button
    private lateinit var btnToggleTherapy: Button
    private lateinit var layoutTherapy: LinearLayout
    private lateinit var layoutKeyboard: LinearLayout

    private lateinit var tvEyeBias: TextView
    private lateinit var seekEyeBias: SeekBar
    private lateinit var tvBlobScale: TextView
    private lateinit var seekBlobScale: SeekBar
    private lateinit var tvBlobGray: TextView
    private lateinit var seekBlobGray: SeekBar
    private lateinit var tvBlobTimer: TextView
    private lateinit var seekBlobTimer: SeekBar
    private lateinit var tvBlobSoftness: TextView
    private lateinit var seekBlobSoftness: SeekBar
    private lateinit var tvScreenSize: TextView
    private lateinit var seekScreenSize: SeekBar

    private var urlBuffer: StringBuilder = StringBuilder(settings.lastUrl)
    private var webInputPreview: StringBuilder = StringBuilder()
    private var keyboardTarget: KeyboardTarget = KeyboardTarget.URL_BAR
    private var shiftEnabled = false
    private var keyboardVisible = false
    private var pointerDownTime = 0L
    private var tvKeyboardModeBanner: TextView? = null
    private var btnSwitchKbTarget: Button? = null
    private var letterButtons: MutableList<Button> = mutableListOf()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        setContentView(R.layout.presentation_control)

        bindViews()
        tvUrlInput.text = settings.lastUrl
        setupBrowserButtons()
        setupTherapyControls()
        buildVirtualKeyboard()
        syncUiFromSettings()
    }

    private fun bindViews() {
        tvUrlInput = findViewById(R.id.tvUrlInput)
        tvSessionTime = findViewById(R.id.tvSessionTime)
        btnDesktopMode = findViewById(R.id.btnDesktopMode)
        btnResolution = findViewById(R.id.btnResolution)
        btnToggleTherapy = findViewById(R.id.btnToggleTherapy)
        layoutTherapy = findViewById(R.id.layoutTherapy)
        layoutKeyboard = findViewById(R.id.layoutKeyboard)

        tvEyeBias = findViewById(R.id.tvEyeBias)
        seekEyeBias = findViewById(R.id.seekEyeBias)
        tvBlobScale = findViewById(R.id.tvBlobScale)
        seekBlobScale = findViewById(R.id.seekBlobScale)
        tvBlobGray = findViewById(R.id.tvBlobGray)
        seekBlobGray = findViewById(R.id.seekBlobGray)
        tvBlobTimer = findViewById(R.id.tvBlobTimer)
        seekBlobTimer = findViewById(R.id.seekBlobTimer)
        tvBlobSoftness = findViewById(R.id.tvBlobSoftness)
        seekBlobSoftness = findViewById(R.id.seekBlobSoftness)
        tvScreenSize = findViewById(R.id.tvScreenSize)
        seekScreenSize = findViewById(R.id.seekScreenSize)
    }

    private fun setupBrowserButtons() {
        findViewById<Button>(R.id.btnBack).setOnClickListener { listener.onBack() }
        findViewById<Button>(R.id.btnForward).setOnClickListener { listener.onForward() }
        findViewById<Button>(R.id.btnReload).setOnClickListener { listener.onReload() }
        findViewById<Button>(R.id.btnHidePanel).setOnClickListener { listener.onHidePanel() }
        findViewById<Button>(R.id.btnRecenter).setOnClickListener { listener.onRecenterScreen() }
        btnResolution.setOnClickListener { listener.onCycleResolution() }

        tvUrlInput.setOnClickListener {
            keyboardTarget = KeyboardTarget.URL_BAR
            updateKeyboardModeUi()
            toggleKeyboard(true)
        }
        findViewById<Button>(R.id.btnKeyboard).setOnClickListener {
            toggleKeyboard(!keyboardVisible)
        }
        findViewById<Button>(R.id.btnGo).setOnClickListener {
            toggleKeyboard(false)
            listener.onNavigateUrl(urlBuffer.toString())
        }

        btnDesktopMode.setOnClickListener {
            settings.desktopMode = !settings.desktopMode
            btnDesktopMode.text = if (settings.desktopMode) "電腦版" else "行動版"
            listener.onToggleDesktopMode(settings.desktopMode)
            listener.onSettingsChanged(settings)
        }

        findViewById<Button>(R.id.btnBookmarkYT).setOnClickListener {
            navigateBookmark("https://www.youtube.com")
        }
        findViewById<Button>(R.id.btnBookmarkBili).setOnClickListener {
            navigateBookmark("https://www.bilibili.com")
        }
        findViewById<Button>(R.id.btnBookmarkBaha).setOnClickListener {
            navigateBookmark("https://ani.gamer.com.tw")
        }
        findViewById<Button>(R.id.btnBookmarkGoogle).setOnClickListener {
            navigateBookmark("https://www.google.com")
        }
    }

    private fun navigateBookmark(url: String) {
        toggleKeyboard(false)
        setCurrentUrl(url, force = true)
        listener.onNavigateUrl(url)
    }

    private fun setupTherapyControls() {
        btnToggleTherapy.setOnClickListener {
            settings.therapyEnabled = !settings.therapyEnabled
            syncUiFromSettings()
            listener.onSettingsChanged(settings)
        }

        findViewById<Button>(R.id.btnPresetLeftWeak).setOnClickListener {
            settings.eyeBias = 0.30f
            syncUiFromSettings()
            listener.onSettingsChanged(settings)
        }
        findViewById<Button>(R.id.btnPresetBalanced).setOnClickListener {
            settings.eyeBias = 0.50f
            syncUiFromSettings()
            listener.onSettingsChanged(settings)
        }
        findViewById<Button>(R.id.btnPresetRightWeak).setOnClickListener {
            settings.eyeBias = 0.70f
            syncUiFromSettings()
            listener.onSettingsChanged(settings)
        }
        findViewById<Button>(R.id.btnResetSettings).setOnClickListener {
            settings.therapyEnabled = true
            settings.eyeBias = 0.50f
            settings.blobScale = 2.0f
            settings.blobGray = 70f
            settings.blobTimerSec = 5.0f
            settings.blobSoftness = 0.03f
            settings.screenWidthMeters = 2.6f
            syncUiFromSettings()
            listener.onSettingsChanged(settings)
        }

        seekEyeBias.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.eyeBias = p / 100f
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekBlobScale.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.blobScale = 0.5f + p * 0.1f
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekBlobGray.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.blobGray = p.toFloat()
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekBlobTimer.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.blobTimerSec = 1.0f + p.toFloat()
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekBlobSoftness.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.blobSoftness = p * 0.01f
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekScreenSize.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.screenWidthMeters = 1.5f + p * 0.1f
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })
    }

    private fun simpleSeekListener(onChanged: (Int) -> Unit) =
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChanged(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

    private fun syncUiFromSettings() {
        btnDesktopMode.text = if (settings.desktopMode) "電腦版" else "行動版"
        updateResolutionLabel()
        btnToggleTherapy.text = if (settings.therapyEnabled) "弱視訓練：開啟中" else "弱視訓練：已暫停"
        btnToggleTherapy.setBackgroundResource(
            if (settings.therapyEnabled) R.drawable.bg_button_accent else R.drawable.bg_button
        )

        seekEyeBias.progress = (settings.eyeBias * 100f).toInt().coerceIn(0, 100)
        seekBlobScale.progress = ((settings.blobScale - 0.5f) / 0.1f).toInt().coerceIn(0, 55)
        seekBlobGray.progress = settings.blobGray.toInt().coerceIn(0, 255)
        seekBlobTimer.progress = (settings.blobTimerSec - 1.0f).toInt().coerceIn(0, 29)
        seekBlobSoftness.progress = (settings.blobSoftness / 0.01f).toInt().coerceIn(0, 15)
        seekScreenSize.progress = ((settings.screenWidthMeters - 1.5f) / 0.1f).toInt().coerceIn(0, 25)
        updateSliderLabels()
    }

    fun updateResolutionLabel() {
        if (!::btnResolution.isInitialized) return
        btnResolution.text = settings.resolutionLabel()
        btnResolution.setBackgroundResource(
            if (settings.resolutionPreset == TherapySettings.RES_4K) R.drawable.bg_button_accent else R.drawable.bg_button
        )
    }

    private fun updateSliderLabels() {
        val leftPct = ((1f - settings.eyeBias) * 100f).toInt()
        val rightPct = 100 - leftPct
        tvEyeBias.text = String.format(
            Locale.US,
            "雙眼權重 (Eye Bias)：%.2f（左眼 %d%% / 右眼 %d%%）",
            settings.eyeBias, leftPct, rightPct
        )
        tvBlobScale.text = String.format(Locale.US, "斑塊密度 (Blob Scale)：%.1f", settings.blobScale)
        tvBlobGray.text = String.format(Locale.US, "遮罩灰階色 (Blob Gray)：%d", settings.blobGray.toInt())
        tvBlobTimer.text = String.format(Locale.US, "斑塊變換間隔 (Blob Timer)：%.0f 秒", settings.blobTimerSec)
        tvBlobSoftness.text = String.format(Locale.US, "斑塊邊緣柔化 (Soft Edge)：%.2f", settings.blobSoftness)
        tvScreenSize.text = String.format(Locale.US, "劇院螢幕寬度 (Screen Size)：%.1f m", settings.screenWidthMeters)
    }

    private fun buildVirtualKeyboard() {
        val rows = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "/", "⌫"),
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "."),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", ":", "_"),
            listOf("Shift", "z", "x", "c", "v", "b", "n", "m", "?", "=", "&"),
            listOf("清空", "https://", ".com", "空格", "關閉鍵盤", "送出 / 搜尋")
        )

        layoutKeyboard.removeAllViews()
        letterButtons.clear()

        // Top mode banner so user clearly sees whether typing goes to Web Page Input or URL Bar
        val bannerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                44
            ).apply { setMargins(4, 0, 4, 6) }
        }
        tvKeyboardModeBanner = TextView(context).apply {
            textSize = 15f
            setTextColor(0xFF38BDF8.toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnSwitchKbTarget = Button(context).apply {
            textSize = 14f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundResource(R.drawable.bg_button)
            layoutParams = LinearLayout.LayoutParams(220, 38)
            setOnClickListener {
                keyboardTarget = if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
                    KeyboardTarget.URL_BAR
                } else {
                    KeyboardTarget.WEB_INPUT
                }
                updateKeyboardModeUi()
            }
        }
        bannerRow.addView(tvKeyboardModeBanner)
        bannerRow.addView(btnSwitchKbTarget)
        layoutKeyboard.addView(bannerRow)

        for (row in rows) {
            val rowLayout = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { setMargins(0, 3, 0, 3) }
            }

            for (key in row) {
                val weight = when (key) {
                    "空格" -> 2.4f
                    "送出 / 搜尋" -> 2.1f
                    "關閉鍵盤", "https://", "⌫", "Shift" -> 1.4f
                    else -> 1f
                }
                val btn = Button(context).apply {
                    text = key
                    textSize = if (key.length > 2) 15f else 18f
                    setTextColor(0xFFFFFFFF.toInt())
                    setBackgroundResource(
                        if (key == "送出 / 搜尋") R.drawable.bg_button_accent else R.drawable.bg_button
                    )
                    isAllCaps = false
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        weight
                    ).apply { setMargins(3, 2, 3, 2) }
                    setOnClickListener { handleKeyPress(key) }
                }
                if (key.length == 1 && key[0] in 'a'..'z') {
                    letterButtons.add(btn)
                }
                rowLayout.addView(btn)
            }
            layoutKeyboard.addView(rowLayout)
        }
        updateKeyboardModeUi()
    }

    private fun updateKeyboardModeUi() {
        if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
            val preview = if (webInputPreview.isEmpty()) "（請直接點按下方鍵盤輸入）" else webInputPreview.toString()
            tvKeyboardModeBanner?.text = "⌨ 正在輸入【網頁搜尋欄】：$preview"
            btnSwitchKbTarget?.text = "切換為：輸入網址列"
        } else {
            tvKeyboardModeBanner?.text = "🌐 正在輸入【上方網址列】（也可直接輸入關鍵字搜尋）"
            btnSwitchKbTarget?.text = "切換為：輸入網頁欄位"
        }
    }

    fun openWebKeyboard(currentFieldValue: String) {
        keyboardTarget = KeyboardTarget.WEB_INPUT
        webInputPreview.clear()
        webInputPreview.append(currentFieldValue)
        updateKeyboardModeUi()
        toggleKeyboard(true)
    }

    private fun handleKeyPress(key: String) {
        if (key == "Shift") {
            shiftEnabled = !shiftEnabled
            for (b in letterButtons) {
                val ch = b.text.toString()
                b.text = if (shiftEnabled) ch.uppercase(Locale.US) else ch.lowercase(Locale.US)
            }
            return
        }
        if (key == "關閉鍵盤") {
            toggleKeyboard(false)
            return
        }

        if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
            when (key) {
                "⌫" -> {
                    if (webInputPreview.isNotEmpty()) {
                        webInputPreview.deleteCharAt(webInputPreview.length - 1)
                    }
                    listener.onWebBackspace()
                }
                "清空" -> {
                    webInputPreview.clear()
                    listener.onWebClearInput()
                }
                "空格" -> {
                    webInputPreview.append(' ')
                    listener.onWebTypeText(" ")
                }
                "送出 / 搜尋" -> {
                    listener.onWebSubmitEnter()
                    toggleKeyboard(false)
                    return
                }
                else -> {
                    val out = if (shiftEnabled && key.length == 1 && key[0] in 'a'..'z') {
                        key.uppercase(Locale.US)
                    } else key
                    webInputPreview.append(out)
                    listener.onWebTypeText(out)
                }
            }
            updateKeyboardModeUi()
            return
        }

        // URL_BAR mode
        when (key) {
            "⌫" -> {
                if (urlBuffer.isNotEmpty()) {
                    urlBuffer.deleteCharAt(urlBuffer.length - 1)
                }
            }
            "清空" -> urlBuffer.clear()
            "空格" -> urlBuffer.append(' ')
            "送出 / 搜尋" -> {
                toggleKeyboard(false)
                listener.onNavigateUrl(urlBuffer.toString())
                return
            }
            else -> {
                val out = if (shiftEnabled && key.length == 1 && key[0] in 'a'..'z') {
                    key.uppercase(Locale.US)
                } else key
                urlBuffer.append(out)
            }
        }
        tvUrlInput.text = if (urlBuffer.isEmpty()) "請輸入網址或搜尋關鍵字..." else urlBuffer.toString()
    }

    private fun toggleKeyboard(show: Boolean) {
        keyboardVisible = show
        layoutKeyboard.visibility = if (show) View.VISIBLE else View.GONE
        layoutTherapy.visibility = if (show) View.GONE else View.VISIBLE
    }

    fun setCurrentUrl(url: String, force: Boolean = false) {
        if (!force && keyboardVisible && keyboardTarget == KeyboardTarget.URL_BAR) return
        urlBuffer.clear()
        urlBuffer.append(url)
        if (::tvUrlInput.isInitialized) {
            tvUrlInput.text = url
        }
    }

    fun updateSessionSeconds(totalSeconds: Int) {
        if (!::tvSessionTime.isInitialized) return
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        tvSessionTime.text = if (h > 0) {
            String.format(Locale.US, "本次訓練：%dh %02dm", h, m)
        } else {
            String.format(Locale.US, "本次訓練：%02d:%02d", m, s)
        }
    }

    fun injectPointer(action: Int, normX: Float, normY: Float) {
        val x = (normX.coerceIn(0f, 1f)) * WIDTH
        val y = (normY.coerceIn(0f, 1f)) * HEIGHT
        val now = SystemClock.uptimeMillis()

        val androidAction = when (action) {
            0 -> {
                pointerDownTime = now
                MotionEvent.ACTION_DOWN
            }
            1 -> MotionEvent.ACTION_MOVE
            2 -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_HOVER_MOVE
        }

        val event = MotionEvent.obtain(
            if (androidAction == MotionEvent.ACTION_HOVER_MOVE) now else pointerDownTime,
            now,
            androidAction,
            x,
            y,
            0
        )
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        if (androidAction == MotionEvent.ACTION_HOVER_MOVE) {
            window?.decorView?.dispatchGenericMotionEvent(event)
        } else {
            window?.decorView?.dispatchTouchEvent(event)
        }
        event.recycle()
    }
}
