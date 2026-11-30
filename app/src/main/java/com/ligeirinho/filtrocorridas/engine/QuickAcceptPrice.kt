package com.ligeirinho.filtrocorridas.engine

/**
 * "Aceitar se tocar de novo" (21/11): a 99 as vezes manda a MESMA corrida de novo com valor MENOR.
 * Se o valor caiu (ou nao deu para ler o valor), o app nao aceita sozinho: mostra o card com a seta ↓ e voce decide.
 */
object QuickAcceptPrice {
    /** Diferenca minima para contar como queda (ignora arredondamento do OCR). */
    private const val TOLERANCE = 0.009

    enum class Check { SAME_OR_HIGHER, DROPPED, UNREAD }

    fun check(savedPrice: Double?, newPrice: Double?): Check = when {
        newPrice == null -> Check.UNREAD
        savedPrice == null -> Check.SAME_OR_HIGHER
        newPrice < savedPrice - TOLERANCE -> Check.DROPPED
        else -> Check.SAME_OR_HIGHER
    }
}
