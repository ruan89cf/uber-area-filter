package com.ligeirinho.filtrocorridas.ui

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Toast
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.setup.SetupChecks

// Parte do MainActivity (funcoes de extensao: mesmo comportamento, so em outro arquivo).

/** Troca o estado pelo cartao principal (mesmo efeito do botao flutuante e do bloco rapido). */
internal fun MainActivity.setHeroMode(target: com.ligeirinho.filtrocorridas.model.RunState) {
    binding.heroCard.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
    val cfg = repository.load()
    when (target) {
        com.ligeirinho.filtrocorridas.model.RunState.OFF -> {
            // o ouvinte da chave salva, desliga a leitura de tela e avisa
            if (binding.switchEnabled.isChecked) binding.switchEnabled.isChecked = false
        }
        com.ligeirinho.filtrocorridas.model.RunState.ON -> {
            if (!binding.switchEnabled.isChecked) {
                binding.switchEnabled.isChecked = true // liga e religa a leitura de tela se precisar
            } else if (cfg.actionsPaused) {
                repository.setRunStateQuick(com.ligeirinho.filtrocorridas.model.RunState.ON)
                Toast.makeText(this, R.string.painel_pausa_encerrada_o_filtro_volta, Toast.LENGTH_SHORT).show()
            }
        }
        com.ligeirinho.filtrocorridas.model.RunState.PAUSED -> {
            if (!binding.switchEnabled.isChecked) binding.switchEnabled.isChecked = true
            if (!repository.load().actionsPaused) {
                repository.setRunStateQuick(com.ligeirinho.filtrocorridas.model.RunState.PAUSED)
                Toast.makeText(this, R.string.painel_pausa_o_app_so_le, Toast.LENGTH_SHORT).show()
            }
        }
    }
    refreshHero()
}

/** Ondas saindo do botao redondo enquanto o filtro esta ligado (mostra que esta trabalhando). */
internal fun MainActivity.heroPulse(on: Boolean) {
    heroPulseAnims.forEach { it.cancel() }
    heroPulseAnims.clear()
    val rings = listOf(binding.heroPulse1, binding.heroPulse2)
    rings.forEach { it.alpha = 0f; it.scaleX = 1f; it.scaleY = 1f }
    if (!on) return
    // anel na cor forte do estado (no fundo claro, o branco sumia)
    val ringColor = UiPolish.heroColors(this, UiPolish.HeroState.ON).strong
    rings.forEach { ring ->
        ring.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ringColor)
        }
    }
    rings.forEachIndexed { i, ring ->
        heroPulseAnims += android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200L
            startDelay = i * 1100L
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                ring.scaleX = 1f + 0.45f * f
                ring.scaleY = 1f + 0.45f * f
                ring.alpha = 0.30f * (1f - f)
            }
            start()
        }
    }
}

