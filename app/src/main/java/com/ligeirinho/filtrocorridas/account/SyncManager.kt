package com.ligeirinho.filtrocorridas.account

import android.content.Context
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import com.ligeirinho.filtrocorridas.util.AppLog
import com.ligeirinho.filtrocorridas.util.logFailure
import androidx.core.content.edit

/**
 * Copia na conta (servidor): zonas do mapa, historico e ganhos, e os registros (logs).
 * Trocou de celular ou reinstalou? Ao entrar na conta, o que estava salvo volta sozinho.
 * Tudo vai comprimido direto para o armazenamento da AWS por um link temporario.
 */
object SyncManager {

    private const val CONFIG_PREFS = "uber_area_filter_prefs"
    private const val STATE_PREFS = "sincronizacao"
    private const val SETTINGS_KEY = "settings_json"

    /** O que forma "as zonas": areas do mapa, ruas conhecidas, locais aprendidos e lugares perigosos. */
    private val ZONE_KEYS = listOf("map_zones_json", "polygon_points", "zone_street_index_json", "trusted_streets", "blocked_places_json", "learned_places_json")
    /** Historico de corridas (alem do banco de ganhos). */
    private val HISTORY_KEYS = listOf("ride_history_json", "favorite_rides_json")

    private const val ZONES_MIN_GAP_MS = 10 * 60_000L
    private const val EARNINGS_MIN_GAP_MS = 3 * 3_600_000L
    private const val LOGS_MIN_GAP_MS = 2 * 3_600_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    /** Manda o que mudou, sem travar quem chamou (tela fechando, servico a cada hora). */
    fun syncInBackground(context: Context) {
        val app = context.applicationContext
        if (!AccountGate.hasSession(app)) return
        scope.launch { suspendRunCatching { syncNow(app, force = false) }.logFailure("sync:fundo", "Sincronizar com a conta", app) }
    }

