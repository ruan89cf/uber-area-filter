package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.BlockStreet
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoFix
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.StreetKnowledge
import com.ligeirinho.filtrocorridas.engine.StreetLookup
import com.ligeirinho.filtrocorridas.engine.StreetScope
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item 0 (dono, 05/12/2026): rua interna vale so no BLOCO de zonas onde ela e interna.
 * Caso real (backup de 04/12): "Avenida Brasil" e interna na zona CAXIAS e so divisa nas Zonas 1 e 2 do Rio.
 * Card "Avenida Brasil, 7600 - Ramos" (sem cidade) virava rua interna pela CAXIAS e, com o aceite automatico
 * ligado, podia aceitar sozinho. Zonas encostadas (Zona 1 + Zona 4) contam como um bloco so.
 */
class ZoneBlocksItem0Test {

    // Bloco do Rio: Zona 1 (Ramos) e Zona 4 encostadas pela linha lng -43.24
    private val zona1 = MapZone(
        id = 1L, name = "Zona 1", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
        points = listOf(-22.86 to -43.26, -22.86 to -43.24, -22.84 to -43.24, -22.84 to -43.26)
    )
    private val zona4 = MapZone(
        id = 4L, name = "Zona 4", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
        points = listOf(-22.86 to -43.24, -22.86 to -43.22, -22.84 to -43.22, -22.84 to -43.24)
    )
    // CAXIAS: circulo de 5 km em Duque de Caxias (~3 km da Zona 1)
    private val caxias = MapZone(
        id = 7L, name = "CAXIAS", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
        centerLat = -22.775, centerLng = -43.293, radiusMeters = 5000.0
    )
    private val zones = listOf(zona1, zona4, caxias)

    private fun index(z: MapZone, internal: List<String>, touchingOnly: List<String> = emptyList()) =
        z.id to ZoneStreetIndex(
            zoneId = z.id, geometryHash = GeoMath.indexKeyFor(z, zones), complete = true,
            internalStreets = internal, touchingStreets = internal + touchingOnly, builtAtMs = 1L
        )

    // Como no celular (backup de 04/12): regra antiga "Av. Brasil so lado impar" desligada
    private val cfg = FilterConfig(
        filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false,
        avBrasilOddSideOnly = false,
        mapZones = zones,
        streetIndex = mapOf(
            // Felisbelo Freire cruza a costura Zona 1 | Zona 4 (interna nas duas)
            index(
                zona1,
                listOf("Rua Felisbelo Freire", "Rua Bariri", "Rua Santiago", "Rua Mista", "Rua João Santana", "Praça Santa Luzia"),
                listOf("Avenida Brasil")
            ),
            index(zona4, listOf("Rua Felisbelo Freire"), listOf("Rua Mista")),
            index(caxias, listOf("Avenida Brasil", "Rua Santiago", "Rua Doutor Laureano", "Rua Santana", "Rua Santa Luzia"))
        )
    )

    private fun offer(pickup: String, dropoff: String) = ParsedRideOffer(
        isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
        isInActiveRide = false, hasRiskAreaBadge = false, allTexts = listOf(pickup, dropoff),
        pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = 10.0,
        pickupDistanceKm = 1.0, dropoffDistanceKm = 3.0, totalDistanceKm = 4.0, pricePerKm = 2.5,
        hourlyRate = 40.0, passengerRating = 4.9, isNewPassenger = false, addressCandidates = emptyList(),
        rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
        continueTapPoint = null, fingerprint = "99|$pickup|$dropoff", appSource = "99",
        isCancelledScreen = false, isIdleHomeScreen = false
    )

    private val insideDropoff = "Rua Bariri, 100 - Olaria"

    private fun evaluatorWith(vararg answers: Pair<String, List<RemoteGeoHit>?>): Pair<AreaEvaluator, MutableList<String>> {
        val calls = mutableListOf<String>()
        val ev = AreaEvaluator(null)
        ev.remoteGeocoder = { q, _, _ ->
            calls.add(q)
            answers.firstOrNull { q.contains(it.first) }?.second ?: emptyList()
        }
        return ev to calls
    }

    private fun ramosHit(street: String, number: String?, lat: Double, lng: Double, type: String = "PointAddress") =
        RemoteGeoHit(lat, lng, street, number, "Ramos", null, "Rio de Janeiro", "RJ", type)

