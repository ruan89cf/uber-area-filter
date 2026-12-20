package com.ligeirinho.filtrocorridas.platforms

import android.content.Context
import com.ligeirinho.filtrocorridas.account.ServerConfig
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sobrescrita estritamente declarativa (zero codigo executavel) para uma plataforma externa.
 * Permite ajustar gatilhos de View ID, palavras-chave e pacotes white-label sem atualizar o APK.
 */
data class PlatformRuleOverride(
    val triggerViewIds: List<String> = emptyList(),
    val extraPositiveMarkers: List<String> = emptyList(),
    val extraNegativeMarkers: List<String> = emptyList(),
    val extraPackages: List<String> = emptyList(),
    val extraPriceRegexes: List<String> = emptyList(),
    val extraDistanceRegexes: List<String> = emptyList(),
    val extraDurationRegexes: List<String> = emptyList(),
    val sadThreshold: Double? = null,
    val forceRefreshMs: Long? = null
)

/** Conjunto validado de regras declarativas remotas ou cacheadas localmente. */
data class PlatformRulesConfig(
    val version: Int = 1,
    val updatedAt: Long = 0L,
    val overrides: Map<PlatformId, PlatformRuleOverride> = emptyMap()
) {
    /** Aplica os overrides declarativos ao registro base preservando a denylist de Uber/99. */
    fun applyToRegistry(baseRegistry: PlatformProfileRegistry): PlatformProfileRegistry {
        if (overrides.isEmpty()) return baseRegistry
        val updated = baseRegistry.allProfiles().map { profile ->
            val ov = overrides[profile.platformId] ?: return@map profile
            val mergedTriggers = (profile.triggerViewIds + ov.triggerViewIds).distinct().take(MAX_TRIGGERS)
            val mergedPos = (profile.positiveMarkers + ov.extraPositiveMarkers).distinct().take(40)
            val mergedNeg = (profile.negativeMarkers + ov.extraNegativeMarkers).distinct().take(40)
            val mergedPriceRx = (profile.extraPriceRegexes + ov.extraPriceRegexes).distinct().take(MAX_REGEXES)
            val mergedDistRx = (profile.extraDistanceRegexes + ov.extraDistanceRegexes).distinct().take(MAX_REGEXES)
            val mergedDurRx = (profile.extraDurationRegexes + ov.extraDurationRegexes).distinct().take(MAX_REGEXES)
            // O catálogo de pacotes é local. Uma regra de rede não pode ampliar o escopo da leitura.
            profile.copy(
                sadThreshold = ov.sadThreshold,
                forceRefreshMs = ov.forceRefreshMs,
                triggerViewIds = mergedTriggers,
                positiveMarkers = mergedPos,
                negativeMarkers = mergedNeg,
                extraPriceRegexes = mergedPriceRx,
                extraDistanceRegexes = mergedDistRx,
                extraDurationRegexes = mergedDurRx
            )
        }
        return PlatformProfileRegistry(updated)
    }

    companion object {
        private const val MAX_TRIGGERS = 20
        private const val MAX_MARKERS = 25
        private const val MAX_PACKAGES = 20
        private const val MAX_REGEXES = 4
        private val SAFE_VIEW_ID_REGEX = Regex("""^[a-zA-Z0-9._:/-]{3,120}$""")
        private val SAFE_PACKAGE_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$""")
        private val BACKREF_REGEX = Regex("""\\[1-9]""")
        private val NESTED_QUANTIFIER_REGEX = Regex("""(?:\([^)]*[+*][^)]*\)[+*?{]|[+*]\)[+*?]|\)[+*]\{|\{[^}]+\}\)[+*]|\.\*\.\*)""")

        /**
         * Valida regex estritamente declarativa contra ReDoS, backreferences e lookbehinds.
         * Exige exatamente um grupo de captura `( ... )` para extrair o valor/distancia/duracao.
         */
        fun isSafeDeclarativeRegex(pattern: String): Boolean {
            if (pattern.length !in 3..80) return false
            if ('(' !in pattern || ')' !in pattern) return false
            if (pattern.contains("(?<=") || pattern.contains("(?<!")) return false
            if (BACKREF_REGEX.containsMatchIn(pattern)) return false
            if (NESTED_QUANTIFIER_REGEX.containsMatchIn(pattern)) return false
            val compiled = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull() ?: return false
            return compiled.pattern.isNotEmpty()
        }

        val EMPTY = PlatformRulesConfig()

        /**
         * Parser seguro puro em Kotlin (100% testavel em JVM).
         * Ignora qualquer chave fora da allowlist declarativa (nunca aceita scripts/lua/code/eval).
         */
        fun parseSafeJson(rawJson: String?): PlatformRulesConfig {
            if (rawJson.isNullOrBlank()) return EMPTY
            return runCatching {
                val root = JSONObject(rawJson)
                val version = root.optInt("version", 1).coerceAtLeast(1)
                val updatedAt = root.optLong("updatedAt", 0L).coerceAtLeast(0L)
                val ovObj = root.optJSONObject("overrides") ?: return@runCatching PlatformRulesConfig(version, updatedAt)
                val map = LinkedHashMap<PlatformId, PlatformRuleOverride>()
                for (key in ovObj.keys()) {
                    val platformId = runCatching { PlatformId.valueOf(key.trim().uppercase()) }.getOrNull() ?: continue
                    val entry = ovObj.optJSONObject(key) ?: continue
                    val triggers = readSafeStrings(entry.optJSONArray("triggerViewIds"), MAX_TRIGGERS) {
                        SAFE_VIEW_ID_REGEX.matches(it)
                    }
                    val pos = readSafeStrings(entry.optJSONArray("extraPositiveMarkers"), MAX_MARKERS) {
                        it.length in 2..40
                    }
                    val neg = readSafeStrings(entry.optJSONArray("extraNegativeMarkers"), MAX_MARKERS) {
                        it.length in 2..40
                    }
                    val pkgs = emptyList<String>()
                    val priceRx = readSafeStrings(entry.optJSONArray("extraPriceRegexes"), MAX_REGEXES, ::isSafeDeclarativeRegex)
                    val distRx = readSafeStrings(entry.optJSONArray("extraDistanceRegexes"), MAX_REGEXES, ::isSafeDeclarativeRegex)
                    val durRx = readSafeStrings(entry.optJSONArray("extraDurationRegexes"), MAX_REGEXES, ::isSafeDeclarativeRegex)
                    val sad = if (entry.has("sadThreshold")) {
                        entry.optDouble("sadThreshold", Double.NaN).takeIf { it.isFinite() }?.coerceIn(1.0, 20.0)
                    } else null
                    val forceMs = if (entry.has("forceRefreshMs")) {
                        entry.optLong("forceRefreshMs", -1L).takeIf { it > 0L }?.coerceIn(3_000L, 60_000L)
                    } else null
                    if (triggers.isNotEmpty() || pos.isNotEmpty() || neg.isNotEmpty() || pkgs.isNotEmpty() ||
                        priceRx.isNotEmpty() || distRx.isNotEmpty() || durRx.isNotEmpty() ||
                        sad != null || forceMs != null
                    ) {
                        map[platformId] = PlatformRuleOverride(
                            triggerViewIds = triggers,
                            extraPositiveMarkers = pos,
                            extraNegativeMarkers = neg,
                            extraPackages = pkgs,
                            extraPriceRegexes = priceRx,
                            extraDistanceRegexes = distRx,
                            extraDurationRegexes = durRx,
                            sadThreshold = sad,
                            forceRefreshMs = forceMs
                        )
                    }
                }
                PlatformRulesConfig(version = version, updatedAt = updatedAt, overrides = map)
            }.getOrDefault(EMPTY)
        }

        private fun readSafeStrings(
            arr: JSONArray?,
            maxItems: Int,
            predicate: (String) -> Boolean
        ): List<String> {
            if (arr == null) return emptyList()
            val out = LinkedHashSet<String>()
            for (i in 0 until arr.length()) {
                if (out.size >= maxItems) break
                val v = arr.optString(i, "").trim()
                if (v.isNotEmpty() && predicate(v)) out.add(v)
            }
            return out.toList()
        }
    }
}

/**
 * Cache local offline-first de regras declarativas em SharedPreferences proprio
 * (fora de uber_area_filter_prefs). Falhas de rede nunca bloqueiam nem atrasam a leitura.
 */
object PlatformRulesStore {
    const val PREFS_NAME = "ligeirinho_platform_rules_v1"
    private const val KEY_JSON = "rules_json"
    private const val KEY_FETCHED_AT_MS = "rules_fetched_at_ms"
    private const val REFRESH_TTL_MS = 12 * 3_600_000L

    fun loadCached(context: Context): PlatformRulesConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_JSON, null)
        return PlatformRulesConfig.parseSafeJson(raw)
    }

    fun buildRegistry(context: Context): PlatformProfileRegistry =
        loadCached(context).applyToRegistry(PlatformProfileRegistry.default())

    fun clearAll(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
    }

    fun refreshIfStaleAsync(
        context: Context,
        scope: CoroutineScope,
        onUpdated: ((PlatformRulesConfig) -> Unit)? = null
    ) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastAt = prefs.getLong(KEY_FETCHED_AT_MS, 0L)
        val now = System.currentTimeMillis()
        if (lastAt > 0L && now - lastAt in 0L until REFRESH_TTL_MS) return

        scope.launch(Dispatchers.IO) {
            val body = runCatching {
                val url = URL("${ServerConfig.API}/v1/platform-rules")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                }
                try {
                    if (conn.responseCode in 200..299) {
                        conn.inputStream.buffered().use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val data = ByteArray(4096)
                            while (true) {
                                val n = input.read(data)
                                if (n < 0) break
                                require(output.size() + n <= 128 * 1024)
                                output.write(data, 0, n)
                            }
                            output.toString("UTF-8")
                        }
                    } else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull() ?: return@launch

            val parsed = PlatformRulesConfig.parseSafeJson(body)
            if (parsed.version < loadCached(app).version || runCatching { JSONObject(body).optJSONObject("overrides") }.getOrNull() == null) return@launch
            prefs.edit()
                .putString(KEY_JSON, body)
                .putLong(KEY_FETCHED_AT_MS, System.currentTimeMillis())
                .apply()
            onUpdated?.invoke(parsed)
        }
    }
}
