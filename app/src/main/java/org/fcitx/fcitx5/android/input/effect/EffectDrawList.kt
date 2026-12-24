/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.effect

import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 通用显示列表执行器：把 JS 返回的绘制指令原样在 Canvas 上执行。
 * 只认识基础图元（path/circle/oval/line/text/image/texturePath）与线性/径向渐变，
 * 不包含任何特效风格逻辑。
 */
object EffectDrawList {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val texturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        .apply { style = Paint.Style.FILL }

    fun draw(canvas: Canvas, frame: JsonObject) {
        val ops = frame["ops"] as? JsonArray ?: return
        val baseSave = canvas.saveCount
        for (el in ops) {
            val op = el as? JsonObject ?: continue
            execute(canvas, op)
        }
        if (canvas.saveCount > baseSave) canvas.restoreToCount(baseSave)
    }

    private fun execute(canvas: Canvas, op: JsonObject) {
        when (op.str("op")) {
            "save" -> canvas.save()
            "restore" -> canvas.restore()
            "translate" -> canvas.translate(op.num("x") ?: 0f, op.num("y") ?: 0f)
            "rotate" -> canvas.rotate(op.num("deg") ?: op.num("angle") ?: 0f)
            "scale" -> canvas.scale(
                op.num("x") ?: op.num("sx") ?: 1f,
                op.num("y") ?: op.num("sy") ?: 1f
            )
            "clipPath" -> {
                val arr = op["ops"] as? JsonArray ?: return
                canvas.clipPath(buildPath(arr))
            }
            "path" -> {
                val arr = op["ops"] as? JsonArray ?: return
                val path = buildPath(arr)
                val fill = op["fill"]
                if (fill != null) {
                    applyPaint(fillPaint, fill, Paint.Style.FILL)
                    canvas.drawPath(path, fillPaint)
                }
                drawStrokeIfPresent(canvas, path, op)
            }
            "circle" -> {
                val cx = op.num("x") ?: op.num("cx") ?: 0f
                val cy = op.num("y") ?: op.num("cy") ?: 0f
                val r = op.num("r") ?: 0f
                val fill = op["fill"]
                if (fill != null) {
                    applyPaint(fillPaint, fill, Paint.Style.FILL)
                    canvas.drawCircle(cx, cy, r, fillPaint)
                }
                val stroke = op["stroke"]
                if (stroke != null) {
                    applyPaint(strokePaint, stroke, Paint.Style.STROKE)
                    strokePaint.strokeWidth = op.num("width") ?: 1f
                    strokePaint.strokeCap = capOf(op.str("cap"))
                    canvas.drawCircle(cx, cy, r, strokePaint)
                }
            }
            "oval" -> {
                val cx = op.num("x") ?: op.num("cx") ?: 0f
                val cy = op.num("y") ?: op.num("cy") ?: 0f
                val rx = op.num("rx") ?: 0f
                val ry = op.num("ry") ?: rx
                val fill = op["fill"]
                if (fill != null) {
                    applyPaint(fillPaint, fill, Paint.Style.FILL)
                    canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, fillPaint)
                }
                val stroke = op["stroke"]
                if (stroke != null) {
                    applyPaint(strokePaint, stroke, Paint.Style.STROKE)
                    strokePaint.strokeWidth = op.num("width") ?: 1f
                    canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, strokePaint)
                }
            }
            "line" -> {
                val stroke = op["stroke"] ?: return
                applyPaint(strokePaint, stroke, Paint.Style.STROKE)
                strokePaint.strokeWidth = op.num("width") ?: 1f
                strokePaint.strokeCap = capOf(op.str("cap"))
                canvas.drawLine(
                    op.num("x1") ?: 0f, op.num("y1") ?: 0f,
                    op.num("x2") ?: 0f, op.num("y2") ?: 0f,
                    strokePaint
                )
            }
            "text" -> {
                val text = op.str("text") ?: return
                val fill = op["fill"] ?: return
                applyPaint(textPaint, fill, Paint.Style.FILL)
                textPaint.textSize = op.num("size") ?: 24f
                textPaint.textAlign = when (op.str("align")) {
                    "left", "start" -> Paint.Align.LEFT
                    "right", "end" -> Paint.Align.RIGHT
                    else -> Paint.Align.CENTER
                }
                var baseline = op.num("y") ?: 0f
                if (op.bool("vcenter") == true) {
                    val fm = textPaint.fontMetrics
                    baseline = -(fm.ascent + fm.descent) * 0.5f
                }
                canvas.drawText(text, op.num("x") ?: 0f, baseline, textPaint)
            }
            "image" -> {
                // 贴片：x,y 为锚点，ox/oy 是 0~1 的归一化锚点（默认居中）。
                val bitmap = EffectAssets.get(op.str("src")) ?: return
                // 只给 w 或只给 h 时按素材原始比例补另一个，方便脚本按「龙首高度」定尺寸。
                val wOp = op.num("w")
                val hOp = op.num("h")
                val w = wOp ?: (hOp?.let { it * bitmap.width / bitmap.height })
                    ?: bitmap.width.toFloat()
                val h = hOp ?: (wOp?.let { it * bitmap.height / bitmap.width })
                    ?: bitmap.height.toFloat()
                if (w <= 0f || h <= 0f) return
                val ox = (op.num("ox") ?: 0.5f).coerceIn(-1f, 2f)
                val oy = (op.num("oy") ?: 0.5f).coerceIn(-1f, 2f)
                imagePaint.alpha = (((op.num("alpha") ?: 1f).coerceIn(0f, 1f)) * 255f).toInt()
                val tint = op.color("tint")
                imagePaint.colorFilter =
                    if (tint != null) PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN) else null
                val saved = canvas.save()
                canvas.translate(op.num("x") ?: 0f, op.num("y") ?: 0f)
                canvas.rotate(op.num("rotate") ?: op.num("deg") ?: 0f)
                val flip = op.bool("flipX") == true
                canvas.scale(
                    (if (flip) -w else w) / bitmap.width,
                    h / bitmap.height
                )
                canvas.drawBitmap(bitmap, -ox * bitmap.width, -oy * bitmap.height, imagePaint)
                canvas.restoreToCount(saved)
            }
            "texturePath" -> {
                // 纹理填充路径：把素材当可平铺贴图填进路径，用于龙身鳞片等。
                val arr = op["ops"] as? JsonArray ?: return
                val bitmap = EffectAssets.get(op.str("src")) ?: return
                val path = buildPath(arr)
                val scale = (op.num("scale") ?: 1f).coerceAtLeast(0.01f)
                val matrix = Matrix()
                matrix.setScale(scale, scale)
                val rotate = op.num("rotate") ?: 0f
                if (rotate != 0f) {
                    matrix.postRotate(rotate, op.num("pivotX") ?: 0f, op.num("pivotY") ?: 0f)
                }
                matrix.postTranslate(op.num("offsetX") ?: 0f, op.num("offsetY") ?: 0f)
                val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                shader.setLocalMatrix(matrix)
                texturePaint.alpha = (((op.num("alpha") ?: 1f).coerceIn(0f, 1f)) * 255f).toInt()
                val tint = op.color("tint")
                texturePaint.colorFilter =
                    if (tint != null) PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN) else null
                texturePaint.shader = shader
                canvas.drawPath(path, texturePaint)
                texturePaint.shader = null
            }
        }
    }

    private fun drawStrokeIfPresent(canvas: Canvas, path: Path, op: JsonObject) {
        val stroke = op["stroke"] ?: return
        applyPaint(strokePaint, stroke, Paint.Style.STROKE)
        strokePaint.strokeWidth = op.num("width") ?: 1f
        strokePaint.strokeCap = capOf(op.str("cap"))
        canvas.drawPath(path, strokePaint)
    }

    private fun capOf(cap: String?): Paint.Cap = when (cap?.lowercase()) {
        "butt" -> Paint.Cap.BUTT
        "square" -> Paint.Cap.SQUARE
        else -> Paint.Cap.ROUND
    }

    /** 应用纯色或渐变画笔；若为无法应用的渐变返回 false。 */
    private fun applyPaint(paint: Paint, el: JsonElement, style: Paint.Style): Boolean {
        paint.style = style
        paint.shader = null
        if (el is JsonPrimitive) {
            val color = el.content.toLongOrNull()?.toInt() ?: return false
            paint.color = color
            return true
        }
        val obj = el as? JsonObject ?: return false
        if (obj.str("type") == null) {
            val color = obj.num("color")?.toLong()?.toInt()
            if (color != null) {
                paint.color = color
                return true
            }
            return false
        }
        val stops = obj["stops"] as? JsonArray ?: return false
        if (stops.isEmpty()) return false
        val colors = IntArray(stops.size)
        val offsets = FloatArray(stops.size)
        for (i in stops.indices) {
            val pair = stops[i] as? JsonArray ?: return false
            offsets[i] = pair.getOrNull(0)?.jsonPrimitive?.floatOrNull ?: 0f
            colors[i] = pair.getOrNull(1)?.jsonPrimitive?.longOrNull?.toInt() ?: 0
        }
        val shader: Shader? = when (obj.str("type")) {
            "linear" -> LinearGradient(
                obj.num("x0") ?: 0f, obj.num("y0") ?: 0f,
                obj.num("x1") ?: 0f, obj.num("y1") ?: 0f,
                colors, offsets, Shader.TileMode.CLAMP
            )
            "radial" -> RadialGradient(
                obj.num("cx") ?: 0f, obj.num("cy") ?: 0f,
                (obj.num("r") ?: 1f).coerceAtLeast(0.01f),
                colors, offsets, Shader.TileMode.CLAMP
            )
            else -> null
        }
        if (shader == null) return false
        paint.shader = shader
        return true
    }

    private fun buildPath(ops: JsonArray): Path {
        val path = Path()
        for (el in ops) {
            val arr = el as? JsonArray ?: continue
            val cmd = arr.getOrNull(0)?.jsonPrimitive?.content ?: continue
            fun n(i: Int): Float = arr.getOrNull(i)?.jsonPrimitive?.floatOrNull ?: 0f
            when (cmd) {
                "M" -> path.moveTo(n(1), n(2))
                "L" -> path.lineTo(n(1), n(2))
                "Q" -> path.quadTo(n(1), n(2), n(3), n(4))
                "C" -> path.cubicTo(n(1), n(2), n(3), n(4), n(5), n(6))
                "Z", "z" -> path.close()
            }
        }
        return path
    }

    private fun JsonObject.str(key: String): String? {
        val p = this[key] as? JsonPrimitive ?: return null
        return if (p.content == "null") null else p.content
    }

    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.num(key: String): Float? = (this[key] as? JsonPrimitive)?.floatOrNull

    /** 颜色按 Long 解析再截断为 Int：ARGB 数值超出 float 精度，直接走 float 会偏色。 */
    private fun JsonObject.color(key: String): Int? {
        val p = this[key] as? JsonPrimitive ?: return null
        return p.longOrNull?.toInt() ?: p.floatOrNull?.toLong()?.toInt()
    }
}
