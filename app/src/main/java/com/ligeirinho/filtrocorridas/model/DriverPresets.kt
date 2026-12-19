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
    MOTO("moto", "Moto", 47.0, 6.29),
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
    val trafficCheckEnabled: Boolean = true,
    val trafficTimeCheckEnabled: Boolean = false,
    val trafficRouteAction: String = if (trafficCheckEnabled) FilterConfig.TRAFFIC_ACTION_DECIDE else FilterConfig.TRAFFIC_ACTION_ACCEPT,
    val trafficRouteMarginMeters: Int = FilterConfig.TRAFFIC_ROUTE_MARGIN_DEFAULT_METERS,
    val trafficTimeAction: String = if (trafficTimeCheckEnabled) FilterConfig.TRAFFIC_ACTION_DECIDE else FilterConfig.TRAFFIC_ACTION_ACCEPT,
    val trafficTimeMarginMinutes: Int = FilterConfig.TRAFFIC_TIME_MARGIN_DEFAULT_MINUTES,
    val reject99RiskAreaBadge: Boolean = true,
    val rejectUncertainLocation: Boolean = false,
    val uberCustomHourlyEnabled: Boolean = false,
    val uberMinHourlyRate: Double = 32.0,
    val negociaHourlyEnabled: Boolean = false,
    val negociaMinHourlyRate: Double = 34.0
) {
    fun effectiveTrafficRouteAction(): String {
        val normalized = FilterConfig.normalizeTrafficAction(trafficRouteAction)
        return when {
            !trafficCheckEnabled && normalized == FilterConfig.TRAFFIC_ACTION_DECIDE -> FilterConfig.TRAFFIC_ACTION_ACCEPT
            trafficCheckEnabled && normalized == FilterConfig.TRAFFIC_ACTION_ACCEPT -> FilterConfig.TRAFFIC_ACTION_DECIDE
            else -> normalized
        }
    }

    fun effectiveTrafficTimeAction(): String {
        val normalized = FilterConfig.normalizeTrafficAction(trafficTimeAction)
        return when {
            !trafficTimeCheckEnabled && normalized == FilterConfig.TRAFFIC_ACTION_DECIDE -> FilterConfig.TRAFFIC_ACTION_ACCEPT
            trafficTimeCheckEnabled && normalized == FilterConfig.TRAFFIC_ACTION_ACCEPT -> FilterConfig.TRAFFIC_ACTION_DECIDE
            else -> normalized
        }
    }

    fun withTrafficRouteAction(action: String): ModePreset {
        val normalized = FilterConfig.normalizeTrafficAction(action)
        return copy(
            trafficRouteAction = normalized,
            trafficCheckEnabled = normalized != FilterConfig.TRAFFIC_ACTION_ACCEPT
        )
    }

    fun withTrafficTimeAction(action: String): ModePreset {
        val normalized = FilterConfig.normalizeTrafficAction(action)
        return copy(
            trafficTimeAction = normalized,
            trafficTimeCheckEnabled = normalized != FilterConfig.TRAFFIC_ACTION_ACCEPT
        )
    }

    fun applyTo(base: FilterConfig): FilterConfig {
        val effRoute = effectiveTrafficRouteAction()
        val effTime = effectiveTrafficTimeAction()
        return base.copy(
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
            // V7 (30/11/2026): "Aceitar sozinho", "Recusar sozinho", "Area de risco (99)" e "Endereco incerto"
            // ficam em Ajustes > Apps e Zonas > Seguranca.
            // V3.52: Trajeto real (rota/km/passarela/zonas) e Tempo com transito (atraso/R$/h) tem 3 niveis
            // (reject/decide/accept) + margem configuravel, preservando booleans legados em sincronia.
            trafficCheckEnabled = effRoute != FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficTimeCheckEnabled = effTime != FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficRouteAction = effRoute,
            trafficRouteMarginMeters = FilterConfig.clampTrafficRouteMarginMeters(trafficRouteMarginMeters),
            trafficTimeAction = effTime,
            trafficTimeMarginMinutes = FilterConfig.clampTrafficTimeMarginMinutes(trafficTimeMarginMinutes),
            uberCustomHourlyEnabled = uberCustomHourlyEnabled,
            uberMinHourlyRate = uberMinHourlyRate,
            negociaHourlyEnabled = negociaHourlyEnabled,
            negociaMinHourlyRate = negociaMinHourlyRate
        )
    }

    fun syncFrom(cfg: FilterConfig): ModePreset {
        val effRoute = cfg.effectiveTrafficRouteAction()
        val effTime = cfg.effectiveTrafficTimeAction()
        return copy(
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
            trafficCheckEnabled = effRoute != FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficTimeCheckEnabled = effTime != FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficRouteAction = effRoute,
            trafficRouteMarginMeters = cfg.effectiveTrafficRouteMarginMeters(),
            trafficTimeAction = effTime,
            trafficTimeMarginMinutes = cfg.effectiveTrafficTimeMarginMinutes(),
            uberCustomHourlyEnabled = cfg.uberCustomHourlyEnabled,
            uberMinHourlyRate = cfg.uberMinHourlyRate,
            negociaHourlyEnabled = cfg.negociaHourlyEnabled,
            negociaMinHourlyRate = cfg.negociaMinHourlyRate
        )
    }

    fun toJson(): JSONObject {
        val effRoute = effectiveTrafficRouteAction()
        val effTime = effectiveTrafficTimeAction()
        return JSONObject()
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
            .put("trafficCheckEnabled", effRoute != FilterConfig.TRAFFIC_ACTION_ACCEPT)
            .put("trafficTimeCheckEnabled", effTime != FilterConfig.TRAFFIC_ACTION_ACCEPT)
            .put("trafficRouteAction", effRoute)
            .put("trafficRouteMarginMeters", FilterConfig.clampTrafficRouteMarginMeters(trafficRouteMarginMeters))
            .put("trafficTimeAction", effTime)
            .put("trafficTimeMarginMinutes", FilterConfig.clampTrafficTimeMarginMinutes(trafficTimeMarginMinutes))
            .put("reject99RiskAreaBadge", reject99RiskAreaBadge)
            .put("rejectUncertainLocation", rejectUncertainLocation)
            .put("uberCustomHourlyEnabled", uberCustomHourlyEnabled)
            .put("uberMinHourlyRate", uberMinHourlyRate)
            .put("negociaHourlyEnabled", negociaHourlyEnabled)
            .put("negociaMinHourlyRate", negociaMinHourlyRate)
    }

    companion object {
        fun fromJson(o: JSONObject, defaultTrafficTime: Boolean = false): ModePreset? {
            val id = o.optString("id").trim()
            val name = o.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) return null
            val hasSplitField = o.has("trafficTimeCheckEnabled")
            val legacyRouteEnabled = if (hasSplitField) o.optBoolean("trafficCheckEnabled", true) else true
            val legacyTimeEnabled = o.optBoolean("trafficTimeCheckEnabled", defaultTrafficTime)
            val routeFallback = if (legacyRouteEnabled) FilterConfig.TRAFFIC_ACTION_DECIDE else FilterConfig.TRAFFIC_ACTION_ACCEPT
            val timeFallback = if (legacyTimeEnabled) FilterConfig.TRAFFIC_ACTION_DECIDE else FilterConfig.TRAFFIC_ACTION_ACCEPT
            val routeAction = if (o.has("trafficRouteAction")) {
                FilterConfig.normalizeTrafficAction(o.optString("trafficRouteAction"), fallback = routeFallback)
            } else {
                routeFallback
            }
            val timeAction = if (o.has("trafficTimeAction")) {
                FilterConfig.normalizeTrafficAction(o.optString("trafficTimeAction"), fallback = timeFallback)
            } else {
                timeFallback
            }
            val routeMargin = FilterConfig.clampTrafficRouteMarginMeters(
                o.optInt("trafficRouteMarginMeters", FilterConfig.TRAFFIC_ROUTE_MARGIN_DEFAULT_METERS)
            )
            val timeMargin = FilterConfig.clampTrafficTimeMarginMinutes(
                o.optInt("trafficTimeMarginMinutes", FilterConfig.TRAFFIC_TIME_MARGIN_DEFAULT_MINUTES)
            )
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
                // Propostas salvas antes da v3.50 (sem o campo trafficTimeCheckEnabled) passam a ter
                // trajeto real LIGADO (decide) e tempo com transito conforme o veiculo (Moto=accept, Carro=decide).
                trafficCheckEnabled = routeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT,
                trafficTimeCheckEnabled = timeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT,
                trafficRouteAction = routeAction,
                trafficRouteMarginMeters = routeMargin,
                trafficTimeAction = timeAction,
                trafficTimeMarginMinutes = timeMargin,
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
    /** Preset padrao Cidade Livre: sempre sem zonas/desenho, filtra apenas regras basicas. */
    val isFreeCity: Boolean get() = id == PresetDefaults.FREE_CITY_ZONE_ID

    fun applyTo(base: FilterConfig): FilterConfig {
        if (isFreeCity) {
            return base.copy(
                zonesEnabled = false,
                requireBothPickupAndDropoff = false,
                allowInterZoneRides = true,
                acceptRidesIntoArea = true,
                mapZones = emptyList(),
                polygonPoints = emptyList(),
                manualAllowedStreets = emptyList(),
                allowedKeywords = emptyList(),
                blockedKeywords = blockedKeywords
            )
        }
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

    fun syncFrom(cfg: FilterConfig): ZonePreset = if (isFreeCity) {
        copy(
            zonesEnabled = false,
            requireBothPickupAndDropoff = false,
            allowInterZoneRides = true,
            acceptRidesIntoArea = true,
            mapZones = emptyList(),
            manualAllowedStreets = emptyList(),
            blockedKeywords = cfg.blockedKeywords
        )
    } else {
        copy(
            zonesEnabled = cfg.zonesEnabled,
            requireBothPickupAndDropoff = cfg.requireBothPickupAndDropoff,
            allowInterZoneRides = cfg.allowInterZoneRides,
            acceptRidesIntoArea = cfg.acceptRidesIntoArea,
            mapZones = cfg.mapZones,
            manualAllowedStreets = cfg.manualAllowedStreets,
            blockedKeywords = cfg.blockedKeywords
        )
    }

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
            val isFreeCity = id == PresetDefaults.FREE_CITY_ZONE_ID
            return ZonePreset(
                id = id,
                name = name,
                isHomePreset = o.optBoolean("isHomePreset", false),
                zonesEnabled = if (isFreeCity) false else o.optBoolean("zonesEnabled", true),
                requireBothPickupAndDropoff = if (isFreeCity) false else o.optBoolean("requireBothPickupAndDropoff", true),
                allowInterZoneRides = if (isFreeCity) true else o.optBoolean("allowInterZoneRides", true),
                acceptRidesIntoArea = if (isFreeCity) true else o.optBoolean("acceptRidesIntoArea", true),
                mapZones = if (isFreeCity) emptyList() else parseZones(zonesArr),
                manualAllowedStreets = if (isFreeCity) emptyList() else strList("manualAllowedStreets"),
                blockedKeywords = strList("blockedKeywords")
            )
        }
    }
}

