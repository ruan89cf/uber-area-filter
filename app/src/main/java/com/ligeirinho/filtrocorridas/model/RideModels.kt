package com.ligeirinho.filtrocorridas.model

enum class ZoneMode {
    ALLOWED, // 🟢 Area Permitida
    BLOCKED  // 🔴 Area Proibida (Nao ir de forma alguma)
}

enum class ZoneShape {
    POLYGON, // Poligono de N pontos
    CIRCLE   // Circulo expansivel (centro + raio em metros)
}

data class MapZone(
    val id: Long,
    val name: String,
    val mode: ZoneMode,
    val shape: ZoneShape,
    val points: List<Pair<Double, Double>> = emptyList(),
    val centerLat: Double = 0.0,
    val centerLng: Double = 0.0,
    val radiusMeters: Double = 1000.0,
    val streetNames: List<String> = emptyList(),
    // Cor do card quando a corrida vai para esta zona ("" = roxo padrao). So vale com zoneCardColorsEnabled.
    val cardColorHex: String = ""
)

/**
 * Indice de ruas de uma Zona Permitida, gerado a partir dos tiles vetoriais (OpenStreetMap):
 * - internalStreets: ruas cujo traçado inteiro (na regiao baixada + margem) esta DENTRO da zona,
 *   longe da divisa e fora de zonas proibidas. So essas podem ser aprovadas apenas pelo nome.
 * - touchingStreets: todas as ruas que encostam na zona (inclui as de divisa, que entram e saem).
 * O indice e invalidado automaticamente quando a geometria da zona muda (geometryHash).
 */
data class ZoneStreetIndex(
    val zoneId: Long,
    val geometryHash: String,
    val complete: Boolean,
    val internalStreets: List<String>,
    val touchingStreets: List<String>,
    val builtAtMs: Long,
    /** Vias largas (motorway/trunk dos tiles) que encostam na zona: nunca internas; nº exige porta exata do IBGE ou GPS. */
    val wideStreets: List<String> = emptyList(),
    /** Versao do formato do indice (v2 inclui wideStreets; indices v1 continuam funcionando ate atualizar). */
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

data class RideHistoryItem(
    val id: Long,
    val timeFormatted: String,
    val pickupAddress: String,
    val dropoffAddress: String,
    val priceText: String,
    val pricePerKmText: String,
    val hourlyRateText: String,
    val ratingText: String,
    val isInsideArea: Boolean,
    val reason: String,
    val screenshotPath: String = "",
    val vehicleProfile: String = VehicleProfile.MOTO.key
)

data class FavoriteRideItem(
    val id: Long,
    val passengerName: String = "",
    val rideTimeFormatted: String,
    val dateFormatted: String,
    val pickupAddress: String,
    val dropoffAddress: String,
    val pickupLat: Double,
    val pickupLng: Double,
    val dropoffLat: Double,
    val dropoffLng: Double,
    val priceText: String,
    val ratingText: String
)
