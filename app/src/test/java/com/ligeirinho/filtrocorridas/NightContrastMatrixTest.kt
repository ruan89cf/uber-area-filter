package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

/**
 * Matriz completa de contraste e conforto visual noturno (C1 — Opcao A):
 * Valida TODAS as combinacoes de preset, decisao, sentinelas (Checking, WorseRoute G1, NoTraffic Obsidian)
 * e zonas no modo noturno, sem pular nenhuma combinacao.
 */
class NightContrastMatrixTest {

    private val allNightColors: List<Pair<String, Int?>> = listOf(
        "null" to null,
        "VerdePadrao" to CardPalette.parseHex("#0A2E1D"),
        "VerdeEscuro" to CardPalette.parseHex("#1B5E20"),
        "VermelhoV2" to CardPalette.parseHex("#330A0A"),
        "VermelhoVivo" to CardPalette.parseHex("#B71C1C"),
        "Roxo" to CardPalette.parseHex("#271252"),
        "AmareloRetorno" to CardPalette.parseHex("#3B2806"),
        "AmareloSolar" to CardPalette.parseHex("#FFEB3B"),
        "Laranja" to CardPalette.parseHex("#E65100"),
        "Azul" to CardPalette.parseHex("#0D2A4A"),
        "Rosa" to CardPalette.parseHex("#880E4F"),
        "Ciano" to CardPalette.parseHex("#006064"),
        "CinzaNeutro" to CardPalette.parseHex("#263238"),
        "Preto" to CardPalette.parseHex("#111111"),
        "Branco" to CardPalette.parseHex("#FFFFFF"),
        "Checking" to CardPalette.parseHex(CardPalette.CHECKING_ROUTE_HEX),
        "WorseRouteG1" to CardPalette.parseHex(CardPalette.WORSE_ROUTE_HEX),
        "Obsidian" to CardPalette.parseHex(CardPalette.NO_TRAFFIC_RESPONSE_HEX)
    ) + CardPalette.ZONE_COLORS.map { (label, hex) -> "Zona_$label" to CardPalette.parseHex(hex) }

