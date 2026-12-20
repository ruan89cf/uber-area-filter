package com.ligeirinho.filtrocorridas.ui

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ModePreset
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZonePreset
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

// Folhas (bottom sheets) do V7: teclado numerico, veiculo, editor de proposta, nova proposta,
// regioes, ruas, cores, Casa e a corrida do historico. Mesmo visual e textos do prototipo.

// ------------------------------------------------------------- teclado

internal data class KeypadSpec(
    val title: String,
    val sub: String?,
    val prefix: String,
    val suffix: String,
    val dec: Int,
    val min: Double,
    val max: Double,
    val chips: List<Double>,
    val value: Double
)

private fun KeypadSpec.fmt(x: Double): String = buildString {
    if (prefix.isNotEmpty()) append(prefix).append(' ')
    append(br(x, dec))
    if (suffix.startsWith("/")) append(suffix) else if (suffix.isNotEmpty()) append(' ').append(suffix)
}

/** Teclado numerico proprio (sem o teclado do sistema): valor grande, atalhos e Salvar so com valor valido. */
internal fun Activity.v7Keypad(spec: KeypadSpec, parent: V7Sheet? = null, onSave: (Double) -> Unit) {
    var str = br(spec.value, spec.dec)
    var fresh = true
    fun parse(): Double? = str.takeIf { it.isNotEmpty() }?.replace(',', '.')?.toDoubleOrNull()
    fun key(k: String) {
        when (k) {
            "del" -> {
                str = if (fresh) "" else str.dropLast(1)
                fresh = false
            }
            "," -> {
                if (spec.dec == 0) return
                if (fresh || str.isEmpty()) {
                    str = "0,"
                    fresh = false
                } else if (!str.contains(',')) str += ","
            }
            else -> {
                if (fresh) {
                    str = k
                    fresh = false
                } else {
                    val parts = str.split(',')
                    if (parts.size > 1 && parts[1].length >= spec.dec) return
                    if (parts.size == 1 && parts[0].length >= 4) return
                    str = (if (str == "0") "" else str) + k
                }
            }
        }
    }
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        title(c, spec.title, spec.sub)
        val value = parse()
        val ok = value != null && value >= spec.min - 1e-9 && value <= spec.max + 1e-9
        val disp = v.hbox(center = false).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            isBaselineAligned = true
            if (spec.prefix.isNotEmpty()) addView(v.tv(spec.prefix, 20f, 700, v.cMuted, tnum = true))
            addView(v.tv(str.ifEmpty { "0" }, 44f, 800, v.cPrimary, tnum = true, letter = -0.02f),
                v.lp(WRAP_CONTENT, WRAP_CONTENT, start = if (spec.prefix.isNotEmpty()) v.dp(4) else 0))
            if (spec.suffix.isNotEmpty()) addView(v.tv(spec.suffix, 20f, 700, v.cMuted, tnum = true), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(4)))
        }
        c.addView(disp, v.lp(top = v.dp(18), bottom = v.dp(4)))
        val calm = ok || str.isEmpty()
        c.addView(
            v.tv(
                if (calm) "De ${spec.fmt(spec.min)} a ${spec.fmt(spec.max)}" else "Use um valor entre ${spec.fmt(spec.min)} e ${spec.fmt(spec.max)}",
                12.5f, if (calm) 400 else 700, if (calm) v.cMuted else v.cBad, gravity = Gravity.CENTER
            ),
            v.lp(bottom = v.dp(12))
        )
        if (spec.chips.isNotEmpty()) {
            c.addView(v.chipsCenter(spec.chips.map { ch ->
                v.chip(spec.fmt(ch), value != null && abs(value - ch) < 0.001) {
                    str = br(ch, spec.dec)
                    fresh = true
                    sheet.render()
                }
            }))
        }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ",", "0", "del")
        val grid = v.vbox()
        keys.chunked(3).forEachIndexed { r, row ->
            val line = v.hbox()
            row.forEachIndexed { i, k ->
                val disabled = k == "," && spec.dec == 0
                val cell = FrameLayout(activity).apply {
                    background = v.shape(v.cElev, 14f, v.cBorder)
                    if (k == "del") {
                        addView(v.icon(R.drawable.v7_ic_backspace, 22f, v.cText), FrameLayout.LayoutParams(v.dp(22), v.dp(22), Gravity.CENTER))
                        contentDescription = "Apagar"
                    } else {
                        addView(v.tv(k, 22f, 700, v.cText, tnum = true, gravity = Gravity.CENTER), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
                        contentDescription = k
                    }
                    if (disabled) alpha = 0.3f else v.pressable(this, 14f) {
                        key(k)
                        sheet.render()
                    }
                }
                line.addView(cell, v.lp(0, v.dp(56), 1f, start = if (i > 0) v.dp(8) else 0))
            }
            grid.addView(line, v.lp(top = if (r > 0) v.dp(8) else 0))
        }
        c.addView(grid, v.lp(top = v.dp(14), bottom = v.dp(14)))
        twoButtons(
            c,
            v.button("Cancelar", V7.Btn.GHOST) { sheet.close() },
            v.button("Salvar", V7.Btn.PRIMARY, enabled = ok) {
                val x = parse() ?: return@button
                onSave((x * 100).roundToInt() / 100.0)
                sheet.close()
            },
            topDp = 0f
        )
    }
    if (parent != null) parent.openChild(sheet) else sheet.show()
}

// ------------------------------------------------------------ confirmar e texto

internal fun Activity.v7Confirm(
    title: String,
    msg: String,
    ok: String,
    danger: Boolean,
    parent: V7Sheet? = null,
    closeParents: Boolean = false,
    onOk: () -> Unit
) {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        title(c, title, msg)
        twoButtons(
            c,
            v.button("Cancelar", V7.Btn.GHOST) { sheet.close() },
            v.button(ok, if (danger) V7.Btn.DANGER_FILL else V7.Btn.PRIMARY) {
                if (closeParents) sheet.closeAll() else sheet.close()
                onOk()
            },
            topDp = 18f
        )
    }
    if (parent != null) parent.openChild(sheet) else sheet.show()
}

