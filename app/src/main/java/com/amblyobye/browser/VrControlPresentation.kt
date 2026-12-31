package com.amblyobye.browser

import android.app.Presentation
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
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
import kotlin.math.roundToInt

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
        fun onHidePanel()
        fun onRecenterScreen()
        fun onSettingsChanged(settings: TherapySettings)
        fun onWebTypeText(text: String)
        fun onWebBackspace()
        fun onWebClearInput()
        fun onWebSubmitEnter()
    }

    private enum class KeyboardTarget { URL_BAR, WEB_INPUT }
    private enum class InputMode { ZHUYIN, ENGLISH, SYMBOLS }

    companion object {
        const val WIDTH = 1400
        const val HEIGHT = 640
        private const val CANDIDATES_PER_PAGE = 9
        private const val MAX_INPUT_LENGTH = 2048
        private const val VR_KEYBOARD_TAP_SLOP_PX = 44f
    }

    private lateinit var tvUrlInput: TextView
    private lateinit var tvSessionTime: TextView
    private lateinit var btnDesktopMode: Button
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

    private lateinit var zhuyinEngine: ZhuyinImeEngine

    private var urlBuffer: StringBuilder = StringBuilder(settings.lastUrl)
    private var webInputPreview: StringBuilder = StringBuilder()
    private var keyboardTarget: KeyboardTarget = KeyboardTarget.URL_BAR
    private var inputMode: InputMode = InputMode.ZHUYIN
    private var shiftEnabled = false
    private var keyboardVisible = false
    private var pointerDownTime = 0L
    private var pointerDownX = 0f
    private var pointerDownY = 0f

    private var tvKeyboardModeBanner: TextView? = null
    private var candidateRow: LinearLayout? = null
    private var tvComposing: TextView? = null
    private var btnCandPrev: Button? = null
    private var btnCandNext: Button? = null
    private var candidateButtons: MutableList<Button> = mutableListOf()
    private var keyboardRowsContainer: LinearLayout? = null

    private var currentCandidates: List<String> = emptyList()
    private var candidatePage: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        setContentView(R.layout.presentation_control)

        zhuyinEngine = ZhuyinImeEngine.loadFromAssets(context)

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

        tvUrlInput.setOnClickListener {
            flushPendingZhuyin()
            keyboardTarget = KeyboardTarget.URL_BAR
            zhuyinEngine.syncContextFromText(urlBuffer.toString())
            refreshCandidates(resetPage = true)
            updateKeyboardModeUi()
            toggleKeyboard(true)
        }
        findViewById<Button>(R.id.btnKeyboard).setOnClickListener {
            if (keyboardVisible) {
                flushPendingZhuyin()
                toggleKeyboard(false)
                keyboardTarget = KeyboardTarget.URL_BAR
            } else {
                val activeText = if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
                    webInputPreview.toString()
                } else {
                    urlBuffer.toString()
                }
                zhuyinEngine.syncContextFromText(activeText)
                refreshCandidates(resetPage = true)
                updateKeyboardModeUi()
                toggleKeyboard(true)
            }
        }
        findViewById<Button>(R.id.btnGo).setOnClickListener {
            if (keyboardVisible && keyboardTarget == KeyboardTarget.WEB_INPUT) {
                flushPendingZhuyin()
                toggleKeyboard(false)
                keyboardTarget = KeyboardTarget.URL_BAR
                listener.onWebSubmitEnter()
            } else {
                flushPendingZhuyin()
                toggleKeyboard(false)
                listener.onNavigateUrl(urlBuffer.toString())
            }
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
        if (::zhuyinEngine.isInitialized) zhuyinEngine.clearComposing()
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
            settings.resetTherapyDefaults()
            syncUiFromSettings()
            listener.onSettingsChanged(settings)
        }

        seekEyeBias.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.eyeBias = p / 100f
            settings.clampInPlace()
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekBlobScale.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.blobScale = TherapySettings.MIN_BLOB_SCALE + p * 0.1f
            settings.clampInPlace()
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekBlobGray.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.blobGray = p.toFloat()
            settings.clampInPlace()
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekBlobTimer.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.blobTimerSec = TherapySettings.MIN_BLOB_TIMER_SEC + p.toFloat()
            settings.clampInPlace()
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekBlobSoftness.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.blobSoftness = p * 0.01f
            settings.clampInPlace()
            updateSliderLabels()
            listener.onSettingsChanged(settings)
        })

        seekScreenSize.setOnSeekBarChangeListener(simpleSeekListener { p ->
            settings.screenWidthMeters = TherapySettings.MIN_SCREEN_WIDTH_METERS + p * 0.1f
            settings.clampInPlace()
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
        settings.clampInPlace()
        btnDesktopMode.text = if (settings.desktopMode) "電腦版" else "行動版"
        btnToggleTherapy.text = if (settings.therapyEnabled) "弱視訓練：開啟中" else "弱視訓練：已暫停"
        btnToggleTherapy.setBackgroundResource(
            if (settings.therapyEnabled) R.drawable.bg_button_accent else R.drawable.bg_button
        )

        seekEyeBias.progress = (settings.eyeBias * 100f).roundToInt().coerceIn(0, 100)
        seekBlobScale.progress =
            ((settings.blobScale - TherapySettings.MIN_BLOB_SCALE) / 0.1f).roundToInt().coerceIn(0, 55)
        seekBlobGray.progress = settings.blobGray.roundToInt().coerceIn(0, 255)
        seekBlobTimer.progress =
            (settings.blobTimerSec - TherapySettings.MIN_BLOB_TIMER_SEC).roundToInt().coerceIn(0, 29)
        seekBlobSoftness.progress = (settings.blobSoftness / 0.01f).roundToInt().coerceIn(0, 15)
        seekScreenSize.progress =
            ((settings.screenWidthMeters - TherapySettings.MIN_SCREEN_WIDTH_METERS) / 0.1f).roundToInt().coerceIn(0, 25)
        updateSliderLabels()
    }

    private fun updateSliderLabels() {
        val leftPct = ((1f - settings.eyeBias) * 100f).roundToInt().coerceIn(0, 100)
        val rightPct = 100 - leftPct
        tvEyeBias.text = String.format(
            Locale.US,
            "雙眼權重 (Eye Bias)：%.2f（左眼 %d%% / 右眼 %d%%）",
            settings.eyeBias, leftPct, rightPct
        )
        tvBlobScale.text = String.format(Locale.US, "斑塊密度 (Blob Scale)：%.1f", settings.blobScale)
        tvBlobGray.text = String.format(Locale.US, "遮罩灰階色 (Blob Gray)：%d", settings.blobGray.roundToInt())
        tvBlobTimer.text = String.format(Locale.US, "斑塊變換間隔 (Blob Timer)：%.0f 秒", settings.blobTimerSec)
        tvBlobSoftness.text = String.format(Locale.US, "斑塊邊緣柔化 (Soft Edge)：%.2f", settings.blobSoftness)
        tvScreenSize.text = String.format(Locale.US, "劇院螢幕寬度 (Screen Size)：%.1f m", settings.screenWidthMeters)
    }

    private fun buildVirtualKeyboard() {
        layoutKeyboard.removeAllViews()
        candidateButtons.clear()

        // 1. Read-only status banner showing whether typing goes to Web Page Input or URL Bar
        tvKeyboardModeBanner = TextView(context).apply {
            textSize = 15f
            setTextColor(0xFF38BDF8.toInt())
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4, 0, 12, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                38
            ).apply { setMargins(4, 0, 4, 4) }
        }
        layoutKeyboard.addView(tvKeyboardModeBanner)

        // 2. Zhuyin composing & candidate bar (shown in ZHUYIN mode)
        val candBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                56
            ).apply { setMargins(2, 0, 2, 4) }
        }
        candidateRow = candBar

        tvComposing = TextView(context).apply {
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(0xFFFCD34D.toInt())
            setBackgroundResource(R.drawable.bg_input)
            isSingleLine = true
            includeFontPadding = false
            setPadding(8, 0, 8, 0)
            layoutParams = LinearLayout.LayoutParams(150, LinearLayout.LayoutParams.MATCH_PARENT)
                .apply { setMargins(2, 2, 6, 2) }
        }
        candBar.addView(tvComposing)

        for (i in 0 until CANDIDATES_PER_PAGE) {
            val slotIndex = i
            val candBtn = Button(context).apply {
                text = ""
                textSize = 19f
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundResource(R.drawable.bg_button)
                isAllCaps = false
                isSingleLine = true
                includeFontPadding = false
                gravity = Gravity.CENTER
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(4, 0, 4, 0)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    1f
                ).apply { setMargins(3, 2, 3, 2) }
                setOnClickListener { onCandidateSlotClicked(slotIndex) }
            }
            candidateButtons.add(candBtn)
            candBar.addView(candBtn)
        }

        btnCandPrev = Button(context).apply {
            text = "◀"
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundResource(R.drawable.bg_button)
            isSingleLine = true
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(54, LinearLayout.LayoutParams.MATCH_PARENT)
                .apply { setMargins(4, 2, 2, 2) }
            setOnClickListener {
                if (candidatePage > 0) {
                    candidatePage--
                    renderCandidateBar()
                }
            }
        }
        btnCandNext = Button(context).apply {
            text = "▶"
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundResource(R.drawable.bg_button)
            isSingleLine = true
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(54, LinearLayout.LayoutParams.MATCH_PARENT)
                .apply { setMargins(2, 2, 2, 2) }
            setOnClickListener {
                val maxPage = ((currentCandidates.size - 1).coerceAtLeast(0)) / CANDIDATES_PER_PAGE
                if (candidatePage < maxPage) {
                    candidatePage++
                    renderCandidateBar()
                }
            }
        }
        candBar.addView(btnCandPrev)
        candBar.addView(btnCandNext)
        layoutKeyboard.addView(candBar)

        // 3. Container for the 5 key rows (rebuilt cleanly on mode switch)
        val rowsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        keyboardRowsContainer = rowsContainer
        layoutKeyboard.addView(rowsContainer)

        rebuildKeyRows()
        refreshCandidates(resetPage = true)
        updateKeyboardModeUi()
    }

    private fun rebuildKeyRows() {
        val container = keyboardRowsContainer ?: return
        container.removeAllViews()

        candidateRow?.visibility = if (inputMode == InputMode.ZHUYIN) View.VISIBLE else View.GONE

        val rows: List<List<String>> = when (inputMode) {
            InputMode.ZHUYIN -> listOf(
                // Standard Taiwan Daqian Zhuyin Layout (大千注音鍵盤)
                listOf("ㄅ", "ㄉ", "ˇ", "ˋ", "ㄓ", "ˊ", "˙", "ㄚ", "ㄞ", "ㄢ", "ㄦ", "⌫"),
                listOf("ㄆ", "ㄊ", "ㄍ", "ㄐ", "ㄔ", "ㄗ", "ㄧ", "ㄛ", "ㄟ", "ㄣ", "，"),
                listOf("ㄇ", "ㄋ", "ㄎ", "ㄑ", "ㄕ", "ㄘ", "ㄨ", "ㄜ", "ㄠ", "ㄤ", "。"),
                listOf("ㄈ", "ㄌ", "ㄏ", "ㄒ", "ㄖ", "ㄙ", "ㄩ", "ㄝ", "ㄡ", "ㄥ", "？"),
                listOf("EN 英文", "123 符號", "清空", "一聲 / 空格", "關閉鍵盤", "送出 / 搜尋")
            )
            InputMode.ENGLISH -> listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "-", "/", "⌫"),
                listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "."),
                listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", ":", "_"),
                listOf("Shift", "z", "x", "c", "v", "b", "n", "m", "?", "=", "&"),
                listOf("注音", "123 符號", "https://", ".com", "空格", "清空", "關閉鍵盤", "送出 / 搜尋")
            )
            InputMode.SYMBOLS -> listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "⌫"),
                listOf("，", "。", "、", "？", "！", "：", "；", "（", "）", "「", "」"),
                listOf("『", "』", "【", "】", "《", "》", "—", "…", "～", "·", "‧"),
                listOf("@", "#", "$", "%", "&", "*", "-", "+", "=", "/", "."),
                listOf("注音", "EN 英文", "清空", "空格", "關閉鍵盤", "送出 / 搜尋")
            )
        }

        for (row in rows) {
            val rowLayout = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { setMargins(0, 2, 0, 2) }
            }

            for (key in row) {
                val weight = when (key) {
                    "一聲 / 空格" -> 2.7f
                    "空格" -> if (inputMode == InputMode.ENGLISH) 2.0f else 2.6f
                    "送出 / 搜尋" -> 2.0f
                    "關閉鍵盤", "EN 英文", "123 符號", "注音", "⌫", "Shift" -> 1.35f
                    "https://", ".com", "清空" -> 1.15f
                    else -> 1f
                }

                val isToneKey = inputMode == InputMode.ZHUYIN &&
                    key.length == 1 && ZhuyinImeEngine.isToneMark(key[0])

                val displayLabel = if (inputMode == InputMode.ENGLISH &&
                    shiftEnabled && key.length == 1 && key[0] in 'a'..'z'
                ) {
                    key.uppercase(Locale.US)
                } else {
                    key
                }

                val btn = Button(context).apply {
                    text = displayLabel
                    textSize = when {
                        key.length > 3 -> 14f
                        key.length > 1 -> 15f
                        inputMode == InputMode.ZHUYIN -> 20f
                        else -> 18f
                    }
                    setTextColor(
                        when {
                            key == "⌫" -> 0xFFFCA5A5.toInt()
                            isToneKey -> 0xFFFCD34D.toInt()
                            key == "注音" || key == "EN 英文" -> 0xFF7DD3FC.toInt()
                            else -> 0xFFFFFFFF.toInt()
                        }
                    )
                    setBackgroundResource(
                        when {
                            key == "送出 / 搜尋" -> R.drawable.bg_button_accent
                            key == "Shift" && shiftEnabled -> R.drawable.bg_button_accent
                            else -> R.drawable.bg_button
                        }
                    )
                    isAllCaps = false
                    isSingleLine = true
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = 0
                    minimumHeight = 0
                    setPadding(4, 0, 4, 0)
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        weight
                    ).apply { setMargins(3, 2, 3, 2) }
                    setOnClickListener { handleKeyPress(key) }
                }

                rowLayout.addView(btn)
            }
            container.addView(rowLayout)
        }
    }

    private fun refreshCandidates(resetPage: Boolean) {
        if (!::zhuyinEngine.isInitialized) return
        currentCandidates = zhuyinEngine.getCandidates()
        if (resetPage) {
            candidatePage = 0
        } else {
            val maxPage = ((currentCandidates.size - 1).coerceAtLeast(0)) / CANDIDATES_PER_PAGE
            if (candidatePage > maxPage) candidatePage = maxPage
        }
        renderCandidateBar()
    }

    private fun renderCandidateBar() {
        if (!::zhuyinEngine.isInitialized) return
        val composing = zhuyinEngine.getComposingDisplay()
        tvComposing?.apply {
            if (composing.isNotEmpty()) {
                text = composing
                setTextColor(0xFFFCD34D.toInt())
            } else if (zhuyinEngine.isShowingAssociations()) {
                text = "聯想詞"
                setTextColor(0xFF38BDF8.toInt())
            } else {
                text = "注音"
                setTextColor(0xFF94A3B8.toInt())
            }
        }

        val start = candidatePage * CANDIDATES_PER_PAGE
        val isComposing = zhuyinEngine.isComposing()
        for (i in candidateButtons.indices) {
            val btn = candidateButtons[i]
            val idx = start + i
            if (idx < currentCandidates.size) {
                val cand = currentCandidates[idx]
                btn.text = cand
                btn.textSize = when {
                    cand.length >= 3 -> 14f
                    cand.length == 2 -> 16f
                    else -> 20f
                }
                btn.visibility = View.VISIBLE
                btn.isEnabled = true
                // Highlight the top candidate while composing Zhuyin
                btn.setBackgroundResource(
                    if (isComposing && idx == 0) R.drawable.bg_button_accent else R.drawable.bg_button
                )
            } else {
                btn.text = ""
                btn.visibility = View.INVISIBLE
                btn.isEnabled = false
            }
        }

        val maxPage = ((currentCandidates.size - 1).coerceAtLeast(0)) / CANDIDATES_PER_PAGE
        val canPrev = candidatePage > 0
        val canNext = candidatePage < maxPage && currentCandidates.size > CANDIDATES_PER_PAGE
        btnCandPrev?.apply {
            isEnabled = canPrev
            alpha = if (canPrev) 1.0f else 0.35f
        }
        btnCandNext?.apply {
            isEnabled = canNext
            alpha = if (canNext) 1.0f else 0.35f
        }
    }

    private fun onCandidateSlotClicked(slotIndex: Int) {
        if (!::zhuyinEngine.isInitialized) return
        val idx = candidatePage * CANDIDATES_PER_PAGE + slotIndex
        if (idx !in currentCandidates.indices) return
        val chosen = currentCandidates[idx]
        val result = zhuyinEngine.selectCandidate(chosen)
        if (result.committedText.isNotEmpty()) {
            commitTextToActiveTarget(result.committedText)
        }
        refreshCandidates(resetPage = true)
        updateKeyboardModeUi()
    }

    private fun commitTextToActiveTarget(text: String) {
        if (text.isEmpty()) return
        if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
            val remaining = MAX_INPUT_LENGTH - webInputPreview.length
            if (remaining > 0) {
                val bounded = text.take(remaining)
                webInputPreview.append(bounded)
                listener.onWebTypeText(bounded)
            }
        } else {
            val remaining = MAX_INPUT_LENGTH - urlBuffer.length
            if (remaining > 0) {
                urlBuffer.append(text.take(remaining))
            }
        }
        updateUrlDisplay()
    }

    private fun flushPendingZhuyin() {
        if (!::zhuyinEngine.isInitialized) return
        val flushed = zhuyinEngine.flushTopCandidate()
        if (flushed.isNotEmpty()) {
            commitTextToActiveTarget(flushed)
        }
        refreshCandidates(resetPage = true)
        updateUrlDisplay()
    }

    private fun updateUrlDisplay() {
        if (!::tvUrlInput.isInitialized) return
        val composing = if (
            keyboardTarget == KeyboardTarget.URL_BAR &&
            ::zhuyinEngine.isInitialized &&
            zhuyinEngine.isComposing()
        ) {
            "[${zhuyinEngine.getComposingDisplay()}]"
        } else {
            ""
        }
        tvUrlInput.text = if (urlBuffer.isEmpty() && composing.isEmpty()) {
            "請輸入網址或搜尋關鍵字..."
        } else {
            "${urlBuffer}$composing"
        }
    }

    private fun updateKeyboardModeUi() {
        val modeTag = when (inputMode) {
            InputMode.ZHUYIN -> "注音"
            InputMode.ENGLISH -> "英文"
            InputMode.SYMBOLS -> "符號"
        }
        if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
            val composing = if (::zhuyinEngine.isInitialized && zhuyinEngine.isComposing()) {
                "[${zhuyinEngine.getComposingDisplay()}]"
            } else {
                ""
            }
            val preview = if (webInputPreview.isEmpty() && composing.isEmpty()) {
                "（請直接點按下方鍵盤輸入）"
            } else {
                "${webInputPreview}$composing"
            }
            tvKeyboardModeBanner?.text = "⌨ [$modeTag] 網頁搜尋欄：$preview"
        } else {
            tvKeyboardModeBanner?.text = "🌐 [$modeTag] 上方網址列（可輸入網址或中文關鍵字搜尋）"
        }
        updateUrlDisplay()
    }

    fun openWebKeyboard(currentFieldValue: String) {
        if (::zhuyinEngine.isInitialized) {
            zhuyinEngine.clearComposing()
            zhuyinEngine.syncContextFromText(currentFieldValue)
        }
        keyboardTarget = KeyboardTarget.WEB_INPUT
        webInputPreview.clear()
        webInputPreview.append(currentFieldValue.take(MAX_INPUT_LENGTH))
        refreshCandidates(resetPage = true)
        updateKeyboardModeUi()
        toggleKeyboard(true)
    }

    private fun switchInputMode(targetMode: InputMode) {
        if (inputMode == targetMode) return
        flushPendingZhuyin()
        inputMode = targetMode
        rebuildKeyRows()
        refreshCandidates(resetPage = true)
        updateKeyboardModeUi()
    }

    private fun handleKeyPress(key: String) {
        when (key) {
            "注音" -> {
                switchInputMode(InputMode.ZHUYIN)
                return
            }
            "EN 英文" -> {
                switchInputMode(InputMode.ENGLISH)
                return
            }
            "123 符號" -> {
                switchInputMode(InputMode.SYMBOLS)
                return
            }
            "Shift" -> {
                shiftEnabled = !shiftEnabled
                rebuildKeyRows()
                return
            }
            "關閉鍵盤" -> {
                flushPendingZhuyin()
                toggleKeyboard(false)
                keyboardTarget = KeyboardTarget.URL_BAR
                return
            }
            "送出 / 搜尋" -> {
                flushPendingZhuyin()
                toggleKeyboard(false)
                if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
                    keyboardTarget = KeyboardTarget.URL_BAR
                    listener.onWebSubmitEnter()
                } else {
                    listener.onNavigateUrl(urlBuffer.toString())
                }
                return
            }
            "清空" -> {
                if (zhuyinEngine.isComposing()) {
                    zhuyinEngine.clearComposing()
                } else {
                    zhuyinEngine.clearAll()
                    if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
                        webInputPreview.clear()
                        listener.onWebClearInput()
                    } else {
                        urlBuffer.clear()
                    }
                }
                refreshCandidates(resetPage = true)
                updateKeyboardModeUi()
                return
            }
            "⌫" -> {
                val res = zhuyinEngine.inputBackspace()
                if (!res.handledByIme) {
                    if (keyboardTarget == KeyboardTarget.WEB_INPUT) {
                        if (webInputPreview.isNotEmpty()) {
                            webInputPreview.deleteCharAt(webInputPreview.length - 1)
                        }
                        listener.onWebBackspace()
                    } else if (urlBuffer.isNotEmpty()) {
                        urlBuffer.deleteCharAt(urlBuffer.length - 1)
                    }
                }
                refreshCandidates(resetPage = true)
                updateKeyboardModeUi()
                return
            }
            "一聲 / 空格", "空格" -> {
                if (inputMode == InputMode.ZHUYIN) {
                    val res = zhuyinEngine.inputSpace()
                    if (res.committedText.isNotEmpty()) {
                        commitTextToActiveTarget(res.committedText)
                    }
                    refreshCandidates(resetPage = true)
                    updateKeyboardModeUi()
                } else {
                    zhuyinEngine.clearAll()
                    commitTextToActiveTarget(" ")
                    updateKeyboardModeUi()
                }
                return
            }
        }

        // Zhuyin phonetic / tone input
        if (inputMode == InputMode.ZHUYIN && key.length == 1 && ZhuyinImeEngine.isZhuyinKey(key[0])) {
            val res = zhuyinEngine.inputZhuyinChar(key[0])
            if (res.committedText.isNotEmpty()) {
                commitTextToActiveTarget(res.committedText)
            }
            refreshCandidates(resetPage = true)
            updateKeyboardModeUi()
            return
        }

        // Punctuation, English letters, numbers, or URL shortcuts
        if (zhuyinEngine.isComposing()) {
            flushPendingZhuyin()
        }
        val out = if (inputMode == InputMode.ENGLISH && shiftEnabled && key.length == 1 && key[0] in 'a'..'z') {
            key.uppercase(Locale.US)
        } else {
            key
        }
        zhuyinEngine.syncContextFromText("")
        commitTextToActiveTarget(out)
        refreshCandidates(resetPage = true)
        updateKeyboardModeUi()
    }

    private fun toggleKeyboard(show: Boolean) {
        if (!::layoutKeyboard.isInitialized || !::layoutTherapy.isInitialized) return
        keyboardVisible = show
        layoutKeyboard.visibility = if (show) View.VISIBLE else View.GONE
        layoutTherapy.visibility = if (show) View.GONE else View.VISIBLE
    }

    fun setCurrentUrl(url: String, force: Boolean = false) {
        if (!force && keyboardVisible && keyboardTarget == KeyboardTarget.URL_BAR) return
        urlBuffer.clear()
        urlBuffer.append(url.take(MAX_INPUT_LENGTH))
        updateUrlDisplay()
    }

    fun updateSessionSeconds(totalSeconds: Int) {
        if (!::tvSessionTime.isInitialized) return
        val safeSeconds = totalSeconds.coerceAtLeast(0)
        val h = safeSeconds / 3600
        val m = (safeSeconds % 3600) / 60
        val s = safeSeconds % 60
        tvSessionTime.text = if (h > 0) {
            String.format(Locale.US, "本次訓練：%dh %02dm", h, m)
        } else {
            String.format(Locale.US, "本次訓練：%02d:%02d", m, s)
        }
    }

    fun injectPointer(action: Int, normX: Float, normY: Float) {
        if (!normX.isFinite() || !normY.isFinite()) return
        var x = (normX.coerceIn(0f, 1f)) * WIDTH
        var y = (normY.coerceIn(0f, 1f)) * HEIGHT
        val now = SystemClock.uptimeMillis()

        val androidAction = when (action) {
            0 -> {
                pointerDownTime = now
                pointerDownX = x
                pointerDownY = y
                MotionEvent.ACTION_DOWN
            }
            1 -> MotionEvent.ACTION_MOVE
            2 -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_HOVER_MOVE
        }

        // Stabilize VR trigger pull/release jitter on keyboard & candidate buttons so slight
        // controller tremor does not drift outside a button and cancel the click.
        if (keyboardVisible && (androidAction == MotionEvent.ACTION_MOVE || androidAction == MotionEvent.ACTION_UP)) {
            val dx = x - pointerDownX
            val dy = y - pointerDownY
            if (dx * dx + dy * dy <= VR_KEYBOARD_TAP_SLOP_PX * VR_KEYBOARD_TAP_SLOP_PX) {
                x = pointerDownX
                y = pointerDownY
            }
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
