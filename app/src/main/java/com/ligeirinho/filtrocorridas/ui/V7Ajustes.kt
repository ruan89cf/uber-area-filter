package com.ligeirinho.filtrocorridas.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import com.ligeirinho.filtrocorridas.BuildConfig
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.account.PlanProducts
import com.ligeirinho.filtrocorridas.account.SyncManager
import com.ligeirinho.filtrocorridas.platforms.DriverFallbackModality
import com.ligeirinho.filtrocorridas.platforms.OfferDomain
import com.ligeirinho.filtrocorridas.platforms.PlatformId
import com.ligeirinho.filtrocorridas.platforms.PlatformProfileRegistry
import com.ligeirinho.filtrocorridas.platforms.PlatformReaderSettings
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.ModePreset
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.ColorBlindMode
import com.ligeirinho.filtrocorridas.setup.OemSettingsNavigator
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Aba Ajustes (V9, esboco design/prototipo_v9_ajustes.html — Opcao 1):
// Hub limpo com Meu perfil em destaque no topo, Modo escuro em 1 toque e sub-telas focadas
// (Propostas, Combustivel, Apps e automatico, Botao e card, Diagnostico).

internal fun MainActivity.renderV7Ajustes() {
    val box = binding.v7Ajustes
    val v = V7(this)
    val cfg = repository.load()
    box.removeAllViews()
    syncV7BackHandler()
    when (v7.ajustesPage) {
        AjustesPage.HUB -> {
            v7Banner(v)?.let { box.addView(it, v.lp(start = v.dp(16), end = v.dp(16), bottom = v.dp(8))) }
            box.addView(v.pageHeader("Ajustes", "Conta, filtro e visual"))
            box.addView(v.pad(*hubParts(v, cfg).toTypedArray()))
        }
        AjustesPage.REFERRAL -> {
            box.addView(subPageHeader(v, "Indique e ganhe", onRefresh = { refreshV7Referral(force = true) }))
            box.addView(v.pad(*referralSubParts(v).toTypedArray()))
        }
        AjustesPage.COMMUNITY -> {
            box.addView(subPageHeader(v, "Comunidade", onRefresh = { refreshV7Community(force = true) }))
            box.addView(v.pad(*communitySubParts(v).toTypedArray()))
        }
        AjustesPage.PROPOSTAS -> {
            box.addView(subPageHeader(v, "Propostas"))
            box.addView(v.pad(propostasPart(v)))
        }
        AjustesPage.COMBUSTIVEL -> {
            box.addView(subPageHeader(v, "Combustível"))
            box.addView(v.pad(fuelSection(v, cfg)))
        }
        AjustesPage.APPS -> {
            box.addView(subPageHeader(v, "Apps e automático"))
            box.addView(v.pad(*appsAndAutoParts(v, cfg).toTypedArray()))
        }
        AjustesPage.VOZ -> {
            box.addView(subPageHeader(v, "Comando por voz"))
            box.addView(v.pad(*voiceSubParts(v, cfg).toTypedArray()))
        }
        AjustesPage.VISUAL -> {
            box.addView(subPageHeader(v, "Botão e card"))
            box.addView(v.pad(*visualSubParts(v, cfg).toTypedArray()))
        }
        AjustesPage.PERMISSOES_OPCIONAIS -> {
            box.addView(subPageHeader(v, "Permissões opcionais"))
            box.addView(v.pad(*optionalPermsParts(v).toTypedArray()))
        }
        AjustesPage.DIAGNOSTICO -> {
            box.addView(subPageHeader(v, "Diagnóstico"))
            box.addView(v.pad(*diagSubParts(v, cfg).toTypedArray()))
        }
    }
}

private fun MainActivity.subPageHeader(v: V7, title: String, onRefresh: (() -> Unit)? = null): View = v.hbox().apply {
    minimumHeight = v.dp(52)
    setPadding(v.dp(16), v.dp(4), v.dp(16), v.dp(6))
    val left = v.hbox()
    left.addView(v.hbox().apply {
        minimumHeight = v.dp(42)
        setPadding(v.dp(13), 0, v.dp(13), 0)
        background = v.shape(v.cCard, 21f, v.cBorder)
        addView(v.icon(R.drawable.v7_ic_chevron_left, 18f, v.cText))
        addView(v.tv("Ajustes", 13.5f, 700, v.cText), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(5)))
        contentDescription = "Voltar para Ajustes"
        v.pressable(this, 21f) { v7BackToAjustesHub() }
    })
    addView(left, v.lp(0, WRAP_CONTENT, 1f))
    addView(v.tv(title, 16f, 800, v.cText, gravity = Gravity.CENTER).apply { isAccessibilityHeading = true })
    val right = v.hbox().apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    if (onRefresh != null) {
        right.addView(FrameLayout(context).apply {
            background = v.shape(v.cCard, 21f, v.cBorder)
            addView(
                v.icon(R.drawable.v7_ic_refresh, 18f, v.cText),
                FrameLayout.LayoutParams(v.dp(18), v.dp(18), Gravity.CENTER)
            )
            contentDescription = "Atualizar"
            v.pressable(this, 21f, onRefresh)
        }, v.lp(v.dp(42), v.dp(42)))
    }
    addView(right, v.lp(0, WRAP_CONTENT, 1f))
}

// ---------------------------------------------------------------------- hub

