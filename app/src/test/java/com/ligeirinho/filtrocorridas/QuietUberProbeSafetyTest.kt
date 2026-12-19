package com.ligeirinho.filtrocorridas

import android.accessibilityservice.AccessibilityService
import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.service.QuietUberProbeGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes de seguranca da sonda silenciosa da Uber (`hasQuietUberProbe`), protecao de `isContinuePrompt`
 * sobre apps nao-motoristas (iFood, inDrive, WhatsApp), guarda de `mustUpdate` em corrida ativa e
 * protecao do cooldown de 1 s do `takeScreenshot` apos captura BETA.
 */
class QuietUberProbeSafetyTest {

    private fun sampleOffer(
        appSource: String,
        isRideOffer: Boolean = true,
        isContinuePrompt: Boolean = false,
        isCancelledScreen: Boolean = false,
        isInActiveRide: Boolean = false,
        allTexts: List<String> = emptyList()
    ): ParsedRideOffer = ParsedRideOffer(
        isRideOffer = isRideOffer,
        isContinuePrompt = isContinuePrompt,
        isRatingScreen = false,
        ratingPassengerName = null,
        isInActiveRide = isInActiveRide,
        hasRiskAreaBadge = false,
        allTexts = allTexts,
        pickupAddress = if (isRideOffer) "Rua das Flores, 100" else null,
        dropoffAddress = if (isRideOffer) "Av. Brasil, 500" else null,
        ridePrice = if (isRideOffer) 15.50 else null,
        pickupDistanceKm = if (isRideOffer) 1.2 else null,
        dropoffDistanceKm = if (isRideOffer) 4.0 else null,
        totalDistanceKm = if (isRideOffer) 5.2 else null,
        pricePerKm = if (isRideOffer) 2.98 else null,
        hourlyRate = if (isRideOffer) 42.0 else null,
        passengerRating = if (isRideOffer) 4.92 else null,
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
        continueTapPoint = if (isContinuePrompt) 540f to 1600f else null,
        fingerprint = "fp-$appSource-$isRideOffer-$isContinuePrompt",
        appSource = appSource,
        isCancelledScreen = isCancelledScreen
    )

    @Test
    fun blocksContinuePromptAndCancelOkWhenFullscreenNonDriverAppVisible() {
        val ifoodCancelledOk = sampleOffer(
            appSource = "99",
            isRideOffer = false,
            isContinuePrompt = true,
            isCancelledScreen = true,
            allTexts = listOf("Entrega cancelada", "OK")
        )

        // Mesmo durante a janela de 7s de sonda silenciosa (quietProbeOnly = true)
        val quietRes = QuietUberProbeGuard.evaluate(
            parsed = ifoodCancelledOk,
            quietProbeOnly = true,
            hasFullscreenNonDriverApp = true,
            hasUberWindowBounds = false
        )
        assertFalse("ContinuePrompt sobre iFood deve ser bloqueado em quietProbeOnly", quietRes.allowed)

        // Mesmo fora de quietProbeOnly, com app nao-motorista em tela cheia deve bloquear
        val nonQuietRes = QuietUberProbeGuard.evaluate(
            parsed = ifoodCancelledOk,
            quietProbeOnly = false,
            hasFullscreenNonDriverApp = true,
            hasUberWindowBounds = false
        )
        assertFalse("ContinuePrompt com app terceiro em tela cheia nunca pode disparar OK", nonQuietRes.allowed)
        assertFalse(QuietUberProbeGuard.shouldAllowContinuePrompt(hasFullscreenNonDriverApp = true, quietProbeOnly = false))
        assertFalse(QuietUberProbeGuard.shouldAllowContinuePrompt(hasFullscreenNonDriverApp = false, quietProbeOnly = true))
    }

