package com.az.cmusic.player

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.cos
import kotlin.math.sin

// UI Moments 式微交互（原生实现，不引外部库，与 iOS 对齐）：
// 弹跳 / 扩散粒子 / 旋转 / 摇晃 / 列表错峰入场。只动 transform 与 alpha，
// 不改布局与功能；触感仍由 MainActivity.haptic 负责。

/** 点按弹跳：先涨到 peak 再带过冲落回 1（Like / Favorite / 步进值）。 */
fun View.popScale(peak: Float = 1.18f, durationMs: Long = 340L) {
    animate().cancel()
    alpha = 1f; translationY = 0f
    val sx = PropertyValuesHolder.ofFloat(View.SCALE_X, scaleX, peak, 1f)
    val sy = PropertyValuesHolder.ofFloat(View.SCALE_Y, scaleY, peak, 1f)
    ObjectAnimator.ofPropertyValuesHolder(this, sx, sy).apply {
        duration = durationMs
        interpolator = OvershootInterpolator(2.2f)
        start()
    }
}

/** 小幅下沉再弹回（取消收藏 / 关闭类动作）。 */
fun View.dipScale(low: Float = 0.82f, durationMs: Long = 280L) {
    animate().cancel()
    alpha = 1f; translationY = 0f
    val sx = PropertyValuesHolder.ofFloat(View.SCALE_X, scaleX, low, 1f)
    val sy = PropertyValuesHolder.ofFloat(View.SCALE_Y, scaleY, low, 1f)
    ObjectAnimator.ofPropertyValuesHolder(this, sx, sy).apply {
        duration = durationMs
        interpolator = OvershootInterpolator(2.6f)
        start()
    }
}

/** 方向性轻推后弹回（上一首 / 下一首）。 */
fun View.nudgeX(dxDp: Float) {
    val dx = dxDp * resources.displayMetrics.density
    animate().cancel()
    alpha = 1f; translationY = 0f; scaleX = 1f; scaleY = 1f
    ObjectAnimator.ofFloat(this, View.TRANSLATION_X, translationX, dx, 0f).apply {
        duration = 320L
        interpolator = OvershootInterpolator(2.4f)
        start()
    }
}

/** 旋转一圈（刷新 / 设置齿轮 / 唱片入口）。 */
fun View.spinOnce(degrees: Float = 360f, durationMs: Long = 520L) {
    animate().cancel()
    alpha = 1f; translationY = 0f; scaleX = 1f; scaleY = 1f
    animate().rotationBy(degrees)
        .setDuration(durationMs)
        .setInterpolator(DecelerateInterpolator(1.6f))
        .start()
}

/** Y 轴翻面（循环/随机模式切换）。 */
fun View.flipY() {
    animate().cancel()
    alpha = 1f; translationY = 0f; scaleX = 1f; scaleY = 1f
    ObjectAnimator.ofFloat(this, View.ROTATION_Y, 0f, 90f, 0f).apply {
        duration = 360L
        interpolator = AccelerateDecelerateInterpolator()
        start()
    }
}

/** 左右摇晃（空搜索 / 无效输入提示）。 */
fun View.shakeX() {
    val d = resources.displayMetrics.density
    animate().cancel()
    alpha = 1f; translationY = 0f; scaleX = 1f; scaleY = 1f
    ObjectAnimator.ofFloat(
        this, View.TRANSLATION_X,
        0f, -7f * d, 6f * d, -4f * d, 3f * d, 0f
    ).apply {
        duration = 380L
        interpolator = DecelerateInterpolator()
        start()
    }
}

/** 淡入 + 上移入场（列表行 / 芯片 / 页面内容）。delayMs 做错峰。 */
fun View.fadeSlideIn(delayMs: Long = 0L, dyDp: Float = 14f) {
    val dy = dyDp * resources.displayMetrics.density
    alpha = 0f
    translationY = dy
    animate().cancel()
    animate().alpha(1f).translationY(0f)
        .setStartDelay(delayMs)
        .setDuration(300L)
        .setInterpolator(DecelerateInterpolator(1.8f))
        .start()
}

/** 子项错峰入场：逐个淡入上移，延迟封顶避免长列表等太久。 */
fun staggerChildren(parent: ViewGroup, stepMs: Long = 36L, maxDelayMs: Long = 360L) {
    for (i in 0 until parent.childCount) {
        val child = parent.getChildAt(i)
        if (child.visibility == View.VISIBLE) {
            child.fadeSlideIn(minOf(i * stepMs, maxDelayMs))
        }
    }
}

/** 呼吸脉冲（检测中 / 导入中等等待态），返回 animator 供结束时取消。 */
fun View.pulseAlpha(): ObjectAnimator {
    val anim = ObjectAnimator.ofFloat(this, View.ALPHA, 1f, 0.35f, 1f).apply {
        duration = 900L
        repeatCount = ValueAnimator.INFINITE
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener {
            if (!isAttachedToWindow) cancel()
        }
        start()
    }
    return anim
}

/**
 * 点赞扩散层：中心一圈扩散环 + 一圈粒子向外飞散并淡出。
 * 全屏透明覆盖，播完自动从父容器移除，不拦截触摸。
 */
class BurstView(ctx: Context) : View(ctx) {
    var cx = 0f
    var cy = 0f
    var burstColor: Int = Color.parseColor("#FF2D55")
    var ringOnly = false
    private var t = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var animator: ValueAnimator? = null

    fun play() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                t = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    (parent as? ViewGroup)?.removeView(this@BurstView)
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (t <= 0f) return
        val d = resources.displayMetrics.density
        val fade = 1f - t
        // 扩散环
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (2.6f * (1f - t) + 0.6f) * d
        paint.color = (burstColor and 0x00FFFFFF) or ((fade * 0.75f * 255).toInt() shl 24)
        canvas.drawCircle(cx, cy, (10f + 30f * t) * d, paint)
        if (ringOnly) return
        // 粒子：14 颗圆点 + 交替小圆环，带一点重力下坠
        paint.style = Paint.Style.FILL
        val count = 14
        for (i in 0 until count) {
            val ang = (i.toDouble() / count) * Math.PI * 2 + 0.22
            val dist = (16f + 30f * t) * d
            val px = cx + (cos(ang) * dist).toFloat()
            val py = cy + (sin(ang) * dist).toFloat() + 10f * d * t * t
            val r = (if (i % 2 == 0) 3.2f else 2.1f) * d * (1f - t * 0.55f)
            paint.color = (burstColor and 0x00FFFFFF) or ((fade * 255).toInt() shl 24)
            if (i % 3 == 2) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.6f * d
                canvas.drawCircle(px, py, r + 1.4f * d, paint)
                paint.style = Paint.Style.FILL
            } else {
                canvas.drawCircle(px, py, r, paint)
            }
        }
    }
}
