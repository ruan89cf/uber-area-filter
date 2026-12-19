package com.ligeirinho.filtrocorridas.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.ligeirinho.filtrocorridas.R

/**
 * Chave liga/desliga do V7, desenhada igual ao prototipo: trilho 52x32dp (verde ligado, cinza desligado),
 * bolinha branca de 24dp com sombra leve e 0,15 s de animacao.
 *
 * Ao tocar, anima e so depois avisa [onToggle] (a tela costuma ser remontada logo em seguida,
 * entao o aviso sai por um Handler e nao se perde se esta chave sair da tela).
 */
class V7Switch(context: Context) : View(context) {

    var onToggle: ((Boolean) -> Unit)? = null

    var isOn: Boolean = false
        private set

    private var pos = 0f
    private var anim: ValueAnimator? = null
    private var pendingToggle: Runnable? = null
    private val d = resources.displayMetrics.density
    private val onColor = ContextCompat.getColor(context, R.color.v7_ok_fill)
    private val offColor = ContextCompat.getColor(context, R.color.v7_track)
    private val evaluator = ArgbEvaluator()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        setShadowLayer(1.5f * d, 0f, 1f * d, 0x47000000)
    }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setChecked(on: Boolean, animate: Boolean) {
        isOn = on
        val target = if (on) 1f else 0f
        anim?.cancel()
        if (!animate) {
            pos = target
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(pos, target).apply {
            duration = 150
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pos = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.38f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((52 * d).toInt(), (32 * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        trackPaint.color = evaluator.evaluate(pos, offColor, onColor) as Int
        canvas.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, trackPaint)
        val cx = (4f + 12f + 20f * pos) * d
        canvas.drawCircle(cx, h / 2f, 12f * d, thumbPaint)
    }

    override fun performClick(): Boolean {
        if (!isEnabled) return false
        super.performClick()
        val next = !isOn
        setChecked(next, animate = true)
        UiPolish.tick(this)
        pendingToggle?.let { removeCallbacks(it) }
        val r = Runnable {
            pendingToggle = null
            onToggle?.invoke(next)
        }
        pendingToggle = r
        postDelayed(r, 160L)
        return true
    }

    override fun onDetachedFromWindow() {
        pendingToggle?.let { removeCallbacks(it) }
        pendingToggle = null
        anim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"

    @Suppress("DEPRECATION") // isChecked(Boolean): o novo setChecked(Int) so existe no Android 16+
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = isOn
    }
}
