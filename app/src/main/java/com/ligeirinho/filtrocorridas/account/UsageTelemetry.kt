package com.ligeirinho.filtrocorridas.account

import android.content.Context
import android.content.SharedPreferences
import com.ligeirinho.filtrocorridas.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Telemetria agregada de uso diario e prontidao BETA (ZERO PII).
 *
 * Regras de privacidade e seguranca:
 * - Persiste apenas contadores numericos agregados em SharedPreferences proprio
 *   ([PREFS_NAME], fora de `uber_area_filter_prefs`, nunca sincronizado via SyncManager).
 * - Nunca armazena nem transmite enderecos, coordenadas, texto de OCR, nomes, e-mails ou valores em R$.
 * - Nunca bloqueia a thread chamadora (hot path de Moto/OCR faz apenas incremento em memoria + apply assincrono).
 * - Envia no maximo 1 requisicao HTTP simultanea em [Dispatchers.IO], timeout de 10 s, engolindo falhas de rede.
 * - Dispara flush imediato nao-bloqueante no 1o aceite do dia/turno para visibilidade imediata de usuarios
 *   ativos mesmo com `zonesEnabled = false`.
 */
object UsageTelemetry {

    const val PREFS_NAME = "ligeirinho_usage_telemetry_v1"
    const val ENDPOINT = "/v1/usage-summary"
    const val PERIODIC_INTERVAL_MS = 45 * 60_000L
    const val FAILURE_RETRY_BACKOFF_MS = 5 * 60_000L
    const val HTTP_TIMEOUT_MS = 10_000
    const val MAX_PAYLOAD_BYTES = 4096
    const val MAX_OCR_SAMPLES = 64

    const val REASON_FIRST_ACCEPT = "first_accept"
    const val REASON_PERIODIC = "periodic"
    const val REASON_SHIFT_END = "shift_end"

    private const val KEY_STATE = "state_v1"
    private val BRT_ZONE: ZoneId = ZoneId.of("America/Sao_Paulo")

    val ALLOWED_PLATFORMS: Set<String> = setOf(
        "uber",
        "99",
        "uber_delivery_beta",
        "99_food_beta",
        "99_options_beta",
        "ifood_beta",
        "indrive_beta",
        "keeta_beta",
        "urbano_norte_beta",
        "lady_driver_beta",
        "machine_wl_beta",
        "fabrica704_wl_beta"
    )

    private val PLATFORM_ALIASES: Map<String, String> = mapOf(
        "uber" to "uber",
        "99" to "99",
        "ninenine" to "99",
        "99_motorista" to "99",
        "uber_delivery" to "uber_delivery_beta",
        "uber_delivery_beta" to "uber_delivery_beta",
        "99_food" to "99_food_beta",
        "99_food_beta" to "99_food_beta",
        "99_options" to "99_options_beta",
        "99_options_beta" to "99_options_beta",
        "ifood" to "ifood_beta",
        "ifood_beta" to "ifood_beta",
        "indrive" to "indrive_beta",
        "indrive_beta" to "indrive_beta",
        "keeta" to "keeta_beta",
        "keeta_beta" to "keeta_beta",
        "urbano_norte" to "urbano_norte_beta",
        "urbano_norte_beta" to "urbano_norte_beta",
        "lady_driver" to "lady_driver_beta",
        "lady_driver_beta" to "lady_driver_beta",
        "machine_wl" to "machine_wl_beta",
        "machine_wl_beta" to "machine_wl_beta",
        "fabrica704_wl" to "fabrica704_wl_beta",
        "fabrica704_wl_beta" to "fabrica704_wl_beta"
    )

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val singletonLock = Any()

    @Volatile
    private var singletonEngine: Engine? = null

    @Volatile
    private var transportOverrideForTest: ((JSONObject) -> Boolean)? = null

    fun normalizePlatformKey(raw: String?): String? {
        val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (clean.isEmpty()) return null
        val mapped = PLATFORM_ALIASES[clean] ?: return null
        return if (mapped in ALLOWED_PLATFORMS) mapped else null
    }

    fun normalizeVehicle(raw: String?): String {
        val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (clean == "carro" || clean == "car") "carro" else "moto"
    }

