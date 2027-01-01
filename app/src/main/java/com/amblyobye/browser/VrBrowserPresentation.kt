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
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
        // Desktop Firefox UA suppresses Chromium WebView's Sec-CH-UA "Android WebView" hint
        // so accounts.google.com allows sign-in reliably.
        private const val GOOGLE_AUTH_UA =
            "Mozilla/5.0 (X11; Linux x86_64; rv:128.0) Gecko/20100101 Firefox/128.0"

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

        private fun isGoogleAuthUrl(uri: android.net.Uri?): Boolean {
            val host = uri?.host?.lowercase() ?: return false
            if (host == "accounts.google.com" ||
                host == "accounts.youtube.com" ||
                host.endsWith(".accounts.google.com")
            ) {
                return true
            }
            val path = uri.path?.lowercase().orEmpty()
            return (host == "youtube.com" || host.endsWith(".youtube.com")) &&
                path.startsWith("/signin")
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
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                if (!isAllowedScheme(url)) return true

                if (request.isForMainFrame) {
                    val targetUri = request.url
                    val currentUri = runCatching { android.net.Uri.parse(webView.url ?: "") }.getOrNull()
                    val targetIsAuth = isGoogleAuthUrl(targetUri)
                    val currentIsAuth = isGoogleAuthUrl(currentUri)

                    if (targetIsAuth && !currentIsAuth && webView.settings.userAgentString != GOOGLE_AUTH_UA) {
                        webView.settings.userAgentString = GOOGLE_AUTH_UA
                        view?.loadUrl(url)
                        return true
                    }
                    if (!targetIsAuth && currentIsAuth && webView.settings.userAgentString != DESKTOP_UA) {
                        webView.settings.userAgentString = DESKTOP_UA
                        view?.loadUrl(url)
                        return true
                    }
                }
                return false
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

    private fun dispatchSyntheticTap(normX: Float, normY: Float) {
        if (isDestroyed) return
        val x = normX.coerceIn(0f, 1f) * displayWidth
        val y = normY.coerceIn(0f, 1f) * displayHeight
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
        // Element.requestFullscreen() requires a real trusted user gesture inside WebView.
        // Locate the player's fullscreen button (or video center), dispatch a real MotionEvent tap
        // to grant Chromium user activation, then verify/trigger fullscreen if needed.
        val locateJs = """
            (function() {
                if (document.fullscreenElement || document.webkitFullscreenElement) {
                    if (document.exitFullscreen) document.exitFullscreen();
                    else if (document.webkitExitFullscreen) document.webkitExitFullscreen();
                    return "EXITED";
                }
                var w = window.innerWidth || 1;
                var h = window.innerHeight || 1;
                var btn = document.querySelector(
                    '.ytp-fullscreen-button, .bpx-player-ctrl-full, .vjs-fullscreen-control, button[aria-label*="全螢幕"], button[aria-label*="Full screen"], button[title*="全螢幕"], button[title*="Full screen"]'
                );
                if (btn) {
                    var r = btn.getBoundingClientRect();
                    if (r && r.width > 0 && r.height > 0 && r.right > 0 && r.bottom > 0 && r.left < w && r.top < h) {
                        return ((r.left + r.width * 0.5) / w) + "," + ((r.top + r.height * 0.5) / h) + ",BTN";
                    }
                }
                var video = document.querySelector('video');
                if (video) {
                    var vr = video.getBoundingClientRect();
                    if (vr && vr.width > 0 && vr.height > 0) {
                        return ((vr.left + vr.width * 0.5) / w) + "," + ((vr.top + vr.height * 0.5) / h) + ",VID";
                    }
                }
                return "NONE";
            })();
        """.trimIndent()

        webView.evaluateJavascript(locateJs) { raw ->
            if (isDestroyed || !::webView.isInitialized || customView != null) return@evaluateJavascript
            val cleaned = raw?.trim('"').orEmpty()
            if (cleaned == "EXITED" || cleaned == "NONE" || cleaned.isEmpty()) return@evaluateJavascript
            val parts = cleaned.split(",")
            val nx = parts.getOrNull(0)?.toFloatOrNull() ?: return@evaluateJavascript
            val ny = parts.getOrNull(1)?.toFloatOrNull() ?: return@evaluateJavascript
            if (!nx.isFinite() || !ny.isFinite()) return@evaluateJavascript

            // Real trusted touch grants Chromium user activation AND clicks the fullscreen button directly
            dispatchSyntheticTap(nx, ny)

            // Fallback: if the tap only woke hidden controls or hit video center, trigger requestFullscreen
            // now that Chromium has an active trusted user gesture.
            webView.postDelayed({
                if (isDestroyed || !::webView.isInitialized || customView != null) return@postDelayed
                val fallbackJs = """
                    (function() {
                        if (document.fullscreenElement || document.webkitFullscreenElement) return;
                        var btn = document.querySelector(
                            '.ytp-fullscreen-button, .bpx-player-ctrl-full, .vjs-fullscreen-control, button[aria-label*="全螢幕"], button[aria-label*="Full screen"]'
                        );
                        if (btn) { btn.click(); return; }
                        var video = document.querySelector('video');
                        if (video) {
                            var target = video.closest('#movie_player, .html5-video-player, .bpx-player-video-area') || video;
                            if (target.requestFullscreen) target.requestFullscreen();
                            else if (target.webkitRequestFullscreen) target.webkitRequestFullscreen();
                            else if (video.webkitEnterFullscreen) video.webkitEnterFullscreen();
                        }
                    })();
                """.trimIndent()
                webView.evaluateJavascript(fallbackJs, null)
            }, 90L)
        }
    }

    fun pauseWebView() {
        if (isDestroyed || !::webView.isInitialized) return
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
