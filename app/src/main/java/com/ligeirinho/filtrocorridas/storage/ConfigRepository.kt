package com.ligeirinho.filtrocorridas.storage

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.BlockedMatcher
import com.ligeirinho.filtrocorridas.engine.BlockedPlace
import com.ligeirinho.filtrocorridas.engine.ZoneShare
import com.ligeirinho.filtrocorridas.model.DualConflictPolicy
import com.ligeirinho.filtrocorridas.model.FavoriteRideItem
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.LearnedPlace
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ModePreset
import com.ligeirinho.filtrocorridas.model.PresetDefaults
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.model.RunState
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZonePreset
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import com.ligeirinho.filtrocorridas.overlay.ColorBlindMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import com.ligeirinho.filtrocorridas.util.PT_BR
import com.ligeirinho.filtrocorridas.util.AppLog
import com.ligeirinho.filtrocorridas.util.logFailure
import com.ligeirinho.filtrocorridas.util.LogPrivacy
import com.ligeirinho.filtrocorridas.BuildConfig
import androidx.core.content.edit
import com.ligeirinho.filtrocorridas.util.JsonLists

/**
 * Persiste configuracoes, zonas do mapa (poligonos e circulos permitidos/proibidos),
 * historico das ultimas corridas, lista de passageiros/horarios favoritos e logs persistentes em arquivo.
 */
