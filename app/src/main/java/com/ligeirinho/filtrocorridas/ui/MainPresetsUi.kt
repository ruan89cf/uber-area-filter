package com.ligeirinho.filtrocorridas.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDragHandleView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ModePreset
import com.ligeirinho.filtrocorridas.model.RunState
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZonePreset
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.util.PT_BR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

// Controlador V4 do MainActivity: veículos (Moto/Carro), propostas editáveis,
// presets de zona + "Ir p/ Casa", grade 2x2 com Bottom Sheets e resumo de Ganhos.

internal enum class TelemetryKind { MIN_HOUR, MIN_KM, MAX_PICKUP, FARE_AND_RATING }

/** V7: as folhas antigas abrem as novas (mesmo resultado, visual do prototipo). */
private const val V7_SHEETS = true

internal fun MainActivity.setupV4Cockpit() {
    binding.btnVehiclePill.setOnClickListener {
        UiPolish.tick(it)
        showVehiclePickerSheet(isFirstLaunch = false)
    }
    binding.btnAjustesVehicleMoto.setOnClickListener {
        UiPolish.tick(it)
        switchVehicleProfile(VehicleProfile.MOTO)
    }
    binding.btnAjustesVehicleCarro.setOnClickListener {
        UiPolish.tick(it)
        switchVehicleProfile(VehicleProfile.CARRO)
    }
    binding.btnOpenVehicleWizard.setOnClickListener {
        showVehiclePickerSheet(isFirstLaunch = false)
    }

    binding.btnHeroPauseQuick.setOnClickListener {
        val cfg = repository.load()
        setHeroMode(if (cfg.actionsPaused) RunState.ON else RunState.PAUSED)
    }
    binding.btnHeroPowerQuick.setOnClickListener {
        val cfg = repository.load()
        val running = cfg.isEnabled && !cfg.actionsPaused
        setHeroMode(if (running) RunState.OFF else RunState.ON)
    }

    binding.btnNewProposal.setOnClickListener {
        UiPolish.tick(it)
        ajustesSubTab = 0
        ajustesPresetGuideTab = if (repository.loadVehicleProfile() == VehicleProfile.CARRO) 1 else 0
        applyAjustesSubTabUi()
        refreshV4Cockpit()
        binding.root.selectTab(R.id.tab_ajustes)
    }
    binding.btnQuickOpenZonesTab.setOnClickListener {
        UiPolish.tick(it)
        binding.root.selectTab(R.id.tab_zonas)
    }
    binding.btnQuickGoHome.setOnClickListener {
        UiPolish.tick(it)
        toggleGoHomePreset()
    }
    binding.miniRadarView.setOnClickListener {
        UiPolish.tick(it)
        binding.root.selectTab(R.id.tab_zonas)
    }

    binding.btnAjustesSubPresets.setOnClickListener {
        UiPolish.tick(it)
        ajustesSubTab = 0
        applyAjustesSubTabUi()
        binding.rootScrollView.scrollTo(0, 0)
    }
    binding.btnAjustesSubMotor.setOnClickListener {
        UiPolish.tick(it)
        ajustesSubTab = 1
        applyAjustesSubTabUi()
        binding.rootScrollView.scrollTo(0, 0)
    }
    binding.btnAjustesSubVisual.setOnClickListener {
        UiPolish.tick(it)
        ajustesSubTab = 2
        applyAjustesSubTabUi()
        binding.rootScrollView.scrollTo(0, 0)
    }
    binding.btnAjustesSubSistema.setOnClickListener {
        UiPolish.tick(it)
        ajustesSubTab = 3
        applyAjustesSubTabUi()
        binding.rootScrollView.scrollTo(0, 0)
    }

    binding.btnPresetGuideMoto.setOnClickListener {
        UiPolish.tick(it)
        ajustesPresetGuideTab = 0
        refreshV4Cockpit()
    }
    binding.btnPresetGuideCarro.setOnClickListener {
        UiPolish.tick(it)
        ajustesPresetGuideTab = 1
        refreshV4Cockpit()
    }
    binding.btnAjustesNewPreset.setOnClickListener {
        UiPolish.tick(it)
        val target = if (resolvedPresetGuideTab(repository.loadVehicleProfile()) == 1) {
            VehicleProfile.CARRO
        } else {
            VehicleProfile.MOTO
        }
        showCreatePresetSheet(target)
    }
    binding.btnAjustesSetupWizard.setOnClickListener {
        UiPolish.tick(it)
        SetupWizardActivity.open(this)
    }
    if (binding.layoutVisualCustomizationContent.isVisible) {
        binding.txtVisualToggleArrow.rotation = 180f
    }

    binding.cellMinHour.setOnClickListener { showTelemetryRuleSheet(TelemetryKind.MIN_HOUR) }
    binding.cellMinKm.setOnClickListener { showTelemetryRuleSheet(TelemetryKind.MIN_KM) }
    binding.cellMaxPickup.setOnClickListener { showTelemetryRuleSheet(TelemetryKind.MAX_PICKUP) }
    binding.cellFareRating.setOnClickListener { showTelemetryRuleSheet(TelemetryKind.FARE_AND_RATING) }
    binding.btnCustomizeFullProposal.setOnClickListener { showFullProposalSheet() }

    binding.btnSaveZonePreset.setOnClickListener { showCreateZonePresetSheet() }
    binding.btnZoneTabGoHome.setOnClickListener { toggleGoHomePreset() }

    binding.btnGanhosSegResumo.setOnClickListener {
        UiPolish.tick(it)
        ganhosActiveSegment = 0
        applyGanhosSegmentUi()
    }
    binding.btnGanhosSegCorridas.setOnClickListener {
        UiPolish.tick(it)
        ganhosActiveSegment = 1
        applyGanhosSegmentUi()
    }
    binding.btnGanhosSegFavoritos.setOnClickListener {
        UiPolish.tick(it)
        ganhosActiveSegment = 2
        applyGanhosSegmentUi()
    }
    binding.btnToggleShotsQuick.setOnClickListener {
        UiPolish.tick(it)
        binding.switchSaveRideScreenshots.isChecked = !binding.switchSaveRideScreenshots.isChecked
        refreshV4Cockpit()
    }
    binding.btnOpenFullEarnings.setOnClickListener {
        startActivity(Intent(this, EarningsActivity::class.java))
    }

    binding.btnAjustesAccount.setOnClickListener {
        AccountActivity.open(this, locked = false)
    }
    binding.btnAjustesWhatsNew.setOnClickListener {
        startActivity(Intent(this, WhatsNewActivity::class.java).apply {
            putExtra(WhatsNewActivity.EXTRA_FROM_MAIN, true)
        })
    }

    // O 1º acesso (escolha Moto/Carro) e disparado de forma ordenada no onResume() da MainActivity,
    // evitando colidir com o SetupWizard ou o pedido de localizacao.
}

