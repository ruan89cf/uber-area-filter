package com.ligeirinho.filtrocorridas.service

import com.ligeirinho.filtrocorridas.model.FilterConfig
import kotlinx.coroutines.delay

/**
 * Motor puro (100% testavel em JVM) da contagem regressiva configuravel (0..7 s)
 * antes de auto-aceite e auto-recusa, com checagem segura de cancelamento a cada fatia.
 *
 * - 0 s (padrao): retorna [Result.ProceedFast] imediatamente para preservar o fluxo rapido atual.
 * - 1..7 s: aguarda em fatias curtas (~200 ms), atualizando a pilula a cada segundo inteiro
 *   e abortando sem tocar nem registrar no ledger se a oferta sair, janela mudar, filtro pausar
 *   ou o motorista assumir manualmente.
 */
object AutoActionDelay {

    const val DEFAULT_TICK_MS = 200L
    const val POST_COUNTDOWN_BANNER_GRACE_MS = 2_500L

    enum class ActionKind(val labelPt: String, val defaultStatus: String) {
        AUTO_ACCEPT("Auto-aceite", "ACEITANDO"),
        AUTO_REJECT("Auto-recusa", "RECUSANDO")
    }

    enum class AbortReason(val logDescription: String) {
        PAUSED("filtro pausado"),
        DISABLED("filtro desligado"),
        ACTION_DISABLED("ação automática desativada"),
        WINDOW_CHANGED("janela/app mudou"),
        OFFER_GONE("oferta saiu ou mudou na tela"),
        MANUAL_OVERRIDE("ação manual ou troca de oferta"),
        CANCELLED("cancelado")
    }

    sealed class Result {
        /** Atraso == 0s: manter exatamente o caminho rapido atual. */
        object ProceedFast : Result()

        /** Contagem de 1..7s concluiu com todas as checagens de seguranca aprovadas. */
        data class ProceedAfterDelay(val waitedMs: Long) : Result()

        /** Cancelado com seguranca antes do toque; nunca tocar nem registrar no ledger. */
        data class Aborted(val reason: AbortReason, val waitedMs: Long) : Result()
    }

    /** Resolve quantos segundos de atraso aplicar para [kind] (0 = rapido padrao; 1..7 = contagem). */
    fun delaySecondsFor(config: FilterConfig, kind: ActionKind): Int = when (kind) {
        ActionKind.AUTO_ACCEPT -> config.effectiveAutoAcceptDelaySeconds()
        ActionKind.AUTO_REJECT -> config.effectiveAutoRejectDelaySeconds()
    }

    /** Garante que o card nao feche antes da contagem terminar (+ folga pos-acao). */
    fun effectiveBannerHideMs(baseBannerHideMs: Long, delaySeconds: Int): Long {
        val clamped = FilterConfig.clampAutoActionDelaySeconds(delaySeconds)
        if (clamped <= 0) return baseBannerHideMs
        return maxOf(baseBannerHideMs, clamped * 1000L + POST_COUNTDOWN_BANNER_GRACE_MS)
    }

    /**
     * Formata o texto da pilula de status durante a contagem regressiva:
     * - remainingSeconds > 0: "ACEITANDO · 4s", "RECUSANDO · 3s", "CONFLITO · 5s"
     * - remainingSeconds <= 0: retorna [baseStatus] original ("ACEITANDO", "RECUSANDO", etc.)
     */
    fun formatCountdownStatus(
        baseStatus: String,
        remainingSeconds: Int,
        kind: ActionKind = ActionKind.AUTO_REJECT
    ): String {
        val cleanBase = baseStatus.trim().ifEmpty { kind.defaultStatus }
        if (remainingSeconds <= 0) return cleanBase
        val compactBase = when {
            cleanBase.contains("CONFLITO", ignoreCase = true) -> "CONFLITO"
            cleanBase.startsWith("RECUSANDO", ignoreCase = true) -> "RECUSANDO"
            cleanBase.startsWith("ACEITANDO", ignoreCase = true) -> "ACEITANDO"
            else -> cleanBase
        }
        return "$compactBase · ${remainingSeconds}s"
    }

    /**
     * Converte milissegundos restantes em segundos inteiros exibidos na pilula
     * (teto: 4001 ms -> 5, 4000 ms -> 4, 1 ms -> 1, 0 -> 0).
     */
    fun remainingWholeSeconds(remainingMs: Long): Int {
        if (remainingMs <= 0L) return 0
        return ((remainingMs + 999L) / 1000L).toInt()
    }