private fun MainActivity.hubParts(v: V7, cfg: FilterConfig): List<View?> {
    val vehicle = repository.loadVehicleProfile()
    val unit = FilterConfig.fuelUnit(cfg.fuelType)
    val countMoto = repository.loadModePresets(VehicleProfile.MOTO).size
    val countCarro = repository.loadModePresets(VehicleProfile.CARRO).size
    val activeName = activePresetOf(vehicle).name

    // Resumo vivo: Combustivel e consumo
    val fuelHead = if (cfg.fuelCostEnabled) "${cfg.fuelType} ${moneyBr(cfg.fuelPricePerUnit)}" else "Desligado no card · ${cfg.fuelType}"
    val fuelSummary = "$fuelHead · ${vehicle.label} ${numBr(cfg.kmPerUnit)} km/$unit"

    // Resumo vivo: Apps e automatico
    val m99 = binding.switchModule99.isChecked
    val mUber = binding.switchModuleUber.isChecked
    val appsTxt = if (BuildConfig.IS_PLAY) {
        when ((if (m99) 1 else 0) + (if (mUber) 1 else 0)) {
            2 -> "2 apps ligados"
            1 -> "1 app ligado"
            else -> "Nenhum app ligado"
        }
    } else {
        listOfNotNull(if (m99) "99" else null, if (mUber) "Uber" else null)
            .joinToString(" e ")
            .ifEmpty { "Nenhum app ligado" }
    }
    val autoAccept = binding.switchAutoAccept.isChecked
    val autoReject = binding.switchAutoReject.isChecked
    val autoTxt = when {
        autoAccept && autoReject -> "Aceita e recusa sozinho"
        autoAccept -> "Aceita sozinho"
        autoReject -> "Só recusa sozinho"
        else -> "Manual"
    }
    val acceptDelay = if (autoAccept || cfg.autoAcceptInterZone) cfg.effectiveAutoAcceptDelaySeconds() else 0
    val rejectDelay = if (autoReject) cfg.effectiveAutoRejectDelaySeconds() else 0
    val delayTxt = formatAppsSummaryDelay(acceptDelay, rejectDelay)
    val dualTxt = if (m99 && mUber) {
        if (binding.switchDualConflictGuard.isChecked) " · trava ativa" else " · sem trava"
    } else ""
    val appsSummary = "$appsTxt · $autoTxt$delayTxt$dualTxt"

    // Resumo vivo: Botao flutuante e card
    val cardTxt = if (binding.switchShowRideBanner.isChecked) {
        val sz = when (cfg.bannerScale) { 0 -> "Compacto"; 2 -> "Grande"; else -> "Normal" }
        "Card $sz (${cfg.bannerAutoHideSeconds} s)"
    } else "Card desligado"
    val bubTxt = if (binding.switchFloatingBtn.isChecked) {
        val sz = when (cfg.floatingButtonSize) { 0 -> "pequeno"; 2 -> "grande"; else -> "médio" }
        "Botão $sz"
    } else "Botão desligado"
    val visualSummary = "$cardTxt · $bubTxt"

    val canUseVoice = AccountGate.canUseVoice(this)
    val isTrialVoice = !AccountGate.isPro(this) && AccountGate.state(this)?.status == "trial"
    val voiceSub = when {
        !canUseVoice -> "Opcional · exclusivo do plano Profissional"
        cfg.voiceCommandsEnabled -> "Ativo · diga Aceitar ou Recusar"
        isTrialVoice -> "Liberado no teste grátis · 100% offline"
        else -> "Desligado · opcional (100% offline)"
    }
    val voiceBadge = when {
        canUseVoice && cfg.voiceCommandsEnabled -> v.badge(if (isTrialVoice) "TESTE" else "PRO", V7.Tone.OK)
        isTrialVoice -> v.badge("TESTE", V7.Tone.PRI)
        else -> v.badge("PRO", V7.Tone.WARN)
    }

    val filtroCard = v.cardOf(
        v.navRow(
            "Propostas",
            "$activeName ativa · $countMoto moto, $countCarro carro",
            v.leadIcon(R.drawable.v7_ic_sliders)
        ) { v7GoAjustesPage(AjustesPage.PROPOSTAS) },
        v.navRow(
            "Combustível e consumo",
            fuelSummary,
            v.leadIcon(R.drawable.v7_ic_fuel, v.cOkSoft, v.cOk)
        ) { v7GoAjustesPage(AjustesPage.COMBUSTIVEL) },
        v.navRow(
            "Apps e automático",
            appsSummary,
            v.leadIcon(R.drawable.v7_ic_bolt, v.cInterSoft, v.cInter)
        ) { v7GoAjustesPage(AjustesPage.APPS) },
        v.navRow(
            "Comando por voz",
            voiceSub,
            if (canUseVoice && cfg.voiceCommandsEnabled) v.leadIcon(R.drawable.v7_ic_mic, v.cOkSoft, v.cOk)
            else v.leadIcon(R.drawable.v7_ic_mic, v.cElev, v.cMuted),
            trailingExtra = voiceBadge
        ) { v7GoAjustesPage(AjustesPage.VOZ) }
    )

    val visualCard = v.cardOf(
        v.switchRow(
            "Modo escuro",
            "Grafite, para rodar à noite.",
            binding.switchDarkTheme,
            lead = v.leadIcon(R.drawable.v7_ic_moon, v.cElev, v.cMuted)
        ),
        v.navRow(
            "Botão flutuante e card",
            visualSummary,
            v.leadIcon(R.drawable.v7_ic_layers)
        ) { v7GoAjustesPage(AjustesPage.VISUAL) }
    )

    val snap = lastSnapshot
    val missing = snap?.let { s ->
        val hasArea = cfg.mapZones.isNotEmpty() || cfg.polygonPoints.size >= 3 || cfg.allowedKeywords.isNotEmpty()
        SetupChecks.healthChecks(s, hasArea, zonesOff = !cfg.zonesEnabled)
            .count { it.level == SetupChecks.Level.BAD || it.level == SetupChecks.Level.WARN }
    } ?: 0
    val permSub = if (missing > 0) {
        "Falta${if (missing > 1) "m" else ""} $missing ajuste${if (missing > 1) "s" else ""} para o filtro funcionar"
    } else "Tudo certo"
    val permBadge = if (missing > 0) {
        v.badge(if (missing == 1) "Falta 1" else "Faltam $missing", V7.Tone.WARN)
    } else null

    val optOn = listOf(
        snap?.notificationsOk ?: SetupChecks.notificationsOk(this),
        snap?.batteryUnrestricted ?: SetupChecks.batteryUnrestricted(this),
        snap?.overlayOk ?: android.provider.Settings.canDrawOverlays(this)
    ).count { it }
    val optSub = when (optOn) {
        3 -> "Notificações, bateria e testar card · tudo liberado"
        0 -> "Notificações, bateria e testar card"
        else -> "Notificações, bateria e testar card · $optOn de 3"
    }

    val appCard = v.cardOf(
        v.navRow(
            "Assistente de permissões",
            permSub,
            if (missing > 0) v.leadIcon(R.drawable.v7_ic_shield, v.cWarnSoft, v.cWarn)
            else v.leadIcon(R.drawable.v7_ic_shield, v.cOkSoft, v.cOk),
            trailingExtra = permBadge
        ) { SetupWizardActivity.open(this) },
        v.navRow(
            "Permissões opcionais",
            optSub,
            v.leadIcon(R.drawable.v7_ic_sliders, v.cElev, v.cMuted)
        ) { v7GoAjustesPage(AjustesPage.PERMISSOES_OPCIONAIS) },
        v.navRow(
            "Novidades",
            "O que mudou na versão ${BuildConfig.VERSION_NAME}",
            v.leadIcon(R.drawable.v7_ic_sparkles)
        ) {
            startActivity(Intent(this, WhatsNewActivity::class.java).apply { putExtra(WhatsNewActivity.EXTRA_FROM_MAIN, true) })
        },
        v.navRow(
            "Voltar à configuração padrão",
            "Propostas e ações automáticas. As zonas não mudam.",
            v.leadIcon(R.drawable.v7_ic_refresh, v.cElev, v.cMuted)
        ) { v7ResetToDefaults() },
        v.navRow(
            "Diagnóstico",
            "Registros e raio-x · só para o suporte",
            v.leadIcon(R.drawable.v7_ic_info, v.cElev, v.cMuted)
        ) { v7GoAjustesPage(AjustesPage.DIAGNOSTICO) }
    )

    val version = v.tv(
        "Ligeirinho ${BuildConfig.VERSION_NAME} · ${getString(R.string.main_subtitle)}",
        12.5f, 400, v.cMuted, tnum = true, gravity = Gravity.CENTER
    ).apply { setPadding(0, v.dp(4), 0, v.dp(4)) }

    val refSub = if (BuildConfig.IS_PLAY) {
        "Convide motoristas e ganhe dias grátis"
    } else {
        "Convide motoristas · ganhe dias grátis ou comissão"
    }
    val communityHubCard = v.cardOf(
        v.navRow(
            "Indique e ganhe",
            refSub,
            v.leadIcon(R.drawable.v7_ic_gift, v.cOkSoft, v.cOk)
        ) { v7GoAjustesPage(AjustesPage.REFERRAL) },
        v.navRow(
            "Comunidade Ligeirinho",
            "Grupos oficiais, suporte e mural de avisos",
            v.leadIcon(R.drawable.v7_ic_sparkles, v.cPrimarySoft, v.cPrimary)
        ) { v7GoAjustesPage(AjustesPage.COMMUNITY) }
    )

    return listOf(
        profileHeroCard(v, cfg),
        v.section("Indicação e comunidade", null, communityHubCard),
        v.section("Filtro e corridas", null, filtroCard),
        v.section("Visual e card", null, visualCard),
        v.section("App e suporte", null, appCard),
        version
    )
}

private fun MainActivity.profileHeroCard(v: V7, cfg: FilterConfig): View {
    val st = AccountGate.state(this)
    val first = st?.firstName.orEmpty().trim()
    val last = st?.lastName.orEmpty().trim()
    val fullName = listOf(first, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Motorista" }
    val email = st?.email?.takeIf { it.isNotBlank() }
    val (planText, planTone) = v7PlanBadge()
    val planIcon = when (planTone) {
        V7.Tone.WARN -> R.drawable.v7_ic_clock
        V7.Tone.BAD -> R.drawable.v7_ic_alert
        else -> R.drawable.v7_ic_crown
    }
    val borderColor = when (planTone) {
        V7.Tone.BAD -> v.cBadBorder
        V7.Tone.WARN -> v.cWarnBorder
        else -> v.cBorder
    }
    val openProfile = { AccountActivity.open(this, locked = false) }

    val avatar = FrameLayout(this).apply {
        background = v.shape(v.cPrimaryFill, 16f)
        addView(
            v.tv(v7Initial(), 19f, 800, Color.WHITE, gravity = Gravity.CENTER),
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)
        )
    }
    val nameRow = v.hbox().apply {
        addView(v.tv(fullName, 16f, 800, v.cText, maxLines = 1), v.lp(WRAP_CONTENT, WRAP_CONTENT))
        if (st?.isAdmin == true) {
            addView(v.badge("Dono", V7.Tone.PRI), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
        }
    }
    val topTexts = v.vbox().apply {
        addView(nameRow)
        if (email != null) {
            addView(v.tv(email, 12.5f, 400, v.cMuted, line = 1.35f, maxLines = 1), v.lp(top = v.dp(2)))
        }
        addView(v.badge(planText, planTone, planIcon, 12f), v.lp(WRAP_CONTENT, WRAP_CONTENT, top = v.dp(7)))
    }
    val topRow = v.hbox().apply {
        setPadding(v.dp(16), v.dp(14), v.dp(16), v.dp(14))
        addView(avatar, v.lp(v.dp(52), v.dp(52)))
        addView(topTexts, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(13)))
        addView(v.icon(R.drawable.v7_ic_chevron_right, 18f, v.cMuted), v.lp(v.dp(18), v.dp(18), start = v.dp(10)))
        contentDescription = "Meu perfil, $fullName, $planText"
        v.pressable(this, 0f, openProfile)
    }

    val vehicle = repository.loadVehicleProfile()
    val unit = FilterConfig.fuelUnit(cfg.fuelType)
    val syncLabel = formatSyncShort(SyncManager.lastSyncAt(this))
    val stripText = SpannableStringBuilder().apply {
        val vehPart = "${vehicle.label} · ${numBr(cfg.kmPerUnit)} km/$unit"
        append(vehPart)
        setSpan(ForegroundColorSpan(v.cText), 0, vehPart.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, vehPart.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        append(" · $syncLabel")
    }
    val strip = v.hbox().apply {
        setBackgroundColor(v.cElev)
        setPadding(v.dp(16), v.dp(10), v.dp(16), v.dp(10))
        addView(v.tv(stripText, 12f, 600, v.cMuted, tnum = true, maxLines = 1), v.lp(0, WRAP_CONTENT, 1f))
        addView(v.tv("Ver perfil", 12f, 700, v.cPrimary), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(8)))
        v.pressable(this, 0f, openProfile)
    }

    return v.card().apply {
        background = v.shape(v.cCard, 20f, borderColor)
        addView(topRow)
        addView(v.divider())
        addView(strip)
    }
}

private fun formatSyncShort(atMs: Long): String {
    if (atMs <= 0L) return "Cópia na conta"
    val diffMin = ((System.currentTimeMillis() - atMs) / 60_000L).coerceAtLeast(0L)
    return when {
        diffMin < 2L -> "Salvo agora"
        diffMin < 60L -> "Salvo há $diffMin min"
        diffMin < 24L * 60L -> "Salvo há ${diffMin / 60L} h"
        else -> "Salvo em " + SimpleDateFormat("dd/MM", Locale.forLanguageTag("pt-BR")).format(Date(atMs))
    }
}

// ---------------------------------------------------------------- propostas

private fun presetSummary(p: ModePreset, zoneName: String?): String = listOfNotNull(
    if (p.filterByHourlyRateEnabled) "R$ ${p.minHourlyRate.toInt()}/h" else "hora livre",
    if (p.filterByPricePerKmEnabled) "${moneyBr(p.minPricePerKm)}/km" else "km livre",
    if (p.filterByPickupDistEnabled) "emb. ${br(p.maxPickupDistanceKm, 1)} km" else "emb. livre",
    if (p.filterByRatingEnabled) "★ ${br(p.minRating, 2)}" else null,
    zoneName?.let { "região $it" }
).joinToString(" · ")

