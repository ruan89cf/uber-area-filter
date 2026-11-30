package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Corridas fantasmas no painel de ganhos, casos reais de 23/11 (#3 "R$ ?" e #21 de R$ 10,70). */
class LedgerFantasmasNov23Test {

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
    }

    private fun screen(
        offer: Boolean = false, rating: Boolean = false, active: Boolean = false, idle: Boolean = false,
        price: Double? = null, fp: String = "", pickup: String = "Rua A", dropoff: String = "Rua B",
        texts: List<String> = emptyList()
    ) = ParsedRideOffer(
        isRideOffer = offer, isContinuePrompt = false, isRatingScreen = rating, ratingPassengerName = null,
        isInActiveRide = active, hasRiskAreaBadge = false, allTexts = texts,
        pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = price,
        pickupDistanceKm = 0.5, dropoffDistanceKm = 2.3, totalDistanceKm = 2.8, pricePerKm = null,
        hourlyRate = if (price != null) 56.0 else null, passengerRating = 4.9, isNewPassenger = false,
        addressCandidates = emptyList(), rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null,
        rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null,
        continueNode = null, continueTapPoint = null, fingerprint = fp, appSource = "99",
        isCancelledScreen = false, isIdleHomeScreen = idle, estimatedPrice = null
    )

    private val log = mutableListOf<String>()

    private fun offerSeen(t: RideLedgerTracker, o: ParsedRideOffer, decision: String, now: Long) {
        t.onScreen(o, now)
        t.onOfferEvaluated(o, decision, 0.39, now)
    }

    // 06:59 a 07:03: a mesma oferta lida primeiro SEM preco e depois COM preco; a corrida #2 foi registrada,
    // terminou, e logo depois da avaliacao a tela de viagem (com o aviso de favoritar mostrando o endereco dela)
    // virou a corrida #3 "R$ ?" com o mesmo embarque e destino.
    @Test
    fun leituraSemPrecoDaMesmaOfertaNaoViraOutraCorrida() {
        val store = FakeStore()
        val t = RideLedgerTracker(store) { log += it }
        val pickup = "Rua Firmino Gameleira, 392, Olaria"
        val dropoff = "Rua Panama, 332, Penha"
        offerSeen(t, screen(offer = true, fp = "sem-preco", pickup = pickup, dropoff = dropoff, price = null), "INSIDE_AREA", 0L)
        offerSeen(t, screen(offer = true, fp = "com-preco", pickup = pickup, dropoff = dropoff, price = 7.40), "INSIDE_AREA", 3_000L)
        t.onScreen(screen(active = true), 12_000L) // aceite no dedo
        assertEquals("a corrida certa entrou", 1, store.rows.size)
        assertEquals(7.40, store.rows.values.first().amount, 0.001)
        t.onScreen(screen(rating = true), 260_000L)
        // logo depois da avaliacao: tela de viagem com o aviso de favoritar mostrando o endereco da corrida que acabou
        t.onScreen(screen(active = true, texts = listOf("Favoritar Monique (Toque p/ salvar)", "G 06:59• 99: Rua Firmino Gamele → Rua", "Panama, 332, Penha")), 265_000L)
        assertEquals("nenhuma corrida fantasma com a leitura sem preco", 1, store.rows.size)
    }

    // 10:31 a 10:41: motorista numa viagem aceita fora do app; uma oferta (R$ 10,70) aparece e some, a tela de
    // viagem volta e o app registrava como "aceite no dedo". A avaliacao das 10:41 era da viagem de antes.
    @Test
    fun ofertaQueApareceDuranteViagemNaoRegistradaNaoVaiParaOsGanhos() {
        val store = FakeStore()
        val t = RideLedgerTracker(store) { log += it }
        t.onScreen(screen(active = true), 0L) // viagem sem registro (aceita fora do app)
        t.onScreen(screen(active = true), 30_000L)
        offerSeen(t, screen(offer = true, fp = "braga", pickup = "Rua Braga, 54, Penha Circular", dropoff = "Stop Time, Avenida Brasil, 6505", price = 10.70), "INTER_ZONE", 52_000L)
        t.onScreen(screen(active = true), 59_000L) // a oferta sumiu e a viagem de antes continua
        assertEquals("voltar para a viagem nao prova o aceite", 0, store.rows.size)
        assertTrue(log.any { it.contains("apareceu durante uma viagem que eu não registrei") })
        t.onScreen(screen(rating = true), 155_000L) // fim da viagem de antes
        t.onScreen(screen(idle = true), 160_000L) // e foi para a tela livre: a oferta nao foi aceita
        assertEquals(0, store.rows.size)
    }

    // Mesmo caso, mas o motorista ACEITOU a oferta na fila: depois da avaliacao, a viagem dela comeca e ai entra.
    @Test
    fun ofertaAceitaNaFilaDuranteViagemNaoRegistradaEntraQuandoAViagemDelaComeca() {
        val store = FakeStore()
        val t = RideLedgerTracker(store) { log += it }
        t.onScreen(screen(active = true), 0L)
        offerSeen(t, screen(offer = true, fp = "braga", pickup = "Rua Braga, 54, Penha Circular", dropoff = "Stop Time, Avenida Brasil, 6505", price = 10.70), "INTER_ZONE", 30_000L)
        t.onScreen(screen(active = true), 37_000L)
        assertEquals(0, store.rows.size)
        t.onScreen(screen(rating = true), 120_000L)
        t.onScreen(screen(active = true, texts = listOf("Rua Braga, 54", "Embarque em 3 min")), 126_000L)
        assertEquals("a corrida aceita na fila entra quando a viagem dela comeca", 1, store.rows.size)
        assertEquals(10.70, store.rows.values.first().amount, 0.001)
    }

    // O que ja funcionava continua: oferta lida com o motorista LIVRE e a tela de viagem logo depois = aceite no dedo
    @Test
    fun aceiteNoDedoComMotoristaLivreContinuaEntrando() {
        val store = FakeStore()
        val t = RideLedgerTracker(store) { log += it }
        t.onScreen(screen(idle = true), 0L)
        offerSeen(t, screen(offer = true, fp = "livre", price = 8.0), "INSIDE_AREA", 10_000L)
        t.onScreen(screen(active = true), 16_000L)
        assertEquals(1, store.rows.size)
    }
}
