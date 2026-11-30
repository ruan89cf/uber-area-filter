package com.ligeirinho.filtrocorridas.engine

/**
 * Controla o ciclo de vida do aviso flutuante "❤️ Favoritar / 🐞 Algo deu errado":
 *
 * - Quando aberto pela tela de avaliação (5 estrelas ao finalizar a corrida):
 *   • Abre uma única vez por tela de avaliação (não reabre em loop a cada 6,5s).
 *   • Fica visível somente ENQUANTO a tela de avaliação estiver aberta (limite máximo de 12s).
 *   • Some IMEDIATAMENTE assim que o motorista sai da avaliação (volta para tela livre,
 *     inicia a próxima corrida, entra nova oferta, corrida cancelada, sai do app ou após ~1s
 *     em outra tela não reconhecida).
 *
 * - Quando aberto manualmente (segurando o botão flutuante ON):
 *   • Fica visível pelo tempo normal (10s) mesmo em tela livre ou em viagem, para dar tempo
 *     de favoritar ou marcar um problema.
 *   • Mesmo assim, some na hora se chegar nova oferta de corrida ou se o motorista sair do app.
 */
class HeartPromptPolicy {

    enum class Action {
        NONE,
        SHOW_RATING,
        RENEW_RATING_WATCHDOG,
        HIDE
    }

    var isVisible: Boolean = false
        private set
    var isFromRating: Boolean = false
        private set

    private var inRatingSession: Boolean = false
    private var ratingSessionStartedAt: Long = 0L
    private var lastRatingSeenAt: Long = 0L
    private var userActedAt: Long = 0L

    /** Verdadeiro enquanto o aviso aberto pela tela de avaliação ainda está aguardando ação. */
    fun isRatingPromptVisible(): Boolean = isVisible && isFromRating && userActedAt == 0L

    fun onManualOpen() {
        isVisible = true
        isFromRating = false
        userActedAt = 0L
    }

    fun onUserActionTapped(nowMs: Long) {
        if (isVisible) {
            userActedAt = nowMs
        }
    }

    fun onUserDismissed() {
        isVisible = false
        isFromRating = false
        userActedAt = 0L
        // Mantém inRatingSession para não reabrir na mesma tela de avaliação
    }

    fun onPromptAutoClosed() {
        isVisible = false
        isFromRating = false
        userActedAt = 0L
        // Mantém inRatingSession para não reabrir em loop na mesma tela
    }

    fun onRideOfferSeen(): Action {
        inRatingSession = false
        val wasVisible = isVisible
        isVisible = false
        isFromRating = false
        userActedAt = 0L
        return if (wasVisible) Action.HIDE else Action.NONE
    }

    fun onMonitoredAppLeft(): Action {
        inRatingSession = false
        val wasVisible = isVisible
        isVisible = false
        isFromRating = false
        userActedAt = 0L
        return if (wasVisible) Action.HIDE else Action.NONE
    }

    fun reset() {
        isVisible = false
        isFromRating = false
        inRatingSession = false
        ratingSessionStartedAt = 0L
        lastRatingSeenAt = 0L
        userActedAt = 0L
    }

    fun onScreenParsed(parsed: ParsedRideOffer?, nowMs: Long): Action {
        if (parsed != null && parsed.isRideOffer) {
            return onRideOfferSeen()
        }

        if (parsed != null && parsed.isRatingScreen) {
            lastRatingSeenAt = nowMs
            if (!inRatingSession) {
                inRatingSession = true
                ratingSessionStartedAt = nowMs
                isVisible = true
                isFromRating = true
                userActedAt = 0L
                return Action.SHOW_RATING
            }
            if (isVisible && isFromRating && userActedAt == 0L) {
                return if (nowMs - ratingSessionStartedAt < MAX_RATING_VISIBLE_MS) {
                    Action.RENEW_RATING_WATCHDOG
                } else {
                    isVisible = false
                    isFromRating = false
                    Action.HIDE
                }
            }
            return Action.NONE
        }

        // Qualquer tela reconhecida que NÃO é avaliação (tela livre, em viagem, cancelada,
        // continuar, contraproposta): o motorista já saiu da avaliação -> sumir IMEDIATAMENTE.
        if (parsed != null) {
            inRatingSession = false
            if (isVisible && isFromRating) {
                if (userActedAt > 0L && nowMs - userActedAt < ACTION_FEEDBACK_GRACE_MS) {
                    return Action.NONE
                }
                isVisible = false
                isFromRating = false
                userActedAt = 0L
                return Action.HIDE
            }
            return Action.NONE
        }

        // Tela não reconhecida (ex.: diálogo intermediário ou transição após finalizar):
        // esconde rapidamente (~1s sem ver avaliação) e só libera nova sessão após 2,5s fora.
        if (inRatingSession && nowMs - lastRatingSeenAt >= SESSION_RESET_UNRECOGNIZED_MS) {
            inRatingSession = false
        }
        if (isVisible && isFromRating && nowMs - lastRatingSeenAt >= UNRECOGNIZED_HIDE_MS) {
            if (userActedAt > 0L && nowMs - userActedAt < ACTION_FEEDBACK_GRACE_MS) {
                return Action.NONE
            }
            isVisible = false
            isFromRating = false
            userActedAt = 0L
            return Action.HIDE
        }
        return Action.NONE
    }

    companion object {
        /** Watchdog curto enquanto a tela de avaliação está visível (renovado a cada leitura). */
        const val RATING_WATCHDOG_MS = 3_000L
        /** Tempo máximo que o aviso fica na tela mesmo se o motorista ficar parado na avaliação. */
        const val MAX_RATING_VISIBLE_MS = 12_000L
        /** Tolerância máxima em tela não reconhecida após sair da avaliação antes de sumir. */
        const val UNRECOGNIZED_HIDE_MS = 1_000L
        /** Tempo fora da avaliação em tela não reconhecida para encerrar a sessão anterior. */
        const val SESSION_RESET_UNRECOGNIZED_MS = 2_500L
        /** Tempo normal quando o motorista abre manualmente segurando o botão flutuante. */
        const val MANUAL_AUTO_HIDE_MS = 10_000L
        /** Breve janela para manter "Salvo!" / "Marcado!" se o motorista tocou logo antes de sair. */
        const val ACTION_FEEDBACK_GRACE_MS = 1_500L
    }
}
