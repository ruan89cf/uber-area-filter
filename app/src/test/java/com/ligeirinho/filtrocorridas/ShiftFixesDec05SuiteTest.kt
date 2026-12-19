package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.DropoffHint
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoBox
import com.ligeirinho.filtrocorridas.engine.GeoCandidate
import com.ligeirinho.filtrocorridas.engine.GeoCandidateRules
import com.ligeirinho.filtrocorridas.engine.GeoFix
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.PickupHint
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.StreetEvidence
import com.ligeirinho.filtrocorridas.engine.StreetKnowledge
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes unitarios completos das correcoes do turno real de 05/12/2026:
 * 1. GeoMath: fresta interna de linha ferrea (<= 45 m, angulo >= 150 graus) + raio pela normal externa (zero buraco em T, zero tolerancia fora!)
 * 2. Via larga (Av. Brasil 6505 e 5085): coerencia por melhor precisao, convergencia local+IBGE sem bairro e mensagem honesta
 * 3. Recorte OCR de bairro na margem direita ("Ramo"/"Ram" -> "Ramos") + fallback sem bairro na query
 * 4. Rua Brasil 7 nao casa com Avenida Brasil 8; B.4 bbox de rua (Dom Da Tapioca / Rua Leopoldo Bulhoes) + anyMatchedDistanceVeto
 * 5. Conferencia obrigatoria de rota/passarela ANTES de Decision.UNCERTAIN (coordenadas populadas + guarda de pino aproximado)
 * 6. RideLedgerTracker: fim da corrida fantasma #205 (Nicaraqua/Nicaragua) e fila nao confirmada #201 (preservando #210)
 */
class ShiftFixesDec05SuiteTest {

    // Dois poligonos contiguos (tocam ao sul, abrem fresta ferrea de 34 m ao centro-norte) formando 1 bloco!
    // mLng ~ 102_500 m/grau na lat -22.85
    private val mLng = 102_570.0
    private val mLat = 110_574.0

    // Zona Oeste (Zona 4): x in [-500, 0] no sul (y in [0, 300]), recua para x = -17 m no norte (y in [300, 1000])
    private val zWest = MapZone(
        id = 4L, name = "Zona 4", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
        points = listOf(
            (-22.855) to (-43.260 - 500.0 / mLng),
            (-22.855) to (-43.260),
            (-22.855 + 300.0 / mLat) to (-43.260),
            (-22.855 + 300.0 / mLat) to (-43.260 - 17.0 / mLng),
            (-22.855 + 1000.0 / mLat) to (-43.260 - 17.0 / mLng),
            (-22.855 + 1000.0 / mLat) to (-43.260 - 500.0 / mLng)
        )
    )

    // Zona Leste (Zona 1): x in [0, +500] no sul (toca Zona 4 em x=0!), recua para x = +17 m no norte (fresta total = 34 m)
    private val zEast = MapZone(
        id = 1L, name = "Zona 1", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
        points = listOf(
            (-22.855) to (-43.260),
            (-22.855) to (-43.260 + 500.0 / mLng),
            (-22.855 + 1000.0 / mLat) to (-43.260 + 500.0 / mLng),
            (-22.855 + 1000.0 / mLat) to (-43.260 + 17.0 / mLng),
            (-22.855 + 300.0 / mLat) to (-43.260 + 17.0 / mLng),
            (-22.855 + 300.0 / mLat) to (-43.260)
        )
    )

    private val blockZones = listOf(zEast, zWest)

    private fun makeOffer(
        pickup: String,
        dropoff: String,
        price: Double = 9.0,
        pickupKm: Double = 0.8,
        dropoffKm: Double = 2.0,
        hourly: Double = 36.0,
        fp: String = "$pickup|$dropoff"
    ) = ParsedRideOffer(
        isRideOffer = true, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
        isInActiveRide = false, hasRiskAreaBadge = false, allTexts = listOf(pickup, dropoff),
        pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = price,
        pickupDistanceKm = pickupKm, dropoffDistanceKm = dropoffKm, totalDistanceKm = pickupKm + dropoffKm,
        pricePerKm = price / (pickupKm + dropoffKm), hourlyRate = hourly,
        passengerRating = 4.95, isNewPassenger = false, addressCandidates = emptyList(),
        rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
        continueTapPoint = null, fingerprint = fp, appSource = "99"
    )

