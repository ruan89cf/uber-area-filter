package com.ligeirinho.filtrocorridas.account

import android.content.Context
import androidx.core.content.edit
import com.ligeirinho.filtrocorridas.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.ligeirinho.filtrocorridas.util.suspendRunCatching

/**
 * Porta de entrada do app: sem licenca valida (assinada pelo servidor, deste celular, dentro do prazo)
 * nada funciona. A licenca vale ~6 h; o app renova sozinho com internet.
 */
object AccountGate {

    /** Renova quando faltar menos que isso para a licenca vencer (ou se passou 1 h da ultima conferida). */
    private const val RENEW_BEFORE_MS = 2 * 3_600_000L
    private const val RECHECK_MS = 30 * 60_000L
    private const val CLOCK_PERSIST_GAP_MS = 5 * 60_000L
    private const val PUBLIC_CFG_PREFS = "app_public_cfg"
    private const val KEY_PUBLIC_TRIAL_DAYS = "trial_days"
    private const val DEFAULT_TRIAL_DAYS = 7

    @Volatile private var cachedToken: String? = null
    @Volatile private var cachedDeviceId: String? = null
    @Volatile private var cachedLicense: License? = null
    @Volatile private var lastClockPersistAt: Long = 0L

    /** Resposta de uma acao da conta (login, cadastro, codigo...). */
    data class Result(
        val ok: Boolean,
        val state: AccountState?,
        val error: String?,
        val code: String = "",
        val email: String = "",
        val emailSent: Boolean = false,
        val needVerify: Boolean = false,
        val trialGranted: Boolean = false,
        val trialDays: Int = 0
    )

    fun isLicensed(context: Context): Boolean = license(context) != null

    fun license(context: Context): License? {
        val store = AccountStore(context)
        val token = store.license ?: run {
            cachedToken = null
            cachedLicense = null
            return null
        }
        val now = System.currentTimeMillis()
        val prevMax = store.maxSeenTimeMs
        if (now > prevMax && now - lastClockPersistAt >= CLOCK_PERSIST_GAP_MS) {
            store.maxSeenTimeMs = now
            lastClockPersistAt = now
        }
        val effectiveNow = maxOf(now, prevMax)
        val did = DeviceIdentity.id(context)
        val mem = cachedLicense
        if (mem != null && token == cachedToken && did == cachedDeviceId) {
            if (mem.exp >= effectiveNow) return mem
            cachedLicense = null
            return null
        }
        val verified = LicenseVerifier.verify(token, did, effectiveNow)
        cachedToken = token
        cachedDeviceId = did
        cachedLicense = verified
        return verified
    }

    fun hasSession(context: Context): Boolean = !AccountStore(context).session.isNullOrBlank()

    fun session(context: Context): String? = AccountStore(context).session

    fun needsRefresh(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val store = AccountStore(context)
        val lic = license(context) ?: return true
        // Tambem reconfere se o relogio do aparelho foi atrasado
        return lic.exp - now < RENEW_BEFORE_MS ||
            now - store.lastRefreshAt > RECHECK_MS ||
            now < store.lastRefreshAt - 60_000L
    }

    fun state(context: Context): AccountState? =
        AccountStore(context).stateJson?.let { runCatching { parseState(JSONObject(it), null) }.getOrNull() }

    /** Dias de teste gratis configurados no servidor (cacheado fora da sessao para aparecer no login/cadastro). */
    fun trialDays(context: Context): Int {
        val prefs = context.applicationContext.getSharedPreferences(PUBLIC_CFG_PREFS, Context.MODE_PRIVATE)
        val cached = prefs.getInt(KEY_PUBLIC_TRIAL_DAYS, 0)
        if (cached > 0) return cached
        return state(context)?.trialDays?.takeIf { it > 0 } ?: DEFAULT_TRIAL_DAYS
    }

    fun trialDaysLabel(days: Int): String {
        val d = days.coerceAtLeast(1)
        return if (d == 1) "1 dia" else "$d dias"
    }

