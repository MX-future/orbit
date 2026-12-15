package com.orbit.browser.media

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import com.orbit.browser.browser.WebViewFactory
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Video download (MVP): finds direct video files on a page so the user can
 * download the video they are watching.
 *
 * Two channels feed the same per-WebView candidate list:
 *
 * 1. **Script channel** — a document-start script is injected into every frame
 *    (same WebViewCompat APIs as [MediaPlaybackTracker]). It watches `<video>`
 *    elements, resource timing entries and fetch/XHR calls for direct media
 *    URLs (mp4/webm/flv/m4v/mov/mkv/3gp). `blob:`/`data:` sources are ignored,
 *    and HLS (`.m3u8`) is skipped on purpose: playlist merging is not part of
 *    the MVP.
 * 2. **Request channel** — [reportRequest] is called from
 *    `shouldInterceptRequest` for media-file requests, which catches videos
 *    that start loading before page scripts run or that never touch the DOM.
 *
 * The list is cleared on every main-frame navigation ([reset]); a tab switch
 * does not clear it. `DRM`, MSE (`blob:`) and WebRTC playback produce no
 * candidate and therefore no download button.
 */
object VideoSniffer {

    /** A direct playable file found on the page. */
    data class Candidate(
        val url: String,
        val kind: String,
        /** How it was found: "video", "net", "fetch", "xhr" or "request". */
        val source: String,
        val atMs: Long
    )

    fun interface Listener {
        fun onCandidatesChanged(web: WebView?)
    }

    private class Entry(val ref: WeakReference<WebView>) {
        val items = ArrayList<Candidate>()
    }

    private val entries = ArrayList<Entry>()
    private var listener: Listener? = null
    private val main = Handler(Looper.getMainLooper())

    /** Script channel needs both features; the request channel works without them. */
    private val supported: Boolean
        get() = WebViewFactory.Features.webMessageListener &&
            WebViewFactory.Features.documentStartScript

    private val VIDEO_EXTS = listOf("mp4", "m4v", "webm", "flv", "mov", "mkv", "3gp")

    /** Upper bound per WebView: a page with hundreds of media URLs must not grow this without limit. */
    private const val MAX_PER_PAGE = 12
    private const val MAX_URL_LENGTH = 4096

    // ---------------------------------------------------------------- hayat döngüsü

    fun setListener(l: Listener?) {
        listener = l
    }

    fun clearListener(l: Listener) {
        if (listener === l) listener = null
    }

    /** Binds the sniffing script and message channel to a freshly created WebView. */
    fun attach(web: WebView) {
        val entry = Entry(WeakReference(web))
        synchronized(entries) {
            prune()
            entries.add(entry)
        }
        if (!supported) return
        try {
            WebViewCompat.addWebMessageListener(
                web,
                JS_OBJECT,
                setOf("*"),
                object : WebViewCompat.WebMessageListener {
                    override fun onPostMessage(
                        view: WebView,
                        message: WebMessageCompat,
                        sourceOrigin: Uri,
                        isMainFrame: Boolean,
                        replyProxy: JavaScriptReplyProxy
                    ) {
                        onScriptMessage(entry, message.data)
                    }
                }
            )
            WebViewCompat.addDocumentStartJavaScript(web, SNIFF_SCRIPT, setOf("*"))
        } catch (t: Throwable) {
            Log.w(TAG, "Video sniffer could not attach: ${t.message}", t)
            try {
                WebViewCompat.removeWebMessageListener(web, JS_OBJECT)
            } catch (_: Throwable) {
            }
        }
    }

    /** The WebView is being destroyed; drops its candidates. */
    fun detach(web: WebView) {
        if (supported) {
            try {
                WebViewCompat.removeWebMessageListener(web, JS_OBJECT)
            } catch (_: Throwable) {
            }
        }
        var removed = false
        synchronized(entries) {
            removed = entries.removeAll { it.ref.get() === web || it.ref.get() == null }
        }
        if (removed) notify(null)
    }