    /**
     * Avalia se a configuracao atual ainda permite prosseguir com a acao automatica.
     * - [ignoreAutoRejectFlag]: true apenas para repeticao de oferta ja recusada pelo motorista (`userRejected`).
     */
    fun checkConfigAbort(
        rawConfig: FilterConfig,
        kind: ActionKind,
        isInterZoneAccept: Boolean = false,
        interZoneTargetId: Long? = null,
        ignoreAutoRejectFlag: Boolean = false
    ): AbortReason? {
        if (!rawConfig.isEnabled) return AbortReason.DISABLED
        if (rawConfig.actionsPaused) return AbortReason.PAUSED
        val actionCfg = rawConfig.forActions()
        return when (kind) {
            ActionKind.AUTO_ACCEPT -> {
                val allowed = if (isInterZoneAccept) {
                    actionCfg.canAutoAcceptInterZone(interZoneTargetId)
                } else {
                    actionCfg.autoAcceptInsideArea
                }
                if (!allowed) AbortReason.ACTION_DISABLED else null
            }
            ActionKind.AUTO_REJECT -> {
                if (!actionCfg.autoRejectEnabled && !ignoreAutoRejectFlag) AbortReason.ACTION_DISABLED else null
            }
        }
    }

    /**
     * Executa a espera em fatias curtas ([tickMs]) ate [delaySeconds] segundos:
     * - Se `delaySeconds <= 0`: retorna [Result.ProceedFast] imediatamente.
     * - A cada fatia, executa [checkAbort] (pausa, janela, lock, override, oferta).
     * - A cada mudanca de segundo inteiro, notifica [onCountdownTick] (ex.: 4, 3, 2, 1).
     * - Ao chegar a zero, executa [finalScreenCheck] (confirmacao final de tela/OCR) e [checkAbort] de novo.
     * - Se aprovado, notifica [onCountdownTick](0) e retorna [Result.ProceedAfterDelay].
     */
    suspend fun awaitCountdown(
        delaySeconds: Int,
        tickMs: Long = DEFAULT_TICK_MS,
        clockMs: () -> Long = { System.currentTimeMillis() },
        sleeper: suspend (Long) -> Unit = { ms -> delay(ms) },
        checkAbort: () -> AbortReason?,
        finalScreenCheck: suspend () -> AbortReason? = { null },
        onCountdownTick: (Int) -> Unit = {}
    ): Result {
        val clampedSec = FilterConfig.clampAutoActionDelaySeconds(delaySeconds)
        if (clampedSec <= 0) return Result.ProceedFast

        val totalMs = clampedSec * 1000L
        val startedAt = clockMs()
        val deadline = startedAt + totalMs

        checkAbort()?.let { reason ->
            return Result.Aborted(reason, waitedMs = 0L)
        }

        var lastEmittedSec = clampedSec
        onCountdownTick(clampedSec)

        while (true) {
            val now = clockMs()
            val remainingMs = deadline - now
            if (remainingMs <= 0L) break

            val sec = remainingWholeSeconds(remainingMs).coerceIn(1, clampedSec)
            if (sec != lastEmittedSec) {
                lastEmittedSec = sec
                onCountdownTick(sec)
            }

            val step = minOf(tickMs.coerceAtLeast(50L), remainingMs)
            sleeper(step)

            checkAbort()?.let { reason ->
                return Result.Aborted(reason, waitedMs = (clockMs() - startedAt).coerceAtLeast(0L))
            }
        }

        // Checagem final dupla: estado em memoria + confirmacao real de que a mesma oferta segue na tela
        checkAbort()?.let { reason ->
            return Result.Aborted(reason, waitedMs = (clockMs() - startedAt).coerceAtLeast(0L))
        }
        finalScreenCheck()?.let { reason ->
            return Result.Aborted(reason, waitedMs = (clockMs() - startedAt).coerceAtLeast(0L))
        }
        checkAbort()?.let { reason ->
            return Result.Aborted(reason, waitedMs = (clockMs() - startedAt).coerceAtLeast(0L))
        }

        onCountdownTick(0)
        return Result.ProceedAfterDelay(waitedMs = (clockMs() - startedAt).coerceAtLeast(0L))
    }
}
