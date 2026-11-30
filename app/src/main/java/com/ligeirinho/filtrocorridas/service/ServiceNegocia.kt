package com.ligeirinho.filtrocorridas.service

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.ligeirinho.filtrocorridas.engine.CounterOfferFlow
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import com.ligeirinho.filtrocorridas.util.logFailure
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService.Companion.NEGOTIATE_CARD_MIN_MS

// Parte do UberAccessibilityService (funcoes de extensao: mesmo comportamento, so em outro arquivo).

/**
 * Tela "Sua oferta" da Negocia. So age quando FOI O APP que abriu o lapis (contraproposta em andamento):
 * escreve o valor, confere o que apareceu no campo e so entao toca em "Confirmar oferta".
 * Aberta por voce = o app nao toca em nada.
 */
internal suspend fun UberAccessibilityService.handleCounterOfferEditor(parsed: ParsedRideOffer, config: FilterConfig, now: Long) {
    val job = counterJob
    if (job == null || !job.active) {
        if (now - lastManualEditorLogAt > 30_000L) {
            lastManualEditorLogAt = now
            log("[NEGOCIA] Tela do lápis aberta por você: o app não toca em nada (campo: ${parsed.editorValue?.let { fmtBr(it) } ?: "?"})")
        }
        return
    }
    if (config.actionsPaused) {
        counterJob = job.copy(stage = CounterOfferFlow.Stage.ABORTED)
        onCounterOfferAborted(job, "o filtro entrou em PAUSA")
        return
    }
    if (!isOfferAppStillSafeToTap(config, job.app)) return
    // O nosso card nao segura toques, mas cobre o topo da tela do lapis na leitura: sai da frente
    if (job.stage == CounterOfferFlow.Stage.OPENING_EDITOR) overlayManager.hideBanner()
    val (next, action) = CounterOfferFlow.onEditor(job, parsed.editorValue, parsed.editorPlusTap, parsed.editorConfirmTap, now)
    counterJob = next
    val shown = parsed.editorValue?.let { fmtBr(it) } ?: "?"
    when (action) {
        is CounterOfferFlow.Action.SetText -> {
            val ok = setTextInFocusedField(action.text)
            log("[NEGOCIA] [${job.app}] escrevi ${action.text} no campo (aceitou=$ok; campo mostrava $shown)")
        }
        is CounterOfferFlow.Action.TapPlus -> {
            repeat(action.times) {
                dispatchTap(action.at.first, action.at.second)
                delay(170L)
            }
            log("[NEGOCIA] [${job.app}] o campo não aceitou o texto: toquei ${action.times}x em +0,5 (campo mostrava $shown)")
        }
        is CounterOfferFlow.Action.TapConfirm -> {
            val ok = dispatchTap(action.at.first, action.at.second)
            log("[NEGOCIA] [${job.app}] campo mostra R$ ${fmtBr(action.value)}: toquei em Confirmar oferta (sucesso=$ok)")
        }
        is CounterOfferFlow.Action.Abort -> onCounterOfferAborted(next, action.reason)
        else -> Unit
    }
}

/** Contraproposta em andamento e a tela nao e a do lapis: fechou depois de confirmar (= enviada) ou travou. */
internal fun UberAccessibilityService.advanceCounterOfferJob(now: Long) {
    val job = counterJob ?: return
    if (!job.active) return
    val (next, action) = CounterOfferFlow.onOtherScreen(job, now)
    counterJob = next
    when (action) {
        is CounterOfferFlow.Action.Sent -> {
            log("[NEGOCIA] [${job.app}] ✔ contraproposta de R$ ${fmtBr(action.value)} enviada (a tela do lápis fechou). Agora é com o passageiro.")
            if (kotlin.math.abs(action.value - job.target) > 0.009) {
                ledger.onCounterOffer(job.app, job.fingerprint, action.value, now)
            }
        }
        is CounterOfferFlow.Action.Abort -> onCounterOfferAborted(next, action.reason)
        else -> Unit
    }
}

internal fun UberAccessibilityService.onCounterOfferAborted(job: CounterOfferFlow.Job, reason: String) {
    val ask = fmtBr(job.target)
    log("[NEGOCIA] [${job.app}] ⚠ desisti da contraproposta: $reason. Se ainda der, peça R$ $ask você mesmo.")
    if (configRepository.load().showRideInfoBannerEnabled) {
        overlayManager.showRideCard(
            RideCardModel(
                decision = Decision.UNCERTAIN,
                appSource = job.app,
                title = "Negocie: digite $ask",
                statusLabel = "VOCÊ NEGOCIA",
                checklist = "💬 Negocie: não consegui enviar sozinho\n💬 Negocie: no lápis, digite $ask",
                autoHideMs = NEGOTIATE_CARD_MIN_MS
            ),
            null
        )
    }
}

/**
 * Escreve no campo com foco (a tela "Sua oferta" da 99) pela acessibilidade, como "colar":
 * nao usa o teclado, entao nao depende do teclado instalado.
 */
internal fun UberAccessibilityService.setTextInFocusedField(text: String): Boolean {
    val roots = mutableListOf<AccessibilityNodeInfo>()
    rootInActiveWindow?.let { roots.add(it) }
    runCatching { windows }.getOrNull()?.forEach { w ->
        val r = runCatching { w.root }.getOrNull() ?: return@forEach
        val pkg = r.packageName?.toString()?.lowercase().orEmpty()
        if (pkg.contains("99") && roots.none { it == r }) roots.add(r)
    }
    for (root in roots) {
        val pkg = root.packageName?.toString()?.lowercase().orEmpty()
        if (pkg == packageName.lowercase()) continue
        val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        val target = focused?.takeIf { it.isEditable } ?: findEditableNode(root, 0)
        if (target != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }
                .logFailure("acao:digitar", "Digitar o valor na Negocia").getOrDefault(false)) {
                return true
            }
        }
    }
    return false
}
