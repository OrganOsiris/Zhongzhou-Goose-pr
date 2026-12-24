/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.candidates.floating

import kotlin.math.min
import kotlin.math.roundToInt

data class CandidatePoint(val x: Int, val y: Int)

/**
 * 候选窗跟随光标的通用位置过渡。
 *
 * 只保存起止点/起止时间并负责窗口坐标插值；缓动曲线来自外部 JS 特效包传入的
 * [ease] 采样函数（未提供时为线性）。可被新目标随时打断重定向。
 */
class CandidateFrameTransition {
    private var from = CandidatePoint(0, 0)
    private var to = CandidatePoint(0, 0)
    private var startedAt = 0L
    private var durationMs = 0L
    private var ease: ((Float) -> Float)? = null
    var active = false
        private set

    fun start(
        from: CandidatePoint,
        to: CandidatePoint,
        now: Long,
        durationMs: Int,
        ease: ((Float) -> Float)? = null
    ) {
        this.from = from
        this.to = to
        this.startedAt = now
        this.durationMs = durationMs.toLong()
        this.ease = ease
        this.active = (from.x != to.x || from.y != to.y) && durationMs != 0
    }

    /** 按真实经过时间连续采样；结束帧直接落到精确目标，避免取整残差。 */
    fun sample(now: Long): CandidatePoint {
        if (durationMs == 0L) return to
        val elapsed = min(if (now >= startedAt) now - startedAt else 0L, durationMs)
        if (elapsed >= durationMs) {
            active = false
            return to
        }
        val t = (elapsed.toDouble() / durationMs.toDouble()).toFloat()
        val eased = (ease?.invoke(t) ?: t).toDouble()
        fun mix(a: Int, b: Int) = (a + (b - a) * eased).roundToInt()
        return CandidatePoint(mix(from.x, to.x), mix(from.y, to.y))
    }

    fun cancel() {
        active = false
    }

    fun target(): CandidatePoint = to
}
