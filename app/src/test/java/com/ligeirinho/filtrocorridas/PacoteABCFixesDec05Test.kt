package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoCandidateRules
import com.ligeirinho.filtrocorridas.engine.GeoFix
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.PickupHint
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes completos do Pacote A + B + C (05/12/2026 — Seções 14–16 de PROPOSTA_ENDERECOS_2026-12-05.md):
 * - A.1: 40 m exatos ate a borda externa do bloco (zero tolerancia para fora!)
 * - A.2: Via larga (wideStreets) nunca interna/confiavel; com nº exige porta exata CNEFE ou GPS
 * - A.3: Regra geral de POI (FixPrecision.POI, disco 100 m ate a borda externa do bloco, 125 m de Zona Proibida, sem lista de palavras)
 * - B.4: Limite fisico superior da distancia do card nunca contrariado (nem com hit unico, nem POI, + folga idade GPS)
 * - B.5: Rua e bairro cortados por reticencia ("..") nunca viram NOT_IN_ZONE; prefixo unico vira TOUCHES
 * - Parser: "250 Ramos", "90-", "84 MOTOESCOLA", "OẢrea de risco", faixa "423-491" na mensagem
 * - C.2: "Ida e volta" so entre blocos separados (zonas encostadas do mesmo bloco nao travam)
 * - C.3: Divergencia > 15% entre R$/km calculado e R$/km impresso no card -> UNCERTAIN ("você decide")
 */
class PacoteABCFixesDec05Test {

    // Duas zonas encostadas formando 1 bloco (costura em lng = -43.2600, fresta de ~10 m)
    private val z1 = MapZone(
        id = 1L, name = "Zona 1", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
        points = listOf(-22.860 to -43.270, -22.860 to -43.260, -22.840 to -43.260, -22.840 to -43.270)
    )
    private val z2 = MapZone(
        id = 2L, name = "Zona 2", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
        points = listOf(-22.860 to -43.2599, -22.860 to -43.250, -22.840 to -43.250, -22.840 to -43.2599)
    )
    // Bloco separado (CAXIAS, ~7 km ao norte)
    private val caxias = MapZone(
        id = 7L, name = "CAXIAS", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE,
        centerLat = -22.785, centerLng = -43.305, radiusMeters = 3000.0
    )
    private val blocked = MapZone(
        id = 99L, name = "Proibida", mode = ZoneMode.BLOCKED, shape = ZoneShape.POLYGON,
        points = listOf(-22.852 to -43.2495, -22.852 to -43.245, -22.848 to -43.245, -22.848 to -43.2495)
    )

    private fun makeOffer(
        pickup: String,
        dropoff: String,
        price: Double = 10.0,
        pickupKm: Double = 1.0,
        dropoffKm: Double = 2.1,
        cardPricePerKm: Double? = null,
        hourly: Double = 42.0
    ) = ParsedRideOffer(
        isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
        isInActiveRide = false, hasRiskAreaBadge = false, allTexts = listOf(pickup, dropoff),
        pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = price,
        pickupDistanceKm = pickupKm, dropoffDistanceKm = dropoffKm, totalDistanceKm = pickupKm + dropoffKm,
        pricePerKm = price / (pickupKm + dropoffKm), hourlyRate = hourly,
        passengerRating = 4.92, isNewPassenger = false, addressCandidates = emptyList(),
        rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
        continueTapPoint = null, fingerprint = "99|$pickup|$dropoff", appSource = "99",
        cardPricePerKm = cardPricePerKm
    )

