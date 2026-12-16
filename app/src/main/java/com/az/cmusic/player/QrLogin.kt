package com.az.cmusic.player

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject
import java.math.BigInteger
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.random.Random

object AccountAvatar {
    fun markLoggedIn(platform: String) {
        val already = Prefs.getString("lastLoginPlatform") == platform &&
            Prefs.getString("avatar_$platform").isNotEmpty()
        Prefs.putString("lastLoginPlatform", platform)
        recompute()
        if (already) return
        Executors.newSingleThreadExecutor().execute {
            val url = PlatformAPI.fetchAvatar(platform)
            if (url.isNotEmpty()) {
                Prefs.putString("avatar_$platform", url)
                recompute()
            }
        }
    }

    fun clear(platform: String) {
        Prefs.remove("avatar_$platform")
        recompute()
    }

    fun recompute() {
        val order = mutableListOf<String>()
        val last = Prefs.getString("lastLoginPlatform")
        if (last.isNotEmpty()) order.add(last)
        for (pf in PLATFORMS) if (!order.contains(pf.name)) order.add(pf.name)
        for (name in order) {
            if (Prefs.getBool("login_$name")) {
                val url = Prefs.getString("avatar_$name")
                if (url.isNotEmpty()) { Prefs.putString("currentAvatarURL", url); return }
            }
        }
        Prefs.putString("currentAvatarURL", "")
    }

    fun refreshMissing() {
        recompute()
        for (pf in PLATFORMS) {
            if (Prefs.getBool("login_${pf.name}") &&
                Prefs.getString("avatar_${pf.name}").isEmpty()) {
                Executors.newSingleThreadExecutor().execute {
                    val url = PlatformAPI.fetchAvatar(pf.name)
                    if (url.isNotEmpty()) {
                        Prefs.putString("avatar_${pf.name}", url)
                        recompute()
                    }
                }
            }
        }
    }
}

class QrLoginModel {
    var qrBitmap: Bitmap? = null
    var status = "二维码加载中…"
    var done = false
    var platform: PlatformDef = PLATFORMS[3]
    var onUpdate: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var generation = 0
    @Volatile private var manualCheck = false

    private fun updateStatus(s: String) {
        status = s
        main.post { onUpdate?.invoke() }
    }

    fun requestManualCheck() {
        manualCheck = true
        if (!done) updateStatus("正在检测登录状态…")
    }

    // 分片等待：手动检测可打断
    private fun waitPoll(seconds: Double) {
        var left = seconds
        while (left > 0) {
            if (manualCheck) { manualCheck = false; return }
            val slice = minOf(left, 0.25)
            Thread.sleep((slice * 1000).toLong())
            left -= slice
        }
        manualCheck = false
    }

    fun stop() { generation++ }

    fun start(pf: PlatformDef) {
        generation++
        val gen = generation
        platform = pf
        qrBitmap = null
        done = false
        updateStatus("二维码加载中…")
        io.execute {
            when (pf.name) {
                "网易云" -> wyQR(gen)
                "QQ音乐" -> qqQR(gen)
                "酷狗" -> kgQR(gen)
                else -> sodaQR(gen)
            }
        }
    }

    private fun alive(gen: Int) = gen == generation