    // ------------------------------------------------------------------ blocos
    @Test
    fun touchingZonesFormOneBlockAndFarZonesStayApart() {
        assertEquals(0.0, GeoMath.zoneGapMeters(zona1, zona4), 0.01)
        assertTrue(GeoMath.zoneGapMeters(zona1, caxias) > 2000.0)
        assertEquals(listOf(listOf(zona1, zona4), listOf(caxias)), GeoMath.zoneBlocks(zones))

        // Desenhadas a mao: 20 m de fresta ainda e o mesmo bloco; 40 m ja separa
        val dLng20 = 20.0 / (111_320.0 * kotlin.math.cos(Math.toRadians(-22.85)))
        val near = zona4.copy(id = 5L, points = zona4.points.map { (la, ln) -> la to ln + dLng20 })
        val far = zona4.copy(id = 6L, points = zona4.points.map { (la, ln) -> la to ln + 2 * dLng20 })
        assertEquals(20.0, GeoMath.zoneGapMeters(zona1, near), 0.5)
        assertEquals(1, GeoMath.zoneBlocks(listOf(zona1, near)).size)
        assertEquals(2, GeoMath.zoneBlocks(listOf(zona1, far)).size)

        // Circulos: 20 m entre as bordas = mesmo bloco
        val c1 = caxias.copy(id = 8L, centerLat = -22.70, centerLng = -43.30, radiusMeters = 1000.0)
        val c2 = c1.copy(id = 9L, centerLat = -22.70 + 2020.0 / 110_574.0)
        assertEquals(20.0, GeoMath.zoneGapMeters(c1, c2), 0.5)
        assertEquals(1, GeoMath.zoneBlocks(listOf(c1, c2)).size)
        // Circulo x poligono
        assertTrue(GeoMath.zoneGapMeters(c1, zona1) > 10_000.0)
    }

    // ------------------------------------------------------------------ o caso real (Av. Brasil de Caxias)
    @Test
    fun caxiasAvenidaBrasilNoLongerApprovesARamosCardByName() = runBlocking {
        // Sem nenhum mapa achar o numero: antes INSIDE pelo nome (CAXIAS); agora o motorista decide
        val res = AreaEvaluator(null).evaluate(offer("Avenida Brasil, 7600 - Ramos", insideDropoff), cfg)
        assertNotEquals(res.reason, Decision.INSIDE_AREA, res.decision)
        assertEquals(res.reason, Decision.UNCERTAIN, res.decision)
        assertTrue(res.reason, res.reason.contains("nº 7600 não achado no mapa"))

        // Sem numero
        val noNumber = AreaEvaluator(null).evaluate(offer("Avenida Brasil - Ramos", insideDropoff), cfg)
        assertEquals(noNumber.reason, Decision.UNCERTAIN, noNumber.decision)
        assertTrue(noNumber.reason, noNumber.reason.contains("mesmo nome em outra zona"))
    }

    @Test
    fun ramosNumberNearTheBorderIsBorderNotInternalStreet() = runBlocking {
        // A AWS acha o 7600 a 10 m por dentro da Zona 1: no bloco do Rio a Av. Brasil e divisa -> incerto.
        // (Antes: rua interna pela CAXIAS -> dentro, e a AWS nem era consultada.)
        val tenMetersIn = -22.86 + 10.0 / 110_574.0
        val (ev, calls) = evaluatorWith("Brasil" to listOf(ramosHit("Avenida Brasil", "7600", tenMetersIn, -43.25)))
        val res = ev.evaluate(offer("Avenida Brasil, 7600 - Ramos", insideDropoff), cfg)
        assertEquals(res.reason, Decision.UNCERTAIN, res.decision)
        assertTrue(res.reason, res.reason.contains("na divisa"))
        assertEquals(1, calls.size)
        // Rua interna do proprio bloco (destino) continua sem gastar busca na AWS
        assertFalse(calls.any { it.contains("Bariri") })
    }

    // ------------------------------------------------------------------ o que nao pode mudar
    @Test
    fun streetCrossingTheSeamBetweenTouchingZonesStillApprovesByName() = runBlocking {
        val res = AreaEvaluator(null).evaluate(offer("Rua Felisbelo Freire, 50 - Ramos", insideDropoff), cfg)
        assertEquals(res.reason, Decision.INSIDE_AREA, res.decision)
    }

