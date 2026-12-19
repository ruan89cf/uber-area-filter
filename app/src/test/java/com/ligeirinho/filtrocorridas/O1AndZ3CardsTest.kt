package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.OfferCycleGuard
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.overlay.CardLayoutMetrics
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.RideCardBuilder
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes unitarios (JVM) para a v3.55:
 * 1) Variacao O1 (Tarja de Alerta no Topo — Sinal Obra Preto + Amarelo) sobre o Card Original da zona em Trajeto Real Pior.
 * 2) Rodape bicolor Z3 (cor e nome da regiao de destino) no card Local Incerto (Amarelo Solar A3).
 * 3) Preservacao da limpeza de metadados em Auto-Recusa (Vermelho V2 puro nunca exibe O1 nem Z3).
 */
class O1AndZ3CardsTest {

    private fun sampleOffer(
        price: Double = 5.90,
        pickupKm: Double = 2.4,
        dropoffKm: Double = 1.8
    ) = ParsedRideOffer(
        isRideOffer = true,
        isContinuePrompt = false,
        isRatingScreen = false,
        ratingPassengerName = null,
        isInActiveRide = false,
        hasRiskAreaBadge = false,
        allTexts = emptyList(),
        pickupAddress = "Rua Araguari, 69, Ramos",
        dropoffAddress = "Rua Ten. Pimentel, 227, Olaria",
        ridePrice = price,
        pickupDistanceKm = pickupKm,
        dropoffDistanceKm = dropoffKm,
        totalDistanceKm = pickupKm + dropoffKm,
        pricePerKm = price / (pickupKm + dropoffKm),
        hourlyRate = 32.0,
        passengerRating = 4.95,
        isNewPassenger = false,
        addressCandidates = emptyList(),
        rejectNode = null,
        rejectTapPoint = null,
        secondaryRejectTapPoint = null,
        rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false,
        acceptNode = null,
        acceptTapPoint = null,
        continueNode = null,
        continueTapPoint = null,
        fingerprint = "99|5.90|araguari|pimentel"
    )

    @Test
    fun o1SinalObraBannerHasAaaContrastInDayAndNight() {
        for (night in listOf(false, true)) {
            val s = CardPalette.worseRouteBannerStyle(night)
            val textContrast = CardPalette.contrast(s.bannerText, s.bannerBg)
            val tagContrast = CardPalette.contrast(s.tagText, s.tagBg)
            val glyphContrast = CardPalette.contrast(s.glyphText, s.glyphBg)
            assertTrue("Banner text contrast must be >= 12:1 (night=$night): $textContrast", textContrast >= 12.0)
            assertTrue("Tag contrast must be >= 9:1 (night=$night): $tagContrast", tagContrast >= 9.0)
            assertTrue("Glyph contrast must be >= 9:1 (night=$night): $glyphContrast", glyphContrast >= 9.0)
        }
    }

    @Test
    fun o1WorseRouteCardPaletteMatchesOriginalZoneCardAcrossAllSixZones() {
        for ((name, hex) in CardPalette.ZONE_COLORS) {
            val zoneArgb = CardPalette.parseHex(hex)!!
            for (night in listOf(false, true)) {
                val original = CardPalette.build(zoneArgb, Decision.INSIDE_AREA, night)
                val worseO1 = CardPalette.buildWorseRouteCardPalette(hex, night)
                assertEquals("O1 body bgTop must match original $name zone (night=$night)", original.bgTop, worseO1.bgTop)
                assertEquals("O1 body bgBottom must match original $name zone (night=$night)", original.bgBottom, worseO1.bgBottom)
                assertEquals("O1 body accent must match original $name zone (night=$night)", original.accent, worseO1.accent)
            }
        }
        // Without destination zone -> falls back cleanly to dark worse-route palette
        for (night in listOf(false, true)) {
            val fallback = CardPalette.buildWorseRouteCardPalette(null, night)
            val expected = CardPalette.build(CardPalette.parseHex(CardPalette.WORSE_ROUTE_HEX), Decision.OUTSIDE_AREA, night)
            assertEquals(expected.bgTop, fallback.bgTop)
            assertEquals(expected.bgBottom, fallback.bgBottom)
        }
    }

