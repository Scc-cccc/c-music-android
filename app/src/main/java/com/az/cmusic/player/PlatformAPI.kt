package com.az.cmusic.player

import org.json.JSONObject
import java.net.URLDecoder
import kotlin.random.Random

object PlatformAPI {
    fun cookie(platform: String): String = Prefs.getString("cookie_$platform")
    fun isLoggedIn(platform: String): Boolean = Prefs.getBool("login_$platform")

    fun colors(platform: String): List<String> = when (platform) {
        "网易云" -> listOf("EF4444", "7C3AED", "F59E0B")
        "QQ音乐" -> listOf("22C55E", "0EA5E9", "FACC15")
        "酷狗" -> listOf("2563EB", "06B6D4", "A855F7")
        else -> listOf("F97316", "EC4899", "7C3AED")
    }

    fun addedAt(dicts: List<JSONObject>): Double? {
        for (d in dicts) {
            for (k in listOf("addTime", "addtime", "add_time", "added_at", "addedAt",
                "collect_time", "collectTime", "create_time", "createTime", "at")) {
                var v = d.intVal(k).toDouble()
                if (v <= 0) v = d.str(k).toDoubleOrNull() ?: 0.0
                if (v > 100_000_000_000) v /= 1000
                if (v > 946_684_800) return v
            }
        }
        return null
    }

    fun playlists(platform: String): List<PlaylistInfo> {
        val c = cookie(platform)
        if (c.isEmpty()) throw APIError("未登录，去账号页登录")
        return when (platform) {
            "网易云" -> wyPlaylists(c)
            "QQ音乐" -> qqPlaylists(c)
            "酷狗" -> kgPlaylists(c)
            else -> sodaPlaylists(c)
        }
    }

    fun tracks(pl: PlaylistInfo): List<Song> {
        val c = cookie(pl.platform)
        if (c.isEmpty()) throw APIError("未登录，去账号页登录")
        return when (pl.platform) {
            "网易云" -> wyTracks(c, pl.rawId)
            "QQ音乐" -> qqTracks(c, pl.rawId)
            "酷狗" -> kgTracks(c, pl.rawId)
            else -> sodaTracks(c, pl.rawId)
        }
    }

    // 网易云
    private fun wyPlaylists(c: String): List<PlaylistInfo> {
        val acc = Http.json("https://music.163.com/api/nuser/account/get", c, "https://music.163.com/")
        val uid = acc.dict("profile").str("userId").ifEmpty { acc.dict("account").str("id") }
        if (uid.isEmpty() || uid == "0")
            throw APIError("网易云没拿到账号 id（code=${acc.str("code")}），cookie 可能过期，重新登录")
        val obj = Http.json("https://music.163.com/api/user/playlist/?offset=0&limit=100&uid=$uid",
            c, "https://music.163.com/")
        val list = obj.dicts("playlist")
        if (list.isEmpty()) throw APIError("网易云歌单为空（code=${obj.str("code")}）")
        return list.map { d ->
            PlaylistInfo("wy-${d.str("id")}", d.str("id"), d.str("name"),
                d.str("coverImgUrl"), d.intVal("trackCount"), "网易云")
        }
    }

    private fun wyTracks(c: String, id: String): List<Song> {
        var obj = Http.json("https://music.163.com/api/v6/playlist/detail?id=$id&n=1000",
            c, "https://music.163.com/")
        var tracks = obj.dict("playlist").dicts("tracks")
        if (tracks.isEmpty()) {
            obj = Http.json("https://music.163.com/api/playlist/detail?id=$id", c, "https://music.163.com/")
            tracks = obj.dict("result").dicts("tracks")
        }
        if (tracks.isEmpty()) throw APIError("网易云歌单歌曲为空（code=${obj.str("code")}），可能需重新登录")
        val plDict = if (obj.has("playlist")) obj.dict("playlist") else obj.dict("result")
        val addedById = HashMap<String, Double>()
        for (t in plDict.dicts("trackIds")) addedAt(listOf(t))?.let { addedById[t.str("id")] = it }
        return tracks.map { d ->
            val al = if (d.has("al")) d.dict("al") else d.dict("album")
            val ars = (if (d.has("ar")) d.dicts("ar") else d.dicts("artists"))
                .joinToString("/") { it.str("name") }
            Song(id = "wy${d.str("id")}", title = d.str("name"), artist = ars,
                album = al.str("name"), colors = colors("网易云"), platform = "网易云",
                source = "wy", rawId = d.str("id"), img = al.str("picUrl"),
                durationSec = (if (d.has("dt")) d.intVal("dt") else d.intVal("duration")) / 1000.0,
                addedAt = addedById[d.str("id")] ?: addedAt(listOf(d)))
        }
    }

    // QQ音乐
    fun qqUin(c: String): String {
        val d = cookieDict(c)
        for (k in listOf("uin", "qqmusic_uin", "p_uin", "login_uin", "wxuin", "pt2gguin",
            "superuin", "pt_recent_uins")) {
            val v = (d[k] ?: "").filter { it.isDigit() }
            if (v.isNotEmpty() && v != "0") return v
        }
        return ""
    }

    private fun qqPlaylists(c: String): List<PlaylistInfo> {
        val uin = qqUin(c)
        if (uin.isEmpty()) throw APIError("QQ cookie 里没有 uin，重新登录")
        val obj = Http.json(
            "https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss?hostuin=$uin&sin=0&size=100&format=json&inCharset=utf8&outCharset=utf-8",
            c, "https://y.qq.com/")
        if (obj.intVal("code") != 0)
            throw APIError("QQ 接口 code=${obj.str("code")} ${obj.str("message")}，cookie 可能过期")
        val out = mutableListOf<PlaylistInfo>()
        for (d in obj.dict("data").dicts("disslist")) {
            var pid = d.str("dissid")
            if (pid.isEmpty() || pid == "0") pid = d.str("tid")
            if (pid.isEmpty() || pid == "0") pid = d.str("dirid")
            val name = d.str("diss_name").ifEmpty { d.str("title") }
            if (pid.isEmpty() || name.isEmpty()) continue
            out.add(PlaylistInfo("tx-$pid", pid, name,
                d.str("diss_cover").ifEmpty { d.str("cover") },
                listOf("song_cnt", "song_num", "song_count").firstNotNullOfOrNull {
                    if (d.has(it)) d.intVal(it) else null
                } ?: 0, "QQ音乐"))
        }
        if (out.isEmpty()) throw APIError("QQ 歌单为空，可能微信登录的歌单接口不通，试 QQ 扫码登录")
        return out
    }

