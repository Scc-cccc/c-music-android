package com.az.cmusic.player

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

// 歌曲缓存：播放过的下载到本地，下次直接走本地。开关/上限/清理与 iOS 一致
object SongCache {
    val limitOptions = listOf(200, 500, 1024, 2048, 5120, 8192, 10240, 0)
    var enabled: Boolean
        get() = Prefs.getBool("cacheEnabled", true)
        set(v) { Prefs.putBool("cacheEnabled", v) }
    var limitMB: Int
        get() = Prefs.getInt("cacheLimitMB", 0)
        set(v) { Prefs.putInt("cacheLimitMB", v); trim() }

    private lateinit var dir: File
    private val downloading = mutableSetOf<String>()
    private val io = Executors.newCachedThreadPool()

    fun init(ctx: Context) {
        dir = File(ctx.cacheDir, "songcache").apply { mkdirs() }
    }

    private fun key(song: Song, quality: String): String =
        (song.platform + "_" + song.id + "_" + quality).replace(Regex("[^A-Za-z0-9_.-]"), "_")

    fun localFile(song: Song, quality: String): File? {
        if (!enabled || !::dir.isInitialized) return null
        val prefix = key(song, quality)
        val f = dir.listFiles()?.firstOrNull { it.name.startsWith(prefix) && it.length() > 10_000 }
        if (f != null) f.setLastModified(System.currentTimeMillis())
        return f
    }

    fun cache(song: Song, url: String, quality: String) {
        if (!enabled || !::dir.isInitialized) return
        val prefix = key(song, quality)
        synchronized(downloading) {
            if (downloading.contains(prefix)) return
            downloading.add(prefix)
        }
        io.execute {
            try {
                if (localFile(song, quality) != null) return@execute
                val ext = when {
                    url.contains(".flac", true) -> "flac"
                    url.contains(".m4a", true) -> "m4a"
                    url.contains(".ogg", true) -> "ogg"
                    else -> "mp3"
                }
                val tmp = File(dir, "$prefix.tmp")
                val r = Http.request(url, ua = Http.DESKTOP_UA, timeoutMs = 60000)
                if (r.code == 200 && r.body.size > 10_000) {
                    val limitBytes = if (limitMB > 0) limitMB.toLong() * 1024 * 1024 else 0L
                    if (limitBytes == 0L || r.body.size <= limitBytes) {
                        tmp.writeBytes(r.body)
                        tmp.renameTo(File(dir, "$prefix.$ext"))
                        trim()
                    }
                }
            } catch (e: Exception) {
            } finally {
                synchronized(downloading) { downloading.remove(prefix) }
            }
        }
    }

    fun stats(): Pair<Int, Long> {
        if (!::dir.isInitialized) return 0 to 0L
        val files = dir.listFiles()?.filter { !it.name.endsWith(".tmp") } ?: emptyList()
        return files.size to files.sumOf { it.length() }
    }

    fun sizeText(): String {
        val bytes = stats().second
        return when {
            bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(bytes / 1024.0 / 1024 / 1024)
            bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
            bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
            else -> "$bytes B"
        }
    }

    fun clear() {
        if (!::dir.isInitialized) return
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun trim() {
        if (!::dir.isInitialized || limitMB <= 0) return
        val limitBytes = limitMB.toLong() * 1024 * 1024
        val files = (dir.listFiles()?.filter { !it.name.endsWith(".tmp") } ?: emptyList())
            .sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= limitBytes) break
            total -= f.length()
            f.delete()
        }
    }
}
