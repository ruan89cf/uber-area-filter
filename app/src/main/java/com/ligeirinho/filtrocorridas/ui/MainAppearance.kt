package com.ligeirinho.filtrocorridas.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.lifecycle.lifecycleScope
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.overlay.AddressSlot
import com.ligeirinho.filtrocorridas.overlay.AlertSlot
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.MetricSlot
import com.ligeirinho.filtrocorridas.overlay.OverlayManager
import com.ligeirinho.filtrocorridas.overlay.RideCardBuilder
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.overlay.SlotState
import com.ligeirinho.filtrocorridas.overlay.StructuredRideData
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import kotlinx.coroutines.launch
import java.util.Locale
import androidx.core.graphics.toColorInt
import com.ligeirinho.filtrocorridas.ui.MainActivity.CardColorSlot

// Parte do MainActivity (funcoes de extensao: mesmo comportamento, so em outro arquivo).

internal fun MainActivity.setupVisualCustomization() {
    binding.switchDarkTheme.setOnCheckedChangeListener { _, isChecked ->
        if (isUpdatingUi) return@setOnCheckedChangeListener
        repository.save(repository.load().copy(darkThemeEnabled = isChecked))
        applyThemeMode(isChecked)
    }

    binding.btnSizeCompact.setOnClickListener { saveBannerScale(0) }
    binding.btnSizeNormal.setOnClickListener { saveBannerScale(1) }
    binding.btnSizeLarge.setOnClickListener { saveBannerScale(2) }

    binding.btnColorGreen.setOnClickListener { showColorPicker(CardColorSlot.INSIDE) }
    binding.btnColorRed.setOnClickListener { showColorPicker(CardColorSlot.OUTSIDE) }
    binding.btnColorPurple.setOnClickListener { showColorPicker(CardColorSlot.INTER_ZONE) }
    binding.btnColorYellow.setOnClickListener { showColorPicker(CardColorSlot.YELLOW) }

    binding.btnPreviewBanner.setOnClickListener { showPreviewSequence() }

    binding.btnResetColors.setOnClickListener {
        val updated = repository.load().copy(
            colorInsideHex = CardColorSlot.INSIDE.defaultHex,
            colorOutsideHex = CardColorSlot.OUTSIDE.defaultHex,
            colorInterZoneHex = CardColorSlot.INTER_ZONE.defaultHex,
            colorYellowReturnHex = CardColorSlot.YELLOW.defaultHex,
            bannerScale = 1
        )
        repository.save(updated)
        refreshVisualControls(updated)
        Toast.makeText(this, R.string.painel_cores_e_tamanho_restaurados_ao, Toast.LENGTH_SHORT).show()
    }
}

internal fun MainActivity.saveBannerScale(scale: Int) {
    val updated = repository.load().copy(bannerScale = scale)
    repository.save(updated)
    refreshVisualControls(updated)
    showPreview(com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA)
}

internal fun MainActivity.refreshVisualControls(config: FilterConfig) {
    scheduleV7Render()
    // Tamanho escolhido: botao preenchido (mesmo estilo das outras escolhas do painel)
    val sizeButtons = listOf(binding.btnSizeCompact, binding.btnSizeNormal, binding.btnSizeLarge)
    sizeButtons.forEachIndexed { index, btn ->
        btn.isCheckable = true
        btn.isChecked = index == config.bannerScale
    }

    tintColorButton(binding.btnColorGreen, config.colorInsideHex, CardColorSlot.INSIDE)
    tintColorButton(binding.btnColorRed, config.colorOutsideHex, CardColorSlot.OUTSIDE)
    tintColorButton(binding.btnColorPurple, config.colorInterZoneHex, CardColorSlot.INTER_ZONE)
    tintColorButton(binding.btnColorYellow, config.colorYellowReturnHex, CardColorSlot.YELLOW)
}