internal fun MainActivity.refreshV4Cockpit() {
    if (!isUiReady()) return
    val cfg = repository.load()
    val vehicle = repository.loadVehicleProfile()
    val presets = repository.loadModePresets(vehicle)
    val activePresetId = repository.loadActiveModePresetId(vehicle)
    val activePreset = presets.firstOrNull { it.id == activePresetId } ?: presets.first()
    val zonePresets = repository.loadZonePresets()
    val activeZoneId = repository.loadActiveZonePresetId()
    val activeZone = zonePresets.firstOrNull { it.id == activeZoneId } ?: zonePresets.first()
    val goHome = repository.isGoHomeActive()

    // 1. Pílula discreta no cabeçalho + cartões de veículo em Ajustes
    binding.imgVehiclePillIcon.setImageResource(if (vehicle == VehicleProfile.CARRO) R.drawable.ic_car else R.drawable.ic_moto)
    val kmLStr = if (cfg.kmPerUnit % 1.0 == 0.0) "${cfg.kmPerUnit.toInt()}" else String.format(PT_BR, "%.1f", cfg.kmPerUnit)
    binding.txtVehiclePillLabel.text = "${vehicle.label} · $kmLStr km/${FilterConfig.fuelUnit(cfg.fuelType)}"

    val cPrimary = ContextCompat.getColor(this, R.color.fi_primary)
    val cPrimarySoft = ContextCompat.getColor(this, R.color.fi_secondary_container)
    val cCardBg = ContextCompat.getColor(this, R.color.fi_surface_container_low)
    val cTileBg = ContextCompat.getColor(this, R.color.fi_surface_container_high)
    val cOutline = ContextCompat.getColor(this, R.color.fi_outline_variant)
    val cText = ContextCompat.getColor(this, R.color.fi_on_surface)
    val cMuted = ContextCompat.getColor(this, R.color.fi_on_surface_variant)
    val cOk = ContextCompat.getColor(this, R.color.st_ok)
    val cOkSoft = ContextCompat.getColor(this, R.color.st_ok_container)
    val cWarn = ContextCompat.getColor(this, R.color.st_warn)
    val cWarnSoft = ContextCompat.getColor(this, R.color.st_warn_container)
    val cBad = ContextCompat.getColor(this, R.color.st_bad)
    val cBadSoft = ContextCompat.getColor(this, R.color.st_bad_container)

    fun styleVehicleTile(v: View, selected: Boolean) {
        v.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(if (selected) cPrimarySoft else cTileBg)
            setStroke(dp(if (selected) 2 else 1), if (selected) cPrimary else cOutline)
        }
    }
    styleVehicleTile(binding.btnAjustesVehicleMoto, vehicle == VehicleProfile.MOTO)
    styleVehicleTile(binding.btnAjustesVehicleCarro, vehicle == VehicleProfile.CARRO)
    val motoFuel = repository.loadVehicleFuel(VehicleProfile.MOTO)
    val carroFuel = repository.loadVehicleFuel(VehicleProfile.CARRO)
    binding.txtAjustesMotoSub.text = "${fmtKm(motoFuel.kmPerUnit)} km/${FilterConfig.fuelUnit(motoFuel.fuelType)}"
    binding.txtAjustesCarroSub.text = "${fmtKm(carroFuel.kmPerUnit)} km/${FilterConfig.fuelUnit(carroFuel.fuelType)}"

    // 2. Deck de Propostas Ativas (2 colunas)
    val grid = binding.presetGridContainer
    grid.removeAllViews()
    presets.chunked(2).forEachIndexed { rowIdx, pair ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (rowIdx > 0) topMargin = dp(8)
            }
        }
        pair.forEachIndexed { colIdx, item ->
            val sel = item.id == activePreset.id
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(13), dp(14), dp(13))
                isClickable = true
                isFocusable = true
                clipToOutline = true
                foreground = ContextCompat.getDrawable(this@refreshV4Cockpit, android.util.TypedValue().also {
                    theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
                }.resourceId)
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(if (sel) cPrimarySoft else cCardBg)
                    setStroke(dp(if (sel) 2 else 1), if (sel) cPrimary else cOutline)
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (colIdx == 0) marginEnd = dp(4) else marginStart = dp(4)
                }
                setOnClickListener {
                    UiPolish.tick(this)
                    applyModePreset(item)
                }
                setOnLongClickListener {
                    UiPolish.tick(this)
                    applyModePreset(item)
                    showFullProposalSheet()
                    true
                }
            }
            val topLine = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topLine.addView(ImageView(this).apply {
                setImageResource(presetIconRes(item.iconKey))
                imageTintList = ColorStateList.valueOf(if (sel) cPrimary else cMuted)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(17), dp(17)).apply { marginEnd = dp(6) }
            })
            topLine.addView(TextView(this).apply {
                text = item.name
                textSize = 14.5f
                typeface = UiPolish.Fonts.bold(this@refreshV4Cockpit)
                setTextColor(if (sel) cPrimary else cText)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (sel) {
                topLine.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(cPrimary)
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(7), dp(7))
                })
            }
            card.addView(topLine)

            val metricsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                setPadding(0, dp(8), 0, 0)
            }
            metricsRow.addView(TextView(this).apply {
                text = "R$ ${item.minHourlyRate.toInt()}/h"
                textSize = 18f
                typeface = UiPolish.Fonts.numberBold(this@refreshV4Cockpit)
                fontFeatureSettings = "tnum"
                setTextColor(cText)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            metricsRow.addView(TextView(this).apply {
                text = "R$ ${String.format(PT_BR, "%.2f", item.minPricePerKm)}/km"
                textSize = 13f
                typeface = UiPolish.Fonts.number(this@refreshV4Cockpit)
                fontFeatureSettings = "tnum"
                setTextColor(cMuted)
            })
            card.addView(metricsRow)

            if (item.linkedZonePresetId.isNotBlank()) {
                val linkedName = zonePresets.firstOrNull { it.id == item.linkedZonePresetId }?.name
                if (linkedName != null) {
                    card.addView(TextView(this).apply {
                        text = "Zona: $linkedName"
                        textSize = 12f
                        typeface = UiPolish.Fonts.semiBold(this@refreshV4Cockpit)
                        setTextColor(cPrimary)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, dp(5), 0, 0)
                    })
                }
            }
            row.addView(card)
        }
        if (pair.size == 1) {
            row.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(4) }
            })
        }
        grid.addView(row)
    }

    // 3. Região de atuação V6 (Cartão Radar + Botão dedicado Ir p/ Casa + Trilho limpo) + Zonas tab
    fun buildZoneChip(
        label: String,
        iconRes: Int?,
        selected: Boolean,
        accentFg: Int,
        accentBg: Int,
        onLongClick: (() -> Unit)? = null,
        onClick: () -> Unit
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        setPadding(dp(14), dp(9), dp(14), dp(9))
        background = GradientDrawable().apply {
            cornerRadius = dp(99).toFloat()
            setColor(if (selected) accentBg else cCardBg)
            setStroke(dp(1), if (selected) accentFg else cOutline)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) }
        if (iconRes != null) {
            addView(ImageView(this@refreshV4Cockpit).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(if (selected) accentFg else cMuted)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(6) }
            })
        }
        addView(TextView(this@refreshV4Cockpit).apply {
            text = label
            textSize = 13.5f
            typeface = UiPolish.Fonts.bold(this@refreshV4Cockpit)
            setTextColor(if (selected) accentFg else cText)
        })
        setOnClickListener {
            UiPolish.tick(this)
            onClick()
        }
        if (onLongClick != null) {
            setOnLongClickListener {
                UiPolish.tick(this)
                onLongClick()
                true
            }
        }
    }

    val greenCount = cfg.mapZones.count { it.mode == ZoneMode.ALLOWED }
    val redCount = cfg.mapZones.count { it.mode == ZoneMode.BLOCKED }
    val radarMode = when {
        goHome -> MiniRadarView.Mode.HOME
        !cfg.zonesEnabled || (greenCount == 0 && cfg.mapZones.isEmpty()) -> MiniRadarView.Mode.FREE
        else -> MiniRadarView.Mode.ZONES
    }
    binding.miniRadarView.setRadarState(radarMode, greenCount > 0, redCount > 0)

    binding.txtQuickZoneTitle.text = if (goHome) "Modo Ir p/ Casa" else activeZone.name

    fun addZoneStatusPill(textLabel: String, fg: Int, bg: Int) {
        binding.boxQuickZoneBadges.addView(TextView(this).apply {
            text = textLabel
            textSize = 11.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = UiPolish.Fonts.bold(this@refreshV4Cockpit)
            fontFeatureSettings = "tnum"
            setTextColor(fg)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(7).toFloat()
                setColor(bg)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        })
    }

    binding.boxQuickZoneBadges.removeAllViews()
    when {
        goHome -> {
            val hId = repository.loadHomeZoneId()
            val hName = cfg.mapZones.firstOrNull { it.id == hId }?.name ?: "Casa"
            addZoneStatusPill("Destino: $hName", cWarn, cWarnSoft)
        }
        !cfg.zonesEnabled -> {
            addZoneStatusPill("Cidade livre · sem filtro", cMuted, cTileBg)
        }
        cfg.mapZones.isEmpty() -> {
            addZoneStatusPill("Nenhuma área desenhada", cWarn, cWarnSoft)
        }
        else -> {
            addZoneStatusPill("$greenCount verde${if (greenCount == 1) "" else "s"}", cOk, cOkSoft)
            addZoneStatusPill("$redCount proibida${if (redCount == 1) "" else "s"}", cBad, cBadSoft)
        }
    }

    // Botão dedicado Ir p/ Casa no cartão Radar
    binding.btnQuickGoHome.apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (goHome) cWarn else cTileBg)
            if (!goHome) setStroke(dp(1), cOutline)
        }
    }
    binding.imgQuickGoHomeIcon.imageTintList = ColorStateList.valueOf(if (goHome) Color.WHITE else cText)
    binding.txtQuickGoHomeLabel.apply {
        text = getString(if (goHome) R.string.v4_em_casa else R.string.v4_ir_para_casa)
        setTextColor(if (goHome) Color.WHITE else cText)
    }

    // Trilho horizontal limpo dos presets de região (sem misturar Ir p/ Casa)
    binding.quickZonesRow.removeAllViews()
    zonePresets.forEachIndexed { idx, zp ->
        val sel = !goHome && zp.id == activeZone.id
        binding.quickZonesRow.addView(TextView(this).apply {
            text = zp.name
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = if (sel) UiPolish.Fonts.bold(this@refreshV4Cockpit) else UiPolish.Fonts.semiBold(this@refreshV4Cockpit)
            setTextColor(if (sel) cPrimary else cMuted)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = if (sel) GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(cCardBg)
                setStroke(dp(1), cPrimary)
            } else null
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (idx > 0) marginStart = dp(6)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                UiPolish.tick(this)
                applyZonePreset(zp)
            }
        })
    }

    binding.zoneTabPresetsRow.removeAllViews()
    zonePresets.forEach { zp ->
        val sel = !goHome && zp.id == activeZone.id
        binding.zoneTabPresetsRow.addView(
            buildZoneChip(zp.name, null, sel, cPrimary, cPrimarySoft, onLongClick = {
                showZonePresetEditorSheet(zp)
            }) {
                applyZonePreset(zp)
            }
        )
    }
    binding.btnZoneTabGoHome.apply {
        text = if (goHome) "Sair do modo Ir p/ Casa" else "Ir p/ Casa (só corridas rumo à sua zona)"
        backgroundTintList = ColorStateList.valueOf(if (goHome) cWarnSoft else cPrimarySoft)
        setTextColor(if (goHome) cWarn else cPrimary)
        iconTint = ColorStateList.valueOf(if (goHome) cWarn else cPrimary)
    }

    // 4. Grade 2x2 de Telemetria + Resumo Passivo (switches vivem em Ajustes > Motor e Zonas)
    binding.txtTelemetryPresetName.text = activePreset.name
    binding.txtTelemetryPresetTagline.text = activePreset.tagline.ifBlank { "Proposta personalizada (${vehicle.label})" }
    binding.txtMetricMinHour.text = if (cfg.filterByHourlyRateEnabled) {
        "R$ ${cfg.minHourlyRate.toInt()}/h"
    } else {
        "Desligado"
    }
    binding.txtMetricMinKm.text = if (cfg.filterByPricePerKmEnabled) {
        "R$ ${String.format(PT_BR, "%.2f", cfg.minPricePerKm)}/km"
    } else {
        "Desligado"
    }
    binding.txtMetricMaxPickup.text = if (cfg.filterByPickupDistEnabled) {
        "${String.format(PT_BR, "%.1f", cfg.maxPickupDistanceKm)} km"
    } else {
        "Sem limite"
    }
    val fareStr = if (cfg.filterByMinPriceEnabled) "R$ ${cfg.minRidePrice.toInt()}" else "Sem mín."
    val ratStr = if (cfg.filterByRatingEnabled) String.format(PT_BR, "%.2f", cfg.minRating) else "Qualquer"
    binding.txtMetricFareRating.text = "$fareStr · $ratStr"

    val activeSummaryFlags = buildList {
        if (cfg.autoAcceptInsideArea) add("Auto-aceite")
        if (cfg.autoRejectEnabled) add("Auto-recusa")
        if (cfg.trafficCheckEnabled) add("Trajeto real")
        if (cfg.trafficTimeCheckEnabled) add("Trânsito")
        if (cfg.rejectUberMultiStopRides) add("Sem paradas")
        if (cfg.reject99RiskAreaBadge) add("Risco 99")
        if (cfg.rejectNewPassenger) add("Sem conta nova")
    }
    binding.txtTelemetryPassiveSummary.text = if (activeSummaryFlags.isEmpty()) {
        "Nenhuma proteção extra ativa"
    } else {
        activeSummaryFlags.joinToString(" · ")
    }

    // 5. Sub-guias e Guias de Presets em Ajustes (Moto | Carro)
    applyAjustesSubTabUi()
    refreshAjustesPresetGuides(vehicle)

    // 6. Ganhos segmentado & prints
    binding.txtToggleShotsQuickLabel.text = if (cfg.saveRideScreenshotsEnabled) "Prints ativos" else "Prints pausados"
    applyGanhosSegmentUi()
    refreshGanhosOverview(cfg)
    refreshFavoritesPreview()
    refreshV7Stats()
    scheduleV7Render()
}

internal fun MainActivity.applyAjustesSubTabUi() {
    val cSelBg = ContextCompat.getColor(this, R.color.fi_secondary_container)
    val cSelFg = ContextCompat.getColor(this, R.color.fi_on_secondary_container)
    val cMuted = ContextCompat.getColor(this, R.color.fi_on_surface_variant)
    val btns = listOf(
        binding.btnAjustesSubPresets,
        binding.btnAjustesSubMotor,
        binding.btnAjustesSubVisual,
        binding.btnAjustesSubSistema
    )
    btns.forEachIndexed { idx, tv ->
        val sel = idx == ajustesSubTab
        tv.setTextColor(if (sel) cSelFg else cMuted)
        tv.background = if (sel) GradientDrawable().apply {
            cornerRadius = dp(99).toFloat()
            setColor(cSelBg)
        } else null
    }
    binding.ajustesSubPresets.visibility = if (ajustesSubTab == 0) View.VISIBLE else View.GONE
    binding.ajustesSubMotor.visibility = if (ajustesSubTab == 1) View.VISIBLE else View.GONE
    binding.ajustesSubVisual.visibility = if (ajustesSubTab == 2) View.VISIBLE else View.GONE
    binding.ajustesSubSistema.visibility = if (ajustesSubTab == 3) View.VISIBLE else View.GONE
}

