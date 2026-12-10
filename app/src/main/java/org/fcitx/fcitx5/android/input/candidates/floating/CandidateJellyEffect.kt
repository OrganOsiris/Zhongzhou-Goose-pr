/*
 * 候选窗口柔性形变。
 *
 * 复用键盘按键柔性反馈（KeyJellyEffect）的阻尼正弦曲线 exp(-4t)·sin(11t)：
 * 1. 展开：候选窗从隐藏到显示时，围绕自身中心做一次 scaleX/scaleY 挤压回弹；
 * 2. 位移：候选窗跟随光标移动时，按移动方向做一次拉伸 + 轻微斜切，
 *    只有横向位移就横向拉伸，只有纵向位移就纵向拉伸，
 *    两个方向同时有位移时只做横向拉伸（纵向分量忽略）。
 * 形变限制在候选窗可用区域内，触摸坐标经逆变换交给候选视图。
 */
package org.fcitx.fcitx5.android.input.candidates.floating

import android.animation.Animator
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** 阻尼正弦曲线：exp(-4t)·sin(11t)·amplitude，端点强制归零避免跳变。 */
private class CandidateJellyCurve(private val amplitude: Float) : android.animation.TimeInterpolator {
    override fun getInterpolation(input: Float): Float {
        if (input <= 0f || input >= 1f) return 0f
        return (exp(-4.0 * input) * sin(11.0 * input) * amplitude).toFloat()
    }
}

/**
 * @param view 承载形变的候选窗 View
 * @param strengthPercent 形变强度百分比（100 = 标准）
 * @param durationMs 回弹时长
 */
