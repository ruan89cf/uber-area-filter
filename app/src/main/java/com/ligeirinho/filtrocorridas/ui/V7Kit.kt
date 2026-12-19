package com.ligeirinho.filtrocorridas.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.ligeirinho.filtrocorridas.R
import kotlin.math.roundToInt

/**
 * Pecas da interface V7 (design/prototipo_v7_ligeirinho.html).
 *
 * Cada medida aqui e a mesma do CSS do prototipo (1 px do prototipo = 1 dp no celular) e cada cor vem de
 * res/values/colors_v7.xml (e values-night para o tema escuro). As telas montam as linhas com estas funcoes,
 * entao trocar um detalhe aqui muda o app inteiro de uma vez.
 */
internal class V7(val ctx: Context) {

    private fun col(res: Int) = ContextCompat.getColor(ctx, res)

    val cBg = col(R.color.v7_bg)
    val cCard = col(R.color.v7_card)
    val cElev = col(R.color.v7_elev)
    val cDock = col(R.color.v7_dock)
    val cBorder = col(R.color.v7_border)
    val cBorderStrong = col(R.color.v7_border_strong)
    val cText = col(R.color.v7_text)
    val cMuted = col(R.color.v7_muted)
    val cOk = col(R.color.v7_ok)
    val cOkFill = col(R.color.v7_ok_fill)
    val cOkSoft = col(R.color.v7_ok_soft)
    val cOkBorder = col(R.color.v7_ok_border)
    val cWarn = col(R.color.v7_warn)
    val cWarnFill = col(R.color.v7_warn_fill)
    val cWarnSoft = col(R.color.v7_warn_soft)
    val cWarnBorder = col(R.color.v7_warn_border)
    val cBad = col(R.color.v7_bad)
    val cBadFill = col(R.color.v7_bad_fill)
    val cBadSoft = col(R.color.v7_bad_soft)
    val cBadBorder = col(R.color.v7_bad_border)
    val cInter = col(R.color.v7_inter)
    val cInterSoft = col(R.color.v7_inter_soft)
    val cPink = col(R.color.v7_pink)
    val cTrack = col(R.color.v7_track)
    val cPrimary = col(R.color.v7_primary)
    val cPrimaryFill = col(R.color.v7_primary_fill)
    val cPrimarySoft = col(R.color.v7_primary_soft)
    val cPrimaryBorder = col(R.color.v7_primary_border)
    val cToastBg = col(R.color.v7_toast_bg)
    val cToastFg = col(R.color.v7_toast_fg)
    val cToastLink = col(R.color.v7_toast_link)

    val isNight: Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private val dm = ctx.resources.displayMetrics
    fun dp(v: Float): Int = (v * dm.density).roundToInt()
    fun dp(v: Int): Int = dp(v.toFloat())
    fun dpf(v: Float): Float = v * dm.density

    // ---------------------------------------------------------------- texto

    private val fRegular by lazy { UiPolish.Fonts.regular(ctx) }
    private val fMedium by lazy { UiPolish.Fonts.medium(ctx) }
    private val fSemi by lazy { UiPolish.Fonts.semiBold(ctx) }
    private val fBold by lazy { UiPolish.Fonts.bold(ctx) }

    /** Peso do CSS -> Comfortaa, a fonte dos textos (800 e 900 viram o negrito 700, o mais forte que ela tem). */
    fun font(weight: Int): Typeface = when {
        weight >= 700 -> fBold
        weight >= 600 -> fSemi
        weight >= 500 -> fMedium
        else -> fRegular
    }

    private val nRegular by lazy { UiPolish.Fonts.numberOf(ctx, 400) }
    private val nMedium by lazy { UiPolish.Fonts.numberOf(ctx, 500) }
    private val nSemi by lazy { UiPolish.Fonts.numberOf(ctx, 600) }
    private val nBold by lazy { UiPolish.Fonts.numberOf(ctx, 700) }

