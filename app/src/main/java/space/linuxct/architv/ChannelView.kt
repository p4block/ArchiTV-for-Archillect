package space.linuxct.architv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.annotation.MainThread
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

internal enum class ChannelState { LOADING, LIVE, UNAVAILABLE, WEBVIEW_UNAVAILABLE }

@SuppressLint("ViewConstructor") // Created in code by the player and the screensaver, never from XML.
internal class ChannelView(
    context: Context,
    private val soundtrack: Boolean,
    private val onPostIndex: (String) -> Unit = {},
    private val onState: (ChannelState) -> Unit,
) : FrameLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private val lastPostIndex = java.util.concurrent.atomic.AtomicReference("")
    private var renderer: WebView? = null
    private var started = false
    private var closed = false
    private var state: ChannelState? = null
    private var documentStartScript = false
    private var hasStatusMessages = false
    private var document = 0
    private var committed = false
    private var probePending = false
    private var lastRevision = 0
    private val timeout = Runnable { renderer?.let { fail(it) } }
    private val poll = object : Runnable {
        override fun run() {
            if (renderer == null) return
            if (!probePending) probe()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = if (soundtrack) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = soundtrack && super.dispatchTouchEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean = soundtrack && super.dispatchGenericMotionEvent(event)

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = false

    @MainThread
    fun pause() {
        if (closed) return
        renderer?.let { it.onPause() }
    }

    @MainThread
    fun resume() {
        if (closed) return
        renderer?.let { it.onResume() }
    }

    @MainThread
    fun setAudioMuted(muted: Boolean) {
        if (closed) return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            renderer?.let { WebViewCompat.setAudioMuted(it, muted) }
        }
    }

    @MainThread
    fun start() {
        if (closed || started) return
        started = true
        handler.post {
            if (!closed) {
                publish(ChannelState.LOADING)
                if (!closed) startRenderer()
            }
        }
    }

    @MainThread
    fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacksAndMessages(null)
        renderer?.let(::dispose)
    }

    @SuppressLint("SetJavaScriptEnabled") // The official Socket.IO player requires JavaScript.
    private fun startRenderer() {
        val view = try {
            WebView(context)
        } catch (_: RuntimeException) {
            // Some devices have no usable WebView provider.
            publish(ChannelState.WEBVIEW_UNAVAILABLE)
            return
        }
        renderer = view
        view.setBackgroundColor(Color.BLACK)
        view.isFocusable = soundtrack
        view.isFocusableInTouchMode = soundtrack
        view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = soundtrack
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            mediaPlaybackRequiresUserGesture = !soundtrack
            javaScriptCanOpenWindowsAutomatically = false
            // Explicitly deny new windows (there is no WebChromeClient to create one).
            setSupportMultipleWindows(true)
        }
        if (!soundtrack && WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            WebViewCompat.setAudioMuted(view, true)
        }
        hasStatusMessages = if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(view, STATUS_OBJECT, setOf(CHANNEL_ORIGIN)) {
                    sourceView, message, origin, mainFrame, _ ->
                if (sourceView === renderer && mainFrame && origin.toString() == CHANNEL_ORIGIN &&
                    committed && message.type == WebMessageCompat.TYPE_STRING
                ) {
                    val data = message.data ?: return@addWebMessageListener
                    if (data.startsWith(POST_INDEX_PREFIX)) {
                        val index = data.removePrefix(POST_INDEX_PREFIX)
                        if (index.matches(Regex("\\d+")) && index != lastPostIndex.get()) {
                            lastPostIndex.set(index)
                            handler.post { onPostIndex(index) }
                        }
                    } else {
                        data.toIntOrNull()?.let(::recordRevision)
                    }
                }
            }
            true
        } else {
            false
        }
        documentStartScript = if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, INSTALL_MONITOR, setOf(CHANNEL_ORIGIN))
            true
        } else {
            false
        }
        view.webViewClient = PlayerClient()
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scheduleTimeout(START_TIMEOUT_MS)
        view.loadUrl(CHANNEL_URL)
    }

    private fun probe() {
        val view = renderer ?: return
        val currentDocument = document
        probePending = true
        view.evaluateJavascript(READ_REVISION) { result ->
            if (renderer !== view || document != currentDocument) return@evaluateJavascript
            probePending = false
            result?.toIntOrNull()?.let(::recordRevision)
            // Poll post index from the DOM when WebMessageListener is unavailable
            if (!hasStatusMessages && committed) {
                view.evaluateJavascript("document.getElementById('gifid')?.textContent?.trim() || ''") {
                    if (renderer === view && document == currentDocument) {
                        val index = result?.trim('"', '#')?.takeIf { it.matches(Regex("\\d+")) } ?: ""
                        if (index.isNotEmpty() && index != lastPostIndex.get()) {
                            lastPostIndex.set(index)
                            handler.post { onPostIndex(index) }
                        }
                    }
                }
            }
        }
    }

    private fun recordRevision(revision: Int) {
        if (revision <= lastRevision) return
        lastRevision = revision
        scheduleTimeout(STALL_TIMEOUT_MS)
        publish(ChannelState.LIVE)
    }

    private fun scheduleTimeout(delay: Long) {
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, delay)
    }

    private fun publish(next: ChannelState) {
        if (closed || state == next) return
        state = next
        onState(next)
    }

    private fun fail(view: WebView, rendererGone: Boolean = false) {
        if (renderer !== view) return
        dispose(view, rendererGone)
        publish(ChannelState.UNAVAILABLE)
    }

    private fun dispose(view: WebView, rendererGone: Boolean = false) {
        renderer = null
        handler.removeCallbacks(poll)
        handler.removeCallbacks(timeout)
        if (!rendererGone) {
            // Mute WebView audio when soundtrack was on, to stop playback cleanly.
            if (soundtrack && WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                WebViewCompat.setAudioMuted(view, true)
            }
            view.stopLoading()
            view.onPause()
        }
        removeView(view)
        view.destroy()
    }

    private inner class PlayerClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            return if (request.isForMainFrame) {
                url.toString() != CHANNEL_URL
            } else {
                !soundtrack || url.scheme != "https" || url.host?.trimEnd('.')?.isSoundCloud() != true
            }
        }

        // Invoked off the UI thread; resource policy only uses immutable inputs.
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            val blocked = if (request.isForMainFrame) {
                url.toString() != CHANNEL_URL || request.method != "GET"
            } else {
                blocksResource(url)
            }
            return if (blocked) WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), null) else null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (renderer !== view) return
            if (url != CHANNEL_URL) {
                fail(view)
                return
            }
            document++
            committed = false
            probePending = false
            lastRevision = 0
            handler.removeCallbacks(poll)
            scheduleTimeout(START_TIMEOUT_MS)
            publish(ChannelState.LOADING)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            if (url != CHANNEL_URL) fail(view)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (renderer !== view || url != CHANNEL_URL) return
            committed = true
            if (!documentStartScript) view.evaluateJavascript(INSTALL_MONITOR, null)
            probe()
            if (!hasStatusMessages) handler.postDelayed(poll, POLL_INTERVAL_MS)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) fail(view)
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame) fail(view)
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            if (error.url == CHANNEL_URL) fail(view)
        }

        override fun onSafeBrowsingHit(
            view: WebView,
            request: WebResourceRequest,
            threatType: Int,
            callback: SafeBrowsingResponse,
        ) {
            callback.backToSafety(false)
            if (request.isForMainFrame) fail(view)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            fail(view, rendererGone = true)
            return true
        }
    }

    private fun blocksResource(url: Uri): Boolean {
        if (url.scheme != "https") return true
        val host = url.host?.trimEnd('.') ?: return true
        if (!soundtrack && (host.isSoundCloud() ||
                (host.equals("archillect.com", ignoreCase = true) && url.path == "/js/sc.js"))
        ) return true
        return host.isDomain("googletagmanager.com") || host.isDomain("google-analytics.com") ||
            host.isDomain("analytics.google.com") || host.isDomain("doubleclick.net")
    }

    private fun String.isSoundCloud(): Boolean = isDomain("soundcloud.com") || isDomain("sndcdn.com")

    private fun String.isDomain(domain: String): Boolean {
        val offset = length - domain.length
        return offset >= 0 && (offset == 0 || this[offset - 1] == '.') &&
            regionMatches(offset, domain, 0, domain.length, ignoreCase = true)
    }
}

