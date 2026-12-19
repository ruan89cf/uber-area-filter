package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ultima checagem antes de aceitar: tempo com o transito de agora (corrida #36 de 18/11 para Bonsucesso). */
class TrafficCheckTest {

    // #36: R$ 7,40, 1,8 + 2,3 km, a 99 dizia 11 min -> R$ 7,40 / (11 + 2) min = R$ 34/h
    private fun ride36(total: Double = 4.1, dest: String = "Stop Time, Avenida Brasil, 6505 - Bonsucesso") = ParsedRideOffer(
        isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
        isInActiveRide = false, hasRiskAreaBadge = false, allTexts = emptyList(),
        pickupAddress = "Rua Felizardo Fortes, 300, Ramos", dropoffAddress = dest, ridePrice = 7.40,
        pickupDistanceKm = 1.8, dropoffDistanceKm = total - 1.8, totalDistanceKm = total, pricePerKm = 7.40 / total,
        hourlyRate = 7.40 / 13.0 * 60.0, passengerRating = 4.9, isNewPassenger = false, addressCandidates = emptyList(),
        rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
        continueTapPoint = null, fingerprint = "36"
    )

    private val cfg = FilterConfig(
        filterByHourlyRateEnabled = true, minHourlyRate = 30.0, useNetHourlyRate = false,
        trafficCheckEnabled = true, trafficMinTotalKm = 0.0
    )

    @Test
    fun heavyTrafficDropsTheHourlyBelowTheMinimum() {
        assertEquals(11.0, TrafficCheck.estimatedMinutes(ride36())!!, 0.01)
        // Av. Brasil parada: mapa diz 25 min -> conta e exibe 23 (folga de 2) -> R$ 7,40 / 25 min = R$ 17,76/h
        val v = TrafficCheck.judge(ride36(), 25.0, cfg)
        assertFalse(v.passes)
        assertEquals(17.8, v.hourlyNow!!, 0.1)
        assertTrue(v.summary().contains("Trânsito agora: 23 min (a 99 dizia 11)"))
        // transito normal (10 min): fica com a estimativa da 99 (nunca melhora a corrida) e passa
        val ok = TrafficCheck.judge(ride36(), 10.0, cfg)
        assertTrue(ok.passes)
        assertEquals(34.2, ok.hourlyNow!!, 0.1)
    }

    // 21/11 10:02: a 99 dizia 7 min, o mapa deu 8 -> R$ 29/h e recusou por 1 minuto
    @Test
    fun twoMinuteSlackKeepsTheNinetyNineEstimate() {
        // ate 2 min a mais que a 99: vale o tempo da 99
        assertEquals(34.2, TrafficCheck.judge(ride36(), 12.0, cfg).hourlyNow!!, 0.1)
        assertEquals(34.2, TrafficCheck.judge(ride36(), 13.0, cfg).hourlyNow!!, 0.1)
        assertTrue(TrafficCheck.judge(ride36(), 13.0, cfg).passes)
        // 4 min a mais: conta 2 -> R$ 7,40 / (13 + 2) min = R$ 29,60/h
        val slow = TrafficCheck.judge(ride36(), 15.0, cfg)
        assertEquals(29.6, slow.hourlyNow!!, 0.1)
        assertFalse(slow.passes)
    }

    @Test
    fun whenToCheck() {
        assertTrue(TrafficCheck.shouldCheck(ride36(), cfg))                                   // 0 km = todas
        assertFalse(TrafficCheck.shouldCheck(ride36(), cfg.copy(trafficCheckEnabled = false, trafficTimeCheckEnabled = false)))
        assertTrue(TrafficCheck.shouldCheck(ride36(), cfg.copy(trafficCheckEnabled = true, trafficTimeCheckEnabled = false)))
        assertTrue(TrafficCheck.shouldCheck(ride36(), cfg.copy(trafficCheckEnabled = false, trafficTimeCheckEnabled = true)))
        val from25 = cfg.copy(trafficMinTotalKm = 2.5)
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 4.1), from25))
        assertFalse(TrafficCheck.shouldCheck(ride36(total = 2.0, dest = "Rua Uranos, 821, Ramos"), from25))
        // abaixo de 2,5 km, mas com Av. Brasil ou Passarela/BRT (com trajeto ligado): confere
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 2.0), from25))
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 2.0, dest = "Passarela 9, Bonsucesso"), from25))
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 2.0, dest = "Estação BRT Ramos"), from25))
    }

    @Test
    fun realKmCatchesThePasserelaDetour() {
        // A 99 diz busca de 1,8 km (a pe pela passarela); de moto/carro a volta real e 3,6 km
        val v = TrafficCheck.judge(ride36(), 12.0, cfg, pickupKm = 3.6, rideKm = 2.3)
        assertFalse(v.passes)
        assertTrue(v.summary(), v.summary().contains("Busca real 3,6 km (a 99 dizia 1,8): passarela ou volta"))
        // Rota real parecida com a da 99: passa e mostra os km reais
        val ok = TrafficCheck.judge(ride36(), 11.0, cfg, pickupKm = 1.9, rideKm = 2.3)
        assertTrue(ok.passes)
        assertTrue(ok.okSummary(), ok.okSummary().contains("4,2 km reais"))
    }

    // 21/11: "passarela" com o ponto do embarque errado no mapa (Rua Cardoso de Morais: 99 0,5 km, reta 1,4 km)
    @Test
    fun detourWithWrongPickupPinIsDoubtfulNotPasserela() {
        val o = ride36().copy(pickupDistanceKm = 0.5)
        // ponto a 1,4 km em linha reta, a 99 diz 0,5 km pela rua: o ponto esta errado -> voce decide
        val doubt = TrafficCheck.judge(o, 11.0, cfg, pickupKm = 2.4, rideKm = 2.3, pickupStraightKm = 1.4)
        assertTrue(doubt.pickupPinDoubtful)
        assertTrue(doubt.passes)
        assertFalse(doubt.summary().contains("passarela"))
        // ponto confere (reta 0,4 km): e passarela de verdade -> recusa
        val real = TrafficCheck.judge(o, 11.0, cfg, pickupKm = 2.4, rideKm = 2.3, pickupStraightKm = 0.4)
        assertFalse(real.pickupPinDoubtful)
        assertFalse(real.passes)
        assertTrue(TrafficCheck.pickupPinMatches(0.8, 1.0))
        assertFalse(TrafficCheck.pickupPinMatches(1.6, 1.0))
    }

    @Test
    fun realKmAboveMaxPickupOrBelowPricePerKmFails() {
        val withPickup = cfg.copy(filterByPickupDistEnabled = true, maxPickupDistanceKm = 2.5)
        // 15:25 de 19/11: busca real 2,1 km com maximo 2,0 -> passa (folga de 0,5 km para GPS/ponto do endereco)
        assertTrue(TrafficCheck.judge(ride36(), 11.0, withPickup.copy(maxPickupDistanceKm = 2.0), pickupKm = 2.1, rideKm = 2.3).passes)
        val far = TrafficCheck.judge(ride36().copy(pickupDistanceKm = 2.4), 11.0, withPickup, pickupKm = 3.1, rideKm = 2.3)
        assertFalse(far.passes)
        assertTrue(far.summary(), far.summary().contains("Busca real 3,1 km (máx 2,5)"))
        // R$/km com os km reais: R$ 7,40 / 6,0 km = R$ 1,23 < R$ 1,50
        val perKm = cfg.copy(filterByPricePerKmEnabled = true, minPricePerKm = 1.50, filterByPickupDistEnabled = false)
        val low = TrafficCheck.judge(ride36(), 11.0, perKm, pickupKm = 2.0, rideKm = 4.0)
        assertFalse(low.passes)
        assertEquals(1.23, low.offerNow.pricePerKm!!, 0.01)
        // Rota real menor que a da 99 nunca melhora a corrida
        val shorter = TrafficCheck.judge(ride36(), 11.0, cfg, pickupKm = 1.0, rideKm = 1.0)
        assertEquals(4.1, shorter.offerNow.totalDistanceKm!!, 0.001)
    }

    @Test
    fun minKmAppliesConsistentlyToManualAndAutoAcceptWhileAvBrasilAlwaysChecks() {
        val from4km = cfg.copy(trafficCheckEnabled = true, trafficMinTotalKm = 4.0)
        val shortRide = ride36(total = 1.8, dest = "Rua Angélica Mota, 282, Olaria")
        // Com km minimo personalizado (4,0 km), corrida curta sem Av. Brasil nao consulta rota (nem manual nem auto-aceite):
        assertFalse(TrafficCheck.shouldCheck(shortRide, from4km, beforeAutoAccept = false))
        assertFalse(TrafficCheck.shouldCheck(shortRide, from4km, beforeAutoAccept = true))
        // Com 0 km (todas) ou quando passa na Av. Brasil, consulta normalmente:
        assertTrue(TrafficCheck.shouldCheck(shortRide, from4km.copy(trafficMinTotalKm = 0.0), beforeAutoAccept = true))
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 1.8), from4km, beforeAutoAccept = true))
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 1.8, dest = "Passarela 9, Bonsucesso"), from4km, beforeAutoAccept = true))
        assertFalse(TrafficCheck.shouldCheck(shortRide, from4km.copy(trafficCheckEnabled = false, trafficTimeCheckEnabled = false), beforeAutoAccept = true))
    }

    @Test
    fun blocksStationBarrierDetourLike0655RideAndAllowsCleanBorderEntry() {
        // Poligono simplificado da Zona 1 (lado de baixo da linha do trem: Leopoldina Rego -> Av. Brasil)
        val zona1 = MapZone(
            id = 1L, name = "Zona 1", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
            points = listOf(
                -22.8390 to -43.2680,
                -22.8455 to -43.2676,
                -22.8525 to -43.2620,
                -22.8572 to -43.2584,
                -22.8537 to -43.2484,
                -22.8397 to -43.2539
            )
        )
        val zonaProibida = MapZone(
            id = 2L, name = "Comunidade", mode = ZoneMode.BLOCKED, shape = ZoneShape.POLYGON,
            points = listOf(
                -22.8510 to -43.2670,
                -22.8510 to -43.2640,
                -22.8540 to -43.2640,
                -22.8540 to -43.2670
            )
        )
        val cfgZona = cfg.copy(zonesEnabled = true, mapZones = listOf(zona1), maxPickupDistanceKm = 2.5, filterByPickupDistEnabled = true)
        val offer0655 = ride36(total = 4.1, dest = "Rua Angélica Mota, 282, Olaria").copy(
            pickupAddress = "Chucky Tattoo Supply, próximo a estação - R. André Pinto, 2d",
            ridePrice = 8.60, pickupDistanceKm = 2.1, dropoffDistanceKm = 2.0, hourlyRate = 43.91
        )

        // Caso real 06:55: motorista a ~150m fora da Zona 1 (Posto Shell R. Gomensoro, 9), mas a rota real
        // precisa descer 1,68 km fora da area (Rua Uranos -> Diomedes Trota -> Euclides Faria -> Viaduto Sao Cosme)
        val driver0655 = -22.8452 to -43.2688
        val pickupPath0655 = listOf(
            -22.8452 to -43.2688, // Posto Shell (fora ~150m)
            -22.8485 to -43.2670, // R. Uranos (fora)
            -22.8520 to -43.2648, // R. Uranos / Diomedes Trota (fora)
            -22.8545 to -43.2638, // R. Euclides Faria (fora)
            -22.8535 to -43.2615, // Viaduto Sao Cosme (cruzando)
            -22.8544 to -43.2600  // R. Andre Pinto 2d (dentro Zona 1)
        )
        val ridePath0655 = listOf(
            -22.8544 to -43.2600,
            -22.8490 to -43.2615,
            -22.8450 to -43.2638
        )
        val blocked0655 = TrafficCheck.judge(
            offer0655, trafficMinutes = 9.1, config = cfgZona,
            pickupKm = 2.17, rideKm = 1.97, pickupStraightKm = 1.36,
            pickupPath = pickupPath0655, ridePath = ridePath0655, driverPoint = driver0655
        )
        assertFalse("Corrida das 06:55 atravessando barreira/estacao por fora deve ser barrada", blocked0655.passes)
        assertTrue(blocked0655.summary(), blocked0655.summary().contains("fora da área"))

        // Entrada limpa na zona sem barreira (~150m fora entrando direto em ~200m): PASSA normalmente!
        val cleanDriver = -22.8445 to -43.2690
        val cleanPickupPath = listOf(
            -22.8445 to -43.2690, // 150m fora
            -22.8445 to -43.2670, // entra direto na Zona 1
            -22.8450 to -43.2640  // embarque dentro da Zona 1
        )
        val cleanRide = TrafficCheck.judge(
            offer0655.copy(pickupDistanceKm = 0.8), trafficMinutes = 6.0, config = cfgZona,
            pickupKm = 0.85, rideKm = 1.5, pickupStraightKm = 0.6,
            pickupPath = cleanPickupPath, ridePath = ridePath0655, driverPoint = cleanDriver
        )
        assertTrue("Entrada limpa na borda da zona sem barreira deve passar: ${cleanRide.summary()}", cleanRide.passes)

        // Rota que corta uma Zona Proibida (vermelha) deve ser bloqueada mesmo se inicio e fim estiverem liberados
        val cfgBlocked = cfgZona.copy(mapZones = listOf(zona1, zonaProibida))
        val cutForbidden = TrafficCheck.judge(
            offer0655, trafficMinutes = 9.0, config = cfgBlocked,
            pickupKm = 2.1, rideKm = 1.9, pickupStraightKm = 1.3,
            pickupPath = pickupPath0655, ridePath = ridePath0655, driverPoint = driver0655
        )
        assertFalse(cutForbidden.passes)
        assertTrue(cutForbidden.summary(), cutForbidden.summary().contains("zona proibida"))
    }

    @Test
    fun barrierDetourStillProbesEvenWhenFirstVerdictPassesAndBlocksPickupBlowup() {
        val passarelaOffer = ride36(total = 3.3, dest = "Passarela 9, Bonsucesso").copy(
            pickupDistanceKm = 1.8, dropoffDistanceKm = 1.5
        )
        val passingDetour = TrafficCheck.Verdict(
            trafficMinutes = 16.0, estimatedMinutes = 7.0, hourlyNow = 40.0,
            passes = true, offerNow = passarelaOffer, realPickupKm = 1.8, realRideKm = 5.68
        )
        assertTrue(
            "Barreira (Passarela 9) com volta de 5,68 km vs 1,50 km deve sondar mesmo se passes=true",
            TrafficCheck.shouldRetryDropoffPin(passarelaOffer, passingDetour, 5.68)
        )
        assertFalse(
            "Retry de destino nao pode estourar a perna de busca (ex.: Av. Brasil 4,45 -> 7,22 km)",
            TrafficCheck.isBetterDropoffRetry(
                cardRideKm = 1.80, firstRideKm = 3.44, retryRideKm = 1.95,
                firstPickupKm = 4.45, retryPickupKm = 7.22, skipPickupPinCheck = false
            )
        )
        assertTrue(
            "Retry de destino que corrige 6,25 -> 2,31 km mantendo busca estavel deve ser aceito",
            TrafficCheck.isBetterDropoffRetry(
                cardRideKm = 2.30, firstRideKm = 6.25, retryRideKm = 2.31,
                firstPickupKm = 1.64, retryPickupKm = 1.64, skipPickupPinCheck = false
            )
        )
    }

    @Test
    fun routeCoordCacheReusesSameRideAcrossSmallGpsDriftSeparatesLanesAndExpiresAfterTtl() {
        val pick = -22.83887 to -43.26820
        val drop = -22.83867 to -43.27268
        val k1 = TrafficCheck.routeCacheKey(-22.85273 to -43.27258, pick, drop, car = false)
        val k2 = TrafficCheck.routeCacheKey(-22.85266 to -43.27268, pick, drop, car = false)
        assertEquals("Deslocamento pequeno de GPS (~12 m) deve reaproveitar mesma chave de rota", k1, k2)

        // Sonda de pista contraria ~65 m (~0,0006 grau) precisa de chave diferente para nao colidir
        val kOppLane = TrafficCheck.routeCacheKey(-22.85273 to -43.27258, -22.83827 to -43.26820, drop, car = false)
        assertTrue("Pista oposta (65 m) deve gerar chave distinta", k1 != kOppLane)

        val cache = TrafficCheck.RouteCache(ttlMs = 90_000L, maxEntries = 2)
        val r = TrafficCheck.Route(minutes = 14.0, pickupKm = 4.7, rideKm = 0.9)
        cache.put(k1, r, nowMs = 1_000L)
        assertEquals(r, cache.get(k2, nowMs = 60_000L))
        assertNull("Deve expirar apos 90 s", cache.get(k2, nowMs = 92_000L))
    }

    @Test
    fun motoModeRouteOnlyIgnoresCarTrafficButCatchesDetourPerKmAndZoneExit() {
        val motoCfg = cfg.copy(
            trafficCheckEnabled = true,
            trafficTimeCheckEnabled = false,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.50,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 2.5
        )
        // Trânsito de carro pesado (25 min vs 11 min), mas trajeto real normal (1,9 + 2,3 = 4,2 km): PASSA na Moto!
        val okJam = TrafficCheck.judge(ride36(), trafficMinutes = 25.0, config = motoCfg, pickupKm = 1.9, rideKm = 2.3)
        assertTrue("Na Moto (tempo desligado), trânsito de carro não deve reprovar: ${okJam.summary()}", okJam.passes)
        assertNull("Sem tempo com trânsito, hourlyNow não deve ser recalculado pelo carro", okJam.hourlyNow)
        assertTrue(okJam.okSummary(), okJam.okSummary().contains("Trajeto real ok"))
        assertFalse(okJam.okSummary(), okJam.okSummary().contains("Trânsito"))

        // Passarela / volta longa na busca (3,6 km vs 1,8 km): REPROVA pelo trajeto real!
        val detour = TrafficCheck.judge(ride36(), trafficMinutes = 12.0, config = motoCfg, pickupKm = 3.6, rideKm = 2.3)
        assertFalse(detour.passes)
        assertTrue(detour.summary(), detour.summary().contains("Busca real 3,6 km (a 99 dizia 1,8): passarela ou volta"))
        assertFalse(detour.summary(), detour.summary().contains("Trânsito agora"))

        // KM real derruba R$/km abaixo do mínimo (R$ 7,40 / 6,0 km = R$ 1,23 < R$ 1,50): REPROVA falando de Trajeto real!
        val lowPerKm = TrafficCheck.judge(
            ride36(), trafficMinutes = 25.0,
            config = motoCfg.copy(filterByPickupDistEnabled = false),
            pickupKm = 2.0, rideKm = 4.0
        )
        assertFalse(lowPerKm.passes)
        assertTrue(lowPerKm.summary(), lowPerKm.summary().contains("Trajeto real: 6,0 km reais"))
        assertFalse(lowPerKm.summary(), lowPerKm.summary().contains("Trânsito agora"))
    }

    @Test
    fun timeOnlyModeChecksTrafficMinutesAndSkipsRouteGeometry() {
        val timeOnlyCfg = cfg.copy(
            trafficCheckEnabled = false,
            trafficTimeCheckEnabled = true,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 2.0
        )
        // Trânsito pesado reprova pelo R$/h
        val jam = TrafficCheck.judge(ride36(), trafficMinutes = 25.0, config = timeOnlyCfg, pickupKm = 1.8, rideKm = 2.3)
        assertFalse(jam.passes)
        assertTrue(jam.summary(), jam.summary().contains("Trânsito agora: 23 min (a 99 dizia 11)"))
        assertNull(jam.realPickupKm)

        // Tempo normal mas busca real longa (3,6 km): PASSA porque Trajeto real está desligado
        val detourSkipped = TrafficCheck.judge(ride36(), trafficMinutes = 11.0, config = timeOnlyCfg, pickupKm = 3.6, rideKm = 2.3)
        assertTrue("Com Trajeto real desligado, não deve bloquear por desvio de km: ${detourSkipped.summary()}", detourSkipped.passes)
        assertEquals("Trânsito ok: 11 min (a 99 dizia 11)", detourSkipped.okSummary())

        // Abaixo do km mínimo, Passarela 9 NÃO força consulta se Trajeto real estiver desligado (só Av. Brasil)
        val from4 = timeOnlyCfg.copy(trafficMinTotalKm = 4.0)
        assertFalse(TrafficCheck.shouldCheck(ride36(total = 2.0, dest = "Passarela 9, Bonsucesso"), from4))
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 2.0, dest = "Avenida Brasil, 6505"), from4))
    }
}
