package com.az.cmusic.player

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : Activity() {
    private val io = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var bgView: BackgroundView
    private lateinit var homeContainer: FrameLayout
    private var vinyl: VinylView? = null
    private var titleText: TextView? = null
    private var artistText: TextView? = null
    private var msgText: TextView? = null
    private var lyricsScroll: ScrollView? = null
    private var lyricsBox: LinearLayout? = null
    private var lyricViews: List<TextView> = emptyList()
    private var lastLyricIndex = -2
    private var manualLyricUntil = 0L
    private var wave: WaveProgressView? = null
    private var timeCur: TextView? = null
    private var timeTotal: TextView? = null
    private var scrubProgress: Double? = null
    private var playBtn: IconView? = null
    private var heartBtn: IconView? = null
    private var repeatBtn: TextView? = null
    private var shuffleBtn: TextView? = null
    private var repeatIcon: IconView? = null
    private var shuffleIcon: IconView? = null
    private var avatarBtn: FrameLayout? = null
    private var lyricZoom = false
    private var vinylRotation = 0f
    private var lastTickMs = 0L
    private var bgBitmap: Bitmap? = null
    private var bgBitmapPath = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Player.init(this)
        AccountAvatar.refreshMissing()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        root = FrameLayout(this)
        bgView = BackgroundView(this)
        root.addView(bgView, FrameLayout.LayoutParams(-1, -1))
        homeContainer = FrameLayout(this)
        root.addView(homeContainer, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        buildHome()
        Player.onChange = { refreshHome() }
        Player.onTick = { tickHome() }
        refreshHome()
    }

    override fun onResume() {
        super.onResume()
        bgView.resumeVideo()
        refreshHome()
    }

    override fun onPause() {
        super.onPause()
        bgView.pauseVideo()
    }

    override fun onDestroy() {
        Player.onChange = null
        Player.onTick = null
        super.onDestroy()
    }

    private fun haptic(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun circleBg(alpha: Int = 0x29): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor((alpha shl 24) or 0xFFFFFF)
        }

    private fun iconButton(icon: String, boxDp: Int, circle: Boolean,
                           onClick: () -> Unit): IconView {
        return IconView(this, icon).apply {
            if (circle) background = circleBg(0x29)
            val pad = dp(this@MainActivity, when (boxDp) { 36 -> 9.5f; 44 -> 9f; else -> 11.5f })
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                dp(this@MainActivity, boxDp.toFloat()), dp(this@MainActivity, boxDp.toFloat()))
            setOnClickListener { haptic(it); onClick() }
        }
    }

    private fun buildHome() {
        homeContainer.removeAllViews()
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels

        // 同 iOS：VStack 间距 10，横向边距 24，顶部留 26（+状态栏），控件锚底
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(this@MainActivity, 24f), dp(this@MainActivity, 26f),
                dp(this@MainActivity, 24f), dp(this@MainActivity, 10f))
        }
        homeContainer.addView(column, FrameLayout.LayoutParams(-1, -1))

        // 黑胶居中（点歌名放大歌词时缩小上移）
        val vinylSize = minOf((screenW * 0.68f).toInt(), dp(this, 272f))
        vinyl = VinylView(this).apply {
            layoutParams = LinearLayout.LayoutParams(vinylSize, vinylSize).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        column.addView(vinyl)

        titleText = TextView(this).apply {
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(-1, dp(this@MainActivity, 32f)).apply {
                topMargin = dp(this@MainActivity, 10f)
            }
            setOnClickListener {
                haptic(it)
                lyricZoom = !lyricZoom
                applyLyricZoom()
            }
        }
        column.addView(titleText)

        artistText = TextView(this).apply {
            textSize = 15f
            setTextColor(0xBFFFFFFF.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(-1, dp(this@MainActivity, 20f)).apply {
                topMargin = dp(this@MainActivity, 5f)
            }
        }
        column.addView(artistText)

        // 歌词区紧跟歌名（固定高 156，切歌不跳；左对齐大字）
        lyricsScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, dp(this@MainActivity, 156f)).apply {
                topMargin = dp(this@MainActivity, 10f)
            }
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_MOVE)
                    manualLyricUntil = System.currentTimeMillis() + 4000
                false
            }
        }
        lyricsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(this@MainActivity, 56f), 0, dp(this@MainActivity, 56f))
        }
        lyricsScroll!!.addView(lyricsBox)
        column.addView(lyricsScroll)

        // 弹性空白：长屏上把进度/控制锚到底部，歌词不被拉开
        column.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))

        // 波浪进度（整宽）+ 时间在波浪下方左右
        wave = WaveProgressView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(this@MainActivity, 38f))
            contentDescription = "播放进度"
            onScrub = { p -> scrubProgress = p; tickHome() }
            onSeek = { p ->
                haptic(this)
                Player.seek(p * Player.duration)
            }
        }
        column.addView(wave)
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(this@MainActivity, 8f)
            }
        }
        timeCur = TextView(this).apply {
            textSize = 12f
            setTextColor(0xBFFFFFFF.toInt())
            text = "0:00"
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 46f), -2)
        }
        timeTotal = TextView(this).apply {
            textSize = 12f
            setTextColor(0xBFFFFFFF.toInt())
            text = "0:00"
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 46f), -2)
        }
        timeRow.addView(timeCur)
        timeRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        timeRow.addView(timeTotal)
        column.addView(timeRow)

        // 循环左 / 随机右（进度下方，互斥；激活绿色）
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, dp(this@MainActivity, 32f)).apply {
                topMargin = dp(this@MainActivity, 8f)
            }
        }
        repeatIcon = IconView(this, "repeat", 0x8CFFFFFF.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 16f), dp(this@MainActivity, 16f))
        }
        repeatBtn = TextView(this).apply {
            textSize = 12f
            setTextColor(0x8CFFFFFF.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 8f), 0)
        }
        val repeatBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 104f), -1)
            addView(repeatIcon); addView(repeatBtn)
            setOnClickListener { haptic(it); Player.cycleRepeat() }
        }
        shuffleIcon = IconView(this, "shuffle", 0x8CFFFFFF.toInt()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 16f), dp(this@MainActivity, 16f))
        }
        shuffleBtn = TextView(this).apply {
            textSize = 12f
            setTextColor(0x8CFFFFFF.toInt())
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(this@MainActivity, 4f), 0, 0, 0)
        }
        val shuffleBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 72f), -1)
            addView(shuffleIcon); addView(shuffleBtn)
            setOnClickListener { haptic(it); Player.toggleShuffle() }
        }
        modeRow.addView(repeatBox)
        modeRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        modeRow.addView(shuffleBox)
        column.addView(modeRow)

        // 控制行：爱心 36 / 上一首 44 / 播放 64 圆 / 下一首 44 / 待放 36，中间三键间距 28
        val controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(this@MainActivity, 10f)
            }
        }
        heartBtn = iconButton("heart", 36, circle = false) {
            Player.song?.let { Player.toggleFav(it) }
        }
        val prevBtn = iconButton("prev", 44, circle = false) { Player.prev() }
        playBtn = IconView(this, "playCircle").apply {
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 64f), dp(this@MainActivity, 64f)).apply {
                leftMargin = dp(this@MainActivity, 28f); rightMargin = dp(this@MainActivity, 28f)
            }
            contentDescription = "播放/暂停"
            setOnClickListener { haptic(it); Player.toggle() }
        }
        val nextBtn = iconButton("next", 44, circle = false) { Player.next() }
        val queueBtn = iconButton("queue", 36, circle = false) { showQueue() }
        controlRow.addView(heartBtn)
        controlRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        controlRow.addView(prevBtn)
        controlRow.addView(playBtn)
        controlRow.addView(nextBtn)
        controlRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        controlRow.addView(queueBtn)
        column.addView(controlRow)

        // 状态提示（浮动胶囊，不挤布局）
        msgText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(this@MainActivity, 12f).toFloat()
                setColor(0x73000000)
            }
            setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 6f),
                dp(this@MainActivity, 12f), dp(this@MainActivity, 6f))
            visibility = View.GONE
        }
        homeContainer.addView(msgText, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            topMargin = (screenH * 0.52f).toInt()
        })

        // 右上角竖排圆图标：账号头像 / 搜索 / 曲库 / 设置（40 圆，间距 10，右 16）
        val sideBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        avatarBtn = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 40f), dp(this@MainActivity, 40f))
            background = circleBg(0x29)
            setOnClickListener { haptic(it); showAccount() }
        }
        sideBar.addView(avatarBtn)
        for ((icon, act) in listOf<Pair<String, () -> Unit>>(
                "search" to { showSearch() },
                "disc" to { showLibrary() },
                "gear" to { showSettings() })) {
            val b = iconButton(icon, 40, circle = true, onClick = act)
            (b.layoutParams as LinearLayout.LayoutParams).topMargin = dp(this, 10f)
            sideBar.addView(b)
        }
        homeContainer.addView(sideBar, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.END or Gravity.TOP
            topMargin = dp(this@MainActivity, 6f)
            rightMargin = dp(this@MainActivity, 16f)
        })

        // 大歌词模式下滑恢复
        var downY = 0f
        column.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> downY = event.y
                MotionEvent.ACTION_UP -> {
                    if (lyricZoom && event.y - downY > dp(this, 80f)) {
                        lyricZoom = false
                        applyLyricZoom()
                    }
                }
            }
            false
        }
        applyLyricZoom()
    }

    private fun applyLyricZoom() {
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val vinylSize = minOf((screenW * 0.68f).toInt(), dp(this, 272f))
        vinyl?.let {
            val target = if (lyricZoom) dp(this, 118f) else vinylSize
            it.layoutParams = LinearLayout.LayoutParams(target, target).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            it.requestLayout()
        }
        lyricsScroll?.let {
            val h = if (lyricZoom) maxOf(dp(this, 330f), (screenH * 0.44f).toInt())
                    else dp(this, 156f)
            it.layoutParams = LinearLayout.LayoutParams(-1, h).apply {
                topMargin = dp(this@MainActivity, 10f)
            }
            it.requestLayout()
        }
        lyricsBox?.setPadding(dp(this, 4f),
            if (lyricZoom) dp(this, 160f) else dp(this, 56f),
            dp(this, 4f),
            if (lyricZoom) dp(this, 160f) else dp(this, 56f))
        lastLyricIndex = -2
        rebuildLyrics()
    }

    private fun rebuildLyrics() {
        val box = lyricsBox ?: return
        box.removeAllViews()
        val lines = Player.lyricLines
        if (lines.isEmpty()) {
            val tv = TextView(this).apply {
                text = if (Player.song == null) ""
                       else Player.lyricMsg.ifEmpty { "暂无歌词" }
                textSize = if (lyricZoom) 26f else 19f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0x80FFFFFF.toInt())
            }
            box.addView(tv)
            lyricViews = emptyList()
            return
        }
        lyricViews = lines.map { line ->
            TextView(this).apply {
                text = line.text
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(this@MainActivity, 2f), 0, dp(this@MainActivity, 2f))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(this@MainActivity, if (lyricZoom) 16f else 8f)
                }
                setOnClickListener { haptic(it); Player.seekToLyric(line) }
            }.also { box.addView(it) }
        }
        lastLyricIndex = -2
        tickHome()
    }

    private fun fmtTime(t: Double): String =
        "%d:%02d".format((t / 60).toInt(), (t % 60).toInt())

    private fun refreshHome() {
        val cur = Player.song
        titleText?.text = cur?.title ?: "还没有选歌"
        artistText?.text = when {
            cur == null -> "去歌单或搜索选一首"
            cur.album.isEmpty() -> cur.artist
            else -> "${cur.artist} · ${cur.album}"
        }
        vinyl?.cover = Player.coverBitmap
        vinyl?.colors = if (Player.coverColors.isNotEmpty()) Player.coverColors
                        else cur?.colors ?: listOf("2A2A2E", "1C1C20", "101012")
        vinyl?.invalidate()
        playBtn?.icon = if (Player.playing) "pauseCircle" else "playCircle"
        playBtn?.invalidate()
        val fav = cur != null && Player.favorites.contains(cur.id)
        heartBtn?.icon = if (fav) "heartFill" else "heart"
        heartBtn?.tint = if (fav) Color.parseColor("#FF2D55") else Color.WHITE
        heartBtn?.invalidate()
        repeatBtn?.text = when (Player.repeatMode) {
            1 -> "单曲循环"; 2 -> "列表循环"; else -> "顺序"
        }
        val green = Color.parseColor("#34C759")
        val dim = 0x8CFFFFFF.toInt()
        repeatIcon?.icon = if (Player.repeatMode == 1) "repeat1" else "repeat"
        repeatIcon?.tint = if (Player.repeatMode == 0) dim else green
        repeatIcon?.invalidate()
        repeatBtn?.setTextColor(if (Player.repeatMode == 0) dim else green)
        shuffleBtn?.text = "随机"
        shuffleIcon?.tint = if (Player.shuffle) green else dim
        shuffleIcon?.invalidate()
        shuffleBtn?.setTextColor(if (Player.shuffle) green else dim)
        val m = Player.msg
        msgText?.text = m
        msgText?.visibility = if (m.isEmpty()) View.GONE else View.VISIBLE
        wave?.seedKey = cur?.id ?: ""
        refreshBackground()
        refreshAvatar()
        rebuildLyrics()
        tickHome()
    }

    private fun refreshBackground() {
        val file = Player.bgFile()
        when {
            Player.bgMode == "image" && file != null -> {
                if (bgBitmapPath != file.absolutePath) {
                    bgBitmapPath = file.absolutePath
                    io.execute {
                        val bmp = BitmapFactory.decodeFile(file.absolutePath)
                        main.post {
                            bgBitmap = bmp
                            if (bmp != null) bgView.showImage(bmp)
                        }
                    }
                } else bgBitmap?.let { bgView.showImage(it) }
            }
            Player.bgMode == "video" && file != null -> bgView.showVideo(file.absolutePath)
            else -> bgView.showDefault(
                if (Player.coverColors.isNotEmpty()) Player.coverColors
                else Player.song?.colors ?: listOf("141416", "1C1C20", "101012"))
        }
    }

    private fun refreshAvatar() {
        val btn = avatarBtn ?: return
        btn.removeAllViews()
        val url = Prefs.getString("currentAvatarURL")
        val fallback = IconView(this, "person").apply {
            val pad = dp(this@MainActivity, 9f)
            setPadding(pad, pad, pad, pad)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        btn.addView(fallback)
        if (url.isNotEmpty()) {
            Player.loadBitmap(url) { bmp ->
                if (bmp != null) {
                    btn.removeAllViews()
                    val iv = ImageView(this).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(-1, -1)
                        clipToOutline = true
                        outlineProvider = object : android.view.ViewOutlineProvider() {
                            override fun getOutline(view: View, outline: android.graphics.Outline) {
                                outline.setOval(0, 0, view.width, view.height)
                            }
                        }
                    }
                    btn.addView(iv)
                }
            }
        }
    }

    private fun tickHome() {
        val now = System.currentTimeMillis()
        if (Player.playing && lastTickMs > 0) {
            vinylRotation = (vinylRotation + (now - lastTickMs) / 1000f * (360f / 14f)) % 360f
            vinyl?.rotationDeg = vinylRotation
            vinyl?.scaleFactor = 1f
        } else {
            vinyl?.scaleFactor = 0.85f
        }
        lastTickMs = now
        vinyl?.invalidate()
        val p = scrubProgress ?: Player.progress
        wave?.progress = p
        wave?.invalidate()
        timeCur?.text = fmtTime(p * Player.duration)
        timeTotal?.text = fmtTime(Player.duration)
        // 歌词高亮滚动
        val lines = Player.lyricLines
        if (lines.isNotEmpty() && lyricViews.size == lines.size) {
            val cur = lines.indexOfLast { it.time <= Player.position }
            if (cur != lastLyricIndex) {
                lastLyricIndex = cur
                lyricViews.forEachIndexed { i, tv ->
                    val isCur = i == cur
                    tv.textSize = when {
                        isCur && lyricZoom -> 36f
                        isCur -> 24f
                        lyricZoom -> 27f
                        else -> 19f
                    }
                    tv.setTextColor(if (isCur) Color.WHITE else 0x73FFFFFF)
                    tv.alpha = 1f
                    tv.setShadowLayer(if (isCur) dp(this@MainActivity, 8f).toFloat() else 0f,
                        0f, 0f, 0x99FFFFFF.toInt())
                }
                if (cur >= 0 && System.currentTimeMillis() > manualLyricUntil) {
                    val target = lyricViews[cur]
                    lyricsScroll?.post {
                        val boxH = lyricsScroll!!.height
                        lyricsScroll!!.smoothScrollTo(0,
                            maxOf(0, target.top - boxH / 2 + target.height / 2))
                    }
                }
            }
        }
    }

    // ---- 通用页面容器（全屏覆盖层）----
    private fun showPage(title: String, build: (LinearLayout) -> Unit): FrameLayout {
        val page = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#121214"))
            isClickable = true
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 48f), dp(this@MainActivity, 16f), dp(this@MainActivity, 16f))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val back = TextView(this).apply {
            text = "‹ 返回"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(0, dp(this@MainActivity, 8f), dp(this@MainActivity, 16f), dp(this@MainActivity, 8f))
            setOnClickListener { haptic(it); root.removeView(page) }
        }
        val titleTv = TextView(this).apply {
            text = title
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            maxLines = 1
        }
        header.addView(back)
        header.addView(titleTv)
        column.addView(header)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 30f))
        }
        scroll.addView(content)
        column.addView(scroll)
        page.addView(column, FrameLayout.LayoutParams(-1, -1))
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        build(content)
        return page
    }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(0x99FFFFFF.toInt())
        setPadding(0, dp(this@MainActivity, 18f), 0, dp(this@MainActivity, 8f))
    }

    private fun bodyText(text: String, size: Float = 14f, color: Int = Color.WHITE): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            setPadding(0, dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 4f))
        }

    private fun coverView(img: String, colors: List<String>, sizeDp: Int): FrameLayout {
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, sizeDp.toFloat()),
                dp(this@MainActivity, sizeDp.toFloat()))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                colors.map { hexColor(it) }.toIntArray()).apply {
                cornerRadius = dp(this@MainActivity, 10f).toFloat()
            }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height,
                        dp(view.context, 10f).toFloat())
                }
            }
        }
        if (img.isNotEmpty()) {
            Player.loadBitmap(img) { bmp ->
                if (bmp != null) {
                    val iv = ImageView(this).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(-1, -1)
                    }
                    frame.addView(iv)
                }
            }
        }
        return frame
    }

    private fun songRow(song: Song, subtitle: String = "", onPlay: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 7f), 0, dp(this@MainActivity, 7f))
        }
        row.addView(coverView(song.img, song.colors, 48))
        val isCurrent = Player.song?.id == song.id
        val play = IconView(this, if (isCurrent && Player.playing) "pause" else "play",
            Color.parseColor("#0A84FF")).apply {
            val pad = dp(this@MainActivity, 11f); setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 42f), dp(this@MainActivity, 42f))
            setOnClickListener {
                haptic(it)
                if (isCurrent) Player.toggle() else onPlay()
            }
        }
        row.addView(play)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(this).apply {
            text = song.title
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
        })
        texts.addView(TextView(this).apply {
            text = subtitle.ifEmpty { "${song.artist} · ${song.platform}" }
            textSize = 12f
            setTextColor(0x99FFFFFF.toInt())
            maxLines = 1
        })
        row.addView(texts)
        val heart = IconView(this,
            if (Player.favorites.contains(song.id)) "heartFill" else "heart",
            if (Player.favorites.contains(song.id))
                Color.parseColor("#FF2D55") else 0x99FFFFFF.toInt()).apply {
            val pad = dp(this@MainActivity, 10f); setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 40f), dp(this@MainActivity, 40f))
            setOnClickListener {
                haptic(it)
                Player.toggleFav(song)
                icon = if (Player.favorites.contains(song.id)) "heartFill" else "heart"
                tint = if (Player.favorites.contains(song.id))
                    Color.parseColor("#FF2D55") else 0x99FFFFFF.toInt()
                invalidate()
            }
        }
        row.addView(heart)
        row.setOnClickListener { haptic(it); onPlay() }
        return row
    }

    private fun sortMenuButton(modeKey: String, ascKey: String, onPick: () -> Unit): TextView {
        fun label(): String {
            val mode = Prefs.getString(modeKey, "original")
            val asc = Prefs.getBool(ascKey, true)
            return "⇅ " + when (mode) {
                "addedDate" -> "添加日期" + if (asc) " ↑" else " ↓"
                "title" -> "歌名" + if (asc) " ↑" else " ↓"
                else -> "默认顺序"
            }
        }
        return TextView(this).apply {
            text = label()
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 8f), dp(this@MainActivity, 10f), dp(this@MainActivity, 8f))
            setOnClickListener { v ->
                haptic(v)
                val options = listOf(
                    "默认顺序" to ("original" to true),
                    "添加日期升序" to ("addedDate" to true),
                    "添加日期降序" to ("addedDate" to false),
                    "歌名升序" to ("title" to true),
                    "歌名降序" to ("title" to false)
                )
                AlertDialog.Builder(this@MainActivity)
                    .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                        val (mode, asc) = options[which].second
                        Prefs.putString(modeKey, mode)
                        Prefs.putBool(ascKey, asc)
                        text = label()
                        onPick()
                    }.show()
            }
        }
    }

    private fun showLibrary() {
        showPage("曲库") { content ->
            val cards = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            fun card(title: String, glyph: String, onClick: () -> Unit): View {
                return LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = dp(this@MainActivity, 14f).toFloat()
                        setColor(0x1AFFFFFF)
                    }
                    setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 16f),
                        dp(this@MainActivity, 14f), dp(this@MainActivity, 16f))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                        rightMargin = dp(this@MainActivity, 8f)
                    }
                    addView(IconView(context, glyph).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            dp(context, 22f), dp(context, 22f))
                    })
                    addView(TextView(context).apply {
                        text = "  $title"; textSize = 16f
                        typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                    })
                    setOnClickListener { haptic(it); onClick() }
                }
            }
            cards.addView(card("我的歌单", "note") { showPlaylists() })
            cards.addView(card("我的收藏", "heartFill") { showFavorites() })
            content.addView(cards)

            var tab = 0
            val tabRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(this@MainActivity, 16f), 0, dp(this@MainActivity, 8f))
            }
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun renderTab() {
                listBox.removeAllViews()
                val songs = Player.queue
                if (songs.isEmpty()) {
                    listBox.addView(bodyText("还没有歌曲，去「我的歌单」或搜索添加",
                        color = 0x99FFFFFF.toInt()))
                    return
                }
                when (tab) {
                    0 -> { // 专辑墙
                        val albums = songs.groupBy { it.album.ifEmpty { "未知专辑" } }
                        var row: LinearLayout? = null
                        albums.entries.forEachIndexed { i, (album, list) ->
                            if (i % 3 == 0) {
                                row = LinearLayout(this).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                }
                                listBox.addView(row)
                            }
                            val first = list.first()
                            val cell = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                                    setMargins(dp(this@MainActivity, 4f), dp(this@MainActivity, 4f),
                                        dp(this@MainActivity, 4f), dp(this@MainActivity, 10f))
                                }
                            }
                            val coverFrame = FrameLayout(this)
                            coverFrame.addView(coverView(first.img, first.colors, 104))
                            val playBadge = IconView(this,
                                if (Player.song?.id == first.id && Player.playing) "pause" else "play").apply {
                                val pad = dp(this@MainActivity, 9f); setPadding(pad, pad, pad, pad)
                                background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(0x990A84FF.toInt())
                                }
                                layoutParams = FrameLayout.LayoutParams(
                                    dp(this@MainActivity, 32f), dp(this@MainActivity, 32f)).apply {
                                    gravity = Gravity.END or Gravity.BOTTOM
                                    rightMargin = dp(this@MainActivity, 6f)
                                    bottomMargin = dp(this@MainActivity, 6f)
                                }
                                setOnClickListener {
                                    haptic(it)
                                    if (Player.song?.id == first.id) Player.toggle()
                                    else Player.playSong(first, Player.queue)
                                }
                            }
                            coverFrame.addView(playBadge)
                            cell.addView(coverFrame)
                            cell.addView(TextView(this).apply {
                                text = album; textSize = 14f
                                typeface = Typeface.DEFAULT_BOLD
                                setTextColor(Color.WHITE); maxLines = 1
                            })
                            cell.addView(TextView(this).apply {
                                text = first.artist; textSize = 12f
                                setTextColor(0x99FFFFFF.toInt()); maxLines = 1
                            })
                            cell.setOnClickListener {
                                haptic(it)
                                Player.playSong(first, Player.queue)
                            }
                            row?.addView(cell)
                        }
                    }
                    1 -> { // 歌手
                        val artists = songs.groupBy { it.artist }
                        for ((artist, list) in artists) {
                            listBox.addView(sectionLabel("$artist（${list.size} 首）"))
                            for (s in list) listBox.addView(songRow(s) {
                                Player.playSong(s, Player.queue)
                            })
                        }
                    }
                    else -> for (s in songs) listBox.addView(songRow(s) {
                        Player.playSong(s, Player.queue)
                    })
                }
            }
            listOf("专辑墙", "歌手", "曲目").forEachIndexed { i, name ->
                val tv = TextView(this).apply {
                    text = name
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 8f),
                        dp(this@MainActivity, 16f), dp(this@MainActivity, 8f))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                fun style() {
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(this@MainActivity, 10f).toFloat()
                        setColor(if (tab == i) 0x33FFFFFF else 0x00000000)
                    }
                    tv.setTextColor(if (tab == i) Color.WHITE else 0x99FFFFFF.toInt())
                }
                tv.setOnClickListener { haptic(it); tab = i; renderTab()
                    for (j in 0 until tabRow.childCount) {
                        val child = tabRow.getChildAt(j) as TextView
                        child.background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 10f).toFloat()
                            setColor(if (tab == j) 0x33FFFFFF else 0x00000000)
                        }
                        child.setTextColor(if (tab == j) Color.WHITE else 0x99FFFFFF.toInt())
                    }
                }
                style()
                tabRow.addView(tv)
            }
            content.addView(tabRow)
            content.addView(listBox)
            renderTab()
        }
    }

    private fun showQueue() {
        showPage("待放歌单") { content ->
            val toolbar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val modeBtn = IconView(this, "repeat").apply {
                val pad = dp(this@MainActivity, 10f); setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 44f), dp(this@MainActivity, 44f))
                contentDescription = "循环/随机切换"
            }
            fun refreshMode() {
                modeBtn.icon = when {
                    Player.shuffle -> "shuffle"
                    Player.repeatMode == 1 -> "repeat1"
                    else -> "repeat"
                }
                modeBtn.invalidate()
            }
            modeBtn.setOnClickListener { haptic(it); Player.toggleQueueMode(); refreshMode() }
            refreshMode()
            toolbar.addView(modeBtn)
            toolbar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun render() {
                listBox.removeAllViews()
                if (Player.queue.isEmpty()) {
                    listBox.addView(bodyText("待放是空的", color = 0x99FFFFFF.toInt()))
                    return
                }
                Player.queue.forEachIndexed { i, s ->
                    val sub = when (i) {
                        Player.index -> "正在播放"
                        Player.index + 1 -> "下一首"
                        else -> "${s.artist} · ${s.platform}"
                    }
                    val row = songRow(s, sub) { Player.playQueueAt(i) }
                    val remove = TextView(this).apply {
                        text = "✕"
                        textSize = 15f
                        setTextColor(0x99FFFFFF.toInt())
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 36f), dp(this@MainActivity, 40f))
                        setOnClickListener {
                            haptic(it)
                            if (i != Player.index) {
                                Player.queue.removeAt(i)
                                if (i < Player.index) Player.index--
                                render()
                            }
                        }
                    }
                    (row as LinearLayout).addView(remove)
                    listBox.addView(row)
                }
            }
            toolbar.addView(sortMenuButton("queueSortMode", "queueSortAscending") {
                val mode = Prefs.getString("queueSortMode", "original")
                val asc = Prefs.getBool("queueSortAscending", true)
                val curId = Player.song?.id
                Player.queue = sortedSongs(Player.queue, mode, asc).toMutableList()
                Player.index = Player.queue.indexOfFirst { it.id == curId }.coerceAtLeast(0)
                render()
            })
            val clear = TextView(this).apply {
                text = "清空"
                textSize = 15f
                setTextColor(Color.parseColor("#FF453A"))
                setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 8f), dp(this@MainActivity, 10f), dp(this@MainActivity, 8f))
                setOnClickListener {
                    haptic(it)
                    val cur = Player.song
                    if (cur != null) { Player.queue = mutableListOf(cur); Player.index = 0 }
                    else Player.queue = mutableListOf()
                    render()
                }
            }
            toolbar.addView(clear)
            content.addView(toolbar)
            content.addView(listBox)
            render()
        }
    }

    private fun showFavorites() {
        showPage("我的收藏") { content ->
            if (Player.favSongs.isEmpty()) {
                content.addView(bodyText("还没有收藏，点爱心收藏歌曲",
                    color = 0x99FFFFFF.toInt()))
                return@showPage
            }
            for (s in Player.favSongs.toList()) {
                content.addView(songRow(s) {
                    Player.playSong(s, Player.favSongs.toList(), null, "我的收藏")
                })
            }
        }
    }

    private fun showPlaylists() {
        showPage("我的歌单") { content ->
            val status = bodyText("拉取四家歌单中…", color = 0x99FFFFFF.toInt())
            content.addView(status)
            val refresh = TextView(this).apply {
                text = "刷新"
                textSize = 15f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(0, dp(this@MainActivity, 6f), 0, dp(this@MainActivity, 6f))
            }
            content.addView(refresh)
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            content.addView(box)
            fun load() {
                status.text = "拉取四家歌单中…"
                box.removeAllViews()
                io.execute {
                    val sections = PLATFORMS.map { pf ->
                        try {
                            Triple(pf.name, PlatformAPI.playlists(pf.name), "")
                        } catch (e: Exception) {
                            Triple(pf.name, emptyList<PlaylistInfo>(), e.message ?: "拉取失败")
                        }
                    }
                    main.post {
                        status.text = ""
                        box.removeAllViews()
                        for ((name, list, err) in sections) {
                            box.addView(sectionLabel(name))
                            if (err.isNotEmpty())
                                box.addView(bodyText(err, 13f, 0x99FFFFFF.toInt()))
                            for (pl in list) {
                                val row = LinearLayout(this).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.CENTER_VERTICAL
                                    setPadding(0, dp(this@MainActivity, 7f), 0, dp(this@MainActivity, 7f))
                                }
                                row.addView(coverView(pl.cover,
                                    PlatformAPI.colors(pl.platform), 48))
                                val texts = LinearLayout(this).apply {
                                    orientation = LinearLayout.VERTICAL
                                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                                    setPadding(dp(this@MainActivity, 12f), 0, 0, 0)
                                }
                                texts.addView(TextView(this).apply {
                                    text = pl.name; textSize = 16f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(Color.WHITE); maxLines = 1
                                })
                                texts.addView(TextView(this).apply {
                                    text = if (pl.count > 0) "${pl.count} 首" else pl.platform
                                    textSize = 12f; setTextColor(0x99FFFFFF.toInt())
                                })
                                row.addView(texts)
                                val play = IconView(this, "play",
                                    Color.parseColor("#0A84FF")).apply {
                                    val pad = dp(this@MainActivity, 12f)
                                    setPadding(pad, pad, pad, pad)
                                    layoutParams = LinearLayout.LayoutParams(
                                        dp(this@MainActivity, 44f), dp(this@MainActivity, 44f))
                                    setOnClickListener {
                                        haptic(it)
                                        io.execute {
                                            try {
                                                val tracks = PlatformAPI.tracks(pl)
                                                main.post {
                                                    tracks.firstOrNull()?.let { first ->
                                                        Player.playSong(first, tracks, pl)
                                                    }
                                                }
                                            } catch (e: Exception) {
                                                main.post {
                                                    Toast.makeText(this@MainActivity,
                                                        e.message, Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    }
                                }
                                row.addView(play)
                                row.setOnClickListener { haptic(it); showPlaylistDetail(pl) }
                                box.addView(row)
                            }
                        }
                    }
                }
            }
            refresh.setOnClickListener { haptic(it); load() }
            load()
        }
    }

    private fun showPlaylistDetail(pl: PlaylistInfo) {
        showPage(pl.name) { content ->
            val status = bodyText("加载中…", 13f, 0x99FFFFFF.toInt())
            val toolbar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            toolbar.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            var tracks: List<Song> = emptyList()
            fun render() {
                listBox.removeAllViews()
                val mode = Prefs.getString("playlistSortMode", "original")
                val asc = Prefs.getBool("playlistSortAscending", true)
                val display = sortedSongs(tracks, mode, asc)
                for (s in display) {
                    listBox.addView(songRow(s) { Player.playSong(s, display, pl) })
                }
            }
            toolbar.addView(sortMenuButton("playlistSortMode", "playlistSortAscending") { render() })
            content.addView(toolbar)
            content.addView(listBox)
            io.execute {
                try {
                    val result = PlatformAPI.tracks(pl)
                    main.post {
                        tracks = result
                        status.text = if (result.isEmpty()) "没有歌曲"
                            else "${result.size} 首，点歌加入待放并用音源解析播放"
                        render()
                    }
                } catch (e: Exception) {
                    main.post { status.text = "拉取失败：${e.message}" }
                }
            }
        }
    }

    private fun showSearch() {
        showPage("搜索") { content ->
            var platform = "网易云"
            var searched = false
            val platformRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val inputRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(this@MainActivity, 12f), 0, dp(this@MainActivity, 8f))
            }
            val input = EditText(this).apply {
                hint = "搜歌曲"
                setHintTextColor(0x66FFFFFF)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 12f).toFloat()
                    setColor(0x1AFFFFFF)
                }
                setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 14f), dp(this@MainActivity, 12f))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            }
            val searchBtn = TextView(this).apply {
                text = "搜索"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 10f), dp(this@MainActivity, 6f), dp(this@MainActivity, 10f))
            }
            inputRow.addView(input)
            inputRow.addView(searchBtn)
            val msg = bodyText("", 13f, 0x99FFFFFF.toInt())
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

            fun doSearch() {
                val q = input.text.toString().trim()
                if (q.isEmpty()) return
                searched = true
                msg.text = "搜索中…"
                box.removeAllViews()
                if (platform != "网易云") {
                    msg.text = "${platform}搜索 v1 占位，先用网易云或导入音源"
                    return
                }
                io.execute {
                    try {
                        val obj = Http.json(
                            "https://music.163.com/api/cloudsearch/pc?s=${qEnc(q)}&type=1&offset=0&limit=20",
                            referer = "https://music.163.com/")
                        val songs = obj.dict("result").dicts("songs").mapNotNull { d ->
                            val id = d.intVal("id")
                            val name = d.str("name")
                            if (id <= 0 || name.isEmpty()) return@mapNotNull null
                            val artists = (if (d.has("ar")) d.dicts("ar") else d.dicts("artists"))
                                .joinToString("/") { it.str("name") }
                            val al = if (d.has("al")) d.dict("al") else d.dict("album")
                            Song(id = "wy$id", title = name, artist = artists,
                                album = al.str("name"),
                                colors = PlatformAPI.colors("网易云"), platform = "网易云",
                                source = "wy", rawId = id.toString(), img = al.str("picUrl"),
                                durationSec = (if (d.has("dt")) d.intVal("dt")
                                               else d.intVal("duration")) / 1000.0)
                        }
                        main.post {
                            msg.text = if (songs.isEmpty()) "没搜到"
                                       else "点歌曲加入待放（播放需导入音源解析）"
                            box.removeAllViews()
                            for (s in songs) box.addView(songRow(s) {
                                Player.playSong(s, songs)
                            })
                        }
                    } catch (e: Exception) {
                        main.post { msg.text = "搜索失败，检查网络" }
                    }
                }
            }

            fun loadHot() {
                if (searched) return
                box.removeAllViews()
                val header = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                header.addView(TextView(this).apply {
                    text = "热门搜索"; textSize = 17f
                    typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                val refreshBtn = IconView(this, "refresh").apply {
                    val pad = dp(this@MainActivity, 8f); setPadding(pad, pad, pad, pad)
                    layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 36f), dp(this@MainActivity, 36f))
                    setOnClickListener { haptic(it); loadHot() }
                }
                header.addView(refreshBtn)
                box.addView(header)
                val hotBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                hotBox.addView(bodyText("加载中…", 13f, 0x99FFFFFF.toInt()))
                box.addView(hotBox)
                io.execute {
                    try {
                        val obj = Http.json("https://music.163.com/api/search/hot?type=1111",
                            referer = "https://music.163.com/")
                        val words = obj.dict("result").dicts("hots").map { it.str("first") }
                            .filter { it.isNotEmpty() }
                        main.post {
                            if (searched) return@post
                            hotBox.removeAllViews()
                            if (words.isEmpty()) {
                                hotBox.addView(bodyText("热门搜索加载失败，点右上角刷新重试",
                                    13f, 0x99FFFFFF.toInt()))
                                return@post
                            }
                            var row: LinearLayout? = null
                            words.forEachIndexed { i, word ->
                                if (i % 2 == 0) {
                                    row = LinearLayout(this).apply {
                                        orientation = LinearLayout.HORIZONTAL
                                    }
                                    hotBox.addView(row)
                                }
                                val chip = TextView(this).apply {
                                    text = "${i + 1}  $word"
                                    textSize = 14f
                                    setTextColor(Color.WHITE)
                                    maxLines = 1
                                    background = GradientDrawable().apply {
                                        cornerRadius = dp(this@MainActivity, 17f).toFloat()
                                        setColor(0x1AFFFFFF)
                                    }
                                    setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 8f),
                                        dp(this@MainActivity, 12f), dp(this@MainActivity, 8f))
                                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                                        setMargins(dp(this@MainActivity, 4f), dp(this@MainActivity, 4f),
                                            dp(this@MainActivity, 4f), dp(this@MainActivity, 4f))
                                    }
                                    setOnClickListener {
                                        haptic(it)
                                        input.setText(word)
                                        platform = "网易云"
                                        doSearch()
                                    }
                                }
                                row?.addView(chip)
                            }
                        }
                    } catch (e: Exception) {
                        main.post {
                            hotBox.removeAllViews()
                            hotBox.addView(bodyText("热门搜索加载失败，点右上角刷新重试",
                                13f, 0x99FFFFFF.toInt()))
                        }
                    }
                }
            }

            PLATFORMS.forEach { pf ->
                val tv = TextView(this).apply {
                    text = pf.name
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 8f))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                fun style() {
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(this@MainActivity, 10f).toFloat()
                        setColor(if (platform == pf.name) 0x33FFFFFF else 0x00000000)
                    }
                    tv.setTextColor(if (platform == pf.name) Color.WHITE else 0x99FFFFFF.toInt())
                }
                tv.setOnClickListener {
                    haptic(it)
                    platform = pf.name
                    for (j in 0 until platformRow.childCount) {
                        val child = platformRow.getChildAt(j) as TextView
                        val on = child.text == platform
                        child.background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 10f).toFloat()
                            setColor(if (on) 0x33FFFFFF else 0x00000000)
                        }
                        child.setTextColor(if (on) Color.WHITE else 0x99FFFFFF.toInt())
                    }
                }
                style()
                platformRow.addView(tv)
            }
            content.addView(platformRow)
            content.addView(inputRow)
            content.addView(msg)
            content.addView(box)
            searchBtn.setOnClickListener { haptic(it); doSearch() }
            input.setOnEditorActionListener { _, _, _ -> doSearch(); true }
            input.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    if (s.isNullOrEmpty() && searched) {
                        searched = false
                        msg.text = ""
                        loadHot()
                    }
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
            loadHot()
        }
    }

    private fun showAccount() {
        val qr = QrLoginModel()
        var selected = PLATFORMS[3]
        var mode = 0 // 0 扫码 1 短信
        val page = showPage("添加音乐平台账号") { content ->
            // 累计听歌时长置顶
            val listenCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 16f).toFloat()
                    setColor(0x14FFFFFF)
                }
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 14f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 14f))
            }
            listenCard.addView(TextView(this).apply {
                text = "累计听歌时长"; textSize = 16f; setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            listenCard.addView(TextView(this).apply {
                text = Player.listenTimeText(); textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#30D158"))
            })
            content.addView(listenCard)

            val platformRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(this@MainActivity, 18f), 0, 0)
            }
            val bodyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

            fun platformColor(name: String): Int = when (name) {
                "汽水", "网易云" -> Color.parseColor("#FF453A")
                "QQ音乐" -> Color.parseColor("#30D158")
                else -> Color.parseColor("#0A84FF")
            }
            fun platformGlyph(name: String): String = when (name) {
                "汽水" -> "水"
                "网易云" -> "云"
                "QQ音乐" -> "Q"
                else -> "狗"
            }

            fun renderBody() {
                bodyBox.removeAllViews()
                // 扫码/短信切换
                val modeRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(this@MainActivity, 16f), 0, dp(this@MainActivity, 12f))
                }
                listOf("扫码", "短信验证码").forEachIndexed { i, name ->
                    val tv = TextView(this).apply {
                        text = name; textSize = 15f; gravity = Gravity.CENTER
                        setPadding(0, dp(this@MainActivity, 9f), 0, dp(this@MainActivity, 9f))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 10f).toFloat()
                            setColor(if (mode == i) 0x33FFFFFF else 0x00000000)
                        }
                        setTextColor(if (mode == i) Color.WHITE else 0x99FFFFFF.toInt())
                        setOnClickListener {
                            haptic(it)
                            mode = i
                            if (mode == 0) qr.start(selected) else qr.stop()
                            renderBody()
                        }
                    }
                    modeRow.addView(tv)
                }
                bodyBox.addView(modeRow)

                if (mode == 0) {
                    bodyBox.addView(TextView(this).apply {
                        text = if (selected.name == "汽水")
                            "请使用已登录的抖音 App 扫码并确认登录（汽水 App 扫码无法完成确认）"
                        else "请使用已登录的${selected.name} App 扫码并确认登录"
                        textSize = 14f
                        setTextColor(0x99FFFFFF.toInt())
                        gravity = Gravity.CENTER
                        setPadding(dp(this@MainActivity, 24f), 0, dp(this@MainActivity, 24f), dp(this@MainActivity, 14f))
                    })
                    val qrFrame = FrameLayout(this).apply {
                        background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 24f).toFloat()
                            setColor(Color.WHITE)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            dp(this@MainActivity, 252f), dp(this@MainActivity, 252f)).apply {
                            gravity = Gravity.CENTER_HORIZONTAL
                        }
                    }
                    val qrImage = ImageView(this).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            dp(this@MainActivity, 224f), dp(this@MainActivity, 224f)).apply {
                            gravity = Gravity.CENTER
                        }
                    }
                    val qrPlaceholder = TextView(this).apply {
                        text = "▦\n二维码加载中…"
                        textSize = 16f
                        setTextColor(Color.GRAY)
                        gravity = Gravity.CENTER
                        layoutParams = FrameLayout.LayoutParams(-1, -1)
                    }
                    qrFrame.addView(qrPlaceholder)
                    qrFrame.addView(qrImage)
                    bodyBox.addView(qrFrame)
                    val statusTv = TextView(this).apply {
                        text = qr.status
                        textSize = 14f
                        gravity = Gravity.CENTER
                        setPadding(dp(this@MainActivity, 24f), dp(this@MainActivity, 14f),
                            dp(this@MainActivity, 24f), dp(this@MainActivity, 10f))
                    }
                    bodyBox.addView(statusTv)
                    fun refreshQr() {
                        qrImage.setImageBitmap(qr.qrBitmap)
                        qrPlaceholder.visibility =
                            if (qr.qrBitmap == null) View.VISIBLE else View.GONE
                        statusTv.text = qr.status
                        statusTv.setTextColor(
                            if (qr.done) Color.parseColor("#30D158") else 0x99FFFFFF.toInt())
                    }
                    qr.onUpdate = {
                        refreshQr()
                        if (qr.done) {
                            refreshAvatar()
                            // 更新平台登录状态显示
                            renderPlatforms(platformRow, selected) { pf ->
                                selected = pf
                                if (mode == 0) qr.start(pf)
                                renderBody()
                            }
                        }
                    }
                    refreshQr()
                    val checkBtn = TextView(this).apply {
                        text = "检测登录状态"
                        textSize = 15f
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                        background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 20f).toFloat()
                            setColor(0x26FFFFFF)
                        }
                        setPadding(dp(this@MainActivity, 22f), dp(this@MainActivity, 10f),
                            dp(this@MainActivity, 22f), dp(this@MainActivity, 10f))
                        layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                            gravity = Gravity.CENTER_HORIZONTAL
                        }
                        setOnClickListener { haptic(it); qr.requestManualCheck() }
                    }
                    bodyBox.addView(checkBtn)
                    bodyBox.addView(TextView(this).apply {
                        text = "刷新二维码"
                        textSize = 15f
                        setTextColor(Color.parseColor("#FF453A"))
                        gravity = Gravity.CENTER
                        setPadding(0, dp(this@MainActivity, 14f), 0, dp(this@MainActivity, 6f))
                        setOnClickListener { haptic(it); qr.start(selected) }
                    })
                } else {
                    val phoneInput = EditText(this).apply {
                        hint = "手机号"
                        inputType = android.text.InputType.TYPE_CLASS_PHONE
                        setHintTextColor(0x66FFFFFF)
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 14f).toFloat()
                            setColor(0x1AFFFFFF)
                        }
                        setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 14f),
                            dp(this@MainActivity, 14f), dp(this@MainActivity, 14f))
                    }
                    bodyBox.addView(phoneInput)
                    val codeRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(this@MainActivity, 12f), 0, 0)
                    }
                    val codeInput = EditText(this).apply {
                        hint = "验证码"
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER
                        setHintTextColor(0x66FFFFFF)
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 14f).toFloat()
                            setColor(0x1AFFFFFF)
                        }
                        setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 14f),
                            dp(this@MainActivity, 14f), dp(this@MainActivity, 14f))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    }
                    val smsMsg = bodyText("", 13f, 0x99FFFFFF.toInt())
                    val sendBtn = TextView(this).apply {
                        text = "发送验证码"
                        textSize = 15f
                        setTextColor(Color.parseColor("#FF453A"))
                        setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 10f))
                        setOnClickListener {
                            haptic(it)
                            qr.platform = selected
                            qr.sendSMS(phoneInput.text.toString().trim()) { smsMsg.text = it }
                        }
                    }
                    codeRow.addView(codeInput)
                    codeRow.addView(sendBtn)
                    bodyBox.addView(codeRow)
                    bodyBox.addView(TextView(this).apply {
                        text = "登录"
                        textSize = 17f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                        setPadding(0, dp(this@MainActivity, 16f), 0, dp(this@MainActivity, 6f))
                        setOnClickListener {
                            haptic(it)
                            qr.platform = selected
                            qr.loginSMS(phoneInput.text.toString().trim(),
                                codeInput.text.toString().trim()) { msg ->
                                smsMsg.text = msg
                                if (msg == "登录成功") {
                                    refreshAvatar()
                                    renderBody()
                                }
                            }
                        }
                    })
                    bodyBox.addView(smsMsg)
                }

                bodyBox.addView(TextView(this).apply {
                    text = "PC 网页登录（兜底）"
                    textSize = 15f
                    setTextColor(0x99FFFFFF.toInt())
                    gravity = Gravity.CENTER
                    setPadding(0, dp(this@MainActivity, 18f), 0, dp(this@MainActivity, 8f))
                    setOnClickListener { haptic(it); showWebLogin(selected) }
                })
                if (PlatformAPI.isLoggedIn(selected.name)) {
                    bodyBox.addView(TextView(this).apply {
                        text = "退出${selected.name}登录"
                        textSize = 15f
                        setTextColor(Color.parseColor("#FF453A"))
                        gravity = Gravity.CENTER
                        setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 8f))
                        setOnClickListener {
                            haptic(it)
                            logout(selected)
                            renderPlatforms(platformRow, selected) { pf ->
                                selected = pf
                                if (mode == 0) qr.start(pf)
                                renderBody()
                            }
                            renderBody()
                        }
                    })
                }
            }

            content.addView(platformRow)
            content.addView(bodyBox)
            renderPlatforms(platformRow, selected) { pf ->
                selected = pf
                if (mode == 0) qr.start(pf)
                renderBody()
            }
            renderBody()
            qr.start(selected)
        }
        // 页面关闭时停轮询：监听 detach
        page.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { qr.stop() }
        })
    }

    private fun renderPlatforms(row: LinearLayout, selected: PlatformDef,
                                onPick: (PlatformDef) -> Unit) {
        row.removeAllViews()
        for (pf in PLATFORMS) {
            val on = pf.name == selected.name
            val color = when (pf.name) {
                "汽水", "网易云" -> Color.parseColor("#FF453A")
                "QQ音乐" -> Color.parseColor("#30D158")
                else -> Color.parseColor("#0A84FF")
            }
            val glyph = when (pf.name) {
                "汽水" -> "水"; "网易云" -> "云"; "QQ音乐" -> "Q"; else -> "狗"
            }
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 16f).toFloat()
                    setColor(if (on) (color and 0x00FFFFFF) or 0x29000000 else 0x0DFFFFFF)
                }
                setPadding(0, dp(this@MainActivity, 14f), 0, dp(this@MainActivity, 14f))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    leftMargin = dp(this@MainActivity, 4f); rightMargin = dp(this@MainActivity, 4f)
                }
                setOnClickListener { haptic(it); onPick(pf) }
            }
            cell.addView(TextView(this).apply {
                text = glyph; textSize = 24f; gravity = Gravity.CENTER
                setTextColor(if (on) color else Color.GRAY)
            })
            cell.addView(TextView(this).apply {
                text = pf.name; textSize = 14f
                typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                setTextColor(if (on) color else Color.GRAY)
            })
            val loggedIn = PlatformAPI.isLoggedIn(pf.name)
            cell.addView(TextView(this).apply {
                text = if (loggedIn) "已登录" else "未登录"
                textSize = 11f; gravity = Gravity.CENTER
                setTextColor(if (loggedIn) Color.parseColor("#30D158") else Color.GRAY)
            })
            row.addView(cell)
        }
    }

    private fun logout(pf: PlatformDef) {
        Prefs.remove("login_${pf.name}")
        Prefs.remove("cookie_${pf.name}")
        AccountAvatar.clear(pf.name)
        val cookieManager = android.webkit.CookieManager.getInstance()
        // 清该域名 cookie（逐个过期）
        val cookies = cookieManager.getCookie(pf.url) ?: ""
        for (part in cookies.split(";")) {
            val name = part.substringBefore("=").trim()
            if (name.isNotEmpty())
                cookieManager.setCookie(pf.url, "$name=; Max-Age=0; Path=/")
        }
        cookieManager.flush()
        refreshAvatar()
    }

    private fun showWebLogin(pf: PlatformDef) {
        showPage("${pf.name}登录") { content ->
            val webView = android.webkit.WebView(this).apply {
                layoutParams = LinearLayout.LayoutParams(-1, dp(this@MainActivity, 520f))
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = Http.DESKTOP_UA
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
            }
            val msg = bodyText(pf.hint, 13f, 0x99FFFFFF.toInt())
            fun check(auto: Boolean) {
                val cookieManager = android.webkit.CookieManager.getInstance()
                val all = mutableMapOf<String, String>()
                for (domain in listOf(pf.url, "https://${pf.domain}/",
                    "https://www.${pf.domain}/", "https://music.163.com/",
                    "https://y.qq.com/", "https://www.kugou.com/",
                    "https://www.douyin.com/", "https://api.qishui.com/")) {
                    val c = cookieManager.getCookie(domain) ?: continue
                    for ((k, v) in cookieDict(c)) all[k] = v
                }
                val hit = all.keys.any { pf.loginCookies.contains(it) }
                if (hit) {
                    Prefs.putString("cookie_${pf.name}", cookieString(all))
                    Prefs.putBool("login_${pf.name}", true)
                    AccountAvatar.markLoggedIn(pf.name)
                    msg.text = "已检测到登录，cookie 已存本地（${all.size} 个）。点返回。"
                    refreshAvatar()
                } else if (!auto) {
                    msg.text = "还没检测到登录 cookie。请先在页面里完成登录，再点「检测登录状态」。"
                }
            }
            webView.webViewClient = object : android.webkit.WebViewClient() {
                override fun onPageFinished(view: android.webkit.WebView?, url: String?) {
                    // PC 版页面：viewport 按 1280 宽渲染缩放适配
                    view?.evaluateJavascript(
                        "var m=document.querySelector('meta[name=viewport]');" +
                        "if(!m){m=document.createElement('meta');m.name='viewport';" +
                        "document.head.appendChild(m);}" +
                        "m.content='width=1280,user-scalable=yes,maximum-scale=5';", null)
                    main.postDelayed({ check(auto = true) }, 1000)
                }
            }
            content.addView(webView)
            content.addView(msg)
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            btnRow.addView(TextView(this).apply {
                text = "刷新"; textSize = 16f; setTextColor(Color.WHITE)
                setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 10f),
                    dp(this@MainActivity, 20f), dp(this@MainActivity, 10f))
                setOnClickListener { haptic(it); webView.reload() }
            })
            btnRow.addView(TextView(this).apply {
                text = "检测登录状态"; textSize = 16f
                typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 10f),
                    dp(this@MainActivity, 20f), dp(this@MainActivity, 10f))
                setOnClickListener { haptic(it); check(auto = false) }
            })
            content.addView(btnRow)
            webView.loadUrl(pf.url)
        }
    }

    private fun switchRow(title: String, checked: Boolean,
                          onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 8f))
        }
        row.addView(TextView(this).apply {
            text = title; textSize = 16f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { v, isChecked -> haptic(v); onChange(isChecked) }
        })
        return row
    }

    private fun pickerRow(title: String, currentLabel: String,
                          options: List<String>, onPick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 10f))
        }
        row.addView(TextView(this).apply {
            text = title; textSize = 16f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val value = TextView(this).apply {
            text = "$currentLabel ›"
            textSize = 15f
            setTextColor(0x99FFFFFF.toInt())
        }
        row.addView(value)
        row.setOnClickListener { v ->
            haptic(v)
            AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(options.toTypedArray()) { _, which ->
                    value.text = "${options[which]} ›"
                    onPick(which)
                }.show()
        }
        return row
    }

    private fun sliderRow(title: String, minV: Float, maxV: Float, value: Float,
                          format: (Float) -> String,
                          onChange: (Float) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 4f), 0, dp(this@MainActivity, 4f))
        }
        row.addView(TextView(this).apply {
            text = title; textSize = 14f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 64f), -2)
        })
        val valueTv = TextView(this).apply {
            text = format(value); textSize = 13f
            setTextColor(0x99FFFFFF.toInt())
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 52f), -2)
        }
        val seek = SeekBar(this).apply {
            max = 1000
            progress = ((value - minV) / (maxV - minV) * 1000).toInt()
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val v = minV + (maxV - minV) * p / 1000f
                    valueTv.text = format(v)
                    onChange(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        row.addView(seek)
        row.addView(valueTv)
        return row
    }

    private var pendingBgKind = ""
    private val bgPickerLauncher =
        registerForActivityResultCompat { uri ->
            if (uri != null) importBackground(uri, pendingBgKind)
        }

    // 无 AndroidX 的文件选择：用 onActivityResult
    private var bgResultCallback: ((Uri?) -> Unit)? = null
    private fun registerForActivityResultCompat(cb: (Uri?) -> Unit): (String) -> Unit {
        return { mime ->
            bgResultCallback = cb
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mime
            }
            startActivityForResult(intent, 42)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42) {
            bgResultCallback?.invoke(if (resultCode == RESULT_OK) data?.data else null)
        }
    }

    private fun importBackground(uri: Uri, kind: String) {
        io.execute {
            try {
                val ext = if (kind == "video") "mp4" else "jpg"
                val fileName = "custom_bg.$ext"
                val outFile = File(filesDir, fileName)
                contentResolver.openInputStream(uri)?.use { input ->
                    if (kind == "image") {
                        val bmp = BitmapFactory.decodeStream(input)
                            ?: throw APIError("图片读取失败")
                        val maxSide = 1800
                        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
                        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp,
                            (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
                        else bmp
                        outFile.outputStream().use { out ->
                            scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                        }
                    } else {
                        outFile.outputStream().use { out -> input.copyTo(out) }
                    }
                } ?: throw APIError("文件读取失败")
                main.post {
                    // 换新背景：缩放/位置重置，模糊/亮度保留
                    Player.bgScale = 1f
                    Player.bgOffsetX = 0f
                    Player.bgOffsetY = 0f
                    Player.bgMode = kind
                    Player.bgFileName = fileName
                    bgBitmapPath = ""
                    refreshBackground()
                    Toast.makeText(this, "背景已更换", Toast.LENGTH_SHORT).show()
                    showSettings()
                }
            } catch (e: Exception) {
                main.post {
                    Toast.makeText(this, "导入失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun showSettings() {
        showPage("设置") { content ->
            // 音源
            content.addView(sectionLabel("音源"))
            val linkInput = EditText(this).apply {
                hint = "音源链接（.js 脚本地址）"
                setHintTextColor(0x66FFFFFF)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 12f).toFloat()
                    setColor(0x1AFFFFFF)
                }
                setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 14f), dp(this@MainActivity, 12f))
                inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            }
            content.addView(linkInput)
            val sourceMsg = bodyText("", 13f, 0x99FFFFFF.toInt())
            val importBtn = TextView(this).apply {
                text = "从链接导入"
                textSize = 16f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(0, dp(this@MainActivity, 12f), 0, dp(this@MainActivity, 6f))
            }
            content.addView(importBtn)
            content.addView(TextView(this).apply {
                text = "填入示例链接"
                textSize = 15f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(0, dp(this@MainActivity, 6f), 0, dp(this@MainActivity, 6f))
                setOnClickListener {
                    haptic(it)
                    linkInput.setText(
                        "https://cdn.jsdelivr.net/gh/dialen2/lx-music-source@main/lx-source.js")
                }
            })
            content.addView(sourceMsg)
            val sourceBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            content.addView(sourceBox)

            fun renderSources() {
                sourceBox.removeAllViews()
                for (entry in Player.sources.toList()) {
                    val parts = entry.split("|")
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 8f))
                    }
                    val texts = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    }
                    texts.addView(TextView(this).apply {
                        text = parts.firstOrNull() ?: entry
                        textSize = 15f; setTextColor(Color.WHITE)
                    })
                    if (parts.size > 2) texts.addView(TextView(this).apply {
                        text = parts[2]; textSize = 12f
                        setTextColor(0x99FFFFFF.toInt())
                    })
                    texts.addView(TextView(this).apply {
                        text = if (parts.size > 1) parts[1] else entry
                        textSize = 11f; setTextColor(0x66FFFFFF)
                        maxLines = 1
                    })
                    val latencyTv = TextView(this).apply {
                        textSize = 12f; setTextColor(0x99FFFFFF.toInt())
                        visibility = View.GONE
                    }
                    texts.addView(latencyTv)
                    row.addView(texts)
                    val latencyBtn = TextView(this).apply {
                        text = "测延迟"
                        textSize = 13f
                        setTextColor(Color.parseColor("#0A84FF"))
                        setPadding(dp(this@MainActivity, 8f), dp(this@MainActivity, 8f),
                            dp(this@MainActivity, 8f), dp(this@MainActivity, 8f))
                        setOnClickListener { v ->
                            haptic(v)
                            text = "检测中…"
                            isEnabled = false
                            io.execute {
                                val start = System.currentTimeMillis()
                                val result = try {
                                    val script = SourceDownload.fetch(parts[1])
                                    when (val r = SourceEngine.load(this@MainActivity,
                                        script, parts[0])) {
                                        is SourceEngine.LoadResult.Success -> {
                                            SourceEngine.loadedLink = parts[1]
                                            val cur = Player.song
                                            if (cur != null && cur.source.isNotEmpty()) {
                                                var enabledParts = parts.toMutableList()
                                                while (enabledParts.size < 4) enabledParts.add("")
                                                enabledParts[3] = "1"
                                                SourceEngine.resolve(this@MainActivity, cur,
                                                    listOf(enabledParts.joinToString("|")), "128k")
                                                "延迟 ${System.currentTimeMillis() - start} ms（含解析当前歌曲）"
                                            } else {
                                                "延迟 ${System.currentTimeMillis() - start} ms（下载+加载，先选一首歌可测解析）"
                                            }
                                        }
                                        is SourceEngine.LoadResult.Failure ->
                                            throw APIError(r.msg)
                                    }
                                } catch (e: Exception) {
                                    "失败 ${System.currentTimeMillis() - start} ms：${e.message}"
                                }
                                main.post {
                                    latencyTv.text = result
                                    latencyTv.visibility = View.VISIBLE
                                    text = "测延迟"
                                    isEnabled = true
                                }
                            }
                        }
                    }
                    row.addView(latencyBtn)
                    row.addView(Switch(this).apply {
                        isChecked = parts.size < 4 || parts[3] != "0"
                        setOnCheckedChangeListener { v, on ->
                            haptic(v)
                            val np = parts.toMutableList()
                            while (np.size < 4) np.add("")
                            np[3] = if (on) "1" else "0"
                            val idx = Player.sources.indexOf(entry)
                            if (idx >= 0) Player.sources[idx] = np.joinToString("|")
                            Prefs.putStringList("sources", Player.sources)
                        }
                    })
                    row.setOnClickListener { haptic(it); showEditSource(entry) { renderSources() } }
                    sourceBox.addView(row)
                }
            }
            renderSources()

            importBtn.setOnClickListener { v ->
                haptic(v)
                val link = linkInput.text.toString().trim()
                if (!link.startsWith("http")) {
                    sourceMsg.text = "链接不对，要 http 开头的 .js 地址"
                    return@setOnClickListener
                }
                importBtn.text = "导入中…"
                importBtn.isEnabled = false
                sourceMsg.text = "下载脚本中…"
                io.execute {
                    try {
                        val script = SourceDownload.fetch(link)
                        val name = SourceDownload.headerField(script, "name") ?: "未命名音源"
                        val version = SourceDownload.headerField(script, "version") ?: ""
                        main.post { sourceMsg.text = "脚本已下载，运行验证中…" }
                        when (val r = SourceEngine.load(this@MainActivity, script, name)) {
                            is SourceEngine.LoadResult.Success -> {
                                val entry = "$name${if (version.isEmpty()) "" else " $version"}" +
                                    "|$link|支持：${r.plats.joinToString("、")}"
                                Player.sources.removeAll { it.contains("|$link|") }
                                Player.sources.add(entry)
                                Prefs.putStringList("sources", Player.sources)
                                SourceEngine.loadedLink = link
                                main.post {
                                    sourceMsg.text = "导入成功：$name，支持 ${r.plats.joinToString("、")}"
                                    renderSources()
                                }
                            }
                            is SourceEngine.LoadResult.Failure -> main.post {
                                sourceMsg.text = "脚本运行报错：${r.msg}"
                            }
                        }
                    } catch (e: Exception) {
                        main.post { sourceMsg.text = "导入失败：${e.message}。检查链接和网络再试。" }
                    } finally {
                        main.post {
                            importBtn.text = "从链接导入"
                            importBtn.isEnabled = true
                        }
                    }
                }
            }

            // 播放
            content.addView(sectionLabel("播放"))
            content.addView(switchRow("允许和其他应用同时播放", Player.mixWithOthers) {
                Player.mixWithOthers = it
            })
            content.addView(bodyText(
                "开着时 C Music 和其他应用的声音一起播，互不打断；关掉时播放会暂停其他应用。切换立即生效。",
                12f, 0x99FFFFFF.toInt()))
            val cfOptions = listOf("关") + (1..8).map { "$it 秒" }
            content.addView(pickerRow("歌曲切换过渡",
                cfOptions[Player.crossfadeSec], cfOptions) { Player.crossfadeSec = it })
            content.addView(bodyText("切歌时上一首淡出、下一首淡入，重叠过渡。关掉就是直接切。",
                12f, 0x99FFFFFF.toInt()))
            val qLabels = Player.qualityOptions.map { it.second }
            val qCurrent = Player.qualityOptions.firstOrNull { it.first == Player.quality }
                ?.second ?: qLabels[1]
            content.addView(pickerRow("音质", qCurrent, qLabels) {
                Player.quality = Player.qualityOptions[it].first
            })
            content.addView(bodyText(
                "按所选音质解析播放链接，所选音质拿不到时自动降级到能播的音质。正在播的歌不打断，下一首起生效；缓存按音质分开存。",
                12f, 0x99FFFFFF.toInt()))
            content.addView(switchRow("音效", Player.eqEnabled) { Player.eqEnabled = it })
            val eqLabels = Player.eqPresets.map { it.label }
            val eqCurrent = Player.eqPresets.firstOrNull { it.id == Player.eqPreset }
                ?.label ?: "原声"
            content.addView(pickerRow("音效预设", eqCurrent, eqLabels) {
                Player.eqPreset = Player.eqPresets[it].id
            })
            content.addView(bodyText(
                "均衡器预设（原声/流行/摇滚/爵士/古典/低音增强/人声/电子），切换立即生效，正在播的歌不用重播。原声为平直不调整；增强档位会自动略降整体音量防破音。关掉音效就是原声。全景环绕/HIFI现场/演唱会现场是在均衡基础上加立体声展宽和模拟混响的声场效果，不是真环绕声道，戴耳机听更明显。",
                12f, 0x99FFFFFF.toInt()))
            content.addView(switchRow("桌面歌词", Player.desktopLyrics) {
                Player.desktopLyrics = it
            })
            content.addView(bodyText(
                "主屏幕小组件显示当前歌词。长按桌面空白处添加 C Music 小组件；关掉后小组件不再更新歌词。",
                12f, 0x99FFFFFF.toInt()))
            content.addView(switchRow("悬浮歌词", Player.floatingLyrics) { on ->
                Player.floatingLyrics = on
                if (on && !Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "需要允许悬浮窗权限", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")))
                }
            })
            content.addView(bodyText(
                "退出 App 后在其他应用上方悬浮显示当前歌词。需要系统悬浮窗权限；关掉后不再悬浮，通知栏和锁屏仍显示歌名歌手和播放按钮。",
                12f, 0x99FFFFFF.toInt()))

            val sleepOptions = listOf(0, 5, 10, 15, 20, 30, 45, 60, 90, 120)
            val sleepLabels = sleepOptions.map { if (it == 0) "关闭" else "$it 分钟" }
            val sleepNote = bodyText("", 12f, 0x99FFFFFF.toInt())
            fun refreshSleepNote() {
                sleepNote.text = if (Player.sleepMinutes > 0 && Player.sleepEndText.isNotEmpty())
                    "已设定：${Player.sleepEndText} 淡出暂停播放。改选时长重新计时，选「关闭」取消。"
                else "选时长后开始计时，到点淡出暂停播放（睡眠定时器）。只在本次打开 App 期间有效，重启后自动关闭。"
            }
            content.addView(pickerRow("定时关闭",
                if (Player.sleepMinutes == 0) "关闭" else "${Player.sleepMinutes} 分钟",
                sleepLabels) {
                Player.sleepMinutes = sleepOptions[it]
                Player.applySleepTimer()
                refreshSleepNote()
            })
            refreshSleepNote()
            content.addView(sleepNote)

            // 自定义背景
            content.addView(sectionLabel("自定义背景"))
            val bgStatus = bodyText("", 15f)
            fun refreshBgStatus() {
                bgStatus.text = "当前背景：" + when (Player.bgMode) {
                    "image" -> "自定义图片"
                    "video" -> "自定义视频"
                    else -> "默认（封面取色）"
                }
            }
            refreshBgStatus()
            content.addView(bgStatus)
            if (Player.bgMode != "default" && Player.bgFile() != null) {
                // 预览与主页同比例同裁剪
                val screenW = resources.displayMetrics.widthPixels
                val screenH = resources.displayMetrics.heightPixels
                val pw = dp(this, 170f)
                val ph = (pw.toFloat() * screenH / screenW).toInt()
                val unit = pw.toFloat() / screenW
                val preview = BackgroundView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(pw, ph).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = dp(this@MainActivity, 10f)
                        bottomMargin = dp(this@MainActivity, 10f)
                    }
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: android.graphics.Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height,
                                dp(view.context, 12f).toFloat())
                        }
                    }
                }
                val file = Player.bgFile()!!
                if (Player.bgMode == "video") preview.showVideo(file.absolutePath, unit)
                else {
                    io.execute {
                        val bmp = BitmapFactory.decodeFile(file.absolutePath)
                        main.post { if (bmp != null) preview.showImage(bmp, unit) }
                    }
                }
                content.addView(preview)
                fun applyPreview() {
                    preview.applyAdjustments(unit)
                    bgView.applyAdjustments(1f)
                }
                content.addView(sliderRow("模糊", 0f, 60f, Player.bgBlur,
                    { "${it.toInt()}" }) { Player.bgBlur = it; applyPreview() })
                content.addView(sliderRow("亮度", -100f, 100f, Player.bgBrightness * 100,
                    { "${it.toInt()}" }) { Player.bgBrightness = it / 100f; applyPreview() })
                content.addView(sliderRow("缩放", 0.5f, 4f, Player.bgScale,
                    { "%.2fx".format(it) }) { Player.bgScale = it; applyPreview() })
                content.addView(sliderRow("左右位置", -400f, 400f, Player.bgOffsetX,
                    { "${it.toInt()}" }) { Player.bgOffsetX = it; applyPreview() })
                content.addView(sliderRow("上下位置", -600f, 600f, Player.bgOffsetY,
                    { "${it.toInt()}" }) { Player.bgOffsetY = it; applyPreview() })
                content.addView(TextView(this).apply {
                    text = "重置调节"
                    textSize = 15f
                    setTextColor(Color.parseColor("#0A84FF"))
                    setPadding(0, dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 6f))
                    setOnClickListener {
                        haptic(it)
                        Player.bgBlur = 0f
                        Player.bgBrightness = 0f
                        Player.bgScale = 1f
                        Player.bgOffsetX = 0f
                        Player.bgOffsetY = 0f
                        showSettings()
                    }
                })
            }
            content.addView(TextView(this).apply {
                text = "从相册选图片"
                textSize = 16f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(0, dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 6f))
                setOnClickListener {
                    haptic(it)
                    pendingBgKind = "image"
                    bgPickerLauncher("image/*")
                }
            })
            content.addView(TextView(this).apply {
                text = "从相册选视频"
                textSize = 16f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(0, dp(this@MainActivity, 6f), 0, dp(this@MainActivity, 6f))
                setOnClickListener {
                    haptic(it)
                    pendingBgKind = "video"
                    bgPickerLauncher("video/*")
                }
            })
            content.addView(TextView(this).apply {
                text = "恢复默认背景（封面取色）"
                textSize = 16f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(0, dp(this@MainActivity, 6f), 0, dp(this@MainActivity, 6f))
                setOnClickListener {
                    haptic(it)
                    Player.bgFile()?.delete()
                    Player.bgMode = "default"
                    Player.bgFileName = ""
                    bgBitmapPath = ""
                    refreshBackground()
                    showSettings()
                }
            })
            content.addView(bodyText(
                "选图片或视频铺满主页背景，视频静音循环播放。模糊/亮度/缩放/位置滑杆实时预览，调节会保存，重启保留；换新背景时缩放和位置自动重置，模糊和亮度保留。恢复默认后回到随封面变色的背景。",
                12f, 0x99FFFFFF.toInt()))

            // 歌曲缓存
            content.addView(sectionLabel("歌曲缓存"))
            content.addView(switchRow("缓存播放过的歌曲", SongCache.enabled) {
                SongCache.enabled = it
            })
            val limitLabels = SongCache.limitOptions.map { mb ->
                when {
                    mb == 0 -> "不限"
                    mb >= 1024 -> "${mb / 1024} GB（$mb MB）"
                    else -> "$mb MB"
                }
            }
            val limitCurrent = limitLabels[
                SongCache.limitOptions.indexOf(SongCache.limitMB).coerceAtLeast(0)]
            content.addView(pickerRow("缓存上限", limitCurrent, limitLabels) {
                SongCache.limitMB = SongCache.limitOptions[it]
            })
            val cacheStats = bodyText("", 15f)
            fun refreshCacheStats() {
                val (count, _) = SongCache.stats()
                cacheStats.text = "已缓存：$count 首 · ${SongCache.sizeText()}"
            }
            refreshCacheStats()
            content.addView(cacheStats)
            content.addView(TextView(this).apply {
                text = "清理缓存"
                textSize = 16f
                setTextColor(Color.parseColor("#FF453A"))
                setPadding(0, dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 6f))
                setOnClickListener {
                    haptic(it)
                    SongCache.clear()
                    refreshCacheStats()
                }
            })
            content.addView(bodyText(
                "下次播同一首直接走本地缓存，不用重新解析。超过上限自动删最久没播的。关掉后不读不写缓存，已缓存文件保留，清理后删除。",
                12f, 0x99FFFFFF.toInt()))

            // 关于
            content.addView(sectionLabel("关于"))
            content.addView(bodyText("开发者：Scc-ccc", 15f))
            val versionName = try {
                packageManager.getPackageInfo(packageName, 0).versionName
            } catch (e: Exception) { "0.3.2" }
            content.addView(bodyText("版本：v$versionName", 15f))
        }
    }

    private fun showEditSource(entry: String, onDone: () -> Unit) {
        val parts = entry.split("|")
        showPage("修改音源") { content ->
            content.addView(sectionLabel("音源"))
            val nameInput = EditText(this).apply {
                setText(parts.firstOrNull() ?: "")
                hint = "名称"
                setHintTextColor(0x66FFFFFF)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 12f).toFloat()
                    setColor(0x1AFFFFFF)
                }
                setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 14f), dp(this@MainActivity, 12f))
            }
            content.addView(nameInput)
            val linkInput = EditText(this).apply {
                setText(if (parts.size > 1) parts[1] else "")
                hint = "链接（.js 脚本地址）"
                setHintTextColor(0x66FFFFFF)
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 12f).toFloat()
                    setColor(0x1AFFFFFF)
                }
                setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 14f), dp(this@MainActivity, 12f))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(this@MainActivity, 12f)
                }
            }
            content.addView(linkInput)
            var enabled = parts.size < 4 || parts[3] != "0"
            content.addView(switchRow("启用", enabled) { enabled = it })
            val msg = bodyText("", 13f, 0x99FFFFFF.toInt())
            content.addView(msg)
            content.addView(TextView(this).apply {
                text = "保存"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#0A84FF"))
                gravity = Gravity.CENTER
                setPadding(0, dp(this@MainActivity, 16f), 0, dp(this@MainActivity, 10f))
                setOnClickListener { v ->
                    haptic(v)
                    val name = nameInput.text.toString().trim()
                    val link = linkInput.text.toString().trim()
                    if (name.isEmpty() || !link.startsWith("http")) {
                        msg.text = "名称不能为空，链接要 http 开头"
                        return@setOnClickListener
                    }
                    msg.text = "验证中…"
                    io.execute {
                        try {
                            val script = SourceDownload.fetch(link)
                            when (val r = SourceEngine.load(this@MainActivity, script, name)) {
                                is SourceEngine.LoadResult.Success -> {
                                    val support = "支持：${r.plats.joinToString("、")}"
                                    val newEntry = "$name|$link|$support|${if (enabled) "1" else "0"}"
                                    val idx = Player.sources.indexOf(entry)
                                    if (idx >= 0) Player.sources[idx] = newEntry
                                    Prefs.putStringList("sources", Player.sources)
                                    SourceEngine.loadedLink = link
                                    main.post {
                                        msg.text = "保存成功"
                                        onDone()
                                    }
                                }
                                is SourceEngine.LoadResult.Failure -> main.post {
                                    msg.text = "脚本运行报错：${r.msg}"
                                }
                            }
                        } catch (e: Exception) {
                            main.post { msg.text = "保存失败：${e.message}" }
                        }
                    }
                }
            })
            content.addView(TextView(this).apply {
                text = "删除这个音源"
                textSize = 16f
                setTextColor(Color.parseColor("#FF453A"))
                gravity = Gravity.CENTER
                setPadding(0, dp(this@MainActivity, 14f), 0, dp(this@MainActivity, 10f))
                setOnClickListener {
                    haptic(it)
                    Player.sources.remove(entry)
                    Prefs.putStringList("sources", Player.sources)
                    onDone()
                    Toast.makeText(this@MainActivity, "已删除", Toast.LENGTH_SHORT).show()
                }
            })
        }
    }
}