internal fun MainActivity.resolvedPresetGuideTab(activeVehicle: VehicleProfile): Int {
    if (ajustesPresetGuideTab in 0..1) return ajustesPresetGuideTab
    return if (activeVehicle == VehicleProfile.CARRO) 1 else 0
}

/**
 * Renderiza as guias de presets (Moto | Carro) na sub-guia Presets de Ajustes.
 * Regiões fica exclusivamente na aba Zonas para evitar repetição entre guias.
 */
private fun MainActivity.refreshAjustesPresetGuides(activeVehicle: VehicleProfile) {
    val tab = resolvedPresetGuideTab(activeVehicle)
    val cPrimary = ContextCompat.getColor(this, R.color.fi_primary)
    val cPrimarySoft = ContextCompat.getColor(this, R.color.fi_secondary_container)
    val cSelFg = ContextCompat.getColor(this, R.color.fi_on_secondary_container)
    val cTileBg = ContextCompat.getColor(this, R.color.fi_surface_container_high)
    val cOutline = ContextCompat.getColor(this, R.color.fi_outline_variant)
    val cText = ContextCompat.getColor(this, R.color.fi_on_surface)
    val cMuted = ContextCompat.getColor(this, R.color.fi_on_surface_variant)
    val cOk = ContextCompat.getColor(this, R.color.st_ok)
    val cOkSoft = ContextCompat.getColor(this, R.color.st_ok_container)

    val motoPresets = repository.loadModePresets(VehicleProfile.MOTO)
    val carroPresets = repository.loadModePresets(VehicleProfile.CARRO)
    binding.btnPresetGuideMoto.text = "Moto (${motoPresets.size})"
    binding.btnPresetGuideCarro.text = "Carro (${carroPresets.size})"

    val tabButtons = listOf(binding.btnPresetGuideMoto, binding.btnPresetGuideCarro)
    tabButtons.forEachIndexed { idx, btn ->
        val sel = idx == tab
        btn.setTextColor(if (sel) cSelFg else cMuted)
        btn.background = if (sel) GradientDrawable().apply {
            cornerRadius = dp(99).toFloat()
            setColor(cPrimarySoft)
        } else null
    }
    binding.btnAjustesNewPreset.text = "+ Novo"

    val list = binding.ajustesPresetGuideList
    list.removeAllViews()

    val targetVehicle = if (tab == 1) VehicleProfile.CARRO else VehicleProfile.MOTO
    val presets = if (tab == 1) carroPresets else motoPresets
    val activeIdForVehicle = repository.loadActiveModePresetId(targetVehicle)
    val zonePresets = repository.loadZonePresets()

    presets.forEachIndexed { idx, preset ->
        if (idx > 0) {
            list.addView(View(this).apply {
                setBackgroundColor(cOutline)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
        }
        val isSelectedInVehicle = preset.id == activeIdForVehicle
        val isLive = isSelectedInVehicle && targetVehicle == activeVehicle
        val hrStr = if (preset.filterByHourlyRateEnabled) "R$ ${preset.minHourlyRate.toInt()}/h" else "Hora livre"
        val kmStr = if (preset.filterByPricePerKmEnabled) "R$ ${String.format(PT_BR, "%.2f", preset.minPricePerKm)}/km" else "Km livre"
        val pkStr = if (preset.filterByPickupDistEnabled) "Emb ${fmtKm(preset.maxPickupDistanceKm)} km" else "Emb livre"
        val minStr = if (preset.filterByMinPriceEnabled) "Mín R$ ${preset.minRidePrice.toInt()}" else "Sem mín"
        val ratStr = if (preset.filterByRatingEnabled) String.format(PT_BR, "%.2f★", preset.minRating) else "Qualquer nota"
        val linkedName = zonePresets.firstOrNull { it.id == preset.linkedZonePresetId }?.name
        val linkedSuffix = if (linkedName != null) " · $linkedName" else ""

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            foreground = ContextCompat.getDrawable(this@refreshAjustesPresetGuides, android.util.TypedValue().also {
                theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
            }.resourceId)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            setOnClickListener {
                UiPolish.tick(this)
                showPresetEditorSheet(targetVehicle, preset.id)
            }
        }
        row.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(11).toFloat()
                setColor(if (isLive) cOkSoft else if (isSelectedInVehicle) cPrimarySoft else cTileBg)
            }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            addView(ImageView(this@refreshAjustesPresetGuides).apply {
                setImageResource(presetIconRes(preset.iconKey))
                imageTintList = ColorStateList.valueOf(if (isLive) cOk else if (isSelectedInVehicle) cPrimary else cMuted)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(19), dp(19))
            })
        })
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = preset.name
            textSize = 15f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = UiPolish.Fonts.bold(this@refreshAjustesPresetGuides)
            setTextColor(cText)
        })
        val badgeText = when {
            isLive -> "Ativo"
            isSelectedInVehicle -> "Padrão"
            else -> null
        }
        if (badgeText != null) {
            titleRow.addView(TextView(this).apply {
                text = badgeText
                textSize = 11f
                typeface = UiPolish.Fonts.bold(this@refreshAjustesPresetGuides)
                setTextColor(if (isLive) cOk else cPrimary)
                setPadding(dp(7), dp(2), dp(7), dp(2))
                background = GradientDrawable().apply {
                    cornerRadius = dp(99).toFloat()
                    setColor(if (isLive) cOkSoft else cPrimarySoft)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) }
            })
        }
        textCol.addView(titleRow)
        textCol.addView(TextView(this).apply {
            text = "$hrStr · $kmStr · $pkStr\n$minStr · $ratStr$linkedSuffix"
            textSize = 12.5f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = UiPolish.Fonts.regular(this@refreshAjustesPresetGuides)
            fontFeatureSettings = "tnum"
            setTextColor(cMuted)
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(textCol)
        row.addView(TextView(this).apply {
            text = "Corrigir"
            textSize = 12.5f
            typeface = UiPolish.Fonts.bold(this@refreshAjustesPresetGuides)
            setTextColor(cPrimary)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(2) }
        })
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = ColorStateList.valueOf(cPrimary)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
        })
        list.addView(row)
    }
}

internal fun MainActivity.applyGanhosSegmentUi() {
    val cSelBg = ContextCompat.getColor(this, R.color.fi_secondary_container)
    val cSelFg = ContextCompat.getColor(this, R.color.fi_on_secondary_container)
    val cMuted = ContextCompat.getColor(this, R.color.fi_on_surface_variant)
    val btns = listOf(binding.btnGanhosSegResumo, binding.btnGanhosSegCorridas, binding.btnGanhosSegFavoritos)
    btns.forEachIndexed { idx, tv ->
        val sel = idx == ganhosActiveSegment
        tv.setTextColor(if (sel) cSelFg else cMuted)
        tv.background = if (sel) GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(cSelBg)
        } else null
    }
    binding.ganhosSegmentResumo.visibility = if (ganhosActiveSegment == 0) View.VISIBLE else View.GONE
    binding.ganhosSegmentCorridas.visibility = if (ganhosActiveSegment == 1) View.VISIBLE else View.GONE
    binding.ganhosSegmentFavoritos.visibility = if (ganhosActiveSegment == 2) View.VISIBLE else View.GONE
}

private fun MainActivity.refreshGanhosOverview(cfg: FilterConfig) {
    lifecycleScope.launch(Dispatchers.IO) {
        val store = EarningsStore.get(this@refreshGanhosOverview)
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            add(java.util.Calendar.DAY_OF_YEAR, -6)
        }
        val fromTs = cal.timeInMillis
        val fromDay = EarningsStore.dayKey(fromTs)
        val entries = runCatching { store.entriesSince(fromTs) }.getOrDefault(emptyList())
        val dayStats = runCatching { store.daysSince(fromDay) }.getOrDefault(emptyList())
        val todayKey = EarningsStore.dayKey(System.currentTimeMillis())

        val series = ArrayList<Double>(7)
        for (i in 0..6) {
            val dCal = (cal.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, i) }
            val dk = EarningsStore.dayKey(dCal.timeInMillis)
            val dayEntries = entries.filter { !it.recurring && EarningsStore.dayKey(it.ts) == dk && it.status != EarningsStore.STATUS_CANCELLED }
            val gross = dayEntries.filter { it.kind == EarningsStore.KIND_RIDE || it.kind == EarningsStore.KIND_INCOME }.sumOf { it.amount }
            val fuel = dayEntries.filter { it.kind == EarningsStore.KIND_RIDE }.sumOf { it.fuelCost }
            val exp = dayEntries.filter { it.kind == EarningsStore.KIND_EXPENSE }.sumOf { it.amount }
            series += (gross - fuel - exp).coerceAtLeast(0.0)
        }

        val todayEntries = entries.filter { !it.recurring && EarningsStore.dayKey(it.ts) == todayKey && it.status != EarningsStore.STATUS_CANCELLED }
        val todayRides = todayEntries.filter { it.kind == EarningsStore.KIND_RIDE }
        val grossToday = todayRides.sumOf { it.amount } + todayEntries.filter { it.kind == EarningsStore.KIND_INCOME }.sumOf { it.amount }
        val fuelToday = todayRides.sumOf { it.fuelCost }
        val expToday = todayEntries.filter { it.kind == EarningsStore.KIND_EXPENSE }.sumOf { it.amount }
        val netToday = grossToday - fuelToday - expToday
        val kmToday = todayRides.sumOf { it.km + it.pickupKm }
        val todayStat = dayStats.firstOrNull { it.day == todayKey }
        val hoursToday = when {
            todayStat != null && todayStat.manualMin > 0 -> todayStat.manualMin / 60.0
            todayStat != null && todayStat.onlineSec > 60L -> todayStat.onlineSec / 3600.0
            else -> todayRides.sumOf { it.minutes } / 60.0
        }
        val hourlyToday = if (hoursToday > 0.05) netToday / hoursToday else 0.0
        val perKmToday = if (kmToday > 0.1) grossToday / kmToday else 0.0
        val rideCount = todayRides.size

        withContext(Dispatchers.Main) {
            if (isFinishing || isDestroyed) return@withContext
            binding.txtTodayNet.text = String.format(PT_BR, "R$ %.2f", netToday)
            binding.txtTodayHourly.text = "R$ ${hourlyToday.roundToInt()}/h"
            binding.txtTodayPerKm.text = String.format(PT_BR, "R$ %.2f", perKmToday)
            binding.txtTodayCount.text = rideCount.toString()
            binding.txtTodayDelta.text = if (rideCount > 0) "$rideCount hoje" else "Sem corridas hoje"
            binding.txtTodayBreakdown.text = if (grossToday > 0.0) {
                val pct = ((netToday / grossToday) * 100.0).coerceIn(0.0, 100.0).roundToInt()
                String.format(PT_BR, "Bruto R$ %.2f · Gastos R$ %.2f · Margem %d%%", grossToday, fuelToday + expToday, pct)
            } else {
                "As corridas avaliadas e aceitas aparecem automaticamente aqui."
            }
            binding.miniEarningsSparkline.setSeries(series)
        }
    }
}

