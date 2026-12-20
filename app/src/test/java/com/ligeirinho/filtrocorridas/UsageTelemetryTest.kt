package com.ligeirinho.filtrocorridas

import android.content.SharedPreferences
import com.ligeirinho.filtrocorridas.account.UsageTelemetry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime
import java.time.ZoneId

class UsageTelemetryTest {

    private class InMemoryPrefs : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            map[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var cleared = false
            private val removed = LinkedHashSet<String>()

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    private fun brtEpochMs(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneId.of("America/Sao_Paulo"))
            .toInstant()
            .toEpochMilli()

    @Test
    fun serializedPayloadContainsZeroPiiAndStrictAllowlistOnly() {
        val prefs = InMemoryPrefs()
        val nowMs = brtEpochMs(2026, 12, 19, 10, 0)
        val sent = mutableListOf<JSONObject>()
        val engine = UsageTelemetry.Engine(
            prefs = prefs,
            clock = { nowMs },
            channel = "play",
            appVersion = 78,
            executor = { it() },
            transport = { payload ->
                sent.add(payload)
                true
            }
        )

        // Tentativas com chaves livres / PII devem ser descartadas silenciosamente
        engine.recordOfferSeen("Rua das Flores 123, Copacabana", "motorista@email.com", zonesEnabled = false)
        engine.recordOfferAccepted("Joao Silva -22.97,-43.18", auto = true, vehicle = "carro", zonesEnabled = false)
        assertEquals("Plataforma nao allowlisted nunca deve disparar envio", 0, sent.size)

        // Plataformas validas
        engine.recordOfferSeen("uber", "motorista@email.com", zonesEnabled = false)
        engine.recordOfferRejected("99", "moto", zonesEnabled = false)
        engine.recordBetaObservation("ifood", parseOk = true, incomplete = false, hadError = false, ocrMs = 145L, vehicle = "moto", zonesEnabled = false)
        engine.recordOfferAccepted("uber", auto = false, vehicle = "moto", zonesEnabled = false)

        assertEquals(1, sent.size)
        val payload = sent[0]
        val raw = payload.toString()

        // Zero PII
        assertFalse(raw.contains("Rua das Flores"))
        assertFalse(raw.contains("Copacabana"))
        assertFalse(raw.contains("Joao Silva"))
        assertFalse(raw.contains("motorista@email.com"))
        assertFalse(raw.contains("-22.97"))
        assertTrue("Payload deve ficar muito abaixo de 4 KB", raw.toByteArray(Charsets.UTF_8).size < UsageTelemetry.MAX_PAYLOAD_BYTES)

        // Somente chaves top-level permitidas
        val expectedTopKeys = setOf("date", "channel", "appVersion", "vehicle", "zonesEnabled", "onlineMinutes", "reason", "platforms")
        val actualTopKeys = payload.keys().asSequence().toSet()
        assertEquals(expectedTopKeys, actualTopKeys)

        assertEquals("2026-12-19", payload.getString("date"))
        assertEquals("play", payload.getString("channel"))
        assertEquals(78, payload.getInt("appVersion"))
        assertEquals("moto", payload.getString("vehicle"))
        assertFalse(payload.getBoolean("zonesEnabled"))
        assertEquals(UsageTelemetry.REASON_FIRST_ACCEPT, payload.getString("reason"))

        val plats = payload.getJSONObject("platforms")
        assertEquals(setOf("uber", "99", "ifood_beta"), plats.keys().asSequence().toSet())
    }

    @Test
    fun firstAcceptTriggersImmediateFlushEvenWithZonesOffWhileRejectsNeverFlush() {
        val prefs = InMemoryPrefs()
        var nowMs = brtEpochMs(2026, 12, 19, 11, 0)
        val sent = mutableListOf<JSONObject>()
        val engine = UsageTelemetry.Engine(
            prefs = prefs,
            clock = { nowMs },
            channel = "sideload",
            appVersion = 78,
            executor = { it() },
            transport = { payload ->
                sent.add(payload)
                true
            }
        )

        // Rejeicoes e visualizacoes nunca fazem chamada de rede
        repeat(12) {
            engine.recordOfferSeen("uber", "moto", zonesEnabled = false)
            engine.recordOfferRejected("uber", "moto", zonesEnabled = false)
        }
        assertEquals(0, sent.size)

        // 1o aceite do turno dispara flush imediato com reason=first_accept e zonesEnabled=false
        engine.recordOfferAccepted("uber", auto = false, vehicle = "moto", zonesEnabled = false)
        assertEquals(1, sent.size)
        assertEquals(UsageTelemetry.REASON_FIRST_ACCEPT, sent[0].getString("reason"))
        assertFalse(sent[0].getBoolean("zonesEnabled"))
        val uber1 = sent[0].getJSONObject("platforms").getJSONObject("uber")
        assertEquals(12, uber1.getInt("offersSeen"))
        assertEquals(12, uber1.getInt("offersRejected"))
        assertEquals(1, uber1.getInt("offersAcceptedManual"))
        assertEquals(0, uber1.getInt("offersAcceptedAuto"))
        assertFalse(engine.isDirty())

        // 2o e 3o aceites no mesmo turno NAO disparam rede imediata (ficam em lote)
        nowMs += 3 * 60_000L
        engine.recordOfferAccepted("uber", auto = true, vehicle = "moto", zonesEnabled = false)
        engine.recordOfferAccepted("99", auto = false, vehicle = "moto", zonesEnabled = false)
        assertEquals(1, sent.size)
        assertTrue(engine.isDirty())
    }

    @Test
    fun periodicFlushBatchesEvery45MinutesAndShiftEndFlushesImmediately() {
        val prefs = InMemoryPrefs()
        var nowMs = brtEpochMs(2026, 12, 19, 14, 0)
        val sent = mutableListOf<JSONObject>()
        val engine = UsageTelemetry.Engine(
            prefs = prefs,
            clock = { nowMs },
            channel = "play",
            appVersion = 78,
            executor = { it() },
            transport = { payload ->
                sent.add(payload)
                true
            }
        )

        engine.recordOfferSeen("99", "carro", zonesEnabled = true)
        engine.recordOfferRejected("99", "carro", zonesEnabled = true)
        engine.recordOnlineMinutes(15, "carro", zonesEnabled = true)

        // Antes de 45 min nao envia
        nowMs += 44 * 60_000L
        assertFalse(engine.maybeFlushPeriodic())
        assertEquals(0, sent.size)

        // Com 45 min envia lote periodico
        nowMs += 1 * 60_000L
        assertTrue(engine.maybeFlushPeriodic())
        assertEquals(1, sent.size)
        assertEquals(UsageTelemetry.REASON_PERIODIC, sent[0].getString("reason"))
        assertEquals(15, sent[0].getInt("onlineMinutes"))
        assertEquals("carro", sent[0].getString("vehicle"))
        assertTrue(sent[0].getBoolean("zonesEnabled"))
        assertFalse(engine.isDirty())

        // Sem novos eventos, maybeFlushPeriodic nao envia mesmo depois de mais 60 min
        nowMs += 60 * 60_000L
        assertFalse(engine.maybeFlushPeriodic())
        assertEquals(1, sent.size)

        // Novo evento + fim de turno envia imediatamente com reason=shift_end
        engine.recordOnlineMinutes(30, "carro", zonesEnabled = true)
        assertTrue(engine.flushOnShiftEnd())
        assertEquals(2, sent.size)
        assertEquals(UsageTelemetry.REASON_SHIFT_END, sent[1].getString("reason"))
        assertEquals(45, sent[1].getInt("onlineMinutes"))

        // Novo turno no mesmo dia dispara first_accept de novo preservando contadores acumulados
        engine.recordOfferAccepted("99", auto = true, vehicle = "carro", zonesEnabled = true)
        assertEquals(3, sent.size)
        assertEquals(UsageTelemetry.REASON_FIRST_ACCEPT, sent[2].getString("reason"))
        assertEquals(45, sent[2].getInt("onlineMinutes"))
        assertEquals(1, sent[2].getJSONObject("platforms").getJSONObject("99").getInt("offersAcceptedAuto"))
    }

    @Test
    fun countersAreIdempotentAcrossRestartAndSwallowNetworkErrors() {
        val prefs = InMemoryPrefs()
        var nowMs = brtEpochMs(2026, 12, 19, 16, 0)
        var shouldThrow = true
        val sent = mutableListOf<JSONObject>()

        val engine1 = UsageTelemetry.Engine(
            prefs = prefs,
            clock = { nowMs },
            channel = "sideload",
            appVersion = 78,
            executor = { it() },
            transport = { payload ->
                if (shouldThrow) throw RuntimeException("Sem internet")
                sent.add(payload)
                true
            }
        )

        // Erro de rede engolido silenciosamente; estado permanece dirty para retry
        engine1.recordOfferSeen("uber", "moto", zonesEnabled = false)
        engine1.recordOfferAccepted("uber", auto = false, vehicle = "moto", zonesEnabled = false)
        assertEquals(0, sent.size)
        assertTrue(engine1.isDirty())

        // Simula reinicio do processo: carrega o mesmo SharedPreferences sem perder nem duplicar contadores
        shouldThrow = false
        nowMs += 10 * 60_000L
        val engine2 = UsageTelemetry.Engine(
            prefs = prefs,
            clock = { nowMs },
            channel = "sideload",
            appVersion = 78,
            executor = { it() },
            transport = { payload ->
                sent.add(payload)
                true
            }
        )
        assertTrue(engine2.isDirty())
        assertTrue(engine2.flushOnShiftEnd())
        assertEquals(1, sent.size)
        val uber = sent[0].getJSONObject("platforms").getJSONObject("uber")
        assertEquals(1, uber.getInt("offersSeen"))
        assertEquals(1, uber.getInt("offersAcceptedManual"))
    }

    @Test
    fun singleFlightGuardPreventsConcurrentRequestsAndPreservesMidFlightMutations() {
        val prefs = InMemoryPrefs()
        val nowMs = brtEpochMs(2026, 12, 19, 17, 0)
        val pendingTasks = ArrayDeque<() -> Unit>()
        val sent = mutableListOf<JSONObject>()

        val engine = UsageTelemetry.Engine(
            prefs = prefs,
            clock = { nowMs },
            channel = "play",
            appVersion = 78,
            executor = { task -> pendingTasks.addLast(task) },
            transport = { payload ->
                sent.add(payload)
                true
            }
        )

        engine.recordOfferAccepted("uber", auto = false, vehicle = "moto", zonesEnabled = false)
        assertEquals(1, pendingTasks.size)

        // Enquanto o 1o envio ainda esta em voo, outro flush nao inicia 2a requisicao paralela
        engine.recordOfferSeen("uber", "moto", zonesEnabled = false)
        assertFalse(engine.flushOnShiftEnd())
        assertEquals(1, pendingTasks.size)

        // Conclui 1o envio: como houve mutacao durante o voo, dirty deve continuar true!
        pendingTasks.removeFirst().invoke()
        assertEquals(1, sent.size)
        assertTrue("Mutacao durante requisicao em voo nao pode ser perdida", engine.isDirty())

        // Agora o proximo flush envia o contador atualizado
        assertTrue(engine.flushOnShiftEnd())
        assertEquals(1, pendingTasks.size)
        pendingTasks.removeFirst().invoke()
        assertEquals(2, sent.size)
        assertEquals(1, sent[1].getJSONObject("platforms").getJSONObject("uber").getInt("offersSeen"))
        assertFalse(engine.isDirty())
    }

    @Test
    fun boundedOcrLatencyComputesP50AndP95AndClearLocalWipesState() {
        val prefs = InMemoryPrefs()
        var nowMs = brtEpochMs(2026, 12, 19, 18, 0)
        val engine = UsageTelemetry.Engine(
            prefs = prefs,
            clock = { nowMs },
            channel = "sideload",
            appVersion = 78,
            executor = { it() },
            transport = { true }
        )

        // Insere 100 amostras antigas altas (5000 ms) e depois 64 amostras recentes de 100..730 ms
        repeat(100) {
            engine.recordBetaObservation("indrive_beta", parseOk = true, incomplete = false, hadError = false, ocrMs = 5000L, vehicle = "moto", zonesEnabled = true)
        }
        for (i in 1..UsageTelemetry.MAX_OCR_SAMPLES) {
            val ms = (100 + (i - 1) * 10).toLong() // 100, 110, ..., 730
            engine.recordBetaObservation("indrive_beta", parseOk = true, incomplete = (i % 8 == 0), hadError = (i == 64), ocrMs = ms, vehicle = "moto", zonesEnabled = true)
        }

        val snap = engine.snapshotPayload(UsageTelemetry.REASON_PERIODIC)
        val indrive = snap.getJSONObject("platforms").getJSONObject("indrive_beta")
        assertEquals(156, indrive.getInt("betaParseOk"))
        assertEquals(7, indrive.getInt("betaParseIncomplete"))
        assertEquals(1, indrive.getInt("betaParseErrors"))
        // Ring buffer limitado a 64 amostras recentes (100..730): p50 = 32o item = 410, p95 = 61o item = 700
        assertEquals(410, indrive.getInt("ocrP50Ms"))
        assertEquals(700, indrive.getInt("ocrP95Ms"))
        assertTrue(indrive.getInt("ocrP95Ms") >= indrive.getInt("ocrP50Ms"))

        // Virada de dia (BRT) zera contadores do dia anterior
        nowMs = brtEpochMs(2026, 12, 20, 8, 0)
        val nextDay = engine.snapshotPayload(UsageTelemetry.REASON_PERIODIC)
        assertEquals("2026-12-20", nextDay.getString("date"))
        assertEquals(0, nextDay.getJSONObject("platforms").length())

        // clearLocal limpa memoria e SharedPreferences
        engine.recordOfferSeen("uber", "moto", zonesEnabled = false)
        assertTrue(prefs.all.isNotEmpty())
        engine.clearLocal()
        assertTrue(prefs.all.isEmpty())
        assertEquals(0, engine.snapshotPayload().getJSONObject("platforms").length())
    }

    @Test
    fun periodicFlushBacksOffAfterNetworkFailureInsteadOfTightLooping() {
        val prefs = InMemoryPrefs()
        var nowMs = brtEpochMs(2026, 12, 19, 19, 0)
        var attempts = 0
        var shouldSucceed = false

        val engine = UsageTelemetry.Engine(
            prefs = prefs,
            clock = { nowMs },
            channel = "play",
            appVersion = 78,
            executor = { it() },
            transport = {
                attempts++
                shouldSucceed
            }
        )

        engine.recordOfferSeen("uber", "moto", zonesEnabled = false)
        nowMs += UsageTelemetry.PERIODIC_INTERVAL_MS

        // 1a tentativa falha (ex.: sem rede)
        assertTrue(engine.maybeFlushPeriodic())
        assertEquals(1, attempts)
        assertTrue(engine.isDirty())

        // Ticks seguintes do scanner (780ms .. 4m59s) NAO podem martelar rede
        nowMs += 780L
        assertFalse(engine.maybeFlushPeriodic())
        nowMs += 4 * 60_000L
        assertFalse(engine.maybeFlushPeriodic())
        assertEquals("Backoff deve evitar loop de rede em falha offline", 1, attempts)

        // Apos FAILURE_RETRY_BACKOFF_MS (5 min), tenta novamente e limpa dirty ao suceder
        shouldSucceed = true
        nowMs += 60_000L
        assertTrue(engine.maybeFlushPeriodic())
        assertEquals(2, attempts)
        assertFalse(engine.isDirty())
    }
}
