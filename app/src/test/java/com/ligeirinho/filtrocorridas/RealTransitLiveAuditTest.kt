package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.GeoBox
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.engine.BlockedPlace
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.max

/**
 * Auditoria 100% REAL (sem mocks, sem aproximacao em Python):
 * Executa o motor Kotlin REAL (AddressParser + AreaEvaluator + StreetScope + GeoCandidateRules +
 * LocationRules + TrafficCheck + logica exata de retry de barreira do UberAccessibilityService)
 * contra a Lambda de PRODUCAO (/admin/api/geocode e /admin/api/traffic) e as zonas REAIS do dono,
 * em todas as 101 corridas reais de Passarela, BRT, Estacao, Trem, Metro, Uranos e Av. Brasil.
 *
 * Rodar com: -DliveTransitAudit=true
 */
class RealTransitLiveAuditTest {

    private val scratchDir = File("""C:\Users\RuanF\.gemini\antigravity\brain\053b412b-ddeb-4dab-b751-68f8af918b89\scratch""")
    private val apiBase = "https://d07z412uu9.execute-api.sa-east-1.amazonaws.com"
    private val adminToken by lazy {
        val candidates = listOf(
            File("server/secrets/admin_token.txt"),
            File("../server/secrets/admin_token.txt")
        )
        candidates.first { it.exists() }.readText(Charsets.UTF_8).trim()
    }

    private val geoCacheFile by lazy { File(scratchDir, "live_audit_20261206_geo_cache.json") }
    private val routeCacheFile by lazy { File(scratchDir, "live_audit_20261206_route_cache.json") }

    private fun loadJsonMap(file: File): JSONObject =
        if (file.exists()) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject()

    private fun saveJsonMap(file: File, obj: JSONObject) {
        file.writeText(obj.toString(2), Charsets.UTF_8)
    }

    private fun postAdmin(path: String, body: JSONObject): JSONObject? {
        for (attempt in 1..3) {
            try {
                val conn = (URL("$apiBase$path").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 8_000
                    readTimeout = 12_000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("x-admin-token", adminToken)
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val txt = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code in 200..299 && txt.isNotBlank()) return JSONObject(txt)
            } catch (_: Exception) {
                if (attempt == 3) return null
                Thread.sleep(350)
            }
        }
        return null
    }

