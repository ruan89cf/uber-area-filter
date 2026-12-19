package com.ligeirinho.filtrocorridas.overlay

import com.ligeirinho.filtrocorridas.engine.AddressEvaluation
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.CheckStatus
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.EvaluationBreakdown
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.util.PT_BR
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Construtor puro Kotlin (100% testavel em JVM) da Grade Fixa Previsivel do card.
 *
 * Regras invariaveis:
 * - Hero Esq = Preco da corrida (R$), Hero Dir = Ganho/hora (R$/h bruto ou liquido)
 * - Grade Fixa 4 Colunas sempre na mesma ordem:
 *     Col 0 = R$/km | Col 1 = Total / Paradas | Col 2 = Embarque (km) | Col 3 = Nota ★
 * - Faixa 5 = Alerta especial dedicado fora da grade/enderecos (null = oculto)
 * - Faixa 6 = `pickup` ("Emb") SEMPRE em cima, `dropoff` ("Dest") SEMPRE embaixo
 */
object RideCardBuilder {

    private val LEADING_GLYPHS = listOf("⚠️", "⚠", "✓", "✔", "✕", "✘", "⇄", "↩", "🔒", "💬", "🚦", "↓", "📍")
    private val PURE_ADDRESS_ALERT_PREFIX_REGEX =
        Regex("""^(?:emb|dest|embarque|destino)\s*:""", RegexOption.IGNORE_CASE)
    private val OUTSIDE_DISTANCE_REGEX =
        Regex("""(\d+(?:[.,]\d+)?)\s*(km|m)\s+fora\b""", RegexOption.IGNORE_CASE)
    private val outsideSuffix = Regex("""\s*\((?:(\d+(?:[.,]\d+)?\s*(?:km|m))\s+)?fora da área\)$""", RegexOption.IGNORE_CASE)

    /** Remove só o sufixo já visível no motivo. Preserve distâncias omitidas no modo curto. */
    fun addressForDisplay(slot: AddressSlot, headline: String?): AddressSlot {
        if (slot.state != SlotState.BAD || headline == null || !headline.contains("fora da área")) return slot
        val suffix = outsideSuffix.find(slot.text) ?: return slot
        val distance = suffix.groupValues[1]
        if (distance.isNotEmpty() && !headline.contains(distance)) return slot
        val street = slot.text.take(suffix.range.first).trimEnd()
        return if (street.isBlank()) slot else slot.copy(text = street)
    }

    private enum class BadAddressKind { BLOCKED, OUTSIDE }
    private data class ParsedBadAddress(val kind: BadAddressKind, val distance: String?)

    /**
     * Resumo da faixa "Motivo em Destaque" (Proposta A) para cards de recusa puros,
     * acompanhado dos textos normalizados de alertas ja promovidos para evitar duplicacao na Faixa 5.
     */
    data class RejectReasonSummary(
        val headline: String,
        val promotedAlertNorms: Set<String> = emptySet(),
        val shortHeadline: String = headline
    )

    /**
     * Verdadeiro SOMENTE para o card vermelho puro de recusa (`OUTSIDE_AREA` sem estado cinza
     * conferindo, sem Rubi+Ouro de rota pior e sem Preto Obsidiana de rota sem resposta).
     */
    fun isPureRejectionCard(model: RideCardModel): Boolean {
        if (model.decision != Decision.OUTSIDE_AREA) return false
        if (model.isCheckingRoute) return false
        if (CardPalette.isCheckingHex(model.zoneColorHex)) return false
        if (model.statusLabel.trim().startsWith("CONFERINDO", ignoreCase = true)) return false
        if (CardPalette.isWorseRouteHex(model.zoneColorHex)) return false
        if (CardPalette.isNoTrafficResponseHex(model.zoneColorHex)) return false
        return true
    }

    /**
     * Produz um resumo nitido de 1 linha explicando POR QUE a corrida foi recusada
     * (Proposta A — Motivo em Destaque). Retorna `null` para qualquer card que nao seja
     * recusa pura (Cinza, Verde, Rubi+Ouro, Laranja, Preto, Zonas) ou sem motivo estruturado.
     */
    fun buildRejectReasonHeadline(model: RideCardModel): String? =
        buildRejectReasonSummary(model)?.headline

    fun buildRejectReasonSummary(model: RideCardModel): RejectReasonSummary? {
        if (!isPureRejectionCard(model)) return null
        val s = model.structured ?: return null

        // Prioridade 1: alertas BAD em structured.alerts (excluindo linhas puras de endereco)
        val allAlerts = if (s.alerts.isNotEmpty()) s.alerts else listOfNotNull(s.alert)
        val promotedTexts = mutableListOf<String>()
        val promotedNorms = LinkedHashSet<String>()
        for (rawAlert in allAlerts) {
            if (rawAlert.state != SlotState.BAD) continue
            val clean = normalizeAlert(rawAlert).text.trim()
            if (clean.isBlank() || isRedundantCheckingNote(clean)) continue
            if (PURE_ADDRESS_ALERT_PREFIX_REGEX.containsMatchIn(clean)) continue
            val norm = TextNormalizer.normalize(clean)
            if (norm.isNotBlank() && promotedNorms.add(norm)) {
                promotedTexts.add(clean)
                if (promotedTexts.size == 2) break
            }
        }
        if (promotedTexts.isNotEmpty()) {
            return RejectReasonSummary(
                headline = promotedTexts.joinToString(" · "),
                promotedAlertNorms = promotedNorms
            )
        }

        // Prioridade 2: enderecos BAD (Embarque / Destino fora da area ou em area proibida)
        val badPickup = s.pickup?.takeIf { it.state == SlotState.BAD }?.let(::parseBadAddress)
        val badDropoff = s.dropoff?.takeIf { it.state == SlotState.BAD }?.let(::parseBadAddress)
        if (badPickup != null || badDropoff != null) {
            return RejectReasonSummary(
                headline = formatBadAddressesHeadline(badPickup, badDropoff),
                shortHeadline = when {
                    badPickup == null || badDropoff == null -> formatBadAddressesHeadline(badPickup, badDropoff)
                    badPickup.kind == badDropoff.kind -> formatBadAddressesHeadline(
                        badPickup.copy(distance = null), badDropoff.copy(distance = null)
                    )
                    badPickup.kind == BadAddressKind.BLOCKED -> "Embarque proibido · Destino fora"
                    else -> "Embarque fora · Destino proibido"
                }
            )
        }

        // Prioridade 3: metricas reprovadas (R$/h, Valor, R$/km, Embarque km, KM Total/Paradas, Nota)
        val failedMetrics = buildFailedMetricsReasons(s)
        if (failedMetrics.isNotEmpty()) {
            val headline = if (failedMetrics.size <= 2) {
                failedMetrics.joinToString(" · ")
            } else {
                "${failedMetrics[0]} · ${failedMetrics[1]} (+${failedMetrics.size - 2})"
            }
            // Os limites numéricos continuam visíveis junto de cada métrica.
            val short = failedMetrics.take(2).joinToString(" · ") { it.substringBefore(" (") } +
                if (failedMetrics.size > 2) " (+${failedMetrics.size - 2})" else ""
            return RejectReasonSummary(headline = headline, shortHeadline = short)
        }

        return null
    }