private fun MainActivity.refreshFavoritesPreview() {
    val container = binding.favoritesPreviewContainer
    container.removeAllViews()
    val favs = repository.getFavorites()
    val cText = ContextCompat.getColor(this, R.color.fi_on_surface)
    val cMuted = ContextCompat.getColor(this, R.color.fi_on_surface_variant)
    val cOutline = ContextCompat.getColor(this, R.color.fi_outline_variant)
    val cTile = ContextCompat.getColor(this, R.color.fi_surface_container_high)
    val cWarn = ContextCompat.getColor(this, R.color.st_warn)
    val cWarnSoft = ContextCompat.getColor(this, R.color.st_warn_container)

    if (favs.isEmpty()) {
        container.addView(TextView(this).apply {
            text = "Nenhum passageiro fixo salvo ainda. Salve pelo histórico de corridas ou pelo botão acima."
            textSize = 13.5f
            setTextColor(cMuted)
            setPadding(0, dp(6), 0, dp(2))
        })
        return
    }

    favs.take(5).forEach { f ->
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(cTile)
                setStroke(dp(1), cOutline)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = f.passengerName.ifBlank { "Passageiro fixo (${f.rideTimeFormatted})" }
            textSize = 14.5f
            typeface = UiPolish.Fonts.bold(this@refreshFavoritesPreview)
            setTextColor(cText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (f.ratingText.isNotBlank()) {
            top.addView(TextView(this).apply {
                text = f.ratingText
                textSize = 12f
                typeface = UiPolish.Fonts.bold(this@refreshFavoritesPreview)
                setTextColor(cWarn)
                setPadding(dp(8), dp(2), dp(8), dp(2))
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(cWarnSoft)
                }
            })
        }
        card.addView(top)
        card.addView(TextView(this).apply {
            text = "${f.rideTimeFormatted} · ${f.pickupAddress} → ${f.dropoffAddress}"
            textSize = 13f
            setTextColor(cMuted)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        })
        container.addView(card)
    }
}

/* ================= AÇÕES DE VEÍCULO, PROPOSTAS E ZONAS ================= */

internal fun MainActivity.switchVehicleProfile(target: VehicleProfile, showToast: Boolean = true) {
    val current = repository.loadVehicleProfile()
    val cfg = repository.load()
    repository.saveVehicleFuel(current, cfg.fuelType, cfg.fuelPricePerUnit, cfg.kmPerUnit)
    repository.markVehiclePicked()
    if (current == target) {
        refreshV4Cockpit()
        return
    }
    val nextFuel = repository.switchVehicleProfile(target)
    ajustesPresetGuideTab = if (target == VehicleProfile.CARRO) 1 else 0
    val nextPresetId = repository.loadActiveModePresetId(target)
    val nextPreset = repository.loadModePresets(target).firstOrNull { it.id == nextPresetId }
        ?: repository.loadModePresets(target).first()
    val updated = nextPreset.applyTo(
        cfg.copy(
            fuelType = nextFuel.fuelType,
            fuelPricePerUnit = nextFuel.fuelPricePerUnit,
            kmPerUnit = nextFuel.kmPerUnit
        )
    )
    repository.save(updated)
    loadConfigIntoUi()
    val unit = FilterConfig.fuelUnit(nextFuel.fuelType)
    if (showToast) v7Toast("${target.label} ativado (${fmtKm(nextFuel.kmPerUnit)} km/$unit · ${nextPreset.name})")
}

internal fun MainActivity.applyModePreset(preset: ModePreset, showToast: Boolean = true) {
    val vehicle = repository.loadVehicleProfile()
    repository.saveActiveModePresetId(vehicle, preset.id)
    var updated = preset.applyTo(repository.load())
    var linkedZoneName: String? = null
    if (preset.linkedZonePresetId.isNotBlank()) {
        val zp = repository.loadZonePresets().firstOrNull { it.id == preset.linkedZonePresetId }
        if (zp != null) {
            repository.setGoHomeActive(false)
            repository.saveActiveZonePresetId(zp.id)
            updated = zp.applyTo(updated)
            linkedZoneName = zp.name
        }
    }
    repository.save(updated)
    loadConfigIntoUi()
    val msg = if (linkedZoneName != null) "${preset.name} ativada com a região $linkedZoneName." else "${preset.name} ativada."
    if (showToast) v7Toast(msg)
}

internal fun MainActivity.applyZonePreset(zp: ZonePreset, showToast: Boolean = true) {
    repository.setGoHomeActive(false)
    repository.saveActiveZonePresetId(zp.id)
    repository.savePreviousZonePresetId(zp.id)
    val updated = zp.applyTo(repository.load())
    repository.save(updated)
    loadConfigIntoUi()
    if (showToast) v7Toast("Região ativa: ${zp.name}")
}

internal fun MainActivity.saveAndSyncPreset(updated: FilterConfig) {
    val vehicle = repository.loadVehicleProfile()
    val activeId = repository.loadActiveModePresetId(vehicle)
    val list = repository.loadModePresets(vehicle).map { p ->
        if (p.id == activeId) p.syncFrom(updated) else p
    }
    repository.saveModePresets(vehicle, list)
    repository.saveVehicleFuel(vehicle, updated.fuelType, updated.fuelPricePerUnit, updated.kmPerUnit)
    repository.save(updated)
    loadConfigIntoUi()
}

internal fun MainActivity.syncActiveZonePresetFromConfig(cfg: FilterConfig) {
    if (repository.isGoHomeActive()) return
    val activeId = repository.loadActiveZonePresetId()
    val list = repository.loadZonePresets().map { z ->
        if (z.id == activeId) z.syncFrom(cfg) else z
    }
    repository.saveZonePresets(list)
}

internal fun MainActivity.syncV4PresetsFromUiSave(saved: FilterConfig) {
    val vehicle = repository.loadVehicleProfile()
    val activeId = repository.loadActiveModePresetId(vehicle)
    val list = repository.loadModePresets(vehicle).map { p ->
        if (p.id == activeId) p.syncFrom(saved) else p
    }
    repository.saveModePresets(vehicle, list)
    repository.saveVehicleFuel(vehicle, saved.fuelType, saved.fuelPricePerUnit, saved.kmPerUnit)
    syncActiveZonePresetFromConfig(saved)
    refreshV4Cockpit()
}

internal fun MainActivity.toggleGoHomePreset() {
    if (repository.isGoHomeActive()) {
        val prevId = repository.loadPreviousZonePresetId()
        val prev = repository.loadZonePresets().firstOrNull { it.id == prevId }
            ?: repository.loadZonePresets().first()
        applyZonePreset(prev, showToast = false)
        v7Toast("Saiu do modo Casa. Região: ${prev.name}")
        return
    }
    val allZones = (repository.load().mapZones + repository.loadZonePresets().flatMap { it.mapZones })
        .distinctBy { it.id }
    val allowedZones = allZones.filter { it.mode == ZoneMode.ALLOWED }
    val savedHomeId = repository.loadHomeZoneId()
    val homeZone = allowedZones.firstOrNull { it.id == savedHomeId }
    if (homeZone != null) {
        repository.savePreviousZonePresetId(repository.loadActiveZonePresetId())
        activateHomeZone(homeZone, allZones.filter { it.mode == ZoneMode.BLOCKED })
        return
    }
    v7HomePick(allowedZones) { picked ->
        repository.savePreviousZonePresetId(repository.loadActiveZonePresetId())
        repository.saveHomeZoneId(picked.id)
        activateHomeZone(picked, allZones.filter { it.mode == ZoneMode.BLOCKED })
    }
}

internal fun MainActivity.activateHomeZone(homeZone: MapZone, blockedZones: List<MapZone>) {
    val cfg = repository.load()
    val homeZones = listOf(homeZone) + blockedZones
    val combinedAllowed = (homeZone.streetNames + cfg.manualAllowedStreets).distinctBy { it.lowercase() }
    val updated = cfg.copy(
        zonesEnabled = true,
        acceptRidesIntoArea = true,
        requireBothPickupAndDropoff = false,
        mapZones = homeZones,
        polygonPoints = homeZone.points,
        allowedKeywords = combinedAllowed
    )
    repository.setGoHomeActive(true)
    repository.save(updated)
    loadConfigIntoUi()
    v7Toast("Modo Casa ativo: destino para ${homeZone.name}")
}

/* ================= BOTTOM SHEETS V4 ================= */

internal fun MainActivity.showVehiclePickerSheet(isFirstLaunch: Boolean) {
    if (V7_SHEETS) {
        // Primeira vez: oferece a configuracao padrao (com moto ou carro), pedido do dono em 30/11/2026
        if (isFirstLaunch) v7DefaultConfigSheet() else v7VehicleSheet(false)
        return
    }
    val ctx = this
    val sheet = BottomSheetDialog(ctx, R.style.ThemeOverlay_Filtro_HelpSheet)
    val cText = ContextCompat.getColor(ctx, R.color.fi_on_surface)
    val cMuted = ContextCompat.getColor(ctx, R.color.fi_on_surface_variant)
    val cPrimary = ContextCompat.getColor(ctx, R.color.fi_primary)
    val cPrimarySoft = ContextCompat.getColor(ctx, R.color.fi_secondary_container)
    val cTile = ContextCompat.getColor(ctx, R.color.fi_surface_container_high)
    val cOutline = ContextCompat.getColor(ctx, R.color.fi_outline_variant)
    val cur = repository.loadVehicleProfile()

    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), 0, dp(20), dp(24))
    }
    root.addView(BottomSheetDragHandleView(ctx))
    root.addView(TextView(ctx).apply {
        text = if (isFirstLaunch) "Qual veículo você dirige hoje?" else "Escolha seu veículo"
        textSize = 20f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cText)
    })
    root.addView(TextView(ctx).apply {
        text = "O Ligeirinho calibra consumo de combustível e propostas de ganho (R$/h e R$/km) para o seu veículo."
        textSize = 14f
        typeface = UiPolish.Fonts.medium(ctx)
        setTextColor(cMuted)
        setPadding(0, dp(6), 0, dp(14))
    })

    fun vehicleCard(profile: VehicleProfile, iconRes: Int, title: String, sub: String): View {
        val sel = cur == profile
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(if (sel) cPrimarySoft else cTile)
                setStroke(dp(if (sel) 2 else 1), if (sel) cPrimary else cOutline)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            addView(ImageView(ctx).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(cPrimary)
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) }
            })
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(ctx).apply {
                text = title
                textSize = 16.5f
                typeface = UiPolish.Fonts.bold(ctx)
                setTextColor(cText)
            })
            col.addView(TextView(ctx).apply {
                text = sub
                textSize = 13.5f
                setTextColor(cMuted)
                setPadding(0, dp(2), 0, 0)
            })
            addView(col)
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = ColorStateList.valueOf(cPrimary)
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            })
            isClickable = true
            setOnClickListener {
                UiPolish.tick(this)
                switchVehicleProfile(profile)
                sheet.dismiss()
            }
        }
    }

    root.addView(vehicleCard(VehicleProfile.MOTO, R.drawable.ic_moto, "Moto", "Base 35 km/L · propostas de R$ 25 a R$ 42/h"))
    root.addView(vehicleCard(VehicleProfile.CARRO, R.drawable.ic_car, "Carro", "Base 10 km/L · propostas de R$ 40 a R$ 62/h"))

    sheet.setContentView(root)
    sheet.show()
}

