package com.ligeirinho.filtrocorridas.platforms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformOfferEvaluatorTest {

    private val ifoodProfile = PlatformProfileRegistry.IFOOD_PROFILE
    private val indriveProfile = PlatformProfileRegistry.INDRIVE_PROFILE

    private fun makeOffer(
        profile: PlatformProfile,
        cents: Int,
        meters: Int?,
        seconds: Int? = null,
        rating: Double? = null,
        completeness: ParseCompleteness = ParseCompleteness.COMPLETE
    ): PlatformCardOffer = PlatformCardOffer(
        platformId = profile.platformId,
        exactPackage = profile.packageBindings.first().exactPackage,
        profileId = profile.profileId,
        domain = profile.domain,
        surface = profile.surface,
        cardBounds = OcrRect(0, 500, 1080, 1100),
        payout = PayoutBreakdown(displayedTotalCents = cents, baseCents = cents),
        distance = if (meters != null) DistanceSpec(meters, source = DistanceSource.EXPLICIT_TOTAL) else DistanceSpec.MISSING,
        duration = if (seconds != null) DurationSpec(seconds, source = DurationSource.EXPLICIT_TOTAL) else DurationSpec.MISSING,
        passengerRating = rating,
        ratingState = if (rating != null) FieldState.OBSERVED else FieldState.NOT_APPLICABLE,
        completeness = completeness
    )

    @Test
    fun deliveryIgnoresRatingAndCalculatesProfitAndMarginWithoutFakeHourlyRate() {
        val offer = makeOffer(ifoodProfile, cents = 1500, meters = 5000, seconds = null, rating = 2.0)
        val goals = PlatformGoalSnapshot(
            filterByMinPriceEnabled = true,
            minRidePrice = 10.0,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.80,
            filterByHourlyRateEnabled = false,
            filterByRatingEnabled = true,
            minRating = 4.90,
            fuelCostEnabled = true,
            fuelPricePerUnit = 6.00,
            kmPerUnit = 30.0, // R$ 0,20/km -> 5 km = R$ 1,00
            showProfitMarginPct = true
        )
        val evaluated = PlatformOfferEvaluator.evaluate(offer, ifoodProfile, goals)
        assertEquals(OfferVerdict.GOOD, evaluated.verdict)
        assertEquals(MetricStatus.NA, evaluated.ratingStatus)
        assertEquals(1.0, evaluated.fuelCostReais!!, 0.001)
        assertEquals(14.0, evaluated.netProfitReais!!, 0.001)
        assertEquals(93, evaluated.profitMarginPct)
        assertNull(evaluated.netHourlyReais)
        assertNull(offer.hourlyRateReais)
        assertEquals("Lucro R$ 14,00 (93%)", PlatformOverlayCard.formatProfitLine(14.0, 93, true))
        assertEquals("Lucro R$ 14,00", PlatformOverlayCard.formatProfitLine(14.0, 93, false))
    }

    @Test
    fun passengerRideEvaluatesMinPricePerKmHourlyAndRating() {
        val goodOffer = makeOffer(indriveProfile, cents = 2000, meters = 8000, seconds = 1200, rating = 4.92)
        val goals = PlatformGoalSnapshot(
            filterByMinPriceEnabled = true,
            minRidePrice = 15.0,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.80,
            filterByHourlyRateEnabled = true,
            minHourlyRate = 30.0,
            useNetHourlyRate = true,
            filterByRatingEnabled = true,
            minRating = 4.75,
            fuelCostEnabled = true,
            fuelPricePerUnit = 6.00,
            kmPerUnit = 10.0 // R$ 0,60/km -> 8 km = R$ 4,80 -> lucro R$ 15,20 -> R$ 45,60/h líq.
        )
        val goodEval = PlatformOfferEvaluator.evaluate(goodOffer, indriveProfile, goals)
        assertEquals(OfferVerdict.GOOD, goodEval.verdict)
        assertEquals(MetricStatus.OK, goodEval.priceStatus)
        assertEquals(MetricStatus.OK, goodEval.perKmStatus)
        assertEquals(MetricStatus.OK, goodEval.hourlyStatus)
        assertEquals(MetricStatus.OK, goodEval.ratingStatus)
        assertEquals(45.60, goodEval.netHourlyReais!!, 0.01)

        val badOffer = makeOffer(indriveProfile, cents = 800, meters = 8000, seconds = 1200, rating = 4.20)
        val badEval = PlatformOfferEvaluator.evaluate(badOffer, indriveProfile, goals)
        assertEquals(OfferVerdict.BAD, badEval.verdict)
        assertTrue(badEval.failReasons.size >= 3)
    }

    @Test
    fun partialOfferWithoutDurationMarksHourlyAsWarnNotBad() {
        val offer = makeOffer(ifoodProfile, cents = 1200, meters = 4000, seconds = null)
        val goals = PlatformGoalSnapshot(
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.50,
            filterByHourlyRateEnabled = true,
            minHourlyRate = 30.0
        )
        val evaluated = PlatformOfferEvaluator.evaluate(offer, ifoodProfile, goals)
        assertEquals(MetricStatus.OK, evaluated.perKmStatus)
        assertEquals(MetricStatus.WARN, evaluated.hourlyStatus)
        assertEquals(OfferVerdict.PARTIAL, evaluated.verdict)
        assertTrue(evaluated.failReasons.isEmpty())
    }
}
