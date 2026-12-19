package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoFix
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.NegotiationAdvisor
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.engine.StreetEvidence
import com.ligeirinho.filtrocorridas.engine.StreetKey
import com.ligeirinho.filtrocorridas.engine.StreetKnowledge
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes da padronizacao de zonas/cores, distancia maxima padrao de embarque,
 * retorno sem GPS, zonas vizinhas no GPS e fluxo de Negocia + transito.
 */
class FlowLogicAuditTest {

    private val zone1 = MapZone(
        id = 1L,
        name = "Zona 1",
        mode = ZoneMode.ALLOWED,
        shape = ZoneShape.CIRCLE,
        centerLat = -22.8400,
        centerLng = -43.2600,
        radiusMeters = 800.0,
        streetNames = listOf("Rua Pirangi"),
        cardColorHex = ""
    )
    private val zone2 = MapZone(
        id = 2L,
        name = "Zona 2",
        mode = ZoneMode.ALLOWED,
        shape = ZoneShape.CIRCLE,
        centerLat = -22.8520,
        centerLng = -43.2600,
        radiusMeters = 800.0,
        streetNames = listOf("Rua Uranos"),
        cardColorHex = "#2563EB" // Azul
    )
    private val zone3 = MapZone(
        id = 3L,
        name = "Zona 3",
        mode = ZoneMode.ALLOWED,
        shape = ZoneShape.CIRCLE,
        centerLat = -22.8650,
        centerLng = -43.2600,
        radiusMeters = 800.0,
        streetNames = listOf("Rua Quito"),
        cardColorHex = "#06B6D4" // Ciano
    )

    private fun offer(
        pickup: String,
        dropoff: String,
        pickupKm: Double = 1.8,
        dropoffKm: Double = 3.5,
        price: Double = 14.0,
        hourly: Double = 42.0
    ): ParsedRideOffer {
        val total = pickupKm + dropoffKm
        return ParsedRideOffer(
            isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
            isInActiveRide = false, hasRiskAreaBadge = false, allTexts = listOf(pickup, dropoff),
            pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = price,
            pickupDistanceKm = pickupKm, dropoffDistanceKm = dropoffKm, totalDistanceKm = total,
            pricePerKm = price / total, hourlyRate = hourly, passengerRating = 4.95, isNewPassenger = false,
            addressCandidates = emptyList(), rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null,
            rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null,
            continueNode = null, continueTapPoint = null, fingerprint = "fp|$pickup|$dropoff|$pickupKm"
        )
    }

    private fun baseCfg(
        into: Boolean = true,
        yellow: Boolean = true,
        inter: Boolean = true,
        maxPickupKm: Double = 2.0,
        requireBoth: Boolean = true
    ) = FilterConfig(
        mapZones = listOf(zone1, zone2, zone3),
        trustedStreets = listOf("Rua Pirangi", "Rua Uranos", "Rua Quito"),
        requireBothPickupAndDropoff = requireBoth,
        acceptRidesIntoArea = into,
        yellowCardOutsideAreaEnabled = yellow,
        allowInterZoneRides = inter,
        autoAcceptInterZone = false,
        zoneCardColorsEnabled = true,
        filterByPickupDistEnabled = true,
        maxPickupDistanceKm = maxPickupKm,
        filterByHourlyRateEnabled = true,
        minHourlyRate = 30.0,
        filterByRatingEnabled = false,
        fuelCostEnabled = false
    )

