package com.ligeirinho.filtrocorridas.account

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ligeirinho.filtrocorridas.ui.AccountUi
import com.ligeirinho.filtrocorridas.util.PT_BR
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale

/**
 * Meio de pagamento da versao APK (fora da Google Play): Pix direto e Checkout Pro via Mercado Pago.
 * A liberacao do acesso so acontece no servidor depois que a API do Mercado Pago confirma o pagamento.
 */
class PlanPaymentGateway(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val onMessage: (String) -> Unit,
    private val onStateChanged: () -> Unit
) {
    companion object {
        private const val PREFS = "mp_checkout"
        private const val KEY_ORDER_ID = "pending_order_id"
        private const val KEY_PLAN_TITLE = "pending_plan_title"
        private const val KEY_CREATED_AT = "pending_created_at"
        private const val ORDER_TTL_MS = 24 * 3_600_000L
        private const val PIX_COLOR = 0xFF009EE3.toInt()
        private const val MP_GREEN = 0xFF00A650.toInt()
    }

    private val appContext = activity.applicationContext
    private var activeDialog: AlertDialog? = null
    private var pollJob: Job? = null

    val supportsPlayManagement: Boolean = false
    val menuSubtitle: String = "Essencial ou Profissional, por mês, via Pix ou cartão (Mercado Pago)"
    val trialWelcomeFooter: String =
        "Se assinar agora, os dias grátis que faltam são somados ao plano. Pagamento seguro pelo Mercado Pago (Pix na hora ou cartão)."
    val plansFooter: String =
        "Pagamento seguro pelo Mercado Pago (Pix na hora, cartão ou saldo). Sem cobrança automática."
    val deleteAccountHint: String = "Seu cadastro e seus dados saem do servidor."
    val previewBuyHint: String = "Na conta real, abre o pagamento via Pix ou Mercado Pago."

    fun plansSubtitle(trialLeft: Long): String =
        if (trialLeft > 0) "Ao assinar, os $trialLeft dias grátis que faltam acumulam no seu plano. Pagamento seguro pelo Mercado Pago."
        else "Acesso imediato pelo Mercado Pago (Pix na hora, cartão ou saldo). Sem cobrança automática."

    suspend fun queryFormattedPrices(): Map<String, PlayPrice> = emptyMap()

    fun syncExistingPurchases() {
        if (!AccountGate.hasSession(appContext)) return
        val pending = readPendingOrder() ?: return
        scope.launch {
            val res = AccountGate.authedPost(
                appContext,
                "/v1/billing/mp/status",
                JSONObject().put("orderId", pending.first),
                absorbStatus = true
            )
            if (!res.ok) return@launch
            when (res.json?.optString("orderStatus")) {
                "APPROVED" -> {
                    clearPendingOrder()
                    dismissActiveDialog()
                    onMessage("Pagamento confirmado! Seu plano ${pending.second} já está ativo.")
                    onStateChanged()
                }
                "REJECTED", "EXPIRED", "REFUNDED" -> clearPendingOrder()
            }
        }
    }

    fun buy(productId: String, planTitle: String, priceLabel: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val ui = AccountUi(activity)
        val box = ui.column(20)
        box.addView(ui.text("Escolha como prefere pagar pelo Mercado Pago:", 14f, ui.muted))
        val summaryTv = ui.text("$planTitle · $priceLabel", 15f, ui.fg, bold = true).apply {
            setPadding(0, ui.dp(6), 0, ui.dp(8))
        }
        box.addView(summaryTv)

        var appliedCouponCode: String? = null
        if (productId != PlanProducts.PRODUCT_DAILY) {
            val couponInput = ui.input("Cupom de desconto (opcional)", AccountUi.Kind.CODE)
            val couponStatusTv = ui.text("", 13f, ui.muted).apply {
                visibility = View.GONE
                setPadding(ui.dp(2), ui.dp(6), ui.dp(2), ui.dp(4))
            }
            val applyBtn = ui.button("Aplicar cupom", outline = true) {}
            applyBtn.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ui.dp(44)
            ).apply { topMargin = ui.dp(8) }

            couponInput.edit.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val cur = s?.toString().orEmpty().trim().uppercase(Locale.ROOT)
                    if (appliedCouponCode != null && cur != appliedCouponCode) {
                        appliedCouponCode = null
                        summaryTv.text = "$planTitle · $priceLabel"
                        couponStatusTv.visibility = View.GONE
                    }
                }
            })

            applyBtn.setOnClickListener {
                val rawCode = couponInput.text?.toString().orEmpty().trim().uppercase(Locale.ROOT)
                if (rawCode.isEmpty()) {
                    couponStatusTv.text = "Digite o código do cupom para aplicar."
                    couponStatusTv.setTextColor(ui.red)
                    couponStatusTv.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                applyBtn.isEnabled = false
                applyBtn.text = "Verificando cupom…"
                scope.launch {
                    val res = ReferralApi.previewMpCoupon(appContext, productId, rawCode)
                    if (activity.isFinishing || activity.isDestroyed) return@launch
                    applyBtn.isEnabled = true
                    applyBtn.text = "Aplicar cupom"
                    val preview = res.data
                    if (res.ok && preview != null && preview.finalAmount > 0.0) {
                        appliedCouponCode = preview.code.ifBlank { rawCode }
                        val origTxt = AccountUi.money(preview.originalAmount)
                        val finalTxt = AccountUi.money(preview.finalAmount)
                        val pctTxt = if (preview.discountPct > 0) " (${preview.discountPct}% OFF)" else ""
                        summaryTv.text = "$planTitle · $finalTxt$pctTxt"
                        couponStatusTv.text = "Cupom ${appliedCouponCode}: De $origTxt por $finalTxt$pctTxt"
                        couponStatusTv.setTextColor(ui.green)
                        couponStatusTv.visibility = View.VISIBLE
                    } else {
                        appliedCouponCode = null
                        summaryTv.text = "$planTitle · $priceLabel"
                        couponStatusTv.text = res.message.ifBlank { "Cupom inválido ou indisponível para este plano." }
                        couponStatusTv.setTextColor(ui.red)
                        couponStatusTv.visibility = View.VISIBLE
                    }
                }
            }
            box.addView(couponInput)
            box.addView(applyBtn)
            box.addView(couponStatusTv)
        }

        var chooser: AlertDialog? = null
        box.addView(ui.button("Pagar com Pix (aprovação na hora)", color = MP_GREEN) {
            chooser?.dismiss()
            startCheckout(productId, planTitle, "pix", appliedCouponCode)
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(14)
        })
        box.addView(ui.text("Gera QR Code e código Pix copia e cola aqui dentro.", 12f, ui.muted, center = true))
        box.addView(ui.button("Cartão, saldo ou boleto (Mercado Pago)", outline = true, color = PIX_COLOR) {
            chooser?.dismiss()
            startCheckout(productId, planTitle, "checkout", appliedCouponCode)
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(14)
        })
        box.addView(ui.text("Abre a tela segura do Mercado Pago no navegador.", 12f, ui.muted, center = true))

        chooser = MaterialAlertDialogBuilder(activity)
            .setTitle("Assinar $planTitle")
            .setView(ScrollView(activity).apply { addView(box) })
            .setNegativeButton("Cancelar", null)
            .create()
        dismissActiveDialog()
        activeDialog = chooser
        chooser.show()
    }

    private fun startCheckout(productId: String, planTitle: String, method: String, couponCode: String? = null) {
        if (activity.isFinishing || activity.isDestroyed) return
        val ui = AccountUi(activity)
        val loadingBox = ui.column(22).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ui.text(if (method == "pix") "Gerando seu código Pix…" else "Abrindo checkout do Mercado Pago…", 15f, ui.fg, bold = true, center = true))
            addView(ui.text("Aguarde só um instante.", 13f, ui.muted, center = true))
        }
        val loadingDialog = MaterialAlertDialogBuilder(activity)
            .setView(loadingBox)
            .setCancelable(false)
            .create()
        dismissActiveDialog()
        activeDialog = loadingDialog
        loadingDialog.show()

        scope.launch {
            val payload = JSONObject().put("productId", productId).put("method", method)
            if (!couponCode.isNullOrBlank()) {
                payload.put("couponCode", couponCode.trim().uppercase(Locale.ROOT))
            }
            val res = AccountGate.authedPost(
                appContext,
                "/v1/billing/mp/create",
                payload,
                absorbStatus = false
            )
            if (activeDialog === loadingDialog) dismissActiveDialog()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (!res.ok || res.json == null) {
                onMessage(res.message)
                return@launch
            }
            val j = res.json
            val orderId = j.optString("orderId")
            if (orderId.isBlank()) {
                onMessage("Não foi possível iniciar o pagamento. Tente novamente.")
                return@launch
            }
            savePendingOrder(orderId, planTitle)
            if (method == "pix") {
                showPixDialog(
                    orderId = orderId,
                    planTitle = planTitle,
                    amount = j.optDouble("amount", 0.0),
                    copiaECola = j.optString("pixCopiaECola"),
                    qrBase64 = j.optString("pixQrCodeBase64"),
                    expiresAtMs = j.optLong("expiresAt", System.currentTimeMillis() + 30 * 60_000L)
                )
            } else {
                val url = j.optString("checkoutUrl")
                if (url.isBlank()) {
                    onMessage("Não foi possível abrir o link do Mercado Pago.")
                    return@launch
                }
                openBrowserCheckout(url)
                showBrowserWaitingDialog(orderId, planTitle, url)
            }
        }
    }

    private fun showPixDialog(
        orderId: String,
        planTitle: String,
        amount: Double,
        copiaECola: String,
        qrBase64: String,
        expiresAtMs: Long
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val ui = AccountUi(activity)
        val box = ui.column(20).apply { gravity = Gravity.CENTER_HORIZONTAL }
        val amountTxt = if (amount > 0.0) AccountUi.money(amount) else ""
        box.addView(ui.text("Escaneie o QR Code ou copie o código Pix para pagar $amountTxt no app do seu banco.", 13.5f, ui.muted, center = true))

        val qrBitmap = runCatching {
            if (qrBase64.isBlank()) null
            else Base64.decode(qrBase64, Base64.DEFAULT).let { bytes ->
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        }.getOrNull()

        if (qrBitmap != null) {
            val qrCard = LinearLayout(activity).apply {
                setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = ui.dp(18).toFloat()
                    setColor(Color.WHITE)
                    setStroke(ui.dp(1), ui.line)
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ui.dp(12)
                    bottomMargin = ui.dp(10)
                }
                addView(ImageView(activity).apply {
                    setImageBitmap(qrBitmap)
                    layoutParams = LinearLayout.LayoutParams(ui.dp(200), ui.dp(200))
                })
            }
            box.addView(qrCard)
        }

        val statusTv = TextView(activity).apply {
            textSize = 13f
            typeface = ui.fontSemiBold
            setTextColor(ui.blue)
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(4), 0, ui.dp(6))
        }
        box.addView(statusTv)

        val copyBtn = ui.button("Copiar código Pix", color = MP_GREEN) {}
        copyBtn.setOnClickListener {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Pix Ligeirinho", copiaECola))
            copyBtn.text = "Código Pix copiado ✓"
            onMessage("Código Pix copiado! Abra o app do seu banco e escolha Pix Copia e Cola.")
        }
        box.addView(copyBtn)

        val checkBtn = ui.button("Já paguei — verificar agora", outline = true) {}
        box.addView(checkBtn)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Pix · $planTitle")
            .setView(ScrollView(activity).apply { addView(box) })
            .setNegativeButton("Fechar", null)
            .create()

        checkBtn.setOnClickListener {
            checkBtn.isEnabled = false
            checkBtn.text = "Conferindo pagamento…"
            scope.launch {
                val st = queryOrderStatus(orderId)
                checkBtn.isEnabled = true
                checkBtn.text = "Já paguei — verificar agora"
                handleOrderCheckResult(st, planTitle, dialog, explicitCheck = true)
            }
        }

        pollJob?.cancel()
        pollJob = scope.launch {
            var tick = 0
            while (isActive && dialog.isShowing) {
                val remSec = ((expiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                val mm = remSec / 60L
                val ss = remSec % 60L
                statusTv.text = if (remSec > 0L) {
                    String.format(PT_BR, "Aguardando pagamento · expira em %02d:%02d", mm, ss)
                } else {
                    "Este Pix expirou. Feche e gere um novo código."
                }
                if (remSec <= 0L) {
                    statusTv.setTextColor(ui.red)
                    clearPendingOrder()
                    break
                }
                if (tick % 4 == 3) {
                    val st = queryOrderStatus(orderId)
                    if (st == "APPROVED" || st == "REJECTED" || st == "EXPIRED") {
                        handleOrderCheckResult(st, planTitle, dialog, explicitCheck = false)
                        break
                    }
                }
                tick++
                delay(1_000L)
            }
        }
        dialog.setOnDismissListener {
            pollJob?.cancel()
            pollJob = null
            if (activeDialog === dialog) activeDialog = null
        }
        dismissActiveDialog()
        activeDialog = dialog
        dialog.show()
    }

    private fun showBrowserWaitingDialog(orderId: String, planTitle: String, checkoutUrl: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val ui = AccountUi(activity)
        val box = ui.column(20)
        box.addView(
            ui.text(
                "Finalize o pagamento no navegador seguro do Mercado Pago e volte aqui. " +
                    "O plano libera assim que o pagamento for aprovado.",
                14f,
                ui.muted
            )
        )
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Aguardando Mercado Pago")
            .setView(ScrollView(activity).apply { addView(box) })
            .setNegativeButton("Fechar", null)
            .create()

        val verifyBtn = ui.button("Já paguei — verificar agora", color = MP_GREEN) {}
        verifyBtn.setOnClickListener {
            verifyBtn.isEnabled = false
            verifyBtn.text = "Conferindo pagamento…"
            scope.launch {
                val st = queryOrderStatus(orderId)
                verifyBtn.isEnabled = true
                verifyBtn.text = "Já paguei — verificar agora"
                handleOrderCheckResult(st, planTitle, dialog, explicitCheck = true)
            }
        }
        box.addView(verifyBtn)
        box.addView(ui.button("Abrir link novamente", outline = true) { openBrowserCheckout(checkoutUrl) })

        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        dismissActiveDialog()
        activeDialog = dialog
        dialog.show()
    }

    private suspend fun queryOrderStatus(orderId: String): String {
        val res = AccountGate.authedPost(
            appContext,
            "/v1/billing/mp/status",
            JSONObject().put("orderId", orderId),
            absorbStatus = true
        )
        return if (res.ok) res.json?.optString("orderStatus").orEmpty().uppercase(Locale.ROOT) else "ERROR"
    }

    private fun handleOrderCheckResult(
        status: String,
        planTitle: String,
        dialog: AlertDialog,
        explicitCheck: Boolean
    ) {
        when (status) {
            "APPROVED" -> {
                clearPendingOrder()
                runCatching { if (dialog.isShowing) dialog.dismiss() }
                onMessage("Pagamento confirmado! Seu plano $planTitle já está ativo.")
                onStateChanged()
            }
            "REJECTED" -> {
                clearPendingOrder()
                runCatching { if (dialog.isShowing) dialog.dismiss() }
                onMessage("O pagamento foi recusado ou cancelado. Tente outra forma de pagamento.")
            }
            "EXPIRED" -> {
                clearPendingOrder()
                onMessage("Esse pedido expirou. Gere um novo pagamento para continuar.")
            }
            else -> if (explicitCheck) {
                onMessage("Ainda aguardando confirmação do Mercado Pago. Tente de novo em alguns segundos.")
            }
        }
    }

    private fun openBrowserCheckout(url: String) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        }.onFailure {
            onMessage("Não consegui abrir o navegador neste celular.")
        }
    }

    private fun savePendingOrder(orderId: String, planTitle: String) {
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_ORDER_ID, orderId)
            putString(KEY_PLAN_TITLE, planTitle)
            putLong(KEY_CREATED_AT, System.currentTimeMillis())
        }
    }

    private fun readPendingOrder(): Pair<String, String>? {
        val p = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = p.getString(KEY_ORDER_ID, null)?.takeIf { it.isNotBlank() } ?: return null
        val createdAt = p.getLong(KEY_CREATED_AT, 0L)
        if (createdAt > 0L && System.currentTimeMillis() - createdAt > ORDER_TTL_MS) {
            clearPendingOrder()
            return null
        }
        val title = p.getString(KEY_PLAN_TITLE, null).orEmpty().ifBlank { "Ligeirinho" }
        return id to title
    }

    private fun clearPendingOrder() {
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { clear() }
    }

    private fun dismissActiveDialog() {
        runCatching {
            activeDialog?.let { if (it.isShowing) it.dismiss() }
        }
        activeDialog = null
    }

    fun close() {
        pollJob?.cancel()
        pollJob = null
        dismissActiveDialog()
    }
}
