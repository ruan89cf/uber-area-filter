package com.ligeirinho.filtrocorridas.platforms

import kotlin.math.abs

/**
 * Chave composta de identidade de um cartao somente leitura ativo na tela.
 * Preco e ETA sao revisoes possiveis do mesmo cartao e NAO fazem parte da chave.
 */
data class OfferCardKey(
    val sessionGen: Long,
    val windowId: Int,
    val exactPackage: String,
    val profileId: String,
    val explicitOrderId: String?,
    val routeAnchor: String,
    val cardSlotBucket: Int
)

enum class OfferCardEventType {
    NEW_OFFER,
    UPDATED_PRICE,
    UPDATED_ENRICHED
}

data class TrackedPlatformCard(
    val instanceId: Long,
    val key: OfferCardKey,
    val offer: PlatformCardOffer,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val revision: Int
)

data class OfferCardEvent(
    val type: OfferCardEventType,
    val instanceId: Long,
    val card: TrackedPlatformCard,
    val previousOffer: PlatformCardOffer? = null
)

data class DedupFrameDecision(
    val activeCards: List<TrackedPlatformCard>,
    val events: List<OfferCardEvent>,
    val shouldShowOverlay: Boolean,
    val shouldHideOverlay: Boolean,
    val clearedInstanceIds: List<Long>,
    val suspendedByEmptyOrFailure: Boolean
)

/**
 * Maquina de estados pura em Kotlin para deduplicacao e ciclo de vida de cartoes somente leitura.
 *
 * Contratos garantidos:
 * (a) Alteracao de preco em centavos (>= 5 centavos) atualiza o mesmo cartao in-place (mesmo instanceId).
 * (b) Evolucao progressiva (quadro sem ETA -> quadro com ETA, ou parcial -> completo) atualiza in-place.
 * (c) Reset imediato em tela negativa confirmada, mudanca de janela/pacote/geracao ou >= 2 quadros validos ausentes.
 * (d) Oferta identica que retorna apos desaparecimento confirmado e emitida como NOVA oferta (novo instanceId).
 * (e) Falha isolada de OCR ou quadro vazio oculta o overlay sem destruir a identidade nem gerar duplicata no retorno.
 */