    /** Numeros (R$, km, %, horas): Inter, que le mais rapido e tem algarismos de largura fixa. */
    fun numFont(weight: Int): Typeface = when {
        weight >= 700 -> nBold
        weight >= 600 -> nSemi
        weight >= 500 -> nMedium
        else -> nRegular
    }

    fun tv(
        text: CharSequence?,
        sp: Float,
        weight: Int = 400,
        color: Int = cText,
        line: Float = 0f,
        tnum: Boolean = false,
        letter: Float = 0f,
        maxLines: Int = 0,
        gravity: Int = Gravity.NO_GRAVITY
    ): TextView = V7Text(ctx).apply {
        accentRoom = !tnum
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        // tnum = numero (a classe .tnum do prototipo): Inter; o resto e texto: Comfortaa
        typeface = if (tnum) numFont(weight) else font(weight)
        setTextColor(color)
        includeFontPadding = false
        if (line > 0f) {
            val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, dm)
            lineHeight = (px * line).roundToInt()
        }
        if (tnum) fontFeatureSettings = "tnum"
        if (letter != 0f) letterSpacing = letter
        if (maxLines > 0) {
            this.maxLines = maxLines
            ellipsize = TextUtils.TruncateAt.END
        }
        if (gravity != Gravity.NO_GRAVITY) this.gravity = gravity
    }

    // ------------------------------------------------------------- layouts

    fun vbox(): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    fun hbox(center: Boolean = true): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        if (center) gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(
        w: Int = ViewGroup.LayoutParams.MATCH_PARENT,
        h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        weight: Float = 0f,
        top: Int = 0,
        bottom: Int = 0,
        start: Int = 0,
        end: Int = 0,
        gravity: Int = -1
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight).apply {
        topMargin = top
        bottomMargin = bottom
        marginStart = start
        marginEnd = end
        if (gravity != -1) this.gravity = gravity
    }

    fun shape(color: Int, radius: Float, stroke: Int? = null, strokeW: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dpf(radius)
            if (stroke != null) setStroke(dp(strokeW).coerceAtLeast(1), stroke)
        }

    fun oval(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    /** Resposta ao toque (ondinha) no formato do componente. */
    fun ripple(radius: Float): RippleDrawable {
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dpf(radius)
        }
        val rippleColor = (cText and 0x00FFFFFF) or (0x1F shl 24)
        return RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask)
    }

    fun pressable(v: View, radius: Float, onClick: () -> Unit) {
        v.foreground = ripple(radius)
        v.isClickable = true
        v.isFocusable = true
        v.setOnClickListener {
            UiPolish.tick(it)
            onClick()
        }
    }

    fun icon(res: Int, size: Float, tint: Int): ImageView = ImageView(ctx).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    fun gap(h: Float): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    fun divider(): View = View(ctx).apply {
        setBackgroundColor(cBorder)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        tag = TAG_DIVIDER
    }

    /** Pilha vertical com espaco fixo entre os itens (o "gap" do CSS). */
    fun stack(gapDp: Float, vararg views: View?): LinearLayout = vbox().apply {
        var first = true
        for (v in views) {
            if (v == null) continue
            addView(v, lp(top = if (first) 0 else dp(gapDp)))
            first = false
        }
    }

    // ----------------------------------------------------- estrutura da tela

    /** Corpo da aba: margens de 16dp e 18dp entre as secoes (.pad). */
    fun pad(vararg sections: View?): LinearLayout = stack(18f, *sections).apply {
        setPadding(dp(16), dp(6), dp(16), dp(28))
    }

    fun pageHeader(title: String, sub: String?, right: View? = null): LinearLayout = hbox().apply {
        minimumHeight = dp(52)
        setPadding(dp(16), dp(4), dp(16), dp(6))
        val texts = vbox()
        texts.addView(tv(title, 24f, 800, cText, letter = -0.02f).apply {
            isAccessibilityHeading = true
        })
        if (sub != null) texts.addView(tv(sub, 13f, 400, cMuted), lp(top = dp(2)))
        addView(texts, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (right != null) addView(right)
    }

    fun secHeader(title: String, right: View? = null): LinearLayout = hbox().apply {
        minimumHeight = dp(32)
        setPadding(dp(4), 0, dp(4), 0)
        addView(
            tv(title.uppercase(), 12.5f, 800, cMuted, letter = 0.06f).apply { isAccessibilityHeading = true },
            lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        if (right != null) addView(right)
    }

    fun section(title: String, right: View?, vararg body: View?): LinearLayout =
        stack(8f, secHeader(title, right), *body)

    fun link(text: String, iconRes: Int = R.drawable.v7_ic_chevron_right, onClick: () -> Unit): LinearLayout =
        hbox().apply {
            minimumHeight = dp(40)
            setPadding(dp(4), 0, dp(4), 0)
            addView(tv(text, 13.5f, 700, cPrimary))
            addView(icon(iconRes, 16f, cPrimary), lp(dp(16), dp(16), start = dp(2)))
            pressable(this, 10f, onClick)
        }

    fun card(): LinearLayout = vbox().apply {
        background = shape(cCard, 20f, cBorder)
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
    }

    /**
     * Adiciona linhas num cartao com a linha fina entre elas (.row + .row e .note-in no CSS).
     * Itens marcados como [TAG_NO_RULE] (ex.: botoes no pe do cartao) entram sem a linha.
     */
    fun LinearLayout.rows(vararg items: View?): LinearLayout {
        for (v in items) {
            if (v == null) continue
            val hasRuleAbove = childCount > 0 && v.tag != TAG_NO_RULE &&
                getChildAt(childCount - 1).tag != TAG_NO_RULE_BELOW
            if (hasRuleAbove) addView(divider())
            addView(v, lp())
        }
        return this
    }

    fun cardOf(vararg items: View?): LinearLayout = card().apply { rows(*items) }

    // ------------------------------------------------------------- linhas

    fun row(
        title: CharSequence,
        sub: CharSequence? = null,
        trailing: View? = null,
        lead: View? = null,
        titleColor: Int = cText,
        onClick: (() -> Unit)? = null
    ): LinearLayout = hbox().apply {
        minimumHeight = dp(60)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        if (lead != null) addView(lead, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, end = dp(12)))
        val main = vbox()
        main.addView(tv(title, 14.5f, 700, titleColor, line = 1.3f))
        if (sub != null) main.addView(tv(sub, 12.5f, 400, cMuted, line = 1.4f), lp(top = dp(2)))
        addView(main, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, start = dp(12)))
        if (onClick != null) pressable(this, 0f, onClick)
    }

    /**
     * Linha com a chave: a linha inteira liga e desliga (o mesmo que tocar na chave).
     * [legacy] e a chave antiga (escondida) que guarda o comportamento: salvar, validar, avisos.
     * A chave desenhada aqui so mostra o estado dela e, ao tocar, aciona a antiga.
     */
    fun switchRow(
        title: CharSequence,
        sub: CharSequence?,
        legacy: MaterialSwitch,
        extra: View? = null,
        lead: View? = null
    ): LinearLayout {
        val sw = V7Switch(ctx).apply {
            setChecked(legacy.isChecked, animate = false)
            isEnabled = legacy.isEnabled
            contentDescription = title
            onToggle = { if (legacy.isEnabled) legacy.performClick() }
        }
        val trailing = if (extra == null) sw else hbox().apply {
            addView(extra)
            addView(sw, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, start = dp(12)))
        }
        return row(title, sub, trailing, lead).apply {
            pressable(this, 0f) { if (sw.isEnabled) sw.performClick() }
        }
    }

    /** Linha com um valor ("R$ 30/h") que abre o teclado numerico. */
    fun valueRow(title: CharSequence, sub: CharSequence?, value: String, enabled: Boolean = true, lead: View? = null, onClick: () -> Unit): LinearLayout =
        row(title, sub, valueBtn(value, enabled, onClick = onClick), lead)

    fun navRow(
        title: CharSequence,
        sub: CharSequence?,
        lead: View? = null,
        subView: View? = null,
        titleColor: Int = cText,
        trailingExtra: View? = null,
        onClick: () -> Unit
    ): LinearLayout =
        hbox().apply {
            minimumHeight = dp(60)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            if (lead != null) addView(lead, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, end = dp(12)))
            val main = vbox()
            main.addView(tv(title, 14.5f, 700, titleColor, line = 1.3f))
            if (sub != null) main.addView(tv(sub, 12.5f, 400, cMuted, line = 1.4f), lp(top = dp(2)))
            if (subView != null) main.addView(subView, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, top = dp(2)))
            addView(main, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (trailingExtra != null) addView(trailingExtra, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, start = dp(8)))
            addView(icon(R.drawable.v7_ic_chevron_right, 18f, cMuted), lp(dp(18), dp(18), start = dp(if (trailingExtra != null) 8 else 12)))
            pressable(this, 0f, onClick)
        }

    fun leadIcon(res: Int, bg: Int = cPrimarySoft, fg: Int = cPrimary, size: Float = 40f, radius: Float = 12f, iconSize: Float = 18f): FrameLayout =
        FrameLayout(ctx).apply {
            background = shape(bg, radius)
            addView(icon(res, iconSize, fg), FrameLayout.LayoutParams(dp(iconSize), dp(iconSize), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            minimumWidth = dp(size)
            minimumHeight = dp(size)
        }

    fun noteIn(text: CharSequence, iconRes: Int = R.drawable.v7_ic_info): LinearLayout = hbox(center = false).apply {
        setPadding(dp(16), dp(12), dp(16), dp(12))
        setBackgroundColor(cElev)
        addView(icon(iconRes, 16f, cMuted), lp(dp(16), dp(16), top = dp(1)))
        addView(tv(text, 12.5f, 400, cMuted, line = 1.45f), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, start = dp(8)))
    }

    fun note(text: CharSequence, iconRes: Int? = R.drawable.v7_ic_info): LinearLayout = hbox(center = false).apply {
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = shape(cElev, 12f)
        if (iconRes != null) addView(icon(iconRes, 16f, cMuted), lp(dp(16), dp(16), top = dp(1), end = dp(8)))
        addView(tv(text, 12.5f, 400, cMuted, line = 1.45f), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    fun hint(text: CharSequence): TextView = tv(text, 12.5f, 400, cMuted, line = 1.45f).apply {
        setPadding(dp(4), dp(2), dp(4), 0)
    }

    // ------------------------------------------------------------- controles

    /**
     * Valor tocavel (.val). [enabled] = false deixa apagado e sem toque (regra desligada);
     * [offLook] deixa apagado mas tocavel (ex.: "Livre" que abre o teclado).
     */
    fun valueBtn(text: String, enabled: Boolean = true, offLook: Boolean = false, onClick: () -> Unit): TextView {
        val looksOn = enabled && !offLook
        return tv(text, 14f, 800, if (looksOn) cPrimary else cMuted, tnum = true, gravity = Gravity.CENTER).apply {
            minWidth = dp(64)
            minimumWidth = dp(64)
            height = dp(40)
            setPadding(dp(12), 0, dp(12), 0)
            maxLines = 1
            background = if (looksOn) shape(cPrimarySoft, 12f, cPrimaryBorder) else shape(cElev, 12f, cBorder)
            isEnabled = enabled
            if (enabled) pressable(this, 12f, onClick)
        }
    }

    /** Chave nova (sem chave antiga por tras), ex.: regras dentro do editor de proposta. */
    fun newSwitch(checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit): V7Switch =
        V7Switch(ctx).apply {
            setChecked(checked, animate = false)
            isEnabled = enabled
            onToggle = onChange
        }

    /**
     * Grupo de escolha (.seg): o escolhido fica branco com contorno azul.
     * [accent] troca o azul por outra cor (ex.: o roxo de "entre zonas").
     */
    fun segmented(
        labels: List<CharSequence>,
        selected: Int,
        icons: List<Int?>? = null,
        accent: Int = cPrimary,
        accentBorder: Int = cPrimaryBorder,
        onSelect: (Int) -> Unit
    ): LinearLayout =
        hbox().apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = shape(cElev, 14f, cBorder)
            labels.forEachIndexed { i, label ->
                val on = i == selected
                val fg = if (on) accent else cMuted
                val b = hbox().apply {
                    gravity = Gravity.CENTER
                    minimumHeight = dp(40)
                    setPadding(dp(6), dp(4), dp(6), dp(4))
                    background = if (on) shape(cCard, 10f, accentBorder, 1.5f) else null
                    icons?.getOrNull(i)?.let { addView(icon(it, 18f, fg), lp(dp(18), dp(18), end = dp(5))) }
                    addView(tv(label, 13.5f, 700, fg, line = 1.15f, gravity = Gravity.CENTER))
                    contentDescription = label
                    isSelected = on
                    pressable(this, 10f) { if (!on) onSelect(i) }
                }
                addView(b, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f, start = if (i > 0) dp(4) else 0))
            }
        }

    fun chip(text: CharSequence, on: Boolean, iconRes: Int? = null, onClick: () -> Unit): LinearLayout = hbox().apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(40)
        setPadding(dp(14), 0, dp(14), 0)
        background = if (on) shape(cPrimarySoft, 20f, cPrimary) else shape(cCard, 20f, cBorder)
        val fg = if (on) cPrimary else cMuted
        if (iconRes != null) addView(icon(iconRes, 16f, fg), lp(dp(16), dp(16), end = if (text.isNotEmpty()) dp(6) else 0))
        if (text.isNotEmpty()) addView(tv(text, 13.5f, 700, fg, maxLines = 1))
        isSelected = on
        pressable(this, 20f, onClick)
    }

    /** Fileira de chips que rola para o lado (.chips). */
    fun chipsScroll(chips: List<View>): HorizontalScrollView = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipToPadding = false
        val row = hbox()
        chips.forEachIndexed { i, c -> row.addView(c, lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40), start = if (i > 0) dp(8) else 0)) }
        addView(row)
    }

    /** Chips que quebram linha (.chips.wrap). */
    fun chipsWrap(chips: List<View>): ChipGroup = ChipGroup(ctx).apply {
        chipSpacingHorizontal = dp(8)
        chipSpacingVertical = dp(8)
        isSingleLine = false
        chips.forEach { addView(it, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))) }
    }

    /** Chips centralizados numa linha so (atalhos do teclado). */
    fun chipsCenter(chips: List<View>): LinearLayout = hbox().apply {
        gravity = Gravity.CENTER
        chips.forEachIndexed { i, c -> addView(c, lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40), start = if (i > 0) dp(8) else 0)) }
    }

    enum class Btn { PRIMARY, TONAL, GHOST, DANGER, DANGER_FILL, TEXT_DANGER }

    fun button(text: String, kind: Btn, small: Boolean = false, iconRes: Int? = null, enabled: Boolean = true, onClick: () -> Unit): LinearLayout =
        hbox().apply {
            gravity = Gravity.CENTER
            val radius = if (small) 12f else 14f
            minimumHeight = dp(if (kind == Btn.TEXT_DANGER) 44f else if (small) 40f else 48f)
            setPadding(dp(if (small) 14f else 18f), dp(6), dp(if (small) 14f else 18f), dp(6))
            val (bgCol, fg, stroke) = when (kind) {
                Btn.PRIMARY -> Triple(cPrimaryFill, Color.WHITE, null)
                Btn.TONAL -> Triple(cPrimarySoft, cPrimary, cPrimaryBorder)
                Btn.GHOST -> Triple(cElev, cText, cBorder)
                Btn.DANGER -> Triple(cBadSoft, cBad, cBadBorder)
                Btn.DANGER_FILL -> Triple(cBadFill, Color.WHITE, null)
                Btn.TEXT_DANGER -> Triple(Color.TRANSPARENT, cBad, null)
            }
            background = shape(bgCol, radius, stroke)
            if (iconRes != null) addView(icon(iconRes, 18f, fg), lp(dp(18), dp(18), end = dp(8)))
            addView(tv(text, if (small) 13.5f else 14.5f, 800, fg, gravity = Gravity.CENTER, maxLines = 2))
            contentDescription = text
            isEnabled = enabled
            if (enabled) pressable(this, radius, onClick) else alpha = if (kind == Btn.PRIMARY) 0.4f else 0.45f
        }

    enum class Tone { OK, BAD, WARN, PRI, MUT, INTER }

    fun toneColors(t: Tone): Pair<Int, Int> = when (t) {
        Tone.OK -> cOkSoft to cOk
        Tone.BAD -> cBadSoft to cBad
        Tone.WARN -> cWarnSoft to cWarn
        Tone.PRI -> cPrimarySoft to cPrimary
        Tone.MUT -> cElev to cMuted
        Tone.INTER -> cInterSoft to cInter
    }

    fun badge(text: CharSequence, tone: Tone, iconRes: Int? = null, iconSize: Float = 12f): LinearLayout = hbox().apply {
        val (bgCol, fg) = toneColors(tone)
        setPadding(dp(8), dp(3), dp(8), dp(3))
        background = shape(bgCol, 8f)
        if (iconRes != null) addView(icon(iconRes, iconSize, fg), lp(dp(iconSize), dp(iconSize), end = dp(4)))
        addView(tv(text, 12f, 800, fg, tnum = true, maxLines = 1))
    }

    fun badges(vararg items: View?): ChipGroup = ChipGroup(ctx).apply {
        chipSpacingHorizontal = dp(6)
        chipSpacingVertical = dp(6)
        items.filterNotNull().forEach { addView(it) }
    }

    // ------------------------------------------------------------ campos

    fun field(value: String, hint: String, onChange: (String) -> Unit): EditText = EditText(ctx).apply {
        setText(value)
        this.hint = hint
        setHintTextColor(cMuted)
        setTextColor(cText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = font(600)
        includeFontPadding = false
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setPadding(dp(14), 0, dp(14), 0)
        height = dp(50)
        val normal = shape(cElev, 14f, cBorderStrong, 1.5f)
        val focused = shape(cElev, 14f, cPrimary, 1.5f)
        background = normal
        setOnFocusChangeListener { _, has -> background = if (has) focused else normal }
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = onChange(s?.toString().orEmpty())
        })
    }

    /** Ja abre o teclado no campo, como o "data-autofocus" do prototipo. */
    fun focusNow(field: EditText) {
        field.post {
            field.requestFocus()
            field.setSelection(field.text.length)
            (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.showSoftInput(field, 0)
        }
    }

    fun label(text: String): TextView = tv(text, 12.5f, 800, cMuted).apply { setPadding(dp(2), 0, dp(2), dp(6)) }

    companion object {
        const val TAG_DIVIDER = "v7_divider"
        const val TAG_NO_RULE = "v7_no_rule"
        const val TAG_NO_RULE_BELOW = "v7_no_rule_below"
    }
}