    @Test
    fun quietProbeDiscardsNineNineCompletely() {
        val nineNineOffer = sampleOffer(
            appSource = "99",
            isRideOffer = true,
            allTexts = listOf("R$ 18,50", "100% dos ganhos", "Taxa99", "Aceitar")
        )
        val res = QuietUberProbeGuard.evaluate(
            parsed = nineNineOffer,
            quietProbeOnly = true,
            hasFullscreenNonDriverApp = false,
            hasUberWindowBounds = true // Mesmo com bounds de Uber, oferta classificada como 99 e descartada
        )
        assertFalse("Sonda silenciosa da Uber nunca pode processar oferta 99", res.allowed)
        assertEquals("quiet_probe_discard_99", res.reason)
    }

    @Test
    fun quietProbeRejectsUnverifiedForeignOfferMisclassifiedAsUber() {
        val ifoodLikeOffer = sampleOffer(
            appSource = "UBER",
            isRideOffer = true,
            allTexts = listOf("Nova entrega", "R$ 14,80", "Coleta 1,2 km", "Entrega 3,1 km", "Aceitar")
        )
        val res = QuietUberProbeGuard.evaluate(
            parsed = ifoodLikeOffer,
            quietProbeOnly = true,
            hasFullscreenNonDriverApp = true,
            hasUberWindowBounds = false
        )
        assertFalse("Oferta sem uberWindowBounds nem marcador exclusivo da Uber deve ser descartada", res.allowed)
        assertEquals("quiet_probe_missing_uber_proof", res.reason)
    }

    @Test
    fun quietProbeAllowsGenuineUberOfferWithWindowBoundsOrExclusiveMarker() {
        // Caso 1: janela real da Uber confirmada pelo Android (uberWindowBounds != null)
        val uberWithBounds = sampleOffer(
            appSource = "UBER",
            isRideOffer = true,
            allTexts = listOf("R$ 16,40", "4 min (1,1 km)", "12 min (4,8 km)", "Aceitar")
        )
        val resBounds = QuietUberProbeGuard.evaluate(
            parsed = uberWithBounds,
            quietProbeOnly = true,
            hasFullscreenNonDriverApp = true,
            hasUberWindowBounds = true
        )
        assertTrue("Popup real da Uber com uberWindowBounds deve ser aceito na sonda silenciosa", resBounds.allowed)

        // Caso 2: sem uberWindowBounds mas com marcador exclusivo da Uber ("Exclusivo", "Tenho interesse", "Est. de R$", "4,92 (320)")
        val markers = listOf(
            listOf("Exclusivo", "R$ 15,00", "Aceitar"),
            listOf("Radar de viagens", "R$ 15,00", "Tenho interesse"),
            listOf("Est. de R$ 2,15/km", "R$ 15,00", "Aceitar"),
            listOf("★ 4,94 (211)", "R$ 15,00", "Aceitar"),
            listOf("Uber Moto", "R$ 15,00", "Aceitar")
        )
        for (texts in markers) {
            assertTrue("Deveria reconhecer marcador exclusivo Uber: $texts", QuietUberProbeGuard.hasExclusiveUberMarker(texts))
            val resMarker = QuietUberProbeGuard.evaluate(
                parsed = sampleOffer(appSource = "UBER", isRideOffer = true, allTexts = texts),
                quietProbeOnly = true,
                hasFullscreenNonDriverApp = true,
                hasUberWindowBounds = false
            )
            assertTrue("Oferta real da Uber com marcador exclusivo deve passar: $texts", resMarker.allowed)
        }
    }

    @Test
    fun preserves100PercentExistingBehaviorWhenForegroundMonitored() {
        val nineNineContinue = sampleOffer(
            appSource = "99",
            isRideOffer = false,
            isContinuePrompt = true,
            allTexts = listOf("Várias solicitações seguidas recusadas", "Continuar aceitando")
        )
        val nineNineOffer = sampleOffer(appSource = "99", isRideOffer = true)
        val uberOffer = sampleOffer(appSource = "UBER", isRideOffer = true)

        assertTrue(
            QuietUberProbeGuard.evaluate(nineNineContinue, quietProbeOnly = false, hasFullscreenNonDriverApp = false, hasUberWindowBounds = false).allowed
        )
        assertTrue(
            QuietUberProbeGuard.evaluate(nineNineOffer, quietProbeOnly = false, hasFullscreenNonDriverApp = false, hasUberWindowBounds = false).allowed
        )
        assertTrue(
            QuietUberProbeGuard.evaluate(uberOffer, quietProbeOnly = false, hasFullscreenNonDriverApp = false, hasUberWindowBounds = false).allowed
        )
        assertTrue(QuietUberProbeGuard.shouldAllowContinuePrompt(hasFullscreenNonDriverApp = false, quietProbeOnly = false))
    }