internal fun MainActivity.showTelemetryRuleSheet(kind: TelemetryKind, initialSub: Int = 0) {
    val ctx = this
    val sheet = BottomSheetDialog(ctx, R.style.ThemeOverlay_Filtro_HelpSheet)
    val vehicle = repository.loadVehicleProfile()
    val preset = repository.loadModePresets(vehicle).firstOrNull {
        it.id == repository.loadActiveModePresetId(vehicle)
    } ?: repository.loadModePresets(vehicle).first()
    var cfg = repository.load()

    val cText = ContextCompat.getColor(ctx, R.color.fi_on_surface)
    val cMuted = ContextCompat.getColor(ctx, R.color.fi_on_surface_variant)
    val cPrimary = ContextCompat.getColor(ctx, R.color.fi_primary)
    val cPrimarySoft = ContextCompat.getColor(ctx, R.color.fi_secondary_container)
    val cTile = ContextCompat.getColor(ctx, R.color.fi_surface_container_high)
    val cOutline = ContextCompat.getColor(ctx, R.color.fi_outline_variant)
    val cOk = ContextCompat.getColor(ctx, R.color.st_ok)

    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), 0, dp(20), dp(24))
    }
    root.addView(BottomSheetDragHandleView(ctx))

    val badgeRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    badgeRow.addView(TextView(ctx).apply {
        text = "${vehicle.label} · ${preset.name}"
        textSize = 12.5f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cPrimary)
        setPadding(dp(11), dp(5), dp(11), dp(5))
        background = GradientDrawable().apply { cornerRadius = dp(99).toFloat(); setColor(cPrimarySoft) }
    })
    badgeRow.addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
    badgeRow.addView(TextView(ctx).apply {
        text = "Salvo automático"
        textSize = 12.5f
        typeface = UiPolish.Fonts.semiBold(ctx)
        setTextColor(cOk)
    })
    root.addView(badgeRow)

    var subTab = initialSub // usado em FARE_AND_RATING (0 = minFare, 1 = minRating)

    val titleView = TextView(ctx).apply {
        textSize = 20f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cText)
        setPadding(0, dp(12), 0, dp(3))
    }
    val descView = TextView(ctx).apply {
        textSize = 14f
        setTextColor(cMuted)
        setPadding(0, 0, 0, dp(12))
    }
    val enableSwitch = MaterialSwitch(ctx, null, com.google.android.material.R.attr.materialSwitchStyle).apply {
        textSize = 15f
        typeface = UiPolish.Fonts.semiBold(ctx)
        minHeight = dp(52)
    }
    val bigValue = TextView(ctx).apply {
        textSize = 34f
        typeface = UiPolish.Fonts.numberBold(ctx)
        fontFeatureSettings = "tnum"
        gravity = Gravity.CENTER
        setTextColor(cPrimary)
    }
    val slider = Slider(ctx).apply {
        stepSize = 0f
        trackActiveTintList = ColorStateList.valueOf(cPrimary)
        thumbTintList = ColorStateList.valueOf(cPrimary)
    }
    val chipsRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, dp(8), 0, 0)
    }
    val exampleBox = TextView(ctx).apply {
        textSize = 13.5f
        setTextColor(cMuted)
        setLineSpacing(dp(3).toFloat(), 1f)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
    }

    var updating = false
    fun curSpec(): RuleUiSpec {
        return when {
            kind == TelemetryKind.MIN_HOUR -> RuleUiSpec(
                title = "Ganho líquido mínimo por hora",
                desc = "Calculado após descontar ${String.format(PT_BR, "%.2f", cfg.fuelPricePerUnit)}/L (${fmtKm(cfg.kmPerUnit)} km/L).",
                switchLabel = "Filtrar por ganho por hora",
                enabled = cfg.filterByHourlyRateEnabled,
                value = cfg.minHourlyRate,
                min = 15.0, max = 95.0, step = 1.0,
                chips = if (vehicle == VehicleProfile.MOTO) listOf(25.0, 30.0, 36.0, 42.0) else listOf(40.0, 48.0, 55.0, 62.0),
                format = { "R$ ${it.roundToInt()}/h" },
                chipFormat = { "R$ ${it.roundToInt()}" },
                example = { v ->
                    val est = FuelCalculator.estimate(7.0, 15.0, v, cfg, requireFuelDisplayEnabled = false)
                    val fuel7km = est?.cost ?: 1.2
                    String.format(PT_BR, "Numa corrida de 20 min (7 km totais), ela precisa pagar pelo menos R$ %.2f para sobrar R$ %d/h livre.", (v / 3.0) + fuel7km, v.roundToInt())
                },
                applyVal = { c, v -> c.copy(minHourlyRate = v) },
                applyEn = { c, on -> c.copy(filterByHourlyRateEnabled = on) }
            )
            kind == TelemetryKind.MIN_KM -> RuleUiSpec(
                title = "Valor mínimo por km rodado",
                desc = "Considera a distância total: ida até o passageiro + viagem.",
                switchLabel = "Filtrar por R$/km",
                enabled = cfg.filterByPricePerKmEnabled,
                value = cfg.minPricePerKm,
                min = 0.80, max = 4.50, step = 0.05,
                chips = if (vehicle == VehicleProfile.MOTO) listOf(1.10, 1.30, 1.50, 1.80) else listOf(1.80, 2.10, 2.40, 2.70),
                format = { String.format(PT_BR, "R$ %.2f/km", it) },
                chipFormat = { String.format(PT_BR, "%.2f", it) },
                example = { v -> String.format(PT_BR, "Em 6 km totais (embarque + corrida), o valor mínimo aceito será R$ %.2f.", v * 6.0) },
                applyVal = { c, v -> c.copy(minPricePerKm = v) },
                applyEn = { c, on -> c.copy(filterByPricePerKmEnabled = on) }
            )
            kind == TelemetryKind.MAX_PICKUP -> RuleUiSpec(
                title = "Distância máxima de embarque",
                desc = "Evita rodar longe vazio para buscar o passageiro.",
                switchLabel = "Limitar distância até o embarque",
                enabled = cfg.filterByPickupDistEnabled,
                value = cfg.maxPickupDistanceKm,
                min = 0.5, max = 6.0, step = 0.1,
                chips = listOf(1.5, 2.0, 2.5, 3.0),
                format = { String.format(PT_BR, "%.1f km", it) },
                chipFormat = { String.format(PT_BR, "%.1f", it) },
                example = { v -> String.format(PT_BR, "Passageiros a mais de %.1f km de você serão recusados automaticamente.", v) },
                applyVal = { c, v -> c.copy(maxPickupDistanceKm = v) },
                applyEn = { c, on -> c.copy(filterByPickupDistEnabled = on) }
            )
            subTab == 0 -> RuleUiSpec(
                title = "Valor mínimo da corrida",
                desc = "Evita corridas curtas demais que não compensam parar.",
                switchLabel = "Exigir valor mínimo bruto",
                enabled = cfg.filterByMinPriceEnabled,
                value = cfg.minRidePrice,
                min = 5.0, max = 35.0, step = 0.5,
                chips = if (vehicle == VehicleProfile.MOTO) listOf(6.0, 7.0, 9.0, 12.0) else listOf(9.0, 11.0, 15.0, 20.0),
                format = { String.format(PT_BR, "R$ %.2f", it) },
                chipFormat = { "R$ ${it.roundToInt()}" },
                example = { v -> String.format(PT_BR, "Corridas abaixo de R$ %.2f serão recusadas mesmo sendo perto.", v) },
                applyVal = { c, v -> c.copy(minRidePrice = v) },
                applyEn = { c, on -> c.copy(filterByMinPriceEnabled = on) }
            )
            else -> RuleUiSpec(
                title = "Nota mínima do passageiro",
                desc = "Evita passageiros problemáticos com avaliações baixas.",
                switchLabel = "Filtrar por nota mínima",
                enabled = cfg.filterByRatingEnabled,
                value = cfg.minRating,
                min = 4.20, max = 4.98, step = 0.02,
                chips = listOf(4.70, 4.75, 4.85, 4.90),
                format = { String.format(PT_BR, "%.2f", it) },
                chipFormat = { String.format(PT_BR, "%.2f", it) },
                example = { v -> String.format(PT_BR, "Passageiros com nota menor que %.2f serão recusados.", v) },
                applyVal = { c, v -> c.copy(minRating = v) },
                applyEn = { c, on -> c.copy(filterByRatingEnabled = on) }
            )
        }
    }

    var segPriceBtn: TextView? = null
    var segRatingBtn: TextView? = null

    fun refreshSheetUi() {
        val spec = curSpec()
        updating = true
        titleView.text = spec.title
        descView.text = spec.desc
        enableSwitch.text = spec.switchLabel
        enableSwitch.isChecked = spec.enabled
        bigValue.text = spec.format(spec.value)
        slider.valueFrom = spec.min.toFloat()
        slider.valueTo = spec.max.toFloat()
        slider.value = spec.value.coerceIn(spec.min, spec.max).toFloat()
        exampleBox.text = spec.example(spec.value)

        if (kind == TelemetryKind.FARE_AND_RATING) {
            segPriceBtn?.apply {
                setTextColor(if (subTab == 0) cPrimary else cMuted)
                background = if (subTab == 0) GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(cPrimarySoft) } else null
            }
            segRatingBtn?.apply {
                setTextColor(if (subTab == 1) cPrimary else cMuted)
                background = if (subTab == 1) GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(cPrimarySoft) } else null
            }
        }

        chipsRow.removeAllViews()
        spec.chips.forEach { cv ->
            val sel = kotlin.math.abs(spec.value - cv) < (spec.step * 0.4)
            chipsRow.addView(TextView(ctx).apply {
                text = spec.chipFormat(cv)
                textSize = 13.5f
                typeface = UiPolish.Fonts.numberBold(ctx)
                setTextColor(if (sel) Color.WHITE else cMuted)
                setPadding(dp(13), dp(7), dp(13), dp(7))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(if (sel) cPrimary else ContextCompat.getColor(ctx, R.color.fi_surface_container_low))
                    if (!sel) setStroke(dp(1), cOutline)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(3); marginEnd = dp(3) }
                isClickable = true
                setOnClickListener {
                    UiPolish.tick(this)
                    cfg = spec.applyVal(cfg, cv)
                    saveAndSyncPreset(cfg)
                    refreshSheetUi()
                }
            })
        }
        updating = false
    }

    if (kind == TelemetryKind.FARE_AND_RATING) {
        val segWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(cTile)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        segPriceBtn = TextView(ctx).apply {
            text = "Valor mínimo"
            gravity = Gravity.CENTER
            textSize = 13.5f
            typeface = UiPolish.Fonts.bold(ctx)
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            setOnClickListener { subTab = 0; refreshSheetUi() }
        }
        segRatingBtn = TextView(ctx).apply {
            text = "Nota mínima"
            gravity = Gravity.CENTER
            textSize = 13.5f
            typeface = UiPolish.Fonts.bold(ctx)
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f)
            setOnClickListener { subTab = 1; refreshSheetUi() }
        }
        segWrap.addView(segPriceBtn)
        segWrap.addView(segRatingBtn)
        root.addView(segWrap)
    }

    root.addView(titleView)
    root.addView(descView)
    root.addView(enableSwitch)

    val box = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6); bottomMargin = dp(12) }
    }
    box.addView(bigValue)

    val controlsRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, 0)
    }
    fun stepBtn(label: String, dir: Int) = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 20f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cText)
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(ContextCompat.getColor(ctx, R.color.fi_surface_container_low))
            setStroke(dp(1), cOutline)
        }
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        isClickable = true
        setOnClickListener {
            UiPolish.tick(this)
            val s = curSpec()
            val stepped = ((s.value + dir * s.step) / s.step).roundToInt() * s.step
            val clamped = Math.round(stepped.coerceIn(s.min, s.max) * 100.0) / 100.0
            cfg = s.applyVal(cfg, clamped)
            saveAndSyncPreset(cfg)
            refreshSheetUi()
        }
    }
    controlsRow.addView(stepBtn("-", -1))
    slider.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(8)
        marginEnd = dp(8)
    }
    controlsRow.addView(slider)
    controlsRow.addView(stepBtn("+", 1))
    box.addView(controlsRow)
    box.addView(chipsRow)
    root.addView(box)
    root.addView(exampleBox)

    val doneBtn = MaterialButton(ctx).apply {
        text = "Concluir"
        minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(16) }
        setOnClickListener { sheet.dismiss() }
    }
    root.addView(doneBtn)

    enableSwitch.setOnCheckedChangeListener { _, checked ->
        if (updating) return@setOnCheckedChangeListener
        cfg = curSpec().applyEn(cfg, checked)
        saveAndSyncPreset(cfg)
        refreshSheetUi()
    }
    slider.addOnChangeListener { _, value, fromUser ->
        if (!fromUser || updating) return@addOnChangeListener
        val s = curSpec()
        val snapped = Math.round(((value.toDouble() / s.step).roundToInt() * s.step).coerceIn(s.min, s.max) * 100.0) / 100.0
        cfg = s.applyVal(cfg, snapped)
        bigValue.text = s.format(snapped)
        exampleBox.text = s.example(snapped)
        saveAndSyncPreset(cfg)
    }

    refreshSheetUi()
    sheet.setContentView(ScrollView(ctx).apply { addView(root) })
    sheet.show()
}