    /**
     * Filtra alertas da Faixa 5 removendo os que ja foram promovidos para a faixa
     * "Motivo em Destaque" no topo do card de recusa (evita texto duplicado no mesmo card).
     */
    fun remainingAlertsAfterReasonStrip(
        model: RideCardModel,
        isChecking: Boolean = false,
        summary: RejectReasonSummary? = if (isChecking) null else buildRejectReasonSummary(model)
    ): List<AlertSlot> {
        val s = model.structured ?: return emptyList()
        val allAlerts = if (s.alerts.isNotEmpty()) s.alerts else listOfNotNull(s.alert)
        if (allAlerts.isEmpty()) return emptyList()
        val promotedNorms = summary?.promotedAlertNorms.orEmpty()
        return allAlerts.map(::normalizeAlert).filter { alert ->
            val clean = alert.text
            if (clean.isBlank()) return@filter false
            if (isChecking && isRedundantCheckingNote(clean)) return@filter false
            if (promotedNorms.isNotEmpty() && TextNormalizer.normalize(clean) in promotedNorms) return@filter false
            true
        }.sortedBy { alertPriority(it.state) }
    }

    // Uma só linha disponível. Preserve a ordem original entre alertas de mesma gravidade.
    private fun alertPriority(state: SlotState) = when (state) {
        SlotState.BAD -> 0
        SlotState.WARN -> 1
        SlotState.INFO -> 2
        SlotState.OK, SlotState.NEUTRAL -> 3
    }

    fun glyphFor(state: SlotState): String = when (state) {
        SlotState.OK -> "✓"
        SlotState.BAD -> "✕"
        SlotState.WARN -> "⚠"
        SlotState.INFO -> "⇄"
        SlotState.NEUTRAL -> ""
    }

    /**
     * Margem liquida percentual da corrida: `round((netProfit / ridePrice) * 100)`.
     * Retorna `null` quando preco ou lucro sao ausentes, nao-finitos ou `ridePrice <= 0`.
     */
    fun profitMarginPct(ridePrice: Double?, netProfit: Double?): Int? {
        if (ridePrice == null || netProfit == null) return null
        if (!ridePrice.isFinite() || !netProfit.isFinite() || ridePrice <= 0.0) return null
        return ((netProfit / ridePrice) * 100.0).roundToInt()
    }

    /**
     * Formata o texto de lucro do card com margem percentual inline opcional (`"Lucro R$ 14,20 (68%)"`).
     * Mantem exatamente 0 views extras e +0 dp de altura, coberto pela exclusao de overlay `"lucro r$"`.
     * Quando [showProfitMarginPct] e `false` (padrao), preserva 100% do texto original.
     */
    /**
     * Calcula e formata ganho por minuto ("R$ X,XX/min") apenas quando preco e duracao real forem positivos.
     */
    fun formatRatePerMin(ridePrice: Double?, durationMinutes: Int?): String? {
        val price = ridePrice?.takeIf { it > 0.0 && it.isFinite() } ?: return null
        val mins = durationMinutes?.takeIf { it > 0 } ?: return null
        val perMin = price / mins.toDouble()
        return "R$ ${String.format(java.util.Locale.US, "%.2f", perMin).replace('.', ',')}/min"
    }

    fun formatProfitText(
        fuelEstimate: FuelCalculator.FuelEstimate?,
        ridePrice: Double?,
        showProfitMarginPct: Boolean = false,
        showRatePerMin: Boolean = false,
        durationMinutes: Int? = null
    ): String? = formatProfitText(
        baseProfitText = fuelEstimate?.profitText,
        ridePrice = ridePrice,
        netProfit = fuelEstimate?.netProfit,
        showProfitMarginPct = showProfitMarginPct,
        showRatePerMin = showRatePerMin,
        durationMinutes = durationMinutes
    )

    fun formatProfitText(
        baseProfitText: String?,
        ridePrice: Double?,
        netProfit: Double?,
        showProfitMarginPct: Boolean = false,
        showRatePerMin: Boolean = false,
        durationMinutes: Int? = null
    ): String? {
        val base = baseProfitText?.takeIf { it.isNotBlank() }
        val withPct = when {
            base == null -> null
            !showProfitMarginPct || base.trimEnd().endsWith("%)") -> base
            else -> {
                val pct = profitMarginPct(ridePrice, netProfit)
                if (pct != null) "$base ($pct%)" else base
            }
        }
        val perMinText = if (showRatePerMin) formatRatePerMin(ridePrice, durationMinutes) else null
        return when {
            withPct != null && perMinText != null && !withPct.contains("/min") -> "$withPct · $perMinText"
            withPct != null -> withPct
            else -> perMinText
        }
    }

    /**
     * Aplica a margem percentual inline no [RideCardModel.profitText] sem alterar layout nem altura.
     */
    fun withProfitMargin(
        model: RideCardModel,
        ridePrice: Double?,
        netProfit: Double?,
        showProfitMarginPct: Boolean = false
    ): RideCardModel {
        if (!showProfitMarginPct) return model
        val updated = formatProfitText(model.profitText, ridePrice, netProfit, showProfitMarginPct = true)
        return if (updated == model.profitText) model else model.copy(profitText = updated)
    }