    private fun parseRemoteHits(resp: JSONObject): List<RemoteGeoHit> {
        val arr = resp.optJSONArray("results") ?: return emptyList()
        val topSource = resp.optString("source").takeIf { it.isNotBlank() }
        val out = ArrayList<RemoteGeoHit>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val lat = o.optDouble("lat")
            val lng = o.optDouble("lng")
            if (lat.isNaN() || lng.isNaN()) continue
            fun s(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }
            val bbox = o.optJSONArray("bbox")?.takeIf { it.length() == 4 }?.let { b ->
                val w = b.optDouble(0); val so = b.optDouble(1); val e = b.optDouble(2); val n = b.optDouble(3)
                if (listOf(w, so, e, n).any { it.isNaN() }) null else GeoBox(so, w, n, e)
            }
            out.add(
                RemoteGeoHit(
                    lat, lng, s("street"), s("number"), s("district"), s("subDistrict"),
                    s("locality"), s("region"), s("type"), bbox, s("title"),
                    source = s("src") ?: topSource
                )
            )
        }
        return out
    }

    private fun parseRoute(resp: JSONObject): TrafficCheck.Route? {
        val minutes = resp.optDouble("minutes").takeIf { !it.isNaN() } ?: return null
        fun km(k: String) = if (resp.isNull(k)) null else resp.optDouble(k).takeIf { !it.isNaN() }?.div(1000.0)
        fun path(k: String): List<Pair<Double, Double>> {
            val arr = resp.optJSONArray(k) ?: return emptyList()
            val out = ArrayList<Pair<Double, Double>>(arr.length())
            for (i in 0 until arr.length()) {
                val pt = arr.optJSONArray(i) ?: continue
                if (pt.length() >= 2) {
                    val lat = pt.optDouble(0); val lng = pt.optDouble(1)
                    if (!lat.isNaN() && !lng.isNaN()) out += lat to lng
                }
            }
            return out
        }
        return TrafficCheck.Route(
            minutes = minutes,
            pickupKm = km("pickupMeters"),
            rideKm = km("rideMeters"),
            pickupPath = path("pickupPath"),
            ridePath = path("ridePath")
        )
    }

    private fun loadConfigFromBackup(gzFile: File): FilterConfig {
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
            val streetNames = mutableListOf<String>()
            val snArr = z.optJSONArray("streetNames")
            if (snArr != null) {
                for (j in 0 until snArr.length()) {
                    snArr.optString(j)?.takeIf { it.isNotBlank() }?.let { streetNames += it }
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
                streetNames = streetNames,
                cardColorHex = z.optString("cardColorHex", "#16A34A")
            )
        }
        val streetIdx = LinkedHashMap<Long, ZoneStreetIndex>()
        val sArr = JSONArray(json.getString("zone_street_index_json"))
        for (i in 0 until sArr.length()) {
            val s = sArr.getJSONObject(i)
            fun strList(key: String, alt: String): List<String> {
                val a = s.optJSONArray(key) ?: s.optJSONArray(alt) ?: return emptyList()
                return (0 until a.length()).map { a.getString(it) }
            }
            val zid = s.getLong("zoneId")
            val zoneObj = zones.firstOrNull { it.id == zid }
            val expectedHash = zoneObj?.let { com.ligeirinho.filtrocorridas.engine.GeoMath.indexKeyFor(it, zones) }
            val storedHash = s.optString("geometryHash")
            val idxObj = ZoneStreetIndex(
                zoneId = zid,
                geometryHash = storedHash,
                complete = s.optBoolean("complete", true),
                internalStreets = strList("internal", "internalStreets"),
                touchingStreets = strList("touching", "touchingStreets"),
                wideStreets = strList("wide", "wideStreets"),
                builtAtMs = s.optLong("builtAtMs", 1L)
            )
            if (expectedHash != null && storedHash != expectedHash) {
                println("WARN streetIndex hash mismatch zone=$zid stored=$storedHash expected=$expectedHash (internal=${idxObj.internalStreets.size}, touching=${idxObj.touchingStreets.size}, wide=${idxObj.wideStreets.size})")
            } else {
                println("OK streetIndex zone=$zid internal=${idxObj.internalStreets.size} touching=${idxObj.touchingStreets.size} wide=${idxObj.wideStreets}")
            }
            streetIdx[zid] = idxObj
        }
        require(streetIdx.values.any { it.internalStreets.isNotEmpty() && it.wideStreets.isNotEmpty() }) {
            "Street index vazio ou sem wideStreets — erro ao carregar backup!"
        }
        val blockedPlaces = mutableListOf<BlockedPlace>()
        val bpRaw = json.optString("blocked_places_json", "[]")
        if (bpRaw.startsWith("[")) {
            val bpArr = JSONArray(bpRaw)
            for (i in 0 until bpArr.length()) {
                val b = bpArr.getJSONObject(i)
                blockedPlaces += BlockedPlace(
                    term = b.optString("term"),
                    street = b.optString("street"),
                    number = b.optString("number"),
                    lat = if (b.isNull("lat")) null else b.optDouble("lat"),
                    lng = if (b.isNull("lng")) null else b.optDouble("lng")
                )
            }
        }
        // Mantem TODAS as zonas/ruas/locais bloqueados reais; desliga filtros de preco/km para testar
        // 100% da logica geografica + barreira + rota de 3 pontos em TODA corrida sem mascara.
        return FilterConfig(
            isEnabled = true,
            zonesEnabled = true,
            mapZones = zones,
            streetIndex = streetIdx,
            blockedPlaces = blockedPlaces,
            allowInterZoneRides = true,
            rejectUncertainLocation = false,
            trafficCheckEnabled = true,
            trafficMinTotalKm = 0.0,
            avBrasilOddSideOnly = false,
            filterByMinPriceEnabled = false,
            filterByPricePerKmEnabled = false,
            filterByHourlyRateEnabled = false,
            filterByPickupDistEnabled = false,
            filterByTotalDistEnabled = false,
            filterByRatingEnabled = false
        )
    }

    @Test
    fun runLiveEndToEndTransitAudit() = runBlocking {
        Assume.assumeTrue(
            System.getProperty("liveTransitAudit") == "true" ||
                System.getenv("LIVE_TRANSIT_AUDIT") == "true"
        )

        val ridesFile = File(scratchDir, "live_audit_20261206_rides.json")
        val cfgHist = loadConfigFromBackup(File(scratchDir, "uncertain_today/sim_stage/zones.json.gz"))
        val cfg0612 = loadConfigFromBackup(File(scratchDir, "logs_06_12/zones.json.gz"))

        val geoCache = loadJsonMap(geoCacheFile)
        val routeCache = loadJsonMap(routeCacheFile)
        var geoCalls = 0
        var routeCalls = 0

        fun liveGeocode(q: String, lat: Double, lng: Double, mode: String): List<RemoteGeoHit>? {
            val key = "$mode|${q.trim()}|${String.format(Locale.US, "%.2f,%.2f", lat, lng)}"
            val resp = if (geoCache.has(key)) {
                geoCache.getJSONObject(key)
            } else {
                geoCalls++
                val body = JSONObject()
                    .put("q", q)
                    .put("mode", mode)
                    .put("near", JSONArray().put(lat).put(lng))
                val r = postAdmin("/admin/api/geocode", body) ?: return null
                geoCache.put(key, r)
                if (geoCalls % 10 == 0) saveJsonMap(geoCacheFile, geoCache)
                r
            }
            return parseRemoteHits(resp)
        }

        fun liveRoute(me: Pair<Double, Double>, p: Pair<Double, Double>, d: Pair<Double, Double>): TrafficCheck.Route? {
            val key = String.format(Locale.US, "%.5f,%.5f|%.5f,%.5f|%.5f,%.5f", me.first, me.second, p.first, p.second, d.first, d.second)
            val resp = if (routeCache.has(key)) {
                routeCache.getJSONObject(key)
            } else {
                routeCalls++
                val body = JSONObject()
                    .put("driver", JSONArray().put(me.first).put(me.second))
                    .put("pickup", JSONArray().put(p.first).put(p.second))
                    .put("dropoff", JSONArray().put(d.first).put(d.second))
                val r = postAdmin("/admin/api/traffic", body) ?: return null
                routeCache.put(key, r)
                if (routeCalls % 10 == 0) saveJsonMap(routeCacheFile, routeCache)
                r
            }
            return parseRoute(resp)
        }

        val ridesArr = JSONArray(ridesFile.readText(Charsets.UTF_8))
        val outArr = JSONArray()
        val report = StringBuilder()

        var cntTotal = 0
        var cntOutsideBeforeRoute = 0
        var cntInsideArea = 0
        var cntInterZone = 0
        var cntUncertain = 0
        var cntRouteChecked = 0
        var cntRouteRejected = 0
        var cntRoutePassed = 0
        var cntRouteDoubtful = 0
        var cntPickupProbeFixed = 0
        var cntDropoffProbeFixed = 0
        var cntStillDetour = 0

        for (i in 0 until ridesArr.length()) {
            val r = ridesArr.getJSONObject(i)
            val id = r.getString("id")
            val source = r.getString("source")
            val cfg = if (source == "log_06_12") cfg0612 else cfgHist
            val emb = r.getString("emb")
            val dest = r.getString("dest")
            val inActiveRide = r.getBoolean("inActiveRide")
            val euArr = r.getJSONArray("eu")
            val me = euArr.getDouble(0) to euArr.getDouble(1)
            val cardPickKm = if (r.isNull("cardPickKm")) null else r.getDouble("cardPickKm")
            val cardRideKm = if (r.isNull("cardRideKm")) null else r.getDouble("cardRideKm")
            val cardPickMin = if (r.isNull("cardPickMin")) null else r.getDouble("cardPickMin")
            val cardRideMin = if (r.isNull("cardRideMin")) null else r.getDouble("cardRideMin")
            val totalKm = if (cardPickKm != null && cardRideKm != null) cardPickKm + cardRideKm else (cardRideKm ?: cardPickKm)
            val totalMin = (cardPickMin ?: 0.0) + (cardRideMin ?: 0.0)
            val price = if (!r.isNull("price")) r.getDouble("price") else max(10.0, (totalKm ?: 4.0) * 1.8)
            val hourly = if (totalMin > 0.0) price / (totalMin + 2.0) * 60.0 else null
            val loggedEmb = r.optJSONArray("loggedEmbCoord")?.let { it.getDouble(0) to it.getDouble(1) }
            val loggedDest = r.optJSONArray("loggedDestCoord")?.let { it.getDouble(0) to it.getDouble(1) }

            val offer = ParsedRideOffer(
                isRideOffer = true, isContinuePrompt = false, isRatingScreen = false,
                ratingPassengerName = null, isInActiveRide = inActiveRide, hasRiskAreaBadge = false,
                allTexts = listOf(emb, dest), pickupAddress = emb, dropoffAddress = dest,
                ridePrice = price, pickupDistanceKm = cardPickKm, dropoffDistanceKm = cardRideKm,
                totalDistanceKm = totalKm, pricePerKm = if (totalKm != null && totalKm > 0.0) price / totalKm else null,
                hourlyRate = hourly, passengerRating = 4.95, isNewPassenger = false,
                addressCandidates = listOf(emb, dest),
                rejectNode = null, rejectTapPoint = null, secondaryRejectTapPoint = null,
                rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false,
                acceptNode = null, acceptTapPoint = null,
                continueNode = null, continueTapPoint = null,
                fingerprint = id, appSource = r.getString("app")
            )

            val geoTrace = mutableListOf<String>()
            val evaluator = AreaEvaluator(null)
            evaluator.remoteGeocoder = { q, la, ln ->
                val hits = liveGeocode(q, la, ln, "address")
                geoTrace += "ADDR[$q] -> ${hits?.size ?: -1}: " + hits.orEmpty().take(3).joinToString(" | ") { h ->
                    "${h.source}:${h.placeType}:${h.title ?: h.street} ${h.number.orEmpty()}(${h.district ?: "?"})@${String.format(Locale.US, "%.5f,%.5f", h.lat, h.lng)}"
                }
                hits
            }
            evaluator.remotePoiGeocoder = { q, la, ln ->
                val hits = liveGeocode(q, la, ln, "poi")
                geoTrace += "POI[$q] -> ${hits?.size ?: -1}: " + hits.orEmpty().take(3).joinToString(" | ") { h ->
                    "${h.source}:${h.placeType}:${h.title ?: h.street}(${h.district ?: "?"})@${String.format(Locale.US, "%.5f,%.5f", h.lat, h.lng)}"
                }
                hits
            }
            val remoteLogs = mutableListOf<String>()
            evaluator.remoteLog = { remoteLogs += it }

            val driverFix = DriverFix(me.first, me.second, accuracyMeters = 10.0, ageMs = 1_000L)
            val decided = evaluator.evaluate(offer, cfg, driverFix = driverFix, inActiveRide = inActiveRide)
            cntTotal++

            when (decided.decision) {
                Decision.OUTSIDE_AREA -> cntOutsideBeforeRoute++
                Decision.INSIDE_AREA -> cntInsideArea++
                Decision.INTER_ZONE -> cntInterZone++
                Decision.UNCERTAIN -> cntUncertain++
                else -> {}
            }

            // Replica EXATA do fluxo de rota + retry de barreira do UberAccessibilityService!
            val runsRoute = decided.decision == Decision.INSIDE_AREA ||
                decided.decision == Decision.INTER_ZONE ||
                (decided.decision == Decision.UNCERTAIN && TrafficCheck.hasRoutableAddresses(offer, decided))

            var finalAction = decided.decision.name
            var routeLog = "NO_ROUTE"
            var firstPickKm: Double? = null
            var firstRideKm: Double? = null
            var finalPickKm: Double? = null
            var finalRideKm: Double? = null
            var probeNotes = mutableListOf<String>()
            var coordNotes = ""

            if (runsRoute) {
                // Coordenadas: prefere as do AreaEvaluator; se vazias (rua interna em JVM sem Android Geocoder),
                // usa fallback loggedCoord e marca explicitamente!
                val pickCands = decided.pickupCoords.ifEmpty { listOfNotNull(loggedEmb) }
                val dropCands = decided.dropoffCoords.ifEmpty { listOfNotNull(decided.dropoffCoord ?: loggedDest) }
                coordNotes = "pick=${if (decided.pickupCoords.isNotEmpty()) "EVAL(${decided.pickupCoords.size})" else if (loggedEmb != null) "LOGGED_FALLBACK" else "NONE"} " +
                    "drop=${if (decided.dropoffCoords.isNotEmpty()) "EVAL(${decided.dropoffCoords.size})" else if (loggedDest != null) "LOGGED_FALLBACK" else "NONE"}"

                if (pickCands.isNotEmpty() && dropCands.isNotEmpty()) {
                    cntRouteChecked++
                    val skipPickupPinCheck = inActiveRide
                    val pick = pickCands.first()
                    val drop = dropCands.first()
                    val effPickupApprox = decided.pickupCoordApprox || (decided.pickupCoords.isEmpty() && AddressParser.parse(emb).let { !it.hasNumber && it.poi.isNullOrBlank() })
                    val effDropoffApprox = decided.dropoffCoordApprox || (decided.dropoffCoords.isEmpty() && AddressParser.parse(dest).let { !it.hasNumber && it.poi.isNullOrBlank() })
                    fun straightKm(p: Pair<Double, Double>) = AreaEvaluator.haversineKm(me.first, me.second, p.first, p.second)
                    fun dropStraightKm(p: Pair<Double, Double>, d: Pair<Double, Double>) = AreaEvaluator.haversineKm(p.first, p.second, d.first, d.second)

                    val rt0 = liveRoute(me, pick, drop)
                    if (rt0 != null) {
                        var activePick = pick
                        var activeRoute: TrafficCheck.Route = rt0
                        firstPickKm = rt0.pickupKm
                        firstRideKm = rt0.rideKm
                        var verdict = TrafficCheck.judge(
                            offer, rt0.minutes, cfg, rt0.pickupKm, rt0.rideKm, straightKm(pick),
                            pickupPath = rt0.pickupPath, ridePath = rt0.ridePath, driverPoint = me,
                            skipPickupPinCheck = skipPickupPinCheck,
                            dropoffStraightKm = dropStraightKm(pick, drop),
                            pickupApprox = effPickupApprox,
                            dropoffApprox = effDropoffApprox
                        )

                        // Step 1: pickupPinDoubtful alt pin
                        if (verdict.pickupPinDoubtful && cardPickKm != null) {
                            val alt = pickCands.drop(1).firstOrNull { c ->
                                TrafficCheck.pickupPinMatches(straightKm(c), cardPickKm) &&
                                    AreaEvaluator.haversineKm(c.first, c.second, pick.first, pick.second) > 0.012
                            }
                            if (alt != null) {
                                liveRoute(me, alt, drop)?.let { rt2 ->
                                    activePick = alt; activeRoute = rt2
                                    verdict = TrafficCheck.judge(
                                        offer, rt2.minutes, cfg, rt2.pickupKm, rt2.rideKm, straightKm(alt),
                                        pickupPath = rt2.pickupPath, ridePath = rt2.ridePath, driverPoint = me,
                                        skipPickupPinCheck = skipPickupPinCheck,
                                        dropoffStraightKm = dropStraightKm(alt, drop),
                                        pickupApprox = effPickupApprox, dropoffApprox = effDropoffApprox
                                    )
                                    probeNotes += "PICK_ALT_DOUBTFUL"
                                }
                            }
                        }

                        // Step 1b: pickup barrier retry (EXACT UberAccessibilityService code!)
                        if (TrafficCheck.shouldRetryPickupBarrier(offer, verdict, activeRoute.pickupKm, activeRoute.rideKm, skipPickupPinCheck)) {
                            val pRetryCands = buildList<Pair<String, Pair<Double, Double>>> {
                                pickCands.drop(1)
                                    .filter { c ->
                                        val d = AreaEvaluator.haversineKm(c.first, c.second, activePick.first, activePick.second)
                                        d in 0.012..0.40 && !TrafficCheck.isInProhibitedZone(c, cfg)
                                    }
                                    .take(2)
                                    .forEachIndexed { k, c -> add("pino${k + 2}" to c) }
                                val refPt = if (skipPickupPinCheck) drop else me
                                TrafficCheck.barrierSideProbes(refPt, activePick, 65.0)
                                    .filter { (_, pt) -> !TrafficCheck.isInProhibitedZone(pt, cfg) }
                                    .forEach { add(it) }
                            }.take(4)
                            var bestTag: String? = null
                            var bestPt = activePick
                            var bestRt = activeRoute
                            var bestV = verdict
                            var bestErr = Double.MAX_VALUE
                            for ((tag, candPt) in pRetryCands) {
                                val altRt = liveRoute(me, candPt, drop) ?: continue
                                if (!TrafficCheck.isBetterPickupRetry(
                                        cardPickKm, cardRideKm, activeRoute.pickupKm, activeRoute.rideKm,
                                        altRt.pickupKm, altRt.rideKm, skipPickupPinCheck
                                    )
                                ) continue
                                val altV = TrafficCheck.judge(
                                    offer, altRt.minutes, cfg, altRt.pickupKm, altRt.rideKm, straightKm(candPt),
                                    pickupPath = altRt.pickupPath, ridePath = altRt.ridePath, driverPoint = me,
                                    skipPickupPinCheck = skipPickupPinCheck,
                                    dropoffStraightKm = dropStraightKm(candPt, drop),
                                    pickupApprox = effPickupApprox, dropoffApprox = effDropoffApprox
                                )
                                if (verdict.passes && !altV.passes) continue
                                val err = (if (skipPickupPinCheck || cardPickKm == null || altRt.pickupKm == null) 0.0 else abs(altRt.pickupKm - cardPickKm)) +
                                    (if (cardRideKm == null || altRt.rideKm == null) 0.0 else abs(altRt.rideKm - cardRideKm))
                                val betterPass = altV.passes && !bestV.passes
                                val samePassBetterErr = (altV.passes == bestV.passes || bestTag == null) && err < bestErr
                                if (bestTag == null || betterPass || samePassBetterErr) {
                                    bestTag = tag; bestPt = candPt; bestRt = altRt; bestV = altV; bestErr = err
                                }
                            }
                            if (bestTag != null) {
                                probeNotes += "PICK_PROBE($bestTag: pick ${fmt2(activeRoute.pickupKm)}->${fmt2(bestRt.pickupKm)}, ride ${fmt2(activeRoute.rideKm)}->${fmt2(bestRt.rideKm)})"
                                activePick = bestPt; activeRoute = bestRt; verdict = bestV
                                cntPickupProbeFixed++
                            } else {
                                probeNotes += "PICK_PROBE_NONE_BETTER"
                            }
                        }

                        // Step 2: dropoff pin / barrier retry (EXACT UberAccessibilityService code!)
                        val curRideKm = activeRoute.rideKm
                        if (cardRideKm != null && curRideKm != null && TrafficCheck.shouldRetryDropoffPin(offer, verdict, curRideKm)) {
                            val dRetryCands = buildList<Pair<String, Pair<Double, Double>>> {
                                dropCands.drop(1)
                                    .filter { c ->
                                        val d = AreaEvaluator.haversineKm(c.first, c.second, drop.first, drop.second)
                                        d in 0.012..0.40 && !TrafficCheck.isInProhibitedZone(c, cfg)
                                    }
                                    .take(2)
                                    .forEachIndexed { k, c -> add("pino${k + 2}" to c) }
                                if (TrafficCheck.isBarrierAddress(dest)) {
                                    TrafficCheck.barrierSideProbes(activePick, drop, 65.0)
                                        .filter { (_, pt) -> !TrafficCheck.isInProhibitedZone(pt, cfg) }
                                        .forEach { add(it) }
                                }
                            }.take(4)
                            var bestTag: String? = null
                            var bestV = verdict
                            var bestRt = activeRoute
                            var bestErr = abs(curRideKm - cardRideKm)
                            for ((tag, candPt) in dRetryCands) {
                                val altRt = liveRoute(me, activePick, candPt) ?: continue
                                val altRide = altRt.rideKm ?: continue
                                if (!TrafficCheck.isBetterDropoffRetry(
                                        cardRideKm, curRideKm, altRide,
                                        firstPickupKm = activeRoute.pickupKm,
                                        retryPickupKm = altRt.pickupKm,
                                        skipPickupPinCheck = skipPickupPinCheck
                                    )
                                ) continue
                                val altV = TrafficCheck.judge(
                                    offer, altRt.minutes, cfg, altRt.pickupKm, altRt.rideKm, straightKm(activePick),
                                    pickupPath = altRt.pickupPath, ridePath = altRt.ridePath, driverPoint = me,
                                    skipPickupPinCheck = skipPickupPinCheck,
                                    dropoffStraightKm = dropStraightKm(activePick, candPt),
                                    pickupApprox = effPickupApprox, dropoffApprox = effDropoffApprox
                                )
                                if (verdict.passes && !altV.passes) continue
                                val err = abs(altRide - cardRideKm)
                                val betterPass = altV.passes && !bestV.passes
                                val samePassBetterErr = (altV.passes == bestV.passes || bestTag == null) && err < bestErr
                                if (bestTag == null || betterPass || samePassBetterErr) {
                                    bestTag = tag; bestV = altV; bestRt = altRt; bestErr = err
                                }
                            }
                            if (bestTag != null) {
                                probeNotes += "DROP_PROBE($bestTag: ride ${fmt2(curRideKm)}->${fmt2(bestRt.rideKm)})"
                                activeRoute = bestRt; verdict = bestV
                                cntDropoffProbeFixed++
                            } else {
                                probeNotes += "DROP_PROBE_NONE_BETTER"
                            }
                        }

                        finalPickKm = activeRoute.pickupKm
                        finalRideKm = activeRoute.rideKm

                        val stillPickDet = !skipPickupPinCheck && cardPickKm != null && finalPickKm != null && finalPickKm > cardPickKm * 1.65 && (finalPickKm - cardPickKm) >= 1.2
                        val stillRideDet = cardRideKm != null && finalRideKm != null && finalRideKm > cardRideKm * 1.65 && (finalRideKm - cardRideKm) >= 1.2
                        if (stillPickDet || stillRideDet) cntStillDetour++

                        when {
                            verdict.anyPinDoubtful -> {
                                cntRouteDoubtful++
                                finalAction = "${decided.decision.name} -> ROUTE_DOUBTFUL(VOCE_DECIDE)"
                            }
                            !verdict.passes -> {
                                cntRouteRejected++
                                finalAction = "${decided.decision.name} -> ROUTE_REJECT(${verdict.problems.joinToString(" | ")})"
                            }
                            else -> {
                                cntRoutePassed++
                                finalAction = "${decided.decision.name} -> ROUTE_OK"
                            }
                        }
                        routeLog = "card(${fmt2(cardPickKm)}/${fmt2(cardRideKm)}) route0(${fmt2(firstPickKm)}/${fmt2(firstRideKm)}) routeF(${fmt2(finalPickKm)}/${fmt2(finalRideKm)}) min=${String.format(Locale.US, "%.1f->%.1f", verdict.trafficMinutes, verdict.effectiveMinutes)} probs=${verdict.problems}"
                    } else {
                        routeLog = "ROUTE_API_NULL"
                    }
                } else {
                    routeLog = "NO_COORDS($coordNotes)"
                }
            }

            val obj = JSONObject()
                .put("id", id)
                .put("date", r.getString("date"))
                .put("time", r.getString("time"))
                .put("emb", emb)
                .put("dest", dest)
                .put("embTag", r.optString("embTag"))
                .put("destTag", r.optString("destTag"))
                .put("inActiveRide", inActiveRide)
                .put("loggedDecision", r.optString("loggedDecision"))
                .put("evalDecision", decided.decision.name)
                .put("evalReason", decided.reason)
                .put("finalAction", finalAction)
                .put("coordNotes", coordNotes)
                .put("routeLog", routeLog)
                .put("probes", JSONArray(probeNotes))
                .put("geoTrace", JSONArray(geoTrace))
                .put("remoteLogs", JSONArray(remoteLogs))
            outArr.put(obj)

            report.appendLine("[$id | ${r.getString("date")} ${r.getString("time")} | inRide=$inActiveRide]")
            report.appendLine("  Emb : $emb  (card=${fmt2(cardPickKm)} km)")
            report.appendLine("  Dest: $dest (card=${fmt2(cardRideKm)} km)")
            report.appendLine("  Eval: ${decided.decision} -> ${decided.reason}")
            report.appendLine("  Act : $finalAction  [$coordNotes]")
            report.appendLine("  Rt  : $routeLog  probes=$probeNotes")
            for (g in geoTrace) report.appendLine("  Geo : $g")
            report.appendLine()
        }

        saveJsonMap(geoCacheFile, geoCache)
        saveJsonMap(routeCacheFile, routeCache)

        val summary = """
            |=== LIVE END-TO-END TRANSIT AUDIT SUMMARY ===
            |Total real rides tested : $cntTotal
            |Eval OUTSIDE_AREA       : $cntOutsideBeforeRoute (route NOT run — exact real app behavior)
            |Eval INSIDE_AREA        : $cntInsideArea
            |Eval INTER_ZONE         : $cntInterZone
            |Eval UNCERTAIN          : $cntUncertain
            |Route checked           : $cntRouteChecked
            |  -> ROUTE_OK           : $cntRoutePassed
            |  -> ROUTE_REJECT       : $cntRouteRejected
            |  -> ROUTE_DOUBTFUL     : $cntRouteDoubtful
            |Pickup barrier probes   : $cntPickupProbeFixed fixed
            |Dropoff barrier probes  : $cntDropoffProbeFixed fixed
            |Still detour after fix  : $cntStillDetour
            |Live Lambda calls made  : geocode=$geoCalls, route=$routeCalls
        """.trimMargin()

        File(scratchDir, "live_audit_20261206_report.txt").writeText(summary + "\n\n" + report.toString(), Charsets.UTF_8)
        File(scratchDir, "live_audit_20261206_report.json").writeText(outArr.toString(2), Charsets.UTF_8)
        println(summary)
    }

    private fun fmt2(v: Double?): String = if (v == null) "?" else String.format(Locale.US, "%.2f", v)
}
