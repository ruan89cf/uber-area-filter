package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoBox
import com.ligeirinho.filtrocorridas.engine.GeoFix
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.StreetEvidence
import com.ligeirinho.filtrocorridas.engine.StreetKnowledge
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.GeoCandidate
import com.ligeirinho.filtrocorridas.engine.GeoCandidateRules
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.PickupHint
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Relato do dono (20/11/2026, Caxias): "rua que nao existe" e ruas da zona que nao contavam.
 * Causas: (1) rua fora da lista era recusada sem procurar no mapa; (2) "Avenida Raul Soares" (99)
 * x "Rua Raul Soares" (mapa) contavam como ruas diferentes. Correcao: procurar no mapa do celular e,
 * se nao achar, no mapa da AWS (pelo servidor), sempre conferindo nome e bairro do resultado.
 */
class CaxiasStreetsNov20Test {

    // Zona de Caxias (circulo grande) e zona de Ramos
    private val caxias = MapZone(
        id = 4L, name = "Zona 4", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
        centerLat = -22.775, centerLng = -43.293, radiusMeters = 5000.0,
        streetNames = listOf("Rua Raul Soares", "Rua Doutor Laureano", "Rodovia Washington Luiz")
    )
    private val ramos = MapZone(
        id = 1L, name = "Zona 1", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
        centerLat = -22.8545, centerLng = -43.2534, radiusMeters = 1000.0,
        streetNames = listOf("Avenida dos Campeões", "Rua Marques de Oliveira")
    )
    private val zones = listOf(caxias, ramos)
    private val cfg = FilterConfig(
        filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false,
        mapZones = zones,
        streetIndex = mapOf(
            4L to ZoneStreetIndex(
                zoneId = 4L, geometryHash = GeoMath.indexKeyFor(caxias, zones), complete = true,
                internalStreets = listOf("Rua Raul Soares", "Rua Doutor Laureano"),
                touchingStreets = listOf("Rua Raul Soares", "Rua Doutor Laureano", "Rodovia Washington Luiz"),
                builtAtMs = 1L
            ),
            1L to ZoneStreetIndex(
                zoneId = 1L, geometryHash = GeoMath.indexKeyFor(ramos, zones), complete = true,
                internalStreets = listOf("Avenida dos Campeões", "Rua Marques de Oliveira"),
                touchingStreets = listOf("Avenida dos Campeões", "Rua Marques de Oliveira"),
                builtAtMs = 1L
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

    private val insideDropoff = "Rua Doutor Laureano, Vila São Luís"

    // Respostas da AWS copiadas das buscas reais de 20/11
    private val raulSoares271 = RemoteGeoHit(-22.79083, -43.29455, "Rua Raul Soares", "271", "Parque Duque", null, "Duque de Caxias", "RJ", "PointAddress")
    private val cacapavaRua = RemoteGeoHit(-22.75694, -43.29471, "Rua Caçapava", null, "Gramacho", null, "Duque de Caxias", "RJ", "Street")
    private val campeoes92 = RemoteGeoHit(-22.85453, -43.25343, "Travessa dos Campeões", "92", "Ramos", null, "Rio de Janeiro", "RJ", "PointAddress")
    private val outraRuaPirai = RemoteGeoHit(-22.46512, -43.83579, "Travessa Leandro de Freitas", "50", "Barra do Piraí", null, "Barra do Piraí", "RJ", "InterpolatedAddress")

    private fun evaluatorWith(vararg answers: Pair<String, List<RemoteGeoHit>?>): Pair<AreaEvaluator, MutableList<String>> {
        val calls = mutableListOf<String>()
        val ev = AreaEvaluator(null)
        ev.remoteGeocoder = { q, _, _ ->
            calls.add(q)
            answers.firstOrNull { q.contains(it.first) }?.second ?: emptyList()
        }
        return ev to calls
    }

    // ------------------------------------------------------------------ nome da rua
    @Test
    fun avenidaAndRuaWithSameNameAreTheSameStreetButOtherNamesAreNot() {
        fun key(s: String) = AddressParser.streetKeyOf(s)!!
        assertTrue(AddressParser.sameCoreAnyType(key("Avenida Raul Soares"), key("Rua Raul Soares")))
        assertTrue(AddressParser.sameCoreAnyType(key("Avenida Dr. Laureano"), key("Rua Doutor Laureano")))
        assertTrue(AddressParser.sameCoreAnyType(key("TV. dos Campeões"), key("Avenida dos Campeões")))
        assertFalse(AddressParser.sameCoreAnyType(key("Travessa Lino de Freitas"), key("Travessa Leandro de Freitas")))
        assertFalse(AddressParser.sameCoreAnyType(key("Avenida Dr. Laureano"), key("Rua Doutor Carlos Esteves")))
    }

    @Test
    fun phoneMapResultWithOtherStreetTypeIsAccepted() {
        val parts = AddressParser.parse("Avenida Raul Soares, 282, Parque Duque")
        val c = GeoCandidate(-22.79, -43.294, "Rua Raul Soares", "282", null, "Parque Duque", "Duque de Caxias", null, "RJ", null)
        assertEquals(FixPrecision.NUMBER, GeoCandidateRules.classify(c, parts))
    }

    // ------------------------------------------------------------------ conferencia do resultado da AWS
    @Test
    fun awsResultMustBeTheSameStreetAndBairroOrMatchTheDriverDistance() {
        val raul = AddressParser.parse("Avenida Raul Soares, 282, Parque Duque")
        // numero vizinho (271 para o 282) na mesma rua e bairro vale como VIZINHO (com folga), nao como o numero
        assertEquals(FixPrecision.NEIGHBOR, GeoCandidateRules.classifyRemote(raulSoares271, raul))
        assertEquals(100.0, GeoCandidateRules.neighborMarginM("282", "271")!!, 0.01)
        assertEquals(FixPrecision.NUMBER, GeoCandidateRules.classifyRemote(raulSoares271.copy(number = "282"), raul))
        // numero longe (500: mais de 100 numeros) so vale como rua
        assertEquals(FixPrecision.STREET, GeoCandidateRules.classifyRemote(raulSoares271.copy(number = "500"), raul))
        // outra rua (erro real da AWS) e descartada
        assertNull(GeoCandidateRules.classifyRemote(outraRuaPirai, AddressParser.parse("Travessa Lino de Freitas, 50, Olaria")))
        assertNull(
            GeoCandidateRules.classifyRemote(
                RemoteGeoHit(-22.77752, -43.29173, "Rua Doutor Carlos Esteves", "897", "Vila São Luís", null, "Duque de Caxias", "RJ", "InterpolatedAddress"),
                AddressParser.parse("Avenida Dr. Laureano, 897, Vila São Luis")
            )
        )
        // outro estado nao vale
        assertNull(GeoCandidateRules.classifyRemote(raulSoares271.copy(region = "SP"), raul))

        // Bairro diferente: so vale se a distancia ate o motorista bater com a do card (embarque)
        val otherBairro = raulSoares271.copy(district = "Vinte e Cinco de Agosto")
        assertNull(GeoCandidateRules.classifyRemote(otherBairro, raul))
        val driverNear = PickupHint(-22.79923, -43.29319, 5.0, 1.0) // 0,87 km em linha reta; card: 1,0 km
        assertEquals(FixPrecision.NEIGHBOR, GeoCandidateRules.classifyRemote(otherBairro, raul, hint = driverNear))
        val driverFar = PickupHint(-22.85, -43.25, 5.0, 1.0) // ~7 km: nao bate com 1,0 km
        assertNull(GeoCandidateRules.classifyRemote(otherBairro, raul, hint = driverFar))
    }

    // ------------------------------------------------------------------ fim a fim (casos reais de 20/11)
    @Test
    fun avenidaRaulSoaresWasRejectedAndNowGoesInsideWhenTheMapConfirmsTheNumber() = runBlocking {
        val pickup = "Avenida Raul Soares, 282, Parque Duque"
        // Sem nenhum mapa achar o numero: nao recusa mais, toca para o motorista decidir
        val noMap = AreaEvaluator(null).evaluate(offer(pickup, insideDropoff), cfg)
        assertEquals(noMap.reason, Decision.UNCERTAIN, noMap.decision)
        assertTrue(noMap.reason, noMap.reason.contains("nº 282 não achado no mapa"))
        // AWS acha o numero dentro da zona: dentro
        val (ev, calls) = evaluatorWith("Raul Soares" to listOf(raulSoares271))
        val res = ev.evaluate(offer(pickup, insideDropoff), cfg)
        assertEquals(res.reason, Decision.INSIDE_AREA, res.decision)
        assertEquals(1, calls.size)
        // Rua interna da lista (destino) nao gasta busca na AWS
        assertFalse(calls.any { it.contains("Laureano") })
    }

    @Test
    fun streetMissingFromTheListIsSearchedOnTheMapInsteadOfRejectedRightAway() = runBlocking {
        val pickup = "Chácara Piscinas Bar, Rua Caçapava - Jardim Gramacho, Duque de Caxias"
        // Antes: "Rua Caçapava (fora da área)" sem procurar. Agora a AWS acha a rua dentro da zona:
        // sem o numero, fica para o motorista decidir (nunca aceita so pela rua)
        val (ev, _) = evaluatorWith("Caçapava" to listOf(cacapavaRua))
        val res = ev.evaluate(offer(pickup, insideDropoff), cfg)
        assertEquals(res.reason, Decision.UNCERTAIN, res.decision)
        assertTrue(res.reason, res.reason.contains("fora da lista de ruas"))
    }

    @Test
    fun travessaDosCampeoesWithNumberFoundInsideIsAccepted() = runBlocking {
        val (ev, _) = evaluatorWith("Campeões" to listOf(campeoes92))
        val res = ev.evaluate(offer("TV. dos Campeões, 92, Ramos", "Rua Marques de Oliveira, 150, Ramos"), cfg)
        assertEquals(res.reason, Decision.INSIDE_AREA, res.decision)
    }

    @Test
    fun wrongAwsStreetIsIgnoredAndUnknownStreetStaysOutside() = runBlocking {
        val (ev, calls) = evaluatorWith("Lino de Freitas" to listOf(outraRuaPirai))
        val res = ev.evaluate(offer("Travessa Lino de Freitas, 50, Olaria", insideDropoff), cfg)
        assertEquals(res.reason, Decision.OUTSIDE_AREA, res.decision)
        assertTrue(res.reason, res.reason.contains("não achada no mapa"))
        assertEquals(1, calls.size)
    }

    @Test
    fun awsNumberOutsideTheZoneIsOutsideWithTheMeters() = runBlocking {
        // Mesma rua e bairro, mas o numero cai fora do circulo de Ramos: fora (tolerancia zero)
        val outside = campeoes92.copy(lat = -22.8545, lng = -43.2400)
        val (ev, _) = evaluatorWith("Campeões" to listOf(outside))
        val res = ev.evaluate(offer("TV. dos Campeões, 92, Ramos", "Rua Marques de Oliveira, 150, Ramos"), cfg)
        assertEquals(res.reason, Decision.OUTSIDE_AREA, res.decision)
        assertTrue(res.reason, res.reason.contains("m fora da área"))
    }

    @Test
    fun serverFailureChangesNothing() = runBlocking {
        val (ev, calls) = evaluatorWith("Raul Soares" to null)
        val res = ev.evaluate(offer("Avenida Raul Soares, 282, Parque Duque", insideDropoff), cfg)
        assertEquals(res.reason, Decision.UNCERTAIN, res.decision)
        assertEquals(1, calls.size)
    }

    // ------------------------------------------------------------------ numero vizinho e rua inteira (pedido do dono)
    @Test
    fun phoneMapNeighborNumberIsUsedWithMargin() {
        val parts = AddressParser.parse("Rua Itambé, 12, Ramos")
        fun cand(n: String?) = GeoCandidate(-22.85, -43.25, "Rua Itambé", n, null, "Ramos", "Rio de Janeiro", null, "RJ", null)
        assertEquals(FixPrecision.NUMBER, GeoCandidateRules.classify(cand("12"), parts))
        assertEquals(FixPrecision.NEIGHBOR, GeoCandidateRules.classify(cand("10"), parts))
        assertEquals(FixPrecision.NEIGHBOR, GeoCandidateRules.classify(cand("22"), parts))
        assertEquals(FixPrecision.STREET, GeoCandidateRules.classify(cand("300"), parts))
        assertEquals(FixPrecision.STREET, GeoCandidateRules.classify(cand(null), parts))
        // folga: 100 m minimo; 2 m por numero quando a diferenca e grande
        assertEquals(100.0, GeoCandidateRules.neighborMarginM("12", "22")!!, 0.01)
        assertEquals(180.0, GeoCandidateRules.neighborMarginM("12", "102")!!, 0.01)
        assertNull(GeoCandidateRules.neighborMarginM("12", "200"))
    }

    @Test
    fun neighborNumberNeedsTheSafetyMarginAndOutsideIsOutside() {
        val circle = MapZone(
            id = 9L, name = "Z", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
            centerLat = -22.80, centerLng = -43.29, radiusMeters = 1000.0
        )
        val parts = AddressParser.parse("Rua Exemplo, 12, Centro")
        fun at(northM: Double) = GeoFix(-22.80 + northM / 111_320.0, -43.29, FixPrecision.NEIGHBOR, marginM = 100.0)
        fun decide(f: GeoFix) = LocationRules.decide(
            parts, StreetEvidence(StreetKnowledge.NOT_IN_ZONE), listOf(f), listOf(circle), emptyList()
        )
        // vizinho 200 m para dentro: com 100 m de folga ainda sobra -> dentro
        assertEquals(AreaVerdictKind.INSIDE, decide(at(800.0)).kind)
        // vizinho 100 m para dentro: a folga cobre a linha -> voce decide
        assertEquals(AreaVerdictKind.UNCERTAIN, decide(at(900.0)).kind)
        // vizinho 30 m para fora: fora (tolerancia zero)
        val out = decide(at(1030.0))
        assertEquals(AreaVerdictKind.OUTSIDE, out.kind)
        assertTrue(out.reason, out.reason.contains("nº vizinho"))
    }

    @Test
    fun shortStreetWhollyInsideTheZoneIsAccepted() = runBlocking {
        // Rua Caçapava: a AWS acha so a rua e informa a caixa que ela ocupa (~125 x 262 m), toda dentro da Zona 4
        val box = GeoBox(-22.75694 - 0.00118, -43.29471 - 0.00061, -22.75694 + 0.00118, -43.29471 + 0.00061)
        val (ev, _) = evaluatorWith("Caçapava" to listOf(cacapavaRua.copy(bbox = box)))
        val pickup = "Chácara Piscinas Bar, Rua Caçapava - Jardim Gramacho, Duque de Caxias"
        val res = ev.evaluate(offer(pickup, insideDropoff), cfg)
        assertEquals(res.reason, Decision.INSIDE_AREA, res.decision)
        // Rua comprida (caixa de 2 km) nao prova nada
        val longBox = GeoBox(-22.765, -43.30, -22.747, -43.29)
        assertFalse(LocationRules.wholeStreetInside(longBox, listOf(caxias), emptyList()))
        // Caixa que passa da linha da zona: nao vale
        val edge = GeoBox(-22.8545 + 0.0080, -43.2540, -22.8545 + 0.0100, -43.2528) // 890 a 1110 m ao norte do centro de Ramos (raio 1 km)
        assertFalse(LocationRules.wholeStreetInside(edge, listOf(ramos), emptyList()))
    }

    // ------------------------------------------------------------------ falhas achadas na validacao de Olaria (794 enderecos)
    @Test
    fun validationFixesAbbreviationOcrAndThousandsNumber() {
        // "Comte." = "Comandante" (6 recusas erradas da Rua Comandante Vergueiro da Cruz)
        val comte = AddressParser.streetKeyOf("Rua Comte. Vergueiro da Cruz")!!
        val full = AddressParser.streetKeyOf("Rua Comandante Vergueiro da Cruz")!!
        assertTrue(AddressParser.strictMatch(comte, full))
        assertEquals("Rua Comandante Vergueiro da Cruz", AddressParser.expandAbbreviations("Rua Comte. Vergueiro da Cruz"))
        // "I" lido como "l" pela tela
        assertEquals("Rua Itacora", AddressParser.parse("Rua ltacora, 76, Olaria").streetRaw)
        assertEquals("Rua Itajoa", AddressParser.parse("Rua ltajoa, 206, Olaria").streetRaw)
        assertTrue(AddressParser.parse("lgreja Batista Poço Jacó, Avenida Gen. Rondon, 105 - Gramacho").poi!!.startsWith("Igreja"))
        // palavras normais com "l" nao mudam
        assertEquals("Rua Leopoldina Rego", AddressParser.parse("Rua Leopoldina Rego, 214 - Olaria").streetRaw)
        // milhar com ponto
        assertEquals("1465", AddressParser.parse("Escola Municipal Joracy Camargo, Estrada José Rucas, 1.465 - Penha").number)
        assertEquals("9561", AddressParser.parse("Megabox, Avenida Brasil, 9.561 - Olaria").number)
    }
}