private fun MainActivity.propostasPart(v: V7): View {
    val active = repository.loadVehicleProfile()
    val guide = if (resolvedPresetGuideTab(active) == 1) VehicleProfile.CARRO else VehicleProfile.MOTO
    val countMoto = repository.loadModePresets(VehicleProfile.MOTO).size
    val countCarro = repository.loadModePresets(VehicleProfile.CARRO).size
    fun label(name: String, n: Int): CharSequence = SpannableStringBuilder("$name ").apply {
        val s = length
        append("($n)")
        setSpan(ForegroundColorSpan(v.cMuted), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val seg = v.segmented(
        listOf(label("Moto", countMoto), label("Carro", countCarro)),
        if (guide == VehicleProfile.CARRO) 1 else 0,
        listOf(R.drawable.v7_ic_moto, R.drawable.v7_ic_car)
    ) {
        ajustesPresetGuideTab = it
        renderV7Ajustes()
    }
    val presets = repository.loadModePresets(guide)
    val chosenId = repository.loadActiveModePresetId(guide)
    val zones = repository.loadZonePresets()
    val card = v.card()
    with(v) {
        card.rows(*presets.map { p ->
            val live = guide == active && p.id == chosenId
            val chosen = p.id == chosenId
            val (bg, fg) = when {
                live -> v.cOkSoft to v.cOk
                chosen -> v.cPrimarySoft to v.cPrimary
                else -> v.cElev to v.cMuted
            }
            val titleRow = v.hbox().apply {
                addView(v.tv(p.name, 14.5f, 700, v.cText, line = 1.3f, maxLines = 1), v.lp(WRAP_CONTENT, WRAP_CONTENT))
                if (live) addView(v.badge("Ativa", V7.Tone.OK), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
                else if (chosen) addView(v.badge("Escolhida", V7.Tone.PRI), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
                if (p.custom) addView(v.badge("Sua", V7.Tone.MUT), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
            }
            v.hbox().apply {
                minimumHeight = v.dp(60)
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                addView(v.leadIcon(presetIcon(p.iconKey), bg, fg, size = 44f, radius = 14f, iconSize = 22f))
                val main = v.vbox()
                main.addView(titleRow)
                main.addView(v.tv(presetSummary(p, zones.firstOrNull { it.id == p.linkedZonePresetId }?.name), 12.5f, 400, v.cMuted, line = 1.4f, tnum = true), v.lp(top = v.dp(2)))
                addView(main, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(12)))
                addView(v.icon(R.drawable.v7_ic_chevron_right, 18f, v.cMuted), v.lp(v.dp(18), v.dp(18), start = v.dp(12)))
                contentDescription = p.name
                v.pressable(this, 0f) { v7PresetEditor(guide, p.id) }
            }
        }.toTypedArray())
    }
    val add = v.button("Nova proposta", V7.Btn.TONAL, iconRes = R.drawable.v7_ic_plus) { v7NewPreset(guide) }
    val hint = v.hint("“Escolhida” é a que entra quando você troca para ${if (guide == VehicleProfile.MOTO) "a moto" else "o carro"}. Toque numa proposta para ajustar os valores.")
    return v.stack(8f, v.secHeader("Suas propostas"), seg, card, add, hint)
}

// --------------------------------------------------------------- combustivel

private fun MainActivity.fuelSection(v: V7, cfg: FilterConfig): View {
    val vehicle = repository.loadVehicleProfile()
    val motoFuel = if (vehicle == VehicleProfile.MOTO) {
        ConfigRepository.VehicleFuelConfig(cfg.fuelType, cfg.fuelPricePerUnit, cfg.kmPerUnit)
    } else {
        repository.loadVehicleFuel(VehicleProfile.MOTO)
    }
    val carroFuel = if (vehicle == VehicleProfile.CARRO) {
        ConfigRepository.VehicleFuelConfig(cfg.fuelType, cfg.fuelPricePerUnit, cfg.kmPerUnit)
    } else {
        repository.loadVehicleFuel(VehicleProfile.CARRO)
    }
    val unit = FilterConfig.fuelUnit(cfg.fuelType)
    val unitLong = when (cfg.fuelType) { FilterConfig.FUEL_GNV -> "m³"; FilterConfig.FUEL_ELETRICO -> "kWh"; else -> "litro" }
    val motoUnit = FilterConfig.fuelUnit(motoFuel.fuelType)
    val carroUnit = FilterConfig.fuelUnit(carroFuel.fuelType)
    val example = 6.7 / cfg.kmPerUnit.coerceAtLeast(0.1) * cfg.fuelPricePerUnit

    fun editKm(target: VehicleProfile, targetFuel: ConfigRepository.VehicleFuelConfig) {
        val targetUnit = FilterConfig.fuelUnit(targetFuel.fuelType)
        val targetUnitLong = when (targetFuel.fuelType) {
            FilterConfig.FUEL_GNV -> "m³"
            FilterConfig.FUEL_ELETRICO -> "kWh"
            else -> "litro"
        }
        v7Keypad(KeypadSpec(
            if (target == VehicleProfile.MOTO) "Consumo da moto" else "Consumo do carro",
            "Quantos km faz com 1 $targetUnitLong (${targetFuel.fuelType})", "", "km/$targetUnit", 1, 1.0, 99.0,
            if (target == VehicleProfile.MOTO) listOf(30.0, 35.0, 40.0, 47.0) else listOf(8.0, 10.0, 12.0, 14.0),
            targetFuel.kmPerUnit
        )) { x ->
            if (target == repository.loadVehicleProfile()) {
                v7SetNumber(binding.edtKmPerUnit, x, 1)
            } else {
                repository.saveVehicleKmPerUnit(target, x)
                scheduleV7Render()
            }
        }
    }

    val fuelCard = v.card()
    with(v) {
        fuelCard.rows(
            v.switchRow("Mostrar gasto e lucro no card", "Ex.: “R$ 1,20 de gasolina · Lucro R$ 17,70”.", binding.switchFuelEnabled),
            v.vbox().apply {
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                addView(v.tv("Tipo (${vehicle.label})", 14.5f, 700, v.cText, line = 1.3f))
                addView(v.chipsWrap(FilterConfig.FUEL_TYPES.map { t ->
                    v.chip(t, cfg.fuelType == t) {
                        currentFuelType = t
                        repository.saveVehicleFuelType(vehicle, t)
                        saveConfigFromUi(silent = true)
                        scheduleV7Render()
                    }
                }), v.lp(top = v.dp(10)))
            },
            v.valueRow("Preço por $unitLong (${vehicle.label})", cfg.fuelType, moneyBr(cfg.fuelPricePerUnit)) {
                v7Keypad(KeypadSpec("Preço por $unitLong", "${cfg.fuelType} (${vehicle.label})", "R$", "", 2, 0.3, 20.0, listOf(5.89, 6.29, 6.49, 6.99), cfg.fuelPricePerUnit)) {
                    repository.saveVehicleFuelPrice(vehicle, it)
                    v7SetNumber(binding.edtFuelPrice, it, 2)
                }
            },
            v.valueRow(
                "Consumo da moto",
                "${motoFuel.fuelType} · ${moneyBr(motoFuel.fuelPricePerUnit)}/$motoUnit",
                "${numBr(motoFuel.kmPerUnit)} km/$motoUnit",
                lead = v.leadIcon(R.drawable.v7_ic_moto)
            ) { editKm(VehicleProfile.MOTO, motoFuel) },
            v.valueRow(
                "Consumo do carro",
                "${carroFuel.fuelType} · ${moneyBr(carroFuel.fuelPricePerUnit)}/$carroUnit",
                "${numBr(carroFuel.kmPerUnit)} km/$carroUnit",
                lead = v.leadIcon(R.drawable.v7_ic_car)
            ) { editKm(VehicleProfile.CARRO, carroFuel) },
            v.hbox().apply {
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                addView(v.note(SpannableStringBuilder("Exemplo em 6,7 km de ${if (vehicle == VehicleProfile.MOTO) "moto" else "carro"}: ").apply {
                    val s = length
                    append(moneyBr(example))
                    setSpan(ForegroundColorSpan(v.cText), s, length, 0)
                    setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), s, length, 0)
                    append(" de ${FilterConfig.fuelNoun(cfg.fuelType)}. Moto e Carro guardam tipo, preço e consumo separados.")
                }), v.lp())
            }
        )
    }
    return v.section("Combustível", null, fuelCard)
}

// -------------------------------------------------------- apps e automatico

private fun MainActivity.appsAndAutoParts(v: V7, cfg: FilterConfig): List<View?> {
    val snap = lastSnapshot
    val m99 = binding.switchModule99.isChecked
    val mUber = binding.switchModuleUber.isChecked
    val touchOk = snap != null && snap.daemonAlive && !snap.lastTapRefused
    val (touchSub, touchBtn) = when {
        touchOk -> "Liberado. O app consegue tocar em Aceitar e Recusar." to null
        snap != null && snap.daemonAlive && snap.lastTapRefused -> "O toque foi recusado. Toque em Resolver." to "Resolver"
        snap != null && snap.adbPaired -> "Pareado. Toque em Ligar para ativar." to "Ligar"
        else -> "Libere uma vez para o app tocar na Uber." to "Liberar"
    }
    val appsCard = v.card()
    with(v) {
        appsCard.rows(
            v.switchRow("99 Motorista", "Lê as corridas da 99, inclusive Negocia.", binding.switchModule99),
            v.switchRow("Uber Driver", "Lê as corridas da Uber.", binding.switchModuleUber),
            if (mUber) {
                v.row(
                    "Toque automático na Uber",
                    touchSub,
                    if (touchBtn == null) v.badge("Liberado", V7.Tone.OK, R.drawable.v7_ic_check, 14f)
                    else v.button(touchBtn, V7.Btn.PRIMARY, small = true) { binding.btnStandaloneAdb.performClick() }
                )
            } else null,
            v.row(
                "OCR adaptativo (Uber e 99) · ${cfg.vehicleProfile.label}",
                "Ajusta a escala e tenta uma segunda leitura quando necessário. Desligue para usar o OCR original.",
                v.newSwitch(cfg.adaptiveDriverOcrEnabled) { checked ->
                    val current = repository.load()
                    if (!cfg.sameVehicleSession(current)) return@newSwitch
                    val updated = current.copy(adaptiveDriverOcrEnabled = checked)
                    repository.save(updated)
                    scheduleV7Render()
                }
            )
        )
    }

    val dualSection = if (m99 && mUber) {
        v.section(getString(R.string.main_dual_title), null, dualAppsCard(v, cfg))
    } else null

    val routeAction = cfg.effectiveTrafficRouteAction()
    val routeMarginMeters = cfg.effectiveTrafficRouteMarginMeters()
    val timeAction = cfg.effectiveTrafficTimeAction()
    val timeMarginMinutes = cfg.effectiveTrafficTimeMarginMinutes()

    val trafficCard = v.card()
    with(v) {
        trafficCard.rows(
            trafficControlBlock(
                v = v,
                title = "Rota real (distância)",
                subtitle = "Confere km reais, passarela, barreira e se o trajeto sai da área.",
                selectedAction = routeAction,
                actionHint = trafficRouteActionHint(routeAction),
                onSelectAction = { action ->
                    currentTrafficRouteAction = action
                    v7SetSwitchQuiet(binding.switchTrafficCheck, action != FilterConfig.TRAFFIC_ACTION_ACCEPT)
                    saveConfigFromUi(silent = true)
                    scheduleV7Render()
                },
                marginSubtitle = "Diferença acima do que o app promete para considerar rota pior",
                marginValue = routeMarginMeters,
                marginMin = FilterConfig.TRAFFIC_ROUTE_MARGIN_MIN_METERS,
                marginMax = FilterConfig.TRAFFIC_ROUTE_MARGIN_MAX_METERS,
                marginStep = FilterConfig.TRAFFIC_ROUTE_MARGIN_STEP_METERS,
                formatMargin = ::formatRouteMarginMeters,
                onMarginChanged = { meters ->
                    currentTrafficRouteMarginMeters = FilterConfig.clampTrafficRouteMarginMeters(meters)
                    saveConfigFromUi(silent = true)
                    scheduleV7Render()
                }
            ),
            trafficControlBlock(
                v = v,
                title = "Trânsito (tempo)",
                subtitle = "Recalcula o R$/h e avalia atraso no trânsito de carro. Na Moto vem em Aceitar; no Carro vem em Decidir.",
                selectedAction = timeAction,
                actionHint = trafficTimeActionHint(timeAction),
                onSelectAction = { action ->
                    currentTrafficTimeAction = action
                    v7SetSwitchQuiet(binding.switchTrafficTimeCheck, action != FilterConfig.TRAFFIC_ACTION_ACCEPT)
                    saveConfigFromUi(silent = true)
                    scheduleV7Render()
                },
                marginSubtitle = "Atraso no trânsito acima do previsto para considerar tempo ruim",
                marginValue = timeMarginMinutes,
                marginMin = FilterConfig.TRAFFIC_TIME_MARGIN_MIN_MINUTES,
                marginMax = FilterConfig.TRAFFIC_TIME_MARGIN_MAX_MINUTES,
                marginStep = FilterConfig.TRAFFIC_TIME_MARGIN_STEP_MINUTES,
                formatMargin = ::formatTimeMarginMinutes,
                onMarginChanged = { minutes ->
                    currentTrafficTimeMarginMinutes = FilterConfig.clampTrafficTimeMarginMinutes(minutes)
                    saveConfigFromUi(silent = true)
                    scheduleV7Render()
                }
            ),
            if (cfg.needsTrafficCheck()) {
                v.valueRow(
                    "KM mínimo para verificar",
                    "0 km = verifica todas. Acima de 0, só verifica a partir desse km total (Av. Brasil, passarela e BRT sempre verificam).",
                    if (cfg.trafficMinTotalKm <= 0.0) "Todas (0 km)" else "≥ ${br(cfg.trafficMinTotalKm, 1)} km"
                ) {
                    v7Keypad(KeypadSpec("KM mínimo para verificar", "0 = verifica todas as corridas (busca + viagem).", "", "km", 1, 0.0, 50.0, listOf(0.0, 2.0, 3.0, 4.0, 6.0, 8.0), cfg.trafficMinTotalKm)) {
                        v7SetNumber(binding.edtTrafficMinKm, it, 1)
                        v7Toast(if (it <= 0.0) "Verificação ativa em todas as corridas (0 km)" else "Verificação a partir de ${br(it, 1)} km")
                    }
                }
            } else null
        )
    }

    val showAcceptDelay = binding.switchAutoAccept.isChecked || cfg.autoAcceptInterZone
    val showRejectDelay = binding.switchAutoReject.isChecked
    val acceptDelaySec = cfg.effectiveAutoAcceptDelaySeconds()
    val rejectDelaySec = cfg.effectiveAutoRejectDelaySeconds()
    val autoCard = v.card()
    with(v) {
        autoCard.rows(
            v.switchRow("Aceitar sozinho as corridas boas", "Só vale com a área desenhada no mapa.", binding.switchAutoAccept),
            if (showAcceptDelay) {
                autoActionDelayControlBlock(
                    v = v,
                    title = "Tempo antes de aceitar",
                    subtitle = "Rápido (padrão) ou espere até 7 s para dar tempo de recusar na mão se quiser.",
                    delaySeconds = acceptDelaySec,
                    accent = v.cOk,
                    accentSoft = v.cOkSoft,
                    accentBorder = v.cOkBorder,
                    onChanged = { sec ->
                        val clamped = FilterConfig.clampAutoActionDelaySeconds(sec)
                        currentAutoAcceptDelaySeconds = clamped
                        saveConfigFromUi(silent = true)
                        scheduleV7Render()
                        v7Toast(
                            if (clamped == 0) "Tempo antes de aceitar: Rápido (padrão)"
                            else "Tempo antes de aceitar: $clamped s"
                        )
                    }
                )
            } else null,
            v.switchRow("Recusar sozinho as corridas ruins", null, binding.switchAutoReject),
            if (showRejectDelay) {
                autoActionDelayControlBlock(
                    v = v,
                    title = "Tempo antes de recusar",
                    subtitle = "Rápido (padrão) ou espere até 7 s para dar tempo de aceitar na mão se mudar de ideia.",
                    delaySeconds = rejectDelaySec,
                    accent = v.cBad,
                    accentSoft = v.cBadSoft,
                    accentBorder = v.cBadBorder,
                    onChanged = { sec ->
                        val clamped = FilterConfig.clampAutoActionDelaySeconds(sec)
                        currentAutoRejectDelaySeconds = clamped
                        saveConfigFromUi(silent = true)
                        scheduleV7Render()
                        v7Toast(
                            if (clamped == 0) "Tempo antes de recusar: Rápido (padrão)"
                            else "Tempo antes de recusar: $clamped s"
                        )
                    }
                )
            } else null,
            v.switchRow("Recusar automaticamente corrida incerta", "Desligado: mostra “Você decide” como hoje. Ligado: recusa quando o endereço ou leitura ficar incerto.", binding.switchRejectUncertain),
            if (m99) v.switchRow("Tocar em “Continuar” sozinho (99)", null, binding.switchAutoContinue) else null,
            v.switchRow("Esperar um instante antes de tocar", "Toque com jeito de gente, não de robô.", binding.switchHumanDelay)
        )
    }
    val betaSection = buildBetaSettingsSection(v)
    return listOf(
        v.section("Apps de corrida", null, appsCard),
        dualSection,
        v.section("Rota real e trânsito", null, trafficCard),
        v.section("Ações automáticas", null, autoCard),
        betaSection
    )
}

/**
 * Secao de leitura somente observacao para outras plataformas (selo BETA no card):
 * - Disponivel em ambas as versoes (sideload e Google Play) por nunca executar toques.
 * - Ligada por padrao com as 7 plataformas independentes ativas para teste imediato.
 */
private fun MainActivity.buildBetaSettingsSection(v: V7): View? {
    val vehicle = repository.loadVehicleProfile()
    val readerSettings = PlatformReaderSettings(this, vehicle)
    if (!readerSettings.isAvailableInBuild) return null

    val masterOn = readerSettings.isMasterEnabled()
    val registry = PlatformProfileRegistry.default()
    val allProfiles = registry.allProfiles()

    val card = v.card()
    val rows = mutableListOf<View?>()
    rows += v.hbox().apply {
        setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
        addView(
            v.note(
                "Selecione os apps que usa. O Ligeirinho identifica o app na tela e mostra as ofertas BETA sem aceitar nem recusar. Uber e 99 têm prioridade."
            ),
            v.lp()
        )
    }
    rows += v.row(
        "Leitura de outras plataformas",
        if (masterOn) "Ativa por padrão. Desmarque os apps que não usa." else "Desligada (zero consumo de memória ou OCR).",
        v.newSwitch(masterOn) { checked ->
            readerSettings.setMasterEnabled(checked)
            scheduleV7Render()
        }
    )
    if (masterOn) {
        for (profile in allProfiles) {
            val domainTxt = when (profile.domain) {
                OfferDomain.FOOD_DELIVERY -> "Somente leitura · entrega"
                OfferDomain.PARCEL_DELIVERY -> "Somente leitura · pacote"
                OfferDomain.PASSENGER_RIDE -> "Somente leitura · corridas"
            }
            rows += v.row(
                profile.displayName,
                domainTxt,
                v.newSwitch(readerSettings.isPlatformEnabled(profile.platformId)) { checked ->
                    readerSettings.setPlatformEnabled(profile.platformId, checked)
                    scheduleV7Render()
                }
            )
        }
        for (modality in DriverFallbackModality.entries) {
            rows += v.row(
                modality.displayName,
                "Somente leitura · dentro do app ${modality.parentApp}",
                v.newSwitch(readerSettings.isFallbackModalityEnabled(modality)) { checked ->
                    readerSettings.setFallbackModalityEnabled(modality, checked)
                    scheduleV7Render()
                }
            )
        }
        val customRegional = readerSettings.getCustomRegionalBindings()
        for (binding in customRegional) {
            val familyLabel = if (binding.familyPlatformId == PlatformId.MACHINE_WL) "Machine" else "Fábrica 704"
            rows += v.row(
                binding.exactPackage,
                "App regional · $familyLabel (somente leitura)",
                v.button("Remover", V7.Btn.DANGER, small = true) {
                    readerSettings.removeCustomRegionalPackage(binding.exactPackage)
                    scheduleV7Render()
                }
            )
        }
        rows += v.row(
            "Adicionar app regional",
            "Escolha outro app Machine ou Fábrica 704 instalado no celular.",
            v.button("Adicionar", V7.Btn.TONAL, small = true) {
                showAddRegionalAppDialog(readerSettings)
            }
        )
    }
    with(v) { card.rows(*rows.toTypedArray()) }
    return v.section("Outras plataformas (BETA) · ${vehicle.label}", null, card)
}

private fun MainActivity.showAddRegionalAppDialog(readerSettings: PlatformReaderSettings) {
    val container = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        val pad = (resources.displayMetrics.density * 20).toInt()
        setPadding(pad, (resources.displayMetrics.density * 12).toInt(), pad, 0)
    }
    val input = android.widget.EditText(this).apply {
        hint = "Ex.: br.com.suacooperativa.motorista"
        isSingleLine = true
    }
    val lastPkg = PlatformReaderSettings.getLastExternalPackage(this)
    if (!lastPkg.isNullOrBlank()) {
        val fillBtn = com.google.android.material.button.MaterialButton(
            this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "Usar último aberto: $lastPkg"
            isAllCaps = false
            setOnClickListener { input.setText(lastPkg) }
        }
        container.addView(fillBtn)
    }
    container.addView(input)
    val familyGroup = android.widget.RadioGroup(this).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        setPadding(0, (resources.displayMetrics.density * 10).toInt(), 0, 0)
    }
    val rbMachine = android.widget.RadioButton(this).apply {
        id = android.view.View.generateViewId()
        text = "Machine"
        isChecked = true
    }
    val rb704 = android.widget.RadioButton(this).apply {
        id = android.view.View.generateViewId()
        text = "Fábrica 704"
    }
    familyGroup.addView(rbMachine)
    familyGroup.addView(rb704)
    container.addView(familyGroup)

    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setTitle("Adicionar app regional")
        .setMessage("Modo somente leitura (BETA). Não aceita Uber, 99 nem apps do sistema.")
        .setView(container)
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Salvar") { _, _ ->
            val pkg = input.text?.toString().orEmpty().trim()
            val family = if (rb704.isChecked) PlatformId.FABRICA704_WL else PlatformId.MACHINE_WL
            val ok = readerSettings.addCustomRegionalPackage(pkg, family, packageName)
            if (ok) {
                v7Toast("App regional adicionado")
                scheduleV7Render()
            } else {
                v7Toast("Pacote inválido, já cadastrado ou protegido")
            }
        }
        .show()
}

