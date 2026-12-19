package com.ligeirinho.filtrocorridas.ui

import android.view.View
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.model.DualConflictPolicy
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.ModePreset
import com.ligeirinho.filtrocorridas.model.PresetDefaults
import com.ligeirinho.filtrocorridas.model.VehicleProfile

// Configuracao padrao (30/11/2026, pedido do dono): as configuracoes do app do dono viram o padrao de quem
// instala, menos as zonas. As propostas de fabrica (PresetDefaults) ja tem os valores dele; aqui o app
// oferece esse padrao na primeira vez (no lugar da pergunta "moto ou carro") e deixa voltar a ele em
// Ajustes > Sistema. Zonas, ruas, combustivel, seguranca e aparencia nunca mudam por aqui.

/**
 * Propostas de fabrica nos dois veiculos, a Equilibrado ativa e as acoes automaticas e a trava 99/Uber
 * como no app do dono. Zonas, ruas, combustivel, seguranca (area de risco, endereco incerto) e aparencia ficam.
 */
internal fun MainActivity.applyDefaultConfig(automatic: Boolean = true) {
    VehicleProfile.values().forEach { veh ->
        repository.saveModePresets(veh, PresetDefaults.defaultModePresets(veh))
        repository.saveActiveModePresetId(veh, defaultPresetIdFor(veh))
    }
    val vehicle = repository.loadVehicleProfile()
    val preset = defaultPreset(vehicle)
    val updated = preset.applyTo(repository.load()).withInitialActions(automatic).copy(
        nineNineModuleEnabled = true,
        uberModuleEnabled = true,
        autoAcceptDelaySeconds = FilterConfig.AUTO_ACTION_DELAY_MIN_SECONDS,
        autoRejectDelaySeconds = FilterConfig.AUTO_ACTION_DELAY_MIN_SECONDS,
        humanDelayEnabled = true,
        dualConflictGuardEnabled = true,
        dualConflictPolicy = DualConflictPolicy.BLOCK_AUTO_ACCEPT_ONLY,
        chainAcrossAppsEnabled = true,
        chainMaxWaitMin = 3,
        allowInterZoneRides = true,
        yellowCardOutsideAreaEnabled = true,
        acceptRidesIntoArea = true,
        reject99RiskAreaBadge = false,
        rejectUncertainLocation = false,
        trafficCheckEnabled = true,
        trafficTimeCheckEnabled = (vehicle == VehicleProfile.CARRO),
        trafficRouteAction = FilterConfig.TRAFFIC_ACTION_DECIDE,
        trafficRouteMarginMeters = FilterConfig.TRAFFIC_ROUTE_MARGIN_DEFAULT_METERS,
        trafficTimeAction = if (vehicle == VehicleProfile.CARRO) {
            FilterConfig.TRAFFIC_ACTION_DECIDE
        } else {
            FilterConfig.TRAFFIC_ACTION_ACCEPT
        },
        trafficTimeMarginMinutes = FilterConfig.TRAFFIC_TIME_MARGIN_DEFAULT_MINUTES,
        trafficMinTotalKm = 0.0,
        bannerScale = 2,
        bannerAutoHideSeconds = 5,
        showRideInfoBannerEnabled = true,
        floatingButtonEnabled = false,
        floatingButtonSize = 1,
        floatingButtonAlwaysOnTop = false,
        offButtonMinutes = 10,
        fuelCostEnabled = true,
        fuelPricePerUnit = vehicle.defaultFuelPrice,
        kmPerUnit = vehicle.defaultKmPerL
    )
    repository.save(updated)
    loadConfigIntoUi()
}

private fun defaultPresetIdFor(vehicle: VehicleProfile): String =
    if (vehicle == VehicleProfile.CARRO) "equilibrado" else "giro_rapido"

private fun defaultPreset(vehicle: VehicleProfile): ModePreset {
    val list = PresetDefaults.defaultModePresets(vehicle)
    val targetId = defaultPresetIdFor(vehicle)
    return list.firstOrNull { it.id == targetId } ?: list.first()
}

