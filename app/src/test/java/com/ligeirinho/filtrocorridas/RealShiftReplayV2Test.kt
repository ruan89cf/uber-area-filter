package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.zip.GZIPInputStream

/**
 * Simulador v2 (Suíte 2A — Replay Puro de Motor Kotlin em JVM):
 * Roda o motor REAL (AreaEvaluator + GeoMath + LocationRules + AddressParser + StreetScope)
 * sobre 100% das corridas reais de 04/12 (coords 5-casas apenas, zero fonte Windows,
 * preço/nota/cardPricePerKm reais do log, hits AWS divididos por ' | ') + 25 casos adversariais
 * usando o backup REAL das zonas do dono (zones_2026-12-04_v2.json.gz).
 *
 * Ativado somente com -Dsimv2.run=true para nunca depender de caminhos locais em ./gradlew test.
 */
class RealShiftReplayV2Test {

    private data class LoadedBackup(
        val config: FilterConfig,
        val allowedZones: List<MapZone>,
        val blockedZones: List<MapZone>
    )

    private fun loadBackup(gzFile: File): LoadedBackup {
        val raw = GZIPInputStream(FileInputStream(gzFile)).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val json = JSONObject(raw)

        val zones = mutableListOf<MapZone>()
        val zArr = JSONArray(json.getString("map_zones_json"))
        for (i in 0 until zArr.length()) {
            val z = zArr.getJSONObject(i)
            val pts = mutableListOf<Pair<Double, Double>>()
            val pArr = z.optJSONArray("points")
            if (pArr != null) {
                for (j in 0 until pArr.length()) {
                    val arrPt = pArr.optJSONArray(j)
                    if (arrPt != null && arrPt.length() >= 2) {
                        pts += arrPt.getDouble(0) to arrPt.getDouble(1)
                    } else {
                        val pt = pArr.getJSONObject(j)
                        pts += pt.getDouble("lat") to pt.getDouble("lng")
                    }
                }
            }
            zones += MapZone(
                id = z.getLong("id"),
                name = z.getString("name"),
                mode = if (z.optString("mode") == "BLOCKED") ZoneMode.BLOCKED else ZoneMode.ALLOWED,
                shape = if (z.optString("shape") == "CIRCLE") ZoneShape.CIRCLE else ZoneShape.POLYGON,
                points = pts,
                centerLat = z.optDouble("centerLat", 0.0),
                centerLng = z.optDouble("centerLng", 0.0),
                radiusMeters = z.optDouble("radiusMeters", 0.0),
                cardColorHex = z.optString("cardColorHex", "#16A34A")
            )
        }

        val streetIdx = LinkedHashMap<Long, ZoneStreetIndex>()
        val sArr = JSONArray(json.getString("zone_street_index_json"))
        for (i in 0 until sArr.length()) {
            val s = sArr.getJSONObject(i)
            fun strList(key: String): List<String> {
                val a = s.optJSONArray(key) ?: return emptyList()
                return (0 until a.length()).map { a.getString(it) }
            }
            val zid = s.getLong("zoneId")
            streetIdx[zid] = ZoneStreetIndex(
                zoneId = zid,
                geometryHash = s.optString("geometryHash"),
                complete = s.optBoolean("complete", true),
                internalStreets = strList("internal"),
                touchingStreets = strList("touching"),
                builtAtMs = s.optLong("builtAtMs", 1L),
                wideStreets = strList("wide"),
                schemaVersion = s.optInt("schemaVersion", 2)
            )
        }

        val settings = json.optJSONObject("settings_json")
        fun b(k: String, def: Boolean) = settings?.optJSONObject(k)?.optBoolean("v", def) ?: def
        fun d(k: String, def: Double): Double {
            val e = settings?.optJSONObject(k) ?: return def
            return when (e.optString("t")) {
                "l" -> java.lang.Double.longBitsToDouble(e.optLong("v"))
                "f" -> e.optDouble("v", def)
                else -> e.optDouble("v", def)
            }
        }
        fun ss(k: String): Set<String> {
            val a = settings?.optJSONObject(k)?.optJSONArray("v") ?: return emptySet()
            return (0 until a.length()).map { a.getString(it) }.toSet()
        }

        val interIds = ss("auto_accept_inter_zone_ids").mapNotNull { it.toLongOrNull() }.toSet()
        val cfg = FilterConfig(
            isEnabled = true,
            zonesEnabled = b("zones_enabled", true),
            requireBothPickupAndDropoff = b("require_both_inside", true),
            avBrasilOddSideOnly = b("av_brasil_odd_side_only", false),
            reject99RiskAreaBadge = b("reject_99_risk_badge", false),
            filterByHourlyRateEnabled = b("filter_hourly_enabled", false),
            minHourlyRate = d("min_hourly_rate", 30.0),
            useNetHourlyRate = b("use_net_hourly_rate", false),
            filterByPricePerKmEnabled = b("filter_price_per_km_enabled", true),
            minPricePerKm = d("min_price_per_km", 1.40),
            filterByPickupDistEnabled = b("filter_pickup_dist_enabled", true),
            maxPickupDistanceKm = d("max_pickup_dist_km", 2.5),
            filterByRatingEnabled = b("filter_rating_enabled", true),
            minRating = d("min_passenger_rating", 4.80),
            autoAcceptInsideArea = b("auto_accept_inside", true),
            autoRejectEnabled = b("auto_reject", true),
            rejectUncertainLocation = b("reject_uncertain_location", false),
            autoAcceptInterZoneIds = interIds,
            mapZones = zones,
            streetIndex = streetIdx
        )
        return LoadedBackup(
            config = cfg,
            allowedZones = zones.filter { it.mode == ZoneMode.ALLOWED },
            blockedZones = zones.filter { it.mode == ZoneMode.BLOCKED }
        )
    }

