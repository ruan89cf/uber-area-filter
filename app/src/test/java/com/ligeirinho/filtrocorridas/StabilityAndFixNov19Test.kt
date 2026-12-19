package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.driver.UberCaptureModule
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.DualRideCoordinator
import com.ligeirinho.filtrocorridas.engine.GeoCandidate
import com.ligeirinho.filtrocorridas.engine.GeoCandidateRules
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Testes das correcoes de estabilidade, OCR, ledger/trava, transito liquido e suporte nacional (19/11). */
class StabilityAndFixNov19Test {

    private class FakeStore : LedgerStore {
        val rows = LinkedHashMap<Long, EarningsStore.Entry>()
        private var next = 1L
        override fun insert(e: EarningsStore.Entry): Long { val id = next++; rows[id] = e.copy(id = id); return id }
        override fun setStatus(id: Long, status: String): Boolean { rows[id] = rows.getValue(id).copy(status = status); return true }
        override fun setMinutes(id: Long, minutes: Double): Boolean { rows[id] = rows.getValue(id).copy(minutes = minutes); return true }
        override fun addOnline(ts: Long, seconds: Long) {}
        override fun countOffer(ts: Long) {}
        override fun countRejected(ts: Long, reasonKeys: List<String>) {}
        override fun countAccepted(ts: Long) {}
        override fun openRidesSince(fromTs: Long) =
            rows.values.filter { it.status == EarningsStore.STATUS_OPEN && it.ts >= fromTs }.sortedBy { it.ts }
        fun status(id: Long) = rows.getValue(id).status
    }

    private fun screen(
        offer: Boolean = false, rating: Boolean = false, active: Boolean = false,
        cancelled: Boolean = false, idle: Boolean = false,
        price: Double? = 12.0, hourly: Double? = 40.0, fp: String = "fp1"
    ) = ParsedRideOffer(
        isRideOffer = offer, isContinuePrompt = false, isRatingScreen = rating, ratingPassengerName = null,
        isInActiveRide = active, hasRiskAreaBadge = false, allTexts = emptyList(),
        pickupAddress = "Rua A, 10", dropoffAddress = "Rua B, 20 $fp", ridePrice = price,
        pickupDistanceKm = 1.0, dropoffDistanceKm = 2.5, totalDistanceKm = 3.5, pricePerKm = 3.4,
        hourlyRate = hourly, passengerRating = 4.9, isNewPassenger = false, addressCandidates = emptyList(),
        rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
        continueTapPoint = null, fingerprint = fp, appSource = "99",
        isCancelledScreen = cancelled, isIdleHomeScreen = idle
    )

    @Test
    fun ninetyNineActiveNavBarIsNeverParsedAsUberOffer() {
        val navLines = listOf(
            "3 min - 1 km",
            "• Chegada prevista 16:14",
            "Pagamento no app",
            "Finalizar corrida"
        ).map { it to null }

        // Modulo Uber puro rejeita barra de navegacao da 99 sem preco/botao Aceitar
        assertNull(UberCaptureModule().parseFromOrderedLines(navLines, 1220, 2712))

        // Roteador duplo reconhece como tela EM_VIAGEM da 99, nunca oferta da Uber
        val dualCfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true)
        val parsed = AppCaptureRouter.parseOrderedLines(navLines, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertNotNull(parsed)
        assertEquals("99", parsed!!.appSource)
        assertFalse(parsed.isRideOffer)
        assertTrue(parsed.isInActiveRide)
    }

