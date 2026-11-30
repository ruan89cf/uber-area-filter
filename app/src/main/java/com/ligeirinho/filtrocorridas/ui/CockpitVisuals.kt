package com.ligeirinho.filtrocorridas.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.ligeirinho.filtrocorridas.R
import androidx.core.graphics.toColorInt

/**
 * Cores fixas usadas em codigo (as mesmas da paleta em res/values/colors.xml).
 * Base neutra, amarelo da marca e verde/vermelho so para estado.
 */
object CockpitPalette {
    val OBSIDIAN = "#111111".toColorInt()
    val CARD_TOP = "#1C1C1E".toColorInt()
    val CARD_BOT = "#1C1C1E".toColorInt()
    val RIM = "#3F3F46".toColorInt()
    val VOLT = "#D6336F".toColorInt()      // rosa da marca (antes amarelo)
    val VOLT_DEEP = "#A82457".toColorInt()
    val EMERALD = "#2E9E5B".toColorInt()
    val EMERALD_SOFT = "#282E9E5B".toColorInt()
    val CRIMSON = "#E5484D".toColorInt()
    val CYAN = "#71717A".toColorInt()
    val TEXT_HI = "#F4F4F5".toColorInt()
    val TEXT_MID = "#A1A1AA".toColorInt()
    val TEXT_DIM = "#71717A".toColorInt()
}

/** Campo de codigo de 6 digitos em caixas (confirmar e-mail e trocar senha). */
class OtpPinBoxesView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    val editText: EditText
    private val boxesCanvas: BoxesView
    var onComplete: ((String) -> Unit)? = null

    val code: String get() = editText.text?.toString()?.trim().orEmpty()

    init {
        val d = resources.displayMetrics.density
        editText = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
            isCursorVisible = false
            background = null
            setTextColor(Color.TRANSPARENT)
            setHintTextColor(Color.TRANSPARENT)
            textSize = 1f
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (56 * d).toInt())
        }
        boxesCanvas = BoxesView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, (56 * d).toInt())
        }
        addView(editText)
        addView(boxesCanvas)
        setOnClickListener { focusInput() }
        boxesCanvas.setOnClickListener { focusInput() }

        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val txt = s?.toString().orEmpty()
                boxesCanvas.digits = txt
                if (txt.length == 6) onComplete?.invoke(txt)
            }
        })
        editText.setOnFocusChangeListener { _, hasFocus ->
            boxesCanvas.focused = hasFocus
        }
    }

    fun focusInput() {
        editText.requestFocus()
        editText.setSelection(editText.text?.length ?: 0)
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        // SHOW_IMPLICIT ficou obsoleto: no Android 11+ o teclado abre pelo controle de janelas
        editText.windowInsetsController?.show(android.view.WindowInsets.Type.ime()) ?: imm?.showSoftInput(editText, 0)
    }

    private class BoxesView(context: Context) : View(context) {
        var digits: String = ""
            set(value) { field = value; invalidate() }
        var focused: Boolean = false
            set(value) { field = value; invalidate() }

        private val d = resources.displayMetrics.density
        private val rect = RectF()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = ResourcesCompat.getFont(context, R.font.inter_semibold) ?: Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            textSize = 21f * d
            fontFeatureSettings = "tnum"
        }
        private val surface = ContextCompat.getColor(context, R.color.fi_surface)
        private val onSurface = ContextCompat.getColor(context, R.color.fi_on_surface)
        private val outline = ContextCompat.getColor(context, R.color.fi_outline)
        private val outlineSoft = ContextCompat.getColor(context, R.color.fi_outline_variant)

        override fun onDraw(canvas: Canvas) {
            val gap = 8f * d
            val boxW = (width - gap * 5f) / 6f
            val boxH = height - 4f * d
            val r = 14f * d
            val activeIndex = digits.length.coerceAtMost(5)

            for (i in 0 until 6) {
                val left = i * (boxW + gap)
                rect.set(left, 2f * d, left + boxW, 2f * d + boxH)
                val filled = i < digits.length
                val active = focused && i == activeIndex

                fillPaint.color = surface
                canvas.drawRoundRect(rect, r, r, fillPaint)

                strokePaint.color = when {
                    active -> onSurface
                    filled -> outline
                    else -> outlineSoft
                }
                strokePaint.strokeWidth = (if (active) 2f else 1f) * d
                canvas.drawRoundRect(rect, r, r, strokePaint)

                if (filled) {
                    textPaint.color = onSurface
                    val fm = textPaint.fontMetrics
                    val cy = rect.centerY() - (fm.ascent + fm.descent) / 2f
                    canvas.drawText(digits[i].toString(), rect.centerX(), cy, textPaint)
                } else if (active) {
                    fillPaint.color = onSurface
                    canvas.drawRect(
                        rect.centerX() - 0.8f * d, rect.centerY() - 9f * d,
                        rect.centerX() + 0.8f * d, rect.centerY() + 9f * d,
                        fillPaint
                    )
                }
            }
        }
    }
}

/** Grafico simples de ganhos liquidos do periodo (barras + linha), com os dados reais do motorista. */
class MiniEarningsSparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var values: FloatArray = floatArrayOf()
    private val d = resources.displayMetrics.density
    private val barRect = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2f * d
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = UiPolish.Fonts.medium(context)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }
    private val curve = Path()
    private val accent = ContextCompat.getColor(context, R.color.st_ok)
    private val muted = ContextCompat.getColor(context, R.color.fi_on_surface_variant)
    private val track = ContextCompat.getColor(context, R.color.fi_surface_container_high)

    // Pontos da linha, do tamanho da serie: criados aqui e nao a cada desenho
    private var xs = FloatArray(0)
    private var ys = FloatArray(0)

    fun setSeries(points: List<Double>) {
        values = points.map { it.toFloat().coerceAtLeast(0f) }.toFloatArray()
        if (xs.size != values.size) {
            xs = FloatArray(values.size)
            ys = FloatArray(values.size)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val padX = 8f * d
        val top = 8f * d
        val bot = height - 8f * d
        val h = (bot - top).coerceAtLeast(24f * d)

        val maxVal = values.maxOrNull() ?: 0f
        if (values.isEmpty() || maxVal <= 0.01f) {
            textPaint.color = muted
            canvas.drawText("Sem corridas no período", width / 2f, top + h / 2f + 4f * d, textPaint)
            return
        }

        val n = values.size
        val step = if (n > 1) (width - padX * 2f) / (n - 1).toFloat() else 0f
        val barW = ((width - padX * 2f) / (n * 1.9f)).coerceIn(4f * d, 14f * d)

        for (i in 0 until n) {
            val x = if (n > 1) padX + i * step else width / 2f
            val frac = (values[i] / maxVal).coerceIn(0.05f, 1f)
            val y = bot - h * frac * 0.88f
            xs[i] = x
            ys[i] = y
            barRect.set(x - barW / 2f, y + 3f * d, x + barW / 2f, bot)
            fillPaint.color = track
            canvas.drawRoundRect(barRect, 3f * d, 3f * d, fillPaint)
        }

        if (n >= 2) {
            curve.reset()
            curve.moveTo(xs[0], ys[0])
            for (i in 1 until n) curve.lineTo(xs[i], ys[i])
            linePaint.color = ColorUtils.setAlphaComponent(accent, 230)
            canvas.drawPath(curve, linePaint)
        }

        fillPaint.color = accent
        canvas.drawCircle(xs[n - 1], ys[n - 1], 3.5f * d, fillPaint)
    }
}
