package com.ligeirinho.filtrocorridas.ui

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import com.google.android.material.materialswitch.MaterialSwitch
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZonePreset
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.service.DriverLocationProvider

// Aba Zonas (V8, 30/11/2026, aprovada pelo dono no esboco design/prototipo_v8_zonas.html):
// mapa de verdade com as areas, lista das areas, "Como o app decide" em tres faixas com as cores do card
// (verde, roxo e vermelho), seguranca e ruas. As regras de zona sao as mesmas de antes: cada controle
// aciona a chave antiga (escondida), que guarda a validacao e o salvamento. Nao mudar regra sem perguntar.

/** Area que o mapa mostra de perto ("Ver no mapa"); -1 = todas. */
private var zoneFocusId = -1L

internal fun MainActivity.renderV7Zonas() {
    val box = binding.v7Zonas
    val v = V7(this)
    val cfg = repository.load()
    if (zoneFocusId != -1L && cfg.mapZones.none { it.id == zoneFocusId }) zoneFocusId = -1L
    box.removeAllViews()
    v7Banner(v)?.let { box.addView(it, v.lp(start = v.dp(16), end = v.dp(16), bottom = v.dp(8))) }
    box.addView(v.pageHeader("Zonas", "Onde você aceita corrida"))
    box.addView(
        v.pad(
            heroCard(v, cfg),
            areasSection(v, cfg),
            decideSection(v, cfg),
            securitySection(v),
            streetsSection(v, cfg)
        )
    )
}

private fun MainActivity.activeRegion(): ZonePreset {
    val zones = repository.loadZonePresets()
    return zones.firstOrNull { it.id == repository.loadActiveZonePresetId() } ?: zones.first()
}

private fun plural(n: Int, one: String, many: String) = if (n == 1) one else many

// ------------------------------------------------------------------ mapa + estado

private data class Headline(val tone: V7.Tone, val icon: Int, val title: String, val sub: String)

private fun MainActivity.headline(cfg: FilterConfig, home: Boolean): Headline {
    if (home) {
        return Headline(V7.Tone.WARN, R.drawable.v7_ic_home, "Modo Casa: só destino em ${homeZoneName() ?: "Casa"}", "As regras da região voltam quando você sair.")
    }
    if (!cfg.zonesEnabled) {
        return Headline(V7.Tone.MUT, R.drawable.v7_ic_map, "Zonas desligadas", "Vale qualquer lugar: o app só recusa o que foge da proposta.")
    }
    val ok = cfg.mapZones.count { it.mode == ZoneMode.ALLOWED }
    val bad = cfg.mapZones.count { it.mode == ZoneMode.BLOCKED }
    if (ok == 0) {
        return if (cfg.allowedKeywords.isNotEmpty()) {
            Headline(V7.Tone.OK, R.drawable.v7_ic_check, "Usando a sua lista de ${cfg.allowedKeywords.size} ruas", "Fora dela, o app recusa.")
        } else {
            Headline(V7.Tone.WARN, R.drawable.v7_ic_alert, "Falta desenhar a sua área", "Toque em Desenhar e marque onde você aceita corrida.")
        }
    }
    val title = "Aceita dentro de $ok ${plural(ok, "área verde", "áreas verdes")}"
    val sub = if (bad > 0) "$bad ${plural(bad, "proibida", "proibidas")}. Fora das verdes, o app recusa." else "Fora delas, o app recusa."
    return Headline(V7.Tone.OK, R.drawable.v7_ic_check, title, sub)
}