class OfferObservationDedup(
    private val priceUpdateThresholdCents: Int = DEFAULT_PRICE_UPDATE_THRESHOLD_CENTS,
    private val absentFramesToExpire: Int = DEFAULT_ABSENT_FRAMES_TO_EXPIRE,
    private val slotBucketHeightPx: Int = DEFAULT_SLOT_BUCKET_HEIGHT_PX
) {
    private data class ActiveEntry(
        var tracked: TrackedPlatformCard,
        var consecutiveAbsentValidFrames: Int = 0
    )

    private var nextInstanceId: Long = 1L
    private var activeSessionGen: Long? = null
    private var activeWindowId: Int? = null
    private var activeExactPackage: String? = null
    private val entries = LinkedHashMap<OfferCardKey, ActiveEntry>()

    fun activeCardsSnapshot(): List<TrackedPlatformCard> = entries.values.map { it.tracked }

    fun resetAll(): List<Long> {
        val cleared = entries.values.map { it.tracked.instanceId }
        entries.clear()
        return cleared
    }

    fun onWindowLost(): List<Long> {
        activeWindowId = null
        activeExactPackage = null
        return resetAll()
    }

    fun processFrame(
        observation: PlatformScreenObservation,
        extraction: PlatformExtractionResult
    ): DedupFrameDecision {
        val clearedIds = mutableListOf<Long>()

        // 1. Troca de geracao, janela ou pacote exato -> reset imediato.
        val contextChanged = activeSessionGen != null && (
            activeSessionGen != observation.sessionGen ||
                activeWindowId != observation.windowId ||
                activeExactPackage != observation.exactPackage
            )
        if (contextChanged) {
            clearedIds.addAll(resetAll())
        }
        activeSessionGen = observation.sessionGen
        activeWindowId = observation.windowId
        activeExactPackage = observation.exactPackage

        // 2. Tela negativa confirmada -> encerra imediatamente todas as identidades ativas.
        if (extraction.isConfirmedNegativeScreen) {
            clearedIds.addAll(resetAll())
            return DedupFrameDecision(
                activeCards = emptyList(),
                events = emptyList(),
                shouldShowOverlay = false,
                shouldHideOverlay = true,
                clearedInstanceIds = clearedIds,
                suspendedByEmptyOrFailure = false
            )
        }

        // 3. Falha isolada de OCR, oclusao, captura vazia ou tela carregando:
        //    oculta visualmente o cartao sem incrementar ausencia nem apagar identidade (zero duplicata ao voltar).
        val isIsolatedFailureOrEmpty = observation.quality == ObservationQuality.EMPTY ||
            observation.quality == ObservationQuality.SECURE_OR_FAILED ||
            observation.quality == ObservationQuality.OCCLUDED ||
            extraction.completeness == ParseCompleteness.LOADING ||
            (observation.ocrLines.isEmpty() && extraction.offers.isEmpty())

        if (isIsolatedFailureOrEmpty) {
            return DedupFrameDecision(
                activeCards = entries.values.map { it.tracked },
                events = emptyList(),
                shouldShowOverlay = false,
                shouldHideOverlay = true,
                clearedInstanceIds = clearedIds,
                suspendedByEmptyOrFailure = true
            )
        }

        // 4. Quadro valido com 0 ofertas (nao-oferta sem confirmacao negativa explicita):
        //    conta ausencia consecutiva e expira ao atingir >= 2 quadros validos ausentes.
        if (extraction.offers.isEmpty()) {
            val it = entries.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next().value
                entry.consecutiveAbsentValidFrames += 1
                if (entry.consecutiveAbsentValidFrames >= absentFramesToExpire) {
                    clearedIds.add(entry.tracked.instanceId)
                    it.remove()
                }
            }
            return DedupFrameDecision(
                activeCards = entries.values.map { it.tracked },
                events = emptyList(),
                shouldShowOverlay = false,
                shouldHideOverlay = true,
                clearedInstanceIds = clearedIds,
                suspendedByEmptyOrFailure = false
            )
        }

        // 5. Quadro valido com >= 1 oferta.
        val events = mutableListOf<OfferCardEvent>()
        val matchedKeys = HashSet<OfferCardKey>()
        val nowMs = observation.monotonicMs

        for (offer in extraction.offers) {
            val computedKey = buildKey(observation, offer)
            val existingPair = findMatchingEntry(computedKey, offer, matchedKeys)

            if (existingPair == null) {
                val tracked = TrackedPlatformCard(
                    instanceId = nextInstanceId++,
                    key = computedKey,
                    offer = offer,
                    firstSeenMs = nowMs,
                    lastSeenMs = nowMs,
                    revision = 1
                )
                entries[computedKey] = ActiveEntry(tracked = tracked, consecutiveAbsentValidFrames = 0)
                matchedKeys.add(computedKey)
                events.add(OfferCardEvent(OfferCardEventType.NEW_OFFER, tracked.instanceId, tracked))
            } else {
                val (existingKey, entry) = existingPair
                matchedKeys.add(existingKey)
                entry.consecutiveAbsentValidFrames = 0
                val prevOffer = entry.tracked.offer

                val priceChanged = hasPriceUpdate(prevOffer, offer)
                val enriched = isProgressiveUpgrade(prevOffer, offer)

                when {
                    priceChanged -> {
                        val updated = entry.tracked.copy(
                            offer = offer,
                            lastSeenMs = nowMs,
                            revision = entry.tracked.revision + 1
                        )
                        entry.tracked = updated
                        events.add(OfferCardEvent(OfferCardEventType.UPDATED_PRICE, updated.instanceId, updated, prevOffer))
                    }
                    enriched -> {
                        val updated = entry.tracked.copy(
                            offer = offer,
                            lastSeenMs = nowMs,
                            revision = entry.tracked.revision + 1
                        )
                        entry.tracked = updated
                        events.add(OfferCardEvent(OfferCardEventType.UPDATED_ENRICHED, updated.instanceId, updated, prevOffer))
                    }
                    else -> {
                        entry.tracked = entry.tracked.copy(lastSeenMs = nowMs)
                    }
                }
            }
        }

        // Cartoes ativos nao vistos neste quadro valido acumulam contagem de ausencia.
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val (key, entry) = it.next()
            if (key !in matchedKeys) {
                entry.consecutiveAbsentValidFrames += 1
                if (entry.consecutiveAbsentValidFrames >= absentFramesToExpire) {
                    clearedIds.add(entry.tracked.instanceId)
                    it.remove()
                }
            }
        }

        val visibleNow = entries.entries
            .filter { it.key in matchedKeys }
            .map { it.value.tracked }

        return DedupFrameDecision(
            activeCards = visibleNow,
            events = events,
            shouldShowOverlay = visibleNow.isNotEmpty(),
            shouldHideOverlay = visibleNow.isEmpty(),
            clearedInstanceIds = clearedIds,
            suspendedByEmptyOrFailure = false
        )
    }

    private fun buildKey(observation: PlatformScreenObservation, offer: PlatformCardOffer): OfferCardKey {
        val routeAnchor = buildRouteAnchor(offer)
        val slotBucket = when {
            offer.explicitOrderId != null -> 0
            offer.surface == OfferSurface.SINGLE_CARD || offer.surface == OfferSurface.NEGOTIABLE_CARD -> 0
            else -> if (slotBucketHeightPx > 0 && !offer.cardBounds.isEmpty) {
                offer.cardBounds.centerY / slotBucketHeightPx
            } else {
                offer.cardIndex
            }
        }
        return OfferCardKey(
            sessionGen = observation.sessionGen,
            windowId = observation.windowId,
            exactPackage = observation.exactPackage,
            profileId = offer.profileId,
            explicitOrderId = offer.explicitOrderId,
            routeAnchor = routeAnchor,
            cardSlotBucket = slotBucket
        )
    }

    private fun buildRouteAnchor(offer: PlatformCardOffer): String {
        val pickup = offer.pickupSummary?.let { PlatformTextParsing.normalizeAnchor(it) }.orEmpty()
        val dropoff = offer.dropoffSummary?.let { PlatformTextParsing.normalizeAnchor(it) }.orEmpty()
        if (pickup.isNotEmpty() || dropoff.isNotEmpty()) {
            return "$pickup->$dropoff|n=${offer.orderCount}"
        }
        val distBucket = offer.distance.effectiveTotalMeters?.let { (it / 200) * 200 } ?: -1
        return "dist=$distBucket|n=${offer.orderCount}|idx=${offer.cardIndex}"
    }

    private fun findMatchingEntry(
        computedKey: OfferCardKey,
        offer: PlatformCardOffer,
        alreadyMatched: Set<OfferCardKey>
    ): Pair<OfferCardKey, ActiveEntry>? {
        val direct = entries[computedKey]
        if (direct != null && computedKey !in alreadyMatched) {
            return computedKey to direct
        }
        // Correspondencia por explicitOrderId no mesmo contexto (sobrevive a rolagem).
        if (offer.explicitOrderId != null) {
            for ((k, v) in entries) {
                if (k in alreadyMatched) continue
                if (k.sessionGen == computedKey.sessionGen &&
                    k.windowId == computedKey.windowId &&
                    k.exactPackage == computedKey.exactPackage &&
                    k.profileId == computedKey.profileId &&
                    k.explicitOrderId == offer.explicitOrderId
                ) {
                    return k to v
                }
            }
        }
        // Em lista com rolagem leve, mesma ancora de rota forte (com endereco) dentro de 1 slot adjacente.
        if ("->" in computedKey.routeAnchor) {
            for ((k, v) in entries) {
                if (k in alreadyMatched) continue
                if (k.sessionGen == computedKey.sessionGen &&
                    k.windowId == computedKey.windowId &&
                    k.exactPackage == computedKey.exactPackage &&
                    k.profileId == computedKey.profileId &&
                    k.routeAnchor == computedKey.routeAnchor &&
                    abs(k.cardSlotBucket - computedKey.cardSlotBucket) <= 1
                ) {
                    return k to v
                }
            }
        }
        return null
    }

    private fun hasPriceUpdate(prev: PlatformCardOffer, curr: PlatformCardOffer): Boolean {
        val p1 = prev.payout.primaryCents
        val p2 = curr.payout.primaryCents
        if (p1 == null && p2 != null) return true
        if (p1 != null && p2 != null && abs(p2 - p1) >= priceUpdateThresholdCents) return true
        val add1 = prev.payout.totalAddOnsCents
        val add2 = curr.payout.totalAddOnsCents
        if (abs(add2 - add1) >= priceUpdateThresholdCents) return true
        return false
    }

    private fun isProgressiveUpgrade(prev: PlatformCardOffer, curr: PlatformCardOffer): Boolean {
        if (prev.duration.effectiveTotalSeconds == null && curr.duration.effectiveTotalSeconds != null) return true
        if (prev.distance.effectiveTotalMeters == null && curr.distance.effectiveTotalMeters != null) return true
        if (prev.completeness == ParseCompleteness.PARTIAL_USABLE && curr.completeness == ParseCompleteness.COMPLETE) return true
        if (prev.stops.size < curr.stops.size) return true
        if (prev.passengerRating == null && curr.passengerRating != null) return true
        return false
    }

    companion object {
        const val DEFAULT_PRICE_UPDATE_THRESHOLD_CENTS = 5
        const val DEFAULT_ABSENT_FRAMES_TO_EXPIRE = 2
        const val DEFAULT_SLOT_BUCKET_HEIGHT_PX = 180
    }
}
