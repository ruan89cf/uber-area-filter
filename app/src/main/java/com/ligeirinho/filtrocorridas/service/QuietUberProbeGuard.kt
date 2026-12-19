package com.ligeirinho.filtrocorridas.service

import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TextNormalizer

/**
 * Guardas puras em Kotlin (100% testaveis na JVM) para:
 * 1) Fechar o bug de 7 s do `hasQuietUberProbe` sobre apps terceiros (iFood, inDrive, WhatsApp, etc.).
 * 2) Garantir que `mustUpdate` nunca interrompa uma corrida ja em andamento (`ledger.hasOpenRide()`).
 * 3) Proteger a Moto contra erro de cooldown de 1 s do `takeScreenshot` apos uma captura BETA.
 */
object QuietUberProbeGuard {

    private val uberEstMarkerRegex = Regex(
        """\best\.?\s*(?:de\s*)?(?:r\$|rs|\$)""",
        RegexOption.IGNORE_CASE
    )
    private val uberRatingBadgeRegex = Regex(
        """\b[345][.,]\d{2}\s*\(\s*\d+\s*\)"""
    )

    private val exclusiveUberExactMarkers = setOf(
        "tenho interesse",
        "exclusivo",
        "moto exclusivo",
        "verificado",
        "radar de viagens",
        "uberx",
        "uber moto",
        "uber flash",
        "uber comfort",
        "uber black",
        "uber bag",
        "moto flash",
        "flash moto"
    )

    data class Verdict(
        val allowed: Boolean,
        val reason: String
    )

    /**
     * Identifica marcadores estruturais exclusivos de cards de oferta da Uber
     * (ausentes em iFood, inDrive, WhatsApp e 99).
     */
    fun hasExclusiveUberMarker(allTexts: List<String>): Boolean {
        for (raw in allTexts) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val norm = TextNormalizer.normalize(trimmed)
            if (norm in exclusiveUberExactMarkers) return true
            if (norm.contains("tenho interesse")) return true
            if (uberEstMarkerRegex.containsMatchIn(norm)) return true
            if (uberRatingBadgeRegex.containsMatchIn(trimmed)) return true
        }
        return false
    }

    /**
     * Avalia se um frame parseado pode prosseguir para processamento/acoes:
     * 1. Bloqueia `isContinuePrompt` (incl. "Entrega cancelada" -> "OK") sempre que houver app
     *    nao-motorista em tela cheia no primeiro plano.
     * 2. Preserva 100% do comportamento existente quando `!quietProbeOnly` (Uber ou 99 em foco real).
     * 3. Em `quietProbeOnly`, descarta completamente `appSource == "99"` (sonda silenciosa da Uber
     *    nunca pode classificar ou agir sobre tela da 99 ou de app terceiro classificada como 99).
     * 4. Em `quietProbeOnly`, exige `hasUberWindowBounds` OU marcador exclusivo da Uber antes de
     *    aceitar/processar oferta ou despachar qualquer gesto.
     */
    fun evaluate(
        parsed: ParsedRideOffer,
        quietProbeOnly: Boolean,
        hasFullscreenNonDriverApp: Boolean,
        hasUberWindowBounds: Boolean
    ): Verdict {
        if (parsed.isContinuePrompt && hasFullscreenNonDriverApp) {
            return Verdict(allowed = false, reason = "continue_prompt_blocked_non_driver_foreground")
        }
        if (!quietProbeOnly) {
            return Verdict(allowed = true, reason = "active_monitored_foreground")
        }
        if (parsed.appSource.equals("99", ignoreCase = true)) {
            return Verdict(allowed = false, reason = "quiet_probe_discard_99")
        }
        if (!parsed.appSource.equals("UBER", ignoreCase = true)) {
            return Verdict(allowed = false, reason = "quiet_probe_non_uber_source")
        }
        if (parsed.isContinuePrompt) {
            return Verdict(allowed = false, reason = "quiet_probe_discard_continue_prompt")
        }
        if (parsed.isRideOffer) {
            return when {
                hasUberWindowBounds -> Verdict(allowed = true, reason = "quiet_probe_uber_window_bounds")
                hasExclusiveUberMarker(parsed.allTexts) -> Verdict(allowed = true, reason = "quiet_probe_uber_exclusive_marker")
                else -> Verdict(allowed = false, reason = "quiet_probe_missing_uber_proof")
            }
        }
        if (hasFullscreenNonDriverApp) {
            return Verdict(allowed = false, reason = "quiet_probe_non_offer_over_non_driver")
        }
        return if (hasUberWindowBounds) {
            Verdict(allowed = true, reason = "quiet_probe_uber_lifecycle_window")
        } else {
            Verdict(allowed = false, reason = "quiet_probe_non_offer_without_uber_window")
        }
    }

    /** Defesa em profundidade para o auto-clique em "Continuar"/"Confirmar"/"OK". */
    fun shouldAllowContinuePrompt(
        hasFullscreenNonDriverApp: Boolean,
        quietProbeOnly: Boolean
    ): Boolean = !hasFullscreenNonDriverApp && !quietProbeOnly

    /**
     * Impede que um `mustUpdate` vindo do refresh em segundo plano aborte o monitoramento
     * no meio de uma corrida ativa (`ledger.hasOpenRide()`), adiando o bloqueio ate a corrida terminar.
     */
    fun shouldDeferMustUpdateForActiveRide(
        mustUpdate: Boolean,
        accountStatus: String?,
        hasOpenRide: Boolean
    ): Boolean = mustUpdate &&
        hasOpenRide &&
        (accountStatus == "active" || accountStatus == "trial")

    /**
     * Verifica se uma falha de captura da Moto ocorreu logo apos uma captura da camada BETA
     * (dentro da janela de cooldown de ~1 s do Android `takeScreenshot`), autorizando 1 retry curto.
     * Quando BETA esta desligada (`lastBetaScreenshotAtMs == 0L`), retorna sempre `false` (zero efeito).
     */
    fun shouldRetryMotoCaptureAfterBetaCooldown(
        nowMs: Long,
        lastBetaScreenshotAtMs: Long,
        lastErrorCode: Int,
        secureWindowErrorCode: Int,
        cooldownWindowMs: Long = BETA_SCREENSHOT_COOLDOWN_WINDOW_MS
    ): Boolean {
        if (lastBetaScreenshotAtMs <= 0L) return false
        if (lastErrorCode == secureWindowErrorCode) return false
        val elapsed = nowMs - lastBetaScreenshotAtMs
        return elapsed in 0L..cooldownWindowMs
    }

    /**
     * Combina a faixa vertical do banner da Moto com eventuais retangulos residuais da camada BETA
     * (janela transitoria de 100 ms apos dismissImmediate). Sem retangulos BETA, devolve [stableRange] intacto.
     */
    fun mergeExclusionVerticalRange(
        stableRange: IntRange?,
        betaExclusionRects: List<OcrRect>
    ): IntRange? {
        val validBeta = betaExclusionRects.filterNot { it.isEmpty }
        if (validBeta.isEmpty()) return stableRange
        val betaTop = validBeta.minOf { it.top }
        val betaBottom = validBeta.maxOf { it.bottom }
        if (betaBottom <= betaTop) return stableRange
        return if (stableRange == null) {
            betaTop..betaBottom
        } else {
            minOf(stableRange.first, betaTop)..maxOf(stableRange.last, betaBottom)
        }
    }

    const val BETA_SCREENSHOT_COOLDOWN_WINDOW_MS = 1_150L
    const val BETA_SCREENSHOT_RETRY_DELAY_MS = 320L
}
