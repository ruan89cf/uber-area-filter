package com.ligeirinho.filtrocorridas.model

import com.ligeirinho.filtrocorridas.engine.BlockedPlace

/** Botao flutuante: ON -> PAUSA -> OFF -> (religa) ON */
enum class RunState { ON, PAUSED, OFF }

enum class DualConflictPolicy {
    BLOCK_AUTO_ACCEPT_ONLY,
    AUTO_REJECT_OTHER_APP
}

/**
 * Configuracao completa do filtro de zonas demarcadas (multiplos poligonos/circulos,
 * zonas permitidas e proibidas), corrida entre zonas (card roxo), regra da Av. Brasil (impar/par),
 * KM total maximo e favoritos.
 */
data class FilterConfig(
    // isEnabled=false -> OFF (Acessibilidade desligada: apps de banco param de reclamar)
    val isEnabled: Boolean = true,
    // PAUSA: le a tela e mostra o card, mas nunca aceita nem recusa sozinho
    val actionsPaused: Boolean = false,
    val nineNineModuleEnabled: Boolean = true,
    val uberModuleEnabled: Boolean = true,
    val dualConflictGuardEnabled: Boolean = true,
    val dualConflictPolicy: DualConflictPolicy = DualConflictPolicy.BLOCK_AUTO_ACCEPT_ONLY,
    /**
     * Encaixe 99 <-> Uber: durante uma corrida num app, a oferta do OUTRO app e medida a partir do
     * DESTINO da corrida atual (onde voce vai ficar livre) e passa pelos mesmos filtros.
     */
    val chainAcrossAppsEnabled: Boolean = true,
    /**
     * Limite do encaixe, em minutos: [o que falta da corrida atual] + [ida ate o proximo passageiro].
     * Ex.: 3 -> faltando 2 min, o proximo embarque pode ficar a ate 1 min do destino atual.
     * So vale com o passageiro da corrida atual a bordo (corrida iniciada).
     */
    val chainMaxWaitMin: Int = 3,
    val rejectUberMultiStopRides: Boolean = true,
    val autoRejectEnabled: Boolean = true,
    val autoAcceptInsideArea: Boolean = true,
    /** Segundos de espera antes de aceitar sozinho (0 = rapido padrao; 1..7 = contagem regressiva). */
    val autoAcceptDelaySeconds: Int = AUTO_ACTION_DELAY_MIN_SECONDS,
    /** Segundos de espera antes de recusar sozinho (0 = rapido padrao; 1..7 = contagem regressiva). */
    val autoRejectDelaySeconds: Int = AUTO_ACTION_DELAY_MIN_SECONDS,
    val autoClickContinueEnabled: Boolean = true,
    val humanDelayEnabled: Boolean = true,
    val floatingButtonEnabled: Boolean = false,
    /** Tamanho do botao flutuante: 0 = pequeno, 1 = medio, 2 = grande. */
    val floatingButtonSize: Int = 1,
    /** false = so aparece com a 99/Uber na tela | true = o tempo todo, por cima de qualquer app. */
    val floatingButtonAlwaysOnTop: Boolean = false,
    /** Minutos que o botao OFF fica na tela (contagem regressiva) depois de desligar. 0 = some na hora. */
    val offButtonMinutes: Int = 10,
    val batterySaverInRide: Boolean = false,
    val favoriteAlertsEnabled: Boolean = true,

    /**
     * false = o motorista vai para qualquer lugar: o app ignora TODAS as zonas (verdes e vermelhas) e decide so por
     * preco, distancia, nota, palavras/locais bloqueados e etiqueta de risco da 99. Sem busca de endereco.
     */
    val zonesEnabled: Boolean = true,
    val requireBothPickupAndDropoff: Boolean = true,
    val allowInterZoneRides: Boolean = true,
    val autoAcceptInterZone: Boolean = false,
    /** IDs das zonas permitidas que podem aceitar automaticamente quando a corrida e entre zonas. */
    val autoAcceptInterZoneIds: Set<Long> = emptySet(),
    val yellowCardOutsideAreaEnabled: Boolean = true,
    /** Embarque fora/incerto mas destino DENTRO da area (nao proibido): conta como bom (leva o motorista para a area). */
    val acceptRidesIntoArea: Boolean = true,
    val avBrasilOddSideOnly: Boolean = false,
    val reject99RiskAreaBadge: Boolean = false,
    // Local incerto (rua de divisa sem numero, so bairro, GPS sem resposta...): NUNCA aceita sozinho.
    // false = mostra card laranja e voce decide | true = recusa automaticamente ("na duvida, recusa")
    val rejectUncertainLocation: Boolean = false,

    val polygonPoints: List<Pair<Double, Double>> = emptyList(),
    val mapZones: List<MapZone> = emptyList(),
    val allowedKeywords: List<String> = emptyList(),
    /**
     * So as ruas que o MOTORISTA digitou em "Ruas liberadas". As ruas que o app tirou do mapa das zonas
     * continuam em allowedKeywords para a decisao, mas nao aparecem na tela (pedido do dono, 21/11/2026).
     */
    val manualAllowedStreets: List<String> = emptyList(),
    val blockedKeywords: List<String> = emptyList(),
    // Endereco (rua + numero, e ponto no mapa quando achado) de nomes bloqueados: pega o mesmo lugar com outro nome
    val blockedPlaces: List<BlockedPlace> = emptyList(),
    // Ruas que VOCE marcou como confiaveis pelo historico ("Adicionar a Area Permitida"): aprovam so pelo nome
    val trustedStreets: List<String> = emptyList(),
    // Locais especificos com coordenada GPS exata confirmada pelo proprio motorista (salvo local + copia na conta)
    val learnedPlaces: List<LearnedPlace> = emptyList(),
    // Indice de ruas internas x de divisa por zona (gerado do mapa; salvo separado das configuracoes)
    val streetIndex: Map<Long, ZoneStreetIndex> = emptyMap(),

    // Filtros extras
    val filterByRatingEnabled: Boolean = true,
    val minRating: Double = 4.75,
    val rejectNewPassenger: Boolean = false,

    val filterByPickupDistEnabled: Boolean = true,
    val maxPickupDistanceKm: Double = 3.0,

    val filterByTotalDistEnabled: Boolean = false,
    val maxTotalDistanceKm: Double = 20.0,

    // Valor minimo da corrida (21/11): "tem gente que so aceita corrida acima de 10 ou 20 reais"
    val filterByMinPriceEnabled: Boolean = false,
    val minRidePrice: Double = 5.0,

    val filterByHourlyRateEnabled: Boolean = false,
    val minHourlyRate: Double = 25.0,
    val uberCustomHourlyEnabled: Boolean = false,
    val uberMinHourlyRate: Double = 25.0,
    // Negocia (99): R$/h minimo proprio. Ligado, vale NO LUGAR do R$/h padrao so nas corridas Negocia
    // (aceitar e calcular a contraproposta); as outras regras (R$/km, area, nota...) continuam as mesmas.
    val negociaHourlyEnabled: Boolean = false,
    val negociaMinHourlyRate: Double = 25.0,
    // Ultima checagem antes de aceitar (3 pontos: Onde estou -> Embarque -> Destino) separada em 2 controles
    // de 3 niveis (reject = Recusar, decide = Decidir, accept = Aceitar) + margem configuravel:
    // - trafficRouteAction / trafficRouteMarginMeters: Trajeto real (km reais, passarela, barreira, R$/km e zona proibida).
    // - trafficTimeAction / trafficTimeMarginMinutes: Tempo com transito (atraso acima da margem e/ou R$/h).
    // Os booleans legados trafficCheckEnabled e trafficTimeCheckEnabled permanecem sincronizados (!= accept).
    val trafficCheckEnabled: Boolean = true,
    val trafficTimeCheckEnabled: Boolean = true,
    val trafficRouteAction: String = TRAFFIC_ACTION_DECIDE,
    val trafficRouteMarginMeters: Int = TRAFFIC_ROUTE_MARGIN_DEFAULT_METERS,
    val trafficTimeAction: String = TRAFFIC_ACTION_DECIDE,
    val trafficTimeMarginMinutes: Int = TRAFFIC_TIME_MARGIN_DEFAULT_MINUTES,
    val trafficMinTotalKm: Double = 0.0,
    /** Veiculo usado na consulta de transito: "moto" ou "car" (o tempo muda bastante entre os dois). */
    val trafficVehicle: String = "car",
    val useNetHourlyRate: Boolean = true,
    // R$ minimo por KM (ex.: 1,40): abaixo disso recusa.
    val filterByPricePerKmEnabled: Boolean = true,
    val minPricePerKm: Double = 1.40,

    // Personalizacao Visual (Tema, Tamanho, Tempo e Cores dos Cards)
    val darkThemeEnabled: Boolean = false,
    val bannerScale: Int = 2, // 0 = Compacto, 1 = Medio, 2 = Grande
    val showRideInfoBannerEnabled: Boolean = true,
    val bannerAutoHideSeconds: Int = 5,
    val showProfitMarginPct: Boolean = false,
    val showRatePerMin: Boolean = false,
    val cardMetricOrder: String = CARD_METRIC_ORDER_DEFAULT,
    val offerSoundsEnabled: Boolean = false,
    val standaloneTtsSummaryEnabled: Boolean = false,
    val saveScreenshotFilter: String = SCREENSHOT_FILTER_ALL,
    val adaptiveDriverOcrEnabled: Boolean = false,
    val colorBlindMode: String = "normal",
    val colorInsideHex: String = "#0A2E1D",
    val colorOutsideHex: String = "#330A0A",
    val colorInterZoneHex: String = "#271252",
    val colorYellowReturnHex: String = "#3B2806",

    // Custo de Combustivel por corrida (exibido no card: "⛽ R$ 1,20 de gasolina" + Lucro liquido)
    // Cor propria por zona no card (ver MapZone.cardColorHex). Desligado por padrao.
    val zoneCardColorsEnabled: Boolean = false,

    val fuelCostEnabled: Boolean = true,
    val fuelType: String = FUEL_GASOLINA,
    val fuelPricePerUnit: Double = 6.29,
    val kmPerUnit: Double = 47.0,

    // Comando por voz offline (100% opcional, desligado por padrao, exclusivo Plano Profissional)
    val voiceCommandsEnabled: Boolean = false,
    val voicePauseInRide: Boolean = false,
    val voiceSpeakSummaryEnabled: Boolean = false,

    val rejectButtonHints: List<String> = DEFAULT_REJECT_HINTS,
    val debugMode: Boolean = false,
    val xrayDiagnosticEnabled: Boolean = false,
    val saveRideScreenshotsEnabled: Boolean = false,
    /** Opcao de desenvolvedor: quantas corridas (cada uma com a sua foto) o historico guarda (20 a 500). */
    val maxRideHistory: Int = 500,
    val vehicleProfile: VehicleProfile = VehicleProfile.MOTO,
    // Também diferencia duas sessões de Moto quando há uma troca Moto → Carro → Moto.
    val vehicleRevision: Long = 0L
) {
    /** Escolha da primeira configuração. Não altera a preferência de salvar prints. */
    fun sameVehicleSession(other: FilterConfig): Boolean =
        vehicleProfile == other.vehicleProfile && vehicleRevision == other.vehicleRevision

    fun withInitialActions(automatic: Boolean): FilterConfig = copy(
        autoAcceptInsideArea = automatic,
        autoRejectEnabled = automatic,
        autoClickContinueEnabled = automatic,
        autoAcceptInterZone = false
    )

    /** Valor hora minimo efetivo para o app da oferta (Uber pode usar valor separado da 99) */
    val runState: RunState
        get() = when {
            !isEnabled -> RunState.OFF
            actionsPaused -> RunState.PAUSED
            else -> RunState.ON
        }

    /** Resumo legivel das regras para os logs (sem listas grandes). Usado no inicio da sessao e no diff. */
    fun debugSummary(): Map<String, String> = linkedMapOf(
        "estado" to runState.name,
        "99" to nineNineModuleEnabled.toString(),
        "uber" to uberModuleEnabled.toString(),
        "autoRecusa" to autoRejectEnabled.toString(),
        "autoAceite" to autoAcceptInsideArea.toString(),
        "atrasoAceite" to "${effectiveAutoAcceptDelaySeconds()}s",
        "atrasoRecusa" to "${effectiveAutoRejectDelaySeconds()}s",
        "autoContinuar" to autoClickContinueEnabled.toString(),
        "atrasoHumano" to humanDelayEnabled.toString(),
        "embEDest" to requireBothPickupAndDropoff.toString(),
        "entreZonas" to allowInterZoneRides.toString(),
        "aceitaEntreZonas" to if (!autoAcceptInterZone) {
            "false"
        } else {
            val chosenNames = mapZones.filter { it.mode == ZoneMode.ALLOWED && it.id in autoAcceptInterZoneIds }
                .joinToString(",") { it.name }
            "true[${chosenNames.ifEmpty { "0" }}]"
        },
        "cardAmarelo" to yellowCardOutsideAreaEnabled.toString(),
        "levaParaArea" to acceptRidesIntoArea.toString(),
        "recusaIncerto" to rejectUncertainLocation.toString(),
        "areaRisco99" to reject99RiskAreaBadge.toString(),
        "paradasUber" to rejectUberMultiStopRides.toString(),
        "conflitoDuplo" to "$dualConflictGuardEnabled/${dualConflictPolicy.name}",
        "encaixe" to if (chainAcrossAppsEnabled) "falta+ida ate ${chainMaxWaitMin}min, so c/ passageiro a bordo" else "off",
        "nota" to if (filterByRatingEnabled) "min $minRating recusaNovo=$rejectNewPassenger" else "off",
        "embKm" to if (filterByPickupDistEnabled) "max $maxPickupDistanceKm" else "off",
        "totalKm" to if (filterByTotalDistEnabled) "max $maxTotalDistanceKm" else "off",
        "valorMin" to if (filterByMinPriceEnabled) "min $minRidePrice" else "off",
        "rsHora" to if (filterByHourlyRateEnabled) "min $minHourlyRate liq=$useNetHourlyRate" else "off",
        "rsHoraUber" to if (uberCustomHourlyEnabled) "min $uberMinHourlyRate" else "off",
        "rsHoraNegocia" to if (negociaHourlyEnabled) "min $negociaMinHourlyRate" else "off",
        "trajetoReal" to when (val a = effectiveTrafficRouteAction()) {
            TRAFFIC_ACTION_ACCEPT -> "off(aceitar)"
            else -> "$a >=${effectiveTrafficRouteMarginMeters()}m a partir de ${trafficMinTotalKm}km"
        },
        "tempoTransito" to when (val a = effectiveTrafficTimeAction()) {
            TRAFFIC_ACTION_ACCEPT -> "off(aceitar)"
            else -> "$a >=${effectiveTrafficTimeMarginMinutes()}min a partir de ${trafficMinTotalKm}km"
        },
        "rsKm" to if (filterByPricePerKmEnabled) "min $minPricePerKm" else "off",
        "combustivel" to if (fuelCostEnabled) "$fuelType R$$fuelPricePerUnit ${kmPerUnit}km" else "off",
        "voz" to if (voiceCommandsEnabled) "on(pausaCorrida=$voicePauseInRide,tts=$voiceSpeakSummaryEnabled)" else "off",
        "zonasAtivas" to zonesEnabled.toString(),
        "zonas" to "${mapZones.count { it.mode == ZoneMode.ALLOWED }} perm/${mapZones.count { it.mode == ZoneMode.BLOCKED }} proib",
        "corPorZona" to zoneCardColorsEnabled.toString(),
        "ruasPermitidas" to allowedKeywords.size.toString(),
        "bloqueadas" to blockedKeywords.size.toString(),
        "locaisBloqueados" to blockedPlaces.size.toString(),
        "ruasConfiaveis" to trustedStreets.size.toString(),
        "locaisAprendidos" to learnedPlaces.size.toString(),
        "card" to "tam=$bannerScale ${bannerAutoHideSeconds}s mostra=$showRideInfoBannerEnabled margem=$showProfitMarginPct dalt=$colorBlindMode",
        "botaoFlutuante" to "$floatingButtonEnabled tam=$floatingButtonSize sempre=$floatingButtonAlwaysOnTop",
        "botaoOffMin" to offButtonMinutes.toString(),
        "raioX" to "$debugMode/$xrayDiagnosticEnabled",
        "prints" to "$saveRideScreenshotsEnabled/ate $maxRideHistory"
    )

    /**
     * Corrida entre zonas (`Decision.INTER_ZONE`) pode aceitar sozinha?
     * - Desativado: nunca aceita para nenhuma zona (pede para o motorista aceitar).
     * - Ativado: aceita sozinho somente se a zona de destino estiver na selecao do motorista;
     *   zonas fora da selecao pedem para o motorista aceitar.
     */
    /**
     * Config usada para as ACOES na tela (aceitar, recusar, negociar):
     * - PAUSA: avalia e mostra o card, sem nenhuma acao;
     * - zonas DESLIGADAS: o app so RECUSA o que esta fora dos filtros; o que passa toca normal e VOCE aceita.
     *   Aceitar (ou negociar) sozinho so com zona ligada: o app sabe onde voce roda e voce liberou (regra do dono, 21/11/2026).
     */
    fun forActions(): FilterConfig = when {
        actionsPaused -> copy(autoRejectEnabled = false, autoAcceptInsideArea = false, autoAcceptInterZone = false)
        !zonesEnabled -> copy(autoAcceptInsideArea = false, autoAcceptInterZone = false)
        // Ainda sem area definida (instalacao nova): "aceitar sozinho" so passa a valer quando o motorista
        // desenha uma zona permitida ou digita ruas liberadas (pedido do dono, 23/11/2026)
        !hasAllowedArea -> copy(autoAcceptInsideArea = false, autoAcceptInterZone = false)
        else -> this
    }

    /** O motorista ja definiu onde roda: alguma zona permitida no mapa ou ruas liberadas. */
    val hasAllowedArea: Boolean
        get() = mapZones.any { it.mode == ZoneMode.ALLOWED } || allowedKeywords.isNotEmpty()

    /** Atraso efetivo em segundos antes de aceitar automaticamente (0 = rapido padrao, 1..7 = contagem). */
    fun effectiveAutoAcceptDelaySeconds(): Int = clampAutoActionDelaySeconds(autoAcceptDelaySeconds)

    /** Atraso efetivo em segundos antes de recusar automaticamente (0 = rapido padrao, 1..7 = contagem). */
    fun effectiveAutoRejectDelaySeconds(): Int = clampAutoActionDelaySeconds(autoRejectDelaySeconds)

    /** Acao efetiva para trajeto real (rota): "reject", "decide" ou "accept". Compativel com configs legadas. */
    fun effectiveTrafficRouteAction(): String {
        val normalized = normalizeTrafficAction(trafficRouteAction)
        return if (!trafficCheckEnabled && normalized == TRAFFIC_ACTION_DECIDE) {
            TRAFFIC_ACTION_ACCEPT
        } else {
            normalized
        }
    }

    /** Acao efetiva para tempo com transito: "reject", "decide" ou "accept". Compativel com configs legadas. */
    fun effectiveTrafficTimeAction(): String {
        val normalized = normalizeTrafficAction(trafficTimeAction)
        return if (!trafficTimeCheckEnabled && normalized == TRAFFIC_ACTION_DECIDE) {
            TRAFFIC_ACTION_ACCEPT
        } else {
            normalized
        }
    }

    /** Margem efetiva de trajeto real em metros (100 m a 3000 m, padrao 700 m). */
    fun effectiveTrafficRouteMarginMeters(): Int = clampTrafficRouteMarginMeters(trafficRouteMarginMeters)

    /** Margem efetiva de tempo com transito em minutos (1 min a 20 min, padrao 2 min). */
    fun effectiveTrafficTimeMarginMinutes(): Int = clampTrafficTimeMarginMinutes(trafficTimeMarginMinutes)

    /** True se pelo menos um dos dois controles (trajeto real ou tempo com transito) precisar consultar /v1/traffic. */
    fun needsTrafficCheck(): Boolean =
        effectiveTrafficRouteAction() != TRAFFIC_ACTION_ACCEPT ||
            effectiveTrafficTimeAction() != TRAFFIC_ACTION_ACCEPT

    /** Atualiza acao de trajeto real mantendo trafficCheckEnabled sincronizado. */
    fun withTrafficRouteAction(action: String): FilterConfig {
        val normalized = normalizeTrafficAction(action)
        return copy(
            trafficRouteAction = normalized,
            trafficCheckEnabled = normalized != TRAFFIC_ACTION_ACCEPT
        )
    }

    /** Atualiza acao de tempo com transito mantendo trafficTimeCheckEnabled sincronizado. */
    fun withTrafficTimeAction(action: String): FilterConfig {
        val normalized = normalizeTrafficAction(action)
        return copy(
            trafficTimeAction = normalized,
            trafficTimeCheckEnabled = normalized != TRAFFIC_ACTION_ACCEPT
        )
    }

    /** True se pelo menos um dos dois controles de rota (trajeto real ou tempo com transito) estiver ligado. */
    val anyRouteOrTrafficCheckEnabled: Boolean
        get() = needsTrafficCheck()

    /** "Exigir embarque E destino na area" so vale com area definida (pedido do dono, 23/11/2026). */
    val effectiveRequireBoth: Boolean
        get() = requireBothPickupAndDropoff && hasAllowedArea

    fun canAutoAcceptInterZone(targetZoneId: Long?): Boolean {
        if (!autoAcceptInterZone) return false
        if (targetZoneId == null) return false
        return targetZoneId in autoAcceptInterZoneIds
    }

    /** Regras para uma corrida Negocia: igual, so troca o R$/h minimo pelo da Negocia (se ligado). */
    fun forNegotiation(): FilterConfig =
        if (negociaHourlyEnabled) copy(minHourlyRate = negociaMinHourlyRate, filterByHourlyRateEnabled = true) else this

    fun effectiveMinHourlyRate(appSource: String): Double =
        if (appSource.equals("UBER", ignoreCase = true) && uberCustomHourlyEnabled) {
            uberMinHourlyRate
        } else {
            minHourlyRate
        }

    /** Decide se uma oferta com a [decision] informada deve gerar print local quando prints estao ligados. */
    fun shouldSaveScreenshotForDecision(decision: com.ligeirinho.filtrocorridas.engine.Decision): Boolean {
        if (!saveRideScreenshotsEnabled) return false
        return when (normalizeScreenshotFilter(saveScreenshotFilter)) {
            SCREENSHOT_FILTER_GOOD -> decision == com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA ||
                decision == com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE
            SCREENSHOT_FILTER_GOOD_WARN -> decision != com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA
            SCREENSHOT_FILTER_BAD -> decision == com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA
            else -> true
        }
    }

    companion object {
        const val CARD_METRIC_ORDER_DEFAULT = "km,hour,min,profit"
        val CARD_METRIC_ORDER_OPTIONS = listOf(
            "km,hour,min,profit" to "R$/km primeiro",
            "hour,km,min,profit" to "R$/h primeiro",
            "min,km,hour,profit" to "R$/min primeiro",
            "profit,km,hour,min" to "Lucro primeiro"
        )

        const val SCREENSHOT_FILTER_ALL = "all"
        const val SCREENSHOT_FILTER_GOOD = "good"
        const val SCREENSHOT_FILTER_GOOD_WARN = "good_warn"
        const val SCREENSHOT_FILTER_BAD = "bad"
        val SCREENSHOT_FILTER_OPTIONS = listOf(
            SCREENSHOT_FILTER_ALL to "Todas",
            SCREENSHOT_FILTER_GOOD to "Só boas",
            SCREENSHOT_FILTER_GOOD_WARN to "Boas e atenção",
            SCREENSHOT_FILTER_BAD to "Só recusadas"
        )

        fun normalizeCardMetricOrder(raw: String?): String {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return if (CARD_METRIC_ORDER_OPTIONS.any { it.first == clean }) clean else CARD_METRIC_ORDER_DEFAULT
        }

        fun normalizeScreenshotFilter(raw: String?): String = when (raw?.trim()?.lowercase()) {
            SCREENSHOT_FILTER_GOOD -> SCREENSHOT_FILTER_GOOD
            SCREENSHOT_FILTER_GOOD_WARN -> SCREENSHOT_FILTER_GOOD_WARN
            SCREENSHOT_FILTER_BAD -> SCREENSHOT_FILTER_BAD
            else -> SCREENSHOT_FILTER_ALL
        }

        const val AUTO_ACTION_DELAY_MIN_SECONDS = 0
        const val AUTO_ACTION_DELAY_MAX_SECONDS = 7

        fun clampAutoActionDelaySeconds(seconds: Int): Int =
            seconds.coerceIn(AUTO_ACTION_DELAY_MIN_SECONDS, AUTO_ACTION_DELAY_MAX_SECONDS)

        const val TRAFFIC_ACTION_REJECT = "reject"
        const val TRAFFIC_ACTION_DECIDE = "decide"
        const val TRAFFIC_ACTION_ACCEPT = "accept"

        const val TRAFFIC_ROUTE_MARGIN_MIN_METERS = 100
        const val TRAFFIC_ROUTE_MARGIN_MAX_METERS = 3000
        const val TRAFFIC_ROUTE_MARGIN_STEP_METERS = 100
        const val TRAFFIC_ROUTE_MARGIN_DEFAULT_METERS = 700

        const val TRAFFIC_TIME_MARGIN_MIN_MINUTES = 1
        const val TRAFFIC_TIME_MARGIN_MAX_MINUTES = 20
        const val TRAFFIC_TIME_MARGIN_STEP_MINUTES = 1
        const val TRAFFIC_TIME_MARGIN_DEFAULT_MINUTES = 2

        fun normalizeTrafficAction(raw: String?, fallback: String = TRAFFIC_ACTION_DECIDE): String =
            when (raw?.trim()?.lowercase()) {
                TRAFFIC_ACTION_REJECT -> TRAFFIC_ACTION_REJECT
                TRAFFIC_ACTION_DECIDE -> TRAFFIC_ACTION_DECIDE
                TRAFFIC_ACTION_ACCEPT -> TRAFFIC_ACTION_ACCEPT
                else -> fallback
            }

        fun clampTrafficRouteMarginMeters(meters: Int): Int =
            meters.coerceIn(TRAFFIC_ROUTE_MARGIN_MIN_METERS, TRAFFIC_ROUTE_MARGIN_MAX_METERS)

        fun clampTrafficTimeMarginMinutes(minutes: Int): Int =
            minutes.coerceIn(TRAFFIC_TIME_MARGIN_MIN_MINUTES, TRAFFIC_TIME_MARGIN_MAX_MINUTES)

        const val FUEL_GASOLINA = "Gasolina"
        const val FUEL_ETANOL = "Etanol"
        const val FUEL_DIESEL = "Diesel"
        const val FUEL_GNV = "GNV"
        const val FUEL_ELETRICO = "Elétrico"
        val FUEL_TYPES = listOf(FUEL_GASOLINA, FUEL_ETANOL, FUEL_DIESEL, FUEL_GNV, FUEL_ELETRICO)

        /** Unidade de abastecimento (litro, m³ ou kWh) */
        fun fuelUnit(type: String): String = when (type) {
            FUEL_GNV -> "m³"
            FUEL_ELETRICO -> "kWh"
            else -> "L"
        }

        /** Texto curto usado no card: "de gasolina", "de etanol", "de GNV", "de energia" */
        fun fuelNoun(type: String): String = when (type) {
            FUEL_ETANOL -> "etanol"
            FUEL_DIESEL -> "diesel"
            FUEL_GNV -> "GNV"
            FUEL_ELETRICO -> "energia"
            else -> "gasolina"
        }
        val DEFAULT_REJECT_HINTS = listOf(
            "recusar",
            "fechar",
            "pular",
            "ignorar",
            "nao afeta a ta",
            "nao afeta ta",
            "decline",
            "close",
            "dismiss",
            "rejeitar",
            "skip"
        )
    }
}