    @Test
    fun outsidePickupIsAlwaysOutsideZeroTolerance() = runBlocking {
        // Regra do dono (20/11/2026): zona demarcada = nenhuma corrida fora dela. Embarque fora da zona e
        // sempre "fora" (recusa), para qualquer zona de destino e com as antigas opcoes de retorno ligadas.
        val evaluator = AreaEvaluator()
        val cfg = baseCfg(into = true, yellow = true, maxPickupKm = 2.0)
        for ((dest, km) in listOf("Rua Pirangi, 120" to 1.8, "Rua Uranos, 100" to 1.8, "Rua Quito, 200" to 1.5)) {
            val r = evaluator.evaluate(offer("Rua Fora, 50", dest, pickupKm = km), cfg)
            assertEquals("$dest: ${r.reason}", Decision.OUTSIDE_AREA, r.decision)
            assertTrue(r.reason, r.reason.contains("Emb. fora"))
        }
        // Em corrida tambem
        val inRide = evaluator.evaluate(offer("Rua Fora, 50", "Rua Pirangi, 120", pickupKm = 1.4), cfg, inActiveRide = true)
        assertEquals(inRide.reason, Decision.OUTSIDE_AREA, inRide.decision)
        // Acima do limite de embarque: continua recusando e mostra os dois motivos
        val tooFar = evaluator.evaluate(offer("Rua Fora, 50", "Rua Uranos, 100", pickupKm = 2.3), cfg)
        assertEquals(tooFar.reason, Decision.OUTSIDE_AREA, tooFar.decision)
        assertTrue(tooFar.reason, tooFar.reason.contains("Emb. longe"))
    }

    @Test
    fun interZoneAndReturnAlwaysExposeTargetZoneIdForCardColor() = runBlocking {
        val evaluator = AreaEvaluator()
        val cfg = baseCfg(inter = true)

        val z1ToZ2 = evaluator.evaluate(offer("Rua Pirangi, 10", "Rua Uranos, 50", pickupKm = 1.0), cfg)
        assertEquals(Decision.INTER_ZONE, z1ToZ2.decision)
        assertEquals(zone2.id, z1ToZ2.dropoffZoneId)

        val z2ToZ3 = evaluator.evaluate(offer("Rua Uranos, 50", "Rua Quito, 200", pickupKm = 1.0), cfg)
        assertEquals(Decision.INTER_ZONE, z2ToZ3.decision)
        assertEquals(zone3.id, z2ToZ3.dropoffZoneId)

        // Com "Permitir entre zonas" LIGADO, Zona 2 -> Zona 1 tambem passa por INTER_ZONE (com dropoffZoneId = Zona 1)
        // para respeitar as zonas selecionadas no aceite automatico (desligado = nenhuma aceita sozinha).
        val z2ToZ1InterOn = evaluator.evaluate(offer("Rua Uranos, 50", "Rua Pirangi, 10", pickupKm = 1.0), cfg, driverPoint = null)
        assertEquals(Decision.INTER_ZONE, z2ToZ1InterOn.decision)
        assertEquals(zone1.id, z2ToZ1InterOn.dropoffZoneId)

        // Com "Permitir entre zonas" DESLIGADO, voltar para a Zona 1 (estando fora dela) continua INSIDE_AREA
        val z2ToZ1InterOff = evaluator.evaluate(offer("Rua Uranos, 50", "Rua Pirangi, 10", pickupKm = 1.0), baseCfg(inter = false), driverPoint = null)
        assertEquals(Decision.INSIDE_AREA, z2ToZ1InterOff.decision)
        assertEquals(zone1.id, z2ToZ1InterOff.dropoffZoneId)
    }

    @Test
    fun requireBothFalseBranchAlsoDetectsOutAndBackWhenDriverIsInZone1() = runBlocking {
        val evaluator = AreaEvaluator()
        val inZone1 = zone1.centerLat to zone1.centerLng

        // C.2 (05/12/2026): zonas encostadas no mesmo bloco (zone1 + zone2 se sobrepoem) NAO travam "Ida e volta"
        val touchingCfg = baseCfg(requireBoth = false)
        val sameBlockReturn = evaluator.evaluate(
            offer("Rua Uranos, 50", "Rua Pirangi, 10", pickupKm = 1.0),
            touchingCfg,
            driverPoint = inZone1
        )
        assertEquals(sameBlockReturn.reason, Decision.INTER_ZONE, sameBlockReturn.decision)
        assertFalse("Zonas encostadas no mesmo bloco nao devem travar Ida e volta: ${sameBlockReturn.reason}", sameBlockReturn.reason.contains("Ida e volta"))

        // Zonas em blocos SEPARADOS (ex.: Rio x Caxias, > 25 m de distancia) CONTINUAM detectando "Ida e volta"!
        val farZone = zone2.copy(id = 20L, name = "CAXIAS", centerLat = -22.7800, centerLng = -43.3000)
        val farCfg = touchingCfg.copy(mapZones = listOf(zone1, farZone))
        val outAndBack = evaluator.evaluate(
            offer("Rua Uranos, 50", "Rua Pirangi, 10", pickupKm = 1.0),
            farCfg,
            driverPoint = inZone1
        )
        assertEquals(outAndBack.reason, Decision.INTER_ZONE, outAndBack.decision)
        assertEquals(farZone.id, outAndBack.dropoffZoneId)
        assertTrue(outAndBack.reason, outAndBack.reason.contains("Ida e volta"))
    }