// ------------------------------------------------ controles de rota e transito

internal fun formatAutoActionDelay(seconds: Int): String {
    val clamped = FilterConfig.clampAutoActionDelaySeconds(seconds)
    return if (clamped == 0) "Rápido" else "$clamped s"
}

internal fun formatAppsSummaryDelay(acceptDelaySec: Int, rejectDelaySec: Int): String {
    val a = FilterConfig.clampAutoActionDelaySeconds(acceptDelaySec)
    val r = FilterConfig.clampAutoActionDelaySeconds(rejectDelaySec)
    return when {
        a > 0 && r > 0 && a == r -> " · atraso $a s"
        a > 0 && r > 0 -> " · $a s/$r s"
        a > 0 -> " · aceite $a s"
        r > 0 -> " · recusa $r s"
        else -> ""
    }
}

/**
 * Controle stepper/slider V7 (0 = Rápido, 1..7 s) para atraso configurável antes de auto-aceite ou auto-recusa.
 */
internal fun autoActionDelayControlBlock(
    v: V7,
    title: String,
    subtitle: String,
    delaySeconds: Int,
    accent: Int,
    accentSoft: Int,
    accentBorder: Int,
    onChanged: (Int) -> Unit
): LinearLayout {
    val minSec = FilterConfig.AUTO_ACTION_DELAY_MIN_SECONDS
    val maxSec = FilterConfig.AUTO_ACTION_DELAY_MAX_SECONDS
    var currentVal = FilterConfig.clampAutoActionDelaySeconds(delaySeconds)
    var committedVal = currentVal

    return v.vbox().apply {
        setPadding(v.dp(16), v.dp(10), v.dp(16), v.dp(14))
        val box = v.vbox().apply {
            setPadding(v.dp(12), v.dp(10), v.dp(12), v.dp(10))
            background = v.shape(v.cElev, 14f, v.cBorder)
        }
        val valTv = v.tv(formatAutoActionDelay(currentVal), 14f, 800, accent, tnum = true, maxLines = 1, gravity = Gravity.CENTER).apply {
            minWidth = v.dp(74)
            minimumWidth = v.dp(74)
            height = v.dp(36)
            setPadding(v.dp(10), 0, v.dp(10), 0)
            background = v.shape(accentSoft, 10f, accentBorder)
        }
        lateinit var minusBtn: FrameLayout
        lateinit var plusBtn: FrameLayout
        lateinit var seekBar: SeekBar

        fun refreshState(next: Int) {
            currentVal = next.coerceIn(minSec, maxSec)
            valTv.text = formatAutoActionDelay(currentVal)
            val canMinus = currentVal > minSec
            val canPlus = currentVal < maxSec
            minusBtn.isEnabled = canMinus
            minusBtn.alpha = if (canMinus) 1f else 0.35f
            plusBtn.isEnabled = canPlus
            plusBtn.alpha = if (canPlus) 1f else 0.35f
        }

        fun stepBtn(glyph: String, desc: String, delta: Int): FrameLayout = FrameLayout(v.ctx).apply {
            background = v.shape(v.cCard, 10f, v.cBorder)
            addView(
                v.tv(glyph, 18f, 700, v.cText, tnum = true, gravity = Gravity.CENTER),
                FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)
            )
            contentDescription = desc
            v.pressable(this, 10f) {
                val next = (currentVal + delta).coerceIn(minSec, maxSec)
                if (next != currentVal) {
                    refreshState(next)
                    seekBar.progress = next - minSec
                    committedVal = next
                    onChanged(next)
                }
            }
        }

        minusBtn = stepBtn("−", "Diminuir $title", -1)
        plusBtn = stepBtn("+", "Aumentar $title", 1)

        val topRow = v.hbox().apply {
            val labelBox = v.vbox().apply {
                addView(v.tv(title, 13.5f, 700, v.cText, line = 1.25f))
            }
            addView(labelBox, v.lp(0, WRAP_CONTENT, 1f, end = v.dp(8)))
            addView(minusBtn, v.lp(v.dp(36), v.dp(36)))
            addView(valTv, v.lp(WRAP_CONTENT, v.dp(36), start = v.dp(6), end = v.dp(6)))
            addView(plusBtn, v.lp(v.dp(36), v.dp(36)))
        }
        box.addView(topRow)
        box.addView(v.tv(subtitle, 12f, 400, v.cMuted, line = 1.35f), v.lp(top = v.dp(4)))

        seekBar = SeekBar(v.ctx).apply {
            max = maxSec - minSec
            progress = currentVal - minSec
            setPadding(v.dp(10), v.dp(4), v.dp(10), v.dp(4))
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(v.cTrack)
            splitTrack = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        refreshState(minSec + p)
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) = Unit

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    val finalVal = (minSec + (sb?.progress ?: 0)).coerceIn(minSec, maxSec)
                    refreshState(finalVal)
                    if (finalVal != committedVal) {
                        committedVal = finalVal
                        onChanged(finalVal)
                    }
                }
            })
        }
        refreshState(currentVal)
        box.addView(seekBar, v.lp(MATCH_PARENT, WRAP_CONTENT, top = v.dp(6)))

        val boundsRow = v.hbox().apply {
            setPadding(v.dp(4), 0, v.dp(4), 0)
            addView(v.tv(formatAutoActionDelay(minSec), 11.5f, 600, v.cMuted, tnum = true), v.lp(0, WRAP_CONTENT, 1f))
            addView(v.tv(formatAutoActionDelay(maxSec), 11.5f, 600, v.cMuted, tnum = true, gravity = Gravity.END), v.lp(WRAP_CONTENT, WRAP_CONTENT))
        }
        box.addView(boundsRow, v.lp(top = v.dp(2)))

        addView(box)
    }
}