    /** Envia zonas, ganhos e registros que mudaram. `force` ignora os intervalos minimos. */
    suspend fun syncNow(context: Context, force: Boolean): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val done = mutableListOf<String>()
            if (backupZones(app, force)) done += "zonas"
            if (backupEarnings(app, force)) done += "ganhos"
            if (uploadLogs(app, force)) done += "registros"
            if (done.isEmpty()) "Nada novo para salvar" else "Salvo na conta: " + done.joinToString(", ")
        }
    }

    /** Versao da loja: os registros (tem nomes e enderecos de passageiros) nunca saem do celular. */
    fun isLogsSyncEnabled(context: Context): Boolean =
        !com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY &&
            state(context.applicationContext).getBoolean("logs_sync_enabled", true)

    fun setLogsSyncEnabled(context: Context, enabled: Boolean) {
        state(context.applicationContext).edit { putBoolean("logs_sync_enabled", enabled) }
    }

    fun clearSyncState(context: Context) {
        state(context.applicationContext).edit { clear() }
    }

    /** Horario (ms) da ultima copia enviada com sucesso para a conta; 0 se nunca enviou neste celular. */
    fun lastSyncAt(context: Context): Long {
        val st = state(context.applicationContext)
        return maxOf(st.getLong("zones_at", 0L), st.getLong("earn_at", 0L))
    }

    // ------------------------------------------------------------------ envio
    private fun state(context: Context) = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)

    private fun zonesJson(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val o = JSONObject()
        for (k in ZONE_KEYS) prefs.getString(k, null)?.let { o.put(k, it) }
        o.put(SETTINGS_KEY, settingsJson(context))
        return o
    }

    /**
     * Filtros, bloqueios, aparência e demais ajustes (tudo da configuração menos zonas e histórico), com o tipo
     * de cada valor. Vai junto da cópia das zonas para o app novo (pacote com.ligeirinho) trazer tudo da conta.
     */
    private fun settingsJson(context: Context): JSONObject {
        val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val o = JSONObject()
        for ((k, v) in prefs.all) {
            if (k in ZONE_KEYS || k in HISTORY_KEYS || v == null) continue
            val (t, value) = when (v) {
                is Boolean -> "b" to v
                is Int -> "i" to v
                is Long -> "l" to v
                is Float -> "f" to v.toDouble()
                is String -> "s" to v
                is Set<*> -> "ss" to org.json.JSONArray(v.map { it.toString() })
                else -> continue
            }
            o.put(k, JSONObject().put("t", t).put("v", value))
        }
        return o
    }

    private fun applySettings(context: Context, json: JSONObject): Int {
        val edit = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
        var n = 0
        for (k in json.keys()) {
            if (k in ZONE_KEYS || k in HISTORY_KEYS) continue
            val e = json.optJSONObject(k) ?: continue
            when (e.optString("t")) {
                "b" -> edit.putBoolean(k, e.optBoolean("v"))
                "i" -> edit.putInt(k, e.optInt("v"))
                "l" -> edit.putLong(k, e.optLong("v"))
                "f" -> edit.putFloat(k, e.optDouble("v").toFloat())
                "s" -> edit.putString(k, e.optString("v"))
                "ss" -> edit.putStringSet(k, e.optJSONArray("v")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet())
                else -> continue
            }
            n++
        }
        return if (n > 0 && edit.commit()) n else 0
    }

    private fun hasZones(context: Context): Boolean {
        val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val zones = prefs.getString("map_zones_json", null).orEmpty().trim()
        val poly = prefs.getString("polygon_points", null).orEmpty().trim()
        return (zones.isNotEmpty() && zones != "[]") || (poly.isNotEmpty() && poly != "[]")
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun backupZones(context: Context, force: Boolean): Boolean {
        // Também sobe quem roda sem zonas: a cópia leva os filtros e ajustes
        if (!hasZones(context) && settingsJson(context).length() == 0) return false
        val st = state(context)
        val now = System.currentTimeMillis()
        val raw = zonesJson(context).toString().toByteArray(Charsets.UTF_8)
        val hash = sha(raw)
        if (!force && (hash == st.getString("zones_hash", "") || now - st.getLong("zones_at", 0L) < ZONES_MIN_GAP_MS)) return false
        val zones = runCatching { org.json.JSONArray(zonesJson(context).optString("map_zones_json", "[]")).length() }.getOrDefault(0)
        if (!upload(context, "zones", "zonas", gzip(raw), "$zones zonas")) return false
        st.edit { putString("zones_hash", hash).putLong("zones_at", now) }
        return true
    }

    private fun backupEarnings(context: Context, force: Boolean): Boolean {
        val st = state(context)
        val now = System.currentTimeMillis()
        val store = EarningsStore.get(context)
        val count = store.entryCount()
        val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val history = HISTORY_KEYS.mapNotNull { k -> prefs.getString(k, null)?.let { k to it } }
        if (!force && count == 0L && history.all { it.second.length < 5 }) return false
        val dbFile = File(context.cacheDir, "copia-ganhos.db")
        store.exportTo(dbFile)
        val db = dbFile.readBytes()
        dbFile.delete()
        val payload = JSONObject()
            .put("db", android.util.Base64.encodeToString(db, android.util.Base64.NO_WRAP))
            .apply { history.forEach { (k, v) -> put(k, v) } }
            .toString().toByteArray(Charsets.UTF_8)
        val hash = sha(payload)
        if (!force && (hash == st.getString("earn_hash", "") || now - st.getLong("earn_at", 0L) < EARNINGS_MIN_GAP_MS)) return false
        if (!upload(context, "earnings", "ganhos", gzip(payload), "$count lançamentos")) return false
        st.edit { putString("earn_hash", hash).putLong("earn_at", now) }
        return true
    }

    /** Registro atual (a cada 2 h, se mudou) e o arquivo anterior quando o registro vira (uma vez). */
    private fun uploadLogs(context: Context, force: Boolean): Boolean {
        if (com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY) return false
        // Respeita sempre a escolha do motorista (inclusive em sincronizacao manual/saida da conta)
        if (!isLogsSyncEnabled(context)) return false
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val st = state(context)
        val now = System.currentTimeMillis()
        var any = false
        val prev = File(dir, "filtro_inteligente_logs.1.txt")
        if (prev.exists()) {
            val sig = "${prev.length()}:${prev.lastModified()}"
            if (sig != st.getString("log_prev_sig", "") && upload(context, "log", "anterior", gzip(prev.readBytes()), "")) {
                st.edit { putString("log_prev_sig", sig) }
                any = true
            }
        }
        val cur = File(dir, "filtro_inteligente_logs.txt")
        if (cur.exists()) {
            val sig = "${cur.length()}:${cur.lastModified()}"
            val due = force || now - st.getLong("log_cur_at", 0L) >= LOGS_MIN_GAP_MS
            if (due && sig != st.getString("log_cur_sig", "") && upload(context, "log", "atual", gzip(cur.readBytes()), "")) {
                st.edit { putString("log_cur_sig", sig).putLong("log_cur_at", now) }
                any = true
            }
        }
        return any
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(bytes) }
        return bos.toByteArray()
    }

    private fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(bytes.inputStream()).use { it.readBytes() }

    /** Pede o link ao servidor, envia o arquivo e avisa que chegou. */
    private fun upload(context: Context, kind: String, name: String, data: ByteArray, meta: String): Boolean {
        val session = AccountGate.session(context) ?: return false
        val ask = ServerApi.post(
            "/v1/sync/upload",
            AccountGate.baseBody(context).put("session", session).put("kind", kind).put("name", name).put("size", data.size)
        )
        val url = ask.json?.optString("url").orEmpty()
        val key = ask.json?.optString("key").orEmpty()
        if (!ask.ok || url.isBlank()) return false
        val sent = runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 60_000
                setFixedLengthStreamingMode(data.size)
            }
            try {
                conn.outputStream.use { it.write(data) }
                val code = conn.responseCode
                if (code !in 200..299) AppLog.throttled("sync:enviar:$kind:$code", "⚠ Envio da cópia ($kind) recusado: código $code", context)
                code in 200..299
            } finally {
                conn.disconnect()
            }
        }.logFailure("sync:enviar:$kind", "Enviar cópia ($kind) para a conta", context).getOrDefault(false)
        if (!sent) return false
        val done = ServerApi.post(
            "/v1/sync/done",
            AccountGate.baseBody(context).put("session", session).put("kind", kind).put("key", key).put("name", name).put("meta", meta)
        )
        return done.ok
    }

    // ------------------------------------------------------------------ volta da conta
    /**
     * Celular novo / app reinstalado: traz da conta as zonas e os ganhos, SO se aqui estiver vazio
     * (nunca apaga o que ja existe no celular). Devolve o que voltou, para mostrar na tela.
     */
    suspend fun restoreIfEmpty(context: Context): String? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val session = AccountGate.session(app) ?: return@withLock null
            val info = ServerApi.post("/v1/sync/info", AccountGate.baseBody(app).put("session", session))
            val backups = info.json?.optJSONObject("backups") ?: return@withLock null
            val back = mutableListOf<String>()
            backups.optJSONObject("zones")?.optString("url")?.takeIf { it.isNotBlank() && !hasZones(app) }?.let { url ->
                val json = download(url)?.let { runCatching { JSONObject(String(gunzip(it), Charsets.UTF_8)) }.logFailure("sync:ler", "Cópia da conta ilegível", app).getOrNull() }
                // Celular/app novo (sem zonas): traz também filtros, bloqueios e ajustes, uma vez por instalação
                if (json != null && !state(app).getBoolean("settings_restore_done", false)) {
                    json.optJSONObject(SETTINGS_KEY)?.let { cfg ->
                        if (applySettings(app, cfg) > 0) {
                            ConfigRepository.invalidateCache()
                            back += "filtros e ajustes"
                        }
                    }
                    state(app).edit { putBoolean("settings_restore_done", true) }
                }
                if (json != null) {
                    val edit = app.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
                    for (k in ZONE_KEYS) if (json.has(k)) edit.putString(k, json.getString(k))
                    if (edit.commit()) {
                        ConfigRepository.invalidateCache()
                        back += "zonas do mapa"
                    }
                    state(app).edit { putString("zones_hash", sha(zonesJson(app).toString().toByteArray(Charsets.UTF_8))) }
                }
            }
            val store = EarningsStore.get(app)
            backups.optJSONObject("earnings")?.optString("url")?.takeIf { it.isNotBlank() && store.entryCount() == 0L }?.let { url ->
                val json = download(url)?.let { runCatching { JSONObject(String(gunzip(it), Charsets.UTF_8)) }.logFailure("sync:ler", "Cópia da conta ilegível", app).getOrNull() }
                if (json != null) {
                    val tmp = File(app.cacheDir, "volta-ganhos.db")
                    runCatching {
                        tmp.writeBytes(android.util.Base64.decode(json.getString("db"), android.util.Base64.NO_WRAP))
                        val n = store.importFrom(tmp, onlyIfEmpty = true)
                        if (n > 0) back += "$n lançamentos de ganhos"
                    }.logFailure("sync:ganhos", "Recuperar os ganhos da conta", app)
                    tmp.delete()
                    val prefs = app.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
                    val edit = prefs.edit()
                    var hist = false
                    for (k in HISTORY_KEYS) {
                        val local = prefs.getString(k, null).orEmpty()
                        if (json.has(k) && (local.isBlank() || local == "[]")) { edit.putString(k, json.getString(k)); hist = true }
                    }
                    if (hist && edit.commit()) back += "histórico de corridas"
                }
            }
            if (back.isEmpty()) null else {
                ConfigRepository.appendLog("[CONTA] Recuperado da conta: ${back.joinToString(", ")}", app)
                "Recuperado da sua conta: " + back.joinToString(", ")
            }
        }
    }

    /**
     * Favoritos recuperados pelo dono no servidor: copia "favorites", separada da de ganhos (o app antigo nao a
     * sobrescreve). So ACRESCENTA: junta pelo id com os favoritos do celular, uma vez por copia. Devolve quantos entraram.
     */
    suspend fun mergeRecoveredFavorites(context: Context): Int = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        lock.withLock {
            val session = AccountGate.session(app) ?: return@withLock 0
            val info = ServerApi.post("/v1/sync/info", AccountGate.baseBody(app).put("session", session))
            val fav = info.json?.optJSONObject("backups")?.optJSONObject("favorites") ?: return@withLock 0
            val at = fav.optLong("at")
            val st = state(app)
            // fav_fix_at separado: se o app antigo (3.23) ja juntou esta copia, a 3.24 ainda aplica as correcoes dela
            val joinedBefore = st.getLong("fav_recover_at", 0L) >= at
            if (at <= 0L || (joinedBefore && st.getLong("fav_fix_at", 0L) >= at)) return@withLock 0
            val url = fav.optString("url").takeIf { it.isNotBlank() } ?: return@withLock 0
            val json = download(url)?.let { runCatching { JSONObject(String(gunzip(it), Charsets.UTF_8)) }.logFailure("sync:ler", "Cópia da conta ilegível", app).getOrNull() }
                ?: return@withLock 0
            val incoming = runCatching { org.json.JSONArray(json.optString("favorite_rides_json", "[]")) }
                .logFailure("sync:favoritos", "Favoritos da conta ilegíveis", app).getOrNull()
                ?: return@withLock 0
            val prefs = app.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            val local = runCatching {
                org.json.JSONArray(prefs.getString("favorite_rides_json", "[]").orEmpty().ifBlank { "[]" })
            }.getOrDefault(org.json.JSONArray())
            val ids = HashSet<Long>()
            for (i in 0 until local.length()) local.optJSONObject(i)?.let { ids += it.optLong("id") }
            var added = 0
            var fixed = 0
            for (i in 0 until incoming.length()) {
                val o = incoming.optJSONObject(i) ?: continue
                val id = o.optLong("id")
                if (id == 0L) continue
                if (o.optBoolean("fix", false)) {
                    // Correcao feita pelo suporte (ex.: ponto do mapa errado): troca o favorito de mesmo id;
                    // se ele nao esta mais no celular, volta corrigido.
                    o.remove("fix")
                    var replaced = false
                    for (k in 0 until local.length()) {
                        if (local.optJSONObject(k)?.optLong("id") == id) {
                            local.put(k, o)
                            replaced = true
                            break
                        }
                    }
                    if (replaced) {
                        fixed++
                    } else {
                        local.put(o)
                        ids += id
                        added++
                    }
                } else if (!joinedBefore && id !in ids) {
                    local.put(o)
                    ids += id
                    added++
                }
            }
            val changed = added + fixed
            // commit() e nao edit {}: o resultado (gravou ou nao) decide se marca a copia como ja juntada
            @android.annotation.SuppressLint("UseKtx")
            val saved = changed == 0 || prefs.edit().putString("favorite_rides_json", local.toString()).commit()
            if (saved) {
                st.edit { putLong("fav_recover_at", at).putLong("fav_fix_at", at) }
                if (changed > 0) {
                    ConfigRepository.invalidateCache()
                    ConfigRepository.appendLog("[CONTA] Favoritos da conta: $added recuperado(s), $fixed corrigido(s)", app)
                }
            }
            if (saved) changed else 0
        }
    }

    /** Baixa uma copia da conta (link temporario do S3; o link nunca vai para o registro). */
    private fun download(url: String): ByteArray? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
        }
        try {
            if (conn.responseCode != 200) null else conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }.logFailure("sync:baixar", "Baixar cópia da conta").getOrNull()
}