private data class RuleUiSpec(
    val title: String,
    val desc: String,
    val switchLabel: String,
    val enabled: Boolean,
    val value: Double,
    val min: Double,
    val max: Double,
    val step: Double,
    val chips: List<Double>,
    val format: (Double) -> String,
    val chipFormat: (Double) -> String,
    val example: (Double) -> String,
    val applyVal: (FilterConfig, Double) -> FilterConfig,
    val applyEn: (FilterConfig, Boolean) -> FilterConfig
)

internal fun MainActivity.showFullProposalSheet() {
    val vehicle = repository.loadVehicleProfile()
    val activeId = repository.loadActiveModePresetId(vehicle)
    showPresetEditorSheet(vehicle, activeId)
}

/**
 * Menu completo de edição e correção de um preset (acessível por Operar ou Guias em Ajustes).
 */
internal fun MainActivity.showPresetEditorSheet(targetVehicle: VehicleProfile, presetId: String) {
    if (V7_SHEETS) {
        v7PresetEditor(targetVehicle, presetId)
        return
    }
    val ctx = this
    val sheet = BottomSheetDialog(ctx, R.style.ThemeOverlay_Filtro_HelpSheet)
    val presets = repository.loadModePresets(targetVehicle).toMutableList()
    var preset = presets.firstOrNull { it.id == presetId } ?: presets.first()

    val currentActiveVehicle = repository.loadVehicleProfile()
    val isLiveActivePreset = {
        targetVehicle == repository.loadVehicleProfile() &&
            preset.id == repository.loadActiveModePresetId(targetVehicle)
    }
    var cfg = if (isLiveActivePreset()) repository.load() else preset.applyTo(repository.load())

    val cText = ContextCompat.getColor(ctx, R.color.fi_on_surface)
    val cMuted = ContextCompat.getColor(ctx, R.color.fi_on_surface_variant)
    val cPrimary = ContextCompat.getColor(ctx, R.color.fi_primary)
    val cPrimarySoft = ContextCompat.getColor(ctx, R.color.fi_secondary_container)
    val cTile = ContextCompat.getColor(ctx, R.color.fi_surface_container_high)
    val cOutline = ContextCompat.getColor(ctx, R.color.fi_outline_variant)
    val cBad = ContextCompat.getColor(ctx, R.color.st_bad)
    val cBadSoft = ContextCompat.getColor(ctx, R.color.st_bad_container)

    fun persistEdit(updatedCfg: FilterConfig, updatedPreset: ModePreset = preset.syncFrom(updatedCfg)) {
        cfg = updatedCfg
        preset = updatedPreset
        val updatedList = repository.loadModePresets(targetVehicle).map { if (it.id == preset.id) preset else it }
        repository.saveModePresets(targetVehicle, updatedList)
        if (isLiveActivePreset()) {
            saveAndSyncPreset(cfg)
        } else {
            refreshV4Cockpit()
        }
    }

    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), 0, dp(20), dp(24))
    }
    root.addView(BottomSheetDragHandleView(ctx))

    val header = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val titleTv = TextView(ctx).apply {
        text = "${preset.name} (${targetVehicle.label})"
        textSize = 20f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    header.addView(titleTv)
    header.addView(TextView(ctx).apply {
        text = "Duplicar"
        textSize = 13f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cPrimary)
        setPadding(dp(11), dp(7), dp(11), dp(7))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
        setOnClickListener {
            val copy = preset.copy(
                id = "custom_${System.currentTimeMillis()}",
                name = "${preset.name} 2",
                custom = true
            )
            presets.add(copy)
            repository.saveModePresets(targetVehicle, presets)
            if (targetVehicle == currentActiveVehicle) {
                applyModePreset(copy)
            } else {
                repository.saveActiveModePresetId(targetVehicle, copy.id)
                refreshV4Cockpit()
            }
            sheet.dismiss()
        }
    })
    header.addView(TextView(ctx).apply {
        text = "Renomear"
        textSize = 13f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cText)
        setPadding(dp(11), dp(7), dp(11), dp(7))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6) }
        setOnClickListener {
            promptRenameTextDialog("Renomear proposta", preset.name) { newName ->
                preset = preset.copy(name = newName)
                val updatedList = repository.loadModePresets(targetVehicle).map { if (it.id == preset.id) preset else it }
                repository.saveModePresets(targetVehicle, updatedList)
                titleTv.text = "${preset.name} (${targetVehicle.label})"
                refreshV4Cockpit()
            }
        }
    })
    if (preset.custom && presets.size > 1) {
        header.addView(TextView(ctx).apply {
            text = "Excluir"
            textSize = 13f
            typeface = UiPolish.Fonts.bold(ctx)
            setTextColor(cBad)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(cBadSoft) }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                val remaining = presets.filterNot { it.id == preset.id }
                repository.saveModePresets(targetVehicle, remaining)
                if (targetVehicle == repository.loadVehicleProfile()) {
                    applyModePreset(remaining.first())
                } else {
                    if (repository.loadActiveModePresetId(targetVehicle) == preset.id) {
                        repository.saveActiveModePresetId(targetVehicle, remaining.first().id)
                    }
                    refreshV4Cockpit()
                }
                sheet.dismiss()
            }
        })
    }
    root.addView(header)
    root.addView(TextView(ctx).apply {
        text = "Corrija valores, filtros e proteções desta proposta. Toque no número azul para ligar/desligar a regra."
        textSize = 13.5f
        setTextColor(cMuted)
        setPadding(0, dp(4), 0, dp(10))
    })

    if (!isLiveActivePreset()) {
        root.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            text = if (targetVehicle == currentActiveVehicle) {
                "Ativar esta proposta agora"
            } else {
                "Trocar para ${targetVehicle.label} e ativar"
            }
            minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
            setOnClickListener {
                if (targetVehicle != repository.loadVehicleProfile()) {
                    repository.saveActiveModePresetId(targetVehicle, preset.id)
                    switchVehicleProfile(targetVehicle)
                } else {
                    applyModePreset(preset)
                }
                sheet.dismiss()
            }
        })
    }

    fun sectionLabel(label: String) = TextView(ctx).apply {
        text = label
        textSize = 12f
        letterSpacing = 0.05f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cMuted)
        setPadding(dp(2), dp(6), 0, dp(6))
    }

    fun stepperCardRow(
        label: String,
        valueText: () -> String,
        onToggleOff: () -> Unit,
        onDelta: (Int) -> Unit
    ): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        row.addView(TextView(ctx).apply {
            text = label
            textSize = 14f
            typeface = UiPolish.Fonts.semiBold(ctx)
            setTextColor(cText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val valTv = TextView(ctx).apply {
            text = valueText()
            textSize = 14.5f
            typeface = UiPolish.Fonts.numberBold(ctx)
            fontFeatureSettings = "tnum"
            setTextColor(cPrimary)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            isClickable = true
        }
        valTv.setOnClickListener {
            UiPolish.tick(it)
            onToggleOff()
            valTv.text = valueText()
        }
        fun btn(txt: String, d: Int) = TextView(ctx).apply {
            text = txt
            gravity = Gravity.CENTER
            textSize = 17f
            typeface = UiPolish.Fonts.bold(ctx)
            setTextColor(cText)
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.fi_surface_container_low))
                setStroke(dp(1), cOutline)
            }
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            isClickable = true
            setOnClickListener {
                UiPolish.tick(this)
                onDelta(d)
                valTv.text = valueText()
            }
        }
        row.addView(btn("-", -1))
        row.addView(valTv)
        row.addView(btn("+", 1))
        return row
    }

    root.addView(sectionLabel("METAS PRINCIPAIS"))
    val boxMain = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
    }
    boxMain.addView(stepperCardRow(
        "Ganho líq. mín./h",
        { if (cfg.filterByHourlyRateEnabled) "R$ ${cfg.minHourlyRate.toInt()}/h" else "Desligado" },
        { persistEdit(cfg.copy(filterByHourlyRateEnabled = !cfg.filterByHourlyRateEnabled)) }
    ) { d ->
        persistEdit(cfg.copy(filterByHourlyRateEnabled = true, minHourlyRate = (cfg.minHourlyRate + d).coerceIn(15.0, 95.0)))
    })
    boxMain.addView(View(ctx).apply { setBackgroundColor(cOutline); layoutParams = LinearLayout.LayoutParams(-1, dp(1)) })
    boxMain.addView(stepperCardRow(
        "Valor mínimo por km",
        { if (cfg.filterByPricePerKmEnabled) "R$ ${String.format(PT_BR, "%.2f", cfg.minPricePerKm)}/km" else "Desligado" },
        { persistEdit(cfg.copy(filterByPricePerKmEnabled = !cfg.filterByPricePerKmEnabled)) }
    ) { d ->
        val next = ((cfg.minPricePerKm + d * 0.05) * 20).roundToInt() / 20.0
        persistEdit(cfg.copy(filterByPricePerKmEnabled = true, minPricePerKm = next.coerceIn(0.80, 4.50)))
    })
    boxMain.addView(View(ctx).apply { setBackgroundColor(cOutline); layoutParams = LinearLayout.LayoutParams(-1, dp(1)) })
    boxMain.addView(stepperCardRow(
        "Embarque máximo",
        { if (cfg.filterByPickupDistEnabled) "${String.format(PT_BR, "%.1f", cfg.maxPickupDistanceKm)} km" else "Sem limite" },
        { persistEdit(cfg.copy(filterByPickupDistEnabled = !cfg.filterByPickupDistEnabled)) }
    ) { d ->
        val next = ((cfg.maxPickupDistanceKm + d * 0.2) * 10).roundToInt() / 10.0
        persistEdit(cfg.copy(filterByPickupDistEnabled = true, maxPickupDistanceKm = next.coerceIn(0.4, 8.0)))
    })
    boxMain.addView(View(ctx).apply { setBackgroundColor(cOutline); layoutParams = LinearLayout.LayoutParams(-1, dp(1)) })
    boxMain.addView(stepperCardRow(
        "Valor mínimo corrida",
        { if (cfg.filterByMinPriceEnabled) "R$ ${cfg.minRidePrice.toInt()}" else "Sem mín." },
        { persistEdit(cfg.copy(filterByMinPriceEnabled = !cfg.filterByMinPriceEnabled)) }
    ) { d ->
        persistEdit(cfg.copy(filterByMinPriceEnabled = true, minRidePrice = (cfg.minRidePrice + d).coerceIn(5.0, 40.0)))
    })
    boxMain.addView(View(ctx).apply { setBackgroundColor(cOutline); layoutParams = LinearLayout.LayoutParams(-1, dp(1)) })
    boxMain.addView(stepperCardRow(
        "Nota mínima",
        { if (cfg.filterByRatingEnabled) String.format(PT_BR, "%.2f", cfg.minRating) else "Qualquer" },
        { persistEdit(cfg.copy(filterByRatingEnabled = !cfg.filterByRatingEnabled)) }
    ) { d ->
        val next = ((cfg.minRating + d * 0.05) * 20).roundToInt() / 20.0
        persistEdit(cfg.copy(filterByRatingEnabled = true, minRating = next.coerceIn(4.20, 4.98)))
    })
    root.addView(boxMain)

    root.addView(sectionLabel("METAS AVANÇADAS").apply { setPadding(dp(2), dp(14), 0, dp(6)) })
    val boxNumbers = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
    }
    boxNumbers.addView(stepperCardRow(
        "Meta própria Uber (R$/h)",
        { if (cfg.uberCustomHourlyEnabled) "R$ ${cfg.uberMinHourlyRate.toInt()}/h" else "Igual padrão" },
        { persistEdit(cfg.copy(uberCustomHourlyEnabled = !cfg.uberCustomHourlyEnabled)) }
    ) { d ->
        persistEdit(cfg.copy(uberCustomHourlyEnabled = true, uberMinHourlyRate = (cfg.uberMinHourlyRate + d).coerceIn(15.0, 120.0)))
    })
    boxNumbers.addView(View(ctx).apply { setBackgroundColor(cOutline); layoutParams = LinearLayout.LayoutParams(-1, dp(1)) })
    boxNumbers.addView(stepperCardRow(
        "Meta 99 Negocia (R$/h)",
        { if (cfg.negociaHourlyEnabled) "R$ ${cfg.negociaMinHourlyRate.toInt()}/h" else "Igual padrão" },
        { persistEdit(cfg.copy(negociaHourlyEnabled = !cfg.negociaHourlyEnabled)) }
    ) { d ->
        persistEdit(cfg.copy(negociaHourlyEnabled = true, negociaMinHourlyRate = (cfg.negociaMinHourlyRate + d).coerceIn(15.0, 120.0)))
    })
    boxNumbers.addView(View(ctx).apply { setBackgroundColor(cOutline); layoutParams = LinearLayout.LayoutParams(-1, dp(1)) })
    boxNumbers.addView(stepperCardRow(
        "Distância total máxima",
        { if (cfg.filterByTotalDistEnabled) "${cfg.maxTotalDistanceKm.toInt()} km" else "Sem limite" },
        { persistEdit(cfg.copy(filterByTotalDistEnabled = !cfg.filterByTotalDistEnabled)) }
    ) { d ->
        persistEdit(cfg.copy(filterByTotalDistEnabled = true, maxTotalDistanceKm = (cfg.maxTotalDistanceKm + d).coerceIn(4.0, 60.0)))
    })
    root.addView(boxNumbers)

    // Vincular zona automática
    val zonePresets = repository.loadZonePresets()
    val linkedName = zonePresets.firstOrNull { it.id == preset.linkedZonePresetId }?.name ?: "Sem vínculo (manual)"
    val linkBtn = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }
    val linkValTv = TextView(ctx).apply {
        text = linkedName
        textSize = 13.5f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cPrimary)
    }
    linkBtn.addView(TextView(ctx).apply {
        text = "Zona vinculada"
        textSize = 14f
        typeface = UiPolish.Fonts.semiBold(ctx)
        setTextColor(cText)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    linkBtn.addView(linkValTv)
    linkBtn.setOnClickListener {
        val options = (listOf("Sem vínculo (manual)") + zonePresets.map { it.name }).toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Vincular zona a ${preset.name}")
            .setItems(options) { _, which ->
                val newZid = if (which == 0) "" else zonePresets[which - 1].id
                preset = preset.copy(linkedZonePresetId = newZid)
                val updatedList = repository.loadModePresets(targetVehicle).map { if (it.id == preset.id) preset else it }
                repository.saveModePresets(targetVehicle, updatedList)
                linkValTv.text = options[which]
                refreshV4Cockpit()
            }
            .show()
    }
    root.addView(linkBtn)

    val boxSwitches = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }
    fun addSwitch(label: String, checked: Boolean, onFlip: (Boolean) -> Unit) {
        boxSwitches.addView(MaterialSwitch(ctx, null, com.google.android.material.R.attr.materialSwitchStyle).apply {
            text = label
            isChecked = checked
            textSize = 14.5f
            typeface = UiPolish.Fonts.medium(ctx)
            minHeight = dp(52)
            setOnCheckedChangeListener { _, v ->
                UiPolish.tick(this)
                onFlip(v)
            }
        })
    }
    addSwitch("Descontar combustível no cálculo R$/h", cfg.useNetHourlyRate) { v -> persistEdit(cfg.copy(useNetHourlyRate = v)) }
    addSwitch("Verificar trajeto real (rota)", cfg.trafficCheckEnabled) { v -> persistEdit(cfg.copy(trafficCheckEnabled = v)) }
    addSwitch("Verificar tempo com trânsito (R$/h)", cfg.trafficTimeCheckEnabled) { v -> persistEdit(cfg.copy(trafficTimeCheckEnabled = v)) }
    addSwitch("Recusar corridas com parada (Uber)", cfg.rejectUberMultiStopRides) { v -> persistEdit(cfg.copy(rejectUberMultiStopRides = v)) }
    addSwitch("Recusar passageiro sem nota", cfg.rejectNewPassenger) { v -> persistEdit(cfg.copy(rejectNewPassenger = v)) }
    root.addView(boxSwitches)

    if (isLiveActivePreset()) {
        root.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            val openNow = binding.layoutAdvancedFiltersDrawer.isVisible
            text = if (openNow) "Ocultar campos numéricos detalhados" else "Abrir campos numéricos detalhados no painel"
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
            setOnClickListener {
                binding.layoutAdvancedFiltersDrawer.visibility = if (openNow) View.GONE else View.VISIBLE
                binding.root.selectTab(R.id.tab_inicio)
                sheet.dismiss()
            }
        })
    }

    root.addView(MaterialButton(ctx).apply {
        text = "Concluir"
        minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        setOnClickListener { sheet.dismiss() }
    })

    sheet.setContentView(ScrollView(ctx).apply { addView(root) })
    sheet.show()
}

