package com.az.cmusic.player

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object Http {
    const val DESKTOP_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"
    const val CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    data class Resp(val code: Int, val body: ByteArray, val headers: Map<String, List<String>>,
                    val cookie: String) {
        val text: String get() = String(body, Charsets.UTF_8)
    }

    // 手动跟跳转，逐跳收集 Set-Cookie 并带进下一跳（登录 cookie 常在跳转链中间下发）
    fun request(urlStr: String, method: String = "GET", cookie: String = "",
                referer: String = "", ua: String = "", body: ByteArray? = null,
                headers: Map<String, String> = emptyMap(), timeoutMs: Int = 20000): Resp {
        val jar = cookieDict(cookie)
        var current = urlStr
        var m = method
        var b = body
        for (hop in 0..10) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.requestMethod = m
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", ua.ifEmpty { DESKTOP_UA })
            val cs = cookieString(jar)
            if (cs.isNotEmpty()) conn.setRequestProperty("Cookie", cs)
            if (referer.isNotEmpty()) conn.setRequestProperty("Referer", referer)
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (b != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(b) }
            }
            val code = conn.responseCode
            val respHeaders = conn.headerFields.filterKeys { it != null }
                .mapKeys { it.key!! }
            // 收集 Set-Cookie（含原始头兜底抓登录名）
            val setCookies = mutableListOf<String>()
            for ((k, vs) in respHeaders) if (k.equals("Set-Cookie", true)) setCookies.addAll(vs)
            for (sc in setCookies) {
                val first = sc.substringBefore(";")
                val kv = first.split("=", limit = 2)
                if (kv.size == 2 && kv[1].isNotEmpty()) jar[kv[0].trim()] = kv[1].trim()
                for (name in listOf("MUSIC_U", "p_skey", "skey", "qqmusic_key", "qm_keyst",
                    "sessionid", "sessionid_ss", "sid_tt", "sid_guard", "qrsig")) {
                    if (jar[name] == null) {
                        val idx = sc.indexOf("$name=")
                        if (idx >= 0) {
                            val rest = sc.substring(idx + name.length + 1)
                            val v = rest.takeWhile { it != ';' && it != ',' }
                            if (v.isNotEmpty()) jar[name] = v
                        }
                    }
                }
            }
            val location = conn.getHeaderField("Location")
            if (code in 301..308 && code != 304 && !location.isNullOrEmpty() && hop < 10) {
                current = URL(URL(current), location).toString()
                if (code == 303 || ((code == 301 || code == 302) && m == "POST")) { m = "GET"; b = null }
                conn.disconnect()
                continue
            }
            val stream = try { conn.inputStream } catch (e: Exception) { conn.errorStream }
            val data = stream?.readBytes() ?: ByteArray(0)
            conn.disconnect()
            return Resp(code, data, respHeaders, cookieString(jar))
        }
        throw APIError("跳转次数过多")
    }

    fun json(urlStr: String, cookie: String = "", referer: String = "", ua: String = "",
             method: String = "GET", body: ByteArray? = null,
             headers: Map<String, String> = emptyMap(),
             timeoutMs: Int = 20000): JSONObject {
        val r = try {
            request(urlStr, method, cookie, referer, ua, body, headers, timeoutMs)
        } catch (e: APIError) { throw e }
        catch (e: Exception) { throw APIError("网络失败：${e.message}") }
        var text = r.text
        val a = text.indexOf('{'); val bIdx = text.lastIndexOf('}')
        if (a in 0..bIdx) text = text.substring(a, bIdx + 1)
        val obj = try { JSONObject(text) } catch (e: Exception) {
            throw APIError("HTTP ${r.code}，返回不是 JSON：${text.take(80)}")
        }
        if (r.code != 200) {
            val m = obj.str("msg").ifEmpty { obj.str("message") }.ifEmpty { obj.str("error") }
            throw APIError("HTTP ${r.code}" + if (m.isEmpty()) "" else "：$m")
        }
        return obj
    }

    fun downloadText(urlStr: String, ua: String, timeoutMs: Int = 20000): Pair<Int, String> {
        val r = request(urlStr, ua = ua, timeoutMs = timeoutMs)
        return r.code to r.text
    }
}