    // ------------------------------------------------------------------ 1. GeoMath: fresta interna + normal externa + zero tolerancia fora
    @Test
    fun internalRailwayGapBridgedWhileOuterBorderAndTJunctionKeepZeroTolerance() {
        // 1) Ponto ensanduichado no meio da fresta ferrea de 34 m (y = 650 m, x = +3 m: -14 m da Zona 1, -20 m da Zona 4)
        val inGapLat = -22.855 + 650.0 / mLat
        val inGapLng = -43.260 + 3.0 / mLng
        assertTrue(GeoMath.depthMeters(inGapLat, inGapLng, zEast) < 0.0)
        assertTrue(GeoMath.depthMeters(inGapLat, inGapLng, zWest) < 0.0)
        val gapEff = GeoMath.effectiveZoneDepth(inGapLat, inGapLng, blockZones)
        assertNotNull(gapEff)
        assertEquals("Deve escolher a zona mais proxima (Zona 1)", zEast.id, gapEff!!.first.id)
        assertTrue("Profundidade ate a borda externa deve ser >= 300 m (foi ${gapEff.second})", gapEff.second > 300.0)
        assertTrue(GeoMath.unionDepthAtLeast(inGapLat, inGapLng, blockZones, LocationRules.POI_MIN_DEPTH_M))

        val poiVerdict = LocationRules.decide(
            AddressParser.parse("Passarela de Olaria Supervia, Olaria"),
            StreetEvidence(StreetKnowledge.UNKNOWN),
            listOf(GeoFix(inGapLat, inGapLng, FixPrecision.POI)),
            blockZones,
            emptyList()
        )
        assertEquals(poiVerdict.reason, AreaVerdictKind.INSIDE, poiVerdict.kind)

        // 2) Caso Rua Leopoldina Rego 578: ponto +33 m dentro da Zona 1 perto da costura ferrea de 34 m (longe das bordas externas)
        val leoLat = -22.855 + 650.0 / mLat
        val leoLng = -43.260 + (17.0 + 33.0) / mLng
        val leoOuter = GeoMath.outerBlockDepthMeters(leoLat, leoLng, blockZones)
        assertTrue("Costura ferrea de 34 m nao e borda externa: profundidade deve ser > 300 m (foi $leoOuter)", leoOuter > 300.0)
        assertTrue(GeoMath.unionDepthAtLeast(leoLat, leoLng, blockZones, LocationRules.NUMBER_MIN_DEPTH_M))

        // 3) Canto em T na borda externa SUL (y = +10 m dentro, x = 0 exatamente onde Zona 1 e Zona 4 se encontram):
        //    NAO pode ter buraco na borda externa! Deve continuar ~10 m (< 40 m)!
        val tJunctionLat = -22.855 + 10.0 / mLat
        val tJunctionLng = -43.260
        val tDepth = GeoMath.outerBlockDepthMeters(tJunctionLat, tJunctionLng, blockZones)
        assertTrue("Canto em T na borda externa deve medir ~10 m (foi $tDepth)", tDepth in 8.0..13.0)
        assertFalse(GeoMath.unionDepthAtLeast(tJunctionLat, tJunctionLng, blockZones, LocationRules.NUMBER_MIN_DEPTH_M))

        // 4) Boca externa NORTE da fresta de 34 m (2 m FORA da borda norte em y = 1002 m, x = 0):
        //    NAO pode ser ensanduichado — tolerancia ZERO fora da borda externa!
        val mouthOutLat = -22.855 + 1002.0 / mLat
        val mouthOutLng = -43.260
        assertTrue(
            "Ponto 2 m fora da boca externa da fresta deve continuar negativo!",
            GeoMath.outerBlockDepthMeters(mouthOutLat, mouthOutLng, blockZones) < 0.0
        )

        // 5) Ponto 1 m fora da borda externa sul (Av. Brasil): tolerancia ZERO!
        val southOutLat = -22.855 - 1.0 / mLat
        assertTrue(GeoMath.outerBlockDepthMeters(southOutLat, -43.260 + 100.0 / mLng, blockZones) < 0.0)
    }

