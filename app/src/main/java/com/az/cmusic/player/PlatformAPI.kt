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
    fun parseLRC(text: String): List<LyricLine> {
        val out = mutableListOf<LyricLine>()
        for (raw in text.split("\n")) {
            var rest = raw
            val times = mutableListOf<Double>()
            while (rest.startsWith("[")) {
                val close = rest.indexOf(']')
                if (close < 0) break
                val tag = rest.substring(1, close)
                val parts = tag.split(":")
                if (parts.size == 2) {
                    val m = parts[0].toDoubleOrNull(); val sec = parts[1].toDoubleOrNull()
                    if (m != null && sec != null) times.add(m * 60 + sec)
                }
                rest = rest.substring(close + 1)
            }
            val line = rest.trim()
            if (line.isEmpty() || times.isEmpty()) continue
            for (t in times) out.add(LyricLine(t, line))
        }
        return out.sortedBy { it.time }
    }

    fun fetch(song: Song): List<LyricLine> {
        val cookie = PlatformAPI.cookie(song.platform)
        return try {
            when (song.source) {
                "wy" -> {
                    val obj = Http.json(
                        "https://music.163.com/api/song/lyric?id=${song.rawId}&lv=1&kv=1&tv=-1",
                        cookie, "https://music.163.com/")
                    parseLRC(obj.dict("lrc").str("lyric"))
                }
                "tx" -> {
                    val obj = Http.json(
                        "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=${song.rawId}&format=json&nobase64=1&g_tk=5381",
                        cookie, "https://y.qq.com/")
                    parseLRC(obj.str("lyric"))
                }
                "kg" -> {
                    val kw = qEnc("${song.artist} - ${song.title}")
                    val ms = (song.durationSec * 1000).toInt()
                    val r = Http.request(
                        "https://m.kugou.com/app/i/krc.php?cmd=100&keyword=$kw&hash=${song.hash}&timelength=$ms")
                    parseLRC(r.text)
                }
                "qs" -> {
                    val obj = PlatformAPI.sodaHTTP("/luna/pc/track/lyric",
                        listOf("track_id" to song.rawId), cookie)
                    var text = obj.str("lyric")
                    if (text.isEmpty()) text = obj.dict("lyric_info").str("lyric")
                    if (text.isEmpty()) {
                        obj.dicts("sentences").mapNotNull { d ->
                            val t = d.str("text").ifEmpty { d.str("sentence") }
                            if (t.isEmpty()) null else {
                                val start = (if (d.has("start_time")) d.intVal("start_time")
                                             else d.intVal("startTime")).toDouble()
                                LyricLine(if (start > 10000) start / 1000 else start, t)
                            }
                        }
                    } else parseLRC(text)
                }
                else -> emptyList()
            }
        } catch (e: Exception) { emptyList() }
    }
}