private fun MainActivity.heroCard(v: V7, cfg: FilterConfig): View {
    val home = repository.isGoHomeActive()
    val region = activeRegion()
    val fix = DriverLocationProvider.current(this)?.takeIf { it.ageMs < 30 * 60_000L && it.accuracyMeters < 1_000.0 }
    val map = V7ZoneMapView(this).apply {
        setData(
            cfg.mapZones,
            when {
                home -> V7ZoneMapView.Mode.HOME
                !cfg.zonesEnabled -> V7ZoneMapView.Mode.OFF
                else -> V7ZoneMapView.Mode.ZONES
            },
            repository.loadHomeZoneId(),
            cfg.zoneCardColorsEnabled,
            zoneFocusId,
            fix?.let { it.lat to it.lng }
        )
        contentDescription = "Mapa das suas áreas. Toque numa área para ver as opções dela, ou no mapa para desenhar."
        onZoneTap = { z -> v7AreaSheet(z.id) }
        onMapTap = {
            if (zoneFocusId != -1L) {
                zoneFocusId = -1L
                scheduleV7Render()
            } else {
                binding.btnOpenMap.performClick()
            }
        }
    }

    // Regiao em cima do mapa (Minha Área ▾): troca, cria, envia e recebe
    val (regionBg, regionFg) = v.toneColors(if (home) V7.Tone.WARN else if (cfg.zonesEnabled) V7.Tone.OK else V7.Tone.MUT)
    val regionName = if (home) "Modo Casa" else region.name
    val regionPill = v.hbox().apply {
        minimumHeight = v.dp(42)
        setPadding(v.dp(7), v.dp(6), v.dp(12), v.dp(6))
        background = v.shape(v.cCard, 21f, v.cBorder)
        elevation = v.dpf(5f)
        addView(v.leadIcon(if (home) R.drawable.v7_ic_home else R.drawable.v7_ic_pin, regionBg, regionFg, 28f, 14f, 16f))
        addView(v.tv(regionName, 14.5f, 800, v.cText, maxLines = 1), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(7)))
        addView(v.icon(R.drawable.v7_ic_chevron_down, 16f, v.cMuted), v.lp(v.dp(16), v.dp(16), start = v.dp(4)))
        contentDescription = "Região $regionName. Toque para trocar."
        v.pressable(this, 21f) { v7RegionsSheet() }
    }
    val topRow = v.hbox().apply {
        addView(regionPill, v.lp(WRAP_CONTENT, WRAP_CONTENT))
        if (zoneFocusId != -1L) {
            addView(v.chip("Todas", false, R.drawable.v7_ic_x) {
                zoneFocusId = -1L
                scheduleV7Render()
            }.apply { elevation = v.dpf(5f) }, v.lp(WRAP_CONTENT, v.dp(40), start = v.dp(8)))
        }
    }

    fun fab(text: String, iconRes: Int, bg: Int, onClick: () -> Unit): View = v.hbox().apply {
        minimumHeight = v.dp(40)
        setPadding(v.dp(14), 0, v.dp(14), 0)
        background = v.shape(bg, 20f, 0x2EFFFFFF)
        elevation = v.dpf(6f)
        addView(v.icon(iconRes, 16f, Color.WHITE))
        addView(v.tv(text, 13f, 800, Color.WHITE), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
        contentDescription = text
        v.pressable(this, 20f, onClick)
    }
    val homeFab = fab(if (home) "Sair do modo Casa" else "Ir p/ Casa", R.drawable.v7_ic_home, if (home) 0xFFB45309.toInt() else 0xE60F172A.toInt()) {
        toggleGoHomePreset()
    }
    val drawFab = fab("Desenhar", R.drawable.v7_ic_pencil, v.cPrimaryFill) { binding.btnOpenMap.performClick() }

    val mapBox = FrameLayout(this).apply {
        addView(map, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(topRow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            setMargins(v.dp(12), v.dp(12), v.dp(12), 0)
        })
        addView(homeFab, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(v.dp(12), 0, 0, v.dp(12))
        })
        addView(drawFab, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, v.dp(12), v.dp(12))
        })
    }

    // Estado em uma frase + a chave "Usar zonas"
    binding.switchZonesEnabled.isEnabled = !home
    val hl = headline(cfg, home)
    val (hlBg, hlFg) = v.toneColors(hl.tone)
    val zonesSwitch = V7Switch(this).apply {
        setChecked(binding.switchZonesEnabled.isChecked, animate = false)
        isEnabled = binding.switchZonesEnabled.isEnabled
        contentDescription = "Usar zonas"
        onToggle = { if (binding.switchZonesEnabled.isEnabled) binding.switchZonesEnabled.performClick() }
    }
    val state = v.hbox().apply {
        minimumHeight = v.dp(72)
        setPadding(v.dp(16), v.dp(14), v.dp(16), v.dp(14))
        addView(v.leadIcon(hl.icon, hlBg, hlFg, 42f, 13f, 22f))
        val texts = v.vbox()
        texts.addView(v.tv(hl.title, 15.5f, 800, v.cText, line = 1.3f))
        texts.addView(v.tv(hl.sub, 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(2)))
        addView(texts, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(12)))
        addView(zonesSwitch, v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(12)))
    }

    return v.card().apply {
        addView(mapBox, v.lp(MATCH_PARENT, v.dp(300)))
        addView(v.divider())
        addView(state)
    }
}

// ------------------------------------------------------------------ areas

