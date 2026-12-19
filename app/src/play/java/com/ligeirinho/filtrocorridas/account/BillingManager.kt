package com.ligeirinho.filtrocorridas.account

import android.app.Activity
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import com.ligeirinho.filtrocorridas.util.AppLog
import com.ligeirinho.filtrocorridas.util.logFailure
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Assinatura pelo Google Play (somente flavor play). A compra so vale depois que o NOSSO servidor
 * confere o comprovante direto com o Google (o app nunca libera sozinho).
 */
class BillingManager(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val onMessage: (String) -> Unit,
    private val onStateChanged: () -> Unit
) : PurchasesUpdatedListener {

    companion object {
        const val PRODUCT_DAILY = PlanProducts.PRODUCT_DAILY
        const val PRODUCT_MONTHLY = PlanProducts.PRODUCT_MONTHLY
        const val PRODUCT_PRO = PlanProducts.PRODUCT_PRO
        const val PRODUCT_QUARTERLY = PlanProducts.PRODUCT_QUARTERLY
        private val RECURRING_PRODUCTS = setOf(PRODUCT_MONTHLY, PRODUCT_PRO, PRODUCT_QUARTERLY)
    }

    private val appContext = activity.applicationContext
    private val connectMutex = Mutex()

    // Play Billing 9.1: reconexao automatica usando applicationContext (evita leak de Activity)
    private val client = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .enablePrepaidPlans()
                .build()
        )
        .enableAutoServiceReconnection()
        .build()

    private suspend fun connect(): Boolean = connectMutex.withLock {
        if (client.isReady) return@withLock true
        withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine { cont ->
                client.startConnection(object : BillingClientStateListener {
                    override fun onBillingSetupFinished(result: BillingResult) {
                        if (cont.isActive) cont.resume(result.responseCode == BillingClient.BillingResponseCode.OK)
                    }

                    // Com a reconexao automatica nao se chama startConnection() aqui de novo
                    override fun onBillingServiceDisconnected() {
                        if (cont.isActive) cont.resume(false)
                    }
                })
            }
        } ?: false
    }

    /** Consulta precos reais configurados na Play Store (devolve vazio quando fora da loja). */
    suspend fun queryFormattedPrices(): Map<String, PlayPrice> {
        if (!connect()) return emptyMap()
        val params = QueryProductDetailsParams.newBuilder().setProductList(
            // So os planos que aparecem na tela (Diario e Trimestral sairam em 30/11/2026)
            listOf(PRODUCT_MONTHLY, PRODUCT_PRO).map { id ->
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(id).setProductType(BillingClient.ProductType.SUBS).build()
            }
        ).build()
        val list = suspendRunCatching { client.queryProductDetails(params).productDetailsList.orEmpty() }
            .logFailure("play:precos", "Buscar preços na Play Store").getOrDefault(emptyList())
        val out = LinkedHashMap<String, PlayPrice>()
        for (d in list) {
            val offers = d.subscriptionOfferDetails.orEmpty()
            val selected = PlayOfferSelector.selectOffer(
                offers.map { o ->
                    PlayOfferSelector.OfferCandidate(
                        offerId = o.offerId,
                        offerToken = o.offerToken,
                        hasPaidPhase = o.pricingPhases.pricingPhaseList.any { it.priceAmountMicros > 0L }
                    )
                },
                authorizedOfferId = null
            )
            val baseOffer = offers.firstOrNull { it.offerToken == selected?.offerToken }
            val phase = baseOffer?.pricingPhases?.pricingPhaseList
                ?.lastOrNull { it.priceAmountMicros > 0L }
                ?: offers.flatMap { it.pricingPhases.pricingPhaseList }.lastOrNull { it.priceAmountMicros > 0L }
            if (phase != null && phase.formattedPrice.isNotBlank()) {
                out[d.productId] = PlayPrice(phase.formattedPrice, phase.priceAmountMicros)
            }
        }
        return out
    }

    /**
     * Sincroniza assinaturas ja existentes na Play Store (renovacoes, compras via Pix concluidas
     * em segundo plano ou troca de aparelho) para o servidor atualizar o vencimento.
     */
    fun syncExistingPurchases() {
        if (!AccountGate.hasSession(appContext)) return
        scope.launch {
            if (!connect()) return@launch
            // Inclui assinatura suspensa (cartao recusado na renovacao) para avisar o motorista,
            // mas ela NAO libera o app enquanto estiver suspensa
            val params = QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.SUBS)
                .includeSuspendedSubscriptions(true)
                .build()
            val res = suspendRunCatching { client.queryPurchasesAsync(params) }
                .logFailure("play:compras", "Conferir assinaturas na Play Store").getOrNull() ?: return@launch
            if (res.billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                AppLog.throttled("play:compras:${res.billingResult.responseCode}", "⚠ Play Store não listou as assinaturas (código ${res.billingResult.responseCode})")
                return@launch
            }
            var anyUpdated = false
            if (res.purchasesList.any { it.isSuspended }) {
                withContext(Dispatchers.Main) {
                    onMessage("Sua assinatura está suspensa: a Play Store não conseguiu cobrar. Atualize a forma de pagamento na Play Store.")
                }
            }
            if (res.purchasesList.any { !it.isSuspended && it.purchaseState == Purchase.PurchaseState.PENDING }) {
                withContext(Dispatchers.Main) {
                    onMessage("Você tem um pagamento pendente (ex.: Pix). Assim que o Google confirmar, o plano libera automaticamente.")
                }
            }
            for (p in res.purchasesList) {
                if (p.isSuspended) continue
                if (p.purchaseState == Purchase.PurchaseState.PURCHASED) {
                    val productId = p.products.firstOrNull().orEmpty()
                    if (productId.isBlank()) continue
                    val verify = AccountGate.verifyPurchase(appContext, p.purchaseToken, productId)
                    if (verify.ok) {
                        if (!p.isAcknowledged) {
                            val ack = suspendRunCatching {
                                client.acknowledgePurchase(
                                    AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()
                                )
                            }.logFailure("play:ack", "Confirmar assinatura na Play Store").getOrNull()
                            if (ack == null || ack.responseCode != BillingClient.BillingResponseCode.OK) {
                                AppLog.throttled("play:ack:fail", "⚠ Confirmação de assinatura na Play falhou (código ${ack?.responseCode})")
                            }
                        }
                        anyUpdated = true
                    }
                }
            }
            if (anyUpdated) withContext(Dispatchers.Main) { onStateChanged() }
        }
    }

    fun buy(productId: String, authorizedOfferId: String? = null) {
        scope.launch {
            if (!connect()) {
                withContext(Dispatchers.Main) {
                    onMessage("A loja do Google não respondeu. A assinatura funciona quando o app estiver na Play Store.")
                }
                return@launch
            }
            val params = QueryProductDetailsParams.newBuilder().setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(productId).setProductType(BillingClient.ProductType.SUBS).build()
                )
            ).build()
            val detailsResult = suspendRunCatching { client.queryProductDetails(params) }
                .logFailure("play:detalhes", "Consultar plano na Play Store").getOrNull()
            if (detailsResult == null || detailsResult.billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                withContext(Dispatchers.Main) {
                    onMessage("Não foi possível consultar o plano na Play Store. Tente novamente.")
                }
                return@launch
            }
            val details = detailsResult.productDetailsList?.firstOrNull()
            val offers = details?.subscriptionOfferDetails.orEmpty()
            val selected = PlayOfferSelector.selectOffer(
                offers.map { o ->
                    PlayOfferSelector.OfferCandidate(
                        offerId = o.offerId,
                        offerToken = o.offerToken,
                        hasPaidPhase = o.pricingPhases.pricingPhaseList.any { it.priceAmountMicros > 0L }
                    )
                },
                authorizedOfferId = authorizedOfferId
            )
            val offer = selected?.let { sel -> offers.firstOrNull { it.offerToken == sel.offerToken } }
            if (details == null || offer == null) {
                withContext(Dispatchers.Main) { onMessage("Plano ainda não disponível na Play Store.") }
                return@launch
            }

            // Se ja existe assinatura recorrente ativa de outro plano, faz upgrade/downgrade com substituicao
            // (evita cobranca dupla de dois planos recorrentes simultaneos na Google Play)
            var oldRecurringToken: String? = null
            if (productId in RECURRING_PRODUCTS) {
                val existing = suspendRunCatching {
                    client.queryPurchasesAsync(
                        QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
                    )
                }.getOrNull()
                val activeOther = existing?.purchasesList.orEmpty().firstOrNull { p ->
                    !p.isSuspended &&
                        p.purchaseState == Purchase.PurchaseState.PURCHASED &&
                        p.products.firstOrNull()?.let { it in RECURRING_PRODUCTS && it != productId } == true
                }
                oldRecurringToken = activeOther?.purchaseToken
            }

            val flowBuilder = BillingFlowParams.newBuilder().setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details).setOfferToken(offer.offerToken).build()
                )
            )
            AccountGate.license(appContext)?.sub?.takeIf { it.isNotBlank() }?.let { sub ->
                flowBuilder.setObfuscatedAccountId(sub)
            }
            if (!oldRecurringToken.isNullOrBlank()) {
                flowBuilder.setSubscriptionUpdateParams(
                    BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                        .setOldPurchaseToken(oldRecurringToken)
                        .setSubscriptionReplacementMode(
                            BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITH_TIME_PRORATION
                        )
                        .build()
                )
            }

            val launchRes = withContext(Dispatchers.Main) {
                client.launchBillingFlow(activity, flowBuilder.build())
            }
            if (launchRes.responseCode != BillingClient.BillingResponseCode.OK &&
                launchRes.responseCode != BillingClient.BillingResponseCode.USER_CANCELED
            ) {
                withContext(Dispatchers.Main) { onMessage(purchaseFailureMessage(launchRes)) }
            }
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        if (result.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) return
        if (result.responseCode != BillingClient.BillingResponseCode.OK || purchases == null) {
            onMessage(purchaseFailureMessage(result))
            return
        }
        val pending = purchases.any { it.purchaseState == Purchase.PurchaseState.PENDING }
        if (pending) {
            onMessage("Pagamento pendente (ex.: Pix). Assim que o Google confirmar, seu plano libera automaticamente.")
        }
        purchases.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }.forEach { p ->
            scope.launch {
                val res = AccountGate.verifyPurchase(appContext, p.purchaseToken, p.products.firstOrNull().orEmpty())
                val err = res.error
                if (res.ok) {
                    var ackOk = true
                    if (!p.isAcknowledged) {
                        val ackRes = suspendRunCatching {
                            client.acknowledgePurchase(
                                AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()
                            )
                        }.logFailure("play:ack", "Confirmar compra na Play Store").getOrNull()
                        ackOk = ackRes?.responseCode == BillingClient.BillingResponseCode.OK
                    }
                    withContext(Dispatchers.Main) {
                        if (ackOk) {
                            onMessage("Assinatura ativada! Recursos liberados. Obrigado!")
                        } else {
                            onMessage("Assinatura registrada; finalize a confirmação reabrindo o app com internet.")
                        }
                        onStateChanged()
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        onMessage(err ?: "Não foi possível confirmar a compra")
                        onStateChanged()
                    }
                }
            }
        }
    }

    /** Motivo da recusa em palavras simples (Play Billing 8+ informa o motivo detalhado). */
    private fun purchaseFailureMessage(result: BillingResult): String =
        when (result.onPurchasesUpdatedSubResponseCode) {
            BillingClient.OnPurchasesUpdatedSubResponseCode.PAYMENT_DECLINED_DUE_TO_INSUFFICIENT_FUNDS ->
                "Pagamento recusado por saldo insuficiente. Tente outro cartão ou o Pix."
            BillingClient.OnPurchasesUpdatedSubResponseCode.USER_INELIGIBLE ->
                "Esta oferta não está disponível para a sua conta da Play Store."
            else -> when (result.responseCode) {
                BillingClient.BillingResponseCode.BILLING_UNAVAILABLE ->
                    "A Play Store não permite compras neste celular agora (modo infantil ou conta sem pagamento)."
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED ->
                    "Você já tem esse plano ativo na Play Store. Reabra o app para sincronizar."
                else -> "Não foi possível concluir a compra (código ${result.responseCode})."
            }
        }

    fun close() = runCatching { client.endConnection() }
}