    fun makeQR(text: String): Bitmap? = try {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 512, 512)
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.RGB_565)
        for (x in 0 until 512) for (y in 0 until 512)
            bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        bmp
    } catch (e: Exception) { null }

    private fun qrFromBase64(raw: String): Bitmap? {
        var s = raw.trim()
        val idx = s.indexOf("base64,")
        if (idx >= 0) s = s.substring(idx + 7)
        if (s.isEmpty()) return null
        return try {
            val bytes = Base64.decode(s, Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) { null }
    }

    private fun jsonOf(text: String): JSONObject = try {
        val a = text.indexOf('{'); val b = text.lastIndexOf('}')
        if (a in 0..b) JSONObject(text.substring(a, b + 1)) else JSONObject()
    } catch (e: Exception) { JSONObject() }

    private fun saveLogin(cookie: String, gen: Int) {
        if (!alive(gen)) return
        val merged = cookieDict(PlatformAPI.cookie(platform.name))
        for ((k, v) in cookieDict(cookie)) merged[k] = v
        Prefs.putString("cookie_${platform.name}", cookieString(merged))
        Prefs.putBool("login_${platform.name}", true)
        AccountAvatar.markLoggedIn(platform.name)
        done = true
        updateStatus("登录成功")
    }

    private fun wyQR(gen: Int) {
        val r0 = try {
            Http.request("https://music.163.com/api/login/qrcode/unikey?type=1",
                referer = "https://music.163.com/")
        } catch (e: Exception) { updateStatus("二维码获取失败，点刷新二维码重试"); return }
        if (!alive(gen)) return
        val unikey = jsonOf(r0.text).str("unikey")
        if (unikey.isEmpty()) { updateStatus("二维码获取失败，点刷新二维码重试"); return }
        qrBitmap = makeQR("https://music.163.com/login?codekey=$unikey")
        updateStatus("等待扫码")
        val jar = cookieDict(r0.cookie)
        var scanned = false
        var successNoCookie = 0
        for (i in 0 until 200) {
            if (!alive(gen)) return
            waitPoll(1.5)
            if (!alive(gen)) return
            val r = try {
                Http.request(
                    "https://music.163.com/api/login/qrcode/client/login?type=1&key=$unikey&csrf_token=",
                    cookie = cookieString(jar), referer = "https://music.163.com/")
            } catch (e: Exception) { continue }
            if (!alive(gen)) return
            for ((k, v) in cookieDict(r.cookie)) jar[k] = v
            val obj = jsonOf(r.text)
            for ((k, v) in cookieDict(obj.str("cookie"))) jar[k] = v
            when (obj.intVal("code")) {
                803 -> {
                    if (!jar["MUSIC_U"].isNullOrEmpty()) {
                        saveLogin(cookieString(jar), gen); return
                    }
                    successNoCookie++
                    updateStatus("已确认登录，正在获取登录信息…")
                    if (successNoCookie > 6) { updateStatus("扫码成功但没拿到 cookie，刷新重试"); return }
                }
                802 -> { scanned = true; updateStatus("已扫码，在手机上确认登录") }
                800 -> { updateStatus("二维码过期，点刷新二维码"); return }
                else -> if (!scanned) updateStatus("等待扫码")
            }
        }
        updateStatus("二维码过期，点刷新二维码")
    }

    private fun hash33(s: String): Int {
        var e = 0
        for (c in s) e = e * 33 + c.code
        return e and 0x7fffffff
    }

    private fun qqQR(gen: Int) {
        val t = "%.17f".format(Random.nextDouble())
        val show = "https://ssl.ptlogin2.qq.com/ptqrshow?appid=716027609&e=2&l=M&s=3&d=72&v=4&t=$t&daid=383&pt_3rd_aid=100497308"
        val r0 = try {
            Http.request(show, referer = "https://y.qq.com/")
        } catch (e: Exception) { updateStatus("二维码获取失败，点刷新或用 PC 网页登录"); return }
        if (!alive(gen)) return
        val img = android.graphics.BitmapFactory.decodeByteArray(r0.body, 0, r0.body.size)
        if (img == null) { updateStatus("二维码获取失败，点刷新或用 PC 网页登录"); return }
        qrBitmap = img
        updateStatus("等待扫码")
        val qrsig = cookieDict(r0.cookie)["qrsig"] ?: ""
        if (qrsig.isEmpty()) { updateStatus("没拿到 qrsig，用 PC 网页登录"); return }
        val token = hash33(qrsig)
        var scanned = false
        for (i in 0 until 200) {
            if (!alive(gen)) return
            waitPoll(1.5)
            if (!alive(gen)) return
            val ms = System.currentTimeMillis()
            val url = "https://ssl.ptlogin2.qq.com/ptqrlogin?u1=https%3A%2F%2Fy.qq.com%2F&ptqrtoken=$token&ptredirect=0&h=1&t=1&g=1&from_ui=1&ptlang=2052&action=0-0-$ms&js_ver=24082715&js_type=1&login_sig=&pt_uistyle=40&aid=716027609&daid=383&pt_3rd_aid=100497308&"
            val r = try {
                Http.request(url, cookie = "qrsig=$qrsig", referer = "https://y.qq.com/")
            } catch (e: Exception) { continue }
            if (!alive(gen)) return
            val text = r.text
            when {
                text.contains("二维码未失效") -> if (!scanned) updateStatus("等待扫码")
                text.contains("二维码认证中") -> { scanned = true; updateStatus("已扫码，在手机上确认登录") }
                text.contains("二维码已失效") -> { updateStatus("二维码过期，点刷新二维码"); return }
                text.contains("登录成功") -> {
                    var target = ""
                    val a = text.indexOf("https://")
                    if (a >= 0) {
                        val b = text.indexOf('\'', a)
                        if (b > a) target = text.substring(a, b)
                    }
                    val jar = cookieDict(r0.cookie)
                    for ((k, v) in cookieDict(r.cookie)) jar[k] = v
                    updateStatus("已确认登录，正在获取登录信息…")
                    if (target.isNotEmpty()) {
                        try {
                            val r2 = Http.request(target, cookie = cookieString(jar),
                                referer = "https://y.qq.com/")
                            for ((k, v) in cookieDict(r2.cookie)) jar[k] = v
                        } catch (e: Exception) { }
                    }
                    if (!alive(gen)) return
                    try {
                        val r3 = Http.request("https://y.qq.com/n/ryqq/profile",
                            cookie = cookieString(jar), referer = "https://y.qq.com/")
                        for ((k, v) in cookieDict(r3.cookie)) jar[k] = v
                    } catch (e: Exception) { }
                    if (!alive(gen)) return
                    if (!jar["p_skey"].isNullOrEmpty() || !jar["qqmusic_key"].isNullOrEmpty() ||
                        !jar["qm_keyst"].isNullOrEmpty() || !jar["skey"].isNullOrEmpty()) {
                        saveLogin(cookieString(jar), gen)
                    } else {
                        updateStatus("扫码成功但没换到 QQ音乐 cookie，用 PC 网页登录兜底")
                    }
                    return
                }
                else -> if (!scanned) updateStatus("等待扫码")
            }
        }
        updateStatus("二维码过期，点刷新二维码")
    }

    private fun sodaQR(gen: Int) {
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"
        fun enc(pairs: List<Pair<String, String>>) =
            pairs.joinToString("&") { "${qEnc(it.first)}=${qEnc(it.second)}" }
        val createURL = "https://api.qishui.com/passport/web/get_qrcode/?" + enc(listOf(
            "passport_jssdk_version" to "2.4.13", "passport_jssdk_type" to "normal",
            "is_from_ttaccountsdk" to "1", "aid" to "386088",
            "next" to "https://api.qishui.com", "need_logo" to "false",
            "need_short_url" to "false", "is_new_login" to "1"))
        val r0 = try {
            Http.request(createURL, ua = ua,
                headers = mapOf("Accept" to "application/json, text/javascript"))
        } catch (e: Exception) { updateStatus("二维码获取失败，点刷新二维码或用 PC 网页登录"); return }
        if (!alive(gen)) return
        val obj = jsonOf(r0.text)
        val d = obj.dict("data")
        val token = d.str("token")
        if (token.isEmpty()) {
            updateStatus("二维码获取失败（${obj.str("message")}），点刷新二维码或用 PC 网页登录")
            return
        }
        qrBitmap = qrFromBase64(d.str("qrcode")) ?: makeQR(
            d.str("qrcode_index_url").ifEmpty {
                "https://bff-pc.qishui.com/light/invoke/scan_login?token=$token&os=Windows&computer_name=C%20Music"
            })
        updateStatus("等待扫码")
        val fixedCookie = r0.cookie
        val cookies = cookieDict(r0.cookie)
        val checkURL = "https://api.qishui.com/passport/web/check_qrconnect/?" + enc(listOf(
            "passport_jssdk_version" to "2.4.13", "passport_jssdk_type" to "normal",
            "is_from_ttaccountsdk" to "1", "aid" to "386088", "iid" to "27960026095955"))
        val form = enc(listOf("need_logo" to "false", "need_short_url" to "false",
            "is_frontier" to "true", "token" to token, "is_new_login" to "1",
            "next" to "https://api.qishui.com"))
        val headers = mapOf("Accept" to "application/json, text/javascript",
            "Content-Type" to "application/x-www-form-urlencoded")
        val expire = d.intVal("expire_time")
        val deadline = if (expire > 0) expire * 1000L
                       else System.currentTimeMillis() + 300_000
        var confirmed = false
        var scanned = false
        var interval = 3.0
        var scannedAt = 0L
        fun hasSession() = cookies["sessionid"] != null || cookies["sessionid_ss"] != null ||
            cookies["sid_tt"] != null || cookies["sid_guard"] != null
        while (System.currentTimeMillis() < deadline) {
            if (!alive(gen)) return
            waitPoll(interval + Random.nextDouble(0.0, 0.8))
            if (!alive(gen)) return
            val r = try {
                Http.request(checkURL, method = "POST", cookie = fixedCookie, ua = ua,
                    body = form.toByteArray(Charsets.UTF_8), headers = headers)
            } catch (e: Exception) { continue }
            for ((k, v) in cookieDict(r.cookie)) cookies[k] = v
            if (hasSession()) { saveLogin(cookieString(cookies), gen); return }
            val co = jsonOf(r.text)
            val cdata = co.dict("data")
            val errCode = cdata.intVal("error_code")
            val st = cdata.str("status")
            if (st == "scanned") {
                scanned = true
                if (scannedAt == 0L) scannedAt = System.currentTimeMillis()
            }
            if (st == "confirmed") { scanned = true; confirmed = true }
            for (name in listOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard")) {
                val v = cdata.str(name)
                if (v.isNotEmpty()) cookies[name] = v
            }
            if (confirmed && cookies["sessionid"] == null && cookies["sessionid_ss"] == null) {
                val redirect = cdata.str("redirect_url").ifEmpty { cdata.str("next") }
                if (redirect.startsWith("http")) {
                    try {
                        val rr = Http.request(redirect, cookie = cookieString(cookies), ua = ua)
                        for ((k, v) in cookieDict(rr.cookie)) cookies[k] = v
                    } catch (e: Exception) { }
                }
            }
            if (hasSession()) { saveLogin(cookieString(cookies), gen); return }
            if (errCode == 7) {
                interval = minOf(interval * 2, 30.0)
                updateStatus(when {
                    confirmed -> "已扫码确认，等待登录结果（接口限流，自动重试）"
                    scanned -> "已扫码，请在手机上确认登录（接口限流，自动重试）"
                    else -> "等待扫码（接口限流，自动重试）"
                })
                continue
            }
            interval = 3.0
            if (cdata.str("account_flow") == "verify" || errCode == 2046) {
                updateStatus("已扫码，但汽水要求短信验证，本版走不了。用下面 PC 网页登录完成。")
                return
            }
            when (st) {
                "scanned" -> updateStatus(
                    if (scannedAt > 0 && System.currentTimeMillis() - scannedAt > 20_000)
                        "已扫码未确认：请用抖音 App 扫码确认（汽水 App 确认无效），或刷新二维码"
                    else "已扫码，请在抖音 App 上确认登录")
                "confirmed" -> updateStatus("已扫码确认，等待登录结果")
                "expired" -> { updateStatus("二维码过期，点刷新二维码"); return }
                "error", "failed" -> {
                    val msg = cdata.str("description").ifEmpty { co.str("message") }
                    updateStatus("扫码登录失败：$msg（code=$errCode），刷新重试或用 PC 网页登录")
                    return
                }
                else -> {
                    if (errCode != 0 && !confirmed && !scanned) {
                        updateStatus("扫码登录失败（code=$errCode），刷新重试或用 PC 网页登录")
                        return
                    }
                    if (!scanned) updateStatus("等待扫码")
                }
            }
        }
        updateStatus("二维码过期，点刷新二维码")
    }

    private fun kgMid(guid: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(guid.toByteArray(Charsets.UTF_8))
        return BigInteger(1, digest).toString()
    }

    private fun kgQR(gen: Int) {
        val guid = UUID.randomUUID().toString().lowercase()
        val mid = kgMid(guid)
        val chars = "1234567890ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        fun randStr(n: Int) = (0 until n).map { chars[Random.nextInt(chars.length)] }.joinToString("")
        val device = mapOf("KUGOU_API_GUID" to guid, "KUGOU_API_MID" to mid,
            "KUGOU_API_MAC" to randStr(12), "KUGOU_API_DEV" to randStr(16))
        val cookieStr = cookieString(device)
        fun kgGet(path: String, params: Map<String, String>): JSONObject {
            val ts = (System.currentTimeMillis() / 1000).toString()
            val p = sortedMapOf("dfid" to "-", "mid" to mid, "uuid" to "-",
                "appid" to "3116", "clientver" to "11440", "clienttime" to ts)
            p.putAll(params)
            val pairs = p.entries.joinToString("") { "${it.key}=${it.value}" }
            val key = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
            p["signature"] = md5Hex(key + pairs + key)
            val qs = p.entries.joinToString("&") { "${qEnc(it.key)}=${qEnc(it.value)}" }
            val r = Http.request("https://login-user.kugou.com$path?$qs", cookie = cookieStr,
                ua = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi",
                headers = mapOf("dfid" to "-", "clienttime" to ts, "mid" to mid,
                    "kg-rc" to "1", "kg-thash" to "5d816a0", "kg-rec" to "1",
                    "kg-rf" to "B9EDA08A64250DEFFBCADDEE00F8F25F"))
            return jsonOf(r.text)
        }
        val created = try {
            kgGet("/v2/qrcode", mapOf("appid" to "1001", "type" to "1", "plat" to "4",
                "qrcode_txt" to "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=3116&",
                "srcappid" to "2919"))
        } catch (e: Exception) { updateStatus("二维码获取失败，点刷新二维码或用 PC 网页登录"); return }
        if (!alive(gen)) return
        val cdata = created.dict("data")
        val key = cdata.str("qrcode")
        if (key.isEmpty()) {
            updateStatus("二维码获取失败（error_code=${created.intVal("error_code")}），点刷新二维码或用 PC 网页登录")
            return
        }
        qrBitmap = qrFromBase64(cdata.str("qrcode_img"))
            ?: makeQR("https://h5.kugou.com/apps/loginQRCode/html/index.html?qrcode=${qEnc(key)}")
        updateStatus("等待扫码")
        var scanned = false
        var successNoToken = 0
        for (i in 0 until 200) {
            if (!alive(gen)) return
            waitPoll(1.5)
            if (!alive(gen)) return
            val obj = try {
                kgGet("/v2/get_userinfo_qrcode", mapOf("plat" to "4", "appid" to "3116",
                    "srcappid" to "2919", "qrcode" to key))
            } catch (e: Exception) { continue }
            if (!alive(gen)) return
            val d = obj.dict("data")
            val info = d.dict("info")
            val token = d.str("token").ifEmpty { info.str("token") }
            var userid = d.str("userid").ifEmpty { d.str("user_id") }
            if (userid.isEmpty()) userid = info.str("userid")
            when (d.intVal("status")) {
                4 -> {
                    if (token.isEmpty() || userid.isEmpty() || userid == "0") {
                        successNoToken++
                        updateStatus("已确认登录，正在获取登录信息…")
                        if (successNoToken > 6) {
                            updateStatus("扫码成功但没拿到 token，刷新重试或用 PC 网页登录"); return
                        }
                        continue
                    }
                    val all = device.toMutableMap()
                    all["token"] = token; all["userid"] = userid
                    saveLogin(cookieString(all), gen)
                    return
                }
                2, 3 -> { scanned = true; updateStatus("已扫码，请在手机上确认登录") }
                -1, 5, 6 -> { updateStatus("二维码过期，点刷新二维码"); return }
                0, 1 -> if (!scanned) updateStatus("等待扫码")
                else -> {
                    if (token.isNotEmpty() && userid.isNotEmpty() && userid != "0") {
                        val all = device.toMutableMap()
                        all["token"] = token; all["userid"] = userid
                        saveLogin(cookieString(all), gen)
                        return
                    }
                    if (!scanned) updateStatus("等待扫码")
                }
            }
        }
        updateStatus("二维码过期，点刷新二维码")
    }

    fun sendSMS(phone: String, cb: (String) -> Unit) {
        if (platform.name != "网易云") {
            cb("${platform.name}短信登录暂未接通，用扫码或 PC 网页登录"); return
        }
        io.execute {
            val msg = try {
                val r = Http.request(
                    "https://music.163.com/api/sms/captcha/sent?cellphone=$phone",
                    referer = "https://music.163.com/")
                val obj = jsonOf(r.text)
                if (obj.intVal("code") == 200) "验证码已发送"
                else "发送失败：${obj.str("message")}"
            } catch (e: Exception) { "发送失败：${e.message}" }
            main.post { cb(msg) }
        }
    }

    fun loginSMS(phone: String, code: String, cb: (String) -> Unit) {
        if (platform.name != "网易云") {
            cb("${platform.name}短信登录暂未接通，用扫码或 PC 网页登录"); return
        }
        io.execute {
            val msg = try {
                val r = Http.request(
                    "https://music.163.com/api/login/cellphone?phone=$phone&captcha=$code&countrycode=86",
                    referer = "https://music.163.com/")
                val obj = jsonOf(r.text)
                if (obj.intVal("code") == 200 && r.cookie.contains("MUSIC_U")) {
                    saveLogin(r.cookie, generation)
                    "登录成功"
                } else "登录失败：${obj.str("msg").ifEmpty { obj.str("message") }}"
            } catch (e: Exception) { "登录失败：${e.message}" }
            main.post { cb(msg) }
        }
    }
}