private fun MainActivity.areaColor(z: MapZone, cfg: FilterConfig): Int = when {
    z.mode == ZoneMode.BLOCKED -> 0xFFE11D48.toInt()
    cfg.zoneCardColorsEnabled && z.cardColorHex.isNotBlank() -> runCatching { Color.parseColor(z.cardColorHex) }.getOrDefault(0xFF059669.toInt())
    else -> 0xFF059669.toInt()
}

private fun MainActivity.areasSection(v: V7, cfg: FilterConfig): View {
    val home = repository.isGoHomeActive()
    val homeId = repository.loadHomeZoneId()
    val zones = cfg.mapZones.sortedBy { if (it.mode == ZoneMode.BLOCKED) 1 else 0 }
    val card = v.card()
    with(v) {
        val rows = if (zones.isEmpty()) {
            arrayOf<View?>(v.vbox().apply {
                setPadding(v.dp(18), v.dp(22), v.dp(18), v.dp(22))
                addView(v.tv("Nenhuma área nesta região", 15f, 800, v.cText, gravity = Gravity.CENTER), v.lp())
                addView(v.tv("Toque em “Desenhar” no mapa e marque onde você aceita corrida.", 13.5f, 400, v.cMuted, line = 1.5f, gravity = Gravity.CENTER), v.lp(top = v.dp(4)))
            })
        } else {
            zones.map<MapZone, View?> { z ->
                val ok = z.mode == ZoneMode.ALLOWED
                val thumb = V7ZoneThumb(this@areasSection).apply { set(z, areaColor(z, cfg)) }
                val badges = v.badges(
                    v.badge(if (ok) "Aceita corrida" else "Proibida", if (ok) V7.Tone.OK else V7.Tone.BAD),
                    if (ok && z.id == homeId) v.badge("Casa", V7.Tone.WARN, R.drawable.v7_ic_home) else null
                )
                v.navRow(z.name.ifBlank { "Área sem nome" }, null, thumb, badges) { v7AreaSheet(z.id) }
            }.toTypedArray()
        }
        card.rows(
            *rows,
            v.switchRow("Uma cor para cada área no card", "O card pinta com a cor da área de destino.", binding.switchZoneCardColors)
        )
    }
    val regionName = activeRegion().name.trim()
    val title = when {
        home -> "Áreas do modo Casa"
        regionName.equals("Minha Área", ignoreCase = true) || regionName.equals("Minha Area", ignoreCase = true) -> "Minhas áreas"
        else -> "Áreas — $regionName"
    }
    return v.section(title, v.link("Nova área", R.drawable.v7_ic_plus) { binding.btnOpenMap.performClick() }, card)
}

// ------------------------------------------------------------- como o app decide

/** Faixa de uma regra: barra colorida a esquerda, icone redondo, titulo, explicacao e o controle. */
private fun MainActivity.ruleBlock(v: V7, tone: V7.Tone, iconRes: Int, title: String, sub: String, body: View?): View {
    val (soft, strong) = v.toneColors(tone)
    val outer = v.hbox(center = false)
    outer.addView(View(this).apply { setBackgroundColor(strong) }, v.lp(v.dp(5), MATCH_PARENT))
    val col = v.vbox().apply { setPadding(v.dp(15), v.dp(16), v.dp(16), v.dp(if (body == null) 16 else 14)) }
    val head = v.hbox(center = false)
    head.addView(FrameLayout(this).apply {
        background = v.oval(soft)
        addView(v.icon(iconRes, 18f, strong), FrameLayout.LayoutParams(v.dp(18), v.dp(18), Gravity.CENTER))
    }, v.lp(v.dp(38), v.dp(38)))
    val texts = v.vbox()
    texts.addView(v.tv(title, 15f, 800, v.cText, line = 1.3f))
    texts.addView(v.tv(sub, 12.5f, 400, v.cMuted, line = 1.45f), v.lp(top = v.dp(2)))
    head.addView(texts, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(12)))
    col.addView(head)
    if (body != null) col.addView(body, v.lp(top = v.dp(12)))
    outer.addView(col, v.lp(0, WRAP_CONTENT, 1f))
    return outer
}