    /**
     * Ponto de entrada completo para montar [RideCardModel] deterministico a partir da avaliacao,
     * suportando [showProfitMarginPct] (padrao `false`, 100% retrocompativel).
     */
    fun buildCardModel(
        offer: ParsedRideOffer,
        config: FilterConfig,
        eval: EvaluationResult,
        title: String,
        statusLabel: String = "",
        extraAlerts: List<AlertSlot> = emptyList(),
        showProfitMarginPct: Boolean = false
    ): RideCardModel {
        val structured = fromEvaluation(offer, config, eval, extraAlerts)
        val fuelEstimate = FuelCalculator.estimate(offer, config)
        val profitText = formatProfitText(fuelEstimate, offer.ridePrice, showProfitMarginPct)
        return RideCardModel(
            decision = eval.decision,
            appSource = offer.appSource,
            title = title,
            statusLabel = statusLabel,
            priceText = structured.priceText,
            hourlyText = structured.hourlyText,
            fuelText = fuelEstimate?.costText,
            profitText = profitText,
            profitPositive = (fuelEstimate?.netProfit ?: 0.0) >= 0.0,
            checklist = eval.checklistText.ifBlank { eval.reason },
            structured = structured
        )
    }

    /**
     * Monta o [StructuredRideData] deterministico a partir da oferta lida, configuracao e veredito do avaliador.
     * Se [eval.breakdown] for null (ex.: previews ou resultados sinteticos), sintetiza o breakdown a partir de [offer]+[config].
     */
    fun fromEvaluation(
        offer: ParsedRideOffer,
        config: FilterConfig,
        eval: EvaluationResult,
        extraAlerts: List<AlertSlot> = emptyList()
    ): StructuredRideData {
        val bd = eval.breakdown ?: synthesizeBreakdown(offer, config)

        // ---- Hero Esquerda: Preco da corrida ----
        val priceText = when {
            bd.ridePrice != null -> String.format(PT_BR, "R$ %.2f", bd.ridePrice)
            bd.priceStatus == CheckStatus.MISSING -> "—"
            else -> null
        }
        val priceState = statusToSlotState(bd.priceStatus)
        val priceMeta = when (bd.priceStatus) {
            CheckStatus.FAIL -> bd.minRidePrice?.let { "mín R$ ${String.format(PT_BR, "%.2f", it)}" }
            CheckStatus.MISSING -> "não lido"
            else -> null
        }

        // ---- Hero Direita: Ganho por hora ----
        val hourlyText = when {
            bd.effectiveHourly != null -> formatHourlyText(bd.effectiveHourly, bd.isNetHourly)
            bd.hourlyStatus == CheckStatus.MISSING -> "—/h"
            else -> null
        }
        val hourlyState = statusToSlotState(bd.hourlyStatus)
        val hourlyMeta = when (bd.hourlyStatus) {
            CheckStatus.FAIL -> bd.minHourlyRate?.let { "mín ${FuelCalculator.hourlyAmount(it)}" }
            CheckStatus.MISSING -> "não lido"
            else -> null
        }

        // ---- Grade Fixa 4 Colunas (ordem imutavel) ----
        val col0PricePerKm = buildPricePerKmSlot(
            pricePerKm = bd.pricePerKm,
            cardPricePerKm = bd.cardPricePerKm,
            minPricePerKm = bd.minPricePerKm,
            divergent = bd.pricePerKmDivergent,
            status = bd.pricePerKmStatus
        )
        val col1TotalDistance = buildTotalDistanceSlot(
            totalDistanceKm = bd.totalDistanceKm,
            maxTotalDistanceKm = bd.maxTotalDistanceKm,
            distanceStatus = bd.totalDistanceStatus,
            stopsCount = bd.stopsCount,
            stopsStatus = bd.stopsStatus,
            isRealRoute = false
        )
        val col2PickupDistance = buildPickupDistanceSlot(
            pickupDistanceKm = bd.pickupDistanceKm,
            maxPickupDistanceKm = bd.maxPickupDistanceKm,
            status = bd.pickupDistanceStatus,
            isDetourReal = false
        )
        val col3Rating = buildRatingSlot(
            rating = bd.passengerRating,
            isNewPassenger = bd.isNewPassenger,
            minRating = bd.minPassengerRating,
            status = bd.ratingStatus
        )

        // ---- Faixa 5: Alertas especiais dedicados (fora da grade e fora dos enderecos) ----
        val rawAlerts = mutableListOf<AlertSlot>()
        for (a in extraAlerts) {
            addCleanedAlert(rawAlerts, a)
        }
        if (bd.riskArea99) {
            addCleanedAlert(rawAlerts, AlertSlot("Área de risco (99)", SlotState.BAD, "✕"))
        }
        if (!bd.blockedHit.isNullOrBlank()) {
            addCleanedAlert(rawAlerts, AlertSlot("Bloqueado: ${bd.blockedHit}", SlotState.BAD, "✕"))
        }
        if (bd.pricePerKmDivergent) {
            val cFmt = bd.pricePerKm?.let { String.format(PT_BR, "%.2f", it) } ?: "?"
            val pFmt = bd.cardPricePerKm?.let { String.format(PT_BR, "%.2f", it) } ?: "?"
            addCleanedAlert(rawAlerts, AlertSlot("R$/km divergiu (app R$$cFmt × card R$$pFmt)", SlotState.WARN, "⚠"))
        }
        if (!bd.zoneAlert.isNullOrBlank()) {
            val zState = when (bd.zoneAlertStatus) {
                CheckStatus.FAIL -> SlotState.BAD
                CheckStatus.WARN -> SlotState.WARN
                CheckStatus.OK -> if (bd.zoneAlertGlyph == "⇄") SlotState.INFO else SlotState.OK
                else -> SlotState.INFO
            }
            val zGlyph = bd.zoneAlertGlyph ?: when (zState) {
                SlotState.BAD -> "✕"
                SlotState.WARN -> "⇄"
                SlotState.OK -> "✓"
                else -> "⇄"
            }
            addCleanedAlert(rawAlerts, AlertSlot(bd.zoneAlert, zState, zGlyph))
        }

        // ---- Faixa 6: Enderecos em ordem imutavel (Emb em cima, Dest embaixo) ----
        val pickupSlot = bd.pickup?.let { toAddressSlot("Emb", it) }
            ?: offer.pickupAddress?.cleanAddress()?.let { AddressSlot("Emb", it, SlotState.NEUTRAL) }
        val dropoffSlot = bd.dropoff?.let { toAddressSlot("Dest", it) }
            ?: offer.dropoffAddress?.cleanAddress()?.let { AddressSlot("Dest", it, SlotState.NEUTRAL) }

        val draft = StructuredRideData(
            priceText = priceText,
            priceState = priceState,
            priceMeta = priceMeta,
            hourlyText = hourlyText,
            hourlyState = hourlyState,
            hourlyMeta = hourlyMeta,
            pricePerKmSlot = col0PricePerKm,
            totalDistanceSlot = col1TotalDistance,
            pickupDistanceSlot = col2PickupDistance,
            ratingSlot = col3Rating,
            alert = rawAlerts.firstOrNull(),
            alerts = rawAlerts,
            pickup = pickupSlot,
            dropoff = dropoffSlot,
            compactExtraReason = null
        )
        return draft.copy(compactExtraReason = compactExtraReason(draft))
    }