object PresetDefaults {

    fun defaultModePresets(vehicle: VehicleProfile): List<ModePreset> = when (vehicle) {
        // Moto: as propostas do app do dono (registro do celular, 06/12/2026), padrao de quem instala.
        VehicleProfile.MOTO -> listOf(
            ModePreset(
                id = "giro_rapido",
                name = "Fluxo Rápido",
                iconKey = "bolt",
                tagline = "Baixa demanda · foco em giro constante",
                filterByHourlyRateEnabled = false,
                minHourlyRate = 25.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 1.40,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 3.0,
                filterByTotalDistEnabled = false,
                maxTotalDistanceKm = 20.0,
                filterByMinPriceEnabled = false,
                minRidePrice = 5.0,
                filterByRatingEnabled = true,
                minRating = 4.75,
                autoAcceptInsideArea = false,
                autoRejectEnabled = true,
                trafficCheckEnabled = true,
                trafficTimeCheckEnabled = false,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = false,
                reject99RiskAreaBadge = false,
                rejectUncertainLocation = false,
                uberCustomHourlyEnabled = false,
                negociaHourlyEnabled = false,
                uberMinHourlyRate = 25.0,
                negociaMinHourlyRate = 25.0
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
                filterByMinPriceEnabled = false,
                minRidePrice = 7.0,
                filterByRatingEnabled = true,
                minRating = 4.80,
                autoAcceptInsideArea = true,
                autoRejectEnabled = true,
                trafficCheckEnabled = true,
                trafficTimeCheckEnabled = false,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = false,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = false,
                uberCustomHourlyEnabled = true,
                negociaHourlyEnabled = true,
                uberMinHourlyRate = 30.0,
                negociaMinHourlyRate = 30.0
            ),
            ModePreset(
                id = "so_file",
                name = "Seletivo",
                iconKey = "flame",
                tagline = "Alta demanda · máxima rentabilidade por hora",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 35.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 1.40,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 1.5,
                filterByTotalDistEnabled = false,
                maxTotalDistanceKm = 10.0,
                filterByMinPriceEnabled = true,
                minRidePrice = 6.0,
                filterByRatingEnabled = true,
                minRating = 4.85,
                autoAcceptInsideArea = true,
                autoRejectEnabled = true,
                trafficCheckEnabled = true,
                trafficTimeCheckEnabled = false,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = true,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = true,
                uberCustomHourlyEnabled = true,
                negociaHourlyEnabled = true,
                uberMinHourlyRate = 35.0,
                negociaMinHourlyRate = 35.0
            ),
            ModePreset(
                id = "noite_segura",
                name = "Noite Segura",
                iconKey = "shield",
                tagline = "Filtro rígido de nota, conta nova e risco",
                filterByHourlyRateEnabled = true,
                minHourlyRate = 35.0,
                useNetHourlyRate = true,
                filterByPricePerKmEnabled = true,
                minPricePerKm = 1.40,
                filterByPickupDistEnabled = true,
                maxPickupDistanceKm = 1.5,
                filterByTotalDistEnabled = true,
                maxTotalDistanceKm = 25.0,
                filterByMinPriceEnabled = false,
                minRidePrice = 6.0,
                filterByRatingEnabled = true,
                minRating = 4.85,
                autoAcceptInsideArea = false,
                autoRejectEnabled = true,
                trafficCheckEnabled = true,
                trafficTimeCheckEnabled = false,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = true,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = true,
                uberCustomHourlyEnabled = true,
                negociaHourlyEnabled = true,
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
                trafficCheckEnabled = true,
                trafficTimeCheckEnabled = true,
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
                trafficTimeCheckEnabled = true,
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
                trafficTimeCheckEnabled = true,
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
                trafficCheckEnabled = true,
                trafficTimeCheckEnabled = true,
                rejectUberMultiStopRides = true,
                rejectNewPassenger = true,
                reject99RiskAreaBadge = true,
                rejectUncertainLocation = true,
                uberMinHourlyRate = 55.0,
                negociaMinHourlyRate = 56.0
            )
        )
    }

    const val FREE_CITY_ZONE_ID = "cidade_livre"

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
            id = FREE_CITY_ZONE_ID,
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
