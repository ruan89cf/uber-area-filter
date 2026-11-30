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

data class EvaluationResult(
    val decision: Decision,
    val reason: String,
    val checklistText: String = reason,
    // Zona permitida onde cai o destino (para pintar o card com a cor da zona)
    val dropoffZoneId: Long? = null,
    // Enderecos de locais bloqueados aprendidos nesta oferta (o servico grava para as proximas)
    val learnedBlockedPlaces: List<BlockedPlace> = emptyList()
)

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