    private fun qqTracks(c: String, id: String): List<Song> {
        val uin = qqUin(c)
        val obj = Http.json(
            "https://c.y.qq.com/qzone/fcgi-bin/fcg_ucc_getcdinfo_byids_cp.fcg?type=1&json=1&utf8=1&onlysong=0&new_format=1&disstid=$id&g_tk=5381&loginUin=$uin&hostUin=0&format=json&inCharset=utf8&outCharset=utf-8&notice=0&platform=yqq.json&needNewCode=0",
            c, "https://y.qq.com/")
        val cd = obj.dicts("cdlist").firstOrNull() ?: JSONObject()
        val list = cd.dicts("songlist")
        if (list.isEmpty()) throw APIError("QQ 歌单歌曲为空（code=${obj.str("code")}）")
        return list.map { d ->
            val album = d.dict("album")
            val albummid = album.str("mid").ifEmpty { d.str("albummid") }
            val file = d.dict("file")
            val mid = d.str("mid").ifEmpty { d.str("songmid") }
            Song(id = "tx$mid",
                title = d.str("name").ifEmpty { d.str("songname") }.ifEmpty { d.str("title") },
                artist = d.dicts("singer").joinToString("/") { it.str("name") },
                album = album.str("name").ifEmpty { d.str("albumname") },
                colors = colors("QQ音乐"), platform = "QQ音乐", source = "tx", rawId = mid,
                hash = file.str("media_mid").ifEmpty { d.str("media_mid") },
                img = if (albummid.isEmpty()) "" else
                    "https://y.gtimg.cn/music/photo_new/T002R300x300M000$albummid.jpg",
                durationSec = d.intVal("interval").toDouble(), addedAt = addedAt(listOf(d)))
        }
    }

    // 酷狗
    data class KgCreds(val userid: String, val token: String, val mid: String, val dfid: String)
    fun kgCreds(c: String): KgCreds {
        val d = cookieDict(c)
        val inner = d["KuGoo"]
        if (inner != null) {
            val decoded = try { URLDecoder.decode(inner, "UTF-8") } catch (e: Exception) { inner }
            for (part in decoded.split("&")) {
                val kv = part.split("=", limit = 2)
                if (kv.size == 2 && d[kv[0]] == null) d[kv[0]] = kv[1]
            }
        }
        return KgCreds(d["userid"] ?: d["KugooID"] ?: "", d["token"] ?: "",
            d["KUGOU_API_MID"] ?: "-", d["dfid"] ?: "-")
    }

    fun kgGateway(path: String, c: String, bodyObj: JSONObject, plat: Boolean,
                  router: String = "cloudlist.service.kugou.com"): JSONObject {
        val cred = kgCreds(c)
        val bodyStr = bodyObj.toString()
        val ts = (System.currentTimeMillis() / 1000).toString()
        val params = sortedMapOf(
            "dfid" to cred.dfid, "mid" to cred.mid, "uuid" to "-",
            "appid" to "3116", "clientver" to "11440", "clienttime" to ts,
            "token" to cred.token, "userid" to cred.userid)
        if (plat) params["plat"] = "1"
        val pairs = params.entries.joinToString("") { "${it.key}=${it.value}" }
        val key = "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"
        params["signature"] = md5Hex(key + pairs + bodyStr + key)
        val qs = params.entries.joinToString("&") { "${qEnc(it.key)}=${qEnc(it.value)}" }
        return Http.json("https://gateway.kugou.com$path?$qs", c, "",
            "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi", "POST",
            bodyStr.toByteArray(Charsets.UTF_8),
            mapOf("Content-Type" to "application/json", "x-router" to router,
                "dfid" to cred.dfid, "clienttime" to ts, "mid" to cred.mid,
                "kg-rc" to "1", "kg-thash" to "5d816a0", "kg-rec" to "1",
                "kg-rf" to "B9EDA08A64250DEFFBCADDEE00F8F25F"))
    }

    private fun kgParsePlaylists(obj: JSONObject, cloud: Boolean): List<PlaylistInfo> {
        val data = if (obj.has("data")) obj.dict("data") else obj
        var list = data.dicts("info")
        if (list.isEmpty()) list = data.dicts("list")
        if (list.isEmpty()) list = obj.dicts("info")
        return list.mapNotNull { d ->
            var pid = d.str("specialid").ifEmpty { d.str("listid") }.ifEmpty { d.str("id") }
            val name = d.str("specialname").ifEmpty { d.str("name") }.ifEmpty { d.str("title") }
            if (pid.isEmpty() || name.isEmpty()) return@mapNotNull null
            if (cloud) pid = "cloudlist:$pid"
            PlaylistInfo("kg-$pid", pid, name,
                d.str("imgurl").ifEmpty { d.str("pic") }.ifEmpty { d.str("cover") }.ifEmpty { d.str("img") },
                listOf("songcount", "count", "song_count").firstNotNullOfOrNull {
                    if (d.has(it)) d.intVal(it) else null
                } ?: 0, "酷狗")
        }
    }