internal fun Activity.v7TextSheet(
    title: String,
    initial: String,
    hint: String,
    parent: V7Sheet? = null,
    onSave: (String) -> Unit
) {
    var text = initial
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        title(c, title)
        val field = v.field(text, hint) { text = it }
        field.setSelection(field.text.length)
        field.setOnEditorActionListener { _, _, _ ->
            if (text.isNotBlank()) {
                onSave(text.trim())
                sheet.close()
            }
            true
        }
        c.addView(field, v.lp(top = v.dp(14)))
        twoButtons(
            c,
            v.button("Cancelar", V7.Btn.GHOST) { sheet.close() },
            v.button("Salvar", V7.Btn.PRIMARY) {
                if (text.isNotBlank()) {
                    onSave(text.trim())
                    sheet.close()
                }
            }
        )
        v.focusNow(field)
    }
    if (parent != null) parent.openChild(sheet) else sheet.show()
}

// ------------------------------------------------------------------ veiculo

internal fun MainActivity.v7VehicleSheet(firstLaunch: Boolean = false) {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val current = repository.loadVehicleProfile()
        val cfg = repository.load()
        title(
            c,
            if (firstLaunch) "Você roda de moto ou de carro?" else "Trocar o veículo",
            "Cada veículo tem as suas propostas, combustível e consumo."
        )
        val row = v.hbox(center = false)
        listOf(VehicleProfile.MOTO, VehicleProfile.CARRO).forEachIndexed { i, veh ->
            val on = veh == current && !firstLaunch
            val vehFuel = if (veh == current) {
                com.ligeirinho.filtrocorridas.storage.ConfigRepository.VehicleFuelConfig(
                    fuelType = cfg.fuelType,
                    fuelPricePerUnit = cfg.fuelPricePerUnit,
                    kmPerUnit = cfg.kmPerUnit
                )
            } else {
                repository.loadVehicleFuel(veh)
            }
            val vehUnit = FilterConfig.fuelUnit(vehFuel.fuelType)
            val card = v.vbox().apply {
                minimumHeight = v.dp(88)
                val pad = if (on) 11 else 12
                setPadding(v.dp(pad), v.dp(pad), v.dp(pad), v.dp(pad))
                background = if (on) v.shape(v.cPrimarySoft, 18f, v.cPrimary, 2f) else v.shape(v.cCard, 18f, v.cBorder)
                val head = v.hbox()
                head.addView(v.icon(if (veh == VehicleProfile.CARRO) R.drawable.v7_ic_car else R.drawable.v7_ic_moto, 22f, if (on) v.cPrimary else v.cMuted))
                head.addView(v.tv(veh.label, 14f, 800, if (on) v.cPrimary else v.cText), v.lp(0, WRAP_CONTENT, 1f, start = v.dp(7)))
                if (on) head.addView(v.leadIcon(R.drawable.v7_ic_check, v.cPrimaryFill, Color.WHITE, 22f, 11f, 14f), v.lp(v.dp(22), v.dp(22)))
                addView(head)
                addView(v.tv("${vehFuel.fuelType} · ${numBr(vehFuel.kmPerUnit)} km/$vehUnit", 12.5f, 600, v.cMuted, tnum = true, maxLines = 1), v.lp(top = v.dp(6)))
                addView(v.tv(activePresetOf(veh).name, 12.5f, 600, v.cMuted, maxLines = 1), v.lp(top = v.dp(6)))
                v.pressable(this, 18f) {
                    sheet.close()
                    if (veh != current) v7SelectVehicle(veh) else repository.markVehiclePicked()
                }
            }
            row.addView(card, v.lp(0, MATCH_PARENT, 1f, start = if (i > 0) v.dp(10) else 0))
        }
        c.addView(row, v.lp(top = v.dp(14)))
        c.addView(v.hint("O combustível e consumo de cada veículo ficam em Ajustes › Combustível."), v.lp(top = v.dp(10)))
    }
    sheet.show()
}

internal fun MainActivity.v7SelectVehicle(target: VehicleProfile) {
    val beforeCfg = repository.load()
    val beforeVehicle = repository.loadVehicleProfile()
    val beforeMotoFuel = repository.loadVehicleFuel(VehicleProfile.MOTO)
    val beforeCarroFuel = repository.loadVehicleFuel(VehicleProfile.CARRO)
    switchVehicleProfile(target, showToast = false)
    val cfg = repository.load()
    val p = activePresetOf(target)
    v7Toast("${target.label} · ${cfg.fuelType} · ${numBr(cfg.kmPerUnit)} km/${FilterConfig.fuelUnit(cfg.fuelType)} · proposta ${p.name}.", undo = {
        repository.saveVehicleProfile(beforeVehicle)
        repository.saveVehicleFuel(VehicleProfile.MOTO, beforeMotoFuel)
        repository.saveVehicleFuel(VehicleProfile.CARRO, beforeCarroFuel)
        repository.save(beforeCfg.copy(vehicleRevision = repository.load().vehicleRevision))
        loadConfigIntoUi()
    })
}

// ------------------------------------------------------------ minimo e nota

internal fun MainActivity.v7MetaChooser() {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val cfg = repository.load()
        val vehicle = repository.loadVehicleProfile()
        title(c, "Mínimo e nota", "${vehicle.label} · ${activePresetOf(vehicle).name}")
        val card = v.card()
        with(v) {
            card.rows(
                v.row(
                    "Valor mínimo da corrida",
                    if (cfg.filterByMinPriceEnabled) null else "Desligado nesta proposta",
                    v.valueBtn(if (cfg.filterByMinPriceEnabled) moneyBr(cfg.minRidePrice) else "Livre", offLook = !cfg.filterByMinPriceEnabled) {
                        sheet.closeAll()
                        v7EditMeta(MetaKind.FARE)
                    }
                ),
                v.row(
                    "Nota mínima do passageiro",
                    if (cfg.filterByRatingEnabled) null else "Desligado nesta proposta",
                    v.valueBtn(if (cfg.filterByRatingEnabled) br(cfg.minRating, 2) else "Qualquer", offLook = !cfg.filterByRatingEnabled) {
                        sheet.closeAll()
                        v7EditMeta(MetaKind.RATING)
                    }
                )
            )
        }
        c.addView(card, v.lp(top = v.dp(14)))
        c.addView(v.hint("Para desligar uma regra, use a chave dela em Ajustes › Propostas."), v.lp(top = v.dp(10)))
    }
    sheet.show()
}