/**
 * Folha que sobe de baixo (bottom sheet) no visual do V7: alca, titulo de 18sp, cantos de 26dp no topo.
 * [build] monta o conteudo; [render] remonta mantendo a rolagem (ex.: depois de ligar uma chave).
 * Abrir uma folha a partir de outra esconde a de baixo e mostra de novo quando a de cima fecha (como no prototipo).
 */
internal class V7Sheet(val activity: Activity, private val build: V7Sheet.(LinearLayout) -> Unit) {
    val v = V7(activity)
    val dialog = BottomSheetDialog(activity, R.style.ThemeOverlay_Filtro_V7Sheet)
    private val content = v.vbox()
    private val scroll = NestedScrollView(activity).apply { isFillViewport = false }
    private var parentSheet: V7Sheet? = null
    var reopenParent = true
    var onClosed: (() -> Unit)? = null

    init {
        val root = v.vbox().apply {
            background = GradientDrawable().apply {
                setColor(v.cCard)
                val r = v.dpf(26f)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(v.dp(1), v.cBorderStrong)
            }
            setPadding(v.dp(16), v.dp(10), v.dp(16), 0)
        }
        root.addView(View(activity).apply {
            background = v.shape(v.cBorderStrong, 2f)
        }, v.lp(v.dp(40), v.dp(4), gravity = Gravity.CENTER_HORIZONTAL, bottom = v.dp(14)))
        content.setPadding(0, 0, 0, v.dp(22))
        scroll.addView(content)
        root.addView(scroll, v.lp())
        dialog.setContentView(root)
        dialog.window?.setDimAmount(if (v.isNight) 0.62f else 0.52f)
        // A folha sobe junto com o teclado (o jeito novo, por insets, nao funciona igual em todas as versoes)
        @Suppress("DEPRECATION")
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.behavior.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
            maxHeight = (activity.resources.displayMetrics.heightPixels * 0.9f).roundToInt()
        }
        dialog.setOnDismissListener {
            onClosed?.invoke()
            val p = parentSheet
            if (p != null && reopenParent && !activity.isFinishing) p.reshow()
        }
        render()
    }

    fun render() {
        val y = scroll.scrollY
        content.removeAllViews()
        build(content)
        if (y > 0) scroll.post { scroll.scrollTo(0, y) }
    }

    fun show(): V7Sheet {
        dialog.show()
        return this
    }

    /** Fecha esta folha (a de baixo volta a aparecer). */
    fun close() = dialog.dismiss()

    /** Fecha esta folha e todas as de baixo. */
    fun closeAll() {
        reopenParent = false
        parentSheet?.closeAll()
        dialog.dismiss()
    }

    fun openChild(child: V7Sheet) {
        child.parentSheet = this
        dialog.hide()
        child.show()
    }

    private fun reshow() {
        render()
        dialog.show()
    }

    /** Aviso rapido por cima desta folha (o da tela principal ficaria escondido atras dela). */
    fun toast(msg: String, undo: (() -> Unit)? = null, warn: Boolean = false) {
        val host = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.container) ?: return
        V7Toast.show(host, msg, undo, warn, bottomDp = 28f)
    }

    /** Titulo e explicacao da folha (h3 + .sub). */
    fun title(parent: LinearLayout, title: CharSequence, sub: CharSequence? = null) {
        parent.addView(v.tv(title, 18f, 800, v.cText, letter = -0.01f))
        if (sub != null) parent.addView(v.tv(sub, 13f, 400, v.cMuted, line = 1.45f), v.lp(top = v.dp(4)))
    }

    /** Titulo de grupo dentro da folha (.grp-t). */
    fun group(parent: LinearLayout, title: String, right: View? = null) {
        val row = v.hbox()
        row.addView(v.tv(title.uppercase(), 12f, 800, v.cMuted, letter = 0.06f))
        if (right != null) row.addView(right, v.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, start = v.dp(8)))
        parent.addView(row, v.lp(top = v.dp(18), bottom = v.dp(8), start = v.dp(4), end = v.dp(4)))
    }

    /** Dois botoes lado a lado (.btns.two). */
    fun twoButtons(parent: LinearLayout, left: View, right: View, topDp: Float = 16f) {
        val row = v.hbox()
        row.addView(left, v.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(right, v.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f, start = v.dp(8)))
        parent.addView(row, v.lp(top = v.dp(topDp)))
    }
}

