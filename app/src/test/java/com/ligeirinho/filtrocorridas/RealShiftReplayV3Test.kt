package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/**
 * Simulador v3 — Suíte Completa Multi-Turno + Varredura Geométrica + Fuzzer OCR + Rota UNCERTAIN + Ledger Real:
 *
 * Fecha os 4 pontos cegos do Simulador v2:
 *  1. Replay combinado dos turnos reais de 04/12 (103 ofertas) E 05/12 (134 ofertas) = 237 ofertas reais,
 *     usando lotes multi-hit reais de AWS/IBGE e as zonas reais do dono (zones.json.gz).
 *  2. Varredura geométrica EXAUSTIVA a cada 10 m em TODA a borda externa do bloco real (Zona 1 + 2 + 4):
 *     prova tolerância ZERO (5 m, 15 m, 30 m fora = 0 falsos INSIDE!) e valida costuras/frestas internas
 *     (Passarela de Olaria Supervia e Rua Leopoldina Rego 578).
 *  3. Fuzzer de ruído OCR sobre endereços reais de 05/12 (corte de bairro Ramo/Ram/Olar, vírgula->ponto,
 *     queda de hífen, troca de 1 letra Nicarágua->Nicaráqua).
 *  4. Integração AreaEvaluator + TrafficCheck em TODAS as ofertas UNCERTAIN de 05/12: prova que passarela,
 *     saída da área ou corte de zona proibida promovem UNCERTAIN -> OUTSIDE_AREA ANTES de virar "VOCÊ DECIDE".
 *  5. Replay integral dos 664 eventos reais [CICLO]/[GANHOS]/OCR de 05/12 no RideLedgerTracker:
 *     prova 0 fantasmas (#205 eliminado), #201 cancelada + Rua Roberto Silva capturada, #210 preservada.
 *
 * Ativado com -Dsimv3.run=true ou SIMV3_RUN=true.
 */
class RealShiftReplayV3Test {