// ------------------------------------------------------------ editor de proposta

/** Muda uma proposta; se ela estiver valendo agora, o filtro passa a usar o valor novo na hora. */
internal fun MainActivity.v7UpdatePreset(vehicle: VehicleProfile, id: String, change: (ModePreset) -> ModePreset) {
    val list = repository.loadModePresets(vehicle).map { if (it.id == id) change(it) else it }
    repository.saveModePresets(vehicle, list)
    val live = vehicle == repository.loadVehicleProfile() && repository.loadActiveModePresetId(vehicle) == id
    if (live) {
        val p = list.first { it.id == id }
        repository.save(p.applyTo(repository.load()))
        loadConfigIntoUi()
    } else {
        scheduleV7Render()
    }
}

private fun presetSpec(field: String, vehicle: VehicleProfile, p: ModePreset): KeypadSpec {
    val moto = vehicle == VehicleProfile.MOTO
    val sub = "${vehicle.label} · ${p.name}"
    return when (field) {
        "minHour" -> KeypadSpec("Ganho mínimo por hora", sub, "R$", "/h", 0, 10.0, 200.0,
            if (moto) listOf(25.0, 30.0, 36.0, 42.0) else listOf(40.0, 48.0, 55.0, 62.0), p.minHourlyRate)
        "uberHour" -> KeypadSpec("Mínimo por hora na Uber", sub, "R$", "/h", 0, 10.0, 200.0,
            if (moto) listOf(26.0, 32.0, 38.0, 44.0) else listOf(42.0, 50.0, 58.0, 65.0), p.uberMinHourlyRate)
        "negociaHour" -> KeypadSpec("Mínimo por hora na Negocia", sub, "R$", "/h", 0, 10.0, 200.0,
            if (moto) listOf(28.0, 34.0, 40.0, 46.0) else listOf(44.0, 52.0, 60.0, 68.0), p.negociaMinHourlyRate)
        "minKm" -> KeypadSpec("Mínimo por km", sub, "R$", "/km", 2, 0.3, 10.0,
            if (moto) listOf(1.10, 1.30, 1.50, 1.80) else listOf(1.80, 2.10, 2.40, 2.70), p.minPricePerKm)
        "fare" -> KeypadSpec("Valor mínimo da corrida", sub, "R$", "", 2, 1.0, 200.0,
            if (moto) listOf(6.0, 7.0, 8.0, 10.0) else listOf(9.0, 11.0, 13.0, 15.0), p.minRidePrice)
        "pickup" -> KeypadSpec("Distância máxima até o embarque", sub, "", "km", 1, 0.2, 15.0, listOf(1.5, 2.0, 2.5, 3.0), p.maxPickupDistanceKm)
        "total" -> KeypadSpec("Distância total máxima", sub, "", "km", 0, 1.0, 150.0, listOf(12.0, 15.0, 18.0, 22.0), p.maxTotalDistanceKm)
        else -> KeypadSpec("Nota mínima do passageiro", sub, "", "", 2, 1.0, 5.0, listOf(4.70, 4.75, 4.80, 4.85), p.minRating)
    }
}

private fun ModePreset.withValue(field: String, x: Double): ModePreset = when (field) {
    "minHour" -> copy(minHourlyRate = x, filterByHourlyRateEnabled = true)
    "uberHour" -> copy(uberMinHourlyRate = x, uberCustomHourlyEnabled = true)
    "negociaHour" -> copy(negociaMinHourlyRate = x, negociaHourlyEnabled = true)
    "minKm" -> copy(minPricePerKm = x, filterByPricePerKmEnabled = true)
    "fare" -> copy(minRidePrice = x, filterByMinPriceEnabled = true)
    "pickup" -> copy(maxPickupDistanceKm = x, filterByPickupDistEnabled = true)
    "total" -> copy(maxTotalDistanceKm = x, filterByTotalDistEnabled = true)
    else -> copy(minRating = x, filterByRatingEnabled = true)
}

