package com.ligeirinho.filtrocorridas.platforms

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Regiao vertical estritamente disjunta contendo apenas as linhas OCR de um unico cartao.
 * Nenhum OcrLine pode aparecer em dois CardRegions distintos.
 */
data class CardRegion(
    val index: Int,
    val bounds: OcrRect,
    val lines: List<OcrLine>,
    val isNegotiableExpanded: Boolean = false
)

/**
 * Segmentador puro em Kotlin para telas com lista de multiplos cartoes (ex.: inDrive).
 *
 * Segmenta List<OcrLine> em faixas verticais disjuntas ANTES de qualquer extracao de campos,
 * garantindo 0% de mistura de preco do cartao A com distancia/endereco do cartao B.
 */
object CardRegionSegmenter {

    private data class VisualRow(
        val lines: List<OcrLine>,
        val bounds: OcrRect,
        val joinedText: String,
        val foldedText: String,
        val primaryPricesCents: List<Int>,
        val hasCounterOfferRow: Boolean,
        val isCtaRow: Boolean,
        val isChromeRow: Boolean
    )

    fun segment(
        lines: List<OcrLine>,
        containerBounds: OcrRect
    ): List<CardRegion> {
        val nonEmpty = lines
            .filter { it.text.isNotBlank() && !it.box.isEmpty }
            .sortedWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })
        if (nonEmpty.isEmpty()) return emptyList()

        val rows = buildVisualRows(nonEmpty, containerBounds)
        val contentRows = rows.filter { !it.isChromeRow }
        if (contentRows.isEmpty()) return emptyList()

        // 1. Detecta tela expandida de cartao unico negociavel (inDrive):
        //    ex.: "Oferecer sua tarifa" + faixa horizontal de botoes de contraproposta ("R$ 22" "R$ 24" "R$ 26" ou "+R$ 2")
        //    ou "Aceitar por R$ 20,00" + contraproposta com no maximo 1 ancora de preco principal.
        if (isSingleNegotiableExpandedView(contentRows)) {
            val allLines = contentRows.flatMap { it.lines }
            return listOf(
                CardRegion(
                    index = 0,
                    bounds = OcrRect.boundingBox(allLines.map { it.box }),
                    lines = allLines,
                    isNegotiableExpanded = true
                )
            )
        }

        // 2. Segmentacao inicial por lacunas verticais (Y-gaps) entre linhas visuais.
        val containerH = containerBounds.height.takeIf { it > 0 }
            ?: (contentRows.last().bounds.bottom - contentRows.first().bounds.top).coerceAtLeast(1)
        val gaps = mutableListOf<Int>()
        for (i in 0 until contentRows.size - 1) {
            val gap = (contentRows[i + 1].bounds.top - contentRows[i].bounds.bottom).coerceAtLeast(0)
            gaps.add(gap)
        }
        val sortedSmallGaps = gaps.filter { it > 0 }.sorted()
        val medianIntraGap = if (sortedSmallGaps.isNotEmpty()) {
            sortedSmallGaps[sortedSmallGaps.size / 3] // percentil 33 representa espacamento interno tipico
        } else {
            16
        }
        val gapSplitThreshold = max(
            (containerH * 0.022).toInt().coerceAtLeast(28),
            (medianIntraGap * 2.1).toInt()
        )

        val initialGroups = mutableListOf<MutableList<VisualRow>>()
        var current = mutableListOf(contentRows[0])
        for (i in 0 until contentRows.size - 1) {
            val prev = contentRows[i]
            val next = contentRows[i + 1]
            val gap = (next.bounds.top - prev.bounds.bottom).coerceAtLeast(0)
            val splitAfterCta = prev.isCtaRow && !next.isCtaRow
            if (gap >= gapSplitThreshold || splitAfterCta) {
                initialGroups.add(current)
                current = mutableListOf(next)
            } else {
                current.add(next)
            }
        }
        initialGroups.add(current)

        // 3. Refinamento orientado por ancoras de preco: se um grupo ainda tiver >= 2 ancoras de preco principal
        //    (cartoes colados com espaco pequeno ou fonte ampliada), subdivide na fronteira mais limpa entre eles.
        val refinedGroups = mutableListOf<List<VisualRow>>()
        for (group in initialGroups) {
            refinedGroups.addAll(splitByPrimaryPriceAnchors(group))
        }

        // 4. Constroi CardRegions estritamente disjuntos em Y (sem jamais compartilhar linhas entre cartoes).
        val rawRegions = refinedGroups.mapIndexedNotNull { idx, grp ->
            val grpLines = grp.flatMap { it.lines }
            if (grpLines.isEmpty()) return@mapIndexedNotNull null
            val box = OcrRect.boundingBox(grpLines.map { it.box })
            if (box.isEmpty) return@mapIndexedNotNull null
            CardRegion(index = idx, bounds = box, lines = grpLines, isNegotiableExpanded = false)
        }.sortedBy { it.bounds.top }

        // Enforca fronteira nao sobreposta (garantia matematica de 0 sobreposicao vertical).
        val disjoint = mutableListOf<CardRegion>()
        for (region in rawRegions) {
            val prev = disjoint.lastOrNull()
            val adjustedBounds = if (prev != null && region.bounds.top < prev.bounds.bottom) {
                val clampedTop = min(prev.bounds.bottom, region.bounds.bottom)
                if (clampedTop >= region.bounds.bottom) continue
                region.bounds.copy(top = clampedTop)
            } else {
                region.bounds
            }
            disjoint.add(region.copy(index = disjoint.size, bounds = adjustedBounds))
        }
        return disjoint
    }

    private fun buildVisualRows(lines: List<OcrLine>, containerBounds: OcrRect): List<VisualRow> {
        val grouped = mutableListOf<MutableList<OcrLine>>()
        for (line in lines) {
            val target = grouped.lastOrNull { row ->
                val rowTop = row.minOf { it.box.top }
                val rowBottom = row.maxOf { it.box.bottom }
                val overlap = min(rowBottom, line.box.bottom) - max(rowTop, line.box.top)
                val minH = min(rowBottom - rowTop, line.box.height).coerceAtLeast(1)
                overlap.toDouble() / minH.toDouble() >= 0.45
            }
            if (target != null) {
                target.add(line)
            } else {
                grouped.add(mutableListOf(line))
            }
        }

        val containerTop = containerBounds.top
        val containerH = containerBounds.height.takeIf { it > 0 } ?: 1

        return grouped.map { rowLines ->
            val sortedRow = rowLines.sortedBy { it.box.left }
            val bounds = OcrRect.boundingBox(sortedRow.map { it.box })
            val joined = sortedRow.joinToString(" ") { it.text.trim() }
            val folded = PlatformTextParsing.fold(joined)

            val moneyMatches = sortedRow.flatMap { PlatformTextParsing.extractMoneyMatches(it.text) }
            val plusCount = moneyMatches.count { it.hasPlusPrefix }
            val nonPlusMoney = moneyMatches.filter { !it.hasPlusPrefix }

            // Linha de botoes rapidos de contraproposta: 2+ valores R$ lado a lado na mesma linha horizontal,
            // ou "+R$ 2  +R$ 4", ou "Oferecer R$ 24" (nao e ancora de cartao separado!).
            val isQuickOfferButtonsRow = (nonPlusMoney.size >= 2) ||
                (plusCount >= 1 && nonPlusMoney.isEmpty()) ||
                (COUNTER_OFFER_PREFIXES.any { folded.startsWith(it) } && moneyMatches.isNotEmpty())

            val primaryPrices = if (isQuickOfferButtonsRow || isChromeText(folded, bounds, containerTop, containerH)) {
                emptyList()
            } else {
                nonPlusMoney.map { it.cents }
            }

            val isCta = !isQuickOfferButtonsRow &&
                CTA_ROW_MARKERS.any { marker -> folded == marker || folded.startsWith("$marker ") }

            val isChrome = isChromeText(folded, bounds, containerTop, containerH) && primaryPrices.isEmpty()

            VisualRow(
                lines = sortedRow,
                bounds = bounds,
                joinedText = joined,
                foldedText = folded,
                primaryPricesCents = primaryPrices,
                hasCounterOfferRow = isQuickOfferButtonsRow,
                isCtaRow = isCta,
                isChromeRow = isChrome
            )
        }.sortedBy { it.bounds.top }
    }

    private fun isSingleNegotiableExpandedView(rows: List<VisualRow>): Boolean {
        val hasNegotiationCue = rows.any { row ->
            row.hasCounterOfferRow || NEGOTIATION_HEADER_MARKERS.any { it in row.foldedText }
        }
        if (!hasNegotiationCue) return false

        val primaryAnchorRows = rows.filter { it.primaryPricesCents.isNotEmpty() }
        if (primaryAnchorRows.isEmpty()) return false
        if (primaryAnchorRows.size == 1) return true

        // Caso comum na tela expandida da inDrive: preco hero ("R$ 20,00") no topo E botao "Aceitar por R$ 20,00" embaixo
        // com o MESMO valor! Isso e UM unico cartao negociavel, nao 2 cartoes.
        val distinctPrimaryPrices = primaryAnchorRows.flatMap { it.primaryPricesCents }.distinct()
        return distinctPrimaryPrices.size == 1
    }

    private fun splitByPrimaryPriceAnchors(group: List<VisualRow>): List<List<VisualRow>> {
        val anchorIndices = group.indices.filter { group[it].primaryPricesCents.isNotEmpty() }
        if (anchorIndices.size <= 1) return listOf(group)

        // Se ha duas ocorrencias do mesmo preco dentro do mesmo cartao (ex.: cabecalho "R$ 20,00" e botao "Aceitar por R$ 20,00"),
        // mantem como um unico cartao se nao houver outra linha de preco distinto nem outro endereco entre eles.
        if (anchorIndices.size == 2 &&
            group[anchorIndices[1]].foldedText.startsWith("aceitar por") &&
            group[anchorIndices[0]].primaryPricesCents == group[anchorIndices[1]].primaryPricesCents
        ) {
            return listOf(group)
        }

        val cutPoints = mutableListOf<Int>()
        for (k in 0 until anchorIndices.size - 1) {
            val a = anchorIndices[k]
            val b = anchorIndices[k + 1]
            if (b <= a + 1) {
                cutPoints.add(b)
                continue
            }
            // Preferencia 1: logo apos um botao CTA entre a e b.
            val ctaBetween = (a + 1 until b).lastOrNull { group[it].isCtaRow }
            if (ctaBetween != null && ctaBetween + 1 <= b) {
                cutPoints.add(ctaBetween + 1)
                continue
            }
            // Preferencia 2: maior lacuna vertical entre as linhas de a ate b
            // (>= garante que em empate de espacamento o corte fique logo antes do preco do proximo cartao).
            var bestSplit = b
            var bestGap = -1
            for (i in a until b) {
                val gap = (group[i + 1].bounds.top - group[i].bounds.bottom).coerceAtLeast(0)
                if (gap >= bestGap) {
                    bestGap = gap
                    bestSplit = i + 1
                }
            }
            cutPoints.add(bestSplit)
        }

        val result = mutableListOf<List<VisualRow>>()
        var start = 0
        for (cut in cutPoints.distinct().sorted()) {
            if (cut > start && cut < group.size) {
                result.add(group.subList(start, cut))
                start = cut
            }
        }
        if (start < group.size) {
            result.add(group.subList(start, group.size))
        }
        return result
    }

    private fun isChromeText(folded: String, bounds: OcrRect, containerTop: Int, containerH: Int): Boolean {
        val relTop = (bounds.top - containerTop).toDouble() / containerH.toDouble()
        val relBottom = (bounds.bottom - containerTop).toDouble() / containerH.toDouble()
        if (relTop < 0.14 && TOP_CHROME_MARKERS.any { folded == it || folded.startsWith("$it ") || it in folded }) {
            return true
        }
        if (relBottom > 0.88 && BOTTOM_NAV_MARKERS.any { folded == it || folded.split(' ').all { tok -> tok in BOTTOM_NAV_TOKENS } }) {
            return true
        }
        return false
    }

    private val TOP_CHROME_MARKERS = listOf(
        "solicitacoes de corrida", "solicitacoes", "pedidos disponiveis", "pedidos proximos",
        "filtrar", "modo motorista", "online", "corridas disponiveis"
    )
    private val BOTTOM_NAV_MARKERS = listOf(
        "corridas", "ganhos", "carteira", "perfil", "configuracoes", "corridas ganhos perfil"
    )
    private val BOTTOM_NAV_TOKENS = setOf("corridas", "pedidos", "ganhos", "carteira", "perfil", "conta", "menu")
    private val CTA_ROW_MARKERS = listOf("aceitar", "aceitar por", "recusar", "ocultar", "oferecer", "ofereca", "sugira", "ver detalhes")
    private val COUNTER_OFFER_PREFIXES = listOf("oferecer", "ofereca", "sugira", "propor", "contraproposta")
    private val NEGOTIATION_HEADER_MARKERS = listOf(
        "oferecer sua tarifa", "ofereca sua tarifa", "sugira sua tarifa",
        "oferecer tarifa", "sua tarifa", "contraproposta",
        "passageiro oferece", "aceitar por r$"
    )
}

