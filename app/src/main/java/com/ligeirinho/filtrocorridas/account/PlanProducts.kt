package com.ligeirinho.filtrocorridas.account

/** Preco formatado pela Google Play (vazio no sideload, que usa os valores do servidor). */
data class PlayPrice(val formatted: String, val amountMicros: Long)

/** IDs canonicos dos planos compartilhados entre Play Store, Mercado Pago e UI. */
object PlanProducts {
    const val PRODUCT_DAILY = "plano_diario"
    const val PRODUCT_MONTHLY = "plano_mensal"
    const val PRODUCT_PRO = "plano_pro"
    const val PRODUCT_QUARTERLY = "plano_trimestral"
}

/**
 * Selecao estrita de oferta na Google Play Billing:
 * - Compra normal (`authorizedOfferId == null`): prefere SEMPRE o plano base (`offerId == null` com fase paga)
 *   para impedir que futuras ofertas promocionais/Developer-Determined Offers se apliquem sozinhas a todos.
 * - Compra com oferta autorizada pelo servidor (`authorizedOfferId != null`): escolhe a oferta exata
 *   com aquele `offerId`, caindo para o plano base apenas se a loja nao devolver a oferta.
 */
object PlayOfferSelector {
    data class OfferCandidate(
        val offerId: String?,
        val offerToken: String,
        val hasPaidPhase: Boolean
    )

    fun selectOffer(
        offers: List<OfferCandidate>,
        authorizedOfferId: String? = null
    ): OfferCandidate? {
        if (offers.isEmpty()) return null
        val auth = authorizedOfferId?.trim()?.takeIf { it.isNotEmpty() }
        if (auth != null) {
            offers.firstOrNull { it.offerId == auth && it.hasPaidPhase }?.let { return it }
            offers.firstOrNull { it.offerId == auth }?.let { return it }
        }
        return offers.firstOrNull { it.offerId == null && it.hasPaidPhase }
            ?: offers.firstOrNull { it.offerId == null }
            ?: offers.firstOrNull { it.hasPaidPhase }
            ?: offers.firstOrNull()
    }
}