    @Test
    fun z3ZoneFooterColorsMeetHighContrastAcrossAllSixRealZones() {
        val expectedLabels = mapOf(
            "#16A34A" to "Verde",
            "#1D4ED8" to "Azul",
            "#6D28D9" to "Roxo",
            "#22D3EE" to "Ciano",
            "#DB2777" to "Rosa",
            "#F8FAFC" to "Branco"
        )
        for ((zoneName, hex) in CardPalette.ZONE_COLORS) {
            for (night in listOf(false, true)) {
                val f = CardPalette.zoneFooterColors(hex, night)
                assertNotNull("Footer must resolve for $zoneName", f)
                assertEquals(expectedLabels[hex], f!!.colorLabel)
                val titleContrast = CardPalette.contrast(f.titleText, f.bg)
                val addrContrast = CardPalette.contrast(f.addressText, f.bg)
                assertTrue("Z3 title contrast for $zoneName (night=$night): $titleContrast", titleContrast >= 5.0)
                assertTrue("Z3 address contrast for $zoneName (night=$night): $addrContrast", addrContrast >= 4.5)
            }
        }
        // Sentinels and null return null (no fake zone footer!)
        assertNull(CardPalette.zoneFooterColors(null, false))
        assertNull(CardPalette.zoneFooterColors("", false))
        assertNull(CardPalette.zoneFooterColors(CardPalette.CHECKING_ROUTE_HEX, false))
        assertNull(CardPalette.zoneFooterColors(CardPalette.WORSE_ROUTE_HEX, false))
        assertNull(CardPalette.zoneFooterColors(CardPalette.NO_TRAFFIC_RESPONSE_HEX, false))
    }

    @Test
    fun worseRouteBannerTextFormatsRouteTimeAndExitAreaCleanly() {
        val offer = sampleOffer(pickupKm = 2.4, dropoffKm = 1.8)
        val rideWorse = TrafficCheck.Verdict(
            trafficMinutes = 12.0,
            estimatedMinutes = 9.0,
            hourlyNow = 24.0,
            passes = false,
            offerNow = offer,
            realPickupKm = 2.4,
            realRideKm = 4.4,
            problems = listOf("Viagem real 4,4 km (a 99 dizia 1,8): passarela ou volta"),
            routeChecked = true,
            timeChecked = false,
            routeFailed = true,
            timeFailed = false,
            resolvedAction = FilterConfig.TRAFFIC_ACTION_DECIDE
        )
        assertEquals("TRAJETO PIOR · 4,4 km reais (99: 1,8)", TrafficCheck.worseRouteBannerText(rideWorse))

        val timeWorse = rideWorse.copy(
            trafficMinutes = 18.0,
            effectiveMinutes = 18.0,
            estimatedMinutes = 11.0,
            realRideKm = 1.8,
            problems = listOf("Trânsito agora: 18 min (a 99 dizia 11)"),
            routeChecked = false,
            timeChecked = true,
            routeFailed = false,
            timeFailed = true
        )
        assertEquals("TRÂNSITO PIOR · 18 min (99: 11)", TrafficCheck.worseRouteBannerText(timeWorse))
        val uber = timeWorse.copy(offerNow = offer.copy(appSource = "UBER"), problems = emptyList())
        assertEquals("TRÂNSITO PIOR · 18 min (Uber: 11)", TrafficCheck.worseRouteBannerText(uber))
        assertTrue(uber.okSummary().contains("a Uber dizia 11"))
        assertTrue(uber.summary().contains("a Uber dizia 11"))
        assertTrue(uber.copy(pickupPinDoubtful = true).doubtfulLine().contains("a Uber diz"))
        assertTrue(TrafficCheck.rejectedCardTitle(rideWorse.problems, uber.source).endsWith("da Uber"))

        val exitsArea = rideWorse.copy(
            problems = listOf("Trajeto sai 1,3 km fora da área")
        )
        assertEquals("ROTA SAI DA ÁREA · Trajeto sai 1,3 km fora", TrafficCheck.worseRouteBannerText(exitsArea))
    }