internal fun MainActivity.showCreatePresetSheet(targetVehicle: VehicleProfile = repository.loadVehicleProfile()) {
    if (V7_SHEETS) {
        v7NewPreset(targetVehicle)
        return
    }
    val ctx = this
    val sheet = BottomSheetDialog(ctx, R.style.ThemeOverlay_Filtro_HelpSheet)
    val vehicle = targetVehicle
    val presets = repository.loadModePresets(vehicle).toMutableList()
    val zones = repository.loadZonePresets()

    val cText = ContextCompat.getColor(ctx, R.color.fi_on_surface)
    val cMuted = ContextCompat.getColor(ctx, R.color.fi_on_surface_variant)
    val cPrimary = ContextCompat.getColor(ctx, R.color.fi_primary)
    val cPrimarySoft = ContextCompat.getColor(ctx, R.color.fi_secondary_container)
    val cTile = ContextCompat.getColor(ctx, R.color.fi_surface_container_high)
    val cOutline = ContextCompat.getColor(ctx, R.color.fi_outline_variant)

    var chosenIcon = "bolt"
    var chosenBaseIdx = 1.coerceAtMost(presets.lastIndex)
    var chosenZoneId = ""

    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), 0, dp(20), dp(24))
    }
    root.addView(BottomSheetDragHandleView(ctx))
    root.addView(TextView(ctx).apply {
        text = "Nova Proposta (${vehicle.label})"
        textSize = 20f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cText)
    })
    root.addView(TextView(ctx).apply {
        text = "Crie um perfil para alternar em 1 toque no painel principal."
        textSize = 14f
        setTextColor(cMuted)
        setPadding(0, dp(4), 0, dp(12))
    })

    val tilName = outlinedInputLayout(ctx, "Ex: Chuva / Sexta à Noite")
    val edtName = TextInputEditText(tilName.context).apply {
        setSingleLine(true)
        textSize = 15.5f
        typeface = UiPolish.Fonts.medium(ctx)
    }
    tilName.addView(edtName)
    root.addView(tilName)

    root.addView(TextView(ctx).apply {
        text = "Ícone"
        textSize = 13f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cMuted)
        setPadding(0, dp(14), 0, dp(6))
    })
    val iconKeys = listOf("bolt", "flame", "shield", "scale", "moon")
    val iconsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    fun renderIcons() {
        iconsRow.removeAllViews()
        iconKeys.forEach { k ->
            val sel = k == chosenIcon
            iconsRow.addView(ImageView(ctx).apply {
                setImageResource(presetIconRes(k))
                imageTintList = ColorStateList.valueOf(if (sel) cPrimary else cMuted)
                val p = dp(10)
                setPadding(p, p, p, p)
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (sel) cPrimarySoft else cTile)
                    setStroke(dp(1), if (sel) cPrimary else cOutline)
                }
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(8) }
                isClickable = true
                setOnClickListener { chosenIcon = k; renderIcons() }
            })
        }
    }
    renderIcons()
    root.addView(iconsRow)

    root.addView(TextView(ctx).apply {
        text = "Copiar regras iniciais de"
        textSize = 13f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cMuted)
        setPadding(0, dp(14), 0, dp(4))
    })
    val rgBase = RadioGroup(ctx)
    presets.forEachIndexed { idx, p ->
        rgBase.addView(RadioButton(ctx).apply {
            id = View.generateViewId()
            text = "${p.name} (R$ ${p.minHourlyRate.toInt()}/h · R$ ${String.format(PT_BR, "%.2f", p.minPricePerKm)}/km)"
            isChecked = idx == chosenBaseIdx
            textSize = 14.5f
            typeface = UiPolish.Fonts.medium(ctx)
            minHeight = dp(44)
            setOnClickListener { chosenBaseIdx = idx }
        })
    }
    root.addView(rgBase)

    val zoneChoiceTv = TextView(ctx).apply {
        text = "Zona vinculada: Manter zona atual"
        textSize = 14f
        typeface = UiPolish.Fonts.semiBold(ctx)
        setTextColor(cPrimary)
        setPadding(dp(14), dp(13), dp(14), dp(13))
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(cTile); setStroke(dp(1), cOutline) }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        setOnClickListener {
            val opts = (listOf("Manter zona atual") + zones.map { it.name }).toTypedArray()
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Vincular zona ao selecionar")
                .setItems(opts) { _, w ->
                    chosenZoneId = if (w == 0) "" else zones[w - 1].id
                    text = "Zona vinculada: ${opts[w]}"
                }
                .show()
        }
    }
    root.addView(zoneChoiceTv)

    root.addView(MaterialButton(ctx).apply {
        text = "Criar e ativar proposta"
        minHeight = dp(50)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
        setOnClickListener {
            val base = presets[chosenBaseIdx]
            val title = edtName.text?.toString()?.trim().orEmpty().ifEmpty { "Turno Extra" }
            val created = base.copy(
                id = "custom_${System.currentTimeMillis()}",
                name = title,
                iconKey = chosenIcon,
                custom = true,
                linkedZonePresetId = chosenZoneId,
                tagline = "Proposta personalizada"
            )
            presets.add(created)
            repository.saveModePresets(vehicle, presets)
            if (vehicle == repository.loadVehicleProfile()) {
                applyModePreset(created)
            } else {
                repository.saveActiveModePresetId(vehicle, created.id)
                refreshV4Cockpit()
                Toast.makeText(ctx, "Proposta \"${created.name}\" criada em ${vehicle.label}", Toast.LENGTH_SHORT).show()
            }
            sheet.dismiss()
        }
    })

    sheet.setContentView(ScrollView(ctx).apply { addView(root) })
    sheet.show()
}