/** Barra de energia V4 + selo de pendência no topo: estilo carbono/claro com foco em 1 toque. */
internal fun MainActivity.refreshHero() {
    val cfg = repository.load()
    val snap = lastSnapshot
    val state = when {
        !cfg.isEnabled -> UiPolish.HeroState.OFF
        cfg.actionsPaused -> UiPolish.HeroState.PAUSED
        snap != null && snap.a11y != SetupChecks.A11y.RUNNING -> UiPolish.HeroState.ATTENTION
        else -> UiPolish.HeroState.ON
    }
    val appsLabel = listOfNotNull(
        if (cfg.nineNineModuleEnabled) "99" else null,
        if (cfg.uberModuleEnabled) "Uber" else null
    ).joinToString(" e ").ifEmpty { "Nenhum app selecionado" }

    val (title, sub, iconRes) = when (state) {
        UiPolish.HeroState.ON -> Triple("Filtro ativo", "Monitorando $appsLabel", R.drawable.ic_bolt)
        UiPolish.HeroState.PAUSED -> Triple("Em pausa rápida", "Lendo corridas sem aceitar ou recusar", R.drawable.ic_pause_circle)
        UiPolish.HeroState.ATTENTION -> Triple("Falta configurar", getString(R.string.hero_attention_sub), R.drawable.ic_warning)
        UiPolish.HeroState.OFF -> Triple(getString(R.string.hero_off_title), getString(R.string.hero_off_sub), R.drawable.ic_power)
    }

    val colors = UiPolish.heroColors(this, state)
    val cOutline = androidx.core.content.ContextCompat.getColor(this, R.color.fi_outline_variant)
    val cHigh = androidx.core.content.ContextCompat.getColor(this, R.color.fi_surface_container_high)
    val cText = androidx.core.content.ContextCompat.getColor(this, R.color.fi_on_surface)
    val cMuted = androidx.core.content.ContextCompat.getColor(this, R.color.fi_on_surface_variant)
    val cOk = androidx.core.content.ContextCompat.getColor(this, R.color.st_ok)
    val cWarn = androidx.core.content.ContextCompat.getColor(this, R.color.st_warn)
    val cWarnSoft = androidx.core.content.ContextCompat.getColor(this, R.color.st_warn_container)

    binding.txtHeroTitle.text = title
    binding.txtHeroSubtitle.text = sub
    binding.txtHeroTitle.setTextColor(colors.fg)
    binding.txtHeroSubtitle.setTextColor(androidx.core.graphics.ColorUtils.setAlphaComponent(colors.fg, 195))
    binding.imgHeroState.setImageResource(iconRes)
    binding.imgHeroState.imageTintList = ColorStateList.valueOf(colors.strong)
    binding.imgHeroState.backgroundTintList = ColorStateList.valueOf(
        androidx.core.graphics.ColorUtils.setAlphaComponent(colors.strong, 34)
    )
    binding.btnResume.visibility = View.GONE

    val borderCol = if (state == UiPolish.HeroState.PAUSED || state == UiPolish.HeroState.ATTENTION) {
        androidx.core.graphics.ColorUtils.setAlphaComponent(colors.strong, 140)
    } else {
        cOutline
    }
    binding.heroContent.background = null
    binding.heroCard.setCardBackgroundColor(colors.bg)
    binding.heroCard.strokeColor = borderCol
    binding.heroCard.strokeWidth = dp(1)

    // Botão rápido de Pausa
    val isPaused = state == UiPolish.HeroState.PAUSED
    binding.btnHeroPauseQuick.apply {
        setIconResource(if (isPaused) R.drawable.ic_play_circle else R.drawable.ic_pause_circle)
        backgroundTintList = ColorStateList.valueOf(if (isPaused) cWarnSoft else cHigh)
        iconTint = ColorStateList.valueOf(if (isPaused) cWarn else cMuted)
        strokeColor = ColorStateList.valueOf(if (isPaused) cWarn else cOutline)
    }

    // Botão rápido Ligar / Ligado
    val isActiveRun = cfg.isEnabled && !cfg.actionsPaused
    binding.btnHeroPowerQuick.apply {
        text = if (isActiveRun) getString(R.string.v4_ligado) else getString(R.string.v4_ligar)
        backgroundTintList = ColorStateList.valueOf(if (isActiveRun) cOk else cHigh)
        val fg = if (isActiveRun) android.graphics.Color.WHITE else cText
        setTextColor(fg)
        iconTint = ColorStateList.valueOf(fg)
    }

    heroPulse(state == UiPolish.HeroState.ON)
    if (state == UiPolish.HeroState.ATTENTION && binding.bottomNav.selectedItemId != R.id.tab_inicio) {
        UiPolish.paintStatusChip(binding.txtTopStatus, state)
        binding.txtTopStatus.visibility = View.VISIBLE
    } else {
        binding.txtTopStatus.visibility = View.GONE
    }

    val openWizard: ((View) -> Unit)? = if (state == UiPolish.HeroState.ATTENTION) {
        { SetupWizardActivity.open(this) }
    } else null
    binding.heroContent.setOnClickListener(openWizard)
    binding.heroContent.isClickable = openWizard != null
    binding.txtTopStatus.setOnClickListener(openWizard)
    binding.txtTopStatus.isClickable = openWizard != null
    binding.txtTopStatus.visibility = View.GONE
    scheduleV7Render()
}

