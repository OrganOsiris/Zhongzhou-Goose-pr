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
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.effect.EffectGroup
import org.fcitx.fcitx5.android.input.effect.EffectJsEngine
import org.fcitx.fcitx5.android.input.effect.EffectStore
import kotlin.math.abs
import kotlin.math.absoluteValue
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sign
import kotlin.math.sin

/** 阻尼正弦曲线：exp(-4t)·sin(11t)·amplitude，端点强制归零避免跳变。 */
private fun jellyPulse(t: Float): Float =
    if (t <= 0f || t >= 1f) 0f else (exp(-4.0 * t) * sin(11.0 * t)).toFloat()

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

    private var moveAnimator: ValueAnimator? = null
    private val moveDuration = (durationMs * 0.8f).toLong().coerceIn(140L, 700L)
    private val movePose = FloatArray(4)
    private val moveFrom = FloatArray(4)
    private val moveTarget = FloatArray(4)
    private var pendingX = 0f
    private var pendingY = 0f
    private var movePending = false
    private var moveStartTime = 0L
    private val hasMoveDeformation get() = movePose.any { abs(it) >= 0.0003f }

    // ---- JS 特效包分支（candidate.show / candidate.move） ----
    private var jsShowDeform = 0f
    private var jsShowAnimator: ValueAnimator? = null
    private var jsShowPkgId: String? = null
    private var jsShowPayload = "{}"
    private var jsShowScaleX = 1f
    private var jsShowScaleY = 1f

    private var jsMoveDeform = 0f
    private var jsMoveAnimator: ValueAnimator? = null
    private var jsMovePkgId: String? = null
    private var jsMovePayload = "{}"
    private var jsMoveScaleX = 1f
    private var jsMoveScaleY = 1f
    private var jsMoveSkewX = 0f
    private var jsMoveSkewY = 0f

    private fun floatOf(obj: JsonObject, key: String): Float? =
        (obj[key] ?: return null)?.jsonPrimitive?.floatOrNull

    private fun resetJsShow() {
        jsShowScaleX = 1f
        jsShowScaleY = 1f
    }

    private fun resetJsMove() {
        jsMoveScaleX = 1f
        jsMoveScaleY = 1f
        jsMoveSkewX = 0f
        jsMoveSkewY = 0f
    }

    val isDeformed: Boolean get() = deformation.absoluteValue >= 0.001f || hasMoveDeformation ||
        jsShowDeform >= 0.001f || jsMoveDeform >= 0.001f ||
        abs(jsShowScaleX - 1f) >= 0.001f || abs(jsShowScaleY - 1f) >= 0.001f ||
        abs(jsMoveScaleX - 1f) >= 0.001f || abs(jsMoveScaleY - 1f) >= 0.001f ||
        abs(jsMoveSkewX) >= 0.0005f || abs(jsMoveSkewY) >= 0.0005f

    private val viewport = Rect()
    private val projection = RectF()
    private val drawMatrix = Matrix()
    private val gestureMatrix = Matrix()
    private val gestureViewport = Rect()
    private var mapGesture = false

    /** 展开时触发一次回弹；有启用的 candidate.show JS 包时由包接管。 */
    fun start() {
        val ctx = view.context
        val jsPkg = EffectStore.packageForEvent(
            ctx, EffectGroup.CANDIDATE, "candidate.show",
            ThemeManager.prefs.candidateEffectRandomEnabled.getValue()
        )
        if (jsPkg != null) {
            startJsShow(ctx, jsPkg.id)
            return
        }
        jsShowAnimator?.cancel()
        jsShowAnimator = null
        jsShowPkgId = null
        jsShowDeform = 0f
        resetJsShow()
        moveAnimator?.cancel()
        animator?.cancel()
        deformation = 0f
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs.coerceIn(150L, 900L)
            interpolator = TimeInterpolator { jellyPulse(it) * amplitude }
            addUpdateListener(this@CandidateJellyEffect)
            addListener(this@CandidateJellyEffect)
            start()
        }.also { animator = it }
    }

    /** JS 包驱动的展开形变：时长与每帧 scale 由 candidate.show 包决定。 */
    private fun startJsShow(ctx: android.content.Context, pkgId: String) {
        val data = EffectJsEngine.payload("width" to view.width, "height" to view.height)
        val plan = EffectJsEngine.plan(ctx, pkgId, "candidate.show", data) ?: run {
            cancel()
            return
        }
        val duration = (floatOf(plan, "durationMs") ?: 420f).toLong().coerceIn(1L, 5000L)
        moveAnimator?.cancel()
        deformation = 0f
        jsMoveAnimator?.cancel()
        jsMoveDeform = 0f
        resetJsMove()
        animator?.cancel()
        jsShowAnimator?.cancel()
        jsShowDeform = 0f
        resetJsShow()
        jsShowPkgId = pkgId
        jsShowPayload = data
        jsShowAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val id = jsShowPkgId ?: return@addUpdateListener
                val result = EffectJsEngine.sample(
                    ctx, id, "candidate.show", anim.animatedFraction.toDouble(), jsShowPayload
                )
                if (result == null) {
                    resetJsShow()
                } else {
                    jsShowScaleX = floatOf(result, "scaleX") ?: 1f
                    jsShowScaleY = floatOf(result, "scaleY") ?: 1f
                }
                jsShowDeform = if (anim.animatedFraction <= 0f || anim.animatedFraction >= 1f) 0f else 1f
                view.invalidate()
            }
            addListener(object : Animator.AnimatorListener {
                override fun onAnimationStart(animation: Animator) = Unit
                override fun onAnimationEnd(animation: Animator) {
                    jsShowAnimator = null
                    jsShowPkgId = null
                    jsShowDeform = 0f
                    resetJsShow()
                    view.invalidate()
                }

                override fun onAnimationCancel(animation: Animator) {
                    jsShowDeform = 0f
                    resetJsShow()
                }

                override fun onAnimationRepeat(animation: Animator) = Unit
            })
            start()
        }
    }

    /**
     * 窗口位移时按移动方向触发一次果冻。
     *
     * @param dx 本次水平位移（像素，右正左负）
     * @param dy 本次垂直位移（像素，下正上负）
     */
    fun startMove(dx: Float, dy: Float) {
        if (view.width <= 0 || view.height <= 0) return
        val ctx = view.context
        val jsPkg = EffectStore.packageForEvent(
            ctx, EffectGroup.CANDIDATE, "candidate.move",
            ThemeManager.prefs.candidateEffectRandomEnabled.getValue()
        )
        if (jsPkg != null) {
            startJsMove(ctx, jsPkg.id, dx, dy)
            return
        }
        jsMoveAnimator?.cancel()
        jsMoveAnimator = null
        jsMovePkgId = null
        jsMoveDeform = 0f
        resetJsMove()
        val minAxis = view.resources.displayMetrics.density * 1.5f
        val hasX = abs(dx) >= minAxis
        val hasY = abs(dy) >= minAxis
        // 小于 1.5dp 的抖动忽略，避免每帧重启动画
        if (!hasX && !hasY) return
        // x、y 同时有位移时只做横向果冻，纵向分量视为抖动丢弃
        val moveX = if (hasX) dx else 0f
        val moveY = if (hasX) 0f else dy
        val reference = max(view.width, view.height) * 0.45f
        val strength = amplitude * ((abs(moveX) + abs(moveY)) / reference).coerceIn(0.35f, 1f)
        pendingX = sign(moveX) * strength
        pendingY = sign(moveY) * strength
        val motion = moveAnimator ?: ValueAnimator.ofFloat(0f, 1f).apply {
            interpolator = LinearInterpolator()
            addUpdateListener(this@CandidateJellyEffect)
            addListener(this@CandidateJellyEffect)
        }.also { moveAnimator = it }
        if (motion.isStarted) {
            // Coalesce positions until the next frame. Extend the clock without restarting it.
            if (!movePending) motion.duration = maxOf(motion.duration, motion.currentPlayTime + moveDuration)
            movePending = true
        } else {
            movePose[SCALE_X] = deformation * 0.5f
            movePose[SCALE_Y] = max(0.5f, 1f - deformation) - 1f
            animator?.cancel()
            retargetMove(0L)
            motion.duration = moveDuration
            motion.start()
        }
    }

    /** JS 包驱动的方向形变：是否出发、时长与每帧 scale/skew 由 candidate.move 包决定。 */
    private fun startJsMove(ctx: android.content.Context, pkgId: String, dx: Float, dy: Float) {
        val data = EffectJsEngine.payload(
            "dx" to dx,
            "dy" to dy,
            "density" to view.resources.displayMetrics.density,
            "width" to view.width,
            "height" to view.height
        )
        val plan = EffectJsEngine.plan(ctx, pkgId, "candidate.move", data) ?: return
        if (plan["start"]?.jsonPrimitive?.booleanOrNull == false) return
        val duration = (floatOf(plan, "durationMs") ?: 340f).toLong().coerceIn(1L, 5000L)
        animator?.cancel()
        deformation = 0f
        jsShowAnimator?.cancel()
        jsShowDeform = 0f
        resetJsShow()
        moveAnimator?.cancel()
        jsMoveAnimator?.cancel()
        jsMoveDeform = 0f
        resetJsMove()
        jsMovePkgId = pkgId
        jsMovePayload = data
        jsMoveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val id = jsMovePkgId ?: return@addUpdateListener
                val result = EffectJsEngine.sample(
                    ctx, id, "candidate.move", anim.animatedFraction.toDouble(), jsMovePayload
                )
                if (result == null) {
                    resetJsMove()
                } else {
                    jsMoveScaleX = floatOf(result, "scaleX") ?: 1f
                    jsMoveScaleY = floatOf(result, "scaleY") ?: 1f
                    jsMoveSkewX = floatOf(result, "skewX") ?: 0f
                    jsMoveSkewY = floatOf(result, "skewY") ?: 0f
                }
                jsMoveDeform = if (anim.animatedFraction <= 0f || anim.animatedFraction >= 1f) 0f else 1f
                view.invalidate()
            }
            addListener(object : Animator.AnimatorListener {
                override fun onAnimationStart(animation: Animator) = Unit
                override fun onAnimationEnd(animation: Animator) {
                    jsMoveAnimator = null
                    jsMovePkgId = null
                    jsMoveDeform = 0f
                    resetJsMove()
                    view.invalidate()
                }

                override fun onAnimationCancel(animation: Animator) {
                    jsMoveDeform = 0f
                    resetJsMove()
                }

                override fun onAnimationRepeat(animation: Animator) = Unit
            })
            start()
        }
    }

    private fun retargetMove(playTime: Long) {
        movePose.copyInto(moveFrom)
        moveTarget[SCALE_X] = 0.55f * (0.9f * abs(pendingX) - 0.45f * abs(pendingY))
        moveTarget[SCALE_Y] = 0.55f * (0.9f * abs(pendingY) - 0.45f * abs(pendingX))
        moveTarget[SKEW_X] = -0.35f * pendingX
        moveTarget[SKEW_Y] = -0.35f * pendingY
        moveStartTime = playTime
        movePending = false
    }

    override fun onAnimationUpdate(animation: ValueAnimator) {
        if (animation === moveAnimator) {
            val time = (animation.animatedFraction.toDouble() * animation.duration).roundToLong()
            val t = ((time - moveStartTime).toFloat() / moveDuration).coerceIn(0f, 1f)
            val pulse = jellyPulse(t)
            for (i in movePose.indices) {
                movePose[i] = (1f - t) * moveFrom[i] + pulse * (moveTarget[i] - moveFrom[i])
            }
            if (movePending) {
                retargetMove(time)
                animation.duration = time + moveDuration
            }
        } else {
            deformation = animation.animatedValue as Float
        }
        view.invalidate()
    }

    private fun prepareTransform(): Boolean {
        if (!isDeformed) return false
        if (!view.getClipBounds(viewport)) viewport.set(0, 0, view.width, view.height)
        if (viewport.isEmpty) return false

        when {
            jsMoveDeform >= 0.001f -> {
                drawMatrix.setScale(jsMoveScaleX, jsMoveScaleY)
                drawMatrix.preSkew(jsMoveSkewX, jsMoveSkewY)
            }
            jsShowDeform >= 0.001f -> drawMatrix.setScale(jsShowScaleX, jsShowScaleY)
            hasMoveDeformation -> {
                drawMatrix.setScale(1f + movePose[SCALE_X], 1f + movePose[SCALE_Y])
                drawMatrix.preSkew(movePose[SKEW_X], movePose[SKEW_Y])
            }
            else -> drawMatrix.setScale(1f + deformation * 0.5f, max(0.5f, 1f - deformation))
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
        jsShowAnimator?.cancel()
        jsShowAnimator = null
        jsShowPkgId = null
        jsShowDeform = 0f
        resetJsShow()
        jsMoveAnimator?.cancel()
        jsMoveAnimator = null
        jsMovePkgId = null
        jsMoveDeform = 0f
        resetJsMove()
        mapGesture = false
    }

    override fun onAnimationStart(animation: Animator) = Unit
    override fun onAnimationEnd(animation: Animator) {
        if (animation === moveAnimator) {
            movePose.fill(0f)
            movePending = false
        } else {
            deformation = 0f
        }
        view.invalidate()
    }

    override fun onAnimationCancel(animation: Animator) = Unit

    override fun onAnimationRepeat(animation: Animator) = Unit

    private companion object {
        const val SCALE_X = 0
        const val SCALE_Y = 1
        const val SKEW_X = 2
        const val SKEW_Y = 3
    }
}