    /**
     * Atualiza in-place os slots reais da grade e substitui o alerta de rota na Faixa 5
     * sem duplicar texto e preservando a ordem fixa das 4 colunas e de `pickup` -> `dropoff`.
     */
    fun withTrafficVerdict(
        base: StructuredRideData,
        verdict: TrafficCheck.Verdict,
        config: FilterConfig,
        zoneWasUncertain: Boolean = false,
        approxTag: String? = null
    ): StructuredRideData {
        val keptAlerts = base.alerts.filterNot { isRouteOrTrafficAlert(it.text) }.toMutableList()

        if (verdict.anyPinDoubtful) {
            val doubtfulAlert = normalizeAlert(AlertSlot(verdict.doubtfulLine(), SlotState.WARN, "⚠"))
            val merged = mergeAlertsWithRoute(keptAlerts, doubtfulAlert, highPriority = true)
            val updated = base.copy(alert = merged.firstOrNull(), alerts = merged)
            return updated.copy(compactExtraReason = compactExtraReason(updated))
        }

        val offerNow = verdict.offerNow
        val isUber = offerNow.appSource.equals("UBER", ignoreCase = true)
        val checkHourly = config.filterByHourlyRateEnabled || (isUber && config.uberCustomHourlyEnabled)

        // Hero Dir: atualiza R$/h se a rota/transito recalculou bruto ou liquido
        var newHourlyText = base.hourlyText
        var newHourlyState = base.hourlyState
        var newHourlyMeta = base.hourlyMeta
        val updatedHourly = verdict.netHourlyNow ?: verdict.hourlyNow
        if (updatedHourly != null) {
            val isNet = verdict.netHourlyNow != null
            newHourlyText = formatHourlyText(updatedHourly, isNet)
            if (checkHourly) {
                val minHr = config.effectiveMinHourlyRate(offerNow.appSource)
                if (updatedHourly < minHr) {
                    newHourlyState = SlotState.BAD
                    newHourlyMeta = "mín ${FuelCalculator.hourlyAmount(minHr)}"
                } else {
                    newHourlyState = SlotState.OK
                    newHourlyMeta = null
                }
            } else {
                newHourlyState = SlotState.NEUTRAL
                newHourlyMeta = null
            }
        }

        // Col 0: R$/km real
        val newPricePerKmSlot = if (verdict.routeChecked && offerNow.pricePerKm != null) {
            val realRkm = offerNow.pricePerKm
            val st = when {
                !config.filterByPricePerKmEnabled -> CheckStatus.OFF
                realRkm + 0.0001 < config.minPricePerKm -> CheckStatus.FAIL
                else -> CheckStatus.OK
            }
            buildPricePerKmSlot(
                pricePerKm = realRkm,
                cardPricePerKm = offerNow.cardPricePerKm,
                minPricePerKm = if (config.filterByPricePerKmEnabled) config.minPricePerKm else null,
                divergent = false,
                status = st
            )
        } else {
            base.pricePerKmSlot
        }

        // Col 1: Distancia Total real (preserva paradas se houver)
        val newTotalSlot = if (verdict.routeChecked && verdict.realPickupKm != null && verdict.realRideKm != null) {
            val realTotal = offerNow.totalDistanceKm ?: (verdict.realPickupKm + verdict.realRideKm)
            val stopsCount = if (offerNow.hasMultipleStops) offerNow.stopsCount.coerceAtLeast(1) else 0
            val stopsStatus = when {
                stopsCount <= 0 -> CheckStatus.OFF
                config.rejectUberMultiStopRides -> CheckStatus.FAIL
                else -> CheckStatus.WARN
            }
            val totalFail = verdict.problems.any { it.startsWith("KM Total real") } ||
                (config.filterByTotalDistEnabled && realTotal > config.maxTotalDistanceKm + 0.5)
            val detourFail = verdict.problems.any {
                it.startsWith("Viagem real") || it.startsWith("Rota real") ||
                    it.startsWith("Rota corta") || it.startsWith("Trajeto sai")
            }
            val saidTotal = if (verdict.saidPickupKm != null && verdict.saidRideKm != null) {
                verdict.saidPickupKm + verdict.saidRideKm
            } else {
                null
            }
            val distIncreased = saidTotal != null && realTotal > saidTotal + 0.3
            val distStatus = when {
                totalFail -> CheckStatus.FAIL
                detourFail -> CheckStatus.FAIL
                config.filterByTotalDistEnabled -> CheckStatus.OK
                else -> CheckStatus.OFF
            }
            buildTotalDistanceSlot(
                totalDistanceKm = realTotal,
                maxTotalDistanceKm = if (totalFail) config.maxTotalDistanceKm else null,
                distanceStatus = distStatus,
                stopsCount = stopsCount,
                stopsStatus = stopsStatus,
                isRealRoute = detourFail || distIncreased
            )
        } else {
            base.totalDistanceSlot
        }

        // Col 2: Embarque real (km)
        val newPickupSlot = if (verdict.routeChecked && verdict.realPickupKm != null) {
            val realPick = verdict.offerNow.pickupDistanceKm ?: verdict.realPickupKm
            val pickDetour = verdict.problems.any { it.startsWith("Busca real") && it.contains("passarela", ignoreCase = true) }
            val pickZoneFail = verdict.problems.any { it.startsWith("Busca sai") }
            val pickMaxFail = verdict.problems.any { it.startsWith("Busca real") && it.contains("máx", ignoreCase = true) }
            val st = when {
                pickDetour || pickZoneFail || pickMaxFail -> CheckStatus.FAIL
                config.filterByPickupDistEnabled -> CheckStatus.OK
                else -> CheckStatus.OFF
            }
            buildPickupDistanceSlot(
                pickupDistanceKm = realPick,
                maxPickupDistanceKm = if (pickMaxFail) config.maxPickupDistanceKm else null,
                status = st,
                isDetourReal = pickDetour || pickZoneFail
            )
        } else {
            base.pickupDistanceSlot
        }

        // Faixa 5: Alerta de rota/transito substituindo qualquer alerta anterior de rota
        val suffix = approxTag?.trim()?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
        val routeAlert = if (!verdict.passes) {
            val baseMsg = verdict.summary().trim()
            val uncertainSuffix = if (zoneWasUncertain && !baseMsg.contains("incerto", ignoreCase = true)) {
                " · local incerto"
            } else {
                ""
            }
            AlertSlot("$baseMsg$uncertainSuffix$suffix", SlotState.BAD, "✕")
        } else {
            AlertSlot("${verdict.okSummary().trim()}$suffix", SlotState.OK, "🚦")
        }

        val mergedAlerts = mergeAlertsWithRoute(keptAlerts, normalizeAlert(routeAlert), highPriority = !verdict.passes)
        val updated = base.copy(
            hourlyText = newHourlyText,
            hourlyState = newHourlyState,
            hourlyMeta = newHourlyMeta,
            pricePerKmSlot = newPricePerKmSlot,
            totalDistanceSlot = newTotalSlot,
            pickupDistanceSlot = newPickupSlot,
            alert = mergedAlerts.firstOrNull(),
            alerts = mergedAlerts
        )
        return updated.copy(compactExtraReason = compactExtraReason(updated))
    }

