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
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.OverlayManager
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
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
    btn.setTextColor(Color.WHITE)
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
        val swatch = TextView(this).apply {
            text = if (hex.equals(current, ignoreCase = true)) "✓" else ""
            gravity = android.view.Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            contentDescription = name
            val (swBg, swAccent) = CardPalette.swatch(hex.toColorInt(), decisionFor(slot))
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

internal fun MainActivity.showPreview(decision: com.ligeirinho.filtrocorridas.engine.Decision, trafficHeavy: Boolean = false) {
    if (!Settings.canDrawOverlays(this)) {
        // So a previa usa "Sobrepor tela"; os cards em cima da 99/Uber vem da Acessibilidade
        Toast.makeText(this, R.string.painel_para_ver_a_previa_aqui, Toast.LENGTH_LONG).show()
        SetupChecks.open(this, SetupChecks.overlayIntents(this))
        return
    }
    val overlay = previewOverlay ?: OverlayManager(applicationContext).also { previewOverlay = it }
    val cfg = repository.load()
    val est = FuelCalculator.estimate(6.7, 18.90, 42.0, cfg)
    val profitLine = est?.let { listOfNotNull(it.profitText, it.netHourlyText).joinToString(" · ") }

    val (title, status, app, checklist) = if (trafficHeavy) listOf(
        "Trânsito pesado agora",
        "RECUSANDO",
        "99",
        "✘ Trânsito agora: 25 min (a 99 dizia 11) → R$ 16/h\n✔ Nota 4,92  •  ✔ R$1,80/km  •  ✔ Emb 1,8km\n✔ Embarque: Rua Felizardo Fortes\n✔ Destino: Av. Brasil, Bonsucesso"
    ) else when (decision) {
        com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA -> listOf(
            "Dentro da área",
            "ACEITANDO",
            "UBER",
            "🚦 Trânsito ok: 12 min (a 99 dizia 11)\n✔ Nota 4,95  •  ✔ R$42/h  •  ✔ Emb 1,2km\n✔ Embarque: Rua Pirangi\n✔ Destino: Av. Lobo Júnior"
        )
        com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA -> listOf(
            "Fora dos critérios",
            "RECUSANDO",
            "99",
            "✔ Nota 4,90  •  ✘ R$24/h (mín 30)\n✔ Embarque: Estrada do Laranjal\n✘ Destino fora: Belford Roxo"
        )
        com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE -> listOf(
            "Corrida entre zonas",
            "VOCÊ DECIDE",
            "UBER",
            "✔ Embarque na Zona 1  •  ✔ Destino na Zona 2  •  ✔ 6,7 km"
        )
        com.ligeirinho.filtrocorridas.engine.Decision.UNCERTAIN -> listOf(
            "Local incerto — confira",
            "VOCÊ DECIDE",
            "UBER",
            "✔ R$42/h  •  ✔ Emb 1,2km\n✔ Embarque: Rua Pirangi\n⚠ Destino: Rua Uranos (rua de divisa sem nº)"
        )
        com.ligeirinho.filtrocorridas.engine.Decision.RETURN_TO_AREA -> listOf(
            "Retorno p/ Zona 2",
            "VOCÊ DECIDE",
            "99",
            "⇄ Embarque fora, leva p/ Zona 2: Rua Uranos\n✔ Destino: Rua Pirangi"
        )
        else -> listOf("Prévia", "INFO", "99", "Exemplo")
    }

    overlay.showRideCard(
        RideCardModel(
            decision = decision,
            appSource = app,
            title = title,
            statusLabel = status,
            priceText = "R$ 18,90",
            hourlyText = if (trafficHeavy) "R$ 16/h" else "R$ 42/h",
            secondaryMetrics = listOf("R$ 2,82/km", "6,7 km", "★ 4,95"),
            fuelText = est?.costText,
            profitText = profitLine,
            profitPositive = (est?.netProfit ?: 1.0) > 0.0,
            checklist = checklist,
            autoHideMs = 3500L
        )
    )
}

internal fun MainActivity.showPreviewSequence() {
    val order = listOf(
        com.ligeirinho.filtrocorridas.engine.Decision.INSIDE_AREA,
        com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA,
        com.ligeirinho.filtrocorridas.engine.Decision.INTER_ZONE,
        com.ligeirinho.filtrocorridas.engine.Decision.UNCERTAIN,
        com.ligeirinho.filtrocorridas.engine.Decision.RETURN_TO_AREA
    )
    lifecycleScope.launch {
        for (d in order) {
            showPreview(d)
            kotlinx.coroutines.delay(2600L)
        }
        // Corrida que passou em tudo, mas o transito de agora derrubou o R$/h
        showPreview(com.ligeirinho.filtrocorridas.engine.Decision.OUTSIDE_AREA, trafficHeavy = true)
    }
}