/**
 * Extrator stateless puro em Kotlin para inDrive (sinet.startup.inDriver)
 * e listas de ofertas / cartoes negociaveis (familia MULTI_CARD_OFFER_LIST).
 *
 * - Segmenta em faixas disjuntas via CardRegionSegmenter ANTES de ler campos -> 0% mistura entre cartoes.
 * - Suporta tanto lista multi-cartao (2-5 propostas simultaneas) quanto cartao negociavel expandido.
 * - Distingue rigorosamente tarifa proposta pelo passageiro vs botoes de contraproposta (+R$ / Oferecer).
 */
class InDriveExtractor : PlatformCardExtractor {

    override val supportedFamily: LayoutFamily = LayoutFamily.MULTI_CARD_OFFER_LIST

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

        val foldedAll = lines.joinToString("\n") { PlatformTextParsing.fold(it.text) }

        val hasHardNegative = INDRIVE_HARD_NEGATIVE_MARKERS.any { it in foldedAll }
        val hasLoading = INDRIVE_LOADING_MARKERS.any { it in foldedAll }
        val hasAnyPrice = lines.any { PlatformTextParsing.extractMoneyMatches(it.text).isNotEmpty() }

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

        val regions = CardRegionSegmenter.segment(lines, observation.cropBounds)
        if (regions.isEmpty()) {
            return PlatformExtractionResult(
                profileId = profile.profileId,
                platformId = profile.platformId,
                completeness = ParseCompleteness.NON_OFFER,
                offers = emptyList(),
                isConfirmedNegativeScreen = false,
                reason = "no_card_regions"
            )
        }

