package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DropoffHint
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoCandidateRules
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.MunicipalityResolver
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.PickupHint
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.StreetEvidence
import com.ligeirinho.filtrocorridas.engine.StreetKnowledge
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plano da outra IA (AVALIACAO_ENDERECOS_IA2.md), concluido em 20/11/2026:
 * cidade certa (sem chutar "Rio de Janeiro"), bairro divergente ("recusar e aceitar com prova", escolha do dono),
 * prova de distancia do destino, correcoes de leitura e indice de ruas sem cascata.
 */
class EnderecosIA2Test {

    // ------------------------------------------------------------------ leitura do endereco
    @Test
    fun parserFixesFromTheSecondReview() {
        assertEquals("soldado paiva", AddressParser.streetKeyOf("Rua Sd. Paiva")!!.core)
        assertTrue(AddressParser.streetKeyOf("Av. Pastor Martin Luther King Jr.")!!.core.endsWith("junior"))
        assertEquals("Avenida Itaóca", AddressParser.parse("Avenida lItaóca, 100, Bonsucesso").streetRaw)
        assertEquals("98", AddressParser.parse("Rua Frei Caneca, NP 98 - Jardim Gramacho").number)
        assertNull(AddressParser.parse("Rodovia Washington Luiz, S/NP").number)
        val range = AddressParser.parse("Rua Cassiporé, 423-491 - Jardim Olavo Bilac")
        assertNotNull(range.number)
        assertEquals(68, range.numberRangeSpan)
        val mid = AddressParser.parse("Estrada do Itararé 329 Complexo do Alemão - Ramos")
        assertEquals("329", mid.number)
        assertEquals("estrada", mid.street!!.type)
        val noType = AddressParser.parse("Delfim Carlos, 350, Olaria")
        assertNotNull(noType.street)
        assertEquals("350", noType.number)
        val noise = AddressParser.parse("OÁrea de risco Rua João Romariz, 356")
        assertEquals("Rua João Romariz", noise.streetRaw)
        assertEquals("356", noise.number)
        assertEquals("duque de caxias", AddressParser.parse("AmorSaúde Duque de Caxias Centro, Avenida Pres. Vargas, 223 - Centro").city)
        // Lugar (nao e rua sem tipo)
        assertNull(AddressParser.parse("Parque Ari Barroso, 447").street)
    }

    // ------------------------------------------------------------------ cidade padrao
    private val olaria = MapZone(
        id = 1L, name = "Olaria", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
        centerLat = -22.845, centerLng = -43.266, radiusMeters = 1500.0
    )
    private val caxias = MapZone(
        id = 4L, name = "Caxias", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
        centerLat = -22.775, centerLng = -43.293, radiusMeters = 3000.0
    )

    @Test
    fun defaultCityComesFromTheZoneNearTheDriver() = runBlocking {
        assertEquals("Rio de Janeiro", MunicipalityResolver.rjMetroCityAt(-22.845, -43.266))
        assertEquals("Duque de Caxias", MunicipalityResolver.rjMetroCityAt(-22.767, -43.297))
        // Zonas no Rio e em Caxias, sem GPS: nao chuta
        assertNull(MunicipalityResolver.resolveDefaultCity(listOf(olaria, caxias), null))
        // Motorista em Caxias: cidade de Caxias
        assertEquals("Duque de Caxias", MunicipalityResolver.resolveDefaultCity(listOf(olaria, caxias), -22.770 to -43.295))
        // So zonas do Rio: Rio
        assertEquals("Rio de Janeiro", MunicipalityResolver.resolveDefaultCity(listOf(olaria), null))
        // Busca sem cidade no card usa a cidade padrao (antes ia sempre "Rio de Janeiro")
        val q = AddressParser.parse("Avenida Pres. Vargas, 223, Centro").canonicalQuery(true, true, "Duque de Caxias")
        assertTrue(q, q!!.contains("Duque de Caxias") && !q.contains("Rio de Janeiro"))
    }

    // ------------------------------------------------------------------ bairro divergente (escolha do dono)
    private val uranos = RemoteGeoHit(-22.87115, -43.25433, "Rua Uranos", "263", "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointAddress")

