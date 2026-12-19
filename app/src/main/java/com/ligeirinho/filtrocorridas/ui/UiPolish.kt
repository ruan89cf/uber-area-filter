package com.ligeirinho.filtrocorridas.ui

import android.animation.ArgbEvaluator
import android.animation.LayoutTransition
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDragHandleView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import androidx.core.view.isGone

/**
 * Acabamento visual: cartao principal com fundo claro na cor do estado, selo de estado, linhas do
 * "Termine de configurar" e folha de ajuda. Fonte dos textos: Inter (pesos em Fonts).
 * Sem efeitos (mola, cascata, brilho): o toque usa o ripple padrao do Android.
 */
object UiPolish {

    /** Curva "sai rapido, chega com precisao" usada nas animacoes do app. */
    val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
    val SPRING = OvershootInterpolator(1.35f)

    fun dp(ctx: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    fun color(ctx: Context, res: Int): Int = ContextCompat.getColor(ctx, res)

    /** Icone vetorial pintado com a cor pedida. */
    fun icon(ctx: Context, res: Int, colorRes: Int): Drawable? =
        ContextCompat.getDrawable(ctx, res)?.mutate()?.apply { setTint(color(ctx, colorRes)) }

    /**
     * Fontes do app para textos criados por codigo: Comfortaa, a fonte redonda das imagens de referencia
     * que o dono mandou (escolhida em 28/11/2026). Numeros (R$, km, minutos) ficam na Inter:
     * [number], [numberBold] e [numberOf]. O card flutuante tem as fontes dele (OverlayManager) e nao muda.
     */
    object Fonts {
        fun regular(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.comfortaa) ?: Typeface.DEFAULT
        fun medium(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.comfortaa_medium) ?: Typeface.DEFAULT
        fun semiBold(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.comfortaa_semibold) ?: Typeface.DEFAULT_BOLD
        fun bold(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.comfortaa_bold) ?: Typeface.DEFAULT_BOLD
        /** Numeros em qualquer peso (Inter, algarismos de largura fixa). */
        fun numberOf(ctx: Context, weight: Int): Typeface = ResourcesCompat.getFont(
            ctx,
            when {
                weight >= 700 -> R.font.inter_bold
                weight >= 600 -> R.font.inter_semibold
                weight >= 500 -> R.font.inter_medium
                else -> R.font.inter_regular
            }
        ) ?: Typeface.DEFAULT
        /** Numeros (R$, km, minutos): Inter, com algarismos de largura fixa. */
        fun number(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.inter_semibold) ?: Typeface.DEFAULT_BOLD
        fun numberBold(ctx: Context): Typeface = ResourcesCompat.getFont(ctx, R.font.inter_bold) ?: Typeface.DEFAULT_BOLD
    }

    private fun attr(ctx: Context, attr: Int, fallback: Int): Int = MaterialColors.getColor(ctx, attr, fallback)

    /**
     * Fontes do app para as paginas internas (WebView do mapa, favoritos e ganhos): a pagina pede
     * https://font.local/comfortaa.ttf (textos) e inter-*.ttf (numeros); a resposta sai daqui, sem internet.
     * Retorna null para qualquer outro endereco (o WebView segue normal).
     */
    fun webFont(ctx: Context, request: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? {
        val uri = request?.url ?: return null
        if (uri.host != "font.local") return null
        val resId = when (uri.lastPathSegment) {
            "inter-regular.ttf" -> R.font.inter_regular
            "inter-medium.ttf" -> R.font.inter_medium
            "comfortaa.ttf" -> R.font.comfortaa_variable
            "inter-semibold.ttf" -> R.font.inter_semibold
            "inter-bold.ttf" -> R.font.inter_bold
            else -> return null
        }
        return runCatching {
            android.webkit.WebResourceResponse("font/ttf", null, ctx.resources.openRawResource(resId)).apply {
                responseHeaders = mapOf("Access-Control-Allow-Origin" to "*")
            }
        }.getOrNull()
    }

    /**
     * Antes havia um efeito de "mola" ao tocar; o app usa so o ripple padrao do Android.
     * Mantido para nao mexer em quem chama.
     */
    @Suppress("UNUSED_PARAMETER")
    fun attachSpringTouch(v: View, scaleDown: Float = 0.968f) {
    }

    // ------------------------------------------------------------------
    // Ajuda "?": titulo, o que fazer e uma dica. Curto e direto.
    // ------------------------------------------------------------------

    fun showHelp(activity: Activity, help: HelpCatalog.Help) {
        val ctx = activity
        val sheet = BottomSheetDialog(ctx, R.style.ThemeOverlay_Filtro_HelpSheet)
        val onSurface = attr(ctx, com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        val onSurfaceVar = attr(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY)
        val accent = color(ctx, help.accent.on)
        val accentBg = color(ctx, help.accent.container)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 24f), 0, dp(ctx, 24f), dp(ctx, 24f))
        }
        root.addView(BottomSheetDragHandleView(ctx))

        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(ImageView(ctx).apply {
            setImageResource(help.icon)
            imageTintList = ColorStateList.valueOf(accent)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accentBg)
            }
            val p = dp(ctx, 12f)
            setPadding(p, p, p, p)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 48f), dp(ctx, 48f))
        })
        head.addView(TextView(ctx).apply {
            text = help.title
            setTextColor(onSurface)
            textSize = 20f
            typeface = Fonts.bold(ctx)
            isAccessibilityHeading = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(ctx, 16f)
            }
        })
        root.addView(head)

        root.addView(TextView(ctx).apply {
            text = help.body
            setTextColor(onSurfaceVar)
            textSize = 15.5f
            typeface = Fonts.medium(ctx)
            setLineSpacing(dp(ctx, 5f).toFloat(), 1f)
            setPadding(0, dp(ctx, 20f), 0, 0)
        })

        help.example?.let { ex ->
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(ctx, 20f).toFloat()
                    setColor(accentBg)
                }
                val p = dp(ctx, 16f)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(ctx, 20f)
                }
            }
            box.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_lightbulb)
                imageTintList = ColorStateList.valueOf(accent)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 22f), dp(ctx, 22f))
            })
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(ctx, 12f)
                }
            }
            col.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.help_example)
                setTextColor(accent)
                textSize = 13f
                typeface = Fonts.bold(ctx)
            })
            col.addView(TextView(ctx).apply {
                text = ex
                setTextColor(onSurface)
                textSize = 15f
                typeface = Fonts.medium(ctx)
                setLineSpacing(dp(ctx, 4f).toFloat(), 1f)
                setPadding(0, dp(ctx, 4f), 0, 0)
            })
            box.addView(col)
            root.addView(box)
        }

        val okBtn = MaterialButton(ctx).apply {
            text = ctx.getString(R.string.help_ok)
            minHeight = dp(ctx, 52f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(ctx, 24f)
            }
            setOnClickListener {
                tick(it)
                sheet.dismiss()
            }
        }
        root.addView(okBtn)

        val scroll = android.widget.ScrollView(ctx).apply {
            isFillViewport = true
            addView(root)
        }
        sheet.setContentView(scroll)
        sheet.show()
    }

    private fun helpButton(activity: Activity, help: HelpCatalog.Help): ImageButton =
        ImageButton(activity).apply {
            setImageResource(R.drawable.ic_help)
            val tint = attr(activity, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)
            imageTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(tint, 150))
            setBackgroundResource(R.drawable.bg_icon_ripple)
            val p = dp(activity, 8f)
            setPadding(p, p, p, p)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "${activity.getString(R.string.help_button)}: ${help.title}"
            tooltipText = help.title
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                showHelp(activity, help)
            }
        }

    fun attachHelpButtons(activity: Activity, root: ViewGroup) {
        val res = activity.resources
        val titleKeys = HelpCatalog.headingTitles.entries.associate { (key, id) -> activity.getString(id) to key }

        val switches = mutableListOf<Pair<View, HelpCatalog.Help>>()
        val headings = mutableListOf<Pair<TextView, HelpCatalog.Help>>()
        val fields = mutableListOf<Pair<View, HelpCatalog.Help>>()

        fun walk(v: View) {
            val idName = if (v.id != View.NO_ID) runCatching { res.getResourceEntryName(v.id) }.getOrNull() else null
            val byId = idName?.let { HelpCatalog.items[it] }
            when {
                v is MaterialSwitch && byId != null -> switches += v to byId
                v is TextView && v.isAccessibilityHeading -> titleKeys[v.text.toString()]?.let { key ->
                    HelpCatalog.items[key]?.let { headings += v to it }
                }
                byId != null && v is TextView -> fields += v to byId
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)

        // O "?" fica sempre numa coluna so, na direita do cartao: [chave][?] e [chave ou texto][campo][?].
        val size = dp(activity, 36f)
        // (opcao, view que aparece e some junto com ela)
        val mirrors = mutableListOf<Pair<View, View>>()

        fun markColumn(v: View): View = v.apply { setTag(R.id.help_column, true) }
        fun hasColumn(row: View): Boolean = row is LinearLayout &&
            (0 until row.childCount).any { row.getChildAt(it).getTag(R.id.help_column) == true }
        fun columnLp() = LinearLayout.LayoutParams(size, size).apply { gravity = Gravity.CENTER_VERTICAL }

        /** Opcao sozinha numa coluna vertical: vira a linha [opcao][coluna]. */
        fun wrapInRow(parent: LinearLayout, option: View, column: View): LinearLayout {
            val idx = parent.indexOfChild(option)
            val lp = option.layoutParams
            parent.removeViewAt(idx)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                tag = option.tag
            }
            row.addView(option, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(column, columnLp())
            parent.addView(row, idx, lp)
            return row
        }

        for ((sw, help) in switches) {
            val parent = sw.parent as? LinearLayout ?: continue
            if (parent.orientation == LinearLayout.HORIZONTAL) {
                if (hasColumn(parent)) continue
                val btn = markColumn(helpButton(activity, help))
                parent.addView(btn, columnLp()) // no fim da linha, depois do campo
                mirrors += sw to btn
            } else {
                mirrors += sw to wrapInRow(parent, sw, markColumn(helpButton(activity, help)))
            }
        }

        for ((field, help) in fields) {
            val til = generateSequence(field.parent) { it.parent }.firstOrNull { it is TextInputLayout } as? View ?: continue
            val row = til.parent as? LinearLayout ?: continue
            if (row.orientation == LinearLayout.HORIZONTAL) {
                if (hasColumn(row)) continue
                val btn = markColumn(helpButton(activity, help))
                row.addView(btn, columnLp())
                mirrors += til to btn
            } else {
                mirrors += til to wrapInRow(row, til, markColumn(helpButton(activity, help)))
            }
        }

        for ((title, help) in headings) {
            val textBlock = title.parent as? View ?: continue
            val headerRow = textBlock.parent as? LinearLayout ?: continue
            if (headerRow.orientation != LinearLayout.HORIZONTAL) continue
            headerRow.addView(helpButton(activity, help), headerRow.indexOfChild(textBlock) + 1, columnLp())
        }

        // Mesmo cartao, mesma coluna: a linha de opcao sem "?" ganha um espaco vazio do mesmo tamanho
        // (linha com 2 ou mais campos, como a do combustivel, e formulario: fica com a largura toda)
        fun isOptionRow(v: View): Boolean = when (v) {
            is MaterialSwitch -> true
            is LinearLayout -> v.orientation == LinearLayout.HORIZONTAL && run {
                val kids = (0 until v.childCount).map { v.getChildAt(it) }
                val fieldsInRow = kids.count { it is TextInputLayout }
                fieldsInRow <= 1 && kids.any { it is MaterialSwitch || it is TextInputLayout }
            }
            else -> false
        }
        val boxes = mutableListOf<LinearLayout>()
        fun collect(v: View) {
            if (v is LinearLayout && v.orientation == LinearLayout.VERTICAL) boxes += v
            if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i))
        }
        collect(root)
        for (box in boxes) {
            val rows = (0 until box.childCount).map { box.getChildAt(it) }.filter { isOptionRow(it) }
            if (rows.none { hasColumn(it) }) continue
            for (r in rows) {
                if (hasColumn(r)) continue
                val spacer = markColumn(View(activity))
                if (r is MaterialSwitch) mirrors += r to wrapInRow(box, r, spacer)
                else (r as LinearLayout).addView(spacer, columnLp())
            }
        }

        // A ajuda segue a opcao: opcao escondida = "?" escondido (antes sobrava um "?" solto no cartao)
        fun syncMirrors(): Boolean {
            var changed = false
            for ((target, follower) in mirrors) {
                val want = if (target.isGone) View.GONE else View.VISIBLE
                if (follower.visibility != want) {
                    follower.visibility = want
                    changed = true
                }
            }
            return changed
        }
        syncMirrors()
        if (mirrors.isNotEmpty()) root.viewTreeObserver.addOnPreDrawListener { !syncMirrors() }
    }

    // ------------------------------------------------------------------
    // Cartao principal (estado do filtro)
    // ------------------------------------------------------------------

    enum class HeroState { ON, PAUSED, OFF, ATTENTION }

    /** Cores do cartao principal: fundo claro, cor forte (botao redondo, item escolhido) e texto. */
    data class HeroColors(val bg: Int, val strong: Int, val fg: Int)

    fun heroColors(ctx: Context, s: HeroState): HeroColors = when (s) {
        HeroState.ON -> HeroColors(color(ctx, R.color.hero_on_bg), color(ctx, R.color.hero_on_strong), color(ctx, R.color.hero_on_fg))
        HeroState.PAUSED -> HeroColors(color(ctx, R.color.hero_pause_bg), color(ctx, R.color.hero_pause_strong), color(ctx, R.color.hero_pause_fg))
        HeroState.ATTENTION -> HeroColors(color(ctx, R.color.hero_warn_bg), color(ctx, R.color.hero_warn_strong), color(ctx, R.color.hero_warn_fg))
        HeroState.OFF -> HeroColors(color(ctx, R.color.hero_off_bg), color(ctx, R.color.hero_off_strong), color(ctx, R.color.hero_off_fg))
    }

    private var heroBg: Int? = null
    private var heroAnimator: ValueAnimator? = null

    /** Fundo do cartao principal: cor clara do estado (troca suave entre estados), sem borda. */
    fun paintHeroBackground(target: View, cornerRadiusPx: Float, s: HeroState) {
        val to = heroColors(target.context, s).bg
        val drawable = (target.background as? GradientDrawable) ?: GradientDrawable().apply {
            cornerRadius = cornerRadiusPx
            setColor(to)
        }.also { target.background = it }
        drawable.cornerRadius = cornerRadiusPx
        val from = heroBg ?: to
        heroBg = to
        heroAnimator?.cancel()
        if (from == to) {
            drawable.setColor(to)
            return
        }
        val ev = ArgbEvaluator()
        heroAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            interpolator = EASE
            addUpdateListener { a -> drawable.setColor(ev.evaluate(a.animatedValue as Float, from, to) as Int) }
            start()
        }
    }

    /** Chave escondida do cartao principal: mesmas cores das outras chaves do app. */
    @Suppress("UNUSED_PARAMETER")
    fun styleHeroSwitch(sw: MaterialSwitch) {
    }

    // ------------------------------------------------------------------
    // Selo de estado no topo
    // ------------------------------------------------------------------

    fun paintStatusChip(tv: TextView, s: HeroState) {
        val ctx = tv.context
        val (fg, bg, label) = when (s) {
            HeroState.ON -> Triple(R.color.st_ok, R.color.st_ok_container, R.string.top_status_on)
            HeroState.PAUSED -> Triple(R.color.st_warn, R.color.st_warn_container, R.string.top_status_paused)
            HeroState.ATTENTION -> Triple(R.color.st_attn, R.color.st_attn_container, R.string.top_status_attention)
            HeroState.OFF -> Triple(R.color.st_bad, R.color.st_bad_container, R.string.top_status_off)
        }
        tv.text = ctx.getString(label)
        tv.setTextColor(color(ctx, fg))
        tv.backgroundTintList = ColorStateList.valueOf(color(ctx, bg))
        val dot = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color(ctx, fg))
            setSize(dp(ctx, 8f), dp(ctx, 8f))
        }
        tv.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
    }

    // ------------------------------------------------------------------
    // "Termine de configurar": uma linha por item, com o botao que resolve
    // ------------------------------------------------------------------

    data class LevelStyle(val fg: Int, val bg: Int, val icon: Int)

    fun levelStyle(level: SetupChecks.Level): LevelStyle = when (level) {
        SetupChecks.Level.OK -> LevelStyle(R.color.st_ok, R.color.st_ok_container, R.drawable.ic_check)
        SetupChecks.Level.WARN -> LevelStyle(R.color.st_warn, R.color.st_warn_container, R.drawable.ic_warning)
        SetupChecks.Level.BAD -> LevelStyle(R.color.st_bad, R.color.st_bad_container, R.drawable.ic_error)
        SetupChecks.Level.OFF -> LevelStyle(R.color.st_off, R.color.st_off_container, R.drawable.ic_power)
    }

    fun healthRow(ctx: Context, check: SetupChecks.Check, showDivider: Boolean, onFix: (SetupChecks.Fix) -> Unit): View {
        val st = levelStyle(check.level)
        val fg = color(ctx, st.fg)
        val onSurface = attr(ctx, com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        val onSurfaceVar = attr(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY)
        val outline = attr(ctx, com.google.android.material.R.attr.colorOutlineVariant, Color.LTGRAY)

        val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        if (showDivider) wrap.addView(View(ctx).apply {
            setBackgroundColor(ColorUtils.setAlphaComponent(outline, 180))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1f)).apply {
                marginStart = dp(ctx, 52f)
            }
        })
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(ctx, 12f), 0, dp(ctx, 12f))
        }
        row.addView(ImageView(ctx).apply {
            setImageResource(st.icon)
            imageTintList = ColorStateList.valueOf(fg)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color(ctx, st.bg))
            }
            val p = dp(ctx, 8f)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 38f), dp(ctx, 38f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(ctx, 14f)
                marginEnd = dp(ctx, 8f)
            }
        }
        col.addView(TextView(ctx).apply {
            text = check.title
            setTextColor(onSurface)
            textSize = 15.5f
            typeface = Fonts.bold(ctx)
        })
        col.addView(TextView(ctx).apply {
            val sb = SpannableStringBuilder(check.detail)
            val lead = listOf("Falta isso:", "Recomendado:").firstOrNull { check.detail.startsWith(it) }
            if (lead != null) {
                sb.setSpan(ForegroundColorSpan(fg), 0, lead.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(Typeface.BOLD), 0, lead.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            text = sb
            setTextColor(onSurfaceVar)
            textSize = 13.5f
            typeface = Fonts.medium(ctx)
            setLineSpacing(dp(ctx, 3f).toFloat(), 1f)
            setPadding(0, dp(ctx, 3f), 0, 0)
        })
        row.addView(col)
        val fix = check.fix
        if (fix != null && check.level != SetupChecks.Level.OK) {
            val btn = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonStyle).apply {
                elevation = 0f
                stateListAnimator = null
                text = check.fixLabel
                setTextColor(fg)
                backgroundTintList = ColorStateList.valueOf(color(ctx, st.bg))
                minHeight = dp(ctx, 38f)
                minimumHeight = dp(ctx, 38f)
                insetTop = 0
                insetBottom = 0
                textSize = 13.5f
                setPadding(dp(ctx, 16f), 0, dp(ctx, 16f), 0)
                setOnClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onFix(fix)
                }
            }
            row.addView(btn)
            row.isClickable = true
            row.isFocusable = true
            row.setBackgroundResource(TypedValue().also {
                ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
            }.resourceId)
            row.setOnClickListener { onFix(fix) }
        }
        row.contentDescription = "${check.title}. ${check.detail}"
        wrap.addView(row)
        return wrap
    }

    // ------------------------------------------------------------------
    // Movimento
    // ------------------------------------------------------------------

    /** Entrada discreta: um fade curto, tudo junto (sem deslizar, sem escala, sem cascata). */
    fun animateEntrance(views: List<View>) = animateDirectionalEntrance(views, direction = 0)

    @Suppress("UNUSED_PARAMETER")
    fun animateDirectionalEntrance(views: List<View>, direction: Int) {
        views.forEach { v ->
            v.animate().cancel()
            v.translationX = 0f
            v.translationY = 0f
            v.scaleX = 1f
            v.scaleY = 1f
            v.alpha = 0f
            v.animate().alpha(1f).setStartDelay(0).setDuration(160).setInterpolator(EASE).start()
        }
    }

    fun rotateArrow(v: View, expanded: Boolean) {
        v.animate().rotation(if (expanded) 180f else 0f).setDuration(240).setInterpolator(EASE).start()
    }

    fun smoothExpand(group: ViewGroup) {
        group.layoutTransition = LayoutTransition().apply {
            enableTransitionType(LayoutTransition.CHANGING)
            setDuration(240)
            setInterpolator(LayoutTransition.CHANGING, EASE)
        }
    }

    fun tick(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
}
