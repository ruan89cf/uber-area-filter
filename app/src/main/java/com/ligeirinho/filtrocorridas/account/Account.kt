package com.ligeirinho.filtrocorridas.account

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import com.ligeirinho.filtrocorridas.util.AppLog
import com.ligeirinho.filtrocorridas.util.logFailure
import androidx.core.content.edit

/**
 * Conta do motorista: login Google obrigatorio, licenca assinada pelo servidor (vale poucas horas e
 * so neste celular), teste de 7 dias, cupons e atualizacao obrigatoria. Sem licenca valida o app
 * e o leitor de tela nao funcionam.
 */
object ServerConfig {
    const val API = "https://d07z412uu9.execute-api.sa-east-1.amazonaws.com"

    /** Chave PUBLICA do servidor: so confere licencas (nao cria). */
    const val LICENSE_PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE5MyomzLN3yzzmYHvK8PzTNW4+m59lNmMx9dEBhwXnF8dViUOUoG68bHOSAHYcj3mfymyyyxyA/VZjnFBTiZwHQ=="

    /**
     * Chave PUBLICA da assinatura pelo KMS (a privada nunca sai da AWS). Durante a troca, o app aceita
     * licenca assinada por qualquer uma das duas; o servidor passa a usar esta quando todos tiverem o 3.29.
     */
    const val LICENSE_PUBLIC_KEY_KMS =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAENCMbCofHplt4EHgwXhSWP367NGhf9As/HIiIUCeEWEJHoAYc/owcI25k1RUCrqRmLDXuvlvmdv+dpfJJUicE6Q=="

    /** ID do cliente Web do Google (Google Cloud > Credenciais). Vazio = login Google ainda nao configurado. */
    val GOOGLE_WEB_CLIENT_ID: String get() = com.ligeirinho.filtrocorridas.BuildConfig.GOOGLE_WEB_CLIENT_ID
}

/** Identidade do celular: ANDROID_ID (muda so com reset de fabrica) passado por hash. */
object DeviceIdentity {
    @SuppressLint("HardwareIds")
    fun id(context: Context): String {
        val raw = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        val h = MessageDigest.getInstance("SHA-256").digest("filtro:$raw".toByteArray())
        return "d" + h.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun model(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(60)

    /** SHA-256 do certificado que assinou o APK (APK modificado = outro certificado). */
    fun signingCert(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signer = info.signingInfo?.apkContentsSigners?.firstOrNull() ?: return@runCatching ""
        MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
    }.getOrDefault("")
}

/** Licenca recebida do servidor (texto JSON + assinatura ECDSA). */
data class License(
    val sub: String,
    val did: String,
    val status: String,
    val plan: String?,
    val until: Long?,
    val exp: Long
)

object LicenseVerifier {
    /** As duas chaves que valem (antiga e KMS). */
    private val publicKeys by lazy {
        listOf(ServerConfig.LICENSE_PUBLIC_KEY, ServerConfig.LICENSE_PUBLIC_KEY_KMS).map(::publicKeyOf)
    }

    /** Chave publica EC a partir do DER em base64 (java.util.Base64: igual no celular e nos testes). */
    internal fun publicKeyOf(b64: String): java.security.PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(java.util.Base64.getDecoder().decode(b64)))

    /** null = assinatura falsa, vencida, de outro celular ou corrompida. */
    fun verify(token: String?, deviceId: String, now: Long = System.currentTimeMillis()): License? =
        verifyWith(publicKeys, token, deviceId, now)

    /** O mesmo que [verify], com as chaves escolhidas por quem chama (testes). */
    internal fun verifyWith(keys: List<java.security.PublicKey>, token: String?, deviceId: String, now: Long): License? {
        if (token.isNullOrBlank() || !token.contains('.')) return null
        val (body, sig) = token.split('.', limit = 2)
        val urlDecoder = java.util.Base64.getUrlDecoder()
        val sigBytes = runCatching { urlDecoder.decode(sig) }.getOrNull() ?: return null
        val ok = keys.any { key ->
            runCatching {
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(key)
                    update(body.toByteArray(Charsets.UTF_8))
                    verify(sigBytes)
                }
            }.getOrDefault(false)
        }
        if (!ok) return null
        val json = runCatching {
            JSONObject(String(urlDecoder.decode(body), Charsets.UTF_8))
        }.getOrNull() ?: return null
        if (json.optString("typ") != "lic") return null
        val exp = json.optLong("exp", 0L)
        if (exp < now) return null
        val iat = json.optLong("iat", 0L)
        // Protecao contra atrasar o relogio do celular para estender a licenca offline
        if (iat > 0L && now + 10 * 60_000L < iat) return null
        if (json.optString("did") != deviceId) return null
        val st = json.optString("st")
        if (st != "trial" && st != "active") return null
        return License(
            sub = json.optString("sub"),
            did = json.optString("did"),
            status = st,
            plan = json.optString("plan").ifBlank { null },
            until = if (json.isNull("until")) null else json.optLong("until"),
            exp = exp
        )
    }
}

