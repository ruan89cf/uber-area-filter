package com.ligeirinho.filtrocorridas.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.ligeirinho.filtrocorridas.BuildConfig
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Gerencia canal de notificacao, token FCM e sincronizacao com `/v1/push/register`.
 * Totalmente defensivo: nunca falha nem derruba o app se `google-services.json` estiver ausente.
 */
object PushRegistrar {

    const val PREFS_NAME = "push_prefs"

    private const val KEY_SYNCED_TOKEN = "synced_token"
    private const val KEY_SYNCED_SUB = "synced_sub"
    private const val KEY_SYNCED_DIST = "synced_dist"
    private const val KEY_SYNCED_VERSION = "synced_version"
    private const val KEY_SYNCED_AT = "synced_at"
    private const val KEY_PENDING_TOKEN = "pending_token"
    private const val KEY_TOPIC_SUBSCRIBED = "topic_all_users_ok"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Garante o canal oficial de avisos/novidades (IMPORTANCE_HIGH, som e vibracao ligados). */
    fun ensureNotificationChannel(context: Context) {
        runCatching {
            val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            val channel = NotificationChannel(
                PushConfig.CHANNEL_ID,
                PushConfig.CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = PushConfig.CHANNEL_DESCRIPTION
                enableVibration(true)
                setShowBadge(true)
            }
            nm.createNotificationChannel(channel)
        }
    }

    /**
     * Sincroniza o token FCM com `/v1/push/register` em segundo plano (best-effort, nao bloqueante).
     * Nao faz nada se nao houver sessao ou se o Firebase nao estiver inicializado (ex.: build sem google-services.json).
     */
    fun syncIfNeeded(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (!AccountGate.hasSession(app)) return
        if (!isFirebaseReady(app)) {
            AppLog.throttled(
                "push:no_firebase",
                "[PUSH] Firebase indisponível neste build: registro ignorado",
                app,
                everyMs = 30 * 60_000L
            )
            return
        }

        scope.launch {
            lock.withLock {
                runCatching { performSync(app, force) }
                    .onFailure { e ->
                        AppLog.throttled(
                            "push:sync",
                            "⚠ Falha silenciosa ao sincronizar push: ${AppLog.brief(e)}",
                            app
                        )
                    }
            }
        }
    }

    /** Chamado pelo [LigeirinhoMessagingService.onNewToken] quando o FCM gera ou renova o token. */
    fun onNewToken(context: Context, token: String) {
        val app = context.applicationContext
        val clean = token.trim()
        if (!PushConfig.isValidToken(clean)) return
        savePendingToken(prefs(app), clean)
        syncIfNeeded(app, force = true)
    }

    /** Limpa estado local de sincronizacao (logout / exclusao de conta) para o proximo login registrar limpo. */
    fun clearSyncState(context: Context) {
        runCatching { clearSyncState(prefs(context)) }
    }

    private fun isFirebaseReady(app: Context): Boolean =
        runCatching { FirebaseApp.getApps(app).isNotEmpty() }.getOrDefault(false)

    private data class TokenFetchResult(val token: String?, val errorReason: String?)

    private suspend fun performSync(app: Context, force: Boolean) {
        if (!AccountGate.hasSession(app)) return
        if (!isFirebaseReady(app)) {
            AppLog.throttled(
                "push:no_firebase",
                "[PUSH] Firebase indisponível neste build: registro ignorado",
                app,
                everyMs = 30 * 60_000L
            )
            return
        }

        val p = prefs(app)
        val fetch = fetchFcmToken()
        if (fetch.errorReason != null) {
            AppLog.throttled(
                "push:token_err",
                formatTokenErrorLog(fetch.errorReason),
                app,
                everyMs = 15 * 60_000L
            )
        }
        val token = fetch.token?.takeIf { PushConfig.isValidToken(it) }
            ?: p.getString(KEY_PENDING_TOKEN, null)?.trim()?.takeIf { PushConfig.isValidToken(it) }
            ?: return

        // Assinatura no topico global (best-effort, uma vez por instalacao/token)
        if (force || !p.getBoolean(KEY_TOPIC_SUBSCRIBED, false)) {
            runCatching {
                FirebaseMessaging.getInstance()
                    .subscribeToTopic(PushConfig.TOPIC_ALL_USERS)
                    .addOnSuccessListener {
                        p.edit { putBoolean(KEY_TOPIC_SUBSCRIBED, true) }
                    }
            }
        }

        val userSub = currentUserSub(app)
        val dist = if (BuildConfig.IS_PLAY) "play" else "sideload"
        val appVersion = BuildConfig.VERSION_CODE
        if (!needsSync(p, token, userSub, dist, appVersion, force)) return

        val payload = JSONObject()
            .put("fcmToken", token)
            .put("dist", dist)
            .put("appVersion", appVersion)

        val res = AccountGate.authedPost(app, "/v1/push/register", payload, timeoutMs = 10_000)
        if (res.ok) {
            markSynced(p, token, userSub, dist, appVersion)
            AppLog.throttled(
                "push:synced:$dist:$appVersion",
                formatSyncedLog(dist, appVersion),
                app,
                everyMs = 60_000L
            )
        } else {
            AppLog.throttled(
                "push:reg_err:${res.httpCode}",
                formatRegisterErrorLog(res.httpCode, res.code),
                app,
                everyMs = 15 * 60_000L
            )
        }
    }

