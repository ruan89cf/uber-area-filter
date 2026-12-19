package com.ligeirinho.filtrocorridas

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.VehicleProfile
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
 * Testes da migracao preguicosa de combustivel por veiculo (2C: Moto x Carro) e das opcoes visuais
 * opt-in 3A (`showProfitMarginPct` e `colorBlindMode`) no [ConfigRepository].
 */
class VehicleFuelMigrationTest {

    private class InMemoryPrefs : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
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
    fun cleanInstallKeeps3aOptInsOffAndSafePerVehicleDefaults() {
        val tmpDir = Files.createTempDirectory("ligeirinho_2c_clean").toFile()
        try {
            val prefs = InMemoryPrefs()
            val repo = ConfigRepository(fakeContext(prefs, tmpDir))
            val cfg = repo.load()

            assertFalse("showProfitMarginPct deve comecar false", cfg.showProfitMarginPct)
            assertEquals("colorBlindMode deve comecar normal", "normal", cfg.colorBlindMode)
            assertEquals(FilterConfig.FUEL_GASOLINA, cfg.fuelType)
            assertEquals(6.29, cfg.fuelPricePerUnit, 0.001)
            assertEquals(47.0, cfg.kmPerUnit, 0.001)

            val carroFuel = repo.loadVehicleFuel(VehicleProfile.CARRO)
            assertEquals(FilterConfig.FUEL_GASOLINA, carroFuel.fuelType)
            assertEquals(6.29, carroFuel.fuelPricePerUnit, 0.001)
            assertEquals(10.0, carroFuel.kmPerUnit, 0.001)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun optInVisualSettingsPersistAndFallbackGracefully() {
        val tmpDir = Files.createTempDirectory("ligeirinho_3a_persist").toFile()
        try {
            val prefs = InMemoryPrefs()
            val repo = ConfigRepository(fakeContext(prefs, tmpDir))
            val base = repo.load()

            repo.save(base.copy(showProfitMarginPct = true, colorBlindMode = "deuteranopia"))
            ConfigRepository.invalidateCache()
            val reloaded = repo.load()
            assertTrue(reloaded.showProfitMarginPct)
            assertEquals("deuteranopia", reloaded.colorBlindMode)
            assertEquals(true, prefs.map["v4_show_profit_margin_pct"])
            assertEquals("deuteranopia", prefs.map["v4_color_blind_mode"])

            // Valor desconhecido cai de volta em "normal"
            prefs.edit().putString("v4_color_blind_mode", "desconhecido").apply()
            ConfigRepository.invalidateCache()
            assertEquals("normal", repo.load().colorBlindMode)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun lazyMigrationReadsLegacyKeysWithoutOverwritingAndDoesNotLeakToOtherVehicle() {
        val tmpDir = Files.createTempDirectory("ligeirinho_2c_legacy").toFile()
        try {
            val prefs = InMemoryPrefs()
            // Simula instalacao antiga (apenas chaves legadas preenchidas, sem v4_moto_* / v4_carro_*)
            prefs.edit()
                .putBoolean("defaults_v2_applied", true)
                .putString("fuel_type", FilterConfig.FUEL_ETANOL)
                .putLong("fuel_price_per_unit", java.lang.Double.doubleToRawLongBits(4.19))
                .putLong("km_per_unit", java.lang.Double.doubleToRawLongBits(36.5))
                .apply()

            val repo = ConfigRepository(fakeContext(prefs, tmpDir))
            val loaded = repo.load()

            // Veiculo ativo (MOTO) herda valores legados
            assertEquals(FilterConfig.FUEL_ETANOL, loaded.fuelType)
            assertEquals(4.19, loaded.fuelPricePerUnit, 0.001)
            assertEquals(36.5, loaded.kmPerUnit, 0.001)

            // Chaves legadas NAO foram apagadas nem sobrescritas pela leitura
            assertEquals(FilterConfig.FUEL_ETANOL, prefs.getString("fuel_type", null))
            assertFalse("Leitura preguicosa nao precisa gravar v4_moto_fuel_type antes de salvar", prefs.contains("v4_moto_fuel_type"))

            // Veiculo inativo (CARRO) usa padroes seguros do carro sem herdar o etanol/36.5 da moto!
            val carroFuel = repo.loadVehicleFuel(VehicleProfile.CARRO)
            assertEquals(FilterConfig.FUEL_GASOLINA, carroFuel.fuelType)
            assertEquals(6.29, carroFuel.fuelPricePerUnit, 0.001)
            assertEquals(10.0, carroFuel.kmPerUnit, 0.001)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun switchingMotoCarroMotoPreservesIndependentFuelAndKeepsLegacySynced() {
        val tmpDir = Files.createTempDirectory("ligeirinho_2c_switch").toFile()
        try {
            val prefs = InMemoryPrefs()
            prefs.edit()
                .putBoolean("defaults_v2_applied", true)
                .putString("fuel_type", FilterConfig.FUEL_ETANOL)
                .putLong("fuel_price_per_unit", java.lang.Double.doubleToRawLongBits(4.25))
                .putLong("km_per_unit", java.lang.Double.doubleToRawLongBits(38.0))
                .apply()

            val repo = ConfigRepository(fakeContext(prefs, tmpDir))

            // 1) Troca MOTO -> CARRO: preserva MOTO em v4_moto_* e carrega defaults de CARRO sem vazamento
            val carroOnFirstSwitch = repo.switchVehicleProfile(VehicleProfile.CARRO)
            assertEquals(VehicleProfile.CARRO, repo.loadVehicleProfile())
            assertEquals(FilterConfig.FUEL_GASOLINA, carroOnFirstSwitch.fuelType)
            assertEquals(6.29, carroOnFirstSwitch.fuelPricePerUnit, 0.001)
            assertEquals(10.0, carroOnFirstSwitch.kmPerUnit, 0.001)
            // Legacy sincronizado com o veiculo ativo (CARRO) para rollback seguro
            assertEquals(FilterConfig.FUEL_GASOLINA, prefs.getString("fuel_type", null))
            assertEquals(10.0, java.lang.Double.longBitsToDouble(prefs.getLong("km_per_unit", 0L)), 0.001)
            // MOTO preservada em v4_moto_*
            val savedMoto = repo.loadVehicleFuel(VehicleProfile.MOTO)
            assertEquals(FilterConfig.FUEL_ETANOL, savedMoto.fuelType)
            assertEquals(4.25, savedMoto.fuelPricePerUnit, 0.001)
            assertEquals(38.0, savedMoto.kmPerUnit, 0.001)

            // 2) Motorista configura GNV no CARRO
            repo.saveVehicleFuel(VehicleProfile.CARRO, FilterConfig.FUEL_GNV, 4.89, 13.5)
            val carroCfg = repo.load()
            assertEquals(FilterConfig.FUEL_GNV, carroCfg.fuelType)
            assertEquals(4.89, carroCfg.fuelPricePerUnit, 0.001)
            assertEquals(13.5, carroCfg.kmPerUnit, 0.001)
            assertEquals(FilterConfig.FUEL_GNV, prefs.getString("fuel_type", null))
            assertEquals(FilterConfig.FUEL_GNV, prefs.getString("v4_carro_fuel_type", null))

            // 3) Troca de volta CARRO -> MOTO: restaura Etanol 4.25 / 38.0 da MOTO + sincroniza legacy
            val motoRestored = repo.switchVehicleProfile(VehicleProfile.MOTO)
            assertEquals(VehicleProfile.MOTO, repo.loadVehicleProfile())
            assertEquals(FilterConfig.FUEL_ETANOL, motoRestored.fuelType)
            assertEquals(4.25, motoRestored.fuelPricePerUnit, 0.001)
            assertEquals(38.0, motoRestored.kmPerUnit, 0.001)
            assertEquals(FilterConfig.FUEL_ETANOL, prefs.getString("fuel_type", null))
            assertEquals(4.25, java.lang.Double.longBitsToDouble(prefs.getLong("fuel_price_per_unit", 0L)), 0.001)

            // CARRO continua intacto com GNV
            val carroStillSaved = repo.loadVehicleFuel(VehicleProfile.CARRO)
            assertEquals(FilterConfig.FUEL_GNV, carroStillSaved.fuelType)
            assertEquals(4.89, carroStillSaved.fuelPricePerUnit, 0.001)
            assertEquals(13.5, carroStillSaved.kmPerUnit, 0.001)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun editingInactiveVehicleDoesNotMutateActiveConfigOrLegacyKeys() {
        val tmpDir = Files.createTempDirectory("ligeirinho_2c_inactive").toFile()
        try {
            val prefs = InMemoryPrefs()
            val repo = ConfigRepository(fakeContext(prefs, tmpDir))
            repo.saveVehicleFuel(VehicleProfile.MOTO, FilterConfig.FUEL_GASOLINA, 6.19, 44.0)

            // Edita CARRO enquanto MOTO esta ativa
            repo.saveVehicleFuel(VehicleProfile.CARRO, FilterConfig.FUEL_ELETRICO, 0.95, 6.5)

            // MOTO ativa e chaves legadas continuam intactas
            val cfg = repo.load()
            assertEquals(FilterConfig.FUEL_GASOLINA, cfg.fuelType)
            assertEquals(6.19, cfg.fuelPricePerUnit, 0.001)
            assertEquals(44.0, cfg.kmPerUnit, 0.001)
            assertEquals(FilterConfig.FUEL_GASOLINA, prefs.getString("fuel_type", null))

            // CARRO salvo corretamente
            val carro = repo.loadVehicleFuel(VehicleProfile.CARRO)
            assertEquals(FilterConfig.FUEL_ELETRICO, carro.fuelType)
            assertEquals(0.95, carro.fuelPricePerUnit, 0.001)
            assertEquals(6.5, carro.kmPerUnit, 0.001)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun undoSnapshotRestoresBothVehiclesFuelAndActiveProfile() {
        val tmpDir = Files.createTempDirectory("ligeirinho_2c_undo").toFile()
        try {
            val prefs = InMemoryPrefs()
            val repo = ConfigRepository(fakeContext(prefs, tmpDir))
            repo.saveVehicleFuel(VehicleProfile.MOTO, FilterConfig.FUEL_ETANOL, 4.10, 34.0)
            repo.saveVehicleFuel(VehicleProfile.CARRO, FilterConfig.FUEL_GNV, 4.75, 12.5)

            val beforeVehicle = repo.loadVehicleProfile()
            val beforeCfg = repo.load()
            val beforeMoto = repo.loadVehicleFuel(VehicleProfile.MOTO)
            val beforeCarro = repo.loadVehicleFuel(VehicleProfile.CARRO)

            // Troca para CARRO
            repo.switchVehicleProfile(VehicleProfile.CARRO)
            assertEquals(VehicleProfile.CARRO, repo.loadVehicleProfile())
            assertEquals(FilterConfig.FUEL_GNV, repo.load().fuelType)

            // Undo (mesmo padrao do V7Sheets.v7SelectVehicle)
            repo.saveVehicleProfile(beforeVehicle)
            repo.saveVehicleFuel(VehicleProfile.MOTO, beforeMoto)
            repo.saveVehicleFuel(VehicleProfile.CARRO, beforeCarro)
            repo.save(beforeCfg)

            assertEquals(VehicleProfile.MOTO, repo.loadVehicleProfile())
            val restored = repo.load()
            assertEquals(FilterConfig.FUEL_ETANOL, restored.fuelType)
            assertEquals(4.10, restored.fuelPricePerUnit, 0.001)
            assertEquals(34.0, restored.kmPerUnit, 0.001)
            val restoredCarro = repo.loadVehicleFuel(VehicleProfile.CARRO)
            assertEquals(FilterConfig.FUEL_GNV, restoredCarro.fuelType)
            assertEquals(4.75, restoredCarro.fuelPricePerUnit, 0.001)
            assertEquals(12.5, restoredCarro.kmPerUnit, 0.001)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