/** Verificação do app: barra de progresso, resumo e uma linha por item, com "Resolver" no que falta. */
internal fun MainActivity.renderHealth(snap: SetupChecks.Snapshot) {
    val cfg = repository.load()
    val hasArea = cfg.mapZones.isNotEmpty() || cfg.polygonPoints.size >= 3 || cfg.allowedKeywords.isNotEmpty()
    val checks = SetupChecks.healthChecks(snap, hasArea, zonesOff = !cfg.zonesEnabled)
    val counted = checks.filter { it.level != SetupChecks.Level.OFF }
    val ok = counted.count { it.level == SetupChecks.Level.OK }
    val bad = checks.count { it.level == SetupChecks.Level.BAD }
    val warn = checks.count { it.level == SetupChecks.Level.WARN }
    val worst = when {
        bad > 0 -> SetupChecks.Level.BAD
        warn > 0 -> SetupChecks.Level.WARN
        else -> SetupChecks.Level.OK
    }
    val st = UiPolish.levelStyle(worst)

    binding.txtHealthSummary.text = when {
        bad == 0 && warn == 0 -> getString(R.string.health_all_ok)
        bad > 0 -> "Falta${if (bad > 1) "m" else ""} $bad ${if (bad > 1) "itens importantes" else "item importante"}" +
            if (warn > 0) " e $warn recomendado${if (warn > 1) "s" else ""}." else "."
        else -> "Já funciona. ${if (warn > 1) "Faltam $warn ajustes recomendados" else "Falta 1 ajuste recomendado"}."
    }
    binding.txtHealthSummary.setTextColor(UiPolish.color(this, if (worst == SetupChecks.Level.OK) R.color.st_ok else st.fg))
    binding.imgHealthTile.setImageResource(if (worst == SetupChecks.Level.OK) R.drawable.ic_check_circle else st.icon)
    binding.imgHealthTile.imageTintList = ColorStateList.valueOf(UiPolish.color(this, st.fg))
    binding.healthProgress.setIndicatorColor(UiPolish.color(this, st.fg))
    binding.healthProgress.trackColor = UiPolish.color(this, st.bg)
    val pct = if (counted.isEmpty()) 100 else ok * 100 / counted.size
    binding.healthProgress.setProgressCompat(pct, healthRenderedOnce)

    val list = binding.healthList
    list.removeAllViews()
    // Primeiro o que falta (vermelho, amarelo), depois o que está pronto
    val ordered = checks.sortedBy {
        when (it.level) {
            SetupChecks.Level.BAD -> 0
            SetupChecks.Level.WARN -> 1
            SetupChecks.Level.OFF -> 2
            SetupChecks.Level.OK -> 3
        }
    }
    // Pedido do dono (21/11/2026): o que já foi feito sai da lista; com tudo feito o card some inteiro.
    // Sem subtexto no título; o botão de baixo só aparece como "Configuração pendente".
    val pending = ordered.filter { it.level == SetupChecks.Level.BAD || it.level == SetupChecks.Level.WARN }
    val rows = pending.mapIndexed { i, c -> UiPolish.healthRow(this, c, i > 0) { fix -> runFix(fix) } }
    rows.forEach { list.addView(it) }
    binding.txtHealthSummary.visibility = View.GONE
    binding.healthProgress.visibility = View.GONE
    (binding.btnAccessibilitySettings.parent as? View)?.visibility = View.GONE
    binding.btnSetupWizard.visibility = if (pending.isEmpty()) View.GONE else View.VISIBLE
    // A secao inteira (titulo + cartao) some quando nao falta nada
    // V7: a lista nova fica na aba Operar (V7Operar); a secao antiga nunca aparece
    binding.healthSection.tag = "legacy"
    binding.healthSection.visibility = View.GONE
    scheduleV7Render()
    if (!healthRenderedOnce) UiPolish.animateEntrance(rows)
    healthRenderedOnce = true
}

/** O que cada botão "Resolver" da verificação faz. */
internal fun MainActivity.runFix(fix: SetupChecks.Fix) {
    val guide = SetupChecks.brandGuide()
    when (fix) {
        SetupChecks.Fix.TURN_ON -> binding.switchEnabled.isChecked = true
        SetupChecks.Fix.ACCESSIBILITY -> Disclosures.accessibility(this) {
            if (!SetupChecks.enableOwnAccessibilityService(this)) {
                SetupChecks.open(this, SetupChecks.accessibilityIntents(this), guide.accessibilityPath)
            } else {
                Toast.makeText(this, R.string.painel_leitura_das_corridas_ligada, Toast.LENGTH_SHORT).show()
                binding.root.postDelayed({ updatePermissionStatus() }, 1500L)
            }
        }
        SetupChecks.Fix.RESTRICTED -> SetupChecks.open(this, SetupChecks.appDetailsIntents(this), guide.restrictedPath)
        SetupChecks.Fix.UBER_TAP -> binding.btnStandaloneAdb.performClick()
        SetupChecks.Fix.BATTERY -> SetupChecks.open(this, SetupChecks.batteryIntents(this), guide.batteryExtra)
        SetupChecks.Fix.NOTIFICATIONS -> requestOptionalNotifications()
        SetupChecks.Fix.OVERLAY -> SetupChecks.open(this, SetupChecks.overlayIntents(this), "Ative “Sobrepor a outros apps” para o Ligeirinho.")
        SetupChecks.Fix.LOCATION -> requestDriverLocationPermission()
        SetupChecks.Fix.MAP -> binding.btnOpenMap.performClick()
    }
}