    // ------------------------------------------------------------------ 2. Via larga: Av. Brasil 6505 e 5085
    @Test
    fun avBrasil6505CoherentNumberNotPoisonedByStreetHitAnd5085NoBairroAgreesWithLocal() {
        // Caso real 12:32:49: "Stop Time, Avenida Brasil, 6505 - Bonsucesso"
        // AWS/IBGE devolve 6505 (Ramos) + 6431 (Bonsucesso) + Avenida Brasil (STREET a 900 m)
        val parts6505 = AddressParser.parse("Stop Time, Avenida Brasil, 6505 - Bonsucesso")
        val driver = DriverFix(-22.86319, -43.25144, accuracyMeters = 2.0, ageMs = 0L)
        val pickupHint = PickupHint.from(driver, 1.2)!!
        val hits6505 = listOf(
            RemoteGeoHit(-22.85741, -43.24798, "Avenida Brasil", "6431", "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"),
            RemoteGeoHit(-22.85518, -43.24854, "Avenida Brasil", "6505", "Ramos", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"),
            RemoteGeoHit(-22.85100, -43.24950, "Avenida Brasil", null, "Ramos", null, "Rio de Janeiro", "RJ", "Street", source = "aws")
        )
        val fixes6505 = GeoCandidateRules.classifyRemoteBatch(hits6505, parts6505, restrictToRj = true, pickupHint = pickupHint)
        val exact6505 = fixes6505.firstOrNull { it.precision == FixPrecision.NUMBER && it.fromCnefe }
        assertNotNull("Porta exata 6505 do IBGE deve ser preservada", exact6505)
        assertFalse("6505 coerente na melhor precisao NUMBER nao pode ficar rejectOnly!", exact6505!!.rejectOnly)

        // Homonimo com 2 portas exatas 6505 separadas por > 300 m: NAO pode aprovar cego!
        val homonymHits = listOf(
            RemoteGeoHit(-22.85518, -43.24854, "Avenida Brasil", "6505", "Ramos", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"),
            RemoteGeoHit(-22.86050, -43.24800, "Avenida Brasil", "6505", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
        )
        val homonymFixes = GeoCandidateRules.classifyRemoteBatch(homonymHits, parts6505, restrictToRj = true, pickupHint = pickupHint)
        assertTrue("Dois NUMBER > 300 m nao podem virar rejectOnly=false!", homonymFixes.none { it.precision == FixPrecision.NUMBER && !it.rejectOnly })

        // Caso real 12:22:49: "McDonald's, Avenida Brasil, 5085" (sem bairro, em corrida ativa -> pickupHint = null)
        // Geocoder local achou -22.86978, -43.24739 (NUMBER), IBGE achou -22.86954, -43.24735 (27 m de distancia!)
        val parts5085 = AddressParser.parse("McDonald's, Avenida Brasil, 5085")
        val localFixes = listOf(GeoFix(-22.86978, -43.24739, FixPrecision.NUMBER))
        val hits5085 = listOf(
            RemoteGeoHit(-22.86954, -43.24735, "Avenida Brasil", "5085", "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
        )
        val fixes5085 = GeoCandidateRules.classifyRemoteBatch(
            hits5085, parts5085, restrictToRj = true, pickupHint = null, dropoffHint = null, localRefFixes = localFixes
        )
        val exact5085 = fixes5085.firstOrNull { it.precision == FixPrecision.NUMBER && it.fromCnefe }
        assertNotNull("IBGE 5085 concordando a 27 m com local deve ser aceito", exact5085)
        assertFalse(exact5085!!.rejectOnly)

        // Mensagem honesta na via larga quando CNEFE existe mas ficou rejectOnly por bairro divergente
        val blockedWideVerdict = LocationRules.decide(
            parts6505,
            StreetEvidence(StreetKnowledge.TOUCHES, zEast, "Avenida Brasil", isWideRoad = true),
            listOf(GeoFix(-22.855 + 500.0 / mLat, -43.260 + 200.0 / mLng, FixPrecision.NUMBER, rejectOnly = true, fromCnefe = true)),
            listOf(zEast),
            emptyList()
        )
        assertEquals(AreaVerdictKind.UNCERTAIN, blockedWideVerdict.kind)
        assertFalse("Nao pode mentir 'sem porta exata do IBGE'!", blockedWideVerdict.reason.contains("sem porta exata"))
        assertTrue(blockedWideVerdict.reason, blockedWideVerdict.reason.contains("bairro diverge"))
    }

    // ------------------------------------------------------------------ 3. OCR recorte bairro ("Ramo"/"Ram") + fallback query
    @Test
    fun ocrClippedBairroMatchesRamosAndTriggersRemoteFallbackWithoutBairro() = runBlocking {
        assertEquals(true, AddressParser.bairroCompatible("Ramo", "Ramos", cardTruncated = false))
        assertEquals(true, AddressParser.bairroCompatible("Ram", "Ramos", cardTruncated = false))
        assertEquals(true, AddressParser.bairroCompatible("Olar", "Olaria", cardTruncated = false))
        assertEquals(false, AddressParser.bairroCompatible("Ram", "Penha", cardTruncated = false))
        assertEquals(false, AddressParser.bairroCompatible("Mar", "Maracanã", cardTruncated = false))
        assertEquals(false, AddressParser.bairroCompatible("Ca", "Caju", cardTruncated = false))

        // Simula 11:42:01 "Rua Marques de Oliveira, 150, Ramo": query com "Ramo" retorna vazio, fallback sem bairro retorna "Ramos"!
        val z = zEast
        val insideLat = -22.855 + 500.0 / mLat
        val insideLng = -43.260 + 250.0 / mLng
        val idx = ZoneStreetIndex(
            z.id, GeoMath.indexKeyFor(z, listOf(z)), true,
            internalStreets = listOf("Rua Uranos"),
            touchingStreets = listOf("Rua Uranos", "Rua Marques de Oliveira"),
            builtAtMs = 1L
        )
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false, avBrasilOddSideOnly = false,
            mapZones = listOf(z), streetIndex = mapOf(z.id to idx)
        )
        val queriesSeen = mutableListOf<String>()
        val ev = AreaEvaluator(null).apply {
            remoteGeocoder = { q, _, _ ->
                queriesSeen += q
                if (q.contains("Ramo")) emptyList()
                else listOf(
                    RemoteGeoHit(insideLat, insideLng, "Rua Marques de Oliveira", "150", "Ramos", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
                )
            }
        }
        val res = ev.evaluate(makeOffer("Rua Uranos, 100, Ramos", "Rua Marques de Oliveira, 150, Ramo"), cfg)
        assertEquals(res.reason, Decision.INSIDE_AREA, res.decision)
        assertNotNull("Destino com bairro cortado 'Ramo' deve resolver coordenada exata!", res.dropoffCoord)
        assertTrue("Deve ter tentado fallback sem 'Ramo': $queriesSeen", queriesSeen.any { !it.contains("Ramo") })
    }

    // ------------------------------------------------------------------ 4. Rua Brasil 7 x Av Brasil 8 + B.4 Street bbox
    @Test
    fun singleWordDifferentStreetTypeRejectedAndStreetBboxUsesClosestPointForUpperBound() {
        // Rua Brasil 7 NUNCA pode casar com Avenida Brasil 8 em via larga (wideStreets)!
        val avBrasil8 = AddressParser.parse("Auto Posto Bam Bam, Avenida Brasil, 8 - Ramos")
        val ruaBrasil7 = GeoCandidate(-22.84255, -43.25090, "Rua Brasil", "7", "7", "Ramos", "Rio de Janeiro", "RJ", "RJ", null)
        assertEquals(null, GeoCandidateRules.classify(ruaBrasil7, avBrasil8, restrictToRj = true, isWideRoad = true))
        val ruaBrasilHit = RemoteGeoHit(-22.84255, -43.25090, "Rua Brasil", "7", "Ramos", null, "Rio de Janeiro", "RJ", "PointAddress")
        assertTrue(GeoCandidateRules.classifyRemoteBatch(listOf(ruaBrasilHit), avBrasil8, restrictToRj = true, isWideRoad = true).isEmpty())
        // Vias normais (TV. dos Campeoes <-> Avenida dos Campeoes, Rua Raul Soares <-> Avenida Raul Soares) continuam casando!
        assertTrue(
            AddressParser.sameCoreAnyType(
                AddressParser.streetKeyOf("TV. dos Campeões")!!,
                AddressParser.streetKeyOf("Avenida dos Campeões")!!
            )
        )
        assertTrue(
            AddressParser.sameCoreAnyType(
                AddressParser.streetKeyOf("Rua Raul Soares")!!,
                AddressParser.streetKeyOf("Avenida Raul Soares")!!
            )
        )

        // B.4 Street bbox (caso Dom Da Tapioca / Rua Leopoldo Bulhoes - Benfica):
        // centro da avenida fica a 2,7 km do embarque (> 1,9 km do card), mas a ponta norte da caixa fica a 1,5 km!
        val dropHint = DropoffHint(pickupLat = -22.86508, pickupLng = -43.25335, pickupMarginM = 30.0, km = 1.9)
        val streetBox = GeoBox(south = -22.896, west = -43.250, north = -22.878, east = -43.242)
        assertFalse("Ponto medio isolado excede 1,9 km", dropHint.withinUpperBound(-22.88847, -43.24553))
        assertTrue("Borda mais proxima da caixa da rua cabe nos 1,9 km", dropHint.withinUpperBoundBox(streetBox))

        val leopoldoParts = AddressParser.parse("Dom Da Tapioca, Rua Leopoldo Bulhões - Benfica, Rio de Janeiro")
        val leopoldoHit = RemoteGeoHit(
            lat = -22.88847, lng = -43.24553,
            street = "Rua Leopoldo de Bulhões", number = null,
            district = "Benfica", subDistrict = null, locality = "Rio de Janeiro", region = "RJ",
            placeType = "Street", bbox = streetBox, source = "aws"
        )
        val classified = GeoCandidateRules.classifyRemoteBatch(listOf(leopoldoHit), leopoldoParts, true, dropoffHint = dropHint)
        assertEquals("Rua fora da area com bbox dentro da distancia nao pode ser descartada!", 1, classified.size)
        assertFalse(classified[0].rejectOnly)
        assertEquals(FixPrecision.STREET, classified[0].precision)

        // anyMatchedDistanceVeto ignora POIs nao relacionados (ex.: "Restaurante de Olaria" longe)
        val unrelatedPoi = RemoteGeoHit(-22.920, -43.224, null, null, "Tijuca", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Restaurante Aleatório")
        val passarelaParts = AddressParser.parse("Passarela de Olaria Supervia, Olaria")
        assertFalse(
            GeoCandidateRules.anyMatchedDistanceVeto(listOf(unrelatedPoi), passarelaParts, true, null, dropHint, isPoi = true)
        )
    }

    // ------------------------------------------------------------------ 5. Rota obrigatoria ANTES de Decision.UNCERTAIN
    @Test
    fun uncertainOfferPopulatesRoutingCoordsAndMandatoryRouteRejectsPassarelaAndDetours() = runBlocking {
        // Embarque +15 m dentro da borda sul (UNCERTAIN na divisa!), destino bem dentro -> EvaluationResult DEVE trazer pickupCoords e dropoffCoord!
        val z = zEast
        val pickLat = -22.855 + 15.0 / mLat
        val pickLng = -43.260 + 250.0 / mLng
        val dropLat = -22.855 + 500.0 / mLat
        val dropLng = -43.260 + 250.0 / mLng
        val idx = ZoneStreetIndex(
            z.id, GeoMath.indexKeyFor(z, listOf(z)), true,
            internalStreets = emptyList(),
            touchingStreets = listOf("Rua Dona Isabel", "Rua Bariri"),
            builtAtMs = 1L
        )
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = true, minHourlyRate = 28.0,
            filterByPricePerKmEnabled = true, minPricePerKm = 1.40,
            filterByPickupDistEnabled = true, maxPickupDistanceKm = 2.5,
            avBrasilOddSideOnly = false, trafficCheckEnabled = true,
            mapZones = listOf(z), streetIndex = mapOf(z.id to idx)
        )
        val ev = AreaEvaluator(null).apply {
            remoteGeocoder = { q, _, _ ->
                if (q.contains("Isabel")) listOf(
                    RemoteGeoHit(pickLat, pickLng, "Rua Dona Isabel", "483", "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
                ) else listOf(
                    RemoteGeoHit(dropLat, dropLng, "Rua Bariri", "100", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
                )
            }
        }
        val offer = makeOffer("Rua Dona Isabel, 483, Bonsucesso", "Rua Bariri, 100, Olaria", price = 9.0, pickupKm = 0.7, dropoffKm = 2.0, hourly = 36.0)
        val eval = ev.evaluate(offer, cfg)
        assertEquals(eval.reason, Decision.UNCERTAIN, eval.decision)
        assertTrue("UNCERTAIN deve popular pickupCoords!", eval.pickupCoords.isNotEmpty())
        assertNotNull("UNCERTAIN deve popular dropoffCoord!", eval.dropoffCoord)
        assertFalse(eval.pickupCoordApprox)
        assertFalse(eval.dropoffCoordApprox)
        assertTrue(TrafficCheck.hasRoutableAddresses(offer, eval))

        // Bairro puro sem rua nem POI NAO dispara rota obrigatoria
        val bairroOnly = makeOffer("Bonsucesso", "Olaria")
        assertFalse(TrafficCheck.hasRoutableAddresses(bairroOnly, EvaluationResult(Decision.UNCERTAIN, "só bairro")))

        // (a) Rota real pega PASSARELA (busca real 2,6 km vs 0,7 km da 99, linha reta 0,6 km bate!) -> REJECT_OUTSIDE_AREA!
        val passarelaVerdict = TrafficCheck.judge(
            offer = offer, trafficMinutes = 16.0, config = cfg,
            pickupKm = 2.6, rideKm = 2.0, pickupStraightKm = 0.6, dropoffStraightKm = 1.5
        )
        assertEquals(
            TrafficCheck.UncertainRouteAction.REJECT_OUTSIDE_AREA,
            TrafficCheck.resolveUncertainWithRoute(passarelaVerdict)
        )

        // (b) Rota real sai 1,4 km fora da area -> REJECT_OUTSIDE_AREA!
        val outPath = listOf(
            pickLat to pickLng,
            (-22.855 - 700.0 / mLat) to pickLng,
            (-22.855 - 700.0 / mLat) to (pickLng + 800.0 / mLng),
            dropLat to dropLng
        )
        val exitAreaVerdict = TrafficCheck.judge(
            offer = offer, trafficMinutes = 9.0, config = cfg,
            pickupKm = 0.8, rideKm = 2.2, pickupStraightKm = 0.6, dropoffStraightKm = 1.5,
            ridePath = outPath
        )
        assertEquals(
            TrafficCheck.UncertainRouteAction.REJECT_OUTSIDE_AREA,
            TrafficCheck.resolveUncertainWithRoute(exitAreaVerdict)
        )

        // (c) Destino aproximado (so centro da rua) longe demais em linha reta (3,6 km p/ corrida de 2,0 km) -> KEEP_UNCERTAIN_DOUBTFUL (sem falso bloqueio!)
        val approxWrongPin = TrafficCheck.judge(
            offer = offer, trafficMinutes = 22.0, config = cfg,
            pickupKm = 0.8, rideKm = 4.2, pickupStraightKm = 0.6,
            dropoffStraightKm = 3.6, pickupApprox = false, dropoffApprox = true
        )
        assertTrue(approxWrongPin.dropoffPinDoubtful)
        assertEquals(
            TrafficCheck.UncertainRouteAction.KEEP_UNCERTAIN_DOUBTFUL,
            TrafficCheck.resolveUncertainWithRoute(approxWrongPin)
        )

        // (d) Destino aproximado (so centro da rua) com distancia coerente (1,4 km p/ corrida de 2,0 km) MAS busca tem passarela -> REJECT_OUTSIDE_AREA!
        val approxWithPassarela = TrafficCheck.judge(
            offer = offer, trafficMinutes = 15.0, config = cfg,
            pickupKm = 2.5, rideKm = 2.1, pickupStraightKm = 0.6,
            dropoffStraightKm = 1.4, pickupApprox = false, dropoffApprox = true
        )
        assertFalse(approxWithPassarela.anyPinDoubtful)
        assertEquals(
            TrafficCheck.UncertainRouteAction.REJECT_OUTSIDE_AREA,
            TrafficCheck.resolveUncertainWithRoute(approxWithPassarela)
        )

        // (e) Rota limpa -> KEEP_UNCERTAIN_ROUTE_OK!
        val cleanVerdict = TrafficCheck.judge(
            offer = offer, trafficMinutes = 9.0, config = cfg,
            pickupKm = 0.8, rideKm = 2.0, pickupStraightKm = 0.6, dropoffStraightKm = 1.4
        )
        assertEquals(
            TrafficCheck.UncertainRouteAction.KEEP_UNCERTAIN_ROUTE_OK,
            TrafficCheck.resolveUncertainWithRoute(cleanVerdict)
        )
    }

    // ------------------------------------------------------------------ 6. RideLedgerTracker: fantasma #205 e fila #201 (preservando #210)
    private class FakeLedgerStore : LedgerStore {
        val rows = LinkedHashMap<Long, EarningsStore.Entry>()
        private var next = 1L
        override fun insert(e: EarningsStore.Entry): Long { val id = next++; rows[id] = e.copy(id = id); return id }
        override fun setStatus(id: Long, status: String): Boolean { rows[id] = rows.getValue(id).copy(status = status); return true }
        override fun setMinutes(id: Long, minutes: Double): Boolean { rows[id] = rows.getValue(id).copy(minutes = minutes); return true }
        override fun addOnline(ts: Long, seconds: Long) {}
        override fun countOffer(ts: Long) {}
        override fun countRejected(ts: Long, reasonKeys: List<String>) {}
        override fun countAccepted(ts: Long) {}
        override fun openRidesSince(fromTs: Long) = rows.values.filter { it.status == EarningsStore.STATUS_OPEN && it.ts >= fromTs }
    }

    private fun screen(
        offer: Boolean = false, active: Boolean = false, rating: Boolean = false, idle: Boolean = false,
        pickup: String = "", dropoff: String = "", price: Double = 7.0, fp: String = ""
    ) = ParsedRideOffer(
        isRideOffer = offer, isContinuePrompt = false, isRatingScreen = rating, ratingPassengerName = null,
        isInActiveRide = active, hasRiskAreaBadge = false, allTexts = emptyList(),
        pickupAddress = pickup, dropoffAddress = dropoff, ridePrice = price,
        pickupDistanceKm = 0.8, dropoffDistanceKm = 2.0, totalDistanceKm = 2.8, pricePerKm = price / 2.8,
        hourlyRate = 36.0, passengerRating = 4.9, isNewPassenger = false, addressCandidates = emptyList(),
        rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null, rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false, acceptNode = null, acceptTapPoint = null, continueNode = null,
        continueTapPoint = null, fingerprint = fp, appSource = "99",
        isCancelledScreen = false, isIdleHomeScreen = idle
    )

    @Test
    fun ledgerEliminatesOcrPhantom205AndCancelsUnconfirmedQueue201WhilePreservingRealQueue210() {
        // Caso #205: Nicaráqua vs Nicarágua nao pode criar corrida fantasma!
        val st205 = FakeLedgerStore()
        val t205 = RideLedgerTracker(st205) {}
        val o1 = screen(offer = true, pickup = "Rua Nicaráqua, 405, Penha", dropoff = "Rua Cardoso de Morais, 100, Bonsucesso", price = 8.0, fp = "fp1")
        val o2 = screen(offer = true, pickup = "Rua Nicarágua, 405, Penha", dropoff = "Rua Cardoso de Morais, 100, Bonsucesso", price = 8.0, fp = "fp2")
        t205.onScreen(o1, 1000L); t205.onOfferEvaluated(o1, "INSIDE_AREA", 0.4, 1000L)
        t205.onScreen(o2, 2000L); t205.onOfferEvaluated(o2, "INSIDE_AREA", 0.4, 2000L)
        t205.onAccepted(o2, 2100L)
        t205.onScreen(screen(active = true), 5_000L)
        t205.onScreen(screen(rating = true), 300_000L)
        // Resquicio de EM_VIAGEM apos avaliacao NAO pode promover o1 ("Nicaráqua") como corrida fantasma!
        t205.onScreen(screen(active = true), 304_000L)
        assertEquals("Deve existir somente 1 corrida (zero fantasma #205!)", 1, st205.rows.size)
        assertEquals(EarningsStore.STATUS_DONE, st205.rows[1L]?.status)

        // Caso #201 (11:42 -> 11:46:24): corrida na fila nunca confirmada cancela na TELA_LIVRE / nova oferta,
        // permitindo registrar a corrida manual "Rua Roberto Silva -> Rua Bariri"!
        val st201 = FakeLedgerStore()
        val t201 = RideLedgerTracker(st201) {}
        val r200 = screen(offer = true, pickup = "Rua Dona Isabel, 820, Bonsucesso", dropoff = "Sesc Ramos, Rua Teixeira Franco, 38", price = 5.9, fp = "r200")
        t201.onScreen(r200, 0L); t201.onOfferEvaluated(r200, "UNCERTAIN", 0.4, 0L); t201.onScreen(screen(active = true), 3_000L)
        val r201 = screen(offer = true, pickup = "Estação de Trem Ramos, Rua Uranos", dropoff = "Rua Marques de Oliveira, 150, Ramo", price = 7.4, fp = "r201")
        t201.onScreen(r201, 90_000L); t201.onOfferEvaluated(r201, "INTER_ZONE", 0.35, 90_000L); t201.onAccepted(r201, 91_000L)
        t201.onScreen(screen(active = true), 95_000L)
        t201.onScreen(screen(rating = true), 300_000L) // #200 conclui, #201 sobe na fila (confirmed=false)
        t201.onScreen(screen(idle = true), 302_000L)   // TELA_LIVRE
        t201.onScreen(screen(idle = true), 312_000L)   // +10s em TELA_LIVRE -> cancela #201!
        val rRoberto = screen(offer = true, pickup = "Rua Roberto Silva, 145, Ramos", dropoff = "Rua Bariri, Olaria", price = 6.8, fp = "rRob")
        t201.onScreen(rRoberto, 318_000L); t201.onOfferEvaluated(rRoberto, "UNCERTAIN", 0.4, 318_000L)
        t201.onScreen(screen(active = true), 323_000L) // Aceite manual -> registra Rua Roberto Silva!
        assertEquals(EarningsStore.STATUS_DONE, st201.rows[1L]?.status)
        assertEquals("Fila #201 nao confirmada deve ser CANCELADA", EarningsStore.STATUS_CANCELLED, st201.rows[2L]?.status)
        assertEquals("Nova corrida manual deve ser registrada como #3", 3, st201.rows.size)
        assertTrue(st201.rows[3L]!!.pickup.contains("Roberto Silva"))
        assertEquals(EarningsStore.STATUS_OPEN, st201.rows[3L]?.status)

        // Caso #210 (12:54:22): corrida REAL na fila passa por 3 s de TELA_LIVRE -> EM_VIAGEM (sem nova oferta) -> PRESERVADA!
        val st210 = FakeLedgerStore()
        val t210 = RideLedgerTracker(st210) {}
        val r209 = screen(offer = true, pickup = "Rua André Azevedo, 72, Olaria", dropoff = "Rua André Pinto, 2", price = 5.9, fp = "r209")
        t210.onScreen(r209, 0L); t210.onOfferEvaluated(r209, "INTER_ZONE", 0.5, 0L); t210.onAccepted(r209, 500L)
        t210.onScreen(screen(active = true), 3_000L)
        val r210 = screen(offer = true, pickup = "Avenida Teixeira de Castro, 24", dropoff = "Rua Araguari, 644, Ramos", price = 5.9, fp = "r210")
        t210.onScreen(r210, 480_000L); t210.onOfferEvaluated(r210, "INTER_ZONE", 0.5, 480_000L); t210.onAccepted(r210, 481_000L)
        t210.onScreen(screen(active = true), 483_000L)
        t210.onScreen(screen(rating = true), 530_000L) // #209 conclui, #210 sobe na fila
        t210.onScreen(screen(idle = true), 538_000L)   // piscar de 3 s em TELA_LIVRE
        t210.onScreen(screen(active = true), 541_000L) // +3 s -> EM_VIAGEM confirma #210!
        assertEquals(EarningsStore.STATUS_DONE, st210.rows[1L]?.status)
        assertEquals("Fila real #210 deve continuar OPEN e confirmada!", EarningsStore.STATUS_OPEN, st210.rows[2L]?.status)
        assertEquals(2, st210.rows.size)
    }
}
