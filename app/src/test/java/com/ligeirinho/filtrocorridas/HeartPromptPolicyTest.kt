package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.HeartPromptPolicy
import com.ligeirinho.filtrocorridas.engine.HeartPromptPolicy.Action
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartPromptPolicyTest {

    private fun screen(
        isOffer: Boolean = false,
        isRating: Boolean = false,
        isActive: Boolean = false,
        isIdle: Boolean = false,
        isCancelled: Boolean = false,
        isContinue: Boolean = false,
        appSource: String = "99"
    ) = ParsedRideOffer(
        isRideOffer = isOffer,
        isContinuePrompt = isContinue,
        isRatingScreen = isRating,
        ratingPassengerName = if (isRating) "Pedro" else null,
        isInActiveRide = isActive,
        hasRiskAreaBadge = false,
        allTexts = emptyList(),
        pickupAddress = null,
        dropoffAddress = null,
        ridePrice = null,
        pickupDistanceKm = null,
        dropoffDistanceKm = null,
        totalDistanceKm = null,
        pricePerKm = null,
        hourlyRate = null,
        passengerRating = null,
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
        fingerprint = "",
        appSource = appSource,
        isCancelledScreen = isCancelled,
        isIdleHomeScreen = isIdle
    )

    @Test
    fun ratingPromptOpensOnceAndHidesImmediatelyOnIdleHomeScreen() {
        val policy = HeartPromptPolicy()

        assertEquals(Action.SHOW_RATING, policy.onScreenParsed(screen(isRating = true), 1_000L))
        assertTrue(policy.isRatingPromptVisible())

        // Ainda na mesma tela de avaliacao: apenas renova watchdog, nao reabre
        assertEquals(Action.RENEW_RATING_WATCHDOG, policy.onScreenParsed(screen(isRating = true), 1_600L))

        // Motorista finalizou a avaliacao e voltou para a tela livre (TELA_LIVRE): some IMEDIATAMENTE
        assertEquals(Action.HIDE, policy.onScreenParsed(screen(isIdle = true), 2_150L))
        assertFalse(policy.isVisible)
        assertFalse(policy.isRatingPromptVisible())

        // Proxima leitura em tela livre nao dispara nada
        assertEquals(Action.NONE, policy.onScreenParsed(screen(isIdle = true), 2_900L))
    }

    @Test
    fun ratingPromptHidesImmediatelyWhenEnteringNextQueuedRide() {
        val policy = HeartPromptPolicy()

        assertEquals(Action.SHOW_RATING, policy.onScreenParsed(screen(isRating = true), 1_000L))
        // Entrou direto na proxima corrida da fila (EM_VIAGEM): some na hora para nao tampar o GPS
        assertEquals(Action.HIDE, policy.onScreenParsed(screen(isActive = true), 1_600L))
        assertFalse(policy.isVisible)
    }

    @Test
    fun ratingPromptHidesQuicklyOnUnrecognizedScreenWithoutSingleFrameFlicker() {
        val policy = HeartPromptPolicy()

        assertEquals(Action.SHOW_RATING, policy.onScreenParsed(screen(isRating = true), 1_000L))
        // Um frame isolado < 1s nao pisca
        assertEquals(Action.NONE, policy.onScreenParsed(null, 1_550L))
        assertTrue(policy.isVisible)
        // Apos >= 1s fora da tela de avaliacao: esconde rapidamente
        assertEquals(Action.HIDE, policy.onScreenParsed(null, 2_100L))
        assertFalse(policy.isVisible)
    }

    @Test
    fun ratingPromptDoesNotReopenInLoopOnSameRatingScreenAfterCloseOrTimeout() {
        val policy = HeartPromptPolicy()

        assertEquals(Action.SHOW_RATING, policy.onScreenParsed(screen(isRating = true), 0L))
        // Usuario fechou no botao X
        policy.onUserDismissed()
        assertFalse(policy.isVisible)
        // Continua na mesma tela de avaliacao: NAO reabre
        assertEquals(Action.NONE, policy.onScreenParsed(screen(isRating = true), 7_000L))
        assertFalse(policy.isVisible)

        // Saiu da avaliacao -> liberou para a proxima corrida
        assertEquals(Action.NONE, policy.onScreenParsed(screen(isIdle = true), 8_000L))
        // Proxima corrida finalizada abre normalmente
        assertEquals(Action.SHOW_RATING, policy.onScreenParsed(screen(isRating = true), 60_000L))
        assertTrue(policy.isVisible)

        // Se ficar parado 12s na mesma avaliacao, atinge teto maximo e fecha sem reabrir
        assertEquals(Action.HIDE, policy.onScreenParsed(screen(isRating = true), 72_000L))
        assertEquals(Action.NONE, policy.onScreenParsed(screen(isRating = true), 73_000L))
    }

    @Test
    fun manualLongPressStaysVisibleOnIdleAndActiveRideButHidesOnOfferOrAppLeave() {
        val policy = HeartPromptPolicy()

        policy.onManualOpen()
        assertTrue(policy.isVisible)
        assertFalse(policy.isFromRating)
        assertFalse(policy.isRatingPromptVisible())

        // Em tela livre ou em viagem, continua visivel para dar tempo de tocar em Favoritar ou Bug
        assertEquals(Action.NONE, policy.onScreenParsed(screen(isIdle = true), 1_800L))
        assertEquals(Action.NONE, policy.onScreenParsed(screen(isActive = true), 2_600L))
        assertTrue(policy.isVisible)

        // Chegou oferta nova -> some imediatamente
        assertEquals(Action.HIDE, policy.onScreenParsed(screen(isOffer = true), 3_200L))
        assertFalse(policy.isVisible)

        // Outro teste: sair do app monitorado tambem esconde imediatamente
        policy.onManualOpen()
        assertEquals(Action.HIDE, policy.onMonitoredAppLeft())
        assertFalse(policy.isVisible)
    }

    @Test
    fun tappedFavoriteKeepsBriefFeedbackOnIdleButStillHidesImmediatelyOnOffer() {
        val policy = HeartPromptPolicy()

        assertEquals(Action.SHOW_RATING, policy.onScreenParsed(screen(isRating = true), 1_000L))
        policy.onUserActionTapped(2_000L)

        // Motorista tocou em Favoritar e 400ms depois saiu para a tela livre: mantem confirmacao breve
        assertEquals(Action.NONE, policy.onScreenParsed(screen(isIdle = true), 2_400L))
        assertTrue(policy.isVisible)

        // Mas se tocar uma oferta durante essa confirmacao, some na hora
        assertEquals(Action.HIDE, policy.onScreenParsed(screen(isOffer = true), 2_700L))
        assertFalse(policy.isVisible)
    }
}
