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
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

class VrBrowserPresentation(
    context: Context,
    display: Display,
    private val displayWidth: Int,
    private val displayHeight: Int,
    private val initialUrl: String,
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
    private var pointerDownX: Float = 0f
    private var pointerDownY: Float = 0f
    private var lastPointerX: Float = displayWidth * 0.5f
    private var lastPointerY: Float = displayHeight * 0.5f
    private var isDestroyed: Boolean = false
    private var pendingFocusCheck: Runnable? = null

    companion object {
        private const val VR_WEB_TAP_SLOP_PX = 56f
        // Desktop Firefox UA suppresses Chromium WebView's Sec-CH-UA "Android WebView" hint
        // without mid-login UA switching (which broke Google OAuth redirects on first attempt).
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:134.0) Gecko/20100101 Firefox/134.0"

        private const val JS_FIND_ACTIVE_ELEMENT = """
            var el = document.activeElement;
            while (el && el.shadowRoot && el.shadowRoot.activeElement) {
                el = el.shadowRoot.activeElement;
            }
        """

        private const val JS_RESOLVE_EDITABLE_ELEMENT = """
            var el = document.activeElement;
            while (el && el.shadowRoot && el.shadowRoot.activeElement) {
                el = el.shadowRoot.activeElement;
            }
            if (!el || el === document.body || el === document.documentElement) {
                if (window.__abLastFocusedEl && window.__abLastFocusedEl.isConnected) {
                    el = window.__abLastFocusedEl;
                    try { el.focus(); } catch(e) {}
                }
            }
        """

        private fun isAllowedScheme(url: String): Boolean {
            return url.startsWith("https://", ignoreCase = true) ||
                url.startsWith("http://", ignoreCase = true)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        setContentView(R.layout.presentation_browser)

        webView = findViewById(R.id.vrWebView)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        progressBar = findViewById(R.id.pageProgressBar)

        webView.setBackgroundColor(0xFF0A0D14.toInt())

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            textZoom = 115
            builtInZoomControls = false
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            safeBrowsingEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = DESKTOP_UA
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(this, emptySet())
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                return !isAllowedScheme(url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (isDestroyed) return
                progressBar.visibility = View.VISIBLE
                if (!url.isNullOrBlank() && isAllowedScheme(url)) {
                    onUrlChanged(url)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (isDestroyed) return
                progressBar.visibility = View.GONE
                if (!url.isNullOrBlank() && isAllowedScheme(url)) {
                    onUrlChanged(url)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (isDestroyed) return
                if (!url.isNullOrBlank() && isAllowedScheme(url)) {
                    onUrlChanged(url)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (isDestroyed) return
                progressBar.progress = newProgress.coerceIn(0, 100)
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val allowed = request.resources.filter {
                    it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                }
                if (allowed.isNotEmpty()) {
                    request.grant(allowed.toTypedArray())
                } else {
                    request.deny()
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (isDestroyed || view == null) {
                    callback?.onCustomViewHidden()
                    return
                }
                if (customView != null) {
                    // Clean up any stale custom view instead of rejecting the new fullscreen request
                    customView?.let { fullscreenContainer.removeView(it) }
                    customViewCallback?.onCustomViewHidden()
                    customView = null
                    customViewCallback = null
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.removeAllViews()
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                fullscreenContainer.visibility = View.VISIBLE
                fullscreenContainer.bringToFront()
                fullscreenContainer.requestLayout()
            }

            override fun onHideCustomView() {
                customView?.let { fullscreenContainer.removeView(it) }
                customView = null
                fullscreenContainer.visibility = View.GONE
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
            }
        }

        webView.loadUrl(TherapySettings.sanitizeUrl(initialUrl))
    }

    fun getCurrentUrl(): String {
        if (isDestroyed || !::webView.isInitialized) return TherapySettings.sanitizeUrl(initialUrl)
        return webView.url ?: TherapySettings.sanitizeUrl(initialUrl)
    }

    fun loadUrlOrSearch(raw: String) {
        if (isDestroyed || !::webView.isInitialized) return
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val lower = trimmed.lowercase()
        val hasDangerousScheme = lower.startsWith("javascript:") ||
            lower.startsWith("file:") ||
            lower.startsWith("content:") ||
            lower.startsWith("data:")
        val url = when {
            hasDangerousScheme -> "https://www.youtube.com/results?search_query=${android.net.Uri.encode(trimmed)}"
            isAllowedScheme(trimmed) -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.youtube.com/results?search_query=${android.net.Uri.encode(trimmed)}"
        }
        webView.loadUrl(url)
    }

    fun goBack() {
        if (isDestroyed || !::webView.isInitialized) return
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
            return
        }
        if (webView.canGoBack()) webView.goBack()
    }

    fun goForward() {
        if (isDestroyed || !::webView.isInitialized) return
        if (webView.canGoForward()) webView.goForward()
    }

    fun reload() {
        if (isDestroyed || !::webView.isInitialized) return
        webView.reload()
    }

    private fun dispatchSyntheticTapPx(x: Float, y: Float) {
        if (isDestroyed) return
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        val up = MotionEvent.obtain(downTime, downTime + 20L, MotionEvent.ACTION_UP, x, y, 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        window?.decorView?.dispatchTouchEvent(down)
        window?.decorView?.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    fun toggleVideoFullscreen() {
        if (isDestroyed || !::webView.isInitialized) return
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
            return
        }
        webView.requestFocus()
        // Inject a temporary transparent button at (0,0) and tap it with a real MotionEvent.
        // This grants Chromium a real trusted user gesture WITHOUT ever touching the <video>
        // element (so playing video is never paused).
        val armJs = """
            (function() {
                if (document.fullscreenElement || document.webkitFullscreenElement) {
                    if (document.exitFullscreen) document.exitFullscreen();
                    else if (document.webkitExitFullscreen) document.webkitExitFullscreen();
                    return "EXITED";
                }
                var old = document.getElementById('__ab_fs_trigger');
                if (old) old.remove();
                var trigger = document.createElement('button');
                trigger.id = '__ab_fs_trigger';
                trigger.type = 'button';
                trigger.setAttribute('aria-hidden', 'true');
                trigger.style.cssText = 'position:fixed;left:0;top:0;width:64px;height:64px;opacity:0;border:0;margin:0;padding:0;z-index:2147483647;background:transparent;';
                var runFs = function(e) {
                    if (e) { e.stopPropagation(); e.preventDefault(); }
                    trigger.remove();
                    var videos = Array.prototype.slice.call(document.querySelectorAll('video'));
                    var bestVideo = null;
                    var bestScore = -1;
                    for (var i = 0; i < videos.length; i++) {
                        var v = videos[i];
                        var r = v.getBoundingClientRect();
                        if (!r || r.width < 100 || r.height < 60) continue;
                        var score = (r.width * r.height) + (v.paused ? 0 : 10000000);
                        if (score > bestScore) { bestScore = score; bestVideo = v; }
                    }
                    var player = bestVideo
                        ? (bestVideo.closest('#movie_player, .html5-video-player, .bpx-player-video-area, .video-js') || bestVideo)
                        : null;
                    if (player) {
                        var btn = player.querySelector(
                            '.ytp-fullscreen-button, .bpx-player-ctrl-full, .vjs-fullscreen-control, button[aria-label*="全螢幕"], button[aria-label*="Full screen"]'
                        );
                        if (btn) {
                            var br = btn.getBoundingClientRect();
                            if (br && br.width > 0 && br.height > 0) {
                                btn.click();
                                if (document.fullscreenElement || document.webkitFullscreenElement) return;
                            }
                        }
                        try {
                            if (player.requestFullscreen) { player.requestFullscreen(); return; }
                            if (player.webkitRequestFullscreen) { player.webkitRequestFullscreen(); return; }
                        } catch(_) {}
                        if (bestVideo && bestVideo.webkitEnterFullscreen) {
                            try { bestVideo.webkitEnterFullscreen(); return; } catch(_) {}
                        }
                    }
                    var fallbackBtn = document.querySelector(
                        '.ytp-fullscreen-button, .bpx-player-ctrl-full, .vjs-fullscreen-control'
                    );
                    if (fallbackBtn) fallbackBtn.click();
                };
                trigger.addEventListener('click', runFs, true);
                document.documentElement.appendChild(trigger);
                // Force synchronous layout so immediate synthetic MotionEvent hit-tests trigger reliably
                trigger.getBoundingClientRect();
                setTimeout(function() { if (trigger.isConnected) trigger.remove(); }, 1500);
                return "ARMED";
            })();
        """.trimIndent()

        webView.evaluateJavascript(armJs) { raw ->
            if (isDestroyed || !::webView.isInitialized || customView != null) return@evaluateJavascript
            if (raw?.trim('"') == "ARMED") {
                dispatchSyntheticTapPx(48f, 48f)
            }
        }
    }

    fun pauseWebView() {
        if (isDestroyed || !::webView.isInitialized) return
        CookieManager.getInstance().flush()
        webView.onPause()
    }

    fun resumeWebView() {
        if (isDestroyed || !::webView.isInitialized) return
        webView.onResume()
    }

    fun injectPointer(action: Int, normX: Float, normY: Float) {
        if (isDestroyed || !normX.isFinite() || !normY.isFinite()) return
        val clampedX = normX.coerceIn(0f, 1f)
        val clampedY = normY.coerceIn(0f, 1f)
        var x = clampedX * displayWidth
        var y = clampedY * displayHeight
        val now = SystemClock.uptimeMillis()

        val androidAction = when (action) {
            0 -> {
                pointerDownTime = now
                pointerDownX = x
                pointerDownY = y
                if (::webView.isInitialized && customView == null && !webView.hasFocus()) {
                    webView.requestFocus()
                }
                MotionEvent.ACTION_DOWN
            }
            1 -> MotionEvent.ACTION_MOVE
            2 -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_HOVER_MOVE
        }

        // Stabilize small VR trigger jitter so clicks on small player buttons (e.g. YouTube fullscreen)
        // are not cancelled as micro-drags, while intentional drags still move freely.
        if (androidAction == MotionEvent.ACTION_MOVE || androidAction == MotionEvent.ACTION_UP) {
            val dx = x - pointerDownX
            val dy = y - pointerDownY
            if (dx * dx + dy * dy <= VR_WEB_TAP_SLOP_PX * VR_WEB_TAP_SLOP_PX) {
                x = pointerDownX
                y = pointerDownY
            }
        }

        lastPointerX = x
        lastPointerY = y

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

        // After tapping inside the webpage, check if the tap landed on a focused editable field
        if (androidAction == MotionEvent.ACTION_UP && customView == null && ::webView.isInitialized) {
            pendingFocusCheck?.let { webView.removeCallbacks(it) }
            val checkRunnable = Runnable {
                checkFocusedEditableElement(clampedX, clampedY)
            }
            pendingFocusCheck = checkRunnable
            webView.postDelayed(checkRunnable, 180L)
        }
    }

    private fun checkFocusedEditableElement(normX: Float, normY: Float) {
        if (isDestroyed || !::webView.isInitialized) return
        val js = """
            (function(nx, ny) {
                $JS_FIND_ACTIVE_ELEMENT
                if (!el) {
                    window.__abLastFocusedEl = null;
                    return "__NONE__";
                }
                var tag = (el.tagName || '').toUpperCase();
                var type = (el.type || '').toLowerCase();
                var isInput = (tag === 'INPUT' && ['button','submit','checkbox','radio','file','range','hidden'].indexOf(type) === -1);
                var isEditable = isInput || tag === 'TEXTAREA' || el.isContentEditable;
                if (!isEditable) {
                    window.__abLastFocusedEl = null;
                    return "__NONE__";
                }

                // Accept if focus just moved to this editable element, or if the tap landed on/near it or its form
                var newlyFocused = (el !== window.__abLastFocusedEl);
                var hitTarget = newlyFocused;
                if (!hitTarget && window.innerWidth > 0 && window.innerHeight > 0) {
                    var cx = nx * window.innerWidth;
                    var cy = ny * window.innerHeight;
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                    if (rect && rect.width > 0 && rect.height > 0) {
                        var pad = 80;
                        if (cx >= rect.left - pad && cx <= rect.right + pad && cy >= rect.top - pad && cy <= rect.bottom + pad) {
                            hitTarget = true;
                        }
                    }
                    if (!hitTarget && document.elementFromPoint) {
                        var hit = document.elementFromPoint(cx, cy);
                        if (hit) {
                            var elForm = el.closest ? el.closest('form') : el.form;
                            var hitForm = hit.closest ? hit.closest('form') : hit.form;
                            if (hit === el || (el.contains && el.contains(hit)) || (hit.contains && hit.contains(el)) || (elForm && hitForm && elForm === hitForm)) {
                                hitTarget = true;
                            }
                        }
                    }
                }
                if (!hitTarget) {
                    return "__NONE__";
                }
                window.__abLastFocusedEl = el;
                if (isInput || tag === 'TEXTAREA') {
                    return el.value || "";
                }
                return el.innerText || "";
            })($normX, $normY);
        """.trimIndent()
        webView.evaluateJavascript(js) { raw ->
            if (isDestroyed || raw == null || raw == "null" || raw == "\"__NONE__\"") return@evaluateJavascript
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
        if (isDestroyed || !::webView.isInitialized) return
        val escaped = org.json.JSONObject.quote(text)
        val js = """
            (function(ch) {
                $JS_RESOLVE_EDITABLE_ELEMENT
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
        if (isDestroyed || !::webView.isInitialized) return
        val js = """
            (function() {
                $JS_RESOLVE_EDITABLE_ELEMENT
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
        if (isDestroyed || !::webView.isInitialized) return
        val js = """
            (function() {
                $JS_RESOLVE_EDITABLE_ELEMENT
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
        if (isDestroyed || !::webView.isInitialized) return
        val js = """
            (function() {
                $JS_RESOLVE_EDITABLE_ELEMENT
                if (!el) return;
                var startHref = location.href;
                var makeEvt = function(type) {
                    var e = new KeyboardEvent(type, {
                        key: 'Enter',
                        code: 'Enter',
                        keyCode: 13,
                        which: 13,
                        charCode: 13,
                        bubbles: true,
                        cancelable: true
                    });
                    try { Object.defineProperty(e, 'keyCode', { get: function() { return 13; } }); } catch(_) {}
                    try { Object.defineProperty(e, 'which', { get: function() { return 13; } }); } catch(_) {}
                    return e;
                };
                var notCanceled = el.dispatchEvent(makeEvt('keydown'));
                el.dispatchEvent(makeEvt('keypress'));
                el.dispatchEvent(makeEvt('keyup'));

                if (notCanceled && location.href === startHref) {
                    var form = el.closest ? el.closest('form') : el.form;
                    if (form) {
                        var submitBtn = form.querySelector(
                            'input[type="submit"][name="btnK"], button[type="submit"][aria-label*="搜尋"], button[type="submit"][aria-label*="Search"], button[type="submit"], input[type="submit"]'
                        );
                        if (submitBtn && form.requestSubmit) {
                            try { form.requestSubmit(submitBtn); } catch(e) { form.submit(); }
                        } else {
                            form.submit();
                        }
                    }
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun injectScroll(deltaX: Float, deltaY: Float) {
        if (isDestroyed || customView != null || !::webView.isInitialized) return
        if (!deltaX.isFinite() || !deltaY.isFinite()) return
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_MOUSE
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                x = lastPointerX
                y = lastPointerY
                setAxisValue(MotionEvent.AXIS_HSCROLL, deltaX * 1.2f)
                setAxisValue(MotionEvent.AXIS_VSCROLL, deltaY * 1.4f)
            }
        )
        val event = MotionEvent.obtain(
            now,
            now,
            MotionEvent.ACTION_SCROLL,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_MOUSE,
            0
        )
        window?.decorView?.dispatchGenericMotionEvent(event)
        event.recycle()
    }

    fun destroyWebView() {
        if (isDestroyed) return
        isDestroyed = true
        if (::webView.isInitialized) {
            pendingFocusCheck?.let { webView.removeCallbacks(it) }
            pendingFocusCheck = null
            customView?.let { fullscreenContainer.removeView(it) }
            customView = null
            customViewCallback?.onCustomViewHidden()
            customViewCallback = null
            webView.stopLoading()
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            webView.onPause()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
    }
}