internal fun MainActivity.v7PresetEditor(vehicle: VehicleProfile, presetId: String): V7Sheet {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val presets = repository.loadModePresets(vehicle)
        val p = presets.firstOrNull { it.id == presetId } ?: run {
            c.post { sheet.close() }
            return@V7Sheet
        }
        val live = vehicle == repository.loadVehicleProfile() && repository.loadActiveModePresetId(vehicle) == p.id
        val cfg = repository.load()

        // Cabecalho: icone, nome, estado e os botoes de renomear / duplicar / excluir
        val head = v.hbox().apply {
            addView(v.leadIcon(presetIcon(p.iconKey), size = 44f, radius = 14f, iconSize = 22f))
            val t = v.vbox()
            t.addView(v.tv(p.name, 18f, 800, v.cText, letter = -0.01f, maxLines = 2))
            t.addView(v.tv(
                if (live) android.text.SpannableStringBuilder("${vehicle.label} · ").apply {
                    val s = length
                    append("Ativa agora")
                    setSpan(android.text.style.ForegroundColorSpan(v.cOk), s, length, 0)
                    setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), s, length, 0)
                } else "${vehicle.label} · Não está ativa",
                13f, 400, v.cMuted
            ), v.lp(top = v.dp(2)))
            addView(t, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(10)))
            fun iconBtn(res: Int, desc: String, danger: Boolean = false, onClick: () -> Unit) = FrameLayout(context).apply {
                background = if (danger) v.shape(v.cBadSoft, 12f, v.cBadBorder) else v.shape(v.cElev, 12f, v.cBorder)
                addView(v.icon(res, 18f, if (danger) v.cBad else v.cMuted), FrameLayout.LayoutParams(v.dp(18), v.dp(18), Gravity.CENTER))
                contentDescription = desc
                v.pressable(this, 12f, onClick)
            }
            addView(iconBtn(R.drawable.v7_ic_pencil, "Renomear") {
                v7TextSheet("Renomear proposta", p.name, "Nome da proposta", sheet) { name ->
                    v7UpdatePreset(vehicle, p.id) { it.copy(name = name) }
                    sheet.toast("Nome salvo")
                }
            }, v.lp(v.dp(44), v.dp(44), start = v.dp(10)))
            addView(iconBtn(R.drawable.v7_ic_copy, "Duplicar") {
                val copy = p.copy(id = "custom_${System.currentTimeMillis()}", name = "${p.name} (cópia)", custom = true)
                repository.saveModePresets(vehicle, repository.loadModePresets(vehicle) + copy)
                sheet.closeAll()
                scheduleV7Render()
                v7PresetEditor(vehicle, copy.id).toast("Cópia criada: ${copy.name}")
            }, v.lp(v.dp(44), v.dp(44), start = v.dp(10)))
            if (p.custom && presets.size > 1) {
                addView(iconBtn(R.drawable.v7_ic_trash, "Excluir", danger = true) {
                    v7Confirm("Excluir “${p.name}”?", "A proposta some da lista. Dá para desfazer logo depois.", "Excluir", true, sheet, closeParents = true) {
                        v7DeletePreset(vehicle, p)
                    }
                }, v.lp(v.dp(44), v.dp(44), start = v.dp(10)))
            }
        }
        c.addView(head)
        if (!live) {
            c.addView(v.button(if (vehicle == repository.loadVehicleProfile()) "Ativar esta proposta" else "Trocar para ${vehicle.label} e ativar", V7.Btn.TONAL) {
                sheet.closeAll()
                v7SelectPreset(vehicle, p)
            }, v.lp(top = v.dp(14)))
        }

        fun rule(title: String, sub: String?, on: Boolean, value: String?, field: String?, toggle: (ModePreset, Boolean) -> ModePreset): LinearLayout {
            val sw = v.newSwitch(on) { isOn ->
                v7UpdatePreset(vehicle, p.id) { toggle(it, isOn) }
                sheet.render()
            }
            val trailing = v.hbox()
            if (value != null && field != null) {
                trailing.addView(v.valueBtn(value, enabled = on) {
                    val cur = repository.loadModePresets(vehicle).first { it.id == p.id }
                    val spec = presetSpec(field, vehicle, cur)
                    v7Keypad(spec, sheet) { x ->
                        v7UpdatePreset(vehicle, p.id) { it.withValue(field, x) }
                        sheet.toast("${spec.title}: ${spec.fmt(x)} (${cur.name})", undo = {
                            v7UpdatePreset(vehicle, p.id) { cur }
                            sheet.render()
                        })
                    }
                })
            }
            trailing.addView(sw, v.lp(WRAP_CONTENT, WRAP_CONTENT, start = if (value != null) v.dp(12) else 0))
            return v.row(title, sub, trailing)
        }

        group(c, "Dinheiro")
        c.addView(v.cardOf(
            rule("Ganho mínimo por hora", if (p.useNetHourlyRate) "Conta o líquido (já sem o combustível)." else "Conta o bruto.",
                p.filterByHourlyRateEnabled, "R$ ${p.minHourlyRate.toInt()}/h", "minHour") { m, on -> m.copy(filterByHourlyRateEnabled = on) },
            rule("Descontar o combustível", "Usa o ganho líquido no R$/h.", p.useNetHourlyRate, null, null) { m, on -> m.copy(useNetHourlyRate = on) },
            rule("Mínimo por km", null, p.filterByPricePerKmEnabled, moneyBr(p.minPricePerKm), "minKm") { m, on -> m.copy(filterByPricePerKmEnabled = on) },
            rule("Valor mínimo da corrida", null, p.filterByMinPriceEnabled, moneyBr(p.minRidePrice), "fare") { m, on -> m.copy(filterByMinPriceEnabled = on) }
        ))
        group(c, "Distância")
        c.addView(v.cardOf(
            rule("Distância máxima até o embarque", null, p.filterByPickupDistEnabled, "${br(p.maxPickupDistanceKm, 1)} km", "pickup") { m, on -> m.copy(filterByPickupDistEnabled = on) },
            rule("Distância total máxima", "Embarque + viagem.", p.filterByTotalDistEnabled, "${p.maxTotalDistanceKm.roundToInt()} km", "total") { m, on -> m.copy(filterByTotalDistEnabled = on) }
        ))
        group(c, "Passageiro e corrida")
        c.addView(v.cardOf(
            rule("Nota mínima do passageiro", null, p.filterByRatingEnabled, br(p.minRating, 2), "rating") { m, on -> m.copy(filterByRatingEnabled = on) },
            rule("Recusar passageiro sem nota", "Conta nova, sem histórico.", p.rejectNewPassenger, null, null) { m, on -> m.copy(rejectNewPassenger = on) },
            rule("Recusar corrida com paradas (Uber)", null, p.rejectUberMultiStopRides, null, null) { m, on -> m.copy(rejectUberMultiStopRides = on) }
        ))
        group(c, "Rota real e trânsito")
        val pRouteAction = p.effectiveTrafficRouteAction()
        val pRouteMargin = FilterConfig.clampTrafficRouteMarginMeters(p.trafficRouteMarginMeters)
        val pTimeAction = p.effectiveTrafficTimeAction()
        val pTimeMargin = FilterConfig.clampTrafficTimeMarginMinutes(p.trafficTimeMarginMinutes)
        c.addView(v.cardOf(
            trafficControlBlock(
                v = v,
                title = "Rota real (distância)",
                subtitle = "KM reais, passarela, barreira e trajeto fora da área.",
                selectedAction = pRouteAction,
                actionHint = trafficRouteActionHint(pRouteAction),
                onSelectAction = { action ->
                    v7UpdatePreset(vehicle, p.id) { it.withTrafficRouteAction(action) }
                    sheet.render()
                },
                marginSubtitle = "Diferença acima do que o app promete para considerar rota pior",
                marginValue = pRouteMargin,
                marginMin = FilterConfig.TRAFFIC_ROUTE_MARGIN_MIN_METERS,
                marginMax = FilterConfig.TRAFFIC_ROUTE_MARGIN_MAX_METERS,
                marginStep = FilterConfig.TRAFFIC_ROUTE_MARGIN_STEP_METERS,
                formatMargin = ::formatRouteMarginMeters,
                onMarginChanged = { meters ->
                    v7UpdatePreset(vehicle, p.id) {
                        it.copy(trafficRouteMarginMeters = FilterConfig.clampTrafficRouteMarginMeters(meters))
                    }
                    sheet.render()
                }
            ),
            trafficControlBlock(
                v = v,
                title = "Trânsito (tempo)",
                subtitle = "Recalcula o R$/h e avalia atraso no trânsito de carro.",
                selectedAction = pTimeAction,
                actionHint = trafficTimeActionHint(pTimeAction),
                onSelectAction = { action ->
                    v7UpdatePreset(vehicle, p.id) { it.withTrafficTimeAction(action) }
                    sheet.render()
                },
                marginSubtitle = "Atraso no trânsito acima do previsto para considerar tempo ruim",
                marginValue = pTimeMargin,
                marginMin = FilterConfig.TRAFFIC_TIME_MARGIN_MIN_MINUTES,
                marginMax = FilterConfig.TRAFFIC_TIME_MARGIN_MAX_MINUTES,
                marginStep = FilterConfig.TRAFFIC_TIME_MARGIN_STEP_MINUTES,
                formatMargin = ::formatTimeMarginMinutes,
                onMarginChanged = { minutes ->
                    v7UpdatePreset(vehicle, p.id) {
                        it.copy(trafficTimeMarginMinutes = FilterConfig.clampTrafficTimeMarginMinutes(minutes))
                    }
                    sheet.render()
                }
            )
        ))
        group(c, "Mínimo por hora próprio")
        c.addView(v.cardOf(
            rule("Na Uber", "Vale no lugar do mínimo padrão, só na Uber.", p.uberCustomHourlyEnabled, "R$ ${p.uberMinHourlyRate.toInt()}/h", "uberHour") { m, on -> m.copy(uberCustomHourlyEnabled = on) },
            rule("Na Negocia (99)", "Para aceitar e calcular a contraproposta.", p.negociaHourlyEnabled, "R$ ${p.negociaMinHourlyRate.toInt()}/h", "negociaHour") { m, on -> m.copy(negociaHourlyEnabled = on) }
        ))
        group(c, "Região que entra junto")
        val zones = repository.loadZonePresets()
        c.addView(v.chipsWrap(listOf("" to "Nenhuma").plus(zones.map { it.id to it.name }).map { (zid, name) ->
            v.chip(name, p.linkedZonePresetId == zid) {
                v7UpdatePreset(vehicle, p.id) { it.copy(linkedZonePresetId = zid) }
                sheet.render()
            }
        }))
        c.addView(v.button("Concluir", V7.Btn.PRIMARY) { sheet.close() }, v.lp(top = v.dp(18)))
    }
    sheet.onClosed = { scheduleV7Render() }
    sheet.show()
    return sheet
}

