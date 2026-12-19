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
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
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
    private var lastSungChars = -1
    private var lastLyricColor = ""
    private var lastColoredIndex = -1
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
    private var homeColumn: LinearLayout? = null
    // 微交互状态守卫：只在状态真的变了时播形变/弹跳，刷新不重播
    private var lastPlayingAnim: Boolean? = null
    private var lastMsgAnim = ""
    private var lastRepeatAnim = -1
    private var lastShuffleAnim: Boolean? = null
    private var vinylRotation = 0f
    private var lastTickMs = 0L
    private var bgBitmap: Bitmap? = null
    private var bgBitmapPath = ""

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(this, 24f)
    }

    private fun navigationBarHeight(): Int {
        val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(this, 48f)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 同 iOS 全屏：背景铺满状态栏/导航栏后面
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
        }
        Player.init(this)
        AccountAvatar.refreshMissing()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // 波浪进度随节奏起伏要 Visualizer 采波形，系统要求录音权限；
        // 不给也能播，波浪走小幅呼吸兜底
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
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

    private var lastHapticMs = 0L
    // 同 iOS Haptics.tap：轻触感，80ms 内去重。直接走 Vibrator，
    // 不受系统「触感反馈」开关影响（performHapticFeedback 会被关掉，
    // 这是真机上按键没触感的原因）
    private fun haptic(v: View) {
        val now = System.currentTimeMillis()
        if (now - lastHapticMs < 80) return
        lastHapticMs = now
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (getSystemService(VibratorManager::class.java))?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    vib.vibrate(VibrationEffect.createOneShot(14, 110))
                } else {
                    @Suppress("DEPRECATION") vib.vibrate(14)
                }
                return
            }
        } catch (e: Exception) { }
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    // 已挂按压动画的 view（防重复挂、也不覆盖 pressScale 的触感版）
    private val pressAnimViews: MutableSet<View> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    // 同 iOS SpringButton：按下缩到 0.88 + 触感，松开带过冲弹回
    private fun pressScale(v: View) {
        pressAnimViews.add(v)
        v.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    haptic(view)
                    view.animate().scaleX(0.88f).scaleY(0.88f).setDuration(90).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(260)
                        .setInterpolator(OvershootInterpolator(2.6f)).start()
            }
            false
        }
    }

    // 通用按压微交互：给一棵 view 树里所有可点控件挂按下缩小/松开过冲弹回。
    // 开关/滑杆/输入框有自己的动画，跳过；触感仍走各控件原有 haptic，不重复。
    private fun attachPressAnim(rootView: View) {
        if (rootView is ViewGroup) {
            for (i in 0 until rootView.childCount) attachPressAnim(rootView.getChildAt(i))
        }
        if (!rootView.isClickable || pressAnimViews.contains(rootView)) return
        if (rootView is Switch || rootView is SeekBar || rootView is EditText ||
            rootView is ScrollView || rootView is WaveProgressView) return
        pressAnimViews.add(rootView)
        rootView.setOnTouchListener { view, event ->
            val wide = view.width > dp(this, 120f)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    val s = if (wide) 0.985f else 0.93f
                    view.animate().scaleX(s).scaleY(s).setDuration(90).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(260)
                        .setInterpolator(OvershootInterpolator(2.6f)).start()
            }
            false
        }
    }

    // 点赞/播放扩散：粒子 + 扩散环盖在 root 最上层，播完自移除
    private fun burstAt(target: View, color: Int, ringOnly: Boolean = false) {
        if (!target.isAttachedToWindow) return
        val tLoc = IntArray(2); target.getLocationOnScreen(tLoc)
        val rLoc = IntArray(2); root.getLocationOnScreen(rLoc)
        val burst = BurstView(this).apply {
            cx = (tLoc[0] - rLoc[0] + target.width / 2).toFloat()
            cy = (tLoc[1] - rLoc[1] + target.height / 2).toFloat()
            burstColor = color
            this.ringOnly = ringOnly
            isClickable = false
            elevation = dp(this@MainActivity, 24f).toFloat()
        }
        root.addView(burst, FrameLayout.LayoutParams(-1, -1))
        burst.play()
    }

    // 列表错峰入场 + 给新行挂按压动画（动态渲染的列表统一走这里）
    private fun animateList(box: ViewGroup) {
        staggerChildren(box)
        attachPressAnim(box)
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
            pressScale(this)
            setOnClickListener {
                // 各入口的标志性微交互（Search 展开弹跳 / 齿轮转动 / 唱片旋转 /
                // 上下首方向轻推 / 待放弹跳），爱心在调用处做粒子扩散
                when (icon) {
                    "search" -> popScale(1.22f)
                    "gear" -> spinOnce(90f, 420L)
                    "disc" -> spinOnce(180f, 520L)
                    "prev" -> nudgeX(-5f)
                    "next" -> nudgeX(5f)
                    "queue", "person" -> popScale(1.16f)
                }
                onClick()
            }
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
            setPadding(dp(this@MainActivity, 24f),
                statusBarHeight() + dp(this@MainActivity, 2f),
                dp(this@MainActivity, 24f),
                navigationBarHeight() + dp(this@MainActivity, 10f))
            // 真实 insets 到达后以它为准（手势条/三键导航高度不同），
            // 底部控制行永远在导航栏上方
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(dp(this@MainActivity, 24f),
                    maxOf(statusBarHeight(), insets.systemWindowInsetTop) +
                        dp(this@MainActivity, 2f),
                    dp(this@MainActivity, 24f),
                    insets.systemWindowInsetBottom + dp(this@MainActivity, 10f))
                insets
            }
        }
        homeColumn = column
        homeContainer.addView(column, FrameLayout.LayoutParams(-1, -1))
        column.requestApplyInsets()

        // 黑胶居中（点歌名放大歌词时缩小上移）
        val vinylSize = minOf((screenW * 0.68f).toInt(), dp(this, 272f))
        vinyl = VinylView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                vinylSize, vinylSize + dp(this@MainActivity, 38f)).apply {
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

        // 状态提示胶囊：歌词区下方浮动（同 iOS 歌词底部 overlay），负边距叠在
        // 歌词底边上，不压歌名/副标题；出现时只吃弹性空白，控件不跳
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
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = -dp(this@MainActivity, 38f)
                leftMargin = dp(this@MainActivity, 24f)
                rightMargin = dp(this@MainActivity, 24f)
            }
        }
        column.addView(msgText)

        // 弹性空白：长屏上把进度/控制锚到底部，歌词不被拉开
        column.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))

        // 波浪进度（整宽）+ 时间在波浪下方左右
        wave = WaveProgressView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(this@MainActivity, 38f))
            contentDescription = "播放进度"
            onScrub = { p -> scrubProgress = p; tickHome() }
            onScrubTick = { haptic(this) }
            onSeek = { p ->
                haptic(this)
                popScale(1.03f, 260L)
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
            pressScale(this)
            setOnClickListener {
                repeatIcon?.flipY()
                Player.cycleRepeat()
            }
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
            pressScale(this)
            setOnClickListener {
                shuffleIcon?.flipY()
                Player.toggleShuffle()
            }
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
            Player.song?.let { song ->
                Player.toggleFav(song)
                val fav = Player.favorites.contains(song.id)
                heartBtn?.animateHeart(fav)
                if (fav) heartBtn?.let {
                    burstAt(it, Color.parseColor("#FF2D55"))
                }
            }
        }
        val prevBtn = iconButton("prev", 44, circle = false) { Player.prev() }
        playBtn = IconView(this, "playCircle").apply {
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 64f), dp(this@MainActivity, 64f)).apply {
                leftMargin = dp(this@MainActivity, 28f); rightMargin = dp(this@MainActivity, 28f)
            }
            contentDescription = "播放/暂停"
            pressScale(this)
            setOnClickListener {
                // 形变在 refreshHome 按状态变化播；这里加一圈扩散环
                burstAt(it, Color.WHITE, ringOnly = true)
                Player.toggle()
            }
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


        // 右上角竖排圆图标：账号头像 / 搜索 / 曲库 / 设置（40 圆，间距 10，右 16）
        val sideBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        avatarBtn = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 40f), dp(this@MainActivity, 40f))
            background = circleBg(0x29)
            pressScale(this)
            setOnClickListener { showAccount() }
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
            topMargin = statusBarHeight() + dp(this@MainActivity, 6f)
            rightMargin = dp(this@MainActivity, 16f)
        })
        // 入场：黑胶轻缩放落位、右侧入口错峰淡入
        vinyl?.apply {
            scaleX = 0.94f; scaleY = 0.94f; alpha = 0f
            animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(480)
                .setInterpolator(DecelerateInterpolator(1.8f)).start()
        }
        staggerChildren(sideBar, 70L, 280L)
        attachPressAnim(column)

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
        // 大歌词模式切换：黑胶/歌词区尺寸平滑过渡，不硬跳
        homeColumn?.let {
            TransitionManager.beginDelayedTransition(it,
                AutoTransition().setDuration(380L))
        }
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val vinylSize = minOf((screenW * 0.68f).toInt(), dp(this, 272f))
        vinyl?.let {
            val target = if (lyricZoom) dp(this, 118f) else vinylSize
            it.layoutParams = LinearLayout.LayoutParams(
                target, target + dp(this@MainActivity, 38f)).apply {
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
        lastSungChars = -1
        lastColoredIndex = -1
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
                        else cur?.colors ?: listOf("312E81", "7C3AED", "0EA5E9")
        vinyl?.invalidate()
        // Play/Pause 形变：状态变了才播，首次刷新直接落位
        if (lastPlayingAnim != Player.playing) {
            val first = lastPlayingAnim == null
            lastPlayingAnim = Player.playing
            playBtn?.setPlayPause(Player.playing, animate = !first)
        }
        val fav = cur != null && Player.favorites.contains(cur.id)
        heartBtn?.icon = if (fav) "heartFill" else "heart"
        heartBtn?.tint = Color.WHITE
        heartBtn?.invalidate()
        repeatBtn?.text = when (Player.repeatMode) {
            1 -> "单曲循环"; 2 -> "列表循环"; else -> "顺序"
        }
        if (lastRepeatAnim != Player.repeatMode) {
            val first = lastRepeatAnim < 0
            lastRepeatAnim = Player.repeatMode
            if (!first) repeatBtn?.popScale(1.14f, 300L)
        }
        val green = Color.parseColor("#34C759")
        val dim = 0x8CFFFFFF.toInt()
        repeatIcon?.icon = if (Player.repeatMode == 1) "repeat1" else "repeat"
        repeatIcon?.tint = if (Player.repeatMode == 0) dim else green
        repeatIcon?.invalidate()
        repeatBtn?.setTextColor(if (Player.repeatMode == 0) dim else green)
        shuffleBtn?.text = "随机"
        if (lastShuffleAnim != Player.shuffle) {
            val first = lastShuffleAnim == null
            lastShuffleAnim = Player.shuffle
            if (!first) shuffleBtn?.popScale(1.14f, 300L)
        }
        shuffleIcon?.tint = if (Player.shuffle) green else dim
        shuffleIcon?.invalidate()
        shuffleBtn?.setTextColor(if (Player.shuffle) green else dim)
        val m = Player.msg
        msgText?.text = m
        msgText?.visibility = if (m.isEmpty()) View.GONE else View.VISIBLE
        // 状态提示胶囊（Notify）：新消息出现时弹跳入场
        if (m.isNotEmpty() && m != lastMsgAnim) {
            msgText?.apply {
                alpha = 0f
                translationY = dp(this@MainActivity, 8f).toFloat()
                animate().alpha(1f).translationY(0f).setDuration(280)
                    .setInterpolator(OvershootInterpolator(1.8f)).start()
            }
        }
        lastMsgAnim = m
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
                else Player.song?.colors ?: listOf("312E81", "7C3AED", "0EA5E9"))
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
        wave?.playing = Player.playing
        wave?.invalidate()
        timeCur?.text = fmtTime(p * Player.duration)
        timeTotal?.text = fmtTime(Player.duration)
        // 歌词高亮滚动 + 当前句句内进度染色：位置用插值后的精确位置，
        // 当前句按已唱比例把前段染成设置里选的颜色（逐字源按字走），
        // 其余句保持原样；只在已唱字数/颜色变化时重刷 span，不每帧重排
        val lines = Player.lyricLines
        if (lines.isNotEmpty() && lyricViews.size == lines.size) {
            val cur = Player.currentLyricIndex
            if (cur != lastLyricIndex) {
                lastLyricIndex = cur
                lastSungChars = -1
                lyricViews.forEachIndexed { i, tv ->
                    val isCur = i == cur
                    if (i == lastColoredIndex && !isCur) tv.text = lines[i].text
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
            if (cur >= 0) {
                val text = lines[cur].text
                val sung = (Player.lyricLineProgress(cur) * text.length)
                    .toInt().coerceIn(0, text.length)
                val colorHex = Player.lyricProgressColor
                if (sung != lastSungChars || colorHex != lastLyricColor ||
                    lastColoredIndex != cur) {
                    lastSungChars = sung
                    lastLyricColor = colorHex
                    lastColoredIndex = cur
                    val tv = lyricViews[cur]
                    if (sung <= 0) {
                        tv.text = text
                    } else {
                        tv.text = SpannableString(text).apply {
                            setSpan(ForegroundColorSpan(hexColor(colorHex)),
                                0, sung, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                }
            }
        }
    }

    // ---- 通用页面容器：同 iOS sheet + NavigationStack ----
    // 黑色分组背景、顶部圆角 + 抓手条、蓝色返回、大标题 34 粗体；
    // 内容左右边距 20（iOS inset grouped）
    private fun showPage(title: String, centered: Boolean = false,
                         build: (LinearLayout) -> Unit): FrameLayout {
        val page = FrameLayout(this).apply {
            setBackgroundColor(0x66000000)
            isClickable = true
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                val r = dp(this@MainActivity, 14f).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(if (centered) Color.parseColor("#121212") else Color.BLACK)
            }
        }
        // 抓手条
        sheet.addView(View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(this@MainActivity, 3f).toFloat()
                setColor(0x4DFFFFFF)
            }
            layoutParams = LinearLayout.LayoutParams(
                dp(this@MainActivity, 36f), dp(this@MainActivity, 5f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(this@MainActivity, 8f)
            }
        })
        if (centered) {
            // 账号页同 iOS：标题居中 26 粗体
            sheet.addView(TextView(this).apply {
                text = title
                textSize = 26f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 28f),
                    dp(this@MainActivity, 20f), dp(this@MainActivity, 22f))
            })
        } else {
            val navRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 4f),
                    dp(this@MainActivity, 20f), 0)
            }
            navRow.addView(TextView(this).apply {
                text = "‹ 返回"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 4f), dp(this@MainActivity, 8f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 8f))
                setOnClickListener { haptic(it); closePage(page) }
            })
            sheet.addView(navRow)
            sheet.addView(TextView(this).apply {
                text = title
                textSize = 34f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 2f),
                    dp(this@MainActivity, 20f), dp(this@MainActivity, 10f))
            })
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            isVerticalScrollBarEnabled = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@MainActivity, 20f), 0,
                dp(this@MainActivity, 20f), dp(this@MainActivity, 36f))
        }
        scroll.addView(content)
        sheet.addView(scroll)
        page.addView(sheet, FrameLayout.LayoutParams(-1, -1).apply {
            topMargin = statusBarHeight() + dp(this@MainActivity, 8f)
        })
        root.addView(page, FrameLayout.LayoutParams(-1, -1))
        build(content)
        attachPressAnim(sheet)
        // sheet 滑入 + 遮罩淡入（同 iOS sheet 呈现）
        page.alpha = 0f
        page.animate().alpha(1f).setDuration(220).start()
        sheet.translationY = dp(this, 56f).toFloat()
        sheet.animate().translationY(0f).setDuration(380)
            .setInterpolator(DecelerateInterpolator(1.9f)).start()
        return page
    }

    // sheet 滑出后移除；tag 防连点重复关闭
    private fun closePage(page: View) {
        if (page.tag == "closing") return
        page.tag = "closing"
        val sheet = (page as? ViewGroup)?.getChildAt(0)
        page.animate().alpha(0f).setDuration(200).start()
        sheet?.animate()?.translationY(dp(this, 64f).toFloat())
            ?.setDuration(240)?.setInterpolator(DecelerateInterpolator(1.6f))?.start()
        page.postDelayed({ root.removeView(page) }, 230L)
    }

    // iOS Form 分组头：13 号灰字
    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.parseColor("#8E8E93"))
        setPadding(dp(this@MainActivity, 4f), dp(this@MainActivity, 26f),
            0, dp(this@MainActivity, 8f))
    }

    // iOS inset grouped 卡片：#1C1C1E 圆角 12，行间发丝分隔线（左缩进 16）
    private fun groupedCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(this@MainActivity, 12f).toFloat()
            setColor(Color.parseColor("#1C1C1E"))
        }
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height,
                    dp(view.context, 12f).toFloat())
            }
        }
    }

    private fun cardRow(card: LinearLayout, row: View, separator: Boolean = true) {
        if (separator && card.childCount > 0) {
            card.addView(View(this).apply {
                setBackgroundColor(0x2EFFFFFF)
                layoutParams = LinearLayout.LayoutParams(-1, 1).apply {
                    leftMargin = dp(this@MainActivity, 16f)
                }
            })
        }
        card.addView(row)
    }

    // 卡片内普通行：左右 16、最小高 44
    private fun formRow(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(this@MainActivity, 44f)
        setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 6f),
            dp(this@MainActivity, 16f), dp(this@MainActivity, 6f))
    }

    private fun footnote(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.parseColor("#8E8E93"))
        setPadding(dp(this@MainActivity, 4f), dp(this@MainActivity, 8f),
            dp(this@MainActivity, 4f), 0)
    }

    // iOS 分段控件：灰轨道圆角 9、选中药丸 #636366 滑动过去（Segmented 微交互）、13 号字
    private fun segmented(labels: List<String>, selected: Int,
                          onPick: (Int) -> Unit): FrameLayout {
        val track = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(this@MainActivity, 9f).toFloat()
                setColor(0x3D767680)
            }
        }
        val pill = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(this@MainActivity, 7f).toFloat()
                setColor(Color.parseColor("#636366"))
            }
        }
        track.addView(pill, FrameLayout.LayoutParams(0, 0).apply {
            leftMargin = dp(this@MainActivity, 2f)
            topMargin = dp(this@MainActivity, 2f)
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(this@MainActivity, 2f), dp(this@MainActivity, 2f),
                dp(this@MainActivity, 2f), dp(this@MainActivity, 2f))
        }
        track.addView(row, FrameLayout.LayoutParams(-1, -2))
        var current = selected
        var pillPlaced = false
        fun placePill(animate: Boolean) {
            val w = track.width
            if (w <= 0 || labels.isEmpty()) return
            val segW = (w - dp(this, 4f)) / labels.size
            val lp = pill.layoutParams as FrameLayout.LayoutParams
            if (lp.width != segW || lp.height != track.height - dp(this, 4f)) {
                lp.width = segW
                lp.height = track.height - dp(this, 4f)
                pill.layoutParams = lp
            }
            val targetX = (current * segW).toFloat()
            if (animate && pillPlaced) {
                pill.animate().translationX(targetX).setDuration(340)
                    .setInterpolator(OvershootInterpolator(1.15f)).start()
            } else {
                pill.animate().cancel()
                pill.translationX = targetX
                pillPlaced = true
            }
        }
        track.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placePill(false) }
        fun style() {
            for (j in 0 until row.childCount) {
                val child = row.getChildAt(j) as TextView
                val on = child.tag == current
                child.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                child.setTextColor(if (on) Color.WHITE else 0xCCFFFFFF.toInt())
            }
        }
        labels.forEachIndexed { i, name ->
            row.addView(TextView(this).apply {
                text = name
                tag = i
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(0, dp(this@MainActivity, 6f), 0, dp(this@MainActivity, 6f))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener {
                    haptic(it)
                    if (current != i) {
                        current = i
                        style()
                        placePill(animate = true)
                        it.popScale(1.07f, 300L)
                    }
                    onPick(i)
                }
            })
        }
        style()
        return track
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

    // 同 iOS SongRow：封面 48 圆角 10、播放圆 30（当前绿/其余白）、
    // 歌名 headline、歌手·平台 caption 灰、爱心、底部发丝分隔线
    private fun songRow(song: Song, subtitle: String = "", onPlay: () -> Unit): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(this@MainActivity, 8f), 0, dp(this@MainActivity, 8f))
        }
        row.addView(coverView(song.img, song.colors, 48))
        val isCurrent = Player.song?.id == song.id
        val play = IconView(this,
            if (isCurrent && Player.playing) "pauseCircle" else "playCircle",
            if (isCurrent) Color.parseColor("#30D158") else Color.WHITE).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(this@MainActivity, 38f), dp(this@MainActivity, 38f)).apply {
                leftMargin = dp(this@MainActivity, 4f)
            }
            setPadding(dp(this@MainActivity, 4f), dp(this@MainActivity, 4f),
                dp(this@MainActivity, 4f), dp(this@MainActivity, 4f))
            pressScale(this)
            setOnClickListener {
                // Play/Pause 形变 + 扩散环（只有当前歌是真切换，新歌先弹跳）
                if (isCurrent) setPlayPause(!Player.playing) else popScale(1.14f, 300L)
                burstAt(this, Color.WHITE, ringOnly = true)
                if (isCurrent) Player.toggle() else onPlay()
            }
        }
        row.addView(play)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                leftMargin = dp(this@MainActivity, 6f)
            }
        }
        texts.addView(TextView(this).apply {
            text = song.title
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        texts.addView(TextView(this).apply {
            text = subtitle.ifEmpty { "${song.artist} · ${song.platform}" }
            textSize = 12f
            setTextColor(Color.parseColor("#8E8E93"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(texts)
        val heart = IconView(this,
            if (Player.favorites.contains(song.id)) "heartFill" else "heart",
            Color.WHITE).apply {
            val pad = dp(this@MainActivity, 9f); setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                dp(this@MainActivity, 38f), dp(this@MainActivity, 38f))
            pressScale(this)
            setOnClickListener {
                Player.toggleFav(song)
                val fav = Player.favorites.contains(song.id)
                animateHeart(fav)
                if (fav) burstAt(this, Color.parseColor("#FF2D55"))
            }
        }
        row.addView(heart)
        row.setOnClickListener { haptic(it); onPlay() }
        wrap.addView(row)
        wrap.addView(View(this).apply {
            setBackgroundColor(0x2EFFFFFF)
            layoutParams = LinearLayout.LayoutParams(-1, 1).apply {
                leftMargin = dp(this@MainActivity, 56f)
            }
        })
        return wrap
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
            textSize = 15f
            setTextColor(Color.parseColor("#0A84FF"))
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
                AlertDialog.Builder(this@MainActivity,
                        android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                        haptic(v)
                        val (mode, asc) = options[which].second
                        Prefs.putString(modeKey, mode)
                        Prefs.putBool(ascKey, asc)
                        text = label()
                        popScale(1.12f, 300L)
                        onPick()
                    }.show()
            }
        }
    }

    private fun showLibrary() {
        showPage("曲库") { content ->
            // 同 iOS：我的歌单/我的收藏两张毛玻璃卡，间距 14
            val cards = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            fun card(title: String, glyph: String, first: Boolean,
                     onClick: () -> Unit): View {
                return LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        cornerRadius = dp(this@MainActivity, 18f).toFloat()
                        setColor(0x2EFFFFFF)
                    }
                    setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 18f),
                        dp(this@MainActivity, 16f), dp(this@MainActivity, 18f))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (first) rightMargin = dp(this@MainActivity, 7f)
                        else leftMargin = dp(this@MainActivity, 7f)
                    }
                    addView(IconView(context, glyph).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            dp(context, 20f), dp(context, 20f))
                    })
                    addView(TextView(context).apply {
                        text = "  $title"; textSize = 17f
                        typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                    })
                    pressScale(this)
                    setOnClickListener {
                        (getChildAt(0) as? IconView)?.popScale(1.3f, 380L)
                        if (glyph == "heartFill") burstAt(this,
                            Color.parseColor("#FF2D55"))
                        onClick()
                    }
                }
            }
            cards.addView(card("我的歌单", "noteList", true) { showPlaylists() })
            cards.addView(card("我的收藏", "heartFill", false) { showFavorites() })
            content.addView(cards)

            var tab = 0
            val listBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(this@MainActivity, 16f), 0, 0)
            }
            fun renderTab() {
                listBox.removeAllViews()
                val songs = Player.queue
                if (songs.isEmpty()) {
                    listBox.addView(TextView(this).apply {
                        text = "还没有歌曲，去「我的歌单」或搜索添加"
                        textSize = 15f
                        setTextColor(Color.parseColor("#8E8E93"))
                        gravity = Gravity.CENTER
                        setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 60f),
                            dp(this@MainActivity, 20f), 0)
                    })
                    return
                }
                when (tab) {
                    0 -> { // 专辑墙：同 iOS 两列、封面高 150 圆角 18、右下白播放圆
                        var row: LinearLayout? = null
                        songs.forEachIndexed { i, song ->
                            if (i % 2 == 0) {
                                row = LinearLayout(this).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    setPadding(0, 0, 0, dp(this@MainActivity, 16f))
                                }
                                listBox.addView(row)
                            }
                            val cell = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                                    if (i % 2 == 0) rightMargin = dp(this@MainActivity, 8f)
                                    else leftMargin = dp(this@MainActivity, 8f)
                                }
                            }
                            val coverFrame = FrameLayout(this).apply {
                                layoutParams = LinearLayout.LayoutParams(
                                    -1, dp(this@MainActivity, 150f))
                            }
                            val cover = coverView(song.img, song.colors, 150)
                            cover.layoutParams = FrameLayout.LayoutParams(-1, -1)
                            (cover.background as? GradientDrawable)?.cornerRadius =
                                dp(this@MainActivity, 18f).toFloat()
                            coverFrame.addView(cover)
                            val isCur = Player.song?.id == song.id
                            coverFrame.addView(IconView(this,
                                if (isCur && Player.playing) "pauseCircle" else "playCircle")
                                .apply {
                                    layoutParams = FrameLayout.LayoutParams(
                                        dp(this@MainActivity, 42f),
                                        dp(this@MainActivity, 42f)).apply {
                                        gravity = Gravity.END or Gravity.BOTTOM
                                        rightMargin = dp(this@MainActivity, 4f)
                                        bottomMargin = dp(this@MainActivity, 4f)
                                    }
                                    setPadding(dp(this@MainActivity, 4f),
                                        dp(this@MainActivity, 4f),
                                        dp(this@MainActivity, 4f), dp(this@MainActivity, 4f))
                                    elevation = dp(this@MainActivity, 4f).toFloat()
                                    pressScale(this)
                                    setOnClickListener {
                                        if (isCur) setPlayPause(!Player.playing)
                                        else popScale(1.14f, 300L)
                                        burstAt(this, Color.WHITE, ringOnly = true)
                                        if (isCur) Player.toggle()
                                        else Player.playSong(song, Player.queue)
                                    }
                                })
                            cell.addView(coverFrame)
                            cell.addView(TextView(this).apply {
                                text = song.album; textSize = 17f
                                typeface = Typeface.DEFAULT_BOLD
                                setTextColor(Color.WHITE); maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                                setPadding(0, dp(this@MainActivity, 8f), 0, 0)
                            })
                            cell.addView(TextView(this).apply {
                                text = song.artist; textSize = 12f
                                setTextColor(Color.parseColor("#8E8E93")); maxLines = 1
                            })
                            cell.setOnClickListener {
                                haptic(it)
                                Player.playSong(song, Player.queue)
                            }
                            row?.addView(cell)
                        }
                        if (songs.size % 2 == 1)
                            row?.addView(View(this),
                                LinearLayout.LayoutParams(0, 1, 1f))
                    }
                    1 -> { // 歌手：同 iOS 列表行 + 箭头，点进该歌手歌曲页
                        for (artist in songs.map { it.artist }.distinct()) {
                            val row = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(0, dp(this@MainActivity, 13f),
                                    0, dp(this@MainActivity, 13f))
                            }
                            row.addView(TextView(this).apply {
                                text = artist; textSize = 17f
                                setTextColor(Color.WHITE)
                                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                            })
                            row.addView(TextView(this).apply {
                                text = "›"; textSize = 20f
                                setTextColor(Color.parseColor("#8E8E93"))
                            })
                            val wrap = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                addView(row)
                                addView(View(this@MainActivity).apply {
                                    setBackgroundColor(0x2EFFFFFF)
                                    layoutParams = LinearLayout.LayoutParams(-1, 1)
                                })
                                setOnClickListener {
                                    haptic(it)
                                    showPage(artist) { c ->
                                        for (song in Player.queue.filter { q -> q.artist == artist })
                                            c.addView(songRow(song) {
                                                Player.playSong(song, Player.queue)
                                            })
                                    }
                                }
                            }
                            listBox.addView(wrap)
                        }
                    }
                    else -> for (song in songs) listBox.addView(songRow(song) {
                        Player.playSong(song, Player.queue)
                    })
                }
            }
            val seg = segmented(listOf("专辑墙", "歌手", "曲目"), 0) { i ->
                tab = i
                renderTab()
                animateList(listBox)
            }
            seg.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(this@MainActivity, 16f)
            }
            content.addView(seg)
            content.addView(listBox)
            renderTab()
            animateList(listBox)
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
                modeBtn.tint = if (Player.shuffle || Player.repeatMode != 0)
                    Color.parseColor("#30D158") else Color.parseColor("#8E8E93")
                modeBtn.invalidate()
            }
            modeBtn.setOnClickListener {
                haptic(it)
                modeBtn.flipY()
                Player.toggleQueueMode()
                refreshMode()
            }
            refreshMode()
            toolbar.addView(modeBtn)
            toolbar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun render() {
                listBox.removeAllViews()
                if (Player.queue.isEmpty()) {
                    listBox.addView(TextView(this).apply {
                        text = "待放是空的"; textSize = 15f
                        setTextColor(Color.parseColor("#8E8E93"))
                        gravity = Gravity.CENTER
                        setPadding(0, dp(this@MainActivity, 60f), 0, 0)
                    })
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
                        textSize = 14f
                        setTextColor(Color.parseColor("#8E8E93"))
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 36f), dp(this@MainActivity, 40f))
                        setOnClickListener {
                            haptic(it)
                            if (i != Player.index && row.tag != "removing") {
                                row.tag = "removing"
                                spinOnce(90f, 220L)
                                row.animate().alpha(0f)
                                    .translationX(dp(this@MainActivity, 48f).toFloat())
                                    .setDuration(220)
                                    .setInterpolator(DecelerateInterpolator(1.6f))
                                    .start()
                                main.postDelayed({
                                    // 延迟期间队列可能已变，按歌曲 id 再定位
                                    val idx = Player.queue.indexOfFirst { q -> q.id == s.id }
                                    if (idx >= 0 && idx != Player.index) {
                                        Player.queue.removeAt(idx)
                                        if (idx < Player.index) Player.index--
                                    }
                                    render()
                                    animateList(listBox)
                                }, 230L)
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
                animateList(listBox)
            })
            val clear = TextView(this).apply {
                text = "清空"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 8f), dp(this@MainActivity, 10f), dp(this@MainActivity, 8f))
                setOnClickListener {
                    haptic(it)
                    val cur = Player.song
                    if (cur != null) { Player.queue = mutableListOf(cur); Player.index = 0 }
                    else Player.queue = mutableListOf()
                    it.popScale(1.14f, 300L)
                    render()
                    animateList(listBox)
                }
            }
            toolbar.addView(clear)
            content.addView(toolbar)
            content.addView(listBox)
            render()
            animateList(listBox)
        }
    }

    private fun showFavorites() {
        showPage("我的收藏") { content ->
            if (Player.favSongs.isEmpty()) {
                content.addView(TextView(this).apply {
                    text = "还没有收藏，点爱心收藏歌曲"; textSize = 15f
                    setTextColor(Color.parseColor("#8E8E93"))
                    gravity = Gravity.CENTER
                    setPadding(0, dp(this@MainActivity, 60f), 0, 0)
                })
                return@showPage
            }
            for (s in Player.favSongs.toList()) {
                content.addView(songRow(s) {
                    Player.playSong(s, Player.favSongs.toList(), null, "我的收藏")
                })
            }
            animateList(content)
        }
    }

    private fun showPlaylists() {
        showPage("我的歌单") { content ->
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val status = bodyText("拉取四家歌单中…", 13f,
                Color.parseColor("#8E8E93"))
            status.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            topRow.addView(status)
            val refresh = TextView(this).apply {
                text = "刷新"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 6f),
                    0, dp(this@MainActivity, 6f))
            }
            topRow.addView(refresh)
            content.addView(topRow)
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
                                box.addView(bodyText(err, 12f, Color.parseColor("#8E8E93")))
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
                                    text = pl.name; textSize = 17f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(Color.WHITE); maxLines = 1
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                })
                                texts.addView(TextView(this).apply {
                                    text = if (pl.count > 0) "${pl.count} 首" else pl.platform
                                    textSize = 12f
                                    setTextColor(Color.parseColor("#8E8E93"))
                                })
                                row.addView(texts)
                                row.addView(TextView(this).apply {
                                    text = "›"; textSize = 20f
                                    setTextColor(Color.parseColor("#8E8E93"))
                                    setPadding(0, 0, dp(this@MainActivity, 6f), 0)
                                })
                                val play = IconView(this, "playCircle",
                                    Color.WHITE).apply {
                                    val pad = dp(this@MainActivity, 4f)
                                    setPadding(pad, pad, pad, pad)
                                    layoutParams = LinearLayout.LayoutParams(
                                        dp(this@MainActivity, 38f), dp(this@MainActivity, 38f))
                                    pressScale(this)
                                    setOnClickListener {
                                        popScale(1.14f, 300L)
                                        burstAt(this, Color.WHITE, ringOnly = true)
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
                                val wrap = LinearLayout(this).apply {
                                    orientation = LinearLayout.VERTICAL
                                    addView(row)
                                    addView(View(this@MainActivity).apply {
                                        setBackgroundColor(0x2EFFFFFF)
                                        layoutParams = LinearLayout.LayoutParams(-1, 1)
                                            .apply {
                                                leftMargin = dp(this@MainActivity, 60f)
                                            }
                                    })
                                }
                                box.addView(wrap)
                            }
                        }
                        animateList(box)
                    }
                }
            }
            refresh.setOnClickListener {
                haptic(it)
                it.popScale(1.16f, 320L)
                load()
            }
            load()
        }
    }

    private fun showPlaylistDetail(pl: PlaylistInfo) {
        showPage(pl.name) { content ->
            val status = bodyText("加载中…", 12f, Color.parseColor("#8E8E93"))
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
            toolbar.addView(sortMenuButton("playlistSortMode", "playlistSortAscending") {
                render()
                animateList(listBox)
            })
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
                        animateList(listBox)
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
                textSize = 17f
                setHintTextColor(Color.parseColor("#8E8E93"))
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 10f).toFloat()
                    setColor(0x3D767680)
                }
                setPadding(dp(this@MainActivity, 12f), dp(this@MainActivity, 9f),
                    dp(this@MainActivity, 12f), dp(this@MainActivity, 9f))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            }
            val searchBtn = TextView(this).apply {
                text = "搜索"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 14f), dp(this@MainActivity, 10f), dp(this@MainActivity, 6f), dp(this@MainActivity, 10f))
            }
            inputRow.addView(input)
            inputRow.addView(searchBtn)
            val msg = bodyText("", 12f, Color.parseColor("#8E8E93"))
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

            fun doSearch() {
                val q = input.text.toString().trim()
                if (q.isEmpty()) {
                    input.shakeX()
                    return
                }
                searchBtn.popScale(1.16f, 320L)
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
                            animateList(box)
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
                header.addView(IconView(this, "flame",
                    Color.parseColor("#FF9500")).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        dp(this@MainActivity, 20f), dp(this@MainActivity, 20f))
                })
                header.addView(TextView(this).apply {
                    text = "  热门搜索"; textSize = 17f
                    typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                val refreshBtn = IconView(this, "refresh", Color.parseColor("#0A84FF")).apply {
                    val pad = dp(this@MainActivity, 8f); setPadding(pad, pad, pad, pad)
                    layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 36f), dp(this@MainActivity, 36f))
                    setOnClickListener {
                        haptic(it)
                        spinOnce(360f, 560L)
                        loadHot()
                    }
                }
                header.addView(refreshBtn)
                box.addView(header)
                val hotBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                hotBox.addView(bodyText("加载中…", 13f, Color.parseColor("#8E8E93")))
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
                                    13f, Color.parseColor("#8E8E93")))
                                return@post
                            }
                            var row: LinearLayout? = null
                            words.forEachIndexed { i, word ->
                                if (i % 3 == 0) {
                                    row = LinearLayout(this).apply {
                                        orientation = LinearLayout.HORIZONTAL
                                    }
                                    hotBox.addView(row)
                                }
                                val chip = TextView(this).apply {
                                    val rank = "${i + 1} "
                                    val span = android.text.SpannableString(rank + word)
                                    span.setSpan(android.text.style.ForegroundColorSpan(
                                        if (i < 3) Color.parseColor("#FF9500")
                                        else Color.parseColor("#8E8E93")),
                                        0, rank.length,
                                        android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                                    text = span
                                    textSize = 15f
                                    setTextColor(Color.WHITE)
                                    maxLines = 1
                                    ellipsize = android.text.TextUtils.TruncateAt.END
                                    background = GradientDrawable().apply {
                                        cornerRadius = dp(this@MainActivity, 17f).toFloat()
                                        setColor(0x1F8E8E93)
                                    }
                                    setPadding(dp(this@MainActivity, 10f), dp(this@MainActivity, 8f),
                                        dp(this@MainActivity, 10f), dp(this@MainActivity, 8f))
                                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                                        setMargins(dp(this@MainActivity, 4f), dp(this@MainActivity, 4f),
                                            dp(this@MainActivity, 4f), dp(this@MainActivity, 4f))
                                    }
                                    setOnClickListener {
                                        haptic(it)
                                        it.popScale(1.12f, 300L)
                                        input.setText(word)
                                        platform = "网易云"
                                        doSearch()
                                    }
                                }
                                row?.addView(chip)
                            }
                            animateList(hotBox)
                        }
                    } catch (e: Exception) {
                        main.post {
                            hotBox.removeAllViews()
                            hotBox.addView(bodyText("热门搜索加载失败，点右上角刷新重试",
                                13f, Color.parseColor("#8E8E93")))
                        }
                    }
                }
            }

            val seg = segmented(PLATFORMS.map { it.name }, 0) { i ->
                platform = PLATFORMS[i].name
            }
            platformRow.addView(seg, LinearLayout.LayoutParams(-1, -2))
            content.addView(platformRow)
            content.addView(inputRow)
            content.addView(msg)
            content.addView(box)
            searchBtn.alpha = 0.55f
            searchBtn.translationX = dp(this, 6f).toFloat()
            input.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    input.animate().scaleX(1.015f).scaleY(1.06f)
                        .setDuration(260)
                        .setInterpolator(OvershootInterpolator(1.6f)).start()
                    searchBtn.animate().alpha(1f).translationX(0f)
                        .setDuration(260)
                        .setInterpolator(DecelerateInterpolator(1.8f)).start()
                } else {
                    input.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
                    searchBtn.animate().alpha(0.55f)
                        .translationX(dp(this@MainActivity, 6f).toFloat())
                        .setDuration(220).start()
                }
            }
            // 入场展开：搜索行从右侧滑入
            inputRow.alpha = 0f
            inputRow.translationX = dp(this, 24f).toFloat()
            inputRow.animate().alpha(1f).translationX(0f).setDuration(360)
                .setInterpolator(DecelerateInterpolator(1.9f)).start()
            searchBtn.setOnClickListener { haptic(it); doSearch() }
            input.setOnEditorActionListener { v, _, _ -> haptic(v); doSearch(); true }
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
        val page = showPage("添加音乐平台账号", centered = true) { content ->
            // 累计听歌时长置顶
            val listenCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(this@MainActivity, 16f).toFloat()
                    setColor(0x0FFFFFFF)
                }
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 14f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 14f))
            }
            listenCard.addView(IconView(this, "clockFill",
                Color.parseColor("#30D158")).apply {
                layoutParams = LinearLayout.LayoutParams(
                    dp(this@MainActivity, 22f), dp(this@MainActivity, 22f)).apply {
                    rightMargin = dp(this@MainActivity, 10f)
                }
            })
            listenCard.addView(TextView(this).apply {
                text = "累计听歌时长"; textSize = 17f; setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            listenCard.addView(TextView(this).apply {
                text = Player.listenTimeText(); textSize = 17f
                setTextColor(Color.parseColor("#30D158"))
            })
            content.addView(listenCard)

            val platformRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(this@MainActivity, 22f), 0, 0)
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
                // 扫码/短信切换：同 iOS 分段控件
                val modeRow = segmented(listOf("扫码", "短信验证码"), mode) { i ->
                    mode = i
                    if (mode == 0) qr.start(selected) else qr.stop()
                    renderBody()
                }
                modeRow.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(this@MainActivity, 22f)
                    bottomMargin = dp(this@MainActivity, 22f)
                }
                bodyBox.addView(modeRow)

                if (mode == 0) {
                    bodyBox.addView(TextView(this).apply {
                        text = if (selected.name == "汽水")
                            "请使用已登录的抖音 App 扫码并确认登录（汽水 App 扫码无法完成确认）"
                        else "请使用已登录的${selected.name} App 扫码并确认登录"
                        textSize = 15f
                        setTextColor(Color.parseColor("#8E8E93"))
                        gravity = Gravity.CENTER
                        setPadding(dp(this@MainActivity, 24f), 0, dp(this@MainActivity, 24f), dp(this@MainActivity, 22f))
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
                    val qrPlaceholder = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        layoutParams = FrameLayout.LayoutParams(-1, -1)
                        addView(IconView(context, "qrcode", Color.GRAY).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                dp(context, 54f), dp(context, 54f)).apply {
                                gravity = Gravity.CENTER_HORIZONTAL
                            }
                        })
                        addView(TextView(context).apply {
                            text = "二维码加载中…"; textSize = 15f
                            setTextColor(Color.GRAY); gravity = Gravity.CENTER
                            setPadding(0, dp(context, 10f), 0, 0)
                        })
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
                            if (qr.done) Color.parseColor("#30D158") else Color.parseColor("#8E8E93"))
                    }
                    qr.onUpdate = {
                        refreshQr()
                        if (qr.done) {
                            refreshAvatar()
                            // 更新平台登录状态显示
                            renderPlatforms(platformRow, selected, animateSelected = true) { pf ->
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
                            setColor(0x1FFFFFFF)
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
                        setOnClickListener {
                            haptic(it)
                            it.popScale(1.14f, 300L)
                            qrFrame.flipY()
                            qr.start(selected)
                        }
                    })
                } else {
                    val phoneInput = EditText(this).apply {
                        hint = "手机号"
                        inputType = android.text.InputType.TYPE_CLASS_PHONE
                        setHintTextColor(Color.parseColor("#8E8E93"))
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 14f).toFloat()
                            setColor(0x14FFFFFF)
                        }
                        setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 16f),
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
                        setHintTextColor(Color.parseColor("#8E8E93"))
                        setTextColor(Color.WHITE)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(this@MainActivity, 14f).toFloat()
                            setColor(0x14FFFFFF)
                        }
                        setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 16f),
                            dp(this@MainActivity, 14f), dp(this@MainActivity, 14f))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    }
                    val smsMsg = bodyText("", 13f, Color.parseColor("#8E8E93"))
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
                    setTextColor(Color.parseColor("#8E8E93"))
                    gravity = Gravity.CENTER
                    setPadding(0, dp(this@MainActivity, 18f), 0, dp(this@MainActivity, 8f))
                    setOnClickListener { haptic(it); showWebLogin(selected) }
                })
                attachPressAnim(bodyBox)
                bodyBox.fadeSlideIn(0L, 10f)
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
                            renderPlatforms(platformRow, selected, animateSelected = true) { pf ->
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
            content.addView(TextView(this).apply {
                text = "取消"
                textSize = 17f
                setTextColor(Color.parseColor("#8E8E93"))
                gravity = Gravity.CENTER
                setPadding(0, dp(this@MainActivity, 22f), 0, dp(this@MainActivity, 8f))
                setOnClickListener {
                    haptic(it)
                    qr.stop()
                    var v: View = it
                    while (v.parent is View && v.parent !== root) v = v.parent as View
                    closePage(v)
                }
            })
            renderPlatforms(platformRow, selected, animateSelected = true) { pf ->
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
                                animateSelected: Boolean = false,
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
                pressScale(this)
                setOnClickListener { onPick(pf) }
            }
            cell.addView(IconView(this, when (pf.name) {
                "汽水" -> "note"
                "网易云" -> "cloudFill"
                "QQ音乐" -> "qCircle"
                else -> "dog"
            }, if (on) color else Color.GRAY).apply {
                layoutParams = LinearLayout.LayoutParams(
                    dp(this@MainActivity, 28f), dp(this@MainActivity, 28f)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(this@MainActivity, 6f)
                }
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
            if (on && animateSelected) cell.popScale(1.07f, 360L)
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
            val msg = bodyText(pf.hint, 13f, Color.parseColor("#8E8E93"))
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
                text = "刷新"; textSize = 17f; setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 10f),
                    dp(this@MainActivity, 20f), dp(this@MainActivity, 10f))
                setOnClickListener { haptic(it); webView.reload() }
            })
            btnRow.addView(TextView(this).apply {
                text = "检测登录状态"; textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 20f), dp(this@MainActivity, 10f),
                    dp(this@MainActivity, 20f), dp(this@MainActivity, 10f))
                setOnClickListener { haptic(it); check(auto = false) }
            })
            content.addView(btnRow)
            webView.loadUrl(pf.url)
        }
    }

    // 歌词进度颜色：标题 + 一排色圆，选中带白圈；点选即保存并立即生效
    private fun lyricColorRow(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 10f),
                dp(this@MainActivity, 16f), dp(this@MainActivity, 10f))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = "歌词进度颜色"; textSize = 17f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val current = TextView(this).apply {
            text = Player.lyricColorOptions
                .firstOrNull { it.second == Player.lyricProgressColor }?.first ?: "绿色"
            textSize = 17f; setTextColor(Color.parseColor("#8E8E93"))
        }
        head.addView(current)
        wrap.addView(head)
        val swatches = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(this@MainActivity, 10f), 0, dp(this@MainActivity, 2f))
        }
        val dots = mutableListOf<View>()
        fun styleDots() {
            dots.forEachIndexed { i, dot ->
                val hex = Player.lyricColorOptions[i].second
                val selected = hex == Player.lyricProgressColor
                dot.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(hexColor(hex))
                    if (selected) setStroke(dp(this@MainActivity, 3f), Color.WHITE)
                    else setStroke(dp(this@MainActivity, 1f), 0x40FFFFFF)
                }
            }
        }
        Player.lyricColorOptions.forEach { (label, hex) ->
            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    dp(this@MainActivity, 28f), dp(this@MainActivity, 28f)).apply {
                    rightMargin = dp(this@MainActivity, 6f)
                }
                setOnClickListener { v ->
                    haptic(v)
                    Player.lyricProgressColor = hex
                    current.text = label
                    current.popScale(1.14f, 300L)
                    styleDots()
                    v.popScale(1.32f, 380L)
                }
            }
            dots.add(dot)
            swatches.addView(dot)
        }
        styleDots()
        wrap.addView(swatches)
        return wrap
    }

    // iOS Form 里的说明行：caption 灰字、左右 16
    private fun captionRow(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.parseColor("#8E8E93"))
        setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 8f),
            dp(this@MainActivity, 16f), dp(this@MainActivity, 8f))
    }

    // iOS 开关：绿轨道/灰轨道、白圆钮
    private fun iosSwitch(checked: Boolean, onChange: (Boolean) -> Unit): Switch =
        Switch(this).apply {
            isChecked = checked
            showText = false
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor("#34C759"),
                    Color.parseColor("#39393D")))
            setOnCheckedChangeListener { v, isChecked ->
                haptic(v)
                v.animate().cancel()
                android.animation.ObjectAnimator.ofPropertyValuesHolder(v,
                    android.animation.PropertyValuesHolder.ofFloat(
                        View.SCALE_X, 1f, 1.16f, 1f),
                    android.animation.PropertyValuesHolder.ofFloat(
                        View.SCALE_Y, 1f, 0.9f, 1f)).apply {
                    duration = 340L
                    interpolator = OvershootInterpolator(2.4f)
                    start()
                }
                onChange(isChecked)
            }
        }

    private fun switchRow(title: String, checked: Boolean,
                          onChange: (Boolean) -> Unit): View {
        val row = formRow()
        row.addView(TextView(this).apply {
            text = title; textSize = 17f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(iosSwitch(checked, onChange))
        return row
    }

    private fun pickerRow(title: String, currentLabel: String,
                          options: List<String>, onPick: (Int) -> Unit): View {
        val row = formRow()
        row.addView(TextView(this).apply {
            text = title; textSize = 17f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val value = TextView(this).apply {
            text = "$currentLabel  ⇅"
            textSize = 17f
            setTextColor(Color.parseColor("#8E8E93"))
        }
        row.addView(value)
        row.setOnClickListener { v ->
            haptic(v)
            AlertDialog.Builder(this,
                    android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setItems(options.toTypedArray()) { _, which ->
                    haptic(v)
                    value.text = "${options[which]}  ⇅"
                    value.popScale(1.18f, 340L)
                    onPick(which)
                }.show()
        }
        return row
    }

    private fun sliderRow(title: String, minV: Float, maxV: Float, value: Float,
                          format: (Float) -> String,
                          onChange: (Float) -> Unit): View {
        val row = formRow()
        row.addView(TextView(this).apply {
            text = title; textSize = 17f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 64f), -2)
        })
        val valueTv = TextView(this).apply {
            text = format(value); textSize = 15f
            setTextColor(Color.parseColor("#8E8E93"))
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(dp(this@MainActivity, 52f), -2)
        }
        val seek = SeekBar(this).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(Color.parseColor("#0A84FF"))
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList =
                ColorStateList.valueOf(Color.parseColor("#3A3A3C"))
            progress = ((value - minV) / (maxV - minV) * 1000).toInt()
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val v = minV + (maxV - minV) * p / 1000f
                    valueTv.text = format(v)
                    onChange(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    sb?.let {
                        haptic(it)
                        it.animate().scaleY(1.35f).setDuration(180)
                            .setInterpolator(OvershootInterpolator(1.8f)).start()
                    }
                    valueTv.popScale(1.22f, 300L)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    sb?.animate()?.scaleY(1f)?.setDuration(240)
                        ?.setInterpolator(OvershootInterpolator(2.2f))?.start()
                }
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
            // 音源（iOS Form 分组卡片）
            content.addView(sectionLabel("音源"))
            val sourceCard = groupedCard()
            content.addView(sourceCard)
            val linkInput = EditText(this).apply {
                hint = "音源链接（.js 脚本地址）"
                textSize = 17f
                setHintTextColor(Color.parseColor("#8E8E93"))
                setTextColor(Color.WHITE)
                background = null
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
                inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            }
            cardRow(sourceCard, linkInput, separator = false)
            val sourceMsg = bodyText("", 12f, Color.parseColor("#8E8E93"))
            sourceMsg.setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 6f),
                dp(this@MainActivity, 16f), dp(this@MainActivity, 6f))
            val importBtn = TextView(this).apply {
                text = "从链接导入"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
            }
            cardRow(sourceCard, importBtn)
            cardRow(sourceCard, TextView(this).apply {
                text = "填入示例链接"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
                setOnClickListener {
                    haptic(it)
                    linkInput.setText(
                        "https://cdn.jsdelivr.net/gh/dialen2/lx-music-source@main/lx-source.js")
                }
            })
            cardRow(sourceCard, sourceMsg)
            val sourceBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            sourceCard.addView(sourceBox)

            fun renderSources() {
                sourceBox.removeAllViews()
                for (entry in Player.sources.toList()) {
                    val parts = entry.split("|")
                    sourceBox.addView(View(this).apply {
                        setBackgroundColor(0x2EFFFFFF)
                        layoutParams = LinearLayout.LayoutParams(-1, 1).apply {
                            leftMargin = dp(this@MainActivity, 16f)
                        }
                    })
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 8f),
                            dp(this@MainActivity, 16f), dp(this@MainActivity, 8f))
                    }
                    val texts = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    }
                    texts.addView(TextView(this).apply {
                        text = parts.firstOrNull() ?: entry
                        textSize = 17f; setTextColor(Color.WHITE)
                    })
                    if (parts.size > 2) texts.addView(TextView(this).apply {
                        text = parts[2]; textSize = 12f
                        setTextColor(Color.parseColor("#8E8E93"))
                    })
                    texts.addView(TextView(this).apply {
                        text = if (parts.size > 1) parts[1] else entry
                        textSize = 11f; setTextColor(Color.parseColor("#8E8E93"))
                        maxLines = 1
                    })
                    val latencyTv = TextView(this).apply {
                        textSize = 12f; setTextColor(Color.parseColor("#8E8E93"))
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
                            val pulse = pulseAlpha()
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
                                    pulse.cancel()
                                    alpha = 1f
                                    latencyTv.text = result
                                    latencyTv.visibility = View.VISIBLE
                                    latencyTv.fadeSlideIn(0L, 6f)
                                    text = "测延迟"
                                    isEnabled = true
                                }
                            }
                        }
                    }
                    row.addView(latencyBtn)
                    row.addView(iosSwitch(parts.size < 4 || parts[3] != "0") { on ->
                            val np = parts.toMutableList()
                            while (np.size < 4) np.add("")
                            np[3] = if (on) "1" else "0"
                            val idx = Player.sources.indexOf(entry)
                            if (idx >= 0) Player.sources[idx] = np.joinToString("|")
                            Prefs.putStringList("sources", Player.sources)
                    })
                    row.setOnClickListener { haptic(it); showEditSource(entry) { renderSources() } }
                    sourceBox.addView(row)
                }
                attachPressAnim(sourceBox)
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
                val importPulse = importBtn.pulseAlpha()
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
                            importPulse.cancel()
                            importBtn.alpha = 1f
                            importBtn.text = "从链接导入"
                            importBtn.isEnabled = true
                        }
                    }
                }
            }

            // 播放
            content.addView(sectionLabel("播放"))
            val playCard = groupedCard()
            content.addView(playCard)
            cardRow(playCard, switchRow("允许和其他应用同时播放", Player.mixWithOthers) {
                Player.mixWithOthers = it
            })
            cardRow(playCard, captionRow(
                "开着时 C Music 和其他应用的声音一起播，互不打断；关掉时播放会暂停其他应用。切换立即生效。"))
            val cfOptions = listOf("关") + (1..8).map { "$it 秒" }
            cardRow(playCard, pickerRow("歌曲切换过渡",
                cfOptions[Player.crossfadeSec], cfOptions) { Player.crossfadeSec = it })
            cardRow(playCard, captionRow("切歌时上一首淡出、下一首淡入，重叠过渡。关掉就是直接切。"))
            val qLabels = Player.qualityOptions.map { it.second }
            val qCurrent = Player.qualityOptions.firstOrNull { it.first == Player.quality }
                ?.second ?: qLabels[1]
            cardRow(playCard, pickerRow("音质", qCurrent, qLabels) {
                Player.quality = Player.qualityOptions[it].first
            })
            cardRow(playCard, captionRow(
                "按所选音质解析播放链接，所选音质拿不到时自动降级到能播的音质。正在播的歌不打断，下一首起生效；缓存按音质分开存。"))
            cardRow(playCard, switchRow("音效", Player.eqEnabled) { Player.eqEnabled = it })
            val eqLabels = Player.eqPresets.map { it.label }
            val eqCurrent = Player.eqPresets.firstOrNull { it.id == Player.eqPreset }
                ?.label ?: "原声"
            cardRow(playCard, pickerRow("音效预设", eqCurrent, eqLabels) {
                Player.eqPreset = Player.eqPresets[it].id
            })
            cardRow(playCard, captionRow(
                "均衡器预设（原声/流行/摇滚/爵士/古典/低音增强/人声/电子），切换立即生效，正在播的歌不用重播。原声为平直不调整；增强档位会自动略降整体音量防破音。关掉音效就是原声。全景环绕/HIFI现场/演唱会现场是在均衡基础上加立体声展宽和模拟混响的声场效果，不是真环绕声道，戴耳机听更明显。"))
            cardRow(playCard, switchRow("桌面歌词", Player.desktopLyrics) {
                Player.desktopLyrics = it
            })
            cardRow(playCard, captionRow(
                "主屏幕小组件显示当前歌词。长按桌面空白处添加 C Music 小组件；关掉后小组件不再更新歌词。"))
            cardRow(playCard, switchRow("悬浮歌词", Player.floatingLyrics) { on ->
                Player.floatingLyrics = on
                if (on && !Settings.canDrawOverlays(this)) {
                    Toast.makeText(this, "需要允许悬浮窗权限", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")))
                }
            })
            cardRow(playCard, captionRow(
                "退出 App 后在其他应用上方悬浮显示当前歌词。需要系统悬浮窗权限；关掉后不再悬浮，通知栏和锁屏仍显示歌名歌手和播放按钮。"))
            cardRow(playCard, lyricColorRow())
            cardRow(playCard, captionRow(
                "播放页当前句已唱到的部分按所选颜色染色，没唱到的保持白色；有逐字歌词的歌按字走，没有的按句内时间比例走。选择会保存。"))

            // 歌词自动校准：开关 + 当前歌偏移只读显示 + 重新校准。
            // 没有手动滑杆，偏移由播放能量包络自动测（见 Player 说明）
            val calibValue = TextView(this).apply {
                textSize = 17f; setTextColor(Color.parseColor("#8E8E93"))
            }
            fun refreshCalibValue() { calibValue.text = Player.calibStateText }
            cardRow(playCard, switchRow("歌词自动校准", Player.autoCalibEnabled) {
                Player.autoCalibEnabled = it
                refreshCalibValue()
            })
            val calibRow = formRow()
            calibRow.addView(TextView(this).apply {
                text = "当前歌曲校准"; textSize = 17f; setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            calibRow.addView(calibValue)
            cardRow(playCard, calibRow)
            refreshCalibValue()
            // 校准在播放中完成，设置页开着时每秒刷新只读显示，离页自停
            val calibTicker = object : Runnable {
                override fun run() {
                    if (!calibValue.isAttachedToWindow) return
                    refreshCalibValue()
                    calibValue.postDelayed(this, 1000)
                }
            }
            calibValue.postDelayed(calibTicker, 1000)
            cardRow(playCard, TextView(this).apply {
                text = "重新校准当前歌曲"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
                setOnClickListener {
                    haptic(it)
                    Player.recalibrateCurrentSong()
                    refreshCalibValue()
                    Toast.makeText(this@MainActivity,
                        "已清除这首的校准，播放中重新测算",
                        Toast.LENGTH_SHORT).show()
                }
            })
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED) {
                cardRow(playCard, TextView(this).apply {
                    text = "授权录音权限（自动校准需要）"
                    textSize = 17f
                    setTextColor(Color.parseColor("#0A84FF"))
                    setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                        dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
                    setOnClickListener {
                        haptic(it)
                        requestPermissions(
                            arrayOf(Manifest.permission.RECORD_AUDIO), 2)
                    }
                })
            }
            cardRow(playCard, captionRow(
                "歌词和实际音频版本对不上时（前奏长短不同等），播放中自动测出平移量并记住这首歌（按音质分别记），下次直接对齐；测不准就不校准、保持原样，不会乱调。旧版本存下的校准已清除，会重新测。需要录音权限读取播放电平（和波浪进度同一个权限，只在本机测算、不录音）；没授权时自动校准不可用，歌词按原时间轴显示。"))

            val sleepOptions = listOf(0, 5, 10, 15, 20, 30, 45, 60, 90, 120)
            val sleepLabels = sleepOptions.map { if (it == 0) "关闭" else "$it 分钟" }
            val sleepNote = bodyText("", 12f, Color.parseColor("#8E8E93"))
            fun refreshSleepNote() {
                sleepNote.text = if (Player.sleepMinutes > 0 && Player.sleepEndText.isNotEmpty())
                    "已设定：${Player.sleepEndText} 淡出暂停播放。改选时长重新计时，选「关闭」取消。"
                else "选时长后开始计时，到点淡出暂停播放（睡眠定时器）。只在本次打开 App 期间有效，重启后自动关闭。"
            }
            cardRow(playCard, pickerRow("定时关闭",
                if (Player.sleepMinutes == 0) "关闭" else "${Player.sleepMinutes} 分钟",
                sleepLabels) {
                Player.sleepMinutes = sleepOptions[it]
                Player.applySleepTimer()
                refreshSleepNote()
            })
            refreshSleepNote()
            sleepNote.setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 8f),
                dp(this@MainActivity, 16f), dp(this@MainActivity, 8f))
            cardRow(playCard, sleepNote)

            // 自定义背景
            content.addView(sectionLabel("自定义背景"))
            val bgCard = groupedCard()
            content.addView(bgCard)
            val bgStatus = TextView(this).apply {
                textSize = 17f; setTextColor(Color.parseColor("#8E8E93"))
            }
            fun refreshBgStatus() {
                bgStatus.text = when (Player.bgMode) {
                    "image" -> "自定义图片"
                    "video" -> "自定义视频"
                    else -> "默认（封面取色）"
                }
            }
            refreshBgStatus()
            val bgStatusRow = formRow()
            bgStatusRow.addView(TextView(this).apply {
                text = "当前背景"; textSize = 17f; setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            bgStatusRow.addView(bgStatus)
            cardRow(bgCard, bgStatusRow, separator = false)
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
                cardRow(bgCard, preview)
                fun applyPreview() {
                    preview.applyAdjustments(unit)
                    bgView.applyAdjustments(1f)
                }
                cardRow(bgCard, sliderRow("模糊", 0f, 60f, Player.bgBlur,
                    { "${it.toInt()}" }) { Player.bgBlur = it; applyPreview() })
                cardRow(bgCard, sliderRow("亮度", -100f, 100f, Player.bgBrightness * 100,
                    { "${it.toInt()}" }) { Player.bgBrightness = it / 100f; applyPreview() })
                cardRow(bgCard, sliderRow("缩放", 0.5f, 4f, Player.bgScale,
                    { "%.2fx".format(it) }) { Player.bgScale = it; applyPreview() })
                cardRow(bgCard, sliderRow("左右位置", -400f, 400f, Player.bgOffsetX,
                    { "${it.toInt()}" }) { Player.bgOffsetX = it; applyPreview() })
                cardRow(bgCard, sliderRow("上下位置", -600f, 600f, Player.bgOffsetY,
                    { "${it.toInt()}" }) { Player.bgOffsetY = it; applyPreview() })
                cardRow(bgCard, TextView(this).apply {
                    text = "重置调节"
                    textSize = 17f
                    setTextColor(Color.parseColor("#0A84FF"))
                    setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                        dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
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
            cardRow(bgCard, TextView(this).apply {
                text = "从相册选择图片"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
                setOnClickListener {
                    haptic(it)
                    pendingBgKind = "image"
                    bgPickerLauncher("image/*")
                }
            })
            cardRow(bgCard, TextView(this).apply {
                text = "从相册选择视频"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
                setOnClickListener {
                    haptic(it)
                    pendingBgKind = "video"
                    bgPickerLauncher("video/*")
                }
            })
            cardRow(bgCard, TextView(this).apply {
                text = "恢复默认背景（封面取色）"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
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
            cardRow(bgCard, captionRow(
                "选图片或视频铺满主页背景，视频静音循环播放。模糊/亮度/缩放/位置滑杆实时预览，调节会保存，重启保留；换新背景时缩放和位置自动重置，模糊和亮度保留。恢复默认后回到随封面变色的背景。"))

            // 歌曲缓存
            content.addView(sectionLabel("歌曲缓存"))
            val cacheCard = groupedCard()
            content.addView(cacheCard)
            cardRow(cacheCard, switchRow("缓存播放过的歌曲", SongCache.enabled) {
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
            cardRow(cacheCard, pickerRow("缓存上限", limitCurrent, limitLabels) {
                SongCache.limitMB = SongCache.limitOptions[it]
            })
            val cacheStats = TextView(this).apply {
                textSize = 17f; setTextColor(Color.parseColor("#8E8E93"))
            }
            fun refreshCacheStats() {
                val (count, _) = SongCache.stats()
                cacheStats.text = "$count 首 · ${SongCache.sizeText()}"
            }
            refreshCacheStats()
            val cacheRow = formRow()
            cacheRow.addView(TextView(this).apply {
                text = "已缓存"; textSize = 17f; setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            cacheRow.addView(cacheStats)
            cardRow(cacheCard, cacheRow)
            cardRow(cacheCard, TextView(this).apply {
                text = "清理缓存"
                textSize = 17f
                setTextColor(Color.parseColor("#FF453A"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
                setOnClickListener {
                    haptic(it)
                    SongCache.clear()
                    refreshCacheStats()
                    cacheStats.popScale(1.16f, 320L)
                }
            })
            cardRow(cacheCard, captionRow(
                "下次播同一首直接走本地缓存，不用重新解析。超过上限自动删最久没播的。关掉后不读不写缓存，已缓存文件保留，清理后删除。"))

            // 关于
            content.addView(sectionLabel("关于"))
            val aboutCard = groupedCard()
            content.addView(aboutCard)
            fun aboutRow(label: String, value: String): View {
                val row = formRow()
                row.addView(TextView(this).apply {
                    text = label; textSize = 17f; setTextColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                row.addView(TextView(this).apply {
                    text = value; textSize = 17f
                    setTextColor(Color.parseColor("#8E8E93"))
                })
                return row
            }
            cardRow(aboutCard, aboutRow("开发者", "Scc-ccc"), separator = false)
            val versionName = try {
                packageManager.getPackageInfo(packageName, 0).versionName
            } catch (e: Exception) { "0.3.8" }
            cardRow(aboutCard, aboutRow("版本", "v$versionName"))
        }
    }

    private fun showEditSource(entry: String, onDone: () -> Unit) {
        val parts = entry.split("|")
        showPage("修改音源") { content ->
            content.addView(sectionLabel("音源"))
            val editCard = groupedCard()
            content.addView(editCard)
            val nameInput = EditText(this).apply {
                setText(parts.firstOrNull() ?: "")
                hint = "名称"
                textSize = 17f
                setHintTextColor(Color.parseColor("#8E8E93"))
                setTextColor(Color.WHITE)
                background = null
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
            }
            cardRow(editCard, nameInput, separator = false)
            val linkInput = EditText(this).apply {
                setText(if (parts.size > 1) parts[1] else "")
                hint = "链接（.js 脚本地址）"
                textSize = 17f
                setHintTextColor(Color.parseColor("#8E8E93"))
                setTextColor(Color.WHITE)
                background = null
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
            }
            cardRow(editCard, linkInput)
            var enabled = parts.size < 4 || parts[3] != "0"
            cardRow(editCard, switchRow("启用", enabled) { enabled = it })
            val msg = captionRow("")
            cardRow(editCard, msg)
            val actionCard = groupedCard()
            actionCard.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(this@MainActivity, 26f)
            }
            content.addView(actionCard)
            cardRow(actionCard, TextView(this).apply {
                text = "保存并重新导入"
                textSize = 17f
                setTextColor(Color.parseColor("#0A84FF"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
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
            cardRow(actionCard, TextView(this).apply {
                text = "删除这个音源"
                textSize = 17f
                setTextColor(Color.parseColor("#FF453A"))
                setPadding(dp(this@MainActivity, 16f), dp(this@MainActivity, 12f),
                    dp(this@MainActivity, 16f), dp(this@MainActivity, 12f))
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