internal fun formatRouteMarginMeters(meters: Int): String {
    val clamped = FilterConfig.clampTrafficRouteMarginMeters(meters)
    return if (clamped < 1000) "$clamped m" else "${br(clamped / 1000.0, 1)} km"
}

internal fun formatTimeMarginMinutes(minutes: Int): String {
    val clamped = FilterConfig.clampTrafficTimeMarginMinutes(minutes)
    return "+$clamped min"
}

internal fun trafficActionLabel(action: String): String = when (FilterConfig.normalizeTrafficAction(action)) {
    FilterConfig.TRAFFIC_ACTION_REJECT -> "Recusar"
    FilterConfig.TRAFFIC_ACTION_ACCEPT -> "Aceitar"
    else -> "Decidir"
}

internal fun trafficActionTone(action: String): V7.Tone = when (FilterConfig.normalizeTrafficAction(action)) {
    FilterConfig.TRAFFIC_ACTION_REJECT -> V7.Tone.BAD
    FilterConfig.TRAFFIC_ACTION_ACCEPT -> V7.Tone.OK
    else -> V7.Tone.WARN
}

internal fun trafficRouteActionHint(action: String): String = when (FilterConfig.normalizeTrafficAction(action)) {
    FilterConfig.TRAFFIC_ACTION_REJECT -> "Recusa automaticamente quando a rota real passar da margem."
    FilterConfig.TRAFFIC_ACTION_ACCEPT -> "Não barra pela distância real da rota."
    else -> "Mostra “Você decide” no card quando a rota real passar da margem."
}

