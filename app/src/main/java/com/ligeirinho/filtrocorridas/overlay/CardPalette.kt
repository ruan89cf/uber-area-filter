package com.ligeirinho.filtrocorridas.overlay

import com.ligeirinho.filtrocorridas.engine.Decision
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Paleta do card flutuante — Kotlin puro (sem android.graphics), testavel no JVM.
 *
 * A cor que o motorista escolhe vira a IDENTIDADE (o matiz) do card, nao a cor literal:
 *  - o fundo e sempre escuro e pouco saturado (luminancia travada): nunca ofusca a noite
 *    e o texto claro sempre passa de ~12:1 de contraste, mesmo se a escolha for "Laranja" ou "Amarelo";
 *  - o acento (barra lateral, icone, R$/h, pilula) usa o mesmo matiz, clareado ate ter
 *    pelo menos 4,5:1 sobre o fundo;
 *  - cores neutras (preto, branco, cinza) mantem o fundo neutro e usam o acento da propria decisao.
 * De noite o fundo fica ~20% mais escuro e o texto deixa de ser branco puro (#ECE9E2), o que reduz
 * o "halo" de letras brancas sobre fundo escuro.
 */
/**
 * Modo de acessibilidade visual para daltonismo nos cards flutuantes.
 * [NORMAL] preserva 100% das paletas padrao sem alteracao.
 */
enum class ColorBlindMode(val key: String, val label: String) {
    NORMAL("normal", "Padrão"),
    PROTANOPIA("protanopia", "Protanopia (vermelho)"),
    DEUTERANOPIA("deuteranopia", "Deuteranopia (verde)"),
    TRITANOPIA("tritanopia", "Tritanopia (azul/amarelo)");

    companion object {
        fun fromKey(raw: String?): ColorBlindMode =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: NORMAL
    }
}

object CardPalette {

    /**
     * Cores para pintar o card de cada zona no Painel de Zonas.
     * Escolhidas para máxima separação visual de dia e à noite (Verde, Azul, Roxo, Ciano, Rosa e Branco).
     */
    val ZONE_COLORS: List<Pair<String, String>> = listOf(
        "Verde" to "#16A34A",
        "Azul" to "#1D4ED8",
        "Roxo" to "#6D28D9",
        "Ciano" to "#22D3EE",
        "Rosa" to "#DB2777",
        "Branco" to "#F8FAFC"
    )
    const val DEFAULT_ZONE_COLOR = "#1D4ED8"
    const val CHECKING_ROUTE_HEX = "#52525B"
    /** Sentinela mantida (#5E1128) para Trajeto Real Pior / Tempo Ruim (VOCÊ DECIDE) — paleta G1 Grafite + Vermelho Vivo. */
    const val WORSE_ROUTE_HEX = "#5E1128"
    /** Preto Obsidiana — Rota Sem Resposta (/v1/traffic timeout / 429). */
    const val NO_TRAFFIC_RESPONSE_HEX = "#111318"

    private const val WORSE_ROUTE_ARGB = 0xFF5E1128.toInt()
    private const val NO_TRAFFIC_RESPONSE_ARGB = 0xFF111318.toInt()

    fun isCheckingHex(hex: String?): Boolean {
        val clean = hex?.trim()?.uppercase() ?: return false
        return clean == "#52525B" || clean == "#64748B"
    }

    fun isWorseRouteHex(hex: String?): Boolean {
        val clean = hex?.trim()?.uppercase() ?: return false
        return clean == WORSE_ROUTE_HEX
    }

    fun isNoTrafficResponseHex(hex: String?): Boolean {
        val clean = hex?.trim()?.uppercase() ?: return false
        return clean == NO_TRAFFIC_RESPONSE_HEX
    }

    data class Colors(
        val bgTop: Int,
        val bgBottom: Int,
        val accent: Int,
        val accentText: Int,
        val pillBg: Int,
        val pillStroke: Int,
        val pillText: Int,
        val cardStroke: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val textTertiary: Int,
        val ok: Int,
        val bad: Int,
        val badText: Int,
        val warn: Int,
        val info: Int,
        val purple: Int,
        val progressTrack: Int,
        val progressFill: Int,
        val glyphOnAccent: Int,
        val isLightBg: Boolean,
        val cellBg: Int = defaultCellBg(bgTop, bgBottom, isLightBg),
        val cellStroke: Int = defaultCellStroke(textPrimary, isLightBg),
        val cellBadBg: Int = defaultCellBadBg(bgTop, bgBottom, isLightBg),
        val cellBadStroke: Int = withAlpha(bad, if (isLightBg) 0xB8 else 0xA8),
        val cellWarnBg: Int = defaultCellWarnBg(bgTop, bgBottom, isLightBg),
        val cellWarnStroke: Int = withAlpha(warn, if (isLightBg) 0xB8 else 0xA8),
        val divider: Int = withAlpha(textPrimary, if (isLightBg) 0x38 else 0x2E),
        val reasonBg: Int = defaultCellBg(bgTop, bgBottom, isLightBg),
        val reasonStroke: Int = defaultCellStroke(textPrimary, isLightBg),
        val reasonText: Int = textPrimary
    )

    /** Matiz semantico de cada decisao (usado quando a cor escolhida e neutra ou nao existe). */
    fun fallbackHue(decision: Decision): Float = when (decision) {
        Decision.INSIDE_AREA -> 152f
        Decision.INTER_ZONE -> 218f
        Decision.RETURN_TO_AREA -> 48f
        Decision.UNCERTAIN -> 48f
        Decision.OUTSIDE_AREA -> 2f
        Decision.UNKNOWN_KEEP -> 48f
    }

    /** Simbolo grande do card: reconhecivel pela forma, nao so pela cor (daltonismo, sol forte). */
    fun glyph(decision: Decision, isChecking: Boolean = false, zoneColorHex: String? = null): String =
        when {
            isChecking || isCheckingHex(zoneColorHex) -> "⟳"
            isWorseRouteHex(zoneColorHex) -> "!"
            isNoTrafficResponseHex(zoneColorHex) -> "!"
            else -> when (decision) {
                Decision.INSIDE_AREA -> "✓"
                Decision.INTER_ZONE -> "⇄"
                Decision.RETURN_TO_AREA -> "↩"
                Decision.UNCERTAIN -> "?"
                Decision.OUTSIDE_AREA -> "✕"
                Decision.UNKNOWN_KEEP -> "i"
            }
        }

    private data class SaturatedTone(
        val bgTopRgb: Int,
        val bgBottomRgb: Int,
        val accHue: Int,
        val pillBg: Int,
        val curatedAccentRgb: Int? = null,
        val curatedAccentTextRgb: Int? = null,
        val curatedCardStrokeRgb: Int? = null,
        val curatedGlyphOnAccentRgb: Int? = null
    )

    /** Garante contraste minimo de uma cor sobre o topo e o fundo do card escuro no sol/noite. */
    private fun ensureContrastOnDark(rgb: Int, bgTopRgb: Int, bgBottomRgb: Int, minRatio: Double): Int {
        var cur = opaque(rgb)
        var step = 0
        while (min(contrast(cur, bgTopRgb), contrast(cur, bgBottomRgb)) < minRatio && step < 18) {
            cur = blend(cur, 0xFFFFFFFF.toInt(), 0.14f)
            step++
        }
        return cur
    }

    /**
     * @param userArgb cor escolhida pelo motorista (null = sem escolha, usa o matiz da decisao)
     * @param night modo noturno (sistema em tema escuro ou horario noturno)
     * @param isChecking true para o card cinza neutro antes da conferencia da rota real
     * @param colorBlindMode modo de daltonismo ([ColorBlindMode.NORMAL] mantem 100% inalterado)
     */
    fun build(
        userArgb: Int?,
        decision: Decision,
        night: Boolean,
        isChecking: Boolean = false,
        colorBlindMode: ColorBlindMode = ColorBlindMode.NORMAL
    ): Colors {
        val checkingColor = isChecking ||
            userArgb == 0xFF64748B.toInt() ||
            userArgb == 0xFF52525B.toInt()
        if (colorBlindMode != ColorBlindMode.NORMAL) {
            val base = build(userArgb, decision, night, isChecking, ColorBlindMode.NORMAL)
            return applyColorBlindMode(
                colors = base,
                decision = decision,
                night = night,
                mode = colorBlindMode,
                isChecking = checkingColor,
                isWorseRoute = !checkingColor && userArgb == WORSE_ROUTE_ARGB,
                isNoTraffic = !checkingColor && userArgb == NO_TRAFFIC_RESPONSE_ARGB
            )
        }
        if (checkingColor) {
            return if (!night) {
                val bgTopRgb = 0x4A4A52
                val bgBotRgb = 0x38383F
                val ok = ensureContrastOnDark(0xFF86EFAC.toInt(), bgTopRgb, bgBotRgb, 4.6)
                val bad = ensureContrastOnDark(0xFFFCA5A5.toInt(), bgTopRgb, bgBotRgb, 4.6)
                val warn = ensureContrastOnDark(0xFFFDE047.toInt(), bgTopRgb, bgBotRgb, 4.6)
                val info = ensureContrastOnDark(0xFFBAE6FD.toInt(), bgTopRgb, bgBotRgb, 4.6)
                val purple = ensureContrastOnDark(0xFFDDD6FE.toInt(), bgTopRgb, bgBotRgb, 4.6)
                Colors(
                    bgTop = opaque(bgTopRgb),
                    bgBottom = opaque(bgBotRgb),
                    accent = 0xFFE4E4E7.toInt(),
                    accentText = 0xFFFAFAFA.toInt(),
                    pillBg = withAlpha(0x18181B, 0x70),
                    pillStroke = 0xFFD4D4D8.toInt(),
                    pillText = 0xFFFAFAFA.toInt(),
                    cardStroke = 0xFFD4D4D8.toInt(),
                    textPrimary = 0xFFFFFFFF.toInt(),
                    textSecondary = 0xFFE4E4E7.toInt(),
                    textTertiary = 0xFFD4D4D8.toInt(),
                    ok = ok,
                    bad = bad,
                    badText = blend(bad, 0xFFFFFFFF.toInt(), 0.45f),
                    warn = warn,
                    info = info,
                    purple = purple,
                    progressTrack = withAlpha(0xFFFFFF, 0x26),
                    progressFill = 0xFFE4E4E7.toInt(),
                    glyphOnAccent = 0xFF18181B.toInt(),
                    isLightBg = false
                )
            } else {
                val bgTopRgb = 0x27272A
                val bgBotRgb = 0x18181B
                Colors(
                    bgTop = opaque(bgTopRgb),
                    bgBottom = opaque(bgBotRgb),
                    accent = 0xFFA1A1AA.toInt(),
                    accentText = 0xFFE4E4E7.toInt(),
                    pillBg = withAlpha(0xA1A1AA, 0x33),
                    pillStroke = withAlpha(0xA1A1AA, 0x7A),
                    pillText = 0xFFE4E4E7.toInt(),
                    cardStroke = withAlpha(0xA1A1AA, 0x7A),
                    textPrimary = 0xFFECE9E2.toInt(),
                    textSecondary = blend(0xFFECE9E2.toInt(), opaque(bgTopRgb), 0.25f),
                    textTertiary = blend(0xFFECE9E2.toInt(), opaque(bgTopRgb), 0.40f),
                    ok = 0xFF5ED48F.toInt(),
                    bad = 0xFFEA726C.toInt(),
                    badText = 0xFFECC0BD.toInt(),
                    warn = 0xFFF0B039.toInt(),
                    info = 0xFF7DD3FC.toInt(),
                    purple = 0xFFC4B5FD.toInt(),
                    progressTrack = withAlpha(0xECE9E2, 0x1F),
                    progressFill = withAlpha(0xA1A1AA, 0xD9),
                    glyphOnAccent = 0xFF18181B.toInt(),
                    isLightBg = false
                )
            }
        }

        if (userArgb == WORSE_ROUTE_ARGB) {
            return buildWorseRoutePalette(night)
        }
        if (userArgb == NO_TRAFFIC_RESPONSE_ARGB) {
            return buildNoTrafficResponsePalette(night)
        }

        val fh = fallbackHue(decision)
        var hue = fh
        var sat = 0.6f
        var light = 0.5f
        var neutral = false
        if (userArgb != null) {
            val hsl = rgbToHsl(userArgb)
            hue = hsl[0]
            sat = hsl[1]
            light = hsl[2]
            neutral = hsl[1] < 0.12f || hsl[2] < 0.04f || hsl[2] > 0.96f
        }
        val isWhiteChoice = userArgb != null && (light >= 0.94f || (light >= 0.88f && sat <= 0.48f))

        if (night) {
            if (isWhiteChoice) {
                val bgTopRgb = 0x262C36
                val bgBotRgb = 0x1C212A
                return Colors(
                    bgTop = opaque(bgTopRgb),
                    bgBottom = opaque(bgBotRgb),
                    accent = 0xFFE2E8F0.toInt(),
                    accentText = 0xFFF8FAFC.toInt(),
                    pillBg = withAlpha(0xE2E8F0, 0x33),
                    pillStroke = withAlpha(0xE2E8F0, 0x85),
                    pillText = 0xFFF8FAFC.toInt(),
                    cardStroke = withAlpha(0xE2E8F0, 0x85),
                    textPrimary = 0xFFECE9E2.toInt(),
                    textSecondary = blend(0xFFECE9E2.toInt(), opaque(bgTopRgb), 0.28f),
                    textTertiary = blend(0xFFECE9E2.toInt(), opaque(bgTopRgb), 0.42f),
                    ok = 0xFF5CD68F.toInt(),
                    bad = 0xFFEA726C.toInt(),
                    badText = 0xFFECC0BD.toInt(),
                    warn = 0xFFF0B039.toInt(),
                    info = 0xFF7DD3FC.toInt(),
                    purple = 0xFFC4B5FD.toInt(),
                    progressTrack = withAlpha(0xECE9E2, 0x1F),
                    progressFill = withAlpha(0xE2E8F0, 0xD9),
                    glyphOnAccent = 0xFF0F172A.toInt(),
                    isLightBg = false
                )
            }

            val effNightHue = if (neutral) fh else hue
            if (!neutral && (effNightHue < 14f || effNightHue >= 345f)) {
                return buildRejectionRedPalette(night = true)
            }
            if (!neutral && effNightHue in 36f..66f) {
                return buildSolarYellowPalette(night = true)
            }
            val (bgTopRgb, bgBottomRgb, curatedAccRgb) = when {
                neutral -> Triple(0x1B1C22, 0x121318, null)
                effNightHue in 100f..174f -> Triple(0x0B2F23, 0x071F17, 0x34D399)
                effNightHue in 14f..35f -> Triple(0x3D2406, 0x291704, 0xF59E0B)
                effNightHue in 175f..202f -> Triple(0x082C36, 0x051E26, 0x22D3EE)
                effNightHue in 203f..244f -> Triple(0x0F244A, 0x0A1833, 0x60A5FA)
                effNightHue in 245f..305f -> Triple(0x241447, 0x180D31, 0xA78BFA)
                effNightHue in 306f..344f -> Triple(0x3B112B, 0x270B1D, 0xF472B6)
                else -> {
                    val bgSat = min(sat, 0.52f)
                    val bgL = 0.125f
                    Triple(
                        hslToRgb(effNightHue, bgSat, bgL) and 0xFFFFFF,
                        hslToRgb(effNightHue, bgSat, bgL * 0.72f) and 0xFFFFFF,
                        null
                    )
                }
            }

            val accHue = if (neutral) fh else hue
            val accSat = if (neutral) 0.68f else sat.coerceIn(0.60f, 0.82f)
            val accentRgb = if (curatedAccRgb != null) {
                ensureContrastOnDark(opaque(curatedAccRgb), bgTopRgb, bgBottomRgb, 5.0)
            } else {
                var accL = 0.62f
                var cand = hslToRgb(accHue, accSat, accL)
                while (contrast(cand, opaque(bgTopRgb)) < 4.8 && accL < 0.84f) {
                    accL += 0.02f
                    cand = hslToRgb(accHue, accSat, accL)
                }
                cand
            }
            val accentTextRgb = blend(opaque(accentRgb), 0xFFF2EFE9.toInt(), 0.28f)

            val textPrimary = 0xFFF2EFE9.toInt()
            val textSecondary = blend(textPrimary, opaque(bgTopRgb), 0.20f)
            val textTertiary = blend(textPrimary, opaque(bgTopRgb), 0.32f)

            val ok = ensureContrastOnDark(0xFF4ADE80.toInt(), bgTopRgb, bgBottomRgb, 5.2)
            val bad = ensureContrastOnDark(0xFFF87171.toInt(), bgTopRgb, bgBottomRgb, 5.2)
            val warn = ensureContrastOnDark(0xFFFBBF24.toInt(), bgTopRgb, bgBottomRgb, 5.2)
            val info = ensureContrastOnDark(0xFF7DD3FC.toInt(), bgTopRgb, bgBottomRgb, 5.2)
            val purple = ensureContrastOnDark(0xFFC4B5FD.toInt(), bgTopRgb, bgBottomRgb, 5.2)

            val accent = opaque(accentRgb)
            val accentText = opaque(accentTextRgb)
            return Colors(
                bgTop = opaque(bgTopRgb),
                bgBottom = opaque(bgBottomRgb),
                accent = accent,
                accentText = accentText,
                pillBg = withAlpha(accentRgb, 0x33),
                pillStroke = withAlpha(accentRgb, 0x80),
                pillText = accentText,
                cardStroke = withAlpha(accentRgb, 0x66),
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                textTertiary = textTertiary,
                ok = ok,
                bad = bad,
                badText = blend(bad, textPrimary, 0.52f),
                warn = warn,
                info = info,
                purple = purple,
                progressTrack = withAlpha(textPrimary, 0x1F),
                progressFill = withAlpha(accentRgb, 0xE0),
                glyphOnAccent = opaque(bgBottomRgb),
                isLightBg = false
            )
        }

        // ---- DIA / SOL FORTE: máxima separação visual entre modos e zonas ----
        val isNeutralDark = userArgb != null && sat < 0.12f && light < 0.25f
        val effHue = if (userArgb == null || isNeutralDark) fh else hue

        if (!isWhiteChoice && !isNeutralDark && effHue in 36f..66f) {
            return buildSolarYellowPalette(night = false)
        }

        val lightSpec: Array<Int>? = when {
            isWhiteChoice -> arrayOf(
                0xFFF8FAFC.toInt(), 0xFFE2E8F0.toInt(),
                0xFF1D4ED8.toInt(), 0xFF1E3A8A.toInt(), 0xFF1E293B.toInt(),
                0xFF1E293B.toInt(), 0xFF1E293B.toInt(), 0xFFFFFFFF.toInt(),
                0xFFFFFFFF.toInt()
            )
            !isNeutralDark && effHue in 175f..202f -> arrayOf(
                0xFF22D3EE.toInt(), 0xFF06B6D4.toInt(),
                0xFF082F49.toInt(), 0xFF09090B.toInt(), 0xFFA5F3FC.toInt(),
                0xFF082F49.toInt(), 0xFF082F49.toInt(), 0xFFCFFAFE.toInt(),
                0xFF22D3EE.toInt()
            )
            else -> null
        }

        if (lightSpec != null) {
            return Colors(
                bgTop = lightSpec[0],
                bgBottom = lightSpec[1],
                accent = lightSpec[2],
                accentText = lightSpec[3],
                cardStroke = lightSpec[4],
                pillBg = lightSpec[5],
                pillStroke = lightSpec[6],
                pillText = lightSpec[7],
                glyphOnAccent = lightSpec[8],
                textPrimary = 0xFF09090B.toInt(),
                textSecondary = 0xFF18181B.toInt(),
                textTertiary = 0xFF1E293B.toInt(),
                ok = 0xFF052E16.toInt(),
                bad = 0xFF630F0F.toInt(),
                badText = 0xFF7F1D1D.toInt(),
                warn = 0xFF4A2508.toInt(),
                info = 0xFF083344.toInt(),
                purple = 0xFF4C1D95.toInt(),
                progressTrack = withAlpha(0x09090B, 0x28),
                progressFill = lightSpec[2],
                isLightBg = true
            )
        }

        // Subcaso 3B — Cards saturados refinados no sol com texto branco (contraste >= 5:1 a 7:1 garantido)
        if (!isNeutralDark && (effHue < 14f || effHue >= 345f)) {
            return buildRejectionRedPalette(night = false)
        }
        val tone = when {
            isNeutralDark -> SaturatedTone(0xFF27272A.toInt(), 0xFF18181B.toInt(), fh.roundToInt(), withAlpha(hslToRgb(fh, 0.72f, 0.65f), 0x38))
            effHue in 100f..174f -> SaturatedTone(
                bgTopRgb = 0xFF065F46.toInt(),
                bgBottomRgb = 0xFF044735.toInt(),
                accHue = 152,
                pillBg = withAlpha(0x022C22, 0x6B),
                curatedAccentRgb = 0xFF6EE7B7.toInt(),
                curatedAccentTextRgb = 0xFFD1FAE5.toInt(),
                curatedCardStrokeRgb = 0xFF6EE7B7.toInt(),
                curatedGlyphOnAccentRgb = 0xFF044735.toInt()
            )
            effHue in 14f..35f -> SaturatedTone(
                bgTopRgb = 0xFF934009.toInt(),
                bgBottomRgb = 0xFF79320A.toInt(),
                accHue = 43,
                pillBg = withAlpha(0x451A03, 0x7A),
                curatedAccentRgb = 0xFFFDE68A.toInt(),
                curatedAccentTextRgb = 0xFFFEF3C7.toInt(),
                curatedCardStrokeRgb = 0xFFFCD34D.toInt(),
                curatedGlyphOnAccentRgb = 0xFF78350F.toInt()
            )
            effHue in 203f..244f -> SaturatedTone(
                bgTopRgb = 0xFF1E40AF.toInt(),
                bgBottomRgb = 0xFF173085.toInt(),
                accHue = 213,
                pillBg = withAlpha(0x172554, 0x75),
                curatedAccentRgb = 0xFF93C5FD.toInt(),
                curatedAccentTextRgb = 0xFFDBEAFE.toInt(),
                curatedCardStrokeRgb = 0xFF93C5FD.toInt(),
                curatedGlyphOnAccentRgb = 0xFF173085.toInt()
            )
            effHue in 245f..305f -> SaturatedTone(
                bgTopRgb = 0xFF5B21B6.toInt(),
                bgBottomRgb = 0xFF46188E.toInt(),
                accHue = 262,
                pillBg = withAlpha(0x2E1065, 0x75),
                curatedAccentRgb = 0xFFDDD6FE.toInt(),
                curatedAccentTextRgb = 0xFFEDE9FE.toInt(),
                curatedCardStrokeRgb = 0xFFDDD6FE.toInt(),
                curatedGlyphOnAccentRgb = 0xFF46188E.toInt()
            )
            effHue in 306f..344f -> SaturatedTone(
                bgTopRgb = 0xFF9D174D.toInt(),
                bgBottomRgb = 0xFF7B113B.toInt(),
                accHue = 332,
                pillBg = withAlpha(0x500724, 0x75),
                curatedAccentRgb = 0xFFFBCFE8.toInt(),
                curatedAccentTextRgb = 0xFFFCE7F3.toInt(),
                curatedCardStrokeRgb = 0xFFFBCFE8.toInt(),
                curatedGlyphOnAccentRgb = 0xFF7B113B.toInt()
            )
            else -> {
                var l = 0.28f
                var topCandidate = hslToRgb(effHue, 0.78f, l)
                while (relativeLuminance(topCandidate) > 0.098 && l > 0.12f) {
                    l -= 0.02f
                    topCandidate = hslToRgb(effHue, 0.78f, l)
                }
                val botCandidate = hslToRgb(effHue, 0.78f, l * 0.78f)
                SaturatedTone(opaque(topCandidate), opaque(botCandidate), effHue.roundToInt(), withAlpha(botCandidate, 0x75))
            }
        }
        val bgTopRgb = tone.bgTopRgb
        val bgBottomRgb = tone.bgBottomRgb
        val accHue = tone.accHue
        val pillBg = tone.pillBg

        val accent = tone.curatedAccentRgb
            ?: ensureContrastOnDark(hslToRgb(accHue.toFloat(), 0.78f, 0.72f), bgTopRgb, bgBottomRgb, 4.6)
        val accentText = tone.curatedAccentTextRgb
            ?: ensureContrastOnDark(hslToRgb(accHue.toFloat(), 0.85f, 0.88f), bgTopRgb, bgBottomRgb, 5.5)
        val cardStroke = tone.curatedCardStrokeRgb ?: accent
        val glyphOnAccent = tone.curatedGlyphOnAccentRgb ?: opaque(bgBottomRgb)
        val textPrimary = 0xFFFFFFFF.toInt()
        val textSecondary = ensureContrastOnDark(blend(textPrimary, opaque(bgTopRgb), 0.16f), bgTopRgb, bgBottomRgb, 4.6)
        val textTertiary = ensureContrastOnDark(blend(textPrimary, opaque(bgTopRgb), 0.24f), bgTopRgb, bgBottomRgb, 4.5)

        val ok = ensureContrastOnDark(hslToRgb(145f, 0.76f, 0.70f), bgTopRgb, bgBottomRgb, 4.5)
        val bad = ensureContrastOnDark(hslToRgb(3f, 0.88f, 0.78f), bgTopRgb, bgBottomRgb, 4.5)
        val warn = ensureContrastOnDark(hslToRgb(45f, 0.96f, 0.68f), bgTopRgb, bgBottomRgb, 4.5)
        val info = ensureContrastOnDark(hslToRgb(198f, 0.88f, 0.72f), bgTopRgb, bgBottomRgb, 4.5)
        val purple = ensureContrastOnDark(hslToRgb(268f, 0.82f, 0.78f), bgTopRgb, bgBottomRgb, 4.5)

        return Colors(
            bgTop = opaque(bgTopRgb),
            bgBottom = opaque(bgBottomRgb),
            accent = accent,
            accentText = accentText,
            pillBg = pillBg,
            pillStroke = accent,
            pillText = 0xFFFFFFFF.toInt(),
            cardStroke = cardStroke,
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            textTertiary = textTertiary,
            ok = ok,
            bad = bad,
            badText = blend(bad, textPrimary, 0.55f),
            warn = warn,
            info = info,
            purple = purple,
            progressTrack = withAlpha(textPrimary, 0x26),
            progressFill = accent,
            glyphOnAccent = glyphOnAccent,
            isLightBg = false
        )
    }

    /** Estado 3 (V2 · Vermelho Sinal): Vermelho vivo de recusa com contraste WCAG >= 4.5:1 sol/noite. */
    private fun buildRejectionRedPalette(night: Boolean): Colors = if (!night) {
        Colors(
            bgTop = 0xFFCC1616.toInt(),
            bgBottom = 0xFFA61010.toInt(),
            accent = 0xFFFFFFFF.toInt(),
            accentText = 0xFFFFFFFF.toInt(),
            pillBg = 0x946E0808.toInt(),
            pillStroke = 0xFFFFFFFF.toInt(),
            pillText = 0xFFFFFFFF.toInt(),
            cardStroke = 0xFFFFFFFF.toInt(),
            textPrimary = 0xFFFFFFFF.toInt(),
            textSecondary = 0xFFFFF5F5.toInt(),
            textTertiary = 0xFFFFEDED.toInt(),
            ok = 0xFFDCFCE7.toInt(),
            bad = 0xFFFEF9C3.toInt(),
            badText = 0xFFFFFFFF.toInt(),
            warn = 0xFFFEF9C3.toInt(),
            info = 0xFFE0F2FE.toInt(),
            purple = 0xFFF3E8FF.toInt(),
            progressTrack = 0x3DFFFFFF,
            progressFill = 0xFFFFFFFF.toInt(),
            glyphOnAccent = 0xFFA61010.toInt(),
            isLightBg = false,
            cellBg = 0xFF8A0E0E.toInt(),
            cellStroke = 0x3DFFFFFF,
            cellBadBg = 0xFF850D0D.toInt(),
            cellBadStroke = 0xFFFEF9C3.toInt(),
            cellWarnBg = defaultCellWarnBg(0xFFCC1616.toInt(), 0xFFA61010.toInt(), false),
            cellWarnStroke = withAlpha(0xFFFEF9C3.toInt(), 0xBF),
            divider = 0x3DFFFFFF,
            reasonBg = 0x94540606.toInt(),
            reasonStroke = 0xA6FFFFFF.toInt(),
            reasonText = 0xFFFFFFFF.toInt()
        )
    } else {
        Colors(
            bgTop = 0xFF751010.toInt(),
            bgBottom = 0xFF500909.toInt(),
            accent = 0xFFFCA5A5.toInt(),
            accentText = 0xFFFEE2E2.toInt(),
            pillBg = 0x42FCA5A5,
            pillStroke = 0xFFFEE2E2.toInt(),
            pillText = 0xFFFFFFFF.toInt(),
            cardStroke = 0xFFFCA5A5.toInt(),
            textPrimary = 0xFFFFFFFF.toInt(),
            textSecondary = 0xFFFEE2E2.toInt(),
            textTertiary = 0xFFFECACA.toInt(),
            ok = 0xFF86EFAC.toInt(),
            bad = 0xFFFEF08A.toInt(),
            badText = 0xFFFFFFFF.toInt(),
            warn = 0xFFFDE047.toInt(),
            info = 0xFF7DD3FC.toInt(),
            purple = 0xFFC4B5FD.toInt(),
            progressTrack = 0x2EFFFFFF,
            progressFill = 0xFFFCA5A5.toInt(),
            glyphOnAccent = 0xFF500909.toInt(),
            isLightBg = false,
            cellBg = 0xFF4B0808.toInt(),
            cellStroke = 0x29FFFFFF,
            cellBadBg = 0xFF821313.toInt(),
            cellBadStroke = 0xFFFEF08A.toInt(),
            cellWarnBg = defaultCellWarnBg(0xFF751010.toInt(), 0xFF500909.toInt(), false),
            cellWarnStroke = withAlpha(0xFFFDE047.toInt(), 0xBF),
            divider = 0x2EFFFFFF,
            reasonBg = 0x99360606.toInt(),
            reasonStroke = 0x94FECACA.toInt(),
            reasonText = 0xFFFFFFFF.toInt()
        )
    }

    /** Estado 4 (G1 · Grafite + Vermelho Vivo): Trajeto Real Pior / Tempo Ruim (VOCÊ DECIDE). */
    private fun buildWorseRoutePalette(night: Boolean): Colors = if (!night) {
        Colors(
            bgTop = 0xFF242833.toInt(),
            bgBottom = 0xFF151821.toInt(),
            accent = 0xFFEF4444.toInt(),
            accentText = 0xFFFCA5A5.toInt(),
            pillBg = 0x38EF4444,
            pillStroke = 0xFFF87171.toInt(),
            pillText = 0xFFFEE2E2.toInt(),
            cardStroke = 0xFFEF4444.toInt(),
            textPrimary = 0xFFFFFFFF.toInt(),
            textSecondary = 0xFFE2E8F0.toInt(),
            textTertiary = 0xFFCBD5E1.toInt(),
            ok = 0xFF4ADE80.toInt(),
            bad = 0xFFFCA5A5.toInt(),
            badText = 0xFFFEE2E2.toInt(),
            warn = 0xFFFDE047.toInt(),
            info = 0xFF7DD3FC.toInt(),
            purple = 0xFFC4B5FD.toInt(),
            progressTrack = 0x24FFFFFF,
            progressFill = 0xFFEF4444.toInt(),
            glyphOnAccent = 0xFFFFFFFF.toInt(),
            isLightBg = false,
            cellBg = 0xFF191D26.toInt(),
            cellStroke = 0x47EF4444,
            cellBadBg = 0xFF4C1D24.toInt(),
            cellBadStroke = 0xFFF87171.toInt(),
            divider = 0x4DEF4444
        )
    } else {
        Colors(
            bgTop = 0xFF161922.toInt(),
            bgBottom = 0xFF0C0E14.toInt(),
            accent = 0xFFEF4444.toInt(),
            accentText = 0xFFFCA5A5.toInt(),
            pillBg = 0x38EF4444,
            pillStroke = 0xFFF87171.toInt(),
            pillText = 0xFFFEE2E2.toInt(),
            cardStroke = 0xFFEF4444.toInt(),
            textPrimary = 0xFFF8FAFC.toInt(),
            textSecondary = 0xFFCBD5E1.toInt(),
            textTertiary = 0xFF94A3B8.toInt(),
            ok = 0xFF4ADE80.toInt(),
            bad = 0xFFF87171.toInt(),
            badText = 0xFFFECACA.toInt(),
            warn = 0xFFFBBF24.toInt(),
            info = 0xFF7DD3FC.toInt(),
            purple = 0xFFC4B5FD.toInt(),
            progressTrack = 0x1FFFFFFF,
            progressFill = 0xFFEF4444.toInt(),
            glyphOnAccent = 0xFFFFFFFF.toInt(),
            isLightBg = false,
            cellBg = 0xFF10131B.toInt(),
            cellStroke = 0x3DEF4444,
            cellBadBg = 0xFF3E151B.toInt(),
            cellBadStroke = 0xFFF87171.toInt(),
            divider = 0x42EF4444
        )
    }

    /** Estado 5 (A3 · Amarelo Solar Brilhante): Amarelo real para Local Incerto / Retorno à área / Aviso (sol e noite). */
    private fun buildSolarYellowPalette(night: Boolean): Colors = if (!night) {
        Colors(
            bgTop = 0xFFFDE047.toInt(),
            bgBottom = 0xFFFACC15.toInt(),
            accent = 0xFF09090B.toInt(),
            accentText = 0xFF09090B.toInt(),
            pillBg = 0xFF09090B.toInt(),
            pillStroke = 0xFF09090B.toInt(),
            pillText = 0xFFFEF08A.toInt(),
            cardStroke = 0xFF09090B.toInt(),
            textPrimary = 0xFF09090B.toInt(),
            textSecondary = 0xFF18181B.toInt(),
            textTertiary = 0xFF27272A.toInt(),
            ok = 0xFF065F46.toInt(),
            bad = 0xFF7F1D1D.toInt(),
            badText = 0xFF7F1D1D.toInt(),
            warn = 0xFF713F12.toInt(),
            info = 0xFF0C4A6E.toInt(),
            purple = 0xFF4C1D95.toInt(),
            progressTrack = 0x3309090B,
            progressFill = 0xFF09090B.toInt(),
            glyphOnAccent = 0xFFFDE047.toInt(),
            isLightBg = true,
            cellBg = 0xFFFEED8E.toInt(),
            cellStroke = 0x2E09090B,
            cellBadBg = 0xFFF0B432.toInt(),
            cellBadStroke = 0xFF7F1D1D.toInt(),
            divider = 0x3309090B
        )
    } else {
        Colors(
            bgTop = 0xFFD8AD12.toInt(),
            bgBottom = 0xFFC4970C.toInt(),
            accent = 0xFF09090B.toInt(),
            accentText = 0xFF09090B.toInt(),
            pillBg = 0xFF09090B.toInt(),
            pillStroke = 0xFF09090B.toInt(),
            pillText = 0xFFFEF08A.toInt(),
            cardStroke = 0xFFFEF08A.toInt(),
            textPrimary = 0xFF09090B.toInt(),
            textSecondary = 0xFF141417.toInt(),
            textTertiary = 0xFF18181B.toInt(),
            ok = 0xFF042411.toInt(),
            bad = 0xFF4C0808.toInt(),
            badText = 0xFF4C0808.toInt(),
            warn = 0xFF351202.toInt(),
            info = 0xFF072940.toInt(),
            purple = 0xFF310654.toInt(),
            progressTrack = 0x3809090B,
            progressFill = 0xFF09090B.toInt(),
            glyphOnAccent = 0xFFFEF08A.toInt(),
            isLightBg = true,
            cellBg = 0xFFE2C242.toInt(),
            cellStroke = 0x3809090B,
            cellBadBg = 0xFFDCA72E.toInt(),
            cellBadStroke = 0xFF4C0808.toInt(),
            divider = 0x3809090B
        )
    }

    /** Estado 6: Preto Obsidiana — Rota Sem Resposta (/v1/traffic timeout / 429). */
    private fun buildNoTrafficResponsePalette(night: Boolean): Colors = if (!night) {
        Colors(
            bgTop = 0xFF111318.toInt(),
            bgBottom = 0xFF08090C.toInt(),
            accent = 0xFF94A3B8.toInt(),
            accentText = 0xFFE2E8F0.toInt(),
            pillBg = withAlpha(0x94A3B8, 0x2E),
            pillStroke = 0xFF94A3B8.toInt(),
            pillText = 0xFFF8FAFC.toInt(),
            cardStroke = 0xFF64748B.toInt(),
            textPrimary = 0xFFFFFFFF.toInt(),
            textSecondary = 0xFFCBD5E1.toInt(),
            textTertiary = 0xFF94A3B8.toInt(),
            ok = 0xFF4ADE80.toInt(),
            bad = 0xFFF87171.toInt(),
            badText = 0xFFFECACA.toInt(),
            warn = 0xFFFDE047.toInt(),
            info = 0xFF7DD3FC.toInt(),
            purple = 0xFFC4B5FD.toInt(),
            progressTrack = withAlpha(0xFFFFFF, 0x24),
            progressFill = 0xFF94A3B8.toInt(),
            glyphOnAccent = 0xFF08090C.toInt(),
            isLightBg = false,
            cellBg = 0xFF171A21.toInt(),
            cellStroke = withAlpha(0x94A3B8, 0x38),
            cellBadBg = 0xFF2B1418.toInt(),
            cellBadStroke = withAlpha(0xF87171, 0xAD),
            cellWarnBg = 0xFF292211.toInt(),
            cellWarnStroke = withAlpha(0xFDE047, 0xB8),
            divider = withAlpha(0x94A3B8, 0x38)
        )
    } else {
        Colors(
            bgTop = 0xFF090B0E.toInt(),
            bgBottom = 0xFF040507.toInt(),
            accent = 0xFFCBD5E1.toInt(),
            accentText = 0xFFF1F5F9.toInt(),
            pillBg = withAlpha(0xCBD5E1, 0x29),
            pillStroke = withAlpha(0xCBD5E1, 0x7A),
            pillText = 0xFFF1F5F9.toInt(),
            cardStroke = withAlpha(0x94A3B8, 0x75),
            textPrimary = 0xFFF8FAFC.toInt(),
            textSecondary = 0xFFCBD5E1.toInt(),
            textTertiary = 0xFF94A3B8.toInt(),
            ok = 0xFF4ADE80.toInt(),
            bad = 0xFFF87171.toInt(),
            badText = 0xFFFECACA.toInt(),
            warn = 0xFFFBBF24.toInt(),
            info = 0xFF7DD3FC.toInt(),
            purple = 0xFFC4B5FD.toInt(),
            progressTrack = withAlpha(0xF8FAFC, 0x1F),
            progressFill = 0xFFCBD5E1.toInt(),
            glyphOnAccent = 0xFF040507.toInt(),
            isLightBg = false,
            cellBg = 0xFF11141B.toInt(),
            cellStroke = withAlpha(0xCBD5E1, 0x29),
            cellBadBg = 0xFF261115.toInt(),
            cellBadStroke = withAlpha(0xF87171, 0xA6),
            cellWarnBg = 0xFF241E0F.toInt(),
            cellWarnStroke = withAlpha(0xFBBF24, 0xAD),
            divider = withAlpha(0xCBD5E1, 0x29)
        )
    }

    /**
     * Aplica transformacao/selecao de paleta acessivel para daltonismo com contraste WCAG >= 4.5:1 garantido.
     * [ColorBlindMode.NORMAL] devolve [colors] intacto sem nenhuma alteracao.
     */
    fun applyColorBlindMode(
        colors: Colors,
        decision: Decision,
        night: Boolean,
        mode: ColorBlindMode,
        isChecking: Boolean = false,
        isWorseRoute: Boolean = false,
        isNoTraffic: Boolean = false
    ): Colors {
        if (mode == ColorBlindMode.NORMAL) return colors

        // Estados neutros (Conferindo / Sem Resposta / Trajeto Pior) preservam identidade estrutural
        // e remapeiam os tokens semanticos ok/bad/warn/accent para eixos seguros ao daltonismo.
        if (isChecking || isNoTraffic) {
            val isTrit = mode == ColorBlindMode.TRITANOPIA
            val ok = ensureContrastOnDark(
                if (isTrit) (if (night) 0xFF5EEAD4.toInt() else 0xFF99F6E4.toInt())
                else (if (night) 0xFF7DD3FC.toInt() else 0xFFBAE6FD.toInt()),
                colors.bgTop, colors.bgBottom, 4.6
            )
            val bad = ensureContrastOnDark(
                if (isTrit) (if (night) 0xFFFDA4AF.toInt() else 0xFFFECDD3.toInt())
                else (if (night) 0xFFFDBA74.toInt() else 0xFFFED7AA.toInt()),
                colors.bgTop, colors.bgBottom, 4.6
            )
            val warn = ensureContrastOnDark(
                if (isTrit) (if (night) 0xFFFFE4E6.toInt() else 0xFFFFF1F2.toInt())
                else (if (night) 0xFFFDE047.toInt() else 0xFFFEF08A.toInt()),
                colors.bgTop, colors.bgBottom, 4.6
            )
            return colors.copy(
                ok = ok,
                bad = bad,
                badText = blend(bad, colors.textPrimary, 0.45f),
                warn = warn,
                cellBadStroke = withAlpha(bad, 0xB8),
                cellWarnStroke = withAlpha(warn, 0xB8)
            )
        }

        if (isWorseRoute) {
            val isTrit = mode == ColorBlindMode.TRITANOPIA
            val acc = if (isTrit) 0xFFFDA4AF.toInt() else 0xFFFDBA74.toInt()
            val accText = if (isTrit) 0xFFFFE4E6.toInt() else 0xFFFFEDD5.toInt()
            val ok = if (isTrit) 0xFF5EEAD4.toInt() else 0xFF7DD3FC.toInt()
            val bad = acc
            val warn = if (isTrit) 0xFFFFF1F2.toInt() else 0xFFFEF08A.toInt()
            return colors.copy(
                accent = acc,
                accentText = accText,
                pillBg = withAlpha(acc, 0x38),
                pillStroke = accText,
                pillText = accText,
                cardStroke = acc,
                ok = ok,
                bad = bad,
                badText = accText,
                warn = warn,
                progressFill = acc,
                glyphOnAccent = opaque(colors.bgBottom),
                cellBadBg = if (isTrit) (if (night) 0xFF420D1B.toInt() else 0xFF521122.toInt()) else (if (night) 0xFF431A05.toInt() else 0xFF522007.toInt()),
                cellBadStroke = acc,
                divider = withAlpha(acc, 0x4D)
            )
        }

        return when (mode) {
            ColorBlindMode.NORMAL -> colors
            ColorBlindMode.PROTANOPIA -> buildProtanopiaPalette(decision, night)
            ColorBlindMode.DEUTERANOPIA -> buildDeuteranopiaPalette(decision, night)
            ColorBlindMode.TRITANOPIA -> buildTritanopiaPalette(decision, night)
        }
    }

    private fun buildProtanopiaPalette(decision: Decision, night: Boolean): Colors = when (decision) {
        Decision.INSIDE_AREA -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFF0B4F9C.toInt(), bgBottom = 0xFF083A75.toInt(),
                accent = 0xFF7DD3FC.toInt(), accentText = 0xFFE0F2FE.toInt(),
                pillBg = withAlpha(0x041E3D, 0x75),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFE2E8F0.toInt(), textTertiary = 0xFFCBD5E1.toInt(),
                ok = 0xFF7DD3FC.toInt(), bad = 0xFFFDBA74.toInt(), warn = 0xFFFEF08A.toInt(),
                info = 0xFFE0F2FE.toInt(), purple = 0xFFDDD6FE.toInt(),
                cellBg = 0xFF062D5A.toInt(), cellBadBg = 0xFF5C2204.toInt(), cellWarnBg = 0xFF4E3306.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF082347.toInt(), bgBottom = 0xFF05162E.toInt(),
                accent = 0xFF38BDF8.toInt(), accentText = 0xFFBAE6FD.toInt(),
                pillBg = withAlpha(0x38BDF8, 0x33),
                textPrimary = 0xFFF2EFE9.toInt(), textSecondary = 0xFFCBD5E1.toInt(), textTertiary = 0xFF94A3B8.toInt(),
                ok = 0xFF38BDF8.toInt(), bad = 0xFFFDBA74.toInt(), warn = 0xFFFDE047.toInt(),
                info = 0xFFBAE6FD.toInt(), purple = 0xFFC4B5FD.toInt(),
                cellBg = 0xFF061933.toInt(), cellBadBg = 0xFF451A03.toInt(), cellWarnBg = 0xFF3D2605.toInt()
            )
        }
        Decision.OUTSIDE_AREA -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFFA83E00.toInt(), bgBottom = 0xFF822E00.toInt(),
                accent = 0xFFFFFFFF.toInt(), accentText = 0xFFFFFFFF.toInt(),
                pillBg = 0x94521C00.toInt(),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFFFF7ED.toInt(), textTertiary = 0xFFFFEDD5.toInt(),
                ok = 0xFFBAE6FD.toInt(), bad = 0xFFFEF9C3.toInt(), warn = 0xFFFEF9C3.toInt(),
                info = 0xFFE0F2FE.toInt(), purple = 0xFFEDE9FE.toInt(),
                cellBg = 0xFF6B2600.toInt(), cellBadBg = 0xFF5E2000.toInt(), cellWarnBg = 0xFF5C2C00.toInt(),
                reasonBg = 0x94421500.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF5C2204.toInt(), bgBottom = 0xFF3D1602.toInt(),
                accent = 0xFFFDBA74.toInt(), accentText = 0xFFFFEDD5.toInt(),
                pillBg = 0x42FDBA74,
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFFFEDD5.toInt(), textTertiary = 0xFFFED7AA.toInt(),
                ok = 0xFF7DD3FC.toInt(), bad = 0xFFFEF08A.toInt(), warn = 0xFFFDE047.toInt(),
                info = 0xFFBAE6FD.toInt(), purple = 0xFFDDD6FE.toInt(),
                cellBg = 0xFF3A1502.toInt(), cellBadBg = 0xFF6E2905.toInt(), cellWarnBg = 0xFF422603.toInt(),
                reasonBg = 0x992E1001.toInt()
            )
        }
        Decision.INTER_ZONE -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFF5B21B6.toInt(), bgBottom = 0xFF46188E.toInt(),
                accent = 0xFFDDD6FE.toInt(), accentText = 0xFFEDE9FE.toInt(),
                pillBg = withAlpha(0x2E1065, 0x75),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFEDE9FE.toInt(), textTertiary = 0xFFDDD6FE.toInt(),
                ok = 0xFF7DD3FC.toInt(), bad = 0xFFFDBA74.toInt(), warn = 0xFFFEF08A.toInt(),
                info = 0xFFBAE6FD.toInt(), purple = 0xFFDDD6FE.toInt(),
                cellBg = 0xFF381373.toInt(), cellBadBg = 0xFF5A1F0A.toInt(), cellWarnBg = 0xFF4C2D05.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF241447.toInt(), bgBottom = 0xFF180D31.toInt(),
                accent = 0xFFC4B5FD.toInt(), accentText = 0xFFEDE9FE.toInt(),
                pillBg = withAlpha(0xC4B5FD, 0x33),
                textPrimary = 0xFFF2EFE9.toInt(), textSecondary = 0xFFDDD6FE.toInt(), textTertiary = 0xFFC4B5FD.toInt(),
                ok = 0xFF7DD3FC.toInt(), bad = 0xFFFDBA74.toInt(), warn = 0xFFFDE047.toInt(),
                info = 0xFFBAE6FD.toInt(), purple = 0xFFDDD6FE.toInt(),
                cellBg = 0xFF190E33.toInt(), cellBadBg = 0xFF471B06.toInt(), cellWarnBg = 0xFF3B2505.toInt()
            )
        }
        Decision.RETURN_TO_AREA, Decision.UNCERTAIN, Decision.UNKNOWN_KEEP -> if (!night) {
            colorBlindLightColors(
                bgTop = 0xFFFEF08A.toInt(), bgBottom = 0xFFFDE047.toInt(),
                pillText = 0xFFFEF08A.toInt(), cardStroke = 0xFF09090B.toInt(),
                textSecondary = 0xFF18181B.toInt(), textTertiary = 0xFF27272A.toInt(),
                ok = 0xFF0B4F9C.toInt(), bad = 0xFF7C2D12.toInt(), warn = 0xFF451A03.toInt(),
                info = 0xFF0C4A6E.toInt(), purple = 0xFF4C1D95.toInt(),
                cellBg = 0xFFFEF9C3.toInt(), cellBadBg = 0xFFFED7AA.toInt(), cellWarnBg = 0xFFFEF3C7.toInt()
            )
        } else {
            colorBlindLightColors(
                bgTop = 0xFFDEC142.toInt(), bgBottom = 0xFFCCA928.toInt(),
                pillText = 0xFFFEF08A.toInt(), cardStroke = 0xFFFEF08A.toInt(),
                textSecondary = 0xFF141417.toInt(), textTertiary = 0xFF18181B.toInt(),
                ok = 0xFF062F66.toInt(), bad = 0xFF5C1B05.toInt(), warn = 0xFF351202.toInt(),
                info = 0xFF082F49.toInt(), purple = 0xFF310654.toInt(),
                cellBg = 0xFFE7CF6A.toInt(), cellBadBg = 0xFFE6B970.toInt(), cellWarnBg = 0xFFECD67E.toInt()
            )
        }
    }

    private fun buildDeuteranopiaPalette(decision: Decision, night: Boolean): Colors = when (decision) {
        Decision.INSIDE_AREA -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFF075985.toInt(), bgBottom = 0xFF0C4A6E.toInt(),
                accent = 0xFF7DD3FC.toInt(), accentText = 0xFFE0F2FE.toInt(),
                pillBg = withAlpha(0x052C42, 0x75),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFE0F2FE.toInt(), textTertiary = 0xFFBAE6FD.toInt(),
                ok = 0xFF7DD3FC.toInt(), bad = 0xFFFED7AA.toInt(), warn = 0xFFFEF08A.toInt(),
                info = 0xFFE0F2FE.toInt(), purple = 0xFFDDD6FE.toInt(),
                cellBg = 0xFF08334C.toInt(), cellBadBg = 0xFF5C2204.toInt(), cellWarnBg = 0xFF4A2E05.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF07293D.toInt(), bgBottom = 0xFF041B29.toInt(),
                accent = 0xFF38BDF8.toInt(), accentText = 0xFFBAE6FD.toInt(),
                pillBg = withAlpha(0x38BDF8, 0x33),
                textPrimary = 0xFFF2EFE9.toInt(), textSecondary = 0xFFCBD5E1.toInt(), textTertiary = 0xFF94A3B8.toInt(),
                ok = 0xFF38BDF8.toInt(), bad = 0xFFFDBA74.toInt(), warn = 0xFFFDE047.toInt(),
                info = 0xFFBAE6FD.toInt(), purple = 0xFFC4B5FD.toInt(),
                cellBg = 0xFF051E2E.toInt(), cellBadBg = 0xFF471B04.toInt(), cellWarnBg = 0xFF3A2404.toInt()
            )
        }
        Decision.OUTSIDE_AREA -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFF9A3412.toInt(), bgBottom = 0xFF7C2D12.toInt(),
                accent = 0xFFFFFFFF.toInt(), accentText = 0xFFFFFFFF.toInt(),
                pillBg = 0x944D1908.toInt(),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFFFF7ED.toInt(), textTertiary = 0xFFFFEDD5.toInt(),
                ok = 0xFFBAE6FD.toInt(), bad = 0xFFFEF9C3.toInt(), warn = 0xFFFEF9C3.toInt(),
                info = 0xFFE0F2FE.toInt(), purple = 0xFFEDE9FE.toInt(),
                cellBg = 0xFF61200A.toInt(), cellBadBg = 0xFF561B08.toInt(), cellWarnBg = 0xFF542806.toInt(),
                reasonBg = 0x943D1306.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF581E0B.toInt(), bgBottom = 0xFF3B1306.toInt(),
                accent = 0xFFFDBA74.toInt(), accentText = 0xFFFFEDD5.toInt(),
                pillBg = 0x42FDBA74,
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFFFEDD5.toInt(), textTertiary = 0xFFFED7AA.toInt(),
                ok = 0xFF7DD3FC.toInt(), bad = 0xFFFEF08A.toInt(), warn = 0xFFFDE047.toInt(),
                info = 0xFFBAE6FD.toInt(), purple = 0xFFDDD6FE.toInt(),
                cellBg = 0xFF381205.toInt(), cellBadBg = 0xFF6B250E.toInt(), cellWarnBg = 0xFF422405.toInt(),
                reasonBg = 0x992B0D04.toInt()
            )
        }
        Decision.INTER_ZONE -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFF4338CA.toInt(), bgBottom = 0xFF312E81.toInt(),
                accent = 0xFFC7D2FE.toInt(), accentText = 0xFFE0E7FF.toInt(),
                pillBg = withAlpha(0x1E1B4B, 0x75),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFE0E7FF.toInt(), textTertiary = 0xFFC7D2FE.toInt(),
                ok = 0xFF7DD3FC.toInt(), bad = 0xFFFDBA74.toInt(), warn = 0xFFFEF08A.toInt(),
                info = 0xFFBAE6FD.toInt(), purple = 0xFFDDD6FE.toInt(),
                cellBg = 0xFF262163.toInt(), cellBadBg = 0xFF572009.toInt(), cellWarnBg = 0xFF472A06.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF1E1B4B.toInt(), bgBottom = 0xFF141236.toInt(),
                accent = 0xFFA5B4FC.toInt(), accentText = 0xFFE0E7FF.toInt(),
                pillBg = withAlpha(0xA5B4FC, 0x33),
                textPrimary = 0xFFF2EFE9.toInt(), textSecondary = 0xFFC7D2FE.toInt(), textTertiary = 0xFFA5B4FC.toInt(),
                ok = 0xFF7DD3FC.toInt(), bad = 0xFFFDBA74.toInt(), warn = 0xFFFDE047.toInt(),
                info = 0xFFBAE6FD.toInt(), purple = 0xFFDDD6FE.toInt(),
                cellBg = 0xFF16143B.toInt(), cellBadBg = 0xFF451905.toInt(), cellWarnBg = 0xFF392305.toInt()
            )
        }
        Decision.RETURN_TO_AREA, Decision.UNCERTAIN, Decision.UNKNOWN_KEEP -> if (!night) {
            colorBlindLightColors(
                bgTop = 0xFFFDE68A.toInt(), bgBottom = 0xFFFCD34D.toInt(),
                pillText = 0xFFFDE68A.toInt(), cardStroke = 0xFF09090B.toInt(),
                textSecondary = 0xFF18181B.toInt(), textTertiary = 0xFF27272A.toInt(),
                ok = 0xFF075985.toInt(), bad = 0xFF7C2D12.toInt(), warn = 0xFF451A03.toInt(),
                info = 0xFF0C4A6E.toInt(), purple = 0xFF3730A3.toInt(),
                cellBg = 0xFFFEF3C7.toInt(), cellBadBg = 0xFFFED7AA.toInt(), cellWarnBg = 0xFFFEF9C3.toInt()
            )
        } else {
            colorBlindLightColors(
                bgTop = 0xFFDFBD48.toInt(), bgBottom = 0xFFCCA52B.toInt(),
                pillText = 0xFFFDE68A.toInt(), cardStroke = 0xFFFDE68A.toInt(),
                textSecondary = 0xFF141417.toInt(), textTertiary = 0xFF18181B.toInt(),
                ok = 0xFF063854.toInt(), bad = 0xFF5C1B05.toInt(), warn = 0xFF351202.toInt(),
                info = 0xFF082F49.toInt(), purple = 0xFF261E6E.toInt(),
                cellBg = 0xFFE8CC6D.toInt(), cellBadBg = 0xFFE6B672.toInt(), cellWarnBg = 0xFFEED582.toInt()
            )
        }
    }

    private fun buildTritanopiaPalette(decision: Decision, night: Boolean): Colors = when (decision) {
        Decision.INSIDE_AREA -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFF065F5B.toInt(), bgBottom = 0xFF044744.toInt(),
                accent = 0xFF5EEAD4.toInt(), accentText = 0xFFCCFBF1.toInt(),
                pillBg = withAlpha(0x022C2A, 0x75),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFCCFBF1.toInt(), textTertiary = 0xFF99F6E4.toInt(),
                ok = 0xFF99F6E4.toInt(), bad = 0xFFFECDD3.toInt(), warn = 0xFFFFE4E6.toInt(),
                info = 0xFFCCFBF1.toInt(), purple = 0xFFE2E8F0.toInt(),
                cellBg = 0xFF043A37.toInt(), cellBadBg = 0xFF5E0D1D.toInt(), cellWarnBg = 0xFF4A262B.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF062B2B.toInt(), bgBottom = 0xFF041D1D.toInt(),
                accent = 0xFF2DD4BF.toInt(), accentText = 0xFF99F6E4.toInt(),
                pillBg = withAlpha(0x2DD4BF, 0x33),
                textPrimary = 0xFFF2EFE9.toInt(), textSecondary = 0xFFCCFBF1.toInt(), textTertiary = 0xFF99F6E4.toInt(),
                ok = 0xFF5EEAD4.toInt(), bad = 0xFFFDA4AF.toInt(), warn = 0xFFFECDD3.toInt(),
                info = 0xFF99F6E4.toInt(), purple = 0xFFCBD5E1.toInt(),
                cellBg = 0xFF052020.toInt(), cellBadBg = 0xFF4A0A17.toInt(), cellWarnBg = 0xFF3B1D22.toInt()
            )
        }
        Decision.OUTSIDE_AREA -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFFB81434.toInt(), bgBottom = 0xFF910D27.toInt(),
                accent = 0xFFFFFFFF.toInt(), accentText = 0xFFFFFFFF.toInt(),
                pillBg = 0x945C0819.toInt(),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFFFF1F2.toInt(), textTertiary = 0xFFFFE4E6.toInt(),
                ok = 0xFF99F6E4.toInt(), bad = 0xFFFFF1F2.toInt(), warn = 0xFFFFE4E6.toInt(),
                info = 0xFFCCFBF1.toInt(), purple = 0xFFF1F5F9.toInt(),
                cellBg = 0xFF750A1F.toInt(), cellBadBg = 0xFF6B091C.toInt(), cellWarnBg = 0xFF5E1723.toInt(),
                reasonBg = 0x944A0613.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF630A1C.toInt(), bgBottom = 0xFF420612.toInt(),
                accent = 0xFFFDA4AF.toInt(), accentText = 0xFFFFE4E6.toInt(),
                pillBg = 0x42FDA4AF,
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFFFE4E6.toInt(), textTertiary = 0xFFFECDD3.toInt(),
                ok = 0xFF5EEAD4.toInt(), bad = 0xFFFFF1F2.toInt(), warn = 0xFFFFE4E6.toInt(),
                info = 0xFF99F6E4.toInt(), purple = 0xFFE2E8F0.toInt(),
                cellBg = 0xFF3D0611.toInt(), cellBadBg = 0xFF730C21.toInt(), cellWarnBg = 0xFF4A131C.toInt(),
                reasonBg = 0x9930040D.toInt()
            )
        }
        Decision.INTER_ZONE -> if (!night) {
            colorBlindDarkColors(
                bgTop = 0xFF334155.toInt(), bgBottom = 0xFF1E293B.toInt(),
                accent = 0xFFE2E8F0.toInt(), accentText = 0xFFF8FAFC.toInt(),
                pillBg = withAlpha(0x0F172A, 0x75),
                textPrimary = 0xFFFFFFFF.toInt(), textSecondary = 0xFFE2E8F0.toInt(), textTertiary = 0xFFCBD5E1.toInt(),
                ok = 0xFF5EEAD4.toInt(), bad = 0xFFFDA4AF.toInt(), warn = 0xFFFFE4E6.toInt(),
                info = 0xFF99F6E4.toInt(), purple = 0xFFE2E8F0.toInt(),
                cellBg = 0xFF1E293B.toInt(), cellBadBg = 0xFF541222.toInt(), cellWarnBg = 0xFF3E262E.toInt()
            )
        } else {
            colorBlindDarkColors(
                bgTop = 0xFF18202C.toInt(), bgBottom = 0xFF0F151E.toInt(),
                accent = 0xFFCBD5E1.toInt(), accentText = 0xFFF1F5F9.toInt(),
                pillBg = withAlpha(0xCBD5E1, 0x33),
                textPrimary = 0xFFF2EFE9.toInt(), textSecondary = 0xFFCBD5E1.toInt(), textTertiary = 0xFF94A3B8.toInt(),
                ok = 0xFF5EEAD4.toInt(), bad = 0xFFFDA4AF.toInt(), warn = 0xFFFECDD3.toInt(),
                info = 0xFF99F6E4.toInt(), purple = 0xFFCBD5E1.toInt(),
                cellBg = 0xFF111722.toInt(), cellBadBg = 0xFF450E1C.toInt(), cellWarnBg = 0xFF331E26.toInt()
            )
        }
        Decision.RETURN_TO_AREA, Decision.UNCERTAIN, Decision.UNKNOWN_KEEP -> if (!night) {
            colorBlindLightColors(
                bgTop = 0xFFFFE4E6.toInt(), bgBottom = 0xFFFECDD3.toInt(),
                pillText = 0xFFFFE4E6.toInt(), cardStroke = 0xFF09090B.toInt(),
                textSecondary = 0xFF18181B.toInt(), textTertiary = 0xFF27272A.toInt(),
                ok = 0xFF044E4A.toInt(), bad = 0xFF881337.toInt(), warn = 0xFF334155.toInt(),
                info = 0xFF0F4C5C.toInt(), purple = 0xFF334155.toInt(),
                cellBg = 0xFFFFF1F2.toInt(), cellBadBg = 0xFFFBCFE8.toInt(), cellWarnBg = 0xFFF8FAFC.toInt()
            )
        } else {
            colorBlindLightColors(
                bgTop = 0xFFE8B4BC.toInt(), bgBottom = 0xFFDA9CA7.toInt(),
                pillText = 0xFFFFE4E6.toInt(), cardStroke = 0xFFFFE4E6.toInt(),
                textSecondary = 0xFF141417.toInt(), textTertiary = 0xFF18181B.toInt(),
                ok = 0xFF033835.toInt(), bad = 0xFF6B0B27.toInt(), warn = 0xFF1E293B.toInt(),
                info = 0xFF073642.toInt(), purple = 0xFF1E293B.toInt(),
                cellBg = 0xFFF0C5CC.toInt(), cellBadBg = 0xFFE8AEBC.toInt(), cellWarnBg = 0xFFF2CFD5.toInt()
            )
        }
    }

    private fun colorBlindDarkColors(
        bgTop: Int,
        bgBottom: Int,
        accent: Int,
        accentText: Int,
        pillBg: Int,
        textPrimary: Int,
        textSecondary: Int,
        textTertiary: Int,
        ok: Int,
        bad: Int,
        warn: Int,
        info: Int,
        purple: Int,
        cellBg: Int,
        cellBadBg: Int,
        cellWarnBg: Int,
        reasonBg: Int = cellBg
    ): Colors = Colors(
        bgTop = opaque(bgTop),
        bgBottom = opaque(bgBottom),
        accent = opaque(accent),
        accentText = opaque(accentText),
        pillBg = pillBg,
        pillStroke = opaque(accentText),
        pillText = 0xFFFFFFFF.toInt(),
        cardStroke = opaque(accent),
        textPrimary = opaque(textPrimary),
        textSecondary = opaque(textSecondary),
        textTertiary = opaque(textTertiary),
        ok = opaque(ok),
        bad = opaque(bad),
        badText = 0xFFFFFFFF.toInt(),
        warn = opaque(warn),
        info = opaque(info),
        purple = opaque(purple),
        progressTrack = withAlpha(textPrimary, 0x26),
        progressFill = opaque(accent),
        glyphOnAccent = opaque(bgBottom),
        isLightBg = false,
        cellBg = opaque(cellBg),
        cellStroke = withAlpha(textPrimary, 0x28),
        cellBadBg = opaque(cellBadBg),
        cellBadStroke = opaque(bad),
        cellWarnBg = opaque(cellWarnBg),
        cellWarnStroke = withAlpha(warn, 0xBF),
        divider = withAlpha(textPrimary, 0x33),
        reasonBg = reasonBg,
        reasonStroke = withAlpha(accentText, 0xA6),
        reasonText = 0xFFFFFFFF.toInt()
    )

    private fun colorBlindLightColors(
        bgTop: Int,
        bgBottom: Int,
        pillText: Int,
        cardStroke: Int,
        textSecondary: Int,
        textTertiary: Int,
        ok: Int,
        bad: Int,
        warn: Int,
        info: Int,
        purple: Int,
        cellBg: Int,
        cellBadBg: Int,
        cellWarnBg: Int
    ): Colors = Colors(
        bgTop = opaque(bgTop),
        bgBottom = opaque(bgBottom),
        accent = 0xFF09090B.toInt(),
        accentText = 0xFF09090B.toInt(),
        pillBg = 0xFF09090B.toInt(),
        pillStroke = 0xFF09090B.toInt(),
        pillText = opaque(pillText),
        cardStroke = opaque(cardStroke),
        textPrimary = 0xFF09090B.toInt(),
        textSecondary = opaque(textSecondary),
        textTertiary = opaque(textTertiary),
        ok = opaque(ok),
        bad = opaque(bad),
        badText = opaque(bad),
        warn = opaque(warn),
        info = opaque(info),
        purple = opaque(purple),
        progressTrack = 0x3309090B,
        progressFill = 0xFF09090B.toInt(),
        glyphOnAccent = opaque(pillText),
        isLightBg = true,
        cellBg = opaque(cellBg),
        cellStroke = 0x3309090B,
        cellBadBg = opaque(cellBadBg),
        cellBadStroke = opaque(bad),
        cellWarnBg = opaque(cellWarnBg),
        cellWarnStroke = opaque(warn),
        divider = 0x3309090B
    )

    /** Cor de amostra para os botoes de cor do painel (mostra o fundo REAL que o card tera de dia). */
    fun swatch(userArgb: Int?, decision: Decision): Pair<Int, Int> {
        val c = build(userArgb, decision, night = false)
        return opaque(c.bgTop) to c.accent
    }

    /**
     * Estilo da tarja superior O1 (Sinal Obra: Preto + Amarelo) aplicada sobre o Card Original da zona
     * quando o trajeto real / transito piora (VOCE DECIDE).
     */
    data class WorseRouteBannerStyle(
        val bannerBg: Int,
        val bannerText: Int,
        val border: Int,
        val tagBg: Int,
        val tagText: Int,
        val glyphBg: Int,
        val glyphText: Int,
        val progressFill: Int
    )

    fun worseRouteBannerStyle(night: Boolean): WorseRouteBannerStyle = if (!night) {
        WorseRouteBannerStyle(
            bannerBg = 0xFF111114.toInt(),
            bannerText = 0xFFFDE047.toInt(),
            border = 0xFFFACC15.toInt(),
            tagBg = 0xFFFACC15.toInt(),
            tagText = 0xFF09090B.toInt(),
            glyphBg = 0xFFFACC15.toInt(),
            glyphText = 0xFF09090B.toInt(),
            progressFill = 0xFFFACC15.toInt()
        )
    } else {
        WorseRouteBannerStyle(
            bannerBg = 0xFF0B0B0E.toInt(),
            bannerText = 0xFFFDE047.toInt(),
            border = 0xFFEAB308.toInt(),
            tagBg = 0xFFEAB308.toInt(),
            tagText = 0xFF09090B.toInt(),
            glyphBg = 0xFFEAB308.toInt(),
            glyphText = 0xFF09090B.toInt(),
            progressFill = 0xFFEAB308.toInt()
        )
    }

    /**
     * Paleta do corpo do card de Trajeto Real Pior na variacao O1:
     * - Quando a corrida tem zona de destino conhecida (`destinationZoneHex` valido), usa 100% a paleta
     *   do Card Original dessa zona (Verde, Azul, Roxo, Ciano, Rosa, Branco);
     * - Quando o destino nao tem zona conhecida (ex.: local incerto sem zona), usa o fallback escuro limpo.
     */
    fun buildWorseRouteCardPalette(destinationZoneHex: String?, night: Boolean): Colors {
        val cleanHex = destinationZoneHex?.trim()?.takeIf {
            it.isNotBlank() &&
                !isCheckingHex(it) &&
                !isWorseRouteHex(it) &&
                !isNoTrafficResponseHex(it)
        }
        val argb = cleanHex?.let { parseHex(it) }
        return if (argb != null) {
            build(argb, Decision.INSIDE_AREA, night, isChecking = false)
        } else {
            buildWorseRoutePalette(night)
        }
    }

    /**
     * Paleta do rodape bicolor Z3 (Local Incerto A3): exibe a cor e o nome da regiao de destino
     * na base do card amarelo com alto contraste no sol e a noite (incluindo Branco e Ciano).
     */
    data class ZoneFooterColors(
        val bg: Int,
        val titleText: Int,
        val addressText: Int,
        val stroke: Int,
        val colorLabel: String
    )

    fun zoneFooterColors(zoneHex: String?, night: Boolean): ZoneFooterColors? {
        val clean = zoneHex?.trim()?.takeIf {
            it.isNotBlank() &&
                !isCheckingHex(it) &&
                !isWorseRouteHex(it) &&
                !isNoTrafficResponseHex(it)
        } ?: return null
        val argb = parseHex(clean) ?: return null
        val hsl = rgbToHsl(argb)
        val hue = hsl[0]
        val sat = hsl[1]
        val light = hsl[2]
        val isWhiteChoice = light >= 0.94f || (light >= 0.88f && sat <= 0.48f)
        if (isWhiteChoice) {
            return ZoneFooterColors(
                bg = if (!night) 0xFFF8FAFC.toInt() else 0xFFE2E8F0.toInt(),
                titleText = 0xFF09090B.toInt(),
                addressText = 0xFF334155.toInt(),
                stroke = 0xFF09090B.toInt(),
                colorLabel = "Branco"
            )
        }
        return when {
            hue in 100f..174f -> ZoneFooterColors(
                bg = if (!night) 0xFF14532D.toInt() else 0xFF0D3B20.toInt(),
                titleText = 0xFFFFFFFF.toInt(),
                addressText = 0xFFDCFCE7.toInt(),
                stroke = 0xFF4ADE80.toInt(),
                colorLabel = "Verde"
            )
            hue in 175f..202f -> ZoneFooterColors(
                bg = if (!night) 0xFF0E7490.toInt() else 0xFF164E63.toInt(),
                titleText = 0xFFFFFFFF.toInt(),
                addressText = 0xFFCFFAFE.toInt(),
                stroke = 0xFF22D3EE.toInt(),
                colorLabel = "Ciano"
            )
            hue in 203f..244f -> ZoneFooterColors(
                bg = if (!night) 0xFF1E3A8A.toInt() else 0xFF172554.toInt(),
                titleText = 0xFFFFFFFF.toInt(),
                addressText = 0xFFDBEAFE.toInt(),
                stroke = 0xFF60A5FA.toInt(),
                colorLabel = "Azul"
            )
            hue in 245f..305f -> ZoneFooterColors(
                bg = if (!night) 0xFF4C1D95.toInt() else 0xFF2E1065.toInt(),
                titleText = 0xFFFFFFFF.toInt(),
                addressText = 0xFFEDE9FE.toInt(),
                stroke = 0xFFA78BFA.toInt(),
                colorLabel = "Roxo"
            )
            hue in 306f..344f -> ZoneFooterColors(
                bg = if (!night) 0xFF831843.toInt() else 0xFF500724.toInt(),
                titleText = 0xFFFFFFFF.toInt(),
                addressText = 0xFFFCE7F3.toInt(),
                stroke = 0xFFF472B6.toInt(),
                colorLabel = "Rosa"
            )
            else -> {
                val darkBg = opaque(hslToRgb(hue, sat.coerceIn(0.45f, 0.78f), if (!night) 0.22f else 0.15f))
                val brightStroke = opaque(hslToRgb(hue, sat.coerceIn(0.55f, 0.85f), 0.65f))
                ZoneFooterColors(
                    bg = darkBg,
                    titleText = 0xFFFFFFFF.toInt(),
                    addressText = 0xFFE2E8F0.toInt(),
                    stroke = brightStroke,
                    colorLabel = "Zona"
                )
            }
        }
    }

    /** Fundos sutis das celulas da Grade Fixa 4 Colunas (100% opacos, mantendo contraste WCAG >= 4.5:1). */
    private fun defaultCellBg(bgTop: Int, bgBottom: Int, isLightBg: Boolean): Int {
        val mid = blend(opaque(bgTop), opaque(bgBottom), 0.5f)
        return if (isLightBg) {
            blend(mid, 0xFFFFFFFF.toInt(), 0.34f)
        } else if (relativeLuminance(mid) < 0.025) {
            blend(mid, 0xFFFFFFFF.toInt(), 0.045f)
        } else {
            blend(mid, 0xFF000000.toInt(), 0.24f)
        }
    }

    private fun defaultCellStroke(textPrimary: Int, isLightBg: Boolean): Int =
        withAlpha(textPrimary, if (isLightBg) 0x26 else 0x20)

    private fun defaultCellBadBg(bgTop: Int, bgBottom: Int, isLightBg: Boolean): Int {
        val mid = blend(opaque(bgTop), opaque(bgBottom), 0.5f)
        return if (isLightBg) {
            blend(mid, 0xFFFEE2E2.toInt(), 0.48f)
        } else if (relativeLuminance(mid) < 0.025) {
            blend(mid, 0xFF7F1D1D.toInt(), 0.28f)
        } else {
            val darker = blend(mid, 0xFF000000.toInt(), 0.30f)
            blend(darker, 0xFF7F1D1D.toInt(), 0.32f)
        }
    }

    private fun defaultCellWarnBg(bgTop: Int, bgBottom: Int, isLightBg: Boolean): Int {
        val mid = blend(opaque(bgTop), opaque(bgBottom), 0.5f)
        return if (isLightBg) {
            blend(mid, 0xFFFEF3C7.toInt(), 0.48f)
        } else if (relativeLuminance(mid) < 0.025) {
            blend(mid, 0xFF713F12.toInt(), 0.24f)
        } else {
            val darker = blend(mid, 0xFF000000.toInt(), 0.30f)
            blend(darker, 0xFF713F12.toInt(), 0.28f)
        }
    }

    // ------------------------------------------------------------------
    // Matematica de cor (sRGB / HSL / contraste WCAG)
    // ------------------------------------------------------------------

    fun red(c: Int) = (c shr 16) and 0xFF
    fun green(c: Int) = (c shr 8) and 0xFF
    fun blue(c: Int) = c and 0xFF
    fun alphaOf(c: Int) = (c ushr 24) and 0xFF

    fun withAlpha(c: Int, a: Int): Int = (a.coerceIn(0, 255) shl 24) or (c and 0x00FFFFFF)
    fun opaque(c: Int): Int = withAlpha(c, 0xFF)

    /** Mistura c1 com c2 (ratio = quanto de c2). Resultado opaco. */
    fun blend(c1: Int, c2: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (red(c1) * inv + red(c2) * ratio).roundToInt()
        val g = (green(c1) * inv + green(c2) * ratio).roundToInt()
        val b = (blue(c1) * inv + blue(c2) * ratio).roundToInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun rgbToHsl(c: Int): FloatArray {
        val r = red(c) / 255f
        val g = green(c) / 255f
        val b = blue(c) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2f
        if (mx == mn) return floatArrayOf(0f, 0f, l)
        val d = mx - mn
        val s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
        var h = when (mx) {
            r -> (g - b) / d + (if (g < b) 6f else 0f)
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        }
        h *= 60f
        return floatArrayOf(h, s, l)
    }

    fun hslToRgb(h: Float, s: Float, l: Float): Int {
        val hh = ((h % 360f) + 360f) % 360f
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((hh / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            hh < 60f -> Triple(c, x, 0f)
            hh < 120f -> Triple(x, c, 0f)
            hh < 180f -> Triple(0f, c, x)
            hh < 240f -> Triple(0f, x, c)
            hh < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun relativeLuminance(c: Int): Double {
        fun ch(v: Int): Double {
            val x = v / 255.0
            return if (x <= 0.03928) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(red(c)) + 0.7152 * ch(green(c)) + 0.0722 * ch(blue(c))
    }

    fun contrast(a: Int, b: Int): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** "#RRGGBB" ou "#AARRGGBB" -> ARGB (null se invalido). */
    fun parseHex(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val clean = raw.trim().removePrefix("#")
        return when (clean.length) {
            6 -> clean.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }
            8 -> clean.toLongOrNull(16)?.toInt()
            else -> null
        }
    }

    fun toHex(c: Int): String = String.format("#%06X", c and 0xFFFFFF)
}
