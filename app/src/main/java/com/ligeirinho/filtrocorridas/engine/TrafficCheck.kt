package com.ligeirinho.filtrocorridas.engine

import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.ZoneMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import com.ligeirinho.filtrocorridas.util.PT_BR

/**
 * Ultima checagem antes de aceitar: o tempo da corrida COM O TRANSITO DE AGORA.
 * A 99 estima os minutos na hora do card; com a Av. Brasil travada a corrida demora muito mais e o
 * R$/h real cai. Aqui so ficam as contas (testaveis); a rota vem do nosso servidor (AccountGate.trafficRoute).
 */
object TrafficCheck {

    /** Minutos de espera no embarque que o app ja soma no R$/h (igual ao RideOfferParser). */
    private const val WAIT_MIN = 2.0

    /**
     * Folga do transito (21/11): o mapa da AWS da ~2 min a mais que a 99 na viagem mesmo sem transito
     * (teste com 70 corridas curtas a noite). So conta o que passar de 2 min a mais que a 99.
     */
    const val TRAFFIC_SLACK_MIN = 2.0

    /** Ruas onde vale consultar sempre, mesmo abaixo do km minimo. */
    private val alwaysCheckStreets = listOf(Regex("""\bav(enida|\.)?\s*brasil\b"""))

    /**
     * Verdadeiro quando o R$/km calculado (preço / km total) diverge > 15% do R$/km impresso no card (99),
     * indicando leitura corrompida de preço ou km (ex.: valor de app de fundo vazado no OCR).
     */
    fun hasDivergentPricePerKm(offer: ParsedRideOffer): Boolean {
        val cardRkm = offer.cardPricePerKm ?: return false
        val calcRkm = offer.pricePerKm ?: return false
        return cardRkm > 0.25 && abs(calcRkm - cardRkm) / cardRkm > 0.15
    }

    /** Distancia da perna da viagem (Embarque -> Destino) informada no card, com fallback para total - busca. */
    internal fun saidRideKm(offer: ParsedRideOffer): Double? {
        val direct = offer.dropoffDistanceKm?.takeIf { it > 0.0 }
        if (direct != null) return direct
        val saidPickup = offer.pickupDistanceKm
        return offer.totalDistanceKm?.let { t ->
            if (saidPickup != null && t > saidPickup) t - saidPickup else t
        }?.takeIf { it > 0.0 }
    }

    /** Titulo do card vermelho quando a rota real reprova (compartilhado entre auto-aceite e modo manual). */
    private fun sourceName(offer: ParsedRideOffer) = if (offer.appSource.equals("UBER", true)) "Uber" else "99"

    internal fun rejectedCardTitle(problems: List<String>, source: String = "99"): String = when {
        problems.any { it.startsWith("Busca sai") || it.startsWith("Rota corta") || it.startsWith("Trajeto sai") } ->
            "Rota sai da área / barreira"
        problems.any {
            it.startsWith("Busca real") || it.startsWith("Viagem real") || it.startsWith("Rota real") ||
                it.startsWith("KM Total real") || it.startsWith("Trajeto real")
        } -> "Trajeto real pior que o da $source"
        else -> "Trânsito pesado agora"
    }

    /**
     * Texto curto (1 linha) para a tarja superior O1 (Sinal Obra) na variacao do card original em Trajeto Real Pior.
     * Ex.: "TRAJETO PIOR · 4,4 km reais (99: 1,8)" ou "TRÂNSITO PIOR · 18 min (99: 11)".
     */
    internal fun worseRouteBannerText(verdict: Verdict): String {
        val source = sourceName(verdict.offerNow)
        val isTimeOnlyFail = (!verdict.routeFailed && verdict.timeFailed) || (!verdict.routeChecked && verdict.timeChecked)
        val br = PT_BR
        val firstProblem = verdict.problems.firstOrNull()?.trim().orEmpty()
        if (firstProblem.startsWith("Busca sai") || firstProblem.startsWith("Rota corta") || firstProblem.startsWith("Trajeto sai")) {
            val compact = firstProblem.replace(" fora da área", " fora", ignoreCase = true)
            return "ROTA SAI DA ÁREA · $compact"
        }
        val realRide = verdict.realRideKm
        val saidRide = verdict.saidRideKm ?: saidRideKm(verdict.offerNow)
        if (!isTimeOnlyFail && realRide != null && saidRide != null && realRide > saidRide + 0.15) {
            return String.format(br, "TRAJETO PIOR · %.1f km reais ($source: %.1f)", realRide, saidRide)
        }
        val realPickup = verdict.realPickupKm
        val saidPickup = verdict.saidPickupKm ?: verdict.offerNow.pickupDistanceKm
        if (!isTimeOnlyFail && realPickup != null && saidPickup != null && realPickup > saidPickup + 0.15) {
            return String.format(br, "BUSCA PIOR · %.1f km reais ($source: %.1f)", realPickup, saidPickup)
        }
        val realTotal = if (realPickup != null && realRide != null) realPickup + realRide else null
        val saidTotal = if (saidPickup != null && saidRide != null) saidPickup + saidRide else verdict.offerNow.totalDistanceKm
        if (!isTimeOnlyFail && realTotal != null && saidTotal != null && realTotal > saidTotal + 0.15) {
            return String.format(br, "TRAJETO PIOR · %.1f km totais ($source: %.1f)", realTotal, saidTotal)
        }
        if (verdict.timeChecked) {
            val est = verdict.estimatedMinutes
            if (est != null && verdict.effectiveMinutes > est + 0.5) {
                return String.format(br, "TRÂNSITO PIOR · %.0f min ($source: %.0f)", verdict.effectiveMinutes, est)
            }
            return String.format(br, "TRÂNSITO PIOR · %.0f min agora", verdict.effectiveMinutes)
        }
        return if (isTimeOnlyFail) "TRÂNSITO PIOR · CONFIRA" else "TRAJETO REAL PIOR · CONFIRA"
    }