    @Test
    fun adjacentZonesGpsEvidenceDoesNotMisassignZone2PickupToZone1() {
        // Duas zonas grandes vizinhas (raio 2 km cada, centros a ~2,2 km): uniao larga > 1 km na fronteira
        val z1 = zone1.copy(centerLat = -22.8400, centerLng = -43.2600, radiusMeters = 2000.0)
        val z2 = zone2.copy(centerLat = -22.8600, centerLng = -43.2600, radiusMeters = 2000.0)
        // Motorista na Zona 1, perto da divisa com a Zona 2 (~220m ao norte do ponto medio -22.8500)
        val driverNearBorder = DriverFix(lat = -22.8480, lng = -43.2600, accuracyMeters = 12.0, ageMs = 1000L)
        val evidence = LocationRules.driverPickupEvidence(driverNearBorder, 0.4, listOf(z1, z2), emptyList())
        assertNotNull(evidence)
        assertEquals(AreaVerdictKind.INSIDE, evidence!!.kind)
        // A evidencia pura de GPS aponta a zona onde o motorista esta (Zona 1)
        assertEquals(z1.id, evidence.zoneId)

        // Mas o embarque de verdade (Rua Uranos, 50) cai dentro da Zona 2 -> decide() precisa devolver Zona 2!
        val parts = AddressParser.parse("Rua Uranos, 50, Ramos")
        val fixInZone2 = GeoFix(lat = -22.8560, lng = -43.2600, precision = FixPrecision.NUMBER)
        val decided = LocationRules.decide(
            parts = parts,
            street = StreetEvidence(StreetKnowledge.TRUSTED, z2, "Rua Uranos"),
            fixes = listOf(fixInZone2),
            allowedZones = listOf(z1, z2),
            blockedZones = emptyList(),
            driverEvidence = evidence
        )
        assertEquals(AreaVerdictKind.INSIDE, decided.kind)
        assertEquals("Embarque na Zona 2 nao pode virar Zona 1", z2.id, decided.zoneId)
    }

    @Test
    fun negociaTrafficAdjustmentRaisesTargetOrRejectsWhenTooFar() {
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = true,
            minHourlyRate = 36.0,
            useNetHourlyRate = false,
            filterByPricePerKmEnabled = false,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 2.5,
            trafficCheckEnabled = true
        )
        // Passageiro oferece R$ 10,00; 99 diz 15 min (+2 espera = 17 min -> R$ 35,29/h -> precisa ~R$ 10,20)
        val negOffer = offer("Rua Pirangi, 10", "Rua Pirangi, 90", pickupKm = 1.0, dropoffKm = 3.0, price = 10.0, hourly = 10.0 / 17.0 * 60.0)
            .copy(isNegotiable = true)
        val initial = NegotiationAdvisor.advise(negOffer, cfg)!!
        assertFalse(initial.passesAtPassengerPrice)
        assertTrue(initial.withinReach)

