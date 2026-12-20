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
        val channel = if (BuildConfig.IS_PLAY) "play" else "sideload"
        val r = ServerApi.get("/v1/app-config?v=${BuildConfig.VERSION_CODE}&channel=$channel")
        val days = r.json?.optJSONObject("pricing")?.optInt("trialDays", 0) ?: 0
        if (r.ok && days > 0) {
            savePublicTrialDays(context, days)
            days
        } else {
            trialDays(context)
        }
    }

    fun baseBody(context: Context): JSONObject {
        val channel = if (BuildConfig.IS_PLAY) "play" else "sideload"
        return JSONObject()
            .put("deviceId", DeviceIdentity.id(context))
            .put("deviceModel", DeviceIdentity.model())
            .put("appVersion", BuildConfig.VERSION_CODE)
            .put("cert", DeviceIdentity.signingCert(context))
            .put("dist", channel)
            .put("channel", channel)
    }

    private fun attachReferral(context: Context, body: JSONObject, refCode: String?, refSource: String?): Boolean {
        val explicit = ReferralPrefs.sanitizeCode(refCode)
        val pending = if (explicit.isEmpty()) ReferralPrefs.pendingCode(context).orEmpty() else ""
        val code = explicit.ifEmpty { pending }
        if (code.isEmpty()) return false
        val src = refSource?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (explicit.isNotEmpty()) "manual" else (ReferralPrefs.pendingSource(context) ?: "play_referrer")
        body.put("refCode", code)
        body.put("refSource", src)
        return true
    }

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
            val hasNewSession = r.json.optString("session").isNotBlank()
            r.json.optString("session").takeIf { it.isNotBlank() }?.let {
                if (store.session != it) UsageTelemetry.clearLocal(context)
                store.session = it
            }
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
            val app = context.applicationContext
            if (hasSession(app)) {
                com.ligeirinho.filtrocorridas.push.PushRegistrar.syncIfNeeded(app, force = hasNewSession)
            }
            val parsed = parseState(r.json, null)
            if (parsed.status == "trial") {
                val days = r.json.optInt("trialDays", 0)
                com.ligeirinho.filtrocorridas.analytics.AppAnalytics.logStartTrialOnce(app, trialDays = days)
            }
            return parsed
        }
        if (r.httpCode in 400..499) {
            val fatal = r.code in setOf("SESSION_INVALID", "ACCOUNT_BLOCKED", "DEVICE_BLOCKED", "OTHER_DEVICE", "APP_MODIFIED")
            if (fatal) {
                store.license = null
                cachedToken = null
                cachedLicense = null
                if (r.code == "SESSION_INVALID" || r.code == "OTHER_DEVICE") {
                    store.session = null
                    com.ligeirinho.filtrocorridas.push.PushRegistrar.clearSyncState(context.applicationContext)
                }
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
    suspend fun loginWithPassword(context: Context, email: String, password: String): Result {
        val r = call(context, "/v1/auth/login", baseBody(context).put("email", email.trim()).put("password", password))
        if (r.ok && !r.needVerify) {
            com.ligeirinho.filtrocorridas.analytics.AppAnalytics.onAuthSuccess(
                context = context,
                method = com.ligeirinho.filtrocorridas.analytics.AppAnalytics.METHOD_EMAIL,
                isNewAccount = r.trialGranted,
                trialActive = r.trialGranted || r.state?.status == "trial",
                trialDays = r.trialDays
            )
        }
        return r
    }

    suspend fun register(
        context: Context,
        email: String,
        password: String,
        profile: Profile,
        refCode: String? = null,
        refSource: String? = null
    ): Result {
        val body = profile.into(baseBody(context)).put("email", email.trim()).put("password", password)
        val hadRef = attachReferral(context, body, refCode, refSource)
        val r = call(context, "/v1/auth/register", body)
        if (r.ok && hadRef) ReferralPrefs.clearPending(context)
        if (r.ok && !r.needVerify) {
            com.ligeirinho.filtrocorridas.analytics.AppAnalytics.onAuthSuccess(
                context = context,
                method = com.ligeirinho.filtrocorridas.analytics.AppAnalytics.METHOD_EMAIL,
                isNewAccount = true,
                trialActive = r.trialGranted || r.state?.status == "trial",
                trialDays = r.trialDays
            )
        }
        return r
    }

    suspend fun verifyEmail(context: Context, email: String, code: String): Result {
        val r = call(context, "/v1/auth/verify", baseBody(context).put("email", email.trim()).put("code", code.trim()))
        if (r.ok) {
            com.ligeirinho.filtrocorridas.analytics.AppAnalytics.onAuthSuccess(
                context = context,
                method = com.ligeirinho.filtrocorridas.analytics.AppAnalytics.METHOD_EMAIL,
                isNewAccount = true,
                trialActive = r.trialGranted || r.state?.status == "trial",
                trialDays = r.trialDays
            )
        }
        return r
    }

    suspend fun resendCode(context: Context, email: String, reset: Boolean) =
        call(context, "/v1/auth/resend", baseBody(context).put("email", email.trim()).put("purpose", if (reset) "reset" else "verify"))

    suspend fun forgotPassword(context: Context, email: String) =
        call(context, "/v1/auth/forgot", baseBody(context).put("email", email.trim()))

    suspend fun resetPassword(context: Context, email: String, code: String, password: String) =
        call(context, "/v1/auth/reset", baseBody(context).put("email", email.trim()).put("code", code.trim()).put("password", password))

    suspend fun loginWithGoogle(
        context: Context,
        idToken: String,
        refCode: String? = null,
        refSource: String? = null
    ): Result {
        val body = baseBody(context).put("idToken", idToken)
        val hadRef = attachReferral(context, body, refCode, refSource)
        val r = call(context, "/v1/auth/google", body)
        if (r.ok && hadRef) ReferralPrefs.clearPending(context)
        if (r.ok) {
            com.ligeirinho.filtrocorridas.analytics.AppAnalytics.onAuthSuccess(
                context = context,
                method = com.ligeirinho.filtrocorridas.analytics.AppAnalytics.METHOD_GOOGLE,
                isNewAccount = r.trialGranted,
                trialActive = r.trialGranted || r.state?.status == "trial",
                trialDays = r.trialDays
            )
        }
        return r
    }

    suspend fun loginWithCode(
        context: Context,
        code: String,
        refCode: String? = null,
        refSource: String? = null
    ): Result {
        val body = baseBody(context).put("code", code.trim())
        val hadRef = attachReferral(context, body, refCode, refSource)
        val r = call(context, "/v1/auth/code", body)
        if (r.ok && hadRef) ReferralPrefs.clearPending(context)
        if (r.ok) {
            com.ligeirinho.filtrocorridas.analytics.AppAnalytics.onAuthSuccess(
                context = context,
                method = com.ligeirinho.filtrocorridas.analytics.AppAnalytics.METHOD_CODE,
                isNewAccount = r.trialGranted,
                trialActive = r.trialGranted || r.state?.status == "trial",
                trialDays = r.trialDays
            )
        }
        return r
    }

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
    /** Renova a licenca. Sem internet: mantem a atual ate ela vencer, preservando a mensagem de erro em st.message. */
    suspend fun refresh(context: Context): AccountState? = withContext(Dispatchers.IO) {
        val body = withSession(context) ?: return@withContext null
        val st = absorb(context, ServerApi.post("/v1/license", body))
        // Comandos do painel (limpar ganhos, pedir registros...) rodam aqui, logo depois de conferir
        if (!st?.commands.isNullOrEmpty()) suspendRunCatching { CommandRunner.runPending(context, st) }
        st ?: state(context)
    }

    /** Formata a linha de log da renovacao distinguindo resposta real do servidor de cache local em falha de rede. */
    internal fun formatLicenseRefreshLog(st: AccountState?): String {
        if (st == null) return "[CONTA] Licença sem resposta do servidor (sem cache local)"
        val msg = st.message?.trim().orEmpty()
        val isLocalFallback = msg.isNotEmpty() &&
            msg != st.maintenance.trim() &&
            (st.status == "active" || st.status == "trial")
        return if (isLocalFallback) {
            "[CONTA] Falha ao conferir licença no servidor ($msg) — mantendo cache local: ${st.status}"
        } else {
            "[CONTA] Licença conferida no servidor: ${st.status}${msg.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""}"
        }
    }

    suspend fun redeemCoupon(context: Context, code: String): Result {
        val body = withSession(context) ?: return Result(false, null, "Faça login primeiro")
        return call(context, "/v1/coupon/redeem", body.put("code", code.trim()))
    }

    suspend fun verifyPurchase(context: Context, purchaseToken: String, productId: String): Result {
        val body = withSession(context) ?: return Result(false, null, "Faça login primeiro")
        return call(context, "/v1/billing/verify", body.put("purchaseToken", purchaseToken).put("productId", productId))
    }

    data class TrafficRouteResult(
        val route: com.ligeirinho.filtrocorridas.engine.TrafficCheck.Route?,
        val quotaExceeded: Boolean = false,
        val errorLabel: String? = null
    )

    /** Transito pelo servidor com motivo detalhado (distingue 429 cota diaria de falha de rede/servidor). */
    fun trafficRouteDetailed(
        context: Context,
        driver: Pair<Double, Double>,
        pickup: Pair<Double, Double>,
        dropoff: Pair<Double, Double>,
        timeoutMs: Int,
        car: Boolean = false
    ): TrafficRouteResult {
        val session = AccountStore(context).session ?: return TrafficRouteResult(null, errorLabel = "sem sessão")
        fun arr(p: Pair<Double, Double>) = org.json.JSONArray().put(p.first).put(p.second)
        val r = ServerApi.post(
            "/v1/traffic",
            JSONObject().put("session", session).put("driver", arr(driver)).put("pickup", arr(pickup)).put("dropoff", arr(dropoff))
                .put("mode", if (car) "car" else "moto").put("cert", DeviceIdentity.signingCert(context)),
            timeoutMs
        )
        if (!r.ok) {
            if (r.httpCode == 429 || r.code.equals("QUOTA", ignoreCase = true)) {
                return TrafficRouteResult(null, quotaExceeded = true, errorLabel = "limite diário de rotas atingido (429)")
            }
            val label = when {
                r.httpCode == 0 -> "sem conexão/timeout"
                r.httpCode == 401 || r.httpCode == 403 -> "sessão/licença (${r.httpCode})"
                else -> "servidor respondeu ${r.httpCode}"
            }
            return TrafficRouteResult(null, errorLabel = label)
        }
        val j = r.json ?: return TrafficRouteResult(null, errorLabel = "resposta vazia")
        val minutes = j.optDouble("minutes").takeIf { !it.isNaN() }
            ?: return TrafficRouteResult(null, errorLabel = "sem minutos na resposta")
        fun km(k: String) = if (j.isNull(k)) null else j.optDouble(k).takeIf { !it.isNaN() }?.div(1000.0)
        fun path(k: String): List<Pair<Double, Double>> {
            val arr = j.optJSONArray(k) ?: return emptyList()
            val out = ArrayList<Pair<Double, Double>>(arr.length())
            for (i in 0 until arr.length()) {
                val pt = arr.optJSONArray(i) ?: continue
                if (pt.length() >= 2) {
                    val lat = pt.optDouble(0)
                    val lng = pt.optDouble(1)
                    if (!lat.isNaN() && !lng.isNaN()) out += lat to lng
                }
            }
            return out
        }
        return TrafficRouteResult(
            route = com.ligeirinho.filtrocorridas.engine.TrafficCheck.Route(
                minutes = minutes,
                pickupKm = km("pickupMeters"),
                rideKm = km("rideMeters"),
                pickupPath = path("pickupPath"),
                ridePath = path("ridePath")
            )
        )
    }

    /** Transito pelo servidor (a chave da AWS fica so no servidor). Devolve minutos ou null. */
    fun trafficRoute(
        context: Context,
        driver: Pair<Double, Double>,
        pickup: Pair<Double, Double>,
        dropoff: Pair<Double, Double>,
        timeoutMs: Int,
        car: Boolean = false
    ): com.ligeirinho.filtrocorridas.engine.TrafficCheck.Route? =
        trafficRouteDetailed(context, driver, pickup, dropoff, timeoutMs, car).route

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
        val topSource = r.json.optString("source").takeIf { it.isNotBlank() }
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
                    lat, lng, s("street"), s("number"), s("district"), s("subDistrict"),
                    s("locality"), s("region"), s("type"), bbox, s("title"),
                    source = s("src") ?: topSource
                )
            )
        }
        return out
    }

    /**
     * Resgate hibrido de OCR via Amazon Nova Micro (Bedrock) no servidor.
     * So e chamado quando o parser local detecta texto baguncado, sem numero ou com vazamento de mapa.
     * Devolve null silenciosamente se offline/sem sessao/cota/timeout.
     */
    fun aiParseOffer(
        context: Context,
        lines: List<String>,
        appSource: String,
        hintCity: String = "Rio de Janeiro",
        timeoutMs: Int = 3000
    ): com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer.AiOfferResult? {
        val session = AccountStore(context).session ?: return null
        if (lines.isEmpty()) return null
        val arr = org.json.JSONArray()
        lines.take(20).forEach { arr.put(it) }
        val r = ServerApi.post(
            "/v1/ai-parse",
            JSONObject()
                .put("session", session)
                .put("app", appSource)
                .put("hintCity", hintCity)
                .put("lines", arr)
                .put("cert", DeviceIdentity.signingCert(context)),
            timeoutMs
        )
        if (!r.ok) return null
        val j = r.json ?: return null
        fun parseLeg(key: String): com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer.AiLegResult {
            val o = j.optJSONObject(key) ?: return com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer.AiLegResult()
            return com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer.AiLegResult(
                poi = o.optString("poi").trim(),
                street = o.optString("street").trim(),
                number = o.optString("number").trim(),
                bairro = o.optString("bairro").trim(),
                city = o.optString("city").trim(),
                assembled = o.optString("assembled").trim()
            )
        }
        return com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer.AiOfferResult(
            pickup = parseLeg("pickup"),
            dropoff = parseLeg("dropoff"),
            model = j.optString("model"),
            latencyMs = j.optLong("latencyMs", 0L),
            inputTokens = j.optInt("inputTokens", 0),
            outputTokens = j.optInt("outputTokens", 0),
            cached = j.opt("cached") != null && j.opt("cached") != false && j.optString("cached") != "false"
        )
    }

    /** Conta tem acesso aos recursos exclusivos do Plano Profissional (Pro / Trimestral / Anual / Vitalicio / Admin). */
    fun isPro(context: Context): Boolean {
        val st = state(context) ?: return false
        if (st.isAdmin) return true
        if (st.status != "active") return false
        val p = st.plan.orEmpty().lowercase()
        return p == PlanProducts.PRODUCT_PRO ||
            p == "plano_profissional" ||
            p == PlanProducts.PRODUCT_QUARTERLY ||
            p == "plano_anual" ||
            p == "vitalicio"
    }

    /** Comando por voz: liberado no teste gratis de 7 dias e depois exclusivo do Plano Profissional. */
    fun canUseVoice(context: Context): Boolean {
        if (isPro(context)) return true
        return state(context)?.status == "trial"
    }

    data class VoiceModelSpec(
        val version: String,
        val url: String,
        val sha256: String,
        val sizeBytes: Long
    )

    /** Pede ao servidor o link temporario do pacote de voz offline PT-BR (teste gratis 7 dias + Profissional). */
    suspend fun fetchVoiceModelSpec(context: Context): Pair<VoiceModelSpec?, String?> = withContext(Dispatchers.IO) {
        val body = withSession(context) ?: return@withContext null to "Faça login primeiro"
        val r = ServerApi.post("/v1/voice-model", body, timeoutMs = 10_000)
        val j = r.json
        if (!r.ok || j == null || !j.optBoolean("ok", false)) {
            return@withContext null to (r.message ?: "Recurso exclusivo do plano Profissional")
        }
        val url = j.optString("url").trim()
        if (url.isEmpty()) return@withContext null to "Link do pacote de voz indisponível"
        VoiceModelSpec(
            version = j.optString("version", "vosk-pt-0.3"),
            url = url,
            sha256 = j.optString("sha256").trim().lowercase(),
            sizeBytes = j.optLong("sizeBytes", 0L)
        ) to null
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

    /** Exclui a propria conta no servidor (exigencia da Play Store / LGPD) e limpa TODOS os dados locais do usuario. */
    suspend fun deleteAccount(context: Context): Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val body = withSession(app) ?: return@withContext Result(false, null, "Faça login primeiro")
        val r = ServerApi.post("/v1/account/delete", body)
        if (r.ok) {
            AccountStore(app).clear()
            SyncManager.clearSyncState(app)
            com.ligeirinho.filtrocorridas.push.PushRegistrar.clearSyncState(app)
            runCatching { com.ligeirinho.filtrocorridas.storage.EarningsStore.get(app).clearAll() }
            runCatching { com.ligeirinho.filtrocorridas.storage.ConfigRepository(app).clearAllRideScreenshots() }
            runCatching { com.ligeirinho.filtrocorridas.storage.ConfigRepository.clearLogs(app) }
            runCatching { com.ligeirinho.filtrocorridas.platforms.PlatformReaderSettings.clearAll(app) }
            runCatching { com.ligeirinho.filtrocorridas.platforms.PlatformRulesStore.clearAll(app) }
            runCatching { UsageTelemetry.clearLocal(app) }
            val prefsToClear = listOf(
                "uber_area_filter_prefs",
                "mp_checkout",
                "comandos",
                "diagnostico",
                "earnings_panel",
                "avisos",
                ReferralPrefs.PREFS_NAME,
                com.ligeirinho.filtrocorridas.push.PushRegistrar.PREFS_NAME,
                com.ligeirinho.filtrocorridas.platforms.PlatformReaderSettings.PREFS_NAME,
                com.ligeirinho.filtrocorridas.platforms.PlatformReaderSettings.LEGACY_PREFS_NAME,
                com.ligeirinho.filtrocorridas.platforms.PlatformRulesStore.PREFS_NAME,
                UsageTelemetry.PREFS_NAME
            )
            prefsToClear.forEach { name ->
                runCatching { app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit() }
            }
            com.ligeirinho.filtrocorridas.storage.ConfigRepository.invalidateCache()
        }
        Result(r.ok, null, if (r.ok) null else r.message, r.code)
    }

    @Volatile
    internal var logoutUnregisterDispatcher: ((JSONObject) -> Unit)? = null

    internal fun buildPushUnregisterPayload(
        session: String?,
        deviceId: String,
        deviceModel: String = DeviceIdentity.model(),
        appVersion: Int = BuildConfig.VERSION_CODE,
        cert: String = "",
        dist: String = if (BuildConfig.IS_PLAY) "play" else "sideload"
    ): JSONObject? {
        val cleanSession = session?.trim().orEmpty()
        val cleanDeviceId = deviceId.trim()
        if (cleanSession.isEmpty() || cleanDeviceId.isEmpty()) return null
        return JSONObject()
            .put("session", cleanSession)
            .put("deviceId", cleanDeviceId)
            .put("deviceModel", deviceModel)
            .put("appVersion", appVersion)
            .put("cert", cert)
            .put("dist", dist)
    }

    private fun dispatchPushUnregister(body: JSONObject) {
        val custom = logoutUnregisterDispatcher
        if (custom != null) {
            runCatching { custom(body) }
            return
        }
        runCatching {
            Thread({
                runCatching { ServerApi.post("/v1/push/unregister", body, timeoutMs = 6_000) }
            }, "push-unregister").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun logout(context: Context) {
        val app = context.applicationContext
        val unregisterBody = runCatching {
            buildPushUnregisterPayload(
                session = AccountStore(app).session,
                deviceId = DeviceIdentity.id(app),
                cert = DeviceIdentity.signingCert(app)
            )
        }.getOrNull()
        AccountStore(app).clear()
        UsageTelemetry.clearLocal(app)
        SyncManager.clearSyncState(app)
        ReferralPrefs.clearUserCache(app)
        com.ligeirinho.filtrocorridas.push.PushRegistrar.clearSyncState(app)
        if (unregisterBody != null) {
            dispatchPushUnregister(unregisterBody)
        }
    }
}
