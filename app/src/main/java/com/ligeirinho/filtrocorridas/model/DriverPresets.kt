package com.ligeirinho.filtrocorridas.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * Ramificação principal do motorista: Moto ou Carro.
 * Define consumo padrão e presets calibrados sem obrigar o motorista a configurar do zero.
 */
enum class VehicleProfile(
    val key: String,
    val label: String,
    val defaultKmPerL: Double,
    val defaultFuelPrice: Double
) {
    MOTO("moto", "Moto", 35.0, 6.29),
    CARRO("carro", "Carro", 10.0, 6.29);

    companion object {
        fun fromKey(raw: String?): VehicleProfile =
            if (raw.equals(CARRO.key, ignoreCase = true)) CARRO else MOTO
    }
}

/**
 * Proposta de trabalho (preset de regras financeiras, distância, passageiro e automação).
 * Cada veículo (Moto / Carro) mantém sua própria lista de propostas.
 */
data class ModePreset(
    val id: String,
    val name: String,
    val iconKey: String = "bolt",
    val tagline: String = "",
    val custom: Boolean = false,
    val linkedZonePresetId: String = "",
    val filterByHourlyRateEnabled: Boolean = true,
    val minHourlyRate: Double = 30.0,
    val useNetHourlyRate: Boolean = true,
    val filterByPricePerKmEnabled: Boolean = true,
    val minPricePerKm: Double = 1.30,
    val filterByPickupDistEnabled: Boolean = true,
    val maxPickupDistanceKm: Double = 2.0,
    val filterByTotalDistEnabled: Boolean = false,
    val maxTotalDistanceKm: Double = 18.0,
    val filterByMinPriceEnabled: Boolean = true,
    val minRidePrice: Double = 7.0,
    val filterByRatingEnabled: Boolean = true,
    val minRating: Double = 4.75,
    val rejectNewPassenger: Boolean = false,
    val rejectUberMultiStopRides: Boolean = false,
    val autoAcceptInsideArea: Boolean = true,
    val autoRejectEnabled: Boolean = true,
    val trafficCheckEnabled: Boolean = false,
    val reject99RiskAreaBadge: Boolean = true,
    val rejectUncertainLocation: Boolean = false,
    val uberCustomHourlyEnabled: Boolean = false,
    val uberMinHourlyRate: Double = 32.0,
    val negociaHourlyEnabled: Boolean = false,
    val negociaMinHourlyRate: Double = 34.0
) {
    fun applyTo(base: FilterConfig): FilterConfig = base.copy(
        filterByHourlyRateEnabled = filterByHourlyRateEnabled,
        minHourlyRate = minHourlyRate,
        useNetHourlyRate = useNetHourlyRate,
        filterByPricePerKmEnabled = filterByPricePerKmEnabled,
        minPricePerKm = minPricePerKm,
        filterByPickupDistEnabled = filterByPickupDistEnabled,
        maxPickupDistanceKm = maxPickupDistanceKm,
        filterByTotalDistEnabled = filterByTotalDistEnabled,
        maxTotalDistanceKm = maxTotalDistanceKm,
        filterByMinPriceEnabled = filterByMinPriceEnabled,
        minRidePrice = minRidePrice,
        filterByRatingEnabled = filterByRatingEnabled,
        minRating = minRating,
        rejectNewPassenger = rejectNewPassenger,
        rejectUberMultiStopRides = rejectUberMultiStopRides,
        autoAcceptInsideArea = autoAcceptInsideArea,
        autoRejectEnabled = autoRejectEnabled,
        trafficCheckEnabled = trafficCheckEnabled,
        reject99RiskAreaBadge = reject99RiskAreaBadge,
        rejectUncertainLocation = rejectUncertainLocation,
        uberCustomHourlyEnabled = uberCustomHourlyEnabled,
        uberMinHourlyRate = uberMinHourlyRate,
        negociaHourlyEnabled = negociaHourlyEnabled,
        negociaMinHourlyRate = negociaMinHourlyRate
    )

    fun syncFrom(cfg: FilterConfig): ModePreset = copy(
        filterByHourlyRateEnabled = cfg.filterByHourlyRateEnabled,
        minHourlyRate = cfg.minHourlyRate,
        useNetHourlyRate = cfg.useNetHourlyRate,
        filterByPricePerKmEnabled = cfg.filterByPricePerKmEnabled,
        minPricePerKm = cfg.minPricePerKm,
        filterByPickupDistEnabled = cfg.filterByPickupDistEnabled,
        maxPickupDistanceKm = cfg.maxPickupDistanceKm,
        filterByTotalDistEnabled = cfg.filterByTotalDistEnabled,
        maxTotalDistanceKm = cfg.maxTotalDistanceKm,
        filterByMinPriceEnabled = cfg.filterByMinPriceEnabled,
        minRidePrice = cfg.minRidePrice,
        filterByRatingEnabled = cfg.filterByRatingEnabled,
        minRating = cfg.minRating,
        rejectNewPassenger = cfg.rejectNewPassenger,
        rejectUberMultiStopRides = cfg.rejectUberMultiStopRides,
        autoAcceptInsideArea = cfg.autoAcceptInsideArea,
        autoRejectEnabled = cfg.autoRejectEnabled,
        trafficCheckEnabled = cfg.trafficCheckEnabled,
        reject99RiskAreaBadge = cfg.reject99RiskAreaBadge,
        rejectUncertainLocation = cfg.rejectUncertainLocation,
        uberCustomHourlyEnabled = cfg.uberCustomHourlyEnabled,
        uberMinHourlyRate = cfg.uberMinHourlyRate,
        negociaHourlyEnabled = cfg.negociaHourlyEnabled,
        negociaMinHourlyRate = cfg.negociaMinHourlyRate
    )

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("iconKey", iconKey)
        .put("tagline", tagline)
        .put("custom", custom)
        .put("linkedZonePresetId", linkedZonePresetId)
        .put("filterByHourlyRateEnabled", filterByHourlyRateEnabled)
        .put("minHourlyRate", minHourlyRate)
        .put("useNetHourlyRate", useNetHourlyRate)
        .put("filterByPricePerKmEnabled", filterByPricePerKmEnabled)
        .put("minPricePerKm", minPricePerKm)
        .put("filterByPickupDistEnabled", filterByPickupDistEnabled)
        .put("maxPickupDistanceKm", maxPickupDistanceKm)
        .put("filterByTotalDistEnabled", filterByTotalDistEnabled)
        .put("maxTotalDistanceKm", maxTotalDistanceKm)
        .put("filterByMinPriceEnabled", filterByMinPriceEnabled)
        .put("minRidePrice", minRidePrice)
        .put("filterByRatingEnabled", filterByRatingEnabled)
        .put("minRating", minRating)
        .put("rejectNewPassenger", rejectNewPassenger)
        .put("rejectUberMultiStopRides", rejectUberMultiStopRides)
        .put("autoAcceptInsideArea", autoAcceptInsideArea)
        .put("autoRejectEnabled", autoRejectEnabled)
        .put("trafficCheckEnabled", trafficCheckEnabled)
        .put("reject99RiskAreaBadge", reject99RiskAreaBadge)
        .put("rejectUncertainLocation", rejectUncertainLocation)
        .put("uberCustomHourlyEnabled", uberCustomHourlyEnabled)
        .put("uberMinHourlyRate", uberMinHourlyRate)
        .put("negociaHourlyEnabled", negociaHourlyEnabled)
        .put("negociaMinHourlyRate", negociaMinHourlyRate)

    companion object {
        fun fromJson(o: JSONObject): ModePreset? {
            val id = o.optString("id").trim()
            val name = o.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) return null
            return ModePreset(
                id = id,
                name = name,
                iconKey = o.optString("iconKey", "bolt").ifBlank { "bolt" },
                tagline = o.optString("tagline", ""),
                custom = o.optBoolean("custom", false),
                linkedZonePresetId = o.optString("linkedZonePresetId", ""),
                filterByHourlyRateEnabled = o.optBoolean("filterByHourlyRateEnabled", true),
                minHourlyRate = o.optDouble("minHourlyRate", 30.0),
                useNetHourlyRate = o.optBoolean("useNetHourlyRate", true),
                filterByPricePerKmEnabled = o.optBoolean("filterByPricePerKmEnabled", true),
                minPricePerKm = o.optDouble("minPricePerKm", 1.30),
                filterByPickupDistEnabled = o.optBoolean("filterByPickupDistEnabled", true),
                maxPickupDistanceKm = o.optDouble("maxPickupDistanceKm", 2.0),
                filterByTotalDistEnabled = o.optBoolean("filterByTotalDistEnabled", false),
                maxTotalDistanceKm = o.optDouble("maxTotalDistanceKm", 18.0),
                filterByMinPriceEnabled = o.optBoolean("filterByMinPriceEnabled", true),
                minRidePrice = o.optDouble("minRidePrice", 7.0),
                filterByRatingEnabled = o.optBoolean("filterByRatingEnabled", true),
                minRating = o.optDouble("minRating", 4.75),
                rejectNewPassenger = o.optBoolean("rejectNewPassenger", false),
                rejectUberMultiStopRides = o.optBoolean("rejectUberMultiStopRides", false),
                autoAcceptInsideArea = o.optBoolean("autoAcceptInsideArea", true),
                autoRejectEnabled = o.optBoolean("autoRejectEnabled", true),
                trafficCheckEnabled = o.optBoolean("trafficCheckEnabled", false),
                reject99RiskAreaBadge = o.optBoolean("reject99RiskAreaBadge", true),
                rejectUncertainLocation = o.optBoolean("rejectUncertainLocation", false),
                uberCustomHourlyEnabled = o.optBoolean("uberCustomHourlyEnabled", false),
                uberMinHourlyRate = o.optDouble("uberMinHourlyRate", 32.0),
                negociaHourlyEnabled = o.optBoolean("negociaHourlyEnabled", false),
                negociaMinHourlyRate = o.optDouble("negociaMinHourlyRate", 34.0)
            )
        }
    }
}

