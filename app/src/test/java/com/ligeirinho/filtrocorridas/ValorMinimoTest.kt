package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.QuickAcceptPrice
import com.ligeirinho.filtrocorridas.model.FilterConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pedidos do dono (21/11/2026): valor minimo da corrida e "aceitar se tocar de novo" so se o preco nao caiu. */
class ValorMinimoTest {

    private fun offer(price: Double?, pickup: String = "Rua Uruguai, 300, Tijuca", dropoff: String = "Avenida Rio Branco, 100, Centro") =
        ParsedRideOffer(
            isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
            isInActiveRide = false, hasRiskAreaBadge = false, allTexts = listOf(pickup, dropoff),
            pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = price,
            pickupDistanceKm = 1.0, dropoffDistanceKm = 5.0, totalDistanceKm = 6.0, pricePerKm = 2.0,
            hourlyRate = 45.0, passengerRating = 4.95, isNewPassenger = false, addressCandidates = emptyList(),
            rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
            hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
            continueTapPoint = null, fingerprint = "99|$pickup|$dropoff|$price", appSource = "99",
            isCancelledScreen = false, isIdleHomeScreen = false
        )

    private val cfg = FilterConfig(
        zonesEnabled = false, filterByMinPriceEnabled = true, minRidePrice = 10.0,
        filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false, filterByRatingEnabled = false,
        fuelCostEnabled = false
    )

    private fun ev() = AreaEvaluator(null).also { it.remoteGeocoder = { _, _, _ -> emptyList() } }

    @Test
    fun `abaixo do valor minimo recusa`() = runBlocking {
        val r = ev().evaluate(offer(8.50), cfg)
        assertEquals(Decision.OUTSIDE_AREA, r.decision)
        assertTrue(r.reason, r.reason.contains("Valor"))
    }

    @Test
    fun `igual ou acima do valor minimo passa`() = runBlocking {
        assertEquals(Decision.INSIDE_AREA, ev().evaluate(offer(10.0), cfg).decision)
        assertEquals(Decision.INSIDE_AREA, ev().evaluate(offer(23.40), cfg).decision)
    }

    @Test
    fun `desligado nao recusa por valor`() = runBlocking {
        assertEquals(Decision.INSIDE_AREA, ev().evaluate(offer(5.0), cfg.copy(filterByMinPriceEnabled = false)).decision)
    }

    @Test
    fun `valor nao lido com zonas desligadas nao vira card verde`() = runBlocking {
        assertEquals(Decision.UNKNOWN_KEEP, ev().evaluate(offer(null), cfg).decision)
    }

    @Test
    fun `padrao vem desligado`() {
        assertEquals(false, FilterConfig().filterByMinPriceEnabled)
    }

    @Test
    fun `tocou de novo - preco caiu nao aceita`() {
        assertEquals(QuickAcceptPrice.Check.DROPPED, QuickAcceptPrice.check(12.0, 9.5))
        assertEquals(QuickAcceptPrice.Check.SAME_OR_HIGHER, QuickAcceptPrice.check(12.0, 12.0))
        assertEquals(QuickAcceptPrice.Check.SAME_OR_HIGHER, QuickAcceptPrice.check(12.0, 13.1))
        assertEquals(QuickAcceptPrice.Check.UNREAD, QuickAcceptPrice.check(12.0, null))
        assertEquals(QuickAcceptPrice.Check.SAME_OR_HIGHER, QuickAcceptPrice.check(null, 9.0))
    }
}