internal fun trafficTimeActionHint(action: String): String = when (FilterConfig.normalizeTrafficAction(action)) {
    FilterConfig.TRAFFIC_ACTION_REJECT -> "Recusa automaticamente quando o trânsito passar da margem."
    FilterConfig.TRAFFIC_ACTION_ACCEPT -> "Não barra pelo tempo com trânsito."
    else -> "Mostra “Você decide” no card quando o trânsito passar da margem."
}

/**
 * Controle segmentado de 3 niveis (Recusar | Decidir | Aceitar) com cor semantica V7
 * (vermelho para Recusar, ambar para Decidir, verde para Aceitar) em tema claro e escuro.
 */
internal fun trafficActionSegmented(
    v: V7,
    selectedAction: String,
    onSelect: (String) -> Unit
): LinearLayout {
    val normalized = FilterConfig.normalizeTrafficAction(selectedAction)
    val options = listOf(
        Triple(FilterConfig.TRAFFIC_ACTION_REJECT, "Recusar", Triple(v.cBadSoft, v.cBad, v.cBadBorder)),
        Triple(FilterConfig.TRAFFIC_ACTION_DECIDE, "Decidir", Triple(v.cWarnSoft, v.cWarn, v.cWarnBorder)),
        Triple(FilterConfig.TRAFFIC_ACTION_ACCEPT, "Aceitar", Triple(v.cOkSoft, v.cOk, v.cOkBorder))
    )
    return v.hbox().apply {
        setPadding(v.dp(4), v.dp(4), v.dp(4), v.dp(4))
        background = v.shape(v.cElev, 14f, v.cBorder)
        options.forEachIndexed { i, (action, label, colors) ->
            val on = action == normalized
            val (bgTint, fgTint, borderTint) = colors
            val fg = if (on) fgTint else v.cMuted
            val cell = v.hbox().apply {
                gravity = Gravity.CENTER
                minimumHeight = v.dp(40)
                setPadding(v.dp(6), v.dp(4), v.dp(6), v.dp(4))
                background = if (on) v.shape(bgTint, 10f, borderTint, 1.5f) else null
                addView(v.tv(label, 13f, if (on) 800 else 700, fg, line = 1.15f, maxLines = 1, gravity = Gravity.CENTER))
                contentDescription = label
                isSelected = on
                v.pressable(this, 10f) { if (!on) onSelect(action) }
            }
            addView(cell, v.lp(0, MATCH_PARENT, 1f, start = if (i > 0) v.dp(4) else 0))
        }
    }
}

/**
 * Bloco completo (3 niveis + stepper/slider de margem quando != Aceitar) reutilizado em Ajustes e Propostas.
 */
internal fun trafficControlBlock(
    v: V7,
    title: String,
    subtitle: String?,
    selectedAction: String,
    actionHint: String? = null,
    onSelectAction: (String) -> Unit,
    marginSubtitle: String,
    marginValue: Int,
    marginMin: Int,
    marginMax: Int,
    marginStep: Int,
    formatMargin: (Int) -> String,
    onMarginChanged: (Int) -> Unit
): LinearLayout {
    val norm = FilterConfig.normalizeTrafficAction(selectedAction)
    val showMargin = norm != FilterConfig.TRAFFIC_ACTION_ACCEPT
    val accent = when (norm) {
        FilterConfig.TRAFFIC_ACTION_REJECT -> v.cBad
        FilterConfig.TRAFFIC_ACTION_ACCEPT -> v.cOk
        else -> v.cWarn
    }
    val accentSoft = when (norm) {
        FilterConfig.TRAFFIC_ACTION_REJECT -> v.cBadSoft
        FilterConfig.TRAFFIC_ACTION_ACCEPT -> v.cOkSoft
        else -> v.cWarnSoft
    }
    val accentBorder = when (norm) {
        FilterConfig.TRAFFIC_ACTION_REJECT -> v.cBadBorder
        FilterConfig.TRAFFIC_ACTION_ACCEPT -> v.cOkBorder
        else -> v.cWarnBorder
    }

    return v.vbox().apply {
        setPadding(v.dp(16), v.dp(14), v.dp(16), v.dp(14))
        addView(v.tv(title, 14.5f, 700, v.cText, line = 1.3f))
        if (!subtitle.isNullOrBlank()) {
            addView(v.tv(subtitle, 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(2)))
        }
        addView(trafficActionSegmented(v, norm, onSelectAction), v.lp(top = v.dp(10)))
        if (!actionHint.isNullOrBlank()) {
            addView(v.tv(actionHint, 12f, 600, if (showMargin) accent else v.cMuted, line = 1.35f), v.lp(top = v.dp(8)))
        }
        if (showMargin) {
            val steps = ((marginMax - marginMin) / marginStep).coerceAtLeast(1)
            var currentVal = marginValue.coerceIn(marginMin, marginMax)
            val marginBox = v.vbox().apply {
                setPadding(v.dp(12), v.dp(10), v.dp(12), v.dp(10))
                background = v.shape(v.cElev, 14f, v.cBorder)
            }
            val valTv = v.tv(formatMargin(currentVal), 14f, 800, accent, tnum = true, maxLines = 1, gravity = Gravity.CENTER).apply {
                minWidth = v.dp(74)
                minimumWidth = v.dp(74)
                height = v.dp(36)
                setPadding(v.dp(10), 0, v.dp(10), 0)
                background = v.shape(accentSoft, 10f, accentBorder)
            }
            lateinit var minusBtn: FrameLayout
            lateinit var plusBtn: FrameLayout
            lateinit var seekBar: SeekBar

            fun refreshStepperState(next: Int) {
                currentVal = next.coerceIn(marginMin, marginMax)
                valTv.text = formatMargin(currentVal)
                val canMinus = currentVal > marginMin
                val canPlus = currentVal < marginMax
                minusBtn.isEnabled = canMinus
                minusBtn.alpha = if (canMinus) 1f else 0.35f
                plusBtn.isEnabled = canPlus
                plusBtn.alpha = if (canPlus) 1f else 0.35f
            }

            fun stepBtn(glyph: String, desc: String, delta: Int): FrameLayout = FrameLayout(v.ctx).apply {
                background = v.shape(v.cCard, 10f, v.cBorder)
                addView(
                    v.tv(glyph, 18f, 700, v.cText, tnum = true, gravity = Gravity.CENTER),
                    FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)
                )
                contentDescription = desc
                v.pressable(this, 10f) {
                    val next = (currentVal + delta).coerceIn(marginMin, marginMax)
                    if (next != currentVal) {
                        refreshStepperState(next)
                        seekBar.progress = ((next - marginMin + marginStep / 2) / marginStep).coerceIn(0, steps)
                        onMarginChanged(next)
                    }
                }
            }

            minusBtn = stepBtn("−", "Diminuir margem", -marginStep)
            plusBtn = stepBtn("+", "Aumentar margem", marginStep)

            val topRow = v.hbox().apply {
                val labelBox = v.vbox().apply {
                    addView(v.tv("Margem de erro", 13.5f, 700, v.cText, line = 1.25f))
                }
                addView(labelBox, v.lp(0, WRAP_CONTENT, 1f, end = v.dp(8)))
                addView(minusBtn, v.lp(v.dp(36), v.dp(36)))
                addView(valTv, v.lp(WRAP_CONTENT, v.dp(36), start = v.dp(6), end = v.dp(6)))
                addView(plusBtn, v.lp(v.dp(36), v.dp(36)))
            }
            marginBox.addView(topRow)
            marginBox.addView(v.tv(marginSubtitle, 12f, 400, v.cMuted, line = 1.35f), v.lp(top = v.dp(4)))

            seekBar = SeekBar(v.ctx).apply {
                max = steps
                progress = ((currentVal - marginMin + marginStep / 2) / marginStep).coerceIn(0, steps)
                setPadding(v.dp(10), v.dp(4), v.dp(10), v.dp(4))
                progressTintList = ColorStateList.valueOf(accent)
                thumbTintList = ColorStateList.valueOf(accent)
                progressBackgroundTintList = ColorStateList.valueOf(v.cTrack)
                splitTrack = false
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) {
                            refreshStepperState(marginMin + p * marginStep)
                        }
                    }

                    override fun onStartTrackingTouch(sb: SeekBar?) = Unit

                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        val finalVal = (marginMin + (sb?.progress ?: 0) * marginStep).coerceIn(marginMin, marginMax)
                        refreshStepperState(finalVal)
                        onMarginChanged(finalVal)
                    }
                })
            }
            refreshStepperState(currentVal)
            marginBox.addView(seekBar, v.lp(MATCH_PARENT, WRAP_CONTENT, top = v.dp(6)))

            val boundsRow = v.hbox().apply {
                setPadding(v.dp(4), 0, v.dp(4), 0)
                addView(v.tv(formatMargin(marginMin), 11.5f, 600, v.cMuted, tnum = true), v.lp(0, WRAP_CONTENT, 1f))
                addView(v.tv(formatMargin(marginMax), 11.5f, 600, v.cMuted, tnum = true, gravity = Gravity.END), v.lp(WRAP_CONTENT, WRAP_CONTENT))
            }
            marginBox.addView(boundsRow, v.lp(top = v.dp(2)))

            addView(marginBox, v.lp(top = v.dp(10)))
        }
    }
}

// -------------------------------------------------------- permissoes opcionais

