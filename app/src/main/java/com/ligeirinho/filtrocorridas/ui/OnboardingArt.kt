package com.ligeirinho.filtrocorridas.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Ilustracoes da apresentacao (quem esta criando conta): mini telas desenhadas no proprio app que mostram
 * o que o Ligeirinho faz, com animacao leve quando o cartao aparece. Nada de imagem pronta: tudo em vetor/codigo.
 */
object OnboardingArt {

    const val NAVY = 0xFF2A4A7F.toInt()
    const val PINK = 0xFFD6336F.toInt()
    private const val GREEN = 0xFF1B873F.toInt()
    private const val RED = 0xFFD92D20.toInt()
    private const val AMBER = 0xFFA15C07.toInt()
    private const val INK = 0xFF111114.toInt()
    private const val MUTED = 0xFF5B5B63.toInt()

    /** Views marcadas com estas tags entram animadas (subindo / crescendo). */
    const val TAG_RISE = "art_rise"
    const val TAG_POP = "art_pop"

    private fun dp(ctx: Context, v: Float) = v * ctx.resources.displayMetrics.density
    private fun dpi(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** Fundo do quadro da ilustracao: o degrade da marca (igual ao icone). */
    fun panelBackground(ctx: Context): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xFF24406E.toInt(), 0xFF7A3270.toInt(), 0xFFE14C86.toInt())
    ).apply { cornerRadius = dp(ctx, 28f) }

    // ------------------------------------------------------------------ pecas

    private fun label(ctx: Context, ui: AccountUi, s: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(ctx).apply {
            text = s
            textSize = size
            setTextColor(color)
            // valores (R$ 18,40 · 6,2 km) na fonte dos numeros, como no card de verdade
            val isNumber = s.startsWith("R$") || s.firstOrNull()?.isDigit() == true
            typeface = when {
                isNumber && bold -> ui.fontNumberBold
                isNumber -> ui.fontNumber
                bold -> ui.fontBold
                else -> ui.fontMedium
            }
            includeFontPadding = false
        }

    private fun chip(ctx: Context, ui: AccountUi, s: String, fg: Int, bg: Int) = TextView(ctx).apply {
        text = s
        textSize = 12.5f
        setTextColor(fg)
        typeface = ui.fontBold
        background = GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(ctx, 99f)
        }
        setPadding(dpi(ctx, 11), dpi(ctx, 6), dpi(ctx, 11), dpi(ctx, 6))
        tag = TAG_POP
    }

    private fun whiteCard(ctx: Context, radius: Float = 18f) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(ctx, radius)
        }
        elevation = dp(ctx, 12f)
        setPadding(dpi(ctx, 16), dpi(ctx, 14), dpi(ctx, 16), dpi(ctx, 14))
    }

    private fun centered(ctx: Context, w: Int, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, dx: Int = 0, dy: Int = 0) =
        FrameLayout.LayoutParams(w, h, Gravity.CENTER).apply {
            // deslocamento pela margem: a translacao fica livre para a animacao de entrada
            if (dx >= 0) leftMargin = dx else rightMargin = -dx
            if (dy >= 0) topMargin = dy else bottomMargin = -dy
        }

    // ------------------------------------------------------------------ 1. ofertas

    fun offers(ctx: Context, ui: AccountUi): View = FrameLayout(ctx).apply {
        fun offer(price: String, info: String, verdict: String, ok: Boolean) = whiteCard(ctx).apply {
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(View(ctx).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (ok) GREEN else RED) }
                    layoutParams = LinearLayout.LayoutParams(dpi(ctx, 8), dpi(ctx, 8)).apply { marginEnd = dpi(ctx, 6) }
                })
                addView(label(ctx, ui, "Nova oferta", 12f, MUTED))
            })
            addView(label(ctx, ui, price, 30f, INK, bold = true).apply { setPadding(0, dpi(ctx, 8), 0, dpi(ctx, 2)) })
            addView(label(ctx, ui, info, 13.5f, MUTED))
            addView(chip(ctx, ui, verdict, if (ok) GREEN else RED, if (ok) 0xFFDDF3E4.toInt() else 0xFFFDE4E1.toInt()).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dpi(ctx, 12) }
            })
            tag = TAG_RISE
        }
        val back = offer("R$ 7,90", "9,8 km · 25 min", "✕  Recusada · R$ 16/h", ok = false).apply {
            rotation = -5f
            alpha = 0.95f
        }
        addView(back, centered(ctx, dpi(ctx, 220), dx = -dpi(ctx, 26), dy = -dpi(ctx, 64)))
        val front = offer("R$ 18,40", "6,2 km · 14 min", "✓  Aceita · R$ 46/h", ok = true).apply { rotation = 3f }
        addView(front, centered(ctx, dpi(ctx, 220), dx = dpi(ctx, 24), dy = dpi(ctx, 62)))
    }

    // ------------------------------------------------------------------ 2. zonas no mapa

    fun zones(ctx: Context, ui: AccountUi): View = FrameLayout(ctx).apply {
        val screen = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(ctx, 22f) }
            clipToOutline = true
            elevation = dp(ctx, 12f)
            setPadding(dpi(ctx, 6), dpi(ctx, 6), dpi(ctx, 6), dpi(ctx, 6))
            addView(MiniMapView(ctx), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            tag = TAG_RISE
        }
        addView(screen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(dpi(ctx, 22), dpi(ctx, 22), dpi(ctx, 22), dpi(ctx, 56))
        })
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(chip(ctx, ui, "●  Liberada", GREEN, Color.WHITE))
            addView(View(ctx), LinearLayout.LayoutParams(dpi(ctx, 8), 1))
            addView(chip(ctx, ui, "●  Proibida", RED, Color.WHITE))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dpi(ctx, 16) })
    }

    // ------------------------------------------------------------------ 3. rota e transito

    fun route(ctx: Context, ui: AccountUi): View = FrameLayout(ctx).apply {
        val screen = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(ctx, 22f) }
            clipToOutline = true
            elevation = dp(ctx, 12f)
            setPadding(dpi(ctx, 6), dpi(ctx, 6), dpi(ctx, 6), dpi(ctx, 6))
            addView(RouteView(ctx), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            tag = TAG_RISE
        }
        addView(screen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(dpi(ctx, 22), dpi(ctx, 22), dpi(ctx, 22), dpi(ctx, 56))
        })
        addView(chip(ctx, ui, "✓  Trânsito +3 min · ainda vale R$ 41/h", GREEN, Color.WHITE),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dpi(ctx, 16) })
    }

    // ------------------------------------------------------------------ 4. ganhos

    fun earnings(ctx: Context, ui: AccountUi): View = FrameLayout(ctx).apply {
        val card = whiteCard(ctx, 22f).apply {
            setPadding(dpi(ctx, 18), dpi(ctx, 16), dpi(ctx, 18), dpi(ctx, 16))
            addView(label(ctx, ui, "Lucro líquido hoje", 13f, MUTED))
            addView(label(ctx, ui, "R$ 186,40", 32f, INK, bold = true).apply { setPadding(0, dpi(ctx, 6), 0, dpi(ctx, 10)) })
            addView(BarsView(ctx), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(ctx, 92)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dpi(ctx, 12), 0, 0)
                addView(chip(ctx, ui, "⛽ −R$ 32,10", AMBER, 0xFFFFF1C2.toInt()))
                addView(View(ctx), LinearLayout.LayoutParams(dpi(ctx, 8), 1))
                addView(chip(ctx, ui, "R$ 38/h líquido", GREEN, 0xFFDDF3E4.toInt()))
            })
            tag = TAG_RISE
        }
        addView(card, centered(ctx, dpi(ctx, 270)))
    }

    // ------------------------------------------------------------------ 5. teste gratis

    fun trial(ctx: Context, ui: AccountUi, days: Int = 7): View = FrameLayout(ctx).apply {
        val safeDays = days.coerceAtLeast(1)
        // bolinhas flutuando ao fundo (dao vida sem chamar atencao)
        val rnd = java.util.Random(7)
        repeat(9) {
            val size = dpi(ctx, 8 + rnd.nextInt(18))
            addView(View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
                tag = "art_float"
            }, FrameLayout.LayoutParams(size, size).apply {
                leftMargin = dpi(ctx, 16 + rnd.nextInt(300))
                topMargin = dpi(ctx, 10 + rnd.nextInt(260))
            })
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val numSize = if (safeDays >= 10) 88f else 104f
            addView(label(ctx, ui, safeDays.toString(), numSize, Color.WHITE, bold = true).apply { tag = TAG_POP })
            addView(label(ctx, ui, if (safeDays == 1) "dia grátis" else "dias grátis", 22f, Color.WHITE, bold = true).apply {
                tag = TAG_RISE
                setPadding(0, 0, 0, dpi(ctx, 16))
            })
            listOf("Tudo liberado", "Sem cartão", "Cancele quando quiser").forEach { s ->
                addView(chip(ctx, ui, "✓  $s", Color.WHITE, 0x33FFFFFF).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = dpi(ctx, 8) }
                })
            }
        }
        addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    // ------------------------------------------------------------------ animacao de entrada

    /** Faz a ilustracao "chegar": cartoes sobem, selos crescem, mapa pulsa, rota se desenha, barras sobem. */
    fun animateIn(root: View) {
        val ctx = root.context
        val items = mutableListOf<View>()
        fun walk(v: View) {
            when {
                v.tag == TAG_RISE || v.tag == TAG_POP -> items += v
                v is AnimatedArt -> v.play()
                v.tag == "art_float" -> floatLoop(v)
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        items.forEachIndexed { i, v ->
            v.animate().cancel()
            val delay = 80L + i * 90L
            if (v.tag == TAG_POP) {
                v.alpha = 0f
                v.scaleX = 0.7f
                v.scaleY = 0.7f
                v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(delay + 120L).setDuration(360L)
                    .setInterpolator(OvershootInterpolator(1.4f)).start()
            } else {
                v.alpha = 0f
                v.translationY = dp(ctx, 28f)
                v.animate().alpha(if (v.rotation < 0f) 0.95f else 1f).translationY(0f).setStartDelay(delay)
                    .setDuration(420L).setInterpolator(DecelerateInterpolator(1.6f)).start()
            }
        }
    }

    private fun floatLoop(v: View) {
        if (v.getTag(com.ligeirinho.filtrocorridas.R.id.art_anim) != null) return
        val amp = 6f + (v.width % 7)
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600L + (v.left % 900)
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { v.translationY = -amp * v.resources.displayMetrics.density * (it.animatedValue as Float) }
        }
        v.setTag(com.ligeirinho.filtrocorridas.R.id.art_anim, anim)
        anim.start()
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                anim.cancel()
                view.setTag(com.ligeirinho.filtrocorridas.R.id.art_anim, null)
            }
        })
    }

    interface AnimatedArt {
        fun play()
    }

    // ------------------------------------------------------------------ desenhos

    /** Mapa simplificado: ruas, zona liberada (verde), zona proibida (vermelha) e o "voce" pulsando. */
    class MiniMapView(ctx: Context) : View(ctx), AnimatedArt {
        private val d = ctx.resources.displayMetrics.density
        private val road = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val zoneFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val zoneLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private var pulse = 0f
        private var reveal = 1f
        private var pulseAnim: ValueAnimator? = null
        // Montados uma vez por tamanho (onSizeChanged): o desenho roda 60x por segundo e nao deve criar objetos
        private val avenue = Path()
        private val poly = Path()
        private val pinTip = Path()

        override fun onSizeChanged(wi: Int, hi: Int, oldw: Int, oldh: Int) {
            val w = wi.toFloat()
            val h = hi.toFloat()
            avenue.reset()
            avenue.moveTo(0f, h * 0.86f); avenue.cubicTo(w * 0.3f, h * 0.70f, w * 0.6f, h * 0.36f, w, h * 0.22f)
            poly.reset()
            poly.moveTo(w * 0.10f, h * 0.20f); poly.lineTo(w * 0.60f, h * 0.10f); poly.lineTo(w * 0.78f, h * 0.46f)
            poly.lineTo(w * 0.52f, h * 0.80f); poly.lineTo(w * 0.14f, h * 0.66f); poly.close()
        }

        override fun play() {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 700L
                startDelay = 250L
                interpolator = DecelerateInterpolator()
                addUpdateListener { reveal = it.animatedValue as Float; invalidate() }
            }.start()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            pulseAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1600L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            pulseAnim?.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            c.drawColor(0xFFEAF0F6.toInt())
            // ruas pequenas
            road.strokeWidth = 4 * d
            road.alpha = 200
            var x = w * 0.08f
            while (x < w) { c.drawLine(x, 0f, x + w * 0.05f, h, road); x += w * 0.16f }
            var y = h * 0.12f
            while (y < h) { c.drawLine(0f, y, w, y - h * 0.04f, road); y += h * 0.17f }
            // avenidas
            road.strokeWidth = 10 * d
            road.alpha = 255
            c.drawPath(avenue, road)
            c.drawLine(w * 0.30f, 0f, w * 0.36f, h, road)
            // zona liberada
            zoneFill.color = Color.argb((60 * reveal).toInt(), 27, 135, 63)
            zoneLine.color = Color.argb((255 * reveal).toInt(), 27, 135, 63)
            zoneLine.strokeWidth = 3 * d
            c.drawPath(poly, zoneFill)
            c.drawPath(poly, zoneLine)
            // zona proibida
            zoneFill.color = Color.argb((52 * reveal).toInt(), 217, 45, 32)
            zoneLine.color = Color.argb((255 * reveal).toInt(), 217, 45, 32)
            c.drawCircle(w * 0.84f, h * 0.80f, w * 0.15f * (0.6f + 0.4f * reveal), zoneFill)
            c.drawCircle(w * 0.84f, h * 0.80f, w * 0.15f * (0.6f + 0.4f * reveal), zoneLine)
            // embarque (rosa) dentro da zona
            pin(c, w * 0.56f, h * 0.30f, PINK)
            // "voce" pulsando
            val cx = w * 0.36f
            val cy = h * 0.46f
            dot.color = NAVY
            dot.alpha = (90 * (1f - pulse)).toInt()
            c.drawCircle(cx, cy, (8 + 18 * pulse) * d, dot)
            dot.alpha = 255
            dot.color = Color.WHITE
            c.drawCircle(cx, cy, 9 * d, dot)
            dot.color = NAVY
            c.drawCircle(cx, cy, 6 * d, dot)
        }

        private fun pin(c: Canvas, x: Float, y: Float, color: Int) {
            dot.color = color
            val r = 9 * d
            pinTip.reset()
            pinTip.moveTo(x, y + r * 2.1f); pinTip.lineTo(x - r * 0.8f, y + r * 0.6f); pinTip.lineTo(x + r * 0.8f, y + r * 0.6f); pinTip.close()
            c.drawPath(pinTip, dot)
            c.drawCircle(x, y, r, dot)
            dot.color = Color.WHITE
            c.drawCircle(x, y, r * 0.42f, dot)
        }
    }

    /** Rota sendo desenhada: voce -> embarque -> destino, com o carrinho na ponta. */
    class RouteView(ctx: Context) : View(ctx), AnimatedArt {
        private val d = ctx.resources.displayMetrics.density
        private val road = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val ghost = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFB8C2D3.toInt(); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
            pathEffect = DashPathEffect(floatArrayOf(10 * d, 9 * d), 0f)
        }
        private val pos = FloatArray(2)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = NAVY; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private var progress = 1f
        private val path = Path()
        private val part = Path()
        private var measure: PathMeasure? = null

        override fun play() {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1700L
                startDelay = 350L
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            }.start()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            path.reset()
            path.moveTo(w * 0.14f, h * 0.80f)
            path.cubicTo(w * 0.30f, h * 0.80f, w * 0.30f, h * 0.46f, w * 0.48f, h * 0.44f)
            path.cubicTo(w * 0.70f, h * 0.42f, w * 0.66f, h * 0.18f, w * 0.86f, h * 0.18f)
            measure = PathMeasure(path, false)
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            c.drawColor(0xFFEAF0F6.toInt())
            road.strokeWidth = 5 * d
            var x = w * 0.1f
            while (x < w) { c.drawLine(x, 0f, x - w * 0.04f, h, road); x += w * 0.2f }
            var y = h * 0.15f
            while (y < h) { c.drawLine(0f, y, w, y + h * 0.03f, road); y += h * 0.22f }
            ghost.strokeWidth = 5 * d
            c.drawPath(path, ghost)
            val m = measure ?: return
            part.reset()
            val len = m.length * progress
            m.getSegment(0f, len, part, true)
            line.strokeWidth = 7 * d
            c.drawPath(part, line)
            // pontos: voce, embarque (rosa), destino (verde)
            ring(c, w * 0.14f, h * 0.80f, NAVY)
            ring(c, w * 0.48f, h * 0.44f, PINK)
            ring(c, w * 0.86f, h * 0.18f, GREEN)
            // carrinho na ponta da linha
            m.getPosTan(len, pos, null)
            dot.color = Color.WHITE
            c.drawCircle(pos[0], pos[1], 8 * d, dot)
            dot.color = PINK
            c.drawCircle(pos[0], pos[1], 5.5f * d, dot)
        }

        private fun ring(c: Canvas, x: Float, y: Float, color: Int) {
            dot.color = Color.WHITE
            c.drawCircle(x, y, 10 * d, dot)
            dot.color = color
            c.drawCircle(x, y, 7 * d, dot)
        }
    }

    /** Barras dos ultimos 7 dias crescendo (a de hoje em rosa). */
    class BarsView(ctx: Context) : View(ctx), AnimatedArt {
        private val d = ctx.resources.displayMetrics.density
        private val values = floatArrayOf(0.45f, 0.62f, 0.38f, 0.80f, 0.55f, 0.92f, 0.70f)
        private val days = arrayOf("S", "T", "Q", "Q", "S", "S", "D")
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MUTED; textAlign = Paint.Align.CENTER }
        private var progress = 1f
        private val rect = RectF()

        override fun play() {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1000L
                startDelay = 300L
                interpolator = DecelerateInterpolator(1.4f)
                addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            }.start()
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            txt.textSize = 10.5f * d
            val labelH = 16 * d
            val slot = w / values.size
            val bw = slot * 0.52f
            values.forEachIndexed { i, v ->
                val p = ((progress * 1.4f) - i * 0.06f).coerceIn(0f, 1f)
                val bh = (h - labelH) * v * p
                val cx = slot * i + slot / 2
                bar.color = if (i == values.lastIndex) PINK else NAVY
                bar.alpha = if (i == values.lastIndex) 255 else 215
                rect.set(cx - bw / 2, h - labelH - bh, cx + bw / 2, h - labelH)
                c.drawRoundRect(rect, 5 * d, 5 * d, bar)
                c.drawText(days[i], cx, h - 3 * d, txt)
            }
        }
    }
}
