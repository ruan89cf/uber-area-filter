package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DualRideCoordinator
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes das protecoes de producao (Fases 1-3):
 * - defaults seguros (debug/xray/prints desligados por padrao)
 * - bloqueio de auto-aceite quando criterio habilitado nao foi lido no OCR
 * - coordenador 99+Uber nao permite triplo aceite nem descarta evento de expiracao
 * - falha no banco de ganhos nao interrompe a avaliacao/recusa de ofertas
 */
class ProductionReadinessTest {

    private fun makeOffer(
        appSource: String = "99",
        isRideOffer: Boolean = true,
        isIdleHomeScreen: Boolean = false,
        pickupAddress: String? = null,
        dropoffAddress: String? = null,
        ridePrice: Double? = null,
        pickupDistanceKm: Double? = null,
        dropoffDistanceKm: Double? = null,
        totalDistanceKm: Double? = null,
        pricePerKm: Double? = null,
        hourlyRate: Double? = null,
        passengerRating: Double? = null,
        fingerprint: String = "fp-test",
        allTexts: List<String> = listOfNotNull(pickupAddress, dropoffAddress)
    ) = ParsedRideOffer(
        isRideOffer = isRideOffer,
        isContinuePrompt = false,
        isRatingScreen = false,
        ratingPassengerName = null,
        isInActiveRide = false,
        hasRiskAreaBadge = false,
        allTexts = allTexts,
        pickupAddress = pickupAddress,
        dropoffAddress = dropoffAddress,
        ridePrice = ridePrice,
        pickupDistanceKm = pickupDistanceKm,
        dropoffDistanceKm = dropoffDistanceKm,
        totalDistanceKm = totalDistanceKm,
        pricePerKm = pricePerKm,
        hourlyRate = hourlyRate,
        passengerRating = passengerRating,
        isNewPassenger = false,
        addressCandidates = listOfNotNull(pickupAddress, dropoffAddress),
        rejectNode = null,
        rejectTapPoint = null,
        secondaryRejectTapPoint = null,
        rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false,
        acceptNode = null,
        acceptTapPoint = null,
        continueNode = null,
        continueTapPoint = null,
        fingerprint = fingerprint,
        appSource = appSource,
        isIdleHomeScreen = isIdleHomeScreen
    )

    @Test
    fun primeiroAcessoRespeitaEscolhaDeAcoesSemMudarPrints() {
        val manual = FilterConfig(autoAcceptInterZone = true).withInitialActions(false)
        assertFalse(manual.autoAcceptInsideArea || manual.autoRejectEnabled || manual.autoClickContinueEnabled)
        assertFalse(manual.autoAcceptInterZone || manual.saveRideScreenshotsEnabled)
        val automatic = manual.copy(saveRideScreenshotsEnabled = true).withInitialActions(true)
        assertTrue(automatic.autoAcceptInsideArea && automatic.autoRejectEnabled && automatic.autoClickContinueEnabled)
        assertTrue(automatic.saveRideScreenshotsEnabled)
        assertFalse(automatic.forActions().autoAcceptInsideArea)
    }

    @Test
    fun defaultsDeProducaoVemDesligados() {
        val cfg = FilterConfig()
        assertFalse("debugMode deve vir desligado em producao", cfg.debugMode)
        assertFalse("xrayDiagnosticEnabled deve vir desligado em producao", cfg.xrayDiagnosticEnabled)
        assertFalse("saveRideScreenshotsEnabled deve vir desligado em producao", cfg.saveRideScreenshotsEnabled)
    }

    @Test
    fun criterioLigadoComMetricaAusenteMarcaMissingEnabledFilter() = runBlocking {
        val evaluator = AreaEvaluator()
        val cfg = FilterConfig(
            zonesEnabled = true,
            allowedKeywords = listOf("Rua Pirangi"),
            trustedStreets = listOf("Rua Pirangi"),
            filterByHourlyRateEnabled = true,
            minHourlyRate = 30.0,
            filterByPricePerKmEnabled = true,
            minPricePerKm = 1.5,
            filterByPickupDistEnabled = true,
            maxPickupDistanceKm = 2.0,
            filterByTotalDistEnabled = true,
            maxTotalDistanceKm = 10.0,
            filterByMinPriceEnabled = true,
            minRidePrice = 10.0,
            filterByRatingEnabled = true,
            minRating = 4.7
        )
        val offerMissingAllMetrics = makeOffer(
            appSource = "99",
            pickupAddress = "Rua Pirangi, 100 - Olaria",
            dropoffAddress = "Rua Pirangi, 250 - Olaria"
        )
        val res = evaluator.evaluate(offerMissingAllMetrics, cfg)
        assertEquals(Decision.INSIDE_AREA, res.decision)
        assertTrue("deve sinalizar criterios nao lidos para impedir auto-aceite cego", res.hasMissingEnabledFilter)
        assertTrue(res.missingEnabledFilters.contains("R$/h"))
        assertTrue(res.missingEnabledFilters.contains("R$/km"))
        assertTrue(res.missingEnabledFilters.contains("Dist. embarque"))
        assertTrue(res.missingEnabledFilters.contains("KM total"))
        assertTrue(res.missingEnabledFilters.contains("Valor"))
        assertTrue(res.missingEnabledFilters.contains("Nota"))

        val completeOffer = offerMissingAllMetrics.copy(
            ridePrice = 15.0,
            hourlyRate = 45.0,
            pricePerKm = 2.5,
            pickupDistanceKm = 0.8,
            dropoffDistanceKm = 5.2,
            totalDistanceKm = 6.0,
            passengerRating = 4.95
        )
        val okRes = evaluator.evaluate(completeOffer, cfg)
        assertEquals(Decision.INSIDE_AREA, okRes.decision)
        assertFalse("com todas as metricas lidas nao deve sinalizar ausencia", okRes.hasMissingEnabledFilter)
        assertTrue(okRes.missingEnabledFilters.isEmpty())
    }