    /** Verdadeiro quando a rota real reprovou por desvio/barreira/zona que impede negociar valor maior na Negocia. */
    internal fun isHardRouteBlock(problems: List<String>): Boolean = problems.any {
        it.startsWith("Busca real") || it.startsWith("Viagem real") || it.startsWith("Rota real") ||
            it.startsWith("Busca sai") || it.startsWith("Rota corta") || it.startsWith("Trajeto sai") ||
            it.startsWith("KM Total real")
    }

    /** Verdadeiro quando o card deve nascer cinza "CONFERINDO..." aguardando resposta da rota real. */
    internal fun shouldShowCheckingCard(
        willCheckSync: Boolean,
        willCheckAsync: Boolean,
        hasWarmVerdict: Boolean
    ): Boolean = willCheckSync || (willCheckAsync && !hasWarmVerdict)

    internal fun checkingCardStatus(config: FilterConfig): String {
        val routeOn = config.effectiveTrafficRouteAction() != FilterConfig.TRAFFIC_ACTION_ACCEPT
        val timeOn = config.effectiveTrafficTimeAction() != FilterConfig.TRAFFIC_ACTION_ACCEPT
        return when {
            routeOn && timeOn -> "CONFERINDO ROTA E TRÂNSITO"
            routeOn -> "CONFERINDO TRAJETO REAL"
            else -> "CONFERINDO TRÂNSITO"
        }
    }

    internal fun checkingCardPrefix(config: FilterConfig): String {
        val routeOn = config.effectiveTrafficRouteAction() != FilterConfig.TRAFFIC_ACTION_ACCEPT
        val timeOn = config.effectiveTrafficTimeAction() != FilterConfig.TRAFFIC_ACTION_ACCEPT
        return when {
            routeOn && timeOn -> "🚦 Conferindo trajeto real e trânsito…"
            routeOn -> "🚦 Conferindo trajeto real (Você → Embarque → Destino)…"
            else -> "🚦 Conferindo tempo com trânsito…"
        }
    }

    /** Nota exibida no card manual quando a consulta de trajeto/transito retorna null (cota, timeout ou sem internet). */
    internal fun manualNoResponseNote(quotaExceeded: Boolean, config: FilterConfig): String {
        val routeOn = config.effectiveTrafficRouteAction() != FilterConfig.TRAFFIC_ACTION_ACCEPT
        return when {
            quotaExceeded -> "⚠ Limite diário de rotas atingido: confira no mapa"
            routeOn -> "🚦 Trajeto real sem resposta: confira no mapa"
            else -> "🚦 Trânsito sem resposta: confira no mapa"
        }
    }

    /**
     * Deve consultar a rota real (3 pontos: Onde estou -> Embarque -> Destino)?
     * - Roda quando pelo menos um dos dois controles estiver ativo (!= ACCEPT).
     * - Não gasta rota quando o R$/km calculado divergir >15% do R$/km do card ([OCR-PRECO]).
     * - Segue o km mínimo total configurado pelo motorista (0 = verifica todas as corridas).
     * - Quando o total não foi lido, passa pela Av. Brasil, ou (com Trajeto real ativo) envolve barreira
     *   como passarela/BRT/estação/trem, consulta sempre mesmo abaixo do km mínimo.
     */
    fun shouldCheck(offer: ParsedRideOffer, config: FilterConfig, @Suppress("UNUSED_PARAMETER") beforeAutoAccept: Boolean = false): Boolean {
        if (!config.needsTrafficCheck()) return false
        if (!config.zonesEnabled) return false
        if (hasDivergentPricePerKm(offer)) return false
        val total = offer.totalDistanceKm ?: return true
        if (total + 1e-9 >= config.trafficMinTotalKm) return true
        val text = TextNormalizer.normalize("${offer.pickupAddress.orEmpty()} ${offer.dropoffAddress.orEmpty()}")
        if (alwaysCheckStreets.any { it.containsMatchIn(text) }) return true
        return config.effectiveTrafficRouteAction() != FilterConfig.TRAFFIC_ACTION_ACCEPT && isBarrierAddress(text)
    }

    /** Minutos que o app usou para o R$/h do card (99: busca + viagem). */
    fun estimatedMinutes(offer: ParsedRideOffer): Double? {
        val price = offer.ridePrice ?: return null
        val hourly = offer.hourlyRate?.takeIf { it > 0.0 } ?: return null
        return price / hourly * 60.0 - WAIT_MIN
    }

    /** Resposta da consulta: minutos com transito, km reais de cada trecho e geometria simplificada das 2 pernas. */
    data class Route(
        val minutes: Double,
        val pickupKm: Double? = null,
        val rideKm: Double? = null,
        val pickupPath: List<Pair<Double, Double>> = emptyList(),
        val ridePath: List<Pair<Double, Double>> = emptyList()
    )