    @Test
    fun accentFlickerInOcrProducesSameFingerprint() {
        val base1 = listOf(
            "R$ 14,50", "4,92", "3 min (1,2 km)", "Rua João Rego, 120 - Olaria",
            "8 min (3,1 km)", "Rua São José, 50 - Ramos", "Aceitar"
        ).map { it to null }
        val base2 = listOf(
            "R$ 14,50", "4,92", "3 min (1,2 km)", "Rua Joao Rego, 120 - Olaria",
            "8 min (3,1 km)", "Rua Sao Jose, 50 - Ramos", "Aceitar"
        ).map { it to null }

        val p1 = RideOfferParser.parseFromOrderedLines(base1, null, 1220, 2712, FilterConfig.DEFAULT_REJECT_HINTS, true)
        val p2 = RideOfferParser.parseFromOrderedLines(base2, null, 1220, 2712, FilterConfig.DEFAULT_REJECT_HINTS, true)
        assertTrue(p1.isRideOffer && p2.isRideOffer)
        assertEquals(p1.fingerprint, p2.fingerprint)
    }

    @Test
    fun punctuationAndSpaceFlickerInOcrProducesSameFingerprint() {
        val frame1 = listOf(
            "R$ 5,20", "4,93", "7 min (2,8 km)", "Escola Municipal Presidente Eurico Dutra, Rua Santa Engrácia, S/N - Penha",
            "2 min (714 m)", "Rua Ten. Araquém Batista, 307 , Penha", "Aceitar"
        ).map { it to null }
        val frame2 = listOf(
            "R$ 5,20", "4,93", "7 min (2,8 km)", "Escola Municipal Presidente Eurico Dutra, Rua Santa Engracia, S/N, Penha",
            "2 min (714 m)", "Rua Ten. Araquém Batista, 307, Penha", "Aceitar"
        ).map { it to null }

        val p1 = RideOfferParser.parseFromOrderedLines(frame1, null, 1220, 2712, FilterConfig.DEFAULT_REJECT_HINTS, true)
        val p2 = RideOfferParser.parseFromOrderedLines(frame2, null, 1220, 2712, FilterConfig.DEFAULT_REJECT_HINTS, true)
        assertTrue(p1.isRideOffer && p2.isRideOffer)
        assertEquals("Espaco antes da virgula/hifen nao pode mudar o fingerprint da oferta", p1.fingerprint, p2.fingerprint)
    }

    @Test
    fun searchingAndPostRatingSurveyAreHandledProperly() {
        val searching = listOf("Buscando somente entregas", "Online").map { it to null }
        val idle = RideOfferParser.parseFromOrderedLines(searching, null, 1220, 2712, FilterConfig.DEFAULT_REJECT_HINTS, true)
        assertTrue(idle.isIdleHomeScreen)
        assertFalse(idle.isInActiveRide)

        // Pesquisa pos-avaliacao sobre o mapa nao pode virar EM_VIAGEM (corrida fantasma #82)
        val survey = listOf(
            "Você quer compartilhar algum comentário sobre a plataforma?",
            "Chegada prevista 16:30",
            "Enviar"
        ).map { it to null }
        val sParsed = RideOfferParser.parseFromOrderedLines(survey, null, 1220, 2712, FilterConfig.DEFAULT_REJECT_HINTS, true)
        assertFalse(sParsed.isInActiveRide)
    }

    @Test
    fun acceptingQueuedRideDuringUntrackedActiveRideDoesNotCloseImmediately() {
        val store = FakeStore()
        val t = RideLedgerTracker(store) { }
        val offer2 = screen(offer = true, fp = "queued2", price = 15.0)
        t.onScreen(offer2, 10_000L)
        t.onOfferEvaluated(offer2, "INSIDE_AREA", 0.5, 10_000L)
        // Ja estava em viagem na corrida #1 nao rastreada
        t.onAccepted(offer2, 10_000L, alreadyInActiveRide = true)
        assertEquals(1, store.rows.size)
        val id2 = store.rows.keys.first()

        // Avaliacao da corrida #1 nao fecha a #2 que entrou na fila!
        t.onScreen(screen(rating = true), 15_000L)
        assertEquals(EarningsStore.STATUS_OPEN, store.status(id2))

        // Um quadro OUTRA logo apos a avaliacao nao quebra a dedup
        t.onScreen(screen(), 16_000L)
        t.onScreen(screen(rating = true), 17_000L)
        assertEquals(EarningsStore.STATUS_OPEN, store.status(id2))

        // Depois de rodar a #2, a avaliacao da #2 fecha a #2 corretamente
        t.onScreen(screen(active = true), 30_000L)
        t.onScreen(screen(rating = true), 400_000L)
        assertEquals(EarningsStore.STATUS_DONE, store.status(id2))
    }