/** Chave sem o recuo de linha de cartao (dentro de uma faixa de regra). Aciona a chave antiga. */
private fun MainActivity.inlineSwitch(v: V7, title: String, sub: String?, legacy: MaterialSwitch): View {
    val sw = V7Switch(this).apply {
        setChecked(legacy.isChecked, animate = false)
        isEnabled = legacy.isEnabled
        contentDescription = title
        onToggle = { if (legacy.isEnabled) legacy.performClick() }
    }
    return v.hbox().apply {
        minimumHeight = v.dp(52)
        setPadding(v.dp(12), v.dp(8), v.dp(12), v.dp(8))
        background = v.shape(v.cElev, 14f)
        val texts = v.vbox()
        texts.addView(v.tv(title, 14.5f, 700, v.cText, line = 1.3f))
        if (sub != null) texts.addView(v.tv(sub, 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(2)))
        addView(texts, v.lp(0, WRAP_CONTENT, 1f))
        addView(sw, v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(12)))
        alpha = if (legacy.isEnabled) 1f else 0.5f
        v.pressable(this, 14f) { if (sw.isEnabled) sw.performClick() }
    }
}

/**
 * Corridas de uma area para outra, em tres escolhas. E o mesmo par de chaves de antes:
 * Recusar = "Permitir corridas entre zonas" desligada; Voce decide = ligada sem aceite;
 * Aceitar sozinho = ligada com "Aceitar sozinho entre zonas". A validacao da distancia continua a mesma.
 */
private fun MainActivity.setInterMode(mode: Int) {
    val allow = binding.switchRequireSameZone
    val auto = binding.switchAutoAcceptInterZone
    when (mode) {
        0 -> if (allow.isChecked) allow.performClick()
        1 -> {
            if (!allow.isChecked) allow.performClick()
            if (allow.isChecked && auto.isChecked) auto.performClick()
        }
        else -> {
            if (!allow.isChecked) allow.performClick()
            if (allow.isChecked && !auto.isChecked) auto.performClick()
        }
    }
    scheduleV7Render()
}

private fun MainActivity.decideSection(v: V7, cfg: FilterConfig): View {
    val home = repository.isGoHomeActive()
    val allowed = cfg.mapZones.filter { it.mode == ZoneMode.ALLOWED }
    binding.switchRequireBoth.isEnabled = !home
    binding.switchRequireSameZone.isEnabled = !home
    binding.switchAutoAcceptInterZone.isEnabled = !home && binding.switchRequireSameZone.isChecked
    val allowInter = binding.switchRequireSameZone.isChecked
    val autoInter = binding.switchAutoAcceptInterZone.isChecked
    val mode = if (!allowInter) 0 else if (autoInter) 2 else 1
    // "em" serve para qualquer nome de area (sem errar "na"/"no"); nome que ja termina em ponto nao ganha outro
    val example = if (allowed.size >= 2) "Ex.: embarque em ${allowed[0].name} e destino em ${allowed[1].name.trim()}".let { if (it.endsWith(".")) it else "$it." }
    else "Ex.: embarque numa área verde e destino em outra."
    val interHint = when (mode) {
        0 -> "O app recusa, como se fosse fora da área."
        1 -> "O card fica roxo e você decide na hora."
        else -> "O app aceita sozinho só com destino nas áreas escolhidas. Nas outras, o card fica roxo e você decide."
    }

    val card = v.card()
    if (home) {
        card.addView(v.noteIn("Modo Casa ativo: só passam corridas com destino na Casa. As regras abaixo voltam quando você sair.", R.drawable.v7_ic_home))
        card.addView(v.divider())
    }
    card.addView(
        ruleBlock(
            v, V7.Tone.OK, R.drawable.v7_ic_check,
            "Dentro da área", "Segue a proposta: valor, R$/h, distância e nota.",
            inlineSwitch(
                v,
                "Embarque e destino na área",
                if (binding.switchRequireBoth.isChecked) "Os dois pontos precisam estar numa área verde." else "Desligado: só o destino precisa estar na área.",
                binding.switchRequireBoth
            )
        )
    )
    card.addView(v.divider())
    val interBody = v.vbox().apply {
        addView(v.segmented(listOf("Recusar", "Você decide", "Aceitar sozinho"), mode, accent = v.cInter, accentBorder = v.cInter) { i ->
            if (!home) setInterMode(i)
        })
        addView(v.tv(interHint, 12.5f, 400, v.cMuted, line = 1.45f), v.lp(top = v.dp(8)))
        if (mode == 2) {
            val chosen = allowed.filter { it.id in currentAutoAcceptInterZoneIds }.joinToString(", ") { it.name }
            addView(v.navRow("Destinos do aceite sozinho", chosen.ifBlank { "Nenhum escolhido" }) { v7InterZones() }.apply {
                background = v.shape(v.cElev, 14f)
                setPadding(v.dp(12), v.dp(10), v.dp(12), v.dp(10))
                minimumHeight = v.dp(52)
            }, v.lp(top = v.dp(10)))
        }
        alpha = if (home) 0.5f else 1f
    }
    card.addView(ruleBlock(v, V7.Tone.INTER, R.drawable.v7_ic_swap, "De uma área para outra", example, interBody))
    card.addView(v.divider())
    card.addView(
        ruleBlock(
            v, V7.Tone.BAD, R.drawable.v7_ic_x,
            "Fora da área ou em área proibida",
            "Recusa sempre, mesmo por 1 metro. Na 99, para abrir uma exceção, toque em “Aceitar se tocar de novo” no card.",
            v.hbox().apply { addView(v.badge("Regra fixa", V7.Tone.BAD, R.drawable.v7_ic_lock)) }
        )
    )
    return v.section("Como o app decide", null, card)
}

