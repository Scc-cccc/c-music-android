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
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f * 0.96f * scaleFactor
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
        // 纹路
        paint.style = Paint.Style.STROKE
        for (i in 0 until 30) {
            val rr = r * (0.46f + i * 0.017f)
            paint.color = if (i % 10 == 9) 0x33FFFFFF else 0x14FFFFFF
            paint.strokeWidth = if (i % 10 == 9) 2.5f else 1f
            canvas.drawCircle(cx, cy, rr, paint)
        }
        paint.style = Paint.Style.FILL
        // 斜向光泽
        val gloss = Path().apply {
            moveTo(cx - r, cy + r * 0.2f)
            lineTo(cx - r * 0.2f, cy - r)
            lineTo(cx + r * 0.35f, cy - r)
            lineTo(cx - r * 0.45f, cy + r)
            close()
        }
        canvas.save()
        val clip = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        canvas.clipPath(clip)
        paint.color = 0x12FFFFFF
        canvas.drawPath(gloss, paint)
        canvas.restore()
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
            paint.color = Color.WHITE
            paint.textSize = cr * 0.7f
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("♪", cx, cy + cr * 0.25f, paint)
        }
        // 金属环 + 中心孔
        paint.style = Paint.Style.STROKE
        paint.color = 0x99C0C0C8.toInt()
        paint.strokeWidth = 3f
        canvas.drawCircle(cx, cy, cr, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#111113")
        canvas.drawCircle(cx, cy, r * 0.035f, paint)
        canvas.restore()
        // 唱臂（不随盘转）
        val pivotX = cx + r * 0.92f
        val pivotY = cy - r * 0.92f
        val angle = Math.toRadians(38.0)
        val armLen = r * 1.05f
        val endX = pivotX - (sin(angle) * armLen).toFloat()
        val endY = pivotY + (cos(angle) * armLen).toFloat()
        paint.color = 0xFF9A9AA2.toInt()
        paint.strokeWidth = r * 0.028f
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(pivotX, pivotY, endX, endY, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xFF3A3A40.toInt()
        canvas.drawCircle(pivotX, pivotY, r * 0.09f, paint)
        paint.color = 0xFFC0C0C8.toInt()
        canvas.drawCircle(pivotX, pivotY, r * 0.04f, paint)
        paint.color = 0xFF222228.toInt()
        canvas.save()
        canvas.rotate(38f, endX, endY)
        canvas.drawRoundRect(RectF(endX - r * 0.045f, endY - r * 0.02f,
            endX + r * 0.045f, endY + r * 0.11f), r * 0.02f, r * 0.02f, paint)
        canvas.restore()
    }
}

// 波浪进度：56 根圆角条，点按/拖动跳转
class WaveProgressView(ctx: Context) : View(ctx) {
    var progress = 0.0
    var seedKey = ""
    var onSeek: ((Double) -> Unit)? = null
    var onScrub: ((Double?) -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var scrubbing = false

    private fun barHeight(i: Int): Float {
        var h = seedKey.hashCode() * 31 + i * 2654435761L.toInt()
        h = h xor (h ushr 13)
        h *= 0x5bd1e995
        h = h xor (h ushr 15)
        val v = abs(h % 1000) / 1000f
        return 0.25f + v * 0.75f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bars = 56
        val gap = width.toFloat() / bars
        val barW = gap * 0.55f
        val maxH = height * 0.92f
        val cy = height / 2f
        for (i in 0 until bars) {
            val x = gap * i + (gap - barW) / 2
            val frac = i.toFloat() / bars
            val played = frac <= progress
            val bh = maxH * barHeight(i)
            val isCurrent = abs(frac - progress) < 1f / bars
            paint.color = if (played) Color.WHITE else 0x55FFFFFF
            val h = if (isCurrent && scrubbing) bh * 1.15f else bh
            canvas.drawRoundRect(RectF(x, cy - h / 2, x + barW, cy + h / 2),
                barW / 2, barW / 2, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                scrubbing = true
                val p = (event.x / width).coerceIn(0f, 1f).toDouble()
                progress = p
                onScrub?.invoke(p)
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                scrubbing = false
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

    init {
        clipChildren = true
        clipToPadding = true
        addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        shade.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x4D000000, 0x2E000000, 0x6B000000))
        addView(shade, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun showDefault(colors: List<String>) {
        stopVideo()
        imageView.setImageBitmap(null)
        val cols = (if (colors.isEmpty()) listOf("312E81", "7C3AED", "0EA5E9") else colors)
            .map { hexColor(it) }.toIntArray()
        background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR, cols)
        imageView.visibility = GONE
        applyAdjustments(unit = 1f)
    }

    fun showImage(bmp: Bitmap, unit: Float = 1f) {
        stopVideo()
        background = null
        setBackgroundColor(Color.BLACK)
        imageView.visibility = VISIBLE
        imageView.setImageBitmap(bmp)
        applyAdjustments(unit)
    }

    fun showVideo(path: String, unit: Float = 1f) {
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
