package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoiAwsSearchTest {

    // Zona quadrada em torno da Penha (-22.840, -43.278) com ~1 km de raio
    private val penhaZone = MapZone(
        id = 1L,
        name = "Penha",
        mode = ZoneMode.ALLOWED,
        shape = ZoneShape.POLYGON,
        points = listOf(
            -22.830 to -43.290,
            -22.830 to -43.268,
            -22.852 to -43.268,
            -22.852 to -43.290
        )
    )

    private fun cfg() = FilterConfig(
        isEnabled = true,
        zonesEnabled = true,
        mapZones = listOf(penhaZone)
    )

    private fun offer(pickup: String, dropoff: String) = ParsedRideOffer(
        isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
        isInActiveRide = false, hasRiskAreaBadge = false, allTexts = listOf(pickup, dropoff),
        pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = 25.0,
        pickupDistanceKm = 1.0, dropoffDistanceKm = 3.0, totalDistanceKm = 4.0, pricePerKm = 6.25,
        hourlyRate = 125.0, passengerRating = 4.9, isNewPassenger = false, addressCandidates = emptyList(),
        rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
        continueTapPoint = null, fingerprint = "UBER|$pickup|$dropoff", appSource = "UBER",
        isCancelledScreen = false, isIdleHomeScreen = false
    )

    @Test
    fun `estacao BRT dentro da zona e estabelecimento dentro da zona sao aceitos via AWS POI`() = runBlocking {
        val ev = AreaEvaluator(null)
        val poiCalls = mutableListOf<String>()
        ev.remotePoiGeocoder = { q, _, _ ->
            poiCalls += q
            when {
                q.contains("Penha", ignoreCase = true) && q.contains("BRT", ignoreCase = true) -> listOf(
                    RemoteGeoHit(
                        lat = -22.84065, lng = -43.27791,
                        street = null, number = null,
                        district = "Penha", subDistrict = null,
                        locality = "Rio de Janeiro", region = "RJ",
                        placeType = "PointOfInterest",
                        title = "Estação Penha Sul"
                    )
                )
                q.contains("Guanabara", ignoreCase = true) -> listOf(
                    RemoteGeoHit(
                        lat = -22.84173, lng = -43.28108,
                        street = "Avenida Bráz de Pina", number = null,
                        district = "Penha", subDistrict = null,
                        locality = "Rio de Janeiro", region = "RJ",
                        placeType = "PointOfInterest",
                        title = "GUANABARA"
                    )
                )
                else -> emptyList()
            }
        }

        val res = ev.evaluate(
            offer("Estação BRT Penha, Penha, Rio de Janeiro", "Guanabara Penha, Penha, Rio de Janeiro"),
            cfg()
        )
        assertEquals(Decision.INSIDE_AREA, res.decision)
        assertTrue("Esperava consulta ao remotePoiGeocoder", poiCalls.size >= 2)
    }

    @Test
    fun `estacao BRT fora da zona e recusada corretamente`() = runBlocking {
        val ev = AreaEvaluator(null)
        ev.remotePoiGeocoder = { q, _, _ ->
            when {
                q.contains("Guanabara", ignoreCase = true) -> listOf(
                    RemoteGeoHit(
                        lat = -22.84173, lng = -43.28108,
                        street = "Avenida Bráz de Pina", number = null,
                        district = "Penha", subDistrict = null,
                        locality = "Rio de Janeiro", region = "RJ",
                        placeType = "PointOfInterest",
                        title = "GUANABARA"
                    )
                )
                q.contains("Alvorada", ignoreCase = true) -> listOf(
                    RemoteGeoHit(
                        lat = -23.0007, lng = -43.3655,
                        street = null, number = null,
                        district = "Barra da Tijuca", subDistrict = null,
                        locality = "Rio de Janeiro", region = "RJ",
                        placeType = "PointOfInterest",
                        title = "Terminal Alvorada (Brt-Terminal Alvorada)"
                    )
                )
                else -> emptyList()
            }
        }

        val res = ev.evaluate(
            offer("Guanabara Penha, Penha, Rio de Janeiro", "BRT Alvorada, Barra da Tijuca, Rio de Janeiro"),
            cfg()
        )
        assertEquals(Decision.OUTSIDE_AREA, res.decision)
    }

    @Test
    fun `resultado errado ou District da AWS nunca aprova POI`() = runBlocking {
        val ev = AreaEvaluator(null)
        ev.remotePoiGeocoder = { q, _, _ ->
            when {
                q.contains("Penha", ignoreCase = true) -> listOf(
                    // AWS devolveu District em vez de PointOfInterest
                    RemoteGeoHit(
                        lat = -22.84117, lng = -43.27988,
                        street = null, number = null,
                        district = "Penha", subDistrict = null,
                        locality = "Rio de Janeiro", region = "RJ",
                        placeType = "District",
                        title = "Penha, Rio de Janeiro, RJ, Brasil"
                    )
                )
                else -> listOf(
                    // Nome nao bate com "Shopping X"
                    RemoteGeoHit(
                        lat = -22.8410, lng = -43.2800,
                        street = null, number = null,
                        district = "Penha", subDistrict = null,
                        locality = "Rio de Janeiro", region = "RJ",
                        placeType = "PointOfInterest",
                        title = "Chaveiro Qualquer"
                    )
                )
            }
        }

        val res = ev.evaluate(
            offer("BRT Penha, Penha, Rio de Janeiro", "Shopping X, Penha, Rio de Janeiro"),
            cfg()
        )
        assertEquals(Decision.UNCERTAIN, res.decision)
    }

    @Test
    fun `multiplas filiais distantes sem bairro e sem prova de distancia nao aceitam no chute`() = runBlocking {
        val ev = AreaEvaluator(null)
        ev.remotePoiGeocoder = { _, _, _ ->
            listOf(
                RemoteGeoHit(
                    lat = -22.8410, lng = -43.2800,
                    street = null, number = null,
                    district = "Penha", subDistrict = null,
                    locality = "Rio de Janeiro", region = "RJ",
                    placeType = "PointOfInterest",
                    title = "ASSAÍ Atacadista"
                ),
                RemoteGeoHit(
                    lat = -22.8800, lng = -43.3200,
                    street = null, number = null,
                    district = "Madureira", subDistrict = null,
                    locality = "Rio de Janeiro", region = "RJ",
                    placeType = "PointOfInterest",
                    title = "ASSAÍ Atacadista"
                )
            )
        }

        val res = ev.evaluate(
            offer("Assai Atacadista, Rio de Janeiro", "Assai Atacadista, Rio de Janeiro"),
            cfg()
        )
        assertEquals(Decision.UNCERTAIN, res.decision)
    }

    @Test
    fun `limpa POI truncado ou repetido e tolera erro de 1 letra de OCR em rua`() {
        val cleaned1 = com.ligeirinho.filtrocorridas.engine.AddressParser.cleanPoiForSearch(
            "Delicias da Jack Confeitaria e Pizzaria Delicias da Jack Con"
        )
        assertEquals("Delicias da Jack Confeitaria e Pizzaria", cleaned1)

        val cleaned2 = com.ligeirinho.filtrocorridas.engine.AddressParser.cleanPoiForSearch(
            "Delicias da Jack Confeitaria e P"
        )
        assertEquals("Delicias da Jack Confeitaria", cleaned2)

        val ocrKey = com.ligeirinho.filtrocorridas.engine.AddressParser.streetKeyOf("Rua Canmbará")!!
        val realKey = com.ligeirinho.filtrocorridas.engine.AddressParser.streetKeyOf("Rua Cambará")!!
        assertTrue("Erro de 1 letra de OCR (Canmbará x Cambará) deve casar em looseMatch",
            com.ligeirinho.filtrocorridas.engine.AddressParser.looseMatch(ocrKey, realKey))
    }

    @Test
    fun `solucao 1 - rua de divisa sem numero com POI resolve via AWS search-text`() = runBlocking {
        val ev = AreaEvaluator(null)
        val zoneWithBorderStreet = penhaZone.copy(streetNames = listOf("Rua Ibiapina"))
        val idx = mapOf(
            1L to com.ligeirinho.filtrocorridas.model.ZoneStreetIndex(
                zoneId = 1L,
                geometryHash = com.ligeirinho.filtrocorridas.engine.GeoMath.indexKeyFor(zoneWithBorderStreet, listOf(zoneWithBorderStreet)),
                complete = true,
                internalStreets = emptyList(),
                touchingStreets = listOf("Rua Ibiapina"),
                builtAtMs = 1L
            )
        )
        val c = cfg().copy(mapZones = listOf(zoneWithBorderStreet), streetIndex = idx)
        ev.remoteGeocoder = { _, _, _ -> emptyList() }
        ev.remotePoiGeocoder = { q, _, _ ->
            if (q.contains("Ibiapina", ignoreCase = true)) {
                listOf(
                    RemoteGeoHit(
                        lat = -22.8410, lng = -43.2790,
                        street = "Rua Ibiapina", number = null,
                        district = "Olaria", subDistrict = null,
                        locality = "Rio de Janeiro", region = "RJ",
                        placeType = "PointOfInterest",
                        title = "Estação BRT Ibiapina"
                    )
                )
            } else emptyList()
        }

        val res = ev.evaluate(
            offer("Estação de BRT Ibiapina, Rua Ibiapina - Olaria, Rio de Janeiro", "Estação de BRT Ibiapina, Rua Ibiapina - Olaria, Rio de Janeiro"),
            c
        )
        assertEquals(Decision.INSIDE_AREA, res.decision)
    }

    @Test
    fun `solucao 2 - numero separado por ponto no OCR e reconhecido`() {
        val p1 = com.ligeirinho.filtrocorridas.engine.AddressParser.parse("CE Jose Marti, Avenida Prof. Plínio Bastos. 631 - Olaria")
        assertEquals("631", p1.number)
        assertTrue(p1.hasStreet)
        val p2 = com.ligeirinho.filtrocorridas.engine.AddressParser.parse("Avenida Prof. Plínio Bastos.631, Olaria")
        assertEquals("631", p2.number)
    }

    @Test
    fun `solucao 3 - rua de divisa sem numero com bbox do bairro inteiro dentro ou fora decide`() {
        val parts = com.ligeirinho.filtrocorridas.engine.AddressParser.parse("Rua Ibiapina, Penha, Rio de Janeiro")
        val street = com.ligeirinho.filtrocorridas.engine.StreetEvidence(com.ligeirinho.filtrocorridas.engine.StreetKnowledge.TOUCHES, penhaZone, "Rua Ibiapina")
        val boxInside = com.ligeirinho.filtrocorridas.engine.GeoBox(-22.845, -43.283, -22.838, -43.275)
        val vIn = com.ligeirinho.filtrocorridas.engine.LocationRules.decide(
            parts, street,
            listOf(com.ligeirinho.filtrocorridas.engine.GeoFix(-22.841, -43.279, com.ligeirinho.filtrocorridas.engine.FixPrecision.STREET, extent = boxInside)),
            listOf(penhaZone), emptyList()
        )
        assertEquals(com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.INSIDE, vIn.kind)

        val boxOutside = com.ligeirinho.filtrocorridas.engine.GeoBox(-22.880, -43.330, -22.875, -43.320)
        val vOut = com.ligeirinho.filtrocorridas.engine.LocationRules.decide(
            parts, street,
            listOf(com.ligeirinho.filtrocorridas.engine.GeoFix(-22.877, -43.325, com.ligeirinho.filtrocorridas.engine.FixPrecision.STREET, extent = boxOutside)),
            listOf(penhaZone), emptyList()
        )
        assertEquals(com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.OUTSIDE, vOut.kind)
    }

    @Test
    fun `acoes 2 3 e 5 - intersection, pointAddress, limpeza de subtitulo, C&A, Riosul e homonimo longe`() {
        // Limpeza de ":" e " - Papelaria" + numero "324-Loja 14"
        assertEquals("Hospital CopaStar", com.ligeirinho.filtrocorridas.engine.AddressParser.cleanPoiForSearch("Hospital CopaStar: Emergência 24h, Cirurgia"))
        assertEquals("Caçula Bonsucesso", com.ligeirinho.filtrocorridas.engine.AddressParser.cleanPoiForSearch("Caçula Bonsucesso - Papelaria, Bazar"))
        val pNum = com.ligeirinho.filtrocorridas.engine.AddressParser.parse("Praia de Botafogo, 324-Loja 14, Botafogo")
        assertEquals("324", pNum.number)

        // Intersection (BRT Lobo Junior -> Av. Brasil & Av. Lobo Junior)
        val brtParts = com.ligeirinho.filtrocorridas.engine.AddressParser.parse("Estação de BRT Lobo Júnior, Avenida Brasil - Penha, Rio de Janeiro")
        val interFixes = com.ligeirinho.filtrocorridas.engine.GeoCandidateRules.classifyRemotePoiBatch(
            listOf(RemoteGeoHit(-22.841, -43.278, "Avenida Brasil", null, "Penha", null, "Rio de Janeiro", "RJ", "Intersection", title = "Avenida Brasil & Avenida Lobo Júnior")),
            brtParts, true, null, null, emptyList()
        )
        assertEquals(1, interFixes.size)

        // Short exact POI ("C&A") + compact core ("Shopping Rio Sul" -> "Riosul Shopping Center") + 2+ tokens ("UNIGAMA / Gama e Souza")
        val caParts = com.ligeirinho.filtrocorridas.engine.AddressParser.parse("C&A, Bonsucesso, Rio de Janeiro")
        val caFixes = com.ligeirinho.filtrocorridas.engine.GeoCandidateRules.classifyRemotePoiBatch(
            listOf(RemoteGeoHit(-22.86, -43.25, null, null, "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "C&A")),
            caParts, true, null, null, emptyList()
        )
        assertEquals(1, caFixes.size)

        val rsParts = com.ligeirinho.filtrocorridas.engine.AddressParser.parse("Shopping Rio Sul, Botafogo, Rio de Janeiro")
        val rsFixes = com.ligeirinho.filtrocorridas.engine.GeoCandidateRules.classifyRemotePoiBatch(
            listOf(RemoteGeoHit(-22.957, -43.176, null, null, "Botafogo", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Riosul Shopping Center")),
            rsParts, true, null, null, emptyList()
        )
        assertEquals(1, rsFixes.size)

        // Acao 5: rua interna com numero validado muito fora (> 250m, ex.: Centro -7700m) -> OUTSIDE (nao UNCERTAIN)
        val homParts = com.ligeirinho.filtrocorridas.engine.AddressParser.parse("Rua Silva Jardim, 31, Centro, Rio de Janeiro")
        val homStreet = com.ligeirinho.filtrocorridas.engine.StreetEvidence(com.ligeirinho.filtrocorridas.engine.StreetKnowledge.INTERNAL, penhaZone, "Rua Silva Jardim")
        val homVerdict = com.ligeirinho.filtrocorridas.engine.LocationRules.decide(
            homParts, homStreet,
            listOf(com.ligeirinho.filtrocorridas.engine.GeoFix(-22.905, -43.182, com.ligeirinho.filtrocorridas.engine.FixPrecision.NUMBER)),
            listOf(penhaZone), emptyList()
        )
        assertEquals(com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.OUTSIDE, homVerdict.kind)
    }

    @Test
    fun `estacao BRT com apelido entre parenteses preserva referencia e resolve no POI`() {
        // Caso real da 99: "Estação de BRT Ibiapina Olaria(Cacique de Ramos), Rua Doutor Alfredo Barcelos, Olaria"
        val cleaned = com.ligeirinho.filtrocorridas.engine.AddressParser.cleanPoiForSearch(
            "Estação de BRT Ibiapina Olaria(Cacique de Ramos)"
        )
        assertEquals("Estação de BRT Ibiapina Olaria (Cacique de Ramos)", cleaned)
        // Traducao em ingles dentro de parenteses continua sendo removida mesmo em estacao
        assertEquals(
            "Estação de Metrô Central",
            com.ligeirinho.filtrocorridas.engine.AddressParser.cleanPoiForSearch("Estação de Metrô Central (Central Station)")
        )
        // POI comum (nao transporte) continua removendo parenteses descritivos
        assertEquals(
            "Praça do Parque União",
            com.ligeirinho.filtrocorridas.engine.AddressParser.cleanPoiForSearch("Praça do Parque União(The Union Square Park)")
        )

        val parts = com.ligeirinho.filtrocorridas.engine.AddressParser.parse(
            "Estação de BRT Ibiapina Olaria(Cacique de Ramos), Rua Doutor Alfredo Barcelos, Olaria"
        )
        assertTrue(
            "poiWithStreetQuery deve preservar (Cacique de Ramos)",
            parts.poiWithStreetQuery(restrictToRj = true)?.contains("Cacique de Ramos") == true
        )
        val osmHit = RemoteGeoHit(
            lat = -22.84858,
            lng = -43.26544,
            street = null,
            number = null,
            district = null,
            subDistrict = null,
            locality = "Rio de Janeiro",
            region = "RJ",
            placeType = "PointOfInterest",
            title = "Olaria (Cacique de Ramos)"
        )
        val fixes = com.ligeirinho.filtrocorridas.engine.GeoCandidateRules.classifyRemotePoiBatch(
            listOf(osmHit), parts, true, null, null, emptyList()
        )
        assertEquals(1, fixes.size)
        assertEquals(-22.84858, fixes.first().lat, 0.0001)
        assertEquals(false, fixes.first().rejectOnly)
    }
}