    /**
     * Main frame navigated to a new document: old candidates belong to the
     * previous page. Safe to call from the UI thread only.
     */
    fun reset(web: WebView) {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            main.post { reset(web) }
            return
        }
        val had = synchronized(entries) {
            entries.firstOrNull { it.ref.get() === web }?.let { e ->
                if (e.items.isEmpty()) false else {
                    e.items.clear()
                    true
                }
            } ?: false
        }
        if (had) notify(web)
    }

    /** Snapshot of the candidates found for this WebView (empty when null/dormant). */
    fun candidates(web: WebView?): List<Candidate> {
        if (web == null) return emptyList()
        synchronized(entries) {
            val e = entries.firstOrNull { it.ref.get() === web } ?: return emptyList()
            return e.items.toList()
        }
    }

    // ---------------------------------------------------------------- istek kanalı

    /**
     * Called from `shouldInterceptRequest` (any thread) for every request.
     * Cheap path first: the [mediaKind] check rejects non-media URLs without
     * allocations beyond one lower-case tail, so it is safe on the hot path.
     */
    fun reportRequest(web: WebView, url: String) {
        val kind = mediaKind(url)
        if (kind.isEmpty() || url.length > MAX_URL_LENGTH) return
        // Dedupe on the calling thread before posting: a player sends many
        // byte-range requests for the same URL.
        val known = synchronized(entries) {
            prune()
            val e = entries.firstOrNull { it.ref.get() === web } ?: return
            e.items.any { it.url == url } || e.items.size >= MAX_PER_PAGE
        }
        if (known) return
        main.post { addCandidate(web, url, kind, "request") }
    }

    /**
     * Returns the video container extension of a direct media-file URL, or an
     * empty string. Query and fragment are ignored (signed CDN URLs keep the
     * extension in the path); `.m3u8` and other HLS manifests return empty.
     */
    @JvmStatic
    fun mediaKind(url: String): String {
        val end = url.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) url.length else it }
        if (end < 8) return ""
        val slash = url.lastIndexOf('/', end - 1)
        val dot = url.lastIndexOf('.', end - 1)
        // Extension length 3–4 (mp4, webm, 3gp...); the dot must sit in the last path segment.
        if (dot <= slash || dot < 0 || end - dot > 5) return ""
        val ext = url.substring(dot + 1, end).lowercase(Locale.ROOT)
        return if (ext in VIDEO_EXTS) ext else ""
    }

    /** MIME type passed to the downloader so a missing extension is filled in correctly. */
    fun mimeFor(kind: String): String = when (kind) {
        "webm" -> "video/webm"
        "flv" -> "video/x-flv"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "3gp" -> "video/3gpp"
        else -> "video/mp4"
    }

    // ---------------------------------------------------------------- iç işleyiş

    private fun onScriptMessage(entry: Entry, raw: String?) {
        val data = raw ?: return
        if (data.isEmpty() || data.length > 8192) return
        val url: String
        val kind: String
        val via: String
        try {
            val o = JSONObject(data)
            url = o.optString("u")
            kind = o.optString("k")
            via = o.optString("v", "video")
        } catch (_: Throwable) {
            return
        }
        val web = entry.ref.get() ?: return
        val k = if (kind.isEmpty() || kind == "video") mediaKind(url).ifEmpty { "video" } else kind
        if (k !in VIDEO_EXTS && k != "video") return
        addCandidate(web, url, k, via)
    }

    /** Always ends up on the UI thread: [web.url] and the listener are UI-thread only. */
    private fun addCandidate(web: WebView, url: String, kind: String, source: String) {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            main.post { addCandidate(web, url, kind, source) }
            return
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        if (url.length > MAX_URL_LENGTH) return
        var added = false
        synchronized(entries) {
            prune()
            val e = entries.firstOrNull { it.ref.get() === web } ?: return
            if (e.items.none { it.url == url } && e.items.size < MAX_PER_PAGE) {
                e.items.add(Candidate(url, kind, source, SystemClock.elapsedRealtime()))
                added = true
            }
        }
        if (added) notify(web)
    }

    private fun notify(web: WebView?) {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            main.post { listener?.onCandidatesChanged(web) }
            return
        }
        listener?.onCandidatesChanged(web)
    }

    private fun prune() {
        entries.removeAll { it.ref.get() == null }
    }

    private const val TAG = "VideoSniffer"
    private const val JS_OBJECT = "OrbitVideo"

    /**
     * Document-start sniffer, injected into every frame.
     *
     * Deliberately light: no MutationObserver over the whole subtree (heavy
     * pages on 1 GB devices), instead a bounded polling loop of
     * `getElementsByTagName('video')` plus media events and resource timing.
     * Every URL is reported once; the native side caps the list as well.
     */
    private const val SNIFF_SCRIPT = """
        (function () {
          var api = window.OrbitVideo;
          if (!api || window.__orbitVideoSniff) return;
          window.__orbitVideoSniff = 1;

          var HTTP = /^https?:\/\//i;
          var EXT = /\.(mp4|m4v|webm|flv|mov|mkv|3gp)(?:$|[?#&])/i;
          var BY_QUERY = /[?&](?:format|type|ext|ft|mime)=(mp4|webm|flv)(?:&|$)/i;
          var seen = {};
          var count = 0;
          var perfCursor = 0;

          function kindOf(u) {
            var m = EXT.exec(u);
            if (m) return m[1].toLowerCase();
            m = BY_QUERY.exec(u);
            return m ? m[1].toLowerCase() : '';
          }

          function add(u, kind, via) {
            try {
              if (!u || typeof u !== 'string') return;
              var s = u.trim();
              if (!HTTP.test(s)) return;                 // blob:, data:, relative
              if (/\.m3u8(?:$|[?#&])/i.test(s)) return;  // HLS: phase 2
              var k = kind || kindOf(s);
              if (!k) return;
              if (seen[s]) return;
              if (count >= 24) return;
              seen[s] = 1;
              count++;
              api.postMessage(JSON.stringify({ u: s, k: k, v: via || 'video' }));
            } catch (e) {}
          }

          function fromElement(el) {
            try {
              if (!el || el.tagName !== 'VIDEO') return;
              // currentSrc is the source the element actually picked.
              var cur = el.currentSrc;
              if (cur && HTTP.test(cur)) add(cur, '', 'video');
              var src = el.getAttribute && el.getAttribute('src');
              if (src) {
                var abs = el.src || src;
                if (HTTP.test(abs)) add(abs, kindOf(abs) || 'video', 'video');
              }
              var ss = el.getElementsByTagName('source');
              for (var i = 0; i < ss.length; i++) {
                var su = ss[i].src || ss[i].getAttribute('src');
                if (su && HTTP.test(su) && kindOf(su)) add(su, kindOf(su), 'video');
              }
            } catch (e) {}
          }

          function scanVideos() {
            try {
              var els = document.getElementsByTagName('video');
              for (var i = 0; i < els.length; i++) fromElement(els[i]);
            } catch (e) {}
          }

          function scanPerf() {
            try {
              var es = performance.getEntriesByType('resource');
              if (es.length < perfCursor) perfCursor = 0;
              for (var i = perfCursor; i < es.length; i++) {
                var n = es[i].name;
                if (n && EXT.test(n)) add(n, kindOf(n), 'net');
              }
              perfCursor = es.length;
            } catch (e) {}
          }

          // fetch / XHR: media fetched by scripts (players, preloaders).
          try {
            var of = window.fetch;
            if (of) {
              window.fetch = function (input) {
                try {
                  var u = typeof input === 'string' ? input : (input && input.url) || '';
                  if (EXT.test(u)) add(u, kindOf(u), 'fetch');
                } catch (e) {}
                return of.apply(this, arguments);
              };
            }
          } catch (e) {}
          try {
            var xo = XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open = function (m, u) {
              try {
                if (typeof u === 'string' && EXT.test(u)) add(u, kindOf(u), 'xhr');
              } catch (e) {}
              return xo.apply(this, arguments);
            };
          } catch (e) {}

          var EV = ['loadstart', 'loadedmetadata', 'durationchange', 'play', 'playing', 'emptied'];
          for (var i = 0; i < EV.length; i++) {
            document.addEventListener(EV[i], function (e) {
              if (e.target && e.target.tagName === 'VIDEO') fromElement(e.target);
            }, true);
          }

          // Keep the original play() reachable for players that check it.
          try {
            var op = HTMLMediaElement.prototype.play;
            HTMLMediaElement.prototype.play = function () {
              try { if (this.tagName === 'VIDEO') fromElement(this); } catch (e) {}
              return op.apply(this, arguments);
            };
          } catch (e) {}

          function tick() { scanVideos(); scanPerf(); }

          tick();
          window.addEventListener('load', tick, true);
          document.addEventListener('visibilitychange', function () {
            if (!document.hidden) tick();
          }, true);

          var n = 0;
          var timer = setInterval(function () {
            tick();
            n++;
            // ~60 s of light polling; media events cover later playback.
            if (n >= 40) clearInterval(timer);
          }, 1500);
        })();
    """
}
