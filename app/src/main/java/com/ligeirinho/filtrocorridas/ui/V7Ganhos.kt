package com.ligeirinho.filtrocorridas.ui

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// Aba Ganhos do V7: Resumo (hoje e 7 dias), Corridas (fotos + historico) e Fixos (passageiros fixos).

internal fun MainActivity.renderV7Ganhos() {
    val box = binding.v7Ganhos
    val v = V7(this)
    val cfg = repository.load()
    box.removeAllViews()
    v7Banner(v)?.let { box.addView(it, v.lp(start = v.dp(16), end = v.dp(16), bottom = v.dp(8))) }
    box.addView(v.pageHeader("Ganhos", "Quanto sobrou e o que o filtro fez"))
    val seg = v.segmented(listOf("Resumo", "Corridas", "Fixos"), ganhosActiveSegment.coerceIn(0, 2)) {
        ganhosActiveSegment = it
        renderV7Ganhos()
    }
    val parts: List<View?> = when (ganhosActiveSegment) {
        1 -> corridasParts(v, cfg)
        2 -> fixosParts(v)
        else -> resumoParts(v, cfg)
    }
    box.addView(v.pad(seg, *parts.toTypedArray()))
}

// ------------------------------------------------------------------- resumo

private fun MainActivity.resumoParts(v: V7, cfg: FilterConfig): List<View?> {
    val st = v7.stats
    // O painel completo (despesas, metas, historico) fica sempre a um toque, mesmo sem corrida recente
    val open = v.button("Abrir painel completo de Ganhos", V7.Btn.TONAL, iconRes = R.drawable.v7_ic_chart) {
        startActivity(Intent(this, EarningsActivity::class.java))
    }
    val hasAny = st != null && (st.ridesToday > 0 || st.weekTotal > 0.0 || st.byWeekday.any { it.daysCount > 0 })
    if (st == null || !hasAny) {
        return listOf(emptyCard(v, "Nenhuma corrida hoje ainda", "Assim que o filtro ler a primeira oferta, os números aparecem aqui."), open)
    }

    // Filtro adicional por dia da semana (Hoje | Seg | Ter | Qua | Qui | Sex | Sáb | Dom)
    val wdChips = v.chipsScroll(
        listOf(
            v.chip("Hoje", v7.ganhosWeekday == -1) {
                v7.ganhosWeekday = -1
                renderV7Ganhos()
            }
        ) + st.byWeekday.map { ws ->
            v.chip(ws.shortLabel, v7.ganhosWeekday == ws.dayOfWeek) {
                v7.ganhosWeekday = if (v7.ganhosWeekday == ws.dayOfWeek) -1 else ws.dayOfWeek
                renderV7Ganhos()
            }
        }
    )

    val selectedWd = st.byWeekday.firstOrNull { it.dayOfWeek == v7.ganhosWeekday }
    val kpi = v.vbox().apply {
        setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
        background = v.shape(v.cCard, 20f, v.cBorder)
        val h = v.hbox()
        if (selectedWd == null) {
            h.addView(v.tv("LÍQUIDO HOJE", 12.5f, 800, v.cMuted, letter = 0.06f), v.lp(0, WRAP_CONTENT, 1f))
            if (st.weekAvg > 0.0 && st.ridesToday > 0) {
                val pct = ((st.netToday / st.weekAvg - 1.0) * 100).roundToInt()
                h.addView(v.badge(
                    if (pct >= 0) "+$pct% vs. a média" else "$pct% vs. a média",
                    if (pct >= 0) V7.Tone.OK else V7.Tone.BAD
                ))
            }
            addView(h)
            addView(v.tv(moneyBr(st.netToday), 34f, 800, v.cText, tnum = true, letter = -0.02f), v.lp(top = v.dp(4)))
        } else {
            h.addView(v.tv("${selectedWd.fullLabel.uppercase(Locale.getDefault())} · 30 DIAS", 12.5f, 800, v.cPrimary, letter = 0.06f), v.lp(0, WRAP_CONTENT, 1f))
            h.addView(v.badge(
                if (selectedWd.daysCount == 1) "1 dia" else "${selectedWd.daysCount} dias",
                if (selectedWd.daysCount > 0) V7.Tone.PRI else V7.Tone.MUT
            ))
            addView(h)
            addView(v.tv(moneyBr(selectedWd.netTotal), 34f, 800, v.cText, tnum = true, letter = -0.02f), v.lp(top = v.dp(4)))
            if (selectedWd.daysCount > 0) {
                addView(
                    v.tv(
                        "Média ${moneyBr(selectedWd.netAvg)}/dia · Bruto ${moneyBr(selectedWd.grossTotal)} · Custos −${moneyBr(selectedWd.fuelTotal + selectedWd.expTotal)}",
                        12.5f, 500, v.cMuted, tnum = true, line = 1.35f
                    ),
                    v.lp(top = v.dp(2))
                )
            }
        }
        val grid = v.hbox(center = false)
        fun stat(label: String, value: String, color: Int) = v.vbox().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(v.tv(label, 12f, 600, v.cMuted, gravity = Gravity.CENTER))
            addView(v.tv(value, 15f, 800, color, tnum = true, gravity = Gravity.CENTER), v.lp(WRAP_CONTENT, WRAP_CONTENT, top = v.dp(2)))
        }
        val hrVal = selectedWd?.hourlyAvg ?: st.hourlyToday
        val kmVal = selectedWd?.perKmAvg ?: st.perKmToday
        val rCount = selectedWd?.ridesTotal ?: st.ridesToday
        grid.addView(stat("Líquido/h", "R$ ${hrVal.roundToInt()}/h", v.cOk), v.lp(0, WRAP_CONTENT, 1f))
        grid.addView(stat("Por km", moneyBr(kmVal), v.cText), v.lp(0, WRAP_CONTENT, 1f, start = v.dp(8)))
        grid.addView(stat("Corridas", rCount.toString(), v.cText), v.lp(0, WRAP_CONTENT, 1f, start = v.dp(8)))
        addView(v.divider(), v.lp(MATCH_PARENT, v.dp(1), top = v.dp(12)))
        addView(grid, v.lp(top = v.dp(12)))
    }

    val week = v.vbox().apply {
        setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
        background = v.shape(v.cCard, 20f, v.cBorder)
        val h = v.hbox()
        h.addView(v.tv("Últimos 7 dias (líquido)", 14.5f, 700, v.cText), v.lp(0, WRAP_CONTENT, 1f))
        h.addView(v.tv(moneyBr(st.weekTotal), 14.5f, 800, v.cPrimary, tnum = true))
        addView(h)
        val max = (st.week.maxOfOrNull { it.second } ?: 0.0).coerceAtLeast(1.0)
        val bars = v.hbox(center = false).apply { gravity = Gravity.BOTTOM }
        st.week.forEachIndexed { i, (day, value) ->
            val today = i == st.week.lastIndex
            val col = v.vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                addView(v.tv(value.roundToInt().toString(), 11f, 600, v.cMuted, tnum = true, gravity = Gravity.CENTER))
                val barH = (value / max * 84).roundToInt().coerceAtLeast(if (value > 0) 3 else 0)
                addView(View(context).apply {
                    background = GradientDrawable().apply {
                        setColor(if (today) v.cOkFill else v.cPrimaryFill)
                        val r7 = v.dpf(7f)
                        val r3 = v.dpf(3f)
                        cornerRadii = floatArrayOf(r7, r7, r7, r7, r3, r3, r3, r3)
                    }
                    alpha = if (today) 1f else 0.72f
                }, v.lp(MATCH_PARENT, v.dp(barH), top = v.dp(5)))
                addView(v.tv(day, 11.5f, 700, if (today) v.cOk else v.cMuted, gravity = Gravity.CENTER), v.lp(WRAP_CONTENT, WRAP_CONTENT, top = v.dp(5)))
            }
            bars.addView(col, v.lp(0, MATCH_PARENT, 1f, start = if (i > 0) v.dp(8) else 0))
        }
        addView(bars, v.lp(MATCH_PARENT, v.dp(120), top = v.dp(12), bottom = v.dp(10)))
        val foot = if (st.grossToday > 0.0) {
            val left = ((st.netToday / st.grossToday) * 100.0).coerceIn(0.0, 100.0)
            "Bruto ${moneyBr(st.grossToday)} · ${FilterConfig.fuelNoun(cfg.fuelType)} −${moneyBr(st.fuelToday + st.expToday)} · sobra ${br(left, 1)}%"
        } else "As corridas avaliadas e aceitas aparecem aqui."
        addView(v.tv(foot, 12.5f, 400, v.cMuted, tnum = true, line = 1.4f))
    }

    // Cartao "Por dia da semana (ultimos 30 dias)": compara Seg..Dom lado a lado e filtra ao tocar
    val weekdayCard = if (st.byWeekday.any { it.daysCount > 0 }) {
        val bestDow = st.byWeekday.filter { it.daysCount > 0 }.maxByOrNull { it.netAvg }?.dayOfWeek
        val maxAvg = st.byWeekday.maxOfOrNull { it.netAvg.coerceAtLeast(0.0) }?.coerceAtLeast(1.0) ?: 1.0
        v.vbox().apply {
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(14))
            background = v.shape(v.cCard, 20f, v.cBorder)
            val head = v.hbox()
            head.addView(v.tv("Por dia da semana (30d)", 14.5f, 700, v.cText), v.lp(0, WRAP_CONTENT, 1f))
            head.addView(v.tv("média líq./dia", 12f, 600, v.cMuted))
            addView(head)
            addView(v.tv("Toque em um dia para filtrar o resumo acima.", 12f, 400, v.cMuted), v.lp(top = v.dp(2), bottom = v.dp(10)))
            st.byWeekday.forEachIndexed { idx, ws ->
                val active = v7.ganhosWeekday == ws.dayOfWeek
                val isBest = ws.dayOfWeek == bestDow && ws.netAvg > 0.0
                val row = v.vbox().apply {
                    setPadding(v.dp(10), v.dp(8), v.dp(10), v.dp(8))
                    background = v.shape(if (active) v.cPrimarySoft else Color.TRANSPARENT, 12f, if (active) v.cPrimaryBorder else Color.TRANSPARENT)
                    val topLine = v.hbox()
                    val nameLbl = if (isBest) "${ws.shortLabel} ★" else ws.shortLabel
                    topLine.addView(
                        v.tv(nameLbl, 13.5f, 800, when { active -> v.cPrimary; isBest -> v.cOk; else -> v.cText }),
                        v.lp(v.dp(46), WRAP_CONTENT)
                    )
                    val meta = if (ws.daysCount > 0) {
                        "${ws.ridesTotal} corr. · ${ws.daysCount}d" + (if (ws.hourlyAvg > 0.0) " · R$ ${ws.hourlyAvg.roundToInt()}/h" else "")
                    } else "sem rodagem"
                    topLine.addView(v.tv(meta, 12f, 500, v.cMuted, tnum = true, maxLines = 1), v.lp(0, WRAP_CONTENT, 1f, start = v.dp(4)))
                    topLine.addView(
                        v.tv(
                            if (ws.daysCount > 0) moneyBr(ws.netAvg) else "—",
                            13.5f, 800,
                            when {
                                ws.daysCount == 0 -> v.cMuted
                                ws.netAvg < 0 -> v.cBad
                                isBest -> v.cOk
                                else -> v.cText
                            },
                            tnum = true
                        ),
                        v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(8))
                    )
                    addView(topLine)
                    val barTrack = FrameLayout(context).apply {
                        background = v.shape(v.cElev, 99f)
                        if (ws.daysCount > 0 && ws.netAvg > 0.0) {
                            val fillPct = (ws.netAvg / maxAvg).coerceIn(0.04, 1.0)
                            val barWrap = v.hbox()
                            barWrap.addView(View(context).apply {
                                background = v.shape(if (isBest) v.cOkFill else v.cPrimaryFill, 99f)
                            }, v.lp(0, MATCH_PARENT, fillPct.toFloat()))
                            if (fillPct < 0.999) {
                                barWrap.addView(View(context), v.lp(0, MATCH_PARENT, (1.0 - fillPct).toFloat()))
                            }
                            addView(barWrap, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                        }
                    }
                    addView(barTrack, v.lp(MATCH_PARENT, v.dp(6), top = v.dp(6)))
                    v.pressable(this, 12f) {
                        v7.ganhosWeekday = if (v7.ganhosWeekday == ws.dayOfWeek) -1 else ws.dayOfWeek
                        renderV7Ganhos()
                    }
                }
                addView(row, v.lp(top = if (idx > 0) v.dp(2) else 0))
            }
        }
    } else null

    return listOf(wdChips, kpi, week, weekdayCard, open)
}