    fun defaultChannel(): String = if (BuildConfig.IS_PLAY) "play" else "sideload"

    fun dayKey(nowMs: Long): String =
        Instant.ofEpochMilli(nowMs).atZone(BRT_ZONE).toLocalDate().toString()

    internal fun computePercentile(samples: List<Int>, percentile: Int): Int {
        if (samples.isEmpty()) return 0
        val sorted = samples.sorted()
        val rank = ((percentile / 100.0) * sorted.size).let { kotlin.math.ceil(it).toInt() }
            .coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    private fun engineFor(context: Context): Engine {
        singletonEngine?.let { return it }
        synchronized(singletonLock) {
            singletonEngine?.let { return it }
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val ownerSession = AccountStore(app).session
            val created = Engine(
                prefs = prefs,
                transport = { payload ->
                    val override = transportOverrideForTest
                    if (override != null) {
                        override(payload)
                    } else {
                        sendAuthenticated(app, payload, ownerSession)
                    }
                }
            )
            singletonEngine = created
            return created
        }
    }

    private fun sendAuthenticated(app: Context, telemetryPayload: JSONObject, ownerSession: String?): Boolean {
        val session = runCatching { AccountStore(app).session }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return false
        if (session != ownerSession) return false
        val body = JSONObject(telemetryPayload.toString())
            .put("session", session)
            .put("deviceId", runCatching { DeviceIdentity.id(app) }.getOrDefault(""))
            .put("cert", runCatching { DeviceIdentity.signingCert(app) }.getOrDefault(""))
        if (body.toString().toByteArray(Charsets.UTF_8).size > MAX_PAYLOAD_BYTES) {
            return false
        }
        return runCatching {
            ServerApi.post(ENDPOINT, body, timeoutMs = HTTP_TIMEOUT_MS).ok
        }.getOrDefault(false)
    }

    fun recordOfferSeen(
        context: Context,
        platformKey: String,
        vehicle: String,
        zonesEnabled: Boolean
    ) {
        runCatching { engineFor(context).recordOfferSeen(platformKey, vehicle, zonesEnabled) }
    }

    fun recordOfferAccepted(
        context: Context,
        platformKey: String,
        auto: Boolean,
        vehicle: String,
        zonesEnabled: Boolean
    ) {
        runCatching { engineFor(context).recordOfferAccepted(platformKey, auto, vehicle, zonesEnabled) }
    }

    fun recordOfferRejected(
        context: Context,
        platformKey: String,
        vehicle: String,
        zonesEnabled: Boolean
    ) {
        runCatching { engineFor(context).recordOfferRejected(platformKey, vehicle, zonesEnabled) }
    }

    fun recordBetaObservation(
        context: Context,
        platformKey: String,
        parseOk: Boolean,
        incomplete: Boolean,
        hadError: Boolean,
        ocrMs: Long,
        vehicle: String,
        zonesEnabled: Boolean
    ) {
        runCatching {
            engineFor(context).recordBetaObservation(
                platformKey = platformKey,
                parseOk = parseOk,
                incomplete = incomplete,
                hadError = hadError,
                ocrMs = ocrMs,
                vehicle = vehicle,
                zonesEnabled = zonesEnabled
            )
        }
    }

    fun recordOnlineMinutes(
        context: Context,
        deltaMinutes: Int,
        vehicle: String,
        zonesEnabled: Boolean
    ) {
        runCatching { engineFor(context).recordOnlineMinutes(deltaMinutes, vehicle, zonesEnabled) }
    }

    fun maybeFlushPeriodic(context: Context) {
        runCatching { engineFor(context).maybeFlushPeriodic() }
    }

    fun flushOnShiftEnd(context: Context) {
        runCatching { engineFor(context).flushOnShiftEnd() }
    }

    /** Limpa todo estado local (usado em AccountGate.deleteAccount / LGPD). */
    fun clearLocal(context: Context) {
        runCatching {
            synchronized(singletonLock) {
                singletonEngine?.clearLocal()
                singletonEngine = null
            }
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
    }

    internal fun setTransportForTest(transport: ((JSONObject) -> Boolean)?) {
        synchronized(singletonLock) {
            transportOverrideForTest = transport
            singletonEngine = null
        }
    }

    /**
     * Motor testavel em JVM pura (sem dependencias de rede/Context).
     * Todas as operacoes de mutacao sao sincronizadas sob [lock] e nunca realizam rede sob o lock.
     */
    class Engine(
        private val prefs: SharedPreferences,
        private val clock: () -> Long = { System.currentTimeMillis() },
        private val channel: String = defaultChannel(),
        private val appVersion: Int = BuildConfig.VERSION_CODE,
        private val executor: (() -> Unit) -> Unit = { task -> ioScope.launch { task() } },
        private val transport: (JSONObject) -> Boolean
    ) {
        private data class PlatformStats(
            var offersSeen: Int = 0,
            var offersAcceptedAuto: Int = 0,
            var offersAcceptedManual: Int = 0,
            var offersRejected: Int = 0,
            var betaParseOk: Int = 0,
            var betaParseIncomplete: Int = 0,
            var betaParseErrors: Int = 0,
            val ocrSamples: ArrayDeque<Int> = ArrayDeque(MAX_OCR_SAMPLES)
        ) {
            fun addOcrSample(ms: Long) {
                if (ms <= 0L) return
                val bounded = ms.coerceAtMost(60_000L).toInt()
                if (ocrSamples.size >= MAX_OCR_SAMPLES) {
                    ocrSamples.removeFirst()
                }
                ocrSamples.addLast(bounded)
            }

            fun toWireJson(): JSONObject {
                val p50 = computePercentile(ocrSamples.toList(), 50)
                val p95Raw = computePercentile(ocrSamples.toList(), 95)
                val p95 = maxOf(p50, p95Raw)
                return JSONObject()
                    .put("offersSeen", offersSeen)
                    .put("offersAcceptedAuto", offersAcceptedAuto)
                    .put("offersAcceptedManual", offersAcceptedManual)
                    .put("offersRejected", offersRejected)
                    .put("betaParseOk", betaParseOk)
                    .put("betaParseIncomplete", betaParseIncomplete)
                    .put("betaParseErrors", betaParseErrors)
                    .put("ocrP50Ms", p50)
                    .put("ocrP95Ms", p95)
            }

            fun toPersistJson(): JSONObject {
                val arr = JSONArray()
                ocrSamples.forEach { arr.put(it) }
                return JSONObject()
                    .put("offersSeen", offersSeen)
                    .put("offersAcceptedAuto", offersAcceptedAuto)
                    .put("offersAcceptedManual", offersAcceptedManual)
                    .put("offersRejected", offersRejected)
                    .put("betaParseOk", betaParseOk)
                    .put("betaParseIncomplete", betaParseIncomplete)
                    .put("betaParseErrors", betaParseErrors)
                    .put("ocrSamples", arr)
            }
        }

        private val lock = Any()
        private val inFlight = AtomicBoolean(false)

        private var loaded = false
        private var date: String = ""
        private var vehicle: String = "moto"
        private var zonesEnabled: Boolean = false
        private var onlineMinutes: Int = 0
        private var dirty: Boolean = false
        private var firstDirtyAtMs: Long = 0L
        private var firstAcceptFlushed: Boolean = false
        private var lastFlushAtMs: Long = 0L
        private var lastFailedAttemptAtMs: Long = 0L
        private var mutationSeq: Long = 0L
        private val platforms = LinkedHashMap<String, PlatformStats>()
        private val backlog = LinkedHashMap<String, JSONObject>()
        private var cleared = false

        private fun archiveDayLocked() {
            if (dirty && date.isNotEmpty()) {
                backlog[date] = buildPayloadLocked(REASON_PERIODIC)
                while (backlog.size > 7) backlog.remove(backlog.keys.first())
            }
        }

        private fun ensureLoadedLocked(nowMs: Long) {
            val today = dayKey(nowMs)
            if (!loaded) {
                loaded = true
                restoreLocked(today)
            }
            if (date != today) {
                archiveDayLocked()
                resetForNewDayLocked(today)
                persistLocked()
            }
        }

        private fun resetForNewDayLocked(today: String) {
            date = today
            onlineMinutes = 0
            dirty = false
            firstDirtyAtMs = 0L
            firstAcceptFlushed = false
            lastFlushAtMs = 0L
            lastFailedAttemptAtMs = 0L
            platforms.clear()
            mutationSeq++
        }

        private fun markDirtyLocked(nowMs: Long) {
            if (!dirty || firstDirtyAtMs == 0L) {
                firstDirtyAtMs = nowMs
            }
            dirty = true
            mutationSeq++
        }

        private fun restoreLocked(today: String) {
            val raw = runCatching { prefs.getString(KEY_STATE, null) }.getOrNull()
            if (raw.isNullOrBlank()) {
                date = today
                return
            }
            val j = runCatching { JSONObject(raw) }.getOrNull() ?: run {
                date = today
                return
            }
            val savedDate = j.optString("date", "")
            val pending = j.optJSONArray("backlog")
            if (pending != null) for (i in 0 until pending.length()) {
                val item = pending.optJSONObject(i) ?: continue
                backlog[item.optString("date")] = item
            }
            date = savedDate
            vehicle = normalizeVehicle(j.optString("vehicle", "moto"))
            zonesEnabled = j.optBoolean("zonesEnabled", false)
            onlineMinutes = j.optInt("onlineMinutes", 0).coerceIn(0, 1440)
            dirty = j.optBoolean("dirty", false)
            firstDirtyAtMs = j.optLong("firstDirtyAtMs", 0L).coerceAtLeast(0L)
            firstAcceptFlushed = j.optBoolean("firstAcceptFlushed", false)
            lastFlushAtMs = j.optLong("lastFlushAtMs", 0L).coerceAtLeast(0L)
            platforms.clear()
            val platObj = j.optJSONObject("platforms")
            if (platObj != null) {
                val keys = platObj.keys()
                while (keys.hasNext()) {
                    val rawKey = keys.next()
                    val key = normalizePlatformKey(rawKey) ?: continue
                    val po = platObj.optJSONObject(rawKey) ?: continue
                    val ps = PlatformStats(
                        offersSeen = po.optInt("offersSeen", 0).coerceIn(0, 50_000),
                        offersAcceptedAuto = po.optInt("offersAcceptedAuto", 0).coerceIn(0, 20_000),
                        offersAcceptedManual = po.optInt("offersAcceptedManual", 0).coerceIn(0, 20_000),
                        offersRejected = po.optInt("offersRejected", 0).coerceIn(0, 50_000),
                        betaParseOk = po.optInt("betaParseOk", 0).coerceIn(0, 50_000),
                        betaParseIncomplete = po.optInt("betaParseIncomplete", 0).coerceIn(0, 50_000),
                        betaParseErrors = po.optInt("betaParseErrors", 0).coerceIn(0, 50_000)
                    )
                    val samples = po.optJSONArray("ocrSamples")
                    if (samples != null) {
                        for (i in 0 until samples.length()) {
                            ps.addOcrSample(samples.optLong(i, 0L))
                        }
                    }
                    platforms[key] = ps
                }
            }
        }

        private fun persistLocked() {
            val platObj = JSONObject()
            for ((k, v) in platforms) {
                platObj.put(k, v.toPersistJson())
            }
            val state = JSONObject()
                .put("date", date)
                .put("vehicle", vehicle)
                .put("zonesEnabled", zonesEnabled)
                .put("onlineMinutes", onlineMinutes)
                .put("dirty", dirty)
                .put("backlog", JSONArray(backlog.values.toList()))
                .put("firstDirtyAtMs", firstDirtyAtMs)
                .put("firstAcceptFlushed", firstAcceptFlushed)
                .put("lastFlushAtMs", lastFlushAtMs)
                .put("platforms", platObj)
            runCatching { prefs.edit().putString(KEY_STATE, state.toString()).apply() }
        }

        private fun statsForLocked(key: String): PlatformStats =
            platforms.getOrPut(key) { PlatformStats() }

        private fun buildPayloadLocked(reason: String): JSONObject {
            val platObj = JSONObject()
            for ((k, v) in platforms) {
                platObj.put(k, v.toWireJson())
            }
            val safeChannel = if (channel == "play") "play" else "sideload"
            val safeReason = when (reason) {
                REASON_FIRST_ACCEPT, REASON_PERIODIC, REASON_SHIFT_END -> reason
                else -> REASON_PERIODIC
            }
            return JSONObject()
                .put("date", date)
                .put("channel", safeChannel)
                .put("appVersion", appVersion.coerceAtLeast(0))
                .put("vehicle", vehicle)
                .put("zonesEnabled", zonesEnabled)
                .put("onlineMinutes", onlineMinutes)
                .put("reason", safeReason)
                .put("platforms", platObj)
        }

        fun recordOfferSeen(platformKey: String, vehicle: String, zonesEnabled: Boolean) {
            val key = normalizePlatformKey(platformKey) ?: return
            synchronized(lock) {
                val nowMs = clock()
                ensureLoadedLocked(nowMs)
                this.vehicle = normalizeVehicle(vehicle)
                this.zonesEnabled = zonesEnabled
                val s = statsForLocked(key)
                s.offersSeen = (s.offersSeen + 1).coerceAtMost(50_000)
                markDirtyLocked(nowMs)
                persistLocked()
            }
        }

        fun recordOfferAccepted(platformKey: String, auto: Boolean, vehicle: String, zonesEnabled: Boolean) {
            val key = normalizePlatformKey(platformKey) ?: return
            var shouldFlushFirstAccept = false
            synchronized(lock) {
                val nowMs = clock()
                ensureLoadedLocked(nowMs)
                this.vehicle = normalizeVehicle(vehicle)
                this.zonesEnabled = zonesEnabled
                val s = statsForLocked(key)
                if (auto) {
                    s.offersAcceptedAuto = (s.offersAcceptedAuto + 1).coerceAtMost(20_000)
                } else {
                    s.offersAcceptedManual = (s.offersAcceptedManual + 1).coerceAtMost(20_000)
                }
                markDirtyLocked(nowMs)
                if (!firstAcceptFlushed) {
                    firstAcceptFlushed = true
                    shouldFlushFirstAccept = true
                }
                persistLocked()
            }
            if (shouldFlushFirstAccept) {
                triggerFlushAsync(REASON_FIRST_ACCEPT)
            }
        }

        fun recordOfferRejected(platformKey: String, vehicle: String, zonesEnabled: Boolean) {
            val key = normalizePlatformKey(platformKey) ?: return
            synchronized(lock) {
                val nowMs = clock()
                ensureLoadedLocked(nowMs)
                this.vehicle = normalizeVehicle(vehicle)
                this.zonesEnabled = zonesEnabled
                val s = statsForLocked(key)
                s.offersRejected = (s.offersRejected + 1).coerceAtMost(50_000)
                markDirtyLocked(nowMs)
                persistLocked()
            }
        }

        fun recordBetaObservation(
            platformKey: String,
            parseOk: Boolean,
            incomplete: Boolean,
            hadError: Boolean,
            ocrMs: Long,
            vehicle: String,
            zonesEnabled: Boolean
        ) {
            val key = normalizePlatformKey(platformKey) ?: return
            synchronized(lock) {
                val nowMs = clock()
                ensureLoadedLocked(nowMs)
                this.vehicle = normalizeVehicle(vehicle)
                this.zonesEnabled = zonesEnabled
                val s = statsForLocked(key)
                if (parseOk && !incomplete && !hadError) s.betaParseOk = (s.betaParseOk + 1).coerceAtMost(50_000)
                if (incomplete && !hadError) s.betaParseIncomplete = (s.betaParseIncomplete + 1).coerceAtMost(50_000)
                if (hadError) s.betaParseErrors = (s.betaParseErrors + 1).coerceAtMost(50_000)
                if (ocrMs > 0L) s.addOcrSample(ocrMs)
                markDirtyLocked(nowMs)
                persistLocked()
            }
        }

        fun recordOnlineMinutes(deltaMinutes: Int, vehicle: String, zonesEnabled: Boolean) {
            if (deltaMinutes <= 0) return
            synchronized(lock) {
                val nowMs = clock()
                ensureLoadedLocked(nowMs)
                this.vehicle = normalizeVehicle(vehicle)
                this.zonesEnabled = zonesEnabled
                onlineMinutes = (onlineMinutes + deltaMinutes).coerceIn(0, 1440)
                markDirtyLocked(nowMs)
                persistLocked()
            }
        }

        fun maybeFlushPeriodic(): Boolean {
            val nowMs = clock()
            val shouldFlush = synchronized(lock) {
                ensureLoadedLocked(nowMs)
                val anchor = if (lastFlushAtMs > 0L) lastFlushAtMs else firstDirtyAtMs
                val backoffActive = lastFailedAttemptAtMs > 0L &&
                    (nowMs - lastFailedAttemptAtMs) in 0L until FAILURE_RETRY_BACKOFF_MS
                !backoffActive && (backlog.isNotEmpty() || (dirty && anchor > 0L && nowMs - anchor >= PERIODIC_INTERVAL_MS))
            }
            if (!shouldFlush) return false
            return triggerFlushAsync(REASON_PERIODIC)
        }

        fun flushOnShiftEnd(): Boolean {
            val shouldFlush = synchronized(lock) {
                ensureLoadedLocked(clock())
                // Permite novo flush imediato no 1o aceite caso o motorista inicie outro turno hoje
                firstAcceptFlushed = false
                persistLocked()
                dirty || backlog.isNotEmpty()
            }
            if (!shouldFlush) return false
            return triggerFlushAsync(REASON_SHIFT_END)
        }

        fun snapshotPayload(reason: String = REASON_PERIODIC): JSONObject = synchronized(lock) {
            ensureLoadedLocked(clock())
            buildPayloadLocked(reason)
        }

        fun isDirty(): Boolean = synchronized(lock) {
            ensureLoadedLocked(clock())
            dirty
        }

        fun clearLocal() {
            synchronized(lock) {
                cleared = true
                backlog.clear()
                loaded = false
                date = ""
                vehicle = "moto"
                zonesEnabled = false
                onlineMinutes = 0
                dirty = false
                firstDirtyAtMs = 0L
                firstAcceptFlushed = false
                lastFlushAtMs = 0L
                lastFailedAttemptAtMs = 0L
                platforms.clear()
                mutationSeq++
                runCatching { prefs.edit().clear().commit() }
            }
        }

        private fun triggerFlushAsync(reason: String): Boolean {
            if (!inFlight.compareAndSet(false, true)) return false
            val snapshotSeq: Long
            val snapshotDate: String
            val payload: JSONObject
            val pending: List<Pair<String, JSONObject>>
            synchronized(lock) {
                ensureLoadedLocked(clock())
                snapshotSeq = mutationSeq
                snapshotDate = date
                payload = buildPayloadLocked(reason)
                pending = backlog.toList()
            }
            try {
                executor {
                    try {
                        for ((key, old) in pending) {
                            if (synchronized(lock) { cleared }) return@executor
                            val sent = runCatching { transport(old) }.getOrDefault(false)
                            synchronized(lock) {
                                if (!cleared && sent) {
                                    backlog.remove(key)
                                    persistLocked()
                                } else if (!sent) lastFailedAttemptAtMs = clock()
                            }
                            if (!sent) return@executor
                        }
                        if (synchronized(lock) { cleared || !dirty }) return@executor
                        val ok = runCatching { transport(payload) }.getOrDefault(false)
                        val finishedAt = clock()
                        synchronized(lock) {
                            if (date == snapshotDate) {
                                if (ok) {
                                    lastFlushAtMs = finishedAt
                                    lastFailedAttemptAtMs = 0L
                                    if (mutationSeq == snapshotSeq) {
                                        dirty = false
                                        firstDirtyAtMs = 0L
                                    }
                                    persistLocked()
                                } else {
                                    lastFailedAttemptAtMs = finishedAt
                                }
                            }
                        }
                    } finally {
                        inFlight.set(false)
                    }
                }
                return true
            } catch (_: Throwable) {
                inFlight.set(false)
                return false
            }
        }
    }
}
