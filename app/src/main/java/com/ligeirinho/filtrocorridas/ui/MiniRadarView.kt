package com.ligeirinho.filtrocorridas.ui

import android.content.Context
import android.content.res.Configuration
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
 * Miniatura vetorial compacta (56x56dp) do radar de atuação exibida no cartão
 * "Região de atuação" da aba Operar, respeitando o tema Claro / Escuro OLED.
 */
class MiniRadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mode { ZONES, HOME, FREE }

    private var mode: Mode = Mode.ZONES
    private var hasGreen: Boolean = true
    private var hasRed: Boolean = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val gpsRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val gpsDotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val clipPath = Path()
    private val polyPath = Path()
    private val bounds = RectF()

    fun setRadarState(mode: Mode, hasGreen: Boolean, hasRed: Boolean) {
        if (this.mode == mode && this.hasGreen == hasGreen && this.hasRed == hasRed) return
        this.mode = mode
        this.hasGreen = hasGreen
        this.hasRed = hasRed
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val d = resources.displayMetrics.density
        val radius = 12f * d
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        bounds.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(bounds, radius, radius, Path.Direction.CW)

        val save = canvas.save()
        canvas.clipPath(clipPath)

        // Base map tile + subtle street grid
        bgPaint.color = if (isDark) 0xFF0D1320.toInt() else 0xFFEAF0FA.toInt()
        canvas.drawRect(bounds, bgPaint)

        roadPaint.color = if (isDark) 0xFF202D44.toInt() else 0xFFFFFFFF.toInt()
        roadPaint.strokeWidth = 2f * d
        canvas.drawLine(0f, h * 0.50f, w, h * 0.50f, roadPaint)
        canvas.drawLine(w * 0.50f, 0f, w * 0.50f, h, roadPaint)
        canvas.drawLine(0f, h * 0.22f, w, h * 0.32f, roadPaint)
        canvas.drawLine(w * 0.25f, 0f, w * 0.18f, h, roadPaint)

        val primaryColor = ContextCompat.getColor(context, R.color.fi_primary)
        val okColor = ContextCompat.getColor(context, R.color.st_ok)
        val warnColor = ContextCompat.getColor(context, R.color.st_warn)
        val badColor = ContextCompat.getColor(context, R.color.st_bad)

        strokePaint.strokeWidth = 1.6f * d
        dashedPaint.strokeWidth = 1.5f * d
        dashedPaint.pathEffect = DashPathEffect(floatArrayOf(3f * d, 2f * d), 0f)

        when (mode) {
            Mode.HOME -> {
                drawPoly(canvas, floatArrayOf(0.14f, 0.50f, 0.58f, 0.43f, 0.65f, 0.82f, 0.18f, 0.86f), w, h, warnColor, dashed = true)
            }
            Mode.FREE -> {
                dashedPaint.color = primaryColor
                dashedPaint.alpha = 175
                canvas.drawCircle(w * 0.50f, h * 0.50f, w * 0.26f, dashedPaint)
                dashedPaint.alpha = 255
                if (hasRed) {
                    drawPoly(canvas, floatArrayOf(0.57f, 0.58f, 0.86f, 0.50f, 0.90f, 0.84f, 0.60f, 0.87f), w, h, badColor, dashed = true)
                }
            }
            Mode.ZONES -> {
                if (hasGreen) {
                    drawPoly(canvas, floatArrayOf(0.10f, 0.18f, 0.50f, 0.14f, 0.55f, 0.48f, 0.16f, 0.52f), w, h, okColor, dashed = false)
                    drawPoly(canvas, floatArrayOf(0.56f, 0.21f, 0.88f, 0.16f, 0.91f, 0.50f, 0.59f, 0.54f), w, h, okColor, dashed = false)
                }
                if (hasRed) {
                    drawPoly(canvas, floatArrayOf(0.54f, 0.62f, 0.88f, 0.58f, 0.91f, 0.88f, 0.57f, 0.90f), w, h, badColor, dashed = true)
                }
            }
        }

        // Centered driver GPS dot
        gpsDotPaint.color = primaryColor
        canvas.drawCircle(w * 0.50f, h * 0.50f, 4.2f * d, gpsRingPaint)
        canvas.drawCircle(w * 0.50f, h * 0.50f, 2.7f * d, gpsDotPaint)

        canvas.restoreToCount(save)

        // Hairline border
        borderPaint.color = ContextCompat.getColor(context, R.color.fi_outline_variant)
        borderPaint.strokeWidth = 1f * d
        bounds.inset(0.5f * d, 0.5f * d)
        canvas.drawRoundRect(bounds, radius, radius, borderPaint)
    }

    private fun drawPoly(canvas: Canvas, pts: FloatArray, w: Float, h: Float, color: Int, dashed: Boolean) {
        polyPath.reset()
        polyPath.moveTo(pts[0] * w, pts[1] * h)
        var i = 2
        while (i < pts.size) {
            polyPath.lineTo(pts[i] * w, pts[i + 1] * h)
            i += 2
        }
        polyPath.close()

        fillPaint.color = (color and 0x00FFFFFF) or 0x4D000000
        canvas.drawPath(polyPath, fillPaint)
        val outline = if (dashed) dashedPaint else strokePaint
        outline.color = color
        canvas.drawPath(polyPath, outline)
    }
}