    fun trialDaysFreeLabel(days: Int): String {
        val d = days.coerceAtLeast(1)
        return if (d == 1) "1 dia grátis" else "$d dias grátis"
    }

    private fun savePublicTrialDays(context: Context, days: Int) {
        if (days <= 0) return
        context.applicationContext
            .getSharedPreferences(PUBLIC_CFG_PREFS, Context.MODE_PRIVATE)
            .edit { putInt(KEY_PUBLIC_TRIAL_DAYS, days) }
    }

    /** Busca o numero atual de dias gratis no endpoint publico (/v1/app-config), mesmo antes do login. */
    suspend fun fetchPublicTrialDays(context: Context): Int = withContext(Dispatchers.IO) {
        val r = ServerApi.get("/v1/app-config?v=${BuildConfig.VERSION_CODE}")
        val days = r.json?.optJSONObject("pricing")?.optInt("trialDays", 0) ?: 0
        if (r.ok && days > 0) {
            savePublicTrialDays(context, days)
            days
        } else {
            trialDays(context)
        }
    }

    fun baseBody(context: Context): JSONObject = JSONObject()
        .put("deviceId", DeviceIdentity.id(context))
        .put("deviceModel", DeviceIdentity.model())
        .put("appVersion", BuildConfig.VERSION_CODE)
        .put("cert", DeviceIdentity.signingCert(context))