// ------------------------------------------------------------------ seguranca e ruas

private fun MainActivity.securitySection(v: V7): View {
    val card = v.card()
    with(v) {
        card.rows(
            v.switchRow("Recusar corrida com selo “Área de risco” (99)", null, binding.switchRejectRiskBadge),
            v.switchRow("Recusar sozinho quando o endereço for incerto", "Desligado: o card fica laranja e você decide.", binding.switchRejectUncertain)
        )
    }
    return v.section("Segurança", null, card)
}

private fun MainActivity.streetsSection(v: V7, cfg: FilterConfig): View {
    fun sub(list: List<String>, none: String) = if (list.isEmpty()) none
    else "${list.size} ${plural(list.size, "rua", "ruas")} · ${list.take(2).joinToString(", ")}${if (list.size > 2) "…" else ""}"
    val learnedSub = if (cfg.learnedPlaces.isEmpty()) {
        "Nenhum local salvo ainda (aparece no fim de corridas incertas)"
    } else {
        val n = cfg.learnedPlaces.size
        val preview = cfg.learnedPlaces.take(2).joinToString(", ") { it.label.take(22) }
        "$n ${plural(n, "local", "locais")} · $preview${if (n > 2) "…" else ""}"
    }
    val card = v.card()
    with(v) {
        card.rows(
            v.navRow("Ruas liberadas", sub(cfg.manualAllowedStreets, "Nenhuma rua liberada à mão"), v.leadIcon(R.drawable.v7_ic_check, v.cOkSoft, v.cOk)) {
                v7StreetsSheet(true)
            },
            v.navRow("Ruas bloqueadas", sub(cfg.blockedKeywords, "Nenhuma rua bloqueada"), v.leadIcon(R.drawable.v7_ic_x, v.cBadSoft, v.cBad)) {
                v7StreetsSheet(false)
            },
            v.navRow("Locais aprendidos no mapa", learnedSub, v.leadIcon(R.drawable.v7_ic_pin, v.cOkSoft, v.cOk)) {
                v7LearnedPlacesSheet()
            }
        )
    }
    return v.section("Ruas e locais", null, card)
}

// ------------------------------------------------------------------ folhas

/** Regioes: escolher a ativa, criar, renomear/excluir, enviar e receber zonas. */
internal fun MainActivity.v7RegionsSheet() {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        title(c, "Regiões", "Cada região guarda as próprias áreas e regras. Toque para usar.")
        val zones = repository.loadZonePresets()
        val activeId = repository.loadActiveZonePresetId()
        val home = repository.isGoHomeActive()
        val card = v.card()
        with(v) {
            card.rows(*zones.map { zp ->
                val on = !home && zp.id == activeId
                val ok = zp.mapZones.count { it.mode == ZoneMode.ALLOWED }
                val bad = zp.mapZones.count { it.mode == ZoneMode.BLOCKED }
                val sub = when {
                    !zp.zonesEnabled -> "Zonas desligadas: vale qualquer lugar"
                    ok + bad > 0 -> "$ok ${plural(ok, "verde", "verdes")} · $bad ${plural(bad, "proibida", "proibidas")}"
                    else -> "Sem áreas desenhadas"
                }
                val radio = FrameLayout(this@v7RegionsSheet).apply {
                    background = if (on) v.oval(v.cPrimaryFill) else v.shape(Color.TRANSPARENT, 12f, v.cBorderStrong, 2f)
                    if (on) addView(v.icon(R.drawable.v7_ic_check, 14f, Color.WHITE), FrameLayout.LayoutParams(v.dp(14), v.dp(14), Gravity.CENTER))
                    layoutParams = android.widget.LinearLayout.LayoutParams(v.dp(24), v.dp(24))
                    minimumWidth = v.dp(24)
                    minimumHeight = v.dp(24)
                }
                v.row(zp.name, sub, null, radio) {
                    sheet.close()
                    if (!on) applyZonePreset(zp)
                }
            }.toTypedArray())
        }
        c.addView(card, v.lp(top = v.dp(14)))
        twoButtons(
            c,
            v.button("Nova região", V7.Btn.TONAL, iconRes = R.drawable.v7_ic_plus) {
                sheet.close()
                v7NewZone()
            },
            v.button("Renomear ou excluir", V7.Btn.GHOST, iconRes = R.drawable.v7_ic_sliders) {
                sheet.close()
                v7ManageZone(activeId.ifBlank { zones.first().id })
            }
        )
        twoButtons(
            c,
            v.button("Enviar zonas", V7.Btn.GHOST, iconRes = R.drawable.v7_ic_share) {
                sheet.close()
                binding.btnShareZones.performClick()
            },
            v.button("Receber zonas", V7.Btn.GHOST, iconRes = R.drawable.v7_ic_download) {
                sheet.close()
                binding.btnImportZones.performClick()
            },
            topDp = 8f
        )
    }
    sheet.show()
}