private fun MainActivity.optionalPermsParts(v: V7): List<View?> {
    val snap = lastSnapshot
    val notifOk = snap?.notificationsOk ?: SetupChecks.notificationsOk(this)
    val batteryOk = snap?.batteryUnrestricted ?: SetupChecks.batteryUnrestricted(this)
    val overlayOk = snap?.overlayOk ?: android.provider.Settings.canDrawOverlays(this)
    val guide = SetupChecks.brandGuide()

    val oemBtnLabel = if (guide.family == OemSettingsNavigator.OemFamily.XIAOMI_MIUI_HYPEROS) {
        "Inicialização automática e pop-up"
    } else {
        "Permissões da ${guide.brand}"
    }
    val card = v.card()
    with(v) {
        card.rows(
            v.row(
                "Notificações",
                "Avisos de novidades e lembretes de passageiros fixos.",
                if (notifOk) v.badge("Liberado", V7.Tone.OK, R.drawable.v7_ic_check, 14f)
                else v.button("Liberar", V7.Btn.TONAL, small = true) { requestOptionalNotifications() },
                lead = v.leadIcon(
                    R.drawable.v7_ic_bell,
                    if (notifOk) v.cOkSoft else v.cElev,
                    if (notifOk) v.cOk else v.cMuted
                )
            ),
            v.row(
                "Bateria sem restrição",
                if (BuildConfig.IS_PLAY) "Evita que o Android feche o filtro em segundo plano (abra Bateria › Sem restrição)."
                else "Evita que o Android feche o filtro no meio do turno.",
                if (batteryOk) v.badge("Liberado", V7.Tone.OK, R.drawable.v7_ic_check, 14f)
                else v.button("Liberar", V7.Btn.TONAL, small = true) {
                    SetupChecks.open(this@optionalPermsParts, SetupChecks.batteryIntents(this@optionalPermsParts), guide.batteryExtra)
                },
                lead = v.leadIcon(
                    R.drawable.v7_ic_battery,
                    if (batteryOk) v.cOkSoft else v.cElev,
                    if (batteryOk) v.cOk else v.cMuted
                )
            ),
            v.row(
                "Testar o card (Sobrepor apps)",
                "Só para ver a prévia do card aqui no painel. O card em cima das corridas já funciona sem isso.",
                if (overlayOk) v.badge("Liberado", V7.Tone.OK, R.drawable.v7_ic_check, 14f)
                else v.button("Liberar", V7.Btn.TONAL, small = true) {
                    SetupChecks.open(
                        this@optionalPermsParts,
                        SetupChecks.overlayIntents(this@optionalPermsParts),
                        "Ative “Sobrepor a outros apps” para o Ligeirinho."
                    )
                },
                lead = v.leadIcon(
                    R.drawable.v7_ic_layers,
                    if (overlayOk) v.cOkSoft else v.cElev,
                    if (overlayOk) v.cOk else v.cMuted
                )
            )
        )
    }
    val oemButton = if (guide.needsOemBackgroundButton) {
        v.button(oemBtnLabel, V7.Btn.TONAL, iconRes = R.drawable.v7_ic_shield) {
            SetupChecks.open(this, SetupChecks.oemBackgroundIntents(this), guide.batteryExtra)
        }
    } else null
    val pathsHint = v.hint(
        "Caminhos no seu ${guide.brand}:\n" +
            "• Acessibilidade: ${guide.accessibilityPath}\n" +
            "• Configurações restritas: ${guide.restrictedPath}"
    )
    return listOf(
        v.note("O filtro já funciona sem estas permissões. Libere só o que você quiser usar."),
        v.section("Opcionais", null, card),
        oemButton,
        if (!batteryOk && guide.batteryExtra != null) v.hint(guide.batteryExtra) else null,
        pathsHint
    )
}

// ------------------------------------------------------------- botao e card

private fun MainActivity.visualSubParts(v: V7, cfg: FilterConfig): List<View?> {
    val bubbleCard = v.card()
    with(v) {
        bubbleCard.rows(
            v.switchRow("Botão flutuante", "Toque: Ligado → Pausa → Desligado. Segure: marcar um erro.", binding.switchFloatingBtn),
            if (binding.switchFloatingBtn.isChecked) v.vbox().apply {
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                addView(v.tv("Tamanho", 14.5f, 700, v.cText, line = 1.3f))
                addView(v.segmented(listOf("Pequeno", "Médio", "Grande"), cfg.floatingButtonSize.coerceIn(0, 2)) { i ->
                    binding.groupFloatingSize.check(when (i) { 0 -> R.id.btnFloatingSizeP; 2 -> R.id.btnFloatingSizeG; else -> R.id.btnFloatingSizeM })
                    scheduleV7Render()
                }, v.lp(top = v.dp(10)))
            } else null,
            if (binding.switchFloatingBtn.isChecked) v.vbox().apply {
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                addView(v.tv("Quando mostrar", 14.5f, 700, v.cText, line = 1.3f))
                addView(v.segmented(listOf(if (BuildConfig.IS_PLAY) "Só nos apps de corrida" else "Só na 99 e na Uber", "O tempo todo"), if (cfg.floatingButtonAlwaysOnTop) 1 else 0) { i ->
                    binding.groupFloatingMode.check(if (i == 1) R.id.btnFloatingModeAlways else R.id.btnFloatingModeDriver)
                    scheduleV7Render()
                }, v.lp(top = v.dp(10)))
            } else null,
            if (binding.switchFloatingBtn.isChecked) v.valueRow("Botão OFF fica na tela por", "Contagem depois de desligar. 0 = some na hora.", "${cfg.offButtonMinutes} min") {
                v7Keypad(KeypadSpec("Botão OFF fica na tela por", "Contagem depois de desligar. 0 = some na hora.", "", "min", 0, 0.0, 60.0, listOf(0.0, 5.0, 10.0, 15.0), cfg.offButtonMinutes.toDouble())) {
                    v7SetNumber(binding.edtOffButtonMinutes, it, 0)
                }
            } else null
        )
    }

    val cardCard = v.card()
    val sizeDesc = when (cfg.bannerScale) {
        0 -> "Só o principal e o motivo."
        2 -> "Tudo, com letras maiores."
        else -> "Mais métricas, combustível e as duas ruas."
    }
    val showCard = binding.switchShowRideBanner.isChecked
    with(v) {
        cardCard.rows(
            v.switchRow("Mostrar o card na corrida", "Valor, R$/h e o que está errado, por cima " + (if (BuildConfig.IS_PLAY) "do app de corrida." else "da 99 e da Uber."), binding.switchShowRideBanner),
            if (showCard) v.valueRow("Card fica na tela por", "Quando o app já decidiu. Se você decide, fica até a oferta sumir.", "${cfg.bannerAutoHideSeconds} s") {
                v7Keypad(KeypadSpec("Card fica na tela por", "Quando o app já decidiu (aceitando ou recusando).", "", "s", 0, 2.0, 30.0, listOf(3.0, 5.0, 7.0, 10.0), cfg.bannerAutoHideSeconds.toDouble())) {
                    v7SetNumber(binding.edtBannerDurationSec, it, 0)
                }
            } else null,
            if (showCard) v.vbox().apply {
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                addView(v.tv("Tamanho do card", 14.5f, 700, v.cText, line = 1.3f))
                addView(v.segmented(listOf("Compacto", "Normal", "Grande"), cfg.bannerScale.coerceIn(0, 2)) { i ->
                    saveBannerScale(i)
                    scheduleV7Render()
                }, v.lp(top = v.dp(10)))
                addView(v.tv(sizeDesc, 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(10)))
            } else null,
            if (showCard) v.row(
                "Mostrar margem de lucro (%)",
                "Ex.: “Lucro R$ 14,20 (68%)” na mesma linha, sem aumentar o card.",
                v.newSwitch(cfg.showProfitMarginPct) { checked ->
                    val updated = repository.load().copy(showProfitMarginPct = checked)
                    repository.save(updated)
                    scheduleV7Render()
                }
            ) else null,
            if (showCard) v.row(
                "Mostrar ganho por minuto (R$/min)",
                "Exibe apenas quando a oferta trouxer tempo real estimado.",
                v.newSwitch(cfg.showRatePerMin) { checked ->
                    val updated = repository.load().copy(showRatePerMin = checked)
                    repository.save(updated)
                    scheduleV7Render()
                }
            ) else null,
            if (showCard) v.vbox().apply {
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                val activeOrder = FilterConfig.normalizeCardMetricOrder(cfg.cardMetricOrder)
                addView(v.tv("Ordem dos indicadores", 14.5f, 700, v.cText, line = 1.3f))
                addView(v.tv("Define qual indicador aparece primeiro no card de outras plataformas.", 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(2)))
                addView(v.chipsWrap(FilterConfig.CARD_METRIC_ORDER_OPTIONS.map { (key, label) ->
                    v.chip(label, activeOrder == key) {
                        val updated = repository.load().copy(cardMetricOrder = key)
                        repository.save(updated)
                        scheduleV7Render()
                    }
                }), v.lp(top = v.dp(10)))
            } else null,
            if (showCard) v.row(
                "Sons por classificação",
                "Toca tons diferentes para oferta boa, atenção ou abaixo da meta.",
                v.newSwitch(cfg.offerSoundsEnabled) { checked ->
                    val updated = repository.load().copy(offerSoundsEnabled = checked)
                    repository.save(updated)
                    scheduleV7Render()
                }
            ) else null,
            if (showCard) v.row(
                "Falar resumo sem microfone",
                "Lê valor e R$/km em voz alta usando o sintetizador do Android.",
                v.newSwitch(cfg.standaloneTtsSummaryEnabled) { checked ->
                    val updated = repository.load().copy(standaloneTtsSummaryEnabled = checked)
                    repository.save(updated)
                    scheduleV7Render()
                }
            ) else null,
            if (showCard) v.vbox().apply {
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                val activeCb = ColorBlindMode.fromKey(cfg.colorBlindMode)
                addView(v.tv("Paleta para daltonismo", 14.5f, 700, v.cText, line = 1.3f))
                addView(v.tv("Ajusta as cores do card com alto contraste para facilitar a distinção.", 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(2)))
                val cbModes = listOf(
                    ColorBlindMode.NORMAL to "Normal",
                    ColorBlindMode.PROTANOPIA to "Protanopia",
                    ColorBlindMode.DEUTERANOPIA to "Deuteranopia",
                    ColorBlindMode.TRITANOPIA to "Tritanopia"
                )
                addView(v.chipsWrap(cbModes.map { (mode, label) ->
                    v.chip(label, activeCb == mode) {
                        val updated = repository.load().copy(colorBlindMode = mode.key)
                        repository.save(updated)
                        scheduleV7Render()
                    }
                }), v.lp(top = v.dp(10)))
            } else null,
            if (showCard) v.vbox().apply {
                setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                addView(v.tv("Cores do card", 14.5f, 700, v.cText, line = 1.3f))
                val slots = listOf(
                    MainActivity.CardColorSlot.INSIDE to "Aceita",
                    MainActivity.CardColorSlot.OUTSIDE to "Recusa",
                    MainActivity.CardColorSlot.INTER_ZONE to "Entre zonas",
                    MainActivity.CardColorSlot.YELLOW to "Volta à área"
                )
                val grid = v.vbox()
                slots.chunked(2).forEachIndexed { r, pair ->
                    val line = v.hbox()
                    pair.forEachIndexed { i, (slot, label) ->
                        line.addView(swatch(v, slot, label, cfg), v.lp(0, WRAP_CONTENT, 1f, start = if (i > 0) v.dp(8) else 0))
                    }
                    grid.addView(line, v.lp(top = if (r > 0) v.dp(8) else 0))
                }
                addView(grid, v.lp(top = v.dp(10)))
                addView(v.tv("Cinza enquanto confere; verde aceita, vermelho recusa ou rota pior, laranja você decide. Cores ricas de dia e suaves à noite.", 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(10)))
            } else null,
            if (showCard) v.hbox().apply {
                setPadding(v.dp(16), v.dp(4), v.dp(16), v.dp(16))
                tag = V7.TAG_NO_RULE
                addView(v.button("Testar o card", V7.Btn.PRIMARY, iconRes = R.drawable.v7_ic_eye) { showPreviewSequence() }, v.lp(0, WRAP_CONTENT, 1f))
                addView(v.button("Voltar ao padrão", V7.Btn.GHOST) { v7ResetCardColors() }, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(8)))
            } else null
        )
    }
    return listOf(
        v.section("Botão flutuante", null, bubbleCard),
        v.section("Card na corrida", null, cardCard)
    )
}

