package com.ligeirinho.filtrocorridas.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import com.ligeirinho.filtrocorridas.R
import kotlin.math.ceil

/**
 * Nome do app como logo: "ligeirinho" na Inter Bold, no azul da marca, com os pingos dos tres "i"
 * em rosa (o mesmo pingo do pino do icone). Desenhado com a propria fonte do app: fica nitido em
 * qualquer tamanho e segue o tema claro/escuro.
 *
 * Tamanho: android:textSize no XML ou [textSizeSp] por codigo.
 */
class WordmarkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = UiPolish.Fonts.bold(context)
        color = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Color.BLACK)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.fi_accent)
    }
    private val dottedRect = android.graphics.Rect()
    private val dotlessRect = android.graphics.Rect()

    var textSizeSp: Float
        get() = paint.textSize / resources.displayMetrics.scaledDensity
        set(value) {
            paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
            requestLayout()
            invalidate()
        }

    /** Tamanho do pingo em relacao a letra (o V7 usa 0,095 = bolinha de 0,19em do prototipo). */
    private var dotRadiusEm: Float? = null

    /**
     * Visual do V7 (prototipo): Comfortaa Bold na cor do texto, pingos rosa de 0,19em e letras 1% mais juntas.
     */
    fun applyV7Style(sizeSp: Float) {
        paint.typeface = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.comfortaa_bold) ?: paint.typeface
        paint.color = ContextCompat.getColor(context, R.color.v7_text)
        paint.letterSpacing = -0.01f
        dotPaint.color = ContextCompat.getColor(context, R.color.v7_pink)
        dotRadiusEm = 0.095f
        textSizeSp = sizeSp
    }

    init {
        val a = context.obtainStyledAttributes(attrs, intArrayOf(android.R.attr.textSize))
        paint.textSize = a.getDimension(0, TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 24f, resources.displayMetrics))
        a.recycle()
        contentDescription = context.getString(R.string.app_name)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fm = paint.fontMetrics
        val w = ceil(paint.measureText(WORD)).toInt() + paddingLeft + paddingRight
        val h = ceil(fm.descent - fm.ascent).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val fm = paint.fontMetrics
        val x = paddingLeft.toFloat()
        val baseline = paddingTop - fm.ascent
        canvas.drawText(WORD, x, baseline, paint)

        val s = paint.textSize
        paint.getTextBounds("i", 0, 1, dottedRect)
        paint.getTextBounds("ı", 0, 1, dotlessRect)
        val dotCenterY = if (dottedRect.top < dotlessRect.top) {
            baseline + (dottedRect.top + dotlessRect.top) * 0.5f - 0.015f * s
        } else {
            baseline - 0.66f * s
        }
        val dotRadius = dotRadiusEm?.let { it * s } ?: if (dottedRect.top < dotlessRect.top) {
            ((dotlessRect.top - dottedRect.top) * 0.34f).coerceIn(0.055f * s, 0.075f * s)
        } else {
            0.068f * s
        }

        for (i in DOTS) {
            val pen = x + paint.measureText(WORD, 0, i)
            val glyphCenter = paint.measureText(WORD, i, i + 1) * 0.5f
            canvas.drawCircle(pen + glyphCenter, dotCenterY, dotRadius, dotPaint)
        }
    }

    private companion object {
        /** "ligeirinho" com o i sem pingo: os pingos sao desenhados em rosa. */
        const val WORD = "lıgeırınho"
        val DOTS = intArrayOf(1, 4, 6)
    }
}
