package com.ligeirinho.filtrocorridas.ui

import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.ModePreset
import com.ligeirinho.filtrocorridas.model.RunState
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.setup.SetupChecks

// Aba Operar do V7: cabecalho (marca + veiculo), estado do filtro, o que falta configurar,
// proposta ativa, regiao de atuacao e metas da proposta.

internal fun MainActivity.renderV7Operar() {
    val box = binding.v7Operar
    val v = V7(this)
    val cfg = repository.load()
    val vehicle = repository.loadVehicleProfile()
    box.removeAllViews()
    v7Banner(v)?.let { box.addView(it, v.lp(start = v.dp(16), end = v.dp(16), bottom = v.dp(8))) }
    box.addView(operarHeader(v, cfg, vehicle))
    box.addView(
        v.pad(
            heroCard(v, cfg, vehicle),
            healthSection(v, cfg),
            proposalsSection(v, vehicle),
            regionSection(v, cfg),
            metasSection(v, cfg, vehicle)
        )
    )
}

private fun MainActivity.operarHeader(v: V7, cfg: FilterConfig, vehicle: VehicleProfile): View {
    val unit = FilterConfig.fuelUnit(cfg.fuelType)
    val pill = v.hbox().apply {
        minimumHeight = v.dp(44)
        setPadding(v.dp(14), 0, v.dp(14), 0)
        background = v.shape(v.cCard, 22f, v.cBorder)
        addView(v.icon(if (vehicle == VehicleProfile.CARRO) R.drawable.v7_ic_car else R.drawable.v7_ic_moto, 18f, v.cPrimary))
        addView(v.tv(vehicle.label, 14f, 800, v.cText), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
        addView(v.tv("· ${numBr(cfg.kmPerUnit)} km/$unit", 14f, 700, v.cMuted, tnum = true), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
        addView(v.icon(R.drawable.v7_ic_chevron_down, 16f, v.cMuted), v.lp(v.dp(16), v.dp(16), start = v.dp(6)))
        contentDescription = "Trocar o veículo"
        v.pressable(this, 22f) { v7VehicleSheet() }
    }
    return v.hbox().apply {
        minimumHeight = v.dp(52)
        setPadding(v.dp(16), v.dp(4), v.dp(16), v.dp(6))
        addView(WordmarkView(context).apply { applyV7Style(23f) }, v.lp(WRAP_CONTENT, WRAP_CONTENT))
        addView(View(context), v.lp(0, 1, 1f))
        addView(pill, v.lp(WRAP_CONTENT, WRAP_CONTENT))
    }
}

// ------------------------------------------------------------------ estado

private enum class HeroTone { ON, PAUSE, WARN, OFF }

private fun MainActivity.heroCard(v: V7, cfg: FilterConfig, vehicle: VehicleProfile): View {
    val snap = lastSnapshot
    val apps = listOfNotNull(if (cfg.nineNineModuleEnabled) "99" else null, if (cfg.uberModuleEnabled) "Uber" else null)
    val presetName = activePresetOf(vehicle).name
    // Versao da Play: sem nome de empresa nos textos de apresentacao (como em src/play/res/values/strings.xml)
    val isPlay = com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY
    val run = cfg.runState
    val (tone, title, sub) = when {
        run == RunState.ON && snap != null && snap.a11y != SetupChecks.A11y.RUNNING ->
            Triple(HeroTone.WARN, "Falta configurar", "Sem a leitura das corridas, o filtro não vê as ofertas.")
        run == RunState.ON && apps.isEmpty() ->
            Triple(HeroTone.WARN, "Nenhum app escolhido", if (isPlay) "Ligue um app de corrida em Ajustes › Apps e automático." else "Ligue a 99 ou a Uber em Ajustes › Apps e automático.")
        run == RunState.ON -> Triple(HeroTone.ON, "Filtro ligado",
            if (isPlay) "Lendo ${if (apps.size > 1) "os apps escolhidos" else "o app escolhido"} com a proposta $presetName."
            else "Lendo ${apps.joinToString(" e ")} com a proposta $presetName.")
        run == RunState.PAUSED -> Triple(HeroTone.PAUSE, "Em pausa", "Mostra o card, mas não aceita nem recusa sozinho.")
        else -> Triple(HeroTone.OFF, "Filtro desligado", "Não lê a tela. Ligue quando for rodar.")
    }
    val card = v.vbox().apply {
        setPadding(v.dp(14), v.dp(14), v.dp(14), v.dp(14))
        background = when (tone) {
            HeroTone.ON -> v.shape(v.cOkSoft, 22f, v.cOkBorder)
            HeroTone.PAUSE, HeroTone.WARN -> v.shape(v.cWarnSoft, 22f, v.cWarnBorder)
            HeroTone.OFF -> v.shape(v.cCard, 22f, v.cBorder)
        }
    }
    // Pontinho do estado com o anel de 4dp (box-shadow do prototipo) + titulo e explicacao
    val top = v.hbox(center = false).apply { setPadding(v.dp(2), v.dp(2), v.dp(2), 0) }
    val dotColor = when (tone) {
        HeroTone.ON -> v.cOkFill
        HeroTone.PAUSE, HeroTone.WARN -> v.cWarnFill
        HeroTone.OFF -> v.cMuted
    }
    val dot = View(this).apply {
        background = if (tone == HeroTone.OFF) {
            LayerDrawable(arrayOf(v.oval(Color.TRANSPARENT), v.oval(dotColor))).apply { setLayerInset(1, v.dp(4), v.dp(4), v.dp(4), v.dp(4)) }
        } else {
            val ring = (dotColor and 0x00FFFFFF) or (0x2E shl 24)
            LayerDrawable(arrayOf(v.oval(ring), v.oval(dotColor))).apply { setLayerInset(1, v.dp(4), v.dp(4), v.dp(4), v.dp(4)) }
        }
    }
    top.addView(dot, v.lp(v.dp(20), v.dp(20), top = v.dp(2), start = -v.dp(4)))
    val texts = v.vbox()
    texts.addView(v.tv(title, 19f, 800, v.cText, letter = -0.01f))
    texts.addView(v.tv(sub, 13.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(2)))
    top.addView(texts, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(8)))
    card.addView(top)

    // Ligado · Pausa · Desligado
    val seg = v.hbox().apply {
        setPadding(v.dp(4), v.dp(4), v.dp(4), v.dp(4))
        background = v.shape(v.cCard, 16f, v.cBorder)
    }
    val states = listOf(
        Triple(RunState.ON, "Ligado", R.drawable.v7_ic_power),
        Triple(RunState.PAUSED, "Pausa", R.drawable.v7_ic_pause),
        Triple(RunState.OFF, "Desligado", R.drawable.v7_ic_stop)
    )
    states.forEachIndexed { i, (state, label, iconRes) ->
        val sel = run == state
        val (bg, fg) = when {
            !sel -> Color.TRANSPARENT to v.cMuted
            state == RunState.ON -> v.cOkFill to Color.WHITE
            state == RunState.PAUSED -> v.cWarnFill to Color.WHITE
            else -> v.cText to v.cCard
        }
        val b = v.hbox().apply {
            gravity = Gravity.CENTER
            minimumHeight = v.dp(48)
            background = if (sel) v.shape(bg, 12f) else null
            addView(v.icon(iconRes, 18f, fg))
            addView(v.tv(label, 14f, 800, fg), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
            contentDescription = label
            isSelected = sel
            v.pressable(this, 12f) { if (!sel) setHeroMode(state) }
        }
        seg.addView(b, v.lp(0, WRAP_CONTENT, 1f, start = if (i > 0) v.dp(6) else 0))
    }
    card.addView(seg, v.lp(top = v.dp(12)))

    // Hoje (so leitura; abre Ganhos)
    val st = v7.stats
    val todayText: CharSequence = if (st == null || st.ridesToday == 0) "nenhuma corrida ainda" else SpannableStringBuilder().apply {
        val net = moneyBr(st.netToday)
        append(net)
        setSpan(ForegroundColorSpan(v.cText), 0, net.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, net.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        append(" líquido · ${st.ridesToday} corrida${if (st.ridesToday == 1) "" else "s"} · R$ ${st.hourlyToday.toInt()}/h")
    }
    val today = v.hbox().apply {
        minimumHeight = v.dp(44)
        setPadding(v.dp(4), v.dp(8), v.dp(4), 0)
        addView(v.tv("Hoje", 13.5f, 800, v.cText))
        addView(v.tv(todayText, 13.5f, 400, v.cMuted, tnum = true, maxLines = 1), v.lp(0, WRAP_CONTENT, 1f, start = v.dp(8)))
        addView(v.icon(R.drawable.v7_ic_chevron_right, 16f, v.cMuted), v.lp(v.dp(16), v.dp(16), start = v.dp(8)))
        v.pressable(this, 8f) { binding.root.selectTab(R.id.tab_historico) }
    }
    card.addView(v.divider(), v.lp(MATCH_PARENT, v.dp(1), top = v.dp(12)))
    card.addView(today)
    return card
}

// ------------------------------------------------------- termine de configurar

private fun MainActivity.healthSection(v: V7, cfg: FilterConfig): View? {
    val snap = lastSnapshot ?: return null
    val hasArea = cfg.mapZones.isNotEmpty() || cfg.polygonPoints.size >= 3 || cfg.allowedKeywords.isNotEmpty()
    val checks = SetupChecks.healthChecks(snap, hasArea, zonesOff = !cfg.zonesEnabled)
        .filter { it.level != SetupChecks.Level.OFF }
    val bad = checks.count { it.level == SetupChecks.Level.BAD }
    val warn = checks.count { it.level == SetupChecks.Level.WARN }
    if (bad == 0 && warn == 0) return null
    val badge = if (bad > 0) {
        v.badge(if (bad == 1) "Falta 1 obrigatório" else "Faltam $bad obrigatórios", V7.Tone.BAD)
    } else {
        v.badge(if (warn == 1) "Falta 1 recomendado" else "Faltam $warn recomendados", V7.Tone.WARN)
    }
    val card = v.card()
    with(v) {
        card.rows(*checks.map { c ->
            val (bg, fg, iconRes) = when (c.level) {
                SetupChecks.Level.BAD -> Triple(v.cBadSoft, v.cBad, R.drawable.v7_ic_x)
                SetupChecks.Level.WARN -> Triple(v.cWarnSoft, v.cWarn, R.drawable.v7_ic_alert)
                else -> Triple(v.cOkSoft, v.cOk, R.drawable.v7_ic_check)
            }
            val lead = v.leadIcon(iconRes, bg, fg, size = 30f, radius = 15f, iconSize = 16f)
            val action = c.fix?.takeIf { c.level == SetupChecks.Level.BAD || c.level == SetupChecks.Level.WARN }?.let { fix ->
                v.button(c.fixLabel, if (c.level == SetupChecks.Level.BAD) V7.Btn.PRIMARY else V7.Btn.TONAL, small = true) { runFix(fix) }
            }
            v.row(c.title, c.detail, action, lead)
        }.toTypedArray())
    }
    return v.section("Termine de configurar", badge, card)
}

// ---------------------------------------------------------------- propostas

internal fun MainActivity.activePresetOf(vehicle: VehicleProfile): ModePreset {
    val presets = repository.loadModePresets(vehicle)
    val id = repository.loadActiveModePresetId(vehicle)
    return presets.firstOrNull { it.id == id } ?: presets.first()
}

internal fun presetIcon(key: String): Int = when (key) {
    "flame" -> R.drawable.v7_ic_flame
    "shield" -> R.drawable.v7_ic_shield
    "scale" -> R.drawable.v7_ic_scale
    "moon" -> R.drawable.v7_ic_moon
    "star" -> R.drawable.v7_ic_star
    else -> R.drawable.v7_ic_bolt
}

private fun MainActivity.proposalsSection(v: V7, vehicle: VehicleProfile): View {
    val presets = repository.loadModePresets(vehicle)
    val active = activePresetOf(vehicle)
    val zones = repository.loadZonePresets()
    val grid = v.vbox()
    presets.chunked(2).forEachIndexed { r, pair ->
        val row = v.hbox(center = false)
        pair.forEachIndexed { i, p ->
            val on = p.id == active.id
            val fgName = if (on) v.cPrimary else v.cText
            val card = v.vbox().apply {
                minimumHeight = v.dp(88)
                val padIn = if (on) 11 else 12
                setPadding(v.dp(padIn), v.dp(padIn), v.dp(padIn), v.dp(padIn))
                background = if (on) v.shape(v.cPrimarySoft, 18f, v.cPrimary, 2f) else v.shape(v.cCard, 18f, v.cBorder)
                val head = v.hbox()
                head.addView(v.icon(presetIcon(p.iconKey), 18f, if (on) v.cPrimary else v.cMuted))
                head.addView(v.tv(p.name, 14f, 800, fgName, maxLines = 1), v.lp(0, WRAP_CONTENT, 1f, start = v.dp(7)))
                if (on) head.addView(v.leadIcon(R.drawable.v7_ic_check, v.cPrimaryFill, Color.WHITE, size = 22f, radius = 11f, iconSize = 14f), v.lp(v.dp(22), v.dp(22), start = v.dp(7)))
                addView(head)
                val value: CharSequence = if (p.filterByHourlyRateEnabled) unitSpan(v, "R$ ${p.minHourlyRate.toInt()}", "/h", 12.5f, 19f) else "Hora livre"
                addView(v.tv(value, 19f, 800, v.cText, tnum = true, letter = -0.01f), v.lp(top = v.dp(6)))
                val linked = zones.firstOrNull { it.id == p.linkedZonePresetId }?.name
                val sub = (if (p.filterByPricePerKmEnabled) "${moneyBr(p.minPricePerKm)}/km" else "km livre") + (linked?.let { " · $it" } ?: "")
                addView(v.tv(sub, 12.5f, 600, v.cMuted, tnum = true, maxLines = 1), v.lp(top = v.dp(6)))
                contentDescription = "${p.name}${if (on) ", ativa" else ""}"
                isSelected = on
                v.pressable(this, 18f) { if (!on) v7SelectPreset(vehicle, p) }
            }
            row.addView(card, v.lp(0, MATCH_PARENT, 1f, start = if (i > 0) v.dp(10) else 0))
        }
        if (pair.size == 1) row.addView(View(this), v.lp(0, 1, 1f, start = v.dp(10)))
        grid.addView(row, v.lp(top = if (r > 0) v.dp(10) else 0))
    }
    val manage = v.link("Gerenciar") {
        ajustesPresetGuideTab = if (vehicle == VehicleProfile.CARRO) 1 else 0
        v7OpenAjustes(AjustesPage.PROPOSTAS)
    }
    return v.section("Proposta ativa", manage, grid)
}

/** "R$ 30" grande com "/h" pequeno (12,5sp, peso 600) e apagado ao lado, como o <small> do prototipo. */
internal fun unitSpan(v: V7, main: String, unit: String, unitSp: Float, mainSp: Float = 24f): CharSequence = SpannableStringBuilder().apply {
    append(main)
    val s = length
    append(unit)
    setSpan(android.text.style.RelativeSizeSpan(unitSp / mainSp), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    setSpan(ForegroundColorSpan(v.cMuted), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    setSpan(android.text.style.TypefaceSpan(v.numFont(600)), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
}

/** Ativa uma proposta (e o veiculo dela) e oferece "Desfazer". */
internal fun MainActivity.v7SelectPreset(vehicle: VehicleProfile, preset: ModePreset) {
    val beforeCfg = repository.load()
    val beforeVehicle = repository.loadVehicleProfile()
    val beforeActive = repository.loadActiveModePresetId(vehicle)
    val beforeZone = repository.loadActiveZonePresetId()
    val beforeHome = repository.isGoHomeActive()
    if (vehicle != beforeVehicle) {
        repository.saveActiveModePresetId(vehicle, preset.id)
        switchVehicleProfile(vehicle, showToast = false)
        applyModePreset(preset, showToast = false)
    } else {
        applyModePreset(preset, showToast = false)
    }
    val zoneName = preset.linkedZonePresetId.takeIf { it.isNotBlank() }?.let { id -> repository.loadZonePresets().firstOrNull { it.id == id }?.name }
    val msg = buildString {
        append("${preset.name} ativada")
        if (vehicle != beforeVehicle) append(" na ${vehicle.label}")
        if (zoneName != null) append(" com a região $zoneName")
        append(".")
    }
    v7Toast(msg, undo = {
        repository.saveVehicleProfile(beforeVehicle)
        repository.saveActiveModePresetId(vehicle, beforeActive)
        repository.saveActiveZonePresetId(beforeZone)
        repository.setGoHomeActive(beforeHome)
        repository.save(beforeCfg.copy(vehicleRevision = repository.load().vehicleRevision))
        loadConfigIntoUi()
    })
}

// ------------------------------------------------------------------ regiao

internal fun MainActivity.homeZoneName(): String? {
    val id = repository.loadHomeZoneId()
    if (id == -1L) return null
    val all = repository.load().mapZones + repository.loadZonePresets().flatMap { it.mapZones }
    return all.firstOrNull { it.id == id }?.name
}

private fun MainActivity.regionSection(v: V7, cfg: FilterConfig): View {
    val zones = repository.loadZonePresets()
    val activeId = repository.loadActiveZonePresetId()
    val active = zones.firstOrNull { it.id == activeId } ?: zones.first()
    val home = repository.isGoHomeActive()
    val okN = cfg.mapZones.count { it.mode == ZoneMode.ALLOWED }
    val badN = cfg.mapZones.count { it.mode == ZoneMode.BLOCKED }

    val radar = V7RadarView(this).apply {
        mode = when {
            home -> V7RadarView.Mode.HOME
            !cfg.zonesEnabled -> V7RadarView.Mode.OFF
            okN == 0 -> V7RadarView.Mode.EMPTY
            badN > 0 -> V7RadarView.Mode.ZONES
            else -> V7RadarView.Mode.ZONES_NO_RED
        }
        contentDescription = "Abrir Zonas"
        v.pressable(this, 14f) { binding.root.selectTab(R.id.tab_zonas) }
    }
    val badges = when {
        home -> v.badges(v.badge("Só destino em ${homeZoneName() ?: "Casa"}", V7.Tone.WARN, R.drawable.v7_ic_home))
        !cfg.zonesEnabled -> v.badges(v.badge("Cidade livre · sem áreas", V7.Tone.MUT))
        okN == 0 -> v.badges(v.badge("Sem área desenhada", V7.Tone.WARN))
        else -> v.badges(
            v.badge("$okN verde${if (okN == 1) "" else "s"}", V7.Tone.OK),
            v.badge("$badN proibida${if (badN == 1) "" else "s"}", V7.Tone.BAD)
        )
    }
    val texts = v.vbox().apply {
        addView(v.tv(if (home) "Indo para Casa" else active.name, 15.5f, 800, v.cText, line = 1.25f, maxLines = 2))
        addView(badges, v.lp(top = v.dp(6)))
    }
    val homeBtn = v.vbox().apply {
        gravity = Gravity.CENTER
        minimumWidth = v.dp(72)
        minimumHeight = v.dp(58)
        setPadding(v.dp(10), v.dp(6), v.dp(10), v.dp(6))
        background = if (home) v.shape(v.cWarnFill, 14f) else v.shape(v.cElev, 14f, v.cBorder)
        val fg = if (home) Color.WHITE else v.cText
        addView(v.icon(R.drawable.v7_ic_home, 18f, fg), v.lp(v.dp(18), v.dp(18), gravity = Gravity.CENTER_HORIZONTAL))
        addView(v.tv(if (home) "Sair" else "Ir p/ Casa", 12f, 800, fg, gravity = Gravity.CENTER), v.lp(WRAP_CONTENT, WRAP_CONTENT, top = v.dp(3), gravity = Gravity.CENTER_HORIZONTAL))
        contentDescription = if (home) "Sair do modo Casa" else "Ir para Casa"
        v.pressable(this, 14f) { toggleGoHomePreset() }
    }
    val regionRow = v.hbox().apply {
        setPadding(v.dp(14), v.dp(14), v.dp(14), v.dp(14))
        addView(radar, v.lp(v.dp(58), v.dp(58)))
        addView(texts, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(12)))
        addView(homeBtn, v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(12)))
    }
    val railRow = v.hbox()
    zones.forEachIndexed { i, zp ->
        val sel = !home && zp.id == active.id
        railRow.addView(v.tv(zp.name, 13.5f, 700, if (sel) v.cPrimary else v.cMuted, gravity = Gravity.CENTER, maxLines = 1).apply {
            minHeight = v.dp(40)
            setPadding(v.dp(12), 0, v.dp(12), 0)
            background = if (sel) v.shape(v.cCard, 12f, v.cPrimaryBorder, 1.5f) else null
            isSelected = sel
            v.pressable(this, 12f) { if (!sel) applyZonePreset(zp) }
        }, v.lp(WRAP_CONTENT, WRAP_CONTENT, 1f, start = if (i > 0) v.dp(4) else 0))
    }
    val rail = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(v.dp(8), v.dp(8), v.dp(8), v.dp(8))
        setBackgroundColor(v.cElev)
        addView(railRow)
    }
    val card = v.card().apply {
        addView(regionRow)
        addView(v.divider())
        addView(rail, v.lp())
    }
    return v.section("Região de atuação", v.link("Abrir Zonas") { binding.root.selectTab(R.id.tab_zonas) }, card)
}

// ------------------------------------------------------------------ metas

private fun MainActivity.metasSection(v: V7, cfg: FilterConfig, vehicle: VehicleProfile): View {
    val p = activePresetOf(vehicle)
    val head = v.hbox().apply {
        setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
        addView(v.leadIcon(presetIcon(p.iconKey), size = 44f, radius = 14f, iconSize = 18f))
        val t = v.vbox()
        t.addView(v.tv("${p.name} · ${vehicle.label}", 14.5f, 700, v.cText, line = 1.3f))
        t.addView(v.tv(p.tagline.ifBlank { "Proposta sua" }, 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(2)))
        addView(t, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(10)))
    }
    fun cell(label: String, on: Boolean, value: CharSequence, valueSp: Float = 24f, onClick: () -> Unit): LinearLayout = v.vbox().apply {
        minimumHeight = v.dp(78)
        setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
        val l = v.hbox()
        l.addView(v.tv(label, 12.5f, 700, v.cMuted), v.lp(0, WRAP_CONTENT, 1f))
        l.addView(v.icon(R.drawable.v7_ic_pencil, 14f, v.cMuted), v.lp(v.dp(14), v.dp(14), start = v.dp(6)))
        addView(l)
        addView(v.tv(if (on) value else "Livre", if (on) valueSp else 20f, 800, if (on) v.cText else v.cMuted, tnum = true, letter = -0.02f), v.lp(top = v.dp(4)))
        contentDescription = label
        v.pressable(this, 0f, onClick)
    }
    val fareTxt = if (cfg.filterByMinPriceEnabled) "R$ ${cfg.minRidePrice.toInt()}" else "Livre"
    val ratingTxt = if (cfg.filterByRatingEnabled) "★ ${br(cfg.minRating, 2)}" else "qualquer nota"
    val c1 = cell(if (cfg.useNetHourlyRate) "Ganho líquido/h" else "Ganho bruto/h", cfg.filterByHourlyRateEnabled, unitSpan(v, "R$ ${cfg.minHourlyRate.toInt()}", "/h", 12.5f)) { v7EditMeta(MetaKind.HOUR) }
    val c2 = cell("Valor por km", cfg.filterByPricePerKmEnabled, unitSpan(v, moneyBr(cfg.minPricePerKm), "/km", 12.5f)) { v7EditMeta(MetaKind.KM) }
    val c3 = cell("Embarque máx.", cfg.filterByPickupDistEnabled, unitSpan(v, br(cfg.maxPickupDistanceKm, 1), " km", 12.5f)) { v7EditMeta(MetaKind.PICKUP) }
    val c4 = cell("Mínimo · Nota", true, "$fareTxt · $ratingTxt", 19f) { v7MetaChooser() }
    val grid = v.vbox()
    fun gridRow(a: View, b: View) = v.hbox(center = false).apply {
        addView(a, v.lp(0, MATCH_PARENT, 1f))
        addView(View(context).apply { setBackgroundColor(v.cBorder) }, v.lp(v.dp(1), MATCH_PARENT))
        addView(b, v.lp(0, MATCH_PARENT, 1f))
    }
    grid.addView(v.divider())
    grid.addView(gridRow(c1, c2))
    grid.addView(v.divider())
    grid.addView(gridRow(c3, c4))

    val flags = SpannableStringBuilder()
    fun add(text: String, strong: Boolean) {
        if (flags.isNotEmpty()) flags.append(" · ")
        val s = flags.length
        flags.append(text)
        if (strong) {
            flags.setSpan(ForegroundColorSpan(v.cText), s, flags.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            flags.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), s, flags.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    add(if (cfg.autoAcceptInsideArea) "Aceita sozinho" else "Você aceita", cfg.autoAcceptInsideArea)
    add(if (cfg.autoRejectEnabled) "Recusa sozinho" else "Não recusa sozinho", cfg.autoRejectEnabled)
    if (cfg.reject99RiskAreaBadge) add("recusa área de risco", false)
    if (cfg.rejectUncertainLocation) add("recusa endereço incerto", false)
    val routeAction = cfg.effectiveTrafficRouteAction()
    val timeAction = cfg.effectiveTrafficTimeAction()
    val routeMargin = cfg.effectiveTrafficRouteMarginMeters()
    val timeMargin = cfg.effectiveTrafficTimeMarginMinutes()
    val routeOn = routeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT
    val timeOn = timeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT

    val trafficBadges = mutableListOf<View>()
    if (routeOn) {
        trafficBadges += v.badge(
            "Rota · ${trafficActionLabel(routeAction)} · ${formatRouteMarginMeters(routeMargin)}",
            trafficActionTone(routeAction)
        )
    }
    if (timeOn) {
        trafficBadges += v.badge(
            "Trânsito · ${trafficActionLabel(timeAction)} · ${formatTimeMarginMinutes(timeMargin)}",
            trafficActionTone(timeAction)
        )
    }
    if ((routeOn || timeOn) && cfg.trafficMinTotalKm > 0.0) {
        trafficBadges += v.badge("≥ ${br(cfg.trafficMinTotalKm, 1)} km", V7.Tone.MUT).apply {
            background = v.shape(v.cCard, 8f, v.cBorder)
        }
    }
    if (!routeOn && !timeOn) {
        trafficBadges += v.badge("Rota e trânsito · Aceitar", V7.Tone.OK)
    }

    val flagsCol = v.vbox().apply {
        addView(v.tv(flags, 12.5f, 600, v.cMuted, line = 1.45f))
        if (trafficBadges.isNotEmpty()) {
            addView(v.badges(*trafficBadges.toTypedArray()), v.lp(top = v.dp(8)))
        }
    }
    val flagsRow = v.hbox().apply {
        minimumHeight = v.dp(48)
        setPadding(v.dp(16), v.dp(11), v.dp(16), v.dp(11))
        setBackgroundColor(v.cElev)
        addView(flagsCol, v.lp(0, WRAP_CONTENT, 1f))
        addView(v.icon(R.drawable.v7_ic_chevron_right, 16f, v.cMuted), v.lp(v.dp(16), v.dp(16), start = v.dp(8)))
        v.pressable(this, 0f) {
            v7OpenAjustes(AjustesPage.APPS)
        }
    }
    val card = v.card().apply {
        addView(head)
        addView(grid)
        addView(v.divider())
        addView(flagsRow)
    }
    return v.section("Metas da proposta", v.badge("Salvo", V7.Tone.OK, R.drawable.v7_ic_check), card)
}

internal enum class MetaKind { HOUR, KM, PICKUP, FARE, RATING }

/** Toque numa meta de Operar: abre o teclado numerico com os atalhos daquela meta. */
internal fun MainActivity.v7EditMeta(kind: MetaKind, parent: V7Sheet? = null) {
    val cfg = repository.load()
    val vehicle = repository.loadVehicleProfile()
    val moto = vehicle == VehicleProfile.MOTO
    val p = activePresetOf(vehicle)
    val sub = "${vehicle.label} · ${p.name}"
    when (kind) {
        MetaKind.HOUR -> v7Keypad(KeypadSpec("Ganho mínimo por hora", sub, "R$", "/h", 0, 10.0, 200.0,
            if (moto) listOf(25.0, 30.0, 36.0, 42.0) else listOf(40.0, 48.0, 55.0, 62.0), cfg.minHourlyRate), parent) {
            v7SetNumber(binding.edtMinHourly, it, 0, binding.switchFilterHourly)
            v7Toast("Ganho mínimo por hora: R$ ${it.toInt()}/h (${p.name})")
        }
        MetaKind.KM -> v7Keypad(KeypadSpec("Mínimo por km", sub, "R$", "/km", 2, 0.3, 10.0,
            if (moto) listOf(1.10, 1.30, 1.50, 1.80) else listOf(1.80, 2.10, 2.40, 2.70), cfg.minPricePerKm), parent) {
            v7SetNumber(binding.edtMinPricePerKm, it, 2, binding.switchFilterPricePerKm)
            v7Toast("Mínimo por km: ${moneyBr(it)} (${p.name})")
        }
        MetaKind.PICKUP -> v7Keypad(KeypadSpec("Distância máxima até o embarque", sub, "", "km", 1, 0.2, 15.0,
            listOf(1.5, 2.0, 2.5, 3.0), cfg.maxPickupDistanceKm), parent) {
            v7SetNumber(binding.edtMaxPickupDist, it, 1, binding.switchFilterPickupDist)
            v7Toast("Embarque máximo: ${br(it, 1)} km (${p.name})")
        }
        MetaKind.FARE -> v7Keypad(KeypadSpec("Valor mínimo da corrida", sub, "R$", "", 2, 1.0, 200.0,
            if (moto) listOf(6.0, 7.0, 8.0, 10.0) else listOf(9.0, 11.0, 13.0, 15.0), cfg.minRidePrice), parent) {
            v7SetNumber(binding.edtMinRidePrice, it, 2, binding.switchFilterMinPrice)
            v7Toast("Valor mínimo: ${moneyBr(it)} (${p.name})")
        }
        MetaKind.RATING -> v7Keypad(KeypadSpec("Nota mínima do passageiro", sub, "", "", 2, 1.0, 5.0,
            listOf(4.70, 4.75, 4.80, 4.85), cfg.minRating), parent) {
            v7SetNumber(binding.edtMinRating, it, 2, binding.switchFilterRating)
            v7Toast("Nota mínima: ${br(it, 2)} (${p.name})")
        }
    }
}