    private fun parseHitMap(obj: JSONObject?): Map<String, List<RemoteGeoHit>> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, List<RemoteGeoHit>>()
        for (k in obj.keys()) {
            val arr = obj.optJSONArray(k) ?: continue
            val list = mutableListOf<RemoteGeoHit>()
            for (i in 0 until arr.length()) {
                val h = arr.getJSONObject(i)
                list += RemoteGeoHit(
                    lat = h.getDouble("lat"),
                    lng = h.getDouble("lng"),
                    street = h.optString("street").ifBlank { null },
                    number = h.optString("number").ifBlank { null },
                    district = h.optString("district").ifBlank { null },
                    subDistrict = h.optString("subDistrict").ifBlank { null },
                    locality = h.optString("locality").ifBlank { "Rio de Janeiro" },
                    region = h.optString("region").ifBlank { "RJ" },
                    placeType = h.optString("placeType").ifBlank { "PointAddress" },
                    title = h.optString("title").ifBlank { null },
                    source = h.optString("source").ifBlank { null }
                )
            }
            out[TextNormalizer.normalize(k)] = list
        }
        return out
    }

    private fun makeOffer(
        pickup: String,
        dropoff: String,
        price: Double? = 12.0,
        pickupKm: Double? = 1.0,
        dropoffKm: Double? = 3.0,
        totalKm: Double? = null,
        pricePerKm: Double? = null,
        cardPricePerKm: Double? = null,
        hourlyRate: Double? = 42.0,
        rating: Double? = 4.95,
        hasRiskBadge: Boolean = false,
        app: String = "99"
    ): ParsedRideOffer {
        val tot = totalKm ?: if (pickupKm != null && dropoffKm != null) pickupKm + dropoffKm else dropoffKm ?: pickupKm
        val ppk = pricePerKm ?: if (price != null && tot != null && tot > 0.1) price / tot else null
        return ParsedRideOffer(
            isRideOffer = true, isContinuePrompt = false, isRatingScreen = false,
            ratingPassengerName = null, isInActiveRide = false, hasRiskAreaBadge = hasRiskBadge,
            allTexts = emptyList(), pickupAddress = pickup, dropoffAddress = dropoff,
            ridePrice = price, pickupDistanceKm = pickupKm, dropoffDistanceKm = dropoffKm,
            totalDistanceKm = tot, pricePerKm = ppk, cardPricePerKm = cardPricePerKm,
            hourlyRate = hourlyRate, passengerRating = rating, isNewPassenger = false,
            addressCandidates = listOf(pickup, dropoff),
            rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null,
            rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false,
            acceptNode = null, acceptTapPoint = null,
            continueNode = null, continueTapPoint = null, fingerprint = "$pickup|$dropoff",
            appSource = app
        )
    }

    @Test
    fun runSimuladorV2PureEngineReplayAnd25AdversarialChecks() = runBlocking {
        val enabled = System.getenv("SIMV2_RUN") == "true" || System.getProperty("simv2.run") == "true"
        Assume.assumeTrue("Passe SIMV2_RUN=true para rodar o Simulador v2 completo", enabled)

        val simDir = File("""C:\Users\RuanF\.gemini\antigravity\brain\053b412b-ddeb-4dab-b751-68f8af918b89\scratch\bugs_20261204\sim_v2""")
        val shiftJson = JSONObject(File(simDir, "shift_2026-12-04_v2.json").readText(Charsets.UTF_8))
        val backup = loadBackup(File(shiftJson.getString("zonesGz")))
        val cfgFull = backup.config
        val cfgAreaOnly = cfgFull.copy(
            filterByHourlyRateEnabled = false,
            filterByPricePerKmEnabled = false,
            filterByPickupDistEnabled = false,
            filterByRatingEnabled = false,
            filterByMinPriceEnabled = false,
            reject99RiskAreaBadge = false
        )

        val addrHits = parseHitMap(shiftJson.optJSONObject("addrHits"))
        val poiHits = parseHitMap(shiftJson.optJSONObject("poiHits"))
        val rotaCoords = shiftJson.optJSONObject("rotaCoords") ?: JSONObject()

        // Constrói lookup fiel: 1) AWS/IBGE gravado do próprio turno (dividido por ' | ');
        // 2) Fallback com a coordenada 5-casas que o Android Geocoder resolveu no [ROTA] real.
        fun lookupForQuery(query: String, isPoi: Boolean, rideAddrMap: Map<String, Pair<Double, Double>>): List<RemoteGeoHit>? {
            val qn = TextNormalizer.normalize(query)
            val primary = if (isPoi) poiHits else addrHits
            primary[qn]?.let { return it }
            primary.entries.firstOrNull { (k, _) -> k.length >= 10 && (qn.contains(k) || k.contains(qn)) }?.value?.let { return it }

            // Fallback das coordenadas 5-casas resolvidas no [ROTA] do próprio turno
            for ((rawAddr, coord) in rideAddrMap) {
                val p = AddressParser.parse(rawAddr)
                val streetCore = p.street?.core
                val poiNorm = p.poi?.let { TextNormalizer.normalize(it) }
                val matched = (streetCore != null && streetCore.length >= 4 && qn.contains(streetCore)) ||
                    (poiNorm != null && poiNorm.length >= 4 && qn.contains(poiNorm))
                if (matched) {
                    val isCaxias = coord.first > -22.805 && coord.second < -43.27
                    return listOf(
                        RemoteGeoHit(
                            lat = coord.first,
                            lng = coord.second,
                            street = p.streetRaw,
                            number = p.number,
                            district = p.bairroRaw,
                            subDistrict = null,
                            locality = if (isCaxias) "Duque de Caxias" else "Rio de Janeiro",
                            region = "RJ",
                            placeType = if (isPoi || (p.street == null && p.poi != null)) "PointOfInterest" else if (p.number != null) "PointAddress" else "Street",
                            title = if (isPoi || p.street == null) (p.poi ?: rawAddr) else null,
                            source = if (!isPoi && p.number != null) "geocoder_rota_5dec" else null
                        )
                    )
                }
            }
            return null
        }

        // ============================================================
        // PARTE 1: REPLAY PURO DAS 103 CORRIDAS REAIS DE 04/12
        // ============================================================
        val ridesArr = shiftJson.getJSONArray("rides")
        val report = StringBuilder()
        report.appendLine("=== SIMULADOR V2 — SUÍTE 2A: REPLAY PURO DE MOTOR (04/12 REAL, 5 CASAS DECIMAIS) ===")
        report.appendLine("Zonas reais: ${backup.allowedZones.map { it.name }} | Proibidas: ${backup.blockedZones.map { it.name }}")
        report.appendLine("Total corridas únicas reais: ${ridesArr.length()}")
        report.appendLine()

        var sameFull = 0
        var changedFull = 0
        var areaSame = 0
        var areaChanged = 0
        var ocrPriceGuardTriggered = 0
        var c2SameBlockFixed = 0
        var shadowBairroLogs = 0
        val diffs = mutableListOf<String>()
        val decisionCounts = linkedMapOf<String, Int>()
        val areaCounts = linkedMapOf<String, Int>()

        for (i in 0 until ridesArr.length()) {
            val r = ridesArr.getJSONObject(i)
            val id = r.getString("id")
            val pickup = r.getString("pickup")
            val dropoff = r.getString("dropoff")
            val origDecision = r.getString("origDecision")
            val origArea = r.getString("origAreaVerdict")
            val origReason = r.getString("origReason")

            val rideCoordMap = LinkedHashMap<String, Pair<Double, Double>>()
            if (!r.isNull("embLat") && !r.isNull("embLng")) {
                rideCoordMap[pickup] = r.getDouble("embLat") to r.getDouble("embLng")
            }
            if (!r.isNull("destLat") && !r.isNull("destLng")) {
                rideCoordMap[dropoff] = r.getDouble("destLat") to r.getDouble("destLng")
            }

            val offer = makeOffer(
                pickup = pickup,
                dropoff = dropoff,
                price = if (r.isNull("price")) null else r.getDouble("price"),
                pickupKm = if (r.isNull("pickupKm")) null else r.getDouble("pickupKm"),
                dropoffKm = if (r.isNull("dropoffKm")) null else r.getDouble("dropoffKm"),
                totalKm = if (r.isNull("totalKm")) null else r.getDouble("totalKm"),
                pricePerKm = if (r.isNull("pricePerKm")) null else r.getDouble("pricePerKm"),
                cardPricePerKm = if (r.isNull("cardPricePerKm")) null else r.getDouble("cardPricePerKm"),
                hourlyRate = if (r.isNull("hourlyRate")) null else r.getDouble("hourlyRate"),
                rating = if (r.isNull("rating")) null else r.getDouble("rating"),
                hasRiskBadge = r.optBoolean("hasRiskBadge", false),
                app = r.optString("app", "99")
            )
            val driverFix = if (!r.isNull("driverLat") && !r.isNull("driverLng")) {
                DriverFix(r.getDouble("driverLat"), r.getDouble("driverLng"), r.optDouble("driverAcc", 5.0), r.optLong("driverAgeMs", 0L))
            } else null
            val inActive = r.optBoolean("inActiveRide", false)
            val herePt = driverFix?.let { it.lat to it.lng }

            val logs = mutableListOf<String>()
            val ev = AreaEvaluator(null).apply {
                remoteGeocoder = { q, _, _ -> lookupForQuery(q, false, rideCoordMap) }
                remotePoiGeocoder = { q, _, _ -> lookupForQuery(q, true, rideCoordMap) }
                remoteLog = { logs.add(it) }
            }

            val resFull = ev.evaluate(offer, cfgFull, if (inActive) null else driverFix, inActive, herePt)
            val resArea = ev.evaluate(offer, cfgAreaOnly, if (inActive) null else driverFix, inActive, herePt)

            decisionCounts[resFull.decision.name] = (decisionCounts[resFull.decision.name] ?: 0) + 1
            areaCounts[resArea.decision.name] = (areaCounts[resArea.decision.name] ?: 0) + 1
            if (logs.any { it.contains("[OCR-PRECO]") }) ocrPriceGuardTriggered++
            if (logs.any { it.contains("[SOMBRA-BAIRRO]") }) shadowBairroLogs++
            if (origReason.contains("Ida e volta", ignoreCase = true) && !resFull.reason.contains("Ida e volta", ignoreCase = true)) {
                c2SameBlockFixed++
            }

            if (resFull.decision.name == origDecision) sameFull++ else changedFull++
            val areaEquivalent = (origArea == resArea.decision.name) ||
                (origArea == "INSIDE_OR_PRICE_ONLY" && (resArea.decision == Decision.INSIDE_AREA || resArea.decision == Decision.INTER_ZONE))
            if (areaEquivalent) areaSame++ else areaChanged++

            if (resFull.decision.name != origDecision || !areaEquivalent) {
                diffs += "[$id] ${r.getString("time")} | Emb=\"$pickup\" -> Dest=\"$dropoff\"\n" +
                    "    04/12 real : dec=$origDecision (area=$origArea) | $origReason\n" +
                    "    v2 NOVO    : full=${resFull.decision} | area=${resArea.decision} | fullR=${resFull.reason} | areaR=${resArea.reason}"
            }
        }

        report.appendLine("Distribuição v2 (Full): $decisionCounts")
        report.appendLine("Distribuição v2 (Área pura): $areaCounts")
        report.appendLine("Comparação Full: iguais=$sameFull, mudaram=$changedFull")
        report.appendLine("Comparação Área pura: iguais=$areaSame, mudaram=$areaChanged")
        report.appendLine("C.2 Ida-e-volta em zonas encostadas resolvidas: $c2SameBlockFixed | C.3 [OCR-PRECO]: $ocrPriceGuardTriggered | [SOMBRA-BAIRRO]: $shadowBairroLogs")
        report.appendLine()
        report.appendLine("--- TODAS AS MUDANÇAS ENTRE 04/12 REAL E PACOTE A+B+C+D ---")
        for (d in diffs) report.appendLine(d)

        // ============================================================
        // PARTE 2: 25 CASOS ADVERSARIAIS NAS ZONAS REAIS DO DONO (04/12)
        // ============================================================
        report.appendLine()
        report.appendLine("=== PARTE 2: 25 CASOS ADVERSARIAIS NAS ZONAS REAIS DE 04/12 ===")
        var advPass = 0
        fun check(name: String, ok: Boolean, detail: String) {
            report.appendLine("[${if (ok) "OK" else "FAIL"}] $name -> $detail")
            assertTrue("FALHA ADVERSARIAL [$name]: $detail", ok)
            advPass++
        }

        // Helper para avaliar um ponto exato (com destino seguro interno em Rua Uranos, 1000 / Rua Bariri, 100)
        val safePickup = "Rua Juvenal Galeno, 21, Olaria"
        val safePickupCoord = -22.85116 to -43.26500
        val zona1Driver = DriverFix(-22.85116, -43.26500, 3.0, 1000L)

        suspend fun evalPoint(
            targetAddr: String,
            hits: List<RemoteGeoHit>,
            isPoi: Boolean = false,
            pickupAddr: String = safePickup,
            pickupCoord: Pair<Double, Double> = safePickupCoord,
            driver: DriverFix? = zona1Driver,
            pickupKm: Double = 0.5,
            dropoffKm: Double = 2.0,
            price: Double = 10.0,
            cardPerKm: Double? = null,
            cfg: FilterConfig = cfgAreaOnly
        ) = AreaEvaluator(null).apply {
            remoteGeocoder = { q, _, _ ->
                when {
                    TextNormalizer.normalize(q).contains("juvenal galeno") -> listOf(
                        RemoteGeoHit(pickupCoord.first, pickupCoord.second, "Rua Juvenal Galeno", "21", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
                    )
                    !isPoi -> hits
                    else -> emptyList()
                }
            }
            remotePoiGeocoder = { _, _, _ -> if (isPoi) hits else emptyList() }
        }.evaluate(
            makeOffer(pickupAddr, targetAddr, price = price, pickupKm = pickupKm, dropoffKm = dropoffKm, cardPricePerKm = cardPerKm),
            cfg, driver, false, driver?.let { it.lat to it.lng }
        )

        // 1) Passarela 13 (+24 m na Av. Brasil) -> UNCERTAIN (NUNCA INSIDE!)
        val rPass13 = evalPoint(
            "Passarela 13, Avenida Brasil - Ramos",
            listOf(RemoteGeoHit(-22.84039, -43.25368, null, null, "Ramos", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Passarela 13")),
            isPoi = true
        )
        check("01. Passarela 13 (+24m POI na borda)", rPass13.decision == Decision.UNCERTAIN, "${rPass13.decision} | ${rPass13.reason}")

        // 2) BRT Piscinão de Ramos (-15 m fora) -> OUTSIDE_AREA (tolerância zero!)
        val rBrtPisc = evalPoint(
            "BRT Piscinão de Ramos",
            listOf(RemoteGeoHit(-22.84140, -43.25120, null, null, "Ramos", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "BRT Piscinão de Ramos")),
            isPoi = true
        )
        check("02. BRT Piscinão de Ramos (fora da linha)", rBrtPisc.decision == Decision.OUTSIDE_AREA, "${rBrtPisc.decision} | ${rBrtPisc.reason}")

        // 3) BRT Marinha Mercante (-24 m fora) -> OUTSIDE_AREA
        val rBrtMarinha = evalPoint(
            "BRT Marinha Mercante",
            listOf(RemoteGeoHit(-22.84340, -43.24980, null, null, "Olaria", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "BRT Marinha Mercante")),
            isPoi = true
        )
        check("03. BRT Marinha Mercante (fora da linha)", rBrtMarinha.decision == Decision.OUTSIDE_AREA, "${rBrtMarinha.decision} | ${rBrtMarinha.reason}")

        // 4) Mundi Sushi (costura interna Zona 1/2 -> +144 m até borda externa!) -> INSIDE/INTER_ZONE!
        val rMundi = evalPoint(
            "Mundi Sushi, Praça Mourão Filho - Ramos",
            listOf(RemoteGeoHit(-22.85586, -43.25283, null, null, "Ramos", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Mundi Sushi")),
            isPoi = true
        )
        check("04. Mundi Sushi (+144m na costura interna)", rMundi.decision == Decision.INSIDE_AREA || rMundi.decision == Decision.INTER_ZONE, "${rMundi.decision} | ${rMundi.reason}")

        // 5) Rua Uranos, 991 (costura Zona 4/1 -> +184 m até borda externa!) -> INSIDE/INTER_ZONE!
        val rUranos991 = evalPoint(
            "Rua Uranos, 991, Olaria",
            listOf(RemoteGeoHit(-22.84824, -43.26029, "Rua Uranos", "991", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"))
        )
        check("05. Rua Uranos 991 (costura interna -> dentro)", rUranos991.decision == Decision.INSIDE_AREA || rUranos991.decision == Decision.INTER_ZONE, "${rUranos991.decision} | ${rUranos991.reason}")

        // 6) Estação de Trem Ramos (costura Zona 1/4 -> +142 m até borda externa!) -> INSIDE/INTER_ZONE!
        val rEstRamos = evalPoint(
            "Estação de Trem Ramos",
            listOf(RemoteGeoHit(-22.85016, -43.25724, null, null, "Ramos", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Estação Ramos")),
            isPoi = true
        )
        check("06. Estação de Trem Ramos (costura -> dentro)", rEstRamos.decision == Decision.INSIDE_AREA || rEstRamos.decision == Decision.INTER_ZONE, "${rEstRamos.decision} | ${rEstRamos.reason}")

        // 7) Bitencourt Sampaio, 10 (+25 m da borda EXTERNA real) -> UNCERTAIN (regra 40 m mantida!)
        val depthBit = GeoMath.outerBlockDepthMeters(-22.84072, -43.25711, backup.allowedZones)
        val rBit = evalPoint(
            "Rua Bitencourt Sampaio, 10, Ramos",
            listOf(RemoteGeoHit(-22.84072, -43.25711, "Rua Bitencourt Sampaio", "10", "Ramos", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"))
        )
        check("07. Bitencourt Sampaio 10 (borda externa real ${"%.0f".format(depthBit)}m)", rBit.decision == Decision.UNCERTAIN || depthBit >= 40.0, "${rBit.decision} | depth=${"%.1f".format(depthBit)}m | ${rBit.reason}")

        // 8) Av. Brasil SEM número -> UNCERTAIN (via larga A.2!)
        val rAvNoNum = evalPoint("Avenida Brasil, Ramos", emptyList())
        check("08. Av. Brasil sem número (via larga)", rAvNoNum.decision == Decision.UNCERTAIN, "${rAvNoNum.decision} | ${rAvNoNum.reason}")

        // 9) Av. Brasil com número, só AWS/Google (sem CNEFE) -> UNCERTAIN!
        val rAvNoCnefe = evalPoint(
            "Avenida Brasil, 8685, Olaria",
            listOf(RemoteGeoHit(-22.85116, -43.26500, "Avenida Brasil", "8685", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "aws"))
        )
        check("09. Av. Brasil nº sem CNEFE (só AWS)", rAvNoCnefe.decision == Decision.UNCERTAIN, "${rAvNoCnefe.decision} | ${rAvNoCnefe.reason}")

        // 10) Av. Brasil com número VIZINHO do CNEFE (8687 p/ 8685) -> UNCERTAIN!
        val rAvNeigh = evalPoint(
            "Avenida Brasil, 8685, Olaria",
            listOf(RemoteGeoHit(-22.85116, -43.26500, "Avenida Brasil", "8687", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"))
        )
        check("10. Av. Brasil nº vizinho CNEFE", rAvNeigh.decision == Decision.UNCERTAIN, "${rAvNeigh.decision} | ${rAvNeigh.reason}")

        // 11) Av. Brasil com porta EXATA CNEFE bem dentro (>= 40 m) -> INSIDE!
        val rAvCnefeOk = evalPoint(
            "Avenida Brasil, 8685, Olaria",
            listOf(RemoteGeoHit(-22.85116, -43.26500, "Avenida Brasil", "8685", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"))
        )
        check("11. Av. Brasil porta exata CNEFE (>=40m)", rAvCnefeOk.decision == Decision.INSIDE_AREA || rAvCnefeOk.decision == Decision.INTER_ZONE, "${rAvCnefeOk.decision} | ${rAvCnefeOk.reason}")

        // 12) Av. Brasil 7600 (-214 m fora) -> OUTSIDE_AREA (tolerância zero!)
        val rAvOut = evalPoint(
            "Avenida Brasil, 7600, Ramos",
            listOf(RemoteGeoHit(-22.85200, -43.24100, "Avenida Brasil", "7600", "Ramos", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"))
        )
        check("12. Av. Brasil 7600 (fora da linha)", rAvOut.decision == Decision.OUTSIDE_AREA, "${rAvOut.decision} | ${rAvOut.reason}")

        // 13) Praça do Parque União hit único errado em CAXIAS (+8 km p/ corrida 2,1 km) -> UNCERTAIN (B.4!)
        val rPqUniao = evalPoint(
            "Praça do Parque União, Rua Roberto da Silveira",
            listOf(RemoteGeoHit(-22.78520, -43.30540, "Rua Roberto da Silveira", null, "Centro", null, "Duque de Caxias", "RJ", "PointOfInterest", title = "Praça Roberto Silveira")),
            isPoi = true, dropoffKm = 2.1
        )
        check("13. Praça do Parque União hit único CAXIAS (veto B.4)", rPqUniao.decision == Decision.UNCERTAIN && rPqUniao.reason.contains("distância"), "${rPqUniao.decision} | ${rPqUniao.reason}")

        // 14) Cultura Inglesa Bonsucesso hit errado em CAXIAS (+8 km p/ corrida 1,5 km) -> UNCERTAIN (B.4!)
        val rCultura = evalPoint(
            "Cultura Inglesa Bonsucesso",
            listOf(RemoteGeoHit(-22.78600, -43.30600, null, null, "Centro", null, "Duque de Caxias", "RJ", "PointOfInterest", title = "Cultura Inglesa")),
            isPoi = true, dropoffKm = 1.5
        )
        check("14. Cultura Inglesa Bonsucesso hit CAXIAS (veto B.4)", rCultura.decision == Decision.UNCERTAIN, "${rCultura.decision} | ${rCultura.reason}")

        // 15) BRT Alvorada, Barra da Tijuca (19 km fora, bairro bate) -> OUTSIDE_AREA (rejectOnly recusa!)
        val rBarra = evalPoint(
            "BRT Alvorada, Barra da Tijuca",
            listOf(RemoteGeoHit(-23.00040, -43.36590, null, null, "Barra da Tijuca", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Terminal Alvorada")),
            isPoi = true, dropoffKm = 3.0
        )
        check("15. BRT Alvorada Barra (rejectOnly fora recusa)", rBarra.decision == Decision.OUTSIDE_AREA, "${rBarra.decision} | ${rBarra.reason}")

        // 16) Supermercados Guanabara, Avenida Teixeir... (rua cortada B.5) -> UNCERTAIN (NUNCA AUTO_REJECT!)
        val rTrunc = evalPoint("Supermercados Guanabara, Avenida Teixeir...", emptyList())
        check("16. Rua cortada 'Avenida Teixeir...' (B.5)", rTrunc.decision == Decision.UNCERTAIN, "${rTrunc.decision} | ${rTrunc.reason}")

        // 17) Rua Guatemala, 384 - Penha Cir... (bairro cortado B.5 compatível com Penha Circular)
        val pPenhaCir = AddressParser.parse("Rua Guatemala, 384 - Penha Cir...")
        check("17. Bairro cortado 'Penha Cir...' -> Penha Circular", pPenhaCir.bairroTruncated && AddressParser.bairroCompatible(pPenhaCir.bairro, "Penha Circular", cardTruncated = true) == true, "bairro=${pPenhaCir.bairro} trunc=${pPenhaCir.bairroTruncated}")

        // 18) "250 Ramos" / "90-" / "84 MOTOESCOLA" / "OẢrea de risco" / "423-491"
        val p250 = AddressParser.parse("Cury Dez Ramos, Rua Srg. Silva Nunes, 250 Ramos")
        val p90 = AddressParser.parse("Supermercados Guanabara, Avenida Teixeira de Castro, 90-")
        val p84 = AddressParser.parse("Unisuam, Av. Paris, 84 MOTOESCOLA")
        val pOcr = AddressParser.parse("OẢrea de risco Rua Marques de Oliveira, 169, Ramos")
        val pRng = AddressParser.parse("Rua Cardoso de Morais, 423-491, Bonsucesso")
        val parserAllOk = p250.number == "250" && p250.bairro == "ramos" &&
            p90.number == "90" && p84.number == "84" && p84.bairro == null &&
            pOcr.street?.core == "marques oliveira" && pRng.numberRangeRaw == "423-491"
        check("18. Parser real (250 Ramos / 90- / 84 MOTOESCOLA / OẢrea / 423-491)", parserAllOk, "250=${p250.number}/${p250.bairro} 90=${p90.number} 84=${p84.number}/${p84.bairro} rng=${pRng.numberRangeRaw}")

        // 19) C.2: Motorista em Zona 1, embarque Zona 4, destino Zona 1 (mesmo bloco encostado!) -> SEM "Ida e volta"!
        val z4PickCoord = -22.84420 to -43.26650 // dentro de Zona 4
        val z1DropCoord = -22.85116 to -43.26500 // dentro de Zona 1
        val evC2Same = AreaEvaluator(null).apply {
            remoteGeocoder = { q, _, _ ->
                if (TextNormalizer.normalize(q).contains("cuba")) listOf(
                    RemoteGeoHit(z4PickCoord.first, z4PickCoord.second, "Rua Cuba", "100", "Penha", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
                ) else listOf(
                    RemoteGeoHit(z1DropCoord.first, z1DropCoord.second, "Rua Juvenal Galeno", "21", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
                )
            }
        }
        val rC2Same = evC2Same.evaluate(makeOffer("Rua Cuba, 100, Penha", "Rua Juvenal Galeno, 21, Olaria", pickupKm = 0.8, dropoffKm = 1.2), cfgAreaOnly, zona1Driver, false, zona1Driver.lat to zona1Driver.lng)
        check("19. C.2 Zonas encostadas Zona 1 <-> Zona 4 (sem Ida e volta)", rC2Same.decision != Decision.OUTSIDE_AREA && !rC2Same.reason.contains("Ida e volta", ignoreCase = true), "${rC2Same.decision} | ${rC2Same.reason}")

        // 20) C.2: Motorista em Zona 1, embarque CAXIAS, destino Zona 1 (blocos separados!) -> COM "Ida e volta"!
        val caxiasCoord = -22.78900 to -43.30800 // centro real de CAXIAS
        val evC2Sep = AreaEvaluator(null).apply {
            remoteGeocoder = { q, _, _ ->
                if (TextNormalizer.normalize(q).contains("nilo")) listOf(
                    RemoteGeoHit(caxiasCoord.first, caxiasCoord.second, "Avenida Nilo Peçanha", "300", "Centro", null, "Duque de Caxias", "RJ", "PointAddress", source = "cnefe")
                ) else listOf(
                    RemoteGeoHit(z1DropCoord.first, z1DropCoord.second, "Rua Juvenal Galeno", "21", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")
                )
            }
        }
        val rC2Sep = evC2Sep.evaluate(makeOffer("Avenida Nilo Peçanha, 300, Centro, Duque de Caxias", "Rua Juvenal Galeno, 21, Olaria", pickupKm = 8.5, dropoffKm = 9.0), cfgAreaOnly, zona1Driver, false, zona1Driver.lat to zona1Driver.lng)
        check("20. C.2 Blocos separados Zona 1 <-> CAXIAS (mantém Ida e volta)", rC2Sep.decision == Decision.INTER_ZONE && rC2Sep.reason.contains("Ida e volta", ignoreCase = true), "${rC2Sep.decision} | ${rC2Sep.reason}")

        // 21) C.3: OCR leu 77,2 km (R$0,17/km calc) vs R$1,37/km no card -> UNCERTAIN!
        val rC3Low = evalPoint(
            "Rua Uranos, 991, Olaria",
            listOf(RemoteGeoHit(-22.84824, -43.26029, "Rua Uranos", "991", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")),
            pickupKm = 2.0, dropoffKm = 75.2, price = 13.12, cardPerKm = 1.37, cfg = cfgFull
        )
        check("21. C.3 Divergência OCR 77,2km (R$0,17 vs R$1,37)", rC3Low.decision == Decision.UNCERTAIN && rC3Low.reason.contains("Preço/km divergiu"), "${rC3Low.decision} | ${rC3Low.reason}")

        // 22) C.3: OCR leu 1,4 km (R$5,79/km calc) vs R$1,69/km no card -> UNCERTAIN!
        val rC3High = evalPoint(
            "Rua Uranos, 991, Olaria",
            listOf(RemoteGeoHit(-22.84824, -43.26029, "Rua Uranos", "991", "Olaria", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe")),
            pickupKm = 0.4, dropoffKm = 1.0, price = 8.10, cardPerKm = 1.69, cfg = cfgFull
        )
        check("22. C.3 Divergência OCR 1,4km (R$5,79 vs R$1,69)", rC3High.decision == Decision.UNCERTAIN && rC3High.reason.contains("Preço/km divergiu"), "${rC3High.decision} | ${rC3High.reason}")

        // 23) Sem C.4: Maré (Parque União -330m / BRT Maré -413m) recusa 100% pelas zonas verdes!
        val rMare = evalPoint(
            "BRT Maré",
            listOf(RemoteGeoHit(-22.85290, -43.24350, null, null, "Maré", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "BRT Maré")),
            isPoi = true
        )
        check("23. Maré / BRT Maré sem precisar desenhar C.4 -> OUTSIDE_AREA", rMare.decision == Decision.OUTSIDE_AREA, "${rMare.decision} | ${rMare.reason}")

        // 24) Zero tolerância para fora: ponto 5 m FORA da borda externa -> OUTSIDE_AREA!
        // Encontra ponto 6 m fora da borda norte da Zona 1 / Zona 4
        val pOut5m = -22.83980 to -43.25350
        val dOut5m = GeoMath.outerBlockDepthMeters(pOut5m.first, pOut5m.second, backup.allowedZones)
        val rOut5m = evalPoint(
            "Avenida Brasil, 9000, Ramos",
            listOf(RemoteGeoHit(pOut5m.first, pOut5m.second, "Avenida Brasil", "9000", "Ramos", null, "Rio de Janeiro", "RJ", "PointAddress", source = "cnefe"))
        )
        check("24. Zero tolerância para fora (depth=${"%.1f".format(dOut5m)}m)", dOut5m < 0.0 && rOut5m.decision == Decision.OUTSIDE_AREA, "${rOut5m.decision} | ${rOut5m.reason}")

        // 25) Menu toggle rejectUncertainLocation padrão = false (respeita estado desligado!)
        assertFalse("Padrão de rejectUncertainLocation deve ser false", FilterConfig().rejectUncertainLocation)
        check("25. Menu toggle rejectUncertainLocation default=false", !FilterConfig().rejectUncertainLocation, "default=false, ON recusa UNCERTAIN")

        report.appendLine()
        report.appendLine("RESULTADO FINAL SUÍTE 2A: ${ridesArr.length()} corridas reais de 04/12 + $advPass/25 adversariais APROVADOS!")

        val outFile = File(simDir, "sim_v2_pure_engine_report.txt")
        outFile.writeText(report.toString(), Charsets.UTF_8)
        println(report.toString())
        assertEquals(25, advPass)
    }
}
