package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.FavoriteAddress
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pedido do dono (21/11/2026): "desativar zona, assim o app nao se preocupa com zona, apenas precos —
 * para quem vai para qualquer lugar mas so nao quer precos ruins".
 */
class ZonasDesligadasTest {

    // Zona pequena em Ramos e uma zona PROIBIDA em cima do destino: com as zonas desligadas nenhuma vale
    private val ramos = MapZone(
        id = 1L, name = "Zona 1", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
        centerLat = -22.8495, centerLng = -43.2560, radiusMeters = 300.0
    )
    private val proibida = MapZone(
        id = 2L, name = "Proibida", mode = ZoneMode.BLOCKED, shape = ZoneShape.CIRCLE,
        centerLat = -22.9068, centerLng = -43.1729, radiusMeters = 2000.0
    )

    private fun offer(
        pickup: String = "Rua Uruguai, 300, Tijuca, Rio de Janeiro",
        dropoff: String = "Avenida Rio Branco, 100, Centro, Rio de Janeiro",
        price: Double? = 20.0,
        hourly: Double? = 45.0,
        perKm: Double? = 2.0,
        pickupKm: Double? = 1.2,
        rating: Double? = 4.95,
        texts: List<String> = listOf(pickup, dropoff)
    ) = ParsedRideOffer(
        isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
        isInActiveRide = false, hasRiskAreaBadge = false, allTexts = texts,
        pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = price,
        pickupDistanceKm = pickupKm, dropoffDistanceKm = 8.0, totalDistanceKm = 9.2, pricePerKm = perKm,
        hourlyRate = hourly, passengerRating = rating, isNewPassenger = false, addressCandidates = emptyList(),
        rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
        continueTapPoint = null, fingerprint = "99|$pickup|$dropoff", appSource = "99",
        isCancelledScreen = false, isIdleHomeScreen = false
    )

    private val cfgOff = FilterConfig(
        zonesEnabled = false,
        mapZones = listOf(ramos, proibida),
        filterByHourlyRateEnabled = true, minHourlyRate = 30.0,
        filterByPickupDistEnabled = true, maxPickupDistanceKm = 2.5,
        filterByRatingEnabled = true, minRating = 4.80,
        fuelCostEnabled = false
    )

    /** Conta quantas vezes o app tentou procurar endereco no servidor (com zonas desligadas: nenhuma). */
    private fun evaluator(): Pair<AreaEvaluator, MutableList<String>> {
        val calls = mutableListOf<String>()
        val ev = AreaEvaluator(null)
        ev.remoteGeocoder = { q, _, _ -> calls.add(q); emptyList() }
        return ev to calls
    }

    @Test
    fun `zonas desligadas - fora de todas as zonas e preco bom vira card verde sem buscar endereco`() = runBlocking {
        val (ev, calls) = evaluator()
        val r = ev.evaluate(offer(), cfgOff)
        assertEquals(Decision.INSIDE_AREA, r.decision)
        assertEquals(AreaEvaluator.ZONES_OFF_REASON, r.reason)
        assertTrue("nao procura endereco com as zonas desligadas", calls.isEmpty())
    }

    @Test
    fun `zonas desligadas - zona proibida tambem para de valer`() = runBlocking {
        val (ev, _) = evaluator()
        // destino no centro do Rio, dentro do circulo proibido de 2 km
        val r = ev.evaluate(offer(dropoff = "Praça Floriano, 7, Centro, Rio de Janeiro"), cfgOff)
        assertEquals(Decision.INSIDE_AREA, r.decision)
    }

    @Test
    fun `zonas desligadas - preco ruim continua recusando`() = runBlocking {
        val (ev, _) = evaluator()
        val r = ev.evaluate(offer(hourly = 22.0), cfgOff)
        assertEquals(Decision.OUTSIDE_AREA, r.decision)
        assertTrue(r.reason, r.reason.contains("R$/h"))
    }

    @Test
    fun `zonas desligadas - embarque longe, nota baixa e palavra bloqueada continuam recusando`() = runBlocking {
        val (ev, _) = evaluator()
        assertEquals(Decision.OUTSIDE_AREA, ev.evaluate(offer(pickupKm = 3.4), cfgOff).decision)
        assertEquals(Decision.OUTSIDE_AREA, ev.evaluate(offer(rating = 4.60), cfgOff).decision)
        val bloqueio = cfgOff.copy(blockedKeywords = listOf("rua uranos"))
        val r = ev.evaluate(offer(pickup = "Rua Uranos, 1331, Olaria"), bloqueio)
        assertEquals(Decision.OUTSIDE_AREA, r.decision)
        assertTrue(r.reason, r.reason.contains("Bloqueado"))
    }

