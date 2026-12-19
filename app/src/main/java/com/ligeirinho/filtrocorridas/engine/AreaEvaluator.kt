package com.ligeirinho.filtrocorridas.engine

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.util.LruCache
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import com.ligeirinho.filtrocorridas.util.PT_BR
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import com.ligeirinho.filtrocorridas.util.AppLog
import com.ligeirinho.filtrocorridas.util.logFailure

/**
 * Avaliador de corridas:
 * - Checklist visual ✔ / ✘ / ⚠ para cada requisito
 * - Motor de localizacao com NIVEL DE CONFIANCA (ver LocationRules):
 *   so aprova quando ha prova de que embarque/destino estao dentro da zona.
 * - Corrida entre zonas (card roxo), zonas proibidas, regra da Av. Brasil.
 */
class AreaEvaluator(private val context: Context? = null) {

    private data class TimedGeoCache(val cachedAtMs: Long, val candidates: List<GeoCandidate>)
    private data class TimedCityCache(val cachedAtMs: Long, val city: String)

    private val geoCache = LruCache<String, TimedGeoCache>(400)
    private val reverseCityCache = LruCache<String, TimedCityCache>(64)
    private val streetKeyCache = HashMap<String, List<Pair<StreetKey, String>>>()

    /**
     * Busca de endereco na AWS/IBGE (pelo servidor). So e usada quando o mapa do celular nao achou o NUMERO de uma
     * rua fora da lista da zona (ou "Avenida x Rua") e a corrida ainda nao foi reprovada por preco/nota/distancia.
     * Devolve null quando falhou (sem rede, limite do dia): ai nada muda na decisao.
     */
    @Volatile
    var remoteGeocoder: (suspend (query: String, nearLat: Double, nearLng: Double) -> List<RemoteGeoHit>?)? = null

    /** Busca de POI/estabelecimento/BRT na AWS (/v2/search-text). Se null, usa [remoteGeocoder]. */
    @Volatile
    var remotePoiGeocoder: (suspend (query: String, nearLat: Double, nearLng: Double) -> List<RemoteGeoHit>?)? = null

    /** Opcional (usado em testes JVM sem Geocoder do Android): resolve o centro de um bairro para recusa por proximidade. */
    @Volatile
    var bairroCenterResolver: (suspend (bairro: String, city: String?) -> List<Pair<Double, Double>>)? = null

    /** Registro (log do celular) de cada busca na AWS. */
    @Volatile
    var remoteLog: ((String) -> Unit)? = null