    @Test
    fun manualReleaseSuppressesImmediateRelock() {
        val cfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true, dualConflictGuardEnabled = true)
        val c = DualRideCoordinator()
        c.onRideAccepted(screen(offer = true, fp = "A"), cfg, "R$ 10,00", 1_000L)
        val rel = c.releaseManually(nowMs = 5_000L)
        assertNotNull(rel)
        assertTrue(rel!!.unlocked)
        assertNull(c.primaryRide)

        // Logo 2s depois, tela EM_VIAGEM ainda visivel nao retrava sozinha
        val blocked = c.onScreenObserved(screen(active = true), cfg, nowMs = 7_000L)
        assertNull(blocked)
        assertNull(c.primaryRide)

        // Passados 16s da liberacao manual, volta a detectar corrida ativa normalmente
        val relocked = c.onScreenObserved(screen(active = true), cfg, nowMs = 21_000L)
        assertNotNull(relocked)
        assertNotNull(c.primaryRide)
    }

    @Test
    fun trafficSummaryShowsNetHourlyWhenNetRuleActive() {
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = true,
            minHourlyRate = 30.0,
            useNetHourlyRate = true,
            fuelCostEnabled = true,
            fuelPricePerUnit = 6.29,
            kmPerUnit = 35.0,
            trafficCheckEnabled = true
        )
        val offer = screen(offer = true, price = 10.0, hourly = 40.0).copy(
            pickupDistanceKm = 1.5, dropoffDistanceKm = 4.5, totalDistanceKm = 6.0
        )
        val v = TrafficCheck.judge(offer, 22.0, cfg)
        assertFalse(v.passes)
        assertNotNull(v.netHourlyNow)
        assertTrue(v.summary(), v.summary().contains("/h líq."))
    }

    @Test
    fun nationwideZonesAllowNonRjGeocoderCandidates() {
        val spZone = MapZone(
            id = 10L,
            name = "Paulista SP",
            mode = ZoneMode.ALLOWED,
            shape = ZoneShape.CIRCLE,
            centerLat = -23.5614,
            centerLng = -46.6559,
            radiusMeters = 3000.0
        )
        assertFalse(GeoMath.isRioDeJaneiroArea(listOf(spZone)))
        assertTrue(GeoMath.isRioDeJaneiroArea(emptyList()))

        val parts = AddressParser.parse("Avenida Paulista, 1000, Bela Vista, São Paulo")
        val spQuery = parts.canonicalQuery(withNumber = true, restrictToRj = false)!!
        assertTrue(spQuery, spQuery.endsWith("Brasil"))
        assertFalse(spQuery, spQuery.contains("Rio de Janeiro"))

        val cand = GeoCandidate(
            lat = -23.5614,
            lng = -46.6559,
            thoroughfare = "Avenida Paulista",
            subThoroughfare = "1000",
            subLocality = "Bela Vista",
            locality = "São Paulo",
            subAdminArea = "São Paulo",
            adminArea = "São Paulo",
            featureName = "1000",
            addressLine = "Av. Paulista, 1000 - Bela Vista, São Paulo - SP"
        )
        // Com restrictToRj = true (RJ), rejeita SP; com restrictToRj = false (nacional), aceita SP!
        assertNull(GeoCandidateRules.classify(cand, parts, restrictToRj = true))
        assertNotNull(GeoCandidateRules.classify(cand, parts, restrictToRj = false))
    }
}