/** Opcoes de uma area: ver de perto, editar no mapa, renomear, usar como Casa e a cor no card. */
internal fun MainActivity.v7AreaSheet(zoneId: Long) {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val cfg = repository.load()
        val z = cfg.mapZones.firstOrNull { it.id == zoneId }
        if (z == null) {
            title(c, "Área não encontrada", null)
            c.addView(v.button("Fechar", V7.Btn.GHOST) { sheet.close() }, v.lp(top = v.dp(16)))
            return@V7Sheet
        }
        val ok = z.mode == ZoneMode.ALLOWED
        val home = repository.isGoHomeActive()
        val isHome = ok && z.id == repository.loadHomeZoneId()
        title(c, z.name.ifBlank { "Área sem nome" }, if (ok) "Área verde: o app aceita corrida aqui." else "Área proibida: o app recusa embarque ou destino aqui.")
        val card = v.card()
        with(v) {
            card.rows(
                v.navRow("Ver no mapa", "Aproxima o mapa nesta área", v.leadIcon(R.drawable.v7_ic_target)) {
                    zoneFocusId = z.id
                    sheet.close()
                    scheduleV7Render()
                },
                if (home) v.noteIn("Saia do modo Casa para mudar as áreas.", R.drawable.v7_ic_home) else null,
                if (!home) v.navRow("Editar no mapa", "Mudar o desenho, trocar verde ↔ proibida ou apagar", v.leadIcon(R.drawable.v7_ic_pencil)) {
                    sheet.close()
                    binding.btnOpenMap.performClick()
                } else null,
                if (!home) v.navRow("Renomear", null, v.leadIcon(R.drawable.v7_ic_sliders)) {
                    v7TextSheet("Renomear área", z.name, "Nome da área", sheet) { name ->
                        val latest = repository.load()
                        repository.save(latest.copy(mapZones = latest.mapZones.map { if (it.id == z.id) it.copy(name = name) else it }))
                        syncActiveZonePresetFromConfig(repository.load())
                        sheet.toast("Nome salvo")
                    }
                } else null,
                if (!home && ok) v.navRow(
                    if (isHome) "Esta é a sua Casa" else "Usar como Casa",
                    "O Ir p/ Casa leva para esta área",
                    v.leadIcon(R.drawable.v7_ic_home, v.cWarnSoft, v.cWarn)
                ) {
                    repository.saveHomeZoneId(z.id)
                    sheet.close()
                    v7Toast("Casa: ${z.name}. O Ir p/ Casa leva para cá.")
                } else null,
                if (!home && ok && cfg.zoneCardColorsEnabled) colorDots(v, z) { sheet.render() } else null
            )
        }
        c.addView(card, v.lp(top = v.dp(14)))
        c.addView(v.button("Fechar", V7.Btn.GHOST) { sheet.close() }, v.lp(top = v.dp(16)))
    }
    sheet.onClosed = { scheduleV7Render() }
    sheet.show()
}