/**
 * Preset de região de atuação (mapa + regras espaciais + ruas manuais).
 * Permite alternar rápido entre regiões (ex.: Zona Norte, Centro, Cidade Livre) ou modo Casa.
 */
data class ZonePreset(
    val id: String,
    val name: String,
    val isHomePreset: Boolean = false,
    val zonesEnabled: Boolean = true,
    val requireBothPickupAndDropoff: Boolean = true,
    val allowInterZoneRides: Boolean = true,
    val acceptRidesIntoArea: Boolean = true,
    val mapZones: List<MapZone> = emptyList(),
    val manualAllowedStreets: List<String> = emptyList(),
    val blockedKeywords: List<String> = emptyList()
) {
    fun applyTo(base: FilterConfig): FilterConfig {
        val primary = mapZones
            .firstOrNull { it.mode == ZoneMode.ALLOWED && it.shape == ZoneShape.POLYGON && it.points.size >= 3 }
            ?.points
            .orEmpty()
        val combinedAllowed = (mapZones.flatMap { it.streetNames } + manualAllowedStreets)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        return base.copy(
            zonesEnabled = zonesEnabled,
            requireBothPickupAndDropoff = requireBothPickupAndDropoff,
            allowInterZoneRides = allowInterZoneRides,
            acceptRidesIntoArea = acceptRidesIntoArea,
            mapZones = mapZones,
            polygonPoints = primary,
            manualAllowedStreets = manualAllowedStreets,
            allowedKeywords = combinedAllowed,
            blockedKeywords = blockedKeywords
        )
    }

    fun syncFrom(cfg: FilterConfig): ZonePreset = copy(
        zonesEnabled = cfg.zonesEnabled,
        requireBothPickupAndDropoff = cfg.requireBothPickupAndDropoff,
        allowInterZoneRides = cfg.allowInterZoneRides,
        acceptRidesIntoArea = cfg.acceptRidesIntoArea,
        mapZones = cfg.mapZones,
        manualAllowedStreets = cfg.manualAllowedStreets,
        blockedKeywords = cfg.blockedKeywords
    )

    fun toJson(serializeZones: (List<MapZone>) -> JSONArray): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("isHomePreset", isHomePreset)
        .put("zonesEnabled", zonesEnabled)
        .put("requireBothPickupAndDropoff", requireBothPickupAndDropoff)
        .put("allowInterZoneRides", allowInterZoneRides)
        .put("acceptRidesIntoArea", acceptRidesIntoArea)
        .put("mapZones", serializeZones(mapZones))
        .put("manualAllowedStreets", JSONArray(manualAllowedStreets))
        .put("blockedKeywords", JSONArray(blockedKeywords))

    companion object {
        fun fromJson(o: JSONObject, parseZones: (String) -> List<MapZone>): ZonePreset? {
            val id = o.optString("id").trim()
            val name = o.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) return null
            val zonesArr = o.optJSONArray("mapZones")?.toString() ?: "[]"
            fun strList(key: String): List<String> {
                val arr = o.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf(String::isNotEmpty) }
            }
            return ZonePreset(
                id = id,
                name = name,
                isHomePreset = o.optBoolean("isHomePreset", false),
                zonesEnabled = o.optBoolean("zonesEnabled", true),
                requireBothPickupAndDropoff = o.optBoolean("requireBothPickupAndDropoff", true),
                allowInterZoneRides = o.optBoolean("allowInterZoneRides", true),
                acceptRidesIntoArea = o.optBoolean("acceptRidesIntoArea", true),
                mapZones = parseZones(zonesArr),
                manualAllowedStreets = strList("manualAllowedStreets"),
                blockedKeywords = strList("blockedKeywords")
            )
        }
    }
}