    private fun kgPlaylists(c: String): List<PlaylistInfo> {
        val cred = kgCreds(c)
        if (cred.userid.isEmpty() || cred.userid == "0")
            throw APIError("酷狗 cookie 里没有 userid，重新登录")
        var lastErr = ""
        if (cred.token.isNotEmpty()) {
            try {
                val obj = kgGateway("/v7/get_all_list", c, JSONObject().apply {
                    put("userid", cred.userid); put("token", cred.token)
                    put("total_ver", 979); put("type", 2); put("page", 1); put("pagesize", 100)
                }, plat = true)
                val out = kgParsePlaylists(obj, true)
                if (out.isNotEmpty()) return out
                lastErr = "cloudlist 返回空（status=${obj.str("status")} error_code=${obj.str("error_code")}）"
            } catch (e: Exception) { lastErr = e.message ?: "" }
        }
        try {
            val obj = Http.json(
                "https://m.kugou.com/plist/index/${cred.userid}?json=true&page=1&pagesize=100",
                c, "http://m.kugou.com/",
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1")
            val out = kgParsePlaylists(obj, false)
            if (out.isNotEmpty()) return out
            lastErr += " m.kugou 返回空"
        } catch (e: Exception) { lastErr += " " + (e.message ?: "") }
        throw APIError("酷狗歌单拉不到：$lastErr。网页 cookie 可能没有 App token")
    }

    private fun kgSong(d: JSONObject): Song {
        var title = d.str("name").ifEmpty { d.str("songname") }.ifEmpty { d.str("title") }
        var artist = d.str("singername").ifEmpty { d.str("author_name") }.ifEmpty { d.str("singer") }
        val filename = d.str("filename")
        if (title.isEmpty() && filename.isNotEmpty()) {
            val parts = filename.split(" - ")
            if (parts.size >= 2) { artist = parts[0]; title = parts.drop(1).joinToString(" - ") }
            else title = filename
        }
        val hash = d.str("hash").ifEmpty { d.str("Hash") }
        val dur = if (d.has("timelength")) d.intVal("timelength") else d.intVal("duration")
        return Song(id = "kg$hash", title = title, artist = artist,
            album = d.str("album_name").ifEmpty { d.str("albumname") },
            colors = colors("酷狗"), platform = "酷狗", source = "kg",
            rawId = d.str("audio_id").ifEmpty { d.str("album_audio_id") }.ifEmpty { d.str("id") },
            hash = hash,
            img = d.str("cover").ifEmpty { d.str("imgurl") }.ifEmpty { d.str("album_img") },
            durationSec = if (dur > 10000) dur / 1000.0 else dur.toDouble(),
            addedAt = addedAt(listOf(d)))
    }

    private fun kgTracks(c: String, id: String): List<Song> {
        if (id.startsWith("cloudlist:")) {
            val cred = kgCreds(c)
            val listid = id.removePrefix("cloudlist:")
            val obj = kgGateway("/v4/get_list_all_file", c, JSONObject().apply {
                put("listid", listid); put("userid", cred.userid); put("area_code", 1)
                put("show_relate_goods", 1); put("pagesize", 300); put("allplatform", 1)
                put("show_cover", 1); put("type", 0); put("token", cred.token); put("page", 1)
            }, plat = false)
            val list = obj.dict("data").dicts("info")
            if (list.isEmpty())
                throw APIError("酷狗歌单歌曲为空（status=${obj.str("status")} error_code=${obj.str("error_code")}）")
            return list.map { kgSong(it) }
        }
        val obj = Http.json(
            "https://mobilecdn.kugou.com/api/v3/special/song?version=9108&specialid=$id&plat=0&pagesize=-1&area_code=1&page=1&with_res_tag=1",
            c, "http://m.kugou.com/",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1")
        val list = obj.dict("data").dicts("info")
        if (list.isEmpty()) throw APIError("酷狗歌单歌曲为空（status=${obj.str("status")}）")
        return list.map { kgSong(it) }
    }

    // 汽水
    fun sodaDeviceId(): String {
        val v = Prefs.getString("sodaDeviceId")
        if (v.isNotEmpty()) return v
        val nv = Random.nextLong(1_000_000_000_000_000L, 9_999_999_999_999_999L).toString()
        Prefs.putString("sodaDeviceId", nv)
        return nv
    }

    fun sodaSessionCookie(c: String): String {
        val jar = cookieDict(c)
        val keep = listOf("sessionid", "sessionid_ss", "sid_tt", "sid_guard", "ttwid", "uid_tt", "uid_tt_ss")
        val parts = keep.mapNotNull { k -> jar[k]?.let { "$k=$it" } }
        return if (parts.isEmpty()) c else parts.joinToString("; ")
    }

    fun sodaHTTP(path: String, extra: List<Pair<String, String>>, c: String): JSONObject {
        val webPairs = listOf("aid" to "386088", "device_platform" to "web", "channel" to "pc_web")
        val pcPairs = listOf("aid" to "386088", "app_name" to "luna_pc", "region" to "cn",
            "geo_region" to "cn", "os_region" to "cn", "device_id" to sodaDeviceId(),
            "iid" to "27960026095955", "version_name" to "3.7.0", "version_code" to "30070000",
            "channel" to "official", "ac" to "wifi", "tz_name" to "Asia/Shanghai",
            "device_platform" to "windows", "device_type" to "Windows", "os_version" to "Windows 11")
        data class Variant(val pairs: List<Pair<String, String>>, val cookie: String,
                           val ua: String, val referer: String)
        val variants = listOf(
            Variant(webPairs, c, Http.CHROME_UA, "https://www.qishui.com/"),
            Variant(webPairs, sodaSessionCookie(c), Http.CHROME_UA, "https://www.qishui.com/"),
            Variant(pcPairs, sodaSessionCookie(c), "LunaPC/3.7.0(452316191)", "")
        )
        val saved = Prefs.getInt("sodaVariant", 0)
        val order = if (saved in 0..2) listOf(saved) + listOf(0, 1, 2).filter { it != saved }
                    else listOf(0, 1, 2)
        val errs = mutableListOf<String>()
        for (vi in order) {
            val v = variants[vi]
            val qs = (v.pairs + extra).joinToString("&") { "${qEnc(it.first)}=${qEnc(it.second)}" }
            try {
                val obj = Http.json("https://api.qishui.com$path?$qs", v.cookie, v.referer, v.ua,
                    headers = mapOf("Accept" to "application/json"))
                val code = obj.intVal("status_code")
                if (code == 0) { Prefs.putInt("sodaVariant", vi); return obj }
                errs.add("$code ${obj.dict("status_info").str("status_msg")}")
            } catch (e: Exception) { errs.add(e.message ?: "") }
        }
        throw APIError("汽水接口被拒（${errs.joinToString("；")}）。登录可能过期，账号页退出汽水重新扫码登录再试")
    }

    private fun sodaCover(d: JSONObject): String {
        val urls = d.dict("url_cover").optJSONArray("urls") ?: return ""
        return if (urls.length() > 0) urls.optString(0) else ""
    }

    private fun sodaPlaylistList(obj: JSONObject): List<JSONObject> {
        var list = obj.dicts("playlists")
        if (list.isEmpty()) list = obj.dict("data").dicts("playlists")
        if (list.isEmpty()) list = obj.dicts("collection_playlists")
        if (list.isEmpty()) list = obj.dicts("items")
        return list.map { d ->
            val pl = d.dict("entity").optJSONObject("playlist")
            when {
                pl != null -> pl
                d.has("playlist") && d.str("id").isEmpty() -> d.dict("playlist")
                else -> d
            }
        }.filter { it.str("id").isNotEmpty() }
    }

    private fun sodaMapPlaylists(list: List<JSONObject>): List<PlaylistInfo> = list.map { d ->
        PlaylistInfo("qs-${d.str("id")}", d.str("id"),
            d.str("title").ifEmpty { d.str("public_title") }.ifEmpty { d.str("name") },
            sodaCover(d),
            if (d.has("count_tracks")) d.intVal("count_tracks")
            else d.dict("resource_cnt").intVal("track_cnt"), "汽水")
    }

    private fun sodaPlaylists(c: String): List<PlaylistInfo> {
        val errs = mutableListOf<String>()
        try {
            val obj = sodaHTTP("/luna/pc/me/collection/playlist",
                listOf("cursor" to "", "count" to "50"), c)
            val list = sodaPlaylistList(obj)
            if (list.isNotEmpty()) return sodaMapPlaylists(list)
            errs.add("收藏歌单为空")
        } catch (e: Exception) { errs.add(e.message ?: "") }
        val me = sodaHTTP("/luna/pc/me", emptyList(), c)
        var uid = me.dict("my_info").str("id")
        if (uid.isEmpty()) uid = me.dict("user").str("id")
        if (uid.isEmpty()) uid = me.dict("data").dict("my_info").str("id")
        if (uid.isEmpty())
            throw APIError("汽水没拿到账号 id（${errs.joinToString("；")}），退出重新扫码登录")
        val obj = sodaHTTP("/luna/pc/user/playlist",
            listOf("user_id" to uid, "cursor" to "", "count" to "50"), c)
        val list = sodaPlaylistList(obj)
        if (list.isEmpty()) throw APIError("汽水歌单为空")
        return sodaMapPlaylists(list)
    }

    private fun sodaTracks(c: String, id: String): List<Song> {
        val obj = sodaHTTP("/luna/pc/playlist/detail",
            listOf("playlist_id" to id, "cursor" to "", "cnt" to "100"), c)
        var resources = obj.dicts("media_resources")
        if (resources.isEmpty()) resources = obj.dict("playlist").dicts("media_resources")
        val out = mutableListOf<Song>()
        for (item in resources) {
            if (item.str("type") != "track" && !item.has("entity")) continue
            val entity = item.dict("entity")
            val wrapper = entity.dict("track_wrapper")
            val t = wrapper.dict("track")
            if (t.str("id").isEmpty()) continue
            val album = t.dict("album")
            val dur = t.intVal("duration")
            out.add(Song(id = "qs${t.str("id")}", title = t.str("name"),
                artist = t.dicts("artists").joinToString("/") { it.str("name") },
                album = album.str("name"), colors = colors("汽水"), platform = "汽水",
                source = "qs", rawId = t.str("id"), img = sodaCover(album),
                durationSec = if (dur > 10000) dur / 1000.0 else dur.toDouble(),
                addedAt = addedAt(listOf(item, entity, wrapper, t))))
        }
        if (out.isEmpty()) throw APIError("汽水歌单歌曲为空")
        return out
    }

    // 头像
    fun findAvatar(v: Any?): String {
        if (v is JSONObject) {
            for (k in listOf("avatarUrl", "avatar_url", "avatar", "head_img", "headImg",
                "pic", "imgurl", "img_url")) {
                val u = v.str(k)
                if (u.startsWith("http")) return u
                val sub = v.optJSONObject(k)
                val urls = sub?.optJSONArray("urls")
                if (urls != null && urls.length() > 0) {
                    val first = urls.optString(0)
                    if (first.startsWith("http")) return first
                }
            }
            for (k in listOf("profile", "my_info", "data", "user", "userinfo", "user_info")) {
                val u = findAvatar(v.optJSONObject(k))
                if (u.isNotEmpty()) return u
            }
        }
        return ""
    }

    fun fetchAvatar(platform: String): String {
        val c = cookie(platform)
        if (c.isEmpty()) return ""
        return try {
            when (platform) {
                "网易云" -> findAvatar(Http.json("https://music.163.com/api/nuser/account/get",
                    c, "https://music.163.com/"))
                "QQ音乐" -> {
                    val uin = qqUin(c)
                    if (uin.length >= 5) "https://q1.qlogo.cn/g?b=qq&nk=$uin&s=100" else ""
                }
                "酷狗" -> {
                    val cred = kgCreds(c)
                    if (cred.userid.isEmpty() || cred.token.isEmpty()) ""
                    else findAvatar(kgGateway("/v3/get_my_info", c, JSONObject().apply {
                        put("userid", cred.userid); put("token", cred.token)
                    }, plat = false, router = "user.service.kugou.com"))
                }
                else -> findAvatar(sodaHTTP("/luna/pc/me", emptyList(), c))
            }
        } catch (e: Exception) { "" }
    }
}

object LyricsAPI {
    // 统一歌词解析（与 iOS 一致）。修掉旧版对不上的来源：
    // 1) [offset:+/-ms] 旧版直接忽略，整首平移；按 LRC 约定正值提前：
    //    有效时间 = 标签时间 - offset/1000，下限 0，offset 可出现在任意行、最后一个生效。
    // 2) 时间戳格式旧版只认 [mm:ss.xx] 两段：[mm:ss:xx]（QQ/酷狗冒号百分秒）、
    //    [hh:mm:ss.xx]、[mm:ss] 整行被丢，段落就缺句跟不上。现在全认，
    //    小数按位数缩放（.5=500ms、.05=50ms、.005=5ms），整数毫秒运算不丢精度。
    // 3) 逐字歌词：增强 LRC 的 <mm:ss.xx>字、酷狗 KRC 的 <off,dur,0>字、
    //    QQ QRC 的 字(start,dur)、网易 YRC 的 (start,dur,0)字，旧版把标签
    //    原样显示且句首取不到。现在剥标签、留逐字起止时间供句内染色。
    // 4) 空文本时间行（间奏标记）旧版丢弃，上一句一直高亮到下一句；
    //    现在用作上一句句尾。行首空格/BOM、HTML 实体也一并处理。
    private val offsetRe = Regex("""(?i)\[offset:\s*([+-]?\d+(?:\.\d+)?)\s*]""")
    private val wordTagRe = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    private val krcWordRe = Regex("""<(\d+),(\d+)(?:,\d+)?>""")
    private val yrcWordRe = Regex("""\((\d+),(\d+),\d+\)""")
    private val qrcWordRe = Regex("""\((\d+),(\d+)\)""")

    private fun fracMs(frac: String?): Long {
        if (frac.isNullOrEmpty()) return 0
        val f = if (frac.length > 3) frac.substring(0, 3) else frac
        return f.toLong() * when (f.length) { 1 -> 100; 2 -> 10; else -> 1 }
    }

    // 单个时间标签内容 -> 毫秒；认不出返回 null（元数据标签 ti/ar/al 等）
    private fun tagMs(tag: String): Long? {
        val t = tag.trim()
        // [startMs,durMs] 逐字行首（KRC/QRC/YRC），句首取 startMs
        if (t.contains(',')) {
            val parts = t.split(',')
            if (parts.size == 2) {
                val a = parts[0].trim().toLongOrNull()
                val b = parts[1].trim().toLongOrNull()
                if (a != null && b != null) return a
            }
            return null
        }
        val parts = t.split(':')
        return when (parts.size) {
            2 -> { // mm:ss[.xx]
                val m = parts[0].toLongOrNull() ?: return null
                val secParts = parts[1].split('.')
                if (secParts.size > 2) return null
                val sec = secParts[0].toLongOrNull() ?: return null
                if (secParts.size == 2 && secParts[1].any { !it.isDigit() }) return null
                (m * 60 + sec) * 1000 + fracMs(secParts.getOrNull(1))
            }
            3 -> {
                if (parts[2].contains('.')) { // hh:mm:ss.xx
                    val h = parts[0].toLongOrNull() ?: return null
                    val m = parts[1].toLongOrNull() ?: return null
                    val secParts = parts[2].split('.')
                    if (secParts.size != 2) return null
                    val sec = secParts[0].toLongOrNull() ?: return null
                    if (secParts[1].any { !it.isDigit() }) return null
                    ((h * 60 + m) * 60 + sec) * 1000 + fracMs(secParts[1])
                } else { // mm:ss:xx 冒号百分秒（QQ/酷狗）
                    val m = parts[0].toLongOrNull() ?: return null
                    val sec = parts[1].toLongOrNull() ?: return null
                    if (parts[2].any { !it.isDigit() }) return null
                    (m * 60 + sec) * 1000 + fracMs(parts[2])
                }
            }
            else -> null
        }
    }

    private fun decodeEntities(s: String): String {
        if (!s.contains('&')) return s
        var out = s.replace("&nbsp;", " ").replace("&apos;", "'")
            .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
        out = Regex("""&#(\d+);""").replace(out) {
            it.groupValues[1].toIntOrNull()?.let { c -> c.toChar().toString() } ?: it.value
        }
        out = Regex("""&#x([0-9a-fA-F]+);""").replace(out) {
            it.groupValues[1].toIntOrNull(16)?.let { c -> c.toChar().toString() } ?: it.value
        }
        return out.replace("&amp;", "&")
    }

    // 从一行正文里剥逐字标签，返回 (纯文本, 逐字表)；无逐字标签时逐字表为空。
    // lineStartMs 供 KRC 相对偏移换算；shiftSec 为 offset 平移（秒，正值提前已取负）
    private fun stripWords(body: String, lineStartMs: Long,
                           shiftSec: Double): Pair<String, List<LyricWord>> {
        val words = mutableListOf<LyricWord>()
        fun addWord(startSec: Double, durSec: Double, text: String) {
            if (text.isEmpty()) return
            val st = maxOf(0.0, startSec + shiftSec)
            words.add(LyricWord(st, if (durSec > 0) st + durSec else 0.0, text))
        }
        when {
            krcWordRe.containsMatchIn(body) -> { // <offMs,durMs,0>字
                val sb = StringBuilder()
                var last = 0
                for (m in krcWordRe.findAll(body)) {
                    sb.append(body.substring(last, m.range.first))
                    val segStart = sb.length
                    // 字文本在标签之后、下一个标签之前，下轮循环时补；先记时间占位
                    addWord((lineStartMs + m.groupValues[1].toLong()) / 1000.0,
                        m.groupValues[2].toLong() / 1000.0, "\u0001$segStart")
                    last = m.range.last + 1
                }
                sb.append(body.substring(last))
                val text = sb.toString()
                // 占位换成真实字文本：按出现顺序切分纯文本
                val starts = words.map { it.text.substring(1).toInt() }
                val fixed = words.mapIndexed { i, w ->
                    val from = starts[i]
                    val to = if (i + 1 < starts.size) starts[i + 1] else text.length
                    LyricWord(w.start, w.end, text.substring(from, maxOf(from, to)))
                }.filter { it.text.isNotEmpty() }
                return text to fixed
            }
            yrcWordRe.containsMatchIn(body) -> { // (startMs,durMs,0)字
                val sb = StringBuilder()
                var last = 0
                var pending: Triple<Double, Double, Int>? = null
                for (m in yrcWordRe.findAll(body)) {
                    val before = body.substring(last, m.range.first)
                    sb.append(before)
                    pending?.let { (st, dur, from) ->
                        addWord(st, dur, sb.substring(from))
                    }
                    pending = Triple(m.groupValues[1].toLong() / 1000.0,
                        m.groupValues[2].toLong() / 1000.0, sb.length)
                    last = m.range.last + 1
                }
                sb.append(body.substring(last))
                pending?.let { (st, dur, from) -> addWord(st, dur, sb.substring(from)) }
                return sb.toString() to words
            }
            qrcWordRe.containsMatchIn(body) &&
                body.trimEnd().endsWith(')') -> { // 字(startMs,durMs)字(startMs,durMs)
                val sb = StringBuilder()
                var last = 0
                for (m in qrcWordRe.findAll(body)) {
                    val seg = body.substring(last, m.range.first)
                    sb.append(seg)
                    addWord(m.groupValues[1].toLong() / 1000.0,
                        m.groupValues[2].toLong() / 1000.0, seg)
                    last = m.range.last + 1
                }
                sb.append(body.substring(last))
                return sb.toString() to words
            }
            wordTagRe.containsMatchIn(body) -> { // <mm:ss.xx>字<mm:ss.xx>字
                val sb = StringBuilder()
                var last = 0
                var pending: Pair<Double, Int>? = null
                for (m in wordTagRe.findAll(body)) {
                    sb.append(body.substring(last, m.range.first))
                    pending?.let { (st, from) -> addWord(st, 0.0, sb.substring(from)) }
                    val ms = (m.groupValues[1].toLong() * 60 +
                        m.groupValues[2].toLong()) * 1000 + fracMs(m.groupValues[3])
                    pending = (ms / 1000.0) to sb.length
                    last = m.range.last + 1
                }
                sb.append(body.substring(last))
                pending?.let { (st, from) -> addWord(st, 0.0, sb.substring(from)) }
                return sb.toString() to words
            }
            else -> return body to emptyList()
        }
    }

    fun parseLRC(text: String): List<LyricLine> {
        val clean = text.removePrefix("\uFEFF")
        // offset 最后一个生效，应用到全部行（含它之前的行）
        val offsetMs = offsetRe.findAll(clean).lastOrNull()
            ?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val shiftSec = -offsetMs / 1000.0
        val out = mutableListOf<LyricLine>()
        val endMarks = mutableListOf<Double>() // 空文本行 = 上一句句尾
        for (raw in clean.split('\n')) {
            var rest = raw.trimEnd('\r').trimStart()
            val timesMs = mutableListOf<Long>()
            var lineDurMs = 0L
            while (rest.startsWith("[")) {
                val close = rest.indexOf(']')
                if (close < 0) break
                val tag = rest.substring(1, close)
                val ms = tagMs(tag)
                if (ms != null) {
                    timesMs.add(ms)
                    if (tag.contains(',')) lineDurMs =
                        tag.split(',').getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
                }
                rest = rest.substring(close + 1).trimStart()
            }
            if (timesMs.isEmpty()) continue
            val (plain, words) = stripWords(decodeEntities(rest), timesMs[0], shiftSec)
            val line = plain.trim()
            if (line.isEmpty()) {
                for (t in timesMs) endMarks.add(maxOf(0.0, t / 1000.0 + shiftSec))
                continue
            }
            for (t in timesMs) {
                val start = maxOf(0.0, t / 1000.0 + shiftSec)
                val end = if (lineDurMs > 0) start + lineDurMs / 1000.0 else 0.0
                // 多时间戳共用一行时逐字只对第一个时间戳成立，其余不带逐字
                out.add(LyricLine(start, line, end,
                    if (t == timesMs[0]) words else emptyList()))
            }
        }
        return finish(out, endMarks)
    }

    // 排序、去重、补句尾：句尾 = 已有 end / 空行标记 / 下一句句首（取最小的合理值）
    fun finish(lines: List<LyricLine>, endMarks: List<Double> = emptyList()): List<LyricLine> {
        val sorted = lines.sortedBy { it.time }
            .distinctBy { "${it.time}|${it.text}" }
        val marks = endMarks.sorted()
        return sorted.mapIndexed { i, line ->
            val nextStart = sorted.getOrNull(i + 1)?.time ?: 0.0
            var end = line.end
            val mark = marks.firstOrNull { it > line.time + 0.05 }
            if (mark != null && (end <= line.time || mark < end)) end = mark
            if (end <= line.time && nextStart > line.time) end = nextStart
            // 逐字句尾补齐：无 dur 的字以下一字句首为尾，末字以句尾为尾
            val words = line.words.mapIndexed { j, w ->
                val wEnd = when {
                    w.end > w.start -> w.end
                    j + 1 < line.words.size -> line.words[j + 1].start
                    end > w.start -> end
                    else -> w.start + 0.3
                }
                if (wEnd == w.end) w else LyricWord(w.start, wEnd, w.text)
            }
            if (end == line.end && words === line.words) line
            else LyricLine(line.time, line.text, end, words)
        }
    }

    // ---- credits-only / 空歌词判定 ----
    // 有些歌平台只回制作信息（作词/作曲/编曲/制作人…），没有正文。
    // 制作行可以留在正文歌词开头，但只有制作行不算有歌词，要换源补抓。
    private val creditColonRe = Regex(
        """(?i)^[\[【(（]?\s*((音乐|总|执行)?制作人?|作词|作曲|编曲|词曲|监制|混音师?|录音师?|母带(工程师)?|出品(公司)?|发行(公司)?|统筹|策划|宣传|吉他|贝斯|鼓手|键盘|弦乐|和声|伴唱|版权(所有)?|厂牌|op|sp|词|曲)(\s*[/、&+]\s*((音乐|总|执行)?制作人?|作词|作曲|编曲|词曲|监制|混音师?|录音师?|母带(工程师)?|出品(公司)?|发行(公司)?|统筹|策划|宣传|吉他|贝斯|鼓手|键盘|弦乐|和声|伴唱|op|sp|词|曲))*\s*(编写|设计)?\s*[:：]""")
    private val creditSpaceRe = Regex(
        """^(作词|作曲|编曲|词曲|制作人|混音|录音|母带|出品|发行)\s+\S.{0,23}$""")
    private val creditEnRe = Regex(
        """(?i)^(lyrics?|composed|composer|arranged|arranger|produced|producer|mixing|mastering|recording|engineer|vocals?|guitar|bass|drums?|keyboard|strings|chorus|written|music|words)(\s+(by|and|&))*\s*[:：]""")
    private val creditEnByRe = Regex(
        """(?i)^(produced|written|composed|arranged)\s+by\s+\S""")

    fun isCreditLine(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (creditColonRe.containsMatchIn(t)) return true
        if (creditEnRe.containsMatchIn(t)) return true
        if (creditEnByRe.containsMatchIn(t)) return true
        // 无冒号的「作词 xxx」短行也算制作行；带句号的长句是正文不误杀
        if (!t.contains('。') && !t.contains('！') && !t.contains('？') &&
            creditSpaceRe.matches(t)) return true
        // 纯音乐标记行不算正文
        if (t.contains("纯音乐") && t.length <= 30) return true
        if (t.equals("instrumental", true)) return true
        return false
    }

    // 正文判定：去掉制作行后至少 3 行、有效字数至少 12，才算有歌词
    fun hasBody(lines: List<LyricLine>): Boolean {
        val body = lines.filter { !isCreditLine(it.text) }
        if (body.size < 3) return false
        val chars = body.sumOf { line -> line.text.count { it.isLetterOrDigit() } }
        return chars >= 12
    }

    // 同一平台多个版本（逐字/普通）时优先有正文的；都没有正文时回
    // 第一个非空（可能是 credits-only，交给上层换源，不直接显示）
    private fun pickBest(vararg variants: List<LyricLine>): List<LyricLine> {
        for (v in variants) if (hasBody(v)) return v
        for (v in variants) if (v.isNotEmpty()) return v
        return emptyList()
    }

    fun fetch(song: Song): List<LyricLine> = fetchChecked(song, 20000) ?: emptyList()

    // 返回 null = 请求失败（断网/接口拒），与「请求成功但没歌词」区分，
    // 负缓存只记后者，免得断网一次 7 天没歌词
    private fun fetchChecked(song: Song, timeoutMs: Int): List<LyricLine>? {
        val cookie = PlatformAPI.cookie(song.platform)
        return try {
            when (song.source) {
                "wy" -> {
                    val obj = Http.json(
                        "https://music.163.com/api/song/lyric?id=${song.rawId}&lv=1&kv=1&tv=-1&yv=1",
                        cookie, "https://music.163.com/", timeoutMs = timeoutMs)
                    // 逐字 YRC 优先，但 YRC 只有制作信息、正文在 LRC 时要用 LRC
                    pickBest(parseLRC(obj.dict("yrc").str("lyric")),
                        parseLRC(obj.dict("lrc").str("lyric")))
                }
                "tx" -> {
                    val obj = Http.json(
                        "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=${song.rawId}&format=json&nobase64=1&g_tk=5381",
                        cookie, "https://y.qq.com/", timeoutMs = timeoutMs)
                    pickBest(parseLRC(obj.str("qrc")), parseLRC(obj.str("lyric")))
                }
                "kg" -> {
                    val kw = qEnc("${song.artist} - ${song.title}")
                    val ms = (song.durationSec * 1000).toInt()
                    val r = Http.request(
                        "https://m.kugou.com/app/i/krc.php?cmd=100&keyword=$kw&hash=${song.hash}&timelength=$ms",
                        timeoutMs = timeoutMs)
                    parseLRC(r.text)
                }
                "qs" -> {
                    val obj = PlatformAPI.sodaHTTP("/luna/pc/track/lyric",
                        listOf("track_id" to song.rawId), cookie)
                    var text = obj.str("lyric")
                    if (text.isEmpty()) text = obj.dict("lyric_info").str("lyric")
                    val parsed = if (text.isNotEmpty()) parseLRC(text) else emptyList()
                    // sentences 的 start_time/end_time 是毫秒（旧版 >10000 才除
                    // 1000，前 10 秒的句子被当成几千秒，整段跟不上）；带小数
                    // 的才是秒。旧版还没排序，indexOfLast 假设有序也会错位。
                    fun secOf(d: JSONObject, vararg keys: String): Double {
                        for (k in keys) {
                            if (!d.has(k)) continue
                            val v = d.optDouble(k, Double.NaN)
                            if (v.isNaN() || v < 0) continue
                            return if (v == v.toLong().toDouble()) v / 1000.0 else v
                        }
                        return -1.0
                    }
                    var sentenceObjs = obj.dicts("sentences")
                    if (sentenceObjs.isEmpty())
                        sentenceObjs = obj.dict("lyric_info").dicts("sentences")
                    val sentenceLines = finish(sentenceObjs.mapNotNull { d ->
                        val t = decodeEntities(
                            d.str("text").ifEmpty { d.str("sentence") }).trim()
                        val start = secOf(d, "start_time", "startTime", "start")
                        if (t.isEmpty() || start < 0) null else {
                            val end = secOf(d, "end_time", "endTime", "end")
                            val words = d.dicts("words").mapNotNull { w ->
                                val wt = decodeEntities(w.str("text")
                                    .ifEmpty { w.str("word") })
                                val ws = secOf(w, "start_time", "startTime", "start")
                                val we = secOf(w, "end_time", "endTime", "end")
                                if (wt.isEmpty() || ws < 0) null
                                else LyricWord(ws, if (we > ws) we else 0.0, wt)
                            }
                            LyricLine(start, t, if (end > start) end else 0.0, words)
                        }
                    })
                    pickBest(parsed, sentenceLines)
                }
                else -> emptyList()
            }
        } catch (e: Exception) { null }
    }

    // ---- 换源补抓：本平台空/credits-only 时去其他平台搜同名同歌手 ----
    data class FallbackResult(
        val lines: List<LyricLine>,
        val fromFallback: Boolean,  // 歌词来自其他平台（要持久缓存）
        val exhausted: Boolean,     // false = 中途切歌放弃，结果不完整不缓存
        val anyResponse: Boolean    // 至少一个平台请求成功（负缓存门槛）
    )

    private fun platformName(source: String): String = when (source) {
        "wy" -> "网易云"
        "tx" -> "QQ音乐"
        "kg" -> "酷狗"
        else -> "汽水"
    }

    private fun idStr(d: JSONObject, key: String): String =
        d.str(key).removeSuffix(".0")

    // 各平台公开搜索（带已登录 cookie，没有也能搜）；null = 请求失败。
    // 汽水 PC 搜索需签名 header、无已验证接口，不作补抓目标；汽水歌曲
    // 本身 credits-only 时由这里换到网易云/QQ/酷狗。
    private fun searchCandidates(source: String, keyword: String): List<Song>? {
        val platform = platformName(source)
        val cookie = PlatformAPI.cookie(platform)
        val kw = qEnc(keyword)
        return try {
            when (source) {
                "wy" -> {
                    val obj = Http.json(
                        "https://music.163.com/api/cloudsearch/pc?s=$kw&type=1&offset=0&limit=20",
                        cookie, "https://music.163.com/", timeoutMs = 8000)
                    obj.dict("result").dicts("songs").mapNotNull { d ->
                        val id = idStr(d, "id")
                        if (id.isEmpty() || id == "0") null else {
                            val al = if (d.has("al")) d.dict("al") else d.dict("album")
                            val durMs = if (d.intVal("dt") > 0) d.intVal("dt")
                                        else d.intVal("duration")
                            Song(id = "wy$id", title = d.str("name"),
                                artist = (if (d.has("ar")) d.dicts("ar")
                                          else d.dicts("artists"))
                                    .joinToString("/") { it.str("name") },
                                album = al.str("name"),
                                colors = PlatformAPI.colors(platform),
                                platform = platform, source = "wy", rawId = id,
                                durationSec = durMs / 1000.0)
                        }
                    }
                }
                "tx" -> {
                    val obj = Http.json(
                        "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?ct=24&qqmusic_ver=1298&new_json=1&remoteplace=txt.yqq.song&t=0&aggr=1&cr=1&catZhida=1&lossless=0&flag_qc=0&p=1&n=20&w=$kw&g_tk=5381&format=json&inCharset=utf8&outCharset=utf-8&platform=yqq.json&needNewCode=0",
                        cookie, "https://y.qq.com/", timeoutMs = 8000)
                    obj.dict("data").dict("song").dicts("list").mapNotNull { d ->
                        val mid = d.str("mid").ifEmpty { d.str("songmid") }
                        if (mid.isEmpty()) null else Song(
                            id = "tx$mid",
                            title = d.str("name").ifEmpty { d.str("songname") }
                                .ifEmpty { d.str("title") },
                            artist = d.dicts("singer").joinToString("/") { it.str("name") },
                            album = d.dict("album").str("name")
                                .ifEmpty { d.str("albumname") },
                            colors = PlatformAPI.colors(platform),
                            platform = platform, source = "tx", rawId = mid,
                            hash = d.dict("file").str("media_mid")
                                .ifEmpty { d.str("media_mid") },
                            durationSec = d.intVal("interval").toDouble())
                    }
                }
                "kg" -> {
                    val obj = Http.json(
                        "https://mobilecdn.kugou.com/api/v3/search/song?format=json&keyword=$kw&page=1&pagesize=20&showtype=1",
                        cookie, "http://m.kugou.com/", timeoutMs = 8000)
                    obj.dict("data").dicts("info").mapNotNull { d ->
                        val hash = d.str("hash").ifEmpty { d.str("Hash") }
                        if (hash.isEmpty()) null else {
                            val dur = d.intVal("duration")
                            Song(id = "kg$hash",
                                title = d.str("songname").ifEmpty { d.str("filename") },
                                artist = d.str("singername")
                                    .ifEmpty { d.str("author_name") },
                                album = d.str("album_name")
                                    .ifEmpty { d.str("albumname") },
                                colors = PlatformAPI.colors(platform),
                                platform = platform, source = "kg",
                                rawId = idStr(d, "album_audio_id")
                                    .ifEmpty { idStr(d, "audio_id") },
                                hash = hash,
                                durationSec = if (dur > 10000) dur / 1000.0
                                              else dur.toDouble())
                        }
                    }
                }
                else -> emptyList()
            }
        } catch (e: Exception) { null }
    }

    private fun normalizeName(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    // 核心歌名：剥 feat、尾部括号（Live/伴奏/Remix）和 " - xxx" 后缀
    private fun coreTitle(s: String): String {
        var t = Regex("""(?i)[\s\-–—]*(feat\.?|ft\.?)\s+.*$""").replace(s.trim(), "")
        var prev: String
        do {
            prev = t
            t = Regex("""[\s\-–—]*[\(\[（【][^\)\]）】]*[\)\]）】]\s*$""")
                .replace(t, "").trim()
        } while (t != prev)
        val dash = t.indexOf(" - ")
        if (dash > 0) t = t.substring(0, dash).trim()
        return normalizeName(t)
    }

    private fun artistTokens(s: String): List<String> =
        s.split(Regex("""[/、,&，;；+]|(?i)\bfeat\.?\b|\bft\.?\b"""))
            .map { normalizeName(it) }.filter { it.isNotEmpty() }

    // 歌名+歌手+时长三重校验防串歌，null = 不合格；合格按分排序，
    // 时长越接近分越高。effectiveDurationSec 用实际音频时长（比平台
    // 标注更贴正在播的版本），拿不到时退回平台标注。
    private fun matchScore(song: Song, cand: Song,
                           effectiveDurationSec: Double): Int? {
        val tFull = normalizeName(song.title)
        val cFull = normalizeName(cand.title)
        if (tFull.isEmpty() || cFull.isEmpty()) return null
        val core = coreTitle(song.title)
        val titleScore = when {
            tFull == cFull -> 100
            core.isNotEmpty() && core == coreTitle(cand.title) -> 85
            (tFull.contains(cFull) || cFull.contains(tFull)) &&
                minOf(tFull.length, cFull.length) >= 2 &&
                minOf(tFull.length, cFull.length).toDouble() /
                    maxOf(tFull.length, cFull.length) >= 0.6 -> 60
            else -> return null
        }
        val aTokens = artistTokens(song.artist)
        val cTokens = artistTokens(cand.artist)
        val artistScore = when {
            aTokens.isEmpty() || cTokens.isEmpty() -> 40
            aTokens.any { a -> cTokens.any { c ->
                a == c || (minOf(a.length, c.length) >= 2 &&
                    (a.contains(c) || c.contains(a)))
            } } -> 100
            else -> 0
        }
        val durDiff = if (effectiveDurationSec > 0 && cand.durationSec > 0)
            kotlin.math.abs(effectiveDurationSec - cand.durationSec) else -1.0
        if (durDiff > 15) return null
        val durScore = when {
            durDiff < 0 -> 40
            durDiff <= 2 -> 100
            durDiff <= 5 -> 80
            durDiff <= 10 -> 55
            else -> 30
        }
        // 歌手对不上只放行「歌名全等+时长差≤2秒」（歌手名异写/中英文名）
        if (artistScore == 0 && !(titleScore == 100 && durDiff in 0.0..2.0))
            return null
        // 歌名只是包含关系时要求歌手对上且时长差≤5秒
        if (titleScore == 60 && !(artistScore == 100 && durDiff in 0.0..5.0))
            return null
        val albumBonus = if (song.album.isNotBlank() &&
            normalizeName(song.album) == normalizeName(cand.album)) 30 else 0
        return titleScore * 3 + artistScore * 2 + durScore * 2 + albumBonus
    }

    // 本平台有正文直接用；空/credits-only 按 网易云→QQ→酷狗 顺序换源
    // （跳过本平台），每平台试匹配分最高的 3 个候选，第一个有正文的胜出。
    // 补抓歌词与本平台歌词走同一解析（offset/逐字已在 parseLRC 烘好），
    // 上层 setLyricBase 的时长比缩放/自动校准口径不变。
    fun fetchWithFallback(song: Song, effectiveDurationSec: Double,
                          shouldContinue: () -> Boolean = { true },
                          onStage: (String) -> Unit = {}): FallbackResult {
        val own = fetchChecked(song, 12000)
        if (own != null && hasBody(own))
            return FallbackResult(own, false, true, true)
        var anyResponse = own != null
        val effDur = if (effectiveDurationSec > 30) effectiveDurationSec
                     else song.durationSec
        onStage("本平台无正文歌词，换源补抓中…")
        for (source in listOf("wy", "tx", "kg")) {
            if (source == song.source) continue
            if (!shouldContinue())
                return FallbackResult(emptyList(), false, false, anyResponse)
            val keywords = mutableListOf<String>()
            val kw1 = listOf(song.title, song.artist)
                .filter { it.isNotBlank() }.joinToString(" ")
            if (kw1.isNotBlank()) keywords.add(kw1)
            // 歌手名异写可能让「歌名+歌手」搜不到合格候选，再用纯歌名搜一次
            if (song.title.isNotBlank() && song.title != kw1)
                keywords.add(song.title)
            for (kw in keywords) {
                if (!shouldContinue())
                    return FallbackResult(emptyList(), false, false, anyResponse)
                val found = searchCandidates(source, kw) ?: continue
                anyResponse = true
                val ranked = found.mapNotNull { cand ->
                    matchScore(song, cand, effDur)?.let { cand to it }
                }.sortedByDescending { it.second }.take(3)
                if (ranked.isEmpty()) continue
                for ((cand, _) in ranked) {
                    if (!shouldContinue())
                        return FallbackResult(emptyList(), false, false, anyResponse)
                    val lines = fetchChecked(cand, 8000)
                    if (lines != null) anyResponse = true
                    if (lines != null && hasBody(lines))
                        return FallbackResult(lines, true, true, true)
                }
                break
            }
        }
        return FallbackResult(emptyList(), false, true, anyResponse)
    }
}