    @Test
    fun internalInOneZoneAndBorderInAnotherOfTheSameBlockIsBorder() = runBlocking {
        val res = AreaEvaluator(null).evaluate(offer("Rua Mista, 10 - Ramos", insideDropoff), cfg)
        assertEquals(res.reason, Decision.UNCERTAIN, res.decision)
        assertTrue(res.reason, res.reason.contains("nº 10 não achado no mapa"))
    }

    @Test
    fun sameInternalNameInTwoBlocksNeedsTheMap() = runBlocking {
        // Rua Santiago: interna na Zona 1 e na CAXIAS. Sem ponto no mapa: o motorista decide
        val noMap = AreaEvaluator(null).evaluate(offer("Rua Santiago, 30 - Ramos", insideDropoff), cfg)
        assertEquals(noMap.reason, Decision.UNCERTAIN, noMap.decision)
        // A AWS acha a rua em Ramos, dentro da Zona 1: vale o bloco do Rio, onde ela e interna -> dentro
        val (ev, _) = evaluatorWith("Santiago" to listOf(ramosHit("Rua Santiago", null, -22.85, -43.25, "Street")))
        val res = ev.evaluate(offer("Rua Santiago - Ramos", insideDropoff), cfg)
        assertEquals(res.reason, Decision.INSIDE_AREA, res.decision)
    }

    @Test
    fun onlyTheSameNameInAnotherBlockCountsNotASimilarOne() = runBlocking {
        // "Rua Santana" (CAXIAS) e so parecida com "Rua João Santana" (Zona 1): outra rua, continua aprovando pelo nome
        val similar = AreaEvaluator(null).evaluate(offer("Rua João Santana, 20 - Ramos", insideDropoff), cfg)
        assertEquals(similar.reason, Decision.INSIDE_AREA, similar.decision)
        // "Rua Santa Luzia" (CAXIAS) e o mesmo nome da "Praça Santa Luzia" (Zona 1), so muda o tipo: sem ponto, incerto
        val sameName = AreaEvaluator(null).evaluate(offer("Praça Santa Luzia, 10 - Ramos", insideDropoff), cfg)
        assertEquals(sameName.reason, Decision.UNCERTAIN, sameName.decision)
    }

    // ------------------------------------------------------------------ a regra pura (StreetScope)
    private val rio = listOf(zona1, zona4)
    private val cx = listOf(caxias)
    private fun street(at: Pair<Double, Double>, p: FixPrecision = FixPrecision.STREET, rejectOnly: Boolean = false) =
        GeoFix(at.first, at.second, p, rejectOnly = rejectOnly)
    private val ramosPoint = -22.85 to -43.25
    private val caxiasPoint = -22.775 to -43.293

