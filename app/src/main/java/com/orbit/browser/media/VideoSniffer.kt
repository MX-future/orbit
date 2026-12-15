package com.orbit.browser.media

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.JavascriptInterface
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
 * does not clear it. Candidates tied to a `<video>` element are also retired
 * when the element leaves the DOM (in-page SPA view switches): the script
 * reports a per-frame snapshot of the media URLs held by `<video>` elements
 * ({@code t:"dom"}) and its frames' unload ({@code t:"bye"}). Network-only
 * candidates stay until navigation. `DRM`, MSE (`blob:`) and WebRTC playback
 * produce no candidate and therefore no download button.
 *
 * On WebViews without `WebMessageListener`/document-start scripts (e.g. 95)
 * the same script is injected by [injectFallback] and reports through a small
 * JS interface (`OrbitVideoNative`) instead; the protocol is identical.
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
        /** Per-frame snapshot of the media URLs currently held by `<video>` elements. */
        val frames = HashMap<String, Set<String>>()
        /** URLs ever seen on a `<video>` element; only these retire together with the element. */
        val domLinked = HashSet<String>()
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
        if (supported) {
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
            return
        }
        // Older WebView (e.g. 95) has neither WebMessageListener nor document-start
        // scripts: the script is injected by [injectFallback] and reports back
        // through this plain JS interface instead.
        try {
            web.addJavascriptInterface(Bridge(entry), BRIDGE)
        } catch (t: Throwable) {
            Log.w(TAG, "Video sniffer bridge could not attach: ${t.message}", t)
        }
    }

    private class Bridge(private val entry: Entry) {
        @JavascriptInterface
        fun postMessage(data: String?) {
            VideoSniffer.onScriptMessage(entry, data)
        }
    }

    /**
     * Fallback for WebViews without document-start scripts: called from
     * `onPageStarted` and `onPageFinished` so every document gets the sniffer
     * (the script itself ignores a second run in the same document). No-op
     * when the modern script channel is available.
     */
    fun injectFallback(web: WebView) {
        if (supported) return
        try {
            web.evaluateJavascript(FALLBACK_SHIM + SNIFF_SCRIPT, null)
        } catch (t: Throwable) {
            Log.w(TAG, "Video sniffer fallback could not inject: ${t.message}", t)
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
                e.frames.clear()
                e.domLinked.clear()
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
        if (data.length < 2 || data.length > 65536) return
        val o: JSONObject
        try {
            o = JSONObject(data)
        } catch (_: Throwable) {
            return
        }
        when (o.optString("t")) {
            "dom" -> {
                onDomSnapshot(entry, o)
                return
            }
            "bye" -> {
                onFrameGone(entry, o.optString("f"))
                return
            }
        }
        val url = o.optString("u")
        val kind = o.optString("k")
        val via = o.optString("v", "video")
        val web = entry.ref.get() ?: return
        val k = if (kind.isEmpty() || kind == "video") mediaKind(url).ifEmpty { "video" } else kind
        if (k !in VIDEO_EXTS && k != "video") return
        addCandidate(web, url, k, via)
    }

    /**
     * A frame reports the media URLs its `<video>` elements currently point
     * at. Candidates that came from a `<video>` element and are no longer in
     * any frame's snapshot are dropped, so an in-page (SPA) view switch that
     * removes the player retires its candidate without a main-frame reload.
     */
    private fun onDomSnapshot(entry: Entry, o: JSONObject) {
        val frame = o.optString("f")
        if (frame.isEmpty()) return
        val arr = o.optJSONArray("urls") ?: return
        val urls = HashSet<String>()
        for (i in 0 until minOf(arr.length(), 32)) {
            val u = arr.optString(i)
            if (u.length > MAX_URL_LENGTH) continue
            if (!u.startsWith("http://") && !u.startsWith("https://")) continue
            urls.add(u)
        }
        val web = entry.ref.get() ?: return
        var changed = false
        synchronized(entries) {
            if (entries.none { it === entry }) return
            if (urls.isEmpty()) entry.frames.remove(frame) else entry.frames[frame] = urls
            entry.domLinked.addAll(urls)
            changed = reconcileLocked(entry, urls)
        }
        if (changed) notify(web)
    }

    /** A frame is unloading (iframe removed or navigated): its DOM claims expire. */
    private fun onFrameGone(entry: Entry, frame: String) {
        if (frame.isEmpty()) return
        val web = entry.ref.get() ?: return
        val changed = synchronized(entries) {
            if (entry.frames.remove(frame) == null) false else reconcileLocked(entry, null)
        }
        if (changed) notify(web)
    }

    /**
     * Keeps [Entry.items] in sync with what the `<video>` elements currently
     * show: drops candidates tied to a vanished element and (re)adds the URLs
     * in [added]. Network-only candidates (never seen on an element) are left
     * untouched. Call while holding [entries]' lock.
     */
    private fun reconcileLocked(entry: Entry, added: Set<String>?): Boolean {
        val before = entry.items.map { it.url }
        val live = HashSet<String>()
        for (snapshot in entry.frames.values) live.addAll(snapshot)
        entry.items.removeAll { it.url in entry.domLinked && it.url !in live }
        if (added != null) {
            for (u in added) {
                if (entry.items.none { it.url == u } && entry.items.size < MAX_PER_PAGE) {
                    entry.items.add(
                        Candidate(u, mediaKind(u).ifEmpty { "video" }, "video", SystemClock.elapsedRealtime())
                    )
                }
            }
        }
        return entry.items.map { it.url } != before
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
    private const val BRIDGE = "OrbitVideoNative"

    /** Routes the script's `window.OrbitVideo.postMessage` to the JS interface on old WebView. */
    private const val FALLBACK_SHIM = """
        (function () {
          if (window.__orbitVideoShim) return;
          window.__orbitVideoShim = 1;
          window.OrbitVideo = {
            postMessage: function (s) {
              try { window.OrbitVideoNative.postMessage(String(s)); } catch (e) {}
            }
          };
        })();
    """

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
          var HLS = /\.m3u8(?:$|[?#&])/i;
          var seen = {};
          var count = 0;
          var perfCursor = 0;
          var fid = Math.random().toString(36).slice(2) + Date.now().toString(36);
          var domSent = null;
          var timer = null;
          var n = 0;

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
              if (HLS.test(s)) return;                   // HLS: phase 2
              var k = kind || kindOf(s);
              if (!k) return;
              if (seen[s]) return;
              if (count >= 24) return;
              seen[s] = 1;
              count++;
              api.postMessage(JSON.stringify({ u: s, k: k, v: via || 'video' }));
            } catch (e) {}
          }

          // Direct media URLs a <video> element points at right now. Same
          // acceptance rules as before: currentSrc and <source> need a media
          // extension, a raw src attribute is taken as-is.
          function mediaOf(el) {
            var out = [];
            try {
              if (!el || el.tagName !== 'VIDEO') return out;
              var cur = el.currentSrc;
              if (cur) {
                cur = cur.trim();
                if (HTTP.test(cur) && !HLS.test(cur) && kindOf(cur)) out.push(cur);
              }
              var src = el.getAttribute && el.getAttribute('src');
              if (src) {
                var abs = (el.src || src).trim();
                if (abs && HTTP.test(abs) && !HLS.test(abs)) out.push(abs);
              }
              var ss = el.getElementsByTagName('source');
              for (var i = 0; i < ss.length; i++) {
                var su = (ss[i].src || ss[i].getAttribute('src') || '').trim();
                if (su && HTTP.test(su) && !HLS.test(su) && kindOf(su)) out.push(su);
              }
            } catch (e) {}
            return out;
          }

          // Snapshot of the media URLs held by <video> elements in this
          // frame's DOM; posted only when it changes. The native side retires
          // candidates whose element left the DOM (SPA view switch).
          function reportDom() {
            var list = [];
            try {
              var els = document.getElementsByTagName('video');
              for (var i = 0; i < els.length && list.length < 32; i++) {
                var us = mediaOf(els[i]);
                for (var j = 0; j < us.length && list.length < 32; j++) {
                  if (list.indexOf(us[j]) < 0) list.push(us[j]);
                }
              }
            } catch (e) {}
            var sig = list.join('|');
            if (sig !== domSent) {
              domSent = sig;
              try { api.postMessage(JSON.stringify({ t: 'dom', f: fid, urls: list })); } catch (e) {}
              if (list.length > 0) ensureTimer();
            }
            return list.length;
          }

          function fromElement(el) {
            try {
              if (!el || el.tagName !== 'VIDEO') return;
              var us = mediaOf(el);
              for (var i = 0; i < us.length; i++) {
                add(us[i], kindOf(us[i]) || 'video', 'video');
              }
              reportDom();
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

          function tick() {
            scanVideos();
            scanPerf();
            return reportDom();
          }

          function ensureTimer() {
            if (timer !== null) return;
            n = 0;
            timer = setInterval(function () {
              var live = tick();
              n++;
              // ~60 s of light polling; it keeps going only while <video>
              // elements are on the page so an SPA switch can still retire
              // their candidates, and stops on its own afterwards.
              if (n >= 40 && !live) {
                clearInterval(timer);
                timer = null;
              }
            }, 1500);
          }

          // The frame is going away (iframe removed/navigated): drop its claims.
          try {
            window.addEventListener('pagehide', function () {
              try { api.postMessage(JSON.stringify({ t: 'bye', f: fid })); } catch (e) {}
            }, true);
          } catch (e) {}

          tick();
          ensureTimer();
          window.addEventListener('load', tick, true);
          document.addEventListener('visibilitychange', function () {
            if (!document.hidden) tick();
          }, true);
        })();
    """
}