    /**
     * Adiciona um alerta especial no topo da Faixa 5 (ex.: Conflito, Liberada, Negocia, Sem resposta).
     * Suprime automaticamente ruido redundante de pre-rota ("Conferindo trajeto real...") e evita duplicacao.
     */
    fun withPrependAlert(base: StructuredRideData, alert: AlertSlot): StructuredRideData {
        val cleaned = normalizeAlert(alert)
        if (cleaned.text.isBlank() || isRedundantCheckingNote(cleaned.text)) return base
        val normNew = TextNormalizer.normalize(cleaned.text)
        val isRoute = isRouteOrTrafficAlert(cleaned.text)
        val filtered = base.alerts.filterNot { existing ->
            TextNormalizer.normalize(existing.text) == normNew ||
                (isRoute && isRouteOrTrafficAlert(existing.text))
        }
        val merged = listOf(cleaned) + filtered
        val updated = base.copy(alert = merged.firstOrNull(), alerts = merged)
        return updated.copy(compactExtraReason = compactExtraReason(updated))
    }

    fun withPrependAlert(
        base: StructuredRideData,
        text: String,
        state: SlotState = SlotState.INFO,
        glyph: String? = null
    ): StructuredRideData = withPrependAlert(base, AlertSlot(text = text, state = state, glyph = glyph))

    /**
     * Escolhe o 1o motivo FORA da Grade/Hero para o modo Pequeno (`COMPACT`).
     * Retorna `null` quando nao ha nenhum erro/aviso fora das 4 colunas e do Hero (economizando 1 linha inteira).
     */
    fun compactExtraReason(data: StructuredRideData): AlertSlot? {
        // 1. Alerta especial BAD (Rota real, Area de risco, Bloqueado, Entre zonas bloqueado, Conflito)
        data.alerts.firstOrNull { it.state == SlotState.BAD }?.let { return it }
        // 2. Endereco BAD (Embarque ou Destino fora / zona proibida)
        data.pickup?.takeIf { it.state == SlotState.BAD }?.let {
            return AlertSlot("${it.label}: ${it.text}", SlotState.BAD, "✕")
        }
        data.dropoff?.takeIf { it.state == SlotState.BAD }?.let {
            return AlertSlot("${it.label}: ${it.text}", SlotState.BAD, "✕")
        }
        // 3. Alerta especial WARN (Embarque duvidoso, Divergencia OCR, Ida e volta, Tempo nao encaixa)
        data.alerts.firstOrNull { it.state == SlotState.WARN }?.let { return it }
        // 4. Endereco WARN (Local incerto)
        data.pickup?.takeIf { it.state == SlotState.WARN }?.let {
            return AlertSlot("${it.label}: ${it.text}", SlotState.WARN, "⚠")
        }
        data.dropoff?.takeIf { it.state == SlotState.WARN }?.let {
            return AlertSlot("${it.label}: ${it.text}", SlotState.WARN, "⚠")
        }
        return null
    }

    /** True para textos redundantes de pre-rota que ja estao representados pela pilula + barra cinza. */
    fun isRedundantCheckingNote(text: String): Boolean {
        val norm = TextNormalizer.normalize(text)
        return norm.contains("conferindo trajeto real") ||
            norm.contains("conferindo tempo com transito") ||
            norm.contains("conferindo o transito") ||
            norm.contains("conferindo transito") ||
            norm.contains("criterios ok: nao aceitei pela rota real")
    }

    // ------------------------------------------------------------------
    // Helpers internos (puros)
    // ------------------------------------------------------------------

    private fun parseBadAddress(slot: AddressSlot): ParsedBadAddress {
        val raw = slot.text.trim()
        val norm = TextNormalizer.normalize(raw)
        val isBlocked = slot.explicitBlocked || norm.contains("proibid") ||
            norm.contains("bloquead") ||
            norm.contains("lado mare") ||
            norm.contains("lado par")
        if (isBlocked) {
            return ParsedBadAddress(BadAddressKind.BLOCKED, null)
        }
        val parenContent = extractTrailingParenthetical(raw) ?: raw
        val distMatch = OUTSIDE_DISTANCE_REGEX.find(parenContent)
        val distance = distMatch?.let { m ->
            val num = m.groupValues[1]
            val unit = m.groupValues[2].lowercase()
            "$num $unit"
        }
        return ParsedBadAddress(BadAddressKind.OUTSIDE, distance)
    }