internal fun MainActivity.v7DeletePreset(vehicle: VehicleProfile, p: ModePreset) {
    val before = repository.loadModePresets(vehicle)
    val idx = before.indexOfFirst { it.id == p.id }
    if (idx < 0 || before.size < 2) return
    val wasActive = repository.loadActiveModePresetId(vehicle) == p.id
    val beforeCfg = repository.load()
    val remaining = before.filterNot { it.id == p.id }
    repository.saveModePresets(vehicle, remaining)
    if (wasActive) {
        if (vehicle == repository.loadVehicleProfile()) applyModePreset(remaining.first(), showToast = false)
        else repository.saveActiveModePresetId(vehicle, remaining.first().id)
    }
    scheduleV7Render()
    v7Toast("“${p.name}” excluída", undo = {
        repository.saveModePresets(vehicle, before)
        if (wasActive) {
            repository.saveActiveModePresetId(vehicle, p.id)
            if (vehicle == repository.loadVehicleProfile()) repository.save(beforeCfg)
        }
        loadConfigIntoUi()
    })
}

// --------------------------------------------------------------- nova proposta

internal fun MainActivity.v7NewPreset(vehicle: VehicleProfile) {
    val presets = repository.loadModePresets(vehicle)
    var name = ""
    var iconKey = "bolt"
    var baseId = presets.firstOrNull { it.id == "equilibrado" }?.id ?: activePresetOf(vehicle).id
    var zoneId = ""
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        title(c, "Nova proposta (${vehicle.label})", "Começa com os valores de uma proposta que você já tem.")
        val body = v.vbox()
        val nameBox = v.vbox().apply {
            addView(v.label("Nome"))
            addView(v.field(name, "Ex.: Chuva, Fim de semana") { name = it }, v.lp())
        }
        val iconBox = v.vbox().apply {
            addView(v.label("Ícone"))
            addView(v.chipsWrap(listOf("bolt", "scale", "flame", "shield", "moon", "star").map { ic ->
                v.chip("", iconKey == ic, presetIcon(ic)) {
                    iconKey = ic
                    sheet.render()
                }.apply { contentDescription = "Ícone $ic" }
            }))
        }
        val baseBox = v.vbox().apply {
            addView(v.label("Começar com os valores de"))
            addView(v.chipsWrap(presets.map { pr ->
                v.chip(pr.name, baseId == pr.id) {
                    baseId = pr.id
                    sheet.render()
                }
            }))
        }
        val zoneBox = v.vbox().apply {
            addView(v.label("Região que entra junto (opcional)"))
            addView(v.chipsWrap(listOf("" to "Nenhuma").plus(repository.loadZonePresets().map { it.id to it.name }).map { (zid, zname) ->
                v.chip(zname, zoneId == zid) {
                    zoneId = zid
                    sheet.render()
                }
            }))
        }
        body.addView(nameBox)
        body.addView(iconBox, v.lp(top = v.dp(12)))
        body.addView(baseBox, v.lp(top = v.dp(12)))
        body.addView(zoneBox, v.lp(top = v.dp(12)))
        c.addView(body, v.lp(top = v.dp(14)))
        c.addView(v.button("Criar e ativar", V7.Btn.PRIMARY) {
            val base = presets.firstOrNull { it.id == baseId } ?: presets.first()
            val created = base.copy(
                id = "custom_${System.currentTimeMillis()}",
                name = name.trim().ifEmpty { "Minha proposta" },
                iconKey = iconKey,
                custom = true,
                linkedZonePresetId = zoneId,
                tagline = "Proposta sua · baseada em ${base.name}"
            )
            repository.saveModePresets(vehicle, repository.loadModePresets(vehicle) + created)
            sheet.close()
            v7SelectPreset(vehicle, created)
        }, v.lp(top = v.dp(18)))
    }
    sheet.show()
}