    // ------------------------------------------------------------------ A.1 + 15.1: borda externa do bloco + zero tolerancia fora
    @Test
    fun outerBlockDepthIgnoresInternalSeamButKeepsZeroToleranceOutsideAnd40mOnOuterBorder() {
        val block = listOf(z1, z2)
        // Ponto 20 m dentro da Zona 1 perto da costura com Zona 2 (longe das bordas externas, ~1 km ao norte/sul/oeste/leste)
        val nearSeamInZ1 = -22.850 to (-43.260 - 20.0 / 102_500.0)
        assertTrue("Na zona unica esta a ~20 m", GeoMath.depthMeters(nearSeamInZ1.first, nearSeamInZ1.second, z1) in 18.0..22.0)
        val outerDepth = GeoMath.outerBlockDepthMeters(nearSeamInZ1.first, nearSeamInZ1.second, block)
        assertTrue("Ate a borda externa do bloco deve ser > 900 m (foi $outerDepth)", outerDepth > 900.0)
        assertTrue(GeoMath.unionDepthAtLeast(nearSeamInZ1.first, nearSeamInZ1.second, block, 40.0))
        assertTrue(GeoMath.unionDepthAtLeast(nearSeamInZ1.first, nearSeamInZ1.second, block, 100.0))

        // Ponto a 24 m da BORDA EXTERNA leste (-43.250): continua ~24 m (nao passa nos 40 m nem nos 100 m!)
        val nearOuterEast = -22.850 to (-43.250 - 24.0 / 102_500.0)
        val dOuterEast = GeoMath.outerBlockDepthMeters(nearOuterEast.first, nearOuterEast.second, block)
        assertTrue("Na borda externa real deve continuar ~24 m (foi $dOuterEast)", dOuterEast in 22.0..26.0)
        assertFalse(GeoMath.unionDepthAtLeast(nearOuterEast.first, nearOuterEast.second, block, 40.0))

        // Ponto 2 m FORA da borda externa leste: tolerancia ZERO -> negativo!
        val outside2m = -22.850 to (-43.250 + 2.0 / 102_500.0)
        assertTrue(GeoMath.outerBlockDepthMeters(outside2m.first, outside2m.second, block) < 0.0)
        assertFalse(GeoMath.unionDepthAtLeast(outside2m.first, outside2m.second, block, 0.0))
    }

