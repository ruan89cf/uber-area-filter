package com.ligeirinho.filtrocorridas

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Contratos de seguranca de instalacao limpa (D1):
 * - Em instalacao nova via [ConfigRepository], autoAccept/autoReject/autoContinue comecam desligados (`false`),
 *   mesmo que o construtor puro [FilterConfig] mantenha defaults internos diferentes para compatibilidade.
 * - `trafficTimeCheckEnabled` comeca `false` em MOTO e `true` em CARRO.
 * - [FilterConfig.forActions] bloqueia auto-aceite quando pausado, sem zonas ou sem area permitida.
 */
class DefaultContractsTest {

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
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    private fun fakeContext(prefs: InMemoryPrefs, tmpDir: File): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        override fun getExternalFilesDir(type: String?): File = tmpDir
        override fun getFilesDir(): File = tmpDir
    }

    @Before
    fun setUp() {
        ConfigRepository.invalidateCache()
    }

    @After
    fun tearDown() {
        ConfigRepository.invalidateCache()
    }

    @Test
    fun cleanInstallMotoStartsWithAllAutoActionsOffAndTrafficTimeOff() {
        val tmpDir = Files.createTempDirectory("ligeirinho_d1_moto").toFile()
        try {
            val prefs = InMemoryPrefs()
            val repo = ConfigRepository(fakeContext(prefs, tmpDir))
            val cfg = repo.load()

            // Contrato critico de seguranca: instalacao limpa nunca dispara toques automaticos sem escolha do motorista
            assertFalse("Instalacao limpa nao pode ativar autoAcceptInsideArea", cfg.autoAcceptInsideArea)
            assertFalse("Instalacao limpa nao pode ativar autoRejectEnabled", cfg.autoRejectEnabled)
            assertFalse("Instalacao limpa nao pode ativar autoClickContinueEnabled", cfg.autoClickContinueEnabled)

            // Rota real ligada; tempo com transito acompanha veiculo (MOTO = false)
            assertEquals(VehicleProfile.MOTO, repo.loadVehicleProfile())
            assertTrue("Trajeto real deve comecar ligado", cfg.trafficCheckEnabled)
            assertFalse("Em MOTO, tempo com transito deve comecar desligado", cfg.trafficTimeCheckEnabled)
            assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, cfg.effectiveTrafficRouteAction())
            assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, cfg.effectiveTrafficTimeAction())

            // Regras financeiras e filtros de fabrica
            assertFalse(cfg.filterByHourlyRateEnabled)
            assertEquals(25.0, cfg.minHourlyRate, 0.001)
            assertTrue(cfg.useNetHourlyRate)
            assertTrue(cfg.filterByPricePerKmEnabled)
            assertEquals(1.40, cfg.minPricePerKm, 0.001)
            assertTrue(cfg.filterByRatingEnabled)
            assertEquals(4.75, cfg.minRating, 0.001)
            assertTrue(cfg.filterByPickupDistEnabled)
            assertEquals(3.0, cfg.maxPickupDistanceKm, 0.001)
            assertEquals(6.29, cfg.fuelPricePerUnit, 0.001)
            assertFalse(cfg.saveRideScreenshotsEnabled)

            // forActions() preserva todas as acoes desligadas na instalacao limpa
            val actions = cfg.forActions()
            assertFalse(actions.autoAcceptInsideArea)
            assertFalse(actions.autoRejectEnabled)
            assertFalse(actions.autoAcceptInterZone)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun cleanInstallCarroStartsWithAllAutoActionsOffAndTrafficTimeOn() {
        val tmpDir = Files.createTempDirectory("ligeirinho_d1_carro").toFile()
        try {
            val prefs = InMemoryPrefs()
            val repo = ConfigRepository(fakeContext(prefs, tmpDir))
            repo.saveVehicleProfile(VehicleProfile.CARRO)
            ConfigRepository.invalidateCache()

            val cfg = repo.load()

            assertFalse("Instalacao limpa CARRO nao pode ativar autoAcceptInsideArea", cfg.autoAcceptInsideArea)
            assertFalse("Instalacao limpa CARRO nao pode ativar autoRejectEnabled", cfg.autoRejectEnabled)
            assertFalse("Instalacao limpa CARRO nao pode ativar autoClickContinueEnabled", cfg.autoClickContinueEnabled)

            // Em CARRO, trafficTimeCheckEnabled == true
            assertEquals(VehicleProfile.CARRO, repo.loadVehicleProfile())
            assertTrue("Trajeto real deve comecar ligado em CARRO", cfg.trafficCheckEnabled)
            assertTrue("Em CARRO, tempo com transito deve comecar ligado", cfg.trafficTimeCheckEnabled)
            assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, cfg.effectiveTrafficRouteAction())
            assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, cfg.effectiveTrafficTimeAction())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun forActionsEnforcesPauseZonesAndAllowedAreaGates() {
        val allowedZone = MapZone(
            id = 10L,
            name = "Zona Teste",
            mode = ZoneMode.ALLOWED,
            shape = ZoneShape.CIRCLE,
            centerLat = -22.85,
            centerLng = -43.26,
            radiusMeters = 1000.0
        )
        val blockedOnlyZone = allowedZone.copy(id = 11L, name = "Proibida", mode = ZoneMode.BLOCKED)

        val base = FilterConfig(
            autoAcceptInsideArea = true,
            autoRejectEnabled = true,
            autoAcceptInterZone = true,
            zonesEnabled = true,
            mapZones = listOf(allowedZone)
        )

        // 1) Com area permitida ativa e nao pausado: acoes liberadas
        assertTrue(base.hasAllowedArea)
        val active = base.forActions()
        assertTrue(active.autoAcceptInsideArea)
        assertTrue(active.autoRejectEnabled)
        assertTrue(active.autoAcceptInterZone)

        // 2) Em PAUSA: zera TODAS as acoes (aceitar, recusar e entre zonas)
        val paused = base.copy(actionsPaused = true).forActions()
        assertFalse(paused.autoAcceptInsideArea)
        assertFalse(paused.autoRejectEnabled)
        assertFalse(paused.autoAcceptInterZone)

        // 3) Com zonas desligadas: bloqueia auto-aceite, mas mantem auto-recusa pelos filtros financeiros
        val noZones = base.copy(zonesEnabled = false).forActions()
        assertFalse(noZones.autoAcceptInsideArea)
        assertFalse(noZones.autoAcceptInterZone)
        assertTrue(noZones.autoRejectEnabled)

        // 4) Sem area permitida (mesmo tendo zona proibida): nunca auto-aceita
        val noAllowed = base.copy(mapZones = listOf(blockedOnlyZone), allowedKeywords = emptyList())
        assertFalse(noAllowed.hasAllowedArea)
        val noAllowedActions = noAllowed.forActions()
        assertFalse(noAllowedActions.autoAcceptInsideArea)
        assertFalse(noAllowedActions.autoAcceptInterZone)
        assertFalse(noAllowed.effectiveRequireBoth)

        // 5) withInitialActions(false) desliga todas as acoes iniciais
        val manual = base.withInitialActions(automatic = false)
        assertFalse(manual.autoAcceptInsideArea)
        assertFalse(manual.autoRejectEnabled)
        assertFalse(manual.autoClickContinueEnabled)
        assertFalse(manual.autoAcceptInterZone)
    }
}
