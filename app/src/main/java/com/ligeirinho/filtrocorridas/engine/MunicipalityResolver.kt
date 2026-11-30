package com.ligeirinho.filtrocorridas.engine

import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneShape

/**
 * Descobre a cidade (municipio) de uma zona ou do GPS do motorista para montar buscas
 * de endereco sem chutar "Rio de Janeiro" quando a corrida e em Duque de Caxias (ou outro municipio).
 *
 * No aparelho, o AreaEvaluator consulta primeiro o Geocoder reverso (em cache) para funcionar
 * em todo o Brasil; quando offline ou nos testes JVM, cai na divisao geografica da Regiao
 * Metropolitana do RJ abaixo (calibrada com os limites reais do IBGE CNEFE 2022).
 */
object MunicipalityResolver {

    /** Centro geometrico aproximado de uma zona. */
    fun zoneCenter(zone: MapZone): Pair<Double, Double>? = when (zone.shape) {
        ZoneShape.CIRCLE ->
            if (zone.centerLat == 0.0 && zone.centerLng == 0.0) null else zone.centerLat to zone.centerLng
        ZoneShape.POLYGON ->
            if (zone.points.isEmpty()) null else zone.points.map { it.first }.average() to zone.points.map { it.second }.average()
    }

    /**
     * Escolhe a cidade padrao para um endereco sem cidade no card:
     * 1) Se ha GPS do motorista (`driverPoint`), usa a cidade da zona mais proxima dele
     *    (ou do proprio GPS se ele estiver bem longe de todas as zonas);
     * 2) Sem GPS, se TODAS as zonas permitidas ficam na mesma cidade, usa essa cidade;
     * 3) Sem GPS e com zonas em cidades diferentes (ex.: Rio + Caxias), devolve null
     *    para nao forcar a cidade errada (a busca vai com ", RJ" + BiasPosition/bounds).
     */
    suspend fun resolveDefaultCity(
        allowedZones: List<MapZone>,
        driverPoint: Pair<Double, Double>?,
        reverseLookup: (suspend (lat: Double, lng: Double) -> String?)? = null
    ): String? {
        suspend fun cityAt(lat: Double, lng: Double): String? {
            val fromDevice = reverseLookup?.invoke(lat, lng)?.trim()?.takeIf { it.length >= 3 }
            return fromDevice ?: rjMetroCityAt(lat, lng)
        }

        if (driverPoint != null) {
            if (allowedZones.isNotEmpty()) {
                val nearest = GeoMath.bestZoneDepth(driverPoint.first, driverPoint.second, allowedZones)
                // Se o motorista esta dentro ou a ate 8 km da zona mais perto, usa a cidade dessa zona;
                // mais longe que isso, usa a cidade do proprio GPS.
                val anchor = if (nearest != null && nearest.second >= -8_000.0) {
                    zoneCenter(nearest.first) ?: driverPoint
                } else {
                    driverPoint
                }
                cityAt(anchor.first, anchor.second)?.let { return it }
            }
            return cityAt(driverPoint.first, driverPoint.second)
        }

        if (allowedZones.isEmpty()) return null
        val cities = LinkedHashSet<String>()
        for (z in allowedZones) {
            val c = zoneCenter(z) ?: continue
            val city = cityAt(c.first, c.second) ?: continue
            cities.add(city)
            if (cities.size > 1) return null // Zonas em cidades diferentes sem GPS -> nao chuta
        }
        return cities.firstOrNull()
    }

    // Poligonos simplificados dos municipios da Regiao Metropolitana do RJ (limites reais do CNEFE 2022)
    private val duqueDeCaxiasPoly = listOf(
        -22.808 to -43.275,
        -22.805 to -43.292,
        -22.799 to -43.310,
        -22.802 to -43.333,
        -22.755 to -43.338,
        -22.690 to -43.350,
        -22.660 to -43.395,
        -22.595 to -43.420,
        -22.535 to -43.350,
        -22.535 to -43.190,
        -22.715 to -43.190,
        -22.765 to -43.265
    )

    private val saoJoaoDeMeritiPoly = listOf(
        -22.815 to -43.405,
        -22.803 to -43.334,
        -22.758 to -43.339,
        -22.760 to -43.405
    )

    private val belfordRoxoPoly = listOf(
        -22.758 to -43.435,
        -22.758 to -43.339,
        -22.690 to -43.351,
        -22.685 to -43.430
    )

    private val nilopolisPoly = listOf(
        -22.825 to -43.445,
        -22.820 to -43.405,
        -22.792 to -43.405,
        -22.795 to -43.445
    )

    private val niteroiPoly = listOf(
        -22.985 to -43.150,
        -22.985 to -42.950,
        -22.860 to -42.950,
        -22.860 to -43.145
    )

    private val saoGoncaloPoly = listOf(
        -22.860 to -43.110,
        -22.860 to -42.930,
        -22.760 to -42.930,
        -22.760 to -43.110
    )

    private val rioDeJaneiroPoly = listOf(
        -23.085 to -43.795,
        -23.085 to -43.100,
        -22.780 to -43.155,
        -22.780 to -43.245,
        -22.816 to -43.275,
        -22.809 to -43.292,
        -22.801 to -43.310,
        -22.803 to -43.335,
        -22.810 to -43.385,
        -22.825 to -43.445,
        -22.845 to -43.560,
        -22.860 to -43.795
    )

    /** Resolucao offline para a Regiao Metropolitana do RJ (retorna null fora dela). */
    fun rjMetroCityAt(lat: Double, lng: Double): String? {
        if (lat !in -23.15..-22.50 || lng !in -43.85..-42.90) return null
        return when {
            GeoMath.polygonDepthMeters(lat, lng, duqueDeCaxiasPoly) >= 0.0 -> "Duque de Caxias"
            GeoMath.polygonDepthMeters(lat, lng, rioDeJaneiroPoly) >= 0.0 -> "Rio de Janeiro"
            GeoMath.polygonDepthMeters(lat, lng, saoJoaoDeMeritiPoly) >= 0.0 -> "São João de Meriti"
            GeoMath.polygonDepthMeters(lat, lng, belfordRoxoPoly) >= 0.0 -> "Belford Roxo"
            GeoMath.polygonDepthMeters(lat, lng, nilopolisPoly) >= 0.0 -> "Nilópolis"
            GeoMath.polygonDepthMeters(lat, lng, niteroiPoly) >= 0.0 -> "Niterói"
            GeoMath.polygonDepthMeters(lat, lng, saoGoncaloPoly) >= 0.0 -> "São Gonçalo"
            lat in -22.82..-22.62 && lng in -43.62..-43.42 -> "Nova Iguaçu"
            else -> null
        }
    }
}