// --------------------------------------------------------------- regioes

internal fun MainActivity.v7ManageZone(zoneId: String) {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val zones = repository.loadZonePresets()
        val zp = zones.firstOrNull { it.id == zoneId } ?: zones.first()
        title(c, "Região: ${zp.name}", "Renomeie ou exclua esta região. As áreas são desenhadas no mapa.")
        val card = v.card()
        with(v) {
            card.rows(
                v.navRow("Renomear", null, v.leadIcon(R.drawable.v7_ic_pencil)) {
                    v7TextSheet("Renomear região", zp.name, "Nome da região", sheet) { name ->
                        repository.saveZonePresets(repository.loadZonePresets().map { if (it.id == zp.id) it.copy(name = name) else it })
                        scheduleV7Render()
                        sheet.toast("Nome salvo")
                    }
                },
                if (!zp.isFreeCity) v.navRow("Abrir no mapa", "Desenhar ou mudar as áreas", v.leadIcon(R.drawable.v7_ic_map)) {
                    sheet.closeAll()
                    val activeId = repository.loadActiveZonePresetId()
                    if (repository.isGoHomeActive() || activeId != zp.id) applyZonePreset(zp, showToast = false)
                    binding.btnOpenMap.performClick()
                } else null,
                if (zones.size > 1 && !zp.isFreeCity) v.navRow("Excluir região", null, v.leadIcon(R.drawable.v7_ic_trash, v.cBadSoft, v.cBad), titleColor = v.cBad) {
                    v7Confirm("Excluir a região “${zp.name}”?", "As áreas e ruas desta região somem. Dá para desfazer logo depois.", "Excluir", true, sheet, closeParents = true) {
                        v7DeleteZone(zp)
                    }
                } else null
            )
        }
        c.addView(card, v.lp(top = v.dp(14)))
        c.addView(v.button("Fechar", V7.Btn.GHOST) { sheet.close() }, v.lp(top = v.dp(16)))
    }
    sheet.show()
}

private fun MainActivity.v7DeleteZone(zp: ZonePreset) {
    val before = repository.loadZonePresets()
    val idx = before.indexOfFirst { it.id == zp.id }
    if (idx < 0 || before.size < 2) return
    val wasActive = !repository.isGoHomeActive() && repository.loadActiveZonePresetId() == zp.id
    val remaining = before.filterNot { it.id == zp.id }
    repository.saveZonePresets(remaining)
    if (wasActive) applyZonePreset(remaining.first(), showToast = false) else scheduleV7Render()
    v7Toast("Região “${zp.name}” excluída", undo = {
        repository.saveZonePresets(before)
        if (wasActive) applyZonePreset(zp, showToast = false) else scheduleV7Render()
    })
}

internal fun MainActivity.v7NewZone() {
    var name = ""
    var copy = true
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val activeName = repository.loadZonePresets().let { list -> list.firstOrNull { it.id == repository.loadActiveZonePresetId() } ?: list.first() }.name
        title(c, "Nova região", "Ex.: Aeroporto, Fim de semana, Zona Sul.")
        val body = v.vbox()
        body.addView(v.label("Nome"))
        body.addView(v.field(name, "Nome da região") { name = it }.also { v.focusNow(it) })
        body.addView(v.label("Como começar"), v.lp(top = v.dp(12)))
        body.addView(v.segmented(listOf("Copiar $activeName", "Começar vazia"), if (copy) 0 else 1) {
            copy = it == 0
            sheet.render()
        })
        c.addView(body, v.lp(top = v.dp(14)))
        c.addView(v.button("Criar região", V7.Btn.PRIMARY) {
            val cfg = repository.load()
            val nm = name.trim().ifEmpty { "Região ${repository.loadZonePresets().size + 1}" }
            val zp = if (copy) ZonePreset(
                id = "z_${System.currentTimeMillis()}",
                name = nm,
                zonesEnabled = cfg.zonesEnabled,
                requireBothPickupAndDropoff = cfg.requireBothPickupAndDropoff,
                allowInterZoneRides = cfg.allowInterZoneRides,
                acceptRidesIntoArea = cfg.acceptRidesIntoArea,
                mapZones = cfg.mapZones,
                manualAllowedStreets = cfg.manualAllowedStreets,
                blockedKeywords = cfg.blockedKeywords
            ) else ZonePreset(
                id = "z_${System.currentTimeMillis()}",
                name = nm,
                zonesEnabled = true,
                requireBothPickupAndDropoff = cfg.requireBothPickupAndDropoff,
                allowInterZoneRides = cfg.allowInterZoneRides,
                acceptRidesIntoArea = cfg.acceptRidesIntoArea
            )
            repository.saveZonePresets(repository.loadZonePresets() + zp)
            sheet.close()
            applyZonePreset(zp, showToast = false)
            v7Toast(if (copy) "Região “$nm” criada com as áreas de $activeName" else "Região “$nm” criada vazia: desenhe no mapa")
        }, v.lp(top = v.dp(18)))
    }
    sheet.show()
}

// ----------------------------------------------------------------- ruas

