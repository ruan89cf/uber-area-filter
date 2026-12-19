package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.overlay.CardLayoutMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardLayoutMetricsTest {

    @Test
    fun allResolutionsAndThreeSizesStayWithinSafeBounds() {
        val widths = listOf(320f, 360f, 412f, 480f, 600f)
        val heights = listOf(600f, 700f, 890f)
        val fontScales = listOf(0.85f, 1.0f, 1.35f)

        for (w in widths) {
            for (h in heights) {
                for (fs in fontScales) {
                    val compact = CardLayoutMetrics.compute(w, h, fs, 0)
                    val normal = CardLayoutMetrics.compute(w, h, fs, 1)
                    val large = CardLayoutMetrics.compute(w, h, fs, 2)

                    assertEquals(CardLayoutMetrics.SizePreset.COMPACT, compact.preset)
                    assertEquals(CardLayoutMetrics.SizePreset.NORMAL, normal.preset)
                    assertEquals(CardLayoutMetrics.SizePreset.LARGE, large.preset)

                    // Monotonicidade entre os 3 tamanhos (Compacto <= Normal <= Grande)
                    assertTrue("titleDp Compacto <= Normal ($w x $h, fs=$fs)", compact.titleDp <= normal.titleDp)
                    assertTrue("titleDp Normal <= Grande ($w x $h, fs=$fs)", normal.titleDp <= large.titleDp)
                    assertTrue("heroDp Compacto <= Normal ($w x $h, fs=$fs)", compact.heroDp <= normal.heroDp)
                    assertTrue("heroDp Normal <= Grande ($w x $h, fs=$fs)", normal.heroDp <= large.heroDp)
                    assertTrue("heroMetaDp Compacto <= Normal ($w x $h, fs=$fs)", compact.heroMetaDp <= normal.heroMetaDp)
                    assertTrue("heroMetaDp Normal <= Grande ($w x $h, fs=$fs)", normal.heroMetaDp <= large.heroMetaDp)
                    assertTrue("gridValueDp Compacto <= Normal ($w x $h, fs=$fs)", compact.gridValueDp <= normal.gridValueDp)
                    assertTrue("gridValueDp Normal <= Grande ($w x $h, fs=$fs)", normal.gridValueDp <= large.gridValueDp)
                    assertTrue("gridSubDp Compacto <= Normal ($w x $h, fs=$fs)", compact.gridSubDp <= normal.gridSubDp)
                    assertTrue("gridSubDp Normal <= Grande ($w x $h, fs=$fs)", normal.gridSubDp <= large.gridSubDp)
                    assertTrue("alertDp Compacto <= Normal ($w x $h, fs=$fs)", compact.alertDp <= normal.alertDp)
                    assertTrue("alertDp Normal <= Grande ($w x $h, fs=$fs)", normal.alertDp <= large.alertDp)

                    // Flags de exibicao por tamanho
                    assertFalse("COMPACT oculta linha de combustivel", compact.showFuelRow)
                    assertTrue("NORMAL exibe linha de combustivel", normal.showFuelRow)
                    assertTrue("LARGE exibe linha de combustivel", large.showFuelRow)
                    assertFalse("COMPACT oculta par Emb/Dest", compact.showAddressPair)
                    assertTrue("NORMAL exibe par Emb/Dest", normal.showAddressPair)
                    assertTrue("LARGE exibe par Emb/Dest", large.showAddressPair)
                    assertTrue("COMPACT ativa motivo extra fora da grade", compact.showCompactExtraReason)
                    assertFalse("NORMAL nao usa compactExtraReason", normal.showCompactExtraReason)
                    assertFalse("LARGE nao usa compactExtraReason", large.showCompactExtraReason)

                    // Limites de largura e detalhes
                    for (spec in listOf(compact, normal, large)) {
                        assertTrue("cardWidth <= tela ($w)", spec.cardWidthDp <= w)
                        assertTrue("cardWidth <= 460dp ($w)", spec.cardWidthDp <= 460f)
                        assertTrue("innerWidth positiva ($w)", spec.cardInnerWidthDp >= 200f)
                        assertTrue("innerWidth < cardWidth", spec.cardInnerWidthDp < spec.cardWidthDp)
                        assertTrue("heroDp controlado sob fontScale=$fs", spec.heroDp in 17f..30f)
                        assertTrue("titleDp controlado sob fontScale=$fs", spec.titleDp in 11.5f..17.0f)
                        assertTrue("detailDp controlado sob fontScale=$fs", spec.detailDp in 10.0f..14.2f)
                        assertTrue("heroDp Compacto <= Normal <= Grande", compact.heroDp <= normal.heroDp && normal.heroDp <= large.heroDp)
                        assertEquals(6, spec.accentBarDp)
                        assertTrue("inlineCheckDp positiva", spec.inlineCheckDp >= 26)
                        assertEquals(1, spec.detailMaxLinesPerRow)
                        assertEquals(1, spec.reasonMaxLines)
                    }

                    // Hierarquia enxuta: Compacto 0 detalhes, Normal 1 detalhe critico, Grande 2 detalhes
                    assertEquals(0, compact.maxDetailLines)
                    assertEquals(1, normal.maxDetailLines)
                    assertEquals(2, large.maxDetailLines)
                }
            }
        }
    }

    @Test
    fun anchorModeProtectsTopCloseButtonInFullscreenAndUsesGpsSpaceInPopupOrUber() {
        // 99 Tela Cheia (X no topo a ~7% da altura) -> SEMPRE BELOW_TOP_X mesmo se estiver em corrida
        assertEquals(
            CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            CardLayoutMetrics.resolveAnchorMode("99", rejectTapYFraction = 0.07f, inActiveRide = true, hasNaoAfetaTaPill = true)
        )
        // 99 Pop-up (X no meio a ~34%) -> TOP_OVER_GPS
        assertEquals(
            CardLayoutMetrics.AnchorMode.TOP_OVER_GPS,
            CardLayoutMetrics.resolveAnchorMode("99", rejectTapYFraction = 0.34f, inActiveRide = true, hasNaoAfetaTaPill = true)
        )
        // 99 Negocia Pop-up (X a ~30%) vs Tela Cheia (X a ~7%)
        assertEquals(
            CardLayoutMetrics.AnchorMode.TOP_OVER_GPS,
            CardLayoutMetrics.resolveAnchorMode("99", rejectTapYFraction = 0.30f, inActiveRide = true, hasNaoAfetaTaPill = false)
        )
        assertEquals(
            CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            CardLayoutMetrics.resolveAnchorMode("99", rejectTapYFraction = 0.07f, inActiveRide = false, hasNaoAfetaTaPill = false)
        )
        // Uber Driver -> TOP_OVER_GPS
        assertEquals(
            CardLayoutMetrics.AnchorMode.TOP_OVER_GPS,
            CardLayoutMetrics.resolveAnchorMode("UBER", rejectTapYFraction = 0.46f, inActiveRide = false, hasNaoAfetaTaPill = false)
        )
        // Sem leitura de X -> fallback seguro BELOW_TOP_X
        assertEquals(
            CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            CardLayoutMetrics.resolveAnchorMode("99", rejectTapYFraction = null, inActiveRide = false, hasNaoAfetaTaPill = false)
        )

        // Confirma topOffsetDp: 6 dp em TOP_OVER_GPS e 36 / 49 / 54 dp em BELOW_TOP_X
        assertEquals(6, CardLayoutMetrics.compute(412f, 904f, 1.0f, 2, CardLayoutMetrics.AnchorMode.TOP_OVER_GPS).topOffsetDp)
        assertEquals(54, CardLayoutMetrics.compute(412f, 904f, 1.0f, 2, CardLayoutMetrics.AnchorMode.BELOW_TOP_X).topOffsetDp)
        assertEquals(49, CardLayoutMetrics.compute(360f, 740f, 1.0f, 2, CardLayoutMetrics.AnchorMode.BELOW_TOP_X).topOffsetDp)
        assertEquals(36, CardLayoutMetrics.compute(360f, 620f, 1.0f, 2, CardLayoutMetrics.AnchorMode.BELOW_TOP_X).topOffsetDp)
    }

    @Test
    fun extremeSystemFontScaleIsClampedSoHudNeverExplodes() {
        val at110 = CardLayoutMetrics.compute(360f, 780f, 1.10f, 2)
        val at160 = CardLayoutMetrics.compute(360f, 780f, 1.60f, 2)
        val at070 = CardLayoutMetrics.compute(360f, 780f, 0.70f, 0)
        val at090 = CardLayoutMetrics.compute(360f, 780f, 0.90f, 0)

        assertEquals(at110.heroDp, at160.heroDp, 0.001f)
        assertEquals(at110.titleDp, at160.titleDp, 0.001f)
        assertEquals(at110.detailDp, at160.detailDp, 0.001f)
        assertEquals(at090.heroDp, at070.heroDp, 0.001f)
        assertEquals(at090.titleDp, at070.titleDp, 0.001f)
    }

    @Test
    fun narrowScreenUsesMoreWidthAndSmallerFontsThanWideScreen() {
        val narrow = CardLayoutMetrics.compute(320f, 620f, 1.0f, 2, CardLayoutMetrics.AnchorMode.BELOW_TOP_X)
        val regular = CardLayoutMetrics.compute(412f, 915f, 1.0f, 2, CardLayoutMetrics.AnchorMode.BELOW_TOP_X)
        val tablet = CardLayoutMetrics.compute(600f, 960f, 1.0f, 2, CardLayoutMetrics.AnchorMode.BELOW_TOP_X)

        assertTrue(narrow.titleDp < regular.titleDp)
        assertTrue(narrow.heroDp < regular.heroDp)
        assertTrue(narrow.topOffsetDp < regular.topOffsetDp)
        assertEquals(460f, tablet.cardWidthDp, 0.01f)
    }

    @Test
    fun statusFitsInlineKeepsShortStatusOnSameLineAndDropsLongStatusToSecondRow() {
        val inner412 = 355f
        val fixedLeft = 65f // badge + gap + chip Uber/99

        // Curto ("Dentro da area" + "ACEITANDO") -> mesma linha
        assertTrue(
            CardLayoutMetrics.statusFitsInline(
                innerWidthPx = inner412,
                fixedLeftPx = fixedLeft,
                titleWidthPx = 110f,
                statusWidthPx = 80f,
                voiceMicPx = 0f,
                gapPx = 8f
            )
        )

        // Longo ("Fora dos criterios" + "CONFERINDO ROTA (3 PONTOS)") -> desce para faixa propria
        assertFalse(
            CardLayoutMetrics.statusFitsInline(
                innerWidthPx = inner412,
                fixedLeftPx = fixedLeft,
                titleWidthPx = 140f,
                statusWidthPx = 195f,
                voiceMicPx = 0f,
                gapPx = 8f
            )
        )

        // Tela estreita (320dp -> inner ~280dp) + microfone de voz + "VOCE DECIDE" -> desce para faixa propria
        assertFalse(
            CardLayoutMetrics.statusFitsInline(
                innerWidthPx = 280f,
                fixedLeftPx = 63f,
                titleWidthPx = 145f,
                statusWidthPx = 92f,
                voiceMicPx = 26f,
                gapPx = 8f
            )
        )
    }

    @Test
    fun fitPairFontDpShrinksPriceAndHourlyWhenTooWide() {
        // Caso normal: cabe folgado, mantem fonte base
        val unchanged = CardLayoutMetrics.fitPairFontDp(
            baseDp = 25f,
            minDp = 15f,
            leftPxAtBase = 110f,
            rightPxAtBase = 130f,
            gapPx = 10f,
            innerWidthPx = 350f
        )
        assertEquals(25f, unchanged, 0.01f)

        // Caso longo em tela estreita ("R$ 148,90" + "R$ 112/h liq.") -> reduz para caber sem cortar
        val shrunk = CardLayoutMetrics.fitPairFontDp(
            baseDp = 27f,
            minDp = 15f,
            leftPxAtBase = 160f,
            rightPxAtBase = 175f,
            gapPx = 10f,
            innerWidthPx = 280f
        )
        assertTrue("Deveria reduzir abaixo de 27dp, veio $shrunk", shrunk < 27f)
        assertTrue("Deveria respeitar piso de 15dp, veio $shrunk", shrunk >= 15f)
        val scaledWidth = (160f + 175f) * (shrunk / 27f) + 10f
        assertTrue("Largura ajustada ($scaledWidth) deve caber em 280px", scaledWidth <= 280.5f)
    }

    @Test
    fun resolveFuelRowLayoutShrinksSlightlyOrStacksVerticallyWhenNeeded() {
        // Curto: fica lado a lado na fonte base
        val inline = CardLayoutMetrics.resolveFuelRowLayout(
            baseDp = 12f,
            minInlineDp = 10.3f,
            leftPxAtBase = 120f,
            rightPxAtBase = 140f,
            gapPx = 10f,
            innerWidthPx = 350f
        )
        assertFalse(inline.stackVertically)
        assertEquals(12f, inline.fontDp, 0.01f)

        // Quase cabe (~8% maior): reduz levemente e mantem na mesma linha
        val slightShrink = CardLayoutMetrics.resolveFuelRowLayout(
            baseDp = 12f,
            minInlineDp = 10.2f,
            leftPxAtBase = 155f,
            rightPxAtBase = 160f,
            gapPx = 10f,
            innerWidthPx = 300f
        )
        assertFalse(slightShrink.stackVertically)
        assertTrue(slightShrink.fontDp < 12f && slightShrink.fontDp >= 10.2f)

        // Muito largo ("R$ 1,20 de gasolina" + "Lucro R$ 17,70 · R$ 39/h liq." em 320dp): empilha em 2 linhas
        val stacked = CardLayoutMetrics.resolveFuelRowLayout(
            baseDp = 12.5f,
            minInlineDp = 10.75f,
            leftPxAtBase = 165f,
            rightPxAtBase = 215f,
            gapPx = 10f,
            innerWidthPx = 280f
        )
        assertTrue(stacked.stackVertically)
        assertEquals(12.5f, stacked.fontDp, 0.01f)
    }

    @Test
    fun keepTogetherReplacesSpacesWithNbspSoChipsNeverSplitMidItem() {
        assertEquals("Emb\u00A00,6km", CardLayoutMetrics.keepTogether("Emb 0,6km"))
        assertEquals("R$\u00A02,82/km", CardLayoutMetrics.keepTogether("  R$ 2,82/km  "))
    }

    @Test
    fun fitSingleLineDpShrinksOverflowAndPreservesFittingText() {
        // Cabe folgado -> mantem baseDp
        assertEquals(
            13.4f,
            CardLayoutMetrics.fitSingleLineDp(baseDp = 13.4f, minDp = 8.5f, textPxAtBase = 180f, maxWidthPx = 220f),
            0.01f
        )

        // Estoura levemente (ex.: "✕ 1,25/km" em 320 dp) -> reduz proporcionalmente sem gerar reticencias
        val fitted = CardLayoutMetrics.fitSingleLineDp(
            baseDp = 13.0f,
            minDp = 8.5f,
            textPxAtBase = 240f,
            maxWidthPx = 192f
        )
        assertEquals(10.4f, fitted, 0.05f)
        assertTrue(240f * (fitted / 13.0f) <= 192.5f)

        // Estoura muito -> respeita piso minDp
        val floored = CardLayoutMetrics.fitSingleLineDp(
            baseDp = 13.0f,
            minDp = 8.5f,
            textPxAtBase = 500f,
            maxWidthPx = 150f
        )
        assertEquals(8.5f, floored, 0.01f)

        // Valores limite seguros (<= 0 ou minDp > baseDp)
        assertEquals(10.0f, CardLayoutMetrics.fitSingleLineDp(10.0f, 8.0f, 0f, 150f), 0.01f)
        assertEquals(10.0f, CardLayoutMetrics.fitSingleLineDp(10.0f, 8.0f, 120f, 0f), 0.01f)
        assertEquals(9.0f, CardLayoutMetrics.fitSingleLineDp(9.0f, 12.0f, 200f, 100f), 0.01f)
    }
}
