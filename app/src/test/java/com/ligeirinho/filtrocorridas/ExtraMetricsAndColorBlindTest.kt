package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.ColorBlindMode
import com.ligeirinho.filtrocorridas.overlay.RideCardBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

/**
 * Testes das entregas 3A Core (zero aumento de altura, zero risco ao OCR da Moto):
 * 1) Margem liquida percentual inline em `profitText` (`"Lucro R$ 14,20 (68%)"`)
 * 2) Modos de daltonismo (`NORMAL`, `PROTANOPIA`, `DEUTERANOPIA`, `TRITANOPIA`) em todas as decisoes dia/noite.
 */
class ExtraMetricsAndColorBlindTest {

    private fun sampleOffer(price: Double?, totalKm: Double = 10.0) = ParsedRideOffer(
        isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
        isInActiveRide = false, hasRiskAreaBadge = false, allTexts = emptyList(),
        pickupAddress = "Rua Pirangi, 100 - Olaria", dropoffAddress = "Rua Uranos, 200 - Ramos",
        ridePrice = price, pickupDistanceKm = 1.5, dropoffDistanceKm = totalKm - 1.5, totalDistanceKm = totalKm,
        pricePerKm = price?.div(totalKm), hourlyRate = 38.0, passengerRating = 4.92, isNewPassenger = false,
        addressCandidates = emptyList(), rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null,
        rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null,
        continueNode = null, continueTapPoint = null, fingerprint = "fp_3a", appSource = "99"
    )

    @Test
    fun profitMarginPctCalculationHandlesNormalZeroNegativeAndInvalidPrices() {
        // 14.20 / 20.88 = 68.007% -> 68
        assertEquals(68, RideCardBuilder.profitMarginPct(20.88, 14.20))
        // 100% quando custo e zero
        assertEquals(100, RideCardBuilder.profitMarginPct(10.0, 10.0))
        // 0% quando lucro zero
        assertEquals(0, RideCardBuilder.profitMarginPct(10.0, 0.0))
        // Lucro negativo (corrida abaixo do custo de combustivel)
        assertEquals(-20, RideCardBuilder.profitMarginPct(5.0, -1.0))
        // Preco <= 0 ou ausente ou NaN -> null (nunca divide por zero!)
        assertNull(RideCardBuilder.profitMarginPct(0.0, 5.0))
        assertNull(RideCardBuilder.profitMarginPct(-10.0, 5.0))
        assertNull(RideCardBuilder.profitMarginPct(null, 5.0))
        assertNull(RideCardBuilder.profitMarginPct(10.0, null))
        assertNull(RideCardBuilder.profitMarginPct(Double.NaN, 5.0))
        assertNull(RideCardBuilder.profitMarginPct(Double.POSITIVE_INFINITY, 5.0))
    }

    @Test
    fun formatProfitTextInlinePreservesDefaultAndOverlayExclusionMarker() {
        val est = FuelCalculator.FuelEstimate(
            distanceKm = 10.0,
            unitsUsed = 1.0,
            cost = 6.68,
            netProfit = 14.20,
            netHourly = 26.0,
            fuelNoun = "gasolina",
            unit = "L"
        )
        // Padrao (showProfitMarginPct = false): 100% identico ao original
        assertEquals("Lucro R$ 14,20", RideCardBuilder.formatProfitText(est, 20.88))
        assertEquals("Lucro R$ 14,20", RideCardBuilder.formatProfitText(est, 20.88, showProfitMarginPct = false))

        // Ativado (showProfitMarginPct = true): inline "(68%)", zero linhas extras!
        val withMargin = RideCardBuilder.formatProfitText(est, 20.88, showProfitMarginPct = true)
        assertEquals("Lucro R$ 14,20 (68%)", withMargin)
        assertTrue("Nao pode inserir quebra de linha (+0 dp altura)", !withMargin!!.contains('\n'))
        assertTrue(
            "Deve permanecer coberto pelo marcador de exclusao de overlay 'lucro r$'",
            TextNormalizer.normalize(withMargin).contains("lucro r$")
        )

        // Idempotencia: chamar novamente nao duplica sufixo
        assertEquals(
            "Lucro R$ 14,20 (68%)",
            RideCardBuilder.formatProfitText(withMargin, 20.88, 14.20, showProfitMarginPct = true)
        )

        // Quando ridePrice <= 0, mantem base limpa sem sufixo quebrado
        assertEquals("Lucro R$ 14,20", RideCardBuilder.formatProfitText(est, 0.0, showProfitMarginPct = true))
        assertNull(RideCardBuilder.formatProfitText(null, 20.88, showProfitMarginPct = true))
    }

