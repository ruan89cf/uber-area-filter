package com.ligeirinho.filtrocorridas.engine

import android.location.Address
import android.location.Geocoder

enum class Decision {
    INSIDE_AREA,    // 🟢 Card Verde (Embarque e Destino comprovadamente na zona permitida — ou retorno p/ Zona 1)
    INTER_ZONE,     // ⇄ Corrida entre zonas diferentes de aceitacao (pinta com a cor da zona de destino)
    RETURN_TO_AREA, // ↩ Retorno p/ zona adicional (Zona 2+) ou retorno manual (pinta com a cor da zona de destino)
    UNCERTAIN,      // 🟠 Card Laranja (Local incerto: nunca aceita sozinho; recusa so se voce ativar)
    OUTSIDE_AREA,   // 🔴 Card Vermelho (Fora dos criterios — auto-recusa)
    UNKNOWN_KEEP
}

enum class CheckStatus {
    OFF,
    OK,
    FAIL,
    MISSING,
    WARN
}

data class AddressEvaluation(
    val address: String,
    val kind: AreaVerdictKind?,
    val displayText: String,
    val zoneName: String? = null,
    val explicitBlocked: Boolean = false
)

/**
 * Detalhamento estruturado e deterministico de cada criterio avaliado em [AreaEvaluator],
 * consumido pelo [com.ligeirinho.filtrocorridas.overlay.RideCardBuilder] sem depender de regex
 * sobre o texto corrido do checklist.
 */
data class EvaluationBreakdown(
    val ridePrice: Double? = null,
    val minRidePrice: Double? = null,
    val priceStatus: CheckStatus = CheckStatus.OFF,
    val effectiveHourly: Double? = null,
    val isNetHourly: Boolean = false,
    val minHourlyRate: Double? = null,
    val hourlyStatus: CheckStatus = CheckStatus.OFF,
    val pricePerKm: Double? = null,
    val cardPricePerKm: Double? = null,
    val minPricePerKm: Double? = null,
    val pricePerKmDivergent: Boolean = false,
    val pricePerKmStatus: CheckStatus = CheckStatus.OFF,
    val totalDistanceKm: Double? = null,
    val maxTotalDistanceKm: Double? = null,
    val totalDistanceStatus: CheckStatus = CheckStatus.OFF,
    val stopsCount: Int = 0,
    val stopsStatus: CheckStatus = CheckStatus.OFF,
    val pickupDistanceKm: Double? = null,
    val maxPickupDistanceKm: Double? = null,
    val pickupDistanceStatus: CheckStatus = CheckStatus.OFF,
    val passengerRating: Double? = null,
    val isNewPassenger: Boolean = false,
    val minPassengerRating: Double? = null,
    val rejectNewPassenger: Boolean = false,
    val ratingStatus: CheckStatus = CheckStatus.OFF,
    val riskArea99: Boolean = false,
    val blockedHit: String? = null,
    val zoneAlert: String? = null,
    val zoneAlertStatus: CheckStatus = CheckStatus.OFF,
    val zoneAlertGlyph: String? = null,
    val pickup: AddressEvaluation? = null,
    val dropoff: AddressEvaluation? = null
)

data class EvaluationResult(
    val decision: Decision,
    val reason: String,
    val checklistText: String = reason,
    // Zona permitida onde cai o destino (para pintar o card com a cor da zona)
    val dropoffZoneId: Long? = null,
    // Enderecos de locais bloqueados aprendidos nesta oferta (o servico grava para as proximas)
    val learnedBlockedPlaces: List<BlockedPlace> = emptyList(),
    // Filtros ligados pelo motorista cuja metrica nao foi lida no OCR (impede auto-aceite cego)
    val missingEnabledFilters: List<String> = emptyList(),
    // Coordenadas ja resolvidas no avaliador (inclusive via IBGE/AWS) para o calculo de rota de 3 pontos
    val pickupCoords: List<Pair<Double, Double>> = emptyList(),
    val dropoffCoord: Pair<Double, Double>? = null,
    // Todos os pinos candidatos do destino (ex.: os dois lados de uma passarela na Av. Brasil)
    val dropoffCoords: List<Pair<Double, Double>> = listOfNotNull(dropoffCoord),
    // true quando o melhor ponto resolvido veio so do centro da rua/bairro (nao numero/POI)
    val pickupCoordApprox: Boolean = false,
    val dropoffCoordApprox: Boolean = false,
    // Detalhamento estruturado por criterio para a Grade Fixa Previsivel do card
    val breakdown: EvaluationBreakdown? = null
) {
    val hasMissingEnabledFilter: Boolean get() = missingEnabledFilters.isNotEmpty()
}

/** Candidato bruto devolvido pelo Geocoder (copiado de android.location.Address para ser testavel). */
data class GeoCandidate(
    val lat: Double,
    val lng: Double,
    val thoroughfare: String?,
    val subThoroughfare: String?,
    val featureName: String?,
    val subLocality: String?,
    val locality: String?,
    val subAdminArea: String?,
    val adminArea: String?,
    val addressLine: String?
)
