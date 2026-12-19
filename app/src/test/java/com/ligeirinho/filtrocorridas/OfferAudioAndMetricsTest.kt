package com.ligeirinho.filtrocorridas

import android.media.AudioManager
import com.ligeirinho.filtrocorridas.audio.AudioToneKind
import com.ligeirinho.filtrocorridas.audio.OfferAudioFeedback
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.overlay.RideCardBuilder
import com.ligeirinho.filtrocorridas.platforms.DistanceSource
import com.ligeirinho.filtrocorridas.platforms.DistanceSpec
import com.ligeirinho.filtrocorridas.platforms.DurationSource
import com.ligeirinho.filtrocorridas.platforms.DurationSpec
import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.platforms.OfferDomain
import com.ligeirinho.filtrocorridas.platforms.OfferSurface
import com.ligeirinho.filtrocorridas.platforms.OfferVerdict
import com.ligeirinho.filtrocorridas.platforms.ParseCompleteness
import com.ligeirinho.filtrocorridas.platforms.PayoutBreakdown
import com.ligeirinho.filtrocorridas.platforms.PlatformCardOffer
import com.ligeirinho.filtrocorridas.platforms.PlatformId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferAudioAndMetricsTest {

    @Test
    fun defaultsRemainBackwardCompatible() {
        val cfg = FilterConfig()
        assertFalse(cfg.showRatePerMin)
        assertEquals(FilterConfig.CARD_METRIC_ORDER_DEFAULT, cfg.cardMetricOrder)
        assertFalse(cfg.offerSoundsEnabled)
        assertFalse(cfg.standaloneTtsSummaryEnabled)
        assertEquals(FilterConfig.SCREENSHOT_FILTER_ALL, cfg.saveScreenshotFilter)
    }

    @Test
    fun screenshotFilterByDecisionMatchesAllFourModes() {
        val disabled = FilterConfig(saveRideScreenshotsEnabled = false, saveScreenshotFilter = "all")
        assertFalse(disabled.shouldSaveScreenshotForDecision(Decision.INSIDE_AREA))

        val all = FilterConfig(saveRideScreenshotsEnabled = true, saveScreenshotFilter = "all")
        assertTrue(all.shouldSaveScreenshotForDecision(Decision.INSIDE_AREA))
        assertTrue(all.shouldSaveScreenshotForDecision(Decision.UNCERTAIN))
        assertTrue(all.shouldSaveScreenshotForDecision(Decision.OUTSIDE_AREA))

        val good = FilterConfig(saveRideScreenshotsEnabled = true, saveScreenshotFilter = "good")
        assertTrue(good.shouldSaveScreenshotForDecision(Decision.INSIDE_AREA))
        assertTrue(good.shouldSaveScreenshotForDecision(Decision.INTER_ZONE))
        assertFalse(good.shouldSaveScreenshotForDecision(Decision.UNCERTAIN))
        assertFalse(good.shouldSaveScreenshotForDecision(Decision.OUTSIDE_AREA))

        val goodWarn = FilterConfig(saveRideScreenshotsEnabled = true, saveScreenshotFilter = "good_warn")
        assertTrue(goodWarn.shouldSaveScreenshotForDecision(Decision.INSIDE_AREA))
        assertTrue(goodWarn.shouldSaveScreenshotForDecision(Decision.UNCERTAIN))
        assertTrue(goodWarn.shouldSaveScreenshotForDecision(Decision.RETURN_TO_AREA))
        assertFalse(goodWarn.shouldSaveScreenshotForDecision(Decision.OUTSIDE_AREA))

        val bad = FilterConfig(saveRideScreenshotsEnabled = true, saveScreenshotFilter = "bad")
        assertFalse(bad.shouldSaveScreenshotForDecision(Decision.INSIDE_AREA))
        assertFalse(bad.shouldSaveScreenshotForDecision(Decision.UNCERTAIN))
        assertTrue(bad.shouldSaveScreenshotForDecision(Decision.OUTSIDE_AREA))
    }

    @Test
    fun formatRatePerMinAndProfitTextStayInlineWithoutFakeDuration() {
        assertEquals("R$ 1,50/min", RideCardBuilder.formatRatePerMin(15.0, 10))
        assertNull(RideCardBuilder.formatRatePerMin(15.0, null))
        assertNull(RideCardBuilder.formatRatePerMin(15.0, 0))
        assertEquals(
            "Lucro R$ 13,00",
            RideCardBuilder.formatProfitText("Lucro R$ 13,00", 15.0, 13.0, showProfitMarginPct = false, showRatePerMin = false, durationMinutes = 10)
        )
        assertEquals(
            "Lucro R$ 13,00 (87%) · R$ 1,50/min",
            RideCardBuilder.formatProfitText("Lucro R$ 13,00", 15.0, 13.0, showProfitMarginPct = true, showRatePerMin = true, durationMinutes = 10)
        )
        assertEquals(
            "Lucro R$ 13,00 (87%)",
            RideCardBuilder.formatProfitText("Lucro R$ 13,00", 15.0, 13.0, showProfitMarginPct = true, showRatePerMin = true, durationMinutes = null)
        )
    }

    @Test
    fun audioHelpersSuppressDuringCallsAndNeverSpeakSyntheticHourlyRate() {
        assertTrue(OfferAudioFeedback.shouldSuppressAudio(AudioManager.MODE_IN_CALL))
        assertTrue(OfferAudioFeedback.shouldSuppressAudio(AudioManager.MODE_IN_COMMUNICATION))
        assertTrue(OfferAudioFeedback.shouldSuppressAudio(AudioManager.MODE_RINGTONE))
        assertFalse(OfferAudioFeedback.shouldSuppressAudio(AudioManager.MODE_NORMAL))

        assertEquals(AudioToneKind.GOOD, OfferAudioFeedback.toneForDecision(Decision.INSIDE_AREA))
        assertEquals(AudioToneKind.MEDIUM, OfferAudioFeedback.toneForDecision(Decision.UNCERTAIN))
        assertEquals(AudioToneKind.MEDIUM, OfferAudioFeedback.toneForDecision(Decision.RETURN_TO_AREA))
        assertEquals(AudioToneKind.BAD, OfferAudioFeedback.toneForDecision(Decision.OUTSIDE_AREA))

        val offerNoEta = PlatformCardOffer(
            platformId = PlatformId.IFOOD,
            exactPackage = "br.com.ifood.driver.app",
            profileId = "ifood_delivery_v1",
            domain = OfferDomain.FOOD_DELIVERY,
            surface = OfferSurface.SINGLE_CARD,
            cardBounds = OcrRect(0, 0, 1080, 500),
            payout = PayoutBreakdown(displayedTotalCents = 1550, baseCents = 1550),
            distance = DistanceSpec(totalMeters = 5000, source = DistanceSource.EXPLICIT_TOTAL),
            duration = DurationSpec.MISSING,
            completeness = ParseCompleteness.COMPLETE
        )
        val speechNoEta = OfferAudioFeedback.buildPlatformSpeechSummary("iFood", offerNoEta, OfferVerdict.GOOD)
        assertTrue(speechNoEta.contains("15 reais e 50"))
        assertTrue(speechNoEta.contains("3 reais e 10 por km"))
        assertFalse(speechNoEta.contains("por hora"))

        val offerWithEta = offerNoEta.copy(
            duration = DurationSpec(totalSeconds = 1800, source = DurationSource.EXPLICIT_TOTAL)
        )
        val speechWithEta = OfferAudioFeedback.buildPlatformSpeechSummary("iFood", offerWithEta, OfferVerdict.GOOD)
        assertTrue(speechWithEta.contains("31 reais por hora"))
    }
}
