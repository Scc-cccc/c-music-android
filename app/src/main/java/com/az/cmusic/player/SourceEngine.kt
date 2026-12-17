package com.az.cmusic.player

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// lx 音源运行环境：隐藏 WebView 注入 lx 全局对象（on/send/request/utils），
// request 走原生 HTTP（与 iOS JavaScriptCore 版同一套 shim 语义）
object SourceEngine {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()
    private var webView: WebView? = null
    @Volatile var loadedLink: String = ""
    val requestLog = mutableListOf<String>()
    private val seq = AtomicInteger(0)
    @Volatile private var initedPlats: List<String>? = null
    private val pending = HashMap<String, (String?, String?) -> Unit>()

    fun logLine(line: String) {
        synchronized(requestLog) {
            requestLog.add(line)
            while (requestLog.size > 30) requestLog.removeAt(0)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(ctx: Context): WebView {
        webView?.let { return it }
        val latch = CountDownLatch(1)
        var wv: WebView? = null
        main.post {
            val w = WebView(ctx.applicationContext)
            w.settings.javaScriptEnabled = true
            w.settings.domStorageEnabled = true
            w.addJavascriptInterface(Bridge(), "AndroidBridge")
            w.loadDataWithBaseURL("https://localhost/", "<html><body></body></html>",
                "text/html", "utf-8", null)
            wv = w
            latch.countDown()
        }
        latch.await(5, TimeUnit.SECONDS)
        webView = wv
        return wv ?: throw APIError("JS 引擎初始化失败")
    }

    private fun eval(ctx: Context, js: String) {
        val w = ensureWebView(ctx)
        main.post { w.evaluateJavascript(js, null) }
    }

    class Bridge {
        @JavascriptInterface
        fun nativeSend(event: String, payload: String) {
            if (event == "inited") {
                try {
                    val obj = JSONObject(payload)
                    val sources = obj.optJSONObject("sources") ?: return
                    val names = mapOf("wy" to "网易云", "tx" to "QQ音乐", "kw" to "酷我",
                        "kg" to "酷狗", "mg" to "咪咕", "qs" to "汽水")
                    val keys = mutableListOf<String>()
                    val it = sources.keys()
                    while (it.hasNext()) keys.add(it.next())
                    initedPlats = keys.sorted().map { names[it] ?: it }
                } catch (e: Exception) { }
            }
        }

        @JavascriptInterface
        fun nativeLog(line: String) { logLine("脚本：$line") }

        @JavascriptInterface
        fun nativeDone(cbName: String, err: String?, url: String?) {
            val cb = synchronized(pending) { pending.remove(cbName) }
            cb?.invoke(err, url)
        }

        @JavascriptInterface
        fun b64enc(s: String): String =
            Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        @JavascriptInterface
        fun b64dec(s: String): String = try {
            String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: Exception) { "" }

        @JavascriptInterface
        fun nativeSetTimeout(cbId: Int, ms: Double) {
            main.postDelayed({
                webView?.evaluateJavascript("window.__timers && window.__timers[$cbId] && window.__timers[$cbId]()", null)
            }, ms.toLong().coerceAtLeast(0))
        }

        @JavascriptInterface
        fun nativeRequest(urlStr: String, optsJson: String, cbId: Int) {
            io.execute {
                val started = System.currentTimeMillis()
                val host = try { java.net.URL(urlStr).host } catch (e: Exception) { urlStr }
                try {
                    var method = "GET"
                    var wantMs = 9000.0
                    var isVerify = false
                    val headers = HashMap<String, String>()
                    var body: ByteArray? = null
                    try {
                        val o = JSONObject(optsJson)
                        method = o.optString("method", "GET")
                        wantMs = o.optDouble("timeout", 9000.0)
                        val h = o.optJSONObject("headers")
                        if (h != null) {
                            val keys = h.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                headers[k] = h.opt(k).toString()
                                if (k.equals("range", true)) isVerify = true
                            }
                        }
                        val b = o.opt("body")
                        if (b is String) body = b.toByteArray(Charsets.UTF_8)
                        else if (b != null && b != JSONObject.NULL) body = b.toString().toByteArray(Charsets.UTF_8)
                    } catch (e: Exception) { }
                    if (method == "HEAD") isVerify = true
                    val timeout = minOf(wantMs, if (isVerify) 3500.0 else 6000.0).toInt()
                    // lx request 的 headers 里可能带 Cookie/Referer/UA，单独拆出来
                    val cookie = headers.remove("Cookie") ?: headers.remove("cookie") ?: ""
                    val referer = headers.remove("Referer") ?: headers.remove("referer") ?: ""
                    val ua = headers.remove("User-Agent") ?: headers.remove("user-agent") ?: ""
                    val r = Http.request(urlStr, method, cookie, referer, ua, body, headers, timeout)
                    val secs = "%.1f".format((System.currentTimeMillis() - started) / 1000.0)
                    logLine("$host ${r.code} ${secs}s")
                    val respObj = JSONObject().apply {
                        put("body", r.text); put("statusCode", r.code)
                        put("headers", JSONObject().apply {
                            for ((k, vs) in r.headers) put(k, vs.joinToString(", "))
                        })
                    }
                    main.post {
                        webView?.evaluateJavascript(
                            "window.__reqCbs[$cbId](null, JSON.parse(${JSONObject.quote(respObj.toString())})); delete window.__reqCbs[$cbId];",
                            null)
                    }
                } catch (e: Exception) {
                    val secs = "%.1f".format((System.currentTimeMillis() - started) / 1000.0)
                    logLine("$host 失败 ${secs}s：${e.message}")
                    main.post {
                        webView?.evaluateJavascript(
                            "window.__reqCbs[$cbId](${JSONObject.quote(e.message ?: "请求失败")}, null); delete window.__reqCbs[$cbId];",
                            null)
                    }
                }
            }
        }
    }

    sealed class LoadResult {
        data class Success(val plats: List<String>) : LoadResult()
        data class Failure(val msg: String) : LoadResult()
    }

    fun load(ctx: Context, script: String, name: String): LoadResult {
        initedPlats = null
        val safeName = name.replace("'", "").replace("\\", "")
        val shim = """
            var console={log:function(){AndroidBridge.nativeLog([].slice.call(arguments).join(' '));},warn:function(){AndroidBridge.nativeLog([].slice.call(arguments).join(' '));},error:function(){AndroidBridge.nativeLog([].slice.call(arguments).join(' '));}};
            window.__timers={}; window.__timerSeq=0; window.__reqCbs={}; window.__reqSeq=0;
            var setTimeout=function(fn,ms){var id=++window.__timerSeq;window.__timers[id]=fn;AndroidBridge.nativeSetTimeout(id,ms||0);return id;};
            var clearTimeout=function(id){delete window.__timers[id];};
            var btoa=function(s){return AndroidBridge.b64enc(s);};
            var atob=function(s){return AndroidBridge.b64dec(s);};
            var __lxHandlers={};
            var lx={
              EVENT_NAMES:{request:'request',inited:'inited',updateAlert:'updateAlert'},
              env:'mobile',version:'1.0.0',
              currentScriptInfo:{name:'$safeName'},
              on:function(n,fn){__lxHandlers[n]=fn;},
              send:function(n,d){AndroidBridge.nativeSend(n,JSON.stringify(d||{}));},
              request:function(u,o,cb){ if(typeof o==='function'){cb=o;o={};} var id=++window.__reqSeq; window.__reqCbs[id]=cb; AndroidBridge.nativeRequest(u,JSON.stringify(o||{}),id); },
              utils:{buffer:{
                from:function(s,enc){ return {__s:String(s),__enc:enc||'utf-8'}; },
                bufToString:function(buf,enc){
                  if(enc==='base64') return AndroidBridge.b64enc(buf.__s);
                  if(buf.__enc==='base64') return AndroidBridge.b64dec(buf.__s);
                  return buf.__s;
                }
              }}
            };
            globalThis.lx=lx; window.lx=lx;
        """.trimIndent()
        // 新脚本覆盖旧 handler：先清 __lxHandlers 再跑 shim+脚本
        eval(ctx, "window.__lxHandlers={};")
        eval(ctx, shim)
        eval(ctx, script)
        val deadline = System.currentTimeMillis() + 4000
        while (System.currentTimeMillis() < deadline) {
            val plats = initedPlats
            if (!plats.isNullOrEmpty()) return LoadResult.Success(plats)
            Thread.sleep(100)
        }
        return LoadResult.Failure("脚本跑起来了但没回报支持平台（没收到 inited）")
    }

    fun resolve(ctx: Context, song: Song, sources: List<String>, quality: String = "320k"): Pair<String, String> {
        var lastErr = ""
        for (entry in sources) {
            val parts = entry.split("|")
            if (parts.size < 2) continue
            if (parts.size >= 4 && parts[3] == "0") continue
            val name = parts[0]; val link = parts[1]
            try {
                ensureLoaded(ctx, name, link)
                var ladder = listOf("flac", "320k", "128k")
                val idx = ladder.indexOf(quality)
                if (idx >= 0) ladder = ladder.drop(idx)
                for ((step, q) in ladder.withIndex()) {
                    try {
                        return callHandler(ctx, song, q, if (step == 0) 18 else 12) to q
                    } catch (e: Exception) {
                        val m = e.message ?: ""
                        lastErr = "$name：$m"
                        if (m.contains("超时")) break
                        if (step == 0) {
                            try { return callHandler(ctx, song, q, 12) to q }
                            catch (e2: Exception) { lastErr = "$name：${e2.message}" }
                        }
                    }
                }
            } catch (e: Exception) {
                lastErr = e.message ?: ""
            }
        }
        throw APIError(lastErr.ifEmpty { "音源没返回链接" })
    }

    private fun ensureLoaded(ctx: Context, name: String, link: String) {
        if (loadedLink == link) return
        val script = SourceDownload.fetch(link)
        when (val r = load(ctx, script, name)) {
            is LoadResult.Success -> loadedLink = link
            is LoadResult.Failure -> throw APIError(r.msg)
        }
    }

    private fun musicInfoJson(song: Song): JSONObject = JSONObject().apply {
        put("id", song.rawId); put("songmid", song.rawId); put("hash", song.hash)
        put("media_mid", song.hash); put("rid", song.rawId); put("copyrightId", song.rawId)
        put("name", song.title); put("title", song.title)
        put("singer", song.artist); put("artist", song.artist)
        put("albumName", song.album); put("album", song.album); put("albumId", "")
        put("source", song.source)
        put("interval", if (song.durationSec > 0)
            "%d:%02d".format((song.durationSec / 60).toInt(), (song.durationSec % 60).toInt()) else "")
        put("img", song.img); put("picUrl", song.img)
        put("types", org.json.JSONArray().apply {
            for (t in listOf("flac", "320k", "128k"))
                put(JSONObject().apply { put("type", t); put("size", "") })
        })
        put("_types", JSONObject().apply {
            for (t in listOf("flac", "320k", "128k"))
                put(t, JSONObject().apply { put("size", "") })
        })
    }

    private fun callHandler(ctx: Context, song: Song, quality: String, timeoutSec: Int): String {
        val info = musicInfoJson(song)
        val cbName = "__nativeDone${seq.incrementAndGet()}"
        val latch = CountDownLatch(1)
        var resultUrl: String? = null
        var resultErr: String? = null
        synchronized(pending) {
            pending[cbName] = { err, url ->
                if (!url.isNullOrEmpty() && url.startsWith("http")) resultUrl = url
                else resultErr = err ?: "音源没返回链接"
                latch.countDown()
            }
        }
        val logStart = synchronized(requestLog) { requestLog.size }
        val js = """
            (function(){
              try{
                var h = __lxHandlers['request'];
                if(!h){ AndroidBridge.nativeDone('$cbName','音源没有 request 处理器', null); return; }
                var r = h({source:'${song.source}', action:'musicUrl', info:{type:'$quality', musicInfo:$info}});
                Promise.resolve(r).then(function(u){
                  if(typeof u === 'string'){ AndroidBridge.nativeDone('$cbName',null, u); }
                  else if(u && u.url){ AndroidBridge.nativeDone('$cbName',null, u.url); }
                  else if(u && u.data && u.data.url){ AndroidBridge.nativeDone('$cbName',null, u.data.url); }
                  else { AndroidBridge.nativeDone('$cbName','音源返回了非链接：' + JSON.stringify(u).slice(0,120), null); }
                }).catch(function(e){ AndroidBridge.nativeDone('$cbName',String((e && e.message) || e), null); });
              }catch(e){ AndroidBridge.nativeDone('$cbName',String((e && e.message) || e), null); }
            })();
        """.trimIndent()
        eval(ctx, js)
        if (!latch.await(timeoutSec.toLong(), TimeUnit.SECONDS)) {
            synchronized(pending) { pending.remove(cbName) }
            val tail = synchronized(requestLog) {
                requestLog.drop(logStart).takeLast(4).joinToString("；")
            }
            throw APIError("解析超时（$timeoutSec 秒）" +
                if (tail.isEmpty()) "，脚本没发请求" else "，最近请求：$tail")
        }
        resultUrl?.let { return it }
        throw APIError(resultErr ?: "音源没返回链接")
    }

    // lx 音源歌词能力：平台都补不到正文时，按 action='lyric' 问脚本。
    // 多数脚本只实现 musicUrl、会直接抛错或不回，单个限时 10 秒、
    // 最多试前 3 个启用音源，拿不到返回 null 不阻塞「暂无歌词」。
    fun fetchLyric(ctx: Context, song: Song, sources: List<String>): String? {
        var tried = 0
        for (entry in sources) {
            if (tried >= 3) break
            val parts = entry.split("|")
            if (parts.size < 2) continue
            if (parts.size >= 4 && parts[3] == "0") continue
            tried++
            try {
                ensureLoaded(ctx, parts[0], parts[1])
                val text = callLyricHandler(ctx, song, 10)
                if (text.isNotBlank()) return text
            } catch (e: Exception) { }
        }
        return null
    }

    private fun callLyricHandler(ctx: Context, song: Song, timeoutSec: Int): String {
        val info = musicInfoJson(song)
        val cbName = "__nativeDone${seq.incrementAndGet()}"
        val latch = CountDownLatch(1)
        var resultText: String? = null
        var resultErr: String? = null
        synchronized(pending) {
            pending[cbName] = { err, text ->
                if (!text.isNullOrEmpty()) resultText = text
                else resultErr = err ?: "音源没返回歌词"
                latch.countDown()
            }
        }
        // info 同时带 musicInfo 嵌套和展开字段，两种写法的脚本都能读
        val js = """
            (function(){
              try{
                var h = __lxHandlers['request'];
                if(!h){ AndroidBridge.nativeDone('$cbName','音源没有 request 处理器', null); return; }
                var mi = $info;
                var inf = {}; for(var k in mi) inf[k] = mi[k]; inf.musicInfo = mi;
                var r = h({source:'${song.source}', action:'lyric', info:inf});
                Promise.resolve(r).then(function(u){
                  if(typeof u === 'string'){ AndroidBridge.nativeDone('$cbName',null, u); }
                  else if(u && typeof u.lyric === 'string'){ AndroidBridge.nativeDone('$cbName',null, u.lyric); }
                  else if(u && u.data && typeof u.data.lyric === 'string'){ AndroidBridge.nativeDone('$cbName',null, u.data.lyric); }
                  else if(u && typeof u.lrc === 'string'){ AndroidBridge.nativeDone('$cbName',null, u.lrc); }
                  else if(u && typeof u.text === 'string'){ AndroidBridge.nativeDone('$cbName',null, u.text); }
                  else { AndroidBridge.nativeDone('$cbName','音源没返回歌词', null); }
                }).catch(function(e){ AndroidBridge.nativeDone('$cbName',String((e && e.message) || e), null); });
              }catch(e){ AndroidBridge.nativeDone('$cbName',String((e && e.message) || e), null); }
            })();
        """.trimIndent()
        eval(ctx, js)
        if (!latch.await(timeoutSec.toLong(), TimeUnit.SECONDS)) {
            synchronized(pending) { pending.remove(cbName) }
            throw APIError("歌词解析超时（$timeoutSec 秒）")
        }
        resultText?.let { return it }
        throw APIError(resultErr ?: "音源没返回歌词")
    }
}

object SourceDownload {
    fun fetch(link: String): String {
        val candidates = mutableListOf<String>()
        mirror(link)?.let { candidates.add(it) }
        candidates.add(link)
        var lastErr = ""
        for (c in candidates) {
            try {
                val (code, text) = Http.downloadText(c,
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36", 8000)
                val head = text.trimStart().take(1)
                if (code == 200 && head != "{" && head != "<" && text.length > 100) return text
                lastErr = "HTTP $code，下载到的不是脚本"
            } catch (e: Exception) { lastErr = e.message ?: "" }
        }
        throw APIError("音源下载失败：$lastErr")
    }

    fun mirror(s: String): String? {
        if (!s.contains("raw.githubusercontent.com")) return null
        val parts = s.replace("https://raw.githubusercontent.com/", "").split("/")
        if (parts.size < 4) return null
        return "https://cdn.jsdelivr.net/gh/${parts[0]}/${parts[1]}@${parts[2]}/" +
            parts.drop(3).joinToString("/")
    }

    fun headerField(js: String, key: String): String? {
        for (line in js.split("\n").take(30)) {
            if (line.contains("@$key")) {
                val v = line.substringAfterLast("@$key").trim()
                if (v.isNotEmpty()) return v
            }
        }
        return null
    }
}