    @Test
    fun buildCardModelAndWithProfitMarginRespectOptionalFlag() {
        val cfg = FilterConfig(fuelCostEnabled = true, fuelPricePerUnit = 6.29, kmPerUnit = 47.0)
        val offer = sampleOffer(price = 15.0, totalKm = 10.0)
        val eval = EvaluationResult(Decision.INSIDE_AREA, "Dentro da area")

        val defaultCard = RideCardBuilder.buildCardModel(offer, cfg, eval, title = "Boa")
        val marginCard = RideCardBuilder.buildCardModel(offer, cfg, eval, title = "Boa", showProfitMarginPct = true)

        // Custo = 10/47 * 6.29 = 1.3383 -> lucro = 13.6617 -> margem = 91%
        assertEquals("Lucro R$ 13,66", defaultCard.profitText)
        assertEquals("Lucro R$ 13,66 (91%)", marginCard.profitText)

        // withProfitMargin nao modifica quando flag e false e atualiza quando true
        assertEquals(defaultCard, RideCardBuilder.withProfitMargin(defaultCard, 15.0, 13.6617, showProfitMarginPct = false))
        assertEquals(
            "Lucro R$ 13,66 (91%)",
            RideCardBuilder.withProfitMargin(defaultCard, 15.0, 13.6617, showProfitMarginPct = true).profitText
        )
    }

    @Test
    fun colorBlindNormalModeLeavesAllPalettes100PercentUnchanged() {
        assertEquals(ColorBlindMode.NORMAL, ColorBlindMode.fromKey(null))
        assertEquals(ColorBlindMode.NORMAL, ColorBlindMode.fromKey("invalido"))
        assertEquals(ColorBlindMode.PROTANOPIA, ColorBlindMode.fromKey("protanopia"))
        assertEquals(ColorBlindMode.DEUTERANOPIA, ColorBlindMode.fromKey("DEUTERANOPIA"))
        assertEquals(ColorBlindMode.TRITANOPIA, ColorBlindMode.fromKey("tritanopia"))

        val sampleColors = listOf(
            null,
            CardPalette.parseHex("#16A34A"),
            CardPalette.parseHex("#330A0A"),
            CardPalette.parseHex(CardPalette.CHECKING_ROUTE_HEX),
            CardPalette.parseHex(CardPalette.WORSE_ROUTE_HEX),
            CardPalette.parseHex(CardPalette.NO_TRAFFIC_RESPONSE_HEX)
        )
        for (argb in sampleColors) {
            for (decision in Decision.entries) {
                for (night in listOf(false, true)) {
                    for (checking in listOf(false, true)) {
                        val baseline = CardPalette.build(argb, decision, night, isChecking = checking)
                        val explicitNormal = CardPalette.build(argb, decision, night, isChecking = checking, colorBlindMode = ColorBlindMode.NORMAL)
                        assertEquals("NORMAL deve ser 100% identico ao padrao", baseline, explicitNormal)
                    }
                }
            }
        }
    }