    @Test
    fun mustUpdateDeferredWhileRideIsOpenAndEnforcedOnceIdle() {
        assertTrue(
            "mustUpdate nunca pode interromper corrida ativa em conta active",
            QuietUberProbeGuard.shouldDeferMustUpdateForActiveRide(mustUpdate = true, accountStatus = "active", hasOpenRide = true)
        )
        assertTrue(
            "mustUpdate nunca pode interromper corrida ativa em conta trial",
            QuietUberProbeGuard.shouldDeferMustUpdateForActiveRide(mustUpdate = true, accountStatus = "trial", hasOpenRide = true)
        )
        assertFalse(
            "Assim que a corrida fecha (ocioso), mustUpdate deve bloquear normalmente",
            QuietUberProbeGuard.shouldDeferMustUpdateForActiveRide(mustUpdate = true, accountStatus = "active", hasOpenRide = false)
        )
        assertFalse(
            "Conta bloqueada/vencida nao usa defer de mustUpdate",
            QuietUberProbeGuard.shouldDeferMustUpdateForActiveRide(mustUpdate = true, accountStatus = "blocked", hasOpenRide = true)
        )
        assertFalse(
            QuietUberProbeGuard.shouldDeferMustUpdateForActiveRide(mustUpdate = false, accountStatus = "active", hasOpenRide = true)
        )
    }

    @Test
    fun motoCooldownRetryTriggersOnlyRightAfterBetaCapture() {
        val secureErr = AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
        val shortErr = AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT

        // BETA desligada (lastBetaScreenshotAtMs == 0L) -> ZERO efeito!
        assertFalse(
            QuietUberProbeGuard.shouldRetryMotoCaptureAfterBetaCooldown(
                nowMs = 10_000L,
                lastBetaScreenshotAtMs = 0L,
                lastErrorCode = shortErr,
                secureWindowErrorCode = secureErr
            )
        )
        // Dentro da janela de 0..1150 ms apos captura BETA -> faz retry curto
        assertTrue(
            QuietUberProbeGuard.shouldRetryMotoCaptureAfterBetaCooldown(
                nowMs = 10_850L,
                lastBetaScreenshotAtMs = 10_000L,
                lastErrorCode = shortErr,
                secureWindowErrorCode = secureErr
            )
        )
        // Fora da janela (> 1150 ms) -> nao faz retry extra
        assertFalse(
            QuietUberProbeGuard.shouldRetryMotoCaptureAfterBetaCooldown(
                nowMs = 11_300L,
                lastBetaScreenshotAtMs = 10_000L,
                lastErrorCode = shortErr,
                secureWindowErrorCode = secureErr
            )
        )
        // Janela protegida (FLAG_SECURE) -> nunca faz retry
        assertFalse(
            QuietUberProbeGuard.shouldRetryMotoCaptureAfterBetaCooldown(
                nowMs = 10_300L,
                lastBetaScreenshotAtMs = 10_000L,
                lastErrorCode = secureErr,
                secureWindowErrorCode = secureErr
            )
        )
    }

    @Test
    fun mergeExclusionVerticalRangeIsIdentityWhenBetaEmptyAndUnionsWhenPresent() {
        assertNull(QuietUberProbeGuard.mergeExclusionVerticalRange(null, emptyList()))
        assertEquals(120..360, QuietUberProbeGuard.mergeExclusionVerticalRange(120..360, emptyList()))
        assertEquals(
            80..220,
            QuietUberProbeGuard.mergeExclusionVerticalRange(null, listOf(OcrRect(16, 80, 1000, 220)))
        )
        assertEquals(
            80..360,
            QuietUberProbeGuard.mergeExclusionVerticalRange(120..360, listOf(OcrRect(16, 80, 1000, 220)))
        )
    }
}