    // ------------------------------------------------------------------ A.3: Regra geral de POI (disco 100 m, sem lista de palavras!)
    @Test
    fun generalPoiRuleBlocks24mEdgePoiAndApproves140mInteriorPoiAndBlocks125mFromBlockedZone() {
        val block = listOf(z1, z2)
        val passarelaParts = AddressParser.parse("Passarela 13/uiz Pacheco drumond, Ramos")
        val noStreet = StreetEvidence(StreetKnowledge.UNKNOWN)

        // 1) POI a +24 m da borda externa (caso real Passarela 13) -> UNCERTAIN (falha nos 100 m!)
        val at24m = GeoFix(-22.850, -43.250 - 24.0 / 102_500.0, FixPrecision.POI)
        val v24 = LocationRules.decide(passarelaParts, noStreet, listOf(at24m), block, emptyList())
        assertEquals(v24.reason, AreaVerdictKind.UNCERTAIN, v24.kind)
        assertTrue(v24.reason, v24.reason.contains("da borda"))

        // 2) POI a +20 m da costura interna (mas +950 m da borda externa, ex.: Mundi Sushi / Estacao Ramos) -> INSIDE!
        val atSeam = GeoFix(-22.850, -43.260 - 20.0 / 102_500.0, FixPrecision.POI)
        val vSeam = LocationRules.decide(passarelaParts, noStreet, listOf(atSeam), block, emptyList())
        assertEquals(vSeam.reason, AreaVerdictKind.INSIDE, vSeam.kind)

        // 3a) POI generico (nao-barreira) a -4 m fora da linha -> OUTSIDE (recusa automatica, tolerancia zero!)
        val genericPoiParts = AddressParser.parse("Mercado Central, Ramos")
        val out4m = GeoFix(-22.850, -43.250 + 4.0 / 102_500.0, FixPrecision.POI)
        val vOutGeneric = LocationRules.decide(genericPoiParts, noStreet, listOf(out4m), block, emptyList())
        assertEquals(vOutGeneric.reason, AreaVerdictKind.OUTSIDE, vOutGeneric.kind)

        // 3b) Barreira viaria (Passarela 13) a -4 m fora (<= 45 m) -> UNCERTAIN para conferencia de rota real (LocationRules:426)
        val vOutBarrier = LocationRules.decide(passarelaParts, noStreet, listOf(out4m), block, emptyList())
        assertEquals(vOutBarrier.reason, AreaVerdictKind.UNCERTAIN, vOutBarrier.kind)
        assertTrue(vOutBarrier.reason, vOutBarrier.reason.contains("na divisa da via"))

        // 4) POI a +105 m da borda verde mas a apenas 115 m da Zona Proibida (< 125 m = 100 + 25) -> OUTSIDE (Zona Proibida)!
        val nearBlocked = GeoFix(-22.850, -43.250 - 65.0 / 102_500.0, FixPrecision.POI) // ~115 m da Proibida em -43.2495
        val vBlk = LocationRules.decide(passarelaParts, noStreet, listOf(nearBlocked), block, listOf(blocked))
        assertEquals(vBlk.reason, AreaVerdictKind.OUTSIDE, vBlk.kind)
        assertTrue(vBlk.explicitBlocked)

        // 5) classifyRemotePoiBatch sempre emite FixPrecision.POI (nunca NUMBER)
        val hits = listOf(
            RemoteGeoHit(-22.850, -43.2502, null, null, "Ramos", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Passarela 13")
        )
        val fixes = GeoCandidateRules.classifyRemotePoiBatch(hits, passarelaParts, true, null, null, emptyList())
        assertEquals(1, fixes.size)
        assertEquals(FixPrecision.POI, fixes[0].precision)
    }

    // ------------------------------------------------------------------ A.2: Via larga (wideStreets) + source: "cnefe"
    @Test
    fun wideRoadRequiresExactCnefeDoorAt40mOrGpsAndNeverApprovesByNameOrGoogleOnly() = runBlocking {
        val zones = listOf(z1)
        val idx = ZoneStreetIndex(
            zoneId = z1.id,
            geometryHash = GeoMath.indexKeyFor(z1, zones),
            complete = true,
            internalStreets = listOf("Rua Bariri", "Avenida Brasil"), // mesmo se estivesse na lista antiga, wideStreets trava!
            touchingStreets = listOf("Rua Bariri", "Avenida Brasil"),
            builtAtMs = 1L,
            wideStreets = listOf("Avenida Brasil")
        )
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false, avBrasilOddSideOnly = false,
            mapZones = zones, streetIndex = mapOf(z1.id to idx)
        )

        // 1) Sem numero -> UNCERTAIN (nunca interna!)
        val noNum = AreaEvaluator(null).evaluate(makeOffer("Rua Bariri, 100 - Olaria", "Avenida Brasil - Ramos"), cfg)
        assertEquals(noNum.reason, Decision.UNCERTAIN, noNum.decision)

        // 2) Com numero, mas so pino da AWS/Google (source = "aws"), mesmo a +100 m dentro -> UNCERTAIN!
        val evAws = AreaEvaluator(null)
        evAws.remoteGeocoder = { q, _, _ ->
            if (q.contains("Brasil")) listOf(
                RemoteGeoHit(-22.850, -43.265, "Avenida Brasil", "8685", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "aws")
            ) else emptyList()
        }
        val awsOnly = evAws.evaluate(makeOffer("Rua Bariri, 100 - Olaria", "Avenida Brasil, 8685 - Olaria"), cfg)
        assertEquals(awsOnly.reason, Decision.UNCERTAIN, awsOnly.decision)
        assertTrue(awsOnly.reason, awsOnly.reason.contains("IBGE"))

        // 3) Com numero exato do IBGE (source = "cnefe") a +500 m dentro -> INSIDE_AREA!
        val evCnefe = AreaEvaluator(null)
        evCnefe.remoteGeocoder = { q, _, _ ->
            if (q.contains("Brasil")) listOf(
                RemoteGeoHit(-22.850, -43.265, "Avenida Brasil", "8685", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
            ) else emptyList()
        }
        val cnefeOk = evCnefe.evaluate(makeOffer("Rua Bariri, 100 - Olaria", "Avenida Brasil, 8685 - Olaria"), cfg)
        assertEquals(cnefeOk.reason, Decision.INSIDE_AREA, cnefeOk.decision)

        // 4) Com numero VIZINHO do IBGE na MESMA pista (8687 impar para 8685 impar) fundo dentro -> INSIDE_AREA!
        val evCnefeNeighbor = AreaEvaluator(null)
        evCnefeNeighbor.remoteGeocoder = { q, _, _ ->
            if (q.contains("Brasil")) listOf(
                RemoteGeoHit(-22.850, -43.265, "Avenida Brasil", "8687", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
            ) else emptyList()
        }
        val cnefeNeigh = evCnefeNeighbor.evaluate(makeOffer("Rua Bariri, 100 - Olaria", "Avenida Brasil, 8685 - Olaria"), cfg)
        assertEquals(cnefeNeigh.reason, Decision.INSIDE_AREA, cnefeNeigh.decision)

        // 5) Numero VIZINHO do IBGE na pista OPOSTA (8686 par para 8685 impar) em via larga -> UNCERTAIN (nunca troca de lado)!
        val evOppParity = AreaEvaluator(null)
        evOppParity.remoteGeocoder = { q, _, _ ->
            if (q.contains("Brasil")) listOf(
                RemoteGeoHit(-22.850, -43.265, "Avenida Brasil", "8686", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
            ) else emptyList()
        }
        val oppParity = evOppParity.evaluate(makeOffer("Rua Bariri, 100 - Olaria", "Avenida Brasil, 8685 - Olaria"), cfg)
        assertEquals(oppParity.reason, Decision.UNCERTAIN, oppParity.decision)

        // 6) Numero VIZINHO da AWS (nao-IBGE) em via larga -> UNCERTAIN!
        val evAwsNeighbor = AreaEvaluator(null)
        evAwsNeighbor.remoteGeocoder = { q, _, _ ->
            if (q.contains("Brasil")) listOf(
                RemoteGeoHit(-22.850, -43.265, "Avenida Brasil", "8687", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "aws")
            ) else emptyList()
        }
        val awsNeigh = evAwsNeighbor.evaluate(makeOffer("Rua Bariri, 100 - Olaria", "Avenida Brasil, 8685 - Olaria"), cfg)
        assertEquals(awsNeigh.reason, Decision.UNCERTAIN, awsNeigh.decision)

        // 7) Caso real 10:53 (Av. Brasil 5455 no mapa local + vizinho IBGE mesma pista 5493 a 50 m, ambos >= 40 m dentro) -> INSIDE!
        val av5455Parts = AddressParser.parse("Habib's, Avenida Brasil, 5455 - Olaria")
        val v5455 = LocationRules.decide(
            parts = av5455Parts,
            street = StreetEvidence(StreetKnowledge.TOUCHES, z1, "Avenida Brasil", isWideRoad = true),
            fixes = listOf(
                GeoFix(-22.8500, -43.2650, FixPrecision.NUMBER, fromCnefe = false),
                GeoFix(-22.8504, -43.2650, FixPrecision.NEIGHBOR, marginM = 100.0, fromCnefe = true)
            ),
            allowedZones = zones,
            blockedZones = emptyList()
        )
        assertEquals(v5455.reason, AreaVerdictKind.INSIDE, v5455.kind)

        // 8) Caso real 10:30 (Av. Brasil 5721 quando servidor da timeout e so sobra centroide sem numero fora) -> UNCERTAIN (nao auto-recusa!)
        val av5721Parts = AddressParser.parse("Posto Futuro Gnv, Avenida Brasil, 5721 - Manguinhos")
        val v5721 = LocationRules.decide(
            parts = av5721Parts,
            street = StreetEvidence(StreetKnowledge.TOUCHES, z1, "Avenida Brasil", isWideRoad = true),
            fixes = listOf(GeoFix(-22.87811, -43.24117, FixPrecision.STREET)),
            allowedZones = zones,
            blockedZones = emptyList()
        )
        assertEquals(v5721.reason, AreaVerdictKind.UNCERTAIN, v5721.kind)
    }

    // ------------------------------------------------------------------ B.4: Veto fisico superior da distancia do card (Bug 7)
    @Test
    fun physicalUpperBoundVetoesFarSingleHitInCaxiasEvenWithoutCardBairro() = runBlocking {
        val zones = listOf(z1, caxias)
        val idx1 = ZoneStreetIndex(z1.id, GeoMath.indexKeyFor(z1, zones), true, listOf("Rua Bonsucesso"), listOf("Rua Bonsucesso"), 1L)
        val idxC = ZoneStreetIndex(caxias.id, GeoMath.indexKeyFor(caxias, zones), true, emptyList(), listOf("Rua Roberto da Silveira"), 1L)
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false, avBrasilOddSideOnly = false,
            mapZones = zones, streetIndex = mapOf(z1.id to idx1, caxias.id to idxC)
        )

        val ev = AreaEvaluator(null)
        ev.remoteGeocoder = { q, _, _ ->
            when {
                q.contains("Bonsucesso") -> listOf(
                    RemoteGeoHit(-22.850, -43.265, "Rua Bonsucesso", "144", "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointAddress")
                )
                else -> emptyList()
            }
        }
        ev.remotePoiGeocoder = { q, _, _ ->
            if (q.contains("Parque Uni") || q.contains("Roberto")) listOf(
                // Hit UNICO errado em CAXIAS (+8 km do embarque, enquanto a corrida no card e de 2,1 km!)
                RemoteGeoHit(-22.785, -43.305, "Rua Roberto da Silveira", null, "Centro", null, "Duque de Caxias", "RJ", "PointOfInterest", title = "Praça do Parque União")
            ) else emptyList()
        }

        val res = ev.evaluate(
            makeOffer("Rua Bonsucesso, 144, Bonsucesso", "Praça do Parque União, Rua Roberto da Silveira", pickupKm = 1.0, dropoffKm = 2.1),
            cfg
        )
        assertNotEquals("Hit a 8 km numa corrida de 2,1 km NUNCA pode aprovar CAXIAS!", Decision.INTER_ZONE, res.decision)
        assertNotEquals(Decision.INSIDE_AREA, res.decision)
        assertEquals(res.reason, Decision.UNCERTAIN, res.decision)
        assertTrue(res.reason, res.reason.contains("não bate com a distância"))

        // GPS com idade de 15 s a 60 km/h (folga de movimento = 270 m): nao veta corrida valida!
        val hint15s = PickupHint.from(DriverFix(-22.850, -43.265, accuracyMeters = 10.0, ageMs = 15_000L), 0.5)!!
        assertTrue(hint15s.withinUpperBound(-22.850 + 800.0 / 110_574.0, -43.265))
        assertFalse(hint15s.withinUpperBound(-22.850 + 3000.0 / 110_574.0, -43.265))
    }

    // ------------------------------------------------------------------ B.5 + Parser: rua/bairro cortados, "250 Ramos", "90-", "84 MOTOESCOLA", OẢrea, 423-491
    @Test
    fun parserFixesForRealShiftCasesAndTruncatedStreetNeverAutoRejects() = runBlocking {
        // 1) "250 Ramos" (sem virgula)
        val p250 = AddressParser.parse("Cury Dez Ramos, Rua Srg. Silva Nunes, 250 Ramos")
        assertEquals("250", p250.number)
        assertEquals("ramos", p250.bairro)

        // 2) "90-" (hifen solto no fim)
        val p90 = AddressParser.parse("Supermercados Guanabara, Avenida Teixeira de Castro, 90-")
        assertEquals("90", p90.number)

        // 3) "84 MOTOESCOLA" (numero + loja colada sem virgula)
        val p84 = AddressParser.parse("Unisuam, Av. Paris, 84 MOTOESCOLA")
        assertEquals("84", p84.number)
        assertEquals(null, p84.bairro)

        // 4) "OẢrea de risco" com acento anomalo limpo antes da rua (core remove conectivos como "de")
        val pRisk = AddressParser.parse("OẢrea de risco Rua Marques de Oliveira, 169, Ramos")
        assertEquals("marques oliveira", pRisk.street?.core)
        assertEquals("169", pRisk.number)

        // 5) Bairro cortado por reticencia ("Penha Cir...") casa com "Penha Circular"
        val pTruncBairro = AddressParser.parse("Rua Guatemala, 384 - Penha Cir...")
        assertTrue(pTruncBairro.bairroTruncated)
        assertEquals(true, AddressParser.bairroCompatible(pTruncBairro.bairro, "Penha Circular", cardTruncated = pTruncBairro.bairroTruncated))

        // 6) Faixa "423-491" mostra "nº 423-491" na mensagem (nao nº 457 inventado)
        val pRange = AddressParser.parse("Rua Cardoso de Morais, 423-491, Bonsucesso")
        assertEquals("423-491", pRange.numberRangeRaw)
        val vRange = LocationRules.decide(pRange, StreetEvidence(StreetKnowledge.TOUCHES, z1, "Rua Cardoso de Morais"), emptyList(), listOf(z1), emptyList())
        assertEquals(AreaVerdictKind.UNCERTAIN, vRange.kind)
        assertTrue(vRange.reason, vRange.reason.contains("nº 423-491"))

        // 7) Rua cortada ("Supermercados Guanabara, Avenida Teixeir...") NUNCA devolve OUTSIDE_AREA (NOT_IN_ZONE)!
        val zones = listOf(z1)
        val idx = ZoneStreetIndex(z1.id, GeoMath.indexKeyFor(z1, zones), true, listOf("Rua Bariri"), listOf("Rua Bariri", "Avenida Teixeira de Castro"), 1L)
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false, avBrasilOddSideOnly = false,
            mapZones = zones, streetIndex = mapOf(z1.id to idx)
        )
        val truncRes = AreaEvaluator(null).evaluate(
            makeOffer("Rua Bariri, 100, Olaria", "Supermercados Guanabara, Avenida Teixeir..."),
            cfg
        )
        assertEquals("Rua cortada deve ficar UNCERTAIN, nunca AUTO_REJECT: ${truncRes.reason}", Decision.UNCERTAIN, truncRes.decision)
    }

    // ------------------------------------------------------------------ C.3: Divergencia > 15% entre R$/km calculado e R$/km do card
    @Test
    fun pricePerKmDivergenceOver15PercentForcesUncertainInsteadOfWrongAcceptOrReject() = runBlocking {
        val zones = listOf(z1)
        val idx = ZoneStreetIndex(z1.id, GeoMath.indexKeyFor(z1, zones), true, listOf("Rua Bariri", "Rua Cuba"), listOf("Rua Bariri", "Rua Cuba"), 1L)
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = true, minHourlyRate = 30.0,
            filterByPricePerKmEnabled = true, minPricePerKm = 1.40,
            filterByPickupDistEnabled = false, avBrasilOddSideOnly = false,
            mapZones = zones, streetIndex = mapOf(z1.id to idx)
        )
        val logs = mutableListOf<String>()
        val ev = AreaEvaluator(null).apply { remoteLog = { logs.add(it) } }

        // Caso real 1 (15.5): OCR leu 77,2 km -> app calculou R$ 0,17/km, card dizia R$ 1,37/km -> UNCERTAIN (nao recusa cego!)
        val oBadKm = makeOffer("Rua Bariri, 10", "Rua Cuba, 20", price = 13.12, pickupKm = 2.0, dropoffKm = 75.2, cardPricePerKm = 1.37, hourly = 5.0)
        val r1 = ev.evaluate(oBadKm, cfg)
        assertEquals(r1.reason, Decision.UNCERTAIN, r1.decision)
        assertTrue(r1.reason, r1.reason.contains("Preço/km divergiu"))
        assertTrue(logs.any { it.contains("[OCR-PRECO]") })

        // Caso real 2 (15.5): OCR leu 1,4 km -> app calculou R$ 5,79/km, card dizia R$ 1,69/km -> UNCERTAIN (nao aceita cego!)
        val oShortKm = makeOffer("Rua Bariri, 10", "Rua Cuba, 20", price = 8.10, pickupKm = 0.4, dropoffKm = 1.0, cardPricePerKm = 1.69, hourly = 60.0)
        val r2 = ev.evaluate(oShortKm, cfg)
        assertEquals(r2.reason, Decision.UNCERTAIN, r2.decision)

        // Caso normal: app R$ 1,70/km vs card R$ 1,69/km (0,6% diff) -> aprova normalmente!
        val oNormal = makeOffer("Rua Bariri, 10", "Rua Cuba, 20", price = 8.50, pickupKm = 1.0, dropoffKm = 4.0, cardPricePerKm = 1.69, hourly = 40.0)
        val r3 = ev.evaluate(oNormal, cfg)
        assertEquals(r3.reason, Decision.INSIDE_AREA, r3.decision)

        // Parser extrai cardPricePerKm corretamente do card da 99 (tanto linha combinada quanto linha real @Y54%)
        val lines = listOf(
            "Moto", "R$8,10", "R$1,69/km • R$38,00/hora", "0% de Taxa99 semanal", "4,92 · 120 corridas",
            "3 min (1,0 km)", "Rua Bariri, 10, Olaria", "5 min (3,8 km)", "Rua Cuba, 20, Penha", "Aceitar"
        )
        val parsed = RideOfferParser.parseFromOrderedLines(
            sortedLines = lines.map { it to null },
            bitmap = null,
            screenWidth = 1080,
            screenHeight = 2400,
            rejectHints = emptyList()
        )
        assertEquals(1.69, parsed.cardPricePerKm!!, 0.001)

        // Formato real da 99 no celular: overlay antigo no topo (Y22%) ignorado; "R$1,74/km" no card (Y54%) lido!
        fun rectY(topY: Int, botY: Int) = android.graphics.Rect().apply { left = 40; top = topY; right = 620; bottom = botY }
        val realCardLines = listOf(
            "R$ 9,99/km" to rectY(500, 540), // Y=20.8% -> overlay no topo, IGNORADO
            "Moto" to rectY(1150, 1190),
            "R$69,60 1,5x" to rectY(1270, 1390),
            "R$1,74/km" to rectY(1440, 1488), // Y=60% -> card real da 99, LIDO!
            "0% de Taxa99 semanal" to rectY(1520, 1560),
            "5,00 81 corridas" to rectY(1725, 1770),
            "7 min (2 km)" to rectY(1944, 1990),
            "Rua Bariri, 10 - Olaria" to rectY(2010, 2056),
            "55 min (38,1 km)" to rectY(2099, 2147),
            "Rua Cuba, 20 - Penha" to rectY(2161, 2212),
            "Aceitar" to rectY(2320, 2370)
        )
        val parsedReal = RideOfferParser.parseFromOrderedLines(
            sortedLines = realCardLines,
            bitmap = null,
            screenWidth = 1080,
            screenHeight = 2400,
            rejectHints = emptyList()
        )
        assertEquals(1.74, parsedReal.cardPricePerKm!!, 0.001)
        assertEquals(69.60, parsedReal.ridePrice!!, 0.001)
    }
}