/** Bolinhas de cor de uma area (a cor do card quando a corrida vai para ela). */
private fun MainActivity.colorDots(v: V7, z: MapZone, onPicked: () -> Unit): View {
    val current = z.cardColorHex.ifBlank { CardPalette.DEFAULT_ZONE_COLOR }
    return v.vbox().apply {
        setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(14))
        addView(v.tv("Cor no card", 14.5f, 700, v.cText))
        val dots = v.hbox()
        CardPalette.ZONE_COLORS.forEachIndexed { i, (n, hex) ->
            val on = current.equals(hex, ignoreCase = true)
            val dotColor = Color.parseColor(hex)
            val lightDotOnLight = !v.isNight && CardPalette.relativeLuminance(dotColor) > 0.72
            val ringColor = when {
                on -> v.cText
                lightDotOnLight -> 0xFF94A3B8.toInt()
                else -> v.cBorder
            }
            val inset = when {
                on -> v.dp(3)
                lightDotOnLight -> v.dp(2f)
                else -> v.dp(1)
            }
            dots.addView(View(context).apply {
                background = android.graphics.drawable.LayerDrawable(arrayOf(
                    v.oval(ringColor),
                    v.oval(dotColor)
                )).apply {
                    setLayerInset(1, inset, inset, inset, inset)
                }
                contentDescription = n
                v.pressable(this, 19f) {
                    val latest = repository.load()
                    repository.save(latest.copy(mapZones = latest.mapZones.map { if (it.id == z.id) it.copy(cardColorHex = hex) else it }))
                    syncActiveZonePresetFromConfig(repository.load())
                    onPicked()
                }
            }, v.lp(v.dp(38), v.dp(38), start = if (i > 0) v.dp(8) else 0))
        }
        val scroller = android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(dots, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        addView(scroller, v.lp(top = v.dp(10)))
    }
}

/** Ruas liberadas ou bloqueadas: a lista (tocar no x tira) e o campo para pôr mais uma. */
internal fun MainActivity.v7StreetsSheet(allowed: Boolean) {
    var text = ""
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val cfg = repository.load()
        val list = if (allowed) cfg.manualAllowedStreets else cfg.blockedKeywords
        val regionName = activeRegion().name
        title(
            c,
            if (allowed) "Ruas liberadas" else "Ruas bloqueadas",
            if (allowed) "Contam como dentro da sua área em $regionName." else "O app recusa corrida com embarque ou destino nestas ruas, em $regionName."
        )
        val body = v.vbox()
        if (list.isEmpty()) {
            body.addView(v.tv(if (allowed) "Nenhuma rua liberada à mão." else "Nenhuma rua bloqueada.", 13f, 400, v.cMuted))
        } else {
            body.addView(v.chipsWrap(list.map { name ->
                v.hbox().apply {
                    minimumHeight = v.dp(36)
                    setPadding(v.dp(12), 0, v.dp(4), 0)
                    background = if (allowed) v.shape(v.cOkSoft, 12f, v.cOkBorder) else v.shape(v.cBadSoft, 12f, v.cBadBorder)
                    val fg = if (allowed) v.cOk else v.cBad
                    addView(v.tv(name, 13f, 700, fg, maxLines = 1))
                    val x = FrameLayout(context).apply {
                        addView(v.icon(R.drawable.v7_ic_x, 14f, fg), FrameLayout.LayoutParams(v.dp(14), v.dp(14), Gravity.CENTER))
                        contentDescription = "Tirar $name"
                        v.pressable(this, 10f) {
                            val legacy = if (allowed) binding.edtAllowed else binding.edtBlocked
                            val before = legacy.text?.toString().orEmpty()
                            fun put(value: String) {
                                isUpdatingUi = true
                                legacy.setText(value)
                                isUpdatingUi = false
                                saveConfigFromUi(silent = true)
                                sheet.render()
                            }
                            put(before.split("\n").map { it.trim() }.filter { it.isNotEmpty() && it != name }.joinToString("\n"))
                            sheet.toast("“$name” saiu da lista", undo = { put(before) })
                        }
                    }
                    addView(x, v.lp(v.dp(32), v.dp(32), start = v.dp(2)))
                }
            }).apply {
                for (i in 0 until childCount) getChildAt(i).layoutParams = android.view.ViewGroup.MarginLayoutParams(WRAP_CONTENT, v.dp(36))
                chipSpacingHorizontal = v.dp(6)
                chipSpacingVertical = v.dp(6)
            })
        }
        val add = v.hbox()
        val field = v.field(text, "Ex.: Rua da Pedreira") { text = it }
        add.addView(field, v.lp(0, WRAP_CONTENT, 1f))
        add.addView(v.button(if (allowed) "Liberar" else "Bloquear", if (allowed) V7.Btn.TONAL else V7.Btn.DANGER, iconRes = R.drawable.v7_ic_plus) {
            val name = text.trim()
            if (name.isEmpty()) return@button
            val legacy = if (allowed) binding.edtAllowed else binding.edtBlocked
            val lines = legacy.text?.toString().orEmpty().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.none { it.equals(name, ignoreCase = true) }) {
                isUpdatingUi = true
                legacy.setText((lines + name).joinToString("\n"))
                isUpdatingUi = false
                saveConfigFromUi(silent = true)
            }
            text = ""
            sheet.toast(if (allowed) "Rua liberada: $name" else "Rua bloqueada: $name")
            sheet.render()
        }, v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(8)))
        body.addView(add, v.lp(top = v.dp(14)))
        c.addView(body, v.lp(top = v.dp(14)))
        c.addView(v.button("Concluir", V7.Btn.GHOST) { sheet.close() }, v.lp(top = v.dp(16)))
    }
    sheet.onClosed = { scheduleV7Render() }
    sheet.show()
}

