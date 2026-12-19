package com.ligeirinho.filtrocorridas.account

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.net.URLDecoder
import java.util.Locale

/**
 * Persistencia local de codigo de indicacao (pendente de atribuicao no cadastro/login e cache do
 * proprio codigo do motorista para compartilhamento rapido) + parser puro de Install Referrer.
 */
object ReferralPrefs {

    const val PREFS_NAME = "referral_prefs"
    private const val KEY_PENDING_CODE = "pending_code"
    private const val KEY_PENDING_SOURCE = "pending_source"
    private const val KEY_REFERRER_CHECKED = "install_referrer_checked"
    private const val KEY_MY_CODE = "my_code"
    private const val KEY_MY_PLAY_URL = "my_play_share_url"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Normaliza codigo de indicacao (A-Z, 0-9, _ e -; entre 3 e 24 caracteres). */
    fun sanitizeCode(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw.trim()
            .uppercase(Locale.ROOT)
            .filter { it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
        return if (cleaned.length in 3..24) cleaned else ""
    }

    /**
     * Extrai o codigo de indicacao de uma string de Play Install Referrer.
     * Suporta `utm_source=ref&utm_content=RUAN42`, `ref=MOTOKA10`, `refCode=...` e versoes URL-encoded.
     */
    fun parseInstallReferrer(rawReferrer: String?): String? {
        if (rawReferrer.isNullOrBlank()) return null
        val trimmed = rawReferrer.trim()
        val candidates = linkedSetOf(trimmed)
        runCatching { URLDecoder.decode(trimmed, "UTF-8") }.getOrNull()?.let { decoded ->
            if (decoded != trimmed) candidates += decoded
        }
        val preferredKeys = listOf("utm_content", "ref", "refcode", "referral", "code")
        for (candidate in candidates) {
            val query = candidate.substringAfter('?', candidate).trim()
            if (query.isEmpty()) continue
            val params = LinkedHashMap<String, String>()
            for (part in query.split('&')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val k = runCatching { URLDecoder.decode(part.substring(0, idx), "UTF-8") }
                    .getOrDefault(part.substring(0, idx))
                    .trim()
                    .lowercase(Locale.ROOT)
                val v = runCatching { URLDecoder.decode(part.substring(idx + 1), "UTF-8") }
                    .getOrDefault(part.substring(idx + 1))
                    .trim()
                if (k.isNotEmpty() && v.isNotEmpty() && !params.containsKey(k)) {
                    params[k] = v
                }
            }
            for (key in preferredKeys) {
                val value = params[key] ?: continue
                // Ignora tokens genericos do Google Play como "organic" ou "(not set)"
                if (value.equals("organic", ignoreCase = true) || value.contains("not set", ignoreCase = true)) {
                    continue
                }
                val clean = sanitizeCode(value)
                if (clean.isNotEmpty()) return clean
            }
        }
        return null
    }

    /** Monta link oficial da Google Play com parametro de atribuicao segura via Install Referrer. */
    fun buildPlayShareUrl(packageName: String, code: String?): String {
        val base = "https://play.google.com/store/apps/details?id=$packageName"
        val clean = sanitizeCode(code)
        return if (clean.isEmpty()) base
        else "$base&referrer=utm_source%3Dref%26utm_content%3D$clean"
    }

    fun savePending(context: Context, code: String?, source: String) =
        savePending(prefs(context), code, source)

    internal fun savePending(sp: SharedPreferences, code: String?, source: String) {
        val clean = sanitizeCode(code)
        if (clean.isEmpty()) return
        val cleanSource = source.trim().take(32).ifEmpty { "unknown" }
        sp.edit {
            putString(KEY_PENDING_CODE, clean)
            putString(KEY_PENDING_SOURCE, cleanSource)
        }
    }

    fun pendingCode(context: Context): String? = pendingCode(prefs(context))

    internal fun pendingCode(sp: SharedPreferences): String? =
        sanitizeCode(sp.getString(KEY_PENDING_CODE, null)).takeIf { it.isNotEmpty() }

    fun pendingSource(context: Context): String? = pendingSource(prefs(context))

    internal fun pendingSource(sp: SharedPreferences): String? =
        sp.getString(KEY_PENDING_SOURCE, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun clearPending(context: Context) = clearPending(prefs(context))

    internal fun clearPending(sp: SharedPreferences) {
        sp.edit {
            remove(KEY_PENDING_CODE)
            remove(KEY_PENDING_SOURCE)
        }
    }

    fun isReferrerChecked(context: Context): Boolean = isReferrerChecked(prefs(context))

    internal fun isReferrerChecked(sp: SharedPreferences): Boolean =
        sp.getBoolean(KEY_REFERRER_CHECKED, false)

    fun markReferrerChecked(context: Context) = markReferrerChecked(prefs(context))

    internal fun markReferrerChecked(sp: SharedPreferences) {
        sp.edit { putBoolean(KEY_REFERRER_CHECKED, true) }
    }

    fun saveMyReferral(context: Context, code: String?, playShareUrl: String?) =
        saveMyReferral(prefs(context), code, playShareUrl)

    internal fun saveMyReferral(sp: SharedPreferences, code: String?, playShareUrl: String?) {
        val clean = sanitizeCode(code)
        val url = playShareUrl?.trim().orEmpty()
        sp.edit {
            if (clean.isNotEmpty()) putString(KEY_MY_CODE, clean)
            if (url.isNotEmpty()) putString(KEY_MY_PLAY_URL, url)
        }
    }

    fun cachedMyCode(context: Context): String? = cachedMyCode(prefs(context))

    internal fun cachedMyCode(sp: SharedPreferences): String? =
        sanitizeCode(sp.getString(KEY_MY_CODE, null)).takeIf { it.isNotEmpty() }

    fun cachedPlayShareUrl(context: Context): String? = cachedPlayShareUrl(prefs(context))

    internal fun cachedPlayShareUrl(sp: SharedPreferences): String? =
        sp.getString(KEY_MY_PLAY_URL, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun clearUserCache(context: Context) = clearUserCache(prefs(context))

    internal fun clearUserCache(sp: SharedPreferences) {
        sp.edit {
            remove(KEY_MY_CODE)
            remove(KEY_MY_PLAY_URL)
        }
    }
}