    /**
     * Chave geografica arredondada para reaproveitar a rota real sem gastar nova cota quando o OCR oscila
     * ou a mesma corrida volta a tocar logo depois (~110 m no GPS do motorista; ~33 m no embarque/destino,
     * preservando a distincao de pistas opostas em vias largas de ~65 m).
     */
    fun routeCacheKey(
        driver: Pair<Double, Double>,
        pickup: Pair<Double, Double>,
        dropoff: Pair<Double, Double>,
        car: Boolean
    ): String {
        fun q(v: Double, step: Double): Long = kotlin.math.round(v / step).toLong()
        return "${q(driver.first, 0.001)},${q(driver.second, 0.001)}|" +
            "${q(pickup.first, 0.0003)},${q(pickup.second, 0.0003)}|" +
            "${q(dropoff.first, 0.0003)},${q(dropoff.second, 0.0003)}|${if (car) 1 else 0}"
    }

    /** Cache em memoria de rotas reais por coordenadas (padrao 90 s, LRU de 32 rotas). */
    class RouteCache(
        private val ttlMs: Long = 90_000L,
        private val maxEntries: Int = 32
    ) {
        private data class Entry(val route: Route, val atMs: Long)
        private val map = LinkedHashMap<String, Entry>(maxEntries + 4, 0.75f, true)

        @Synchronized
        fun get(key: String, nowMs: Long = System.currentTimeMillis()): Route? {
            val e = map[key] ?: return null
            if (nowMs - e.atMs > ttlMs) {
                map.remove(key)
                return null
            }
            return e.route
        }

        @Synchronized
        fun put(key: String, route: Route, nowMs: Long = System.currentTimeMillis()) {
            map[key] = Entry(route, nowMs)
            while (map.size > maxEntries) {
                val oldest = map.entries.firstOrNull()?.key ?: break
                map.remove(oldest)
            }
        }
    }

    /** Busca real maior que isso vezes a da 99 (e +0,70 km) = a 99 contou um atalho que o carro/moto nao faz (ex.: passarela). */
    private const val DETOUR_RATIO = 1.50
    private const val DETOUR_MIN_EXTRA_KM = 0.70
    /** Viagem real (emb -> dest) maior que isso vezes a da 99 (e +0,70 km, card >= 0,40 km) = passarela ou volta na viagem. */
    private const val RIDE_DETOUR_RATIO = 1.50
    private const val RIDE_DETOUR_MIN_EXTRA_KM = 0.70
    private const val RIDE_DETOUR_MIN_CARD_KM = 0.40
    /** Fallback quando o desvio fica dividido entre busca e viagem (total real > 1,50x e >= +1,00 km, card >= 0,80 km). */
    private const val TOTAL_DETOUR_RATIO = 1.50
    private const val TOTAL_DETOUR_MIN_EXTRA_KM = 1.00
    private const val TOTAL_DETOUR_MIN_CARD_KM = 0.80
    /**
     * Ponto do embarque confere com a 99? Em linha reta ele nao pode estar mais longe do que a 99 diz pela rua
     * (+5% e 350 m de folga para o GPS). Se estiver, quem errou foi o ponto do endereco no mapa, nao a 99.
     */
    fun pickupPinMatches(straightKm: Double, ninetyNineKm: Double): Boolean = straightKm <= ninetyNineKm * 1.05 + 0.35

    /**
     * Ponto aproximado do destino (so o centro da rua, sem numero) confere com o km da viagem no card?
     * Se a linha reta emb -> centro-da-rua ja for maior que o km da corrida (+5% e 450 m), nao recusa por esse ponto.
     */
    fun dropoffPinMatches(straightKm: Double, cardRideKm: Double): Boolean = straightKm <= cardRideKm * 1.05 + 0.45

    /**
     * Enderecos de barreira viaria/ferroviaria (BRT, passarela, estacao de trem/metro, Av. Brasil,
     * vias expressas) onde um unico pino cai no canteiro central ou trilho e a rota pode dar volta de
     * 3 a 12 km na pista contraria.
     */
    private val barrierAddressRegex = Regex(
        """\b(brt|passarela|estac[a-z]*o|estacao|trem|supervia|metro|terminal|parada\s+de\s+onibus|ponto\s+final|av(enida|\.)?\s*brasil|ave\.?\s*brasil|linha\s+amarela|linha\s+vermelha|transbrasil|transcarioca|transoeste|transolimpica|via\s+expressa|rodovia|viaduto|ponte)\b"""
    )

    fun isBarrierAddress(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return barrierAddressRegex.containsMatchIn(TextNormalizer.normalize(address))
    }

    /**
     * Gera 3 pontos de sonda a ~65 m do pino central (na direcao da aproximacao + lados +-90 graus)
     * para cruzar uma via expressa dividida (Av. Brasil ~35 m) ou trilho da SuperVia (~30 m).
     */
    fun barrierSideProbes(
        refPoint: Pair<Double, Double>,
        targetPoint: Pair<Double, Double>,
        distMeters: Double = 65.0
    ): List<Pair<String, Pair<Double, Double>>> {
        val cosLat = cos(Math.toRadians(targetPoint.first)).coerceAtLeast(0.2)
        fun shift(dn: Double, de: Double): Pair<Double, Double> =
            (targetPoint.first + dn / 111_320.0) to (targetPoint.second + de / (111_320.0 * cosLat))

        val dn = (refPoint.first - targetPoint.first) * 111_320.0
        val de = (refPoint.second - targetPoint.second) * 111_320.0 * cosLat
        val len = hypot(dn, de)
        if (len < 1.0) {
            return listOf(
                "sondaN" to shift(distMeters, 0.0),
                "sondaL" to shift(0.0, distMeters),
                "sondaO" to shift(0.0, -distMeters)
            )
        }
        val ux = dn / len
        val uy = de / len
        return listOf(
            "aprox65m" to shift(ux * distMeters, uy * distMeters),
            "ladoE65m" to shift(-uy * distMeters, ux * distMeters),
            "ladoD65m" to shift(uy * distMeters, -ux * distMeters)
        )
    }