internal fun MainActivity.showCreateZonePresetSheet() {
    if (V7_SHEETS) {
        v7NewZone()
        return
    }
    val ctx = this
    val cfg = repository.load()
    val til = outlinedInputLayout(ctx, "Ex: Zona Norte / Centro")
    val edt = TextInputEditText(til.context).apply {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
        textSize = 15.5f
        typeface = UiPolish.Fonts.medium(ctx)
    }
    til.addView(edt)
    val wrap = LinearLayout(ctx).apply {
        setPadding(dp(20), dp(8), dp(20), 0)
        addView(til, LinearLayout.LayoutParams(-1, -2))
    }
    MaterialAlertDialogBuilder(ctx)
        .setTitle("Salvar preset de região")
        .setMessage("Guarda seu mapa e regras de zona atuais com um nome para trocar com 1 toque.")
        .setView(wrap)
        .setPositiveButton("Salvar") { _, _ ->
            val name = edt.text?.toString()?.trim().orEmpty().ifEmpty { "Região ${repository.loadZonePresets().size + 1}" }
            val newZp = ZonePreset(
                id = "z_${System.currentTimeMillis()}",
                name = name,
                isHomePreset = false,
                zonesEnabled = cfg.zonesEnabled,
                requireBothPickupAndDropoff = cfg.requireBothPickupAndDropoff,
                allowInterZoneRides = cfg.allowInterZoneRides,
                acceptRidesIntoArea = cfg.acceptRidesIntoArea,
                mapZones = cfg.mapZones,
                manualAllowedStreets = cfg.manualAllowedStreets,
                blockedKeywords = cfg.blockedKeywords
            )
            val updatedList = repository.loadZonePresets() + newZp
            repository.saveZonePresets(updatedList)
            repository.setGoHomeActive(false)
            repository.saveActiveZonePresetId(newZp.id)
            refreshV4Cockpit()
            Toast.makeText(ctx, "Região \"$name\" salva", Toast.LENGTH_SHORT).show()
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

private fun MainActivity.outlinedInputLayout(ctx: android.content.Context, hintText: String): TextInputLayout {
    val r = dp(16).toFloat()
    val primary = ContextCompat.getColor(ctx, R.color.fi_primary)
    val line = ContextCompat.getColor(ctx, R.color.fi_outline_variant)
    return TextInputLayout(ctx, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
        hint = hintText
        setBoxCornerRadii(r, r, r, r)
        boxBackgroundColor = Color.TRANSPARENT
        boxStrokeWidth = dp(1)
        boxStrokeWidthFocused = dp(2)
        setBoxStrokeColorStateList(
            ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(primary, line)
            )
        )
    }
}

private fun MainActivity.promptRenameTextDialog(title: String, initial: String, onSave: (String) -> Unit) {
    val til = outlinedInputLayout(this, "Nome")
    val edt = TextInputEditText(til.context).apply {
        setSingleLine(true)
        setText(initial)
        textSize = 15.5f
        typeface = UiPolish.Fonts.medium(this@promptRenameTextDialog)
    }
    til.addView(edt)
    val wrap = LinearLayout(this).apply {
        setPadding(dp(20), dp(8), dp(20), 0)
        addView(til, LinearLayout.LayoutParams(-1, -2))
    }
    MaterialAlertDialogBuilder(this)
        .setTitle(title)
        .setView(wrap)
        .setPositiveButton("Salvar") { _, _ ->
            val v = edt.text?.toString()?.trim().orEmpty()
            if (v.isNotEmpty()) onSave(v)
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

/**
 * Menu de edição e correção de um preset de região (ativar, abrir mapa, regras, renomear, excluir).
 */
private fun MainActivity.showZonePresetEditorSheet(initialZp: ZonePreset) {
    if (V7_SHEETS) {
        v7ManageZone(initialZp.id)
        return
    }
    val ctx = this
    val sheet = BottomSheetDialog(ctx, R.style.ThemeOverlay_Filtro_HelpSheet)
    var zp = initialZp
    val isActiveZone = { !repository.isGoHomeActive() && repository.loadActiveZonePresetId() == zp.id }

    val cText = ContextCompat.getColor(ctx, R.color.fi_on_surface)
    val cMuted = ContextCompat.getColor(ctx, R.color.fi_on_surface_variant)
    val cPrimary = ContextCompat.getColor(ctx, R.color.fi_primary)
    val cTile = ContextCompat.getColor(ctx, R.color.fi_surface_container_high)
    val cOutline = ContextCompat.getColor(ctx, R.color.fi_outline_variant)
    val cBad = ContextCompat.getColor(ctx, R.color.st_bad)
    val cBadSoft = ContextCompat.getColor(ctx, R.color.st_bad_container)

    fun persistZone(updatedZp: ZonePreset) {
        zp = updatedZp
        val all = repository.loadZonePresets().map { if (it.id == zp.id) zp else it }
        repository.saveZonePresets(all)
        if (isActiveZone()) {
            val applied = zp.applyTo(repository.load())
            repository.save(applied)
            loadConfigIntoUi()
        } else {
            refreshV4Cockpit()
        }
    }

    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), 0, dp(20), dp(24))
    }
    root.addView(BottomSheetDragHandleView(ctx))

    val header = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val titleTv = TextView(ctx).apply {
        text = zp.name
        textSize = 20f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cText)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    header.addView(titleTv)
    header.addView(TextView(ctx).apply {
        text = "Renomear"
        textSize = 13f
        typeface = UiPolish.Fonts.bold(ctx)
        setTextColor(cPrimary)
        setPadding(dp(11), dp(7), dp(11), dp(7))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
        setOnClickListener {
            promptRenameTextDialog("Renomear região", zp.name) { newName ->
                persistZone(zp.copy(name = newName))
                titleTv.text = newName
            }
        }
    })
    val allZonesNow = repository.loadZonePresets()
    if (allZonesNow.size > 1) {
        header.addView(TextView(ctx).apply {
            text = "Excluir"
            textSize = 13f
            typeface = UiPolish.Fonts.bold(ctx)
            setTextColor(cBad)
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(cBadSoft) }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                val remaining = repository.loadZonePresets().filterNot { it.id == zp.id }
                if (remaining.isNotEmpty()) {
                    repository.saveZonePresets(remaining)
                    if (repository.loadActiveZonePresetId() == zp.id) {
                        applyZonePreset(remaining.first())
                    } else {
                        refreshV4Cockpit()
                    }
                }
                sheet.dismiss()
            }
        })
    }
    root.addView(header)

    val greenCount = zp.mapZones.count { it.mode == ZoneMode.ALLOWED }
    val redCount = zp.mapZones.count { it.mode == ZoneMode.BLOCKED }
    val summaryText = when {
        !zp.zonesEnabled -> "Zonas desligadas (cidade livre) · ${zp.manualAllowedStreets.size} rua(s)"
        zp.mapZones.isEmpty() -> "Nenhuma área desenhada no mapa ainda · ${zp.manualAllowedStreets.size} rua(s)"
        else -> "$greenCount área(s) verde(s) · $redCount proibida(s) · ${zp.manualAllowedStreets.size} rua(s)"
    }
    root.addView(TextView(ctx).apply {
        text = summaryText
        textSize = 13.5f
        setTextColor(cMuted)
        setPadding(0, dp(4), 0, dp(12))
    })

    if (!isActiveZone()) {
        root.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            text = "Ativar esta região agora"
            minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            setOnClickListener {
                applyZonePreset(zp)
                sheet.dismiss()
            }
        })
    }

    val boxSwitches = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(6), dp(14), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(cTile)
            setStroke(dp(1), cOutline)
        }
    }
    fun addZoneSwitch(label: String, checked: Boolean, onFlip: (Boolean) -> Unit) {
        boxSwitches.addView(MaterialSwitch(ctx, null, com.google.android.material.R.attr.materialSwitchStyle).apply {
            text = label
            isChecked = checked
            textSize = 14.5f
            typeface = UiPolish.Fonts.medium(ctx)
            minHeight = dp(52)
            setOnCheckedChangeListener { _, v ->
                UiPolish.tick(this)
                onFlip(v)
            }
        })
    }
    addZoneSwitch("Filtrar corridas por áreas do mapa", zp.zonesEnabled) { v ->
        persistZone(zp.copy(zonesEnabled = v))
    }
    addZoneSwitch("Exigir embarque e destino dentro da área", zp.requireBothPickupAndDropoff) { v ->
        persistZone(zp.copy(requireBothPickupAndDropoff = v))
    }
    addZoneSwitch("Aceitar corridas entrando na área", zp.acceptRidesIntoArea) { v ->
        persistZone(zp.copy(acceptRidesIntoArea = v))
    }
    addZoneSwitch("Permitir viagem entre zonas verdes", zp.allowInterZoneRides) { v ->
        persistZone(zp.copy(allowInterZoneRides = v))
    }
    root.addView(boxSwitches)

    root.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = "Abrir mapa para desenhar / editar áreas"
        minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        setOnClickListener {
            if (!isActiveZone()) applyZonePreset(zp)
            sheet.dismiss()
            binding.btnOpenMap.performClick()
        }
    })

    root.addView(MaterialButton(ctx).apply {
        text = "Concluir"
        minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        setOnClickListener { sheet.dismiss() }
    })

    sheet.setContentView(ScrollView(ctx).apply { addView(root) })
    sheet.show()
}

private fun presetIconRes(iconKey: String): Int = when (iconKey) {
    "flame" -> R.drawable.ic_flame
    "shield" -> R.drawable.ic_shield
    "scale" -> R.drawable.ic_tune
    "moon" -> R.drawable.ic_moon
    else -> R.drawable.ic_bolt
}

private fun fmtKm(v: Double): String =
    if (v % 1.0 == 0.0) v.toInt().toString() else String.format(PT_BR, "%.1f", v)