    @Test
    fun allFourColorBlindModesPassWcagContrastAndDistinctDecisionsDayAndNight() {
        assertEquals(4, ColorBlindMode.entries.size)
        for (mode in ColorBlindMode.entries) {
            for (night in listOf(false, true)) {
                val palettesByDecision = Decision.entries.associateWith { dec ->
                    CardPalette.build(null, dec, night, isChecking = false, colorBlindMode = mode)
                }

                // Decisoes-chave (Aceitar vs Recusar vs Entre Zonas vs Incerto) devem ter fundos distintos
                val inside = palettesByDecision.getValue(Decision.INSIDE_AREA)
                val outside = palettesByDecision.getValue(Decision.OUTSIDE_AREA)
                val inter = palettesByDecision.getValue(Decision.INTER_ZONE)
                val uncertain = palettesByDecision.getValue(Decision.UNCERTAIN)
                assertNotEquals("$mode night=$night: INSIDE vs OUTSIDE bgTop", inside.bgTop, outside.bgTop)
                assertNotEquals("$mode night=$night: INSIDE vs INTER_ZONE bgTop", inside.bgTop, inter.bgTop)
                assertNotEquals("$mode night=$night: OUTSIDE vs UNCERTAIN bgTop", outside.bgTop, uncertain.bgTop)
                assertNotEquals("$mode night=$night: INSIDE vs UNCERTAIN bgTop", inside.bgTop, uncertain.bgTop)

                // Modos daltonicos nao devem repetir a paleta verde/vermelho padrao em INSIDE/OUTSIDE
                if (mode != ColorBlindMode.NORMAL) {
                    val normalInside = CardPalette.build(null, Decision.INSIDE_AREA, night)
                    val normalOutside = CardPalette.build(null, Decision.OUTSIDE_AREA, night)
                    assertNotEquals("$mode night=$night deve alterar INSIDE", normalInside.bgTop, inside.bgTop)
                    assertNotEquals("$mode night=$night deve alterar OUTSIDE", normalOutside.bgTop, outside.bgTop)
                }

                for ((decision, pal) in palettesByDecision) {
                    val tag = "$mode/$decision/night=$night"
                    assertWcagCompliance(pal, night, tag)
                }

                // Tambem valida sentinelas (Checking, WorseRoute, Obsidian) sob cada modo
                for ((sentinelName, argb, checking) in listOf(
                    Triple("Checking", CardPalette.parseHex(CardPalette.CHECKING_ROUTE_HEX), true),
                    Triple("WorseRoute", CardPalette.parseHex(CardPalette.WORSE_ROUTE_HEX), false),
                    Triple("Obsidian", CardPalette.parseHex(CardPalette.NO_TRAFFIC_RESPONSE_HEX), false)
                )) {
                    val pal = CardPalette.build(argb, Decision.OUTSIDE_AREA, night, isChecking = checking, colorBlindMode = mode)
                    val tag = "$mode/$sentinelName/night=$night"
                    assertEquals("bgTop opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.bgTop))
                    for (bg in listOf(pal.bgTop, pal.bgBottom)) {
                        assertTrue("textPrimary >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, bg) >= 7.0)
                        assertTrue("ok >= 4.5 ($tag)", CardPalette.contrast(pal.ok, bg) >= 4.5)
                        assertTrue("bad >= 4.5 ($tag)", CardPalette.contrast(pal.bad, bg) >= 4.5)
                        assertTrue("warn >= 4.5 ($tag)", CardPalette.contrast(pal.warn, bg) >= 4.5)
                    }
                }
            }
        }
    }

    private fun assertWcagCompliance(pal: CardPalette.Colors, night: Boolean, tag: String) {
        assertEquals("bgTop opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.bgTop))
        assertEquals("bgBottom opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.bgBottom))
        assertEquals("cellBg opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.cellBg))
        assertEquals("cellBadBg opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.cellBadBg))
        assertEquals("cellWarnBg opaco ($tag)", 0xFF, CardPalette.alphaOf(pal.cellWarnBg))

        val minPrimaryTop = if (!night && (pal.bgTop == 0xFFCC1616.toInt() || pal.bgTop == 0xFFA83E00.toInt() || pal.bgTop == 0xFFB81434.toInt())) 5.5 else 7.0
        assertTrue("textPrimary top >= $minPrimaryTop ($tag)", CardPalette.contrast(pal.textPrimary, pal.bgTop) >= minPrimaryTop)
        assertTrue("textPrimary bot >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, pal.bgBottom) >= 7.0)

        for (bg in listOf(pal.bgTop, pal.bgBottom)) {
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

        assertTrue("textPrimary on cellBg >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, pal.cellBg) >= 7.0)
        assertTrue("textTertiary on cellBg >= 4.5 ($tag)", CardPalette.contrast(pal.textTertiary, pal.cellBg) >= 4.5)
        assertTrue("textPrimary on cellBadBg >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, pal.cellBadBg) >= 7.0)
        assertTrue("bad on cellBadBg >= 4.5 ($tag)", CardPalette.contrast(pal.bad, pal.cellBadBg) >= 4.5)
        assertTrue("textPrimary on cellWarnBg >= 7.0 ($tag)", CardPalette.contrast(pal.textPrimary, pal.cellWarnBg) >= 7.0)
        assertTrue("warn on cellWarnBg >= 4.5 ($tag)", CardPalette.contrast(pal.warn, pal.cellWarnBg) >= 4.5)
        assertTrue("glyphOnAccent on accent >= 4.5 ($tag)", CardPalette.contrast(pal.glyphOnAccent, pal.accent) >= 4.5)

        if (night && !pal.isLightBg) {
            assertTrue("Noite escura lum < 0.045 ($tag)", CardPalette.relativeLuminance(pal.bgTop) < 0.045)
        }
        // Garante que ok e bad sao visualmente distintos entre si em todos os modos
        assertNotEquals("ok e bad devem diferir ($tag)", pal.ok, pal.bad)
        val minOkBad = min(CardPalette.contrast(pal.ok, pal.bgTop), CardPalette.contrast(pal.bad, pal.bgTop))
        assertTrue("ok/bad contraste minimo >= 4.5 ($tag)", minOkBad >= 4.5)
    }
}