class CandidateJellyEffect(
    private val view: View,
    strengthPercent: Int,
    private val durationMs: Long
) : ValueAnimator.AnimatorUpdateListener, Animator.AnimatorListener {

    /** 展开形变进度 */
    private var deformation = 0f
    private var animator: ValueAnimator? = null
    private val amplitude = strengthPercent.coerceIn(10, 200) / 100f * 0.32f
    private val curve = CandidateJellyCurve(amplitude)

    /** 位移动效进度与方向 */
    private var moveDeformation = 0f
    private var moveAnimator: ValueAnimator? = null
    /** 位移向量在 x 轴上的占比，0 = 纯纵向，1 = 纯横向 */
    private var moveShareX = 0.5f
    private var moveDirX = 0f
    private var moveDirY = 0f
    val isDeformed: Boolean get() = deformation.absoluteValue >= 0.001f || moveDeformation.absoluteValue >= 0.001f

    private val viewport = Rect()
    private val projection = RectF()
    private val drawMatrix = Matrix()
    private val gestureMatrix = Matrix()
    private val gestureViewport = Rect()
    private var mapGesture = false

    /** 展开时触发一次回弹。 */
    fun start() {
        moveAnimator?.cancel()
        moveDeformation = 0f
        animator?.cancel()
        deformation = 0f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.coerceIn(150L, 900L)
            interpolator = curve
            addUpdateListener(this@CandidateJellyEffect)
            addListener(this@CandidateJellyEffect)
            start()
        }.also { animator = it }
    }

    /**
     * 窗口位移时按移动方向触发一次果冻。
     *
     * @param dx 本次水平位移（像素，右正左负）
     * @param dy 本次垂直位移（像素，下正上负）
     */
    fun startMove(dx: Float, dy: Float) {
        if (view.width <= 0 || view.height <= 0) return
        val minAxis = view.resources.displayMetrics.density * 1.5f
        val hasX = abs(dx) >= minAxis
        val hasY = abs(dy) >= minAxis
        // 小于 1.5dp 的抖动忽略，避免每帧重启动画
        if (!hasX && !hasY) return
        // x、y 同时有位移时只做横向果冻，纵向分量视为抖动丢弃
        val moveX = if (hasX) dx else 0f
        val moveY = if (hasX) 0f else dy
        val distance = hypot(moveX, moveY)
        val axisSum = abs(moveX) + abs(moveY)
        if (axisSum <= 0f) return
        moveShareX = abs(moveX) / axisSum
        moveDirX = when {
            moveX > 0f -> 1f
            moveX < 0f -> -1f
            else -> 0f
        }
        moveDirY = when {
            moveY > 0f -> 1f
            moveY < 0f -> -1f
            else -> 0f
        }
        // 位移越大形变越明显，但保留 0.35 的下限，让小幅跟随也看得见
        val reference = max(view.width, view.height).toFloat().coerceAtLeast(1f)
        val intensity = (distance / (reference * 0.45f)).coerceIn(0.35f, 1f)
        // 位移时展开动画还没结束的话直接让位，避免两层形变叠在一起
        animator?.cancel()
        deformation = 0f
        moveAnimator?.cancel()
        moveDeformation = 0f
        val moveCurve = CandidateJellyCurve(amplitude * intensity)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (durationMs * 0.8f).toLong().coerceIn(140L, 700L)
            interpolator = moveCurve
            addUpdateListener {
                moveDeformation = it.animatedValue as Float
                view.invalidate()
            }
            addListener(object : Animator.AnimatorListener {
                override fun onAnimationStart(animation: Animator) = Unit
                override fun onAnimationEnd(animation: Animator) {
                    moveDeformation = 0f
                    view.invalidate()
                }

                override fun onAnimationCancel(animation: Animator) {
                    moveDeformation = 0f
                }

                override fun onAnimationRepeat(animation: Animator) = Unit
            })
            start()
        }.also { moveAnimator = it }
    }

    override fun onAnimationUpdate(animation: ValueAnimator) {
        deformation = animation.animatedValue as Float
        view.invalidate()
    }

    private fun prepareTransform(): Boolean {
        if (!isDeformed) return false
        if (!view.getClipBounds(viewport)) viewport.set(0, 0, view.width, view.height)
        if (viewport.isEmpty) return false

        if (moveDeformation.absoluteValue >= 0.001f) {
            val shareY = 1f - moveShareX
            val scaleX = 1f + moveDeformation * 0.55f * (0.9f * moveShareX - 0.45f * shareY)
            val scaleY = 1f + moveDeformation * 0.55f * (0.9f * shareY - 0.45f * moveShareX)
            drawMatrix.setScale(scaleX, scaleY)
            drawMatrix.preSkew(
                -moveDeformation * 0.35f * moveDirX,
                -moveDeformation * 0.35f * moveDirY
            )
        } else {
            drawMatrix.setScale(1f + deformation * 0.5f, max(0.5f, 1f - deformation))
        }
        val halfWidth = viewport.width() * 0.5f
        val halfHeight = viewport.height() * 0.5f
        projection.set(-halfWidth, -halfHeight, halfWidth, halfHeight)
        drawMatrix.mapRect(projection)
        // The popup's input region is fixed during a frame. Fit the painted surface inside it.
        drawMatrix.postScale(
            minOf(1f, viewport.width() / projection.width()),
            minOf(1f, viewport.height() / projection.height()),
        )
        val cx = viewport.exactCenterX()
        val cy = viewport.exactCenterY()
        drawMatrix.preTranslate(-cx, -cy)
        drawMatrix.postTranslate(cx, cy)
        return true
    }

    fun transform(canvas: Canvas, drawAll: (Canvas) -> Unit) {
        if (!prepareTransform()) {
            drawAll(canvas)
            return
        }
        val saved = canvas.save()
        try {
            canvas.clipRect(viewport)
            canvas.concat(drawMatrix)
            canvas.clipRect(viewport)
            drawAll(canvas)
        } finally {
            canvas.restoreToCount(saved)
        }
    }

    fun dispatchTouchEvent(event: MotionEvent, dispatch: (MotionEvent) -> Boolean): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            // Retain the transform at DOWN for the complete gesture, including history and pointers.
            mapGesture = prepareTransform() && drawMatrix.invert(gestureMatrix)
            if (mapGesture) gestureViewport.set(viewport)
        }
        if (!mapGesture) return dispatch(event)
        val mapped = MotionEvent.obtain(event)
        try {
            mapped.transform(gestureMatrix)
            if (action == MotionEvent.ACTION_DOWN &&
                (mapped.x < gestureViewport.left || mapped.x >= gestureViewport.right ||
                    mapped.y < gestureViewport.top || mapped.y >= gestureViewport.bottom)) {
                mapGesture = false
                return false
            }
            return dispatch(mapped)
        } finally {
            mapped.recycle()
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) mapGesture = false
        }
    }

    fun cancel() {
        animator?.cancel()
        animator = null
        deformation = 0f
        moveAnimator?.cancel()
        moveAnimator = null
        moveDeformation = 0f
        mapGesture = false
    }

    override fun onAnimationStart(animation: Animator) = Unit
    override fun onAnimationEnd(animation: Animator) {
        deformation = 0f
        view.invalidate()
    }

    override fun onAnimationCancel(animation: Animator) {
        deformation = 0f
    }

    override fun onAnimationRepeat(animation: Animator) = Unit
}