/** Locais aprendidos com coordenada GPS exata confirmada pelo motorista (salvos local + copia na conta). */
internal fun MainActivity.v7LearnedPlacesSheet() {
    lateinit var sheet: V7Sheet
    val fmtDate = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault())
    sheet = V7Sheet(this) { c ->
        val list = repository.loadLearnedPlaces()
        title(
            c,
            "Locais aprendidos no mapa",
            "Endereços com ponto GPS exato salvo por você no fim de corridas incertas. Continuam respeitando suas zonas verdes e proibidas e ficam copiados na sua conta."
        )
        if (list.isEmpty()) {
            c.addView(
                v.tv(
                    "Nenhum local salvo ainda. Quando aceitar uma corrida com local incerto, o botão “📍 Salvar ponto exato” aparece na tela de avaliação.",
                    13.5f, 400, v.cMuted, line = 1.45f
                ),
                v.lp(top = v.dp(14))
            )
        } else {
            val card = v.card()
            with(v) {
                card.rows(*list.map { p ->
                    val coords = String.format(java.util.Locale.US, "%.5f, %.5f", p.lat, p.lng)
                    val whenTxt = if (p.savedAt > 0L) " · ${fmtDate.format(java.util.Date(p.savedAt))}" else ""
                    val del = FrameLayout(this@v7LearnedPlacesSheet).apply {
                        addView(v.icon(R.drawable.v7_ic_x, 16f, v.cBad), FrameLayout.LayoutParams(v.dp(16), v.dp(16), Gravity.CENTER))
                        contentDescription = "Remover ${p.label}"
                        v.pressable(this, 12f) {
                            repository.removeLearnedPlace(p.key)
                            com.ligeirinho.filtrocorridas.account.SyncManager.syncInBackground(this@v7LearnedPlacesSheet)
                            sheet.render()
                            sheet.toast("Local removido", undo = {
                                repository.saveLearnedPlaces(listOf(p))
                                com.ligeirinho.filtrocorridas.account.SyncManager.syncInBackground(this@v7LearnedPlacesSheet)
                                sheet.render()
                            })
                        }
                    }.apply {
                        layoutParams = android.widget.LinearLayout.LayoutParams(v.dp(36), v.dp(36))
                        minimumWidth = v.dp(36)
                        minimumHeight = v.dp(36)
                    }
                    v.row(p.label, "$coords$whenTxt", v.leadIcon(R.drawable.v7_ic_pin, v.cOkSoft, v.cOk), del)
                }.toTypedArray())
            }
            c.addView(card, v.lp(top = v.dp(14)))
            c.addView(v.button("Apagar todos os locais salvos", V7.Btn.DANGER) {
                val backup = list
                repository.clearLearnedPlaces()
                com.ligeirinho.filtrocorridas.account.SyncManager.syncInBackground(this@v7LearnedPlacesSheet)
                sheet.render()
                sheet.toast("Locais aprendidos apagados", undo = {
                    repository.saveLearnedPlaces(backup)
                    com.ligeirinho.filtrocorridas.account.SyncManager.syncInBackground(this@v7LearnedPlacesSheet)
                    sheet.render()
                })
            }, v.lp(top = v.dp(12)))
        }
        c.addView(v.button("Concluir", V7.Btn.GHOST) { sheet.close() }, v.lp(top = v.dp(16)))
    }
    sheet.onClosed = { scheduleV7Render() }
    sheet.show()
}

/** Zonas verdes de todas as regioes (sem repetir), para escolher a Casa. */
internal fun MainActivity.allAllowedZones(): List<MapZone> =
    (repository.load().mapZones + repository.loadZonePresets().flatMap { it.mapZones })
        .distinctBy { it.id }
        .filter { it.mode == ZoneMode.ALLOWED }