private fun MainActivity.swatch(v: V7, slot: MainActivity.CardColorSlot, label: String, cfg: FilterConfig): View {
    val hex = currentHexFor(slot, cfg)
    val (bg, acc) = CardPalette.swatch(runCatching { Color.parseColor(hex) }.getOrNull(), decisionFor(slot))
    val glyph = when (slot) {
        MainActivity.CardColorSlot.INSIDE -> "✓"
        MainActivity.CardColorSlot.OUTSIDE -> "✕"
        MainActivity.CardColorSlot.INTER_ZONE -> "⇄"
        MainActivity.CardColorSlot.YELLOW -> "↩"
    }
    return v.hbox().apply {
        minimumHeight = v.dp(52)
        setPadding(v.dp(10), v.dp(8), v.dp(10), v.dp(8))
        background = v.shape(v.cElev, 14f, v.cBorder)
        val box = FrameLayout(context).apply {
            background = android.graphics.drawable.LayerDrawable(arrayOf(
                v.shape(bg, 10f),
                android.graphics.drawable.GradientDrawable().apply { setColor(acc) }
            )).apply { setLayerInset(1, 0, 0, v.dp(30), 0) }
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            val glyphCol = if (CardPalette.relativeLuminance(bg) > 0.35 && CardPalette.relativeLuminance(acc) > 0.35) {
                0xFF09090B.toInt()
            } else {
                acc
            }
            addView(v.tv(glyph, 14f, 800, glyphCol, gravity = Gravity.CENTER), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        }
        addView(box, v.lp(v.dp(34), v.dp(34)))
        addView(v.tv(label, 13.5f, 700, v.cText, maxLines = 1), v.lp(0, WRAP_CONTENT, 1f, start = v.dp(10)))
        contentDescription = "Cor do card: $label"
        v.pressable(this, 14f) { v7CardColor(slot) }
    }
}

private fun MainActivity.v7ResetCardColors() {
    val before = repository.load()
    val updated = before.copy(
        colorInsideHex = MainActivity.CardColorSlot.INSIDE.defaultHex,
        colorOutsideHex = MainActivity.CardColorSlot.OUTSIDE.defaultHex,
        colorInterZoneHex = MainActivity.CardColorSlot.INTER_ZONE.defaultHex,
        colorYellowReturnHex = MainActivity.CardColorSlot.YELLOW.defaultHex
    )
    repository.save(updated)
    refreshVisualControls(updated)
    scheduleV7Render()
    v7Toast("Cores do card no padrão", undo = {
        val now = repository.load().copy(
            colorInsideHex = before.colorInsideHex,
            colorOutsideHex = before.colorOutsideHex,
            colorInterZoneHex = before.colorInterZoneHex,
            colorYellowReturnHex = before.colorYellowReturnHex
        )
        repository.save(now)
        refreshVisualControls(now)
        scheduleV7Render()
    })
}

// --------------------------------------------------------------- diagnostico

private fun MainActivity.diagSubParts(v: V7, cfg: FilterConfig): List<View?> {
    val diagCard = v.cardOf(
        v.switchRow("Salvar registros detalhados", null, binding.switchDebug),
        v.switchRow("Raio-X da tela", "Só se o suporte pedir.", binding.switchXrayDiagnostic),
        if (!BuildConfig.IS_PLAY) v.row(
            getString(R.string.conta_enviar_registros_logs_para_ajudar),
            null,
            v.newSwitch(SyncManager.isLogsSyncEnabled(this)) { SyncManager.setLogsSyncEnabled(this, it) }
        ) else null,
        v.valueRow("Guardar no máximo", "Corridas com foto no histórico.", "${cfg.maxRideHistory} fotos") {
            v7Keypad(KeypadSpec(
                "Guardar no máximo", "Corridas com foto no histórico (20 a 500).", "", "fotos", 0,
                ConfigRepository.MIN_HISTORY_ITEMS.toDouble(), ConfigRepository.MAX_HISTORY_ITEMS.toDouble(),
                listOf(50.0, 100.0, 250.0, 500.0), cfg.maxRideHistory.toDouble()
            )) { v7SetNumber(binding.edtMaxRideHistory, it, 0) }
        },
        v.row("Registros ao vivo", null, v.hbox().apply {
            addView(v.button("Compartilhar", V7.Btn.TONAL, small = true) { binding.btnExportLogs.performClick() })
            addView(v.button("Apagar", V7.Btn.DANGER, small = true) {
                v7Confirm("Apagar os registros?", "O suporte não vai conseguir ver o que aconteceu antes de agora.", "Apagar", danger = true) {
                    ConfigRepository.clearLogs(this@diagSubParts)
                    v7Toast("Registros apagados")
                }
            }, v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(8)))
        })
    )
    return listOf(
        v.note("Só para o suporte. No dia a dia, não precisa mexer."),
        diagCard
    )
}

// --------------------------------------------------------- selo e avatar

/** Selo do plano (mesmas regras da tela da conta). */
internal fun Context.v7PlanBadge(): Pair<String, V7.Tone> {
    val st = AccountGate.state(this)
    val licensed = AccountGate.isLicensed(this)
    fun planName(p: String?) = when (p) {
        PlanProducts.PRODUCT_DAILY -> "Diário"
        PlanProducts.PRODUCT_MONTHLY -> "Essencial"
        PlanProducts.PRODUCT_PRO -> "Profissional"
        PlanProducts.PRODUCT_QUARTERLY -> "Trimestral"
        "plano_anual" -> "Anual"
        "cupom" -> "de cupom"
        else -> null
    }
    val dateVerb = if (com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY) "renova em" else "vence em"
    return when {
        st == null -> "Sem conexão" to V7.Tone.MUT
        st.status == "blocked" -> "Bloqueada" to V7.Tone.BAD
        st.plan == "vitalicio" -> "Vitalício" to V7.Tone.OK
        st.status == "active" && licensed -> {
            val name = planName(st.plan)
            val until = st.until?.let { SimpleDateFormat("dd/MM", Locale.forLanguageTag("pt-BR")).format(Date(it)) }
            when {
                name != null && until != null -> "Plano $name · $dateVerb $until"
                name != null -> "Plano $name"
                else -> "Plano ativo"
            } to V7.Tone.OK
        }
        st.status == "trial" && licensed -> {
            val d = AccountUi.daysLeft(st.until).toInt().coerceAtLeast(1)
            (if (d == 1) "Teste grátis · falta 1 dia" else "Teste grátis · faltam $d dias") to V7.Tone.WARN
        }
        st.status == "active" || st.status == "trial" -> "Renovando acesso…" to V7.Tone.PRI
        st.status == "expired" && st.trialNote.contains("celular", ignoreCase = true) -> "Teste já usado neste celular" to V7.Tone.WARN
        st.status == "expired" -> "Plano vencido" to V7.Tone.BAD
        else -> "Sem conexão" to V7.Tone.MUT
    }
}

/** Letra do avatar: primeira letra do nome (ou do e-mail). */
internal fun Context.v7Initial(): String {
    val st = AccountGate.state(this)
    val base = st?.firstName?.takeIf { it.isNotBlank() } ?: st?.email?.takeIf { it.isNotBlank() } ?: "M"
    return base.trim().first().uppercase()
}
