package com.ligeirinho.filtrocorridas.platforms

import kotlin.math.abs

/**
 * Extrator stateless puro em Kotlin para plataformas de entrega de cartao unico
 * (iFood Entregador, Keeta e futuros entregadores de familia DELIVERY_SINGLE_CARD).
 *
 * Garantias:
 * - Zero falso positivo em telas negativas (saldo, carteira, ganhos, historico, mapa ocioso, carregando).
 * - Separa valor principal R$ de adicionais (+R$, bonus, gorjeta, taxa extra) sem dupla contagem.
 * - Distancia em metros inteiros sem jamais somar total explicito com sub-trechos.
 * - Duracao em segundos inteiros: se ETA estiver ausente, hourlyRateReais e estritamente null.
 * - Pedidos agrupados (2 entregas / rota agrupada / dupla) preservados em orderCount sem virar parada de passageiro.
 * - ratingState sempre FieldState.NOT_APPLICABLE em entregas.
 */
class DeliverySingleCardExtractor : PlatformCardExtractor {

    override val supportedFamily: LayoutFamily = LayoutFamily.DELIVERY_SINGLE_CARD

    override fun extract(
        observation: PlatformScreenObservation,
        profile: PlatformProfile
    ): PlatformExtractionResult {
        val lines = observation.ocrLines
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })

        if (lines.isEmpty()) {
            return PlatformExtractionResult(
                profileId = profile.profileId,
                platformId = profile.platformId,
                completeness = ParseCompleteness.NON_OFFER,
                offers = emptyList(),
                isConfirmedNegativeScreen = false,
                reason = "empty_ocr"
            )
        }

        val foldedLines = lines.map { PlatformTextParsing.fold(it.text) }
        val joined = foldedLines.joinToString("\n")

        val hasPositiveCta = foldedLines.any { line ->
            OFFER_CTA_MARKERS.any { marker -> line == marker || line.startsWith("$marker ") || " $marker" in line }
        }
        val hasOfferHeader = foldedLines.any { line ->
            OFFER_HEADER_MARKERS.any { marker -> marker in line }
        }
        val hasHardNegative = HARD_NEGATIVE_SCREEN_MARKERS.any { marker -> marker in joined }
        val hasWalletOrHistory = WALLET_HISTORY_MARKERS.any { marker -> marker in joined }
        val hasIdleMap = IDLE_MAP_MARKERS.any { marker -> marker in joined }
        val hasLoading = LOADING_MARKERS.any { marker -> marker in joined }

        // 1. Telas negativas confirmadas (carteira, saldo, historico, ganhos, mapa ocioso, rota em andamento, cancelada).
        if (hasHardNegative) {
            return PlatformExtractionResult(
                profileId = profile.profileId,
                platformId = profile.platformId,
                completeness = ParseCompleteness.NON_OFFER,
                offers = emptyList(),
                isConfirmedNegativeScreen = true,
                reason = "confirmed_negative_screen"
            )
        }
        if ((hasWalletOrHistory || hasIdleMap) && !hasPositiveCta && !hasOfferHeader) {
            return PlatformExtractionResult(
                profileId = profile.profileId,
                platformId = profile.platformId,
                completeness = ParseCompleteness.NON_OFFER,
                offers = emptyList(),
                isConfirmedNegativeScreen = true,
                reason = if (hasWalletOrHistory) "wallet_or_history_screen" else "idle_map_screen"
            )
        }

        // 2. Tela de carregamento sem oferta legivel.
        val hasAnyPrice = lines.any { line ->
            val f = PlatformTextParsing.fold(line.text)
            !isBalanceOrHeaderLine(f) && PlatformTextParsing.extractMoneyMatches(line.text).isNotEmpty()
        }
        if (hasLoading && !hasAnyPrice) {
            return PlatformExtractionResult(
                profileId = profile.profileId,
                platformId = profile.platformId,
                completeness = ParseCompleteness.LOADING,
                offers = emptyList(),
                isConfirmedNegativeScreen = false,
                reason = "loading_screen"
            )
        }

        // 3. Sem sinais minimos de oferta (sem CTA nem cabecalho de oferta nem coleta/entrega estruturada).
        val hasStopAnchor = foldedLines.any { line ->
            PICKUP_MARKERS.any { it in line } || DROPOFF_MARKERS.any { it in line }
        }
        if (!hasPositiveCta && !hasOfferHeader && !hasStopAnchor) {
            return PlatformExtractionResult(
                profileId = profile.profileId,
                platformId = profile.platformId,
                completeness = ParseCompleteness.NON_OFFER,
                offers = emptyList(),
                isConfirmedNegativeScreen = hasWalletOrHistory || hasIdleMap,
                reason = "no_offer_structure"
            )
        }

        val payout = parsePayout(lines, profile.currencyCode)
        if (payout.primaryCents == null) {
            val completeness = if (payout.state == FieldState.CONFLICTING) {
                ParseCompleteness.AMBIGUOUS
            } else if (hasLoading) {
                ParseCompleteness.LOADING
            } else {
                ParseCompleteness.NON_OFFER
            }
            return PlatformExtractionResult(
                profileId = profile.profileId,
                platformId = profile.platformId,
                completeness = completeness,
                offers = emptyList(),
                isConfirmedNegativeScreen = false,
                reason = if (payout.state == FieldState.CONFLICTING) "conflicting_price" else "missing_price"
            )
        }

        val distance = parseDistance(lines)
        val duration = parseDuration(lines)
        val orderCount = parseStackedOrderCount(foldedLines)
        val stops = parseStops(lines, foldedLines)
        val explicitOrderId = parseOrderId(lines)

        val warnings = mutableListOf<String>()
        if (payout.hasUncertainAddOns) warnings.add("addon_inclusion_unknown")
        if (distance.source == DistanceSource.PARTIAL_ONLY && (distance.toPickupMeters != null || distance.deliveryMeters != null)) {
            warnings.add("partial_distance_only")
        }
        if (duration.source == DurationSource.NOT_PROVIDED) {
            warnings.add("duration_not_provided")
        }
        val dropoffPrecision = stops.lastOrNull { it.kind == StopKind.DROPOFF }?.address?.precision
        if (dropoffPrecision == AddressPrecision.REGION_HINT || dropoffPrecision == AddressPrecision.HIDDEN) {
            warnings.add("partial_or_hidden_destination")
        }

        val completeness = when {
            payout.state == FieldState.CONFLICTING -> ParseCompleteness.AMBIGUOUS
            distance.effectiveTotalMeters == null -> ParseCompleteness.PARTIAL_USABLE
            dropoffPrecision == AddressPrecision.HIDDEN -> ParseCompleteness.PARTIAL_USABLE
            else -> ParseCompleteness.COMPLETE
        }

        val cardBounds = OcrRect.boundingBox(lines.map { it.box }).let {
            if (it.isEmpty) observation.cropBounds else it
        }

        val offer = PlatformCardOffer(
            platformId = profile.platformId,
            exactPackage = observation.exactPackage,
            profileId = profile.profileId,
            domain = profile.domain,
            surface = OfferSurface.SINGLE_CARD,
            cardBounds = cardBounds,
            explicitOrderId = explicitOrderId,
            payout = payout,
            distance = distance,
            duration = duration,
            stops = stops,
            orderCount = orderCount,
            isStackedOrder = orderCount > 1,
            passengerRating = null,
            ratingState = FieldState.NOT_APPLICABLE,
            negotiation = null,
            completeness = completeness,
            cardIndex = 0,
            evidenceLines = lines,
            warnings = warnings
        )

        return PlatformExtractionResult(
            profileId = profile.profileId,
            platformId = profile.platformId,
            completeness = completeness,
            offers = listOf(offer),
            isConfirmedNegativeScreen = false
        )
    }

    private fun parsePayout(lines: List<OcrLine>, currencyCode: String): PayoutBreakdown {
        val mainCandidates = mutableListOf<Pair<OcrLine, Int>>()
        var bonusCents: Int? = null
        var tipCents: Int? = null
        var extraFeesCents: Int? = null
        var addOnsIncluded: Boolean? = null

        for (line in lines) {
            val folded = PlatformTextParsing.fold(line.text)
            if (isBalanceOrHeaderLine(folded)) continue
            if (PlatformTextParsing.isUnitRateOnly(line.text)) continue

            val matches = PlatformTextParsing.extractMoneyMatches(line.text)
            if (matches.isEmpty()) continue

            val lineSaysIncluded = INCLUDED_ADDON_MARKERS.any { it in folded }
            val lineSaysSeparate = SEPARATE_ADDON_MARKERS.any { it in folded }

            // Caso: "R$ 15,00 (inclui R$ 3,00 bonus)" ou "R$ 12,00 + R$ 3,00 bonus" na mesma linha
            if (matches.size >= 2 && !matches[0].hasPlusPrefix &&
                (matches[1].hasPlusPrefix || hasAddOnKeyword(folded))
            ) {
                mainCandidates.add(line to matches[0].cents)
                val addOnVal = matches[1].cents
                val targetBucket = classifyAddOnBucket(folded)
                when (targetBucket) {
                    AddOnBucket.TIP -> tipCents = (tipCents ?: 0) + addOnVal
                    AddOnBucket.EXTRA -> extraFeesCents = (extraFeesCents ?: 0) + addOnVal
                    AddOnBucket.BONUS -> bonusCents = (bonusCents ?: 0) + addOnVal
                }
                addOnsIncluded = when {
                    lineSaysIncluded -> true
                    lineSaysSeparate -> false
                    else -> addOnsIncluded
                }
                continue
            }

            for (m in matches) {
                val isAddOn = m.hasPlusPrefix || hasAddOnKeyword(folded)
                if (isAddOn) {
                    when (classifyAddOnBucket(folded)) {
                        AddOnBucket.TIP -> tipCents = (tipCents ?: 0) + m.cents
                        AddOnBucket.EXTRA -> extraFeesCents = (extraFeesCents ?: 0) + m.cents
                        AddOnBucket.BONUS -> bonusCents = (bonusCents ?: 0) + m.cents
                    }
                    addOnsIncluded = when {
                        lineSaysIncluded -> true
                        lineSaysSeparate -> false
                        else -> addOnsIncluded
                    }
                } else {
                    mainCandidates.add(line to m.cents)
                }
            }
        }

        if (mainCandidates.isEmpty()) {
            return PayoutBreakdown.MISSING.copy(currencyCode = currencyCode)
        }

        val distinctMainValues = mainCandidates.map { it.second }.distinct()
        val chosenMain = if (distinctMainValues.size == 1) {
            distinctMainValues.first()
        } else {
            // Desempate por destaque visual (maior altura de caixa OCR); se empatado sem hierarquia -> CONFLICTING.
            val sortedByHeight = mainCandidates.sortedByDescending { it.first.box.height }
            val top = sortedByHeight[0]
            val second = sortedByHeight[1]
            if (top.first.box.height >= (second.first.box.height * 1.25).toInt() && top.first.box.height > 0) {
                top.second
            } else {
                return PayoutBreakdown.CONFLICTING.copy(
                    bonusCents = bonusCents,
                    tipCents = tipCents,
                    extraFeesCents = extraFeesCents,
                    addOnsIncluded = addOnsIncluded,
                    currencyCode = currencyCode
                )
            }
        }

        val totalAddOns = (bonusCents ?: 0) + (tipCents ?: 0) + (extraFeesCents ?: 0)
        // Se adicionais sao garantidamente inclusos no total anunciado, derivamos base = total - adicionais (se positivo).
        // Se inclusao e desconhecida (null) ou separada (false), JAMAIS somamos ou fundimos adicionais no total/base.
        val derivedBase = if (addOnsIncluded == true && totalAddOns in 1 until chosenMain) {
            chosenMain - totalAddOns
        } else {
            chosenMain
        }

        return PayoutBreakdown(
            displayedTotalCents = chosenMain,
            baseCents = derivedBase,
            bonusCents = bonusCents,
            tipCents = tipCents,
            extraFeesCents = extraFeesCents,
            addOnsIncluded = if (totalAddOns > 0) addOnsIncluded else null,
            currencyCode = currencyCode,
            state = FieldState.OBSERVED
        )
    }

    private fun parseDistance(lines: List<OcrLine>): DistanceSpec {
        var explicitTotalMeters: Int? = null
        var toPickupMeters: Int? = null
        var deliveryMeters: Int? = null
        val unlabeledMeters = mutableListOf<Int>()

        for (line in lines) {
            val folded = PlatformTextParsing.fold(line.text)
            if (isBalanceOrHeaderLine(folded)) continue
            val distances = PlatformTextParsing.extractDistancesMeters(line.text)
            if (distances.isEmpty()) continue

            val isTotalLabel = TOTAL_DISTANCE_MARKERS.any { it in folded }
            val isPickupLabel = PICKUP_LEG_MARKERS.any { it in folded }
            val isDeliveryLabel = DELIVERY_LEG_MARKERS.any { it in folded }

            when {
                isTotalLabel -> {
                    explicitTotalMeters = distances.first()
                }
                isPickupLabel && isDeliveryLabel && distances.size >= 2 -> {
                    toPickupMeters = distances[0]
                    deliveryMeters = distances[1]
                }
                isPickupLabel -> {
                    if (toPickupMeters == null) toPickupMeters = distances.first()
                }
                isDeliveryLabel -> {
                    if (deliveryMeters == null) deliveryMeters = distances.first()
                }
                else -> {
                    unlabeledMeters.addAll(distances)
                }
            }
        }

        // Regra 1: Total explicito vence e JAMAIS e somado aos sub-trechos.
        if (explicitTotalMeters != null) {
            return DistanceSpec(
                totalMeters = explicitTotalMeters,
                toPickupMeters = toPickupMeters,
                deliveryMeters = deliveryMeters,
                source = DistanceSource.EXPLICIT_TOTAL,
                state = FieldState.OBSERVED
            )
        }

        // Regra 2: Ambos os trechos explicitos (coleta + entrega).
        if (toPickupMeters != null && deliveryMeters != null) {
            // Se houver uma distancia nao rotulada coerente com a soma, ela e o total explicito exibido no topo.
            val sum = toPickupMeters + deliveryMeters
            val matchingTotal = unlabeledMeters.firstOrNull { abs(it - sum) <= 250 }
            return if (matchingTotal != null) {
                DistanceSpec(
                    totalMeters = matchingTotal,
                    toPickupMeters = toPickupMeters,
                    deliveryMeters = deliveryMeters,
                    source = DistanceSource.EXPLICIT_TOTAL,
                    state = FieldState.OBSERVED
                )
            } else {
                DistanceSpec(
                    totalMeters = sum,
                    toPickupMeters = toPickupMeters,
                    deliveryMeters = deliveryMeters,
                    source = DistanceSource.SUM_OF_LEGS,
                    state = FieldState.DERIVED
                )
            }
        }

        // Regra 3: Apenas 1 trecho rotulado (ex.: "Ate a coleta: 800 m") + 1 distancia nao rotulada ->
        // se a nao rotulada for estritamente maior que o trecho de coleta e puder ser total, precisamos cautela.
        if (toPickupMeters != null && unlabeledMeters.isEmpty()) {
            return DistanceSpec(
                totalMeters = null,
                toPickupMeters = toPickupMeters,
                deliveryMeters = null,
                source = DistanceSource.PARTIAL_ONLY,
                state = FieldState.NOT_PROVIDED
            )
        }
        if (deliveryMeters != null && toPickupMeters == null && unlabeledMeters.isEmpty()) {
            return DistanceSpec(
                totalMeters = null,
                toPickupMeters = null,
                deliveryMeters = deliveryMeters,
                source = DistanceSource.PARTIAL_ONLY,
                state = FieldState.NOT_PROVIDED
            )
        }

        // Regra 4: Somente distancias nao rotuladas.
        return when (unlabeledMeters.size) {
            0 -> DistanceSpec.MISSING
            1 -> DistanceSpec(
                totalMeters = unlabeledMeters[0],
                toPickupMeters = toPickupMeters,
                deliveryMeters = deliveryMeters,
                source = DistanceSource.EXPLICIT_TOTAL,
                state = FieldState.OBSERVED
            )
            2 -> {
                val d0 = unlabeledMeters[0]
                val d1 = unlabeledMeters[1]
                DistanceSpec(
                    totalMeters = d0 + d1,
                    toPickupMeters = d0,
                    deliveryMeters = d1,
                    source = DistanceSource.SUM_OF_LEGS,
                    state = FieldState.DERIVED
                )
            }
            else -> {
                // 3+ distancias: verifica se a primeira e o total aproximado das demais (jamais somar total + trechos!).
                val first = unlabeledMeters[0]
                val restSum = unlabeledMeters.drop(1).sum()
                if (abs(first - restSum) <= 300) {
                    DistanceSpec(
                        totalMeters = first,
                        toPickupMeters = unlabeledMeters[1],
                        deliveryMeters = unlabeledMeters.drop(2).sum(),
                        source = DistanceSource.EXPLICIT_TOTAL,
                        state = FieldState.OBSERVED
                    )
                } else {
                    DistanceSpec(
                        totalMeters = first,
                        source = DistanceSource.EXPLICIT_TOTAL,
                        state = FieldState.OBSERVED
                    )
                }
            }
        }
    }

    private fun parseDuration(lines: List<OcrLine>): DurationSpec {
        var explicitTotalSec: Int? = null
        var pickupSec: Int? = null
        var deliverySec: Int? = null
        val unlabeledSec = mutableListOf<Int>()

        for (line in lines) {
            val folded = PlatformTextParsing.fold(line.text)
            if (isBalanceOrHeaderLine(folded)) continue
            val durations = PlatformTextParsing.extractDurationsSeconds(line.text)
            if (durations.isEmpty()) continue

            val isTotalLabel = TOTAL_DURATION_MARKERS.any { it in folded }
            val isPickupLabel = PICKUP_LEG_MARKERS.any { it in folded }
            val isDeliveryLabel = DELIVERY_LEG_MARKERS.any { it in folded }

            when {
                isTotalLabel -> explicitTotalSec = durations.first()
                isPickupLabel && isDeliveryLabel && durations.size >= 2 -> {
                    pickupSec = durations[0]
                    deliverySec = durations[1]
                }
                isPickupLabel -> if (pickupSec == null) pickupSec = durations.first()
                isDeliveryLabel -> if (deliverySec == null) deliverySec = durations.first()
                else -> unlabeledSec.addAll(durations)
            }
        }

        if (explicitTotalSec != null) {
            return DurationSpec(
                totalSeconds = explicitTotalSec,
                toPickupSeconds = pickupSec,
                deliverySeconds = deliverySec,
                source = DurationSource.EXPLICIT_TOTAL,
                state = FieldState.OBSERVED
            )
        }
        if (pickupSec != null && deliverySec != null) {
            return DurationSpec(
                totalSeconds = pickupSec + deliverySec,
                toPickupSeconds = pickupSec,
                deliverySeconds = deliverySec,
                source = DurationSource.SUM_OF_LEGS,
                state = FieldState.DERIVED
            )
        }
        if (unlabeledSec.size == 1) {
            return DurationSpec(
                totalSeconds = unlabeledSec[0],
                source = DurationSource.EXPLICIT_TOTAL,
                state = FieldState.OBSERVED
            )
        }
        if (unlabeledSec.size == 2) {
            return DurationSpec(
                totalSeconds = unlabeledSec[0] + unlabeledSec[1],
                toPickupSeconds = unlabeledSec[0],
                deliverySeconds = unlabeledSec[1],
                source = DurationSource.SUM_OF_LEGS,
                state = FieldState.DERIVED
            )
        }
        return DurationSpec.MISSING
    }

    private fun parseStackedOrderCount(foldedLines: List<String>): Int {
        var count = 1
        for (line in foldedLines) {
            val m = STACKED_COUNT_REGEX.find(line)
            if (m != null) {
                val n = m.groupValues[1].toIntOrNull()
                if (n != null && n in 2..10 && n > count) {
                    count = n
                }
            }
            if (STACKED_KEYWORD_MARKERS.any { it in line }) {
                if (count < 2) count = 2
            }
        }
        return count
    }

    private fun parseStops(lines: List<OcrLine>, foldedLines: List<String>): List<StopPoint> {
        val stops = mutableListOf<StopPoint>()
        var pickupIdx = 0
        var dropoffIdx = 0
        var idx = 0
        while (idx < lines.size) {
            val raw = lines[idx].text.trim()
            val folded = foldedLines[idx]

            val pickupPrefix = extractAfterPrefix(raw, folded, PICKUP_PREFIXES)
            if (pickupPrefix != null) {
                val value = pickupPrefix.ifBlank {
                    nextAddressLine(lines, foldedLines, idx + 1)?.also { idx++ }
                }
                if (!value.isNullOrBlank()) {
                    stops.add(
                        StopPoint(
                            kind = StopKind.PICKUP,
                            label = value,
                            address = PlatformTextParsing.classifyAddress(value),
                            orderIndex = pickupIdx++
                        )
                    )
                }
                idx++
                continue
            }

            val dropoffPrefix = extractAfterPrefix(raw, folded, DROPOFF_PREFIXES)
            if (dropoffPrefix != null) {
                val value = dropoffPrefix.ifBlank {
                    nextAddressLine(lines, foldedLines, idx + 1)?.also { idx++ }
                }
                if (!value.isNullOrBlank()) {
                    stops.add(
                        StopPoint(
                            kind = StopKind.DROPOFF,
                            label = null,
                            address = PlatformTextParsing.classifyAddress(value),
                            orderIndex = dropoffIdx++
                        )
                    )
                }
                idx++
                continue
            }
            idx++
        }
        return stops
    }

    private fun extractAfterPrefix(raw: String, folded: String, prefixes: List<String>): String? {
        for (p in prefixes) {
            if (folded == p || folded == "$p:") return ""
            if (folded.startsWith("$p:") || folded.startsWith("$p -") || folded.startsWith("$p ")) {
                val remainder = raw.substring(p.length).trimStart(':', '-', ' ', '·', '•')
                // Evita capturar frases de metadado puro como "Entrega dupla" ou "Coleta em 5 min"
                val remFold = PlatformTextParsing.fold(remainder)
                if (remFold.isEmpty()) return ""
                if (remFold in NON_ADDRESS_REMAINDERS) return null
                if (PlatformTextParsing.extractMoneyMatches(remainder).isNotEmpty()) return null
                // Se for apenas distancia/tempo ("3,4 km"), nao e endereco.
                if (isPureMetricText(remainder)) return null
                return remainder
            }
        }
        return null
    }

    private fun nextAddressLine(lines: List<OcrLine>, foldedLines: List<String>, nextIdx: Int): String? {
        if (nextIdx >= lines.size) return null
        val raw = lines[nextIdx].text.trim()
        val folded = foldedLines[nextIdx]
        if (raw.isEmpty()) return null
        if (OFFER_CTA_MARKERS.any { folded == it }) return null
        if (PlatformTextParsing.extractMoneyMatches(raw).isNotEmpty()) return null
        if (isPureMetricText(raw)) return null
        return raw
    }

    private fun isPureMetricText(text: String): Boolean {
        val stripped = text
            .replace(Regex("""~?\d+(?:[.,]\d+)?\s*(?:km|m|min|mins|h)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[·•\-|,:()\s]"""), "")
        return stripped.isEmpty()
    }

    private fun parseOrderId(lines: List<OcrLine>): String? {
        for (line in lines) {
            val m = ORDER_ID_REGEX.find(line.text)
            if (m != null) return m.groupValues[1].uppercase()
        }
        return null
    }

    private fun isBalanceOrHeaderLine(folded: String): Boolean =
        BALANCE_LINE_MARKERS.any { it in folded }

    private fun hasAddOnKeyword(folded: String): Boolean =
        TIP_MARKERS.any { it in folded } ||
            BONUS_MARKERS.any { it in folded } ||
            EXTRA_FEE_MARKERS.any { it in folded }

    private enum class AddOnBucket { BONUS, TIP, EXTRA }

    private fun classifyAddOnBucket(folded: String): AddOnBucket = when {
        TIP_MARKERS.any { it in folded } -> AddOnBucket.TIP
        EXTRA_FEE_MARKERS.any { it in folded } -> AddOnBucket.EXTRA
        else -> AddOnBucket.BONUS
    }

    companion object {
        private val OFFER_CTA_MARKERS = listOf(
            "aceitar", "aceitar rota", "aceitar entrega", "aceitar pedido",
            "recusar", "rejeitar", "deslize para aceitar"
        )
        private val OFFER_HEADER_MARKERS = listOf(
            "nova entrega", "nova rota", "novo pedido", "oferta de entrega",
            "rota disponivel", "rota agrupada", "entrega dupla", "2 entregas", "2 pedidos", "3 entregas"
        )
        private val HARD_NEGATIVE_SCREEN_MARKERS = listOf(
            "meus ganhos", "ganhos da semana", "ganhos do mes", "resumo financeiro",
            "extrato", "historico de entregas", "historico de rotas", "fazer repasse",
            "transferir saldo", "conta bancaria", "procurando pedidos", "aguardando pedidos",
            "voce esta disponivel", "ficar offline", "ficar indisponivel",
            "cheguei na coleta", "confirmar coleta", "confirmar entrega",
            "codigo de confirmacao", "pedido entregue", "finalizar entrega",
            "entrega cancelada", "pedido cancelado", "rota concluida", "oferta expirada",
            "termos de uso", "politica de privacidade"
        )
        private val WALLET_HISTORY_MARKERS = listOf(
            "saldo", "carteira", "ganhos", "repasse", "sacar", "historico", "extrato"
        )
        private val IDLE_MAP_MARKERS = listOf(
            "mapa de demanda", "regioes em alta", "zonas quentes", "voce esta online", "disponivel para entregas"
        )
        private val LOADING_MARKERS = listOf(
            "carregando", "aguarde", "buscando pedidos", "buscando entregas", "conectando"
        )
        private val BALANCE_LINE_MARKERS = listOf(
            "saldo", "carteira", "ganhos hoje", "ganhos do dia", "meus ganhos", "hoje:"
        )
        private val TIP_MARKERS = listOf("gorjeta", "tip", "caixinha")
        private val BONUS_MARKERS = listOf("bonus", "promocao", "dinamico", "incentivo", "pico", "turbo")
        private val EXTRA_FEE_MARKERS = listOf("taxa extra", "adicional", "extra", "chuva", "espera")
        private val INCLUDED_ADDON_MARKERS = listOf("incluso", "inclusa", "incluido", "incluida", "inclui", "ja incluso")
        private val SEPARATE_ADDON_MARKERS = listOf("alem do valor", "a parte", "separado", "nao incluso")

        private val TOTAL_DISTANCE_MARKERS = listOf("total", "percurso", "distancia total", "rota total", "trajeto total")
        private val TOTAL_DURATION_MARKERS = listOf("total", "tempo estimado", "duracao", "tempo total")
        private val PICKUP_LEG_MARKERS = listOf("ate a coleta", "ate coleta", "para coleta", "ate a loja", "ate o restaurante", "coleta:")
        private val DELIVERY_LEG_MARKERS = listOf("ate o cliente", "ate cliente", "ate entrega", "para entrega", "trecho entrega", "entrega:")

        private val PICKUP_MARKERS = listOf("coleta", "retirada", "restaurante", "loja", "mercado", "farmacia")
        private val DROPOFF_MARKERS = listOf("entrega", "destino", "cliente", "regiao", "bairro")

        private val PICKUP_PREFIXES = listOf("coleta 1", "coleta 2", "coleta", "retirada", "restaurante", "loja", "estabelecimento")
        private val DROPOFF_PREFIXES = listOf("entrega 1", "entrega 2", "entrega", "destino", "cliente", "regiao de entrega", "regiao", "bairro")
        private val NON_ADDRESS_REMAINDERS = setOf("dupla", "agrupada", "disponivel", "cancelada", "confirmada")

        private val STACKED_COUNT_REGEX = Regex("""\b(\d+)\s*(?:entregas|pedidos|coletas)\b""")
        private val STACKED_KEYWORD_MARKERS = listOf(
            "rota agrupada", "pedido agrupado", "entrega agrupada", "pedidos agrupados",
            "entregas agrupadas", "entrega dupla", "pedido duplo", "dupla", "combo",
            "multiplos pedidos", "2a entrega", "2o pedido", "segunda coleta", "segunda entrega"
        )
        private val ORDER_ID_REGEX = Regex("""(?:pedido|rota|id)\s*#?\s*([A-Z0-9]{3,12})|#([0-9]{3,8})\b""", RegexOption.IGNORE_CASE)
    }
}