        val offers = mutableListOf<PlatformCardOffer>()
        for (region in regions) {
            val extracted = extractSingleRegion(region, observation, profile)
            if (extracted != null) {
                offers.add(extracted)
            }
        }

        if (offers.isEmpty()) {
            val hasWalletMarker = INDRIVE_WALLET_MARKERS.any { it in foldedAll }
            return PlatformExtractionResult(
                profileId = profile.profileId,
                platformId = profile.platformId,
                completeness = ParseCompleteness.NON_OFFER,
                offers = emptyList(),
                isConfirmedNegativeScreen = hasWalletMarker,
                reason = if (hasWalletMarker) "wallet_or_history_screen" else "no_valid_cards"
            )
        }

        val overallCompleteness = when {
            offers.all { it.completeness == ParseCompleteness.COMPLETE } -> ParseCompleteness.COMPLETE
            offers.any { it.completeness == ParseCompleteness.COMPLETE || it.completeness == ParseCompleteness.PARTIAL_USABLE } ->
                ParseCompleteness.PARTIAL_USABLE
            else -> ParseCompleteness.AMBIGUOUS
        }

        return PlatformExtractionResult(
            profileId = profile.profileId,
            platformId = profile.platformId,
            completeness = overallCompleteness,
            offers = offers,
            isConfirmedNegativeScreen = false
        )
    }

    private fun extractSingleRegion(
        region: CardRegion,
        observation: PlatformScreenObservation,
        profile: PlatformProfile
    ): PlatformCardOffer? {
        val cardLines = region.lines
        if (cardLines.isEmpty()) return null

        val (payout, negotiation) = parseCardPayoutAndNegotiation(cardLines, region, profile.currencyCode, profile.extraPriceRegexes)
        // Sem preco confiavel (ex.: cartao parcialmente rolado onde o preco saiu da tela), nao fabricamos oferta.
        if (payout.primaryCents == null) return null

        val distance = parseCardDistance(cardLines, profile.extraDistanceRegexes)
        val duration = PlatformTextParsing.offerDuration(cardLines, profile.extraDurationRegexes)
        val rating = if (profile.capabilities.hasPassengerRating) parseCardRating(cardLines) else null
        val ratingState = when {
            !profile.capabilities.hasPassengerRating -> FieldState.NOT_APPLICABLE
            rating != null -> FieldState.OBSERVED
            else -> FieldState.NOT_PROVIDED
        }
        val stops = parseCardStops(cardLines)

        // Exige evidencia minima de oferta alem de apenas um numero R$ solto (distancia, endereco ou negociacao/CTA).
        val hasOfferEvidence = distance.effectiveTotalMeters != null ||
            distance.toPickupMeters != null ||
            stops.isNotEmpty() ||
            negotiation != null ||
            cardLines.any {
                val f = PlatformTextParsing.fold(it.text)
                "aceitar" in f || "oferecer" in f || "passageiro" in f
            }
        if (!hasOfferEvidence) return null

        val warnings = mutableListOf<String>()
        if (distance.effectiveTotalMeters == null) warnings.add("distance_missing_or_partial")
        if (duration.source == DurationSource.NOT_PROVIDED) warnings.add("duration_not_provided")
        if (stops.size < 2) warnings.add("partial_stops")

        val completeness = when {
            payout.state == FieldState.CONFLICTING -> ParseCompleteness.AMBIGUOUS
            distance.effectiveTotalMeters == null || stops.size < 2 -> ParseCompleteness.PARTIAL_USABLE
            else -> ParseCompleteness.COMPLETE
        }

        val surface = if (region.isNegotiableExpanded || negotiation != null) {
            OfferSurface.NEGOTIABLE_CARD
        } else {
            OfferSurface.MULTI_OFFER_LIST
        }

        return PlatformCardOffer(
            platformId = profile.platformId,
            exactPackage = observation.exactPackage,
            profileId = profile.profileId,
            domain = profile.domain,
            surface = surface,
            cardBounds = region.bounds,
            explicitOrderId = null,
            payout = payout,
            distance = distance,
            duration = duration,
            stops = stops,
            orderCount = 1,
            isStackedOrder = false,
            passengerRating = rating,
            ratingState = ratingState,
            negotiation = negotiation,
            completeness = completeness,
            cardIndex = region.index,
            evidenceLines = cardLines,
            warnings = warnings
        )
    }

    private fun parseCardPayoutAndNegotiation(
        cardLines: List<OcrLine>,
        region: CardRegion,
        currencyCode: String,
        profileExtraPriceRegexes: List<String> = emptyList()
    ): Pair<PayoutBreakdown, NegotiationSpec?> {
        // Agrupa por linha visual dentro do cartao para distinguir botoes rapidos horizontais ("R$ 22" "R$ 24" "R$ 26").
        val visualRows = groupIntoRows(cardLines)
        var acceptForPriceCents: Int? = null
        var passengerProposedCents: Int? = null
        var bidPriceCents: Int? = null
        var referencePriceCents: Int? = null
        val heroCandidates = mutableListOf<Pair<OcrLine, Int>>()
        val quickOfferOptions = mutableListOf<Int>()
        val incrementOptions = mutableListOf<Int>()
        var hasNegotiationCue = region.isNegotiableExpanded
        var seenOfferHeader = false

        for (row in visualRows) {
            val rowJoined = row.joinToString(" ") { it.text.trim() }
            val rowFolded = PlatformTextParsing.fold(rowJoined)

            if ("oferecer sua tarifa" in rowFolded || "ofereca sua tarifa" in rowFolded ||
                "sugira sua tarifa" in rowFolded || "contraproposta" in rowFolded ||
                "sua tarifa" in rowFolded
            ) {
                hasNegotiationCue = true
                seenOfferHeader = true
            }

            val rowMatches = row.flatMap { line ->
                PlatformTextParsing.extractMoneyMatchesWithExtras(line.text, profileExtraPriceRegexes).map { line to it }
            }
            if (rowMatches.isEmpty()) {
                if (rowFolded == "oferecer" || rowFolded.startsWith("oferecer ") ||
                    rowFolded == "ofereca" || rowFolded.startsWith("ofereca ") ||
                    rowFolded == "sugira" || rowFolded.startsWith("sugira ")
                ) {
                    hasNegotiationCue = true
                }
                continue
            }

            // 0. Fabrica 704 (#listTripBidOffer): "Valor do Lance" prevalece sobre "Valor de referencia".
            if ("valor do lance" in rowFolded) {
                val first = rowMatches.firstOrNull { !it.second.hasPlusPrefix }
                if (first != null) {
                    bidPriceCents = first.second.cents
                    hasNegotiationCue = true
                }
                continue
            }
            if ("valor de referencia" in rowFolded) {
                val first = rowMatches.firstOrNull { !it.second.hasPlusPrefix }
                if (first != null) {
                    referencePriceCents = first.second.cents
                }
                continue
            }

            // 1. "Aceitar por R$ 20,00" -> tarifa proposta pelo passageiro!
            if ("aceitar por" in rowFolded) {
                val first = rowMatches.firstOrNull { !it.second.hasPlusPrefix }
                if (first != null) {
                    acceptForPriceCents = first.second.cents
                    hasNegotiationCue = true
                }
                continue
            }

            // 2. "Passageiro oferece R$ 18,00" -> tarifa proposta pelo passageiro!
            if ("passageiro oferece" in rowFolded || "oferta do passageiro" in rowFolded) {
                val first = rowMatches.firstOrNull { !it.second.hasPlusPrefix }
                if (first != null) {
                    passengerProposedCents = first.second.cents
                    hasNegotiationCue = true
                }
                continue
            }

            // 3. Incrementos de contraproposta ("+R$ 2", "+R$ 4") -> NUNCA substituir tarifa do passageiro!
            if (rowMatches.all { it.second.hasPlusPrefix }) {
                incrementOptions.addAll(rowMatches.map { it.second.cents })
                hasNegotiationCue = true
                continue
            }

            // 4. Botao explicito "Oferecer R$ 24,00" ou linha horizontal com 2+ botoes de contraproposta ("R$ 22" "R$ 24" "R$ 26").
            val nonPlus = rowMatches.filter { !it.second.hasPlusPrefix }
            val pluses = rowMatches.filter { it.second.hasPlusPrefix }
            if (pluses.isNotEmpty()) {
                incrementOptions.addAll(pluses.map { it.second.cents })
                hasNegotiationCue = true
            }
            if (nonPlus.size >= 2 || rowFolded.startsWith("oferecer") || rowFolded.startsWith("ofereca") ||
                rowFolded.startsWith("sugira") || rowFolded.startsWith("propor") ||
                (seenOfferHeader && (heroCandidates.isNotEmpty() || acceptForPriceCents != null || passengerProposedCents != null))
            ) {
                quickOfferOptions.addAll(nonPlus.map { it.second.cents })
                hasNegotiationCue = true
                continue
            }

            // 5. Preco principal do cartao.
            for ((line, match) in nonPlus) {
                heroCandidates.add(line to match.cents)
            }
        }

        val resolvedPrimaryCents = acceptForPriceCents
            ?: passengerProposedCents
            ?: bidPriceCents
            ?: heroCandidates.maxByOrNull { it.first.box.height }?.second
            ?: referencePriceCents

        if (resolvedPrimaryCents == null) {
            return PayoutBreakdown.MISSING.copy(currencyCode = currencyCode) to null
        }

        val payout = PayoutBreakdown(
            displayedTotalCents = resolvedPrimaryCents,
            baseCents = resolvedPrimaryCents,
            currencyCode = currencyCode,
            state = FieldState.OBSERVED
        )

        val negotiation = if (hasNegotiationCue || quickOfferOptions.isNotEmpty() || incrementOptions.isNotEmpty()) {
            NegotiationSpec(
                passengerOfferCents = resolvedPrimaryCents,
                quickOfferOptionsCents = quickOfferOptions.distinct().sorted(),
                incrementOptionsCents = incrementOptions.distinct().sorted(),
                isEditable = hasNegotiationCue,
                state = FieldState.OBSERVED
            )
        } else {
            null
        }
        return payout to negotiation
    }

    private fun parseCardDistance(
        cardLines: List<OcrLine>,
        extraDistanceRegexes: List<String> = emptyList()
    ): DistanceSpec {
        var explicitTotal: Int? = null
        var toPickup: Int? = null
        var rideDist: Int? = null
        val unlabeled = mutableListOf<Int>()

        for (line in cardLines) {
            val folded = PlatformTextParsing.fold(line.text)
            val dists = PlatformTextParsing.extractDistancesMetersWithExtras(line.text, extraDistanceRegexes)
            if (dists.isEmpty()) continue

            when {
                "total" in folded -> explicitTotal = dists.first()
                ("embarque" in folded || "ate voce" in folded || "ate o passageiro" in folded ||
                    "distancia ate" in folded || "estimativa (cliente)" in folded) -> {
                    if (toPickup == null) toPickup = dists.first()
                }
                ("corrida" in folded || "viagem" in folded || "destino" in folded ||
                    "trajeto" in folded || "estimativa (viagem)" in folded) -> {
                    if (rideDist == null) rideDist = dists.first()
                }
                else -> unlabeled.addAll(dists)
            }
        }

        if (explicitTotal != null) {
            return DistanceSpec(
                totalMeters = explicitTotal,
                toPickupMeters = toPickup,
                deliveryMeters = rideDist,
                source = DistanceSource.EXPLICIT_TOTAL,
                state = FieldState.OBSERVED
            )
        }
        if (toPickup != null && rideDist != null) {
            return DistanceSpec(
                totalMeters = toPickup + rideDist,
                toPickupMeters = toPickup,
                deliveryMeters = rideDist,
                source = DistanceSource.SUM_OF_LEGS,
                state = FieldState.DERIVED
            )
        }
        if (toPickup != null && unlabeled.isEmpty()) {
            return DistanceSpec(
                totalMeters = null,
                toPickupMeters = toPickup,
                deliveryMeters = null,
                source = DistanceSource.PARTIAL_ONLY,
                state = FieldState.NOT_PROVIDED
            )
        }
        if (toPickup != null && unlabeled.size == 1) {
            return DistanceSpec(
                totalMeters = toPickup + unlabeled[0],
                toPickupMeters = toPickup,
                deliveryMeters = unlabeled[0],
                source = DistanceSource.SUM_OF_LEGS,
                state = FieldState.DERIVED
            )
        }
        return when (unlabeled.size) {
            0 -> DistanceSpec.MISSING
            1 -> DistanceSpec(
                totalMeters = unlabeled[0],
                source = DistanceSource.EXPLICIT_TOTAL,
                state = FieldState.OBSERVED
            )
            2 -> DistanceSpec(
                totalMeters = unlabeled[0] + unlabeled[1],
                toPickupMeters = unlabeled[0],
                deliveryMeters = unlabeled[1],
                source = DistanceSource.SUM_OF_LEGS,
                state = FieldState.DERIVED
            )
            else -> {
                val first = unlabeled[0]
                val restSum = unlabeled.drop(1).sum()
                if (abs(first - restSum) <= 300) {
                    DistanceSpec(
                        totalMeters = first,
                        toPickupMeters = unlabeled[1],
                        deliveryMeters = unlabeled.drop(2).sum(),
                        source = DistanceSource.EXPLICIT_TOTAL,
                        state = FieldState.OBSERVED
                    )
                } else {
                    DistanceSpec(
                        totalMeters = unlabeled[0] + unlabeled[1],
                        toPickupMeters = unlabeled[0],
                        deliveryMeters = unlabeled[1],
                        source = DistanceSource.SUM_OF_LEGS,
                        state = FieldState.DERIVED
                    )
                }
            }
        }
    }

    private fun parseCardRating(cardLines: List<OcrLine>): Double? {
        for (line in cardLines) {
            val r = PlatformTextParsing.extractPassengerRating(line.text)
            if (r != null) return r
        }
        return null
    }

    private fun parseCardStops(cardLines: List<OcrLine>): List<StopPoint> {
        val addressCandidates = mutableListOf<String>()
        for (line in cardLines) {
            val raw = line.text.trim()
            val folded = PlatformTextParsing.fold(raw)
            if (raw.length < 4) continue
            if (PlatformTextParsing.extractMoneyMatches(raw).isNotEmpty()) continue
            if (isNonAddressCardLine(raw, folded)) continue
            if (looksLikeAddressLine(raw, folded)) {
                addressCandidates.add(stripStopPrefix(raw))
            }
        }
        if (addressCandidates.isEmpty()) return emptyList()
        if (addressCandidates.size == 1) {
            return listOf(
                StopPoint(
                    kind = StopKind.PICKUP,
                    address = PlatformTextParsing.classifyAddress(addressCandidates[0]),
                    orderIndex = 0
                )
            )
        }
        val stops = mutableListOf<StopPoint>()
        addressCandidates.forEachIndexed { idx, addr ->
            val kind = when (idx) {
                0 -> StopKind.PICKUP
                addressCandidates.lastIndex -> StopKind.DROPOFF
                else -> StopKind.INTERMEDIATE_STOP
            }
            stops.add(
                StopPoint(
                    kind = kind,
                    address = PlatformTextParsing.classifyAddress(addr),
                    orderIndex = idx
                )
            )
        }
        return stops
    }

    private fun isNonAddressCardLine(raw: String, folded: String): Boolean {
        if (NON_ADDRESS_CARD_MARKERS.any { folded == it || folded.startsWith("$it ") }) return true
        if (PlatformTextParsing.extractPassengerRating(raw) != null && !ADDRESS_HINT_REGEX.containsMatchIn(folded)) return true
        val strippedMetrics = raw
            .replace(Regex("""~?\d+(?:[.,]\d+)?\s*(?:km|m|min|mins|h)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[·•\-|,:()\s]"""), "")
        if (strippedMetrics.isEmpty()) return true
        return false
    }

    private fun looksLikeAddressLine(raw: String, folded: String): Boolean {
        if (ADDRESS_HINT_REGEX.containsMatchIn(folded)) return true
        if (',' in raw && raw.any { it.isDigit() }) return true
        if (" - " in raw && raw.length >= 8) return true
        if (folded.startsWith("embarque:") || folded.startsWith("destino:") ||
            folded.startsWith("origem:") || folded.startsWith("partida:")
        ) return true
        return false
    }

    private fun stripStopPrefix(raw: String): String {
        val prefixes = listOf("Embarque:", "Origem:", "Partida:", "Destino:", "Para:", "De:")
        for (p in prefixes) {
            if (raw.startsWith(p, ignoreCase = true)) {
                return raw.substring(p.length).trim()
            }
        }
        return raw
    }

    private fun groupIntoRows(lines: List<OcrLine>): List<List<OcrLine>> {
        val sorted = lines.sortedWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })
        val rows = mutableListOf<MutableList<OcrLine>>()
        for (line in sorted) {
            val target = rows.lastOrNull { row ->
                val top = row.minOf { it.box.top }
                val bottom = row.maxOf { it.box.bottom }
                val overlap = min(bottom, line.box.bottom) - max(top, line.box.top)
                val minH = min(bottom - top, line.box.height).coerceAtLeast(1)
                overlap.toDouble() / minH.toDouble() >= 0.45
            }
            if (target != null) target.add(line) else rows.add(mutableListOf(line))
        }
        return rows.map { it.sortedBy { l -> l.box.left } }
    }

    companion object {
        private val INDRIVE_HARD_NEGATIVE_MARKERS = listOf(
            "meus ganhos", "minhas viagens", "historico de viagens", "historico",
            "nenhuma solicitacao", "sem corridas no momento", "procurando corridas",
            "procurando pedidos", "estou aqui", "comecar a viagem", "viagem concluida",
            "oferta enviada", "voce ofereceu",
            "a caminho do passageiro", "cheguei ao local", "iniciar corrida", "finalizar corrida",
            "corrida cancelada", "corrida concluida", "modo passageiro", "configuracoes"
        )
        private val INDRIVE_WALLET_MARKERS = listOf("saldo", "carteira", "ganhos", "extrato", "recarga")
        private val INDRIVE_LOADING_MARKERS = listOf("carregando", "atualizando solicitacoes", "aguarde")

        private val NON_ADDRESS_CARD_MARKERS = listOf(
            "aceitar", "recusar", "oferecer", "ofereca", "sugira", "ocultar", "dinheiro", "pix", "cartao",
            "contraproposta", "passageiro", "oferecer sua tarifa", "ofereca sua tarifa",
            "sugira sua tarifa", "sua tarifa", "ver detalhes"
        )
        private val ADDRESS_HINT_REGEX = Regex(
            """\b(?:rua|r\.|av\.?|avenida|travessa|alameda|estrada|rodovia|praca|largo|bairro|centro|vila|jardim|parque|shopping|terminal|aeroporto|estacao)\b""",
            RegexOption.IGNORE_CASE
        )
    }
}

