package com.ligeirinho.filtrocorridas.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.util.PT_BR

/**
 * Pecas visuais das telas de conta, cadastro, planos e perfil.
 * Visual V4 Automotive Pro: fonte Inter, cartoes de cantos de 18dp com borda fina de 1dp (hairline),
 * botoes em pilula e icones vetoriais dentro de circulos suaves. Numeros (R$, dias) com tnum.
 */
class AccountUi(private val ctx: Context) {

    private fun c(id: Int) = ContextCompat.getColor(ctx, id)

    val isDark: Boolean
        get() = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    val fg get() = c(R.color.fi_on_surface)
    val muted get() = c(R.color.fi_on_surface_variant)
    val cardBg get() = c(R.color.fi_surface_container_low)
    val tileBg get() = c(R.color.fi_surface_container_high)
    val pageBg get() = c(R.color.fi_background)
    val line get() = c(R.color.fi_outline_variant)
    val primary get() = c(R.color.fi_primary)
    val onPrimary get() = c(R.color.fi_on_primary)
    val volt get() = c(R.color.fi_volt)
    val obsidian get() = c(R.color.fi_obsidian)
    val green get() = c(R.color.st_ok)
    val greenBg get() = c(R.color.st_ok_container)
    val red get() = c(R.color.st_bad)
    val redBg get() = c(R.color.st_bad_container)
    val blue get() = c(R.color.acc_blue_on)
    val blueBg get() = c(R.color.acc_blue_container)
    val amber get() = c(R.color.acc_amber_on)
    val amberBg get() = c(R.color.acc_amber_container)
    val violet get() = c(R.color.acc_violet_on)
    val violetBg get() = c(R.color.acc_violet_container)
    val rose get() = c(R.color.acc_rose_on)
    val roseBg get() = c(R.color.acc_rose_container)

    val fontRegular: Typeface = UiPolish.Fonts.regular(ctx)
    val fontMedium: Typeface = UiPolish.Fonts.medium(ctx)
    val fontSemiBold: Typeface = UiPolish.Fonts.semiBold(ctx)
    val fontBold: Typeface = UiPolish.Fonts.bold(ctx)
    /** Numeros (R$, dias, km): Inter, com algarismos de largura fixa. */
    val fontNumber: Typeface = UiPolish.Fonts.number(ctx)
    val fontNumberBold: Typeface = UiPolish.Fonts.numberBold(ctx)

    fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun text(s: String, size: Float, color: Int = fg, bold: Boolean = false, center: Boolean = false) = TextView(ctx).apply {
        text = s
        textSize = size
        setTextColor(color)
        typeface = if (bold) fontSemiBold else fontMedium
        if (center) gravity = Gravity.CENTER_HORIZONTAL
        setLineSpacing(dp(3).toFloat(), 1f)
        setPadding(0, dp(2), 0, dp(2))
    }