internal fun MainActivity.v7AddStreet() {
    var text = ""
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val zoneName = repository.loadZonePresets().let { list -> list.firstOrNull { it.id == repository.loadActiveZonePresetId() } ?: list.first() }.name
        title(c, "Adicionar rua", "Vale para a região $zoneName.")
        c.addView(v.field(text, "Ex.: Rua da Pedreira") { text = it }.also { v.focusNow(it) }, v.lp(top = v.dp(14)))
        fun add(allowed: Boolean) {
            val name = text.trim()
            if (name.isEmpty()) return
            val field = if (allowed) binding.edtAllowed else binding.edtBlocked
            val lines = field.text?.toString().orEmpty().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.none { it.equals(name, ignoreCase = true) }) {
                isUpdatingUi = true
                field.setText((lines + name).joinToString("\n"))
                isUpdatingUi = false
                saveConfigFromUi(silent = true)
            }
            sheet.close()
            v7Toast(if (allowed) "Rua liberada: $name" else "Rua bloqueada: $name")
            scheduleV7Render()
        }
        twoButtons(
            c,
            v.button("Liberar", V7.Btn.TONAL, iconRes = R.drawable.v7_ic_check) { add(true) },
            v.button("Bloquear", V7.Btn.DANGER, iconRes = R.drawable.v7_ic_x) { add(false) }
        )
    }
    sheet.show()
}

/** Tira uma rua da lista (liberadas ou bloqueadas) com "Desfazer". */
internal fun MainActivity.v7RemoveStreet(allowed: Boolean, name: String) {
    val field = if (allowed) binding.edtAllowed else binding.edtBlocked
    val before = field.text?.toString().orEmpty()
    val lines = before.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    isUpdatingUi = true
    field.setText(lines.filterNot { it == name }.joinToString("\n"))
    isUpdatingUi = false
    saveConfigFromUi(silent = true)
    scheduleV7Render()
    v7Toast("“$name” saiu da lista", undo = {
        isUpdatingUi = true
        field.setText(before)
        isUpdatingUi = false
        saveConfigFromUi(silent = true)
        scheduleV7Render()
    })
}

// --------------------------------------------------------- aceite entre zonas

internal fun MainActivity.v7InterZones() {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        title(c, "Aceitar sozinho entre zonas", "Escolha os destinos em que o app pode aceitar sozinho uma corrida que vem de outra zona.")
        val allowed = repository.load().mapZones.filter { it.mode == ZoneMode.ALLOWED }
        val card = v.card()
        if (allowed.isEmpty()) {
            card.addView(v.tv("Esta região não tem áreas verdes.", 13.5f, 400, v.cMuted, line = 1.5f, gravity = Gravity.CENTER).apply {
                setPadding(v.dp(18), v.dp(22), v.dp(18), v.dp(22))
            })
        } else with(v) {
            card.rows(*allowed.map { z ->
                v.row(z.name, null, v.newSwitch(z.id in currentAutoAcceptInterZoneIds) { on ->
                    currentAutoAcceptInterZoneIds = if (on) currentAutoAcceptInterZoneIds + z.id else currentAutoAcceptInterZoneIds - z.id
                    saveConfigFromUi(silent = true)
                })
            }.toTypedArray())
        }
        c.addView(card, v.lp(top = v.dp(14)))
        c.addView(v.button("Concluir", V7.Btn.PRIMARY) { sheet.close() }, v.lp(top = v.dp(16)))
    }
    sheet.onClosed = {
        if (currentAutoAcceptInterZoneIds.isEmpty() && binding.switchAutoAcceptInterZone.isChecked) {
            v7SetSwitchQuiet(binding.switchAutoAcceptInterZone, false)
            saveConfigFromUi(silent = true)
        }
        scheduleV7Render()
    }
    sheet.show()
}

// --------------------------------------------------------------- cores

internal fun MainActivity.v7ZoneColors() {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        title(c, "Cores das zonas", "O card pinta com a cor da zona de destino (incluindo verde). Vermelho, laranja e amarelo ficam reservados para recusas e alertas.")
        val cfg = repository.load()
        val allowed = cfg.mapZones.filter { it.mode == ZoneMode.ALLOWED }
        val card = v.card()
        if (allowed.isEmpty()) {
            card.addView(v.tv("Esta região não tem áreas verdes.", 13.5f, 400, v.cMuted, gravity = Gravity.CENTER).apply {
                setPadding(v.dp(18), v.dp(22), v.dp(18), v.dp(22))
            })
        } else with(v) {
            card.rows(*allowed.map { z ->
                val current = z.cardColorHex.ifBlank { CardPalette.DEFAULT_ZONE_COLOR }
                v.vbox().apply {
                    setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(12))
                    addView(v.tv(z.name, 14.5f, 700, v.cText))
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
                                val updated = repository.load().mapZones.map { if (it.id == z.id) it.copy(cardColorHex = hex) else it }
                                repository.save(repository.load().copy(mapZones = updated))
                                syncActiveZonePresetFromConfig(repository.load())
                                sheet.render()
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
            }.toTypedArray())
        }
        c.addView(card, v.lp(top = v.dp(14)))
        c.addView(v.button("Concluir", V7.Btn.PRIMARY) { sheet.close() }, v.lp(top = v.dp(16)))
    }
    sheet.onClosed = { scheduleV7Render() }
    sheet.show()
}

