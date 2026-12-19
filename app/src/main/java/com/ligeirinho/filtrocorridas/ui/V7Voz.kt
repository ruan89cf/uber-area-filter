package com.ligeirinho.filtrocorridas.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.voice.OfflineVoiceListener
import com.ligeirinho.filtrocorridas.voice.VoiceCommandParser
import com.ligeirinho.filtrocorridas.voice.VoiceModelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Sub-pagina dedicada em Ajustes -> Comando por voz (Pro):
// 100% opcional (desligado por padrao), tutorial completo aqui dentro (sem poluir a tela principal),
// download unico do pacote offline PT-BR (~31 MB) e teste de microfone ao vivo.

internal fun MainActivity.voiceSubParts(v: V7, cfg: FilterConfig): List<View?> {
    val isPro = AccountGate.isPro(this)
    val st = AccountGate.state(this)
    val isTrial = !isPro && st?.status == "trial"
    val canUseVoice = AccountGate.canUseVoice(this)
    val modelReady = VoiceModelManager.isInstalled(this)
    val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val proPrice = moneyBr(st?.priceProMonthly ?: 29.9)

    // 1) Banner de plano (bloqueado fora do Pro/Teste, ou aviso informativo durante o teste gratis de 7 dias)
    val proBanner: View? = when {
        !canUseVoice -> v.card().apply {
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
            val top = v.hbox().apply {
                addView(v.leadIcon(R.drawable.v7_ic_crown, v.cWarnSoft, v.cWarn, 42f, 13f, 22f))
                val tx = v.vbox()
                tx.addView(v.tv("Exclusivo do plano Profissional", 15.5f, 800, v.cText, line = 1.25f))
                tx.addView(
                    v.tv("Disponível a partir de $proPrice/mês (Profissional ou Trimestral). Ative para aceitar e recusar corridas por voz sem tirar a mão do volante ou guidão.", 12.5f, 400, v.cMuted, line = 1.4f),
                    v.lp(top = v.dp(3))
                )
                addView(tx, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(12)))
            }
            addView(top)
            addView(
                v.button("Conhecer plano Profissional", V7.Btn.PRIMARY, iconRes = R.drawable.v7_ic_crown) {
                    AccountActivity.open(this@voiceSubParts, locked = false)
                },
                v.lp(top = v.dp(14))
            )
        }
        isTrial -> v.card().apply {
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
            val top = v.hbox().apply {
                addView(v.leadIcon(R.drawable.v7_ic_mic, v.cOkSoft, v.cOk, 42f, 13f, 22f))
                val tx = v.vbox()
                tx.addView(v.tv("Liberado no seu teste grátis", 15.5f, 800, v.cText, line = 1.25f))
                tx.addView(
                    v.tv("Experimente aceitar e recusar corridas por voz durante o teste. Depois dos 7 dias, continua disponível no plano Profissional ($proPrice/mês).", 12.5f, 400, v.cMuted, line = 1.4f),
                    v.lp(top = v.dp(3))
                )
                addView(tx, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(12)))
            }
            addView(top)
            addView(
                v.button("Ver planos", V7.Btn.TONAL, iconRes = R.drawable.v7_ic_crown) {
                    AccountActivity.open(this@voiceSubParts, locked = false)
                },
                v.lp(top = v.dp(12))
            )
        }
        else -> null
    }

    // Helper para linha com switch direto em FilterConfig (sem sujar activity_main.xml)
    fun voiceSwitchRow(
        title: String,
        sub: String,
        checked: Boolean,
        enabled: Boolean,
        lead: View? = null,
        onToggle: (Boolean) -> Unit
    ): View {
        val sw = V7Switch(this).apply {
            setChecked(checked, animate = false)
            isEnabled = enabled
            contentDescription = title
            this.onToggle = { next ->
                if (!enabled) {
                    setChecked(checked, animate = false)
                } else {
                    onToggle(next)
                }
            }
        }
        return v.row(
            title = title,
            sub = sub,
            trailing = sw,
            lead = lead,
            titleColor = if (enabled) v.cText else v.cMuted
        ) {
            if (enabled) onToggle(!checked)
            else if (!canUseVoice) AccountActivity.open(this@voiceSubParts, locked = false)
        }
    }

    // 2) Controles opcionais (desligado por padrao!)
    val mainSub = when {
        !canUseVoice -> "Disponível no plano Profissional ($proPrice/mês)."
        cfg.voiceCommandsEnabled && !modelReady -> "Falta baixar o pacote de voz offline abaixo."
        cfg.voiceCommandsEnabled && !micOk -> "Falta liberar a permissão de microfone."
        cfg.voiceCommandsEnabled -> "Ativo · abre o microfone só quando uma oferta espera sua decisão."
        else -> "Desligado (opcional). Você decide quando ativar."
    }
    val controlsCard = v.cardOf(
        voiceSwitchRow(
            title = "Ativar comando por voz",
            sub = mainSub,
            checked = canUseVoice && cfg.voiceCommandsEnabled,
            enabled = canUseVoice,
            lead = v.leadIcon(
                R.drawable.v7_ic_mic,
                if (canUseVoice && cfg.voiceCommandsEnabled) v.cOkSoft else v.cElev,
                if (canUseVoice && cfg.voiceCommandsEnabled) v.cOk else v.cMuted
            )
        ) { wantOn ->
            onVoiceMasterToggled(wantOn)
        },
        voiceSwitchRow(
            title = "Pausar com passageiro a bordo",
            sub = "Recomendado: evita que conversas no carro acionem comandos durante uma corrida em andamento.",
            checked = cfg.voicePauseInRide,
            enabled = canUseVoice
        ) { next ->
            updateVoiceConfig { it.copy(voicePauseInRide = next) }
        },
        voiceSwitchRow(
            title = "Falar resumo curto antes de ouvir",
            sub = "Opcional: lê valor, R$/km e bairro em ~1,5 s antes de abrir o microfone (ótimo com fone Bluetooth).",
            checked = cfg.voiceSpeakSummaryEnabled,
            enabled = canUseVoice
        ) { next ->
            updateVoiceConfig { it.copy(voiceSpeakSummaryEnabled = next) }
        }
    )

    // 3) Pacote offline PT-BR (~31 MB, download unico do nosso S3) + permissao de microfone
    val modelSub = when {
        v7.voiceDownloading -> v7.voiceDownloadMsg ?: "Baixando pacote offline… ${v7.voiceDownloadPct}%"
        modelReady -> String.format("Instalado (%.0f MB) · 100%% offline, sem internet e sem bip.", VoiceModelManager.installedSizeMb(this))
        else -> "Download único (~31 MB) · fica salvo no celular para reconhecer Aceitar e Recusar offline."
    }
    val modelTrailing: View = when {
        v7.voiceDownloading -> v.badge("${v7.voiceDownloadPct}%", V7.Tone.WARN)
        modelReady -> v.badge("Pronto", V7.Tone.OK, R.drawable.v7_ic_check, 14f)
        canUseVoice -> v.button("Baixar", V7.Btn.TONAL, small = true) { startVoiceModelDownload() }
        else -> v.badge("PRO", V7.Tone.WARN, R.drawable.v7_ic_lock, 13f)
    }
    val micTrailing: View = if (micOk) {
        v.badge("Liberado", V7.Tone.OK, R.drawable.v7_ic_check, 14f)
    } else {
        v.button("Liberar", V7.Btn.TONAL, small = true) { promptAndRequestMicPermission(autoEnableAfter = false) }
    }
    val setupCard = v.card().apply {
        with(v) {
            rows(
                v.row(
                    "Pacote de voz PT-BR (offline)",
                    modelSub,
                    modelTrailing,
                    lead = v.leadIcon(
                        R.drawable.v7_ic_download,
                        if (modelReady) v.cOkSoft else v.cElev,
                        if (modelReady) v.cOk else v.cMuted
                    )
                ),
                v.row(
                    "Permissão de microfone",
                    "Só usada nos poucos segundos em que um card de corrida aguarda sua decisão.",
                    micTrailing,
                    lead = v.leadIcon(
                        R.drawable.v7_ic_shield,
                        if (micOk) v.cOkSoft else v.cWarnSoft,
                        if (micOk) v.cOk else v.cWarn
                    )
                )
            )
        }
        if (modelReady && !v7.voiceDownloading) {
            addView(v.divider())
            val rmBox = v.hbox().apply {
                setPadding(v.dp(16), v.dp(10), v.dp(16), v.dp(12))
                gravity = Gravity.END
                addView(v.button("Remover pacote (liberar espaço)", V7.Btn.GHOST, small = true) {
                    stopVoiceTestIfRunning()
                    VoiceModelManager.deleteModel(this@voiceSubParts)
                    updateVoiceConfig { it.copy(voiceCommandsEnabled = false) }
                    v7Toast("Pacote de voz removido.")
                })
            }
            addView(rmBox)
        }
    }

    // 4) Teste ao vivo direto em Ajustes (sem precisar estar numa corrida!)
    val canTest = canUseVoice && modelReady && !v7.voiceDownloading
    val testCard = v.card().apply {
        setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
        addView(v.tv("Testar microfone agora", 15f, 800, v.cText, line = 1.25f))
        addView(
            v.tv("Teste aqui antes de ir para a rua (com o celular no suporte ou no fone Bluetooth do capacete).", 12.5f, 400, v.cMuted, line = 1.4f),
            v.lp(top = v.dp(3))
        )
        v7.voiceTestStatus?.let { msg ->
            val (bg, fg) = v.toneColors(v7.voiceTestTone)
            addView(
                v.tv(msg, 13f, 700, fg, line = 1.35f).apply {
                    setPadding(v.dp(12), v.dp(10), v.dp(12), v.dp(10))
                    background = v.shape(bg, 12f)
                },
                v.lp(top = v.dp(12))
            )
        }
        val btnLabel = if (v7.voiceTestListening) "Parar teste" else "Testar comando (8 s)"
        val btnStyle = if (v7.voiceTestListening) V7.Btn.DANGER_FILL else if (canTest) V7.Btn.PRIMARY else V7.Btn.TONAL
        addView(
            v.button(btnLabel, btnStyle, iconRes = if (v7.voiceTestListening) R.drawable.v7_ic_stop else R.drawable.v7_ic_mic) {
                if (v7.voiceTestListening) {
                    stopVoiceTestIfRunning()
                } else if (!canUseVoice) {
                    AccountActivity.open(this@voiceSubParts, locked = false)
                } else if (!modelReady) {
                    startVoiceModelDownload()
                } else if (!micOk) {
                    promptAndRequestMicPermission(autoEnableAfter = false)
                } else {
                    startVoiceLiveTest()
                }
            },
            v.lp(top = v.dp(12))
        )
    }

    // 5) Mini-tutorial completo aqui dentro de Ajustes (nunca na tela principal)
    val tutorialCard = v.cardOf(
        v.row(
            "1. Quando o microfone liga",
            "Fica desligado 99% do turno. Só abre na janela de ~8 s quando toca uma corrida em “VOCÊ DECIDE” (Cidade Livre, Entre Zonas ou Local Incerto) e fecha assim que você fala ou a oferta some.",
            lead = v.leadIcon(R.drawable.v7_ic_clock, v.cElev, v.cMuted)
        ),
        v.row(
            "2. O que falar",
            "Diga “Aceitar” (ou “Pegar”) para tocar em Aceitar, ou “Recusar” (ou “Passar”) para dispensar. Palavras soltas como “sim” e “não” são ignoradas de propósito.",
            lead = v.leadIcon(R.drawable.v7_ic_mic, v.cOkSoft, v.cOk)
        ),
        v.row(
            "3. Dica para moto e carro",
            "Funciona 100% offline e sem “bip”. No carro funciona bem no suporte; na moto, o vento atrapalha o microfone do celular — use fone ou intercomunicador Bluetooth.",
            lead = v.leadIcon(R.drawable.v7_ic_moto, v.cInterSoft, v.cInter)
        ),
        v.row(
            "4. Privacidade total",
            "Todo reconhecimento acontece dentro do próprio celular. Nenhum áudio é gravado nem enviado para servidores.",
            lead = v.leadIcon(R.drawable.v7_ic_shield, v.cOkSoft, v.cOk)
        )
    )

    return listOf(
        proBanner,
        v.section("Configuração opcional", null, controlsCard),
        v.section("Motor offline PT-BR", null, setupCard),
        v.section("Teste rápido", null, testCard),
        v.section("Como usar (tutorial)", null, tutorialCard)
    )
}