object PresetDefaults {

    fun defaultModePresets(vehicle: VehicleProfile): List<ModePreset> = when (vehicle) {
        VehicleProfile.MOTO -> listOf(
            ModePreset(
                id = "giro_rapido",
                name = "Fluxo Rápido",
                iconKey = "bolt",
                tagline = "Baixa demanda · foco em giro constante",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 25.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 1.10,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 2.5,
                filterByTotalDistEnabled = false,
                maxTotalDistanceKm = 22.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 6.0,
                filterByRatingEnabled = true,
                minRating = 4.70,
                autoAcceptInsideArea = false,
                autoRejectEnabled = true,
                trafficCheckEnabled = false,
                rejectUberMultiStopRides = false,
                rejectNewPassenger = false,
                reject99RiskAreaBadge = false,
                rejectUncertainLocation = false,
                uberMinHourlyRate = 26.0,
                negociaMinHourlyRate = 28.0
            ),
            ModePreset(
                id = "equilibrado",
                name = "Equilibrado",
                iconKey = "scale",
                tagline = "Melhor média para rodar o turno inteiro",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 30.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 1.30,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 2.0,
                filterByTotalDistEnabled = false,
                maxTotalDistanceKm = 18.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 7.0,
                filterByRatingEnabled = true,
                minRating = 4.75,
                autoAcceptInsideArea = true,
                autoRejectEnabled = true,
                trafficCheckEnabled = true,
                rejectUberMultiStopRides = false,
                rejectNewPassenger = false,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = false,
                uberMinHourlyRate = 32.0,
                negociaMinHourlyRate = 34.0
            ),
            ModePreset(
                id = "so_file",
                name = "Seletivo",
                iconKey = "flame",
                tagline = "Alta demanda · máxima rentabilidade por hora",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 42.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 1.70,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 1.5,
                filterByTotalDistEnabled = true,
                maxTotalDistanceKm = 14.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 9.0,
                filterByRatingEnabled = true,
                minRating = 4.82,
                autoAcceptInsideArea = true,
                autoRejectEnabled = true,
                trafficCheckEnabled = true,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = false,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = true,
                uberMinHourlyRate = 44.0,
                negociaMinHourlyRate = 46.0
            ),
            ModePreset(
                id = "noite_segura",
                name = "Noite Segura",
                iconKey = "shield",
                tagline = "Filtro rígido de nota, conta nova e risco",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 34.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 1.45,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 1.8,
                filterByTotalDistEnabled = true,
                maxTotalDistanceKm = 12.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 8.5,
                filterByRatingEnabled = true,
                minRating = 4.85,
                autoAcceptInsideArea = false,
                autoRejectEnabled = true,
                trafficCheckEnabled = false,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = true,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = true,
                uberMinHourlyRate = 36.0,
                negociaMinHourlyRate = 38.0
            )
        )

        VehicleProfile.CARRO -> listOf(
            ModePreset(
                id = "giro_rapido",
                name = "Fluxo Rápido",
                iconKey = "bolt",
                tagline = "Baixa demanda · giro contínuo cobrindo custos",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 40.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 1.80,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 2.8,
                filterByTotalDistEnabled = false,
                maxTotalDistanceKm = 28.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 9.0,
                filterByRatingEnabled = true,
                minRating = 4.75,
                autoAcceptInsideArea = false,
                autoRejectEnabled = true,
                trafficCheckEnabled = false,
                rejectUberMultiStopRides = false,
                rejectNewPassenger = false,
                reject99RiskAreaBadge = false,
                rejectUncertainLocation = false,
                uberMinHourlyRate = 42.0,
                negociaMinHourlyRate = 44.0
            ),
            ModePreset(
                id = "equilibrado",
                name = "Equilibrado",
                iconKey = "scale",
                tagline = "Meta saudável para o dia inteiro no carro",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 48.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 2.10,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 2.5,
                filterByTotalDistEnabled = false,
                maxTotalDistanceKm = 22.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 11.0,
                filterByRatingEnabled = true,
                minRating = 4.80,
                autoAcceptInsideArea = true,
                autoRejectEnabled = true,
                trafficCheckEnabled = true,
                rejectUberMultiStopRides = false,
                rejectNewPassenger = false,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = false,
                uberMinHourlyRate = 50.0,
                negociaMinHourlyRate = 52.0
            ),
            ModePreset(
                id = "so_file",
                name = "Seletivo",
                iconKey = "flame",
                tagline = "Alta demanda · lucro máximo por hora",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 62.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 2.60,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 1.8,
                filterByTotalDistEnabled = true,
                maxTotalDistanceKm = 16.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 15.0,
                filterByRatingEnabled = true,
                minRating = 4.88,
                autoAcceptInsideArea = true,
                autoRejectEnabled = true,
                trafficCheckEnabled = true,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = false,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = true,
                uberMinHourlyRate = 65.0,
                negociaMinHourlyRate = 68.0
            ),
            ModePreset(
                id = "noite_segura",
                name = "Noite Segura",
                iconKey = "shield",
                tagline = "Proteção máxima contra conta nova e risco",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 52.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 2.35,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 2.0,
                filterByTotalDistEnabled = true,
                maxTotalDistanceKm = 15.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 13.0,
                filterByRatingEnabled = true,
                minRating = 4.90,
                autoAcceptInsideArea = false,
                autoRejectEnabled = true,
                trafficCheckEnabled = false,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = true,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = true,
                uberMinHourlyRate = 55.0,
                negociaMinHourlyRate = 56.0
            )
        )
    }

    fun buildInitialZonePresets(cfg: FilterConfig): List<ZonePreset> = listOf(
        ZonePreset(
            id = "minha_area",
            name = "Minha Área",
            isHomePreset = false,
            zonesEnabled = true,
            requireBothPickupAndDropoff = cfg.requireBothPickupAndDropoff,
            allowInterZoneRides = cfg.allowInterZoneRides,
            acceptRidesIntoArea = cfg.acceptRidesIntoArea,
            mapZones = cfg.mapZones,
            manualAllowedStreets = cfg.manualAllowedStreets,
            blockedKeywords = cfg.blockedKeywords
        ),
        ZonePreset(
            id = "cidade_livre",
            name = "Cidade Livre",
            isHomePreset = false,
            zonesEnabled = false,
            requireBothPickupAndDropoff = false,
            allowInterZoneRides = true,
            acceptRidesIntoArea = true,
            mapZones = emptyList(),
            manualAllowedStreets = emptyList(),
            blockedKeywords = cfg.blockedKeywords
        )
    )
}