    private fun extractTrailingParenthetical(text: String): String? {
        val close = text.lastIndexOf(')')
        if (close <= 0) return null
        val open = text.lastIndexOf('(', startIndex = close)
        if (open < 0 || open + 1 >= close) return null
        return text.substring(open + 1, close)
    }

    private fun formatBadAddressesHeadline(
        pickup: ParsedBadAddress?,
        dropoff: ParsedBadAddress?
    ): String {
        if (pickup != null && dropoff != null) {
            return when {
                pickup.kind == BadAddressKind.BLOCKED && dropoff.kind == BadAddressKind.BLOCKED ->
                    "Embarque e Destino em área proibida"
                pickup.kind == BadAddressKind.BLOCKED -> {
                    val dSuffix = dropoff.distance?.let { " ($it)" }.orEmpty()
                    "Embarque em área proibida · Destino fora da área$dSuffix"
                }
                dropoff.kind == BadAddressKind.BLOCKED -> {
                    val pSuffix = pickup.distance?.let { " ($it)" }.orEmpty()
                    "Embarque fora da área$pSuffix · Destino em área proibida"
                }
                pickup.distance != null && dropoff.distance != null ->
                    "Embarque (${pickup.distance}) e Destino (${dropoff.distance}) fora da área"
                pickup.distance != null ->
                    "Embarque (${pickup.distance}) e Destino fora da área"
                dropoff.distance != null ->
                    "Embarque e Destino (${dropoff.distance}) fora da área"
                else ->
                    "Embarque e Destino fora da área"
            }
        }
        val sideLabel = if (pickup != null) "Embarque" else "Destino"
        val bad = pickup ?: dropoff!!
        return when (bad.kind) {
            BadAddressKind.BLOCKED -> "$sideLabel em área proibida"
            BadAddressKind.OUTSIDE -> {
                val suffix = bad.distance?.let { " ($it)" }.orEmpty()
                "$sideLabel fora da área$suffix"
            }
        }
    }

    private fun buildFailedMetricsReasons(s: StructuredRideData): List<String> {
        val reasons = mutableListOf<String>()
        if (s.hourlyState == SlotState.BAD) {
            val meta = s.hourlyMeta?.trim()?.takeIf { it.isNotEmpty() }
            reasons += if (meta != null) "R$/h baixo ($meta)" else "R$/h abaixo do mínimo"
        }
        if (s.priceState == SlotState.BAD) {
            val meta = s.priceMeta?.trim()?.takeIf { it.isNotEmpty() }
            reasons += if (meta != null) "Valor baixo ($meta)" else "Valor abaixo do mínimo"
        }
        if (s.pricePerKmSlot.state == SlotState.BAD) {
            val sub = s.pricePerKmSlot.sublabel.trim()
            reasons += if (sub.startsWith("mín", ignoreCase = true)) "R$/km baixo ($sub)" else "R$/km baixo"
        }
        if (s.pickupDistanceSlot.state == SlotState.BAD) {
            val sub = s.pickupDistanceSlot.sublabel.trim()
            reasons += when {
                sub.startsWith("Emb máx", ignoreCase = true) ->
                    "Embarque longe (${sub.removePrefix("Emb ").trim()})"
                sub.contains("real", ignoreCase = true) -> "Embarque real longe"
                else -> "Embarque longe"
            }
        }
        if (s.totalDistanceSlot.state == SlotState.BAD) {
            val sub = s.totalDistanceSlot.sublabel.trim()
            reasons += when {
                sub.contains("parada", ignoreCase = true) -> "Corrida com $sub"
                sub.startsWith("máx", ignoreCase = true) -> "KM total alto ($sub)"
                sub.contains("real", ignoreCase = true) -> "Distância real alta"
                else -> "KM total alto"
            }
        }
        if (s.ratingSlot.state == SlotState.BAD) {
            val valTxt = s.ratingSlot.value.trim()
            val sub = s.ratingSlot.sublabel.trim()
            reasons += when {
                valTxt.equals("Novo", ignoreCase = true) || sub.equals("Bloqueado", ignoreCase = true) ->
                    "Passageiro novo bloqueado"
                sub.startsWith("mín", ignoreCase = true) -> "Nota baixa ($sub)"
                else -> "Nota baixa"
            }
        }
        return reasons
    }

    private fun buildPricePerKmSlot(
        pricePerKm: Double?,
        cardPricePerKm: Double?,
        minPricePerKm: Double?,
        divergent: Boolean,
        status: CheckStatus
    ): MetricSlot {
        val value = pricePerKm?.let { formatPerKmValue(it) } ?: "—"
        if (divergent) {
            val sub = cardPricePerKm?.let { "card ${String.format(PT_BR, "%.2f", it)}" } ?: "OCR divergiu"
            return MetricSlot(value = value, sublabel = sub, state = SlotState.WARN)
        }
        return when (status) {
            CheckStatus.OK -> MetricSlot(value = value, sublabel = "R$/km bruto", state = SlotState.OK)
            CheckStatus.FAIL -> MetricSlot(
                value = value,
                sublabel = minPricePerKm?.let { "mín ${String.format(PT_BR, "%.2f", it)}" } ?: "R$/km",
                state = SlotState.BAD
            )
            CheckStatus.MISSING -> MetricSlot(value = "—", sublabel = "R$/km", state = SlotState.WARN)
            CheckStatus.WARN -> MetricSlot(value = value, sublabel = "R$/km", state = SlotState.WARN)
            CheckStatus.OFF -> MetricSlot(value = value, sublabel = "R$/km bruto", state = SlotState.NEUTRAL)
        }
    }