// ----------------------------------------------------------------- corridas

private const val V7_HISTORY_PAGE = 30

private fun MainActivity.corridasParts(v: V7, cfg: FilterConfig): List<View?> {
    val (shotCount, _) = ConfigRepository.getRideScreenshotsStats(this)
    val photos = v.card()
    with(v) {
        photos.rows(
            v.switchRow("Salvar foto de cada corrida", "Guarda um print de cada oferta para você conferir depois.", binding.switchSaveRideScreenshots),
            if (cfg.saveRideScreenshotsEnabled) v.vbox().apply {
                setPadding(v.dp(16), v.dp(10), v.dp(16), v.dp(12))
                val activeFilter = FilterConfig.normalizeScreenshotFilter(cfg.saveScreenshotFilter)
                addView(v.tv("Quais ofertas fotografar", 13.5f, 700, v.cText, line = 1.3f))
                addView(v.chipsWrap(FilterConfig.SCREENSHOT_FILTER_OPTIONS.map { (key, label) ->
                    v.chip(label, activeFilter == key) {
                        val updated = repository.load().copy(saveScreenshotFilter = key)
                        repository.save(updated)
                        scheduleV7Render()
                    }
                }), v.lp(top = v.dp(8)))
            } else null,
            v.row(
                if (shotCount > 0) "$shotCount foto${if (shotCount == 1) "" else "s"} guardada${if (shotCount == 1) "" else "s"}" else "Nenhuma foto guardada",
                "Guarda no máximo ${cfg.maxRideHistory}. As mais antigas saem sozinhas.",
                v.button("Apagar fotos", V7.Btn.DANGER, small = true, enabled = shotCount > 0) { v7ClearShots(shotCount) }
            )
        )
    }
    val items = repository.getRideHistory()
    val countMoto = items.count { it.vehicleProfile == VehicleProfile.MOTO.key }
    val countCarro = items.count { it.vehicleProfile == VehicleProfile.CARRO.key }
    val vehicleChoices = listOf(
        "ATIVO" to "${cfg.vehicleProfile.label} (atual)",
        "MOTO" to "Moto ($countMoto)",
        "CARRO" to "Carro ($countCarro)",
        "TODOS" to "Todos (${items.size})"
    )
    val vehicleChips = v.chipsScroll(vehicleChoices.map { (key, label) ->
        v.chip(label, v7.histVehicleFilter == key) {
            v7.histVehicleFilter = key
            historyShown = V7_HISTORY_PAGE
            renderV7Ganhos()
        }
    })
    val byVehicleItems = when (v7.histVehicleFilter) {
        "ATIVO" -> items.filter { it.vehicleProfile == cfg.vehicleProfile.key }
        "MOTO" -> items.filter { it.vehicleProfile == VehicleProfile.MOTO.key }
        "CARRO" -> items.filter { it.vehicleProfile == VehicleProfile.CARRO.key }
        else -> items
    }
    val todayKey = EarningsStore.dayKey(System.currentTimeMillis())
    val yestCal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    val yesterdayKey = EarningsStore.dayKey(yestCal.timeInMillis)

    // 1) Filtro por dia / dia da semana (Todos | Hoje | Ontem | Seg..Dom)
    val dayChoices = listOf(
        "TODOS" to "Todos os dias",
        "HOJE" to "Hoje",
        "ONTEM" to "Ontem",
        "WD_${Calendar.MONDAY}" to "Seg",
        "WD_${Calendar.TUESDAY}" to "Ter",
        "WD_${Calendar.WEDNESDAY}" to "Qua",
        "WD_${Calendar.THURSDAY}" to "Qui",
        "WD_${Calendar.FRIDAY}" to "Sex",
        "WD_${Calendar.SATURDAY}" to "Sáb",
        "WD_${Calendar.SUNDAY}" to "Dom"
    )
    fun matchesDay(item: RideHistoryItem, dayFilter: String): Boolean {
        if (dayFilter == "TODOS") return true
        val ts = item.id.takeIf { it > 1_000_000_000_000L } ?: return true
        return when {
            dayFilter == "HOJE" -> EarningsStore.dayKey(ts) == todayKey
            dayFilter == "ONTEM" -> EarningsStore.dayKey(ts) == yesterdayKey
            dayFilter.startsWith("WD_") -> {
                val targetDow = dayFilter.removePrefix("WD_").toIntOrNull() ?: return true
                val cal = Calendar.getInstance().apply { timeInMillis = ts }
                cal.get(Calendar.DAY_OF_WEEK) == targetDow
            }
            else -> true
        }
    }
    val byDayItems = byVehicleItems.filter { matchesDay(it, v7.histDayFilter) }
    val countOk = byDayItems.count { it.isInsideArea }
    val countBad = byDayItems.size - countOk
    val count99 = byDayItems.count { it.appTag() == "99" }
    val countUber = byDayItems.count { it.appTag() == "UBER" }

    // 2) Filtro por resultado e app (com contadores ao vivo)
    val statusFilters = listOf(
        "Todas" to "Todas (${byDayItems.size})",
        "Aceitáveis" to "Aceitáveis ($countOk)",
        "Recusadas" to "Recusadas ($countBad)",
        "99" to "99 ($count99)",
        "Uber" to "Uber ($countUber)"
    )
    val statusChips = v.chipsScroll(statusFilters.map { (key, label) ->
        v.chip(label, v7.histFilter == key) {
            v7.histFilter = key
            historyShown = V7_HISTORY_PAGE
            renderV7Ganhos()
        }
    })
    val dayChips = v.chipsScroll(dayChoices.map { (key, label) ->
        v.chip(label, v7.histDayFilter == key) {
            v7.histDayFilter = key
            historyShown = V7_HISTORY_PAGE
            renderV7Ganhos()
        }
    })

    val filtered = byDayItems.filter {
        when (v7.histFilter) {
            "Aceitáveis" -> it.isInsideArea
            "Recusadas" -> !it.isInsideArea
            "99" -> it.appTag() == "99"
            "Uber" -> it.appTag() == "UBER"
            else -> true
        }
    }

    val list = v.vbox()
    if (filtered.isEmpty()) {
        list.addView(emptyCard(v, "Nada por aqui", if (items.isEmpty()) "As corridas lidas aparecem nesta lista." else "Nenhuma corrida com esse filtro."))
    } else {
        val shown = historyShown.coerceAtLeast(V7_HISTORY_PAGE)
        val visible = filtered.take(shown)
        val dayFmt = SimpleDateFormat("dd/MM", com.ligeirinho.filtrocorridas.util.PT_BR)
        val dowFull = arrayOf("", "Domingo", "Segunda", "Terça", "Quarta", "Quinta", "Sexta", "Sábado")

        // Agrupa visualmente por dia com cabecalho separado e resumo do dia
        val grouped = LinkedHashMap<String, MutableList<RideHistoryItem>>()
        visible.forEach { item ->
            val key = if (item.id > 1_000_000_000_000L) EarningsStore.dayKey(item.id) else "sem_data"
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }
        var groupIdx = 0
        grouped.forEach { (dk, dayList) ->
            val firstTs = dayList.first().id
            val dayTitle = when (dk) {
                todayKey -> "Hoje · ${dayFmt.format(Date(firstTs))}"
                yesterdayKey -> "Ontem · ${dayFmt.format(Date(firstTs))}"
                "sem_data" -> "Histórico anterior"
                else -> {
                    val cal = Calendar.getInstance().apply { timeInMillis = firstTs }
                    "${dowFull[cal.get(Calendar.DAY_OF_WEEK)]} · ${dayFmt.format(Date(firstTs))}"
                }
            }
            val dayAllForKey = filtered.filter {
                (if (it.id > 1_000_000_000_000L) EarningsStore.dayKey(it.id) else "sem_data") == dk
            }
            val dayOk = dayAllForKey.count { it.isInsideArea }
            val dayBad = dayAllForKey.size - dayOk

            val header = v.hbox().apply {
                setPadding(v.dp(4), if (groupIdx > 0) v.dp(16) else v.dp(4), v.dp(4), v.dp(8))
                addView(v.tv(dayTitle, 13.5f, 800, v.cText), v.lp(0, WRAP_CONTENT, 1f))
                addView(v.tv("$dayOk ✓  ·  $dayBad ✕", 12f, 700, v.cMuted, tnum = true))
            }
            list.addView(header)
            dayList.forEachIndexed { i, item ->
                val globalIdx = filtered.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                list.addView(rideCard(v, item) { showV7RideGallery(filtered, globalIdx) }, v.lp(top = if (i > 0) v.dp(8) else 0))
            }
            groupIdx++
        }

        if (filtered.size > shown) {
            val more = minOf(V7_HISTORY_PAGE, filtered.size - shown)
            list.addView(v.button("Mostrar mais $more (restam ${filtered.size - shown})", V7.Btn.GHOST) {
                historyShown = shown + V7_HISTORY_PAGE
                renderV7Ganhos()
            }, v.lp(top = v.dp(12)))
        }
    }
    return listOf(photos, vehicleChips, statusChips, dayChips, list, if (filtered.isNotEmpty()) v.hint("Toque numa corrida para ver a foto ou liberar e bloquear a rua.") else null)
}