class ConfigRepository(private val appContext: Context) {

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        ensureDiskLogsLoaded(appContext)
    }

    fun load(): FilterConfig = synchronized(vehicleLock) {
        cachedConfig ?: readConfig(loadVehicleProfile()).also { cachedConfig = it }
    }

    private fun scoped(profile: VehicleProfile, key: String) = "v6_${profile.key}_$key"

    private fun readConfig(activeVehicle: VehicleProfile): FilterConfig {
        // Valores globais anteriores à separação ficam como base de migração, sem novas escritas.
        fun key(name: String): String = scoped(activeVehicle, name).takeIf { prefs.contains(it) } ?: name
        val allowed = prefs.getString(KEY_ALLOWED, "")
            .orEmpty()
            .split("\n", ",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val blocked = prefs.getString(KEY_BLOCKED, "")
            .orEmpty()
            .split("\n", ",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val polygonPoints = parsePolygon(prefs.getString(KEY_POLYGON, "[]").orEmpty())
        val rawZonesJson = prefs.getString(KEY_MAP_ZONES, null)
        val parsedZones = if (!rawZonesJson.isNullOrBlank()) {
            parseMapZones(rawZonesJson, backupName = "zonas")
        } else {
            emptyList()
        }

        // Migracao automatica: se o usuario ja tinha um poligono salvo na versao anterior,
        // transforma em Zona Permitida #1 para nao perder nada
        val finalZones = if (parsedZones.isNotEmpty()) {
            parsedZones
        } else if (polygonPoints.size >= 3) {
            listOf(
                MapZone(
                    id = 1L,
                    name = "Área Permitida 1",
                    mode = ZoneMode.ALLOWED,
                    shape = ZoneShape.POLYGON,
                    points = polygonPoints
                )
            )
        } else {
            emptyList()
        }

        val primaryPoly = finalZones
            .firstOrNull { it.mode == ZoneMode.ALLOWED && it.shape == ZoneShape.POLYGON && it.points.size >= 3 }
            ?.points
            ?: polygonPoints

        val hints = prefs.getString(key(KEY_REJECT_HINTS), null)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.ifEmpty { FilterConfig.DEFAULT_REJECT_HINTS }
            ?: FilterConfig.DEFAULT_REJECT_HINTS

        // 2.1: o limite do encaixe passou a ser "falta da corrida + ida ate o proximo passageiro" (padrao 3 min)
        if (!prefs.getBoolean(KEY_CHAIN_RULE_V2, false)) {
            prefs.edit { putBoolean(KEY_CHAIN_RULE_V2, true).putInt(KEY_CHAIN_MAX_WAIT, 3) }
        }

        // Usuario que ja usava o app antes da V4: preserva as regras atuais dele dentro do preset ativo
        val hadPreV4Config = prefs.getBoolean(KEY_DEFAULTS_V2_APPLIED, false)
        if (hadPreV4Config && !prefs.contains(KEY_MODE_PRESETS_MOTO)) {
            prefs.edit { putBoolean(KEY_PRE_V4_UPGRADE, true) }
        }

        // Padrao de instalacao nova (06/12/2026): espelha os ajustes reais do dono (exceto zonas)
        if (!hadPreV4Config) {
            prefs.edit {
                putBoolean(KEY_DEFAULTS_V2_APPLIED, true)
                putBoolean(KEY_ENABLED, true)
                // Até a escolha na primeira configuração, inclusive se a tela for fechada.
                putBoolean(KEY_AUTO_REJECT, false)
                putBoolean(KEY_AUTO_ACCEPT, false)
                putBoolean(KEY_AUTO_CONTINUE, false)
                putBoolean(KEY_YELLOW_CARD_OUTSIDE, true)
                putBoolean(KEY_FILTER_RATING, true)
                putLong(KEY_MIN_RATING, java.lang.Double.doubleToRawLongBits(4.75))
                putBoolean(KEY_FILTER_PICKUP_DIST, true)
                putLong(KEY_MAX_PICKUP_DIST, java.lang.Double.doubleToRawLongBits(3.0))
                putBoolean(KEY_FILTER_HOURLY, false)
                putLong(KEY_MIN_HOURLY, java.lang.Double.doubleToRawLongBits(25.0))
                putBoolean(KEY_USE_NET_HOURLY, true)
                putBoolean(KEY_FILTER_PRICE_PER_KM, true)
                putLong(KEY_MIN_PRICE_PER_KM, java.lang.Double.doubleToRawLongBits(1.40))
                putBoolean(KEY_REJECT_RISK_BADGE, false)
                putBoolean(KEY_REJECT_UBER_STOPS, true)
                putInt(KEY_BANNER_SCALE, 2)
                putLong(KEY_FUEL_PRICE, java.lang.Double.doubleToRawLongBits(6.29))
                putBoolean(KEY_SAVE_RIDE_SCREENSHOTS, false)
            }
        }

        val legacyRouteEnabled = if (!prefs.getBoolean(KEY_MIG_THREE_POINT_ROUTE, false)) {
            prefs.edit {
                putBoolean(KEY_MIG_THREE_POINT_ROUTE, true)
                putBoolean(KEY_TRAFFIC_CHECK, true)
                putLong(KEY_TRAFFIC_MIN_KM, java.lang.Double.doubleToRawLongBits(0.0))
            }
            true
        } else {
            prefs.getBoolean(key(KEY_TRAFFIC_CHECK), true)
        }
        val legacyTimeEnabled = run {
            val defaultByVehicle = activeVehicle == VehicleProfile.CARRO
            if (!prefs.getBoolean(KEY_MIG_SPLIT_ROUTE_TRAFFIC, false)) {
                prefs.edit {
                    putBoolean(KEY_MIG_SPLIT_ROUTE_TRAFFIC, true)
                    putBoolean(KEY_TRAFFIC_TIME_CHECK, defaultByVehicle)
                }
                defaultByVehicle
            } else {
                prefs.getBoolean(key(KEY_TRAFFIC_TIME_CHECK), defaultByVehicle)
            }
        }
        val loadedTrafficRouteAction = if (prefs.contains(key(KEY_TRAFFIC_ROUTE_ACTION))) {
            FilterConfig.normalizeTrafficAction(
                prefs.getString(key(KEY_TRAFFIC_ROUTE_ACTION), null),
                fallback = if (legacyRouteEnabled) FilterConfig.TRAFFIC_ACTION_DECIDE else FilterConfig.TRAFFIC_ACTION_ACCEPT
            )
        } else {
            if (legacyRouteEnabled) FilterConfig.TRAFFIC_ACTION_DECIDE else FilterConfig.TRAFFIC_ACTION_ACCEPT
        }
        val loadedTrafficTimeAction = if (prefs.contains(key(KEY_TRAFFIC_TIME_ACTION))) {
            FilterConfig.normalizeTrafficAction(
                prefs.getString(key(KEY_TRAFFIC_TIME_ACTION), null),
                fallback = if (legacyTimeEnabled) FilterConfig.TRAFFIC_ACTION_DECIDE else FilterConfig.TRAFFIC_ACTION_ACCEPT
            )
        } else {
            if (legacyTimeEnabled) FilterConfig.TRAFFIC_ACTION_DECIDE else FilterConfig.TRAFFIC_ACTION_ACCEPT
        }
        val loadedTrafficRouteMarginMeters = FilterConfig.clampTrafficRouteMarginMeters(
            prefs.getInt(key(KEY_TRAFFIC_ROUTE_MARGIN_METERS), FilterConfig.TRAFFIC_ROUTE_MARGIN_DEFAULT_METERS)
        )
        val loadedTrafficTimeMarginMinutes = FilterConfig.clampTrafficTimeMarginMinutes(
            prefs.getInt(key(KEY_TRAFFIC_TIME_MARGIN_MINUTES), FilterConfig.TRAFFIC_TIME_MARGIN_DEFAULT_MINUTES)
        )

        val activeFuel = loadVehicleFuel(activeVehicle)
        val loaded = FilterConfig(
            vehicleProfile = activeVehicle,
            vehicleRevision = prefs.getLong(KEY_VEHICLE_REVISION, 0L),
            isEnabled = prefs.getBoolean(KEY_ENABLED, true),
            actionsPaused = prefs.getBoolean(KEY_ACTIONS_PAUSED, false),
            nineNineModuleEnabled = prefs.getBoolean(key(KEY_MOD_99), true),
            uberModuleEnabled = prefs.getBoolean(key(KEY_MOD_UBER), true),
            dualConflictGuardEnabled = prefs.getBoolean(key(KEY_DUAL_CONFLICT_GUARD), true),
            dualConflictPolicy = prefs.getString(key(KEY_DUAL_CONFLICT_POLICY), DualConflictPolicy.BLOCK_AUTO_ACCEPT_ONLY.name)
                ?.let { raw -> runCatching { DualConflictPolicy.valueOf(raw) }.getOrNull() }
                ?: DualConflictPolicy.BLOCK_AUTO_ACCEPT_ONLY,
            chainAcrossAppsEnabled = prefs.getBoolean(key(KEY_CHAIN_APPS), true),
            chainMaxWaitMin = prefs.getInt(key(KEY_CHAIN_MAX_WAIT), 3).coerceIn(1, 30),
            rejectUberMultiStopRides = prefs.getBoolean(key(KEY_REJECT_UBER_STOPS), true),
            autoRejectEnabled = prefs.getBoolean(key(KEY_AUTO_REJECT), true),
            autoAcceptInsideArea = prefs.getBoolean(key(KEY_AUTO_ACCEPT), true),
            autoAcceptDelaySeconds = FilterConfig.clampAutoActionDelaySeconds(
                prefs.getInt(key(KEY_AUTO_ACCEPT_DELAY_SEC), FilterConfig.AUTO_ACTION_DELAY_MIN_SECONDS)
            ),
            autoRejectDelaySeconds = FilterConfig.clampAutoActionDelaySeconds(
                prefs.getInt(key(KEY_AUTO_REJECT_DELAY_SEC), FilterConfig.AUTO_ACTION_DELAY_MIN_SECONDS)
            ),
            autoClickContinueEnabled = prefs.getBoolean(key(KEY_AUTO_CONTINUE), true),
            humanDelayEnabled = prefs.getBoolean(key(KEY_HUMAN_DELAY), true),
            floatingButtonEnabled = prefs.getBoolean(KEY_FLOATING_BTN, false),
            floatingButtonSize = prefs.getInt(KEY_FLOATING_BTN_SIZE, 1).coerceIn(0, 2),
            floatingButtonAlwaysOnTop = prefs.getBoolean(KEY_FLOATING_BTN_ALWAYS, false),
            offButtonMinutes = prefs.getInt(KEY_OFF_BUTTON_MIN, 10),
            batterySaverInRide = prefs.getBoolean(KEY_BATTERY_SAVER, false),
            favoriteAlertsEnabled = prefs.getBoolean(KEY_FAV_ALERTS, true),
            zonesEnabled = if (!isGoHomeActive() && prefs.getString(KEY_ACTIVE_ZONE_PRESET, null) == PresetDefaults.FREE_CITY_ZONE_ID) {
                false
            } else {
                prefs.getBoolean(KEY_ZONES_ENABLED, true)
            },
            requireBothPickupAndDropoff = prefs.getBoolean(key(KEY_REQUIRE_BOTH), true),
            allowInterZoneRides = prefs.getBoolean(key(KEY_ALLOW_INTER_ZONE), true),
            autoAcceptInterZone = prefs.getBoolean(key(KEY_AUTO_ACCEPT_INTER_ZONE), false),
            autoAcceptInterZoneIds = prefs.getString(key(KEY_AUTO_ACCEPT_INTER_ZONE_IDS), "")
                .orEmpty()
                .split(",")
                .mapNotNull { it.trim().toLongOrNull() }
                .toSet(),
            yellowCardOutsideAreaEnabled = prefs.getBoolean(key(KEY_YELLOW_CARD_OUTSIDE), true),
            acceptRidesIntoArea = prefs.getBoolean(key(KEY_INTO_AREA), true),
            // Opção removida do app a pedido do dono (21/11/2026): a regra do lado ímpar da Av. Brasil não vale mais
            avBrasilOddSideOnly = false,
            reject99RiskAreaBadge = prefs.getBoolean(key(KEY_REJECT_RISK_BADGE), false),
            rejectUncertainLocation = prefs.getBoolean(key(KEY_REJECT_UNCERTAIN), false),
            polygonPoints = primaryPoly,
            mapZones = finalZones,
            allowedKeywords = allowed,
            manualAllowedStreets = loadManualStreets(allowed, finalZones),
            blockedKeywords = blocked,
            blockedPlaces = loadBlockedPlaces(blocked),
            trustedStreets = loadTrustedStreets(),
            learnedPlaces = loadLearnedPlaces(),
            streetIndex = loadStreetIndex(),
            filterByRatingEnabled = prefs.getBoolean(key(KEY_FILTER_RATING), true),
            minRating = getDouble(key(KEY_MIN_RATING), 4.75),
            rejectNewPassenger = prefs.getBoolean(key(KEY_REJECT_NEW_PASSENGER), false),
            filterByPickupDistEnabled = prefs.getBoolean(key(KEY_FILTER_PICKUP_DIST), true),
            maxPickupDistanceKm = getDouble(key(KEY_MAX_PICKUP_DIST), 3.0),
            filterByTotalDistEnabled = prefs.getBoolean(key(KEY_FILTER_TOTAL_DIST), false),
            maxTotalDistanceKm = getDouble(key(KEY_MAX_TOTAL_DIST), 20.0),
            filterByMinPriceEnabled = prefs.getBoolean(key(KEY_FILTER_MIN_PRICE), false),
            minRidePrice = getDouble(key(KEY_MIN_RIDE_PRICE), 5.0),
            filterByHourlyRateEnabled = prefs.getBoolean(key(KEY_FILTER_HOURLY), false),
            minHourlyRate = getDouble(key(KEY_MIN_HOURLY), 25.0),
            uberCustomHourlyEnabled = prefs.getBoolean(key(KEY_UBER_CUSTOM_HOURLY), false),
            uberMinHourlyRate = getDouble(key(KEY_UBER_MIN_HOURLY), 25.0),
            negociaHourlyEnabled = prefs.getBoolean(key(KEY_NEGOCIA_HOURLY), false),
            negociaMinHourlyRate = getDouble(key(KEY_NEGOCIA_MIN_HOURLY), 25.0),
            trafficCheckEnabled = loadedTrafficRouteAction != FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficTimeCheckEnabled = loadedTrafficTimeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficRouteAction = loadedTrafficRouteAction,
            trafficRouteMarginMeters = loadedTrafficRouteMarginMeters,
            trafficTimeAction = loadedTrafficTimeAction,
            trafficTimeMarginMinutes = loadedTrafficTimeMarginMinutes,
            trafficMinTotalKm = getDouble(key(KEY_TRAFFIC_MIN_KM), 0.0),
            // 21/11: sem opcao carro/moto: a rota e sempre calculada como carro (bate com a 99 para moto)
            trafficVehicle = "car",
            useNetHourlyRate = prefs.getBoolean(key(KEY_USE_NET_HOURLY), true),
            filterByPricePerKmEnabled = prefs.getBoolean(key(KEY_FILTER_PRICE_PER_KM), true),
            minPricePerKm = getDouble(key(KEY_MIN_PRICE_PER_KM), 1.40),
            zoneCardColorsEnabled = prefs.getBoolean(KEY_ZONE_CARD_COLORS, false),
            darkThemeEnabled = prefs.getBoolean(KEY_DARK_THEME, false),
            bannerScale = prefs.getInt(KEY_BANNER_SCALE, 2),
            showRideInfoBannerEnabled = prefs.getBoolean(KEY_SHOW_RIDE_BANNER, true),
            bannerAutoHideSeconds = prefs.getInt(KEY_BANNER_DURATION_SEC, 5).coerceIn(1, 30),
            showProfitMarginPct = prefs.getBoolean(KEY_SHOW_PROFIT_MARGIN_PCT, false),
            showRatePerMin = prefs.getBoolean(KEY_SHOW_RATE_PER_MIN, false),
            cardMetricOrder = FilterConfig.normalizeCardMetricOrder(prefs.getString(KEY_CARD_METRIC_ORDER, FilterConfig.CARD_METRIC_ORDER_DEFAULT)),
            offerSoundsEnabled = prefs.getBoolean(KEY_OFFER_SOUNDS_ENABLED, false),
            standaloneTtsSummaryEnabled = prefs.getBoolean(KEY_STANDALONE_TTS_SUMMARY, false),
            saveScreenshotFilter = FilterConfig.normalizeScreenshotFilter(prefs.getString(KEY_SAVE_SCREENSHOT_FILTER, FilterConfig.SCREENSHOT_FILTER_ALL)),
            adaptiveDriverOcrEnabled = run {
                val scopedKey = scoped(activeVehicle, KEY_ADAPTIVE_DRIVER_OCR)
                when {
                    prefs.contains(scopedKey) -> prefs.getBoolean(scopedKey, activeVehicle == VehicleProfile.CARRO)
                    activeVehicle == VehicleProfile.CARRO -> true
                    else -> prefs.getBoolean(KEY_ADAPTIVE_DRIVER_OCR, false)
                }
            },
            colorBlindMode = ColorBlindMode.fromKey(prefs.getString(KEY_COLOR_BLIND_MODE, ColorBlindMode.NORMAL.key)).key,
            colorInsideHex = prefs.getString(KEY_COLOR_INSIDE, "#0A2E1D") ?: "#0A2E1D",
            colorOutsideHex = prefs.getString(KEY_COLOR_OUTSIDE, "#330A0A") ?: "#330A0A",
            colorInterZoneHex = prefs.getString(KEY_COLOR_INTER_ZONE, "#271252") ?: "#271252",
            colorYellowReturnHex = prefs.getString(KEY_COLOR_YELLOW_RETURN, "#3B2806") ?: "#3B2806",
            fuelCostEnabled = prefs.getBoolean(key(KEY_FUEL_ENABLED), true),
            fuelType = activeFuel.fuelType,
            fuelPricePerUnit = activeFuel.fuelPricePerUnit,
            kmPerUnit = activeFuel.kmPerUnit,
            voiceCommandsEnabled = prefs.getBoolean(KEY_VOICE_COMMANDS, false),
            voicePauseInRide = prefs.getBoolean(KEY_VOICE_PAUSE_IN_RIDE, true),
            voiceSpeakSummaryEnabled = prefs.getBoolean(KEY_VOICE_SPEAK_SUMMARY, false),
            rejectButtonHints = hints,
            debugMode = prefs.getBoolean(KEY_DEBUG, false),
            xrayDiagnosticEnabled = prefs.getBoolean(KEY_XRAY_DIAGNOSTIC, false),
            saveRideScreenshotsEnabled = prefs.getBoolean(KEY_SAVE_RIDE_SCREENSHOTS, false),
            maxRideHistory = maxRideHistory()
        )
        return loaded
    }

    private fun android.content.SharedPreferences.Editor.putVehicleSettings(config: FilterConfig) {
        fun key(name: String) = scoped(config.vehicleProfile, name)
        putBoolean(key(KEY_MOD_99), config.nineNineModuleEnabled)
        putBoolean(key(KEY_MOD_UBER), config.uberModuleEnabled)
        putBoolean(key(KEY_DUAL_CONFLICT_GUARD), config.dualConflictGuardEnabled)
        putString(key(KEY_DUAL_CONFLICT_POLICY), config.dualConflictPolicy.name)
        putBoolean(key(KEY_CHAIN_APPS), config.chainAcrossAppsEnabled)
        putInt(key(KEY_CHAIN_MAX_WAIT), config.chainMaxWaitMin.coerceIn(1, 30))
        putBoolean(key(KEY_REJECT_UBER_STOPS), config.rejectUberMultiStopRides)
        putBoolean(key(KEY_AUTO_REJECT), config.autoRejectEnabled)
        putBoolean(key(KEY_AUTO_ACCEPT), config.autoAcceptInsideArea)
        putInt(key(KEY_AUTO_ACCEPT_DELAY_SEC), config.effectiveAutoAcceptDelaySeconds())
        putInt(key(KEY_AUTO_REJECT_DELAY_SEC), config.effectiveAutoRejectDelaySeconds())
        putBoolean(key(KEY_AUTO_CONTINUE), config.autoClickContinueEnabled)
        putBoolean(key(KEY_HUMAN_DELAY), config.humanDelayEnabled)
        putBoolean(key(KEY_REQUIRE_BOTH), config.requireBothPickupAndDropoff)
        putBoolean(key(KEY_ALLOW_INTER_ZONE), config.allowInterZoneRides)
        putBoolean(key(KEY_AUTO_ACCEPT_INTER_ZONE), config.autoAcceptInterZone)
        putString(key(KEY_AUTO_ACCEPT_INTER_ZONE_IDS), config.autoAcceptInterZoneIds.sorted().joinToString(","))
        putBoolean(key(KEY_YELLOW_CARD_OUTSIDE), config.yellowCardOutsideAreaEnabled)
        putBoolean(key(KEY_INTO_AREA), config.acceptRidesIntoArea)
        putBoolean(key(KEY_AV_BRASIL_ODD), config.avBrasilOddSideOnly)
        putBoolean(key(KEY_REJECT_RISK_BADGE), config.reject99RiskAreaBadge)
        putBoolean(key(KEY_REJECT_UNCERTAIN), config.rejectUncertainLocation)
        putBoolean(key(KEY_FILTER_RATING), config.filterByRatingEnabled)
        putLong(key(KEY_MIN_RATING), java.lang.Double.doubleToRawLongBits(config.minRating))
        putBoolean(key(KEY_REJECT_NEW_PASSENGER), config.rejectNewPassenger)
        putBoolean(key(KEY_FILTER_PICKUP_DIST), config.filterByPickupDistEnabled)
        putLong(key(KEY_MAX_PICKUP_DIST), java.lang.Double.doubleToRawLongBits(config.maxPickupDistanceKm))
        putBoolean(key(KEY_FILTER_TOTAL_DIST), config.filterByTotalDistEnabled)
        putLong(key(KEY_MAX_TOTAL_DIST), java.lang.Double.doubleToRawLongBits(config.maxTotalDistanceKm))
        putBoolean(key(KEY_FILTER_MIN_PRICE), config.filterByMinPriceEnabled)
        putLong(key(KEY_MIN_RIDE_PRICE), java.lang.Double.doubleToRawLongBits(config.minRidePrice))
        putBoolean(key(KEY_FILTER_HOURLY), config.filterByHourlyRateEnabled)
        putLong(key(KEY_MIN_HOURLY), java.lang.Double.doubleToRawLongBits(config.minHourlyRate))
        putBoolean(key(KEY_UBER_CUSTOM_HOURLY), config.uberCustomHourlyEnabled)
        putLong(key(KEY_UBER_MIN_HOURLY), java.lang.Double.doubleToRawLongBits(config.uberMinHourlyRate))
        putBoolean(key(KEY_NEGOCIA_HOURLY), config.negociaHourlyEnabled)
        putLong(key(KEY_NEGOCIA_MIN_HOURLY), java.lang.Double.doubleToRawLongBits(config.negociaMinHourlyRate))
        val effRouteAction = config.effectiveTrafficRouteAction()
        val effTimeAction = config.effectiveTrafficTimeAction()
        putBoolean(key(KEY_TRAFFIC_CHECK), effRouteAction != FilterConfig.TRAFFIC_ACTION_ACCEPT)
        putBoolean(key(KEY_TRAFFIC_TIME_CHECK), effTimeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT)
        putString(key(KEY_TRAFFIC_ROUTE_ACTION), effRouteAction)
        putInt(key(KEY_TRAFFIC_ROUTE_MARGIN_METERS), config.effectiveTrafficRouteMarginMeters())
        putString(key(KEY_TRAFFIC_TIME_ACTION), effTimeAction)
        putInt(key(KEY_TRAFFIC_TIME_MARGIN_MINUTES), config.effectiveTrafficTimeMarginMinutes())
        putLong(key(KEY_TRAFFIC_MIN_KM), java.lang.Double.doubleToRawLongBits(config.trafficMinTotalKm))
        putString(key(KEY_TRAFFIC_VEHICLE), config.trafficVehicle)
        putBoolean(key(KEY_USE_NET_HOURLY), config.useNetHourlyRate)
        putBoolean(key(KEY_FILTER_PRICE_PER_KM), config.filterByPricePerKmEnabled)
        putLong(key(KEY_MIN_PRICE_PER_KM), java.lang.Double.doubleToRawLongBits(config.minPricePerKm))
        putBoolean(key(KEY_ADAPTIVE_DRIVER_OCR), config.adaptiveDriverOcrEnabled)
        putBoolean(key(KEY_FUEL_ENABLED), config.fuelCostEnabled)
        putString(key(KEY_REJECT_HINTS), config.rejectButtonHints.joinToString(","))
    }

    fun save(config: FilterConfig) = synchronized(vehicleLock) {
        if (!config.sameVehicleSession(load())) return@synchronized
        val polyArray = JSONArray()
        config.polygonPoints.forEach { (lat, lng) ->
            polyArray.put(JSONArray().put(lat).put(lng))
        }

        val zonesArray = serializeMapZones(config.mapZones)
        val activeVehicle = loadVehicleProfile()

        prefs.edit {
            putBoolean(KEY_ENABLED, config.isEnabled)
            putBoolean(KEY_ACTIONS_PAUSED, config.actionsPaused)
            putVehicleSettings(config)
            putBoolean(KEY_FLOATING_BTN, config.floatingButtonEnabled)
            putInt(KEY_FLOATING_BTN_SIZE, config.floatingButtonSize)
            putBoolean(KEY_FLOATING_BTN_ALWAYS, config.floatingButtonAlwaysOnTop)
            putInt(KEY_OFF_BUTTON_MIN, config.offButtonMinutes)
            putBoolean(KEY_BATTERY_SAVER, config.batterySaverInRide)
            putBoolean(KEY_FAV_ALERTS, config.favoriteAlertsEnabled)
            putBoolean(KEY_ZONES_ENABLED, config.zonesEnabled)
            putString(KEY_POLYGON, polyArray.toString())
            putString(KEY_MAP_ZONES, zonesArray.toString())
            putString(KEY_ALLOWED, config.allowedKeywords.joinToString("\n"))
            putString(KEY_MANUAL_ALLOWED, config.manualAllowedStreets.joinToString("\n"))
            putString(KEY_BLOCKED, config.blockedKeywords.joinToString("\n"))
            // 22/11: o transito vai so pelo nosso servidor; apaga a chave propria que tenha ficado guardada
            remove(KEY_TRAFFIC_API_KEY)
            putBoolean(KEY_ZONE_CARD_COLORS, config.zoneCardColorsEnabled)
            putBoolean(KEY_DARK_THEME, config.darkThemeEnabled)
            putInt(KEY_BANNER_SCALE, config.bannerScale)
            putBoolean(KEY_SHOW_RIDE_BANNER, config.showRideInfoBannerEnabled)
            putInt(KEY_BANNER_DURATION_SEC, config.bannerAutoHideSeconds.coerceIn(1, 30))
            putBoolean(KEY_SHOW_PROFIT_MARGIN_PCT, config.showProfitMarginPct)
            putBoolean(KEY_SHOW_RATE_PER_MIN, config.showRatePerMin)
            putString(KEY_CARD_METRIC_ORDER, FilterConfig.normalizeCardMetricOrder(config.cardMetricOrder))
            putBoolean(KEY_OFFER_SOUNDS_ENABLED, config.offerSoundsEnabled)
            putBoolean(KEY_STANDALONE_TTS_SUMMARY, config.standaloneTtsSummaryEnabled)
            putString(KEY_SAVE_SCREENSHOT_FILTER, FilterConfig.normalizeScreenshotFilter(config.saveScreenshotFilter))
            putString(KEY_COLOR_BLIND_MODE, ColorBlindMode.fromKey(config.colorBlindMode).key)
            putString(KEY_COLOR_INSIDE, config.colorInsideHex)
            putString(KEY_COLOR_OUTSIDE, config.colorOutsideHex)
            putString(KEY_COLOR_INTER_ZONE, config.colorInterZoneHex)
            putString(KEY_COLOR_YELLOW_RETURN, config.colorYellowReturnHex)
            putString(KEY_FUEL_TYPE, config.fuelType)
            putLong(KEY_FUEL_PRICE, java.lang.Double.doubleToRawLongBits(config.fuelPricePerUnit))
            putLong(KEY_KM_PER_UNIT, java.lang.Double.doubleToRawLongBits(config.kmPerUnit))
            putString(fuelTypeKeyFor(activeVehicle), config.fuelType)
            putLong(fuelPriceKeyFor(activeVehicle), java.lang.Double.doubleToRawLongBits(config.fuelPricePerUnit))
            putLong(kmPerUnitKeyFor(activeVehicle), java.lang.Double.doubleToRawLongBits(config.kmPerUnit))
            putBoolean(KEY_VOICE_COMMANDS, config.voiceCommandsEnabled)
            putBoolean(KEY_VOICE_PAUSE_IN_RIDE, config.voicePauseInRide)
            putBoolean(KEY_VOICE_SPEAK_SUMMARY, config.voiceSpeakSummaryEnabled)
            putBoolean(KEY_DEBUG, config.debugMode)
            putBoolean(KEY_XRAY_DIAGNOSTIC, config.xrayDiagnosticEnabled)
            putBoolean(KEY_SAVE_RIDE_SCREENSHOTS, config.saveRideScreenshotsEnabled)
            putInt(KEY_MAX_HISTORY, config.maxRideHistory.coerceIn(MIN_HISTORY_ITEMS, MAX_HISTORY_ITEMS))
        }
        invalidateCache()
    }

    fun setEnabledQuick(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_ENABLED, enabled) }
        invalidateCache()
    }

    /**
     * Grava ON / PAUSA / OFF de uma vez, direto no disco (commit = true, e nao apply()): no OFF a
     * Acessibilidade e desligada e o processo pode morrer logo em seguida; com apply() a gravacao podia
     * se perder e o app voltaria no estado antigo.
     */
    fun setRunStateQuick(state: RunState) {
        prefs.edit {
            putBoolean(KEY_ENABLED, state != RunState.OFF)
            putBoolean(KEY_ACTIONS_PAUSED, state == RunState.PAUSED)
        }
        invalidateCache()
    }

    fun addAllowedKeyword(keyword: String) {
        val clean = keyword.trim()
        if (clean.isEmpty()) return
        val current = load()
        if (current.allowedKeywords.none { it.equals(clean, ignoreCase = true) }) {
            save(
                current.copy(
                    allowedKeywords = current.allowedKeywords + clean,
                    manualAllowedStreets = (current.manualAllowedStreets + clean).distinctBy { it.lowercase() }
                )
            )
        }
        // Marcada por voce a partir do historico = rua confiavel (aprova so pelo nome, mesmo sem numero)
        addTrustedStreet(clean)
    }

    // --- Ruas confiaveis (marcadas manualmente) e indice de ruas internas/divisa ---
    // Ficam em chaves proprias: o save() geral NAO as sobrescreve (evita perder o indice com uma copia antiga da config).

    fun loadTrustedStreets(): List<String> =
        prefs.getString(KEY_TRUSTED_STREETS, "")
            .orEmpty()
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun addTrustedStreet(name: String) {
        // O historico guarda o embarque como "UBER: Rua X, Bairro" -> tira o prefixo e fica so com a rua
        val stripped = name.replace(Regex("""^\s*(uber|99)\s*:\s*""", RegexOption.IGNORE_CASE), "").trim()
        val clean = AddressParser.parse(stripped).streetRaw?.trim() ?: return // so logradouros viram "confiaveis"
        if (clean.length < 3) return
        val current = loadTrustedStreets()
        if (current.none { it.equals(clean, ignoreCase = true) }) {
            prefs.edit { putString(KEY_TRUSTED_STREETS, (current + clean).joinToString("\n")) }
            invalidateCache()
        }
    }

    fun removeTrustedStreet(name: String) {
        val current = loadTrustedStreets()
        prefs.edit {
            putString(KEY_TRUSTED_STREETS, current.filterNot { it.equals(name.trim(), ignoreCase = true) }.joinToString("\n"))
        }
        invalidateCache()
    }

    fun loadStreetIndex(): Map<Long, ZoneStreetIndex> {
        val raw = prefs.getString(KEY_STREET_INDEX, null)
        fun names(o: JSONObject, key: String): List<String> {
            val a = o.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() }
        }
        val list = readJsonList(raw, "Índice de ruas", backupName = null) { o, _ ->
            ZoneStreetIndex(
                zoneId = o.getLong("zoneId"),
                geometryHash = o.optString("geometryHash"),
                complete = o.optBoolean("complete", false),
                internalStreets = names(o, "internal"),
                touchingStreets = names(o, "touching"),
                builtAtMs = o.optLong("builtAtMs", 0L),
                wideStreets = names(o, "wide"),
                schemaVersion = o.optInt("schemaVersion", 1)
            )
        }
        return list.associateByTo(LinkedHashMap()) { it.zoneId }
    }

    fun saveStreetIndex(index: Map<Long, ZoneStreetIndex>) {
        val arr = JSONArray()
        index.values.forEach { idx ->
            arr.put(
                JSONObject()
                    .put("zoneId", idx.zoneId)
                    .put("geometryHash", idx.geometryHash)
                    .put("complete", idx.complete)
                    .put("internal", JSONArray(idx.internalStreets))
                    .put("touching", JSONArray(idx.touchingStreets))
                    .put("builtAtMs", idx.builtAtMs)
                    .put("wide", JSONArray(idx.wideStreets))
                    .put("schemaVersion", idx.schemaVersion)
            )
        }
        prefs.edit { putString(KEY_STREET_INDEX, arr.toString()) }
        invalidateCache()
    }

    // --- Locais bloqueados pelo endereco (aprendidos das ofertas ou achados no mapa) ---
    // Chave propria: o save() geral nao mexe (a tela de ajustes nao conhece essa lista).

    /** "Local" que na verdade e so a rua com o mesmo nome do termo (sem numero): nao serve como local. */
    private fun isStreetOnlyPlace(p: BlockedPlace): Boolean {
        if (p.number.isNotBlank()) return false
        val st = com.ligeirinho.filtrocorridas.engine.TextNormalizer.normalize(p.street)
        val t = com.ligeirinho.filtrocorridas.engine.TextNormalizer.normalize(p.term).trim()
        return t.isNotEmpty() && st.contains(t)
    }

    /** So os locais cujo nome ainda esta na lista de bloqueados (tirou o nome da lista = esquece o local). */
    fun loadBlockedPlaces(activeTerms: List<String>): List<BlockedPlace> {
        if (activeTerms.isEmpty()) return emptyList()
        return loadAllBlockedPlacesRaw().filter { p ->
            p.term.isNotEmpty() && activeTerms.any { it.trim().equals(p.term, ignoreCase = true) }
        }
    }

    /** Acrescenta locais (sem repetir). @return os que eram novos. */
    fun addBlockedPlaces(places: List<BlockedPlace>): List<BlockedPlace> {
        if (places.isEmpty()) return emptyList()
        val all = loadAllBlockedPlacesRaw().toMutableList()
        val added = mutableListOf<BlockedPlace>()
        for (p in places) {
            val idx = all.indexOfFirst { BlockedMatcher.samePlace(it, p) || (it.term.equals(p.term, true) && it.lat == null && p.lat != null && it.number == p.number) }
            if (idx < 0) {
                all.add(p)
                added.add(p)
            } else if (all[idx].lat == null && p.lat != null) {
                all[idx] = all[idx].copy(lat = p.lat, lng = p.lng)
                added.add(p)
            }
        }
        if (added.isNotEmpty()) {
            val arr = JSONArray()
            all.takeLast(200).forEach { p ->
                val o = JSONObject().put("term", p.term).put("street", p.street).put("number", p.number)
                p.lat?.let { o.put("lat", it) }
                p.lng?.let { o.put("lng", it) }
                arr.put(o)
            }
            prefs.edit { putString(KEY_BLOCKED_PLACES, arr.toString()) }
            invalidateCache()
        }
        return added
    }

    /** Nome bloqueado ja procurado no mapa (nao procura de novo a cada religada do servico). */
    fun isBlockedTermChecked(term: String): Boolean =
        prefs.getStringSet(KEY_BLOCKED_CHECKED, emptySet()).orEmpty().contains(term.trim().lowercase())

    fun markBlockedTermChecked(term: String) {
        val cur = prefs.getStringSet(KEY_BLOCKED_CHECKED, emptySet()).orEmpty().toMutableSet()
        if (cur.add(term.trim().lowercase())) prefs.edit { putStringSet(KEY_BLOCKED_CHECKED, cur) }
    }

    private fun loadAllBlockedPlacesRaw(): List<BlockedPlace> {
        val raw = prefs.getString(KEY_BLOCKED_PLACES, null)
        return readJsonList(raw, "Locais bloqueados", backupName = "locais_bloqueados") { o, _ ->
            BlockedPlace(
                term = o.optString("term").trim(),
                street = o.optString("street").trim(),
                number = o.optString("number").trim(),
                lat = if (o.has("lat")) o.optDouble("lat") else null,
                lng = if (o.has("lng")) o.optDouble("lng") else null
            ).takeUnless { isStreetOnlyPlace(it) }
        }
    }

    fun addBlockedKeyword(keyword: String) {
        val clean = keyword.trim()
        if (clean.isEmpty()) return
        val current = load()
        if (current.blockedKeywords.none { it.equals(clean, ignoreCase = true) }) {
            save(current.copy(blockedKeywords = current.blockedKeywords + clean))
        }
    }

    // --- Locais aprendidos (coordenadas exatas confirmadas pelo motorista no embarque/destino) ---

    fun loadLearnedPlaces(): List<LearnedPlace> {
        val raw = prefs.getString(KEY_LEARNED_PLACES, null)
        return readJsonList(raw, "Locais aprendidos", backupName = "locais_aprendidos") { o, _ ->
            val key = o.optString("key").trim()
            val label = o.optString("label").trim()
            val lat = o.optDouble("lat", Double.NaN)
            val lng = o.optDouble("lng", Double.NaN)
            if (key.isEmpty() || label.isEmpty() || !lat.isFinite() || !lng.isFinite()) return@readJsonList null
            LearnedPlace(
                key = key,
                label = label,
                lat = lat,
                lng = lng,
                savedAt = o.optLong("savedAt", 0L),
                streetCore = o.optString("streetCore").trim(),
                number = o.optString("number").trim(),
                neighborhood = o.optString("neighborhood").trim(),
                poiKey = o.optString("poiKey").trim()
            )
        }
    }

    private fun persistLearnedPlaces(list: List<LearnedPlace>) {
        val arr = JSONArray()
        list.sortedByDescending { it.savedAt }.take(MAX_LEARNED_PLACES).forEach { p ->
            arr.put(
                JSONObject()
                    .put("key", p.key)
                    .put("label", p.label)
                    .put("lat", p.lat)
                    .put("lng", p.lng)
                    .put("savedAt", p.savedAt)
                    .put("streetCore", p.streetCore)
                    .put("number", p.number)
                    .put("neighborhood", p.neighborhood)
                    .put("poiKey", p.poiKey)
            )
        }
        prefs.edit { putString(KEY_LEARNED_PLACES, arr.toString()) }
        invalidateCache()
    }

    fun saveLearnedPlaces(newPlaces: List<LearnedPlace>): List<LearnedPlace> {
        if (newPlaces.isEmpty()) return loadLearnedPlaces()
        val byKey = LinkedHashMap<String, LearnedPlace>()
        loadLearnedPlaces().forEach { byKey[it.key] = it }
        newPlaces.forEach { byKey[it.key] = it }
        val merged = byKey.values.sortedByDescending { it.savedAt }.take(MAX_LEARNED_PLACES)
        persistLearnedPlaces(merged)
        return merged
    }

    fun removeLearnedPlace(key: String): List<LearnedPlace> {
        val next = loadLearnedPlaces().filterNot { it.key == key }
        persistLearnedPlaces(next)
        return next
    }

    fun clearLearnedPlaces() {
        persistLearnedPlaces(emptyList())
    }

    // --- Historico de corridas ---

    fun getRideHistory(): List<RideHistoryItem> {
        val raw = prefs.getString(KEY_HISTORY, "[]")
        return readJsonList(raw, "Histórico de corridas", backupName = "historico") { obj, _ ->
            RideHistoryItem(
                id = obj.optLong("id"),
                timeFormatted = obj.optString("time"),
                pickupAddress = obj.optString("pickup"),
                dropoffAddress = obj.optString("dropoff"),
                priceText = obj.optString("price"),
                pricePerKmText = obj.optString("pricePerKm"),
                hourlyRateText = obj.optString("hourly"),
                ratingText = obj.optString("rating"),
                isInsideArea = obj.optBoolean("inside"),
                reason = obj.optString("reason"),
                screenshotPath = obj.optString("screenshotPath", ""),
                vehicleProfile = VehicleProfile.fromKey(obj.optString("vehicle", VehicleProfile.MOTO.key)).key
            )
        }
    }

    fun getRideHistory(vehicle: VehicleProfile): List<RideHistoryItem> =
        getRideHistory().filter { it.vehicleProfile == vehicle.key }


    private fun serializeHistoryList(items: List<RideHistoryItem>): JSONArray {
        val arr = JSONArray()
        items.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("time", r.timeFormatted)
                    .put("pickup", r.pickupAddress)
                    .put("dropoff", r.dropoffAddress)
                    .put("price", r.priceText)
                    .put("pricePerKm", r.pricePerKmText)
                    .put("hourly", r.hourlyRateText)
                    .put("rating", r.ratingText)
                    .put("inside", r.isInsideArea)
                    .put("reason", r.reason)
                    .put("screenshotPath", r.screenshotPath)
                    .put("vehicle", r.vehicleProfile)
            )
        }
        return arr
    }

    /** Opcao de desenvolvedor: quantas corridas (com foto) o historico guarda. Padrao 500. */
    fun maxRideHistory(): Int = prefs.getInt(KEY_MAX_HISTORY, MAX_HISTORY_ITEMS).coerceIn(MIN_HISTORY_ITEMS, MAX_HISTORY_ITEMS)

    fun addRideHistory(item: RideHistoryItem) {
        val limit = maxRideHistory()
        val allItems = listOf(item) + getRideHistory()
        val updated = allItems.take(limit)
        val retainedPaths = updated.mapNotNull { it.screenshotPath.takeIf { p -> p.isNotBlank() } }.toSet()
        val pathsToDelete = allItems.drop(limit)
            .map { it.screenshotPath }
            .filter { it.isNotBlank() && it !in retainedPaths }
        if (pathsToDelete.isNotEmpty()) {
            logIoExecutor.execute {
                pathsToDelete.forEach { path ->
                    runCatching { File(path).delete() }.logFailure("print:apagar", "Apagar foto antiga do histórico")
                }
            }
        }
        val arr = serializeHistoryList(updated)
        prefs.edit {
            putString(KEY_HISTORY, arr.toString())
        }

        if (item.isInsideArea) {
            setLastCandidateForFavorite(item)
        }
        _historyFlow.value = updated
    }

    /**
     * Apaga todos os prints silenciosos do armazenamento interno privado do app
     * e limpa os caminhos salvos nos cards do historico.
     */
    fun clearAllRideScreenshots(): Int {
        val removed = clearRideScreenshotsOnDisk(appContext)
        val current = getRideHistory()
        if (current.any { it.screenshotPath.isNotBlank() }) {
            val cleaned = current.map { it.copy(screenshotPath = "") }
            prefs.edit {
                putString(KEY_HISTORY, serializeHistoryList(cleaned).toString())
            }
            _historyFlow.value = cleaned
        }
        return removed
    }

    fun setLastCandidateForFavorite(item: RideHistoryItem) {
        val obj = JSONObject()
            .put("id", item.id)
            .put("time", item.timeFormatted)
            .put("pickup", item.pickupAddress)
            .put("dropoff", item.dropoffAddress)
            .put("price", item.priceText)
            .put("pricePerKm", item.pricePerKmText)
            .put("hourly", item.hourlyRateText)
            .put("rating", item.ratingText)
            .put("inside", item.isInsideArea)
            .put("reason", item.reason)
            .put("vehicle", item.vehicleProfile)
        prefs.edit { putString(KEY_LAST_CANDIDATE, obj.toString()) }
    }

    fun getLastCandidateForFavorite(): RideHistoryItem? {
        val raw = prefs.getString(KEY_LAST_CANDIDATE, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            RideHistoryItem(
                id = obj.optLong("id"),
                timeFormatted = obj.optString("time"),
                pickupAddress = obj.optString("pickup"),
                dropoffAddress = obj.optString("dropoff"),
                priceText = obj.optString("price"),
                pricePerKmText = obj.optString("pricePerKm"),
                hourlyRateText = obj.optString("hourly"),
                ratingText = obj.optString("rating"),
                isInsideArea = obj.optBoolean("inside"),
                reason = obj.optString("reason"),
                vehicleProfile = VehicleProfile.fromKey(obj.optString("vehicle", VehicleProfile.MOTO.key)).key
            )
        } catch (e: Exception) {
            AppLog.failure("dados:ultima", "Última corrida para favoritar ilegível", e, appContext)
            null
        }
    }

    /**
     * Ruas digitadas pelo motorista. Instalação antiga (sem a chave): são as da lista geral que não vieram
     * do mapa de nenhuma zona.
     */
    private fun loadManualStreets(allowed: List<String>, zones: List<MapZone>): List<String> {
        val raw = prefs.getString(KEY_MANUAL_ALLOWED, null)
        if (raw != null) return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        val fromZones = zones.flatMap { it.streetNames }.map { it.lowercase() }.toSet()
        return allowed.filter { it.lowercase() !in fromZones }
    }

    // --- Passageiros / Horarios Favoritos ---

    fun getFavorites(): List<FavoriteRideItem> {
        val raw = prefs.getString(KEY_FAVORITES, "[]")
        return readJsonList(raw, "Favoritos", backupName = "favoritos") { obj, _ ->
            FavoriteRideItem(
                id = obj.optLong("id"),
                passengerName = obj.optString("passengerName", ""),
                rideTimeFormatted = obj.optString("rideTime"),
                dateFormatted = obj.optString("date"),
                pickupAddress = obj.optString("pickup"),
                dropoffAddress = obj.optString("dropoff"),
                pickupLat = obj.optDouble("pLat", 0.0),
                pickupLng = obj.optDouble("pLng", 0.0),
                dropoffLat = obj.optDouble("dLat", 0.0),
                dropoffLng = obj.optDouble("dLng", 0.0),
                priceText = obj.optString("price"),
                ratingText = obj.optString("rating")
            )
        }.sortedBy { it.rideTimeFormatted }
    }

    fun addFavorite(item: FavoriteRideItem) {
        val current = getFavorites().filterNot {
            it.pickupAddress.equals(item.pickupAddress, ignoreCase = true) &&
                it.rideTimeFormatted == item.rideTimeFormatted
        }
        val updated = (current + item).sortedBy { it.rideTimeFormatted }
        saveFavoritesList(updated)
    }

    fun deleteFavorite(id: Long) {
        val updated = getFavorites().filterNot { it.id == id }
        saveFavoritesList(updated)
    }

    private fun saveFavoritesList(list: List<FavoriteRideItem>) {
        val arr = JSONArray()
        list.forEach { f ->
            arr.put(
                JSONObject()
                    .put("id", f.id)
                    .put("passengerName", f.passengerName)
                    .put("rideTime", f.rideTimeFormatted)
                    .put("date", f.dateFormatted)
                    .put("pickup", f.pickupAddress)
                    .put("dropoff", f.dropoffAddress)
                    .put("pLat", f.pickupLat)
                    .put("pLng", f.pickupLng)
                    .put("dLat", f.dropoffLat)
                    .put("dLng", f.dropoffLng)
                    .put("price", f.priceText)
                    .put("rating", f.ratingText)
            )
        }
        prefs.edit { putString(KEY_FAVORITES, arr.toString()) }
    }

    private fun getDouble(key: String, defaultVal: Double): Double {
        return java.lang.Double.longBitsToDouble(
            prefs.getLong(key, java.lang.Double.doubleToRawLongBits(defaultVal))
        )
    }

    private fun parsePolygon(json: String): List<Pair<Double, Double>> {
        return try {
            val arr = JSONArray(json)
            val list = mutableListOf<Pair<Double, Double>>()
            for (i in 0 until arr.length()) {
                val pt = arr.getJSONArray(i)
                list.add(pt.getDouble(0) to pt.getDouble(1))
            }
            list
        } catch (e: Exception) {
            AppLog.failure("dados:poligono", "Área antiga (versão anterior) ilegível", e, appContext, everyMs = 10 * 60_000L)
            emptyList()
        }
    }

    // --- Trocar zonas com outro motorista (arquivo .json pelo WhatsApp) ---

    /** Arquivo com as suas zonas (liberadas, proibidas, nomes, cores e ruas de cada uma). */
    fun exportZonesJson(): String {
        val cfg = load()
        return JSONObject()
            .put("tipo", ZoneShare.FILE_KIND)
            .put("versao", ZoneShare.FILE_VERSION)
            .put("app", "Ligeirinho")
            .put("criadoEm", SimpleDateFormat("dd/MM/yyyy HH:mm", PT_BR).format(Date()))
            .put("zonas", serializeMapZones(cfg.mapZones))
            .toString()
    }

    /** Le um arquivo de zonas (o deste app ou so a lista de zonas). null = nao e um arquivo de zonas. */
    fun parseZonesFile(text: String): List<MapZone>? {
        val trimmed = text.trim().removePrefix("\uFEFF")
        val arr: JSONArray = when {
            trimmed.startsWith("{") -> {
                val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
                if (obj.optString("tipo") != ZoneShare.FILE_KIND && !obj.has("zonas")) return null
                obj.optJSONArray("zonas") ?: return null
            }
            trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
            else -> return null
        }
        return parseMapZones(arr.toString()).filter { ZoneShare.isValid(it) }.takeIf { it.isNotEmpty() }
    }

    /**
     * Grava as zonas recebidas (substituindo ou juntando com as suas). As ruas de cada zona vem junto,
     * e o indice de ruas internas/divisa e refeito sozinho na proxima vez que o app abrir.
     */
    fun importZones(incoming: List<MapZone>, replace: Boolean): ZoneShare.MergeResult {
        val cfg = load()
        val result = if (replace) ZoneShare.replace(incoming) else ZoneShare.merge(cfg.mapZones, incoming)
        val primary = result.zones
            .firstOrNull { it.mode == ZoneMode.ALLOWED && it.shape == ZoneShape.POLYGON && it.points.size >= 3 }
            ?.points.orEmpty()
        val importedStreets = incoming.flatMap { it.streetNames }
        val streets = if (replace) {
            (importedStreets + cfg.manualAllowedStreets).distinctBy { it.lowercase() }
        } else {
            (cfg.allowedKeywords + importedStreets).distinctBy { it.lowercase() }
        }
        save(cfg.copy(mapZones = result.zones, polygonPoints = primary, allowedKeywords = streets))
        return result
    }

    fun serializeMapZones(zones: List<MapZone>): JSONArray {
        val arr = JSONArray()
        zones.forEach { z ->
            val ptsArr = JSONArray()
            z.points.forEach { (lat, lng) ->
                ptsArr.put(JSONArray().put(lat).put(lng))
            }
            val streetsArr = JSONArray()
            z.streetNames.forEach { streetsArr.put(it) }
            arr.put(
                JSONObject()
                    .put("id", z.id)
                    .put("name", z.name)
                    .put("mode", z.mode.name)
                    .put("shape", z.shape.name)
                    .put("points", ptsArr)
                    .put("centerLat", z.centerLat)
                    .put("centerLng", z.centerLng)
                    .put("radiusMeters", z.radiusMeters)
                    .put("streetNames", streetsArr)
                    .put("cardColorHex", z.cardColorHex)
            )
        }
        return arr
    }

    /**
     * Zonas a partir do JSON. Uma zona estragada e pulada (as outras continuam valendo).
     * [backupName]: as zonas SALVAS passam um nome, para o texto ilegivel virar copia antes de ser
     * sobrescrito; arquivos recebidos e a tela do mapa nao precisam.
     */
    fun parseMapZones(rawJson: String, backupName: String? = null): List<MapZone> =
        readJsonList(rawJson, "Zonas", backupName) { obj, i ->
                val mode = when (obj.optString("mode")) {
                    "BLOCKED" -> ZoneMode.BLOCKED
                    else -> ZoneMode.ALLOWED
                }
                val shape = when (obj.optString("shape")) {
                    "CIRCLE" -> ZoneShape.CIRCLE
                    else -> ZoneShape.POLYGON
                }

                val pts = mutableListOf<Pair<Double, Double>>()
                val ptsArr = obj.optJSONArray("points")
                if (ptsArr != null) {
                    for (j in 0 until ptsArr.length()) {
                        val pt = ptsArr.optJSONArray(j) ?: continue
                        pts.add(pt.optDouble(0) to pt.optDouble(1))
                    }
                }

                val streets = mutableListOf<String>()
                val streetsArr = obj.optJSONArray("streetNames")
                if (streetsArr != null) {
                    for (j in 0 until streetsArr.length()) {
                        val s = streetsArr.optString(j).trim()
                        if (s.isNotEmpty()) streets.add(s)
                    }
                }

                MapZone(
                    id = obj.optLong("id", System.currentTimeMillis() + i),
                    name = obj.optString("name", "Zona ${i + 1}"),
                    mode = mode,
                    shape = shape,
                    points = pts,
                    centerLat = obj.optDouble("centerLat", 0.0),
                    centerLng = obj.optDouble("centerLng", 0.0),
                    radiusMeters = obj.optDouble("radiusMeters", 1000.0),
                    streetNames = streets,
                    cardColorHex = obj.optString("cardColorHex", "")
                )
        }

    /**
     * Le uma lista salva em JSON item por item: um item estragado e pulado (e registrado) em vez de
     * zerar a lista inteira. Texto todo ilegivel: guarda uma copia em arquivo, para a proxima gravacao
     * nao apagar de vez o que havia. [backupName] null = dado que o app refaz sozinho.
     */
    private inline fun <T : Any> readJsonList(
        raw: String?,
        what: String,
        backupName: String?,
        item: (JSONObject, Int) -> T?
    ): List<T> {
        val r = JsonLists.parse(raw, item)
        r.unreadable?.let { reportUnreadable(what, backupName, raw.orEmpty(), it) }
        if (r.badItems > 0) {
            AppLog.throttled("dados:$what", "⚠ $what: ${r.badItems} item(ns) ilegível(is) ignorado(s), ${r.items.size} ok", appContext, everyMs = 10 * 60_000L)
        }
        return r.items
    }

    private fun reportUnreadable(what: String, backupName: String?, raw: String, e: Exception) {
        val saved = backupName != null && backupUnreadable(backupName, raw)
        val note = if (saved) ", cópia guardada em $UNREADABLE_DIR" else ""
        AppLog.failure("dados:$what", "$what ilegível (${raw.length} letras$note)", e, appContext, everyMs = 10 * 60_000L)
    }

    /** Copia do texto ilegivel em files/dados_ilegiveis/<nome>.json. Fica a maior (a que tem mais dados). */
    private fun backupUnreadable(name: String, raw: String): Boolean = try {
        val dir = File(appContext.filesDir, UNREADABLE_DIR).apply { mkdirs() }
        val f = File(dir, "$name.json")
        if (!f.exists() || f.length() < raw.length) f.writeText(raw)
        true
    } catch (_: Exception) {
        false
    }

    fun isWhatsNewSeen(currentVersion: Int): Boolean {
        return prefs.getInt(KEY_WHATS_NEW_VERSION, 0) >= currentVersion
    }

    fun whatsNewSeenVersion(): Int = prefs.getInt(KEY_WHATS_NEW_VERSION, 0)

    fun markWhatsNewSeen(currentVersion: Int) {
        prefs.edit { putInt(KEY_WHATS_NEW_VERSION, currentVersion) }
    }

    // --- Ramificacao Moto/Carro, Propostas (Modos) e Presets de Zona (V4) ---

    fun loadVehicleProfile(): VehicleProfile =
        VehicleProfile.fromKey(prefs.getString(KEY_VEHICLE_PROFILE, VehicleProfile.MOTO.key))

    fun saveVehicleProfile(profile: VehicleProfile) {
        switchVehicleProfile(profile)
    }

    fun isVehiclePicked(): Boolean = prefs.getBoolean(KEY_VEHICLE_PICKED, false)

    fun markVehiclePicked() {
        prefs.edit { putBoolean(KEY_VEHICLE_PICKED, true) }
    }

    data class VehicleFuelConfig(
        val fuelType: String,
        val fuelPricePerUnit: Double,
        val kmPerUnit: Double
    )

    private fun fuelTypeKeyFor(profile: VehicleProfile): String =
        if (profile == VehicleProfile.CARRO) KEY_CARRO_FUEL_TYPE else KEY_MOTO_FUEL_TYPE

    private fun fuelPriceKeyFor(profile: VehicleProfile): String =
        if (profile == VehicleProfile.CARRO) KEY_CARRO_FUEL_PRICE else KEY_MOTO_FUEL_PRICE

    private fun kmPerUnitKeyFor(profile: VehicleProfile): String =
        if (profile == VehicleProfile.CARRO) KEY_CARRO_KM_PER_L else KEY_MOTO_KM_PER_L

    /**
     * Carrega combustivel e consumo do veiculo com migracao preguicosa nao-destrutiva:
     * - Se as chaves v4_<veiculo>_* existirem, usa-as.
     * - Se ausentes e [profile] for o veiculo ativo atual, cai nas chaves legadas (sem sobrescreve-las).
     * - Caso contrario, usa os padroes seguros do veiculo (Gasolina, R$ 6,29, defaultKmPerL).
     */
    fun loadVehicleFuel(profile: VehicleProfile): VehicleFuelConfig {
        val activeProfile = loadVehicleProfile()
        val isActive = profile == activeProfile
        val typeKey = fuelTypeKeyFor(profile)
        val priceKey = fuelPriceKeyFor(profile)
        val kmKey = kmPerUnitKeyFor(profile)

        val fuelType = when {
            prefs.contains(typeKey) -> prefs.getString(typeKey, FilterConfig.FUEL_GASOLINA) ?: FilterConfig.FUEL_GASOLINA
            isActive && prefs.contains(KEY_FUEL_TYPE) -> prefs.getString(KEY_FUEL_TYPE, FilterConfig.FUEL_GASOLINA) ?: FilterConfig.FUEL_GASOLINA
            else -> FilterConfig.FUEL_GASOLINA
        }
        val fuelPrice = when {
            prefs.contains(priceKey) -> getDouble(priceKey, profile.defaultFuelPrice)
            isActive && prefs.contains(KEY_FUEL_PRICE) -> getDouble(KEY_FUEL_PRICE, profile.defaultFuelPrice)
            else -> profile.defaultFuelPrice
        }
        val kmPerUnit = when {
            prefs.contains(kmKey) -> getDouble(kmKey, profile.defaultKmPerL)
            isActive && prefs.contains(KEY_KM_PER_UNIT) -> getDouble(KEY_KM_PER_UNIT, profile.defaultKmPerL)
            else -> profile.defaultKmPerL
        }
        return VehicleFuelConfig(
            fuelType = fuelType,
            fuelPricePerUnit = fuelPrice,
            kmPerUnit = kmPerUnit
        )
    }

    fun loadVehicleFuelType(profile: VehicleProfile): String = loadVehicleFuel(profile).fuelType

    fun loadVehicleFuelPrice(profile: VehicleProfile): Double = loadVehicleFuel(profile).fuelPricePerUnit

    fun loadVehicleKmPerUnit(profile: VehicleProfile): Double = loadVehicleFuel(profile).kmPerUnit

    /**
     * Salva combustivel e consumo do veiculo. Quando [profile] e o veiculo ativo, tambem sincroniza
     * as chaves legadas (KEY_FUEL_TYPE / KEY_FUEL_PRICE / KEY_KM_PER_UNIT) para 100% de compatibilidade.
     */
    fun saveVehicleFuel(profile: VehicleProfile, fuel: VehicleFuelConfig) {
        saveVehicleFuel(profile, fuel.fuelType, fuel.fuelPricePerUnit, fuel.kmPerUnit)
    }

    fun saveVehicleFuel(profile: VehicleProfile, fuelType: String, fuelPricePerUnit: Double, kmPerUnit: Double) {
        val isActive = profile == loadVehicleProfile()
        prefs.edit {
            putString(fuelTypeKeyFor(profile), fuelType)
            putLong(fuelPriceKeyFor(profile), java.lang.Double.doubleToRawLongBits(fuelPricePerUnit))
            putLong(kmPerUnitKeyFor(profile), java.lang.Double.doubleToRawLongBits(kmPerUnit))
            if (isActive) {
                putString(KEY_FUEL_TYPE, fuelType)
                putLong(KEY_FUEL_PRICE, java.lang.Double.doubleToRawLongBits(fuelPricePerUnit))
                putLong(KEY_KM_PER_UNIT, java.lang.Double.doubleToRawLongBits(kmPerUnit))
            }
        }
        if (isActive) invalidateCache()
    }

    fun saveVehicleFuelType(profile: VehicleProfile, fuelType: String) {
        val isActive = profile == loadVehicleProfile()
        prefs.edit {
            putString(fuelTypeKeyFor(profile), fuelType)
            if (isActive) putString(KEY_FUEL_TYPE, fuelType)
        }
        if (isActive) invalidateCache()
    }

    fun saveVehicleFuelPrice(profile: VehicleProfile, fuelPricePerUnit: Double) {
        val isActive = profile == loadVehicleProfile()
        prefs.edit {
            putLong(fuelPriceKeyFor(profile), java.lang.Double.doubleToRawLongBits(fuelPricePerUnit))
            if (isActive) putLong(KEY_FUEL_PRICE, java.lang.Double.doubleToRawLongBits(fuelPricePerUnit))
        }
        if (isActive) invalidateCache()
    }

    fun saveVehicleKmPerUnit(profile: VehicleProfile, kmPerUnit: Double) {
        val isActive = profile == loadVehicleProfile()
        prefs.edit {
            putLong(kmPerUnitKeyFor(profile), java.lang.Double.doubleToRawLongBits(kmPerUnit))
            if (isActive) putLong(KEY_KM_PER_UNIT, java.lang.Double.doubleToRawLongBits(kmPerUnit))
        }
        if (isActive) invalidateCache()
    }

    /**
     * Troca o perfil de veiculo preservando o combustivel atual em `v4_<atual>_*`, carregando o combustivel
     * do [target] ANTES de trocar o perfil ativo (evita vazar chaves legadas do veiculo anterior) e sincronizando
     * as chaves legadas com o novo veiculo ativo.
     */
    fun observeVehicleChange(listener: () -> Unit): AutoCloseable {
        val callback = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_VEHICLE_REVISION) listener()
        }
        prefs.registerOnSharedPreferenceChangeListener(callback)
        return AutoCloseable { prefs.unregisterOnSharedPreferenceChangeListener(callback) }
    }

    fun switchVehicleProfile(target: VehicleProfile): VehicleFuelConfig = synchronized(vehicleLock) {
        val current = loadVehicleProfile()
        val currentFuel = loadVehicleFuel(current)
        if (current == target) {
            saveVehicleFuel(current, currentFuel)
            return currentFuel
        }
        val previous = load()
        val targetFuel = loadVehicleFuel(target)
        // Uma proposta só inicializa um veículo ainda não configurado. Ao voltar, preserva os ajustes finos.
        val firstSettings = if (!prefs.contains(scoped(target, KEY_MOD_99))) {
            val id = loadActiveModePresetId(target)
            loadModePresets(target).first { it.id == id }.applyTo(readConfig(target))
        } else null
        invalidateCache()
        prefs.edit {
            putVehicleSettings(previous)
            if (firstSettings != null) putVehicleSettings(firstSettings)
            putLong(KEY_VEHICLE_REVISION, previous.vehicleRevision + 1L)
            putString(fuelTypeKeyFor(current), currentFuel.fuelType)
            putLong(fuelPriceKeyFor(current), java.lang.Double.doubleToRawLongBits(currentFuel.fuelPricePerUnit))
            putLong(kmPerUnitKeyFor(current), java.lang.Double.doubleToRawLongBits(currentFuel.kmPerUnit))
            putString(KEY_VEHICLE_PROFILE, target.key)
            putString(fuelTypeKeyFor(target), targetFuel.fuelType)
            putLong(fuelPriceKeyFor(target), java.lang.Double.doubleToRawLongBits(targetFuel.fuelPricePerUnit))
            putLong(kmPerUnitKeyFor(target), java.lang.Double.doubleToRawLongBits(targetFuel.kmPerUnit))
            putString(KEY_FUEL_TYPE, targetFuel.fuelType)
            putLong(KEY_FUEL_PRICE, java.lang.Double.doubleToRawLongBits(targetFuel.fuelPricePerUnit))
            putLong(KEY_KM_PER_UNIT, java.lang.Double.doubleToRawLongBits(targetFuel.kmPerUnit))
        }
        invalidateCache()
        return targetFuel
    }

    fun loadModePresets(profile: VehicleProfile): List<ModePreset> {
        val key = if (profile == VehicleProfile.CARRO) KEY_MODE_PRESETS_CARRO else KEY_MODE_PRESETS_MOTO
        val raw = prefs.getString(key, null)
        if (!raw.isNullOrBlank()) {
            val defaultTrafficTime = profile == VehicleProfile.CARRO
            var needsSplitPersist = false
            val parsed = readJsonList(raw, "Propostas (${profile.label})", backupName = null) { o, _ ->
                if (!o.has("trafficTimeCheckEnabled") || !o.has("trafficRouteAction") || !o.has("trafficTimeAction")) {
                    needsSplitPersist = true
                }
                ModePreset.fromJson(o, defaultTrafficTime = defaultTrafficTime)
            }
            if (parsed.isNotEmpty()) {
                val (migrated, changed) = sanitizeModePresetNames(parsed)
                if (changed || needsSplitPersist) saveModePresets(profile, migrated)
                return migrated
            }
        }
        val defaults = PresetDefaults.defaultModePresets(profile)
        val shouldPreserveOldCfg = profile == loadVehicleProfile() && prefs.getBoolean(KEY_PRE_V4_UPGRADE, false)
        val initialized = if (shouldPreserveOldCfg) {
            val existingCfg = load()
            defaults.map { preset ->
                if (preset.id == "equilibrado") preset.syncFrom(existingCfg) else preset
            }
        } else {
            defaults
        }
        saveModePresets(profile, initialized)
        return initialized
    }

    fun saveModePresets(profile: VehicleProfile, presets: List<ModePreset>) {
        val key = if (profile == VehicleProfile.CARRO) KEY_MODE_PRESETS_CARRO else KEY_MODE_PRESETS_MOTO
        val arr = JSONArray()
        presets.forEach { arr.put(it.toJson()) }
        prefs.edit { putString(key, arr.toString()) }
    }

    fun loadActiveModePresetId(profile: VehicleProfile): String {
        val key = if (profile == VehicleProfile.CARRO) KEY_ACTIVE_PRESET_CARRO else KEY_ACTIVE_PRESET_MOTO
        val presets = loadModePresets(profile)
        val defaultId = if (profile == VehicleProfile.CARRO) "equilibrado" else "giro_rapido"
        val saved = prefs.getString(key, defaultId) ?: defaultId
        return if (presets.any { it.id == saved }) saved else presets.first().id
    }

    fun saveActiveModePresetId(profile: VehicleProfile, id: String) {
        val key = if (profile == VehicleProfile.CARRO) KEY_ACTIVE_PRESET_CARRO else KEY_ACTIVE_PRESET_MOTO
        prefs.edit { putString(key, id) }
    }

    fun loadZonePresets(): List<ZonePreset> {
        val raw = prefs.getString(KEY_ZONE_PRESETS, null)
        if (!raw.isNullOrBlank()) {
            val parsed = readJsonList(raw, "Presets de zona", backupName = null) { o, _ ->
                ZonePreset.fromJson(o) { zJson -> parseMapZones(zJson, backupName = null) }
            }
            if (parsed.isNotEmpty()) return parsed
        }
        val cfg = load()
        val initial = PresetDefaults.buildInitialZonePresets(cfg)
        saveZonePresets(initial)
        if (!cfg.zonesEnabled) {
            saveActiveZonePresetId("cidade_livre")
        } else {
            saveActiveZonePresetId("minha_area")
        }
        return initial
    }

    fun saveZonePresets(presets: List<ZonePreset>) {
        val arr = JSONArray()
        presets.forEach { arr.put(it.toJson(::serializeMapZones)) }
        prefs.edit { putString(KEY_ZONE_PRESETS, arr.toString()) }
    }

    fun loadActiveZonePresetId(): String {
        val presets = loadZonePresets()
        val saved = prefs.getString(KEY_ACTIVE_ZONE_PRESET, "minha_area") ?: "minha_area"
        return if (presets.any { it.id == saved }) saved else presets.first().id
    }

    fun saveActiveZonePresetId(id: String) {
        prefs.edit { putString(KEY_ACTIVE_ZONE_PRESET, id) }
    }

    fun isGoHomeActive(): Boolean = prefs.getBoolean(KEY_GO_HOME_ACTIVE, false)

    fun setGoHomeActive(active: Boolean) {
        prefs.edit { putBoolean(KEY_GO_HOME_ACTIVE, active) }
    }

    fun loadPreviousZonePresetId(): String =
        prefs.getString(KEY_PREV_ZONE_PRESET, "minha_area") ?: "minha_area"

    fun savePreviousZonePresetId(id: String) {
        prefs.edit { putString(KEY_PREV_ZONE_PRESET, id) }
    }

    fun loadHomeZoneId(): Long = prefs.getLong(KEY_HOME_ZONE_ID, -1L)

    fun saveHomeZoneId(zoneId: Long) {
        prefs.edit { putLong(KEY_HOME_ZONE_ID, zoneId) }
    }

    companion object {
        /**
         * Migra nomes legados de propostas padrão (sem alterar metas personalizadas pelo motorista).
         */
        internal fun sanitizeModePresetNames(presets: List<ModePreset>): Pair<List<ModePreset>, Boolean> {
            var changed = false
            val updated = presets.map { p ->
                when {
                    !p.custom && (p.id == "so_file" || p.name.equals("Só Filé", ignoreCase = true)) &&
                        p.name != "Seletivo" -> {
                        changed = true
                        p.copy(name = "Seletivo")
                    }
                    !p.custom && (p.id == "giro_rapido" || p.name.equals("Giro Rápido", ignoreCase = true)) &&
                        p.name != "Fluxo Rápido" -> {
                        changed = true
                        p.copy(name = "Fluxo Rápido")
                    }
                    else -> p
                }
            }
            return updated to changed
        }

        private const val PREFS_NAME = "uber_area_filter_prefs"
        /** Pasta (dentro de files/) com copias de listas salvas que ficaram ilegiveis. */
        const val UNREADABLE_DIR = "dados_ilegiveis"
        private const val LOG_FILE_NAME = "filtro_inteligente_logs.txt"
        private const val LOG_PREV_FILE_NAME = "filtro_inteligente_logs.1.txt"
        private const val LOG_ROTATE_BYTES = 2_000_000L
        /**
         * Arquivos antigos guardados (2 MB cada). Na Play guarda menos: o registro tem enderecos de
         * passageiros, e o motorista comum nao precisa de semanas de historico para relatar um problema.
         */
        private val LOG_ARCHIVES = if (BuildConfig.IS_PLAY) 3 else 10
        /** Maior numero de arquivo que ja existiu (a limpeza apaga ate aqui, mesmo com LOG_ARCHIVES menor). */
        private const val LOG_ARCHIVES_MAX = 10

        /** "filtro_inteligente_logs.1.txt" (mais recente) ... ".10.txt" (mais antigo). */
        private fun archiveLogName(i: Int) = "filtro_inteligente_logs.$i.txt"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ACTIONS_PAUSED = "actions_paused"
        private const val KEY_MOD_99 = "mod_99_enabled"
        private const val KEY_MOD_UBER = "mod_uber_enabled"
        private const val KEY_DUAL_CONFLICT_GUARD = "dual_conflict_guard_enabled"
        private const val KEY_DUAL_CONFLICT_POLICY = "dual_conflict_policy"
        private const val KEY_REJECT_UBER_STOPS = "reject_uber_multi_stops"
        private const val KEY_AUTO_REJECT = "auto_reject"
        private const val KEY_AUTO_ACCEPT = "auto_accept_inside"
        private const val KEY_AUTO_ACCEPT_DELAY_SEC = "auto_accept_delay_seconds"
        private const val KEY_AUTO_REJECT_DELAY_SEC = "auto_reject_delay_seconds"
        private const val KEY_AUTO_CONTINUE = "auto_click_continue"
        private const val KEY_HUMAN_DELAY = "human_delay"
        private const val KEY_FLOATING_BTN = "floating_btn_enabled"
        private const val KEY_FLOATING_BTN_SIZE = "floating_btn_size"
        private const val KEY_FLOATING_BTN_ALWAYS = "floating_btn_always_on_top"
        private const val KEY_OFF_BUTTON_MIN = "off_button_minutes"
        private const val KEY_BATTERY_SAVER = "battery_saver_in_ride"
        private const val KEY_FAV_ALERTS = "favorite_alerts_enabled"
        private const val KEY_ZONES_ENABLED = "zones_enabled"
        private const val KEY_REQUIRE_BOTH = "require_both_pickup_dropoff"
        private const val KEY_ALLOW_INTER_ZONE = "allow_inter_zone_rides"
        private const val KEY_YELLOW_CARD_OUTSIDE = "yellow_card_outside_area"
        private const val KEY_INTO_AREA = "accept_rides_into_area"
        private const val KEY_DEFAULTS_V2_APPLIED = "defaults_v2_applied"
        private const val KEY_AV_BRASIL_ODD = "av_brasil_odd_side_only"
        private const val KEY_REJECT_RISK_BADGE = "reject_99_risk_badge"
        private const val KEY_REJECT_UNCERTAIN = "reject_uncertain_location"
        private const val KEY_TRUSTED_STREETS = "trusted_streets"
        private const val KEY_STREET_INDEX = "zone_street_index_json"
        private const val KEY_POLYGON = "polygon_points"
        private const val KEY_MAP_ZONES = "map_zones_json"
        private const val KEY_ALLOWED = "allowed_keywords"
        private const val KEY_MANUAL_ALLOWED = "manual_allowed_streets"
        private const val KEY_BLOCKED = "blocked_keywords"
        private const val KEY_FILTER_RATING = "filter_rating_enabled"
        private const val KEY_MIN_RATING = "min_rating"
        private const val KEY_REJECT_NEW_PASSENGER = "reject_new_passenger"
        private const val KEY_FILTER_PICKUP_DIST = "filter_pickup_dist_enabled"
        private const val KEY_MAX_PICKUP_DIST = "max_pickup_dist"
        private const val KEY_FILTER_TOTAL_DIST = "filter_total_dist_enabled"
        private const val KEY_MAX_TOTAL_DIST = "max_total_dist"
        private const val KEY_FILTER_MIN_PRICE = "filter_min_price_enabled"
        private const val KEY_MIN_RIDE_PRICE = "min_ride_price"
        private const val KEY_FILTER_HOURLY = "filter_hourly_enabled"
        private const val KEY_MIN_HOURLY = "min_hourly_rate"
        private const val KEY_FILTER_PRICE_PER_KM = "filter_price_per_km_enabled"
        private const val KEY_MIN_PRICE_PER_KM = "min_price_per_km"
        private const val KEY_ZONE_CARD_COLORS = "zone_card_colors_enabled"
        private const val KEY_UBER_CUSTOM_HOURLY = "uber_custom_hourly_enabled"
        private const val KEY_UBER_MIN_HOURLY = "uber_min_hourly_rate"
        private const val KEY_NEGOCIA_HOURLY = "negocia_hourly_enabled"
        private const val KEY_NEGOCIA_MIN_HOURLY = "negocia_min_hourly_rate"
        private const val KEY_TRAFFIC_CHECK = "traffic_check_enabled"
        private const val KEY_TRAFFIC_TIME_CHECK = "traffic_time_check_enabled"
        private const val KEY_TRAFFIC_ROUTE_ACTION = "traffic_route_action"
        private const val KEY_TRAFFIC_ROUTE_MARGIN_METERS = "traffic_route_margin_meters"
        private const val KEY_TRAFFIC_TIME_ACTION = "traffic_time_action"
        private const val KEY_TRAFFIC_TIME_MARGIN_MINUTES = "traffic_time_margin_minutes"
        private const val KEY_MIG_THREE_POINT_ROUTE = "mig_v342_three_point_route"
        private const val KEY_MIG_SPLIT_ROUTE_TRAFFIC = "mig_v350_split_route_traffic"
        private const val KEY_TRAFFIC_API_KEY = "traffic_api_key"
        private const val KEY_TRAFFIC_MIN_KM = "traffic_min_total_km"
        private const val KEY_TRAFFIC_VEHICLE = "traffic_vehicle"
        private const val KEY_USE_NET_HOURLY = "use_net_hourly_rate"
        private const val KEY_DARK_THEME = "dark_theme_enabled"
        private const val KEY_BANNER_SCALE = "banner_scale"
        private const val KEY_COLOR_INSIDE = "color_inside_hex"
        private const val KEY_COLOR_OUTSIDE = "color_outside_hex"
        private const val KEY_COLOR_INTER_ZONE = "color_inter_zone_hex"
        private const val KEY_COLOR_YELLOW_RETURN = "color_yellow_return_hex"
        private const val KEY_FUEL_ENABLED = "fuel_cost_enabled"
        private const val KEY_FUEL_TYPE = "fuel_type"
        private const val KEY_FUEL_PRICE = "fuel_price_per_unit"
        private const val KEY_KM_PER_UNIT = "km_per_unit"
        private const val KEY_AUTO_ACCEPT_INTER_ZONE = "auto_accept_inter_zone"
        private const val KEY_AUTO_ACCEPT_INTER_ZONE_IDS = "auto_accept_inter_zone_ids"
        private const val KEY_SHOW_RIDE_BANNER = "show_ride_info_banner"
        private const val KEY_BANNER_DURATION_SEC = "banner_auto_hide_seconds"
        private const val KEY_REJECT_HINTS = "reject_hints"
        private const val KEY_DEBUG = "debug_mode"
        private const val KEY_XRAY_DIAGNOSTIC = "xray_diagnostic_enabled"
        private const val KEY_SAVE_RIDE_SCREENSHOTS = "save_ride_screenshots_enabled"
        private const val KEY_VOICE_COMMANDS = "voice_commands_enabled"
        private const val KEY_VOICE_PAUSE_IN_RIDE = "voice_pause_in_ride"
        private const val KEY_VOICE_SPEAK_SUMMARY = "voice_speak_summary_enabled"
        private const val KEY_WHATS_NEW_VERSION = "whats_new_last_seen_version"
        private const val KEY_PRE_V4_UPGRADE = "pre_v4_upgrade_preserved"
        private val vehicleLock = Any()
        private const val KEY_VEHICLE_REVISION = "v6_vehicle_revision"
        private const val KEY_VEHICLE_PROFILE = "v4_vehicle_profile"
        private const val KEY_VEHICLE_PICKED = "v4_vehicle_picked"
        private const val KEY_MOTO_KM_PER_L = "v4_moto_km_per_l"
        private const val KEY_CARRO_KM_PER_L = "v4_carro_km_per_l"
        private const val KEY_MOTO_FUEL_TYPE = "v4_moto_fuel_type"
        private const val KEY_MOTO_FUEL_PRICE = "v4_moto_fuel_price"
        private const val KEY_CARRO_FUEL_TYPE = "v4_carro_fuel_type"
        private const val KEY_CARRO_FUEL_PRICE = "v4_carro_fuel_price"
        private const val KEY_SHOW_PROFIT_MARGIN_PCT = "v4_show_profit_margin_pct"
        private const val KEY_SHOW_RATE_PER_MIN = "v4_show_rate_per_min"
        private const val KEY_CARD_METRIC_ORDER = "v4_card_metric_order"
        private const val KEY_OFFER_SOUNDS_ENABLED = "v4_offer_sounds_enabled"
        private const val KEY_STANDALONE_TTS_SUMMARY = "v4_standalone_tts_summary"
        private const val KEY_SAVE_SCREENSHOT_FILTER = "v4_save_screenshot_filter"
        private const val KEY_ADAPTIVE_DRIVER_OCR = "v5_adaptive_driver_ocr_opt_in"
        private const val KEY_COLOR_BLIND_MODE = "v4_color_blind_mode"
        private const val KEY_MODE_PRESETS_MOTO = "v4_mode_presets_moto_json"
        private const val KEY_MODE_PRESETS_CARRO = "v4_mode_presets_carro_json"
        private const val KEY_ACTIVE_PRESET_MOTO = "v4_active_preset_moto"
        private const val KEY_ACTIVE_PRESET_CARRO = "v4_active_preset_carro"
        private const val KEY_ZONE_PRESETS = "v4_zone_presets_json"
        private const val KEY_ACTIVE_ZONE_PRESET = "v4_active_zone_preset"
        private const val KEY_PREV_ZONE_PRESET = "v4_prev_zone_preset"
        private const val KEY_HOME_ZONE_ID = "v4_home_zone_id"
        private const val KEY_GO_HOME_ACTIVE = "v4_go_home_active"
        private const val KEY_BLOCKED_PLACES = "blocked_places_json"
        private const val KEY_LEARNED_PLACES = "learned_places_json"
        private const val MAX_LEARNED_PLACES = 500
        private const val KEY_BLOCKED_CHECKED = "blocked_terms_checked"
        private const val KEY_CHAIN_APPS = "chain_across_apps"
        private const val KEY_CHAIN_MAX_WAIT = "chain_max_wait_min"
        private const val KEY_CHAIN_RULE_V2 = "chain_rule_v2_total_wait"
        private const val KEY_HISTORY = "ride_history_json"
        private const val KEY_FAVORITES = "favorite_rides_json"
        private const val KEY_LAST_CANDIDATE = "last_candidate_ride_json"
        // Historico de corridas (cada uma com a sua foto): 20 a 500, padrao 500 (opcao de desenvolvedor)
        const val MAX_HISTORY_ITEMS = 500
        const val MIN_HISTORY_ITEMS = 20
        private const val KEY_MAX_HISTORY = "max_ride_history"
        private const val RIDE_SHOTS_DIR = "ride_shots"

        private fun getRideShotsDir(context: Context): File {
            val appCtx = context.applicationContext
            // Sideload: pasta privada externa do app (invisivel p/ Galeria via .nomedia e p/ 99/Uber via Scoped Storage,
            // mas puxavel pelo cabo USB / adb pull para alimentar o Simulador Ao Vivo com prints reais limpos!)
            // Play: armazenamento interno privado (UID sandbox).
            return if (!BuildConfig.IS_PLAY) {
                File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, RIDE_SHOTS_DIR)
            } else {
                File(appCtx.filesDir, RIDE_SHOTS_DIR)
            }
        }

        private fun allRideShotDirs(context: Context): List<File> {
            val appCtx = context.applicationContext
            return listOfNotNull(
                File(appCtx.filesDir, RIDE_SHOTS_DIR),
                appCtx.getExternalFilesDir(null)?.let { File(it, RIDE_SHOTS_DIR) }
            ).distinctBy { it.absolutePath }
        }

        fun buildRideScreenshotPath(context: Context, rideId: Long): String {
            val dir = getRideShotsDir(context)
            return File(dir, "ride_$rideId.jpg").absolutePath
        }

        fun buildPopupScreenshotPath(context: Context, ts: Long): String {
            val dir = getRideShotsDir(context)
            return File(dir, "popup_$ts.jpg").absolutePath
        }

        fun saveRideScreenshotBytesToPath(path: String, jpegBytes: ByteArray): Boolean {
            return try {
                val target = File(path)
                val parent = target.parentFile
                parent?.mkdirs()
                if (parent != null) {
                    val nomedia = File(parent, ".nomedia")
                    if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
                }
                target.writeBytes(jpegBytes)
                true
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Grava 1 linha JSONL com telemetria limpa da corrida (arquivo do print sem card, GPS, decisao, transito)
         * para reproduzir o turno real direto no Simulador Ao Vivo sem recriar telas.
         */
        fun appendSimCaptureRecord(context: Context, jsonLine: String) {
            if (BuildConfig.IS_PLAY) return
            val appCtx = context.applicationContext
            logIoExecutor.execute {
                try {
                    val dir = getRideShotsDir(appCtx)
                    dir.mkdirs()
                    val nomedia = File(dir, ".nomedia")
                    if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
                    val file = File(dir, "captures.jsonl")
                    if (file.exists() && file.length() > 3_000_000L) {
                        val prev = File(dir, "captures.1.jsonl")
                        if (prev.exists()) prev.delete()
                        file.renameTo(prev)
                    }
                    file.appendText(jsonLine + "\n")
                } catch (_: Exception) {}
            }
        }

        fun getRideScreenshotsStats(context: Context): Pair<Int, Long> {
            return try {
                val files = allRideShotDirs(context)
                    .flatMap { dir -> dir.listFiles()?.filter { it.isFile && it.name.endsWith(".jpg") }.orEmpty() }
                files.size to files.sumOf { it.length() }
            } catch (_: Exception) {
                0 to 0L
            }
        }

        fun clearRideScreenshotsOnDisk(context: Context): Int {
            return try {
                var count = 0
                allRideShotDirs(context).forEach { dir ->
                    dir.listFiles()?.filter { it.isFile && it.name != ".nomedia" }.orEmpty().forEach { file ->
                        if (file.delete()) count++
                    }
                }
                count
            } catch (_: Exception) {
                0
            }
        }

        @Volatile
        private var cachedConfig: FilterConfig? = null

        fun invalidateCache() {
            cachedConfig = null
        }

        private val logFileLock = Any()
        private val logIoExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "LogDiskIO").apply { isDaemon = true }
        }

        @Volatile
        private var cachedLogFile: File? = null

        private val _debugLogs = MutableStateFlow<List<String>>(emptyList())
        val debugLogs: StateFlow<List<String>> = _debugLogs.asStateFlow()

        private val _historyFlow = MutableStateFlow<List<RideHistoryItem>>(emptyList())
        val historyFlow: StateFlow<List<RideHistoryItem>> = _historyFlow.asStateFlow()

        private fun resolveLogFile(context: Context): File {
            cachedLogFile?.let { return it }
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val file = File(dir, LOG_FILE_NAME)
            cachedLogFile = file
            return file
        }

        fun ensureDiskLogsLoaded(context: Context) {
            val appCtx = context.applicationContext
            if (_debugLogs.value.isNotEmpty()) return
            logIoExecutor.execute {
                synchronized(logFileLock) {
                    try {
                        val file = resolveLogFile(appCtx)
                        if (file.exists() && _debugLogs.value.isEmpty()) {
                            val lines = file.readLines()
                            _debugLogs.value = lines.takeLast(120)
                        }
                    } catch (_: Exception) {}
                }
            }
        }

        @Volatile
        private var lastLoggedDay: String = ""

        fun appendLog(rawLine: String, context: Context? = null) {
            // Versao da Play: ponto exato de GPS/mapa vira ~100 m antes de ir para a memoria e o arquivo
            val line = if (BuildConfig.IS_PLAY) LogPrivacy.scrub(rawLine) else rawLine
            synchronized(_debugLogs) {
                val updated = (_debugLogs.value + line).takeLast(120)
                _debugLogs.value = updated
            }
            val appCtx = context?.applicationContext
            logIoExecutor.execute {
                writeLogLineToDisk(line, appCtx)
            }
        }

        /** Gravacao sincrona imediata no disco (usada em travamentos fatais antes do processo encerrar). */
        fun appendLogSync(rawLine: String, context: Context? = null) {
            val line = if (BuildConfig.IS_PLAY) LogPrivacy.scrub(rawLine) else rawLine
            synchronized(_debugLogs) {
                val updated = (_debugLogs.value + line).takeLast(120)
                _debugLogs.value = updated
            }
            writeLogLineToDisk(line, context?.applicationContext)
        }

        private fun writeLogLineToDisk(line: String, appCtx: Context?) {
            synchronized(logFileLock) {
                try {
                    val file = if (appCtx != null) resolveLogFile(appCtx) else cachedLogFile
                    if (file != null) {
                        // Rotacao: ao passar de 2 MB o arquivo vira ".1", o ".1" vira ".2"... ate ".10"
                        if (file.exists() && file.length() > LOG_ROTATE_BYTES) {
                            val dir = file.parentFile
                            for (i in LOG_ARCHIVES..LOG_ARCHIVES_MAX) File(dir, archiveLogName(i)).delete()
                            for (i in LOG_ARCHIVES - 1 downTo 1) {
                                val f = File(dir, archiveLogName(i))
                                if (f.exists()) f.renameTo(File(dir, archiveLogName(i + 1)))
                            }
                            file.renameTo(File(dir, archiveLogName(1)))
                            lastLoggedDay = ""
                        }
                        val day = SimpleDateFormat("dd/MM/yyyy (EEE)", PT_BR).format(Date())
                        if (day != lastLoggedDay) {
                            lastLoggedDay = day
                            file.appendText("===== $day =====\n")
                        }
                        file.appendText(line + "\n")
                    }
                } catch (_: Exception) {}
            }
        }

        fun clearLogs(context: Context? = null) {
            synchronized(_debugLogs) {
                _debugLogs.value = emptyList()
            }
            val appCtx = context?.applicationContext
            logIoExecutor.execute {
                synchronized(logFileLock) {
                    try {
                        val file = if (appCtx != null) resolveLogFile(appCtx) else cachedLogFile
                        if (file != null && file.exists()) {
                            file.writeText("")
                        }
                        if (file != null) (1..LOG_ARCHIVES_MAX).forEach { File(file.parentFile, archiveLogName(it)).delete() }
                        lastLoggedDay = ""
                    } catch (_: Exception) {}
                }
            }
        }

        fun getFullLogsText(context: Context): String {
            return synchronized(logFileLock) {
                try {
                    val file = resolveLogFile(context.applicationContext)
                    if (file.exists() && file.length() > 0L) {
                        val prev = File(file.parentFile, LOG_PREV_FILE_NAME)
                        val older = if (prev.exists()) prev.readText() + "\n----- (continua no arquivo atual) -----\n" else ""
                        older + file.readText()
                    } else {
                        _debugLogs.value.joinToString("\n")
                    }
                } catch (_: Exception) {
                    _debugLogs.value.joinToString("\n")
                }
            }
        }

        /**
         * Salva uma copia completa dos logs na pasta publica Downloads do celular e retorna o nome do arquivo salvo.
         */
        fun exportLogsToDownloads(context: Context): String? {
            return exportLogsToDownloadsWithUri(context)?.first
        }

        /**
         * Salva os logs em Downloads e retorna (caminho legivel, Uri compartilhavel ou null).
         */
        fun exportLogsToDownloadsWithUri(context: Context): Pair<String, android.net.Uri?>? {
            val header = "=== Ligeirinho 99/Uber • Logs exportados em " +
                SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date()) +
                " • Android ${Build.VERSION.RELEASE} • ${Build.MANUFACTURER} ${Build.MODEL} ===\n"
            val content = header + getFullLogsText(context).ifBlank { "Sem registros de log até o momento." }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "Filtro_Logs_$stamp.txt"

            return try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
                "Download/$fileName" to uri
            } catch (e: Exception) {
                appendLog("[REGISTROS] ⚠ Falha ao exportar para Downloads: ${e.javaClass.simpleName}", context)
                null
            }
        }
    }
}