/** O que o servidor respondeu sobre a conta (guardado para mostrar no painel do plano). */
data class AccountState(
    val email: String,
    val status: String,          // trial | active | expired | blocked | none
    val plan: String?,
    val until: Long?,
    val mustUpdate: Boolean,
    val hasUpdate: Boolean,
    val updateUrl: String,
    val updateMessage: String,
    val message: String?,        // erro/aviso para mostrar ("Conta bloqueada", "outro celular"...)
    val firstName: String = "",
    val lastName: String = "",
    val birthDate: String = "",
    val gender: String = "",
    val profileComplete: Boolean = true,
    val hasPassword: Boolean = false,
    val latestVersionCode: Int = 0,
    val latestVersionName: String = "",
    val updateIsApk: Boolean = false,
    val updateSha256: String = "",
    val updateSize: Long = 0L,
    val priceDaily: Double = 2.0,
    val priceMonthly: Double = 14.9,
    val priceProMonthly: Double = 29.9,
    val priceQuarterlyMonthly: Double = 24.9,
    val trialDays: Int = 7,
    val trialNote: String = "",
    val isAdmin: Boolean = false,
    /** Aviso mandado pelo painel (aparece uma vez). */
    val noticeId: String = "",
    val noticeText: String = "",
    /** Comandos do painel para este celular (ex.: limpar ganhos antigos). */
    val commands: List<AccountCommand> = emptyList(),
    /** Modo manutencao ligado no painel: o filtro fica parado com esta mensagem. */
    val maintenance: String = ""
)

data class AccountCommand(val id: String, val type: String, val day: String)

class AccountStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("conta", Context.MODE_PRIVATE)

    var session: String?
        get() = prefs.getString("session", null)
        set(v) { prefs.edit { putString("session", v) } }
    var license: String?
        get() = prefs.getString("license", null)
        set(v) { prefs.edit { putString("license", v) } }
    var lastRefreshAt: Long
        get() = prefs.getLong("lastRefreshAt", 0L)
        set(v) { prefs.edit { putLong("lastRefreshAt", v) } }
    var maxSeenTimeMs: Long
        get() = prefs.getLong("maxSeenTimeMs", 0L)
        set(v) {
            if (v > maxSeenTimeMs) prefs.edit { putLong("maxSeenTimeMs", v) }
        }

    /** Ressincroniza a ancora do relogio com horario assinado do servidor (evita trava permanente se o relogio oscilou). */
    fun syncClockAnchor(serverNowMs: Long) {
        if (serverNowMs > 0L) prefs.edit { putLong("maxSeenTimeMs", serverNowMs) }
    }
    var stateJson: String?
        get() = prefs.getString("state", null)
        set(v) { prefs.edit { putString("state", v) } }

    /** Mostrar o aviso de boas-vindas (dias gratis, cupom, assinar) ao abrir o app depois do login. */
    var welcomePending: Boolean
        get() = prefs.getBoolean("welcomePending", false)
        set(v) { prefs.edit { putBoolean("welcomePending", v) } }

    fun clear() = prefs.edit { clear() }
}

/** Chamadas HTTPS ao servidor. Erros viram ApiResult com codigo (nunca derruba o app). */
object ServerApi {
    data class ApiResult(val ok: Boolean, val httpCode: Int, val json: JSONObject?) {
        val code: String get() = json?.optString("code").orEmpty()
        val message: String get() = json?.optString("message").orEmpty().ifBlank { "Sem conexão com o servidor" }
    }

    fun post(path: String, body: JSONObject, timeoutMs: Int = 8000): ApiResult = runCatching {
        val conn = (URL(ServerConfig.API + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            // Servidor com defeito (5xx) ou resposta que nao e JSON: fica no registro (so o caminho e o codigo)
            if (code >= 500 || (json == null && text.isNotEmpty())) {
                AppLog.throttled("servidor:$path:$code", "⚠ Servidor $path respondeu $code${if (json == null) " (resposta ilegível)" else ""}")
            }
            // Sem disconnect(): a conexao segura fica aberta e a proxima chamada (ex.: transito) nao
            // paga o aperto de mao HTTPS de novo (economiza 0,3-0,8 s no 4G)
            ApiResult(code in 200..299 && json?.optBoolean("ok") == true, code, json)
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }
    }.logFailure("servidor:$path", "Servidor $path sem resposta").getOrElse { ApiResult(false, 0, null) }

    fun get(path: String, timeoutMs: Int = 5000): ApiResult = runCatching {
        val conn = (URL(ServerConfig.API + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (code >= 500 || (json == null && text.isNotEmpty())) {
                AppLog.throttled("servidor:$path:$code", "⚠ Servidor $path respondeu $code${if (json == null) " (resposta ilegível)" else ""}")
            }
            ApiResult(code in 200..299 && json?.optBoolean("ok") == true, code, json)
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }
    }.logFailure("servidor:$path", "Servidor $path sem resposta").getOrElse { ApiResult(false, 0, null) }

    /** Abre a conexao com o servidor antes de precisar (chamada leve sem banco), para o transito responder rapido. */
    fun warmUp() {
        runCatching {
            val conn = (URL(ServerConfig.API + "/health").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 4000
            }
            conn.inputStream.use { it.readBytes() }
        }
    }
}