internal fun MainActivity.v7CardColor(slot: MainActivity.CardColorSlot) {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val label = when (slot) {
            MainActivity.CardColorSlot.INSIDE -> "Aceita"
            MainActivity.CardColorSlot.OUTSIDE -> "Recusa"
            MainActivity.CardColorSlot.INTER_ZONE -> "Entre zonas"
            MainActivity.CardColorSlot.YELLOW -> "Volta à área"
        }
        title(c, "Cor do card: $label", "Cores vivas no sol de dia e escuras à noite para não ofuscar.")
        val current = currentHexFor(slot, repository.load())
        val grid = v.vbox()
        colorPresets.chunked(4).forEachIndexed { r, row ->
            val line = v.hbox()
            row.forEachIndexed { i, (n, hex) ->
                val (bg, acc) = CardPalette.swatch(Color.parseColor(hex), decisionFor(slot))
                val checkCol = if (CardPalette.relativeLuminance(bg) > 0.35) 0xFF09090B.toInt() else Color.WHITE
                val cell = FrameLayout(activity).apply {
                    background = v.shape(bg, 12f, acc, 3f)
                    if (hex.equals(current, ignoreCase = true)) {
                        addView(v.tv("✓", 16f, 800, checkCol, gravity = Gravity.CENTER), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
                    }
                    contentDescription = n
                    v.pressable(this, 12f) {
                        applySlotColor(slot, hex)
                        sheet.render()
                    }
                }
                line.addView(cell, v.lp(0, v.dp(52), 1f, start = if (i > 0) v.dp(8) else 0))
            }
            if (row.size < 4) repeat(4 - row.size) { line.addView(View(activity), v.lp(0, v.dp(52), 1f, start = v.dp(8))) }
            grid.addView(line, v.lp(top = if (r > 0) v.dp(8) else 0))
        }
        c.addView(grid, v.lp(top = v.dp(14)))
        twoButtons(
            c,
            v.button("Padrão", V7.Btn.GHOST) {
                applySlotColor(slot, slot.defaultHex)
                sheet.render()
            },
            v.button("Concluir", V7.Btn.PRIMARY) { sheet.close() }
        )
    }
    sheet.onClosed = { scheduleV7Render() }
    sheet.show()
}

// ---------------------------------------------------------------- Casa

/** "Ir p/ Casa" sem zona de Casa escolhida: escolher a area (ou desenhar uma). */
internal fun MainActivity.v7HomePick(allowedZones: List<MapZone>, onPick: (MapZone) -> Unit) {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        if (allowedZones.isEmpty()) {
            title(c, "Definir a zona de Casa", "Você ainda não tem uma área verde desenhada no mapa para usar como Casa. Desenhe o seu bairro para ativar o Ir p/ Casa.")
            twoButtons(
                c,
                v.button("Agora não", V7.Btn.GHOST) { sheet.close() },
                v.button("Abrir o mapa", V7.Btn.PRIMARY) {
                    sheet.close()
                    binding.btnOpenMap.performClick()
                },
                topDp = 18f
            )
        } else {
            title(c, "Qual área é a sua Casa?", "O app guarda a escolha. Com o modo Casa ligado, só passam corridas com destino nela.")
            val card = v.card()
            with(v) {
                card.rows(*allowedZones.map { z ->
                    v.navRow(z.name, null, v.leadIcon(R.drawable.v7_ic_home)) {
                        sheet.close()
                        onPick(z)
                    }
                }.toTypedArray())
            }
            c.addView(card, v.lp(top = v.dp(14)))
            twoButtons(
                c,
                v.button("Cancelar", V7.Btn.GHOST) { sheet.close() },
                v.button("Desenhar nova", V7.Btn.TONAL) {
                    sheet.close()
                    binding.btnOpenMap.performClick()
                }
            )
        }
    }
    sheet.show()
}

// ------------------------------------------------------------- corrida

internal fun RideHistoryItem.appTag(): String? = when {
    pickupAddress.startsWith("99:", ignoreCase = true) -> "99"
    pickupAddress.startsWith("UBER:", ignoreCase = true) -> "UBER"
    else -> null
}

internal fun RideHistoryItem.cleanPickup(): String =
    if (appTag() != null) pickupAddress.substringAfter(":").trim() else pickupAddress

internal fun MainActivity.v7RideSheet(item: RideHistoryItem, showPhotoPreview: Boolean = true) {
    lateinit var sheet: V7Sheet
    sheet = V7Sheet(this) { c ->
        val app = when (item.appTag()) { "99" -> "99"; "UBER" -> "Uber"; else -> null }
        val sub = listOfNotNull(
            app,
            item.priceText.takeIf { it.isNotBlank() },
            item.pricePerKmText.takeIf { it.isNotBlank() },
            item.hourlyRateText.takeIf { it.isNotBlank() },
            item.ratingText.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
        title(c, "Corrida das ${item.timeFormatted}", sub.ifBlank { null })
        if (showPhotoPreview) {
            val file = item.screenshotPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
            val shot = FrameLayout(activity).apply {
                background = v.shape(v.cElev, 16f)
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                if (file != null) {
                    val bmp = runCatching {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeFile(file.absolutePath, opts)
                    }.getOrNull()
                    if (bmp != null) {
                        addView(ImageView(context).apply {
                            setImageBitmap(bmp)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                        v.pressable(this, 16f) { showV7RideGallery(listOf(item), 0) }
                    }
                } else {
                    val box = v.vbox().apply { gravity = Gravity.CENTER }
                    box.addView(v.tv("Sem foto desta corrida", 13f, 700, v.cMuted, gravity = Gravity.CENTER))
                    addView(box, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                }
            }
            c.addView(shot, v.lp(MATCH_PARENT, v.dp(170), top = v.dp(14)))
        }
        val status = if (item.isInsideArea) v.badge("Aceitável", V7.Tone.OK) else v.badge("Recusada", V7.Tone.BAD)
        c.addView(v.cardOf(
            v.row("Resultado", item.reason.ifBlank { "Sem motivo registrado" }, status),
            v.row("Embarque", item.cleanPickup().ifBlank { "—" }),
            v.row("Destino", item.dropoffAddress.ifBlank { "—" })
        ), v.lp(top = v.dp(if (showPhotoPreview) 12 else 14)))
        twoButtons(
            c,
            v.button("Liberar a rua", V7.Btn.TONAL) {
                sheet.close()
                promptPickAddressForList(item, isAllow = true)
            },
            v.button("Bloquear a rua", V7.Btn.DANGER) {
                sheet.close()
                promptPickAddressForList(item, isAllow = false)
            },
            topDp = 12f
        )
        c.addView(v.button("Salvar como passageiro fixo", V7.Btn.GHOST, iconRes = R.drawable.v7_ic_star) {
            sheet.close()
            saveHistoryItemAsFavorite(item)
        }, v.lp(top = v.dp(8)))
    }
    sheet.show()
}

/** Texto curto de um item (ex.: lista de bloqueadas com mais de um nome). */
internal fun TextView.v7Ellipsize(lines: Int) {
    maxLines = lines
    ellipsize = android.text.TextUtils.TruncateAt.END
}
