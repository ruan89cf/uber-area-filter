package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressEvaluation
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.CheckStatus
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.EvaluationBreakdown
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import com.ligeirinho.filtrocorridas.overlay.AddressSlot
import com.ligeirinho.filtrocorridas.overlay.AlertSlot
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.MetricSlot
import com.ligeirinho.filtrocorridas.overlay.RideCardBuilder
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.overlay.SlotState
import com.ligeirinho.filtrocorridas.overlay.StructuredRideData
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideCardBuilderTest {

    private fun makeOffer(
        appSource: String = "99",
        pickup: String? = "Rua João Silva, 150, Olaria",
        dropoff: String? = "Avenida Itaóca, 900, Inhaúma",
        price: Double? = 6.60,
        pickupKm: Double? = 2.4,
        dropoffKm: Double? = 2.9,
        totalKm: Double? = if (pickupKm != null && dropoffKm != null) pickupKm + dropoffKm else null,
        hourly: Double? = 26.40,
        rating: Double? = 4.93,
        isNewPassenger: Boolean = false,
        hasMultipleStops: Boolean = false,
        stopsCount: Int = 0,
        hasRiskAreaBadge: Boolean = false,
        cardPricePerKm: Double? = null,
        allTexts: List<String> = listOfNotNull(pickup, dropoff)
    ): ParsedRideOffer {
        val perKm = if (price != null && totalKm != null && totalKm > 0.0) price / totalKm else null
        return ParsedRideOffer(
            isRideOffer = true,
            isContinuePrompt = false,
            isRatingScreen = false,
            ratingPassengerName = null,
            isInActiveRide = false,
            hasRiskAreaBadge = hasRiskAreaBadge,
            allTexts = allTexts,
            pickupAddress = pickup,
            dropoffAddress = dropoff,
            ridePrice = price,
            pickupDistanceKm = pickupKm,
            dropoffDistanceKm = dropoffKm,
            totalDistanceKm = totalKm,
            pricePerKm = perKm,
            hourlyRate = hourly,
            passengerRating = rating,
            isNewPassenger = isNewPassenger,
            addressCandidates = listOfNotNull(dropoff, pickup),
            rejectNode = null,
            rejectTapPoint = null,
            secondaryRejectTapPoint = null,
            rejectTapTargets = emptyList(),
            hasNaoAfetaTaPill = false,
            acceptNode = null,
            acceptTapPoint = null,
            continueNode = null,
            continueTapPoint = null,
            fingerprint = "fp-card-builder",
            appSource = appSource,
            hasMultipleStops = hasMultipleStops,
            stopsCount = stopsCount,
            cardPricePerKm = cardPricePerKm
        )
    }

    private fun zoneWithInternalStreets(
        id: Long = 1L,
        name: String = "Olaria",
        streets: List<String> = listOf("Rua João Silva", "Rua Pirangi")
    ): Pair<MapZone, ZoneStreetIndex> {
        val zone = MapZone(
            id = id,
            name = name,
            mode = ZoneMode.ALLOWED,
            shape = ZoneShape.CIRCLE,
            centerLat = -22.845,
            centerLng = -43.266,
            radiusMeters = 1500.0,
            streetNames = streets
        )
        val idx = ZoneStreetIndex(
            zoneId = id,
            geometryHash = GeoMath.indexKeyFor(zone, listOf(zone)),
            complete = true,
            internalStreets = streets,
            touchingStreets = streets,
            builtAtMs = 1L
        )
        return zone to idx
    }

    @Test
    fun screenshot204157RealCaseShowsAllFiveFailuresInFixedSlotsWithoutTruncationOrSwap() = runBlocking {
        // Caso real da print 20:41:57:
        // R$ 6,60 (< 7,00), R$ 23,47/h liq. (< 40), R$ 1,25/km (< 1,30), 5,3 km, Emb 2,4 km (> 2,0), ★ 4,93 (OK),
        // Emb OK em cima ("Rua João Silva, 150") + Dest fora embaixo ("Avenida Itaóca...")
        val (zone, idx) = zoneWithInternalStreets(streets = listOf("Rua João Silva"))
        val cfg = FilterConfig(
            zonesEnabled = true,
            requireBothPickupAndDropoff = true,
            mapZones = listOf(zone),
            streetIndex = mapOf(zone.id to idx),
            filterByMinPriceEnabled = true,
            minRidePrice = 7.00,
            filterByHourlyRateEnabled = true,
            minHourlyRate = 40.0,
            useNetHourlyRate = true,
            fuelCostEnabled = true,
            fuelPricePerUnit = 6.49,
            kmPerUnit = 47.0,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.30,
            filterByTotalDistEnabled = false,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 2.0,
            filterByRatingEnabled = true,
            minRating = 4.80
        )
        // Gasolina em 5,3 km: (5.3 / 47.0) * 6.49 = 0.73185 -> lucro = 5.86815
        // Para R$/h liq = 23.47: bruto = 23.475 / (5.86815 / 6.60) = 26.4027
        val offer = makeOffer(
            pickup = "Rua João Silva, 150",
            dropoff = "Avenida Itaóca, 900",
            price = 6.60,
            pickupKm = 2.4,
            dropoffKm = 2.9,
            totalKm = 5.3,
            hourly = 26.403,
            rating = 4.93
        )

        val eval = AreaEvaluator(null).evaluate(offer, cfg)
        assertEquals(Decision.OUTSIDE_AREA, eval.decision)
        assertNotNull("AreaEvaluator deve preencher breakdown", eval.breakdown)

        val bd = eval.breakdown!!
        assertEquals(CheckStatus.FAIL, bd.priceStatus)
        assertEquals(CheckStatus.FAIL, bd.hourlyStatus)
        assertEquals(CheckStatus.FAIL, bd.pricePerKmStatus)
        assertEquals(CheckStatus.OFF, bd.totalDistanceStatus)
        assertEquals(CheckStatus.FAIL, bd.pickupDistanceStatus)
        assertEquals(CheckStatus.OK, bd.ratingStatus)
        assertEquals(AreaVerdictKind.INSIDE, bd.pickup?.kind)
        assertEquals(AreaVerdictKind.OUTSIDE, bd.dropoff?.kind)

        val structured = RideCardBuilder.fromEvaluation(offer, cfg, eval)

        // Hero Esquerda = Preco (falhou no minimo R$ 7,00)
        assertEquals("R$ 6,60", structured.priceText)
        assertEquals(SlotState.BAD, structured.priceState)
        assertEquals("mín R$ 7,00", structured.priceMeta)

        // Hero Direita = R$/h liquido (falhou no minimo 40)
        assertEquals("R$ 23,47/h líq.", structured.hourlyText)
        assertEquals(SlotState.BAD, structured.hourlyState)
        assertEquals("mín 40", structured.hourlyMeta)

        // Grade Fixa 4 Colunas na ordem imutavel [0=R$/km, 1=Total, 2=Emb km, 3=Nota]
        val slots = structured.gridSlots
        assertEquals(4, slots.size)

        assertEquals("1,25/km", slots[0].value)
        assertEquals("mín 1,30", slots[0].sublabel)
        assertEquals(SlotState.BAD, slots[0].state)

        assertEquals("5,3 km", slots[1].value)
        assertEquals("Total", slots[1].sublabel)
        assertEquals(SlotState.NEUTRAL, slots[1].state)

        assertEquals("2,4 km", slots[2].value)
        assertEquals("Emb máx 2,0", slots[2].sublabel)
        assertEquals(SlotState.BAD, slots[2].state)

        assertEquals("★ 4,93", slots[3].value)
        assertEquals("Nota", slots[3].sublabel)
        assertEquals(SlotState.OK, slots[3].state)

        // Sem alerta extra fora da grade/enderecos
        assertNull(structured.alert)

        // Enderecos em ordem imutavel: Emb OK em cima, Dest BAD embaixo!
        val pickup = structured.pickup!!
        val dropoff = structured.dropoff!!
        assertEquals("Emb", pickup.label)
        assertEquals(SlotState.OK, pickup.state)
        assertEquals("Rua João Silva, 150", pickup.text)

        assertEquals("Dest", dropoff.label)
        assertEquals(SlotState.BAD, dropoff.state)
        assertTrue(dropoff.text.contains("Itaóca"))

        // Modo Compacto: exibe motivo fora da grade (Dest fora)
        val compactExtra = structured.compactExtraReason!!
        assertEquals(SlotState.BAD, compactExtra.state)
        assertTrue(compactExtra.text.startsWith("Dest:"))
    }

    @Test
    fun heroHourlyColorIsSemanticToMetricEvenWhenDestinationFails() = runBlocking {
        // Destino reprova (card vermelho), mas R$/h esta otimo (R$ 55/h >= 30): Hero Dir deve ser OK (verde)!
        val (zone, idx) = zoneWithInternalStreets(streets = listOf("Rua João Silva"))
        val cfg = FilterConfig(
            zonesEnabled = true,
            mapZones = listOf(zone),
            streetIndex = mapOf(zone.id to idx),
            filterByHourlyRateEnabled = true,
            minHourlyRate = 30.0,
            useNetHourlyRate = false,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.30,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 2.0,
            filterByRatingEnabled = true,
            minRating = 4.80
        )
        val offer = makeOffer(
            pickup = "Rua João Silva, 150",
            dropoff = "Avenida Itaóca, 900",
            price = 12.00,
            pickupKm = 0.8,
            dropoffKm = 3.2,
            totalKm = 4.0,
            hourly = 55.0,
            rating = 4.95
        )

        val eval = AreaEvaluator(null).evaluate(offer, cfg)
        assertEquals(Decision.OUTSIDE_AREA, eval.decision)

        val data = RideCardBuilder.fromEvaluation(offer, cfg, eval)
        assertEquals("R$ 55/h", data.hourlyText)
        assertEquals(SlotState.OK, data.hourlyState)
        assertNull(data.hourlyMeta)
        assertEquals(SlotState.OK, data.pricePerKmSlot.state)
        assertEquals(SlotState.OK, data.pickupDistanceSlot.state)
        assertEquals(SlotState.OK, data.ratingSlot.state)
        assertEquals(SlotState.OK, data.pickup?.state)
        assertEquals(SlotState.BAD, data.dropoff?.state)
    }

    @Test
    fun withTrafficVerdictUpdatesGridInPlaceReplacesAlertAndPreservesAddresses() = runBlocking {
        val (zone, idx) = zoneWithInternalStreets(streets = listOf("Rua João Silva", "Rua Pirangi"))
        val cfg = FilterConfig(
            zonesEnabled = true,
            mapZones = listOf(zone),
            streetIndex = mapOf(zone.id to idx),
            filterByHourlyRateEnabled = true,
            minHourlyRate = 35.0,
            useNetHourlyRate = true,
            fuelCostEnabled = true,
            fuelPricePerUnit = 6.49,
            kmPerUnit = 47.0,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.30,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 2.0,
            trafficCheckEnabled = true,
            trafficTimeCheckEnabled = true
        )
        val offer = makeOffer(
            pickup = "Rua João Silva, 150",
            dropoff = "Rua Pirangi, 40",
            price = 7.00,
            pickupKm = 1.1,
            dropoffKm = 2.0,
            totalKm = 3.1,
            hourly = 45.0,
            rating = 4.95
        )
        val eval = AreaEvaluator(null).evaluate(offer, cfg)
        assertEquals(Decision.INSIDE_AREA, eval.decision)

        val base = RideCardBuilder.fromEvaluation(offer, cfg, eval)
        assertNull("Tudo OK nao gera compactExtraReason", base.compactExtraReason)
        assertEquals("2,26/km", base.pricePerKmSlot.value)
        assertEquals("1,1 km", base.pickupDistanceSlot.value)
        assertEquals(SlotState.OK, base.pickupDistanceSlot.state)

        // Rota real detecta passarela na busca (3,1 km vs 1,1 km) e transito puxando R$/h para baixo
        val badVerdict = TrafficCheck.judge(
            offer = offer,
            trafficMinutes = 18.0,
            config = cfg,
            pickupKm = 3.1,
            rideKm = 2.5,
            pickupStraightKm = 0.7,
            dropoffStraightKm = 1.4
        )
        assertFalse(badVerdict.passes)

        val updated = RideCardBuilder.withTrafficVerdict(base, badVerdict, cfg)
        // Col 2 atualizada in-place para busca real com sublabel "Emb (real)"
        assertEquals("3,1 km", updated.pickupDistanceSlot.value)
        assertEquals("Emb (real)", updated.pickupDistanceSlot.sublabel)
        assertEquals(SlotState.BAD, updated.pickupDistanceSlot.state)
        // Col 1 atualizada para 5,6 km reais
        assertEquals("5,6 km", updated.totalDistanceSlot.value)
        // Col 0 caiu de 2,26/km para 1,25/km (< 1,30) -> BAD!
        assertEquals("1,25/km", updated.pricePerKmSlot.value)
        assertEquals("mín 1,30", updated.pricePerKmSlot.sublabel)
        assertEquals(SlotState.BAD, updated.pricePerKmSlot.state)
        // Hero Dir caiu abaixo de 35/h -> BAD + meta
        assertEquals(SlotState.BAD, updated.hourlyState)
        assertEquals("mín 35", updated.hourlyMeta)
        // Faixa 5 recebe alerta de rota BAD; Emb -> Dest continuam intactos
        val updatedAlert = updated.alert!!
        assertEquals(SlotState.BAD, updatedAlert.state)
        assertTrue(updatedAlert.text.contains("Busca real"))
        assertEquals(base.pickup, updated.pickup)
        assertEquals(base.dropoff, updated.dropoff)
        assertEquals(updatedAlert, updated.compactExtraReason)

        // Chamar withTrafficVerdict novamente substitui (nao duplica!) o alerta de rota
        val okVerdict = TrafficCheck.judge(
            offer = offer,
            trafficMinutes = 8.0,
            config = cfg,
            pickupKm = 1.1,
            rideKm = 2.0,
            pickupStraightKm = 0.7,
            dropoffStraightKm = 1.4
        )
        assertTrue(okVerdict.passes)
        val replaced = RideCardBuilder.withTrafficVerdict(updated, okVerdict, cfg)
        assertEquals(1, replaced.alerts.size)
        val replacedAlert = replaced.alert!!
        assertEquals(SlotState.OK, replacedAlert.state)
        assertEquals("🚦", replacedAlert.glyph)
        assertNull("Alerta OK nao dispara compactExtraReason", replaced.compactExtraReason)

        // Pino duvidoso preserva grade original e coloca WARN na Faixa 5
        val doubtfulVerdict = TrafficCheck.Verdict(
            trafficMinutes = 12.0,
            estimatedMinutes = 8.0,
            hourlyNow = null,
            passes = true,
            offerNow = offer,
            realPickupKm = 4.2,
            saidPickupKm = 1.1,
            pickupPinDoubtful = true
        )
        val doubtful = RideCardBuilder.withTrafficVerdict(base, doubtfulVerdict, cfg)
        assertEquals(base.pickupDistanceSlot, doubtful.pickupDistanceSlot)
        val doubtfulAlert = doubtful.alert!!
        assertEquals(SlotState.WARN, doubtfulAlert.state)
        assertTrue(doubtfulAlert.text.contains("Embarque duvidoso"))
        assertEquals(doubtfulAlert, doubtful.compactExtraReason)
    }

    @Test
    fun uberMultiStopAndNewPassengerRenderInFixedColumns() = runBlocking {
        val (zone, idx) = zoneWithInternalStreets()
        val baseCfg = FilterConfig(
            zonesEnabled = true,
            mapZones = listOf(zone),
            streetIndex = mapOf(zone.id to idx),
            filterByTotalDistEnabled = true,
            maxTotalDistanceKm = 10.0,
            rejectUberMultiStopRides = true,
            filterByRatingEnabled = true,
            minRating = 4.80,
            rejectNewPassenger = true,
            filterByHourlyRateEnabled = false,
            filterByPricePerKmEnabled = false,
            filterByPickupDistEnabled = false
        )

        // Paradas Uber (2 paradas) + KM total estourado (12,4 > 10,0) + Passageiro novo bloqueado
        val offerBoth = makeOffer(
            appSource = "UBER",
            pickup = "Rua João Silva, 10",
            dropoff = "Rua Pirangi, 20",
            price = 22.00,
            pickupKm = 2.4,
            dropoffKm = 10.0,
            totalKm = 12.4,
            rating = null,
            isNewPassenger = true,
            hasMultipleStops = true,
            stopsCount = 2
        )
        val evalBoth = AreaEvaluator(null).evaluate(offerBoth, baseCfg)
        val dataBoth = RideCardBuilder.fromEvaluation(offerBoth, baseCfg, evalBoth)

        assertEquals("12,4 km", dataBoth.totalDistanceSlot.value)
        assertEquals("máx 10 · 2p", dataBoth.totalDistanceSlot.sublabel)
        assertEquals(SlotState.BAD, dataBoth.totalDistanceSlot.state)

        assertEquals("Novo", dataBoth.ratingSlot.value)
        assertEquals("Bloqueado", dataBoth.ratingSlot.sublabel)
        assertEquals(SlotState.BAD, dataBoth.ratingSlot.state)

        // Apenas paradas permitidas (WARN) + passageiro novo permitido (OK) + total OK
        val lenientCfg = baseCfg.copy(rejectUberMultiStopRides = false, rejectNewPassenger = false)
        val offerLenient = offerBoth.copy(totalDistanceKm = 5.3, dropoffDistanceKm = 2.9, stopsCount = 1)
        val evalLenient = AreaEvaluator(null).evaluate(offerLenient, lenientCfg)
        val dataLenient = RideCardBuilder.fromEvaluation(offerLenient, lenientCfg, evalLenient)

        assertEquals("5,3 km", dataLenient.totalDistanceSlot.value)
        assertEquals("1 parada", dataLenient.totalDistanceSlot.sublabel)
        assertEquals(SlotState.WARN, dataLenient.totalDistanceSlot.state)

        assertEquals("Novo", dataLenient.ratingSlot.value)
        assertEquals("Nota", dataLenient.ratingSlot.sublabel)
        assertEquals(SlotState.OK, dataLenient.ratingSlot.state)
    }

    @Test
    fun ocrDivergenceAndSpecialAlertsGoToDedicatedBand5() = runBlocking {
        val (zone, idx) = zoneWithInternalStreets()
        val cfg = FilterConfig(
            zonesEnabled = true,
            mapZones = listOf(zone),
            streetIndex = mapOf(zone.id to idx),
            reject99RiskAreaBadge = true,
            blockedKeywords = listOf("Favela X"),
            filterByHourlyRateEnabled = true,
            minHourlyRate = 30.0,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.30,
            filterByPickupDistEnabled = false,
            filterByRatingEnabled = false
        )

        // 1) Divergencia OCR (>15%): R$ 146,80 / 3,46 km = 42,43/km vs card 1,46/km
        val divergentOffer = makeOffer(
            pickup = "Rua João Silva, 10",
            dropoff = "Rua Pirangi, 20",
            price = 146.80,
            pickupKm = 0.86,
            dropoffKm = 2.60,
            totalKm = 3.46,
            hourly = 400.0,
            cardPricePerKm = 1.46
        )
        val evalDiv = AreaEvaluator(null).evaluate(divergentOffer, cfg)
        assertEquals(Decision.UNCERTAIN, evalDiv.decision)
        val dataDiv = RideCardBuilder.fromEvaluation(divergentOffer, cfg, evalDiv)
        assertEquals("42,4/km", dataDiv.pricePerKmSlot.value)
        assertEquals("card 1,46", dataDiv.pricePerKmSlot.sublabel)
        assertEquals(SlotState.WARN, dataDiv.pricePerKmSlot.state)
        val divAlert = dataDiv.alert!!
        assertEquals(SlotState.WARN, divAlert.state)
        assertTrue(divAlert.text.contains("divergiu"))

        // 2) Area de risco 99 + Bloqueado -> Faixa 5 sem mover grade nem enderecos
        val riskOffer = makeOffer(
            pickup = "Rua João Silva, 10",
            dropoff = "Favela X, 99",
            price = 10.00,
            pickupKm = 1.0,
            dropoffKm = 3.0,
            totalKm = 4.0,
            hourly = 42.0,
            hasRiskAreaBadge = true
        )
        val evalRisk = AreaEvaluator(null).evaluate(riskOffer, cfg)
        val dataRisk = RideCardBuilder.fromEvaluation(riskOffer, cfg, evalRisk)
        assertEquals(SlotState.BAD, dataRisk.alert?.state)
        assertEquals("Área de risco (99)", dataRisk.alert?.text)
        assertTrue(dataRisk.alerts.any { it.text.contains("Bloqueado: Favela X") })
        assertEquals("Emb", dataRisk.pickup?.label)
        assertEquals("Dest", dataRisk.dropoff?.label)

        // 3) withPrependAlert suprime ruido pre-rota e nao duplica alertas
        val suppressed = RideCardBuilder.withPrependAlert(
            dataDiv,
            "🚦 Conferindo trajeto real (Você → Embarque → Destino)…",
            SlotState.INFO
        )
        assertEquals(dataDiv.alerts, suppressed.alerts)

        val prepended = RideCardBuilder.withPrependAlert(dataDiv, "🔒 Em viagem [99]", SlotState.BAD)
        val prependedAlert = prepended.alert!!
        assertEquals("Em viagem [99]", prependedAlert.text)
        assertEquals("🔒", prependedAlert.glyph)
        val deduped = RideCardBuilder.withPrependAlert(prepended, "🔒 Em viagem [99]", SlotState.BAD)
        assertEquals(prepended.alerts.size, deduped.alerts.size)
    }

    @Test
    fun zonesDisabledStillPopulatesBreakdownAndNeutralAddresses() = runBlocking {
        val cfg = FilterConfig(
            zonesEnabled = false,
            filterByMinPriceEnabled = true,
            minRidePrice = 6.00,
            filterByHourlyRateEnabled = true,
            minHourlyRate = 30.0,
            useNetHourlyRate = false,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.20,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 3.0,
            filterByRatingEnabled = true,
            minRating = 4.75
        )
        val offer = makeOffer(
            pickup = "Rua A, 100",
            dropoff = "Rua B, 200",
            price = 12.00,
            pickupKm = 1.2,
            dropoffKm = 4.8,
            totalKm = 6.0,
            hourly = 42.0,
            rating = 4.91
        )
        val eval = AreaEvaluator(null).evaluate(offer, cfg)
        assertEquals(Decision.INSIDE_AREA, eval.decision)
        assertNotNull(eval.breakdown)

        val data = RideCardBuilder.fromEvaluation(offer, cfg, eval)
        assertEquals(SlotState.OK, data.priceState)
        assertEquals(SlotState.OK, data.hourlyState)
        assertEquals(SlotState.OK, data.pricePerKmSlot.state)
        assertEquals(SlotState.OK, data.pickupDistanceSlot.state)
        assertEquals(SlotState.OK, data.ratingSlot.state)
        assertEquals("Emb", data.pickup?.label)
        assertEquals("Rua A, 100", data.pickup?.text)
        assertEquals(SlotState.NEUTRAL, data.pickup?.state)
        assertEquals("Dest", data.dropoff?.label)
        assertEquals("Rua B, 200", data.dropoff?.text)
        assertEquals(SlotState.NEUTRAL, data.dropoff?.state)
        assertNull(data.compactExtraReason)
    }

    @Test
    fun ownOverlayParserFiltersNewFixedGridGlyphsAndLabelsWithoutBlockingRealOffers() {
        val ownLines = listOf(
            "Embarque · Rua João Silva, 150",
            "Destino · Avenida Itaóca",
            "Confira o embarque",
            "Confira o destino",
            "R$/km bruto",
            "a Uber dizia 11",
            "✓ 1,85/km",
            "✕ 2,4 km",
            "✓ Emb: Rua João Silva, 150",
            "✕ Dest: Avenida Itaóca (1,1 km fora da área)",
            "Emb máx 2,0",
            "Emb (real)",
            "Emb real",
            "Emb n/lido",
            "mín R$ 7,00",
            "Total real",
            "R$ 0,73 gas.",
            "R$ 0,45 elet."
        )
        for (line in ownLines) {
            assertTrue("Esperava filtrar linha da nova grade: $line", RideOfferParser.isOwnOverlayLine(line))
        }

        val realLines = listOf(
            "R$ 6,60",
            "6 min (2,4 km)",
            "Rua João Silva, 150 - Olaria",
            "Avenida Itaóca, 900 - Inhaúma",
            "Posto de Gasolina Passarela, Avenida Brasil",
            "Aceitar"
        )
        for (line in realLines) {
            assertFalse("NAO pode filtrar linha real da oferta: $line", RideOfferParser.isOwnOverlayLine(line))
        }
    }

    @Test
    fun fallbackSynthesizesBreakdownWhenEvaluationBreakdownIsNull() {
        val cfg = FilterConfig(
            filterByMinPriceEnabled = true,
            minRidePrice = 8.00,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.50,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 2.0,
            filterByRatingEnabled = true,
            minRating = 4.80
        )
        val offer = makeOffer(price = 6.50, pickupKm = 2.5, dropoffKm = 2.5, totalKm = 5.0, rating = 4.70)
        val syntheticEval = EvaluationResult(Decision.OUTSIDE_AREA, "preview", breakdown = null)

        val data = RideCardBuilder.fromEvaluation(offer, cfg, syntheticEval)
        assertEquals(SlotState.BAD, data.priceState)
        assertEquals("mín R$ 8,00", data.priceMeta)
        assertEquals(SlotState.BAD, data.pricePerKmSlot.state)
        assertEquals(SlotState.BAD, data.pickupDistanceSlot.state)
        assertEquals(SlotState.BAD, data.ratingSlot.state)
        assertEquals("mín 4,80", data.ratingSlot.sublabel)
    }

    @Test
    fun interZoneAndDropoffOnlyModePreserveZoneAlertAndImmutableAddressPair() = runBlocking {
        val zoneA = MapZone(
            id = 1L, name = "Olaria", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
            centerLat = -22.845, centerLng = -43.266, radiusMeters = 1000.0,
            streetNames = listOf("Rua João Silva")
        )
        val zoneB = MapZone(
            id = 2L, name = "Caxias", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
            centerLat = -22.785, centerLng = -43.310, radiusMeters = 1000.0,
            streetNames = listOf("Rua Duque")
        )
        val zones = listOf(zoneA, zoneB)
        val idxA = ZoneStreetIndex(1L, GeoMath.indexKeyFor(zoneA, zones), true, listOf("Rua João Silva"), listOf("Rua João Silva"), 1L)
        val idxB = ZoneStreetIndex(2L, GeoMath.indexKeyFor(zoneB, zones), true, listOf("Rua Duque"), listOf("Rua Duque"), 1L)

        // Entre zonas permitido -> Faixa 5 com "Olaria ➔ Caxias" (INFO, ⇄)
        val interCfg = FilterConfig(
            zonesEnabled = true,
            requireBothPickupAndDropoff = true,
            allowInterZoneRides = true,
            mapZones = zones,
            streetIndex = mapOf(1L to idxA, 2L to idxB),
            filterByHourlyRateEnabled = false,
            filterByPricePerKmEnabled = false,
            filterByPickupDistEnabled = false,
            filterByRatingEnabled = false
        )
        val interOffer = makeOffer(pickup = "Rua João Silva, 10", dropoff = "Rua Duque, 50")
        val interEval = AreaEvaluator(null).evaluate(interOffer, interCfg)
        assertEquals(Decision.INTER_ZONE, interEval.decision)
        val interData = RideCardBuilder.fromEvaluation(interOffer, interCfg, interEval)
        val zoneAlert = interData.alert!!
        assertEquals(SlotState.INFO, zoneAlert.state)
        assertEquals("⇄", zoneAlert.glyph)
        assertTrue(zoneAlert.text.contains("Olaria") && zoneAlert.text.contains("Caxias"))
        assertEquals("Emb", interData.pickup?.label)
        assertEquals("Dest", interData.dropoff?.label)

        // Modo requireBothPickupAndDropoff=false: pickup informativo (NEUTRAL) em cima + dropoff avaliado embaixo
        val dropOnlyCfg = interCfg.copy(requireBothPickupAndDropoff = false)
        val dropOnlyEval = AreaEvaluator(null).evaluate(interOffer, dropOnlyCfg)
        val dropOnlyData = RideCardBuilder.fromEvaluation(interOffer, dropOnlyCfg, dropOnlyEval)
        assertEquals("Emb", dropOnlyData.pickup?.label)
        assertEquals(SlotState.NEUTRAL, dropOnlyData.pickup?.state)
        assertEquals("Dest", dropOnlyData.dropoff?.label)
        assertEquals(SlotState.OK, dropOnlyData.dropoff?.state)
    }

    private fun rejectCardModel(
        structured: StructuredRideData?,
        decision: Decision = Decision.OUTSIDE_AREA,
        zoneColorHex: String? = null,
        isCheckingRoute: Boolean = false,
        statusLabel: String = "RECUSANDO"
    ): RideCardModel = RideCardModel(
        decision = decision,
        appSource = "99",
        title = "Fora dos critérios",
        statusLabel = statusLabel,
        zoneColorHex = zoneColorHex,
        isCheckingRoute = isCheckingRoute,
        structured = structured
    )

    private fun okStructured(
        priceState: SlotState = SlotState.OK,
        priceMeta: String? = null,
        hourlyState: SlotState = SlotState.OK,
        hourlyMeta: String? = null,
        pricePerKm: MetricSlot = MetricSlot("5,39/km", "R$/km", SlotState.OK),
        totalDist: MetricSlot = MetricSlot("2,4 km", "Total", SlotState.OK),
        pickupDist: MetricSlot = MetricSlot("0,7 km", "Embarque", SlotState.OK),
        rating: MetricSlot = MetricSlot("★ 5,00", "Nota", SlotState.OK),
        alerts: List<AlertSlot> = emptyList(),
        pickup: AddressSlot? = AddressSlot("Emb", "Rua João Silva, 150", SlotState.OK),
        dropoff: AddressSlot? = AddressSlot("Dest", "Rua Pirangi, 40", SlotState.OK)
    ): StructuredRideData = StructuredRideData(
        priceText = "R$ 12,80",
        priceState = priceState,
        priceMeta = priceMeta,
        hourlyText = "R$ 93,54/h líq.",
        hourlyState = hourlyState,
        hourlyMeta = hourlyMeta,
        pricePerKmSlot = pricePerKm,
        totalDistanceSlot = totalDist,
        pickupDistanceSlot = pickupDist,
        ratingSlot = rating,
        alert = alerts.firstOrNull(),
        alerts = alerts,
        pickup = pickup,
        dropoff = dropoff
    )

    @Test
    fun hideOnlyOutsideDistanceAlreadyDisplayedInFull() {
        val slot = AddressSlot("Dest", "Avenida B (1,1 km fora da área)", SlotState.BAD)
        assertEquals("Avenida B", RideCardBuilder.addressForDisplay(slot, "Destino fora da área (1,1 km)").text)
        assertEquals(slot, RideCardBuilder.addressForDisplay(slot, "Embarque e Destino fora da área"))
        assertEquals(slot, RideCardBuilder.addressForDisplay(slot, null))
        assertEquals(slot, RideCardBuilder.addressForDisplay(slot, "Área de risco (99)"))
    }

    @Test
    fun compactReasonPreservesBothSidesAndExplicitBlockWithoutKeywords() {
        val data = RideCardBuilder.fromEvaluation(makeOffer(), FilterConfig(), EvaluationResult(
            Decision.OUTSIDE_AREA, "teste", breakdown = EvaluationBreakdown(
                pickup = AddressEvaluation("Rua A", AreaVerdictKind.OUTSIDE, "Rua A (550 m fora da área)"),
                dropoff = AddressEvaluation("Rua B", AreaVerdictKind.OUTSIDE, "Região personalizada", explicitBlocked = true)
            )
        ))
        val summary = RideCardBuilder.buildRejectReasonSummary(rejectCardModel(data))!!
        assertTrue(summary.headline.contains("550 m"))
        assertEquals("Embarque fora · Destino proibido", summary.shortHeadline)
        val both = okStructured(
            pickup = AddressSlot("Emb", "Rua A (550 m fora da área)", SlotState.BAD),
            dropoff = AddressSlot("Dest", "Rua B (4,9 km fora da área)", SlotState.BAD)
        )
        assertEquals("Embarque e Destino fora da área",
            RideCardBuilder.buildRejectReasonSummary(rejectCardModel(both))!!.shortHeadline)
    }

    @Test
    fun singleAlertLinePrioritizesDangerAndDoesNotRepeatTheReason() {
        val data = RideCardBuilder.fromEvaluation(makeOffer(), FilterConfig(), EvaluationResult(
            Decision.UNCERTAIN, "teste", breakdown = EvaluationBreakdown(riskArea99 = true)
        ), listOf(AlertSlot("Área de risco (99)", SlotState.INFO), AlertSlot("Confira a rua", SlotState.WARN)))
        assertEquals(2, data.alerts.size)
        assertEquals(SlotState.BAD, data.alerts.first().state)
        val alerts = listOf(AlertSlot("Trajeto ok", SlotState.OK)) + data.alerts
        val manual = rejectCardModel(data.copy(alerts = alerts), decision = Decision.UNCERTAIN)
        assertEquals("Área de risco (99)", RideCardBuilder.remainingAlertsAfterReasonStrip(manual).first().text)
        val red = manual.copy(decision = Decision.OUTSIDE_AREA)
        assertEquals("Área de risco (99)", RideCardBuilder.buildRejectReasonHeadline(red))
        assertEquals("Confira a rua", RideCardBuilder.remainingAlertsAfterReasonStrip(red).first().text)
    }

    @Test
    fun rejectReasonHeadlineFormatsOutsideAreaAndBlockedAddresses() {
        // Ambos fora com metros (cenario exato da print 00:13 / Proposta A)
        val bothMeters = rejectCardModel(
            okStructured(
                pickup = AddressSlot("Emb", "Estrada José Rucas (190 m fora da área)", SlotState.BAD),
                dropoff = AddressSlot("Dest", "Rua Conselheiro Ribas (80 m fora da área)", SlotState.BAD)
            )
        )
        val bothMetersHeadline = RideCardBuilder.buildRejectReasonHeadline(bothMeters)
        assertEquals("Embarque (190 m) e Destino (80 m) fora da área", bothMetersHeadline)
        assertTrue(
            "Linha renderizada da faixa de motivo deve ser reconhecida como overlay proprio pelo OCR",
            RideOfferParser.isOwnOverlayLine("✕  $bothMetersHeadline")
        )

        // Ambos fora sem metros
        val bothNoMeters = rejectCardModel(
            okStructured(
                pickup = AddressSlot("Emb", "Rua A (fora da área)", SlotState.BAD),
                dropoff = AddressSlot("Dest", "Rua B (fora da lista)", SlotState.BAD)
            )
        )
        assertEquals("Embarque e Destino fora da área", RideCardBuilder.buildRejectReasonHeadline(bothNoMeters))

        // Apenas destino fora com metros / km
        val dropoffMeters = rejectCardModel(
            okStructured(dropoff = AddressSlot("Dest", "Avenida Itaóca (120 m fora da área)", SlotState.BAD))
        )
        assertEquals("Destino fora da área (120 m)", RideCardBuilder.buildRejectReasonHeadline(dropoffMeters))

        val dropoffKm = rejectCardModel(
            okStructured(dropoff = AddressSlot("Dest", "Avenida Itaóca (1,1 km fora da área)", SlotState.BAD))
        )
        assertEquals("Destino fora da área (1,1 km)", RideCardBuilder.buildRejectReasonHeadline(dropoffKm))

        // Apenas embarque fora com metros / sem metros
        val pickupMeters = rejectCardModel(
            okStructured(pickup = AddressSlot("Emb", "Estrada José Rucas (190 m fora da área)", SlotState.BAD))
        )
        assertEquals("Embarque fora da área (190 m)", RideCardBuilder.buildRejectReasonHeadline(pickupMeters))

        val pickupNoMeters = rejectCardModel(
            okStructured(pickup = AddressSlot("Emb", "Emb. a 2,4 km de você, fora da área", SlotState.BAD))
        )
        assertEquals("Embarque fora da área", RideCardBuilder.buildRejectReasonHeadline(pickupNoMeters))

        // Area proibida / bloqueada (embarque, destino, ambos, misto)
        val pickupBlocked = rejectCardModel(
            okStructured(pickup = AddressSlot("Emb", "Zona Proibida (Complexo X)", SlotState.BAD))
        )
        assertEquals("Embarque em área proibida", RideCardBuilder.buildRejectReasonHeadline(pickupBlocked))

        val dropoffBlocked = rejectCardModel(
            okStructured(dropoff = AddressSlot("Dest", "Perto de Favela X (bloqueado)", SlotState.BAD))
        )
        assertEquals("Destino em área proibida", RideCardBuilder.buildRejectReasonHeadline(dropoffBlocked))

        val bothBlocked = rejectCardModel(
            okStructured(
                pickup = AddressSlot("Emb", "Zona Proibida (A)", SlotState.BAD),
                dropoff = AddressSlot("Dest", "Zona Proibida (B)", SlotState.BAD)
            )
        )
        assertEquals("Embarque e Destino em área proibida", RideCardBuilder.buildRejectReasonHeadline(bothBlocked))

        val mixedBlockedAndOutside = rejectCardModel(
            okStructured(
                pickup = AddressSlot("Emb", "Zona Proibida (A)", SlotState.BAD),
                dropoff = AddressSlot("Dest", "Rua X (120 m fora da área)", SlotState.BAD)
            )
        )
        assertEquals(
            "Embarque em área proibida · Destino fora da área (120 m)",
            RideCardBuilder.buildRejectReasonHeadline(mixedBlockedAndOutside)
        )
    }

    @Test
    fun rejectReasonHeadlineFormatsFailedMetricsWhenAddressesPass() {
        // R$/h + R$/km com limites
        val hourlyAndPerKm = rejectCardModel(
            okStructured(
                hourlyState = SlotState.BAD,
                hourlyMeta = "mín 35",
                pricePerKm = MetricSlot("1,28/km", "mín 1,50", SlotState.BAD)
            )
        )
        assertEquals(
            "R$/h baixo (mín 35) · R$/km baixo (mín 1,50)",
            RideCardBuilder.buildRejectReasonHeadline(hourlyAndPerKm)
        )

        // Sem sublabels de minimo -> texto conciso limpo
        val conciseNoMeta = rejectCardModel(
            okStructured(
                hourlyState = SlotState.BAD,
                hourlyMeta = null,
                pricePerKm = MetricSlot("1,10/km", "R$/km", SlotState.BAD)
            )
        )
        assertEquals(
            "R$/h abaixo do mínimo · R$/km baixo",
            RideCardBuilder.buildRejectReasonHeadline(conciseNoMeta)
        )

        // Nota baixa / passageiro novo bloqueado
        val lowRating = rejectCardModel(
            okStructured(rating = MetricSlot("★ 4,62", "mín 4,80", SlotState.BAD))
        )
        assertEquals("Nota baixa (mín 4,80)", RideCardBuilder.buildRejectReasonHeadline(lowRating))

        val newPassengerBlocked = rejectCardModel(
            okStructured(rating = MetricSlot("Novo", "Bloqueado", SlotState.BAD))
        )
        assertEquals("Passageiro novo bloqueado", RideCardBuilder.buildRejectReasonHeadline(newPassengerBlocked))

        // Multiplas falhas (>= 3): mostra top 2 + contador resumido
        val manyFails = rejectCardModel(
            okStructured(
                hourlyState = SlotState.BAD,
                hourlyMeta = "mín 40",
                priceState = SlotState.BAD,
                priceMeta = "mín R$ 7,00",
                pricePerKm = MetricSlot("1,25/km", "mín 1,30", SlotState.BAD),
                pickupDist = MetricSlot("2,4 km", "Emb máx 2,0", SlotState.BAD)
            )
        )
        assertEquals(
            "R$/h baixo (mín 40) · Valor baixo (mín R$ 7,00) (+2)",
            RideCardBuilder.buildRejectReasonHeadline(manyFails)
        )
    }

    @Test
    fun rejectReasonHeadlinePromotesBadAlertsAndDeduplicatesBottomAlerts() {
        // Prioridade 1: ate 2 alertas BAD sao promovidos e removidos da Faixa 5 (enderecos intactos)
        val riskAndBlocked = rejectCardModel(
            okStructured(
                alerts = listOf(
                    AlertSlot("Área de risco (99)", SlotState.BAD, "✕"),
                    AlertSlot("Bloqueado: Favela X", SlotState.BAD, "✕")
                ),
                dropoff = AddressSlot("Dest", "Favela X, 99 (fora da área)", SlotState.BAD)
            )
        )
        assertEquals(
            "Área de risco (99) · Bloqueado: Favela X",
            RideCardBuilder.buildRejectReasonHeadline(riskAndBlocked)
        )
        assertTrue(
            "Alertas promovidos para a faixa de motivo nao devem duplicar na Faixa 5",
            RideCardBuilder.remainingAlertsAfterReasonStrip(riskAndBlocked).isEmpty()
        )
        assertNotNull(riskAndBlocked.structured?.pickup)
        assertNotNull(riskAndBlocked.structured?.dropoff)

        // 3 alertas BAD -> top 2 promovidos, 3o permanece na Faixa 5
        val threeAlerts = rejectCardModel(
            okStructured(
                alerts = listOf(
                    AlertSlot("Área de risco (99)", SlotState.BAD, "✕"),
                    AlertSlot("Bloqueado: Favela X", SlotState.BAD, "✕"),
                    AlertSlot("Em viagem [99]", SlotState.BAD, "🔒")
                )
            )
        )
        assertEquals(
            "Área de risco (99) · Bloqueado: Favela X",
            RideCardBuilder.buildRejectReasonHeadline(threeAlerts)
        )
        val remaining = RideCardBuilder.remainingAlertsAfterReasonStrip(threeAlerts)
        assertEquals(1, remaining.size)
        assertEquals("Em viagem [99]", remaining.first().text)

        // Alerta BAD com prefixo puro de endereco e ignorado na Prioridade 1 -> cai para Prioridade 2
        val pureAddressAlert = rejectCardModel(
            okStructured(
                alerts = listOf(AlertSlot("Emb: Estrada José Rucas (190 m fora da área)", SlotState.BAD, "✕")),
                pickup = AddressSlot("Emb", "Estrada José Rucas (190 m fora da área)", SlotState.BAD)
            )
        )
        assertEquals(
            "Embarque fora da área (190 m)",
            RideCardBuilder.buildRejectReasonHeadline(pureAddressAlert)
        )

        // Alerta INFO/WARN nao e promovido -> mantem na Faixa 5 enquanto Destino fora sobe para a faixa
        val infoAlertWithBadDest = rejectCardModel(
            okStructured(
                alerts = listOf(AlertSlot("Olaria ➔ Caxias", SlotState.INFO, "⇄")),
                dropoff = AddressSlot("Dest", "Rua X (80 m fora da área)", SlotState.BAD)
            )
        )
        assertEquals("Destino fora da área (80 m)", RideCardBuilder.buildRejectReasonHeadline(infoAlertWithBadDest))
        assertEquals(1, RideCardBuilder.remainingAlertsAfterReasonStrip(infoAlertWithBadDest).size)
    }

    @Test
    fun rejectReasonHeadlineReturnsNullForNonRejectionCards() {
        val failingData = okStructured(
            alerts = listOf(AlertSlot("Viagem real 5,0 km (99 dizia 2,1)", SlotState.BAD, "✕")),
            dropoff = AddressSlot("Dest", "Avenida Itaóca (120 m fora da área)", SlotState.BAD)
        )

        // Cinza Conferindo (flag, hex, ou status)
        assertNull(RideCardBuilder.buildRejectReasonHeadline(rejectCardModel(failingData, isCheckingRoute = true)))
        assertNull(RideCardBuilder.buildRejectReasonHeadline(rejectCardModel(failingData, zoneColorHex = CardPalette.CHECKING_ROUTE_HEX)))
        assertNull(RideCardBuilder.buildRejectReasonHeadline(rejectCardModel(failingData, statusLabel = "CONFERINDO ROTA")))

        // Rubi+Ouro (Rota Pior) e Preto Obsidiana (Sem Resposta)
        val worseRouteCard = rejectCardModel(failingData, zoneColorHex = CardPalette.WORSE_ROUTE_HEX, statusLabel = "VOCÊ DECIDE")
        assertNull(RideCardBuilder.buildRejectReasonHeadline(worseRouteCard))
        assertEquals(
            "Rubi+Ouro deve preservar o alerta na Faixa 5",
            1,
            RideCardBuilder.remainingAlertsAfterReasonStrip(worseRouteCard).size
        )

        val obsidianCard = rejectCardModel(failingData, zoneColorHex = CardPalette.NO_TRAFFIC_RESPONSE_HEX, statusLabel = "VOCÊ DECIDE")
        assertNull(RideCardBuilder.buildRejectReasonHeadline(obsidianCard))

        // Outras decisoes: Verde, Entre Zonas, Retorno, Laranja Incerto, Unknown
        for (dec in listOf(Decision.INSIDE_AREA, Decision.INTER_ZONE, Decision.RETURN_TO_AREA, Decision.UNCERTAIN, Decision.UNKNOWN_KEEP)) {
            assertNull(
                "Decisao $dec nao pode exibir faixa de recusa",
                RideCardBuilder.buildRejectReasonHeadline(rejectCardModel(failingData, decision = dec))
            )
        }

        // Sem dados estruturados ou sem nenhum motivo reprovado
        assertNull(RideCardBuilder.buildRejectReasonHeadline(rejectCardModel(structured = null)))
        assertNull(RideCardBuilder.buildRejectReasonHeadline(rejectCardModel(okStructured())))
    }
}