    private fun buildTotalDistanceSlot(
        totalDistanceKm: Double?,
        maxTotalDistanceKm: Double?,
        distanceStatus: CheckStatus,
        stopsCount: Int,
        stopsStatus: CheckStatus,
        isRealRoute: Boolean
    ): MetricSlot {
        val hasStops = stopsCount > 0
        val value = when {
            totalDistanceKm != null -> String.format(PT_BR, "%.1f km", totalDistanceKm)
            hasStops -> if (stopsCount == 1) "1 par." else "$stopsCount par."
            else -> "—"
        }
        val distFail = distanceStatus == CheckStatus.FAIL
        val distMissing = distanceStatus == CheckStatus.MISSING
        val distOk = distanceStatus == CheckStatus.OK
        val stopsFail = stopsStatus == CheckStatus.FAIL
        val stopsWarn = stopsStatus == CheckStatus.WARN

        val state = when {
            distFail || stopsFail -> SlotState.BAD
            distMissing || stopsWarn -> SlotState.WARN
            distOk -> SlotState.OK
            else -> SlotState.NEUTRAL
        }

        val stopsLabel = if (stopsCount == 1) "1 parada" else "$stopsCount paradas"
        val sublabel = when {
            distFail && maxTotalDistanceKm != null && hasStops ->
                "máx ${formatCompactNumber(maxTotalDistanceKm)} · ${stopsCount}p"
            distFail && maxTotalDistanceKm != null ->
                "máx ${String.format(PT_BR, "%.1f", maxTotalDistanceKm)}"
            distFail && isRealRoute ->
                "Total real"
            hasStops ->
                stopsLabel
            isRealRoute ->
                "Total real"
            else ->
                "Total"
        }
        return MetricSlot(value = value, sublabel = sublabel, state = state)
    }

    private fun buildPickupDistanceSlot(
        pickupDistanceKm: Double?,
        maxPickupDistanceKm: Double?,
        status: CheckStatus,
        isDetourReal: Boolean
    ): MetricSlot {
        val value = pickupDistanceKm?.let { String.format(PT_BR, "%.1f km", it) } ?: "—"
        return when (status) {
            CheckStatus.OK -> MetricSlot(value = value, sublabel = "Embarque", state = SlotState.OK)
            CheckStatus.FAIL -> {
                val sub = when {
                    isDetourReal -> "Emb (real)"
                    maxPickupDistanceKm != null -> "Emb máx ${String.format(PT_BR, "%.1f", maxPickupDistanceKm)}"
                    else -> "Emb (real)"
                }
                MetricSlot(value = value, sublabel = sub, state = SlotState.BAD)
            }
            CheckStatus.MISSING -> MetricSlot(value = "—", sublabel = "Emb n/lido", state = SlotState.WARN)
            CheckStatus.WARN -> MetricSlot(value = value, sublabel = "Embarque", state = SlotState.WARN)
            CheckStatus.OFF -> MetricSlot(value = value, sublabel = "Embarque", state = SlotState.NEUTRAL)
        }
    }

    private fun buildRatingSlot(
        rating: Double?,
        isNewPassenger: Boolean,
        minRating: Double?,
        status: CheckStatus
    ): MetricSlot {
        val value = when {
            rating != null -> String.format(PT_BR, "★ %.2f", rating)
            isNewPassenger -> "Novo"
            else -> "—"
        }
        return when (status) {
            CheckStatus.OK -> MetricSlot(value = value, sublabel = "Nota", state = SlotState.OK)
            CheckStatus.FAIL -> {
                val sub = when {
                    rating == null && isNewPassenger -> "Bloqueado"
                    minRating != null -> "mín ${String.format(PT_BR, "%.2f", minRating)}"
                    else -> "Nota"
                }
                MetricSlot(value = value, sublabel = sub, state = SlotState.BAD)
            }
            CheckStatus.MISSING -> MetricSlot(value = "—", sublabel = "Nota", state = SlotState.WARN)
            CheckStatus.WARN -> MetricSlot(value = value, sublabel = "Nota", state = SlotState.WARN)
            CheckStatus.OFF -> MetricSlot(value = value, sublabel = "Nota", state = SlotState.NEUTRAL)
        }
    }

    private fun toAddressSlot(label: String, eval: AddressEvaluation): AddressSlot {
        val state = when (eval.kind) {
            AreaVerdictKind.INSIDE -> SlotState.OK
            AreaVerdictKind.OUTSIDE -> SlotState.BAD
            AreaVerdictKind.UNCERTAIN -> SlotState.WARN
            null -> SlotState.NEUTRAL
        }
        return AddressSlot(label = label, text = eval.displayText, state = state, explicitBlocked = eval.explicitBlocked)
    }

    private fun statusToSlotState(status: CheckStatus): SlotState = when (status) {
        CheckStatus.OK -> SlotState.OK
        CheckStatus.FAIL -> SlotState.BAD
        CheckStatus.MISSING, CheckStatus.WARN -> SlotState.WARN
        CheckStatus.OFF -> SlotState.NEUTRAL
    }

    private fun formatHourlyText(value: Double, isNet: Boolean): String =
        "R$ ${FuelCalculator.hourlyAmount(value)}" + if (isNet) "/h líq." else "/h"

    private fun formatPerKmValue(value: Double): String =
        if (value >= 10.0) String.format(PT_BR, "%.1f/km", value)
        else String.format(PT_BR, "%.2f/km", value)

    private fun formatCompactNumber(value: Double): String {
        val rounded = value.roundToInt()
        return if (abs(value - rounded) < 0.05) rounded.toString()
        else String.format(PT_BR, "%.1f", value)
    }

    private fun String.cleanAddress(): String? =
        take(64).trimEnd(',', '-', ' ').takeIf { it.isNotBlank() }

    private fun normalizeAlert(alert: AlertSlot): AlertSlot {
        var text = alert.text.trim()
        var glyph = alert.glyph
        for (g in LEADING_GLYPHS) {
            if (text.startsWith(g)) {
                if (glyph == null) glyph = if (g == "⚠️") "⚠" else if (g == "✔") "✓" else if (g == "✘") "✕" else g
                text = text.removePrefix(g).trimStart()
                break
            }
        }
        return alert.copy(text = text, glyph = glyph)
    }

    private fun addCleanedAlert(dest: MutableList<AlertSlot>, raw: AlertSlot) {
        val cleaned = normalizeAlert(raw)
        if (cleaned.text.isBlank() || isRedundantCheckingNote(cleaned.text)) return
        val norm = TextNormalizer.normalize(cleaned.text)
        val index = dest.indexOfFirst { TextNormalizer.normalize(it.text) == norm }
        if (index < 0) dest.add(cleaned)
        else if (alertPriority(cleaned.state) < alertPriority(dest[index].state)) dest[index] = cleaned
    }