internal fun MainActivity.updateVoiceConfig(transform: (FilterConfig) -> FilterConfig) {
    val cur = repository.load()
    val updated = transform(cur)
    repository.save(updated)
    scheduleV7Render()
}

internal fun MainActivity.onVoiceMasterToggled(wantOn: Boolean) {
    if (!wantOn) {
        stopVoiceTestIfRunning()
        updateVoiceConfig { it.copy(voiceCommandsEnabled = false) }
        return
    }
    if (!AccountGate.canUseVoice(this)) {
        AccountActivity.open(this, locked = false)
        return
    }
    val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    if (!micOk) {
        promptAndRequestMicPermission(autoEnableAfter = true)
        return
    }
    if (!VoiceModelManager.isInstalled(this)) {
        startVoiceModelDownload(autoEnableAfter = true)
        return
    }
    updateVoiceConfig { it.copy(voiceCommandsEnabled = true) }
    v7Toast("Comando por voz ativado!")
}

internal fun MainActivity.promptAndRequestMicPermission(autoEnableAfter: Boolean) {
    if (isFinishing || isDestroyed) return
    MaterialAlertDialogBuilder(this)
        .setTitle("Liberar microfone para comando por voz?")
        .setMessage(
            "O reconhecimento é 100% offline no celular. Nenhum áudio é gravado ou enviado para a internet, " +
                "e o microfone só abre nos segundos em que uma oferta aparece aguardando sua decisão."
        )
        .setPositiveButton("Liberar microfone") { _, _ ->
            pendingVoiceAutoEnable = autoEnableAfter
            requestMicPermissionNow()
        }
        .setNegativeButton("Agora não", null)
        .show()
}

