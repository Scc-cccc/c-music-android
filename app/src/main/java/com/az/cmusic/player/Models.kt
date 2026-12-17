package com.az.cmusic.player

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest

data class Song(
    var id: String = "",
    var title: String = "",
    var artist: String = "",
    var album: String = "",
    var colors: List<String> = listOf("312E81", "7C3AED", "0EA5E9"),
    var platform: String = "",
    var url: String? = null,
    var source: String = "",
    var rawId: String = "",
    var hash: String = "",
    var img: String = "",
    var durationSec: Double = 0.0,
    var addedAt: Double? = null,
    var queueSeq: Double? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("artist", artist); put("album", album)
        put("colors", JSONArray(colors)); put("platform", platform)
        put("source", source); put("rawId", rawId); put("hash", hash); put("img", img)
        put("durationSec", durationSec)
        addedAt?.let { put("addedAt", it) }
        queueSeq?.let { put("queueSeq", it) }
    }
    companion object {
        fun fromJson(o: JSONObject): Song {
            val cols = mutableListOf<String>()
            val ca = o.optJSONArray("colors")
            if (ca != null) for (i in 0 until ca.length()) cols.add(ca.optString(i))
            return Song(
                id = o.optString("id"), title = o.optString("title"),
                artist = o.optString("artist"), album = o.optString("album"),
                colors = if (cols.isEmpty()) listOf("312E81", "7C3AED", "0EA5E9") else cols,
                platform = o.optString("platform"), source = o.optString("source"),
                rawId = o.optString("rawId"), hash = o.optString("hash"),
                img = o.optString("img"), durationSec = o.optDouble("durationSec", 0.0),
                addedAt = if (o.has("addedAt")) o.optDouble("addedAt") else null,
                queueSeq = if (o.has("queueSeq")) o.optDouble("queueSeq") else null
            )
        }
    }
}

data class PlaylistInfo(
    var id: String = "", var rawId: String = "", var name: String = "",
    var cover: String = "", var count: Int = 0, var platform: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("rawId", rawId); put("name", name)
        put("cover", cover); put("count", count); put("platform", platform)
    }
    companion object {
        fun fromJson(o: JSONObject) = PlaylistInfo(
            o.optString("id"), o.optString("rawId"), o.optString("name"),
            o.optString("cover"), o.optInt("count"), o.optString("platform")
        )
    }
}

// 逐字时间（秒）：start/end 为该字/词的起止，text 为对应文字
data class LyricWord(val start: Double, val end: Double, val text: String)

// time=句首（已应用 [offset:]），end=句尾（0=未知，用下一句句首推），
// words=逐字时间（无逐字源时为空，按句内时间比例染色）
data class LyricLine(val time: Double, val text: String, val end: Double = 0.0,
                     val words: List<LyricWord> = emptyList())

class APIError(msg: String) : Exception(msg)

object Prefs {
    lateinit var sp: SharedPreferences
    fun init(ctx: Context) {
        if (!::sp.isInitialized) sp = ctx.applicationContext.getSharedPreferences("cmusic", Context.MODE_PRIVATE)
    }
    fun getString(k: String, def: String = ""): String = sp.getString(k, def) ?: def
    fun putString(k: String, v: String) { sp.edit().putString(k, v).apply() }
    fun getBool(k: String, def: Boolean = false): Boolean = sp.getBoolean(k, def)
    fun putBool(k: String, v: Boolean) { sp.edit().putBoolean(k, v).apply() }
    fun getInt(k: String, def: Int = 0): Int = sp.getInt(k, def)
    fun putInt(k: String, v: Int) { sp.edit().putInt(k, v).apply() }
    fun getFloat(k: String, def: Float = 0f): Float = sp.getFloat(k, def)
    fun putFloat(k: String, v: Float) { sp.edit().putFloat(k, v).apply() }
    fun getDouble(k: String, def: Double = 0.0): Double =
        java.lang.Double.longBitsToDouble(sp.getLong(k, java.lang.Double.doubleToRawLongBits(def)))
    fun putDouble(k: String, v: Double) { sp.edit().putLong(k, java.lang.Double.doubleToRawLongBits(v)).apply() }
    fun remove(k: String) { sp.edit().remove(k).apply() }
    fun getStringList(k: String): MutableList<String> {
        val s = getString(k)
        if (s.isEmpty()) return mutableListOf()
        return try {
            val a = JSONArray(s); MutableList(a.length()) { a.optString(it) }
        } catch (e: Exception) { mutableListOf() }
    }
    fun putStringList(k: String, v: List<String>) { putString(k, JSONArray(v).toString()) }
}