    private fun mergeAlertsWithRoute(
        existing: List<AlertSlot>,
        routeAlert: AlertSlot,
        highPriority: Boolean
    ): List<AlertSlot> {
        if (routeAlert.text.isBlank() || isRedundantCheckingNote(routeAlert.text)) return existing
        return if (highPriority) {
            listOf(routeAlert) + existing
        } else {
            val urgent = existing.filter { it.state == SlotState.BAD || it.state == SlotState.WARN }
            val rest = existing.filterNot { it.state == SlotState.BAD || it.state == SlotState.WARN }
            urgent + routeAlert + rest
        }
    }

    private fun isRouteOrTrafficAlert(text: String): Boolean {
        val norm = TextNormalizer.normalize(text)
        return norm.startsWith("busca real") ||
            norm.startsWith("busca sai") ||
            norm.startsWith("viagem real") ||
            norm.startsWith("rota real") ||
            norm.startsWith("rota sai") ||
            norm.startsWith("rota corta") ||
            norm.startsWith("rota ok") ||
            norm.startsWith("trajeto real") ||
            norm.startsWith("trajeto sai") ||
            norm.startsWith("km total real") ||
            norm.startsWith("transito ok") ||
            norm.startsWith("transito agora") ||
            norm.startsWith("transito pior") ||
            norm.startsWith("transito pesado") ||
            norm.startsWith("transito sem resposta") ||
            norm.startsWith("embarque duvidoso") ||
            norm.startsWith("destino duvidoso") ||
            norm.startsWith("destino aproximado") ||
            norm.startsWith("limite diario de rotas")
    }

    /** Fallback puro quando `eval.breakdown == null` (ex.: previews em MainAppearance ou testes sinteticos). */
    private fun synthesizeBreakdown(offer: ParsedRideOffer, config: FilterConfig): EvaluationBreakdown {
        val divergent = TrafficCheck.hasDivergentPricePerKm(offer)
        val isUber = offer.appSource.equals("UBER", ignoreCase = true)
        val checkHourly = config.filterByHourlyRateEnabled || (isUber && config.uberCustomHourlyEnabled)
        val targetMinHourly = config.effectiveMinHourlyRate(offer.appSource)
        val filterHourly = FuelCalculator.estimateForFilter(offer, config)
        val effectiveHourly = filterHourly.effectiveHourlyRate

        val priceStatus = when {
            !config.filterByMinPriceEnabled -> CheckStatus.OFF
            offer.ridePrice == null -> CheckStatus.MISSING
            offer.ridePrice < config.minRidePrice - 0.005 -> CheckStatus.FAIL
            else -> CheckStatus.OK
        }
        val hourlyStatus = when {
            !checkHourly || divergent -> CheckStatus.OFF
            effectiveHourly == null -> CheckStatus.MISSING
            effectiveHourly < targetMinHourly -> CheckStatus.FAIL
            else -> CheckStatus.OK
        }
        val perKmStatus = when {
            divergent -> CheckStatus.WARN
            !config.filterByPricePerKmEnabled -> CheckStatus.OFF
            offer.pricePerKm == null -> CheckStatus.MISSING
            offer.pricePerKm + 0.0001 < config.minPricePerKm -> CheckStatus.FAIL
            else -> CheckStatus.OK
        }
        val pickupStatus = when {
            !config.filterByPickupDistEnabled || divergent -> CheckStatus.OFF
            offer.pickupDistanceKm == null -> CheckStatus.MISSING
            offer.pickupDistanceKm > config.maxPickupDistanceKm -> CheckStatus.FAIL
            else -> CheckStatus.OK
        }
        val totalStatus = when {
            !config.filterByTotalDistEnabled || divergent -> CheckStatus.OFF
            offer.totalDistanceKm == null -> CheckStatus.MISSING
            offer.totalDistanceKm > config.maxTotalDistanceKm -> CheckStatus.FAIL
            else -> CheckStatus.OK
        }
        val stopsCount = if (offer.hasMultipleStops) offer.stopsCount.coerceAtLeast(1) else 0
        val stopsStatus = when {
            !offer.hasMultipleStops -> CheckStatus.OFF
            config.rejectUberMultiStopRides -> CheckStatus.FAIL
            else -> CheckStatus.WARN
        }
        val ratingStatus = when {
            !config.filterByRatingEnabled -> CheckStatus.OFF
            offer.passengerRating != null -> if (offer.passengerRating + 0.0001 < config.minRating) CheckStatus.FAIL else CheckStatus.OK
            offer.isNewPassenger -> if (config.rejectNewPassenger) CheckStatus.FAIL else CheckStatus.OK
            else -> CheckStatus.MISSING
        }

        return EvaluationBreakdown(
            ridePrice = offer.ridePrice,
            minRidePrice = if (config.filterByMinPriceEnabled) config.minRidePrice else null,
            priceStatus = priceStatus,
            effectiveHourly = effectiveHourly,
            isNetHourly = filterHourly.isNet,
            minHourlyRate = if (checkHourly) targetMinHourly else null,
            hourlyStatus = hourlyStatus,
            pricePerKm = offer.pricePerKm,
            cardPricePerKm = offer.cardPricePerKm,
            minPricePerKm = if (config.filterByPricePerKmEnabled) config.minPricePerKm else null,
            pricePerKmDivergent = divergent,
            pricePerKmStatus = perKmStatus,
            totalDistanceKm = offer.totalDistanceKm,
            maxTotalDistanceKm = if (config.filterByTotalDistEnabled) config.maxTotalDistanceKm else null,
            totalDistanceStatus = totalStatus,
            stopsCount = stopsCount,
            stopsStatus = stopsStatus,
            pickupDistanceKm = offer.pickupDistanceKm,
            maxPickupDistanceKm = if (config.filterByPickupDistEnabled) config.maxPickupDistanceKm else null,
            pickupDistanceStatus = pickupStatus,
            passengerRating = offer.passengerRating,
            isNewPassenger = offer.isNewPassenger,
            minPassengerRating = if (config.filterByRatingEnabled) config.minRating else null,
            rejectNewPassenger = config.rejectNewPassenger,
            ratingStatus = ratingStatus,
            riskArea99 = config.reject99RiskAreaBadge && offer.hasRiskAreaBadge,
            pickup = offer.pickupAddress?.cleanAddress()?.let { AddressEvaluation(it, null, it) },
            dropoff = offer.dropoffAddress?.cleanAddress()?.let { AddressEvaluation(it, null, it) }
        )
    }
}