    @Test
    fun `zonas ligadas (padrao) - a mesma corrida fora da zona nao vira card verde`() = runBlocking {
        val (ev, _) = evaluator()
        val r = ev.evaluate(offer(), cfgOff.copy(zonesEnabled = true))
        assertFalse(r.decision == Decision.INSIDE_AREA)
    }

    @Test
    fun `zonas desligadas - tela sem R$ por hora, distancia nem endereco nao vira card verde`() = runBlocking {
        val (ev, _) = evaluator()
        // 21/11 00:24: "oferta" lida so com R$ 15,00 virou card verde e foi aceita
        val vazia = offer(pickup = "", dropoff = "", hourly = null, perKm = null, pickupKm = null, texts = listOf("R$ 15,00"))
        val r = ev.evaluate(vazia, cfgOff)
        assertEquals(Decision.UNKNOWN_KEEP, r.decision)
    }

    @Test
    fun `padrao continua com as zonas ligadas`() {
        assertTrue(FilterConfig().zonesEnabled)
    }

    // Correcao do dono (21/11/2026): "com a zona desligada o app nao vai mais aceitar corridas, apenas cancelar as que
    // nao estejam dentro dos parametros... so aceita automaticamente porque o app SABE aonde voce roda e liberou".

    @Test
    fun `zonas desligadas - nunca aceita nem negocia sozinho, mas continua recusando`() {
        val a = FilterConfig(
            zonesEnabled = false, autoAcceptInsideArea = true, autoAcceptInterZone = true,
            autoAcceptInterZoneIds = setOf(1L), autoRejectEnabled = true
        ).forActions()
        assertFalse(a.autoAcceptInsideArea)
        assertFalse(a.autoAcceptInterZone)
        assertFalse(a.canAutoAcceptInterZone(1L))
        assertTrue("recusa automatica continua", a.autoRejectEnabled)
    }

    @Test
    fun `zonas ligadas - aceite automatico fica como o motorista escolheu`() {
        // Com area definida (aqui: ruas liberadas) vale o que o motorista escolheu
        val a = FilterConfig(
            zonesEnabled = true, autoAcceptInsideArea = true, autoRejectEnabled = true,
            allowedKeywords = listOf("rua teste")
        ).forActions()
        assertTrue(a.autoAcceptInsideArea)
        assertTrue(a.autoRejectEnabled)
        // Sem nenhuma zona/rua definida ainda: nao aceita sozinho, mas continua recusando
        val semArea = FilterConfig(zonesEnabled = true, autoAcceptInsideArea = true, autoRejectEnabled = true).forActions()
        assertFalse(semArea.autoAcceptInsideArea)
        assertTrue(semArea.autoRejectEnabled)
    }

    @Test
    fun `pausa - nenhuma acao, com ou sem zonas`() {
        for (zonas in listOf(true, false)) {
            val a = FilterConfig(zonesEnabled = zonas, actionsPaused = true, autoRejectEnabled = true, autoAcceptInsideArea = true).forActions()
            assertFalse(a.autoRejectEnabled)
            assertFalse(a.autoAcceptInsideArea)
        }
    }

    // ------------------------------------------------------------------ endereco dos favoritos

    @Test
    fun `favorito - texto limpo para o mapa`() {
        assertEquals(
            "Rua Sargento Pinto de Oliveira, 50, Ramos, Rio de Janeiro, RJ",
            FavoriteAddress.mapsQuery("99: Rua Srg. Pinto de Oliveira, 50, Ramos")
        )
        // Caxias: nao forca "Rio de Janeiro"
        val cx = FavoriteAddress.mapsQuery("99: Campo Do Arnão, Rua Baltazar da Silveira - Vila Guanabara, Duque de Caxias")
        assertFalse(cx, cx.contains("Rio de Janeiro"))
        assertTrue(cx, cx.endsWith("Duque de Caxias, RJ"))
        assertEquals("Rua Tanagra, 20, Olaria", FavoriteAddress.clean("UBER: Rua Tanagra, 20, Olaria"))
    }

    @Test
    fun `favorito - sem endereco lido nao ganha pino`() {
        assertTrue(FavoriteAddress.isPlaceholder("Embarque registrado às 09:48"))
        assertTrue(FavoriteAddress.isPlaceholder("Destino registrado"))
        assertFalse(FavoriteAddress.isPlaceholder("99: Rua Baltimore, 212, Ramos"))
    }
}