    @Test
    fun allNightPalettesMeetWcagContrastAndGlareLimits() {
        var testedCount = 0
        for ((colorName, argb) in allNightColors) {
            for (decision in Decision.entries) {
                for (checking in listOf(false, true)) {
                    val pal = CardPalette.build(argb, decision, night = true, isChecking = checking)
                    val tag = "$colorName/$decision/checking=$checking"
                    testedCount++

                    // Fundos e celulas 100% opacos
                    assertEquals("bgTop opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.bgTop))
                    assertEquals("bgBottom opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.bgBottom))
                    assertEquals("cellBg opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.cellBg))
                    assertEquals("cellBadBg opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.cellBadBg))
                    assertEquals("cellWarnBg opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.cellWarnBg))

                    // Contraste minimo sobre bgTop e bgBottom
                    for (bg in listOf(pal.bgTop, pal.bgBottom)) {
                        assertTrue("textPrimary >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, bg) >= 7.0)
                        assertTrue("textSecondary >= 4.5 ($tag)", CardPalette.contrast(pal.textSecondary, bg) >= 4.5)
                        assertTrue("textTertiary >= 4.5 ($tag)", CardPalette.contrast(pal.textTertiary, bg) >= 4.5)
                        assertTrue("accent >= 4.5 ($tag)", CardPalette.contrast(pal.accent, bg) >= 4.5)
                        assertTrue("accentText >= 4.5 ($tag)", CardPalette.contrast(pal.accentText, bg) >= 4.5)
                        assertTrue("ok >= 4.5 ($tag)", CardPalette.contrast(pal.ok, bg) >= 4.5)
                        assertTrue("bad >= 4.5 ($tag)", CardPalette.contrast(pal.bad, bg) >= 4.5)
                        assertTrue("warn >= 4.5 ($tag)", CardPalette.contrast(pal.warn, bg) >= 4.5)
                        assertTrue("info >= 4.5 ($tag)", CardPalette.contrast(pal.info, bg) >= 4.5)
                        assertTrue("purple >= 4.5 ($tag)", CardPalette.contrast(pal.purple, bg) >= 4.5)
                    }

                    // Contraste nas celulas da Grade Fixa 4 Colunas
                    assertTrue("textPrimary on cellBg >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, pal.cellBg) >= 7.0)
                    assertTrue("textTertiary on cellBg >= 4.5 ($tag)", CardPalette.contrast(pal.textTertiary, pal.cellBg) >= 4.5)
                    assertTrue("textPrimary on cellBadBg >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, pal.cellBadBg) >= 7.0)
                    assertTrue("bad on cellBadBg >= 4.5 ($tag)", CardPalette.contrast(pal.bad, pal.cellBadBg) >= 4.5)
                    assertTrue("textPrimary on cellWarnBg >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, pal.cellWarnBg) >= 7.0)
                    assertTrue("warn on cellWarnBg >= 4.5 ($tag)", CardPalette.contrast(pal.warn, pal.cellWarnBg) >= 4.5)

                    // Conforto noturno: fundos escuros < 0.045; Amarelo A3 claro mais suave que de dia
                    val lumTop = CardPalette.relativeLuminance(pal.bgTop)
                    if (!pal.isLightBg) {
                        assertTrue("Noite escura deve manter luminancia < 0.045 ($tag, lum=$lumTop)", lumTop < 0.045)
                    } else {
                        val dayYellow = CardPalette.build(null, Decision.UNCERTAIN, night = false)
                        assertTrue(
                            "Amarelo noturno deve ser mais suave que dia ($tag, lum=$lumTop)",
                            lumTop < CardPalette.relativeLuminance(dayYellow.bgTop) * 0.65
                        )
                    }
                }
            }
        }
        assertTrue("Deve validar matriz ampla (>= 250 combinacoes), foram $testedCount", testedCount >= 250)
    }

    @Test
    fun allFourPreviouslyFailingPalettesAreNowWcagCompliant() {
        // 1. V2 Night
        val v2Night = CardPalette.build(null, Decision.OUTSIDE_AREA, night = true)
        assertTrue(CardPalette.relativeLuminance(v2Night.bgTop) < 0.045)
        assertTrue(min(CardPalette.contrast(v2Night.accent, v2Night.bgTop), CardPalette.contrast(v2Night.accent, v2Night.bgBottom)) >= 4.5)
        assertTrue(CardPalette.contrast(v2Night.textPrimary, v2Night.cellBadBg) >= 7.0)

        // 2. V2 Day
        val v2Day = CardPalette.build(null, Decision.OUTSIDE_AREA, night = false)
        assertTrue(CardPalette.contrast(v2Day.textPrimary, v2Day.bgTop) >= 5.5)
        assertTrue(CardPalette.contrast(v2Day.textSecondary, v2Day.bgTop) >= 4.5)
        assertTrue(CardPalette.contrast(v2Day.textTertiary, v2Day.bgTop) >= 4.5)
        assertTrue(CardPalette.contrast(v2Day.bad, v2Day.bgTop) >= 4.5)
        assertTrue(CardPalette.contrast(v2Day.ok, v2Day.bgTop) >= 4.5)

        // 3. A3 Yellow Night
        val a3Night = CardPalette.build(null, Decision.UNCERTAIN, night = true)
        assertTrue(a3Night.isLightBg)
        assertTrue(min(CardPalette.contrast(a3Night.bad, a3Night.bgTop), CardPalette.contrast(a3Night.bad, a3Night.bgBottom)) >= 4.5)
        assertTrue(min(CardPalette.contrast(a3Night.textTertiary, a3Night.bgTop), CardPalette.contrast(a3Night.textTertiary, a3Night.bgBottom)) >= 4.5)
        assertTrue(CardPalette.contrast(a3Night.bad, a3Night.cellBadBg) >= 4.5)

        // 4. A3 Yellow Day
        val a3Day = CardPalette.build(null, Decision.UNCERTAIN, night = false)
        assertTrue(a3Day.isLightBg)
        assertTrue(CardPalette.contrast(a3Day.bad, a3Day.cellBadBg) >= 4.5)
    }
}