    private suspend fun fetchFcmToken(): TokenFetchResult {
        val result = withTimeoutOrNull(10_000L) {
            suspendCancellableCoroutine<TokenFetchResult> { cont ->
                runCatching {
                    FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                        val res = if (task.isSuccessful) {
                            val t = task.result?.trim()
                            if (t.isNullOrEmpty()) TokenFetchResult(null, "token vazio")
                            else TokenFetchResult(t, null)
                        } else {
                            val err = task.exception?.let { AppLog.brief(it) } ?: "task falhou"
                            TokenFetchResult(null, err)
                        }
                        if (cont.isActive) cont.resume(res)
                    }
                }.onFailure { e ->
                    if (cont.isActive) cont.resume(TokenFetchResult(null, AppLog.brief(e)))
                }
            }
        }
        return result ?: TokenFetchResult(null, "timeout 10s")
    }

    private fun currentUserSub(app: Context): String {
        val licSub = AccountGate.license(app)?.sub?.trim().orEmpty()
        if (licSub.isNotEmpty()) return licSub
        val email = AccountGate.state(app)?.email?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (email.isNotEmpty()) return "email:$email"
        return AccountGate.session(app)?.take(16).orEmpty()
    }

    // ------------------------------------------------------ helpers internos testaveis

    /** Formata linhas de diagnostico de push sem NUNCA incluir o token FCM. */
    internal fun formatSyncedLog(dist: String, appVersion: Int): String =
        "[PUSH] Token registrado ($dist v$appVersion)"

    internal fun formatTokenErrorLog(reason: String): String =
        "[PUSH] Falha ao obter token FCM: $reason"

    internal fun formatRegisterErrorLog(httpCode: Int, code: String?): String {
        val cleanCode = code?.trim()?.takeIf { it.isNotEmpty() }
        val status = when {
            httpCode > 0 && cleanCode != null -> "HTTP $httpCode ($cleanCode)"
            httpCode > 0 -> "HTTP $httpCode"
            else -> "sem resposta"
        }
        return "[PUSH] Falha ao registrar token no servidor: $status"
    }

    /** Politica de exibicao do pedido discreto de POST_NOTIFICATIONS no Android 13+ (1 vez, sem empilhar dialogos). */
    internal fun shouldShowNotificationPrompt(
        sdkInt: Int,
        alreadyGranted: Boolean,
        alreadyPrompted: Boolean,
        vehiclePicked: Boolean,
        otherDialogShown: Boolean
    ): Boolean = sdkInt >= 33 && !alreadyGranted && !alreadyPrompted && vehiclePicked && !otherDialogShown

    internal fun savePendingToken(p: SharedPreferences, token: String) {
        p.edit { putString(KEY_PENDING_TOKEN, token) }
    }

    internal fun needsSync(
        p: SharedPreferences,
        token: String,
        userSub: String,
        dist: String,
        appVersion: Int,
        force: Boolean
    ): Boolean {
        if (force) return true
        val prevToken = p.getString(KEY_SYNCED_TOKEN, null)
        val prevSub = p.getString(KEY_SYNCED_SUB, null)
        val prevDist = p.getString(KEY_SYNCED_DIST, null)
        val prevVersion = p.getInt(KEY_SYNCED_VERSION, -1)
        return prevToken != token || prevSub != userSub || prevDist != dist || prevVersion != appVersion
    }

    internal fun markSynced(
        p: SharedPreferences,
        token: String,
        userSub: String,
        dist: String,
        appVersion: Int,
        nowMs: Long = System.currentTimeMillis()
    ) {
        p.edit {
            putString(KEY_SYNCED_TOKEN, token)
            putString(KEY_SYNCED_SUB, userSub)
            putString(KEY_SYNCED_DIST, dist)
            putInt(KEY_SYNCED_VERSION, appVersion)
            putLong(KEY_SYNCED_AT, nowMs)
            remove(KEY_PENDING_TOKEN)
        }
    }

    internal fun clearSyncState(p: SharedPreferences) {
        p.edit { clear() }
    }
}