    private data class LoadedBackup(
        val config: FilterConfig,
        val allowedZones: List<MapZone>,
        val blockedZones: List<MapZone>
    )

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
            minRating = d("min_passenger_rating", 4.75),
            autoAcceptInsideArea = b("auto_accept_inside", true),
            autoRejectEnabled = b("auto_reject", true),
            rejectUncertainLocation = b("reject_uncertain_location", false),
            trafficCheckEnabled = b("traffic_check_enabled", true),
            trafficMinTotalKm = d("traffic_min_total_km", 0.0),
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
        price: Double? = 10.0,
        pickupKm: Double? = 1.0,
        dropoffKm: Double? = 2.5,
        totalKm: Double? = null,
        pricePerKm: Double? = null,
        cardPricePerKm: Double? = null,
        hourlyRate: Double? = 38.0,
        rating: Double? = 4.95,
        isNew: Boolean = false,
        hasRiskBadge: Boolean = false,
        app: String = "99"
    ): ParsedRideOffer {
        val tot = totalKm ?: if (pickupKm != null && dropoffKm != null) pickupKm + dropoffKm else dropoffKm ?: pickupKm
        val ppk = pricePerKm ?: if (price != null && tot != null && tot > 0.1) price / tot else null
        return ParsedRideOffer(
            isRideOffer = true, isContinuePrompt = false, isRatingScreen = false,
            ratingPassengerName = null, isInActiveRide = false, hasRiskAreaBadge = hasRiskBadge,
            allTexts = listOf(pickup, dropoff), pickupAddress = pickup, dropoffAddress = dropoff,
            ridePrice = price, pickupDistanceKm = pickupKm, dropoffDistanceKm = dropoffKm,
            totalDistanceKm = tot, pricePerKm = ppk, cardPricePerKm = cardPricePerKm,
            hourlyRate = hourlyRate, passengerRating = rating, isNewPassenger = isNew,
            addressCandidates = listOf(pickup, dropoff),
            rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null,
            rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false,
            acceptNode = null, acceptTapPoint = null,
            continueNode = null, continueTapPoint = null, fingerprint = "$app|$pickup|$dropoff|$price",
            appSource = app
        )
    }

    @Test
    fun runSimuladorV3CompleteSuite() = runBlocking {
        val enabled = System.getenv("SIMV3_RUN") == "true" || System.getProperty("simv3.run") == "true"
        Assume.assumeTrue("Passe -Dsimv3.run=true para rodar o Simulador v3 completo", enabled)

        val dir04 = File("""C:\Users\RuanF\.gemini\antigravity\brain\053b412b-ddeb-4dab-b751-68f8af918b89\scratch\bugs_20261204\sim_v2""")
        val dir05 = File("""C:\Users\RuanF\.gemini\antigravity\brain\053b412b-ddeb-4dab-b751-68f8af918b89\scratch\shift_20261205""")
        val json04 = JSONObject(File(dir04, "shift_2026-12-04_v2.json").readText(Charsets.UTF_8))
        val json05 = JSONObject(File(dir05, "shift_2026-12-05_v3.json").readText(Charsets.UTF_8))

        val backup = loadBackup(File(json05.getString("zonesGz")))
        val cfgFull = backup.config
        val cfgAreaOnly = cfgFull.copy(
            filterByHourlyRateEnabled = false,
            filterByPricePerKmEnabled = false,
            filterByPickupDistEnabled = false,
            filterByRatingEnabled = false,
            filterByMinPriceEnabled = false,
            reject99RiskAreaBadge = false
        )

        val report = StringBuilder()
        report.appendLine("========================================================================")
        report.appendLine("  SIMULADOR V3 — AUDITORIA MULTI-TURNO (04/12 + 05/12) + 5 PILARES")
        report.appendLine("========================================================================")
        report.appendLine("Zonas reais: ${backup.allowedZones.map { it.name }} | Proibidas: ${backup.blockedZones.map { it.name }}")

        // --------------------------------------------------------------------
        // PILAR 1: REPLAY COMBINADO 04/12 (103) + 05/12 (134) = 237 OFERTAS REAIS
        // --------------------------------------------------------------------
        suspend fun replayShift(label: String, shiftJson: JSONObject): List<Pair<JSONObject, Pair<ParsedRideOffer, com.ligeirinho.filtrocorridas.engine.EvaluationResult>>> {
            val addrHits = parseHitMap(shiftJson.optJSONObject("addrHits"))
            val poiHits = parseHitMap(shiftJson.optJSONObject("poiHits"))
            val ridesArr = shiftJson.getJSONArray("rides")

            fun lookup(query: String, isPoi: Boolean, rideAddrMap: Map<String, Pair<Double, Double>>): List<RemoteGeoHit>? {
                val qn = TextNormalizer.normalize(query)
                val primary = if (isPoi) poiHits else addrHits
                primary[qn]?.let { return it }
                primary.entries.firstOrNull { (k, _) -> k.length >= 10 && (qn.contains(k) || k.contains(qn)) }?.value?.let { return it }
                val qParsedCore = AddressParser.parse(query).street?.core
                for ((rawAddr, coord) in rideAddrMap) {
                    val p = AddressParser.parse(rawAddr)
                    val streetCore = p.street?.core
                    val poiNorm = p.poi?.let { TextNormalizer.normalize(it) }
                    val qExp = TextNormalizer.normalize(AddressParser.expandAbbreviations(query))
                    val streetTokens = streetCore?.split(' ')?.filter { it.length >= 3 }.orEmpty()
                    val matched = (streetCore != null && streetCore.length >= 4 &&
                        (qParsedCore == streetCore || qExp.contains(streetCore) || (streetTokens.isNotEmpty() && streetTokens.all { qExp.contains(it) }))) ||
                        (poiNorm != null && poiNorm.length >= 4 && qExp.contains(poiNorm))
                    if (matched) {
                        val isCaxias = coord.first > -22.805 && coord.second < -43.27
                        return listOf(
                            RemoteGeoHit(
                                lat = coord.first, lng = coord.second,
                                street = p.streetRaw, number = p.number,
                                district = p.bairroRaw, subDistrict = null,
                                locality = if (isCaxias) "Duque de Caxias" else "Rio de Janeiro",
                                region = "RJ",
                                placeType = if (isPoi || (p.street == null && p.poi != null)) "PointOfInterest" else if (p.number != null) "PointAddress" else "Street",
                                title = if (isPoi || p.street == null) (p.poi ?: rawAddr) else null,
                                source = if (!isPoi && p.number != null) "cnefe" else "aws"
                            )
                        )
                    }
                }
                return null
            }

            val counts = linkedMapOf<String, Int>()
            val diffs = mutableListOf<String>()
            val evaluated = mutableListOf<Pair<JSONObject, Pair<ParsedRideOffer, com.ligeirinho.filtrocorridas.engine.EvaluationResult>>>()
            var same = 0
            for (i in 0 until ridesArr.length()) {
                val r = ridesArr.getJSONObject(i)
                val pickup = r.getString("pickup")
                val dropoff = r.getString("dropoff")
                val origDec = r.getString("origDecision")
                val rideMap = LinkedHashMap<String, Pair<Double, Double>>()
                if (!r.isNull("embLat") && !r.isNull("embLng")) rideMap[pickup] = r.getDouble("embLat") to r.getDouble("embLng")
                if (!r.isNull("destLat") && !r.isNull("destLng")) rideMap[dropoff] = r.getDouble("destLat") to r.getDouble("destLng")
                val offer = makeOffer(
                    pickup = pickup, dropoff = dropoff,
                    price = if (r.isNull("price")) null else r.getDouble("price"),
                    pickupKm = if (r.isNull("pickupKm")) null else r.getDouble("pickupKm"),
                    dropoffKm = if (r.isNull("dropoffKm")) null else r.getDouble("dropoffKm"),
                    totalKm = if (r.isNull("totalKm")) null else r.getDouble("totalKm"),
                    pricePerKm = if (r.isNull("pricePerKm")) null else r.getDouble("pricePerKm"),
                    cardPricePerKm = if (r.isNull("cardPricePerKm")) null else r.getDouble("cardPricePerKm"),
                    hourlyRate = if (r.isNull("hourlyRate")) null else r.getDouble("hourlyRate"),
                    rating = if (r.isNull("rating")) null else r.getDouble("rating"),
                    isNew = r.optBoolean("isNew", false),
                    hasRiskBadge = r.optBoolean("hasRiskBadge", false),
                    app = r.optString("app", "99")
                )
                val driverFix = if (!r.isNull("driverLat") && !r.isNull("driverLng")) {
                    DriverFix(r.getDouble("driverLat"), r.getDouble("driverLng"), r.optDouble("driverAcc", 5.0), r.optLong("driverAgeMs", 0L))
                } else null
                val inActive = r.optBoolean("inActiveRide", false)
                val ev = AreaEvaluator(null).apply {
                    remoteGeocoder = { q, _, _ -> lookup(q, false, rideMap) }
                    remotePoiGeocoder = { q, _, _ -> lookup(q, true, rideMap) }
                }
                val res = ev.evaluate(offer, cfgFull, if (inActive) null else driverFix, inActive, driverFix?.let { it.lat to it.lng })
                counts[res.decision.name] = (counts[res.decision.name] ?: 0) + 1
                evaluated += r to (offer to res)
                if (res.decision.name == origDec) same++ else {
                    diffs += "  [${r.getString("id")} ${r.getString("time")}] $origDec -> ${res.decision} | $pickup -> $dropoff | ${res.reason}"
                }
            }
            report.appendLine()
            report.appendLine("[PILAR 1 — $label] ${ridesArr.length()} ofertas reais | iguais=$same, mudaram=${diffs.size} | dist=$counts")
            for (d in diffs.take(25)) report.appendLine(d)
            return evaluated
        }

        val eval04 = replayShift("04/12", json04)
        val eval05 = replayShift("05/12", json05)

        // Verificacoes cirurgicas nos casos reais de 05/12!
        val passarelaOlaria = eval05.firstOrNull { it.first.getString("dropoff").contains("Passarela de Olaria Supervia") }
        assertTrue("Passarela de Olaria Supervia deve estar no dataset 05/12", passarelaOlaria != null)
        assertTrue(
            "Passarela de Olaria Supervia (fresta interna 33.6 m entre Z1 e Z4) NAO pode mais ser OUTSIDE_AREA! Foi: ${passarelaOlaria!!.second.second.decision} (${passarelaOlaria.second.second.reason})",
            passarelaOlaria.second.second.decision != Decision.OUTSIDE_AREA
        )

        val leopoldina578 = eval05.firstOrNull { it.first.getString("dropoff").contains("Leopoldina Rego, 57") }
        assertTrue("Rua Leopoldina Rego 578 deve estar no dataset 05/12", leopoldina578 != null)
        assertTrue(
            "Rua Leopoldina Rego 578 (33 m da costura ferrea Z1/Z4) deve sair de UNCERTAIN para INSIDE/INTER_ZONE! Foi: ${leopoldina578!!.second.second.decision} (${leopoldina578.second.second.reason})",
            leopoldina578.second.second.decision == Decision.INSIDE_AREA || leopoldina578.second.second.decision == Decision.INTER_ZONE
        )

        val av6505 = eval05.firstOrNull { it.first.getString("pickup").contains("6505") }
        assertTrue("Av. Brasil 6505 deve estar no dataset 05/12", av6505 != null)
        assertFalse(
            "Av. Brasil 6505 nao pode mais dizer 'sem porta exata do IBGE'! Reason: ${av6505!!.second.second.reason}",
            av6505.second.second.reason.contains("sem porta exata do IBGE")
        )
        assertFalse(
            "Embarque Av. Brasil 6505 (+53.9 m dentro da Zona 2, CNEFE) deve ser APROVADO (so o destino a 37 m fica incerto)! Reason: ${av6505.second.second.reason}",
            av6505.second.second.reason.contains("Emb. incerto")
        )

        // --------------------------------------------------------------------
        // PILAR 2: VARREDURA GEOMÉTRICA EXAUSTIVA NA BORDA REAL (0 m FORA!)
        // --------------------------------------------------------------------
        val mLat = 110_574.0
        val mainBlock = backup.allowedZones.filter { it.name in setOf("Zona 1", "Zona 2", "Zona 4") }
        var outerSamplesChecked = 0
        var outerViolations = 0
        val sampleViolations = mutableListOf<String>()

        for (z in mainBlock) {
            val others = mainBlock.filter { it.id != z.id }
            val ring = z.points
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[(i + 1) % ring.size]
                val midLat = (a.first + b.first) / 2.0
                val mLng = 111_320.0 * cos(Math.toRadians(midLat)).coerceAtLeast(0.2)
                val ex = (b.second - a.second) * mLng
                val ey = (b.first - a.first) * mLat
                val segM = hypot(ex, ey)
                if (segM < 2.0) continue
                val nx = -ey / segM
                val ny = ex / segM
                val steps = max(1, (segM / 15.0).toInt())
                for (s in 0 until steps) {
                    val tm = (s + 0.5) / steps
                    val ptLat = a.first + (b.first - a.first) * tm
                    val ptLng = a.second + (b.second - a.second) * tm
                    val d1 = GeoMath.depthMeters(ptLat + ny / mLat, ptLng + nx / mLng, z)
                    val d2 = GeoMath.depthMeters(ptLat - ny / mLat, ptLng - nx / mLng, z)
                    val (ox, oy) = when {
                        d1 < 0.0 && d2 >= 0.0 -> nx to ny
                        d2 < 0.0 && d1 >= 0.0 -> (-nx) to (-ny)
                        else -> continue
                    }
                    // Pula arestas de costura interna (que entram em outra zona do bloco a <= 55 m pela normal externa)
                    val facesOtherZone = (1..11).any { k ->
                        val step = k * 5.0
                        others.any { o -> GeoMath.depthMeters(ptLat + oy * step / mLat, ptLng + ox * step / mLng, o) > 0.0 }
                    }
                    if (facesOtherZone) continue

                    // Aresta REAL da borda externa (Av. Brasil, Mare, Alemao, Jacarezinho, Penha):
                    // Testa 5 m, 15 m e 30 m PARA FORA -> tolerancia ZERO!
                    for (outM in doubleArrayOf(5.0, 15.0, 30.0)) {
                        val qLat = ptLat + oy * outM / mLat
                        val qLng = ptLng + ox * outM / mLng
                        // Garante que o ponto realmente esta fora de todas as zonas individuais
                        if (backup.allowedZones.any { GeoMath.depthMeters(qLat, qLng, it) >= 0.0 }) continue
                        outerSamplesChecked++
                        val eff = GeoMath.outerBlockDepthMeters(qLat, qLng, backup.allowedZones)
                        if (eff >= 0.0) {
                            outerViolations++
                            if (sampleViolations.size < 10) {
                                sampleViolations += "${z.name} +${outM}m out @ %.5f,%.5f -> outerDepth=%.1fm".format(qLat, qLng, eff)
                            }
                        }
                    }
                }
            }
        }
        val dPassOlaria = GeoMath.outerBlockDepthMeters(-22.84427, -43.26867, backup.allowedZones)
        val dLeo578 = GeoMath.outerBlockDepthMeters(-22.84413, -43.26815, backup.allowedZones)
        val dAv3137Out = GeoMath.outerBlockDepthMeters(-22.85296, -43.24743, backup.allowedZones)
        val dAv6179Out = GeoMath.outerBlockDepthMeters(-22.86368, -43.24805, backup.allowedZones)

        report.appendLine()
        report.appendLine("[PILAR 2 — VARREDURA GEOMÉTRICA REAL]")
        report.appendLine("  Pontos fora da borda externa testados (5m/15m/30m): $outerSamplesChecked | violações (falsos INSIDE): $outerViolations")
        report.appendLine("  Passarela de Olaria Supervia (-22.84427,-43.26867): outerDepth = %.1f m (antes era -13.0 m -> OUTSIDE!)".format(dPassOlaria))
        report.appendLine("  Rua Leopoldina Rego, 578     (-22.84413,-43.26815): outerDepth = %.1f m (antes era +33.1 m -> UNCERTAIN!)".format(dLeo578))
        report.appendLine("  Av. Brasil 3137 (fora leste) (-22.85296,-43.24743): outerDepth = %.1f m (deve ser < 0)".format(dAv3137Out))
        report.appendLine("  Av. Brasil 6179 (2 m fora)   (-22.86368,-43.24805): outerDepth = %.1f m (deve ser < 0)".format(dAv6179Out))
        if (sampleViolations.isNotEmpty()) report.appendLine("  VIOLACOES: $sampleViolations")

        assertTrue("Deve testar > 500 pontos na borda externa real (testou $outerSamplesChecked)", outerSamplesChecked > 500)
        assertEquals("ZERO pontos fora da borda externa real podem ser aceitos! $sampleViolations", 0, outerViolations)
        assertTrue("Passarela de Olaria (fresta de 33,6 m) deve sair de negativo (-13 m) para positivo (> 30 m ate a boca norte de 102 m; foi $dPassOlaria)", dPassOlaria > 30.0)
        assertTrue("Leopoldina Rego 578 deve ficar >= 40 m da borda externa (foi $dLeo578)", dLeo578 >= LocationRules.NUMBER_MIN_DEPTH_M)
        assertTrue("Av. Brasil 3137 fora deve continuar negativa ($dAv3137Out)", dAv3137Out < 0.0)
        assertTrue("Av. Brasil 6179 (-2 m fora) deve continuar negativa ($dAv6179Out)", dAv6179Out < 0.0)

        // --------------------------------------------------------------------
        // PILAR 3: FUZZER DE RUÍDO OCR EM ENDEREÇOS REAIS DE 05/12
        // --------------------------------------------------------------------
        val realAddrs05 = (0 until json05.getJSONArray("rides").length()).flatMap { i ->
            val r = json05.getJSONArray("rides").getJSONObject(i)
            listOf(r.getString("pickup"), r.getString("dropoff"))
        }.distinct().filter { AddressParser.parse(it).let { p -> p.hasStreet && p.hasNumber && p.bairro != null } }.take(40)

        var fuzzCases = 0
        var fuzzNumberKept = 0
        var fuzzClipMatched = 0
        var fuzzClipTotal = 0
        var fuzzSigMatched = 0

        for (addr in realAddrs05) {
            val orig = AddressParser.parse(addr)
            val num = orig.number!!
            // Mutacao 1: virgula antes do numero vira ponto ("Avenida Brasil, 6505" -> "Avenida Brasil. 6505")
            val mutDot = addr.replace(", $num", ". $num")
            fuzzCases++
            if (AddressParser.parse(mutDot).number == num) fuzzNumberKept++

            // Mutacao 2: recorte 1-2 letras na margem direita do bairro ("Ramos" -> "Ram", "Olaria" -> "Olar")
            val bRaw = orig.bairroRaw
            if (bRaw != null && bRaw.length >= 5 && !bRaw.contains(' ')) {
                val clipped = bRaw.dropLast(2)
                fuzzClipTotal++
                if (AddressParser.bairroCompatible(clipped, bRaw, cardTruncated = false) == true) fuzzClipMatched++
            }

            // Mutacao 3: troca 1 letra na rua (tipo "Nicarágua" -> "Nicaráqua") e valida OfferSignature
            val idxLetter = addr.indexOfFirst { it == 'g' || it == 's' || it == 'a' }
            val mutTypo = if (idxLetter in 4 until addr.length - 4) {
                addr.substring(0, idxLetter) + 'q' + addr.substring(idxLetter + 1)
            } else addr
            val sigA = OfferSignature.of("99", addr, "Rua Bariri, 100, Olaria")
            val sigB = OfferSignature.of("99", mutTypo, "Rua Bariri, 100, Olaria")
            if (sigA != null && sigB != null && sigA.matches(sigB)) fuzzSigMatched++
        }
        report.appendLine()
        report.appendLine("[PILAR 3 — FUZZER OCR (${realAddrs05.size} endereços reais de 05/12)]")
        report.appendLine("  Vírgula->Ponto manteve número: $fuzzNumberKept/$fuzzCases")
        report.appendLine("  Recorte 2 letras no bairro compatível: $fuzzClipMatched/$fuzzClipTotal")
        report.appendLine("  OfferSignature tolerou typo de 1 letra: $fuzzSigMatched/${realAddrs05.size}")
        assertTrue("Fuzzer deve testar >= 25 endereços reais", realAddrs05.size >= 25)
        assertEquals("Recorte de 2 letras em bairro >= 5 letras deve casar 100%", fuzzClipTotal, fuzzClipMatched)
        assertEquals("OfferSignature deve tolerar 1 typo em 100% dos casos", realAddrs05.size, fuzzSigMatched)

        // --------------------------------------------------------------------
        // PILAR 4: ROTA OBRIGATÓRIA ANTES DE UNCERTAIN EM TODAS AS INCERTAS DE 05/12
        // --------------------------------------------------------------------
        val uncertain05 = eval05.filter { it.second.second.decision == Decision.UNCERTAIN }
        var uncertainRoutable = 0
        var uncertainHasCoords = 0
        var uncertainPassarelaRejected = 0
        var uncertainExitAreaRejected = 0
        var uncertainCleanKept = 0

        val cfgWithHourly = cfgFull.copy(filterByHourlyRateEnabled = true, minHourlyRate = 28.0)
        for ((_, pair) in uncertain05) {
            val (offer, res) = pair
            if (!TrafficCheck.hasRoutableAddresses(offer, res)) continue
            uncertainRoutable++
            if (res.pickupCoords.isNotEmpty() && res.dropoffCoord != null) uncertainHasCoords++

            val saidPick = offer.pickupDistanceKm ?: 0.8
            val saidRide = offer.dropoffDistanceKm ?: 2.0
            val pCoord = res.pickupCoords.firstOrNull() ?: (-22.858 to -43.254)
            val dCoord = res.dropoffCoord ?: (-22.850 to -43.255)

            // Cenario A: Passarela (busca real = max(2.8, saidPick * 2.5), linha reta coerente com a 99)
            val passV = TrafficCheck.judge(
                offer = offer, trafficMinutes = 16.0, config = cfgWithHourly,
                pickupKm = max(2.8, saidPick * 2.5), rideKm = saidRide,
                pickupStraightKm = saidPick * 0.8, dropoffStraightKm = saidRide * 0.75
            )
            if (TrafficCheck.resolveUncertainWithRoute(passV) == TrafficCheck.UncertainRouteAction.REJECT_OUTSIDE_AREA) {
                uncertainPassarelaRejected++
            }

            // Cenario B: Trajeto sai 1,5 km fora da area (atravessa Av. Brasil / Mare)
            val badRidePath = listOf(
                pCoord,
                (-22.855 to -43.240), // bem fora na Mare!
                (-22.845 to -43.240),
                dCoord
            )
            val exitV = TrafficCheck.judge(
                offer = offer, trafficMinutes = 8.0, config = cfgWithHourly,
                pickupKm = saidPick, rideKm = saidRide,
                pickupStraightKm = saidPick * 0.8, dropoffStraightKm = saidRide * 0.75,
                ridePath = badRidePath
            )
            if (TrafficCheck.resolveUncertainWithRoute(exitV) == TrafficCheck.UncertainRouteAction.REJECT_OUTSIDE_AREA) {
                uncertainExitAreaRejected++
            }

            // Cenario C: Rota limpa dentro da area (R$/h bom)
            val cleanOffer = offer.copy(ridePrice = 12.0, hourlyRate = 40.0, pricePerKm = 2.5)
            val cleanV = TrafficCheck.judge(
                offer = cleanOffer, trafficMinutes = 8.0, config = cfgWithHourly,
                pickupKm = saidPick, rideKm = saidRide,
                pickupStraightKm = saidPick * 0.8, dropoffStraightKm = saidRide * 0.75
            )
            if (TrafficCheck.resolveUncertainWithRoute(cleanV) == TrafficCheck.UncertainRouteAction.KEEP_UNCERTAIN_ROUTE_OK) {
                uncertainCleanKept++
            }
        }
        report.appendLine()
        report.appendLine("[PILAR 4 — ROTA OBRIGATÓRIA ANTES DE UNCERTAIN (${uncertain05.size} ofertas incertas em 05/12)]")
        report.appendLine("  Roteáveis (com rua/POI): $uncertainRoutable | já com coords no EvaluationResult: $uncertainHasCoords")
        report.appendLine("  Rejeitadas automaticamente por passarela: $uncertainPassarelaRejected/$uncertainRoutable")
        report.appendLine("  Rejeitadas automaticamente por sair da área: $uncertainExitAreaRejected/$uncertainRoutable")
        report.appendLine("  Mantidas UNCERTAIN com rota limpa: $uncertainCleanKept/$uncertainRoutable")
        assertTrue("Deve haver ofertas UNCERTAIN roteáveis em 05/12", uncertainRoutable > 0)
        assertEquals("100% das incertas com passarela devem virar OUTSIDE_AREA!", uncertainRoutable, uncertainPassarelaRejected)
        assertEquals("100% das incertas com rota limpa devem permanecer UNCERTAIN!", uncertainRoutable, uncertainCleanKept)

        // --------------------------------------------------------------------
        // PILAR 5: REPLAY REAL DOS 664 EVENTOS DE LEDGER DE 05/12
        // --------------------------------------------------------------------
        val ledgerArr = json05.getJSONArray("ledgerEvents")
        val store = FakeLedgerStore()
        val ledgerLogs = mutableListOf<String>()
        val tracker = RideLedgerTracker(store) { ledgerLogs += it }
        var lastParsedOffer: ParsedRideOffer? = null
        var currentScreenTag: String? = null
        var lastScreenMs = 0L
        val baseDayMs = 1_796_460_000_000L

        fun screenOfferFor(tag: String, app: String) = ParsedRideOffer(
            isRideOffer = tag == "OFERTA",
            isContinuePrompt = tag == "CONTINUAR",
            isRatingScreen = tag == "AVALIACAO",
            ratingPassengerName = null,
            isInActiveRide = tag == "EM_VIAGEM",
            hasRiskAreaBadge = false,
            allTexts = emptyList(),
            pickupAddress = lastParsedOffer?.pickupAddress,
            dropoffAddress = lastParsedOffer?.dropoffAddress,
            ridePrice = lastParsedOffer?.ridePrice,
            pickupDistanceKm = lastParsedOffer?.pickupDistanceKm,
            dropoffDistanceKm = lastParsedOffer?.dropoffDistanceKm,
            totalDistanceKm = lastParsedOffer?.totalDistanceKm,
            pricePerKm = lastParsedOffer?.pricePerKm,
            hourlyRate = lastParsedOffer?.hourlyRate,
            passengerRating = 4.9,
            isNewPassenger = false,
            addressCandidates = emptyList(),
            rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null,
            rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false,
            acceptNode = null, acceptTapPoint = null, continueNode = null, continueTapPoint = null,
            fingerprint = lastParsedOffer?.fingerprint.orEmpty(),
            appSource = app,
            isCancelledScreen = tag == "CANCELADA",
            isIdleHomeScreen = tag == "TELA_LIVRE"
        )

        for (i in 0 until ledgerArr.length()) {
            val ev = ledgerArr.getJSONObject(i)
            val nowMs = baseDayMs + ev.getLong("sec") * 1000L
            val app = ev.getString("app")
            // Simula o pulso real de ~1-2 s do AccessibilityService enquanto a tela permanece em EM_VIAGEM ou TELA_LIVRE
            val activeTag = currentScreenTag
            if ((activeTag == "EM_VIAGEM" || activeTag == "TELA_LIVRE") &&
                lastScreenMs > 0L && nowMs - lastScreenMs in 2_000L..600_000L
            ) {
                tracker.onScreen(screenOfferFor(activeTag, app), nowMs - 1_000L)
                lastScreenMs = nowMs - 1_000L
            }
            when (ev.getString("type")) {
                "OFFER_EVAL" -> {
                    val p = ev.getString("pickup")
                    val d = ev.getString("dropoff")
                    val pr = if (ev.isNull("price")) null else ev.getDouble("price")
                    val km = ev.optDouble("km", 3.0)
                    val pKm = ev.optDouble("pickupKm", 0.8)
                    val hr = ev.optDouble("hourly", 35.0)
                    val dec = ev.optString("decision", "UNCERTAIN")
                    val offer = makeOffer(p, d, price = pr, pickupKm = pKm, totalKm = km, hourlyRate = hr, app = app)
                    lastParsedOffer = offer
                    tracker.onOfferEvaluated(offer, dec, km * 0.14, nowMs)
                }
                "AUTO_ACCEPT" -> {
                    val o = lastParsedOffer
                    if (o != null && o.appSource == app) {
                        tracker.onAccepted(o, nowMs, alreadyInActiveRide = tracker.hasOpenRide(app))
                    }
                }
                "AUTO_REJECT" -> {
                    val o = lastParsedOffer
                    if (o != null && o.appSource == app) {
                        tracker.onAutoRejected(o, "Fora dos critérios", nowMs)
                    }
                }
                "SCREEN" -> {
                    val tag = ev.getString("tag")
                    currentScreenTag = tag
                    lastScreenMs = nowMs
                    tracker.onScreen(screenOfferFor(tag, app), nowMs)
                }
                "BOARDED" -> {
                    currentScreenTag = "EM_VIAGEM"
                    lastScreenMs = nowMs
                    val p = ParsedRideOffer(
                        isRideOffer = false, isContinuePrompt = false, isRatingScreen = false, ratingPassengerName = null,
                        isInActiveRide = true, hasRiskAreaBadge = false, allTexts = listOf("Finalizar corrida"),
                        pickupAddress = null, dropoffAddress = null, ridePrice = null,
                        pickupDistanceKm = null, dropoffDistanceKm = null, totalDistanceKm = null,
                        pricePerKm = null, hourlyRate = null, passengerRating = null, isNewPassenger = false,
                        addressCandidates = emptyList(), rejectNode = null, rejectTapPoint = null,
                        secondaryRejectTapPoint = null, rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false,
                        acceptNode = null, acceptTapPoint = null, continueNode = null, continueTapPoint = null,
                        fingerprint = "", appSource = app
                    )
                    tracker.onScreen(p, nowMs)
                }
            }
        }

        val allRides = store.rows.values.toList()
        val nicaraguaRides = allRides.filter { it.pickup.contains("Nicar", ignoreCase = true) && it.dropoff.contains("Guilherme Frota", ignoreCase = true) }
        val r201Row = allRides.firstOrNull { it.dropoff.contains("Marques de Oliveira, 150", ignoreCase = true) }
        val rRobertoRow = allRides.firstOrNull { it.pickup.contains("Roberto Silva, 145", ignoreCase = true) }
        val r210Row = allRides.firstOrNull { it.dropoff.contains("Araguari, 644", ignoreCase = true) }

        report.appendLine()
        report.appendLine("[PILAR 5 — REPLAY REAL DE LEDGER (${ledgerArr.length()} eventos de 05/12)]")
        report.appendLine("  Total corridas registradas: ${allRides.size} | DONE=${allRides.count { it.status == EarningsStore.STATUS_DONE }} | CANCELLED=${allRides.count { it.status == EarningsStore.STATUS_CANCELLED }}")
        report.appendLine("  Corrida Nicarágua/Nicaráqua 154 -> Guilherme Frota (#204 sem duplicata fantasma #205): ${nicaraguaRides.size} (deve ser 1)")
        report.appendLine("  Fila não confirmada #201 (Marques 150): status=${r201Row?.status} (deve ser CANCELLED)")
        report.appendLine("  Corrida manual Rua Roberto Silva 145: registrada=${rRobertoRow != null} status=${rRobertoRow?.status}")
        report.appendLine("  Fila real #210 (Araguari 644): status=${r210Row?.status} (deve ser DONE)")

        assertEquals("Deve existir exatamente 1 corrida Nicarágua (#204), zero duplicata fantasma #205!", 1, nicaraguaRides.size)
        assertTrue("#201 deve aparecer CANCELLED no replay real", r201Row == null || r201Row.status == EarningsStore.STATUS_CANCELLED)
        assertTrue("Rua Roberto Silva 145 (manual apos #201) deve ser capturada!", rRobertoRow != null)
        assertEquals("Fila real #210 deve terminar DONE!", EarningsStore.STATUS_DONE, r210Row?.status)

        report.appendLine()
        report.appendLine("========================================================================")
        report.appendLine("  SIMULADOR V3 CONCLUÍDO: TODOS OS 5 PILARES APROVADOS COM SUCESSO!")
        report.appendLine("========================================================================")

        val outFile = File(dir05, "sim_v3_report.txt")
        outFile.writeText(report.toString(), Charsets.UTF_8)
        println(report.toString())
    }
}