/** Aviso rapido no pe da tela (o "toast" do prototipo), com "Desfazer" quando da para voltar atras. */
internal object V7Toast {
    private var current: View? = null
    private val hideRunnable = Runnable { dismissNow() }

    fun show(host: FrameLayout, msg: String, undo: (() -> Unit)? = null, warn: Boolean = false, bottomDp: Float = 12f) {
        dismissNow()
        val v = V7(host.context)
        val box = v.hbox().apply {
            background = v.shape(v.cToastBg, 14f)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            elevation = v.dpf(10f)
            minimumHeight = v.dp(48)
        }
        if (warn) box.addView(View(host.context).apply { setBackgroundColor(0xFFF59E0B.toInt()) }, v.lp(v.dp(4), ViewGroup.LayoutParams.MATCH_PARENT))
        val inner = v.hbox().apply { setPadding(v.dp(14), v.dp(12), v.dp(14), v.dp(12)) }
        inner.addView(v.tv(msg, 13.5f, 600, v.cToastFg, line = 1.4f), v.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (undo != null) {
            inner.addView(v.tv("Desfazer", 13.5f, 800, v.cToastLink, gravity = Gravity.CENTER).apply {
                minHeight = v.dp(36)
                setPadding(v.dp(6), 0, v.dp(6), 0)
                setOnClickListener {
                    dismissNow()
                    undo()
                }
            }, v.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, start = v.dp(10)))
        }
        box.addView(inner, v.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(v.dp(12), 0, v.dp(12), v.dp(bottomDp))
        }
        host.addView(box, lp)
        box.translationY = v.dpf(28f)
        box.alpha = 0f
        box.animate().translationY(0f).alpha(1f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
        current = box
        box.postDelayed(hideRunnable, if (undo != null) 6000L else 3000L)
    }

    fun dismissNow() {
        val c = current ?: return
        c.removeCallbacks(hideRunnable)
        (c.parent as? ViewGroup)?.removeView(c)
        current = null
    }
}

/**
 * Texto do kit V7. Na Comfortaa, o acento das maiusculas (Á, É, Ã, Ô...) sobe ate 1,06 da altura da letra,
 * mas a fonte so reserva 0,88 em cima; com includeFontPadding desligado o Android corta o acento
 * ("ÁREA" vira "AREA"). Quando o texto tem uma dessas letras, a folga que falta entra sozinha no espaco
 * de cima, somada a qualquer setPadding de quem usa o texto. Numeros (Inter) nao precisam: [accentRoom] = false.
 */
internal class V7Text(ctx: Context) : TextView(ctx) {
    var accentRoom = true
    private var ready = false
    private var baseTop = 0
    private var room = 0

    init {
        ready = true
    }

    private fun needed(): Int {
        if (!accentRoom) return 0
        val t = text ?: return 0
        val tall = t.any { c ->
            c.isUpperCase() && c != 'Ç' &&
                java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFD).length > 1
        }
        return if (tall) kotlin.math.ceil(textSize * 0.18f).toInt() else 0
    }

    private fun refreshRoom() {
        if (!ready) return
        val r = needed()
        if (r != room) {
            room = r
            super.setPadding(paddingLeft, baseTop + room, paddingRight, paddingBottom)
        }
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        baseTop = top
        super.setPadding(left, top + room, right, bottom)
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
        super.setText(text, type)
        refreshRoom()
    }

    override fun setTextSize(unit: Int, size: Float) {
        super.setTextSize(unit, size)
        refreshRoom()
    }
}