    /** Titulo grande da tela. */
    fun title(s: String, center: Boolean = false) = TextView(ctx).apply {
        text = s
        textSize = 26f
        typeface = fontBold
        isAccessibilityHeading = true
        setTextColor(fg)
        if (center) gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(4), 0, dp(4))
    }

    fun section(s: String) = TextView(ctx).apply {
        text = s.uppercase(PT_BR)
        textSize = 12f
        typeface = fontBold
        letterSpacing = 0.06f
        setTextColor(muted)
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(dp(2), dp(20), 0, dp(6))
    }

    /** Barra superior V4 com botao em pilula de voltar (hairline) e selo opcional a direita. */
    fun topBackBar(title: String = "", rightPill: String? = null, onBack: () -> Unit): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))

            val backBtn = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(14), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(99).toFloat()
                    setColor(cardBg)
                    setStroke(dp(1), line)
                }
                isClickable = true
                isFocusable = true
                UiPolish.attachSpringTouch(this, 0.94f)
                setOnClickListener {
                    UiPolish.tick(it)
                    onBack()
                }
                addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_arrow_back)
                    imageTintList = ColorStateList.valueOf(fg)
                    layoutParams = LinearLayout.LayoutParams(dp(17), dp(17)).apply { marginEnd = dp(4) }
                })
                addView(TextView(ctx).apply {
                    text = context.getString(R.string.comum_voltar)
                    textSize = 14.5f
                    typeface = fontSemiBold
                    setTextColor(fg)
                })
            }
            addView(backBtn)

            if (title.isNotBlank()) {
                addView(TextView(ctx).apply {
                    text = title
                    textSize = 18f
                    typeface = fontBold
                    setTextColor(fg)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp(8)
                        marginEnd = dp(8)
                    }
                })
            } else {
                addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            }

            if (!rightPill.isNullOrBlank()) {
                addView(pill(rightPill, muted, tileBg).apply { tag = "top_right_pill" })
            }
        }

    /** Selo arredondado compacto com contraste nitido. */
    fun pill(label: String, textColor: Int, bgColor: Int) = TextView(ctx).apply {
        text = label
        textSize = 12.5f
        typeface = fontBold
        setTextColor(textColor)
        setPadding(dp(11), dp(5), dp(11), dp(5))
        background = GradientDrawable().apply {
            cornerRadius = dp(99).toFloat()
            setColor(bgColor)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    /** Avatar circular V4 com contorno suave em azul cobalto e iniciais em destaque. */
    fun avatar(
        initials: String,
        bgColor: Int = c(R.color.fi_secondary_container),
        textColor: Int = primary
    ) = TextView(ctx).apply {
        text = initials.uppercase().take(2).ifBlank { "LG" }
        textSize = 20f
        typeface = fontBold
        gravity = Gravity.CENTER
        setTextColor(textColor)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(bgColor)
            setStroke(dp(1), ColorUtils.setAlphaComponent(primary, 80))
        }
        layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
    }

    /** Bloco de KPI bento V4 com borda fina de 1dp, icone opcional e tnum. */
    fun kpiTile(
        label: String,
        value: String,
        hint: String = "",
        valueColor: Int = fg,
        @DrawableRes iconRes: Int = 0,
        iconColor: Int = muted
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(13), dp(14), dp(13))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(tileBg)
            setStroke(dp(1), line)
        }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (iconRes != 0) {
                addView(ImageView(ctx).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(iconColor)
                    layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(6) }
                })
            }
            addView(TextView(ctx).apply {
                text = label
                textSize = 12.5f
                typeface = fontSemiBold
                setTextColor(muted)
                maxLines = 1
            })
        }
        addView(topRow)
        addView(TextView(ctx).apply {
            text = value
            textSize = 21f
            typeface = fontNumberBold
            fontFeatureSettings = "tnum"
            letterSpacing = -0.01f
            setTextColor(valueColor)
            setPadding(0, dp(4), 0, 0)
            maxLines = 1
        })
        if (hint.isNotBlank()) {
            addView(TextView(ctx).apply {
                text = hint
                textSize = 12f
                typeface = fontMedium
                setTextColor(muted)
                setPadding(0, dp(2), 0, 0)
                maxLines = 1
            })
        }
    }

    /** Linha de recurso com icone vetorial em moldura arredondada. */
    fun featureRow(
        @DrawableRes iconRes: Int,
        iconTint: Int,
        iconBg: Int,
        title: String,
        subtitle: String? = null
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        val tint = if (iconTint != 0) iconTint else primary
        val bg = if (iconBg != 0) iconBg else c(R.color.fi_secondary_container)
        addView(ImageView(ctx).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(tint)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(bg)
            }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        })
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
            addView(TextView(ctx).apply {
                text = title
                textSize = 15f
                typeface = fontSemiBold
                setTextColor(fg)
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(ctx).apply {
                    text = subtitle
                    textSize = 13f
                    typeface = fontMedium
                    setTextColor(muted)
                })
            }
        })
    }

    data class MenuRow(
        @DrawableRes val iconRes: Int,
        val iconTint: Int,
        val iconBg: Int,
        val title: String,
        val subtitle: String? = null,
        val badge: String? = null,
        val onClick: () -> Unit
    )

    /** Card de menu agrupado V4 com borda hairline de 1dp, icones em circulos e chevron. */
    fun menuCard(rows: List<MenuRow>): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(cardBg)
            setStroke(dp(1), line)
        }
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) }

        rows.forEachIndexed { idx, row ->
            if (idx > 0) {
                addView(View(ctx).apply {
                    setBackgroundColor(line)
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                        marginStart = dp(68)
                        marginEnd = dp(16)
                    }
                })
            }
            val item = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(64)
                setPadding(dp(16), dp(12), dp(14), dp(12))
                isClickable = true
                isFocusable = true
                val ripple = android.util.TypedValue()
                if (ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                    foreground = ContextCompat.getDrawable(ctx, ripple.resourceId)
                }
                UiPolish.attachSpringTouch(this, 0.985f)
                setOnClickListener {
                    UiPolish.tick(it)
                    row.onClick()
                }
            }
            val tint = if (row.iconTint != 0) row.iconTint else primary
            val bg = if (row.iconBg != 0) row.iconBg else c(R.color.fi_secondary_container)
            item.addView(ImageView(ctx).apply {
                setImageResource(row.iconRes)
                imageTintList = ColorStateList.valueOf(tint)
                setPadding(dp(9), dp(9), dp(9), dp(9))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(bg)
                }
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            })
            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(13)
                    marginEnd = dp(8)
                }
            }
            texts.addView(TextView(ctx).apply {
                text = row.title
                textSize = 15.5f
                typeface = fontBold
                setTextColor(fg)
            })
            if (!row.subtitle.isNullOrBlank()) {
                texts.addView(TextView(ctx).apply {
                    text = row.subtitle
                    textSize = 13.5f
                    typeface = fontMedium
                    setTextColor(muted)
                    setPadding(0, dp(2), 0, 0)
                })
            }
            item.addView(texts)
            if (!row.badge.isNullOrBlank()) {
                item.addView(pill(row.badge, primary, c(R.color.fi_secondary_container)).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(6)
                })
            }
            item.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = ColorStateList.valueOf(muted)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            })
            addView(item)
        }
    }

    /** Topo das telas simples: emblema novo chanfrado + nome + frase. */
    fun brandHeader(subtitle: String): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(6), 0, dp(16))
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.logo_ligeirinho)
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, dp(20).toFloat())
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(68), dp(68))
        })
        // nome da marca: "ligeirinho" com os pingos dos "i" em rosa
        addView(WordmarkView(ctx).apply {
            textSizeSp = 32f
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
                bottomMargin = dp(2)
            }
        })
        addView(text(subtitle, 14f, muted, center = true))
    }

    enum class Kind { TEXT, CODE, EMAIL, PASSWORD, NAME, NUMBER }

    /** Campo com cantos de 16 dp: contorno claro em repouso e azul da marca em foco. */
    inner class Field(hint: String, kind: Kind, value: String) :
        TextInputLayout(ctx, null, com.google.android.material.R.attr.textInputOutlinedStyle) {
        val edit = TextInputEditText(this.context)
        val text: Editable? get() = edit.text

        init {
            this.hint = hint
            setBoxCornerRadii(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat())
            boxBackgroundColor = Color.TRANSPARENT
            setBoxStrokeColorStateList(
                ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                    intArrayOf(primary, line)
                )
            )
            boxStrokeWidth = dp(1)
            boxStrokeWidthFocused = dp(2)
            setHintTextColor(ColorStateList.valueOf(muted))
            edit.typeface = fontMedium
            edit.textSize = 16f
            edit.isSingleLine = true
            edit.inputType = when (kind) {
                Kind.CODE -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                Kind.EMAIL -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                Kind.PASSWORD -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                Kind.NAME -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_VARIATION_PERSON_NAME
                Kind.NUMBER -> InputType.TYPE_CLASS_NUMBER
                Kind.TEXT -> InputType.TYPE_CLASS_TEXT
            }
            if (kind == Kind.PASSWORD) {
                edit.transformationMethod = PasswordTransformationMethod.getInstance()
                endIconMode = END_ICON_PASSWORD_TOGGLE
            }
            if (kind == Kind.NUMBER) {
                edit.textSize = 22f
                edit.letterSpacing = 0.3f
                edit.gravity = Gravity.CENTER
                edit.typeface = fontNumber
                edit.fontFeatureSettings = "tnum"
            }
            edit.setTextColor(fg)
            edit.setText(value)
            addView(edit)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
    }

    fun input(hint: String, kind: Kind = Kind.TEXT, value: String = "") = Field(hint, kind, value)

    /** Botao estilo campo para selecao de data de nascimento com icone de calendario duotone. */
    fun datePickerRow(label: String, filled: Boolean, onClick: () -> Unit): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), if (filled) c(R.color.fi_outline) else line)
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        }
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_calendar)
            imageTintList = ColorStateList.valueOf(if (filled) fg else muted)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) }
        })
        addView(TextView(ctx).apply {
            tag = "date_label"
            text = label
            textSize = 15.5f
            typeface = if (filled) fontSemiBold else fontMedium
            setTextColor(if (filled) fg else muted)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = ColorStateList.valueOf(muted)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        })
        UiPolish.attachSpringTouch(this, 0.98f)
        setOnClickListener {
            UiPolish.tick(it)
            onClick()
        }
    }

    /** Seletor de genero em grade 2x2 de pilulas tateis (substitui RadioGroup antigo). */
    fun genderPillSelector(
        options: List<Pair<String, String>>,
        initialKey: String,
        onSelect: (String) -> Unit
    ): LinearLayout {
        var selectedKey = initialKey
        val pillViews = mutableMapOf<String, TextView>()

        fun paintAll() {
            options.forEach { (key, _) ->
                val tv = pillViews[key] ?: return@forEach
                val active = key == selectedKey
                tv.setTextColor(if (active) c(R.color.fi_on_secondary_container) else fg)
                tv.typeface = if (active) fontBold else fontMedium
                tv.background = GradientDrawable().apply {
                    cornerRadius = dp(99).toFloat()
                    setColor(if (active) c(R.color.fi_secondary_container) else Color.TRANSPARENT)
                    setStroke(dp(1), if (active) c(R.color.fi_secondary_container) else line)
                }
            }
        }

        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        options.chunked(2).forEachIndexed { rIdx, pair ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    if (rIdx > 0) topMargin = dp(8)
                }
            }
            pair.forEachIndexed { cIdx, (key, label) ->
                val tv = TextView(ctx).apply {
                    text = label
                    textSize = 14.5f
                    gravity = Gravity.CENTER
                    minimumHeight = dp(46)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (cIdx == 0) marginEnd = dp(4) else marginStart = dp(4)
                    }
                    UiPolish.attachSpringTouch(this, 0.96f)
                    setOnClickListener {
                        UiPolish.tick(it)
                        selectedKey = key
                        paintAll()
                        onSelect(key)
                    }
                }
                pillViews[key] = tv
                row.addView(tv)
            }
            grid.addView(row)
        }
        paintAll()
        return grid
    }

    /** Medidor de forca de senha de 4 segmentos (telemetria ao vivo). */
    fun passwordStrengthMeter(): Pair<LinearLayout, (String) -> Unit> {
        val segs = mutableListOf<View>()
        val label = TextView(ctx).apply {
            text = context.getString(R.string.conta_ui_minimo_8_caracteres)
            textSize = 12.5f
            typeface = fontMedium
            setTextColor(muted)
            setPadding(dp(2), dp(5), 0, 0)
        }
        val barRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            for (i in 0 until 4) {
                val seg = View(ctx).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(3).toFloat()
                        setColor(line)
                    }
                    layoutParams = LinearLayout.LayoutParams(0, dp(4), 1f).apply {
                        if (i > 0) marginStart = dp(5)
                    }
                }
                segs += seg
                addView(seg)
            }
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
            addView(barRow)
            addView(label)
        }
        val update: (String) -> Unit = { pwd ->
            val score = when {
                pwd.isEmpty() -> 0
                pwd.length < 6 -> 1
                pwd.length < 8 -> 2
                pwd.any { it.isDigit() } && pwd.any { it.isLetter() } && (pwd.length >= 10 || pwd.any { !it.isLetterOrDigit() }) -> 4
                else -> 3
            }
            val (col, txt) = when (score) {
                0 -> line to "Pelo menos 8 caracteres"
                1 -> red to "Senha curta demais"
                2 -> c(R.color.st_warn) to "Use 8 caracteres ou mais"
                3 -> c(R.color.st_warn) to "Senha boa"
                else -> green to "Senha forte"
            }
            segs.forEachIndexed { idx, v ->
                (v.background as? GradientDrawable)?.setColor(if (idx < score) col else line)
            }
            label.text = txt
            label.setTextColor(if (score == 0) muted else col)
        }
        return box to update
    }

    /** Botao em pilula (cheio ou com contorno), icone opcional e contraste automatico do texto. */
    fun button(
        label: String,
        outline: Boolean = false,
        color: Int? = null,
        @DrawableRes iconRes: Int = 0,
        onClick: () -> Unit
    ) = MaterialButton(
        ctx, null, if (outline) com.google.android.material.R.attr.materialButtonOutlinedStyle else com.google.android.material.R.attr.materialButtonStyle
    ).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        typeface = fontBold
        letterSpacing = 0f
        cornerRadius = dp(26)
        insetTop = 0
        insetBottom = 0
        val decorative = iconRes in setOf(
            R.drawable.ic_arrow_forward, R.drawable.ic_bolt, R.drawable.ic_crown,
            R.drawable.ic_sparkle, R.drawable.ic_check_circle, R.drawable.ic_check
        )
        val showIcon = iconRes != 0 && !decorative
        if (outline) {
            val fgCol = color ?: fg
            setTextColor(fgCol)
            strokeColor = ColorStateList.valueOf(color ?: line)
            strokeWidth = ctx.resources.displayMetrics.density.toInt().coerceAtLeast(1)
            if (showIcon) {
                icon = ContextCompat.getDrawable(ctx, iconRes)
                iconTint = ColorStateList.valueOf(fgCol)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                iconPadding = dp(8)
                iconSize = dp(18)
            }
        } else {
            val bg = color ?: primary
            val textCol = when {
                color == null -> onPrimary
                ColorUtils.calculateLuminance(bg) > 0.52 -> obsidian
                else -> Color.WHITE
            }
            backgroundTintList = ColorStateList.valueOf(bg)
            setTextColor(textCol)
            if (showIcon) {
                icon = ContextCompat.getDrawable(ctx, iconRes)
                iconTint = ColorStateList.valueOf(textCol)
                iconGravity = MaterialButton.ICON_GRAVITY_TEXT_END
                iconPadding = dp(8)
                iconSize = dp(18)
            }
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(10) }
        setOnClickListener {
            UiPolish.tick(it)
            onClick()
        }
    }

    /** Botao "Continuar com o Google" (pilula com contorno e o G colorido). */
    fun googleButton(onClick: () -> Unit): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        minimumHeight = dp(54)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(ctx.resources.displayMetrics.density.toInt().coerceAtLeast(1), line)
        }
        foreground = ContextCompat.getDrawable(ctx, R.drawable.fg_pill_ripple)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply {
            topMargin = dp(10)
        }
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_google_g)
            layoutParams = LinearLayout.LayoutParams(dp(21), dp(21)).apply { marginEnd = dp(10) }
        })
        addView(TextView(ctx).apply {
            text = context.getString(R.string.conta_ui_continuar_com_google)
            textSize = 15f
            typeface = fontBold
            setTextColor(fg)
        })
        UiPolish.attachSpringTouch(this)
        setOnClickListener {
            UiPolish.tick(it)
            onClick()
        }
    }

    /** Botao so de texto (na cor da marca, para parecer tocavel). */
    fun link(label: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        textSize = 14.5f
        typeface = fontBold
        setTextColor(primary)
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(12), dp(13), dp(12), dp(10))
        UiPolish.attachSpringTouch(this, 0.96f)
        setOnClickListener {
            UiPolish.tick(it)
            onClick()
        }
    }

    /** Divisor "ou" minimalista. */
    fun orDivider(label: String = "ou"): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(14), 0, dp(4))
        fun bar() = View(ctx).apply {
            setBackgroundColor(line)
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f)
        }
        addView(bar())
        addView(text(label, 12.5f, muted).apply { setPadding(dp(14), 0, dp(14), 0) })
        addView(bar())
    }

    fun card(stroke: Int, vararg children: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        val borderColor = if (stroke != 0 && stroke != line) {
            ColorUtils.setAlphaComponent(stroke, if (isDark) 130 else 100)
        } else {
            line
        }
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(cardBg)
            setStroke(dp(1), borderColor)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        children.forEach { addView(it) }
    }

    fun plainCard(vararg children: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(18))
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(cardBg)
            setStroke(dp(1), line)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }
        children.forEach { addView(it) }
    }

    fun column(padding: Int = 0) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    }

    companion object {
        private val br = PT_BR
        fun money(v: Double): String = java.text.NumberFormat.getCurrencyInstance(br).format(v)
        fun date(t: Long?): String = t?.let { java.text.SimpleDateFormat("dd/MM/yyyy", br).format(java.util.Date(it)) } ?: "—"
        fun daysLeft(until: Long?): Long {
            if (until == null) return 0
            val ms = until - System.currentTimeMillis()
            return if (ms <= 0) 0 else (ms + 86_399_999L) / 86_400_000L
        }
    }
}