internal fun MainActivity.startVoiceModelDownload(autoEnableAfter: Boolean = false) {
    if (v7.voiceDownloading) return
    v7.voiceDownloading = true
    v7.voiceDownloadPct = 1
    v7.voiceDownloadMsg = "Conectando ao servidor…"
    scheduleV7Render()

    lifecycleScope.launch {
        val result = VoiceModelManager.downloadAndInstall(this@startVoiceModelDownload) { pct, msg ->
            runOnUiThread {
                v7.voiceDownloadPct = pct
                v7.voiceDownloadMsg = msg
                scheduleV7Render()
            }
        }
        v7.voiceDownloading = false
        result.onSuccess {
            v7.voiceDownloadPct = 100
            v7.voiceDownloadMsg = null
            if (autoEnableAfter && ContextCompat.checkSelfPermission(this@startVoiceModelDownload, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                updateVoiceConfig { it.copy(voiceCommandsEnabled = true) }
                v7Toast("Pacote instalado e comando por voz ativado!")
            } else {
                scheduleV7Render()
                v7Toast("Pacote de voz PT-BR instalado!")
            }
        }.onFailure { err ->
            v7.voiceDownloadPct = 0
            v7.voiceDownloadMsg = null
            scheduleV7Render()
            v7Toast(err.message ?: "Erro ao baixar pacote de voz")
        }
    }
}

internal fun MainActivity.startVoiceLiveTest() {
    val listener = voiceTestListener ?: OfflineVoiceListener(applicationContext).also { voiceTestListener = it }
    v7.voiceTestListening = true
    v7.voiceTestTone = V7.Tone.WARN
    v7.voiceTestStatus = "Carregando motor offline…"
    scheduleV7Render()

    val speakFirst = if (repository.load().voiceSpeakSummaryEnabled) "Doze reais, dois e dez o quilômetro, Olaria" else null
    listener.startWindow(
        timeoutMs = 8_000L,
        speakFirst = speakFirst,
        onListening = {
            runOnUiThread {
                v7.voiceTestListening = true
                v7.voiceTestTone = V7.Tone.OK
                v7.voiceTestStatus = "🎙 Ouvindo agora… diga “Aceitar” ou “Recusar”"
                scheduleV7Render()
            }
        },
        onCommand = { action, spoken ->
            runOnUiThread {
                v7.voiceTestListening = false
                if (action == VoiceCommandParser.VoiceAction.ACCEPT) {
                    v7.voiceTestTone = V7.Tone.OK
                    v7.voiceTestStatus = "✔ Reconhecido: ACEITAR (“$spoken”)"
                } else {
                    v7.voiceTestTone = V7.Tone.BAD
                    v7.voiceTestStatus = "✘ Reconhecido: RECUSAR (“$spoken”)"
                }
                scheduleV7Render()
            }
        },
        onFinished = { reason ->
            runOnUiThread {
                if (v7.voiceTestListening) {
                    v7.voiceTestListening = false
                    when (reason) {
                        "timeout" -> {
                            v7.voiceTestTone = V7.Tone.MUT
                            v7.voiceTestStatus = "Tempo esgotado sem comando. Diga “Aceitar” ou “Recusar” mais perto do microfone."
                        }
                        "mic_busy" -> {
                            v7.voiceTestTone = V7.Tone.BAD
                            v7.voiceTestStatus = "Microfone ocupado por outro app."
                        }
                        "no_permission" -> {
                            v7.voiceTestTone = V7.Tone.WARN
                            v7.voiceTestStatus = "Permissão de microfone necessária."
                        }
                        "no_model" -> {
                            v7.voiceTestTone = V7.Tone.WARN
                            v7.voiceTestStatus = "Baixe o pacote de voz offline primeiro."
                        }
                        else -> Unit
                    }
                    scheduleV7Render()
                }
            }
        }
    )
}

internal fun MainActivity.stopVoiceTestIfRunning() {
    voiceTestListener?.stop()
    if (v7.voiceTestListening) {
        v7.voiceTestListening = false
        v7.voiceTestTone = V7.Tone.MUT
        v7.voiceTestStatus = "Teste interrompido."
        scheduleV7Render()
    }
}

internal fun MainActivity.openAppMicSettings() {
    runCatching {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }
}