/**
 * Extrator base stateless para plataformas regionais / white-label de cartao unico
 * (Urbano Norte, Lady Driver, Machine, Fabrica 704) — mantido somente leitura e pronto para amostras reais.
 */
class WhiteLabelRideExtractor : PlatformCardExtractor {
    override val supportedFamily: LayoutFamily = LayoutFamily.WHITE_LABEL_RIDE_CARD

    private val delegate = InDriveExtractor()

    override fun extract(
        observation: PlatformScreenObservation,
        profile: PlatformProfile
    ): PlatformExtractionResult {
        val result = delegate.extract(observation, profile)
        val bundleRegex = MULTI_RIDE_BUNDLE_REGEX
        fun annotateBundle(offer: PlatformCardOffer): PlatformCardOffer {
            val bundleCount = offer.evidenceLines.firstNotNullOfOrNull { line ->
                val f = PlatformTextParsing.fold(line.text)
                bundleRegex.find(f)?.groupValues?.get(1)?.toIntOrNull()
            } ?: return offer
            val warn = "Pacote com $bundleCount viagens (valor total do pacote)"
            return offer.copy(
                orderCount = bundleCount,
                isStackedOrder = true,
                warnings = (offer.warnings + warn).distinct()
            )
        }
        if (profile.platformId == PlatformId.FABRICA704_WL && result.offers.size >= 2) {
            return result.copy(
                offers = result.offers.map { annotateBundle(it.copy(surface = OfferSurface.MULTI_OFFER_LIST)) }
            )
        }
        return result.copy(
            offers = result.offers.take(1).map { annotateBundle(it.copy(surface = OfferSurface.SINGLE_CARD)) }
        )
    }

    companion object {
        private val MULTI_RIDE_BUNDLE_REGEX = Regex("""\b([2-9]|[1-9]\d)\s+viagens\b""")
    }
}