    @Test
    fun mapPointPicksTheBlockAndItsList() {
        // Rua so interna na CAXIAS; o ponto caiu em Ramos, cujo bloco nao lista a rua -> "fora da lista"
        val onlyCaxias = StreetLookup(
            listOf(BlockStreet(rio, null), BlockStreet(cx, StreetKnowledge.INTERNAL, caxias, "Rua X"))
        )
        assertEquals(StreetKnowledge.NOT_IN_ZONE, StreetScope.resolve(onlyCaxias, listOf(street(ramosPoint)), emptyList()).evidence.knowledge)
        // Ponto na CAXIAS -> interna
        assertEquals(StreetKnowledge.INTERNAL, StreetScope.resolve(onlyCaxias, listOf(street(caxiasPoint)), emptyList()).evidence.knowledge)
        // Sem ponto e so um bloco lista a rua -> interna
        assertEquals(StreetKnowledge.INTERNAL, StreetScope.resolve(onlyCaxias, emptyList(), emptyList()).evidence.knowledge)
        // Ponto "so para recusar" (bairro divergente) nao escolhe bloco
        assertEquals(
            StreetKnowledge.INTERNAL,
            StreetScope.resolve(onlyCaxias, listOf(street(ramosPoint, rejectOnly = true)), emptyList()).evidence.knowledge
        )
        // Ponto a mais de 2,5 km de todos os blocos nao escolhe bloco (vale a regra sem ponto)
        val farAway = -22.95 to -43.40
        assertEquals(StreetKnowledge.INTERNAL, StreetScope.resolve(onlyCaxias, listOf(street(farAway)), emptyList()).evidence.knowledge)
        // Pontos em blocos diferentes: incerto (divisa)
        val split = StreetScope.resolve(onlyCaxias, listOf(street(ramosPoint), street(caxiasPoint)), emptyList()).evidence
        assertEquals(StreetKnowledge.TOUCHES, split.knowledge)
        assertTrue(split.sameNameElsewhere)
        // ...a nao ser que a rua seja interna nos dois blocos: dentro de qualquer jeito
        val internalInBoth = StreetLookup(
            listOf(
                BlockStreet(rio, StreetKnowledge.INTERNAL, zona1, "Rua Santiago"),
                BlockStreet(cx, StreetKnowledge.INTERNAL, caxias, "Rua Santiago")
            )
        )
        assertEquals(
            StreetKnowledge.INTERNAL,
            StreetScope.resolve(internalInBoth, listOf(street(ramosPoint), street(caxiasPoint)), emptyList()).evidence.knowledge
        )
        // Sem ponto, o mesmo nome interno em dois blocos fica incerto
        assertEquals(StreetKnowledge.TOUCHES, StreetScope.resolve(internalInBoth, emptyList(), emptyList()).evidence.knowledge)

        // Nome so parecido no outro bloco: sem ponto, vale o bloco que tem o mesmo nome
        val withSimilar = StreetLookup(
            listOf(
                BlockStreet(rio, StreetKnowledge.TOUCHES, zona1, "Rua Parecida", sameName = false),
                BlockStreet(cx, StreetKnowledge.INTERNAL, caxias, "Rua X")
            )
        )
        assertEquals(StreetKnowledge.INTERNAL, StreetScope.resolve(withSimilar, emptyList(), emptyList()).evidence.knowledge)
        // So nomes parecidos (nenhum igual): divisa, como antes
        val onlySimilar = StreetLookup(listOf(BlockStreet(rio, StreetKnowledge.TOUCHES, zona1, "Rua Parecida", sameName = false)))
        assertEquals(StreetKnowledge.TOUCHES, StreetScope.resolve(onlySimilar, emptyList(), emptyList()).evidence.knowledge)
    }

    @Test
    fun cardBairroFarFromTheBlockIsAHomonymWithoutAMapPoint() {
        val onlyCaxias = StreetLookup(
            listOf(BlockStreet(rio, null), BlockStreet(cx, StreetKnowledge.INTERNAL, caxias, "Rua X"))
        )
        val parts = AddressParser.parse("Rua X, Penha")
        // Bairro do card em Ramos/Penha (~4 km da borda da CAXIAS): e outra Rua X
        val far = StreetScope.resolve(onlyCaxias, emptyList(), listOf(ramosPoint))
        assertTrue(far.homonym)
        val v = LocationRules.decide(parts, far.evidence, emptyList(), zones, emptyList(), homonymSuspected = far.homonym)
        assertEquals(AreaVerdictKind.UNCERTAIN, v.kind)
        assertTrue(v.reason, v.reason.contains("homônima"))
        // Bairro dentro da CAXIAS: aprova pelo nome
        val near = StreetScope.resolve(onlyCaxias, emptyList(), listOf(caxiasPoint))
        assertFalse(near.homonym)
        assertEquals(
            AreaVerdictKind.INSIDE,
            LocationRules.decide(parts, near.evidence, emptyList(), zones, emptyList(), homonymSuspected = near.homonym).kind
        )
    }

    @Test
    fun trustedStreetAndKeywordListKeepWorking() {
        val none = StreetLookup(listOf(BlockStreet(rio, null), BlockStreet(cx, null)), trustedName = "Rua Confiavel")
        assertEquals(StreetKnowledge.TRUSTED, StreetScope.resolve(none, emptyList(), emptyList()).evidence.knowledge)
        val keyword = StreetLookup(listOf(BlockStreet(rio, null)), keywordName = "Rua Manual")
        assertEquals(StreetKnowledge.TOUCHES, StreetScope.resolve(keyword, emptyList(), emptyList()).evidence.knowledge)
        val unknown = StreetLookup(listOf(BlockStreet(rio, null)), noneKnowledge = StreetKnowledge.NOT_IN_ZONE)
        assertEquals(StreetKnowledge.NOT_IN_ZONE, StreetScope.resolve(unknown, emptyList(), emptyList()).evidence.knowledge)
        assertEquals(StreetKnowledge.UNKNOWN, StreetScope.resolve(StreetLookup.NO_STREET, emptyList(), emptyList()).evidence.knowledge)
    }
}