private fun MainActivity.rideCard(v: V7, item: RideHistoryItem, onClick: () -> Unit): View = v.vbox().apply {
    val isInter = item.reason.contains("Entre zonas", ignoreCase = true) || item.reason.contains("⇄")
    val accentColor = when {
        isInter -> v.cInter
        item.isInsideArea -> v.cOkFill
        else -> v.cBad
    }
    setPadding(v.dp(16), v.dp(12), v.dp(14), v.dp(12))
    // Faixa colorida lateral de 4dp para diferenciar visualmente Aceitavel / Entre zonas / Recusada
    background = LayerDrawable(arrayOf(
        v.shape(v.cCard, 18f, v.cBorder),
        GradientDrawable().apply {
            val r = v.dpf(18f)
            cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
            setColor(accentColor)
        }
    )).apply {
        setLayerWidth(1, v.dp(4))
        setLayerGravity(1, Gravity.START or Gravity.FILL_VERTICAL)
    }

    val head = v.hbox()
    item.appTag()?.let { tag ->
        val is99 = tag == "99"
        val (bg, fg) = when {
            is99 -> 0xFFFFD43B.toInt() to 0xFF111111.toInt()
            v.isNight -> Color.WHITE to 0xFF111111.toInt()
            else -> 0xFF111111.toInt() to Color.WHITE
        }
        head.addView(v.tv(if (is99) "99" else "UBER", 11f, 800, fg, letter = 0.03f).apply {
            setPadding(v.dp(7), v.dp(2), v.dp(7), v.dp(2))
            background = v.shape(bg, 6f)
        }, v.lp(WRAP_CONTENT, WRAP_CONTENT, end = v.dp(8)))
    }
    if (item.priceText.isNotBlank()) head.addView(v.tv(item.priceText, 15f, 800, v.cText, tnum = true), v.lp(WRAP_CONTENT, WRAP_CONTENT, end = v.dp(8)))
    val extra = listOf(item.pricePerKmText, item.hourlyRateText, item.ratingText).filter { it.isNotBlank() }.joinToString(" · ")
    head.addView(v.tv(extra, 12.5f, 500, v.cMuted, tnum = true, maxLines = 1), v.lp(0, WRAP_CONTENT, 1f))
    val statusBadge = when {
        isInter -> v.badge("Entre zonas", V7.Tone.INTER)
        item.isInsideArea -> v.badge("Aceitável", V7.Tone.OK)
        else -> v.badge("Recusada", V7.Tone.BAD)
    }
    head.addView(statusBadge, v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6)))
    addView(head)

    // Origem e Destino claramente separados em duas linhas
    val pickupClean = item.cleanPickup()
    if (pickupClean.isNotBlank()) {
        val pRow = v.hbox(center = false)
        pRow.addView(v.tv("●", 10f, 800, v.cOk), v.lp(v.dp(14), WRAP_CONTENT, top = v.dp(3)))
        pRow.addView(v.tv(pickupClean, 13f, 500, v.cMuted, line = 1.3f, maxLines = 1), v.lp(0, WRAP_CONTENT, 1f))
        addView(pRow, v.lp(top = v.dp(7)))
    }
    val dropClean = item.dropoffAddress.trim()
    if (dropClean.isNotBlank()) {
        val dRow = v.hbox(center = false)
        dRow.addView(v.tv("■", 9f, 800, v.cPrimary), v.lp(v.dp(14), WRAP_CONTENT, top = v.dp(4)))
        dRow.addView(v.tv(dropClean, 14f, 700, v.cText, line = 1.3f, maxLines = 2), v.lp(0, WRAP_CONTENT, 1f))
        addView(dRow, v.lp(top = v.dp(3)))
    }

    // Rodape: horario + motivo + selo de foto se houver
    val hasShot = item.screenshotPath.isNotBlank() && File(item.screenshotPath).exists()
    val foot = v.hbox(center = false)
    foot.addView(v.tv(item.timeFormatted, 12f, 700, v.cMuted, tnum = true), v.lp(WRAP_CONTENT, WRAP_CONTENT, end = v.dp(8)))
    if (item.reason.isNotBlank()) {
        foot.addView(
            v.tv(item.reason, 12f, 500, if (item.isInsideArea) v.cMuted else v.cBad, line = 1.35f, maxLines = 2),
            v.lp(0, WRAP_CONTENT, 1f)
        )
    } else {
        foot.addView(View(context), v.lp(0, v.dp(1), 1f))
    }
    if (hasShot) {
        foot.addView(v.icon(R.drawable.v7_ic_image, 14f, v.cPrimary), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(6), top = v.dp(1)))
    }
    addView(foot, v.lp(top = v.dp(6)))

    v.pressable(this, 18f) { onClick() }
}