    // Cache da AWS: a mesma oferta e lida varias vezes; resultado vazio tambem fica guardado
    private val remoteCache = object : LinkedHashMap<String, Pair<Long, List<RemoteGeoHit>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<RemoteGeoHit>>>?): Boolean = size > 300
    }
    // Evita repetir a mesma linha [MAPA-AWS] vinda do cache 8x seguidas durante frames de oferta UNCERTAIN
    private val recentRemoteLogs = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 64
    }

    private fun logRemoteThrottled(line: String) {
        val cb = remoteLog ?: return
        val now = System.currentTimeMillis()
        val shouldEmit = synchronized(recentRemoteLogs) {
            val prev = recentRemoteLogs[line]
            if (prev != null && now - prev < REMOTE_LOG_DEDUP_MS) {
                false
            } else {
                recentRemoteLogs[line] = now
                true
            }
        }
        if (shouldEmit) cb(line)
    }

    private val avBrasilNumberRegex = Regex(
        """(?:av\.?|avenida)\s+brasil\s*[,nº°:-]*\s*(\d{1,5})\b""",
        RegexOption.IGNORE_CASE
    )
    // Indicadores do lado Mare: SEMPRE palavra inteira ("mare" NAO pode casar com "Marechal Hermes")
    private val mareSideIndicators = listOf(
        "mare",
        "vila do joao",
        "vila do pinheiro",
        "nova holanda",
        "parque uniao",
        "baixa do sapateiro",
        "timbau",
        "rubens vaz",
        "conjunto esperanca",
        "salsa e merengue",
        "roquete pinto",
        "piscinao"
    ).map { wordRegex(it) }
    private val bonsucessoSideIndicators = listOf(
        "bonsucesso",
        "ramos",
        "olaria",
        "penha",
        "manguinhos",
        "higienopolis"
    ).map { wordRegex(it) }

    suspend fun evaluate(
        offer: ParsedRideOffer,
        config: FilterConfig,
        driverFix: DriverFix? = null,
        inActiveRide: Boolean = false,
        /** Onde o motorista esta agora (lat, lng), mesmo em corrida. */
        driverPoint: Pair<Double, Double>? = null
    ): EvaluationResult {
        val learned = learnBlockedPlaces(offer, config)
        val result = evaluateCore(offer, config, driverFix, inActiveRide, driverPoint)
        return if (learned.isEmpty()) result else result.copy(learnedBlockedPlaces = learned)
    }

    /**
     * Nome bloqueado que aparece como NOME DO LOCAL de um endereco com rua+numero
     * ("Caxias Shopping, Rodovia Washington Luiz, 2895") -> guarda o endereco para bloquear
     * as outras entradas/nomes do mesmo lugar ("Entrada norte, Rod. Washington Luiz, 2895").
     */
    internal fun learnBlockedPlaces(offer: ParsedRideOffer, config: FilterConfig): List<BlockedPlace> {
        if (config.blockedKeywords.isEmpty()) return emptyList()
        val out = mutableListOf<BlockedPlace>()
        for (term in config.blockedKeywords) {
            if (BlockedMatcher.addressKeyword(term) != null) continue
            for (addr in listOf(offer.pickupAddress, offer.dropoffAddress)) {
                val p = BlockedMatcher.learn(term, addr) ?: continue
                if (config.blockedPlaces.none { BlockedMatcher.samePlace(it, p) } && out.none { BlockedMatcher.samePlace(it, p) }) {
                    out.add(p)
                }
            }
        }
        return out
    }

    private suspend fun evaluateCore(
        offer: ParsedRideOffer,
        config: FilterConfig,
        driverFix: DriverFix?,
        inActiveRide: Boolean = false,
        driverPoint: Pair<Double, Double>? = null
    ): EvaluationResult = coroutineScope {
        val violations = mutableListOf<String>()
        val nonAreaViolations = mutableListOf<String>()
        val filterChecks = mutableListOf<String>()
        val missingFilters = mutableListOf<String>()
        val ptBr = PT_BR

        var ratingStatus = CheckStatus.OFF
        var pricePerKmStatus = CheckStatus.OFF
        var hourlyStatus = CheckStatus.OFF
        var pickupDistanceStatus = CheckStatus.OFF
        var totalDistanceStatus = CheckStatus.OFF
        var priceStatus = CheckStatus.OFF

        fun addressEvalFor(address: String?, res: AreaVerdict?): AddressEvaluation? {
            val clean = address?.take(64)?.trimEnd(',', '-', ' ')?.takeIf { it.isNotBlank() } ?: return null
            val display = when (res?.kind) {
                AreaVerdictKind.INSIDE -> clean
                AreaVerdictKind.OUTSIDE, AreaVerdictKind.UNCERTAIN -> res.reason.ifBlank { clean }
                null -> clean
            }
            return AddressEvaluation(
                address = clean,
                kind = res?.kind,
                displayText = display,
                zoneName = res?.zoneName,
                explicitBlocked = res?.explicitBlocked == true
            )
        }

        // 1. Etiqueta "! Area de risco" da 99
        val riskArea99 = config.reject99RiskAreaBadge && offer.hasRiskAreaBadge
        if (riskArea99) {
            violations.add("Área de risco (99)")
            nonAreaViolations.add("Área de risco (99)")
            filterChecks.add("✘ Área de risco (99)")
        }

        // 1b. Corrida com Paradas intermediarias (Uber "1 parada", "2 paradas")
        val stopsCount = if (offer.hasMultipleStops) offer.stopsCount.coerceAtLeast(1) else 0
        val stopsStatus = when {
            !offer.hasMultipleStops -> CheckStatus.OFF
            config.rejectUberMultiStopRides -> CheckStatus.FAIL
            else -> CheckStatus.WARN
        }
        if (offer.hasMultipleStops) {
            val stopLabel = "$stopsCount parada(s)"
            if (config.rejectUberMultiStopRides) {
                violations.add("Corrida c/ $stopLabel")
                nonAreaViolations.add("Corrida c/ $stopLabel")
                filterChecks.add("✘ $stopLabel")
            } else {
                filterChecks.add("⚠️ $stopLabel")
            }
        }

        // 2. Filtro de Nota minima
        if (config.filterByRatingEnabled) {
            if (offer.passengerRating != null) {
                val fmt = String.format(ptBr, "%.2f", offer.passengerRating)
                val minFmt = String.format(ptBr, "%.2f", config.minRating)
                if (offer.passengerRating + 0.0001 < config.minRating) {
                    ratingStatus = CheckStatus.FAIL
                    violations.add("Nota $fmt (mín $minFmt)")
                    nonAreaViolations.add("Nota $fmt")
                    filterChecks.add("✘ Nota $fmt (mín $minFmt)")
                } else {
                    ratingStatus = CheckStatus.OK
                    filterChecks.add("✔ Nota $fmt")
                }
            } else if (offer.isNewPassenger) {
                if (config.rejectNewPassenger) {
                    ratingStatus = CheckStatus.FAIL
                    violations.add("Passageiro novo")
                    nonAreaViolations.add("Passageiro novo")
                    filterChecks.add("✘ Passageiro novo")
                } else {
                    ratingStatus = CheckStatus.OK
                    filterChecks.add("✔ Passageiro novo")
                }
            } else {
                ratingStatus = CheckStatus.MISSING
                missingFilters.add("Nota")
                filterChecks.add("⚠ Nota não lida")
            }
        }

        // C.3 (dono, 05/12/2026): conferencia cruzada entre R$/km calculado e R$/km impresso no card (99).
        // Se divergir > 15% (erro de OCR no preco ou no km), nao aceita nem recusa por preco/km: vira "voce decide" + log.
        val cardRkm = offer.cardPricePerKm
        val calcRkm = offer.pricePerKm
        val pricePerKmDivergent = TrafficCheck.hasDivergentPricePerKm(offer)
        if (pricePerKmDivergent) {
            pricePerKmStatus = CheckStatus.WARN
            val cFmt = String.format(ptBr, "%.2f", calcRkm)
            val pFmt = String.format(ptBr, "%.2f", cardRkm)
            filterChecks.add("⚠ R$/km divergiu (app R$$cFmt × card R$$pFmt)")
            remoteLog?.invoke("[OCR-PRECO] R$/km calculado (R$$cFmt) diverge >15% do card (R$$pFmt) — você decide")
        }

        // 3. Filtro de Valor por Hora (bruto ou liquido apos descontar combustivel da corrida; Uber pode usar valor proprio)
        val isUberOffer = offer.appSource.equals("UBER", ignoreCase = true)
        val checkHourlyRate = config.filterByHourlyRateEnabled || (isUberOffer && config.uberCustomHourlyEnabled)
        val targetMinHourly = config.effectiveMinHourlyRate(offer.appSource)
        val filterHourly = FuelCalculator.estimateForFilter(offer, config)
        val effectiveHourly = filterHourly.effectiveHourlyRate
        if (checkHourlyRate && !pricePerKmDivergent) {
            if (effectiveHourly != null) {
                val fmt = FuelCalculator.hourlyAmount(effectiveHourly)
                val minFmt = FuelCalculator.hourlyAmount(targetMinHourly)
                val suffix = if (filterHourly.isNet) "/h líq." else "/h"
                val tag = if (filterHourly.isNet) "R$/h líq." else "R$/h"
                if (effectiveHourly < targetMinHourly) {
                    hourlyStatus = CheckStatus.FAIL
                    violations.add("$tag: R$$fmt (mín R$$minFmt)")
                    nonAreaViolations.add(tag)
                    filterChecks.add("✘ R$$fmt$suffix (mín $minFmt)")
                } else {
                    hourlyStatus = CheckStatus.OK
                    filterChecks.add("✔ R$$fmt$suffix")
                }
            } else {
                hourlyStatus = CheckStatus.MISSING
                missingFilters.add("R$/h")
                filterChecks.add("⚠ R$/h não lido")
            }
        }

        // 3b. Filtro de R$ minimo por KM (valor da corrida / KM total)
        if (config.filterByPricePerKmEnabled && !pricePerKmDivergent) {
            if (offer.pricePerKm != null) {
                val fmt = String.format(ptBr, "%.2f", offer.pricePerKm)
                val minFmt = String.format(ptBr, "%.2f", config.minPricePerKm)
                if (offer.pricePerKm + 0.0001 < config.minPricePerKm) {
                    pricePerKmStatus = CheckStatus.FAIL
                    violations.add("R$/km: R$$fmt (mín R$$minFmt)")
                    nonAreaViolations.add("R$/km")
                    filterChecks.add("✘ R$$fmt/km (mín $minFmt)")
                } else {
                    pricePerKmStatus = CheckStatus.OK
                    filterChecks.add("✔ R$$fmt/km")
                }
            } else {
                pricePerKmStatus = CheckStatus.MISSING
                missingFilters.add("R$/km")
                filterChecks.add("⚠ R$/km não lido")
            }
        }

        // 4. Filtro de Distancia maxima ate o Embarque (km)
        if (config.filterByPickupDistEnabled && !pricePerKmDivergent) {
            if (offer.pickupDistanceKm != null) {
                val fmt = String.format(ptBr, "%.1f", offer.pickupDistanceKm)
                val maxFmt = String.format(ptBr, "%.1f", config.maxPickupDistanceKm)
                if (offer.pickupDistanceKm > config.maxPickupDistanceKm) {
                    pickupDistanceStatus = CheckStatus.FAIL
                    violations.add("Emb. longe: ${fmt}km (máx ${maxFmt}km)")
                    nonAreaViolations.add("Emb. longe")
                    filterChecks.add("✘ Emb ${fmt}km (máx $maxFmt)")
                } else {
                    pickupDistanceStatus = CheckStatus.OK
                    filterChecks.add("✔ Emb ${fmt}km")
                }
            } else {
                pickupDistanceStatus = CheckStatus.MISSING
                missingFilters.add("Dist. embarque")
                filterChecks.add("⚠ Emb. km não lido")
            }
        }

        // 5. Filtro de KM TOTAL Maximo (Embarque + Destino)
        if (config.filterByTotalDistEnabled && !pricePerKmDivergent) {
            if (offer.totalDistanceKm != null) {
                val fmt = String.format(ptBr, "%.1f", offer.totalDistanceKm)
                val maxFmt = String.format(ptBr, "%.1f", config.maxTotalDistanceKm)
                if (offer.totalDistanceKm > config.maxTotalDistanceKm) {
                    totalDistanceStatus = CheckStatus.FAIL
                    violations.add("KM Total: ${fmt}km (máx ${maxFmt}km)")
                    nonAreaViolations.add("KM Total")
                    filterChecks.add("✘ KM Total ${fmt}km (máx $maxFmt)")
                } else {
                    totalDistanceStatus = CheckStatus.OK
                    filterChecks.add("✔ KM Total ${fmt}km")
                }
            } else {
                totalDistanceStatus = CheckStatus.MISSING
                missingFilters.add("KM total")
                filterChecks.add("⚠ KM total não lido")
            }
        }

        // 5b. Valor minimo da corrida (o valor que a 99/Uber mostra)
        if (config.filterByMinPriceEnabled) {
            if (offer.ridePrice != null) {
                val fmt = String.format(ptBr, "%.2f", offer.ridePrice)
                val minFmt = String.format(ptBr, "%.2f", config.minRidePrice)
                if (offer.ridePrice < config.minRidePrice - 0.005) {
                    priceStatus = CheckStatus.FAIL
                    violations.add("Valor: R$ $fmt (mín R$ $minFmt)")
                    nonAreaViolations.add("Valor")
                    filterChecks.add("✘ R$ $fmt (mín $minFmt)")
                } else {
                    priceStatus = CheckStatus.OK
                    filterChecks.add("✔ R$ $fmt")
                }
            } else {
                priceStatus = CheckStatus.MISSING
                missingFilters.add("Valor")
                filterChecks.add("⚠ Valor não lido")
            }
        }

        // 6. Lista de palavras/locais bloqueados manualmente — PALAVRA INTEIRA
        //    ("Penha" bloqueia "Rua X - Penha", mas "Luz" nao bloqueia mais "Luzia"/"Santa Luzia")
        val normalizedTexts = offer.allTexts.map { TextNormalizer.normalize(it) }
        var blockedHit: String? = null
        for (blocked in config.blockedKeywords) {
            if (BlockedMatcher.addressKeyword(blocked) != null) continue // endereco com numero: conferido abaixo
            val normBlocked = TextNormalizer.normalize(blocked)
            if (normBlocked.length < 2) continue
            val rx = wordRegex(normBlocked)
            if (normalizedTexts.any { rx.containsMatchIn(it) }) {
                blockedHit = blocked
                break
            }
        }
        // 6b. Mesmo ENDERECO de um local bloqueado (outro nome do mesmo lugar) ou "Rua X nº 123" da lista
        if (blockedHit == null) {
            blockedHit = BlockedMatcher.matchAddress(
                listOf(offer.pickupAddress, offer.dropoffAddress),
                config.blockedKeywords,
                config.blockedPlaces
            )
        }
        if (blockedHit != null) {
            violations.add("Bloqueado: $blockedHit")
            nonAreaViolations.add("Bloqueado: $blockedHit")
            filterChecks.add("✘ Bloqueado: $blockedHit")
        }

        val baseBreakdown = EvaluationBreakdown(
            ridePrice = offer.ridePrice,
            minRidePrice = if (config.filterByMinPriceEnabled) config.minRidePrice else null,
            priceStatus = priceStatus,
            effectiveHourly = effectiveHourly,
            isNetHourly = filterHourly.isNet,
            minHourlyRate = if (checkHourlyRate) targetMinHourly else null,
            hourlyStatus = hourlyStatus,
            pricePerKm = offer.pricePerKm,
            cardPricePerKm = offer.cardPricePerKm,
            minPricePerKm = if (config.filterByPricePerKmEnabled) config.minPricePerKm else null,
            pricePerKmDivergent = pricePerKmDivergent,
            pricePerKmStatus = pricePerKmStatus,
            totalDistanceKm = offer.totalDistanceKm,
            maxTotalDistanceKm = if (config.filterByTotalDistEnabled) config.maxTotalDistanceKm else null,
            totalDistanceStatus = totalDistanceStatus,
            stopsCount = stopsCount,
            stopsStatus = stopsStatus,
            pickupDistanceKm = offer.pickupDistanceKm,
            maxPickupDistanceKm = if (config.filterByPickupDistEnabled) config.maxPickupDistanceKm else null,
            pickupDistanceStatus = pickupDistanceStatus,
            passengerRating = offer.passengerRating,
            isNewPassenger = offer.isNewPassenger,
            minPassengerRating = if (config.filterByRatingEnabled) config.minRating else null,
            rejectNewPassenger = config.rejectNewPassenger,
            ratingStatus = ratingStatus,
            riskArea99 = riskArea99,
            blockedHit = blockedHit,
            pickup = addressEvalFor(offer.pickupAddress, null),
            dropoff = addressEvalFor(offer.dropoffAddress, null)
        )

        // 7-. Zonas DESLIGADAS pelo motorista ("vou para qualquer lugar, so nao quero preco ruim"):
        //     nenhuma zona vale (nem verde nem vermelha) e nao ha busca de endereco. Fora dos filtros = recusa;
        //     passou = card verde, mas o servico NAO aceita sozinho (FilterConfig.forActions): toca normal e voce aceita.
        if (!config.zonesEnabled) {
            val summary = buildChecklistString(filterChecks, null, null)
            // Sem zonas, o preço e as distâncias são a ÚNICA prova: faltou ler o que o filtro precisa = você confere.
            // (21/11 00:24: tela lida sem R$/km, R$/h nem endereços virou card verde e foi aceita.)
            val missing = buildList {
                if (checkHourlyRate && effectiveHourly == null) add("R$/h")
                if (config.filterByPricePerKmEnabled && offer.pricePerKm == null) add("R$/km")
                if (config.filterByPickupDistEnabled && offer.pickupDistanceKm == null) add("distância do embarque")
                if (config.filterByMinPriceEnabled && offer.ridePrice == null) add("valor da corrida")
                if (offer.pickupAddress.isNullOrBlank() && offer.dropoffAddress.isNullOrBlank()) add("endereços")
            }
            return@coroutineScope if (violations.isNotEmpty()) {
                EvaluationResult(Decision.OUTSIDE_AREA, "✘ " + violations.joinToString(" • "), summary, breakdown = baseBreakdown)
            } else if (pricePerKmDivergent) {
                EvaluationResult(Decision.UNCERTAIN, "⚠ Preço/km divergiu do card — você decide", summary, breakdown = baseBreakdown)
            } else if (missing.isNotEmpty()) {
                EvaluationResult(Decision.UNKNOWN_KEEP, "Não consegui ler: ${missing.joinToString(", ")} — confira", summary, breakdown = baseBreakdown)
            } else {
                EvaluationResult(Decision.INSIDE_AREA, ZONES_OFF_REASON, summary.ifBlank { ZONES_OFF_REASON }, breakdown = baseBreakdown)
            }
        }

        // 7. Zonas Demarcadas no Mapa (Permitidas 🟢 e Proibidas 🔴)
        val allowedZones = config.mapZones.filter { it.mode == ZoneMode.ALLOWED }
        val blockedZones = config.mapZones.filter { it.mode == ZoneMode.BLOCKED }
        val effectiveAllowedZones = if (allowedZones.isNotEmpty()) {
            allowedZones
        } else if (config.polygonPoints.size >= 3) {
            listOf(
                MapZone(
                    id = 1L,
                    name = "Zona 1",
                    mode = ZoneMode.ALLOWED,
                    shape = ZoneShape.POLYGON,
                    points = config.polygonPoints
                )
            )
        } else {
            emptyList()
        }
        val hasStreetList = config.allowedKeywords.isNotEmpty() || config.trustedStreets.isNotEmpty()

        val pickup = offer.pickupAddress
        val dropoff = offer.dropoffAddress

        if (effectiveAllowedZones.isEmpty() && !hasStreetList && blockedZones.isEmpty()) {
            if (violations.isNotEmpty()) {
                val summary = buildChecklistString(filterChecks, null, null)
                return@coroutineScope EvaluationResult(
                    Decision.OUTSIDE_AREA,
                    "✘ " + violations.joinToString(" • "),
                    summary,
                    breakdown = baseBreakdown
                )
            }
            val summary = buildChecklistString(filterChecks, null, null)
            return@coroutineScope EvaluationResult(
                Decision.UNKNOWN_KEEP,
                EMPTY_AREA_REASON,
                summary,
                breakdown = baseBreakdown
            )
        }

        val uncertainties = mutableListOf<String>()

        fun lineFor(label: String, address: String, res: AreaVerdict, shortTag: String): String {
            return when (res.kind) {
                AreaVerdictKind.INSIDE -> "✔ $label: ${address.take(64).trimEnd(',', '-', ' ')}"
                AreaVerdictKind.OUTSIDE -> {
                    violations.add("$shortTag fora (${res.reason})")
                    "✘ $label: ${res.reason}"
                }
                AreaVerdictKind.UNCERTAIN -> {
                    uncertainties.add("$shortTag incerto (${res.reason})")
                    "⚠ $label: ${res.reason}"
                }
            }
        }

        // Se a corrida ja reprovou por preco/nota/distancia/bloqueio ou o OCR de preco divergiu >15%,
        // pula SOMENTE a busca paga na AWS; a busca local do celular continua normalmente.
        val allowRemote = nonAreaViolations.isEmpty() && !pricePerKmDivergent
        val effectiveDriverPoint = driverPoint ?: driverFix?.let { it.lat to it.lng }
        val defaultCity = resolveDefaultCity(effectiveAllowedZones, effectiveDriverPoint)

        if (config.effectiveRequireBoth) {
            if (pickup.isNullOrBlank() || dropoff.isNullOrBlank()) {
                if (violations.isNotEmpty()) {
                    val summary = buildChecklistString(filterChecks, null, null)
                    return@coroutineScope EvaluationResult(
                        Decision.OUTSIDE_AREA,
                        "✘ " + violations.joinToString(" • "),
                        summary,
                        breakdown = baseBreakdown
                    )
                }
                return@coroutineScope EvaluationResult(
                    Decision.UNKNOWN_KEEP,
                    "Lendo endereços da corrida...",
                    breakdown = baseBreakdown
                )
            }

            val driverEvidence = LocationRules.driverPickupEvidence(
                driverFix, offer.pickupDistanceKm, effectiveAllowedZones, blockedZones
            )
            val pickupHint = if (inActiveRide) null else PickupHint.from(driverFix, offer.pickupDistanceKm)
            val dropoffParts = AddressParser.parse(dropoff)
            val dropoffStreet = streetLookup(dropoffParts, config, effectiveAllowedZones)

            // Roda o embarque completo e a busca LOCAL do destino em paralelo (zero atraso extra);
            // depois o fallback remoto do destino ja recebe o DropoffHint calculado a partir do embarque.
            val pickupDeferred = async {
                checkAddressDetailed(
                    pickup, config, effectiveAllowedZones, blockedZones,
                    driverEvidence, pickupHint, null, defaultCity, allowRemote
                )
            }
            val dropoffLocalDeferred = async {
                if ((effectiveAllowedZones.isNotEmpty() || blockedZones.isNotEmpty()) &&
                    LearnedPlaces.findMatch(dropoffParts.raw, config.learnedPlaces) == null
                ) {
                    locate(dropoffParts, effectiveAllowedZones, blockedZones, defaultCity, isWideRoad = dropoffStreet.isWideRoad)
                } else {
                    LocateResult(emptyList(), false, emptyList())
                }
            }
            val pickupOutcome = pickupDeferred.await()
            val dropoffLocal = dropoffLocalDeferred.await()

            val dropoffHint = buildDropoffHint(pickupOutcome, driverFix, offer, inActiveRide, effectiveAllowedZones)
            val dropoffOutcome = finishAddressCheck(
                dropoffParts, dropoffStreet, dropoffLocal, config, effectiveAllowedZones, blockedZones,
                driverEvidence = null, pickupHint = null, dropoffHint = dropoffHint,
                defaultCity = defaultCity, allowRemote = allowRemote
            )
            val pickupRes = pickupOutcome.verdict
            val dropoffRes = dropoffOutcome.verdict

            val mainZone = effectiveAllowedZones.firstOrNull()
            val mainZoneId = mainZone?.id
            val isExplicitlyForbiddenArea = pickupRes.explicitBlocked || dropoffRes.explicitBlocked
            // Regra do dono (20/11/2026): zona demarcada = nenhuma corrida fora dela, tolerancia ZERO.
            // Embarque FORA da zona e "fora da zona" e o app recusa, esteja voce onde estiver, mesmo com o
            // destino dentro. Nao existe mais "leva voce para a area" nem "retorno" aceitando ou tocando sozinho:
            // a excecao e sua, pelo botao "Aceitar se tocar de novo" (99). Nao mudar sem perguntar ao dono.
            val pickupLine = lineFor("Embarque", pickup, pickupRes, "Emb.")
            val dropoffLine = lineFor("Destino", dropoff, dropoffRes, "Dest.")

            // Corrida ENTRE zonas permitidas diferentes:
            // 1) Embarque em uma zona e destino em outra (Zona A -> Zona B)
            // 2) Ou embarque e destino ambos em outra zona diferente de onde voce esta agora (ex.: voce na Zona 1, corrida toda na Zona 3)
            val driverZones = driverPoint?.let { (lat, lng) ->
                effectiveAllowedZones.filter { isPointInZone(lat, lng, it) }
            }.orEmpty()
            val driverZone = driverZones.firstOrNull()
            val driverInMainZone = mainZoneId != null && driverZones.any { it.id == mainZoneId }

            val pickupZoneId = pickupRes.zoneId
            val dropoffZoneId = dropoffRes.zoneId
            val multiZone = pickupRes.ok && dropoffRes.ok && effectiveAllowedZones.size > 1 &&
                pickupZoneId != null && dropoffZoneId != null
            val sameRideZone = multiZone && pickupZoneId == dropoffZoneId
            val leavesDriverZone = sameRideZone && driverZones.isNotEmpty() &&
                driverZones.none { it.id == dropoffZoneId }
            val returnsToMainZone = multiZone &&
                dropoffZoneId == mainZoneId &&
                (pickupZoneId != mainZoneId || leavesDriverZone)
            val zoneBlocks = zoneBlocksFor(effectiveAllowedZones)
            fun inSameZoneBlock(idA: Long?, idB: Long?): Boolean {
                if (idA == null || idB == null) return false
                if (idA == idB) return true
                return zoneBlocks.any { block -> block.any { it.id == idA } && block.any { it.id == idB } }
            }

            // "Ida e volta" acontece SOMENTE quando o GPS confirma que voce esta no mesmo bloco do DESTINO
            // e o EMBARQUE fica em OUTRO bloco separado (C.2, 05/12/2026: zonas encostadas como Zona 1/2/4 nao travam "Ida e volta",
            // mas sair do seu bloco para buscar em CAXIAS e voltar para Zona 1 ou Zona 4 continua sendo "Ida e volta").
            val driverInDropoffBlock = driverZones.any { inSameZoneBlock(it.id, dropoffZoneId) }
            val driverInPickupBlock = driverZones.any { inSameZoneBlock(it.id, pickupZoneId) }
            val outAndBack = multiZone &&
                driverZones.isNotEmpty() &&
                driverInDropoffBlock &&
                !driverInPickupBlock
            // Com "Permitir corridas entre zonas" LIGADO, toda troca de zona (inclusive volta para Zona 1)
            // passa por INTER_ZONE para respeitar as zonas selecionadas no aceite automatico (desligado = nenhuma aceita sozinha).
            // Com "Permitir corridas entre zonas" DESLIGADO, voltar para a Zona 1 (estando fora dela) continua liberado.
            val interZoneByReturn = returnsToMainZone && !outAndBack && config.allowInterZoneRides
            val isDifferentZones = multiZone && !outAndBack && (
                (pickupZoneId != dropoffZoneId && !returnsToMainZone) ||
                    (leavesDriverZone && !returnsToMainZone) ||
                    interZoneByReturn
                )
            val fromZoneLabel = if (leavesDriverZone) {
                driverZone?.name?.let { "Você ($it)" } ?: pickupRes.zoneName
            } else {
                pickupRes.zoneName
            }
            if (pricePerKmDivergent) {
                uncertainties.add("Preço/km divergiu do card (você decide)")
            }

            var zoneAlert: String? = null
            var zoneAlertStatus = CheckStatus.OFF
            var zoneAlertGlyph: String? = null

            if (outAndBack) {
                val msg = "Sai da ${driverZone?.name ?: dropoffRes.zoneName ?: "Zona 1"} p/ buscar na ${pickupRes.zoneName ?: "outra zona"} e volta"
                filterChecks.add("⇄ $msg")
                zoneAlert = msg
                zoneAlertStatus = CheckStatus.WARN
                zoneAlertGlyph = "⇄"
            } else if (returnsToMainZone && !interZoneByReturn) {
                val msg = "Volta p/ ${dropoffRes.zoneName ?: "zona principal"}"
                filterChecks.add("✔ $msg")
                zoneAlert = msg
                zoneAlertStatus = CheckStatus.OK
                zoneAlertGlyph = "↩"
            }

            if (isDifferentZones && !config.allowInterZoneRides) {
                val msg = "Entre zonas ($fromZoneLabel ➔ ${dropoffRes.zoneName})"
                violations.add(msg)
                filterChecks.add("✘ $msg")
                zoneAlert = msg
                zoneAlertStatus = CheckStatus.FAIL
                zoneAlertGlyph = "✕"
            } else if (isDifferentZones && config.allowInterZoneRides) {
                val msg = "$fromZoneLabel ➔ ${dropoffRes.zoneName}"
                filterChecks.add("⇄ $msg")
                zoneAlert = msg
                zoneAlertStatus = CheckStatus.OK
                zoneAlertGlyph = "⇄"
            }

            val fullBreakdown = baseBreakdown.copy(
                zoneAlert = zoneAlert,
                zoneAlertStatus = zoneAlertStatus,
                zoneAlertGlyph = zoneAlertGlyph,
                pickup = addressEvalFor(pickup, pickupRes),
                dropoff = addressEvalFor(dropoff, dropoffRes)
            )
            val checklist = buildChecklistString(filterChecks, pickupLine, dropoffLine)

            if (violations.isNotEmpty()) {
                return@coroutineScope EvaluationResult(
                    Decision.OUTSIDE_AREA,
                    "✘ " + violations.joinToString(" • "),
                    checklist,
                    breakdown = fullBreakdown
                )
            }

            val (resolvedPickupCoords, pickupApprox) = resolveRoutingCoords(pickupOutcome.fixes)
            val (resolvedDropoffCoords, dropoffApprox) = resolveRoutingCoords(dropoffOutcome.fixes)
            val resolvedDropoffCoord = resolvedDropoffCoords.firstOrNull()

            if (uncertainties.isNotEmpty()) {
                return@coroutineScope EvaluationResult(
                    Decision.UNCERTAIN,
                    "⚠ " + uncertainties.joinToString(" • "),
                    checklist,
                    dropoffZoneId = if (dropoffRes.ok) dropoffRes.zoneId else null,
                    pickupCoords = resolvedPickupCoords,
                    dropoffCoord = resolvedDropoffCoord,
                    dropoffCoords = resolvedDropoffCoords,
                    pickupCoordApprox = pickupApprox,
                    dropoffCoordApprox = dropoffApprox,
                    breakdown = fullBreakdown
                )
            }

            if (outAndBack) {
                return@coroutineScope EvaluationResult(
                    Decision.INTER_ZONE,
                    "⇄ Ida e volta: ${driverZone?.name ?: dropoffRes.zoneName ?: "Zona 1"} ➔ ${pickupRes.zoneName ?: "outra zona"} ➔ ${dropoffRes.zoneName ?: "Zona 1"} • Você decide",
                    checklist,
                    dropoffZoneId = pickupRes.zoneId,
                    missingEnabledFilters = missingFilters,
                    pickupCoords = resolvedPickupCoords,
                    dropoffCoord = resolvedDropoffCoord,
                    dropoffCoords = resolvedDropoffCoords,
                    pickupCoordApprox = pickupApprox,
                    dropoffCoordApprox = dropoffApprox,
                    breakdown = fullBreakdown
                )
            }

            if (isDifferentZones && config.allowInterZoneRides) {
                return@coroutineScope EvaluationResult(
                    Decision.INTER_ZONE,
                    "⇄ Corrida entre zonas: $fromZoneLabel ➔ ${dropoffRes.zoneName}",
                    checklist,
                    dropoffZoneId = dropoffRes.zoneId,
                    missingEnabledFilters = missingFilters,
                    pickupCoords = resolvedPickupCoords,
                    dropoffCoord = resolvedDropoffCoord,
                    dropoffCoords = resolvedDropoffCoords,
                    pickupCoordApprox = pickupApprox,
                    dropoffCoordApprox = dropoffApprox,
                    breakdown = fullBreakdown
                )
            }

            return@coroutineScope EvaluationResult(
                Decision.INSIDE_AREA,
                "✔ Embarque e Destino na área (${dropoffRes.reason})",
                checklist,
                dropoffZoneId = dropoffRes.zoneId,
                missingEnabledFilters = missingFilters,
                pickupCoords = resolvedPickupCoords,
                dropoffCoord = resolvedDropoffCoord,
                dropoffCoords = resolvedDropoffCoords,
                pickupCoordApprox = pickupApprox,
                dropoffCoordApprox = dropoffApprox,
                breakdown = fullBreakdown
            )
        } else {
            val target = dropoff ?: pickup
            val isDropoffTarget = !dropoff.isNullOrBlank()
            val addrLabel = if (isDropoffTarget) "Destino" else "Embarque"
            if (target.isNullOrBlank()) {
                if (violations.isNotEmpty()) {
                    val summary = buildChecklistString(filterChecks, null, null)
                    return@coroutineScope EvaluationResult(
                        Decision.OUTSIDE_AREA,
                        "✘ " + violations.joinToString(" • "),
                        summary,
                        breakdown = baseBreakdown
                    )
                }
                return@coroutineScope EvaluationResult(
                    Decision.UNKNOWN_KEEP,
                    "Lendo endereço de destino...",
                    breakdown = baseBreakdown
                )
            }

            val driverEvidence = LocationRules.driverPickupEvidence(
                driverFix, offer.pickupDistanceKm, effectiveAllowedZones, blockedZones
            )
            val pickupHint = if (inActiveRide) null else PickupHint.from(driverFix, offer.pickupDistanceKm)
            val targetParts = AddressParser.parse(target)
            val targetStreet = streetLookup(targetParts, config, effectiveAllowedZones)

            val pickupOutcomeDeferred = if (isDropoffTarget && !pickup.isNullOrBlank()) {
                async {
                    checkAddressDetailed(
                        pickup, config, effectiveAllowedZones, blockedZones,
                        driverEvidence, pickupHint, null, defaultCity, allowRemote
                    )
                }
            } else {
                null
            }
            val targetLocalDeferred = async {
                if ((effectiveAllowedZones.isNotEmpty() || blockedZones.isNotEmpty()) &&
                    LearnedPlaces.findMatch(targetParts.raw, config.learnedPlaces) == null
                ) {
                    locate(targetParts, effectiveAllowedZones, blockedZones, defaultCity, isWideRoad = targetStreet.isWideRoad)
                } else {
                    LocateResult(emptyList(), false, emptyList())
                }
            }
            val pickupOutcome = pickupOutcomeDeferred?.await()
            val targetLocal = targetLocalDeferred.await()
            val dropoffHint = if (isDropoffTarget) buildDropoffHint(pickupOutcome, driverFix, offer, inActiveRide, effectiveAllowedZones) else null
            val resOutcome = finishAddressCheck(
                targetParts, targetStreet, targetLocal, config, effectiveAllowedZones, blockedZones,
                driverEvidence = if (isDropoffTarget) null else driverEvidence,
                pickupHint = if (isDropoffTarget) null else pickupHint,
                dropoffHint = dropoffHint,
                defaultCity = defaultCity,
                allowRemote = allowRemote
            )
            val res = resOutcome.verdict
            val pickupRes = pickupOutcome?.verdict

            val addrCheckLine = lineFor(addrLabel, target, res, if (isDropoffTarget) "Dest." else "Emb.")

            val pickupDisplayLine = if (isDropoffTarget && !pickup.isNullOrBlank()) {
                "📍 Embarque: ${pickup.take(64).trimEnd(',', '-', ' ')}"
            } else {
                null
            }

            // Tambem bloqueia caso o embarque caia explicitamente em Zona Proibida 🔴 / Lado Par Mare
            if (pickupRes?.explicitBlocked == true && isDropoffTarget) {
                violations.add("Emb. bloqueado (${pickupRes.reason})")
            }

            val mainZone = effectiveAllowedZones.firstOrNull()
            val mainZoneId = mainZone?.id
            val driverZones = driverPoint?.let { (lat, lng) ->
                effectiveAllowedZones.filter { isPointInZone(lat, lng, it) }
            }.orEmpty()
            val driverZone = driverZones.firstOrNull()
            val driverInMainZone = mainZoneId != null && driverZones.any { it.id == mainZoneId }

            val pickupZoneId = pickupRes?.zoneId
            val dropoffZoneId = res.zoneId
            val multiZone = isDropoffTarget && res.ok && effectiveAllowedZones.size > 1 && dropoffZoneId != null
            val hasBothZoneIds = multiZone && pickupRes != null && pickupRes.ok && pickupZoneId != null
            val leavesDriverZone = multiZone && driverZones.isNotEmpty() &&
                driverZones.none { it.id == dropoffZoneId } &&
                (!hasBothZoneIds || pickupZoneId == dropoffZoneId)
            val returnsToMainZone = multiZone &&
                dropoffZoneId == mainZoneId &&
                ((hasBothZoneIds && pickupZoneId != mainZoneId) || leavesDriverZone)
            val zoneBlocks = zoneBlocksFor(effectiveAllowedZones)
            fun inSameZoneBlock(idA: Long?, idB: Long?): Boolean {
                if (idA == null || idB == null) return false
                if (idA == idB) return true
                return zoneBlocks.any { block -> block.any { it.id == idA } && block.any { it.id == idB } }
            }
            val driverInDropoffBlock = driverZones.any { inSameZoneBlock(it.id, dropoffZoneId) }
            val driverInPickupBlock = driverZones.any { inSameZoneBlock(it.id, pickupZoneId) }
            val outAndBack = hasBothZoneIds &&
                driverZones.isNotEmpty() &&
                driverInDropoffBlock &&
                !driverInPickupBlock
            val interZoneByReturn = returnsToMainZone && !outAndBack && config.allowInterZoneRides
            val isDifferentZones = multiZone && !outAndBack && (
                (hasBothZoneIds && pickupZoneId != dropoffZoneId && !returnsToMainZone) ||
                    (leavesDriverZone && !returnsToMainZone) ||
                    interZoneByReturn
                )
            val fromZoneLabel = if (leavesDriverZone) {
                driverZone?.name?.let { "Você ($it)" } ?: pickupRes?.zoneName ?: "sua zona"
            } else {
                pickupRes?.zoneName ?: driverZone?.name ?: "sua zona"
            }
            if (pricePerKmDivergent) {
                uncertainties.add("Preço/km divergiu do card (você decide)")
            }
            var zoneAlert: String? = null
            var zoneAlertStatus = CheckStatus.OFF
            var zoneAlertGlyph: String? = null

            if (outAndBack) {
                val msg = "Sai da ${driverZone?.name ?: res.zoneName ?: "Zona 1"} p/ buscar na ${pickupRes.zoneName ?: "outra zona"} e volta"
                filterChecks.add("⇄ $msg")
                zoneAlert = msg
                zoneAlertStatus = CheckStatus.WARN
                zoneAlertGlyph = "⇄"
            } else if (returnsToMainZone && !interZoneByReturn) {
                val msg = "Volta p/ ${res.zoneName ?: "zona principal"}"
                filterChecks.add("✔ $msg")
                zoneAlert = msg
                zoneAlertStatus = CheckStatus.OK
                zoneAlertGlyph = "↩"
            }

            if (isDifferentZones && !config.allowInterZoneRides) {
                val msg = "Entre zonas ($fromZoneLabel ➔ ${res.zoneName})"
                violations.add(msg)
                filterChecks.add("✘ $msg")
                zoneAlert = msg
                zoneAlertStatus = CheckStatus.FAIL
                zoneAlertGlyph = "✕"
            } else if (isDifferentZones && config.allowInterZoneRides) {
                val msg = "$fromZoneLabel ➔ ${res.zoneName}"
                filterChecks.add("⇄ $msg")
                zoneAlert = msg
                zoneAlertStatus = CheckStatus.OK
                zoneAlertGlyph = "⇄"
            }

            val pickupEval = when {
                !isDropoffTarget -> addressEvalFor(pickup, res)
                pickupRes?.explicitBlocked == true -> addressEvalFor(pickup, pickupRes)
                else -> addressEvalFor(pickup, null)?.copy(zoneName = pickupRes?.zoneName)
            }
            val dropoffEval = if (isDropoffTarget) addressEvalFor(dropoff, res) else null
            val fullBreakdown = baseBreakdown.copy(
                zoneAlert = zoneAlert,
                zoneAlertStatus = zoneAlertStatus,
                zoneAlertGlyph = zoneAlertGlyph,
                pickup = pickupEval,
                dropoff = dropoffEval
            )

            val checklist = buildChecklistString(
                filterChecks,
                if (isDropoffTarget) pickupDisplayLine else addrCheckLine,
                if (isDropoffTarget) addrCheckLine else null
            )

            if (violations.isNotEmpty()) {
                return@coroutineScope EvaluationResult(
                    Decision.OUTSIDE_AREA,
                    "✘ " + violations.joinToString(" • "),
                    checklist,
                    breakdown = fullBreakdown
                )
            }

            val (resolvedPickupCoords, pickupApprox) = resolveRoutingCoords(
                (if (isDropoffTarget) pickupOutcome?.fixes else resOutcome.fixes).orEmpty()
            )
            val (resolvedDropoffCoords, dropoffApprox) = resolveRoutingCoords(
                if (isDropoffTarget) resOutcome.fixes else emptyList()
            )
            val resolvedDropoffCoord = resolvedDropoffCoords.firstOrNull()

            if (uncertainties.isNotEmpty()) {
                return@coroutineScope EvaluationResult(
                    Decision.UNCERTAIN,
                    "⚠ " + uncertainties.joinToString(" • "),
                    checklist,
                    dropoffZoneId = if (isDropoffTarget && res.ok) res.zoneId else null,
                    pickupCoords = resolvedPickupCoords,
                    dropoffCoord = resolvedDropoffCoord,
                    dropoffCoords = resolvedDropoffCoords,
                    pickupCoordApprox = pickupApprox,
                    dropoffCoordApprox = dropoffApprox,
                    breakdown = fullBreakdown
                )
            }

            if (outAndBack) {
                return@coroutineScope EvaluationResult(
                    Decision.INTER_ZONE,
                    "⇄ Ida e volta: ${driverZone?.name ?: res.zoneName ?: "Zona 1"} ➔ ${pickupRes.zoneName ?: "outra zona"} ➔ ${res.zoneName ?: "Zona 1"} • Você decide",
                    checklist,
                    dropoffZoneId = pickupRes.zoneId,
                    missingEnabledFilters = missingFilters,
                    pickupCoords = resolvedPickupCoords,
                    dropoffCoord = resolvedDropoffCoord,
                    dropoffCoords = resolvedDropoffCoords,
                    pickupCoordApprox = pickupApprox,
                    dropoffCoordApprox = dropoffApprox,
                    breakdown = fullBreakdown
                )
            }

            if (isDifferentZones && config.allowInterZoneRides) {
                return@coroutineScope EvaluationResult(
                    Decision.INTER_ZONE,
                    "⇄ Corrida entre zonas: $fromZoneLabel ➔ ${res.zoneName}",
                    checklist,
                    dropoffZoneId = res.zoneId,
                    missingEnabledFilters = missingFilters,
                    pickupCoords = resolvedPickupCoords,
                    dropoffCoord = resolvedDropoffCoord,
                    dropoffCoords = resolvedDropoffCoords,
                    pickupCoordApprox = pickupApprox,
                    dropoffCoordApprox = dropoffApprox,
                    breakdown = fullBreakdown
                )
            }

            return@coroutineScope EvaluationResult(
                Decision.INSIDE_AREA,
                "✔ $addrLabel na área (${res.reason})",
                checklist,
                dropoffZoneId = if (isDropoffTarget) res.zoneId else null,
                missingEnabledFilters = missingFilters,
                pickupCoords = resolvedPickupCoords,
                dropoffCoord = resolvedDropoffCoord,
                dropoffCoords = resolvedDropoffCoords,
                pickupCoordApprox = pickupApprox,
                dropoffCoordApprox = dropoffApprox,
                breakdown = fullBreakdown
            )
        }
    }

    /**
     * Escolhe as coordenadas ja resolvidas para o calculo da rota de 3 pontos:
     * prefere fixes validados (!rejectOnly) por precisao; se todos forem rejectOnly (ex.: UNCERTAIN
     * por bairro divergente), ainda devolve o ponto para a conferencia obrigatoria de trajeto/passarela.
     */
    private fun resolveRoutingCoords(fixes: List<GeoFix>): Pair<List<Pair<Double, Double>>, Boolean> {
        val verified = fixes.filter { !it.rejectOnly }.sortedBy { it.precision.ordinal }
        val chosen = verified.ifEmpty { fixes.sortedBy { it.precision.ordinal } }
        if (chosen.isEmpty()) return emptyList<Pair<Double, Double>>() to false
        val bestPrec = chosen.first().precision
        // 06/12: ponto so-para-recusar (bairro diverge, talvez homonimo) nunca vale como ponto exato da rota:
        // se nao bater com o km do card, a rota fica "duvidosa" (voce decide) em vez de recusar por uma volta falsa
        val isApprox = verified.isEmpty() || bestPrec == FixPrecision.STREET || bestPrec == FixPrecision.AREA
        return chosen.map { it.lat to it.lng } to isApprox
    }

    private fun buildChecklistString(
        filterChecks: List<String>,
        pickupLine: String?,
        dropoffLine: String?
    ): String {
        val rows = mutableListOf<String>()
        if (filterChecks.isNotEmpty()) {
            rows.add(filterChecks.joinToString("  •  "))
        }
        if (!pickupLine.isNullOrBlank()) {
            rows.add(pickupLine)
        }
        if (!dropoffLine.isNullOrBlank()) {
            rows.add(dropoffLine)
        }
        return rows.joinToString("\n")
    }

    /**
     * Mantido por compatibilidade: nucleo normalizado de uma rua ("R. Pirangi" == "Rua Pirangi").
     */
    internal fun normalizeStreetCore(raw: String): String =
        AddressParser.streetKeyOf(raw)?.core ?: TextNormalizer.normalize(raw)

    // ------------------------------------------------------------------
    // Localizacao de um endereco
    // ------------------------------------------------------------------

    /** Resultado de UM endereco: o veredito e as coordenadas usadas (o ponto do embarque vira ancora do destino). */
    private data class AddressOutcome(val verdict: AreaVerdict, val fixes: List<GeoFix>)

    /** Verificacao completa de um endereco (regra da Av. Brasil, lista de ruas, mapa do celular e reserva da AWS). */
    private suspend fun checkAddressDetailed(
        address: String,
        config: FilterConfig,
        allowedZones: List<MapZone>,
        blockedZones: List<MapZone>,
        driverEvidence: AreaVerdict?,
        pickupHint: PickupHint?,
        dropoffHint: DropoffHint?,
        defaultCity: String?,
        allowRemote: Boolean
    ): AddressOutcome {
        avBrasilVerdict(address, config)?.let { return AddressOutcome(it, emptyList()) }
        val parts = AddressParser.parse(address)
        val street = streetLookup(parts, config, allowedZones)
        // Toda rua e procurada no mapa, inclusive a que NAO esta na lista da zona (antes havia um atalho que
        // recusava sem procurar; em Caxias o mapa aberto nao tem varias ruas; dono, 20/11/2026).
        val located = if ((allowedZones.isNotEmpty() || blockedZones.isNotEmpty()) &&
            LearnedPlaces.findMatch(parts.raw, config.learnedPlaces) == null
        ) {
            locate(parts, allowedZones, blockedZones, defaultCity, isWideRoad = street.isWideRoad)
        } else {
            LocateResult(emptyList(), false, emptyList())
        }
        return finishAddressCheck(
            parts, street, located, config, allowedZones, blockedZones,
            driverEvidence = driverEvidence, pickupHint = pickupHint, dropoffHint = dropoffHint,
            defaultCity = defaultCity, allowRemote = allowRemote
        )
    }

    /**
     * Segunda metade da verificacao (o mapa do celular ja rodou): reserva da AWS (so se a corrida ainda nao
     * reprovou por preco/nota/distancia), local bloqueado e a decisao final.
     */
    private suspend fun finishAddressCheck(
        parts: AddressParts,
        street: StreetLookup,
        local: LocateResult,
        config: FilterConfig,
        allowedZones: List<MapZone>,
        blockedZones: List<MapZone>,
        driverEvidence: AreaVerdict?,
        pickupHint: PickupHint?,
        dropoffHint: DropoffHint?,
        defaultCity: String?,
        allowRemote: Boolean
    ): AddressOutcome {
        avBrasilVerdict(parts.raw, config)?.let { return AddressOutcome(it, emptyList()) }
        // 07/12: Ponto exato aprendido/confirmado pelo proprio motorista (0 ms offline, zero cota remota).
        // Continua passando normalmente por Locais Bloqueados, Zonas Proibidas e desenho atual das zonas verdes!
        LearnedPlaces.findMatch(parts.raw, config.learnedPlaces)?.let { learned ->
            val learnedFix = GeoFix(
                lat = learned.lat,
                lng = learned.lng,
                precision = FixPrecision.NUMBER,
                fromUserLearned = true
            )
            if (config.blockedPlaces.any { it.lat != null }) {
                val near = BlockedMatcher.nearPlace(learned.lat, learned.lng, config.blockedPlaces)
                if (near != null) {
                    return AddressOutcome(
                        AreaVerdict(AreaVerdictKind.OUTSIDE, "Perto de ${near.term} (bloqueado)", explicitBlocked = true),
                        listOf(learnedFix)
                    )
                }
            }
            val learnedStreet = StreetScope.resolve(street, listOf(learnedFix), emptyList())
            val verdict = LocationRules.decide(
                parts, learnedStreet.evidence, listOf(learnedFix), allowedZones, blockedZones,
                driverEvidence = null,
                homonymSuspected = false,
                remoteAttempted = false,
                distanceVetoed = false
            )
            return AddressOutcome(verdict, listOf(learnedFix))
        }
        // B.4: limite fisico superior da distancia do card tambem vale nos pontos do mapa do celular
        fun applyUpperBoundVeto(loc: LocateResult): LocateResult {
            if (pickupHint == null && dropoffHint == null) return loc
            if (loc.fixes.isEmpty()) return loc
            var vetoed = false
            val kept = ArrayList<GeoFix>(loc.fixes.size)
            for (f in loc.fixes) {
                val violates = (pickupHint != null && !pickupHint.withinUpperBound(f.lat, f.lng)) ||
                    (dropoffHint != null && !dropoffHint.withinUpperBound(f.lat, f.lng))
                if (!violates) {
                    kept.add(f)
                } else {
                    vetoed = true
                    // Se o card trouxe bairro explicito, mantem apenas para recusar (nunca aprova)
                    if (parts.bairro != null) kept.add(f.copy(rejectOnly = true))
                }
            }
            return if (!vetoed) loc else loc.copy(fixes = kept, distanceVetoed = true)
        }
        val filteredLocal = applyUpperBoundVeto(local)
        // Item 0 (dono, 05/12/2026): rua interna vale so no bloco de zonas onde ela e interna. O ponto do mapa do
        // celular escolhe o bloco ja aqui, porque disso depende buscar ou nao na AWS (rua interna nao busca).
        val localStreet = StreetScope.resolve(street, filteredLocal.fixes, filteredLocal.bairroCenters)
        val located = if (allowRemote && (allowedZones.isNotEmpty() || blockedZones.isNotEmpty())) {
            withRemoteFallback(parts, localStreet.evidence, filteredLocal, allowedZones, pickupHint, dropoffHint, defaultCity)
        } else {
            filteredLocal
        }
        val resolved = if (located === filteredLocal) localStreet else StreetScope.resolve(street, located.fixes, located.bairroCenters)

        // Local bloqueado com coordenada: endereco com numero ou POI a ate 150 m dele
        if (config.blockedPlaces.any { it.lat != null }) {
            val near = located.fixes
                .filter {
                    it.precision == FixPrecision.NUMBER || it.precision == FixPrecision.POI || it.precision == FixPrecision.NEIGHBOR ||
                        (it.precision == FixPrecision.AREA && parts.poi != null && !parts.hasStreet)
                }
                .firstNotNullOfOrNull { f -> BlockedMatcher.nearPlace(f.lat, f.lng, config.blockedPlaces) }
            if (near != null) {
                return AddressOutcome(
                    AreaVerdict(AreaVerdictKind.OUTSIDE, "Perto de ${near.term} (bloqueado)", explicitBlocked = true),
                    located.fixes
                )
            }
        }

        val verdict = LocationRules.decide(
            parts, resolved.evidence, located.fixes, allowedZones, blockedZones, driverEvidence,
            homonymSuspected = located.homonymSuspected || resolved.homonym,
            remoteAttempted = allowRemote,
            distanceVetoed = located.distanceVetoed
        )
        // Modo sombra (Bug 3, 13.3): registra quando o bairro do card fica > 2,5 km do ponto aprovado por GPS/distancia
        if (verdict.ok && located.bairroCenters.isNotEmpty() && (driverEvidence?.kind == AreaVerdictKind.INSIDE || pickupHint != null || dropoffHint != null)) {
            val refPt = located.fixes.firstOrNull { !it.rejectOnly }?.let { it.lat to it.lng }
                ?: pickupHint?.let { it.lat to it.lng }
            if (refPt != null) {
                val minBairroDistM = located.bairroCenters.minOf { (bLat, bLng) ->
                    haversineKm(refPt.first, refPt.second, bLat, bLng) * 1000.0
                }
                if (minBairroDistM > LocationRules.BAIRRO_FAR_M) {
                    remoteLog?.invoke(
                        "[SOMBRA-BAIRRO] \"${parts.raw.take(48)}\" aprovado por GPS/distância mas bairro \"${parts.bairroRaw}\" fica a ${minBairroDistM.toInt()} m"
                    )
                }
            }
        }
        return AddressOutcome(verdict, located.fixes)
    }

    /** Regra do dono "Av. Brasil so lado impar" (lado Mare recusa). null = nao se aplica. */
    private fun avBrasilVerdict(address: String, config: FilterConfig): AreaVerdict? {
        if (!config.avBrasilOddSideOnly) return null
        val normAddr = TextNormalizer.normalize(address)
        if (!isAvBrasilAddress(normAddr)) return null
        val violation = evaluateAvBrasilSide(address, normAddr) ?: return null
        return AreaVerdict(AreaVerdictKind.OUTSIDE, violation, explicitBlocked = true)
    }

    /**
     * Prova de distancia do DESTINO: o ponto do embarque ja achado no mapa (numero, vizinho ou rua curta) + os km
     * da corrida mostrados no card (embarque -> destino). Sem ponto do embarque, usa o GPS do motorista quando o
     * embarque esta bem perto dele (fora de corrida). Folga maior que 450 m nao serve de prova.
     */
    private fun buildDropoffHint(
        pickup: AddressOutcome?,
        driverFix: DriverFix?,
        offer: ParsedRideOffer,
        inActiveRide: Boolean,
        allowedZones: List<MapZone> = emptyList()
    ): DropoffHint? {
        val rideKm = offer.dropoffDistanceKm?.takeIf { it > 0.0 } ?: return null
        val fixes = pickup?.fixes.orEmpty().filter { !it.rejectOnly }
        val anchor: Pair<Pair<Double, Double>, Double>? =
            fixes.firstOrNull { it.precision == FixPrecision.NUMBER }?.let { (it.lat to it.lng) to 30.0 }
                ?: fixes.firstOrNull { it.precision == FixPrecision.POI }?.let { (it.lat to it.lng) to LocationRules.POI_MIN_DEPTH_M }
                ?: fixes.filter { it.precision == FixPrecision.NEIGHBOR }.minByOrNull { it.marginM }
                    ?.let { (it.lat to it.lng) to it.marginM }
                ?: fixes.firstOrNull { it.precision == FixPrecision.STREET && it.extent != null }
                    ?.let { f -> (f.lat to f.lng) to halfDiagonalM(f.extent!!) }
        if (anchor != null) return DropoffHint.from(anchor.first, anchor.second, rideKm, allowWideUpperBoundOnly = true)
        if (!inActiveRide && driverFix != null &&
            driverFix.ageMs <= LocationRules.DRIVER_MAX_AGE_MS &&
            driverFix.accuracyMeters <= LocationRules.DRIVER_MAX_ACCURACY_M
        ) {
            val pickupKm = offer.pickupDistanceKm
            if (pickupKm != null && pickupKm > 0.0) {
                val motionSlackM = (driverFix.ageMs.coerceAtLeast(0L) / 1000.0) * 18.0
                val margin = pickupKm * 1000.0 * 1.05 + driverFix.accuracyMeters + motionSlackM
                DropoffHint.from(driverFix.lat to driverFix.lng, margin, rideKm, allowWideUpperBoundOnly = true)?.let { return it }
            }
        }
        // Fallback puramente geometrico (B.4): se o embarque aprovou por rua interna (sem coordenada) e sem GPS utilizavel,
        // o embarque esta garantidamente dentro da zona aprovada -> circunferencia envolvente ancora o veto fisico superior.
        val zone = pickup?.verdict?.zoneId?.let { zid -> allowedZones.firstOrNull { it.id == zid } } ?: return null
        val zoneAnchor = zoneBoundingCircle(zone) ?: return null
        return DropoffHint.from(zoneAnchor.first, zoneAnchor.second, rideKm, allowWideUpperBoundOnly = true)
    }

    private fun zoneBoundingCircle(zone: MapZone): Pair<Pair<Double, Double>, Double>? = when (zone.shape) {
        ZoneShape.CIRCLE -> {
            if (zone.centerLat == 0.0 && zone.centerLng == 0.0) null
            else (zone.centerLat to zone.centerLng) to zone.radiusMeters.coerceAtLeast(0.0)
        }
        ZoneShape.POLYGON -> {
            if (zone.points.size < 3) null
            else {
                val cLat = (zone.points.minOf { it.first } + zone.points.maxOf { it.first }) / 2.0
                val cLng = (zone.points.minOf { it.second } + zone.points.maxOf { it.second }) / 2.0
                val radiusM = zone.points.maxOf { haversineKm(cLat, cLng, it.first, it.second) * 1000.0 }
                (cLat to cLng) to radiusM
            }
        }
    }

    private fun halfDiagonalM(b: GeoBox): Double {
        val h = (b.north - b.south) * 111_320.0
        val w = (b.east - b.west) * 111_320.0 * cos(Math.toRadians((b.north + b.south) / 2.0))
        return sqrt(h * h + w * w) / 2.0
    }

    /**
     * Cidade para endereco SEM cidade no card: a da zona mais perto do motorista (ou do GPS). Antes o app
     * completava com "Rio de Janeiro" e endereco de Duque de Caxias era buscado no Rio (outra IA, 20/11/2026).
     */
    private suspend fun resolveDefaultCity(allowedZones: List<MapZone>, driverPoint: Pair<Double, Double>?): String? =
        suspendRunCatching {
            MunicipalityResolver.resolveDefaultCity(allowedZones, driverPoint) { lat, lng -> reverseCity(lat, lng) }
        }.logFailure("motor:cidade", "Descobrir a cidade pela zona mais perto").getOrNull()

    /** Municipio de um ponto pelo mapa do celular (cache por ~1 km; no maximo 1,2 s). */
    private suspend fun reverseCity(lat: Double, lng: Double): String? {
        val ctx = context ?: return null
        if (!Geocoder.isPresent()) return null
        val key = String.format(Locale.US, "%.2f,%.2f", lat, lng)
        val now = System.currentTimeMillis()
        reverseCityCache.get(key)?.let { entry ->
            if (entry.city.isNotEmpty() || now - entry.cachedAtMs < NEGATIVE_GEO_CACHE_TTL_MS) {
                return entry.city.ifBlank { null }
            }
        }
        val found: List<Address> = withTimeoutOrNull(REVERSE_CITY_TIMEOUT_MS) {
            val geocoder = Geocoder(ctx, PT_BR)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine<List<Address>?> { cont ->
                    try {
                        geocoder.getFromLocation(lat, lng, 1, object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (cont.isActive) cont.resume(addresses)
                            }

                            override fun onError(errorMessage: String?) {
                                // A mensagem do Geocoder pode trazer o ponto: fica so o aviso
                                AppLog.throttled("geocoder:reverso:erro", "⚠ Mapa do celular não achou a cidade de um ponto", everyMs = 10 * 60_000L)
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    } catch (e: Exception) {
                        AppLog.failure("geocoder:reverso", "Mapa do celular (cidade de um ponto)", e, everyMs = 10 * 60_000L)
                        if (cont.isActive) cont.resume(null)
                    }
                }
            } else {
                withContext(Dispatchers.IO) {
                    try {
                        @Suppress("DEPRECATION")
                        geocoder.getFromLocation(lat, lng, 1).orEmpty()
                    } catch (e: Exception) {
                        AppLog.failure("geocoder:reverso", "Mapa do celular (cidade de um ponto)", e, everyMs = 10 * 60_000L)
                        null
                    }
                }
            }
        } ?: return null // sem resposta: nao guarda (tenta de novo depois)
        val city = found.firstOrNull()?.let { a -> a.subAdminArea ?: a.locality }?.trim().orEmpty()
        reverseCityCache.put(key, TimedCityCache(System.currentTimeMillis(), city))
        return city.ifBlank { null }
    }

    /** Validacao/testes: o veredito de UM endereco, como embarque e sem GPS (mesmo caminho da corrida real). */
    internal suspend fun verdictFor(address: String, config: FilterConfig): AreaVerdict {
        val (allowed, blocked) = zonesFor(config)
        return checkAddressDetailed(
            address, config, allowed, blocked, null, null, null,
            resolveDefaultCity(allowed, null), allowRemote = true
        ).verdict
    }

    // Cidade(s) de cada zona pelo mapa offline da Regiao Metropolitana (em cache pela geometria da zona)
    private val zoneCityCache = HashMap<String, Set<String>>()

    private fun zoneCities(z: MapZone): Set<String> = synchronized(zoneCityCache) {
        zoneCityCache.getOrPut(GeoMath.zoneGeometryHash(z)) {
            val pts = buildList {
                MunicipalityResolver.zoneCenter(z)?.let { add(it) }
                if (z.shape == ZoneShape.POLYGON) {
                    addAll(z.points)
                } else if (z.centerLat != 0.0 || z.centerLng != 0.0) {
                    val dLat = z.radiusMeters / 111_320.0
                    val dLng = z.radiusMeters / (111_320.0 * cos(Math.toRadians(z.centerLat)))
                    add(z.centerLat + dLat to z.centerLng)
                    add(z.centerLat - dLat to z.centerLng)
                    add(z.centerLat to z.centerLng + dLng)
                    add(z.centerLat to z.centerLng - dLng)
                }
            }
            pts.mapNotNull { MunicipalityResolver.rjMetroCityAt(it.first, it.second) }.toSet()
        }
    }

    /** O card diz a cidade e ela nao e a da zona? Entao a rua de mesmo nome e OUTRA rua: nao aprova pelo nome. */
    private fun cardCityFitsZone(parts: AddressParts, z: MapZone): Boolean {
        val city = parts.city ?: return true
        val cities = zoneCities(z)
        if (cities.isEmpty()) return true
        return cities.any { AddressParser.bairroCompatible(city, it) == true }
    }

    private fun keysFor(cacheKey: String, names: List<String>): List<Pair<StreetKey, String>> {
        return synchronized(streetKeyCache) {
            streetKeyCache.getOrPut(cacheKey) {
                names.mapNotNull { n -> AddressParser.streetKeyOf(n)?.let { it to n } }
            }
        }
    }

    // Blocos de zonas verdes encostadas (indices das zonas), em cache pelo desenho das zonas
    private val zoneBlocksCache = HashMap<String, List<List<Int>>>()

    private fun zoneBlocksFor(zones: List<MapZone>): List<List<MapZone>> {
        if (zones.isEmpty()) return emptyList()
        val key = zones.joinToString(";") { "${it.id}:${it.mode.name}:${GeoMath.zoneGeometryHash(it)}" }
        val groups = synchronized(zoneBlocksCache) {
            zoneBlocksCache.getOrPut(key) {
                if (zoneBlocksCache.size > 32) zoneBlocksCache.clear()
                GeoMath.zoneBlockIndices(zones)
            }
        }
        return groups.map { idx -> idx.map { zones[it] } }
    }

    /**
     * O que as listas de ruas dizem da rua do card, BLOCO a BLOCO (zonas verdes encostadas contam como uma area so).
     * Quem decide qual bloco vale e o StreetScope, depois de o mapa achar (ou nao) o endereco (item 0, dono, 05/12/2026).
     */
    private fun streetLookup(parts: AddressParts, config: FilterConfig, allowedZones: List<MapZone>): StreetLookup {
        val key = parts.street ?: return StreetLookup.NO_STREET

        // Indices validos (geometria da zona nao mudou desde a varredura)
        val validIndex = HashMap<Long, ZoneStreetIndex>()
        for (z in allowedZones) {
            val idx = config.streetIndex[z.id] ?: continue
            if (idx.complete && idx.geometryHash == GeoMath.indexKeyFor(z, config.mapZones)) {
                validIndex[z.id] = idx
            }
        }

        val blocks = zoneBlocksFor(allowedZones).map { zones ->
            var internal: Pair<MapZone, String>? = null
            var strictTouch: Pair<MapZone, String>? = null   // mesmo nome, divisa pelo indice
            var weakTouch: Pair<MapZone, String>? = null     // mesmo nome com outro tipo, ou lista sem indice
            var similar: Pair<MapZone, String>? = null       // so nome parecido (erro de leitura, nome cortado)
            var isWideRoad = false
            val prefixMatches = LinkedHashMap<String, Pair<MapZone, String>>()
            val truncatedPrefixCore = if (parts.streetTruncated || (parts.poi != null && !parts.hasNumber && parts.bairro == null && key.core.length >= 8)) {
                key.core
            } else null

            for (z in zones) {
                // O card diz OUTRA cidade? Entao a rua de mesmo nome e outra rua ("Av. Brasil, Cordovil, Rio de Janeiro"
                // nao e a Avenida Brasil de Caxias; aceite errado achado na validacao de 20/11/2026)
                if (!cardCityFitsZone(parts, z)) continue
                val idx = validIndex[z.id]
                // Via larga (motorway/trunk dos tiles): nunca interna nem confiavel
                if (idx != null && idx.wideStreets.isNotEmpty()) {
                    val wideHit = keysFor("w:${z.id}:${idx.builtAtMs}", idx.wideStreets)
                        .firstOrNull { AddressParser.strictMatch(it.first, key) || AddressParser.sameCoreAnyType(it.first, key) }
                    if (wideHit != null) isWideRoad = true
                }
                // a) Rua INTERNA da zona
                if (idx != null) {
                    val hit = keysFor("i:${z.id}:${idx.builtAtMs}", idx.internalStreets)
                        .firstOrNull { AddressParser.strictMatch(it.first, key) }
                    if (hit != null) {
                        if (internal == null) internal = z to hit.second
                        continue
                    }
                }
                // b) Rua que encosta na zona (inclui as de divisa). Sem indice valido, a lista manual nao diz se a
                //    rua e interna: conta so como "toca" e nunca desfaz a rua interna de outra zona do bloco.
                val names = idx?.touchingStreets ?: z.streetNames
                val cacheKey = if (idx != null) "x:${z.id}:${idx.builtAtMs}" else "z:${z.id}:${z.streetNames.hashCode()}"
                val keys = keysFor(cacheKey, names)
                val strict = keys.firstOrNull { AddressParser.strictMatch(it.first, key) }
                if (strict != null) {
                    if (idx != null) {
                        if (strictTouch == null) strictTouch = z to strict.second
                    } else if (weakTouch == null) {
                        weakTouch = z to strict.second
                    }
                    continue
                }
                // Mesmo nome com TIPO diferente ("Avenida Raul Soares" na 99 x "Rua Raul Soares" na lista): e a
                // mesma rua (dono, 20/11/2026), mas conta so como rua que encosta. Nunca aprova so pelo nome.
                val sameCore = keys.firstOrNull { AddressParser.sameCoreAnyType(it.first, key) }
                if (sameCore != null) {
                    if (weakTouch == null) weakTouch = z to sameCore.second
                    continue
                }
                if (similar == null) {
                    val loose = keys.firstOrNull { AddressParser.looseMatch(it.first, key) }
                    if (loose != null) similar = z to loose.second
                }
                // B.5: rua cortada no fim do card ("Avenida Teixeira de Ca..." -> prefixo unico em touchingStreets)
                if (truncatedPrefixCore != null && truncatedPrefixCore.length >= 6) {
                    for ((candKey, candName) in keys) {
                        val typeOk = key.type == null || candKey.type == null || key.type == candKey.type
                        if (typeOk && candKey.core.length > truncatedPrefixCore.length && candKey.core.startsWith(truncatedPrefixCore)) {
                            prefixMatches.putIfAbsent(candKey.core, z to candName)
                        }
                    }
                }
            }
            // Prefixo unico de rua cortada conta no maximo como divisa (similar -> TOUCHES, sameName = false)
            if (similar == null && internal == null && strictTouch == null && weakTouch == null && prefixMatches.size == 1) {
                similar = prefixMatches.values.first()
            }
            val listsComplete = zones.all { validIndex.containsKey(it.id) || it.streetNames.isNotEmpty() }
            val internalHit = internal
            val touchHit = strictTouch ?: weakTouch ?: similar
            val sameName = internal != null || strictTouch != null || weakTouch != null
            when {
                // Via larga nunca aprova como interna; interna numa zona e divisa noutra do mesmo bloco = divisa
                internalHit != null && strictTouch == null && !isWideRoad ->
                    BlockStreet(zones, StreetKnowledge.INTERNAL, internalHit.first, internalHit.second, listsComplete, isWideRoad = false)
                internalHit != null && isWideRoad ->
                    BlockStreet(zones, StreetKnowledge.TOUCHES, internalHit.first, internalHit.second, listsComplete, sameName = true, isWideRoad = true)
                touchHit != null ->
                    BlockStreet(zones, StreetKnowledge.TOUCHES, touchHit.first, touchHit.second, listsComplete, sameName, isWideRoad = isWideRoad)
                else -> BlockStreet(zones, null, listsComplete = listsComplete, isWideRoad = isWideRoad)
            }
        }

        // c) Ruas que voce marcou como confiaveis pelo historico (mesma conferencia de cidade)
        val trustedName = if (allowedZones.isNotEmpty() && allowedZones.none { cardCityFitsZone(parts, it) }) {
            null
        } else {
            keysFor("t:${config.trustedStreets.hashCode()}", config.trustedStreets)
                .firstOrNull { AddressParser.strictMatch(it.first, key) }?.second
        }
        // d) Lista manual de ruas permitidas
        val keywordName = keysFor("g:${config.allowedKeywords.hashCode()}", config.allowedKeywords)
            .firstOrNull { AddressParser.looseMatch(it.first, key) }?.second

        // e) Nenhuma lista citou a rua: so e "fora" se TODAS as zonas tem lista confiavel
        //    B.5: rua cortada por reticencia nunca vira NOT_IN_ZONE (vira UNKNOWN -> incerto em vez de recusa errada)
        val everyZoneHasList = if (allowedZones.isEmpty()) {
            config.allowedKeywords.isNotEmpty()
        } else {
            allowedZones.all { validIndex.containsKey(it.id) || it.streetNames.isNotEmpty() }
        }
        return StreetLookup(
            blocks = blocks,
            trustedName = trustedName,
            keywordName = keywordName,
            noneKnowledge = if (everyZoneHasList && !parts.streetTruncated) StreetKnowledge.NOT_IN_ZONE else StreetKnowledge.UNKNOWN
        )
    }

    private data class LocateResult(
        val fixes: List<GeoFix>,
        val homonymSuspected: Boolean,
        /** Centro(s) do bairro do card achados no mapa: prova "bairro vizinho" (so serve para RECUSAR). */
        val bairroCenters: List<Pair<Double, Double>> = emptyList(),
        /** B.4: true quando pelo menos um candidato foi descartado por exceder a distancia fisica do card. */
        val distanceVetoed: Boolean = false
    )

    /**
     * Consulta o Geocoder em PARALELO (rua+numero e rua sem numero, ou POI/bairro; cada uma com e sem
     * caixa de busca), com orcamento total de ~2,5 s, e valida cada candidato contra o card.
     * A busca SEM caixa mostra onde a rua realmente fica (ex.: a "Rua Sao Jorge" do card e a de
     * Campo Grande, nao a da sua zona). Um resultado longe nunca aprova: ele cai fora da area.
     */
    private suspend fun locate(
        parts: AddressParts,
        allowedZones: List<MapZone>,
        blockedZones: List<MapZone>,
        defaultCity: String? = null,
        isWideRoad: Boolean = false
    ): LocateResult {
        val zones = allowedZones + blockedZones
        val ctx = context ?: return LocateResult(emptyList(), false)
        if (!Geocoder.isPresent()) return LocateResult(emptyList(), false)

        val restrictToRj = GeoMath.isRioDeJaneiroArea(zones)
        val queries = buildList {
            if (parts.hasStreet) {
                parts.canonicalQuery(withNumber = true, restrictToRj = restrictToRj, defaultCity = defaultCity)?.let { add(it) }
                if (parts.hasNumber) {
                    parts.canonicalQuery(withNumber = false, restrictToRj = restrictToRj, defaultCity = defaultCity)?.let { add(it) }
                }
            } else {
                add(parts.placeQuery(restrictToRj = restrictToRj, defaultCity = defaultCity))
            }
        }.distinct()
        if (queries.isEmpty()) return LocateResult(emptyList(), false)

        val bounds = computeZoneBoundingBox(zones)
        // Bairro do card sozinho (resultado vai pro cache: os bairros se repetem o turno inteiro)
        // Cidade do card ou a da zona/GPS (antes chutava "Rio de Janeiro": o "Centro" de Caxias virava o do Rio)
        val bairroCity = parts.cityRaw ?: defaultCity
        val bairroQuery = if (parts.hasStreet && parts.bairroRaw != null) {
            listOfNotNull(parts.bairroRaw, bairroCity, if (restrictToRj) "RJ" else "Brasil").joinToString(", ")
        } else {
            null
        }
        var bairroCandidates: List<GeoCandidate> = emptyList()
        val candidateLists = coroutineScope {
            val bairroDeferred = bairroQuery?.let { bq -> async { runCachedGeocode(ctx, bq, null) } }
            val lists = queries.flatMap { q ->
                listOfNotNull(
                    async { runCachedGeocode(ctx, q, bounds) },
                    if (bounds != null) async { runCachedGeocode(ctx, q, null) } else null
                )
            }.awaitAll()
            bairroCandidates = bairroDeferred?.await().orEmpty()
            lists
        }

        fun depthToAllowed(lat: Double, lng: Double): Double =
            GeoMath.outerBlockDepthMeters(lat, lng, allowedZones)

        val fixes = mutableListOf<GeoFix>()
        var streetInOtherBairroFar = false
        fun ingestCandidates(list: List<GeoCandidate>) {
            for (c in list) {
                if (allowedZones.isNotEmpty() &&
                    GeoCandidateRules.isSameStreetInOtherBairro(c, parts, restrictToRj = restrictToRj) &&
                    depthToAllowed(c.lat, c.lng) < LocationRules.STREET_CONTRADICTION_M
                ) {
                    streetInOtherBairroFar = true
                }
                val precision = GeoCandidateRules.classify(c, parts, restrictToRj = restrictToRj, isWideRoad = isWideRoad) ?: continue
                val margin = if (precision == FixPrecision.NEIGHBOR) {
                    if (parts.numberRangeSpan > 0) {
                        GeoCandidateRules.rangeMarginM(parts, c.subThoroughfare ?: c.featureName) ?: continue
                    } else {
                        parts.number?.let { GeoCandidateRules.neighborMarginM(it, c.subThoroughfare, requireSameParity = isWideRoad) } ?: continue
                    }
                } else {
                    0.0
                }
                if (fixes.none { it.precision == precision && haversineKm(it.lat, it.lng, c.lat, c.lng) < 0.01 }) {
                    fixes.add(GeoFix(c.lat, c.lng, precision, marginM = margin))
                }
            }
        }
        for (list in candidateLists) ingestCandidates(list)

        // Quando o OCR cortou 1-2 letras do bairro ("Ramo", "Ram"), o Geocoder pode devolver vazio na query com bairro.
        // Faz 1 busca reserva sem o bairro na string e valida contra o `parts` original (exigindo bairroCompatible).
        if (fixes.isEmpty() && parts.hasStreet && parts.bairroRaw != null) {
            val noBairroQuery = parts.copy(bairroRaw = null, bairro = null)
                .canonicalQuery(withNumber = parts.hasNumber, restrictToRj = restrictToRj, defaultCity = defaultCity)
            if (noBairroQuery != null && noBairroQuery !in queries) {
                ingestCandidates(runCachedGeocode(ctx, noBairroQuery, bounds))
            }
        }
        // O bairro do card fica longe da area? Entao a "rua interna" de mesmo nome e outra rua (homonimo).
        var bairroHits = bairroCandidates.filter { GeoCandidateRules.isBairroResult(it, parts, restrictToRj = restrictToRj) }
        // Se o card nao trouxe cidade e a busca com a cidade padrao (ex.: "Penha, Duque de Caxias, RJ") nao achou o bairro,
        // tenta so com o estado ("Penha, RJ") para pegar homonimo cruzado entre cidades vizinhas (Rio x Caxias).
        if (bairroHits.isEmpty() && parts.hasStreet && parts.bairroRaw != null && parts.cityRaw == null && bairroCity != null) {
            val fallbackBairroQuery = listOf(parts.bairroRaw, if (restrictToRj) "RJ" else "Brasil").joinToString(", ")
            bairroHits = runCachedGeocode(ctx, fallbackBairroQuery, null)
                .filter { GeoCandidateRules.isBairroResult(it, parts, restrictToRj = restrictToRj) }
        }
        val bairroFar = allowedZones.isNotEmpty() && bairroHits.isNotEmpty() &&
            bairroHits.all { depthToAllowed(it.lat, it.lng) < -LocationRules.BAIRRO_FAR_M }

        return LocateResult(
            GeoCandidateRules.applyConsistency(fixes, parts),
            homonymSuspected = streetInOtherBairroFar || bairroFar,
            bairroCenters = bairroHits.map { it.lat to it.lng }
        )
    }

    /**
     * Mapa da AWS como reserva: so quando a rua NAO esta na lista da zona (ou e "Avenida x Rua") e o mapa do
     * celular nao achou o numero. O resultado passa pela conferencia de nome e bairro do card.
     */
    private suspend fun withRemoteFallback(
        parts: AddressParts,
        street: StreetEvidence,
        located: LocateResult,
        allowedZones: List<MapZone>,
        pickupHint: PickupHint?,
        dropoffHint: DropoffHint?,
        defaultCity: String?
    ): LocateResult {
        // Se nao ha rua nem POI explicito, mas o texto unico caiu em "bairro" e o mapa local nao achou nada
        // (ex.: estabelecimento sem virgula como "Taxi Carioca Shopping..."), promove para busca de POI na AWS!
        val promoteUnresolvedBairroToPoi = !parts.hasStreet && parts.poi.isNullOrBlank() &&
            !parts.bairroRaw.isNullOrBlank() &&
            (located.fixes.isEmpty() || parts.bairroRaw.trim().split(Regex("""\s+""")).size >= 3)
        val effParts = if (promoteUnresolvedBairroToPoi) {
            parts.copy(poi = parts.bairroRaw, bairroRaw = null, bairro = null)
        } else {
            parts
        }
        val isPoiOnly = !effParts.hasStreet && !effParts.poi.isNullOrBlank()
        val remote = (if (isPoiOnly) (remotePoiGeocoder ?: remoteGeocoder) else remoteGeocoder) ?: return located
        if (allowedZones.isEmpty() || (!effParts.hasStreet && !isPoiOnly)) return located
        // Zona ainda sem lista de ruas (UNKNOWN) tambem pode consultar (antes ficava sem nada enquanto indexava)
        if (!isPoiOnly &&
            street.knowledge != StreetKnowledge.NOT_IN_ZONE && street.knowledge != StreetKnowledge.TOUCHES &&
            street.knowledge != StreetKnowledge.UNKNOWN
        ) return located
        // Via larga com numero consulta o servidor mesmo quando o Google ja achou o numero (precisamos da porta exata do IBGE)
        val alreadyHasGoodNumber = if (street.isWideRoad) {
            located.fixes.any { it.precision == FixPrecision.NUMBER && it.fromCnefe && !it.rejectOnly }
        } else {
            located.fixes.any { it.precision == FixPrecision.NUMBER && !it.rejectOnly }
        }
        if (alreadyHasGoodNumber) return located
        // O mapa do celular ja achou a rua longe da zona: nao ha o que conferir (salvo via larga buscando porta IBGE)
        val farAway = !street.isWideRoad && located.fixes.isNotEmpty() && located.fixes.all {
            (GeoMath.bestZoneDepth(it.lat, it.lng, allowedZones)?.second ?: Double.NEGATIVE_INFINITY) <=
                LocationRules.STREET_FAR_OUTSIDE_M
        }
        if (farAway) return located

        val restrictToRj = GeoMath.isRioDeJaneiroArea(allowedZones)
        var query = if (isPoiOnly) {
            effParts.placeQuery(restrictToRj = restrictToRj, defaultCity = defaultCity).takeIf { it.isNotBlank() }
        } else {
            effParts.canonicalQuery(withNumber = true, restrictToRj = restrictToRj, defaultCity = defaultCity)
        } ?: return located
        val near = pickupHint?.let { it.lat to it.lng }
            ?: dropoffHint?.let { it.pickupLat to it.pickupLng }
            ?: computeZoneBoundingBox(allowedZones)?.let { (it.minLat + it.maxLat) / 2.0 to (it.minLng + it.maxLng) / 2.0 }
            ?: return located
        var hits = remoteHits(remote, query, near.first, near.second, isPoi = isPoiOnly) ?: return located
        // Se a busca na AWS com bairro possivelmente cortado pelo OCR ("Ramo"/"Ram"/"Olar" ou reticencias) veio vazia,
        // tenta 1x sem o bairro na string mantendo a validacao completa contra `effParts` original (com bairroCompatible).
        val bairroMaybeClipped = effParts.bairroRaw != null && (
            effParts.bairroTruncated ||
                (effParts.bairroRaw.trim().length in 3..5 && !effParts.bairroRaw.trim().contains(' '))
            )
        if (hits.isEmpty() && !isPoiOnly && effParts.hasStreet && bairroMaybeClipped) {
            val noBairroQuery = effParts.copy(bairroRaw = null, bairro = null)
                .canonicalQuery(withNumber = true, restrictToRj = restrictToRj, defaultCity = defaultCity)
            if (noBairroQuery != null && noBairroQuery != query) {
                val retryHits = remoteHits(remote, noBairroQuery, near.first, near.second, isPoi = false)
                if (!retryHits.isNullOrEmpty()) {
                    query = noBairroQuery
                    hits = retryHits
                }
            }
        }

        // Centro do bairro do card (prova "bairro vizinho", so para recusar): do mapa do celular ou do resolvedor
        val centers = located.bairroCenters.ifEmpty {
            val b = effParts.bairroRaw
            if (b == null) {
                emptyList()
            } else {
                suspendRunCatching { bairroCenterResolver?.invoke(b, effParts.cityRaw ?: defaultCity) }
                    .logFailure("motor:bairro", "Achar o centro do bairro").getOrNull().orEmpty()
            }
        }
        // Regra escolhida pelo dono (20/11/2026, "recusar e aceitar com prova"): mesmo bairro = vale; bairro diferente
        // so aceita com prova de distancia (GPS no embarque / km da corrida no destino) e um unico candidato coerente;
        // bairro vizinho (ate 2,5 km) sem prova serve SOMENTE para recusar.
        val extra = mutableListOf<GeoFix>()
        val mainBatch = GeoCandidateRules.classifyRemoteBatch(
            hits, effParts, restrictToRj, pickupHint, dropoffHint, centers,
            localRefFixes = located.fixes, isWideRoad = street.isWideRoad
        )
        extra += mainBatch
        var anyRemoteDistanceVeto = mainBatch.isEmpty() && GeoCandidateRules.anyMatchedDistanceVeto(
            hits, effParts, restrictToRj, pickupHint, dropoffHint, isPoi = isPoiOnly, isWideRoad = street.isWideRoad
        )

        // Fallback automatico por POI (/v2/search-text):
        // (a) Rua sem numero + POI (ex.: "Estação de BRT Ibiapina, Rua Ibiapina") -> busca POI + rua.
        // (b) Rua falhou/veio cortada no card (extra vazio, ex.: "Grau Técnico Bonsucesso, Avenida Guilher..",
        //     "21° DP, Av. dos Democráticos, 1322 - Higienópolis") -> busca limpa SO pelo POI na query,
        //     mantendo `effParts` intacto para cruzamento de rua na validacao!
        // (c) Lugar sem tipo de via seguido de numero que falhou como rua (ex.: "Vila Olímpica..., 526-596 - Ramos").
        val barePlaceAsPoi = !isPoiOnly && extra.isEmpty() && effParts.poi.isNullOrBlank() &&
            effParts.street?.type == null && !effParts.streetRaw.isNullOrBlank() && effParts.streetRaw.length >= 6
        if (!isPoiOnly && ((!effParts.poi.isNullOrBlank() &&
                ((!effParts.hasNumber && extra.none { it.precision == FixPrecision.NUMBER && !it.rejectOnly }) || extra.isEmpty())) ||
                barePlaceAsPoi)
        ) {
            val poiRemote = remotePoiGeocoder ?: remoteGeocoder
            val useCleanPoiOnly = extra.isEmpty()
            val poiValidationParts = if (barePlaceAsPoi) {
                effParts.copy(poi = effParts.streetRaw, street = null, streetRaw = null, number = null)
            } else {
                effParts
            }
            val poiQuery = when {
                barePlaceAsPoi -> poiValidationParts.placeQuery(restrictToRj = restrictToRj, defaultCity = defaultCity)
                useCleanPoiOnly -> {
                    val cleanedPoi = AddressParser.cleanPoiForSearch(effParts.poi!!)
                    if (cleanedPoi.length >= 6) {
                        effParts.copy(street = null, streetRaw = null, number = null)
                            .placeQuery(restrictToRj = restrictToRj, defaultCity = defaultCity)
                    } else null
                }
                else -> effParts.poiWithStreetQuery(restrictToRj = restrictToRj, defaultCity = defaultCity)
            }
            if (poiRemote != null && !poiQuery.isNullOrBlank()) {
                val poiHits = remoteHits(poiRemote, poiQuery, near.first, near.second, isPoi = true).orEmpty()
                val poiExtra = GeoCandidateRules.classifyRemotePoiBatch(
                    poiHits, poiValidationParts, restrictToRj, pickupHint, dropoffHint, centers
                )
                if (poiExtra.isEmpty() && GeoCandidateRules.anyMatchedDistanceVeto(
                    poiHits, poiValidationParts, restrictToRj, pickupHint, dropoffHint, isPoi = true
                )) {
                    anyRemoteDistanceVeto = true
                }
                val poiFound = if (poiHits.isEmpty()) "nada" else poiHits.take(2).joinToString(" | ") { h ->
                    "${h.title ?: h.placeType} (${h.district ?: "?"}) " +
                        String.format(java.util.Locale.US, "%.5f,%.5f", h.lat, h.lng)
                }
                if (poiExtra.isNotEmpty()) {
                    val tagReason = if (useCleanPoiOnly) "local/POI (rua truncada/nao achada)" else "local/POI em rua sem nº confere"
                    logRemoteThrottled("[MAPA-AWS-POI] \"$poiQuery\" → $poiFound ⇒ $tagReason")
                    extra += poiExtra
                } else {
                    logRemoteThrottled("[MAPA-AWS-POI] \"$poiQuery\" → $poiFound ⇒ descartado (outro local ou bairro)")
                }
            }
        }

        val found = if (hits.isEmpty()) "nada" else hits.take(2).joinToString(" | ") { h ->
            val label = if (isPoiOnly) (h.title ?: h.street ?: h.placeType) else (h.street ?: h.placeType)
            "$label ${h.number.orEmpty()} (${h.district ?: "?"}) " +
                String.format(java.util.Locale.US, "%.5f,%.5f", h.lat, h.lng)
        }
        val best = extra.minByOrNull { it.precision.ordinal }
        val verdict = when (best?.precision) {
            null -> if (anyRemoteDistanceVeto) "vetado (longe da distância do card)" else if (isPoiOnly) "descartado (outro local ou bairro)" else "descartado (outra rua ou bairro)"
            FixPrecision.NUMBER -> if (best.fromCnefe) "porta exata do IBGE confere" else "número confere"
            FixPrecision.POI -> "local/POI confere"
            FixPrecision.NEIGHBOR -> "número vizinho confere (folga ${best.marginM.toInt()} m)"
            FixPrecision.STREET -> best.extent?.let { b ->
                val h = (b.north - b.south) * 111_320.0
                val w = (b.east - b.west) * 111_320.0 * kotlin.math.cos(Math.toRadians(b.south))
                "só a rua confere (ocupa ${w.toInt()} x ${h.toInt()} m)"
            } ?: "só a rua confere"
            else -> "local aproximado"
        } + if (best?.rejectOnly == true) " — bairro diverge: só para recusar" else ""
        val logTag = if (isPoiOnly) "[MAPA-AWS-POI]" else "[MAPA-AWS]"
        logRemoteThrottled("$logTag \"$query\" → $found ⇒ $verdict")
        if (extra.isEmpty()) return if (anyRemoteDistanceVeto) located.copy(distanceVetoed = true) else located

        val merged = mutableListOf<GeoFix>()
        for (f in extra + located.fixes) {
            if (merged.none { it.precision == f.precision && it.fromCnefe == f.fromCnefe && haversineKm(it.lat, it.lng, f.lat, f.lng) < 0.01 }) merged.add(f)
        }
        return located.copy(fixes = GeoCandidateRules.applyConsistency(merged, effParts), distanceVetoed = located.distanceVetoed || anyRemoteDistanceVeto)
    }

    private suspend fun remoteHits(
        remote: suspend (String, Double, Double) -> List<RemoteGeoHit>?,
        query: String,
        lat: Double,
        lng: Double,
        isPoi: Boolean = false
    ): List<RemoteGeoHit>? {
        val key = (if (isPoi) "poi:" else "addr:") + AddressParser.normalizeLoose(query)
        val now = System.currentTimeMillis()
        synchronized(remoteCache) {
            remoteCache[key]?.takeIf { now - it.first < REMOTE_CACHE_MS }?.let { return it.second }
        }
        val res = suspendRunCatching { remote(query, lat, lng) }
            .logFailure("motor:remoto", "Busca de endereço no servidor").getOrNull() ?: return null
        synchronized(remoteCache) { remoteCache[key] = now to res }
        return res
    }

    private fun zonesFor(config: FilterConfig): Pair<List<MapZone>, List<MapZone>> {
        val allowed = config.mapZones.filter { it.mode == ZoneMode.ALLOWED }.ifEmpty {
            if (config.polygonPoints.size >= 3) {
                listOf(MapZone(1L, "Zona 1", ZoneMode.ALLOWED, ZoneShape.POLYGON, config.polygonPoints))
            } else {
                emptyList()
            }
        }
        return allowed to config.mapZones.filter { it.mode == ZoneMode.BLOCKED }
    }

    /**
     * Coordenada de um endereco do card (rua+numero, rua ou ponto de referencia), validada contra o texto.
     * Usa o mesmo cache do avaliador: o destino da corrida atual normalmente ja foi consultado.
     */
    /**
     * Ponto de um endereco para os Favoritos (pino no mapa): primeiro o NUMERO exato na base do IBGE/AWS
     * (pelo servidor), depois o mapa do celular. Nunca chuta um ponto padrao: null = sem pino.
     */
    suspend fun favoritePointOf(address: String, config: FilterConfig): Pair<Double, Double>? {
        val clean = FavoriteAddress.clean(address)
        if (FavoriteAddress.isPlaceholder(clean)) return null
        val (allowed, _) = zonesFor(config)
        val parts = AddressParser.parse(clean)
        val remote = remoteGeocoder
        if (remote != null && parts.hasStreet && parts.hasNumber) {
            val restrictToRj = allowed.isEmpty() || GeoMath.isRioDeJaneiroArea(allowed)
            val defaultCity = resolveDefaultCity(allowed, null)
            val query = parts.canonicalQuery(withNumber = true, restrictToRj = restrictToRj, defaultCity = defaultCity)
            val near = computeZoneBoundingBox(allowed)?.let { (it.minLat + it.maxLat) / 2.0 to (it.minLng + it.maxLng) / 2.0 }
                ?: (-22.90 to -43.25)
            if (query != null) {
                val hits = remoteHits(remote, query, near.first, near.second).orEmpty()
                val exact = GeoCandidateRules.classifyRemoteBatch(hits, parts, restrictToRj)
                    .firstOrNull { it.precision == FixPrecision.NUMBER && !it.rejectOnly }
                if (exact != null) return exact.lat to exact.lng
            }
        }
        return pointOf(clean, config)
    }

    /** Todos os pontos possiveis do endereco (o melhor primeiro): para trocar de ponto quando o primeiro nao confere. */
    suspend fun pointCandidatesOf(address: String, config: FilterConfig): List<Pair<Double, Double>> {
        if (address.isBlank()) return emptyList()
        LearnedPlaces.findMatch(address, config.learnedPlaces)?.let { learned ->
            return listOf(learned.lat to learned.lng)
        }
        val (allowed, blocked) = zonesFor(config)
        val parts = AddressParser.parse(address)
        val located = locate(parts, allowed, blocked, resolveDefaultCity(allowed, null))
        return located.fixes.filter { !it.rejectOnly }.sortedBy { it.precision.ordinal }.map { it.lat to it.lng }
    }

    suspend fun pointOf(address: String, config: FilterConfig): Pair<Double, Double>? {
        if (address.isBlank()) return null
        LearnedPlaces.findMatch(address, config.learnedPlaces)?.let { learned ->
            return learned.lat to learned.lng
        }
        val (allowed, blocked) = zonesFor(config)
        val parts = AddressParser.parse(address)
        val located = locate(parts, allowed, blocked, resolveDefaultCity(allowed, null))
        val best = located.fixes.minByOrNull { it.precision.ordinal } ?: return null
        return best.lat to best.lng
    }

    /**
     * Acha no mapa um NOME bloqueado (ex.: "caxias shopping") perto das suas zonas: devolve rua, numero e
     * coordenada para bloquear tambem as outras entradas/nomes do mesmo lugar. Bairro (sem rua) nao conta.
     */
    suspend fun resolveBlockedTerm(term: String, config: FilterConfig): BlockedPlace? {
        val ctx = context ?: return null
        if (!Geocoder.isPresent()) return null
        val nt = TextNormalizer.normalize(term).trim()
        if (nt.length < 4) return null
        if (AddressParser.parse(term).street != null) return null // nome de rua: nao e um local
        val (allowed, blocked) = zonesFor(config)
        val bounds = computeZoneBoundingBox(allowed + blocked) ?: return null
        val rx = wordRegex(nt)
        val hit = runCachedGeocode(ctx, term, bounds).firstOrNull { c ->
            val feature = c.featureName?.trim().orEmpty()
            val street = c.thoroughfare?.trim().orEmpty()
            if (feature.isEmpty() || street.isEmpty()) return@firstOrNull false
            val nf = TextNormalizer.normalize(feature)
            // "Avenida Beira Mar" / "Rua Doutor Noguchi" sao RUAS, nao locais: so vale nome proprio (shopping, hospital...)
            val featureIsStreet = AddressParser.streetKeyOf(feature)?.type != null ||
                nf == TextNormalizer.normalize(street) ||
                feature.all { it.isDigit() || it == '-' || it == ' ' }
            !featureIsStreet && rx.containsMatchIn(nf) &&
                c.lat in bounds.minLat..bounds.maxLat && c.lng in bounds.minLng..bounds.maxLng
        } ?: return null
        val street = hit.thoroughfare?.trim().orEmpty()
        val number = hit.subThoroughfare?.let { Regex("[0-9]{1,5}").find(it)?.value }.orEmpty()
        return BlockedPlace(term.trim(), street, BlockedMatcher.normNumber(number), hit.lat, hit.lng)
    }

    private suspend fun runCachedGeocode(ctx: Context, query: String, bounds: GeoBounds?): List<GeoCandidate> {
        val cacheKey = "$query|${bounds?.hashCode() ?: 0}"
        val now = System.currentTimeMillis()
        geoCache.get(cacheKey)?.let { entry ->
            if (entry.candidates.isNotEmpty() || now - entry.cachedAtMs < NEGATIVE_GEO_CACHE_TTL_MS) {
                return entry.candidates
            }
        }
        val result = runSingleGeocode(ctx, query, bounds) ?: return emptyList()
        geoCache.put(cacheKey, TimedGeoCache(System.currentTimeMillis(), result))
        return result
    }

    /** @return null quando estourou o tempo/deu erro (nao entra no cache). */
    private suspend fun runSingleGeocode(
        ctx: Context,
        query: String,
        bounds: GeoBounds?
    ): List<GeoCandidate>? {
        val results: List<Address>? = withTimeoutOrNull(GEOCODE_TIMEOUT_MS) {
            val geocoder = Geocoder(ctx, PT_BR)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine<List<Address>?> { cont ->
                    val listener = object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            if (cont.isActive) cont.resume(addresses)
                        }

                        override fun onError(errorMessage: String?) {
                            AppLog.throttled("geocoder:busca:erro", "⚠ Mapa do celular não respondeu a uma busca de endereço", everyMs = 10 * 60_000L)
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                    try {
                        if (bounds != null) {
                            geocoder.getFromLocationName(
                                query, 5,
                                bounds.minLat, bounds.minLng, bounds.maxLat, bounds.maxLng,
                                listener
                            )
                        } else {
                            geocoder.getFromLocationName(query, 5, listener)
                        }
                    } catch (e: Exception) {
                        AppLog.failure("geocoder:busca", "Mapa do celular (busca de endereço)", e, everyMs = 10 * 60_000L)
                        if (cont.isActive) cont.resume(null)
                    }
                }
            } else {
                withContext(Dispatchers.IO) {
                    try {
                        @Suppress("DEPRECATION")
                        if (bounds != null) {
                            geocoder.getFromLocationName(
                                query, 5,
                                bounds.minLat, bounds.minLng, bounds.maxLat, bounds.maxLng
                            ).orEmpty()
                        } else {
                            geocoder.getFromLocationName(query, 5).orEmpty()
                        }
                    } catch (e: Exception) {
                        AppLog.failure("geocoder:busca", "Mapa do celular (busca de endereço)", e, everyMs = 10 * 60_000L)
                        null
                    }
                }
            }
        }
        return results?.map { a ->
            GeoCandidate(
                lat = a.latitude,
                lng = a.longitude,
                thoroughfare = a.thoroughfare,
                subThoroughfare = a.subThoroughfare,
                featureName = a.featureName,
                subLocality = a.subLocality,
                locality = a.locality,
                subAdminArea = a.subAdminArea,
                adminArea = a.adminArea,
                addressLine = runCatching { a.getAddressLine(0) }.getOrNull()
            )
        }
    }

    private fun isAvBrasilAddress(normAddr: String): Boolean {
        return normAddr.contains("av brasil") ||
            normAddr.contains("av. brasil") ||
            normAddr.contains("avenida brasil")
    }

    private fun evaluateAvBrasilSide(rawAddress: String, normAddr: String): String? {
        if (mareSideIndicators.any { it.containsMatchIn(normAddr) }) {
            return "Av. Brasil (Lado Maré)"
        }

        val match = avBrasilNumberRegex.find(normAddr)
        if (match != null) {
            val number = match.groupValues[1].toIntOrNull()
            if (number != null) {
                return if (number % 2 == 0) {
                    "Av. Brasil nº $number (Lado Par / Maré)"
                } else {
                    null
                }
            }
        }

        if (normAddr.contains("passarela")) {
            return "Av. Brasil (Passarela s/ nº ímpar)"
        }

        if (bonsucessoSideIndicators.none { it.containsMatchIn(normAddr) }) {
            return "Av. Brasil s/ nº ímpar (${rawAddress.take(20)})"
        }

        return null
    }

    private data class GeoBounds(val minLat: Double, val minLng: Double, val maxLat: Double, val maxLng: Double)

    private fun computeZoneBoundingBox(zones: List<MapZone>): GeoBounds? {
        if (zones.isEmpty()) return null
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLng = Double.POSITIVE_INFINITY
        var maxLng = Double.NEGATIVE_INFINITY
        for (z in zones) {
            when (z.shape) {
                ZoneShape.POLYGON -> z.points.forEach { (la, ln) ->
                    if (la < minLat) minLat = la
                    if (la > maxLat) maxLat = la
                    if (ln < minLng) minLng = ln
                    if (ln > maxLng) maxLng = ln
                }
                ZoneShape.CIRCLE -> {
                    val dLat = (z.radiusMeters / 111320.0)
                    val dLng = (z.radiusMeters / (111320.0 * cos(Math.toRadians(z.centerLat)).coerceAtLeast(0.2)))
                    if (z.centerLat - dLat < minLat) minLat = z.centerLat - dLat
                    if (z.centerLat + dLat > maxLat) maxLat = z.centerLat + dLat
                    if (z.centerLng - dLng < minLng) minLng = z.centerLng - dLng
                    if (z.centerLng + dLng > maxLng) maxLng = z.centerLng + dLng
                }
            }
        }
        if (!minLat.isFinite() || !maxLat.isFinite()) return null
        // ~9 km ao redor: grande o bastante para o Geocoder devolver o lugar REAL (e nao um homonimo
        // "forcado" para dentro da caixa); o que cair fora da zona e tratado como fora.
        val pad = 0.08
        return GeoBounds(minLat - pad, minLng - pad, maxLat + pad, maxLng + pad)
    }

    companion object {
        /** Motivo do card verde quando o motorista desligou as zonas (qualquer lugar, so os filtros). */
        const val ZONES_OFF_REASON = "✔ Passou nos filtros (zonas desligadas: você aceita)"
        /** Motivo quando uma regiao com zonas ligadas (nao Cidade Livre) ainda nao tem nenhuma area desenhada. */
        const val EMPTY_AREA_REASON = "Demarque sua área no mapa para ativar o filtro de ruas"
        private const val GEOCODE_TIMEOUT_MS = 2400L
        /** Cidade do GPS/zona pelo mapa do celular (em cache): nunca segura a decisao por mais que isso. */
        private const val REVERSE_CITY_TIMEOUT_MS = 1200L
        /** Resultado da AWS vale 6 h (a mesma oferta/endereco se repete no turno). */
        private const val REMOTE_CACHE_MS = 6L * 3_600_000L

        internal fun wordRegex(normalizedTerm: String): Regex =
            Regex("""(^|[^a-z0-9])""" + Regex.escape(normalizedTerm) + """($|[^a-z0-9])""")

        /**
         * Calcula a menor distancia aproximada (borda a borda, em km) entre duas zonas permitidas diferentes,
         * para validar se o KM Total Maximo configurado permite viajar de uma zona para outra.
         */
        fun calculateMinDistanceBetweenAllowedZonesKm(zones: List<MapZone>): Double? {
            val allowed = zones.filter { it.mode == ZoneMode.ALLOWED }
            if (allowed.size < 2) return null

            var minDistKm = Double.MAX_VALUE
            for (i in 0 until allowed.size) {
                for (j in i + 1 until allowed.size) {
                    val d = distanceBetweenTwoZonesKm(allowed[i], allowed[j])
                    if (d < minDistKm) {
                        minDistKm = d
                    }
                }
            }
            return if (minDistKm < Double.MAX_VALUE) minDistKm else null
        }

        private fun distanceBetweenTwoZonesKm(z1: MapZone, z2: MapZone): Double {
            val (c1Lat, c1Lng, r1Km) = getZoneCenterAndRadiusKm(z1)
            val (c2Lat, c2Lng, r2Km) = getZoneCenterAndRadiusKm(z2)
            val centerDistKm = haversineKm(c1Lat, c1Lng, c2Lat, c2Lng)
            // Distancia minima borda-a-borda multiplicada por 1.25 (fator de rota de rua vs linha reta)
            return ((centerDistKm - r1Km - r2Km).coerceAtLeast(0.5)) * 1.25
        }

        private fun getZoneCenterAndRadiusKm(z: MapZone): Triple<Double, Double, Double> {
            return if (z.shape == ZoneShape.CIRCLE) {
                Triple(z.centerLat, z.centerLng, z.radiusMeters / 1000.0)
            } else if (z.points.isNotEmpty()) {
                val avgLat = z.points.map { it.first }.average()
                val avgLng = z.points.map { it.second }.average()
                val maxR = z.points.maxOfOrNull { haversineKm(avgLat, avgLng, it.first, it.second) } ?: 0.5
                Triple(avgLat, avgLng, maxR)
            } else {
                Triple(0.0, 0.0, 0.0)
            }
        }

        fun isPointInZone(
            lat: Double,
            lng: Double,
            zone: MapZone,
            toleranceMeters: Double = 25.0
        ): Boolean {
            return GeoMath.depthMeters(lat, lng, zone) >= -toleranceMeters
        }

        fun isPointInOrNearPolygon(
            lat: Double,
            lng: Double,
            polygon: List<Pair<Double, Double>>,
            toleranceMeters: Double = 25.0
        ): Boolean {
            if (polygon.size < 3) return false
            return GeoMath.polygonDepthMeters(lat, lng, polygon) >= -toleranceMeters
        }

        private const val NEGATIVE_GEO_CACHE_TTL_MS = 2 * 60_000L
        private const val REMOTE_LOG_DEDUP_MS = 20_000L

        fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return r * c
        }

        /**
         * Confere o trajeto REAL de rua (3 pontos: Onde estou -> Embarque -> Destino) contra as zonas demarcadas:
         * 1) Bloqueia se a rota cortar uma Zona Proibida (> 150 m).
         * 2) Bloqueia se a busca ate o embarque precisar rodar > 750 m fora das zonas permitidas alem da distancia
         *    inicial do motorista ate a borda (ex.: barreira de estacao/trem/passarela obrigando a contornar por fora).
         * 3) Bloqueia se a viagem entre embarque e destino (ambos dentro da area) sair > 900 m fora da area.
         */
        fun routeZoneIssues(
            pickupPath: List<Pair<Double, Double>>,
            ridePath: List<Pair<Double, Double>>,
            config: FilterConfig,
            driverPoint: Pair<Double, Double>? = null
        ): List<String> {
            if (!config.zonesEnabled) return emptyList()
            if (pickupPath.size < 2 && ridePath.size < 2) return emptyList()
            val allowedZones = config.mapZones.filter { it.mode == ZoneMode.ALLOWED }.ifEmpty {
                if (config.polygonPoints.size >= 3) {
                    listOf(MapZone(1L, "Zona 1", ZoneMode.ALLOWED, ZoneShape.POLYGON, config.polygonPoints))
                } else {
                    emptyList()
                }
            }
            val blockedZones = config.mapZones.filter { it.mode == ZoneMode.BLOCKED }
            val issues = mutableListOf<String>()

            fun pathDistanceWhere(path: List<Pair<Double, Double>>, predicate: (Double, Double) -> Boolean): Double {
                if (path.size < 2) return 0.0
                var totalKm = 0.0
                for (i in 0 until path.lastIndex) {
                    val a = path[i]
                    val b = path[i + 1]
                    val midLat = (a.first + b.first) * 0.5
                    val midLng = (a.second + b.second) * 0.5
                    if (predicate(midLat, midLng)) {
                        totalKm += haversineKm(a.first, a.second, b.first, b.second)
                    }
                }
                return totalKm
            }

            // 1. Zonas proibidas atravessadas pelo trajeto real
            for (bz in blockedZones) {
                val driverAlreadyInBlocked = driverPoint != null && GeoMath.depthMeters(driverPoint.first, driverPoint.second, bz) >= 0.0
                if (driverAlreadyInBlocked) continue
                val inBlockedKm = pathDistanceWhere(pickupPath) { la, ln -> GeoMath.depthMeters(la, ln, bz) >= 0.0 } +
                    pathDistanceWhere(ridePath) { la, ln -> GeoMath.depthMeters(la, ln, bz) >= 0.0 }
                if (inBlockedKm > 0.15) {
                    issues += "Rota corta zona proibida (${bz.name})"
                    break
                }
            }

            // 2. Zonas permitidas: pega barreira/estacao (ex.: motorista a 150m da borda mas busca real sai 1,7km por fora)
            if (allowedZones.isNotEmpty()) {
                val borderToleranceM = 45.0
                fun isOutsideAllowed(lat: Double, lng: Double): Boolean {
                    val d = GeoMath.outerBlockDepthMeters(lat, lng, allowedZones)
                    return d < -borderToleranceM
                }
                val startPt = driverPoint ?: pickupPath.firstOrNull()
                val driverOutsideDistKm = startPt?.let { (la, ln) ->
                    val d = GeoMath.outerBlockDepthMeters(la, ln, allowedZones)
                    if (d < 0.0) -d / 1000.0 else 0.0
                } ?: 0.0

                if (pickupPath.size >= 2) {
                    val endPt = pickupPath.last()
                    val pickupEndInside = GeoMath.outerBlockDepthMeters(endPt.first, endPt.second, allowedZones) >= -60.0
                    if (pickupEndInside) {
                        val outsidePickupKm = pathDistanceWhere(pickupPath, ::isOutsideAllowed)
                        if (outsidePickupKm > 0.75 && (outsidePickupKm - driverOutsideDistKm) > 0.55) {
                            issues += String.format(PT_BR, "Busca sai %.1f km fora da área (barreira/estação)", outsidePickupKm)
                        }
                    }
                }

                if (ridePath.size >= 2) {
                    val rStart = ridePath.first()
                    val rEnd = ridePath.last()
                    val bothInside = GeoMath.outerBlockDepthMeters(rStart.first, rStart.second, allowedZones) >= -60.0 &&
                        GeoMath.outerBlockDepthMeters(rEnd.first, rEnd.second, allowedZones) >= -60.0
                    if (bothInside) {
                        val outsideRideKm = pathDistanceWhere(ridePath, ::isOutsideAllowed)
                        if (outsideRideKm > 0.90) {
                            issues += String.format(PT_BR, "Trajeto sai %.1f km fora da área", outsideRideKm)
                        }
                    }
                }
            }
            return issues
        }
    }
}