/** Primeira vez no app: oferece a configuracao padrao (com moto ou carro) e deixa ajustar depois. */
internal fun MainActivity.v7DefaultConfigSheet() {
    var vehicle = repository.loadVehicleProfile()
    var automatic = false
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        title(c, "Como você quer começar?", "Quando tocar uma corrida, o cartão mostra o valor por km, a distância até o passageiro e o motivo de cada alerta.")
        c.addView(v.label("Você roda de"), v.lp(top = v.dp(16)))
        c.addView(
            v.segmented(
                listOf("Moto", "Carro"),
                if (vehicle == VehicleProfile.CARRO) 1 else 0,
                icons = listOf(R.drawable.v7_ic_moto, R.drawable.v7_ic_car)
            ) { i ->
                vehicle = if (i == 1) VehicleProfile.CARRO else VehicleProfile.MOTO
                sheet.render()
            }
        )
        c.addView(v.label("Quem decide?"), v.lp(top = v.dp(14)))
        c.addView(v.segmented(listOf("Eu decido", "Automático"), if (automatic) 1 else 0) { i ->
            automatic = i == 1
            sheet.render()
        })
        c.addView(v.hint(if (automatic) {
            "O app pode recusar ofertas e tocar em Continuar. Para aceitar sozinho, precisa de uma área desenhada em Zonas."
        } else {
            "Você aceita ou recusa. Para ligar o automático depois, vá a Ajustes › Apps e automático."
        }), v.lp(top = v.dp(8)))
        val p = defaultPreset(vehicle)
        val card = v.card()
        fun line(icon: Int, title: String, sub: String? = null): View =
            v.row(title, sub, null, v.leadIcon(icon, size = 36f, radius = 11f, iconSize = 17f))
        with(v) {
            card.rows(
                if (p.filterByHourlyRateEnabled) {
                    line(
                        R.drawable.v7_ic_wallet,
                        "No mínimo ${moneyIntBr(p.minHourlyRate)} por hora",
                        if (p.useNetHourlyRate) "Já sem o gasto com combustível." else null
                    )
                } else null,
                if (p.filterByPricePerKmEnabled) line(R.drawable.v7_ic_scale, "No mínimo ${moneyBr(p.minPricePerKm)} por km") else null,
                if (p.filterByPickupDistEnabled) line(R.drawable.v7_ic_pin, "Passageiro a até ${br(p.maxPickupDistanceKm, 1)} km") else null,
                if (p.filterByRatingEnabled) line(R.drawable.v7_ic_star, "Nota do passageiro a partir de ${br(p.minRating, 2)}") else null,
                if (p.filterByMinPriceEnabled) line(R.drawable.v7_ic_wallet, "Corrida de no mínimo ${moneyBr(p.minRidePrice)}") else null,
                run {
                    val rAct = p.effectiveTrafficRouteAction()
                    val tAct = p.effectiveTrafficTimeAction()
                    val rOn = rAct != FilterConfig.TRAFFIC_ACTION_ACCEPT
                    val tOn = tAct != FilterConfig.TRAFFIC_ACTION_ACCEPT
                    val rMargin = formatRouteMarginMeters(p.trafficRouteMarginMeters)
                    val tMargin = formatTimeMarginMinutes(p.trafficTimeMarginMinutes)
                    when {
                        rOn && tOn -> line(
                            R.drawable.v7_ic_clock,
                            "Rota real e trânsito",
                            "Rota: ${trafficActionLabel(rAct)} ($rMargin) · Trânsito: ${trafficActionLabel(tAct)} ($tMargin)."
                        )
                        rOn -> line(
                            R.drawable.v7_ic_clock,
                            "Rota real (${trafficActionLabel(rAct)} · $rMargin)",
                            "Confere km reais, passarela e barreira. Trânsito fica em Aceitar."
                        )
                        tOn -> line(
                            R.drawable.v7_ic_clock,
                            "Trânsito (${trafficActionLabel(tAct)} · $tMargin)",
                            "Confere atraso e recalcula o R$/h real."
                        )
                        else -> null
                    }
                },
                if (p.rejectUberMultiStopRides) line(R.drawable.v7_ic_x,
                    if (automatic) "Recusa Uber com paradas" else "Avisa quando a Uber tem paradas") else null
            )
        }
        c.addView(card, v.lp(top = v.dp(14)))
        c.addView(
            v.hint("É a proposta ${p.name}. As outras propostas já ficam prontas em Ajustes › Propostas."),
            v.lp(top = v.dp(10))
        )
        c.addView(v.button(if (automatic) "Ativar automático" else "Começar só com avisos", V7.Btn.PRIMARY) {
            sheet.close()
            useDefaultConfig(vehicle, automatic, openPresets = false)
        }, v.lp(top = v.dp(16)))
        c.addView(v.button("Usar e ajustar os valores", V7.Btn.GHOST) {
            sheet.close()
            useDefaultConfig(vehicle, automatic, openPresets = true)
        }, v.lp(top = v.dp(8)))
    }
    sheet.onClosed = {
        if (!repository.isVehiclePicked()) repository.markVehiclePicked()
    }
    sheet.show()
}

private fun MainActivity.useDefaultConfig(vehicle: VehicleProfile, automatic: Boolean, openPresets: Boolean) {
    switchVehicleProfile(vehicle, showToast = false)
    applyDefaultConfig(automatic)
    if (openPresets) {
        ajustesPresetGuideTab = if (vehicle == VehicleProfile.CARRO) 1 else 0
        v7OpenAjustes(AjustesPage.PROPOSTAS)
    }
    scheduleV7Render()
    val mode = if (automatic) "Automático" else "Você decide"
    v7Toast("$mode · ${vehicle.label} · ${defaultPreset(vehicle).name}")
}

/** Ajustes > Sistema: volta as propostas e as acoes automaticas ao padrao, com "Desfazer". */
internal fun MainActivity.v7ResetToDefaults() {
    v7Confirm(
        "Voltar à configuração padrão?",
        "As propostas voltam aos valores padrão, com a Equilibrado ativa, e as ações automáticas e a trava da 99 e Uber também. " +
            "Zonas, ruas, combustível, segurança e aparência não mudam.",
        "Voltar ao padrão",
        danger = false
    ) {
        val beforeCfg = repository.load()
        val beforePresets = VehicleProfile.values().associateWith { repository.loadModePresets(it) }
        val beforeActive = VehicleProfile.values().associateWith { repository.loadActiveModePresetId(it) }
        applyDefaultConfig()
        scheduleV7Render()
        v7Toast("Configuração padrão ativa", undo = {
            VehicleProfile.values().forEach { veh ->
                beforePresets[veh]?.let { repository.saveModePresets(veh, it) }
                beforeActive[veh]?.let { repository.saveActiveModePresetId(veh, it) }
            }
            repository.save(beforeCfg)
            loadConfigIntoUi()
            scheduleV7Render()
        })
    }
}