fun coverUrl(raw: String): String {
    var t = raw.trim()
    if (t.isEmpty()) return ""
    t = t.replace("{size}", "300")
    if (t.startsWith("//")) t = "https:$t"
    if (t.startsWith("http://")) t = "https://" + t.substring(7)
    if (t.contains("music.126.net") && !t.contains("?")) t += "?param=300y300"
    return t
}

fun qEnc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

fun md5Hex(s: String): String =
    MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

fun cookieDict(cookie: String): LinkedHashMap<String, String> {
    val out = LinkedHashMap<String, String>()
    for (part in cookie.split(";")) {
        val kv = part.split("=", limit = 2)
        if (kv.size == 2) out[kv[0].trim()] = kv[1].trim()
    }
    return out
}

fun cookieString(map: Map<String, String>): String =
    map.filter { it.value.isNotEmpty() }.entries.joinToString("; ") { "${it.key}=${it.value}" }

fun JSONObject.str(key: String): String {
    val v = opt(key) ?: return ""
    return if (v == JSONObject.NULL) "" else v.toString()
}
fun JSONObject.intVal(key: String): Int {
    val v = opt(key) ?: return 0
    return when (v) {
        is Number -> v.toInt()
        else -> v.toString().toDoubleOrNull()?.toInt() ?: 0
    }
}
fun JSONObject.dict(key: String): JSONObject = optJSONObject(key) ?: JSONObject()
fun JSONObject.dicts(key: String): List<JSONObject> {
    val a = optJSONArray(key) ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

fun sortedSongs(songs: List<Song>, mode: String, ascending: Boolean): List<Song> {
    val indexed = songs.withIndex().toList()
    return when (mode) {
        "title" -> indexed.sortedWith { a, b ->
            var c = a.value.title.compareTo(b.value.title, ignoreCase = true)
            if (c == 0) c = a.value.artist.compareTo(b.value.artist, ignoreCase = true)
            if (c != 0) (if (ascending) c else -c) else a.index.compareTo(b.index)
        }.map { it.value }
        "addedDate" -> {
            val dated = songs.count { it.addedAt != null }
            if (dated >= maxOf(2, songs.size / 2)) {
                indexed.sortedWith { a, b ->
                    val da = a.value.addedAt ?: 0.0; val db = b.value.addedAt ?: 0.0
                    if (da != db) (if (ascending) da.compareTo(db) else db.compareTo(da))
                    else a.index.compareTo(b.index)
                }.map { it.value }
            } else if (ascending) songs else songs.reversed()
        }
        else -> songs
    }
}

data class PlatformDef(val name: String, val url: String, val domain: String,
                       val loginCookies: List<String>, val hint: String)

val PLATFORMS = listOf(
    PlatformDef("网易云", "https://music.163.com/", "163.com", listOf("MUSIC_U"),
        "PC 版页面，点右上角登录，扫码或手机号登录"),
    PlatformDef("QQ音乐", "https://y.qq.com/", "qq.com", listOf("qqmusic_key", "qm_keyst", "p_skey"),
        "PC 版页面，点右上角登录，QQ/微信扫码"),
    PlatformDef("酷狗", "https://www.kugou.com/", "kugou.com", listOf("KuGoo", "token"),
        "PC 版页面，右上角点登录"),
    PlatformDef("汽水", "https://www.douyin.com/", "douyin.com", listOf("sessionid", "sessionid_ss", "sid_tt"),
        "汽水用抖音账号，PC 版抖音页面右上角登录")
)