private const val CHANNEL_ORIGIN = "https://archillect.com"
private const val CHANNEL_URL = "$CHANNEL_ORIGIN/tv"
private const val START_TIMEOUT_MS = 30_000L
private const val STALL_TIMEOUT_MS = 90_000L
private const val POLL_INTERVAL_MS = 2_000L
private const val POST_INDEX_PREFIX = "post:"
private const val STATUS_OBJECT = "__archiTvStatus"
private const val READ_REVISION = "window.__archiTvRevision ? window.__archiTvRevision() : 0"

// The HTML contains both static art and a preloaded next image. Only count a displayed swap
// of the foreground URL and post ID, after the new foreground image proves it can load.
private const val INSTALL_MONITOR = """
(function () {
    if (window !== window.top || location.href !== '$CHANNEL_URL' || window.__archiTvRevision) return;

    let foreground, label, previousArt, previousId;
    let revision = 0, verifiedRevision = 0;
    window.__archiTvRevision = function () { return verifiedRevision; };

    const artworkObserver = new MutationObserver(sample);
    const layoutObserver = new MutationObserver(bind);
    let styled = false;
    layoutObserver.observe(document, { childList: true, subtree: true });
    bind();

    function bind() {
        if (!styled && document.head) {
            styled = true;
            const style = document.createElement('style');
            style.textContent = '#screenoverlay, #notification, #n { display: none !important; }' +
                '#scplayer { opacity: 0 !important; pointer-events: none !important; }' +
                '#scwidget { position: fixed !important; bottom: 0 !important; left: 0 !important;' +
                ' width: 1px !important; height: 1px !important; opacity: 0.01 !important;' +
                ' pointer-events: auto !important; z-index: -1 !important; overflow: hidden !important; }';
            document.head.appendChild(style);
            // Explicitly auto-play SoundCloud by injecting our own script that loads the Widget API
            const playScript = document.createElement('script');
            playScript.textContent = '(' + function() {
                function startPlay() {
                    const widget = document.getElementById('scwidget');
                    if (!widget) { setTimeout(startPlay, 300); return; }
                    if (!window.SC || !window.SC.Widget) { setTimeout(startPlay, 300); return; }
                    try {
                        const w = new SC.Widget(widget);
                        w.bind(SC.Widget.Events.READY, function() { w.play(); });
                        w.bind(SC.Widget.Events.FINISH, function() { w.play(); });
                    } catch(e) { setTimeout(startPlay, 300); }
                }
                startPlay();
            } + ')();';
            document.head.appendChild(playScript);
        }
        foreground = document.getElementById('screenfg');
        label = document.getElementById('gifid');
        if (!foreground || !label) return;
        layoutObserver.disconnect();
        artworkObserver.observe(foreground, { attributes: true, attributeFilter: ['style'] });
        artworkObserver.observe(label, { childList: true, characterData: true, subtree: true });
        sample();
    }

    function sample() {
        const art = foreground.style.backgroundImage;
        const id = label.textContent.trim();
        if (art === previousArt && id === previousId) return;
        const advanced = previousId !== undefined && art !== previousArt && id !== previousId;
        previousArt = art;
        previousId = id;
        const candidate = ++revision;
        if (!/^#\d+$/.test(id)) return;
        const match = /^url\("(https:\/\/[^\"]+)"\)$/.exec(art);
        if (!match) return;

        const image = new Image();
        image.onload = function () {
            if (candidate !== revision || !image.naturalWidth || !image.naturalHeight) return;
            const style = getComputedStyle(foreground);
            if (style.backgroundImage !== art || style.visibility !== 'visible' ||
                !foreground.clientWidth || !foreground.clientHeight) return;
            // Report post index for any verified artwork (initial or advanced)
            if (window.$STATUS_OBJECT) {
                window.$STATUS_OBJECT.postMessage('$POST_INDEX_PREFIX' + id.replace(/^#/, ''));
                if (advanced) {
                    verifiedRevision = candidate;
                    window.$STATUS_OBJECT.postMessage(String(candidate));
                }
            }
        };
        image.src = match[1];
    }
})();
"""