internal fun MainActivity.decisionFor(slot: CardColorSlot): com.ligeirinho.filtrocorridas.engine.Decision = when (slot) {
    CardColorSlot.INSIDE -> com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA
    CardColorSlot.OUTSIDE -> com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA
    CardColorSlot.INTER_ZONE -> com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE
    CardColorSlot.YELLOW -> com.ligeirinho.filtrocorridas.engine.Decision.RETURN_TO_AREA
}

/**
 * A amostra mostra o card como ele REALMENTE vai aparecer: o fundo ja com o brilho ajustado
 * pelo CardPalette e um anel na cor do acento (barra lateral, simbolo e R$/h).
 */
internal fun MainActivity.tintColorButton(
    btn: com.google.android.material.button.MaterialButton,
    hex: String,
    slot: CardColorSlot
) {
    val raw = safeColor(hex, slot.defaultHex)
    val (bg, accent) = CardPalette.swatch(raw, decisionFor(slot))
    btn.backgroundTintList = ColorStateList.valueOf(bg)
    btn.strokeColor = ColorStateList.valueOf(accent)
    btn.strokeWidth = dp(2)
    btn.setTextColor(if (CardPalette.relativeLuminance(bg) > 0.35) 0xFF09090B.toInt() else Color.WHITE)
}

internal fun MainActivity.safeColor(hex: String?, fallback: String): Int {
    return try {
        (normalizeHex(hex ?: fallback) ?: fallback).toColorInt()
    } catch (_: Exception) {
        fallback.toColorInt()
    }
}

internal fun MainActivity.normalizeHex(raw: String): String? {
    var s = raw.trim().uppercase(Locale.US)
    if (!s.startsWith("#")) s = "#$s"
    val ok = Regex("^#([0-9A-F]{6}|[0-9A-F]{8})$").matches(s)
    return if (ok) s else null
}

internal fun MainActivity.currentHexFor(slot: CardColorSlot, config: FilterConfig): String = when (slot) {
    CardColorSlot.INSIDE -> config.colorInsideHex
    CardColorSlot.OUTSIDE -> config.colorOutsideHex
    CardColorSlot.INTER_ZONE -> config.colorInterZoneHex
    CardColorSlot.YELLOW -> config.colorYellowReturnHex
}

internal fun MainActivity.showColorPicker(slot: CardColorSlot) {
    val config = repository.load()
    val current = currentHexFor(slot, config)

    val grid = android.widget.GridLayout(this).apply {
        columnCount = 4
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }

    var dialog: AlertDialog? = null
    colorPresets.forEach { (name, hex) ->
        val (swBg, swAccent) = CardPalette.swatch(hex.toColorInt(), decisionFor(slot))
        val swatch = TextView(this).apply {
            text = if (hex.equals(current, ignoreCase = true)) "✓" else ""
            gravity = android.view.Gravity.CENTER
            setTextColor(if (CardPalette.relativeLuminance(swBg) > 0.35) 0xFF09090B.toInt() else Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            contentDescription = name
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(swBg)
                setStroke(dp(3), swAccent)
            }
            layoutParams = android.widget.GridLayout.LayoutParams().apply {
                width = dp(56)
                height = dp(48)
                setMargins(dp(5), dp(5), dp(5), dp(5))
            }
            setOnClickListener {
                applySlotColor(slot, hex)
                dialog?.dismiss()
            }
        }
        grid.addView(swatch)
    }

    val hexInput = com.google.android.material.textfield.TextInputEditText(this).apply {
        hint = "Código da cor (ex.: #1565C0)"
        setText(current)
        setSingleLine(true)
    }
    val wrapper = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(grid)
        addView(hexInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(20), dp(4), dp(20), 0) })
    }

    dialog = MaterialAlertDialogBuilder(this)
        .setTitle(slot.label)
        .setView(android.widget.ScrollView(this).apply { addView(wrapper) })
        .setPositiveButton("Usar o código") { _, _ ->
            val hex = normalizeHex(hexInput.text?.toString().orEmpty())
            if (hex == null) {
                Toast.makeText(this, R.string.painel_hex_invalido_use_o_formato, Toast.LENGTH_LONG).show()
            } else {
                applySlotColor(slot, hex)
            }
        }
        .setNeutralButton("Padrão") { _, _ -> applySlotColor(slot, slot.defaultHex) }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun MainActivity.applySlotColor(slot: CardColorSlot, hex: String) {
    val base = repository.load()
    val updated = when (slot) {
        CardColorSlot.INSIDE -> base.copy(colorInsideHex = hex)
        CardColorSlot.OUTSIDE -> base.copy(colorOutsideHex = hex)
        CardColorSlot.INTER_ZONE -> base.copy(colorInterZoneHex = hex)
        CardColorSlot.YELLOW -> base.copy(colorYellowReturnHex = hex)
    }
    repository.save(updated)
    refreshVisualControls(updated)
    showPreview(
        when (slot) {
            CardColorSlot.INSIDE -> com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA
            CardColorSlot.OUTSIDE -> com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA
            CardColorSlot.INTER_ZONE -> com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE
            CardColorSlot.YELLOW -> com.ligeirinho.filtrocorridas.engine.Decision.RETURN_TO_AREA
        }
    )
}

