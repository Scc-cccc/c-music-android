package com.az.cmusic.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaPlayer
import android.os.SystemClock
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

fun hexColor(s: String): Int = try {
    Color.parseColor("#" + s.removePrefix("#"))
} catch (e: Exception) { Color.DKGRAY }

fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density).toInt()

// 黑胶：深色径向渐变盘面 + 纹路 + 分隔带 + 斜向光泽 + 中心封面 + 金属唱臂，播放旋转
class VinylView(ctx: Context) : View(ctx) {
    var cover: Bitmap? = null
    var colors: List<String> = listOf("312E81", "7C3AED", "0EA5E9")
    var rotationDeg = 0f
    var scaleFactor = 1f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val topSpace = 38f * density
        val discD = min(width.toFloat(), height - topSpace)
        val cx = width / 2f
        val cy = topSpace + discD / 2f
        val r = discD / 2f * scaleFactor
        if (r <= 0) return
        // 封面色环境阴影
        paint.shader = RadialGradient(cx, cy, r * 1.18f,
            intArrayOf(hexColor(colors.firstOrNull() ?: "312E81") and 0x66FFFFFF.toInt()
                or 0x66000000, Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r * 1.18f, paint)
        paint.shader = null
        canvas.save()
        canvas.rotate(rotationDeg, cx, cy)
        // 盘面
        paint.shader = RadialGradient(cx - r * 0.3f, cy - r * 0.3f, r * 1.6f,
            intArrayOf(Color.parseColor("#2A2A2E"), Color.parseColor("#0A0A0C"),
                Color.parseColor("#1C1C20")),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null
        // 纹路 30 圈 + 分隔亮带（同 iOS）
        paint.style = Paint.Style.STROKE
        for (i in 0 until 30) {
            val rr = r * (0.96f - i * 0.017f)
            paint.color = if (i % 5 == 0) 0x1AFFFFFF else 0x0CFFFFFF
            paint.strokeWidth = 0.7f * resources.displayMetrics.density
            canvas.drawCircle(cx, cy, rr, paint)
        }
        for (fr in listOf(0.88f, 0.74f, 0.62f)) {
            paint.color = 0x21FFFFFF
            paint.strokeWidth = 2.2f * resources.displayMetrics.density
            canvas.drawCircle(cx, cy, r * fr, paint)
        }
        paint.style = Paint.Style.FILL
        // 对角光泽扇形
        canvas.save()
        val clip = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        canvas.clipPath(clip)
        paint.shader = android.graphics.SweepGradient(cx, cy,
            intArrayOf(0x00000000, 0x33FFFFFF, 0x00000000, 0x00000000,
                0x21FFFFFF, 0x00000000, 0x00000000), null)
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null
        canvas.restore()
        // 边缘高光
        paint.style = Paint.Style.STROKE
        paint.color = 0x59FFFFFF
        paint.strokeWidth = 1.6f * resources.displayMetrics.density
        canvas.drawCircle(cx, cy, r - paint.strokeWidth / 2, paint)
        paint.style = Paint.Style.FILL
        // 中心封面（直径 42%）
        val cr = r * 0.42f
        val bmp = cover
        if (bmp != null) {
            canvas.save()
            val cclip = Path().apply { addCircle(cx, cy, cr, Path.Direction.CW) }
            canvas.clipPath(cclip)
            val side = min(bmp.width, bmp.height)
            val src = android.graphics.Rect(
                (bmp.width - side) / 2, (bmp.height - side) / 2,
                (bmp.width + side) / 2, (bmp.height + side) / 2)
            canvas.drawBitmap(bmp, src, RectF(cx - cr, cy - cr, cx + cr, cy + cr), paint)
            canvas.restore()
        } else {
            paint.shader = LinearGradient(cx - cr, cy - cr, cx + cr, cy + cr,
                colors.map { hexColor(it) }.toIntArray(), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, cr, paint)
            paint.shader = null
        }
        // 金属环 + 中心孔
        paint.style = Paint.Style.STROKE
        paint.color = 0x99C0C0C8.toInt()
        paint.strokeWidth = 3f
        canvas.drawCircle(cx, cy, cr, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#B8B8BE")
        canvas.drawCircle(cx, cy, 6.5f * resources.displayMetrics.density, paint)
        canvas.restore()
        // 唱臂（同 iOS：右上臂座 30，杆长 0.40d，播放转 26°/暂停 10°）
        val d = resources.displayMetrics.density
        val pivotX = cx + r - 9f * d
        val pivotY = cy - r - 0.13f * 2 * r + 15f * d
        val ang = if (scaleFactor > 0.92f) 26.0 else 10.0
        val rad = Math.toRadians(ang)
        val armLen = 2 * r * 0.40f
        val endX = pivotX - (sin(rad) * armLen).toFloat()
        val endY = pivotY + (cos(rad) * armLen).toFloat()
        paint.color = 0xFFA8A8AE.toInt()
        paint.strokeWidth = 5f * d
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(pivotX, pivotY, endX, endY, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xFF3A3A40.toInt()
        canvas.save(); canvas.rotate(ang.toFloat(), endX, endY)
        canvas.drawRoundRect(RectF(endX - 6.5f * d, endY - 2f * d,
            endX + 6.5f * d, endY + 20f * d), 3f * d, 3f * d, paint)
        canvas.restore()
        paint.shader = RadialGradient(pivotX - 6f * d, pivotY - 6f * d, 20f * d,
            intArrayOf(Color.parseColor("#F2F2F5"), Color.parseColor("#808088"),
                Color.parseColor("#404046")), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(pivotX, pivotY, 15f * d, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.color = 0x80FFFFFF.toInt()
        paint.strokeWidth = 1f * d
        canvas.drawCircle(pivotX, pivotY, 15f * d, paint)
        paint.style = Paint.Style.FILL
    }
}

// 波浪进度：56 根圆角条，点按/拖动跳转；播放时条高随实时音频电平
// （Player 的 Visualizer RMS，同 iOS）起伏，暂停落回固定波形停住
class WaveProgressView(ctx: Context) : View(ctx) {
    var progress = 0.0
    var seedKey = ""
    var playing = false
    var onSeek: ((Double) -> Unit)? = null
    var onScrub: ((Double?) -> Unit)? = null
    var onScrubTick: (() -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var scrubbing = false
    private var lastScrubBar = -1
    private var amp = 0f
    private var phase = 0.0
    private var lastFrameMs = 0L

    private fun barHeights(): List<Float> {
        var seed = 1469598103934665603L // 同 iOS FNV 种子
        for (byte in seedKey.toByteArray(Charsets.UTF_8)) {
            seed = seed xor (byte.toLong() and 0xFF)
            seed *= 1099511628211L
        }
        val raw = (0 until 56).map { i ->
            var h = seed xor ((i + 1).toLong() * -7046029254386353131L)
            h = h xor (h ushr 33); h *= -49064778989728563L; h = h xor (h ushr 33)
            ((h % 1000) + 1000) % 1000 / 1000f
        }
        return raw.mapIndexed { i, v ->
            val prev = if (i > 0) raw[i - 1] else v
            val next = if (i < raw.size - 1) raw[i + 1] else v
            6f + (prev + v * 2 + next) / 4f * 26f
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val bars = barHeights()
        val spacing = 3f * d
        val barW = maxOf(2f * d, (width - spacing * (bars.size - 1)) / bars.size)
        val cy = height / 2f
        // 电平新鲜用真实电平；Visualizer 挂不上/没权限时小幅呼吸兜底（非真实节奏）；
        // 暂停振幅归零，条高落回固定波形。amp 平滑过渡，暂停是缓落不是硬停
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastFrameMs > 0) minOf((now - lastFrameMs) / 1000.0, 0.1) else 0.016
        lastFrameMs = now
        val fresh = now - Player.audioLevelAt < 600
        val target = if (playing) (if (fresh) Player.audioLevel else 0.25f) else 0f
        amp += (target - amp) * minOf(1.0, dt * 14).toFloat()
        if (playing) phase += dt * 7
        bars.forEachIndexed { i, hDp ->
            val frac = i.toFloat() / (bars.size - 1)
            paint.color = if (frac <= progress) 0xF2FFFFFF.toInt() else 0x47FFFFFF
            val wave = 1f + amp * (0.35f + 0.55f * sin(phase + i * 0.6).toFloat())
            var h = (hDp * wave).coerceIn(3f, 36f) * d
            if (scrubbing && abs(frac - progress) < 0.02) h += 6f * d
            val x = i * (barW + spacing)
            canvas.drawRoundRect(RectF(x, cy - h / 2, x + barW, cy + h / 2),
                barW / 2, barW / 2, paint)
        }
        if (playing || amp > 0.01f) postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                scrubbing = true
                val p = (event.x / width).coerceIn(0f, 1f).toDouble()
                progress = p
                // 拖过每一根条给一下刻度触感（Slider 微交互）
                val bar = (p * 55).toInt()
                if (bar != lastScrubBar) {
                    lastScrubBar = bar
                    onScrubTick?.invoke()
                }
                onScrub?.invoke(p)
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                scrubbing = false
                lastScrubBar = -1
                val p = (event.x / width).coerceIn(0f, 1f).toDouble()
                onScrub?.invoke(null)
                if (event.action == MotionEvent.ACTION_UP) onSeek?.invoke(p)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

// 自定义背景：图片/视频铺满 + 模糊/亮度/缩放/位置 + 暗色渐变罩，钉死尺寸不撑布局
class BackgroundView(ctx: Context) : FrameLayout(ctx) {
    private val imageView = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private var surfaceView: SurfaceView? = null
    private var videoPlayer: MediaPlayer? = null
    private var currentVideoPath = ""
    private val shade = View(ctx)
    private val mesh = MeshView(ctx)

    init {
        clipChildren = true
        clipToPadding = true
        addView(mesh, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        shade.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x4D000000, 0x2E000000, 0x6B000000))
        addView(shade, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun showDefault(colors: List<String>) {
        stopVideo()
        shade.visibility = GONE
        imageView.setImageBitmap(null)
        background = null
        mesh.colors = if (colors.isEmpty()) listOf("312E81", "7C3AED", "0EA5E9") else colors
        mesh.visibility = VISIBLE
        mesh.invalidate()
        imageView.visibility = GONE
        applyAdjustments(unit = 1f)
    }

    fun showImage(bmp: Bitmap, unit: Float = 1f) {
        stopVideo()
        shade.visibility = VISIBLE
        mesh.visibility = GONE
        background = null
        setBackgroundColor(Color.BLACK)
        imageView.visibility = VISIBLE
        imageView.setImageBitmap(bmp)
        applyAdjustments(unit)
    }

    fun showVideo(path: String, unit: Float = 1f) {
        shade.visibility = VISIBLE
        mesh.visibility = GONE
        background = null
        setBackgroundColor(Color.BLACK)
        imageView.visibility = GONE
        if (surfaceView == null) {
            val sv = SurfaceView(context)
            surfaceView = sv
            addView(sv, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    startVideo(path, holder)
                }
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
                override fun surfaceDestroyed(holder: SurfaceHolder) { stopVideo() }
            })
        } else {
            surfaceView?.visibility = VISIBLE
            if (currentVideoPath != path) {
                stopVideo()
                surfaceView?.holder?.let { startVideo(path, it) }
            } else {
                try { videoPlayer?.start() } catch (e: Exception) { }
            }
        }
        applyAdjustments(unit)
    }

    private fun startVideo(path: String, holder: SurfaceHolder) {
        try {
            stopVideo()
            currentVideoPath = path
            videoPlayer = MediaPlayer().apply {
                setDataSource(path)
                setSurface(holder.surface)
                isLooping = true
                setVolume(0f, 0f)
                setOnPreparedListener { it.start() }
                prepareAsync()
            }
        } catch (e: Exception) { }
    }

    fun pauseVideo() { try { videoPlayer?.pause() } catch (e: Exception) { } }
    fun resumeVideo() { try { videoPlayer?.start() } catch (e: Exception) { } }

    private fun stopVideo() {
        try { videoPlayer?.stop() } catch (e: Exception) { }
        videoPlayer?.release()
        videoPlayer = null
        currentVideoPath = ""
        surfaceView?.visibility = GONE
    }

    // unit：预览时按 预览宽/屏宽 等比缩小偏移与模糊
    fun applyAdjustments(unit: Float) {
        val scale = Player.bgScale * (1 + Player.bgBlur / 160f)
        val tx = Player.bgOffsetX * unit * resources.displayMetrics.density
        val ty = Player.bgOffsetY * unit * resources.displayMetrics.density
        for (v in listOf<View?>(imageView, surfaceView)) {
            v ?: continue
            v.scaleX = scale
            v.scaleY = scale
            v.translationX = tx
            v.translationY = ty
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                val blur = Player.bgBlur * unit
                v.setRenderEffect(
                    if (blur > 0.5f) android.graphics.RenderEffect.createBlurEffect(
                        blur, blur, Shader.TileMode.CLAMP) else null)
            }
            // 亮度：正提亮用 alpha 白罩近似，负变暗加黑罩（shade 透明度随之）
            v.alpha = 1f
        }
        val bright = Player.bgBrightness
        shade.alpha = when {
            bright < 0 -> (1f + (-bright) * 0.9f).coerceAtMost(1f)
            else -> (1f - bright * 0.8f).coerceAtLeast(0.15f)
        }
        if (bright < 0) setBackgroundColor(Color.BLACK)
    }
}

// 矢量图标（Canvas 绘制，不用 emoji 字符，防系统字体渲染成彩色 emoji / 变形）
// 微交互：play/pause 形变（三角 <-> 双竖条多边形插值）、爱心弹跳 + 红闪
class IconView(ctx: Context, var icon: String, var tint: Int = Color.WHITE) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // 0 = play 三角，1 = pause 双竖条；null 时按 icon 名静态绘制
    var morphT: Float? = null
    private var morphAnimator: android.animation.ValueAnimator? = null
    // 爱心弹跳缩放与点赞红闪（1 -> 0），只影响 heart/heartFill 绘制
    private var heartScale = 1f
    private var heartFlash = 0f
    private var heartAnimator: android.animation.ValueAnimator? = null

    /** 设置播放/暂停并形变过去（animate=false 时直接落位，如首次刷新）。 */
    fun setPlayPause(pause: Boolean, animate: Boolean = true) {
        icon = when (icon) {
            "play", "pause" -> if (pause) "pause" else "play"
            else -> if (pause) "pauseCircle" else "playCircle"
        }
        val target = if (pause) 1f else 0f
        val from = morphT ?: if (pause) 0f else 1f
        morphAnimator?.cancel()
        if (!animate || from == target) {
            morphT = target
            invalidate()
            return
        }
        morphAnimator = android.animation.ValueAnimator.ofFloat(from, target).apply {
            duration = 300L
            interpolator = android.view.animation.OvershootInterpolator(1.1f)
            addUpdateListener {
                morphT = (it.animatedValue as Float).coerceIn(-0.08f, 1.08f)
                invalidate()
            }
            start()
        }
    }

    /** 点赞/收藏：心形弹跳，点亮时带一闪粉红再落回原 tint。 */
    fun animateHeart(filled: Boolean) {
        icon = if (filled) "heartFill" else "heart"
        heartAnimator?.cancel()
        heartFlash = if (filled) 1f else 0f
        val peak = if (filled) 1.38f else 0.8f
        heartAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                // 前 35% 涨到 peak，后段带过冲落回 1
                heartScale = if (t < 0.35f) {
                    1f + (peak - 1f) * (t / 0.35f)
                } else {
                    val u = (t - 0.35f) / 0.65f
                    peak + (1f - peak) * u + kotlin.math.sin(u * Math.PI).toFloat() *
                        (if (filled) -0.07f else 0.05f) * (1f - u)
                }
                heartFlash = if (filled) (1f - t) else 0f
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    heartScale = 1f
                    heartFlash = 0f
                    invalidate()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        morphAnimator?.cancel()
        heartAnimator?.cancel()
        super.onDetachedFromWindow()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
        if (s <= 0) return
        val cx = width / 2f; val cy = height / 2f
        fun x(f: Float) = cx + (f - 0.5f) * s
        fun y(f: Float) = cy + (f - 0.5f) * s
        paint.color = tint
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        fun tri(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            canvas.drawPath(Path().apply {
                moveTo(x(x1), y(y1)); lineTo(x(x2), y(y2)); lineTo(x(x3), y(y3)); close()
            }, paint)
        }
        fun bar(fx: Float, fy: Float, fw: Float, fh: Float) {
            canvas.drawRoundRect(RectF(x(fx), y(fy), x(fx + fw), y(fy + fh)),
                s * 0.03f, s * 0.03f, paint)
        }
        fun stroke(w: Float) { paint.style = Paint.Style.STROKE; paint.strokeWidth = s * w }
        // play <-> pause 形变：左右两块四边形顶点逐个插值
        fun morphGlyph(t: Float, playL: FloatArray, pauseL: FloatArray,
                       playR: FloatArray, pauseR: FloatArray) {
            for ((play, pause) in listOf(playL to pauseL, playR to pauseR)) {
                val p = Path()
                for (i in 0 until 4) {
                    val fx = play[i * 2] + (pause[i * 2] - play[i * 2]) * t
                    val fy = play[i * 2 + 1] + (pause[i * 2 + 1] - play[i * 2 + 1]) * t
                    if (i == 0) p.moveTo(x(fx), y(fy)) else p.lineTo(x(fx), y(fy))
                }
                p.close()
                canvas.drawPath(p, paint)
            }
        }
        when (icon) {
            "play", "pause" -> {
                val t = morphT
                if (t == null) {
                    if (icon == "play") tri(0.36f, 0.28f, 0.36f, 0.72f, 0.74f, 0.5f)
                    else { bar(0.33f, 0.28f, 0.12f, 0.44f); bar(0.55f, 0.28f, 0.12f, 0.44f) }
                } else morphGlyph(t,
                    floatArrayOf(0.36f, 0.28f, 0.55f, 0.39f, 0.55f, 0.61f, 0.36f, 0.72f),
                    floatArrayOf(0.33f, 0.28f, 0.45f, 0.28f, 0.45f, 0.72f, 0.33f, 0.72f),
                    floatArrayOf(0.55f, 0.39f, 0.74f, 0.5f, 0.74f, 0.5f, 0.55f, 0.61f),
                    floatArrayOf(0.55f, 0.28f, 0.67f, 0.28f, 0.67f, 0.72f, 0.55f, 0.72f))
            }
            "prev" -> { bar(0.22f, 0.28f, 0.09f, 0.44f); tri(0.78f, 0.28f, 0.78f, 0.72f, 0.38f, 0.5f) }
            "next" -> { bar(0.69f, 0.28f, 0.09f, 0.44f); tri(0.22f, 0.28f, 0.22f, 0.72f, 0.62f, 0.5f) }
            "playCircle", "pauseCircle" -> {
                canvas.drawCircle(cx, cy, s * 0.48f, paint)
                paint.color = Color.parseColor("#1C1C20")
                val t = morphT
                if (t == null) {
                    if (icon == "playCircle") tri(0.42f, 0.34f, 0.42f, 0.66f, 0.68f, 0.5f)
                    else { bar(0.38f, 0.35f, 0.09f, 0.3f); bar(0.53f, 0.35f, 0.09f, 0.3f) }
                } else morphGlyph(t,
                    floatArrayOf(0.42f, 0.34f, 0.55f, 0.42f, 0.55f, 0.58f, 0.42f, 0.66f),
                    floatArrayOf(0.38f, 0.35f, 0.47f, 0.35f, 0.47f, 0.65f, 0.38f, 0.65f),
                    floatArrayOf(0.55f, 0.42f, 0.68f, 0.5f, 0.68f, 0.5f, 0.55f, 0.58f),
                    floatArrayOf(0.53f, 0.35f, 0.62f, 0.35f, 0.62f, 0.65f, 0.53f, 0.65f))
            }
            "heart", "heartFill" -> {
                val p = Path().apply {
                    moveTo(x(0.5f), y(0.82f))
                    cubicTo(x(0.16f), y(0.58f), x(0.2f), y(0.24f), x(0.38f), y(0.24f))
                    cubicTo(x(0.46f), y(0.24f), x(0.5f), y(0.3f), x(0.5f), y(0.36f))
                    cubicTo(x(0.5f), y(0.3f), x(0.54f), y(0.24f), x(0.62f), y(0.24f))
                    cubicTo(x(0.8f), y(0.24f), x(0.84f), y(0.58f), x(0.5f), y(0.82f))
                    close()
                }
                if (icon == "heart") stroke(0.07f)
                if (heartFlash > 0f) {
                    // 点亮瞬间粉红闪一下再落回 tint
                    val pink = Color.parseColor("#FF2D55")
                    fun mix(a: Int, b: Int) =
                        (a + (b - a) * heartFlash).toInt().coerceIn(0, 255)
                    paint.color = Color.argb(255,
                        mix(Color.red(tint), Color.red(pink)),
                        mix(Color.green(tint), Color.green(pink)),
                        mix(Color.blue(tint), Color.blue(pink)))
                }
                canvas.save()
                canvas.scale(heartScale, heartScale, cx, cy)
                canvas.drawPath(p, paint)
                canvas.restore()
            }
            "queue" -> { bar(0.24f, 0.3f, 0.52f, 0.07f); bar(0.24f, 0.465f, 0.52f, 0.07f); bar(0.24f, 0.63f, 0.52f, 0.07f) }
            "person" -> {
                canvas.drawCircle(cx, y(0.36f), s * 0.15f, paint)
                canvas.drawPath(Path().apply {
                    moveTo(x(0.24f), y(0.8f))
                    cubicTo(x(0.26f), y(0.58f), x(0.38f), y(0.54f), x(0.5f), y(0.54f))
                    cubicTo(x(0.62f), y(0.54f), x(0.74f), y(0.58f), x(0.76f), y(0.8f))
                    close()
                }, paint)
            }
            "search" -> {
                stroke(0.08f)
                canvas.drawCircle(x(0.44f), y(0.44f), s * 0.2f, paint)
                canvas.drawLine(x(0.59f), y(0.59f), x(0.78f), y(0.78f), paint)
            }
            "disc" -> {
                stroke(0.06f)
                canvas.drawCircle(cx, cy, s * 0.32f, paint)
                canvas.drawCircle(cx, cy, s * 0.13f, paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy, s * 0.045f, paint)
            }
            "gear" -> {
                stroke(0.09f)
                canvas.drawCircle(cx, cy, s * 0.17f, paint)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    canvas.drawLine(
                        cx + (cos(a) * s * 0.24f).toFloat(), cy + (sin(a) * s * 0.24f).toFloat(),
                        cx + (cos(a) * s * 0.34f).toFloat(), cy + (sin(a) * s * 0.34f).toFloat(), paint)
                }
            }
            "note" -> {
                stroke(0.08f)
                canvas.drawLine(x(0.62f), y(0.22f), x(0.62f), y(0.66f), paint)
                canvas.drawLine(x(0.62f), y(0.22f), x(0.8f), y(0.3f), paint)
                paint.style = Paint.Style.FILL
                canvas.save(); canvas.rotate(-18f, x(0.5f), y(0.7f))
                canvas.drawOval(RectF(x(0.36f), y(0.62f), x(0.64f), y(0.78f)), paint)
                canvas.restore()
            }
            "repeat", "repeat1" -> {
                stroke(0.08f)
                canvas.drawArc(RectF(x(0.24f), y(0.3f), x(0.76f), y(0.7f)), 200f, 300f, false, paint)
                paint.style = Paint.Style.FILL
                tri(0.66f, 0.16f, 0.84f, 0.34f, 0.6f, 0.4f)
                if (icon == "repeat1") {
                    paint.textSize = s * 0.34f
                    paint.textAlign = Paint.Align.CENTER
                    paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
                    canvas.drawText("1", cx, y(0.62f), paint)
                }
            }
            "shuffle" -> {
                stroke(0.08f)
                canvas.drawPath(Path().apply {
                    moveTo(x(0.2f), y(0.32f)); cubicTo(x(0.45f), y(0.32f), x(0.55f), y(0.68f), x(0.72f), y(0.68f))
                }, paint)
                canvas.drawPath(Path().apply {
                    moveTo(x(0.2f), y(0.68f)); cubicTo(x(0.45f), y(0.68f), x(0.55f), y(0.32f), x(0.72f), y(0.32f))
                }, paint)
                paint.style = Paint.Style.FILL
                tri(0.68f, 0.2f, 0.86f, 0.32f, 0.68f, 0.44f)
                tri(0.68f, 0.56f, 0.86f, 0.68f, 0.68f, 0.8f)
            }
            "flame" -> canvas.drawPath(Path().apply {
                moveTo(x(0.52f), y(0.14f))
                cubicTo(x(0.56f), y(0.34f), x(0.78f), y(0.42f), x(0.78f), y(0.62f))
                cubicTo(x(0.78f), y(0.78f), x(0.66f), y(0.86f), x(0.5f), y(0.86f))
                cubicTo(x(0.34f), y(0.86f), x(0.22f), y(0.76f), x(0.22f), y(0.6f))
                cubicTo(x(0.22f), y(0.46f), x(0.34f), y(0.38f), x(0.4f), y(0.28f))
                cubicTo(x(0.44f), y(0.38f), x(0.48f), y(0.42f), x(0.5f), y(0.44f))
                cubicTo(x(0.48f), y(0.32f), x(0.48f), y(0.22f), x(0.52f), y(0.14f))
                close()
            }, paint)
            "clock" -> {
                stroke(0.07f)
                canvas.drawCircle(cx, cy, s * 0.33f, paint)
                canvas.drawLine(cx, cy, cx, y(0.32f), paint)
                canvas.drawLine(cx, cy, x(0.64f), cy, paint)
            }
            "cloud" -> {
                canvas.drawCircle(x(0.38f), y(0.6f), s * 0.17f, paint)
                canvas.drawCircle(x(0.56f), y(0.48f), s * 0.21f, paint)
                canvas.drawCircle(x(0.68f), y(0.62f), s * 0.14f, paint)
                bar(0.24f, 0.58f, 0.56f, 0.2f)
            }
            "refresh" -> {
                stroke(0.08f)
                canvas.drawArc(RectF(x(0.24f), y(0.24f), x(0.76f), y(0.76f)), -60f, 300f, false, paint)
                paint.style = Paint.Style.FILL
                tri(0.62f, 0.08f, 0.84f, 0.26f, 0.58f, 0.32f)
            }
            "noteList" -> {
                bar(0.18f, 0.3f, 0.34f, 0.07f); bar(0.18f, 0.465f, 0.34f, 0.07f)
                bar(0.18f, 0.63f, 0.34f, 0.07f)
                stroke(0.07f)
                canvas.drawLine(x(0.72f), y(0.26f), x(0.72f), y(0.64f), paint)
                paint.style = Paint.Style.FILL
                canvas.save(); canvas.rotate(-18f, x(0.62f), y(0.68f))
                canvas.drawOval(RectF(x(0.5f), y(0.6f), x(0.74f), y(0.76f)), paint)
                canvas.restore()
                tri(0.72f, 0.26f, 0.88f, 0.34f, 0.72f, 0.42f)
            }
            "clockFill" -> {
                canvas.drawCircle(cx, cy, s * 0.36f, paint)
                paint.color = Color.parseColor("#121212")
                stroke(0.07f)
                canvas.drawLine(cx, cy, cx, y(0.3f), paint)
                canvas.drawLine(cx, cy, x(0.65f), cy, paint)
            }
            "cloudFill" -> {
                canvas.drawCircle(x(0.38f), y(0.6f), s * 0.17f, paint)
                canvas.drawCircle(x(0.56f), y(0.48f), s * 0.21f, paint)
                canvas.drawCircle(x(0.68f), y(0.62f), s * 0.14f, paint)
                bar(0.24f, 0.58f, 0.56f, 0.2f)
            }
            "qCircle" -> {
                canvas.drawCircle(cx, cy, s * 0.38f, paint)
                paint.color = Color.parseColor("#121212")
                paint.textSize = s * 0.52f
                paint.textAlign = Paint.Align.CENTER
                paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
                canvas.drawText("Q", cx, cy + s * 0.19f, paint)
            }
            "dog" -> {
                // 简化狗头：双耳 + 脸 + 鼻
                canvas.drawOval(RectF(x(0.16f), y(0.2f), x(0.36f), y(0.52f)), paint)
                canvas.drawOval(RectF(x(0.64f), y(0.2f), x(0.84f), y(0.52f)), paint)
                canvas.drawOval(RectF(x(0.24f), y(0.26f), x(0.76f), y(0.84f)), paint)
                paint.color = Color.parseColor("#121212")
                canvas.drawCircle(x(0.4f), y(0.5f), s * 0.045f, paint)
                canvas.drawCircle(x(0.6f), y(0.5f), s * 0.045f, paint)
                canvas.drawOval(RectF(x(0.44f), y(0.6f), x(0.56f), y(0.7f)), paint)
            }
            "qrcode" -> {
                stroke(0.07f)
                canvas.drawRect(RectF(x(0.18f), y(0.18f), x(0.44f), y(0.44f)), paint)
                canvas.drawRect(RectF(x(0.56f), y(0.18f), x(0.82f), y(0.44f)), paint)
                canvas.drawRect(RectF(x(0.18f), y(0.56f), x(0.44f), y(0.82f)), paint)
                paint.style = Paint.Style.FILL
                bar(0.26f, 0.26f, 0.1f, 0.1f); bar(0.64f, 0.26f, 0.1f, 0.1f)
                bar(0.26f, 0.64f, 0.1f, 0.1f)
                bar(0.56f, 0.56f, 0.1f, 0.1f); bar(0.72f, 0.72f, 0.1f, 0.1f)
                bar(0.72f, 0.56f, 0.1f, 0.1f); bar(0.56f, 0.72f, 0.1f, 0.1f)
            }
            "close" -> {
                stroke(0.09f)
                canvas.drawLine(x(0.3f), y(0.3f), x(0.7f), y(0.7f), paint)
                canvas.drawLine(x(0.7f), y(0.3f), x(0.3f), y(0.7f), paint)
            }
            else -> canvas.drawCircle(cx, cy, s * 0.12f, paint)
        }
    }
}

// 封面取色 mesh 背景：同 iOS MeshBG——底色 + 几团大模糊色圆
class MeshView(ctx: Context) : View(ctx) {
    var colors: List<String> = listOf("312E81", "7C3AED", "0EA5E9")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f
    private val animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 6000
        repeatMode = android.animation.ValueAnimator.REVERSE
        repeatCount = android.animation.ValueAnimator.INFINITE
        interpolator = android.view.animation.AccelerateDecelerateInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }
    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cols = if (colors.isEmpty()) listOf("312E81", "7C3AED", "0EA5E9") else colors
        canvas.drawColor(hexColor(cols.first()))
        val d = resources.displayMetrics.density
        val drift = (phase - 0.5f) * 90f * d
        val spots = listOf(
            Triple(0.18f, 0.16f, 0), Triple(0.85f, 0.3f, 1),
            Triple(0.25f, 0.72f, 2), Triple(0.8f, 0.88f, 1))
        for ((i, spot) in spots.withIndex()) {
            val (fx, fy, idx) = spot
            val c = hexColor(cols[idx % cols.size])
            val r = 260f * d
            val ox = if (i % 2 == 0) drift else -drift
            val oy = if (i % 2 == 0) -drift * 0.78f else drift * 0.78f
            paint.shader = RadialGradient(width * fx + ox, height * fy + oy, r,
                intArrayOf((c and 0x00FFFFFF) or 0xBF000000.toInt(), c and 0x00FFFFFF),
                null, Shader.TileMode.CLAMP)
            canvas.drawCircle(width * fx + ox, height * fy + oy, r, paint)
        }
        paint.shader = null
    }
}