    @Test
    fun divergentBairroNearTheCardBairroOnlyRejects() {
        val parts = AddressParser.parse("Rua Uranos, 263, Manguinhos")
        val manguinhos = listOf(-22.880 to -43.245)
        // Sem prova e sem centro do bairro: descartado (como antes)
        assertTrue(GeoCandidateRules.classifyRemoteBatch(listOf(uranos), parts).isEmpty())
        // Bairro vizinho (<= 2,5 km do bairro da 99): vale SO para recusar
        val fixes = GeoCandidateRules.classifyRemoteBatch(listOf(uranos), parts, bairroCenters = manguinhos)
        assertEquals(1, fixes.size)
        assertTrue(fixes[0].rejectOnly)
        // Cai fora da zona -> recusa
        val out = LocationRules.decide(parts, StreetEvidence(StreetKnowledge.NOT_IN_ZONE), fixes, listOf(olaria), emptyList())
        assertEquals(AreaVerdictKind.OUTSIDE, out.kind)
        // Mesmo ponto "so para recusar" caindo DENTRO da zona: nunca aceita sozinho
        val inside = fixes.map { it.copy(lat = olaria.centerLat, lng = olaria.centerLng) }
        val unc = LocationRules.decide(parts, StreetEvidence(StreetKnowledge.NOT_IN_ZONE), inside, listOf(olaria), emptyList())
        assertEquals(AreaVerdictKind.UNCERTAIN, unc.kind)
        // Bairro a mais de 2,5 km: nem para recusar
        assertTrue(GeoCandidateRules.classifyRemoteBatch(listOf(uranos), parts, bairroCenters = listOf(-22.95 to -43.18)).isEmpty())
    }

    @Test
    fun divergentBairroAcceptsOnlyWithDistanceProofAndOneCoherentCandidate() {
        val parts = AddressParser.parse("Rua Uranos, 263, Manguinhos")
        // Motorista a ~0,9 km do ponto; card diz 1,0 km
        val hint = PickupHint(-22.8640, -43.2590, 5.0, 1.0)
        assertTrue(hint.consistentWith(uranos.lat, uranos.lng))
        val ok = GeoCandidateRules.classifyRemoteBatch(listOf(uranos), parts, pickupHint = hint)
        assertEquals(1, ok.size)
        assertFalse(ok[0].rejectOnly)
        assertEquals(FixPrecision.NUMBER, ok[0].precision)
        // Dois candidatos da mesma rua na distancia certa, mas longe um do outro: nao aceita
        val twin = uranos.copy(lat = -22.8640 + 900.0 / 111_320.0, lng = -43.2590, district = "Ramos") // 0,9 km ao norte do motorista
        assertTrue(hint.consistentWith(twin.lat, twin.lng))
        val ambiguous = GeoCandidateRules.classifyRemoteBatch(listOf(uranos, twin), parts, pickupHint = hint)
        assertTrue(ambiguous.none { !it.rejectOnly })
    }

    @Test
    fun dropoffHintUsesThePickupPointAndTheRideKm() {
        val hint = DropoffHint.from(-22.80 to -43.29, 30.0, 3.0)!!
        assertTrue(hint.consistentWith(-22.80 + 2800.0 / 111_320.0, -43.29))   // 2,8 km: bate com 3,0 km
        assertFalse(hint.consistentWith(-22.80 + 9000.0 / 111_320.0, -43.29))  // 9 km: nao bate
        assertNull(DropoffHint.from(-22.80 to -43.29, 600.0, 3.0))             // ancora vaga demais
    }