    /** Impede que qualquer sonda sintetica caia dentro de uma zona proibida desenhada pelo motorista. */
    fun isInProhibitedZone(pt: Pair<Double, Double>, config: FilterConfig): Boolean {
        if (!config.zonesEnabled) return false
        return config.mapZones.any { z ->
            z.mode == ZoneMode.BLOCKED && GeoMath.depthMeters(pt.first, pt.second, z) >= 0.0
        }
    }

    /**
     * Embarque em barreira (BRT, passarela, estacao, Av. Brasil) que estourou a busca OU a corrida
     * contra o card (ex.: BRT Marinha Mercante 8,84/6,20 km vs 2,1/1,2 km; Passarela 11 14,57 km vs 2,6 km;
     * Estacao Olaria 2,82/3,17 km vs 1,5/1,9 km).
     */
    fun shouldRetryPickupBarrier(
        offer: ParsedRideOffer,
        firstVerdict: Verdict,
        firstPickupKm: Double?,
        firstRideKm: Double?,
        skipPickupPinCheck: Boolean
    ): Boolean {
        if (!isBarrierAddress(offer.pickupAddress)) return false
        val cardPick = offer.pickupDistanceKm?.takeIf { it >= 0.3 }
        val cardRide = saidRideKm(offer)?.takeIf { it >= 0.3 }
        val pickDetour = !skipPickupPinCheck && cardPick != null && firstPickupKm != null &&
            firstPickupKm > cardPick * 1.50 && (firstPickupKm - cardPick) >= 0.70
        val rideDetour = cardRide != null && firstRideKm != null &&
            firstRideKm > cardRide * 1.50 && (firstRideKm - cardRide) >= 0.70
        return pickDetour || rideDetour
    }

    /**
     * Aceita um embarque deslocado/alternativo somente quando corrige claramente a perna que estourou
     * sem piorar a outra perna.
     */
    fun isBetterPickupRetry(
        cardPickupKm: Double?,
        cardRideKm: Double?,
        curPickupKm: Double?,
        curRideKm: Double?,
        altPickupKm: Double?,
        altRideKm: Double?,
        skipPickupPinCheck: Boolean
    ): Boolean {
        val pickDetour = !skipPickupPinCheck && cardPickupKm != null && curPickupKm != null &&
            curPickupKm > cardPickupKm * 1.50 && (curPickupKm - cardPickupKm) >= 0.70
        val rideDetour = cardRideKm != null && curRideKm != null &&
            curRideKm > cardRideKm * 1.50 && (curRideKm - cardRideKm) >= 0.70
        val fixesPick = pickDetour && altPickupKm != null &&
            altPickupKm < curPickupKm - 0.8 &&
            abs(altPickupKm - cardPickupKm) < abs(curPickupKm - cardPickupKm) * 0.65 &&
            (cardRideKm == null || curRideKm == null || altRideKm == null || altRideKm <= max(curRideKm, cardRideKm * 1.5) + 0.8)
        val fixesRide = rideDetour && altRideKm != null &&
            altRideKm < curRideKm - 0.8 &&
            abs(altRideKm - cardRideKm) < abs(curRideKm - cardRideKm) * 0.65 &&
            (skipPickupPinCheck || cardPickupKm == null || curPickupKm == null || altPickupKm == null || altPickupKm <= max(curPickupKm, cardPickupKm * 1.5 + 0.5))
        return fixesPick || fixesRide
    }

    /**
     * Quando a rota do destino ficou muito mais longa que o km da viagem no card (ex.: Passarela 9
     * na pista contraria da Av. Brasil -> 5,49 km vs 1,50 km), vale testar outro pino candidato
     * do mesmo destino (separado por >= 12 m) antes de recusar.
     */
    fun shouldRetryDropoffPin(
        offer: ParsedRideOffer,
        firstVerdict: Verdict,
        firstRideKm: Double?
    ): Boolean {
        val isBarrier = isBarrierAddress(offer.dropoffAddress)
        if (!isBarrier && firstVerdict.passes && !firstVerdict.dropoffPinDoubtful) return false
        val realRide = firstRideKm ?: return false
        val cardRide = saidRideKm(offer)?.takeIf { it >= 0.3 } ?: return false
        return realRide > cardRide * 1.50 && (realRide - cardRide) >= 0.70
    }

    /**
     * Aceita a rota do pino alternativo do destino somente quando aproxima claramente do km do card
     * sem estourar a perna de busca (evita trocar de pista no embarque de via expressa).
     */
    fun isBetterDropoffRetry(
        cardRideKm: Double,
        firstRideKm: Double,
        retryRideKm: Double?,
        firstPickupKm: Double? = null,
        retryPickupKm: Double? = null,
        skipPickupPinCheck: Boolean = false
    ): Boolean {
        val retry = retryRideKm ?: return false
        if (!skipPickupPinCheck && firstPickupKm != null && retryPickupKm != null && retryPickupKm > firstPickupKm + 0.8) {
            return false
        }
        val firstErr = abs(firstRideKm - cardRideKm)
        val retryErr = abs(retry - cardRideKm)
        return retry < firstRideKm - 0.8 && retryErr < firstErr * 0.65
    }