    @Test
    fun dualCoordinatorBloqueiaTerceiraCorridaQuandoFilaJaEstaOcupada() {
        val coord = DualRideCoordinator()
        val cfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true, dualConflictGuardEnabled = true)
        val offer1 = makeOffer(appSource = "99", pickupAddress = "Rua A, 10", dropoffAddress = "Rua B, 20")
        val offer2 = makeOffer(appSource = "99", pickupAddress = "Rua C, 30", dropoffAddress = "Rua D, 40")
        val offer3 = makeOffer(appSource = "99", pickupAddress = "Rua E, 50", dropoffAddress = "Rua F, 60")

        val t0 = 1_000_000L
        coord.onRideAccepted(offer1, cfg, "R$ 15,00", t0)
        val dec2 = coord.evaluateOfferConflict(offer2, cfg)
        assertEquals(DualRideCoordinator.ConflictAction.ALLOW_AS_SEQUENTIAL, dec2.action)

        coord.onRideAccepted(offer2, cfg, "R$ 18,00", t0 + 10_000L)
        assertNotNull(coord.queuedRide)

        val dec3 = coord.evaluateOfferConflict(offer3, cfg)
        assertEquals(DualRideCoordinator.ConflictAction.BLOCK_AUTO_ACCEPT_ONLY, dec3.action)
    }

    @Test
    fun dualCoordinatorDevolveEventoQuandoTravaExpiraApos90Min() {
        val coord = DualRideCoordinator()
        val cfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true, dualConflictGuardEnabled = true)
        val offer1 = makeOffer(appSource = "UBER", pickupAddress = "Av Brasil, 101", dropoffAddress = "Rua X, 20")
        val t0 = 1_000_000L
        coord.onRideAccepted(offer1, cfg, "R$ 22,00", t0)

        val idle = makeOffer(appSource = "99", isRideOffer = false, isIdleHomeScreen = true)
        val evt = coord.onScreenObserved(idle, cfg, t0 + 95 * 60_000L)
        assertNotNull("evento de expiracao nao pode ser descartado", evt)
        assertTrue(evt!!.unlocked)
        assertEquals(null, coord.primaryRide)
    }

    @Test
    fun ledgerTrackerNaoQuebraQuandoBancoLancaErro() {
        val failingStore = object : LedgerStore {
            override fun insert(e: EarningsStore.Entry): Long = throw IllegalStateException("disk full")
            override fun setStatus(id: Long, status: String): Boolean = throw IllegalStateException("disk full")
            override fun setMinutes(id: Long, minutes: Double): Boolean = throw IllegalStateException("disk full")
            override fun addOnline(ts: Long, seconds: Long) = throw IllegalStateException("disk full")
            override fun countOffer(ts: Long) = throw IllegalStateException("disk full")
            override fun countRejected(ts: Long, reasonKeys: List<String>) = throw IllegalStateException("disk full")
            override fun countAccepted(ts: Long) = throw IllegalStateException("disk full")
            override fun openRidesSince(fromTs: Long): List<EarningsStore.Entry> = throw IllegalStateException("disk full")
        }
        val tracker = RideLedgerTracker(failingStore) {}
        val offer = makeOffer(
            appSource = "99",
            ridePrice = 12.0,
            hourlyRate = 36.0,
            pickupAddress = "Rua A",
            dropoffAddress = "Rua B",
            fingerprint = "fp-err-1"
        )
        tracker.onOfferEvaluated(offer, "OUTSIDE_AREA", 1.2, 1_000_000L)
        tracker.onAutoRejected(offer, "R$/h baixo", 1_000_500L)
    }
}
