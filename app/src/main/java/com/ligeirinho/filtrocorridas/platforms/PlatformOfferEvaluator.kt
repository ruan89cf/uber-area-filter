package com.ligeirinho.filtrocorridas.platforms

import kotlin.math.roundToInt

/** Veredito visual somente leitura calculado com base nas metas do motorista. */
enum class OfferVerdict {
    GOOD,
    MEDIUM,
    BAD,
    PARTIAL
}

/** Estado visual individual de cada metrica no card de outras plataformas. */
enum class MetricStatus {
    OK,
    WARN,
    BAD,
    NA
}

/** Resultado completo da avaliacao financeira/metas para uma oferta externa (somente leitura). */
data class EvaluatedOffer(
    val offer: PlatformCardOffer,
    val verdict: OfferVerdict,
    val priceStatus: MetricStatus,
    val perKmStatus: MetricStatus,
    val hourlyStatus: MetricStatus,
    val ratingStatus: MetricStatus,
    val fuelCostReais: Double?,
    val netProfitReais: Double?,
    val profitMarginPct: Int?,
    val netHourlyReais: Double?,
    val failReasons: List<String>
)

/**
 * Avaliador puro em Kotlin das metas do motorista para plataformas externas em modo somente leitura.
 *
 * Garantias:
 * - Nunca fabrica R$/h quando nao houver duracao real > 0.
 * - Nunca aplica filtro de nota de passageiro em entregas de comida/encomenda.
 * - Nunca aciona toques, voz ou historico do motor estavel de Uber/99.
 */
object PlatformOfferEvaluator {

    fun evaluate(
        offer: PlatformCardOffer,
        profile: PlatformProfile,
        goals: PlatformGoalSnapshot
    ): EvaluatedOffer {
        val grossReais = offer.payout.primaryReais
        val distanceKm = offer.distance.totalKm
        val durationSec = offer.duration.effectiveTotalSeconds
        val perKm = offer.pricePerKmReais
        val grossHourly = offer.hourlyRateReais

        val fuelCost = if (
            goals.fuelCostEnabled &&
            distanceKm != null && distanceKm > 0.0 &&
            goals.kmPerUnit > 0.0 &&
            goals.fuelPricePerUnit > 0.0
        ) {
            (distanceKm / goals.kmPerUnit) * goals.fuelPricePerUnit
        } else {
            null
        }

        val netProfit = if (grossReais != null && fuelCost != null) {
            grossReais - fuelCost
        } else {
            null
        }

        val profitMarginPct = if (grossReais != null && grossReais > 0.0 && netProfit != null) {
            ((netProfit / grossReais) * 100.0).roundToInt()
        } else {
            null
        }

        val netHourly = if (netProfit != null && durationSec != null && durationSec > 0) {
            netProfit * 3600.0 / durationSec.toDouble()
        } else {
            null
        }

        val failReasons = mutableListOf<String>()
        var anyActiveChecked = false
        var anyWarn = false

        // 1. Valor minimo da corrida
        val priceStatus = when {
            !goals.filterByMinPriceEnabled -> MetricStatus.NA
            grossReais == null -> {
                anyWarn = true
                MetricStatus.WARN
            }
            grossReais + 0.001 >= goals.minRidePrice -> {
                anyActiveChecked = true
                MetricStatus.OK
            }
            else -> {
                anyActiveChecked = true
                failReasons.add("Valor abaixo do mínimo")
                MetricStatus.BAD
            }
        }

        // 2. R$/km minimo
        val perKmStatus = when {
            !goals.filterByPricePerKmEnabled -> MetricStatus.NA
            perKm == null -> {
                anyWarn = true
                MetricStatus.WARN
            }
            perKm + 0.001 >= goals.minPricePerKm -> {
                anyActiveChecked = true
                MetricStatus.OK
            }
            else -> {
                anyActiveChecked = true
                failReasons.add("R$/km abaixo da meta")
                MetricStatus.BAD
            }
        }

        // 3. R$/h minimo (SOMENTE quando duracao real > 0 existir!)
        val effectiveHourly = if (goals.useNetHourlyRate && netHourly != null) netHourly else grossHourly
        val hourlyStatus = when {
            !goals.filterByHourlyRateEnabled -> MetricStatus.NA
            effectiveHourly == null -> {
                anyWarn = true
                MetricStatus.WARN
            }
            effectiveHourly + 0.01 >= goals.minHourlyRate -> {
                anyActiveChecked = true
                MetricStatus.OK
            }
            else -> {
                anyActiveChecked = true
                failReasons.add("R$/h abaixo da meta")
                MetricStatus.BAD
            }
        }

        // 4. Nota do passageiro (IGNORADA em entregas / quando nao aplicavel!)
        val ratingStatus = when {
            !profile.capabilities.hasPassengerRating -> MetricStatus.NA
            !goals.filterByRatingEnabled -> MetricStatus.NA
            offer.passengerRating == null -> MetricStatus.NA
            offer.passengerRating + 0.001 >= goals.minRating -> {
                anyActiveChecked = true
                MetricStatus.OK
            }
            else -> {
                anyActiveChecked = true
                failReasons.add("Nota abaixo do mínimo")
                MetricStatus.BAD
            }
        }

        // 5. Distancia ate embarque / coleta (se conhecida)
        val pickupKm = offer.distance.toPickupMeters?.takeIf { it > 0 }?.let { it / 1000.0 }
        if (goals.filterByPickupDistEnabled && pickupKm != null) {
            anyActiveChecked = true
            if (pickupKm > goals.maxPickupDistanceKm + 0.001) {
                failReasons.add("Coleta/embarque longe")
            }
        }

        // 6. Distancia total maxima (se conhecida)
        if (goals.filterByTotalDistEnabled && distanceKm != null) {
            anyActiveChecked = true
            if (distanceKm > goals.maxTotalDistanceKm + 0.001) {
                failReasons.add("Distância total alta")
            }
        }

        val verdict = when {
            failReasons.isNotEmpty() -> OfferVerdict.BAD
            offer.completeness == ParseCompleteness.PARTIAL_USABLE -> OfferVerdict.PARTIAL
            anyActiveChecked && !anyWarn -> OfferVerdict.GOOD
            anyActiveChecked && anyWarn -> OfferVerdict.PARTIAL
            else -> OfferVerdict.MEDIUM
        }

        return EvaluatedOffer(
            offer = offer,
            verdict = verdict,
            priceStatus = priceStatus,
            perKmStatus = perKmStatus,
            hourlyStatus = hourlyStatus,
            ratingStatus = ratingStatus,
            fuelCostReais = fuelCost,
            netProfitReais = netProfit,
            profitMarginPct = profitMarginPct,
            netHourlyReais = netHourly,
            failReasons = failReasons
        )
    }
}