    /**
     * Acao final para uma oferta UNCERTAIN depois da conferencia obrigatoria de rota/passarela.
     */
    enum class UncertainRouteAction {
        /** Rota real reprovou (passarela, desvio fora da area, zona proibida ou transito ruim): promove UNCERTAIN -> OUTSIDE_AREA. */
        REJECT_OUTSIDE_AREA,
        /** Ponto aproximado da rua nao bate com a distancia do card: mantem UNCERTAIN (voce decide) com aviso. */
        KEEP_UNCERTAIN_DOUBTFUL,
        /** Rota real passou nas regras (ou sem resposta): mantem UNCERTAIN (voce decide) com resumo do transito. */
        KEEP_UNCERTAIN_ROUTE_OK
    }

    fun resolveUncertainWithRoute(verdict: Verdict?): UncertainRouteAction = when {
        verdict == null -> UncertainRouteAction.KEEP_UNCERTAIN_ROUTE_OK
        verdict.anyPinDoubtful -> UncertainRouteAction.KEEP_UNCERTAIN_DOUBTFUL
        !verdict.passes -> UncertainRouteAction.REJECT_OUTSIDE_AREA
        else -> UncertainRouteAction.KEEP_UNCERTAIN_ROUTE_OK
    }

    /**
     * Oferta UNCERTAIN tem rua ou ponto de referencia suficiente para exigir conferencia de rota
     * ANTES de virar "VOCE DECIDE"? (Exclui cards com so nome de bairro sem rua nem POI.)
     */
    fun hasRoutableAddresses(offer: ParsedRideOffer, decided: EvaluationResult): Boolean {
        val pickAddr = offer.pickupAddress?.takeIf { it.isNotBlank() }
        val dropAddr = offer.dropoffAddress?.takeIf { it.isNotBlank() }
        val pickParts = pickAddr?.let { AddressParser.parse(it) }
        val dropParts = dropAddr?.let { AddressParser.parse(it) }
        val pickRoutable = (pickParts?.hasStreet == true || !pickParts?.poi.isNullOrBlank()) ||
            (decided.pickupCoords.isNotEmpty() && !decided.pickupCoordApprox)
        val dropRoutable = (dropParts?.hasStreet == true || !dropParts?.poi.isNullOrBlank()) ||
            (decided.dropoffCoord != null && !decided.dropoffCoordApprox)
        return pickRoutable && dropRoutable
    }

    /** Folga sobre o "embarque maximo" na rota real (GPS e ponto do endereco variam uns 200-350 m). */
    private const val PICKUP_REAL_TOLERANCE_KM = 0.35