    // ------------------------------------------------------------------ fim a fim: destino com bairro divergente
    private val bigZone = MapZone(
        id = 7L, name = "Z", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
        centerLat = -22.80, centerLng = -43.29, radiusMeters = 6000.0, streetNames = listOf("Rua Qualquer")
    )
    private val cfg = FilterConfig(
        filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false,
        mapZones = listOf(bigZone),
        streetIndex = mapOf(
            7L to ZoneStreetIndex(
                zoneId = 7L, geometryHash = GeoMath.indexKeyFor(bigZone, listOf(bigZone)), complete = true,
                internalStreets = listOf("Rua Qualquer"), touchingStreets = listOf("Rua Qualquer"), builtAtMs = 1L
            )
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

    private fun evaluatorWithDropoffAt(northM: Double): AreaEvaluator {
        val ev = AreaEvaluator(null)
        ev.remoteGeocoder = { q, _, _ ->
            when {
                q.contains("Rua Embarque") -> listOf(
                    RemoteGeoHit(-22.80, -43.29, "Rua Embarque", "100", "Bairro A", null, "Duque de Caxias", "RJ", "PointAddress")
                )
                q.contains("Rua Destino") -> listOf(
                    // a 99 diz "Bairro X", o mapa diz "Bairro Y"
                    RemoteGeoHit(-22.80 + northM / 111_320.0, -43.29, "Rua Destino", "200", "Bairro Y", null, "Duque de Caxias", "RJ", "PointAddress")
                )
                else -> emptyList()
            }
        }
        return ev
    }

    @Test
    fun dropoffWithDivergentBairroIsAcceptedOnlyWhenTheRideKmMatches() = runBlocking {
        val o = offer("Rua Embarque, 100, Bairro A", "Rua Destino, 200, Bairro X")
        // Destino a 2,8 km do embarque, corrida de 3,0 km: prova de distancia -> aceita
        val ok = evaluatorWithDropoffAt(2800.0).evaluate(o, cfg)
        assertEquals(ok.reason, Decision.INSIDE_AREA, ok.decision)
        // Destino a 5,5 km (corrida de 3,0 km): nao bate -> nao aceita sozinho
        val bad = evaluatorWithDropoffAt(5500.0).evaluate(o, cfg)
        assertNotEquals(bad.reason, Decision.INSIDE_AREA, bad.decision)
    }

    // ------------------------------------------------------------------ indice de ruas sem cascata
    @Test
    fun editingAFarZoneDoesNotInvalidateTheOthers() {
        val farMoved = caxias.copy(centerLat = -22.770)
        assertEquals(GeoMath.indexKeyFor(olaria, listOf(olaria, caxias)), GeoMath.indexKeyFor(olaria, listOf(olaria, farMoved)))
        // Zona vizinha (encosta em Olaria) ainda muda a chave
        val neighbor = MapZone(id = 2L, name = "Ramos", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
            centerLat = -22.855, centerLng = -43.252, radiusMeters = 1000.0)
        val neighborMoved = neighbor.copy(centerLat = -22.856)
        assertNotEquals(GeoMath.indexKeyFor(olaria, listOf(olaria, neighbor)), GeoMath.indexKeyFor(olaria, listOf(olaria, neighborMoved)))
    }

    // ------------------------------------------------------------------ cidade do card x cidade da zona (validacao de Caxias)
    @Test
    fun streetWithSameNameInAnotherCityIsNotApprovedByName() = runBlocking {
        val zona4 = MapZone(
            id = 4L, name = "Zona 4", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
            centerLat = -22.775, centerLng = -43.293, radiusMeters = 3000.0, streetNames = listOf("Avenida Brasil", "Rua Leme")
        )
        val c = FilterConfig(
            filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false, mapZones = listOf(zona4),
            streetIndex = mapOf(4L to ZoneStreetIndex(4L, GeoMath.indexKeyFor(zona4, listOf(zona4)), true,
                listOf("Avenida Brasil", "Rua Leme"), listOf("Avenida Brasil", "Rua Leme"), 1L))
        )
        val ev = AreaEvaluator(null)
        // Av. Brasil do RIO (Cordovil) nao e a Avenida Brasil de Caxias: nao aceita so pelo nome
        val rio = ev.evaluate(offer("Av. Brasil, 12235, Cordovil, Rio de Janeiro", "Rua Leme, 10, Vila Leopoldina"), c)
        assertNotEquals(rio.reason, Decision.INSIDE_AREA, rio.decision)
        // A de Caxias (sem cidade no card) continua valendo pelo nome
        val cx = ev.evaluate(offer("Avenida Brasil, 103 A, Parque Duque", "Rua Leme, 10, Vila Leopoldina"), c)
        assertEquals(cx.reason, Decision.INSIDE_AREA, cx.decision)
        // "..., Duque de Caxias, Rio de Janeiro": Rio de Janeiro e o estado
        val p = AddressParser.parse("Rua X, 10, Parque Duque, Duque de Caxias, Rio de Janeiro")
        assertEquals("duque de caxias", p.city)
        assertEquals("parque duque", p.bairro)
    }
}