private fun MainActivity.ensureOverlayForPreview(): Boolean {
    if (Settings.canDrawOverlays(this)) return true
    if (isFinishing || isDestroyed) return false
    MaterialAlertDialogBuilder(this)
        .setTitle("Liberar prévia do card")
        .setMessage(
            "Para testar o card aqui no painel, libere a permissão “Aparecer sobre outros apps”.\n\n" +
                "O card em cima das corridas já funciona normalmente sem isso."
        )
        .setPositiveButton("Liberar agora") { _, _ ->
            SetupChecks.open(this, SetupChecks.overlayIntents(this))
        }
        .setNegativeButton("Agora não", null)
        .show()
    return false
}

internal fun MainActivity.showPreview(
    decision: com.ligeirinho.filtrocorridas.engine.Decision,
    trafficHeavy: Boolean = false,
    zoneColorHexOverride: String? = null,
    checkingRoute: Boolean = false
) {
    if (!ensureOverlayForPreview()) return
    val overlay = previewOverlay ?: OverlayManager(applicationContext).also { previewOverlay = it }
    overlay.showRideCard(previewRideCard(repository.load(), decision, trafficHeavy, zoneColorHexOverride, checkingRoute))
}

internal fun previewRideCard(
    cfg: FilterConfig,
    decision: com.ligeirinho.filtrocorridas.engine.Decision,
    trafficHeavy: Boolean = false,
    zoneColorHexOverride: String? = null,
    checkingRoute: Boolean = false
): RideCardModel {

    val isOutsideSample = !checkingRoute && !trafficHeavy &&
        decision == com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA
    val est = if (isOutsideSample) {
        FuelCalculator.estimate(5.3, 6.60, 26.40, cfg)
    } else {
        FuelCalculator.estimate(if (trafficHeavy) 10.5 else 6.7, 18.90, if (trafficHeavy) 16.0 else 42.0, cfg)
    }
    val profitLine = est?.profitText

    val priceText = if (isOutsideSample) "R$ 6,60" else "R$ 18,90"
    val hourlyText = when {
        isOutsideSample -> est?.netHourlyText ?: "R$ 26,40/h"
        trafficHeavy -> "R$ 16/h"
        else -> "R$ 42/h"
    }

    val (title, status, app, checklist) = if (checkingRoute) listOf(
        "Conferindo rota real",
        "CONFERINDO…",
        "99",
        "🚦 Calculando trajeto real (GPS → Destino)…\n✔ Nota 4,95  •  ✔ R$42/h  •  ✔ 4/4 pré-ok\n✔ Embarque: Rua Pirangi, Bonsucesso\n✔ Destino: Av. Lobo Júnior, Penha"
    ) else if (trafficHeavy) listOf(
        "Trajeto real pior que o da 99",
        "ROTA REAL PIOR · VOCÊ DECIDE",
        "99",
        "✘ Viagem real 4,4 km (a 99 dizia 1,8): volta/passarela → R$ 16/h\n✔ Nota 4,92  •  ✔ R$1,80/km  •  ✔ Emb 1,8km\n✔ Embarque: Rua Felizardo Fortes\n✔ Destino: Av. Nova York, Bonsucesso"
    ) else when (decision) {
        com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA -> listOf(
            "Dentro da área",
            if (cfg.autoAcceptInsideArea) "ACEITANDO" else "VOCÊ DECIDE",
            "UBER",
            "🚦 Trânsito ok: 12 min (a Uber dizia 11)\n✔ Nota 4,95  •  ✔ R$42/h  •  ✔ Emb 1,2km\n✔ Embarque: Rua Pirangi\n✔ Destino: Av. Lobo Júnior"
        )
        com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA -> listOf(
            "Fora dos critérios",
            if (cfg.autoRejectEnabled) "RECUSANDO" else "VOCÊ DECIDE",
            "99",
            "✘ R$23,47/h líq. (mín 40)  •  ✘ R$1,25/km (mín 1,30)  •  ✘ Emb 2,4km (máx 2,0)\n✔ Embarque: Rua João Silva, 150\n✘ Destino fora: Avenida Itaóca (1,1 km fora da área)"
        )
        com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE -> listOf(
            "Corrida entre zonas",
            "VOCÊ DECIDE",
            "99",
            "⇄ Embarque na Zona 1  •  ⇄ Destino na Zona 2  •  ✔ 6,7 km"
        )
        com.ligeirinho.filtrocorridas.engine.Decision.UNCERTAIN -> listOf(
            "Local incerto — confira",
            "VOCÊ DECIDE",
            "UBER",
            "✔ R$42/h  •  ✔ Emb 1,2km\n✔ Embarque: Rua Pirangi\n⚠ Destino: Rua Uranos (rua de divisa sem nº)"
        )
        com.ligeirinho.filtrocorridas.engine.Decision.RETURN_TO_AREA -> listOf(
            "Retorno p/ Zona 2",
            "IR P/ CASA",
            "99",
            "⇄ Embarque fora, leva p/ Zona 2: Rua Uranos\n✔ Destino: Rua Pirangi"
        )
        else -> listOf("Prévia", "INFO", "99", "Exemplo")
    }

    val rawStructured = when {
        checkingRoute -> StructuredRideData(
            priceText = priceText,
            priceState = SlotState.OK,
            hourlyText = hourlyText,
            hourlyState = SlotState.OK,
            pricePerKmSlot = MetricSlot("2,82/km", "R$/km bruto", SlotState.OK),
            totalDistanceSlot = MetricSlot("6,7 km", "Total", SlotState.OK),
            pickupDistanceSlot = MetricSlot("1,2 km", "Embarque", SlotState.OK),
            ratingSlot = MetricSlot("★ 4,95", "Nota", SlotState.OK),
            pickup = AddressSlot("Emb", "Rua Pirangi, Bonsucesso", SlotState.OK),
            dropoff = AddressSlot("Dest", "Av. Lobo Júnior, Penha", SlotState.OK)
        )
        trafficHeavy -> StructuredRideData(
            priceText = priceText,
            priceState = SlotState.OK,
            hourlyText = hourlyText,
            hourlyState = SlotState.BAD,
            hourlyMeta = "mín 30",
            pricePerKmSlot = MetricSlot("1,80/km", "R$/km bruto", SlotState.OK),
            totalDistanceSlot = MetricSlot("10,5 km", "Total real", SlotState.BAD),
            pickupDistanceSlot = MetricSlot("1,8 km", "Embarque", SlotState.OK),
            ratingSlot = MetricSlot("★ 4,92", "Nota", SlotState.OK),
            alert = AlertSlot("Trânsito agora: 25 min (a 99 dizia 11)", SlotState.BAD, "✕"),
            pickup = AddressSlot("Emb", "Rua Felizardo Fortes", SlotState.OK),
            dropoff = AddressSlot("Dest", "Av. Brasil, Bonsucesso", SlotState.OK)
        )
        isOutsideSample -> StructuredRideData(
            priceText = priceText,
            priceState = SlotState.BAD,
            priceMeta = "mín R$ 7,00",
            hourlyText = hourlyText,
            hourlyState = SlotState.BAD,
            hourlyMeta = "mín 40",
            pricePerKmSlot = MetricSlot("1,25/km", "mín 1,30", SlotState.BAD),
            totalDistanceSlot = MetricSlot("5,3 km", "Total", SlotState.NEUTRAL),
            pickupDistanceSlot = MetricSlot("2,4 km", "Emb máx 2,0", SlotState.BAD),
            ratingSlot = MetricSlot("★ 4,93", "Nota", SlotState.OK),
            pickup = AddressSlot("Emb", "Rua João Silva, 150", SlotState.OK),
            dropoff = AddressSlot("Dest", "Avenida Itaóca (1,1 km fora da área)", SlotState.BAD)
        )
        decision == com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA -> StructuredRideData(
            priceText = priceText,
            priceState = SlotState.OK,
            hourlyText = hourlyText,
            hourlyState = SlotState.OK,
            pricePerKmSlot = MetricSlot("2,82/km", "R$/km bruto", SlotState.OK),
            totalDistanceSlot = MetricSlot("6,7 km", "Total", SlotState.OK),
            pickupDistanceSlot = MetricSlot("1,2 km", "Embarque", SlotState.OK),
            ratingSlot = MetricSlot("★ 4,95", "Nota", SlotState.OK),
            alert = AlertSlot("Trânsito ok: 12 min (a Uber dizia 11)", SlotState.OK, "🚦"),
            pickup = AddressSlot("Emb", "Rua Pirangi, Bonsucesso", SlotState.OK),
            dropoff = AddressSlot("Dest", "Av. Lobo Júnior, Penha", SlotState.OK)
        )
        decision == com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE -> StructuredRideData(
            priceText = priceText,
            priceState = SlotState.OK,
            hourlyText = hourlyText,
            hourlyState = SlotState.OK,
            pricePerKmSlot = MetricSlot("2,82/km", "R$/km bruto", SlotState.OK),
            totalDistanceSlot = MetricSlot("6,7 km", "Total", SlotState.OK),
            pickupDistanceSlot = MetricSlot("1,2 km", "Embarque", SlotState.OK),
            ratingSlot = MetricSlot("★ 4,95", "Nota", SlotState.OK),
            alert = AlertSlot("Zona 1 ➔ Zona 2", SlotState.INFO, "⇄"),
            pickup = AddressSlot("Emb", "Rua Pirangi (Zona 1)", SlotState.OK),
            dropoff = AddressSlot("Dest", "Av. Lobo Júnior (Zona 2)", SlotState.OK)
        )
        decision == com.ligeirinho.filtrocorridas.engine.Decision.UNCERTAIN -> StructuredRideData(
            priceText = priceText,
            priceState = SlotState.OK,
            hourlyText = hourlyText,
            hourlyState = SlotState.OK,
            pricePerKmSlot = MetricSlot("2,82/km", "R$/km bruto", SlotState.OK),
            totalDistanceSlot = MetricSlot("6,7 km", "Total", SlotState.OK),
            pickupDistanceSlot = MetricSlot("1,2 km", "Embarque", SlotState.OK),
            ratingSlot = MetricSlot("★ 4,95", "Nota", SlotState.OK),
            pickup = AddressSlot("Emb", "Rua Pirangi", SlotState.OK),
            dropoff = AddressSlot("Dest", "Rua Uranos (rua de divisa sem nº)", SlotState.WARN)
        )
        decision == com.ligeirinho.filtrocorridas.engine.Decision.RETURN_TO_AREA -> StructuredRideData(
            priceText = priceText,
            priceState = SlotState.OK,
            hourlyText = hourlyText,
            hourlyState = SlotState.OK,
            pricePerKmSlot = MetricSlot("2,82/km", "R$/km bruto", SlotState.OK),
            totalDistanceSlot = MetricSlot("6,7 km", "Total", SlotState.OK),
            pickupDistanceSlot = MetricSlot("1,2 km", "Embarque", SlotState.OK),
            ratingSlot = MetricSlot("★ 4,95", "Nota", SlotState.OK),
            alert = AlertSlot("Embarque fora · leva p/ Zona 2", SlotState.INFO, "↩"),
            pickup = AddressSlot("Emb", "Rua Uranos", SlotState.NEUTRAL),
            dropoff = AddressSlot("Dest", "Rua Pirangi (Zona 2)", SlotState.OK)
        )
        else -> null
    }
    val structured = rawStructured?.let { it.copy(compactExtraReason = RideCardBuilder.compactExtraReason(it)) }

    val sampleZoneName = when {
        trafficHeavy -> "Bonsucesso"
        decision == com.ligeirinho.filtrocorridas.engine.Decision.UNCERTAIN -> "Olaria"
        else -> null
    }
    val sampleZoneColor = when {
        trafficHeavy -> "#1D4ED8"
        decision == com.ligeirinho.filtrocorridas.engine.Decision.UNCERTAIN -> "#1D4ED8"
        else -> null
    }
    val effectiveZoneColorHex = if (trafficHeavy) CardPalette.WORSE_ROUTE_HEX else zoneColorHexOverride

    return RideCardModel(
        decision = decision,
        appSource = app,
        title = title,
        statusLabel = status,
        priceText = priceText,
        hourlyText = hourlyText,
        secondaryMetrics = if (isOutsideSample) listOf("R$ 1,25/km", "5,3 km", "★ 4,93") else listOf("R$ 2,82/km", "6,7 km", "★ 4,95"),
        fuelText = est?.costText,
        profitText = profitLine,
        profitPositive = (est?.netProfit ?: 1.0) > 0.0,
        checklist = checklist,
        zoneColorHex = effectiveZoneColorHex,
        autoHideMs = 3500L,
        isCheckingRoute = checkingRoute,
        destinationZoneName = sampleZoneName,
        destinationZoneColorHex = sampleZoneColor,
        worseRouteBannerText = if (trafficHeavy) "TRAJETO PIOR · 4,4 km reais (99: 1,8)" else null,
        structured = structured
    )
}

internal fun MainActivity.showPreviewSequence() {
    if (!ensureOverlayForPreview()) return
    lifecycleScope.launch {
        showPreview(
            com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA,
            zoneColorHexOverride = CardPalette.CHECKING_ROUTE_HEX,
            checkingRoute = true
        )
        kotlinx.coroutines.delay(1500L)
        showPreview(com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA)
        kotlinx.coroutines.delay(1900L)
        showPreview(com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA)
        kotlinx.coroutines.delay(1900L)
        showPreview(
            com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE,
            zoneColorHexOverride = "#1D4ED8"
        )
        kotlinx.coroutines.delay(1600L)
        showPreview(
            com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE,
            zoneColorHexOverride = "#22D3EE"
        )
        kotlinx.coroutines.delay(1600L)
        showPreview(com.ligeirinho.filtrocorridas.engine.Decision.UNCERTAIN)
        kotlinx.coroutines.delay(1600L)
        showPreview(com.ligeirinho.filtrocorridas.engine.Decision.RETURN_TO_AREA)
        kotlinx.coroutines.delay(1800L)
        // Corrida que passou em tudo, mas o transito de agora derrubou o R$/h
        showPreview(com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA, trafficHeavy = true)
    }
}