    data class Verdict(
        val trafficMinutes: Double,
        val estimatedMinutes: Double?,
        /** R$/h bruto recalculado com o tempo do transito (null = nao deu para recalcular) */
        val hourlyNow: Double?,
        val passes: Boolean,
        val offerNow: ParsedRideOffer,
        val realPickupKm: Double? = null,
        val realRideKm: Double? = null,
        /** Motivos de nao passar ("busca real 3,1 km (a 99 dizia 1,1)"...). Vazio = passou. */
        val problems: List<String> = emptyList(),
        /** R$/h liquido recalculado (quando filtro de R$/h liquido estiver ativo). */
        val netHourlyNow: Double? = null,
        /**
         * Parecia passarela, mas o ponto do embarque no mapa nao confere com a distancia da 99 (21/11):
         * nao da para saber se e passarela ou endereco errado. O app nao aceita nem recusa sozinho: voce decide.
         */
        val pickupPinDoubtful: Boolean = false,
        /** Distancia de busca (km) original dita pela 99/Uber antes de offerNow sobrescrever com o maximo. */
        val saidPickupKm: Double? = null,
        /**
         * Destino resolvido apenas pelo centro da rua (sem numero) cuja linha reta desde o embarque ja
         * supera o km da corrida no card: evita falso bloqueio em avenida comprida sem numero.
         */
        val dropoffPinDoubtful: Boolean = false,
        /** Tempo efetivo usado no calculo e exibicao (ja descontando a folga de 2 min da AWS). */
        val effectiveMinutes: Double = trafficMinutes,
        /** True quando o controle "Trajeto real" (km, passarela, barreira e zonas) foi avaliado. */
        val routeChecked: Boolean = true,
        /** True quando o controle "Tempo com transito" (recalcular R$/h) foi avaliado. */
        val timeChecked: Boolean = true,
        /** Distancia da viagem (km) original dita pela 99/Uber (emb -> dest). */
        val saidRideKm: Double? = null,
        /** True quando o pino do destino era aproximado (centro da rua sem numero). */
        val dropoffWasApprox: Boolean = false,
        /** True quando a checagem de trajeto real (distancia/desvio/zona/R$/km) reprovou. */
        val routeFailed: Boolean = false,
        /** True quando a checagem de tempo com transito (atraso acima da margem ou R$/h) reprovou. */
        val timeFailed: Boolean = false,
        /** Acao final resolvida pelos controles de 3 niveis (reject > decide > accept). */
        val resolvedAction: String = if (passes) FilterConfig.TRAFFIC_ACTION_ACCEPT else FilterConfig.TRAFFIC_ACTION_DECIDE
    ) {
        val anyPinDoubtful: Boolean get() = pickupPinDoubtful || dropoffPinDoubtful
        val source: String get() = sourceName(offerNow)

        /** Linha do card quando o ponto de embarque ou destino ficou duvidoso. */
        fun doubtfulLine(): String = if (pickupPinDoubtful) {
            String.format(
                PT_BR,
                "⚠ Embarque duvidoso no mapa: rota real %.1f km, a $source diz %.1f km (passarela ou endereço errado?)",
                realPickupKm ?: 0.0, saidPickupKm ?: offerNow.pickupDistanceKm ?: 0.0
            )
        } else if (dropoffWasApprox) {
            "⚠ Destino aproximado no mapa (só a rua): distância não bate com o card — confira a rota"
        } else {
            String.format(
                PT_BR,
                "⚠ Destino duvidoso no mapa: viagem real %.1f km, a $source diz %.1f km (passarela ou endereço errado?)",
                realRideKm ?: 0.0, saidRideKm ?: offerNow.dropoffDistanceKm ?: 0.0
            )
        }
        private val br = PT_BR
        private fun kmText(): String? = if (realPickupKm != null && realRideKm != null)
            String.format(br, "%.1f km reais", realPickupKm + realRideKm) else null

        /** Resumo quando passou: adapta-se aos controles ligados (trajeto, tempo com trânsito ou ambos). */
        fun okSummary(): String = when {
            timeChecked && routeChecked -> buildString {
                append(String.format(br, "Trânsito ok: %.0f min", effectiveMinutes))
                estimatedMinutes?.let { append(String.format(br, " (a $source dizia %.0f)", it)) }
                kmText()?.let { append(" · $it") }
            }
            routeChecked -> buildString {
                append("Trajeto real ok")
                kmText()?.let { append(": $it") }
            }
            timeChecked -> buildString {
                append(String.format(br, "Trânsito ok: %.0f min", effectiveMinutes))
                estimatedMinutes?.let { append(String.format(br, " (a $source dizia %.0f)", it)) }
            }
            else -> "Rota ok"
        }

        fun summary(): String = buildString {
            if (problems.isNotEmpty()) {
                append(problems.joinToString(" • "))
            } else if (timeChecked) {
                append(String.format(br, "Trânsito agora: %.0f min", effectiveMinutes))
                estimatedMinutes?.let { append(String.format(br, " (a $source dizia %.0f)", it)) }
                if (routeChecked) kmText()?.let { append(" · $it") }
            } else {
                append("Trajeto real")
                kmText()?.let { append(": $it") }
            }
            // R$/h sem arredondar para cima (ex.: R$ 29,60/h, nunca "R$ 30/h")
            if (timeChecked) {
                if (netHourlyNow != null) {
                    append(" → R$ ${FuelCalculator.hourlyAmount(netHourlyNow)}/h líq.")
                } else {
                    hourlyNow?.let { append(" → R$ ${FuelCalculator.hourlyAmount(it)}/h") }
                }
            } else if (routeChecked && netHourlyNow != null && problems.any { it.startsWith("Trajeto real:") }) {
                append(" → R$ ${FuelCalculator.hourlyAmount(netHourlyNow)}/h líq.")
            }
            if (routeChecked) {
                offerNow.pricePerKm?.takeIf { realPickupKm != null }?.let { append(String.format(br, " · R$ %.2f/km", it)) }
            }
        }
    }

