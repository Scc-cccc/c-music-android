package com.az.cmusic.player

import android.content.Context
import android.content.pm.PackageManager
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
    // 歌词自动校准（与 iOS 同口径）：calibAdvance 正 = 歌词提前显示，
    // 歌词判定时间 lyricNow = 真实播放位置 + calibAdvanceApplied，只在
    // lyricNow 一处叠加（主界面/小组件/悬浮窗/点歌词全走它，不双重叠加）。
    // 无手动滑杆：偏移由 Visualizer 能量包络与句首相关对齐测出，
    // 置信度不足保持 0，测准后按歌曲 id 持久化，下次直接用。
    var autoCalibEnabled: Boolean
        get() = Prefs.getBool("lyricAutoCalib", true)
        set(v) {
            Prefs.putBool("lyricAutoCalib", v)
            if (!v) calibAdvanceTarget = 0.0
            else {
                val saved = song?.let { calibSaved[calibKey(it)] }
                calibAdvanceTarget = saved ?: 0.0
                calibDone = saved != null
            }
            notifyChange()
        }
    private val calibSaved = HashMap<String, Double>()
    // 校准值按 歌曲id+音质 存：换音质可能换音频版本，旧偏移不沿用
    private fun calibKey(s: Song) = s.id + "|" + quality
    private var calibSongId = ""
    private var calibAdvanceTarget = 0.0
    private var calibAdvanceApplied = 0.0
    private var calibDone = false
    private var calibScoring = false
    private var calibNextScoreSpan = 40.0
    private var calibTickCount = 0
    // 能量包络：tick(50ms) 采样 Visualizer 原始电平，按播放位置打戳；
    // seek 后旧点仍按位置有效（重播同位置的点在分箱时取平均）
    private val envPos = ArrayList<Double>()
    private val envVal = ArrayList<Float>()
    // 歌词原始时间轴与时长比缩放（同 iOS maybeAlignLyrics）：音源音频与
    // 歌词版本时长差得多时整轴缩放，原始轴留着避免反复缩放叠加
    private var lyricBaseLines: List<LyricLine> = emptyList()
    private var lyricScale = 1.0
    private var lyricAlignSongId = ""
    private var lyricAlignCheckedDuration = 0.0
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
    private var pendingSeekSongId = ""
    private var seekCorrectAttempts = 0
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
    // 未平滑的原始电平（自动校准包络用，平滑会抹掉句首上升沿）
    @Volatile var rawAudioLevel = 0f
    @Volatile var rawAudioLevelAt = 0L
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
        loadCalibSaved()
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
        calibTickCount++
        // 校准偏移平滑应用：播放中测出新偏移时约 0.6 秒滑过去，不跳句
        if (calibAdvanceApplied != calibAdvanceTarget) {
            val diff = calibAdvanceTarget - calibAdvanceApplied
            calibAdvanceApplied =
                if (abs(diff) < 0.005) calibAdvanceTarget
                else calibAdvanceApplied + diff * 0.08
        }
        // 权限后给/Visualizer 挂失败时定期重试（不弹骚扰窗，静默恢复）
        if (visualizer == null && playing && calibTickCount % 40 == 0 &&
            loadedSongId == song?.id && hasRecordAudio()) {
            mp?.let { ensureVisualizer(it.audioSessionId) }
        }
        sampleEnvelope()
        if (calibTickCount % 100 == 0) maybeScoreCalibration()
        val p = mp
        // 切歌解析/准备期间 mp 还是上一首：它的位置不能写进新歌，
        // 否则新歌歌词会按旧歌位置乱跳（旧版系统性错位来源之一）
        if (p != null && loadedSongId == song?.id) {
            try {
                if (p.duration > 0) {
                    duration = p.duration / 1000.0
                    // VBR/流式时长先估后准：实际时长变了就重查缩放
                    // (maybeAlignLyrics 内部有 0.5 秒变化门槛，不反复缩放)
                    maybeAlignLyrics()
                }
                val rawPos = p.currentPosition / 1000.0
                if (seekHoldTarget >= 0 &&
                    SystemClock.elapsedRealtime() < seekHoldUntil) {
                    // seek 还没落点(onSeekComplete 未到)：显示冻结在目标句，
                    // 不按墙钟抢跑。旧版从目标按墙钟走，流式 seek 落点要
                    // 1 秒以上时歌词先跑 1 秒、落点后又跳回；且旧版靠
                    // currentPosition 接近目标 0.35 秒猜测释放，落点前
                    // 旧位置路过目标附近会误释放。释放只认 seek-complete
                    // 回调(onSeekLanded)，4 秒超时兜底认 rawPos 为真。
                    position = seekHoldTarget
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
                    if (cf > 0 && seekHoldTarget < 0 && duration > cf + 1 &&
                        duration - position <= cf &&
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
            // 新歌还没加载进播放器（解析/缓冲中）位置冻结在起点，
            // 不按墙钟空跑（旧版缓冲多久歌词就先跑多久再跳回）
            if (loadedSongId != song?.id) return position
            if (seekHoldTarget >= 0) {
                // seek 落点前冻结在目标：点哪句亮哪句，音频落点
                // (onSeekComplete)后从真实位置继续，不抢跑不跳回
                return seekHoldTarget
            }
            if (!playing || posAnchorAt == 0L) return position
            val est = posAnchor +
                (SystemClock.elapsedRealtime() - posAnchorAt) / 1000.0
            val cap = if (duration > 0) duration else est
            // tick 每 50ms 用 currentPosition 强制校准锚点；插值最多
            // 超前锚点 0.35 秒，主线程卡顿/缓冲停滞时冻结等下个 tick，
            // 不按墙钟空跑再跳回
            return est.coerceIn(0.0, minOf(cap, posAnchor + 0.35))
        }
    // 歌词判定时间：自动校准偏移只在这里叠加一次。主界面高亮/染色、
    // 桌面小组件、悬浮窗、通知栏都经 currentLyricIndex/currentLyric 走
    // 这里；点歌词 seek 用 line.time - applied 反推落点，同一口径。
    // [offset:] 已在解析时烘进句时间，时长比缩放烘进 lyricLines，
    // 校准量在两者之上以 lyricNow 形式叠加，顺序固定不重复。
    val lyricNow: Double get() = positionPrecise + calibAdvanceApplied
    val currentLyricIndex: Int
        get() {
            val now = lyricNow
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
        val now = lyricNow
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

    // 累计听歌时长精确到秒：X小时Y分Z秒 / X分Z秒 / Z秒
    fun listenTimeText(): String {
        val s = totalListenSec.toInt()
        return when {
            s < 60 -> "${s}秒"
            s < 3600 -> "${s / 60}分${s % 60}秒"
            else -> "${s / 3600}小时${s % 3600 / 60}分${s % 60}秒"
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
                    position = interruptedPosition
                    beginSeekHold(interruptedPosition)
                    preciseSeek(p, interruptedPosition)
                }
                // 恢复播放前锚点归零计时：旧版 posAnchorAt 停在暂停前，
                // positionPrecise 会把暂停时长全算进去冲到结尾再跳回
                posAnchor = position
                posAnchorAt = SystemClock.elapsedRealtime()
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
        // 暂停瞬间快照真实位置，歌词停在听到的那一句（不等下个 tick）
        try {
            val p = mp
            if (p != null && loadedSongId == song?.id && seekHoldTarget < 0) {
                position = p.currentPosition / 1000.0
                posAnchor = position
                posAnchorAt = SystemClock.elapsedRealtime()
            }
        } catch (e: Exception) { }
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

    // 进入 seek 等待：显示冻结在目标，等 onSeekComplete 确认落点。
    // 超时 4 秒(流式 seek 要拉分片，旧版 1.5 秒不够，超时后显示被
    // 拽回旧位置再跳回来，看着像点歌词对不上)。
    private fun beginSeekHold(target: Double) {
        posAnchor = target
        posAnchorAt = SystemClock.elapsedRealtime()
        seekHoldTarget = target
        seekHoldUntil = SystemClock.elapsedRealtime() + 4000
    }

    // seek 真正落点：以播放器真实位置为锚。落点误差 >0.45 秒时
    // (VBR/流式 seek 按字节估算落点)按误差反向补偿再 seek 一次，
    // 只纠正一次防循环；纠正后仍偏就认真实位置，歌词跟音频走，
    // 不跟目标走——显示与声音一致优先于落点精确。
    private fun onSeekLanded(p: MediaPlayer) {
        if (mp !== p || loadedSongId != song?.id) return
        val target = seekHoldTarget
        if (target < 0) return
        val landed = try { p.currentPosition / 1000.0 } catch (e: Exception) { return }
        val err = landed - target
        // 连点歌词时上一笔 seek 的 complete 可能晚到，落点离当前目标
        // 很远说明是过期回调，忽略它继续等最新一笔(超时兜底释放)
        if (abs(err) > 5.0) return
        if (abs(err) > 0.45 && abs(err) <= 5.0 && seekCorrectAttempts < 1) {
            seekCorrectAttempts++
            beginSeekHold(target)
            preciseSeek(p, (target - err).coerceAtLeast(0.0))
            return
        }
        seekHoldTarget = -1.0
        position = landed
        posAnchor = landed
        posAnchorAt = SystemClock.elapsedRealtime()
        notifyChange()
    }

    fun seek(sec: Double) {
        val target = if (duration > 0) sec.coerceIn(0.0, duration)
                     else maxOf(0.0, sec)
        position = target
        seekCorrectAttempts = 0
        beginSeekHold(target)
        val p = mp
        if (p != null && loadedSongId == song?.id) {
            try { preciseSeek(p, target) } catch (e: Exception) {
                pendingSeek = target; pendingSeekSongId = song?.id ?: ""
            }
        } else {
            // 还没加载(解析/缓冲中)：pending 绑当前歌曲 id，换歌即失效，
            // 不把上一首的 seek 目标带到下一首 prepared 时执行
            pendingSeek = target; pendingSeekSongId = song?.id ?: ""
        }
        notifyChange()
    }

    fun seekToLyric(line: LyricLine) {
        // 切歌解析期间 lyricLines 还是上一首的，点它不能 seek 到新歌
        if (loadedSongId != song?.id) return
        // 校准只叠加一次：lyricNow = 位置 + applied，该句在真实时间
        // line.time - applied 时亮起，seek 目标减一次 applied 即可，
        // 不双重偏移。落点后 onSeekLanded 以真实位置为锚。
        seek(line.time - calibAdvanceApplied)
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
        if (pendingSeekSongId != cur.id) {
            pendingSeek = null; pendingSeekSongId = ""
        }
        if (calibSongId != calibKey(cur)) {
            // 换歌(或换音质)：包络清零；测过就直接用存下的偏移（立即生效不滑动）
            calibSongId = calibKey(cur)
            envPos.clear(); envVal.clear()
            val saved = calibSaved[calibKey(cur)]
            calibDone = saved != null
            calibAdvanceTarget = if (autoCalibEnabled) (saved ?: 0.0) else 0.0
            calibAdvanceApplied = calibAdvanceTarget
            calibNextScoreSpan = 40.0
        }
        // 歌词等新音频真正 prepared 再切：旧版在解析阶段就换上新歌词，
        // crossfade/缓冲期间新歌词盖在旧歌声音上，系统性抢跑数秒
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
            newPlayer.setOnSeekCompleteListener { p -> onSeekLanded(p) }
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
                // pending 只认绑定的这首歌，别首的残留目标不执行
                val seekTo = (if (pendingSeekSongId == cur.id) pendingSeek
                              else null) ?: resumeAt
                pendingSeek = null; pendingSeekSongId = ""
                seekCorrectAttempts = 0
                // 无论是否 seek 都重置锚点：旧版 seekTo=0 时锚点停在
                // 解析开始时刻，positionPrecise 把缓冲时长算进位置
                position = seekTo
                if (seekTo > 0) {
                    beginSeekHold(seekTo)
                    preciseSeek(p, seekTo)
                } else {
                    posAnchor = seekTo
                    posAnchorAt = SystemClock.elapsedRealtime()
                    seekHoldTarget = -1.0
                }
                loadLyrics(cur)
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
                    rawAudioLevel = norm
                    rawAudioLevelAt = SystemClock.elapsedRealtime()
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

    // 补抓歌词持久缓存：换源/音源脚本补到的正文按歌曲 id 存 Prefs，
    // 下次直接用不再换源；补不到记负缓存 7 天过期（防永久无歌词，
    // 平台日后补上歌词能自动恢复）。本平台自有歌词不进这个缓存。
    private val lyricFallbackLock = Any()

    private fun readLyricFallbackCache(songId: String): List<LyricLine>? {
        return synchronized(lyricFallbackLock) {
            try {
                val raw = Prefs.getString("lyricFallbackCacheV1")
                if (raw.isEmpty()) return@synchronized null
                val obj = JSONObject(raw)
                val entry = obj.optJSONObject(songId) ?: return@synchronized null
                val neg = entry.optBoolean("neg", false)
                val at = entry.optLong("t", 0L)
                if (neg) {
                    if (System.currentTimeMillis() - at > 7L * 24 * 3600 * 1000) {
                        obj.remove(songId)
                        Prefs.putString("lyricFallbackCacheV1", obj.toString())
                        return@synchronized null
                    }
                    return@synchronized emptyList()
                }
                val arr = entry.optJSONArray("lines") ?: return@synchronized null
                val lines = mutableListOf<LyricLine>()
                for (i in 0 until arr.length()) {
                    val d = arr.optJSONObject(i) ?: continue
                    val words = mutableListOf<LyricWord>()
                    val warr = d.optJSONArray("w")
                    if (warr != null) for (j in 0 until warr.length()) {
                        val w = warr.optJSONArray(j) ?: continue
                        words.add(LyricWord(w.optDouble(0), w.optDouble(1),
                            w.optString(2)))
                    }
                    lines.add(LyricLine(d.optDouble("time"), d.optString("text"),
                        d.optDouble("end"), words))
                }
                if (lines.isEmpty()) null else lines
            } catch (e: Exception) { null }
        }
    }

    private fun writeLyricFallbackCache(songId: String, lines: List<LyricLine>) {
        synchronized(lyricFallbackLock) {
            try {
                val raw = Prefs.getString("lyricFallbackCacheV1")
                val obj = if (raw.isEmpty()) JSONObject() else JSONObject(raw)
                val entry = JSONObject().apply {
                    put("t", System.currentTimeMillis())
                    put("neg", lines.isEmpty())
                    if (lines.isNotEmpty()) put("lines", JSONArray().apply {
                        for (line in lines) put(JSONObject().apply {
                            put("time", line.time); put("text", line.text)
                            put("end", line.end)
                            if (line.words.isNotEmpty()) put("w", JSONArray().apply {
                                for (w in line.words) put(JSONArray().apply {
                                    put(w.start); put(w.end); put(w.text)
                                })
                            })
                        })
                    })
                }
                obj.put(songId, entry)
                // 上限 100 首，超了丢最旧的（按写入时间）
                while (obj.length() > 100) {
                    var oldestKey: String? = null
                    var oldestAt = Long.MAX_VALUE
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val at = obj.optJSONObject(k)?.optLong("t", 0L) ?: 0L
                        if (at < oldestAt) { oldestAt = at; oldestKey = k }
                    }
                    val drop = oldestKey ?: break
                    obj.remove(drop)
                }
                Prefs.putString("lyricFallbackCacheV1", obj.toString())
            } catch (e: Exception) { }
        }
    }

    private fun loadLyrics(cur: Song) {
        val cached = synchronized(lyricFallbackLock) { lyricCache[cur.id] }
        if (cached != null) {
            setLyricBase(cached)
            lyricMsg = if (cached.isEmpty()) "暂无歌词" else ""
            return
        }
        val persisted = readLyricFallbackCache(cur.id)
        if (persisted != null) {
            synchronized(lyricFallbackLock) { lyricCache[cur.id] = persisted }
            setLyricBase(persisted)
            lyricMsg = if (persisted.isEmpty()) "暂无歌词" else ""
            return
        }
        setLyricBase(emptyList())
        lyricMsg = "歌词加载中…"
        io.execute {
            // 本平台空/只有制作信息 -> 换其他平台补抓（歌名+歌手+时长
            // 校验防串歌）-> 还没有再问音源脚本 lyric -> 都没有暂无歌词，
            // 不滚动显示制作信息。补抓歌词与本平台同一时间轴口径：
            // offset/逐字在解析时烘好，下面 setLyricBase 的时长比缩放
            // 与自动校准叠加顺序不变。
            val res = LyricsAPI.fetchWithFallback(cur, duration,
                shouldContinue = { song?.id == cur.id },
                onStage = { stage ->
                    main.post {
                        if (song?.id == cur.id && lyricLines.isEmpty()) {
                            lyricMsg = stage
                            notifyChange()
                        }
                    }
                })
            var lines = res.lines
            var fromFallback = res.fromFallback
            if (lines.isEmpty() && res.exhausted && song?.id == cur.id) {
                val enabled = sources.filter {
                    val parts = it.split("|"); parts.size < 4 || parts[3] != "0"
                }
                val scriptText = if (enabled.isEmpty() || !::appCtx.isInitialized)
                    null else try {
                        SourceEngine.fetchLyric(appCtx, cur, enabled)
                    } catch (e: Exception) { null }
                if (!scriptText.isNullOrBlank()) {
                    val scriptLines = LyricsAPI.parseLRC(scriptText)
                    if (LyricsAPI.hasBody(scriptLines)) {
                        lines = scriptLines
                        fromFallback = true
                    }
                }
            }
            // 中途切歌放弃的不完整结果不缓存；全请求失败（断网）也不记
            // 负缓存，下次播放重试。补抓成功/确认无歌词才写持久缓存。
            if (res.exhausted && (lines.isNotEmpty() || res.anyResponse)) {
                synchronized(lyricFallbackLock) { lyricCache[cur.id] = lines }
                if (fromFallback || lines.isEmpty())
                    writeLyricFallbackCache(cur.id, lines)
            }
            main.post {
                if (song?.id == cur.id) {
                    setLyricBase(lines)
                    lyricMsg = if (lines.isEmpty()) "暂无歌词" else ""
                    notifyChange()
                }
            }
        }
    }

    private fun setLyricBase(lines: List<LyricLine>) {
        lyricBaseLines = lines
        lyricScale = 1.0
        lyricAlignSongId = ""
        lyricAlignCheckedDuration = 0.0
        lyricLines = lines
        maybeAlignLyrics()
    }

    // 歌词源与实际音频版本不一致时的时长比对齐（同 iOS）：平台标注时长
    // 与实际音频差 >=4 秒且比例 0.85-1.18（不同剪辑/速度版本；音源音频
    // 来自第三方音源脚本、歌词来自平台，两边版本常对不上），整轴含逐字
    // 按比例缩放；差得小不动（片尾淡出/取整，缩放反而弄漂）。只有前奏
    // 差、总时长接近的版本靠下面的能量包络自动校准测平移量。
    private fun maybeAlignLyrics() {
        val cur = song ?: return
        if (lyricBaseLines.isEmpty() || loadedSongId != cur.id) return
        val actual = duration
        if (actual <= 30) return
        if (lyricAlignSongId == cur.id &&
            abs(actual - lyricAlignCheckedDuration) < 0.5) return
        lyricAlignSongId = cur.id
        lyricAlignCheckedDuration = actual
        val meta = cur.durationSec
        var scale = 1.0
        if (meta > 30 && abs(actual - meta) >= 4) {
            val ratio = actual / meta
            val lastTime = lyricBaseLines.lastOrNull()?.time ?: 0.0
            if (ratio in 0.85..1.18 && lastTime > meta * 0.6 &&
                lastTime <= meta + 15) scale = ratio
        }
        if (abs(scale - lyricScale) < 0.0005) return
        lyricScale = scale
        lyricLines = lyricBaseLines.map { line ->
            LyricLine(line.time * scale, line.text,
                if (line.end > 0) line.end * scale else 0.0,
                line.words.map { w ->
                    LyricWord(w.start * scale,
                        if (w.end > 0) w.end * scale else 0.0, w.text)
                })
        }
    }

    // ---- 歌词自动校准 ----
    // 原理：Visualizer 电平是输出混音的能量（已含解码到混音的延迟），
    // 句首（尤其句前有停顿的句子）人声进来能量上升。把包络按播放位置
    // 记录后，对候选提前量 δ∈[-3,+3] 步长 0.1 打分：句在真实时间
    // line.time-δ 应出现上升，分数 = 句后 0.6 秒均值 - 句前 1 秒均值。
    // 宁可不校准、不可校错：门槛见 maybeScoreCalibration，全部满足才
    // 采用并持久化，否则保持 0 继续采样。无录音权限时 Visualizer 挂不
    // 上、包络为空，自动校准不可用（设置里如实显示需授权）。

    fun hasRecordAudio(): Boolean =
        ::appCtx.isInitialized &&
            appCtx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

    private fun loadCalibSaved() {
        // 版本标记清旧值：0.3.6 及以前的校准可能校错(伴奏起势误判为
        // 人声句首)，整表作废删除，只认 V2 新门槛测出的值
        Prefs.remove("lyricAutoAdvance")
        try {
            val raw = Prefs.getString("lyricAutoAdvanceV2")
            if (raw.isEmpty()) return
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optDouble(k, Double.NaN)
                if (!v.isNaN() && abs(v) <= 3.0) calibSaved[k] = v
            }
        } catch (e: Exception) { }
    }

    private fun saveCalibSaved() {
        // 上限 500 首，超了丢任意旧条目（JSONObject 无序，不做 LRU）
        while (calibSaved.size > 500) {
            val k = calibSaved.keys.firstOrNull() ?: break
            calibSaved.remove(k)
        }
        val obj = JSONObject()
        for ((k, v) in calibSaved) obj.put(k, v)
        Prefs.putString("lyricAutoAdvanceV2", obj.toString())
    }

    // 设置里只读显示用
    val calibStateText: String
        get() {
            if (!autoCalibEnabled) return "已关闭"
            val cur = song ?: return "未播放"
            if (!hasRecordAudio()) return "需录音权限"
            if (calibDone) return formatAdvance(calibAdvanceTarget)
            return if (envSpan() > 5) "校准中…" else "等待播放采样"
        }

    private fun formatAdvance(v: Double): String = when {
        v > 0.05 -> "+%.1f 秒（歌词提前）".format(v)
        v < -0.05 -> "%.1f 秒（歌词延后）".format(v)
        else -> "0.0 秒（无需校准）"
    }

    fun recalibrateCurrentSong() {
        val cur = song ?: return
        calibSaved.remove(calibKey(cur))
        saveCalibSaved()
        calibAdvanceTarget = 0.0
        calibDone = false
        calibNextScoreSpan = 0.0
        maybeScoreCalibration()
        notifyChange()
    }

    private fun envSpan(): Double =
        if (envPos.size < 2) 0.0
        else (envPos.maxOrNull() ?: 0.0) - (envPos.minOrNull() ?: 0.0)

    // tick(主线程,50ms)采样：Visualizer 回调只写 volatile 原始电平，
    // 这里按位置打戳，不在回调线程碰播放状态、不阻塞回调
    private fun sampleEnvelope() {
        if (!autoCalibEnabled || calibDone || !playing) return
        if (loadedSongId != song?.id || fadeRunnable != null) return
        if (seekHoldTarget >= 0) return // seek 未落点，声音不在显示位置
        if (SystemClock.elapsedRealtime() - rawAudioLevelAt > 300) return
        val pos = positionPrecise
        if (pos < 0) return
        val last = envPos.lastOrNull()
        if (last != null && abs(pos - last) < 0.03) return // 停滞/重复点
        envPos.add(pos)
        envVal.add(rawAudioLevel)
        if (envPos.size > 24000) { // 约 20 分钟，环形丢最旧
            envPos.subList(0, 4000).clear()
            envVal.subList(0, 4000).clear()
        }
    }

    private fun maybeScoreCalibration() {
        if (!autoCalibEnabled || calibDone || calibScoring) return
        val cur = song ?: return
        if (loadedSongId != cur.id || lyricLines.isEmpty()) return
        if (!hasRecordAudio()) return
        val span = envSpan()
        if (span < maxOf(40.0, calibNextScoreSpan)) return
        calibScoring = true
        val posSnap = ArrayList(envPos)
        val valSnap = ArrayList(envVal)
        val linesSnap = lyricLines
        val songId = cur.id
        val key = calibKey(cur)
        io.execute {
            val result = scoreCalibration(posSnap, valSnap, linesSnap)
            main.post {
                calibScoring = false
                if (song?.id != songId || !autoCalibEnabled) return@post
                if (result != null) {
                    calibSaved[key] = result
                    saveCalibSaved()
                    calibDone = true
                    calibAdvanceTarget = result // tick 里平滑滑过去
                    notifyChange()
                } else {
                    // 置信不足：保持 0，包络再多 15 秒跨度后重试
                    calibNextScoreSpan = span + 15.0
                }
            }
        }
    }

    // 返回可信的提前量（秒，0.1 网格），不可信返回 null。
    // 保守门槛（全部满足）：包络跨度>=40s；可用句>=8（句前停顿>=1.5s、
    // 句后间隔>=1s、±3s 候选范围内包络覆盖>=70%）；包络有动态范围
    // （p90-p10>=0.15，排除恒定电平/假数据）；最优句首上升>=0.09；
    // 与非相邻次优差距>=0.03；|最优|>=0.35 时还要明显优于 0 偏移
    // （>=0.04）；奇偶句分半各自最优与整体最优差<=0.35（防单段巧合）。
    // 打分带 |δ| 小惩罚，平局偏向 0。
    // 注(0.3.7)：az 反馈点歌词 seek 后才对不上，主因在 seek 路径，
    // 校准门槛本版不动；仅清掉旧存值(见 loadCalibSaved)重新测。
    private fun scoreCalibration(pos: List<Double>, vals: List<Float>,
                                 lines: List<LyricLine>): Double? {
        if (pos.size < 400) return null
        // 0.1 秒分箱取平均（seek 重播的重复点在这里合并）
        val sums = HashMap<Int, Double>()
        val counts = HashMap<Int, Int>()
        for (i in pos.indices) {
            val bin = kotlin.math.floor(pos[i] * 10).toInt()
            sums[bin] = (sums[bin] ?: 0.0) + vals[i]
            counts[bin] = (counts[bin] ?: 0) + 1
        }
        val env = HashMap<Int, Double>()
        for ((bin, sum) in sums) env[bin] = sum / (counts[bin] ?: 1)
        fun meanAt(from: Double, to: Double): Double? {
            var sum = 0.0; var n = 0
            var b = kotlin.math.floor(from * 10).toInt()
            val end = kotlin.math.floor(to * 10).toInt()
            while (b <= end) {
                env[b]?.let { sum += it; n++ }
                b++
            }
            return if (n >= 3) sum / n else null
        }
        fun coverage(from: Double, to: Double): Double {
            var n = 0; var total = 0
            var b = kotlin.math.floor(from * 10).toInt()
            val end = kotlin.math.floor(to * 10).toInt()
            while (b <= end) { total++; if (env.containsKey(b)) n++; b++ }
            return if (total == 0) 0.0 else n.toDouble() / total
        }
        val sortedVals = vals.sorted()
        val p10 = sortedVals[(sortedVals.size * 0.10).toInt()]
        val p90 = sortedVals[minOf(sortedVals.size - 1,
            (sortedVals.size * 0.90).toInt())]
        if (p90 - p10 < 0.15f) return null
        val usable = mutableListOf<Double>()
        for (i in lines.indices) {
            val t = lines[i].time
            if (t < 4.0) continue
            val prevGap = if (i == 0) 99.0 else t - lines[i - 1].time
            val nextGap = if (i + 1 < lines.size) lines[i + 1].time - t else 99.0
            if (prevGap < 1.5 || nextGap < 1.0) continue
            // 全部候选 δ 的打分窗都要有包络：[t-4, t+3.6]
            if (coverage(t - 4.0, t + 3.6) < 0.70) continue
            usable.add(t)
        }
        if (usable.size < 8) return null
        fun scoreFor(delta: Double, subset: List<Double>): Double? {
            var sum = 0.0; var n = 0
            for (t in subset) {
                val onset = t - delta
                val pre = meanAt(onset - 1.0, onset - 0.2) ?: continue
                val post = meanAt(onset, onset + 0.5) ?: continue
                sum += post - pre; n++
            }
            if (n < maxOf(4, subset.size * 3 / 4)) return null
            return sum / n - 0.008 * abs(delta)
        }
        val deltas = (-30..30).map { it / 10.0 }
        val scores = deltas.map { it to scoreFor(it, usable) }
        val valid = scores.filter { it.second != null }
        if (valid.size < deltas.size * 3 / 4) return null
        val best = valid.maxByOrNull { it.second!! } ?: return null
        val bestDelta = best.first
        val bestScore = best.second!!
        val rawBest = bestScore + 0.008 * abs(bestDelta)
        if (rawBest < 0.09) return null
        val second = valid.filter { abs(it.first - bestDelta) > 0.3 }
            .maxByOrNull { it.second!! }?.second ?: return null
        if (bestScore - second < 0.03) return null
        if (abs(bestDelta) >= 0.35) {
            val zero = scoreFor(0.0, usable) ?: return null
            if (bestScore - zero < 0.04) return null
        }
        // 分半一致性：奇偶句各自最优都要落在整体最优附近
        val halves = listOf(usable.filterIndexed { i, _ -> i % 2 == 0 },
            usable.filterIndexed { i, _ -> i % 2 == 1 })
        for (half in halves) {
            if (half.size < 4) return null
            val halfBest = deltas.mapNotNull { d ->
                scoreFor(d, half)?.let { d to it }
            }.maxByOrNull { it.second }?.first ?: return null
            if (abs(halfBest - bestDelta) > 0.35) return null
        }
        return bestDelta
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
