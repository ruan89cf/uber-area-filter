package com.ligeirinho.filtrocorridas.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.ligeirinho.filtrocorridas.R

/**
 * Mini radar 58x58dp do cartao "Regiao de atuacao" (Operar), desenhado igual ao SVG do prototipo V7
 * (viewBox 56x56: ruas brancas, duas areas verdes, uma proibida tracejada e o pontinho azul no centro).
 */
class V7RadarView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    enum class Mode { ZONES, ZONES_NO_RED, EMPTY, OFF, HOME }

    var mode: Mode = Mode.ZONES
        set(value) {
            field = value
            invalidate()
        }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f) return
        val d = resources.displayMetrics.density
        val s = w / 56f
        val radius = 14f * d
        val clip = Path().apply { addRoundRect(RectF(0f, 0f, w, h), radius, radius, Path.Direction.CW) }
        val save = canvas.save()
        canvas.clipPath(clip)
        p.style = Paint.Style.FILL
        p.pathEffect = null
        p.color = ContextCompat.getColor(context, R.color.v7_radar_bg)
        canvas.drawRect(0f, 0f, w, h, p)

        // Ruas: M0 28H56 M28 0V56 M0 12L56 18 M14 0L10 56 (traco 2, opacidade .85)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f * s
        p.color = ContextCompat.getColor(context, R.color.v7_radar_road)
        p.alpha = (0.85f * 255).toInt()
        canvas.drawLine(0f, 28 * s, 56 * s, 28 * s, p)
        canvas.drawLine(28 * s, 0f, 28 * s, 56 * s, p)
        canvas.drawLine(0f, 12 * s, 56 * s, 18 * s, p)
        canvas.drawLine(14 * s, 0f, 10 * s, 56 * s, p)
        p.alpha = 255

        when (mode) {
            Mode.HOME -> {
                poly(canvas, s, floatArrayOf(8f, 26f, 34f, 22f, 38f, 46f, 10f, 48f), 0x57F59E0B, 0xFFD97706.toInt(), 1.8f, floatArrayOf(3f, 2f))
                p.style = Paint.Style.FILL
                p.pathEffect = null
                p.color = 0xFFD97706.toInt()
                canvas.drawCircle(22 * s, 35 * s, 3.5f * s, p)
            }
            Mode.OFF -> {
                val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.4f * s
                p.pathEffect = DashPathEffect(floatArrayOf(3f * s, 2f * s), 0f)
                p.color = if (night) 0xFF60A5FA.toInt() else 0xFF2563EB.toInt()
                p.alpha = (0.6f * 255).toInt()
                canvas.drawCircle(28 * s, 28 * s, 17 * s, p)
                p.alpha = 255
            }
            Mode.EMPTY -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.5f * s
                p.pathEffect = DashPathEffect(floatArrayOf(2f * s, 2f * s), 0f)
                p.color = 0xFFD97706.toInt()
                canvas.drawCircle(28 * s, 28 * s, 14 * s, p)
            }
            Mode.ZONES, Mode.ZONES_NO_RED -> {
                poly(canvas, s, floatArrayOf(6f, 10f, 28f, 8f, 31f, 27f, 9f, 29f), 0x5210B981, 0xFF059669.toInt(), 1.6f, null)
                poly(canvas, s, floatArrayOf(31f, 12f, 49f, 9f, 51f, 28f, 33f, 30f), 0x4710B981, 0xFF059669.toInt(), 1.6f, null)
                if (mode == Mode.ZONES) {
                    poly(canvas, s, floatArrayOf(30f, 35f, 49f, 33f, 51f, 49f, 32f, 50f), 0x4DE11D48, 0xFFE11D48.toInt(), 1.5f, floatArrayOf(2.5f, 2f))
                }
            }
        }
        p.pathEffect = null
        p.style = Paint.Style.FILL
        p.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(28 * s, 28 * s, 4f * s, p)
        p.color = 0xFF2563EB.toInt()
        canvas.drawCircle(28 * s, 28 * s, 2.5f * s, p)
        canvas.restoreToCount(save)

        // Contorno de 1dp (border-strong)
        p.style = Paint.Style.STROKE
        p.strokeWidth = d
        p.color = ContextCompat.getColor(context, R.color.v7_border_strong)
        rect.set(d / 2, d / 2, w - d / 2, h - d / 2)
        canvas.drawRoundRect(rect, radius, radius, p)
    }

    private fun poly(canvas: Canvas, s: Float, pts: FloatArray, fill: Int, stroke: Int, strokeW: Float, dash: FloatArray?) {
        path.reset()
        path.moveTo(pts[0] * s, pts[1] * s)
        var i = 2
        while (i < pts.size) {
            path.lineTo(pts[i] * s, pts[i + 1] * s)
            i += 2
        }
        path.close()
        p.style = Paint.Style.FILL
        p.pathEffect = null
        p.color = fill
        canvas.drawPath(path, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = strokeW * s
        p.pathEffect = dash?.let { DashPathEffect(floatArrayOf(it[0] * s, it[1] * s), 0f) }
        p.color = stroke
        canvas.drawPath(path, p)
    }
}

/** Tamanho de fonte em sp para desenhar no Canvas, respeitando o tamanho de letra do sistema. */
internal fun android.util.DisplayMetrics.scaledDensityCompat(): Float =
    android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 1f, this)
