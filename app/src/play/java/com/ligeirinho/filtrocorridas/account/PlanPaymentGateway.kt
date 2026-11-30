package com.ligeirinho.filtrocorridas.account

import android.app.Activity
import kotlinx.coroutines.CoroutineScope

/**
 * Meio de pagamento da versao Google Play: delega integralmente ao Play Billing sem alteracoes.
 */
class PlanPaymentGateway(
    activity: Activity,
    scope: CoroutineScope,
    onMessage: (String) -> Unit,
    onStateChanged: () -> Unit
) {
    private val billing = BillingManager(activity, scope, onMessage, onStateChanged)

    val supportsPlayManagement: Boolean = true
    val menuSubtitle: String = "Diário, mensal ou trimestral, pela Google Play"
    val trialWelcomeFooter: String =
        "Se assinar agora, os dias grátis que faltam são somados ao plano. Pagamento pela Google Play."
    val plansFooter: String = "Pagamento seguro pela Google Play (Pix ou cartão)."
    val deleteAccountHint: String =
        "Seu cadastro e seus dados saem do servidor. Se você tem uma assinatura ativa, cancele também na Google Play."
    val previewBuyHint: String = "Na conta real, abre a confirmação de pagamento do Google Play."

    fun plansSubtitle(trialLeft: Long): String =
        if (trialLeft > 0) "Ao assinar, os $trialLeft dias grátis que faltam acumulam no seu plano. Cancele quando quiser na Google Play."
        else "Acesso imediato pela Google Play. Sem fidelidade — cancele quando quiser."

    suspend fun queryFormattedPrices(): Map<String, BillingManager.PlayPrice> = billing.queryFormattedPrices()

    fun syncExistingPurchases() = billing.syncExistingPurchases()

    fun buy(productId: String, planTitle: String, priceLabel: String) = billing.buy(productId)

    fun close() = billing.close()
}