        // Transito moderado (21 min, conta 19 com a folga de 2 -> 21 min total): dentro de +50%, mas pede ~R$ 12,60 (nao R$ 10,20!)
        val modTraffic = TrafficCheck.judge(negOffer, trafficMinutes = 21.0, config = cfg, pickupKm = 1.1, rideKm = 3.0)
        val modAdvice = NegotiationAdvisor.advise(modTraffic.offerNow, cfg)!!
        assertTrue(modAdvice.withinReach)
        assertTrue("Valor com transito (${modAdvice.typedValue}) deve subir acima do inicial (${initial.typedValue})", modAdvice.typedValue > initial.typedValue + 2.0)

        // Transito pesado (35 min -> 37 min total): precisaria R$ 22,20 (+122% > +50%) -> fora de alcance!
        val heavyTraffic = TrafficCheck.judge(negOffer, trafficMinutes = 35.0, config = cfg, pickupKm = 1.1, rideKm = 3.0)
        val heavyAdvice = NegotiationAdvisor.advise(heavyTraffic.offerNow, cfg)!!
        assertFalse(heavyAdvice.withinReach)
    }

    @Test
    fun newStickyCardTitlesAreFilteredByOwnOverlayMarkers() {
        val samples = listOf(
            "Retorno p/ Zona 2",
            "Entre zonas → Zona 3",
            "Ida e volta (Zona 2)",
            "ROTA REAL PIOR · VOCÊ DECIDE",
            "Trânsito pesado agora",
            "PAUSADO · SÓ LEITURA",
            "DUPLO ACEITE BLOQUEADO",
            "Conflito (UBER)",
            "Local incerto — confira",
            "Busca real 3,6 km (a 99 dizia 1,2): passarela ou volta",
            "Zona ok: recusei só pela rota real"
        )
        samples.forEach { text ->
            val norm = TextNormalizer.normalize(text)
            assertTrue("Marcador faltando para '$text'", RideOfferParser.COMMON_OWN_OVERLAY_MARKERS.any { norm.contains(it) })
        }
    }

    @Test
    fun leavingDriverZoneToWholeOtherZoneIsInterZoneAndRespectsSelectedZones() = runBlocking {
        val evaluator = AreaEvaluator()
        val inZone1 = zone1.centerLat to zone1.centerLng
        val inZone3 = zone3.centerLat to zone3.centerLng

        // Bug real 20/11 10:40: motorista na Zona 1, embarque e destino ambos na Zona 3 -> NAO e INSIDE_AREA!
        val z3Ride = offer("Rua Quito, 200", "Rua Quito, 250", pickupKm = 1.9)
        val withInterOn = evaluator.evaluate(z3Ride, baseCfg(inter = true), driverPoint = inZone1)
        assertEquals(withInterOn.reason, Decision.INTER_ZONE, withInterOn.decision)
        assertEquals(zone3.id, withInterOn.dropoffZoneId)

        // Com "Permitir corridas entre zonas" desligado -> recusa
        val withInterOff = evaluator.evaluate(z3Ride, baseCfg(inter = false), driverPoint = inZone1)
        assertEquals(withInterOff.reason, Decision.OUTSIDE_AREA, withInterOff.decision)

        // Ja estando dentro da propria Zona 3 -> corrida dentro da mesma zona continua INSIDE_AREA
        val alreadyInZ3 = evaluator.evaluate(z3Ride, baseCfg(inter = true), driverPoint = inZone3)
        assertEquals(alreadyInZ3.reason, Decision.INSIDE_AREA, alreadyInZ3.decision)
        assertEquals(zone3.id, alreadyInZ3.dropoffZoneId)

        // Regra de selecao por zona no aceite automatico entre zonas
        val cfgDisabled = baseCfg(inter = true).copy(
            autoAcceptInterZone = false,
            autoAcceptInterZoneIds = setOf(zone1.id, zone2.id, zone3.id)
        )
        assertFalse(cfgDisabled.canAutoAcceptInterZone(zone1.id))
        assertFalse(cfgDisabled.canAutoAcceptInterZone(zone2.id))
        assertFalse(cfgDisabled.canAutoAcceptInterZone(zone3.id))

        val cfgSelected = baseCfg(inter = true).copy(
            autoAcceptInterZone = true,
            autoAcceptInterZoneIds = setOf(zone1.id, zone2.id)
        )
        assertTrue(cfgSelected.canAutoAcceptInterZone(zone1.id))
        assertTrue(cfgSelected.canAutoAcceptInterZone(zone2.id))
        assertFalse(cfgSelected.canAutoAcceptInterZone(zone3.id))
        assertFalse(cfgSelected.canAutoAcceptInterZone(null))
    }

    @Test
    fun uberParserNeverMatchesNineNinePaymentOrReceiptScreens() {
        val cfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true)

        // Log real 20/11 08:58:26: tela "Cobrar do passageiro" + "Confirmar pagamento" da 99
        val cobrarLines = listOf(
            "Ajuda",
            "Cobrar do passageiro",
            "R$3,40",
            "Seus ganhos",
            "R$7,50",
            "Detalhes da tarifa",
            "axa99 semanal de 0% garantida",
            "yolvido após o pagamento (próxima seg)",
            "Receba em dinheiro ou Pix",
            "Confirmar pagamento do passageiro?",
            "R$ 3,40",
            "Confirmar"
        )
        val resCobrar = AppCaptureRouter.parseOrderedLines(
            orderedLines = cobrarLines.map { it to null },
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            config = cfg,
            preferredAppSource = "99"
        )
        assertFalse("Cobrar da 99 nunca pode virar oferta Uber", resCobrar?.isRideOffer == true)

        // Log real 20/11 09:12:15 / 10:17:21: tela "Pagamento recebido!" da 99
        val recebidoLines = listOf(
            "Uber",
            "ON",
            "R 1corrida 99",
            "R$2,72",
            "Pagamento recebido!",
            "Confirmar",
            "Verificar pagamento >"
        )
        val resRecebido = AppCaptureRouter.parseOrderedLines(
            orderedLines = recebidoLines.map { it to null },
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            config = cfg,
            preferredAppSource = "99"
        )
        assertFalse("Pagamento recebido da 99 nunca pode virar oferta Uber", resRecebido?.isRideOffer == true)
    }

    @Test
    fun nineNineParserReadsTwoLetterLegIconPrefixHa2Min() {
        assertEquals("2 min (1 km)", RideOfferParser.stripLegIconNoise("HA2 min (1 km)"))

        // Log real 20/11 09:00:29
        val lines = listOf(
            "Moto",
            "R$7,10 1,4x",
            "R$1,88/km",
            "0% de Taxa99 semanal",
            "Passageiro novo",
            "CPF verif.",
            "HA2 min (1 km)",
            "Caçula, Rua Cardoso de Morais, 201 - Bonsucesso",
            "4 min (2,7 km)",
            "Rua Darke de Mattos, Rio de Janeiro",
            "Aceitar"
        )
        val parsed = RideOfferParser.parseFromOrderedLines(
            sortedLines = lines.map { it to null },
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            rejectHints = emptyList()
        )
        assertTrue(parsed.isRideOffer)
        assertEquals(7.10, parsed.ridePrice!!, 0.01)
        assertEquals(1.0, parsed.pickupDistanceKm!!, 0.05)
        assertEquals(2.7, parsed.dropoffDistanceKm!!, 0.05)
    }

    @Test
    fun addressParserHandlesComplementsHyphenNumbersRepeatedStreetsAndSrqOcrTypo() {
        val a1 = AddressParser.parse("Saara Produtos Naturais Bonsucesso, Avenida Teixeira de Castro, 42 - Loja B")
        assertEquals("42", a1.number)
        assertNull("Loja B nao pode virar bairro", a1.bairro)

        val a2 = AddressParser.parse("Rio Bel Cosméticos Marcapam, Avenida Teixeira de Castro, 10 - Loja A")
        assertEquals("10", a2.number)
        assertNull("Loja A nao pode virar bairro", a2.bairro)

        val a3 = AddressParser.parse("Tremendão Bonsucesso, Avenida Teixeira de Castro, 83- Bonsucesso")
        assertEquals("83", a3.number)
        assertEquals("bonsucesso", a3.bairro)

        val a4 = AddressParser.parse("Rua Leopoldo Bulhões, 540- N°1")
        assertEquals("540", a4.number)
        assertNull("N°1 nao pode virar bairro", a4.bairro)

        val a5 = AddressParser.parse("Rua Eng. Edmundo Régis Bitencourt, 327, Rua Eng. Edmundo Régis Bitencourt")
        assertEquals("327", a5.number)
        assertNull("Rua repetida nao pode virar bairro", a5.bairro)

        val a6 = AddressParser.parse("Rua Teixeira Ribeiro, 159 Rua Teixeira Ribeiro,")
        assertEquals("159", a6.number)
        assertNull(a6.bairro)

        // Bug real 20/11 10:23:05: OCR trocou Srg. por Srq.
        val a7 = AddressParser.parse("Rua Srq. Paulo de Araújo, 112, Ramos")
        assertEquals(StreetKey("rua", "sargento paulo araujo"), a7.street)
        assertEquals("112", a7.number)
        assertEquals("ramos", a7.bairro)

        // Rua de divisa COM numero nao achado no mapa nao deve dizer "sem nº"
        val verdict = LocationRules.decide(
            parts = a1,
            street = StreetEvidence(StreetKnowledge.TOUCHES, zone1, "Avenida Teixeira de Castro"),
            fixes = emptyList(),
            allowedZones = listOf(zone1),
            blockedZones = emptyList(),
            driverEvidence = null
        )
        assertEquals(AreaVerdictKind.UNCERTAIN, verdict.kind)
        assertTrue(verdict.reason, verdict.reason.contains("nº 42"))
        assertFalse(verdict.reason, verdict.reason.contains("sem nº"))
    }

    @Test
    fun trafficCheckRejectedSummaryDoesNotRoundUpToMinHourly() {
        // Log real 20/11 09:54:23: R$ 7,30 com 12,8 min reais (+2 min espera = 14,8 min -> R$ 29,59/h bruto < R$ 30/h)
        val cfg = baseCfg().copy(
            minHourlyRate = 30.0,
            filterByHourlyRateEnabled = true,
            useNetHourlyRate = false,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.30
        )
        val o = offer("Rua Pirangi, 10", "Rua Pirangi, 200", pickupKm = 0.8, price = 7.30).copy(
            dropoffDistanceKm = 4.7,
            totalDistanceKm = 5.5,
            pricePerKm = 1.33,
            hourlyRate = 33.7
        )
        // mapa 14,8 min -> conta 12,8 (folga de 2 min sobre a 99, 21/11)
        val v = TrafficCheck.judge(o, trafficMinutes = 14.8, config = cfg, pickupKm = 0.8, rideKm = 4.7)
        assertFalse(v.passes)
        val sum = v.summary()
        assertTrue("Resumo deveria mostrar centavos (< 30) em vez de arredondar para 30: $sum", sum.contains("29,59"))
        assertFalse("Nao pode mostrar R$ 30/h quando falhou no minimo 30: $sum", sum.contains("R$ 30/h"))
    }

    @Test
    fun trafficCheckRejectedSummaryWithNetHourlyRateShowsExactNetTruncated() {
        // Com useNetHourlyRate=true (padrao), desconta gasolina da moto (5,5 km / 47 km/L * R$ 6,29 -> R$ 26,61/h liq.)
        val cfg = baseCfg().copy(
            minHourlyRate = 30.0,
            filterByHourlyRateEnabled = true,
            useNetHourlyRate = true,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.30
        )
        val o = offer("Rua Pirangi, 10", "Rua Pirangi, 200", pickupKm = 0.8, price = 7.30).copy(
            dropoffDistanceKm = 4.7,
            totalDistanceKm = 5.5,
            pricePerKm = 1.33,
            hourlyRate = 33.7
        )
        val v = TrafficCheck.judge(o, trafficMinutes = 14.8, config = cfg, pickupKm = 0.8, rideKm = 4.7)
        assertFalse(v.passes)
        val sum = v.summary()
        assertTrue("Resumo liquido deveria mostrar R$ 26,61/h líq.: $sum", sum.contains("R$ 26,61/h líq."))
        assertFalse("Nao pode arredondar para R$ 30/h: $sum", sum.contains("R$ 30/h"))
    }

    @Test
    fun rideLedgerCapturesQueuedManualAcceptAfterPreviousRideFinishes() {
        val rows = LinkedHashMap<Long, EarningsStore.Entry>()
        var nextId = 1L
        val fakeStore = object : LedgerStore {
            override fun insert(e: EarningsStore.Entry): Long { val id = nextId++; rows[id] = e.copy(id = id); return id }
            override fun setStatus(id: Long, status: String): Boolean { rows[id] = rows.getValue(id).copy(status = status); return true }
            override fun setMinutes(id: Long, minutes: Double): Boolean { rows[id] = rows.getValue(id).copy(minutes = minutes); return true }
            override fun addOnline(ts: Long, seconds: Long) {}
            override fun countOffer(ts: Long) {}
            override fun countRejected(ts: Long, reasonKeys: List<String>) {}
            override fun countAccepted(ts: Long) {}
            override fun openRidesSince(fromTs: Long) = rows.values.filter { it.status == EarningsStore.STATUS_OPEN }
        }
        val logs = mutableListOf<String>()
        val tracker = RideLedgerTracker(fakeStore) { logs += it }
        val t0 = 1_700_000_000_000L

        // Corrida #1 em andamento
        val r1 = offer("Rua A, 10", "Av Nova York, 56", pickupKm = 1.0, price = 5.80).copy(fingerprint = "r1")
        tracker.onScreen(r1, t0)
        tracker.onOfferEvaluated(r1, "INSIDE_AREA", 0.3, t0)
        tracker.onAccepted(r1, t0 + 1_000L)
        val inRide1 = r1.copy(isRideOffer = false, isInActiveRide = true, allTexts = listOf("Finalizar corrida"))
        tracker.onScreen(inRide1, t0 + 10_000L)

        // Durante a corrida #1, toca oferta #2 (INTER_ZONE) e o motorista aceita no dedo -> entra na fila da 99
        val r2 = offer("Rua João Torquato, 211", "Rua Joaquim Gomes, 270", pickupKm = 1.2, price = 6.10).copy(fingerprint = "r2")
        tracker.onScreen(r2, t0 + 60_000L)
        tracker.onOfferEvaluated(r2, "INTER_ZONE", 0.3, t0 + 60_000L)
        tracker.onScreen(inRide1, t0 + 70_000L)

        // 3 min 20s depois, corrida #1 termina (AVALIACAO) e a #2 comeca (EM_VIAGEM mostrando Rua Joao Torquato)
        val rating = r1.copy(isRideOffer = false, isRatingScreen = true, allTexts = listOf("Como foi sua corrida"))
        tracker.onScreen(rating, t0 + 250_000L)
        val inRide2 = r2.copy(
            isRideOffer = false,
            isInActiveRide = true,
            allTexts = listOf("Rua João Torquato, 211", "Cheguei")
        )
        tracker.onScreen(inRide2, t0 + 260_000L)

        assertEquals("Corrida #2 aceita manualmente na fila deve ser registrada", 2, rows.size)
        assertEquals(6.10, rows[2L]!!.amount, 0.01)
        assertTrue(logs.none { it.contains("sem oferta lida nos últimos 2 min") })
    }

    @Test
    fun whatsappScreenshotWith99RadarBannerIsNotActiveRide() {
        val lines = listOf(
            "Henrique",
            "14 corrida(s) nas opções de corridas",
            "Toque para selecionar uma",
            "A Em viagem (UBER) 99",
            "DUPLO ACEITE BLOQUEADc",
            "Rua do Couto 29 Penha",
            "Mensagem"
        )
        val parsed = RideOfferParser.parseFromOrderedLines(
            sortedLines = lines.map { it to null },
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            rejectHints = emptyList()
        )
        assertFalse("Banner de radar + print no WhatsApp nao e EM_VIAGEM", parsed.isInActiveRide)
        assertFalse(parsed.isRideOffer)
    }
}
