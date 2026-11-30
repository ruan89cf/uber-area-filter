package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        // Av. Brasil parada: mapa diz 25 min -> conta 23 (folga de 2) -> R$ 7,40 / 25 min = R$ 17,76/h
        val v = TrafficCheck.judge(ride36(), 25.0, cfg)
        assertFalse(v.passes)
        assertEquals(17.8, v.hourlyNow!!, 0.1)
        assertTrue(v.summary().contains("Trânsito agora: 25 min (a 99 dizia 11)"))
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
        assertFalse(TrafficCheck.shouldCheck(ride36(), cfg.copy(trafficCheckEnabled = false)))
        val from25 = cfg.copy(trafficMinTotalKm = 2.5)
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 4.1), from25))
        assertFalse(TrafficCheck.shouldCheck(ride36(total = 2.0, dest = "Rua Uranos, 821, Ramos"), from25))
        // abaixo de 2,5 km, mas com Av. Brasil: confere
        assertTrue(TrafficCheck.shouldCheck(ride36(total = 2.0), from25))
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
        val far = TrafficCheck.judge(ride36(), 11.0, withPickup, pickupKm = 3.1, rideKm = 2.3)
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
}
