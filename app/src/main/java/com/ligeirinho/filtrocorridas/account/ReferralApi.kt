package com.ligeirinho.filtrocorridas.account

import android.content.Context
import com.ligeirinho.filtrocorridas.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/**
 * Cliente tipado para Indique e Ganhe, cupons de desconto no checkout (sideload) e Comunidade.
 * Toda resposta de erro nunca derruba o app e devolve mensagem amigavel.
 */
object ReferralApi {

    data class ApiResponse<T>(
        val ok: Boolean,
        val data: T?,
        val message: String,
        val code: String = ""
    )

    data class ReferralWallet(
        val availableCents: Int = 0,
        val pendingCents: Int = 0,
        val paidCents: Int = 0,
        val daysClaimed: Int = 0,
        val openPayoutId: String? = null
    )

    data class ReferralDaysOption(
        val id: String,
        val label: String,
        val days: Int,
        val plan: String,
        val costCents: Int
    )

    data class ReferralStats(
        val signups: Int = 0,
        val paid: Int = 0,
        val proCount: Int = 0,
        val conversionPct: Int = 0
    )

    data class ReferralEntry(
        val id: String,
        val buyerLabel: String,
        val status: String,
        val plan: String?,
        val commissionCents: Int,
        val createdAt: Long,
        val paidAt: Long? = null,
        val availableAt: Long? = null
    )

    data class PayoutEntry(
        val id: String,
        val amountCents: Int,
        val pixType: String,
        val pixKeyMasked: String,
        val status: String,
        val requestedAt: Long,
        val resolvedAt: Long? = null,
        val note: String = "",
        val receiptRef: String = ""
    )

    data class ReferralDashboard(
        val code: String,
        val playShareUrl: String,
        val webShareUrl: String = "",
        val commissionPct: Int = 30,
        val friendBonusDays: Int = 3,
        val minPayoutCents: Int = 2500,
        val holdDaysPlayPix: Int = 15,
        val holdDaysCard: Int = 30,
        val canClaimReferralCode: Boolean = false,
        val referredByCode: String? = null,
        val wallet: ReferralWallet = ReferralWallet(),
        val daysOptions: List<ReferralDaysOption> = emptyList(),
        val stats: ReferralStats = ReferralStats(),
        val referrals: List<ReferralEntry> = emptyList(),
        val payouts: List<PayoutEntry> = emptyList()
    )

    data class MpCouponPreview(
        val code: String,
        val discountPct: Int,
        val originalAmount: Double,
        val discountAmount: Double,
        val finalAmount: Double,
        val label: String,
        val allowReferralStack: Boolean = false,
        val productId: String = ""
    )

    data class CommunityNotice(
        val id: String,
        val title: String,
        val body: String,
        val date: String,
        val pinned: Boolean = false,
        val createdAt: Long = 0L
    )

    data class CommunityData(
        val whatsappUrl: String = "",
        val whatsappMembers: String = "",
        val telegramUrl: String = "",
        val supportUrl: String = "",
        val notices: List<CommunityNotice> = emptyList()
    )

    private fun JSONObject.str(key: String): String =
        if (!has(key) || isNull(key)) "" else optString(key).trim()