    private fun parseState(j: JSONObject, message: String?): AccountState {
        val up = j.optJSONObject("update")
        val acc = j.optJSONObject("account")
        val price = j.optJSONObject("pricing")
        return AccountState(
            email = acc?.optString("email").orEmpty(),
            status = j.optString("status", "none"),
            plan = j.optString("plan").takeIf { it.isNotBlank() && it != "null" },
            until = if (j.isNull("until") || !j.has("until")) null else j.optLong("until"),
            mustUpdate = up?.optBoolean("mustUpdate") == true,
            hasUpdate = up?.optBoolean("hasUpdate") == true,
            updateUrl = up?.optString("updateUrl").orEmpty(),
            updateMessage = up?.optString("message").orEmpty(),
            message = message ?: j.optString("couponMessage").takeIf { it.isNotBlank() }
                ?: j.optString("message").takeIf { it.isNotBlank() && !j.optBoolean("ok", true) }
                ?: j.optString("maintenance").takeIf { it.isNotBlank() },
            firstName = acc?.optString("firstName").orEmpty(),
            lastName = acc?.optString("lastName").orEmpty(),
            birthDate = acc?.optString("birthDate").orEmpty(),
            gender = acc?.optString("gender").orEmpty(),
            profileComplete = acc?.optBoolean("profileComplete", true) ?: true,
            hasPassword = acc?.optBoolean("hasPassword") == true,
            latestVersionCode = up?.optInt("latestVersionCode") ?: 0,
            latestVersionName = up?.optString("latestVersionName").orEmpty(),
            updateIsApk = up?.optBoolean("apk") == true,
            updateSha256 = up?.optString("sha256").orEmpty(),
            updateSize = up?.optLong("size") ?: 0L,
            priceDaily = price?.optDouble("daily")?.takeIf { !it.isNaN() && it > 0.0 } ?: 2.0,
            priceMonthly = price?.optDouble("monthly")?.takeIf { !it.isNaN() && it > 0.0 } ?: 14.9,
            priceProMonthly = price?.optDouble("proMonthly")?.takeIf { !it.isNaN() && it > 0.0 } ?: 29.9,
            priceQuarterlyMonthly = price?.optDouble("quarterlyMonthly")?.takeIf { !it.isNaN() && it > 0.0 } ?: 24.9,
            trialDays = price?.optInt("trialDays", 7) ?: 7,
            trialNote = j.optString("trialNote").orEmpty(),
            isAdmin = acc?.optBoolean("isAdmin") == true,
            noticeId = j.optJSONObject("notice")?.optString("id").orEmpty(),
            noticeText = j.optJSONObject("notice")?.optString("text").orEmpty(),
            commands = j.optJSONArray("commands")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i) }
                    .map { AccountCommand(it.optString("id"), it.optString("type"), it.optString("day")) }
            } ?: emptyList(),
            maintenance = j.optString("maintenance")
        )
    }

    /** Guarda o que o servidor mandou. Erro de conta (bloqueio, outro celular...) apaga a licenca. */
    private fun absorb(context: Context, r: ServerApi.ApiResult): AccountState? {
        val store = AccountStore(context)
        if (r.ok && r.json != null && r.json.has("status")) {
            val prev = state(context)
            val incomingEmail = r.json.optJSONObject("account")?.optString("email").orEmpty()
            if (r.json.optString("status") == "expired" &&
                r.json.optString("trialNote").isNullOrBlank() &&
                prev != null && prev.trialNote.isNotBlank() &&
                prev.email.equals(incomingEmail, ignoreCase = true)
            ) {
                r.json.put("trialNote", prev.trialNote)
            }
            r.json.optString("session").takeIf { it.isNotBlank() }?.let { store.session = it }
            val newLicense = r.json.optString("license").takeIf { it.isNotBlank() && it != "null" }
            store.license = newLicense
            cachedToken = null
            cachedLicense = null
            // Ressincroniza a ancora do relogio usando o horario real (evita trava se o relogio do aparelho pulou no futuro)
            val nowMs = System.currentTimeMillis()
            if (newLicense != null) {
                store.syncClockAnchor(nowMs)
                lastClockPersistAt = nowMs
            }
            store.lastRefreshAt = nowMs
            store.stateJson = r.json.toString()
            r.json.optJSONObject("pricing")?.optInt("trialDays", 0)?.takeIf { it > 0 }?.let {
                savePublicTrialDays(context, it)
            }
            return parseState(r.json, null)
        }
        if (r.httpCode in 400..499) {
            val fatal = r.code in setOf("SESSION_INVALID", "ACCOUNT_BLOCKED", "DEVICE_BLOCKED", "OTHER_DEVICE", "APP_MODIFIED")
            if (fatal) {
                store.license = null
                cachedToken = null
                cachedLicense = null
                if (r.code == "SESSION_INVALID" || r.code == "OTHER_DEVICE") store.session = null
                val blocked = r.code == "ACCOUNT_BLOCKED" || r.code == "DEVICE_BLOCKED" || r.code == "APP_MODIFIED"
                val st = AccountState("", if (blocked) "blocked" else "none", null, null, false, false, "", "", r.message)
                store.stateJson = JSONObject().put("ok", false).put("status", st.status).put("message", r.message).toString()
                return st
            }
        }
        return state(context)?.copy(message = r.message)
    }

    private fun result(context: Context, r: ServerApi.ApiResult): Result {
        val st = absorb(context, r)
        val j = r.json
        return Result(
            ok = r.ok,
            state = st,
            error = if (r.ok) null else r.message,
            code = r.code,
            email = j?.optString("email").orEmpty(),
            emailSent = j?.optBoolean("emailSent") == true,
            needVerify = j?.optBoolean("needVerify") == true,
            trialGranted = j?.optBoolean("trialGranted") == true,
            trialDays = j?.optInt("trialDays") ?: 0
        )
    }

    private suspend fun call(context: Context, path: String, body: JSONObject): Result = withContext(Dispatchers.IO) {
        result(context, ServerApi.post(path, body))
    }

    private fun withSession(context: Context): JSONObject? =
        AccountStore(context).session?.let { baseBody(context).put("session", it) }

    /** Chamada autenticada generica ao servidor (usada por modulos especificos de cada variante). */
    suspend fun authedPost(
        context: Context,
        path: String,
        extra: JSONObject = JSONObject(),
        absorbStatus: Boolean = false,
        timeoutMs: Int = 15_000
    ): ServerApi.ApiResult = withContext(Dispatchers.IO) {
        val body = withSession(context)
            ?: return@withContext ServerApi.ApiResult(false, 401, JSONObject().put("message", "Faça login primeiro"))
        val keys = extra.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            body.put(k, extra.get(k))
        }
        val r = ServerApi.post(path, body, timeoutMs)
        if (absorbStatus && r.ok) absorb(context, r)
        r
    }

    // ------------------------------------------------------------------ entrar / criar conta
    suspend fun loginWithPassword(context: Context, email: String, password: String) =
        call(context, "/v1/auth/login", baseBody(context).put("email", email.trim()).put("password", password))

    suspend fun register(context: Context, email: String, password: String, profile: Profile) =
        call(context, "/v1/auth/register", profile.into(baseBody(context)).put("email", email.trim()).put("password", password))

    suspend fun verifyEmail(context: Context, email: String, code: String) =
        call(context, "/v1/auth/verify", baseBody(context).put("email", email.trim()).put("code", code.trim()))

    suspend fun resendCode(context: Context, email: String, reset: Boolean) =
        call(context, "/v1/auth/resend", baseBody(context).put("email", email.trim()).put("purpose", if (reset) "reset" else "verify"))

    suspend fun forgotPassword(context: Context, email: String) =
        call(context, "/v1/auth/forgot", baseBody(context).put("email", email.trim()))

    suspend fun resetPassword(context: Context, email: String, code: String, password: String) =
        call(context, "/v1/auth/reset", baseBody(context).put("email", email.trim()).put("code", code.trim()).put("password", password))

    suspend fun loginWithGoogle(context: Context, idToken: String) =
        call(context, "/v1/auth/google", baseBody(context).put("idToken", idToken))

    suspend fun loginWithCode(context: Context, code: String) =
        call(context, "/v1/auth/code", baseBody(context).put("code", code.trim()))

    suspend fun updateProfile(context: Context, profile: Profile): Result {
        val body = withSession(context) ?: return Result(false, null, "Faça login primeiro")
        return call(context, "/v1/profile", profile.into(body))
    }

    /** Nome, sobrenome, nascimento (aaaa-mm-dd) e genero (masculino/feminino/outro/nao_informar). */
    data class Profile(val firstName: String, val lastName: String, val birthDate: String, val gender: String) {
        fun into(j: JSONObject): JSONObject = j.put("firstName", firstName.trim()).put("lastName", lastName.trim())
            .put("birthDate", birthDate).put("gender", gender)
    }

    // ------------------------------------------------------------------ plano
    /** Renova a licenca. Sem internet: mantem a atual ate ela vencer. */
    suspend fun refresh(context: Context): AccountState? = withContext(Dispatchers.IO) {
        val body = withSession(context) ?: return@withContext null
        val st = absorb(context, ServerApi.post("/v1/license", body))
        // Comandos do painel (limpar ganhos, pedir registros...) rodam aqui, logo depois de conferir
        if (!st?.commands.isNullOrEmpty()) suspendRunCatching { CommandRunner.runPending(context, st) }
        state(context) ?: st
    }

    suspend fun redeemCoupon(context: Context, code: String): Result {
        val body = withSession(context) ?: return Result(false, null, "Faça login primeiro")
        return call(context, "/v1/coupon/redeem", body.put("code", code.trim()))
    }

    suspend fun verifyPurchase(context: Context, purchaseToken: String, productId: String): Result {
        val body = withSession(context) ?: return Result(false, null, "Faça login primeiro")
        return call(context, "/v1/billing/verify", body.put("purchaseToken", purchaseToken).put("productId", productId))
    }

    /** Transito pelo servidor (a chave da AWS fica so no servidor). Devolve minutos ou null. */
    fun trafficRoute(
        context: Context,
        driver: Pair<Double, Double>,
        pickup: Pair<Double, Double>,
        dropoff: Pair<Double, Double>,
        timeoutMs: Int,
        car: Boolean = false
    ): com.ligeirinho.filtrocorridas.engine.TrafficCheck.Route? {
        val session = AccountStore(context).session ?: return null
        fun arr(p: Pair<Double, Double>) = org.json.JSONArray().put(p.first).put(p.second)
        val r = ServerApi.post(
            "/v1/traffic",
            JSONObject().put("session", session).put("driver", arr(driver)).put("pickup", arr(pickup)).put("dropoff", arr(dropoff))
                .put("mode", if (car) "car" else "moto").put("cert", DeviceIdentity.signingCert(context)),
            timeoutMs
        )
        if (!r.ok) return null
        val j = r.json ?: return null
        val minutes = j.optDouble("minutes").takeIf { !it.isNaN() } ?: return null
        fun km(k: String) = if (j.isNull(k)) null else j.optDouble(k).takeIf { !it.isNaN() }?.div(1000.0)
        return com.ligeirinho.filtrocorridas.engine.TrafficCheck.Route(minutes, km("pickupMeters"), km("rideMeters"))
    }

    /**
     * Busca de endereco na AWS pelo servidor (reserva quando o mapa do celular nao acha a rua ou o numero).
     * Devolve null se falhou (sem login, sem rede, limite do dia) e lista vazia se a AWS nao achou nada.
     */
    fun geocode(
        context: Context,
        query: String,
        nearLat: Double,
        nearLng: Double,
        timeoutMs: Int,
        mode: String = "address"
    ): List<com.ligeirinho.filtrocorridas.engine.RemoteGeoHit>? {
        val session = AccountStore(context).session ?: return null
        val r = ServerApi.post(
            "/v1/geocode",
            JSONObject().put("session", session).put("q", query)
                .put("mode", mode)
                .put("near", org.json.JSONArray().put(nearLat).put(nearLng))
                .put("cert", DeviceIdentity.signingCert(context)),
            timeoutMs
        )
        if (!r.ok) return null
        val arr = r.json?.optJSONArray("results") ?: return null
        val out = ArrayList<com.ligeirinho.filtrocorridas.engine.RemoteGeoHit>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val lat = o.optDouble("lat")
            val lng = o.optDouble("lng")
            if (lat.isNaN() || lng.isNaN()) continue
            fun s(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }
            // [oeste, sul, leste, norte] -> caixa que a rua inteira ocupa
            val bbox = o.optJSONArray("bbox")?.takeIf { it.length() == 4 }?.let { b ->
                val w = b.optDouble(0); val so = b.optDouble(1); val e = b.optDouble(2); val n = b.optDouble(3)
                if (listOf(w, so, e, n).any { it.isNaN() }) null else com.ligeirinho.filtrocorridas.engine.GeoBox(so, w, n, e)
            }
            out.add(
                com.ligeirinho.filtrocorridas.engine.RemoteGeoHit(
                    lat, lng, s("street"), s("number"), s("district"), s("subDistrict"), s("locality"), s("region"), s("type"), bbox, s("title")
                )
            )
        }
        return out
    }

    /** Avisa o servidor que o comando foi feito (sai da fila). */
    suspend fun commandDone(context: Context, id: String, result: String): Result {
        val body = withSession(context) ?: return Result(false, null, "Faça login primeiro")
        return call(context, "/v1/command/done", body.put("id", id).put("result", result))
    }

    /** Sessao de administrador para abrir o painel dentro do app (so conta e celular do dono). */
    suspend fun adminSession(context: Context): Pair<String?, String?> = withContext(Dispatchers.IO) {
        val body = withSession(context) ?: return@withContext null to "Faça login primeiro"
        val r = ServerApi.post("/v1/admin/session", body)
        if (r.ok) r.json?.optString("session") to null else null to r.message
    }

    /** Exclui a propria conta no servidor (exigencia da Play Store / LGPD) e limpa os dados locais da sessao. */
    suspend fun deleteAccount(context: Context): Result = withContext(Dispatchers.IO) {
        val body = withSession(context) ?: return@withContext Result(false, null, "Faça login primeiro")
        val r = ServerApi.post("/v1/account/delete", body)
        if (r.ok) {
            AccountStore(context).clear()
            SyncManager.clearSyncState(context)
        }
        Result(r.ok, null, if (r.ok) null else r.message, r.code)
    }

    fun logout(context: Context) {
        AccountStore(context).clear()
        SyncManager.clearSyncState(context)
    }
}