private fun MainActivity.v7ClearShots(count: Int) {
    v7Confirm(
        "Apagar $count foto${if (count == 1) "" else "s"}?",
        "As fotos das corridas saem do celular. O histórico continua. Não dá para desfazer.",
        "Apagar fotos",
        danger = true
    ) {
        val removed = repository.clearAllRideScreenshots()
        renderRideHistory(repository.getRideHistory())
        updateRideShotsStatsUi()
        v7Toast(if (removed == 1) "1 foto apagada" else "$removed fotos apagadas")
        scheduleV7Render()
    }
}

// --------------------------------------------------------------------- fixos

private fun MainActivity.fixosParts(v: V7): List<View?> {
    val alerts = v.card()
    with(v) {
        alerts.rows(v.switchRow("Avisar antes do horário", "Salve clientes fixos e receba um aviso antes do horário de cada um.", binding.switchFavAlerts))
    }
    val favs = repository.getFavorites()
    if (favs.isEmpty()) {
        return listOf(alerts, emptyCard(v, "Nenhum passageiro fixo", "Em Corridas, toque numa corrida e use “Salvar como passageiro fixo”."))
    }
    val list = v.vbox()
    favs.forEachIndexed { i, f ->
        val name = f.passengerName.ifBlank { "Passageiro das ${f.rideTimeFormatted}" }
        val card = v.hbox(center = false).apply {
            setPadding(v.dp(14), v.dp(14), v.dp(14), v.dp(14))
            background = v.shape(v.cCard, 20f, v.cBorder)
            addView(FrameLayout(context).apply {
                background = v.shape(v.cPrimaryFill, 14f)
                addView(v.tv(name.first().uppercase(), 16f, 800, Color.WHITE, gravity = Gravity.CENTER), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            }, v.lp(v.dp(44), v.dp(44)))
            val main = v.vbox()
            main.addView(v.tv(name, 14.5f, 700, v.cText, line = 1.3f))
            val whenRow = v.hbox().apply {
                addView(v.icon(R.drawable.v7_ic_clock, 14f, v.cMuted))
                addView(v.tv(listOf(f.dateFormatted, f.rideTimeFormatted).filter { it.isNotBlank() }.joinToString(" · "), 12.5f, 400, v.cMuted), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(4)))
            }
            main.addView(whenRow, v.lp(top = v.dp(2)))
            main.addView(v.tv("${f.pickupAddress} → ${f.dropoffAddress}", 12.5f, 400, v.cMuted, line = 1.4f, maxLines = 2), v.lp(top = v.dp(2)))
            val badges = v.badges(
                f.priceText.takeIf { it.isNotBlank() }?.let { v.badge(it, V7.Tone.PRI) },
                f.ratingText.takeIf { it.isNotBlank() }?.let { v.badge(if (it.startsWith("★")) it else "★ $it", V7.Tone.WARN) }
            )
            main.addView(badges, v.lp(top = v.dp(6)))
            addView(main, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(12)))
            addView(FrameLayout(context).apply {
                background = v.shape(v.cElev, 12f, v.cBorder)
                addView(v.icon(R.drawable.v7_ic_trash, 18f, v.cMuted), FrameLayout.LayoutParams(v.dp(18), v.dp(18), Gravity.CENTER))
                contentDescription = "Tirar $name dos fixos"
                v.pressable(this, 12f) {
                    repository.deleteFavorite(f.id)
                    scheduleV7Render()
                    v7Toast("$name saiu dos fixos", undo = {
                        repository.addFavorite(f)
                        scheduleV7Render()
                    })
                }
            }, v.lp(v.dp(44), v.dp(44), start = v.dp(12)))
        }
        list.addView(card, v.lp(top = if (i > 0) v.dp(10) else 0))
    }
    val map = v.button("Ver no mapa", V7.Btn.TONAL, iconRes = R.drawable.v7_ic_map) {
        startActivity(Intent(this, FavoritesActivity::class.java))
    }
    return listOf(alerts, list, map)
}

private fun emptyCard(v: V7, title: String, sub: String): View = v.vbox().apply {
    gravity = Gravity.CENTER_HORIZONTAL
    setPadding(v.dp(18), v.dp(22), v.dp(18), v.dp(22))
    background = v.shape(v.cCard, 20f, v.cBorder)
    addView(v.tv(title, 15f, 800, v.cText, gravity = Gravity.CENTER))
    addView(v.tv(sub, 13.5f, 400, v.cMuted, line = 1.5f, gravity = Gravity.CENTER), v.lp(WRAP_CONTENT, WRAP_CONTENT, top = v.dp(4)))
}
