package com.ligeirinho.filtrocorridas

import android.content.SharedPreferences
import android.graphics.Rect
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.account.AccountState
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.LearnedPlaces
import com.ligeirinho.filtrocorridas.engine.OfferCycleGuard
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.push.PushRegistrar
import com.ligeirinho.filtrocorridas.ui.Changelog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Suite de regressao v3.51 (73) cobrindo todos os itens A1, A2, A3, A5, A6, B1, B2, B3, B4
 * e casos reais do turno 10/12/2026 (#285, #281, 16:49, #266, 17:22:19, 18:54:34, 15:50:52).
 */
class V351AuditFixesTest {

    private fun boxAtPct(yPct: Int, screenH: Int = 2400): Rect = Rect().apply {
        left = 40
        top = (screenH * yPct / 100f).toInt()
        right = 1000
        bottom = top + 44
    }

    private fun makeOffer(
        pickup: String = "Casa de Festas Mundo Feliz, Olaria",
        dropoff: String = "Rua Carlina, 30, Olaria",
        price: Double = 5.90,
        pickupKm: Double? = 0.55,
        dropoffKm: Double? = 1.30,
        totalKm: Double? = if (pickupKm != null && dropoffKm != null) pickupKm + dropoffKm else null,
        hourly: Double? = 44.25,
        cardPricePerKm: Double? = null,
        fp: String = "fp-v351"
    ): ParsedRideOffer {
        val effPerKm = if (totalKm != null && totalKm > 0.0) price / totalKm else null
        return ParsedRideOffer(
            isRideOffer = true,
            isContinuePrompt = false,
            isRatingScreen = false,
            ratingPassengerName = null,
            isInActiveRide = false,
            hasRiskAreaBadge = false,
            allTexts = emptyList(),
            pickupAddress = pickup,
            dropoffAddress = dropoff,
            ridePrice = price,
            pickupDistanceKm = pickupKm,
            dropoffDistanceKm = dropoffKm,
            totalDistanceKm = totalKm,
            pricePerKm = effPerKm,
            hourlyRate = hourly,
            passengerRating = 4.92,
            isNewPassenger = false,
            addressCandidates = listOf(dropoff, pickup),
            rejectNode = null,
            rejectTapPoint = null,
            secondaryRejectTapPoint = null,
            rejectTapTargets = emptyList(),
            hasNaoAfetaTaPill = false,
            acceptNode = null,
            acceptTapPoint = null,
            continueNode = null,
            continueTapPoint = null,
            fingerprint = fp,
            cardPricePerKm = cardPricePerKm
        )
    }

    private fun motoConfig(
        zones: List<MapZone> = emptyList()
    ): FilterConfig = FilterConfig(
        zonesEnabled = true,
        trafficCheckEnabled = true,
        trafficTimeCheckEnabled = false, // Moto: tempoTransito=OFF
        trafficMinTotalKm = 0.0,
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
        mapZones = zones
    )

    private val allowedZone = MapZone(
        id = 1L,
        name = "OLÁRIA",
        mode = ZoneMode.ALLOWED,
        shape = ZoneShape.POLYGON,
        points = listOf(
            -22.835 to -43.280,
            -22.835 to -43.245,
            -22.865 to -43.245,
            -22.865 to -43.280
        )
    )

    private val blockedZone = MapZone(
        id = 2L,
        name = "MORRO PROIBIDO",
        mode = ZoneMode.BLOCKED,
        shape = ZoneShape.POLYGON,
        points = listOf(
            -22.845 to -43.268,
            -22.845 to -43.258,
            -22.852 to -43.258,
            -22.852 to -43.268
        )
    )

    // ------------------------------------------------------------------ A1: Passarela na viagem + fallback total + travas #64

    @Test
    fun a1_case285_1910_rideLegDetourBlocksAndUsesRightTitleAndNegociaBlock() {
        // Caso real #285 (19:10): R$ 5,90, 0,55 + 1,30 = 1,85 km, real = 3,4 km (ex.: 0,80 + 2,60 km)
        val offer285 = makeOffer(
            pickup = "Casa de Festas Mundo Feliz, Olaria",
            dropoff = "Rua Carlina, 30, Olaria",
            price = 5.90,
            pickupKm = 0.55,
            dropoffKm = 1.30,
            hourly = 44.25
        )
        val cfg = motoConfig()
        val v = TrafficCheck.judge(
            offer = offer285,
            trafficMinutes = 14.0,
            config = cfg,
            pickupKm = 0.80,
            rideKm = 2.60,
            pickupStraightKm = 0.33,
            dropoffStraightKm = 0.64,
            pickupApprox = false,
            dropoffApprox = false
        )
        assertFalse("Desvio de passarela na viagem deve reprovar #285: ${v.summary()}", v.passes)
        assertFalse(v.anyPinDoubtful)
        assertNull("Modo Moto (tempoTransito=OFF) NAO pode recalcular hourlyNow", v.hourlyNow)
        assertTrue("Esperava problema 'Viagem real', veio: ${v.problems}", v.problems.any { it.startsWith("Viagem real") })
        assertEquals("Trajeto real pior que o da 99", TrafficCheck.rejectedCardTitle(v.problems))
        assertTrue("Negocia deve bloquear rota com 'Viagem real'", TrafficCheck.isHardRouteBlock(v.problems))
    }

    @Test
    fun a1_case285_splitDetourFallbackCatchesCombinedDetour() {
        // #285 com desvio dividido: busca 1,15 (+0,60 <= 0,70) e viagem 1,95 (+0,65 <= 0,70), mas total 3,10 vs 1,85 (1,68x, +1,25 km >= 1,00)
        val offer285 = makeOffer(price = 5.90, pickupKm = 0.55, dropoffKm = 1.30, hourly = 44.25)
        val v = TrafficCheck.judge(
            offer = offer285,
            trafficMinutes = 12.0,
            config = motoConfig(),
            pickupKm = 1.15,
            rideKm = 1.95,
            pickupStraightKm = 0.33,
            dropoffStraightKm = 0.64,
            pickupApprox = false,
            dropoffApprox = false
        )
        assertFalse("Fallback total dividido deve reprovar #285: ${v.summary()}", v.passes)
        assertFalse(v.anyPinDoubtful)
        assertTrue("Esperava problema 'Rota real', veio: ${v.problems}", v.problems.any { it.startsWith("Rota real") })
        assertEquals("Trajeto real pior que o da 99", TrafficCheck.rejectedCardTitle(v.problems))
        assertTrue("Negocia deve bloquear rota com 'Rota real'", TrafficCheck.isHardRouteBlock(v.problems))
    }

    @Test
    fun a1_case281_1829_goodMotoRidePassesWithoutProportionalHourlyPenalty() {
        // Caso real #281 (18:29): R$ 9,70, 1,60 + 3,80 = 5,40 km -> AWS 6,7 km (+1,30 km, 1,24x, R$ 1,45/km)
        // Na vida real rendeu R$ 40,5/h liq. — DEVE PASSAR na Moto (NAO recalcular R$/h proporcionalmente!)
        val offer281 = makeOffer(
            pickup = "Rua do Couto, 331, Penha",
            dropoff = "Rua Euclídes Faria, 211, Ramos",
            price = 9.70,
            pickupKm = 1.60,
            dropoffKm = 3.80,
            hourly = 41.57
        )
        val v = TrafficCheck.judge(
            offer = offer281,
            trafficMinutes = 20.0,
            config = motoConfig(),
            pickupKm = 1.90,
            rideKm = 4.80,
            pickupStraightKm = 1.1,
            dropoffStraightKm = 2.6
        )
        assertTrue("#281 concluida boa (1,24x) deve continuar passando na Moto: ${v.summary()}", v.passes)
        assertFalse(v.anyPinDoubtful)
        assertNull(v.hourlyNow)
    }

    @Test
    fun a1_case1649_socialRamosClubeFailsOnBothRideDetourAndPerKm() {
        // Caso real 16:49: R$ 5,50, 0,64 + 2,00 = 2,64 km -> AWS 4,6 km (R$ 1,20/km < 1,30 e viagem 3,96 vs 2,00)
        val offer1649 = makeOffer(
            pickup = "Rua João Romariz, 107, Ramos",
            dropoff = "Social Ramos Clube, R. Aureliano Lessa, 97",
            price = 5.50,
            pickupKm = 0.64,
            dropoffKm = 2.00,
            hourly = 41.25
        )
        val v = TrafficCheck.judge(
            offer = offer1649,
            trafficMinutes = 14.0,
            config = motoConfig(),
            pickupKm = 0.64,
            rideKm = 3.96,
            pickupStraightKm = 0.51,
            dropoffStraightKm = 0.53
        )
        assertFalse("16:49 deve reprovar: ${v.summary()}", v.passes)
        assertTrue(v.problems.any { it.startsWith("Viagem real") })
    }

    @Test
    fun a1_activeRideChecksRideDetourButSkipsSplitTotalFallback() {
        // Em corrida ativa (skipPickupPinCheck=true): perna da viagem (emb->dest) ainda pega passarela; fallback total nao roda
        val offer = makeOffer(price = 5.90, pickupKm = 0.55, dropoffKm = 1.30)
        val rideDetour = TrafficCheck.judge(
            offer = offer, trafficMinutes = 10.0, config = motoConfig(),
            pickupKm = 0.60, rideKm = 2.60, dropoffStraightKm = 0.64, skipPickupPinCheck = true
        )
        assertFalse("Em corrida ativa, passarela na viagem (emb->dest) deve barrar", rideDetour.passes)
        assertTrue(rideDetour.problems.any { it.startsWith("Viagem real") })

        val splitInRide = TrafficCheck.judge(
            offer = offer, trafficMinutes = 10.0, config = motoConfig(),
            pickupKm = 1.15, rideKm = 1.95, dropoffStraightKm = 0.64, skipPickupPinCheck = true
        )
        assertTrue("Em corrida ativa, fallback total dividido nao deve disparar: ${splitInRide.summary()}", splitInRide.passes)
    }

    @Test
    fun a1_case309_1019_detour700mAnd150xCatchesRideAndPopulatesNetHourly() {
        // Caso real #309 (10:19 -> 10:20): R$ 6,60, 0,41 + 2,80 = 3,21 km -> AWS 4,8 km (viagem 4,4 vs 2,8 = 1,57x, +1,6 km)
        val offer309 = makeOffer(
            pickup = "Lojas Pierre Bonsucesso, Rua Cardoso de Morais, 150 - Bonsucesso",
            dropoff = "Rua Maj. Rêgo, 70, Olaria",
            price = 6.60,
            pickupKm = 0.41,
            dropoffKm = 2.80,
            hourly = 39.60
        )
        val v = TrafficCheck.judge(
            offer = offer309,
            trafficMinutes = 12.0,
            config = motoConfig(),
            pickupKm = 0.41,
            rideKm = 4.40,
            dropoffStraightKm = 1.7,
            skipPickupPinCheck = true
        )
        assertFalse("#309 (1,57x na viagem, +1,6 km) deve reprovar com regra 1,50x/+0,70km: ${v.summary()}", v.passes)
        assertTrue(v.problems.any { it.startsWith("Viagem real") })
        assertNotNull("Modo Moto com liquido ativo deve popular netHourlyNow para o card vermelho", v.netHourlyNow)
    }

    @Test
    fun a1_planCriticGuard_approxPinsNeverMaskProhibitedZoneOrBadPricePerKm() {
        // TRAVA OBRIGATORIA #64: dropoffApprox || pickupApprox com linha reta coerente NUNCA pode silenciar
        // Zona Proibida (routeZoneIssues) nem R$/km ruim (passesPriceRules)!
        val cfgWithBlocked = motoConfig(zones = listOf(allowedZone, blockedZone))
        val offer = makeOffer(price = 8.00, pickupKm = 0.60, dropoffKm = 1.30, hourly = 50.0)
        val pathCuttingBlocked = listOf(
            -22.842 to -43.263,
            -22.848 to -43.263, // dentro da zona proibida!
            -22.856 to -43.263
        )

        // 1) dropoffApprox=true + linha reta coerente + corta Zona Proibida -> DEVE REPROVAR por Zona Proibida!
        val vDropBlocked = TrafficCheck.judge(
            offer = offer, trafficMinutes = 10.0, config = cfgWithBlocked,
            pickupKm = 0.60, rideKm = 2.60,
            pickupStraightKm = 0.40, dropoffStraightKm = 0.90,
            ridePath = pathCuttingBlocked,
            pickupApprox = false, dropoffApprox = true
        )
        assertFalse("dropoffApprox com reta coerente NAO pode mascarar Zona Proibida!", vDropBlocked.passes)
        assertFalse("Nao deve virar doubtful quando Zona Proibida reprovou", vDropBlocked.dropoffPinDoubtful)
        assertTrue(vDropBlocked.problems.any { it.contains("MORRO PROIBIDO") || it.startsWith("Rota corta") })

        // 2) pickupApprox=true + linha reta coerente + corta Zona Proibida -> DEVE REPROVAR!
        val vPickBlocked = TrafficCheck.judge(
            offer = offer, trafficMinutes = 10.0, config = cfgWithBlocked,
            pickupKm = 0.60, rideKm = 2.60,
            pickupStraightKm = 0.40, dropoffStraightKm = 0.90,
            ridePath = pathCuttingBlocked,
            pickupApprox = true, dropoffApprox = false
        )
        assertFalse("pickupApprox com reta coerente NAO pode mascarar Zona Proibida!", vPickBlocked.passes)
        assertFalse(vPickBlocked.dropoffPinDoubtful)

        // 3) dropoffApprox=true + linha reta coerente + R$/km cai abaixo do minimo (5,00 / 4,60 = 1,09 < 1,30) -> DEVE REPROVAR!
        val cheapOffer = makeOffer(price = 5.00, pickupKm = 0.60, dropoffKm = 1.30, hourly = 40.0)
        val vBadPerKm = TrafficCheck.judge(
            offer = cheapOffer, trafficMinutes = 10.0, config = motoConfig(),
            pickupKm = 0.60, rideKm = 4.00,
            pickupStraightKm = 0.40, dropoffStraightKm = 0.90,
            pickupApprox = false, dropoffApprox = true
        )
        assertFalse("dropoffApprox com reta coerente NAO pode mascarar R$/km ruim!", vBadPerKm.passes)
        assertFalse(vBadPerKm.dropoffPinDoubtful)

        // 4) dropoffApprox=true + linha reta coerente + SEM outros problemas -> vira dropoffPinDoubtful no final!
        val vOnlyApproxDetour = TrafficCheck.judge(
            offer = offer, trafficMinutes = 10.0, config = motoConfig(),
            pickupKm = 0.60, rideKm = 2.60,
            pickupStraightKm = 0.40, dropoffStraightKm = 0.90,
            pickupApprox = false, dropoffApprox = true
        )
        assertTrue(vOnlyApproxDetour.passes)
        assertTrue("Sem outros problemas, desvio em destino aproximado vira doubtful no final", vOnlyApproxDetour.dropoffPinDoubtful)
        assertTrue(vOnlyApproxDetour.dropoffWasApprox)
        assertTrue(vOnlyApproxDetour.doubtfulLine().contains("Destino aproximado no mapa"))

        // 5) Pino exato fisicamente impossivel em linha reta -> dropoffPinDoubtful com mensagem de destino duvidoso (nao "so a rua")
        val vExactBadPin = TrafficCheck.judge(
            offer = offer, trafficMinutes = 10.0, config = motoConfig(),
            pickupKm = 0.60, rideKm = 2.80,
            pickupStraightKm = 0.40, dropoffStraightKm = 2.30,
            pickupApprox = false, dropoffApprox = false
        )
        assertTrue(vExactBadPin.dropoffPinDoubtful)
        assertFalse(vExactBadPin.dropoffWasApprox)
        assertTrue(vExactBadPin.doubtfulLine(), vExactBadPin.doubtfulLine().contains("Destino duvidoso no mapa: viagem real"))
    }

    @Test
    fun a1_retryThresholdsAlignedTo1KmAndFallbackSaidRide() {
        // Sem dropoffDistanceKm explicito (so total - pickup = 1,30 km) e desvio de +1,05 km (> 1,65x e >= 1,0 km)
        val offerFallback = makeOffer(
            pickup = "Estação BRT Olaria",
            dropoff = "Passarela 9, Av. Brasil",
            pickupKm = 0.55,
            dropoffKm = null,
            totalKm = 1.85
        )
        assertEquals(1.30, TrafficCheck.saidRideKm(offerFallback)!!, 0.001)
        val dummyVerdict = TrafficCheck.Verdict(
            trafficMinutes = 10.0, estimatedMinutes = 8.0, hourlyNow = null,
            passes = false, offerNow = offerFallback
        )
        assertTrue(TrafficCheck.shouldRetryDropoffPin(offerFallback, dummyVerdict, firstRideKm = 2.35))
        assertTrue(TrafficCheck.shouldRetryPickupBarrier(offerFallback, dummyVerdict, firstPickupKm = 0.60, firstRideKm = 2.35, skipPickupPinCheck = false))
        assertTrue(
            TrafficCheck.isBetterPickupRetry(
                cardPickupKm = 0.55, cardRideKm = 1.30,
                curPickupKm = 0.60, curRideKm = 2.35,
                altPickupKm = 0.65, altRideKm = 1.35,
                skipPickupPinCheck = false
            )
        )
    }

    // ------------------------------------------------------------------ A2: Card cinza no modo manual (#266 16:23)

    @Test
    fun a2_manualCheckingCardPolicyAndNoResponseRestoration() {
        val motoCfg = motoConfig()
        val timeOnlyCfg = motoCfg.copy(trafficCheckEnabled = false, trafficTimeCheckEnabled = true)

        // Modo manual Entre Zonas / Retorno sem cache quente -> DEVE nascer cinza!
        assertTrue(TrafficCheck.shouldShowCheckingCard(willCheckSync = false, willCheckAsync = true, hasWarmVerdict = false))
        // Com cache quente -> NAO mostra cinza (usa veredito quente imediato)
        assertFalse(TrafficCheck.shouldShowCheckingCard(willCheckSync = false, willCheckAsync = true, hasWarmVerdict = true))
        // Auto-aceite com check sincrono -> nasce cinza
        assertTrue(TrafficCheck.shouldShowCheckingCard(willCheckSync = true, willCheckAsync = false, hasWarmVerdict = false))

        assertEquals("CONFERINDO TRAJETO REAL", TrafficCheck.checkingCardStatus(motoCfg))
        assertEquals(
            "🚦 Trajeto real sem resposta: confira no mapa",
            TrafficCheck.manualNoResponseNote(quotaExceeded = false, config = motoCfg)
        )
        assertTrue(TrafficCheck.manualNoResponseNote(quotaExceeded = true, config = motoCfg).contains("Limite diário"))
        assertEquals(
            "🚦 Trânsito sem resposta: confira no mapa",
            TrafficCheck.manualNoResponseNote(quotaExceeded = false, config = timeOnlyCfg)
        )

        // OfferCycleGuard: nasce com routeCheckInFlight=true (card cinza), quando v==null restaura card colorido
        val guard = OfferCycleGuard()
        val offer266 = makeOffer(
            pickup = "Av. Teixeira de Castro, 54",
            dropoff = "Rua Roberto Silva, 269",
            price = 5.00,
            pickupKm = 0.62,
            dropoffKm = 1.70
        )
        val grayCard = RideCardModel(
            decision = Decision.INTER_ZONE,
            appSource = "99",
            title = "Corrida entre zonas",
            statusLabel = "CONFERINDO TRAJETO REAL",
            checklist = "🚦 Conferindo trajeto real…",
            zoneColorHex = "#37474F"
        )
        val restoredCard = grayCard.copy(
            statusLabel = "VOCÊ DECIDE",
            checklist = "🚦 Trajeto real sem resposta: confira no mapa\n✔ R$2,15/km",
            zoneColorHex = "#271252"
        )
        guard.lockActive(
            parsed = offer266,
            configKey = "cfg-1",
            wantsAutoReject = false,
            rejectReason = null,
            routeCheckInFlight = true,
            finalizedCard = grayCard,
            finalizedDecision = Decision.INTER_ZONE,
            nowMs = 1_000L
        )
        assertTrue(guard.isActiveOffer(offer266))
        guard.finishRouteCheckWithoutCache(offer266, restoredCard)
        val replay = guard.inspect(offer266, configKey = "cfg-1", driverPoint = null, nowMs = 2_000L)
        assertTrue("Esperava LockedOnScreen apos restaurar card manual", replay is OfferCycleGuard.CheckResult.LockedOnScreen)
        val lockedCard = (replay as OfferCycleGuard.CheckResult.LockedOnScreen).lock.finalizedCard
        assertEquals("VOCÊ DECIDE", lockedCard?.statusLabel)
        assertTrue(lockedCard?.checklist.orEmpty().contains("Trajeto real sem resposta: confira no mapa"))
    }

    // ------------------------------------------------------------------ A3: Nao gastar AWS quando [OCR-PRECO] divergir (17:22:19)

    @Test
    fun a3_case172219_divergentPricePerKmBlocksTrafficAndRemoteGeocoder() = runBlocking {
        // Caso real 17:22:19: WhatsApp vazou "R$ 146,80" para corrida de 3,46 km (card dizia R$ 1,46/km -> calc R$ 42,43/km)
        val badOffer = makeOffer(
            pickup = "Avenida Brasil, 6505, Bonsucesso",
            dropoff = "Passarela 9, Ramos",
            price = 146.80,
            pickupKm = 0.86,
            dropoffKm = 2.60,
            hourly = 400.0,
            cardPricePerKm = 1.46
        )
        val goodOffer = makeOffer(
            pickup = "Avenida Brasil, 6505, Bonsucesso",
            dropoff = "Passarela 9, Ramos",
            price = 5.10,
            pickupKm = 0.86,
            dropoffKm = 2.60,
            hourly = 21.33,
            cardPricePerKm = 1.46
        )

        assertTrue(TrafficCheck.hasDivergentPricePerKm(badOffer))
        assertFalse(TrafficCheck.hasDivergentPricePerKm(goodOffer))

        val cfg = motoConfig(zones = listOf(allowedZone))
        // Mesmo em Av. Brasil + Passarela 9, shouldCheck DEVE retornar false quando [OCR-PRECO] divergir!
        assertFalse("Nao deve chamar AWS Routes quando R$/km divergir > 15%", TrafficCheck.shouldCheck(badOffer, cfg))
        assertTrue("Com preco real coerente, shouldCheck volta a rodar", TrafficCheck.shouldCheck(goodOffer, cfg))

        // AreaEvaluator NAO pode chamar remoteGeocoder quando pricePerKmDivergent == true
        // (controle positivo: ruas de divisa em touchingStreets chamam remoteGeocoder quando o preco e coerente!)
        var remoteCalls = 0
        val idx = ZoneStreetIndex(
            allowedZone.id,
            GeoMath.indexKeyFor(allowedZone, listOf(allowedZone)),
            true,
            internalStreets = emptyList(),
            touchingStreets = listOf("Rua Desconhecida Alfa", "Rua Desconhecida Beta"),
            builtAtMs = 1L
        )
        val evalCfg = cfg.copy(
            minHourlyRate = 10.0,
            streetIndex = mapOf(allowedZone.id to idx)
        )
        val evaluator = AreaEvaluator(null).apply {
            remoteGeocoder = { _, _, _ ->
                remoteCalls++
                emptyList()
            }
        }
        val evalOffer = makeOffer(
            pickup = "Rua Desconhecida Alfa, 10, Olaria",
            dropoff = "Rua Desconhecida Beta, 20, Ramos",
            price = 146.80,
            pickupKm = 0.86,
            dropoffKm = 2.60,
            hourly = 400.0,
            cardPricePerKm = 1.46
        )
        val res = evaluator.evaluate(evalOffer, evalCfg)
        assertEquals(res.reason, Decision.UNCERTAIN, res.decision)
        assertTrue(res.reason, res.reason.contains("Preço/km divergiu"))
        assertEquals("AreaEvaluator NAO deve queimar chamadas [MAPA-AWS] com preco corrompido", 0, remoteCalls)

        // Controle positivo: mesmo endereco de divisa com preco coerente (R$ 5,10) CHAMA remoteGeocoder!
        val coherentOffer = evalOffer.copy(
            ridePrice = 5.10,
            pricePerKm = 5.10 / 3.46,
            hourlyRate = 25.0
        )
        evaluator.evaluate(coherentOffer, evalCfg)
        assertTrue("Controle positivo: oferta coerente em rua de divisa deve consultar remoteGeocoder", remoteCalls > 0)
    }

    // ------------------------------------------------------------------ A5: Ruido de borda "-|" e guarda de POI cortado (15:50:52)

    @Test
    fun a5_case155052_stripsEdgeNoiseAndBlocksClippedPoiInLearnedPlaces() {
        // 1) RideOfferParser limpa "-|", "|", " -" no fim de enderecos sem quebrar "70/72"
        val parsed = RideOfferParser.parseFromOrderedLines(
            sortedLines = listOf(
                "Moto" to boxAtPct(45),
                "R$ 5,00" to boxAtPct(50),
                "2 min (510 m)" to boxAtPct(62),
                "Rua Uranos, 70/72 -|" to boxAtPct(66),
                "5 min (1,8 km)" to boxAtPct(74),
                "Ministério Noah - Ramos, Travessa Sargento" to boxAtPct(79),
                "Ferreira -|" to boxAtPct(82),
                "Aceitar" to boxAtPct(90)
            ),
            bitmap = null,
            screenWidth = 1080,
            screenHeight = 2400,
            rejectHints = emptyList()
        )
        assertEquals("Rua Uranos, 70/72", parsed.pickupAddress)
        assertEquals("Ministério Noah - Ramos, Travessa Sargento Ferreira", parsed.dropoffAddress)

        // 2) LearnedPlaces.create bloqueia POI com 1a letra cortada ("inistério Noah", "upermarket Bonsucesso")
        assertNull(
            "POI com 1a letra cortada nao deve ser gravado no Mapa Aprendido",
            LearnedPlaces.create("inistério Noah - Ramos, Travessa Sargento Ferreira -|", -22.845, -43.265)
        )
        assertNull(
            LearnedPlaces.create("upermarket Bonsucesso, Av. Teixeira de Castro", -22.860, -43.250)
        )

        // 3) Preserva POIs legitimos: normal, camelCase (iFood), siglas (sms/ubs/brt), tudo-minusculo e endereco com numero!
        val okMinisterio = LearnedPlaces.create("Ministério Noah - Ramos, Travessa Sargento Ferreira -|", -22.845, -43.265)
        assertNotNull(okMinisterio)
        assertFalse("Label nao deve manter '-|'", okMinisterio!!.label.endsWith("-|"))

        assertNotNull("iFood deve ser preservado", LearnedPlaces.create("iFood Hub Bonsucesso, Av. Teixeira de Castro", -22.860, -43.250))
        assertNotNull("sms deve ser preservado", LearnedPlaces.create("sms Ramos, Rua Uranos", -22.848, -43.257))
        assertNotNull("ubs deve ser preservado", LearnedPlaces.create("ubs Olaria, Rua Paranapanema", -22.843, -43.264))
        assertNotNull("brt deve ser preservado", LearnedPlaces.create("brt Olaria, Rua Ibiapina", -22.844, -43.266))
        assertNotNull("POI tudo-minusculo deve ser preservado", LearnedPlaces.create("bar do zé, Rua Uranos", -22.848, -43.257))
        assertNotNull("POI tudo-minusculo 4+ letras deve ser preservado", LearnedPlaces.create("padaria do zé, Rua Uranos", -22.848, -43.257))
        assertNotNull(
            "Endereco com numero de porta (chave st|) nao depende de poiKey e deve salvar",
            LearnedPlaces.create("inistério Noah, Travessa Sargento Ferreira, 30", -22.845, -43.265)
        )

        // 4) findMatch continua encontrando mesmo com consulta em minusculas (guarda e so em create!)
        val match = LearnedPlaces.findMatch("ministerio noah - ramos, travessa sargento ferreira", listOf(okMinisterio))
        assertNotNull(match)
    }

    // ------------------------------------------------------------------ A6: Observabilidade Push FCM + prompt Android 13+

    private class InMemoryPrefs : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = map[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var cleared = false
            private val removed = LinkedHashSet<String>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    @Test
    fun a6_pushLogsNeverExposeTokenAndNotificationPromptPolicyIsSafe() {
        val secretToken = "fcm_secret_token_9876543210_do_not_log"
        val syncedLog = PushRegistrar.formatSyncedLog("play", 73)
        val tokenErrLog = PushRegistrar.formatTokenErrorLog("timeout 10s")
        val httpErrLog = PushRegistrar.formatRegisterErrorLog(401, "SESSION_INVALID")
        val netErrLog = PushRegistrar.formatRegisterErrorLog(0, "")

        assertTrue(syncedLog.contains("[PUSH]") && syncedLog.contains("play") && syncedLog.contains("73"))
        assertFalse(syncedLog.contains(secretToken))
        assertTrue(tokenErrLog.contains("[PUSH]") && tokenErrLog.contains("timeout 10s"))
        assertTrue(httpErrLog.contains("HTTP 401 (SESSION_INVALID)"))
        assertTrue(netErrLog.contains("sem resposta"))

        // markSynced continua rodando em JVM pura sem Android Context (nenhum AppLog dentro de markSynced)
        val prefs = InMemoryPrefs()
        PushRegistrar.markSynced(prefs, secretToken, "sub-1", "play", 73, nowMs = 1_000L)
        assertFalse(PushRegistrar.needsSync(prefs, secretToken, "sub-1", "play", 73, force = false))

        // Politica do pedido discreto de POST_NOTIFICATIONS no Android 13+
        assertFalse(PushRegistrar.shouldShowNotificationPrompt(sdkInt = 32, alreadyGranted = false, alreadyPrompted = false, vehiclePicked = true, otherDialogShown = false))
        assertTrue(PushRegistrar.shouldShowNotificationPrompt(sdkInt = 33, alreadyGranted = false, alreadyPrompted = false, vehiclePicked = true, otherDialogShown = false))
        assertFalse(PushRegistrar.shouldShowNotificationPrompt(sdkInt = 33, alreadyGranted = true, alreadyPrompted = false, vehiclePicked = true, otherDialogShown = false))
        assertFalse(PushRegistrar.shouldShowNotificationPrompt(sdkInt = 33, alreadyGranted = false, alreadyPrompted = true, vehiclePicked = true, otherDialogShown = false))
        assertFalse(PushRegistrar.shouldShowNotificationPrompt(sdkInt = 33, alreadyGranted = false, alreadyPrompted = false, vehiclePicked = false, otherDialogShown = false))
        assertFalse(PushRegistrar.shouldShowNotificationPrompt(sdkInt = 33, alreadyGranted = false, alreadyPrompted = false, vehiclePicked = true, otherDialogShown = true))
    }

    // ------------------------------------------------------------------ B1: Filtro de card proprio em [NAO-RECONHECIDO]

    @Test
    fun b1_ownOverlayFilterCatchesFuelChecklistPerKmAndNewV351Markers() {
        val ownCardLines = listOf(
            "R$ 2,39/km",
            "8 R$ 0,38 de gasolina",
            "V Emb 0,7km",
            "Viagem real 2,6 km (a 99 dizia 1,3): passarela ou volta",
            "Rota real 3,4 km (a 99 dizia 1,9): passarela ou volta",
            "DESTINO DUVIDOSO · VOCÊ DECIDE",
            "⚠ Destino aproximado no mapa (só a rua): distância não bate"
        )
        for (line in ownCardLines) {
            assertTrue("Deveria filtrar linha do proprio card: $line", RideOfferParser.isOwnOverlayLine(line))
        }

        val realOfferLines = listOf(
            "R$ 5,90",
            "2 min (550 m)",
            "Rua Carlina, 30 - Olaria",
            "Posto de Gasolina Passarela, Avenida Brasil",
            "Aceitar"
        )
        for (line in realOfferLines) {
            assertFalse("NAO deveria filtrar linha real de oferta: $line", RideOfferParser.isOwnOverlayLine(line))
        }
    }

    // ------------------------------------------------------------------ B2: Log de licenca sem internet

    @Test
    fun b2_licenseRefreshLogDistinguishesLocalCacheFallbackFromServerConfirmation() {
        val offlineFallback = AccountState(
            email = "driver@example.com",
            status = "active",
            plan = "vitalicio",
            until = null,
            mustUpdate = false,
            hasUpdate = false,
            updateUrl = "",
            updateMessage = "",
            message = "Sem conexão com o servidor"
        )
        val offlineLog = AccountGate.formatLicenseRefreshLog(offlineFallback)
        assertTrue(offlineLog, offlineLog.contains("Falha ao conferir licença no servidor"))
        assertTrue(offlineLog, offlineLog.contains("mantendo cache local: active"))
        assertFalse(offlineLog, offlineLog.contains("Licença conferida no servidor: active"))

        val serverOk = offlineFallback.copy(message = null)
        assertEquals("[CONTA] Licença conferida no servidor: active", AccountGate.formatLicenseRefreshLog(serverOk))

        val maintenance = offlineFallback.copy(message = "Manutenção rápida", maintenance = "Manutenção rápida")
        assertEquals(
            "[CONTA] Licença conferida no servidor: active (Manutenção rápida)",
            AccountGate.formatLicenseRefreshLog(maintenance)
        )

        assertTrue(AccountGate.formatLicenseRefreshLog(null).contains("sem resposta"))
    }

    // ------------------------------------------------------------------ B3: OCR pop-up sobre WhatsApp (17:22:19 & 18:54:34)

    @Test
    fun b3_popupOverWhatsAppPrioritizesRealCardPriceWithoutBreakingTopCardOrNegocia() {
        // 1) Caso real 17:22:19 COM pilula "Nao afeta a TA" em pop-up (Y=38%)
        val case1722WithPill = RideOfferParser.parseFromOrderedLines(
            sortedLines = listOf(
                "Bruto R$ 146.80" to boxAtPct(31),
                "X Não afeta a TA" to boxAtPct(38),
                "Moto" to boxAtPct(45),
                "R$ 5,10" to boxAtPct(51),
                "R$ 1,46/km" to boxAtPct(54),
                "0% de Taxa99 semanal" to boxAtPct(57),
                "4,92 · 120 corridas" to boxAtPct(61),
                "3 min (860 m)" to boxAtPct(68),
                "Rua Bariri, 10 - Olaria" to boxAtPct(71),
                "8 min (2,6 km)" to boxAtPct(77),
                "Rua Cuba, 20 - Penha" to boxAtPct(80),
                "Aceitar" to boxAtPct(90)
            ),
            bitmap = null,
            screenWidth = 1080,
            screenHeight = 2400,
            rejectHints = emptyList()
        )
        assertTrue(case1722WithPill.isRideOffer)
        assertEquals(5.10, case1722WithPill.ridePrice!!, 0.01)
        assertFalse(TrafficCheck.hasDivergentPricePerKm(case1722WithPill))

        // 2) Caso real 17:22:19 Frame 1 SEM pilula "Nao afeta a TA" (ancora Moto + R$/km + Taxa99)
        val case1722NoPill = RideOfferParser.parseFromOrderedLines(
            sortedLines = listOf(
                "Bruto R$ 146.80" to boxAtPct(31),
                "Moto" to boxAtPct(45),
                "R$ 5,10" to boxAtPct(51),
                "R$ 1,46/km" to boxAtPct(54),
                "0% de Taxa99 semanal" to boxAtPct(57),
                "3 min (860 m)" to boxAtPct(68),
                "Rua Bariri, 10 - Olaria" to boxAtPct(71),
                "8 min (2,6 km)" to boxAtPct(77),
                "Rua Cuba, 20 - Penha" to boxAtPct(80),
                "Aceitar" to boxAtPct(90)
            ),
            bitmap = null,
            screenWidth = 1080,
            screenHeight = 2400,
            rejectHints = emptyList()
        )
        assertTrue(case1722NoPill.isRideOffer)
        assertEquals(5.10, case1722NoPill.ridePrice!!, 0.01)

        // 3) Caso real 18:54:34 (WhatsApp "R$ 18,26" em Y=34% antes da pilula Y=42%)
        val case1854 = RideOfferParser.parseFromOrderedLines(
            sortedLines = listOf(
                "R$ 18,26" to boxAtPct(34),
                "X Não afeta a TA" to boxAtPct(42),
                "Moto" to boxAtPct(48),
                "R$ 6,50" to boxAtPct(52),
                "0% de Taxa99 semanal" to boxAtPct(56),
                "4 min (1,2 km)" to boxAtPct(66),
                "Rua Uranos, 100 - Ramos" to boxAtPct(70),
                "6 min (2,0 km)" to boxAtPct(76),
                "Rua Carlina, 30 - Olaria" to boxAtPct(80),
                "Aceitar" to boxAtPct(90)
            ),
            bitmap = null,
            screenWidth = 1080,
            screenHeight = 2400,
            rejectHints = emptyList()
        )
        assertTrue(case1854.isRideOffer)
        assertEquals(6.50, case1854.ridePrice!!, 0.01)

        // 4) Regressao: hasTopNineNineOffer (card no topo Y5%..Y52%) continua funcionando 100%
        val topCard = RideOfferParser.parseFromOrderedLines(
            sortedLines = listOf(
                "Moto" to boxAtPct(8),
                "0% de Taxa99 semanal" to boxAtPct(12),
                "R$ 7,50" to boxAtPct(16),
                "4,95 · 80 corridas" to boxAtPct(21),
                "3 min (900 m)" to boxAtPct(27),
                "Rua Bariri, 10 - Olaria" to boxAtPct(31),
                "6 min (2,1 km)" to boxAtPct(37),
                "Rua Cuba, 20 - Penha" to boxAtPct(41),
                "Aceitar" to boxAtPct(50)
            ),
            bitmap = null,
            screenWidth = 1080,
            screenHeight = 2400,
            rejectHints = emptyList()
        )
        assertTrue("hasTopNineNineOffer deve continuar reconhecido", topCard.isRideOffer)
        assertEquals(7.50, topCard.ridePrice!!, 0.01)

        // 5) Regressao: Negocia mantem preco principal e contrapropostas intactas
        val negocia = RideOfferParser.parseFromOrderedLines(
            sortedLines = listOf(
                "Moto Negocia" to boxAtPct(44),
                "R$ 20,00" to boxAtPct(50),
                "4 min (1,0 km)" to boxAtPct(62),
                "Rua Bariri, 10 - Olaria" to boxAtPct(66),
                "10 min (4,0 km)" to boxAtPct(72),
                "Rua Cuba, 20 - Penha" to boxAtPct(76),
                "Aceitar por R$ 20,00" to boxAtPct(84),
                "R$ 22,19   R$ 23,24" to boxAtPct(91)
            ),
            bitmap = null,
            screenWidth = 1080,
            screenHeight = 2400,
            rejectHints = emptyList()
        )
        assertTrue(negocia.isRideOffer)
        assertTrue(negocia.isNegotiable)
        assertEquals(20.00, negocia.ridePrice!!, 0.01)
        assertEquals(listOf(22.19, 23.24), negocia.counterOfferPrices)
    }

    // ------------------------------------------------------------------ B4: Push unregister no logout

    @Test
    fun b4_logoutUnregisterPayloadCapturesSessionAndDeviceId() {
        val payload = AccountGate.buildPushUnregisterPayload(
            session = "sess-abc-123",
            deviceId = "dev-xyz-999",
            deviceModel = "moto g86 5G",
            appVersion = 73,
            cert = "cert-sha",
            dist = "play"
        )
        assertNotNull(payload)
        assertEquals("sess-abc-123", payload!!.getString("session"))
        assertEquals("dev-xyz-999", payload.getString("deviceId"))
        assertEquals(73, payload.getInt("appVersion"))
        assertEquals("play", payload.getString("dist"))

        assertNull(AccountGate.buildPushUnregisterPayload(session = null, deviceId = "dev-xyz-999"))
        assertNull(AccountGate.buildPushUnregisterPayload(session = "   ", deviceId = "dev-xyz-999"))
        assertNull(AccountGate.buildPushUnregisterPayload(session = "sess-abc-123", deviceId = ""))
    }

    // ------------------------------------------------------------------ Versao & Changelog 3.51 (73)

    @Test
    fun v351ChangelogIsTopAndHasNoPixOrMercadoPagoMention() {
        val latest = Changelog.releases.first()
        assertEquals(73, latest.versionCode)
        assertEquals("3.51", latest.versionName)
        assertTrue(latest.items.isNotEmpty())
        val fullText = latest.items.joinToString(" ") { "${it.title} ${it.body}" }.lowercase()
        assertFalse("Changelog 3.51 nao deve mencionar Pix", fullText.contains("pix"))
        assertFalse("Changelog 3.51 nao deve mencionar Mercado Pago", fullText.contains("mercado pago"))
    }
}