    @Test
    fun trafficRejectedCardPreservesZoneInDecideModeAndClearsInAutoRejectMode() {
        val offer = sampleOffer()
        val decideVerdict = TrafficCheck.Verdict(
            trafficMinutes = 12.0,
            estimatedMinutes = 9.0,
            hourlyNow = 24.0,
            passes = false,
            offerNow = offer,
            realPickupKm = 2.4,
            realRideKm = 4.4,
            problems = listOf("Viagem real 4,4 km (a 99 dizia 1,8): passarela ou volta"),
            routeChecked = true,
            timeChecked = false,
            routeFailed = true,
            timeFailed = false,
            resolvedAction = FilterConfig.TRAFFIC_ACTION_DECIDE
        )

        val decideCard = UberAccessibilityService.buildTrafficRejectedCard(
            appSource = "99",
            traffic = decideVerdict,
            priceText = "R$ 5,90",
            hourlyText = "R$ 24/h líq.",
            secondaryMetrics = emptyList(),
            fuelText = null,
            profitText = null,
            profitPositive = true,
            baseChecklist = "",
            autoHideMs = 5_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            structured = null,
            zoneWasUncertain = false,
            quickAcceptLabel = "✓",
            actionsPaused = false,
            autoRejectEnabled = true,
            destinationZoneName = "Olaria",
            destinationZoneColorHex = "#1D4ED8"
        )
        assertEquals(CardPalette.WORSE_ROUTE_HEX, decideCard.zoneColorHex)
        assertEquals("Olaria", decideCard.destinationZoneName)
        assertEquals("#1D4ED8", decideCard.destinationZoneColorHex)
        assertEquals("TRAJETO PIOR · 4,4 km reais (99: 1,8)", decideCard.worseRouteBannerText)
        assertFalse("O1 Trajeto Pior não deve acionar isPureRejectionCard", RideCardBuilder.isPureRejectionCard(decideCard))

        val rejectVerdict = decideVerdict.copy(resolvedAction = FilterConfig.TRAFFIC_ACTION_REJECT)
        val rejectCard = UberAccessibilityService.buildTrafficRejectedCard(
            appSource = "99",
            traffic = rejectVerdict,
            priceText = "R$ 5,90",
            hourlyText = "R$ 24/h líq.",
            secondaryMetrics = emptyList(),
            fuelText = null,
            profitText = null,
            profitPositive = true,
            baseChecklist = "",
            autoHideMs = 5_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            structured = null,
            zoneWasUncertain = false,
            quickAcceptLabel = "✓",
            actionsPaused = false,
            autoRejectEnabled = true,
            destinationZoneName = "Olaria",
            destinationZoneColorHex = "#1D4ED8"
        )
        assertNull(rejectCard.zoneColorHex)
        assertNull(rejectCard.destinationZoneName)
        assertNull(rejectCard.destinationZoneColorHex)
        assertNull(rejectCard.worseRouteBannerText)
        assertTrue(RideCardBuilder.isPureRejectionCard(rejectCard))

        // Cached explicit user refusal clears O1 metadata too
        val guard = OfferCycleGuard()
        val now = 1_000_000L
        guard.lockActive(offer, "cfg", wantsAutoReject = false, rejectReason = "rota", routeCheckInFlight = false, finalizedCard = decideCard, finalizedDecision = Decision.OUTSIDE_AREA, nowMs = now)
        guard.recordFinalized(
            OfferCycleGuard.CachedOfferDecision(
                appSource = "99",
                fingerprint = offer.fingerprint,
                signature = OfferSignature.of("99", offer.pickupAddress, offer.dropoffAddress),
                price = offer.ridePrice,
                totalDistanceKm = offer.totalDistanceKm,
                configKey = "cfg",
                driverPoint = -22.845 to -43.265,
                offer = offer,
                evaluation = EvaluationResult(Decision.INSIDE_AREA, "ok"),
                card = decideCard,
                trafficVerdict = decideVerdict,
                outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                createdAtMs = now
            ),
            updateActiveLock = true,
            cacheInRepeat = false
        )
        val committed = guard.commitUserRejectedToCache(now + 2_000L)!!
        assertNull(committed.card.worseRouteBannerText)
        assertNull(committed.card.destinationZoneName)
        val cachedDisplay = UberAccessibilityService.buildCachedOfferDisplayCard(
            cached = committed,
            incomingPriceText = "R$ 6,10",
            bannerHideMs = 5_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            actionsPaused = false,
            autoRejectEnabled = true
        )
        assertNull(cachedDisplay.worseRouteBannerText)
        assertNull(cachedDisplay.destinationZoneColorHex)
        assertNull(cachedDisplay.zoneColorHex)
    }
}
