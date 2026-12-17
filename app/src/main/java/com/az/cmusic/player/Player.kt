package com.az.cmusic.player

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.media.audiofx.Equalizer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.media.audiofx.Visualizer
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.random.Random

data class EQPreset(val id: String, val label: String, val gains: List<Int>,
                    val width: Double = 0.0, val reverb: Double = 0.0)

object Player {
    val eqPresets = listOf(
        EQPreset("original", "原声", listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)),
        EQPreset("pop", "流行", listOf(-1, 2, 4, 4, 1, -1, -1, 0, 2, 3)),
        EQPreset("rock", "摇滚", listOf(5, 4, 2, 0, -1, 0, 2, 3, 4, 5)),
        EQPreset("jazz", "爵士", listOf(4, 3, 1, 2, -1, -1, 0, 1, 3, 4)),
        EQPreset("classical", "古典", listOf(4, 3, 2, 0, -1, -1, 0, 2, 3, 4)),
        EQPreset("bass", "低音增强", listOf(7, 6, 5, 3, 1, 0, 0, 0, 0, 0)),
        EQPreset("vocal", "人声", listOf(-2, -1, 0, 2, 4, 4, 3, 1, 0, -1)),
        EQPreset("electronic", "电子", listOf(6, 5, 2, 0, -1, 1, 0, 2, 4, 5)),
        EQPreset("surround", "全景环绕", listOf(4, 3, 1, 0, -1, -2, -1, 1, 3, 4), 0.9, 0.18),
        EQPreset("hifi", "HIFI现场", listOf(3, 2, 1, 0, 0, 1, 2, 3, 4, 3), 0.35, 0.10),
        EQPreset("concert", "演唱会现场", listOf(6, 5, 3, 1, 0, 0, 1, 2, 3, 2), 0.6, 0.38)
    )
    val qualityOptions = listOf("128k" to "标准 128k", "320k" to "高 320k", "flac" to "无损 FLAC")

    lateinit var appCtx: Context
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()

    var queue: MutableList<Song> = mutableListOf()
    var index: Int = -1
    val song: Song? get() = queue.getOrNull(index)
    var playing = false
    var msg = ""
    var duration = 0.0
    var position = 0.0
    val progress: Double get() = if (duration > 0) (position / duration).coerceIn(0.0, 1.0) else 0.0

    var lyricLines: List<LyricLine> = emptyList()
    var lyricMsg = ""
    private val lyricCache = HashMap<String, List<LyricLine>>()
    var coverBitmap: Bitmap? = null
    var coverColors: List<String> = emptyList()
    private val colorCache = HashMap<String, List<String>>()
    private val bitmapCache = HashMap<String, Bitmap>()

    var favorites: MutableSet<String> = mutableSetOf()
    var favSongs: MutableList<Song> = mutableListOf()
    var sources: MutableList<String> = mutableListOf()

    var repeatMode: Int
        get() = Prefs.getInt("repeatMode", 0)
        set(v) { Prefs.putInt("repeatMode", v) }
    var shuffle: Boolean
        get() = Prefs.getBool("shuffle", false)
        set(v) { Prefs.putBool("shuffle", v) }
    var mixWithOthers: Boolean
        get() = Prefs.getBool("mixWithOthers", false)
        set(v) { Prefs.putBool("mixWithOthers", v); applyAudioFocus() }
    var crossfadeSec: Int
        get() = Prefs.getInt("crossfadeSec", 3)
        set(v) { Prefs.putInt("crossfadeSec", v.coerceIn(0, 8)); if (v == 0) finishFade() }
    var quality: String
        get() = Prefs.getString("audioQuality", "320k")
        set(v) { Prefs.putString("audioQuality", v); queue.forEach { it.url = null } }
    var desktopLyrics: Boolean
        get() = Prefs.getBool("desktopLyrics", true)
        set(v) { Prefs.putBool("desktopLyrics", v); updateWidget() }
    var floatingLyrics: Boolean
        get() = Prefs.getBool("floatingLyrics", true)
        set(v) { Prefs.putBool("floatingLyrics", v); updateFloating() }
    // 歌词进度颜色：当前句已唱部分按此色染色，设置里选、存 Prefs
    val lyricColorOptions = listOf(
        "绿色" to "30D158", "蓝色" to "0A84FF", "紫色" to "BF5AF2",
        "粉色" to "FF375F", "橙色" to "FF9F0A", "黄色" to "FFD60A",
        "青色" to "64D2FF", "红色" to "FF453A", "白色" to "FFFFFF")
    var lyricProgressColor: String
        get() = Prefs.getString("lyricProgressColor", "30D158")
            .ifEmpty { "30D158" }
        set(v) { Prefs.putString("lyricProgressColor", v); notifyChange() }
    var eqEnabled: Boolean
        get() = Prefs.getBool("eqEnabled", true)
        set(v) { Prefs.putBool("eqEnabled", v); applyEQ() }
    var eqPreset: String
        get() = Prefs.getString("eqPreset", "original")
        set(v) { Prefs.putString("eqPreset", v); applyEQ() }
    var bgMode: String
        get() = Prefs.getString("bgMode", "default")
        set(v) { Prefs.putString("bgMode", v) }
    var bgFileName: String
        get() = Prefs.getString("bgFileName", "")
        set(v) { Prefs.putString("bgFileName", v) }
    var bgBlur: Float
        get() = Prefs.getFloat("bgBlur", 0f)
        set(v) { Prefs.putFloat("bgBlur", v) }
    var bgBrightness: Float
        get() = Prefs.getFloat("bgBrightness", 0f)
        set(v) { Prefs.putFloat("bgBrightness", v) }
    var bgScale: Float
        get() = Prefs.getFloat("bgScale", 1f)
        set(v) { Prefs.putFloat("bgScale", v) }
    var bgOffsetX: Float
        get() = Prefs.getFloat("bgOffsetX", 0f)
        set(v) { Prefs.putFloat("bgOffsetX", v) }
    var bgOffsetY: Float
        get() = Prefs.getFloat("bgOffsetY", 0f)
        set(v) { Prefs.putFloat("bgOffsetY", v) }

    fun bgFile(): File? {
        if (bgMode == "default" || bgFileName.isEmpty()) return null
        val f = File(appCtx.filesDir, bgFileName)
        return if (f.exists()) f else null
    }

    var totalListenSec: Double = 0.0
    private var lastTickAt = 0L
    private var unsavedListen = 0.0

    private var mp: MediaPlayer? = null
    private var outgoing: MediaPlayer? = null
    private var fadeRunnable: Runnable? = null
    private var loadedSongId = ""
    private var resolving = false
    private var autoSkipCount = 0
    private var launchRandomAvailable = true
    private var randomLoading = false
    private var currentPlaylist: PlaylistInfo? = null
    private var currentPlaylistName = ""
    private var interruptedSongId = ""
    private var interruptedPosition = 0.0
    private var pendingSeek: Double? = null
    // 显示位置锚点：tick 时用 MediaPlayer 位置校准，tick 之间按墙钟插值，
    // 歌词高亮/染色不被 50ms 步进拖住；seek 后保持目标位置直到播放器
    // 真正落到目标附近（seek 完成前 currentPosition 还报旧位置，旧版会
    // 把歌词拽回上一句再跳回来，看着像点击跳转对不上）
    private var posAnchor = 0.0
    private var posAnchorAt = 0L
    private var seekHoldTarget = -1.0
    private var seekHoldUntil = 0L
    private var wasPlayingBeforeFocusLoss = false
    private var playerDidPlay = false
    private var crossfadeTriggeredFor = ""

    private var visualizer: Visualizer? = null
    private var visualizerSession = -1
    // 实时音频电平（波浪进度随节奏起伏，同 iOS EQ tap 的 RMS）：Visualizer
    // 回调线程写、主线程读，归一化 0...1 快攻慢放；audioLevelAt 是最后写入时刻，
    // 界面靠它判断新鲜度（没录音权限/Visualizer 挂不上时停更，走小幅呼吸兜底）
    @Volatile var audioLevel = 0f
    @Volatile var audioLevelAt = 0L
    private var equalizer: Equalizer? = null
    private var virtualizer: Virtualizer? = null
    private var reverb: PresetReverb? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null

    var onChange: (() -> Unit)? = null
    var onTick: (() -> Unit)? = null
    fun notifyChange() { main.post { onChange?.invoke(); PlaybackService.instance?.updateNotification() } }

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        Prefs.init(ctx)
        SongCache.init(ctx)
        favorites = Prefs.getStringList("favs").toMutableSet()
        favSongs = loadSongs("favSongs")
        sources = Prefs.getStringList("sources")
        totalListenSec = Prefs.getDouble("totalListenSec", 0.0)
        if (shuffle && repeatMode != 0) repeatMode = 0
        if (bgMode != "default" && bgFile() == null) { bgMode = "default"; bgFileName = "" }
        audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val r = object : Runnable {
            override fun run() { tick(); main.postDelayed(this, 50) }
        }
        main.post(r)
    }

    private fun loadSongs(key: String): MutableList<Song> {
        val s = Prefs.getString(key)
        if (s.isEmpty()) return mutableListOf()
        return try {
            val a = JSONArray(s)
            MutableList(a.length()) { Song.fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) { mutableListOf() }
    }

    private fun saveSongs(key: String, songs: List<Song>) {
        val a = JSONArray()
        songs.forEach { a.put(it.toJson()) }
        Prefs.putString(key, a.toString())
    }

    private fun tick() {
        val p = mp
        if (p != null) {
            try {
                if (p.duration > 0) duration = p.duration / 1000.0
                val rawPos = p.currentPosition / 1000.0
                if (seekHoldTarget >= 0 &&
                    kotlin.math.abs(rawPos - seekHoldTarget) > 0.35 &&
                    SystemClock.elapsedRealtime() < seekHoldUntil) {
                    // seek 还没落点：显示保持在目标处，锚点不被旧位置污染
                    position = seekHoldTarget
                    posAnchor = seekHoldTarget
                    posAnchorAt = SystemClock.elapsedRealtime()
                } else {
                    seekHoldTarget = -1.0
                    position = rawPos
                    posAnchor = rawPos
                    posAnchorAt = SystemClock.elapsedRealtime()
                }
                if (p.isPlaying) {
                    playerDidPlay = true
                    autoSkipCount = 0
                    val now = System.currentTimeMillis()
                    if (lastTickAt > 0) {
                        val delta = minOf((now - lastTickAt) / 1000.0, 1.0)
                        totalListenSec += delta
                        unsavedListen += delta
                        if (unsavedListen >= 5) {
                            Prefs.putDouble("totalListenSec", totalListenSec)
                            unsavedListen = 0.0
                        }
                    }
                    lastTickAt = now
                    val cf = crossfadeSec
                    if (cf > 0 && duration > cf + 1 && duration - position <= cf &&
                        crossfadeTriggeredFor != loadedSongId + index) {
                        val hasNext = repeatMode == 1 || shuffle || repeatMode == 2 || index < queue.size - 1
                        if (hasNext) {
                            crossfadeTriggeredFor = loadedSongId + index
                            onTrackEnded()
                        }
                    }
                } else lastTickAt = 0
            } catch (e: Exception) { }
        }
        onTick?.invoke()
        updateWidgetThrottled()
        updateFloatingThrottled()
    }

    // 插值后的显示位置：播放中 = 锚点 + 墙钟流逝，暂停/seek 保持时 = 锚点
    val positionPrecise: Double
        get() {
            if (seekHoldTarget >= 0) return seekHoldTarget
            if (!playing || posAnchorAt == 0L) return position
            val est = posAnchor +
                (SystemClock.elapsedRealtime() - posAnchorAt) / 1000.0
            val cap = if (duration > 0) duration else est
            return est.coerceIn(0.0, cap)
        }
    val currentLyricIndex: Int
        get() {
            val now = positionPrecise
            var lo = 0; var hi = lyricLines.size - 1; var ans = -1
            while (lo <= hi) {
                val mid = (lo + hi) / 2
                if (lyricLines[mid].time <= now) { ans = mid; lo = mid + 1 }
                else hi = mid - 1
            }
            return ans
        }
    val currentLyric: String
        get() = lyricLines.getOrNull(currentLyricIndex)?.text ?: ""
    val nextLyric: String
        get() = lyricLines.getOrNull(currentLyricIndex + 1)?.text ?: ""

    // 当前句已唱比例 0..1：有逐字时间按字走（字内按时间插值），
    // 没有按句内时间比例；句尾取解析补的 end，间奏长间隔封顶 12 秒
    // 免得一句染半分钟
    fun lyricLineProgress(index: Int): Double {
        val line = lyricLines.getOrNull(index) ?: return 0.0
        val now = positionPrecise
        if (now <= line.time) return 0.0
        if (line.words.isNotEmpty()) {
            val total = line.words.sumOf { it.text.length }
            if (total > 0) {
                var sung = 0.0
                for (w in line.words) {
                    when {
                        now >= w.end -> sung += w.text.length
                        now > w.start -> {
                            val span = maxOf(w.end - w.start, 0.01)
                            sung += w.text.length *
                                ((now - w.start) / span).coerceIn(0.0, 1.0)
                        }
                    }
                }
                return (sung / total).coerceIn(0.0, 1.0)
            }
        }
        var end = line.end
        if (end <= line.time) end = lyricLines.getOrNull(index + 1)?.time ?: 0.0
        if (end <= line.time) end = if (duration > line.time) duration
                                     else line.time + 4.0
        end = minOf(end, line.time + 12.0)
        if (end <= line.time) return 1.0
        return ((now - line.time) / (end - line.time)).coerceIn(0.0, 1.0)
    }

    fun listenTimeText(): String {
        val s = totalListenSec.toInt()
        return when {
            s < 60 -> "$s 秒"
            s < 3600 -> "${s / 60} 分钟"
            else -> "${s / 3600} 小时 ${s % 3600 / 60} 分钟"
        }
    }

    private fun applyAudioFocus() {
        val am = audioManager ?: return
        if (mixWithOthers) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
            return
        }
        if (playing) requestFocus()
    }

    private fun requestFocus(): Boolean {
        if (mixWithOthers) return true
        val am = audioManager ?: return true
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { change ->
                main.post {
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS,
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            if (playing) {
                                wasPlayingBeforeFocusLoss = true
                                interruptedSongId = song?.id ?: ""
                                interruptedPosition = position
                                pauseInternal(interrupted = true)
                                msg = "已被其他应用打断，暂停中"
                                notifyChange()
                            }
                        }
                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                            try { mp?.setVolume(0.3f, 0.3f) } catch (e: Exception) { }
                        }
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            try { mp?.setVolume(1f, 1f) } catch (e: Exception) { }
                            if (wasPlayingBeforeFocusLoss) {
                                wasPlayingBeforeFocusLoss = false
                                resumeCurrent()
                            }
                        }
                    }
                }
            }.build()
        focusRequest = req
        return am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    fun onAudioNoisy() {
        if (playing) {
            interruptedSongId = song?.id ?: ""
            interruptedPosition = position
            pauseInternal(interrupted = true)
            notifyChange()
        }
    }

    fun toggleFav(s: Song) {
        if (favorites.contains(s.id)) {
            favorites.remove(s.id)
            favSongs.removeAll { it.id == s.id }
        } else {
            favorites.add(s.id)
            val copy = s.copy(url = null, addedAt = System.currentTimeMillis() / 1000.0)
            favSongs.removeAll { it.id == s.id }
            favSongs.add(copy)
        }
        Prefs.putStringList("favs", favorites.toList())
        saveSongs("favSongs", favSongs)
        notifyChange()
    }

    fun playSong(s: Song, all: List<Song>? = null, playlist: PlaylistInfo? = null,
                 playlistName: String = "") {
        launchRandomAvailable = false
        interruptedSongId = ""
        if (all != null) {
            queue = all.map { it.copy() }.toMutableList()
            index = queue.indexOfFirst { it.id == s.id }.coerceAtLeast(0)
            currentPlaylist = playlist
            currentPlaylistName = playlist?.name ?: playlistName
            saveRecent()
        } else {
            val existing = queue.indexOfFirst { it.id == s.id }
            if (existing >= 0) index = existing
            else {
                queue = mutableListOf(s.copy())
                index = 0
                currentPlaylist = null
                currentPlaylistName = ""
            }
        }
        startCurrent()
    }

    fun playQueueAt(i: Int) {
        if (i !in queue.indices) return
        launchRandomAvailable = false
        interruptedSongId = ""
        index = i
        updateRecentSong()
        startCurrent()
    }

    fun toggle() {
        val cur = song
        if (cur == null) {
            if (launchRandomAvailable) { launchPlay(); return }
            msg = "还没有选歌，去歌单或搜索选一首"
            notifyChange()
            return
        }
        if (playing) {
            interruptedSongId = ""
            wasPlayingBeforeFocusLoss = false
            pauseInternal(interrupted = false)
            notifyChange()
            return
        }
        resumeCurrent()
    }

    fun resumeCurrent() {
        val cur = song ?: return
        requestFocus()
        val p = mp
        if (p != null && loadedSongId == cur.id) {
            try {
                if (interruptedSongId == cur.id && abs(position - interruptedPosition) > 2) {
                    preciseSeek(p, interruptedPosition)
                    position = interruptedPosition
                    posAnchor = interruptedPosition
                    posAnchorAt = SystemClock.elapsedRealtime()
                    seekHoldTarget = interruptedPosition
                    seekHoldUntil = SystemClock.elapsedRealtime() + 1500
                }
                p.start()
                playing = true
                msg = ""
                interruptedSongId = ""
                notifyChange()
                return
            } catch (e: Exception) { }
        }
        val resumePos = if (interruptedSongId == cur.id) interruptedPosition else position
        startCurrent(resumeAt = resumePos, stayOnFail = interruptedSongId == cur.id)
    }

    // 定时关闭（睡眠定时器）：选时长，到点淡出暂停。0 = 关；只在本次运行有效，
    // 不跨重启（重启后自动关，避免隔天莫名暂停），与 iOS 版一致
    var sleepMinutes = 0
    var sleepEndText = ""
    private var sleepRunnable: Runnable? = null
    private var sleepFadeRunnable: Runnable? = null

    // 设置里选时长后调用；到点先 3 秒淡出再暂停，音量恢复，
    // 下次点播放正常出声。改选/关闭会取消上一轮计时
    fun applySleepTimer() {
        sleepRunnable?.let { main.removeCallbacks(it) }; sleepRunnable = null
        sleepFadeRunnable?.let { main.removeCallbacks(it) }; sleepFadeRunnable = null
        try { mp?.setVolume(1f, 1f) } catch (e: Exception) { }
        if (sleepMinutes <= 0) { sleepEndText = ""; return }
        val mins = sleepMinutes
        val end = java.util.Calendar.getInstance().apply {
            add(java.util.Calendar.MINUTE, mins)
        }
        sleepEndText = String.format("%02d:%02d",
            end.get(java.util.Calendar.HOUR_OF_DAY), end.get(java.util.Calendar.MINUTE))
        msg = "定时关闭：$mins 分钟后（$sleepEndText）暂停播放"
        notifyChange()
        val r = Runnable {
            // 淡出 3 秒再暂停，不突然断声
            var step = 0
            lateinit var fade: Runnable
            fade = Runnable {
                step++
                val v = 1f - step / 10f
                try { mp?.setVolume(v, v) } catch (e: Exception) { }
                if (step < 10) {
                    sleepFadeRunnable = fade
                    main.postDelayed(fade, 300)
                } else {
                    pauseInternal(interrupted = false)
                    try { mp?.setVolume(1f, 1f) } catch (e: Exception) { }
                    sleepMinutes = 0
                    sleepEndText = ""
                    msg = "定时关闭时间到，已暂停播放"
                    notifyChange()
                }
            }
            sleepFadeRunnable = fade
            main.post(fade)
        }
        sleepRunnable = r
        main.postDelayed(r, mins * 60_000L)
    }

    private fun pauseInternal(interrupted: Boolean) {
        try { mp?.pause() } catch (e: Exception) { }
        finishFade()
        playing = false
        lastTickAt = 0
        if (!interrupted) focusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
    }

    fun next(manual: Boolean = true) {
        if (queue.isEmpty()) return
        interruptedSongId = ""
        index = when {
            shuffle && queue.size > 1 -> {
                var n = index
                while (n == index) n = Random.nextInt(queue.size)
                n
            }
            index < queue.size - 1 -> index + 1
            repeatMode == 2 -> 0
            manual -> 0
            else -> index
        }
        updateRecentSong()
        startCurrent()
    }

    fun prev() {
        if (queue.isEmpty()) return
        interruptedSongId = ""
        if (position > 3) { seek(0.0); return }
        index = if (index > 0) index - 1 else queue.size - 1
        updateRecentSong()
        startCurrent()
    }

    private fun onTrackEnded() {
        when {
            repeatMode == 1 -> {
                seek(0.0)
                try { mp?.start() } catch (e: Exception) { }
                playing = true
                notifyChange()
            }
            shuffle -> next(manual = false)
            index < queue.size - 1 -> next(manual = false)
            repeatMode == 2 -> { index = 0; updateRecentSong(); startCurrent() }
            else -> { playing = false; position = duration; notifyChange() }
        }
    }

    fun cycleRepeat() {
        repeatMode = (repeatMode + 1) % 3
        if (repeatMode != 0) shuffle = false
        notifyChange()
    }

    fun toggleShuffle() {
        shuffle = !shuffle
        if (shuffle) repeatMode = 0
        notifyChange()
    }

    fun toggleQueueMode() {
        when {
            shuffle -> { shuffle = false; repeatMode = 2 }
            repeatMode == 0 -> repeatMode = 2
            else -> { shuffle = true; repeatMode = 0 }
        }
        notifyChange()
    }

    // 精确 seek：SEEK_CLOSEST 落到目标帧（旧版 seekTo(int) 落最近同步帧，
    // 点击歌词常差一两秒）；同时保持显示位置在目标处等播放器落点
    private fun preciseSeek(p: MediaPlayer, sec: Double) {
        try {
            p.seekTo((sec * 1000).toLong(), MediaPlayer.SEEK_CLOSEST)
        } catch (e: Exception) {
            try { p.seekTo((sec * 1000).toInt()) } catch (e2: Exception) { }
        }
    }

    fun seek(sec: Double) {
        val target = if (duration > 0) sec.coerceIn(0.0, duration)
                     else maxOf(0.0, sec)
        position = target
        posAnchor = target
        posAnchorAt = SystemClock.elapsedRealtime()
        seekHoldTarget = target
        seekHoldUntil = SystemClock.elapsedRealtime() + 1500
        val p = mp
        if (p != null && loadedSongId == song?.id) {
            try { preciseSeek(p, target) } catch (e: Exception) { pendingSeek = target }
        } else pendingSeek = target
        notifyChange()
    }

    fun seekToLyric(line: LyricLine) {
        seek(line.time)
        if (!playing) resumeCurrent()
    }

    private fun startCurrent(resumeAt: Double = 0.0, stayOnFail: Boolean = false) {
        val cur = song ?: return
        resolving = true
        playerDidPlay = false
        crossfadeTriggeredFor = ""
        msg = "解析中…"
        duration = cur.durationSec
        position = resumeAt
        posAnchor = resumeAt
        posAnchorAt = SystemClock.elapsedRealtime()
        seekHoldTarget = -1.0
        loadLyrics(cur)
        loadCover(cur)
        notifyChange()
        val targetId = cur.id
        io.execute {
            try {
                val cached = SongCache.localFile(cur, quality)
                val url: String
                if (cached != null) {
                    url = cached.absolutePath
                } else if (!cur.url.isNullOrEmpty()) {
                    url = cur.url!!
                } else {
                    val enabled = sources.filter {
                        val parts = it.split("|"); parts.size < 4 || parts[3] != "0"
                    }
                    if (enabled.isEmpty()) throw APIError("还没导入音源，去设置导入")
                    val (u, q) = SourceEngine.resolve(appCtx, cur, enabled, quality)
                    url = u
                    cur.url = u
                    SongCache.cache(cur, u, q)
                }
                main.post {
                    if (song?.id != targetId) return@post
                    resolving = false
                    playUrl(url, cur, resumeAt)
                }
            } catch (e: Exception) {
                main.post {
                    if (song?.id != targetId) return@post
                    resolving = false
                    val m = e.message ?: "解析失败"
                    when {
                        stayOnFail -> {
                            playing = false
                            msg = "当前歌曲恢复失败，点播放再试（$m）"
                            notifyChange()
                        }
                        autoSkipCount < 5 && queue.size > 1 -> {
                            autoSkipCount++
                            msg = "解析失败，自动切下一首（$m）"
                            notifyChange()
                            next(manual = false)
                        }
                        else -> {
                            playing = false
                            msg = m
                            notifyChange()
                        }
                    }
                }
            }
        }
    }

    private fun playUrl(url: String, cur: Song, resumeAt: Double) {
        requestFocus()
        val old = mp
        val cf = crossfadeSec
        val newPlayer = MediaPlayer()
        try {
            newPlayer.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            newPlayer.setWakeMode(appCtx, android.os.PowerManager.PARTIAL_WAKE_LOCK)
            if (url.startsWith("/")) newPlayer.setDataSource(url)
            else newPlayer.setDataSource(appCtx, Uri.parse(url),
                mapOf("User-Agent" to Http.DESKTOP_UA))
            newPlayer.setOnCompletionListener {
                if (mp === newPlayer) onTrackEnded()
            }
            newPlayer.setOnErrorListener { _, _, _ ->
                if (mp === newPlayer && !playerDidPlay && autoSkipCount < 5 && queue.size > 1) {
                    autoSkipCount++
                    msg = "播放失败，自动切下一首"
                    next(manual = false)
                } else if (mp === newPlayer) {
                    playing = false
                    msg = "播放失败，点播放再试"
                    notifyChange()
                }
                true
            }
            newPlayer.setOnPreparedListener { p ->
                if (song?.id != cur.id) { p.release(); return@setOnPreparedListener }
                mp = p
                loadedSongId = cur.id
                duration = p.duration / 1000.0
                val seekTo = pendingSeek ?: resumeAt
                pendingSeek = null
                if (seekTo > 0) { preciseSeek(p, seekTo); position = seekTo; posAnchor = seekTo; posAnchorAt = SystemClock.elapsedRealtime(); seekHoldTarget = seekTo; seekHoldUntil = SystemClock.elapsedRealtime() + 1500 }
                if (cf > 0 && old != null && old !== p) {
                    finishFade()
                    outgoing = old
                    p.setVolume(0f, 0f)
                    p.start()
                    playing = true
                    val steps = cf * 20
                    var step = 0
                    val r = object : Runnable {
                        override fun run() {
                            step++
                            val t = step.toFloat() / steps
                            try {
                                p.setVolume(t, t)
                                old.setVolume(1 - t, 1 - t)
                            } catch (e: Exception) { }
                            if (step < steps) main.postDelayed(this, 50)
                            else finishFade()
                        }
                    }
                    fadeRunnable = r
                    main.post(r)
                } else {
                    old?.let { try { it.stop() } catch (e: Exception) { }; it.release() }
                    p.setVolume(1f, 1f)
                    p.start()
                    playing = true
                }
                msg = ""
                applyEQ()
                startService()
                updateFloating()
                notifyChange()
            }
            newPlayer.prepareAsync()
        } catch (e: Exception) {
            playing = false
            msg = "播放失败：${e.message}"
            notifyChange()
        }
    }

    private fun finishFade() {
        fadeRunnable?.let { main.removeCallbacks(it) }
        fadeRunnable = null
        outgoing?.let {
            try { it.stop() } catch (e: Exception) { }
            it.release()
        }
        outgoing = null
        try { mp?.setVolume(1f, 1f) } catch (e: Exception) { }
    }

    // 给当前播放会话挂 Visualizer 采波形算电平。需要 RECORD_AUDIO 权限，
    // 没给/挂不上就静默失败，波浪走兜底呼吸，不影响播放
    private fun ensureVisualizer(session: Int) {
        if (visualizer != null && visualizerSession == session) return
        try { visualizer?.release() } catch (e: Exception) { }
        visualizer = null
        visualizerSession = -1
        try {
            val v = Visualizer(session)
            v.captureSize = Visualizer.getCaptureSizeRange()[0]
            v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(viz: Visualizer?, waveform: ByteArray?,
                                                   samplingRate: Int) {
                    if (waveform == null || waveform.isEmpty()) return
                    var sum = 0f
                    for (b in waveform) {
                        val x = (b.toInt() and 0xFF) - 128
                        sum += x * x
                    }
                    val rms = sqrt(sum / waveform.size) / 128f
                    val db = 20f * log10(maxOf(rms, 0.00001f))
                    val norm = ((db + 45f) / 40f).coerceIn(0f, 1f)
                    val prev = audioLevel
                    val coeff = if (norm > prev) 0.55f else 0.18f
                    audioLevel = prev + (norm - prev) * coeff
                    audioLevelAt = SystemClock.elapsedRealtime()
                }
                override fun onFftDataCapture(viz: Visualizer?, fft: ByteArray?,
                                              samplingRate: Int) { }
            }, Visualizer.getMaxCaptureRate(), true, false)
            v.enabled = true
            visualizer = v
            visualizerSession = session
        } catch (e: Exception) {
            visualizer = null
            visualizerSession = -1
        }
    }

    fun applyEQ() {
        val p = mp ?: return
        ensureVisualizer(p.audioSessionId)
        try {
            val session = p.audioSessionId
            if (equalizer == null) {
                equalizer = Equalizer(0, session)
                virtualizer = try { Virtualizer(0, session) } catch (e: Exception) { null }
                reverb = try { PresetReverb(0, session) } catch (e: Exception) { null }
            }
            val preset = eqPresets.firstOrNull { it.id == eqPreset } ?: eqPresets[0]
            val eq = equalizer!!
            eq.enabled = eqEnabled
            if (eqEnabled) {
                val bands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                for (b in 0 until bands) {
                    val srcIdx = if (bands == 1) 0 else b * 9 / (bands - 1)
                    val gainDb = preset.gains.getOrElse(srcIdx) { 0 }
                    val level = (gainDb * 100).toShort().coerceIn(range[0], range[1])
                    eq.setBandLevel(b.toShort(), level)
                }
            }
            virtualizer?.let {
                it.enabled = eqEnabled && preset.width > 0
                if (it.enabled)
                    it.setStrength((preset.width * 1000).toInt().coerceIn(0, 1000).toShort())
            }
            reverb?.let {
                it.enabled = eqEnabled && preset.reverb > 0
                if (it.enabled) it.preset = when {
                    preset.reverb >= 0.3 -> PresetReverb.PRESET_LARGEHALL
                    preset.reverb >= 0.15 -> PresetReverb.PRESET_MEDIUMHALL
                    else -> PresetReverb.PRESET_SMALLROOM
                }
            }
        } catch (e: Exception) { }
    }

    private fun loadLyrics(cur: Song) {
        val cached = lyricCache[cur.id]
        if (cached != null) {
            lyricLines = cached
            lyricMsg = if (cached.isEmpty()) "暂无歌词" else ""
            return
        }
        lyricLines = emptyList()
        lyricMsg = "歌词加载中…"
        io.execute {
            val lines = LyricsAPI.fetch(cur)
            lyricCache[cur.id] = lines
            main.post {
                if (song?.id == cur.id) {
                    lyricLines = lines
                    lyricMsg = if (lines.isEmpty()) "暂无歌词" else ""
                    notifyChange()
                }
            }
        }
    }

    private fun loadCover(cur: Song) {
        coverColors = colorCache[cur.id] ?: cur.colors
        coverBitmap = bitmapCache[cur.id]
        val img = coverUrl(cur.img)
        if (img.isEmpty()) return
        io.execute {
            try {
                val r = Http.request(img, referer = "https://music.163.com/",
                    ua = Http.DESKTOP_UA, timeoutMs = 10000)
                val bmp = BitmapFactory.decodeByteArray(r.body, 0, r.body.size) ?: return@execute
                bitmapCache[cur.id] = bmp
                val colors = extractColors(bmp)
                if (colors.isNotEmpty()) colorCache[cur.id] = colors
                main.post {
                    if (song?.id == cur.id) {
                        coverBitmap = bmp
                        if (colors.isNotEmpty()) coverColors = colors
                        notifyChange()
                    }
                }
            } catch (e: Exception) { }
        }
    }

    fun loadBitmap(url: String, cb: (Bitmap?) -> Unit) {
        val img = coverUrl(url)
        if (img.isEmpty()) { cb(null); return }
        bitmapCache[img]?.let { cb(it); return }
        io.execute {
            val bmp = try {
                val r = Http.request(img, referer = "https://music.163.com/",
                    ua = Http.DESKTOP_UA, timeoutMs = 10000)
                BitmapFactory.decodeByteArray(r.body, 0, r.body.size)
            } catch (e: Exception) { null }
            if (bmp != null) bitmapCache[img] = bmp
            main.post { cb(bmp) }
        }
    }

    private fun extractColors(bmp: Bitmap): List<String> {
        val small = Bitmap.createScaledBitmap(bmp, 24, 24, true)
        val buckets = HashMap<Int, IntArray>()
        for (x in 0 until 24) for (y in 0 until 24) {
            val px = small.getPixel(x, y)
            val r = android.graphics.Color.red(px)
            val g = android.graphics.Color.green(px)
            val b = android.graphics.Color.blue(px)
            val key = (r / 32) * 64 + (g / 32) * 8 + (b / 32)
            val arr = buckets.getOrPut(key) { intArrayOf(0, 0, 0, 0) }
            arr[0]++; arr[1] += r; arr[2] += g; arr[3] += b
        }
        return buckets.values.sortedByDescending { it[0] }.take(4).map { arr ->
            "%02X%02X%02X".format(arr[1] / arr[0], arr[2] / arr[0], arr[3] / arr[0])
        }
    }

    private fun saveRecent() {
        val pl = currentPlaylist
        if (queue.size <= 1 && pl == null) return
        val old = Prefs.getString("recentPlaylist")
        if (old.isNotEmpty() && pl != null) {
            try {
                val oldObj = JSONObject(old)
                val oldPl = oldObj.optJSONObject("playlist")
                val oldCount = oldObj.optJSONArray("tracks")?.length() ?: 0
                if (oldPl?.optString("id") == pl.id && oldCount > queue.size) {
                    updateRecentSong(); return
                }
            } catch (e: Exception) { }
        }
        val obj = JSONObject().apply {
            pl?.let { put("playlist", it.toJson()) }
            put("name", currentPlaylistName)
            put("tracks", JSONArray().apply {
                queue.forEach { put(it.copy(url = null).toJson()) }
            })
        }
        Prefs.putString("recentPlaylist", obj.toString())
        updateRecentSong()
    }

    private fun updateRecentSong() {
        song?.let { Prefs.putString("recentSongId", it.id) }
    }

    private fun launchPlay() {
        if (randomLoading) return
        randomLoading = true
        msg = "加载歌单中…"
        notifyChange()
        io.execute {
            try {
                val recentRaw = Prefs.getString("recentPlaylist")
                var played = false
                if (recentRaw.isNotEmpty()) {
                    val obj = JSONObject(recentRaw)
                    val pl = obj.optJSONObject("playlist")?.let { PlaylistInfo.fromJson(it) }
                    var tracks: List<Song> = emptyList()
                    if (pl != null)
                        tracks = try { PlatformAPI.tracks(pl) } catch (e: Exception) { emptyList() }
                    if (tracks.size <= 1) {
                        val arr = obj.optJSONArray("tracks")
                        if (arr != null) tracks = (0 until arr.length()).map {
                            Song.fromJson(arr.getJSONObject(it))
                        }
                    }
                    if (tracks.size > 1) {
                        val lastId = Prefs.getString("recentSongId")
                        val candidates = tracks.filter { it.id != lastId }
                        val pick = (if (candidates.isEmpty()) tracks else candidates).random()
                        main.post {
                            randomLoading = false
                            if (song == null) playSong(pick, tracks, pl, obj.optString("name"))
                        }
                        played = true
                    }
                }
                if (!played) {
                    val candidates = mutableListOf<Pair<PlaylistInfo?, List<Song>>>()
                    if (favSongs.size > 1) candidates.add(null to favSongs.toList())
                    for (pf in PLATFORMS) {
                        if (!PlatformAPI.isLoggedIn(pf.name)) continue
                        try {
                            val pls = PlatformAPI.playlists(pf.name)
                            for (pl in pls.shuffled().take(2)) {
                                try {
                                    val tracks = PlatformAPI.tracks(pl)
                                    if (tracks.size > 1) candidates.add(pl to tracks)
                                } catch (e: Exception) { }
                            }
                        } catch (e: Exception) { }
                    }
                    main.post {
                        randomLoading = false
                        if (song != null) return@post
                        if (candidates.isEmpty()) {
                            msg = "还没有歌单，先登录平台或搜索选一首"
                            notifyChange()
                        } else {
                            val (pl, tracks) = candidates.random()
                            playSong(tracks.random(), tracks, pl, pl?.name ?: "我的收藏")
                        }
                    }
                }
            } catch (e: Exception) {
                main.post {
                    randomLoading = false
                    msg = "加载失败：${e.message}"
                    notifyChange()
                }
            }
        }
    }

    private fun startService() {
        try {
            appCtx.startForegroundService(Intent(appCtx, PlaybackService::class.java))
        } catch (e: Exception) { }
    }

    private var lastWidgetAt = 0L
    private var lastWidgetLyric = ""
    private fun updateWidgetThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastWidgetAt < 1000 && currentLyric == lastWidgetLyric) return
        lastWidgetAt = now
        lastWidgetLyric = currentLyric
        updateWidget()
    }

    fun updateWidget() {
        if (::appCtx.isInitialized) LyricsWidgetProvider.updateAll(appCtx)
    }

    private var lastFloatingAt = 0L
    private var lastFloatingLyric = ""
    private fun updateFloatingThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastFloatingAt < 500 && currentLyric == lastFloatingLyric) return
        lastFloatingAt = now
        lastFloatingLyric = currentLyric
        FloatingLyricsService.instance?.update()
    }

    fun updateFloating() {
        if (!::appCtx.isInitialized) return
        if (floatingLyrics && song != null &&
            android.provider.Settings.canDrawOverlays(appCtx)) {
            try {
                appCtx.startService(Intent(appCtx, FloatingLyricsService::class.java))
            } catch (e: Exception) { }
        } else {
            FloatingLyricsService.instance?.stopSelf()
        }
    }
}
