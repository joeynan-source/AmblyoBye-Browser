package com.amblyobye.browser

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar

class VrBrowserPresentation(
    context: Context,
    display: Display,
    private val initialUrl: String,
    private var desktopMode: Boolean,
    private var renderWidth: Int = DEFAULT_WIDTH,
    private var renderHeight: Int = DEFAULT_HEIGHT,
    private val onUrlChanged: (String) -> Unit,
    private val onEditableFieldFocused: (String) -> Unit
) : Presentation(context, display) {

    lateinit var webView: WebView
        private set
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var progressBar: ProgressBar

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var pointerDownTime: Long = 0L

    companion object {
        const val DEFAULT_WIDTH = 1920
        const val DEFAULT_HEIGHT = 1080
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Quest 3) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        setContentView(R.layout.presentation_browser)

        webView = findViewById(R.id.vrWebView)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        progressBar = findViewById(R.id.pageProgressBar)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = if (desktopMode) DESKTOP_UA else MOBILE_UA
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    return false
                }
                // Block intent:// or custom schemes so links stay inside the VR browser
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                progressBar.visibility = View.VISIBLE
                if (!url.isNullOrBlank()) {
                    onUrlChanged(url)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progressBar.visibility = View.GONE
                if (!url.isNullOrBlank()) {
                    onUrlChanged(url)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                webView.visibility = View.INVISIBLE
            }

            override fun onHideCustomView() {
                customView?.let { fullscreenContainer.removeView(it) }
                customView = null
                fullscreenContainer.visibility = View.GONE
                webView.visibility = View.VISIBLE
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
            }
        }

        webView.loadUrl(initialUrl)
    }

    fun loadUrlOrSearch(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val url = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.youtube.com/results?search_query=${android.net.Uri.encode(trimmed)}"
        }
        webView.loadUrl(url)
    }

    fun setDesktopMode(enabled: Boolean) {
        desktopMode = enabled
        webView.settings.userAgentString = if (enabled) DESKTOP_UA else MOBILE_UA
        webView.reload()
    }

    fun goBack() {
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
            return
        }
        if (webView.canGoBack()) webView.goBack()
    }

    fun goForward() {
        if (webView.canGoForward()) webView.goForward()
    }

    fun reload() {
        webView.reload()
    }

    fun getCurrentUrl(): String {
        return if (::webView.isInitialized) {
            webView.url?.takeIf { it.isNotBlank() } ?: initialUrl
        } else {
            initialUrl
        }
    }

    fun injectPointer(action: Int, normX: Float, normY: Float) {
        val x = (normX.coerceIn(0f, 1f)) * renderWidth
        val y = (normY.coerceIn(0f, 1f)) * renderHeight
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

        // After tapping inside the webpage, check if a text input / search box gained focus
        if (androidAction == MotionEvent.ACTION_UP && customView == null) {
            webView.postDelayed({ checkFocusedEditableElement() }, 180L)
        }
    }

    private fun checkFocusedEditableElement() {
        val js = """
            (function() {
                var el = document.activeElement;
                while (el && el.shadowRoot && el.shadowRoot.activeElement) {
                    el = el.shadowRoot.activeElement;
                }
                if (!el) return "__NONE__";
                var tag = (el.tagName || '').toUpperCase();
                var type = (el.type || '').toLowerCase();
                var isInput = (tag === 'INPUT' && ['button','submit','checkbox','radio','file','range','hidden'].indexOf(type) === -1);
                if (isInput || tag === 'TEXTAREA') {
                    return el.value || "";
                }
                if (el.isContentEditable) {
                    return el.innerText || "";
                }
                return "__NONE__";
            })();
        """.trimIndent()
        webView.evaluateJavascript(js) { raw ->
            if (raw == null || raw == "null" || raw == "\"__NONE__\"") return@evaluateJavascript
            val unquoted = try {
                org.json.JSONTokener(raw).nextValue()?.toString() ?: ""
            } catch (_: Exception) {
                raw.trim('"')
            }
            if (unquoted != "__NONE__") {
                onEditableFieldFocused(unquoted)
            }
        }
    }

    fun typeTextIntoWeb(text: String) {
        val escaped = org.json.JSONObject.quote(text)
        val js = """
            (function(ch) {
                var el = document.activeElement;
                while (el && el.shadowRoot && el.shadowRoot.activeElement) {
                    el = el.shadowRoot.activeElement;
                }
                if (!el) return;
                var tag = (el.tagName || '').toUpperCase();
                if (tag === 'INPUT' || tag === 'TEXTAREA') {
                    var proto = tag === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                    var setter = desc ? desc.set : null;
                    var cur = el.value || '';
                    var start = (typeof el.selectionStart === 'number') ? el.selectionStart : cur.length;
                    var end = (typeof el.selectionEnd === 'number') ? el.selectionEnd : cur.length;
                    var nextVal = cur.slice(0, start) + ch + cur.slice(end);
                    if (setter) setter.call(el, nextVal); else el.value = nextVal;
                    try { el.setSelectionRange(start + ch.length, start + ch.length); } catch(e) {}
                    try {
                        el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: ch }));
                    } catch(e) {
                        el.dispatchEvent(new Event('input', { bubbles: true }));
                    }
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                } else if (el.isContentEditable) {
                    document.execCommand('insertText', false, ch);
                }
            })($escaped);
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun backspaceInWeb() {
        val js = """
            (function() {
                var el = document.activeElement;
                while (el && el.shadowRoot && el.shadowRoot.activeElement) {
                    el = el.shadowRoot.activeElement;
                }
                if (!el) return;
                var tag = (el.tagName || '').toUpperCase();
                if (tag === 'INPUT' || tag === 'TEXTAREA') {
                    var proto = tag === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                    var setter = desc ? desc.set : null;
                    var cur = el.value || '';
                    var start = (typeof el.selectionStart === 'number') ? el.selectionStart : cur.length;
                    var end = (typeof el.selectionEnd === 'number') ? el.selectionEnd : cur.length;
                    var nextVal, nextPos;
                    if (start !== end) {
                        nextVal = cur.slice(0, start) + cur.slice(end);
                        nextPos = start;
                    } else if (start > 0) {
                        nextVal = cur.slice(0, start - 1) + cur.slice(end);
                        nextPos = start - 1;
                    } else {
                        return;
                    }
                    if (setter) setter.call(el, nextVal); else el.value = nextVal;
                    try { el.setSelectionRange(nextPos, nextPos); } catch(e) {}
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                } else if (el.isContentEditable) {
                    document.execCommand('delete', false);
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun clearWebInput() {
        val js = """
            (function() {
                var el = document.activeElement;
                while (el && el.shadowRoot && el.shadowRoot.activeElement) {
                    el = el.shadowRoot.activeElement;
                }
                if (!el) return;
                var tag = (el.tagName || '').toUpperCase();
                if (tag === 'INPUT' || tag === 'TEXTAREA') {
                    var proto = tag === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                    var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                    var setter = desc ? desc.set : null;
                    if (setter) setter.call(el, ''); else el.value = '';
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                } else if (el.isContentEditable) {
                    el.innerText = '';
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun submitWebEnter() {
        val js = """
            (function() {
                var el = document.activeElement;
                while (el && el.shadowRoot && el.shadowRoot.activeElement) {
                    el = el.shadowRoot.activeElement;
                }
                if (!el) return;
                var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
                el.dispatchEvent(new KeyboardEvent('keydown', opts));
                el.dispatchEvent(new KeyboardEvent('keypress', opts));
                el.dispatchEvent(new KeyboardEvent('keyup', opts));
                var form = el.closest ? el.closest('form') : el.form;
                if (form) {
                    if (form.requestSubmit) {
                        try { form.requestSubmit(); } catch(e) { form.submit(); }
                    } else {
                        form.submit();
                    }
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun injectScroll(deltaX: Float, deltaY: Float) {
        if (customView != null) return
        val scale = renderWidth / DEFAULT_WIDTH.toFloat()
        val scrollStepX = (-deltaX * 45f * scale).toInt()
        val scrollStepY = (-deltaY * 65f * scale).toInt()
        if (scrollStepX != 0 || scrollStepY != 0) {
            webView.scrollBy(scrollStepX, scrollStepY)
        }
    }

    fun destroyWebView() {
        webView.stopLoading()
        webView.onPause()
        webView.destroy()
    }
}