    private fun JSONObject.strOrNull(key: String): String? =
        str(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.longOrNull(key: String): Long? =
        if (!has(key) || isNull(key)) null else optLong(key, 0L).takeIf { it > 0L }

    /** Parser puro de `POST /v1/referral/me` (coberto por teste de unidade). */
    fun parseReferralDashboard(j: JSONObject): ReferralDashboard {
        val wObj = j.optJSONObject("wallet")
        val wallet = ReferralWallet(
            availableCents = wObj?.optInt("availableCents", 0) ?: 0,
            pendingCents = wObj?.optInt("pendingCents", 0) ?: 0,
            paidCents = wObj?.optInt("paidCents", 0) ?: 0,
            daysClaimed = wObj?.optInt("daysClaimed", 0) ?: 0,
            openPayoutId = wObj?.strOrNull("openPayoutId")
        )
        val sObj = j.optJSONObject("stats")
        val paidCount = sObj?.optInt("paid", 0) ?: 0
        val stats = ReferralStats(
            signups = sObj?.optInt("signups", 0) ?: 0,
            paid = paidCount,
            proCount = sObj?.optInt("proCount", paidCount) ?: 0,
            conversionPct = sObj?.optInt("conversionPct", 0) ?: 0
        )
        val daysArr = j.optJSONArray("daysOptions")
        val daysOptions = buildList {
            if (daysArr != null) {
                for (i in 0 until daysArr.length()) {
                    val o = daysArr.optJSONObject(i) ?: continue
                    val id = o.str("id")
                    if (id.isEmpty()) continue
                    add(
                        ReferralDaysOption(
                            id = id,
                            label = o.str("label").ifEmpty { "+${o.optInt("days", 0)} dias" },
                            days = o.optInt("days", 0),
                            plan = o.str("plan"),
                            costCents = o.optInt("costCents", 0)
                        )
                    )
                }
            }
        }
        val refArr = j.optJSONArray("referrals")
        val referrals = buildList {
            if (refArr != null) {
                for (i in 0 until refArr.length()) {
                    val o = refArr.optJSONObject(i) ?: continue
                    val label = o.str("buyerLabel")
                        .ifEmpty { o.str("name") }
                        .ifEmpty { o.str("email") }
                        .ifEmpty { "Motorista" }
                    add(
                        ReferralEntry(
                            id = o.str("id"),
                            buyerLabel = label,
                            status = o.str("status").ifEmpty { "signup" },
                            plan = o.strOrNull("plan"),
                            commissionCents = o.optInt("commissionCents", o.optInt("amountCents", 0)),
                            createdAt = o.optLong("createdAt", 0L),
                            paidAt = o.longOrNull("paidAt"),
                            availableAt = o.longOrNull("availableAt")
                        )
                    )
                }
            }
        }
        val payArr = j.optJSONArray("payouts")
        val payouts = buildList {
            if (payArr != null) {
                for (i in 0 until payArr.length()) {
                    val o = payArr.optJSONObject(i) ?: continue
                    add(parsePayoutEntry(o))
                }
            }
        }
        return ReferralDashboard(
            code = j.str("code"),
            playShareUrl = j.str("playShareUrl"),
            webShareUrl = j.str("webShareUrl"),
            commissionPct = j.optInt("commissionPct", 30),
            friendBonusDays = j.optInt("friendBonusDays", 3),
            minPayoutCents = j.optInt("minPayoutCents", 2500),
            holdDaysPlayPix = j.optInt("holdDaysPlayPix", 15),
            holdDaysCard = j.optInt("holdDaysCard", 30),
            canClaimReferralCode = j.optBoolean("canClaimReferralCode", false),
            referredByCode = j.strOrNull("referredByCode"),
            wallet = wallet,
            daysOptions = daysOptions,
            stats = stats,
            referrals = referrals,
            payouts = payouts
        )
    }

    fun parsePayoutEntry(o: JSONObject): PayoutEntry = PayoutEntry(
        id = o.str("id").ifEmpty { o.str("payoutId") },
        amountCents = o.optInt("amountCents", 0),
        pixType = o.str("pixType"),
        pixKeyMasked = o.str("pixKeyMasked").ifEmpty { o.str("pixKey") },
        status = o.str("status").ifEmpty { "requested" },
        requestedAt = o.optLong("requestedAt", o.optLong("createdAt", 0L)),
        resolvedAt = o.longOrNull("resolvedAt") ?: o.longOrNull("paidAt"),
        note = o.str("note"),
        receiptRef = o.str("receiptRef")
    )

    /** Parser puro de `POST /v1/billing/mp/preview`. */
    fun parseMpCouponPreview(j: JSONObject): MpCouponPreview = MpCouponPreview(
        code = j.str("code"),
        discountPct = j.optInt("discountPct", 0),
        originalAmount = j.optDouble("originalAmount", 0.0).takeIf { !it.isNaN() } ?: 0.0,
        discountAmount = j.optDouble("discountAmount", 0.0).takeIf { !it.isNaN() } ?: 0.0,
        finalAmount = j.optDouble("finalAmount", 0.0).takeIf { !it.isNaN() } ?: 0.0,
        label = j.str("label"),
        allowReferralStack = j.optBoolean("allowReferralStack", false),
        productId = j.str("productId")
    )

    /** Parser puro de `GET /v1/community`. */
    fun parseCommunityData(j: JSONObject): CommunityData {
        val arr = j.optJSONArray("notices")
        val notices = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.str("title")
                    val body = o.str("body")
                    if (title.isEmpty() && body.isEmpty()) continue
                    add(
                        CommunityNotice(
                            id = o.str("id"),
                            title = title,
                            body = body,
                            date = o.str("date"),
                            pinned = o.optBoolean("pinned", false),
                            createdAt = o.optLong("createdAt", 0L)
                        )
                    )
                }
            }
        }.sortedWith(compareByDescending<CommunityNotice> { it.pinned }.thenByDescending { it.createdAt })
        return CommunityData(
            whatsappUrl = j.str("whatsappUrl"),
            whatsappMembers = j.str("whatsappMembers"),
            telegramUrl = j.str("telegramUrl"),
            supportUrl = j.str("supportUrl"),
            notices = notices
        )
    }

    suspend fun fetchReferralMe(context: Context): ApiResponse<ReferralDashboard> {
        val r = AccountGate.authedPost(context, "/v1/referral/me")
        val j = r.json
        if (!r.ok || j == null) {
            return ApiResponse(false, null, r.message, r.code)
        }
        val dash = parseReferralDashboard(j)
        if (dash.code.isNotEmpty()) {
            ReferralPrefs.saveMyReferral(context, dash.code, dash.playShareUrl)
        }
        return ApiResponse(true, dash, j.str("message"))
    }

    suspend fun claimReferralCode(context: Context, code: String): ApiResponse<JSONObject> {
        val clean = ReferralPrefs.sanitizeCode(code)
        if (clean.isEmpty()) {
            return ApiResponse(false, null, "Digite um código de indicação válido.", "INVALID_CODE")
        }
        val r = AccountGate.authedPost(
            context,
            "/v1/referral/claim-code",
            JSONObject().put("refCode", clean),
            absorbStatus = true
        )
        if (r.ok) {
            ReferralPrefs.clearPending(context)
            if (r.json?.str("license").isNullOrEmpty()) {
                AccountGate.refresh(context)
            }
        }
        val msg = r.json?.str("message").orEmpty().ifEmpty {
            if (r.ok) "Código aplicado! Seus dias extras já foram somados." else r.message
        }
        return ApiResponse(r.ok, r.json, msg, r.code)
    }

    suspend fun claimReferralDays(context: Context, optionId: String): ApiResponse<JSONObject> {
        val r = AccountGate.authedPost(
            context,
            "/v1/referral/claim-days",
            JSONObject().put("optionId", optionId),
            absorbStatus = true
        )
        if (r.ok) {
            if (r.json?.str("license").isNullOrEmpty()) {
                AccountGate.refresh(context)
            }
        }
        val msg = r.json?.str("message").orEmpty().ifEmpty {
            if (r.ok) "Dias grátis ativados na sua conta!" else r.message
        }
        return ApiResponse(r.ok, r.json, msg, r.code)
    }

    suspend fun requestPixPayout(
        context: Context,
        amountCents: Int,
        pixType: String,
        pixKey: String,
        holderName: String,
        cpf: String,
        idempotencyKey: String
    ): ApiResponse<PayoutEntry> {
        // Protecao rigida de conformidade Google Play
        if (BuildConfig.IS_PLAY) {
            return ApiResponse(false, null, "Indisponível nesta versão.", "PLAY_NO_PIX")
        }
        val cleanCpf = cpf.filter { it.isDigit() }
        val payload = JSONObject()
            .put("amountCents", amountCents)
            .put("pixType", pixType.trim().lowercase(Locale.ROOT))
            .put("pixKey", pixKey.trim())
            .put("holderName", holderName.trim())
            .put("cpf", cleanCpf)
            .put("idempotencyKey", idempotencyKey.trim())
        val r = AccountGate.authedPost(context, "/v1/referral/payout", payload)
        val j = r.json
        if (!r.ok || j == null) {
            return ApiResponse(false, null, r.message, r.code)
        }
        val entry = j.optJSONObject("payout")?.let(::parsePayoutEntry)
        val msg = j.str("message").ifEmpty { "Pedido de saque enviado! Assim que for pago, aparece no seu histórico." }
        return ApiResponse(true, entry, msg, r.code)
    }

    suspend fun previewMpCoupon(
        context: Context,
        planId: String,
        couponCode: String
    ): ApiResponse<MpCouponPreview> {
        val clean = couponCode.trim().uppercase(Locale.ROOT)
        if (clean.isEmpty()) {
            return ApiResponse(false, null, "Digite o código do cupom.", "EMPTY_COUPON")
        }
        val payload = JSONObject()
            .put("planId", planId)
            .put("productId", planId)
            .put("couponCode", clean)
        val r = AccountGate.authedPost(context, "/v1/billing/mp/preview", payload)
        val j = r.json
        if (!r.ok || j == null) {
            return ApiResponse(false, null, r.message, r.code)
        }
        return ApiResponse(true, parseMpCouponPreview(j), j.str("message"))
    }

    suspend fun fetchCommunity(context: Context): ApiResponse<CommunityData> = withContext(Dispatchers.IO) {
        val r = ServerApi.get("/v1/community", timeoutMs = 8_000)
        val j = r.json
        if (!r.ok || j == null) {
            return@withContext ApiResponse(false, null, r.message, r.code)
        }
        ApiResponse(true, parseCommunityData(j), j.str("message"))
    }
}