    /**
     * Refaz a corrida com a rota real: R$/h com o tempo do transito e R$/km com os km reais.
     * Nunca melhora a corrida alem do que a 99 disse (usa o MAIOR tempo e o MAIOR km): a consulta
     * so serve para pegar o que a 99 nao viu (transito, passarela, volta para atravessar a linha do trem).
     */
    fun judge(
        offer: ParsedRideOffer,
        trafficMinutes: Double,
        config: FilterConfig,
        pickupKm: Double? = null,
        rideKm: Double? = null,
        /** Distancia em linha reta de voce ate o ponto do embarque no mapa (para conferir o ponto). */
        pickupStraightKm: Double? = null,
        /** Trajeto real (lat, lng) da busca (Onde estou -> Embarque) e da viagem (Embarque -> Destino). */
        pickupPath: List<Pair<Double, Double>> = emptyList(),
        ridePath: List<Pair<Double, Double>> = emptyList(),
        driverPoint: Pair<Double, Double>? = null,
        /**
         * Em corrida ativa (encadeada) sem coordenada do destino atual: o GPS esta no meio do caminho,
         * mas a 99 mede a busca a partir do destino atual. Nao comparar busca real/reta com a 99.
         */
        skipPickupPinCheck: Boolean = false,
        /** Distancia em linha reta do embarque ate o ponto do destino (para proteger pino aproximado de rua sem nº). */
        dropoffStraightKm: Double? = null,
        pickupApprox: Boolean = false,
        dropoffApprox: Boolean = false
    ): Verdict {
        val br = PT_BR
        val routeAction = config.effectiveTrafficRouteAction()
        val timeAction = config.effectiveTrafficTimeAction()
        val checkRoute = routeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT
        val checkTime = timeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT
        val routeMarginKm = config.effectiveTrafficRouteMarginMeters() / 1000.0
        val totalDetourMarginKm = max(routeMarginKm, routeMarginKm * 1.4)
        val rideDetourMinCardKm = minOf(RIDE_DETOUR_MIN_CARD_KM, routeMarginKm)
        val totalDetourMinCardKm = minOf(TOTAL_DETOUR_MIN_CARD_KM, totalDetourMarginKm)
        val timeMarginMin = config.effectiveTrafficTimeMarginMinutes().toDouble()

        val est = estimatedMinutes(offer)
        val source = sourceName(offer)
        val price = offer.ridePrice
        val saidPickup = offer.pickupDistanceKm
        val saidRide = saidRideKm(offer)
        val discounted = (trafficMinutes - TRAFFIC_SLACK_MIN).coerceAtLeast(1.0)
        val minutes = if (est != null) max(discounted, est) else discounted
        val extraTimeMin = if (est != null) (minutes - est).coerceAtLeast(0.0) else 0.0
        val hourlyNow = if (checkTime && price != null && price > 0.0 && minutes > 0.0) {
            price / (minutes + WAIT_MIN) * 60.0
        } else {
            null
        }
        val offerTimeOnly = if (hourlyNow != null) offer.copy(hourlyRate = hourlyNow) else offer
        var offerRouteOnly = offer
        var offerNow = offerTimeOnly
        val problems = mutableListOf<String>()
        var routeFailed = false
        var timeFailed = false
        var pinDoubtful = false
        var dropPinDoubtful = false
        var deferredApproxDropDoubtful = false

        if (checkRoute) {
            // Guarda fisica para pontos aproximados (centro de rua sem numero): se a linha reta ja for maior
            // que a distancia inteira do card, o centroide da avenida caiu no trecho errado -> nao recusa por ele.
            if (pickupApprox && !skipPickupPinCheck && saidPickup != null && pickupStraightKm != null &&
                !pickupPinMatches(pickupStraightKm, saidPickup)
            ) {
                pinDoubtful = true
            }
            if (dropoffApprox && saidRide != null && dropoffStraightKm != null &&
                !dropoffPinMatches(dropoffStraightKm, saidRide)
            ) {
                dropPinDoubtful = true
            }

            if (pickupKm != null && rideKm != null) {
                val effectivePickupKm = if (skipPickupPinCheck && saidPickup != null) saidPickup else pickupKm
                val pick = max(effectivePickupKm, saidPickup ?: 0.0)
                val total = max(effectivePickupKm + rideKm, offer.totalDistanceKm ?: 0.0)
                val perKm = if (price != null && price > 0.0 && total > 0.0) price / total else offer.pricePerKm
                offerRouteOnly = offer.copy(pickupDistanceKm = pick, totalDistanceKm = total, pricePerKm = perKm)
                offerNow = offerNow.copy(pickupDistanceKm = pick, totalDistanceKm = total, pricePerKm = perKm)
                if (!skipPickupPinCheck && !pinDoubtful) {
                    if (saidPickup != null && pickupKm > saidPickup * DETOUR_RATIO && pickupKm - saidPickup >= routeMarginKm - 1e-6) {
                        if (pickupStraightKm != null && !pickupPinMatches(pickupStraightKm, saidPickup)) {
                            // O ponto do mapa esta mais longe (em linha reta) do que a 99 diz pela rua: o endereco caiu errado
                            pinDoubtful = true
                        } else {
                            problems += String.format(br, "Busca real %.1f km (a $source dizia %.1f): passarela ou volta", pickupKm, saidPickup)
                            routeFailed = true
                        }
                    } else if (config.filterByPickupDistEnabled && pickupKm > config.maxPickupDistanceKm + PICKUP_REAL_TOLERANCE_KM) {
                        problems += String.format(br, "Busca real %.1f km (máx %.1f)", pickupKm, config.maxPickupDistanceKm)
                        routeFailed = true
                    }
                }
                // Desvio/passarela na perna da viagem (Embarque -> Destino): independe do GPS atual (roda tambem em corrida ativa).
                // Trava critica: se pickupApprox || dropoffApprox com linha reta coerente, NAO marcar dropPinDoubtful antes das
                // regras (maxTotalDistanceKm, Zona Proibida e R$/km) — adia para o final apenas se nenhum problema reprovar.
                if (!pinDoubtful && !dropPinDoubtful &&
                    saidRide != null && saidRide >= rideDetourMinCardKm &&
                    rideKm > saidRide * RIDE_DETOUR_RATIO && rideKm - saidRide >= routeMarginKm - 1e-6
                ) {
                    if (dropoffStraightKm != null && !dropoffPinMatches(dropoffStraightKm, saidRide)) {
                        dropPinDoubtful = true
                    } else if (dropoffApprox || pickupApprox) {
                        deferredApproxDropDoubtful = true
                    } else {
                        problems += String.format(br, "Viagem real %.1f km (a $source dizia %.1f): passarela ou volta", rideKm, saidRide)
                        routeFailed = true
                    }
                }
                // Fallback de desvio dividido entre busca e viagem (quando nenhuma perna isolada bate o piso, mas o total explode)
                val realTotal = pickupKm + rideKm
                val saidTotal = offer.totalDistanceKm ?: if (saidPickup != null && saidRide != null) saidPickup + saidRide else null
                if (problems.isEmpty() && !skipPickupPinCheck && !pinDoubtful && !dropPinDoubtful &&
                    !pickupApprox && !dropoffApprox &&
                    saidTotal != null && saidTotal >= totalDetourMinCardKm &&
                    realTotal > saidTotal * TOTAL_DETOUR_RATIO && realTotal - saidTotal >= totalDetourMarginKm - 1e-6
                ) {
                    val badPickupPin = saidPickup != null && pickupStraightKm != null && !pickupPinMatches(pickupStraightKm, saidPickup)
                    val badDropoffPin = saidRide != null && dropoffStraightKm != null && !dropoffPinMatches(dropoffStraightKm, saidRide)
                    when {
                        badPickupPin -> pinDoubtful = true
                        badDropoffPin -> dropPinDoubtful = true
                        else -> {
                            problems += String.format(br, "Rota real %.1f km (a $source dizia %.1f): passarela ou volta", realTotal, saidTotal)
                            routeFailed = true
                        }
                    }
                }
                if (!pinDoubtful && !dropPinDoubtful && config.filterByTotalDistEnabled && total > config.maxTotalDistanceKm + 0.5) {
                    problems += String.format(br, "KM Total real %.1f km (máx %.1f)", total, config.maxTotalDistanceKm)
                    routeFailed = true
                }
            }
            // Confere o trajeto real das 2 pernas contra zonas permitidas/proibidas (pega barreira de estacao/passarela)
            val effectivePickupPath = if (skipPickupPinCheck) emptyList() else pickupPath
            if (!pinDoubtful && !dropPinDoubtful && (effectivePickupPath.size >= 2 || ridePath.size >= 2)) {
                val zoneIssues = AreaEvaluator.routeZoneIssues(effectivePickupPath, ridePath, config, driverPoint)
                if (zoneIssues.isNotEmpty()) {
                    problems += zoneIssues
                    routeFailed = true
                }
            }
        }
        val netHourlyNow = if (config.useNetHourlyRate && (hourlyNow != null || (checkRoute && offerNow.hourlyRate != null))) {
            FuelCalculator.estimateForFilter(offerNow, config).takeIf { it.isNet }?.effectiveHourlyRate
        } else {
            null
        }
        if ((checkRoute || checkTime) && !pinDoubtful && !dropPinDoubtful) {
            val combinedPriceFailed = !NegotiationAdvisor.passesPriceRules(offerNow, config)
            val routePriceFailed = checkRoute && !NegotiationAdvisor.passesPriceRules(offerRouteOnly, config)
            val timeDelayExceeded = checkTime && est != null && extraTimeMin >= timeMarginMin - 1e-6
            val timePriceFailed = checkTime && combinedPriceFailed &&
                (!routePriceFailed || !NegotiationAdvisor.passesPriceRules(offerTimeOnly, config))
            if (routePriceFailed) {
                routeFailed = true
            }
            if (timeDelayExceeded || timePriceFailed) {
                timeFailed = true
                problems += buildString {
                    append(String.format(br, "Trânsito agora: %.0f min", minutes))
                    est?.let { append(String.format(br, " (a $source dizia %.0f)", it)) }
                    if (checkRoute && pickupKm != null && rideKm != null) {
                        val shownKm = (if (skipPickupPinCheck && saidPickup != null) saidPickup else pickupKm) + rideKm
                        append(String.format(br, " · %.1f km reais", shownKm))
                    }
                }
            } else if (routePriceFailed) {
                problems += buildString {
                    if (pickupKm != null && rideKm != null) {
                        val shownKm = (if (skipPickupPinCheck && saidPickup != null) saidPickup else pickupKm) + rideKm
                        append(String.format(br, "Trajeto real: %.1f km reais", shownKm))
                        offer.totalDistanceKm?.let { append(String.format(br, " (a $source dizia %.1f)", it)) }
                    } else {
                        append("Trajeto real abaixo das metas")
                    }
                }
            }
        }
        if (deferredApproxDropDoubtful && problems.isEmpty() && !pinDoubtful) {
            dropPinDoubtful = true
        }
        val resolvedAction = when {
            (routeFailed && routeAction == FilterConfig.TRAFFIC_ACTION_REJECT) ||
                (timeFailed && timeAction == FilterConfig.TRAFFIC_ACTION_REJECT) -> FilterConfig.TRAFFIC_ACTION_REJECT
            (routeFailed && routeAction == FilterConfig.TRAFFIC_ACTION_DECIDE) ||
                (timeFailed && timeAction == FilterConfig.TRAFFIC_ACTION_DECIDE) -> FilterConfig.TRAFFIC_ACTION_DECIDE
            else -> FilterConfig.TRAFFIC_ACTION_ACCEPT
        }
        val passes = resolvedAction == FilterConfig.TRAFFIC_ACTION_ACCEPT && problems.isEmpty()
        return Verdict(
            trafficMinutes = trafficMinutes,
            estimatedMinutes = est,
            hourlyNow = hourlyNow,
            passes = passes,
            offerNow = offerNow,
            realPickupKm = if (checkRoute) (if (skipPickupPinCheck) saidPickup ?: pickupKm else pickupKm) else null,
            realRideKm = if (checkRoute) rideKm else null,
            problems = problems,
            netHourlyNow = netHourlyNow,
            pickupPinDoubtful = pinDoubtful,
            saidPickupKm = saidPickup,
            dropoffPinDoubtful = dropPinDoubtful,
            effectiveMinutes = minutes,
            routeChecked = checkRoute,
            timeChecked = checkTime,
            saidRideKm = saidRide,
            dropoffWasApprox = dropoffApprox,
            routeFailed = routeFailed,
            timeFailed = timeFailed,
            resolvedAction = resolvedAction
        )
    }
}
