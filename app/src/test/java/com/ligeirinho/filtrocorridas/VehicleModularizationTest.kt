package com.ligeirinho.filtrocorridas

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.AdaptiveScalePlanner
import com.ligeirinho.filtrocorridas.platforms.DriverFallbackModality
import com.ligeirinho.filtrocorridas.platforms.InMemoryPlatformPreferencesStore
import com.ligeirinho.filtrocorridas.platforms.PlatformId
import com.ligeirinho.filtrocorridas.platforms.PlatformProfileRegistry
import com.ligeirinho.filtrocorridas.platforms.PlatformReaderSettings
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.vehicle.CarroNineNineLayout
import com.ligeirinho.filtrocorridas.vehicle.CarroUberLayout
import com.ligeirinho.filtrocorridas.vehicle.DriverLayout
import com.ligeirinho.filtrocorridas.vehicle.VehicleReaders
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleModularizationTest {

    private fun sampleUberLines(category: String, w: Int = 1080, h: Int = 2400): List<Pair<String, Rect?>> {
        fun line(text: String, y: Int, x: Int = 65, end: Int = 910, size: Int = 20): Pair<String, Rect?> =
            text to Rect().apply {
                left = w * x / 1000
                right = w * end / 1000
                top = h * y / 1000
                bottom = h * (y + size) / 1000
            }
        return listOf(
            line("R$ 127,50", 45, 320, 690),
            line(category, 460, 65, 380),
            line("Exclusivo", 460, 405, 690),
            line("R$ 24,00", 500, 65, 570, 38),
            line("Est. de R$ 3,00/km", 552),
            line("4,94 (211)", 610),
            line("4 min (1,5 km)", 660),
            line("Rua das Flores, 100 - Centro", 695),
            line("12 min (6,5 km)", 755),
            line("Rua das Palmeiras, 70 - Centro", 790),
            line("Aceitar", 895)
        )
    }

    @Test
    fun motoAndCarroReadersAreIndependentAndHaveFullPlatformMaps() {
        val moto = VehicleReaders.create(VehicleProfile.MOTO)
        val carro = VehicleReaders.create(VehicleProfile.CARRO)

        assertEquals(VehicleProfile.MOTO, moto.vehicle)
        assertEquals(VehicleProfile.CARRO, carro.vehicle)
        assertTrue(moto.uber is DriverLayout.Original)
        assertTrue(moto.nineNine is DriverLayout.Original)
        assertTrue(carro.uber is CarroUberLayout)
        assertTrue(carro.nineNine is CarroNineNineLayout)
        assertNotSame(moto.extractors.getValue(PlatformId.IFOOD), carro.extractors.getValue(PlatformId.IFOOD))
        assertEquals(PlatformId.entries.toSet(), moto.extractors.keys)
        assertEquals(PlatformId.entries.toSet(), carro.extractors.keys)

        // Adaptação de perfil de plataforma preserva binding e bloqueia autoações
        val baseRegistry = PlatformProfileRegistry.default()
        val motoRegistry = moto.registry(baseRegistry)
        val carroRegistry = carro.registry(baseRegistry)
        for (profile in motoRegistry.allProfiles()) {
            assertFalse(profile.capabilities.allowAutoActions)
        }
        for (profile in carroRegistry.allProfiles()) {
            assertFalse(profile.capabilities.allowAutoActions)
        }
    }

    @Test
    fun motoReadersMatchFrozenAppCaptureRouterAndRejectMismatchedVehicle() {
        val moto = VehicleReaders.create(VehicleProfile.MOTO)
        val carro = VehicleReaders.create(VehicleProfile.CARRO)
        val lines = sampleUberLines("Uber Moto")
        val motoCfg = FilterConfig(vehicleProfile = VehicleProfile.MOTO, uberModuleEnabled = true, nineNineModuleEnabled = true)
        val carroCfg = FilterConfig(vehicleProfile = VehicleProfile.CARRO, uberModuleEnabled = true, nineNineModuleEnabled = true)

        val expected = AppCaptureRouter.parseOrderedLines(lines, null, 1080, 2400, motoCfg, "UBER")
        val actual = moto.parseOrderedLines(lines, null, 1080, 2400, motoCfg, "UBER")
        assertEquals(expected, actual)

        assertNull("Moto reader must ignore CARRO config", moto.parseOrderedLines(lines, null, 1080, 2400, carroCfg, "UBER"))
        assertNull("Carro reader must ignore MOTO config", carro.parseOrderedLines(lines, null, 1080, 2400, motoCfg, "UBER"))
    }

    @Test
    fun platformReaderSettingsIsolateMotoAndCarroAndMigrateLegacyReadOnly() {
        val store = InMemoryPlatformPreferencesStore()
        // Simula preferências legadas antes da separação por veículo
        store.putBoolean("multiplatform_master_enabled", true)
        store.putStringSet("multiplatform_enabled_platforms", setOf(PlatformId.IFOOD.name, PlatformId.KEETA.name))
        store.putStringSet("multiplatform_enabled_fallback_modalities", setOf(DriverFallbackModality.UBER_DELIVERY.name))

        val moto = PlatformReaderSettings(store, VehicleProfile.MOTO)
        val carro = PlatformReaderSettings(store, VehicleProfile.CARRO)

        // Ambos herdam leitura legada sem destruir a chave antiga
        assertEquals(setOf(PlatformId.IFOOD, PlatformId.KEETA), moto.getEnabledPlatforms())
        assertEquals(setOf(PlatformId.IFOOD, PlatformId.KEETA), carro.getEnabledPlatforms())
        assertEquals(setOf(DriverFallbackModality.UBER_DELIVERY), moto.getEnabledFallbackModalities())

        // Alterar CARRO não afeta MOTO nem a chave legada
        carro.setPlatformEnabled(PlatformId.INDRIVE, true)
        carro.setPlatformEnabled(PlatformId.KEETA, false)
        carro.setFallbackModalityEnabled(DriverFallbackModality.NINE_NINE_OPTIONS, true)
        assertEquals(setOf(PlatformId.IFOOD, PlatformId.INDRIVE), carro.getEnabledPlatforms())
        assertEquals(setOf(DriverFallbackModality.UBER_DELIVERY, DriverFallbackModality.NINE_NINE_OPTIONS), carro.getEnabledFallbackModalities())
        assertEquals(setOf(PlatformId.IFOOD, PlatformId.KEETA), moto.getEnabledPlatforms())
        assertEquals(setOf(DriverFallbackModality.UBER_DELIVERY), moto.getEnabledFallbackModalities())

        // Desligar master em CARRO mantém MOTO ativo
        carro.setMasterEnabled(false)
        assertFalse(carro.isMasterEnabled())
        assertTrue(carro.getEnabledPlatforms().isEmpty())
        assertTrue(moto.isMasterEnabled())
        assertEquals(setOf(PlatformId.IFOOD, PlatformId.KEETA), moto.getEnabledPlatforms())
    }

    @Test
    fun sameVehicleSessionRejectsStaleSaveAcrossRevisionCycle() {
        val motoRev0 = FilterConfig(vehicleProfile = VehicleProfile.MOTO, vehicleRevision = 0L)
        val carroRev1 = FilterConfig(vehicleProfile = VehicleProfile.CARRO, vehicleRevision = 1L)
        val motoRev2 = FilterConfig(vehicleProfile = VehicleProfile.MOTO, vehicleRevision = 2L)

        assertTrue(motoRev0.sameVehicleSession(motoRev0.copy(minHourlyRate = 30.0)))
        assertFalse(motoRev0.sameVehicleSession(carroRev1))
        assertFalse("Returning to MOTO increments revision so stale Moto config cannot overwrite", motoRev0.sameVehicleSession(motoRev2))
    }

    @Test
    fun adaptiveScalePlannersStayIndependentBetweenVehicles() {
        val motoPlanner = AdaptiveScalePlanner()
        val carroPlanner = AdaptiveScalePlanner()

        // Atualiza EMA apenas no planner de Carro com linhas pequenas (16 px -> força scale up)
        carroPlanner.updateObservedLineHeights("com.ubercab.driver", List(10) { 16 })
        val carroPlan = carroPlanner.planScale(1080, 2400, "com.ubercab.driver")
        val motoPlan = motoPlanner.planScale(1080, 2400, "com.ubercab.driver")

        assertTrue("Carro planner should adapt independently", carroPlan.scale > 1.0f)
        assertEquals("Moto planner must remain untouched by Carro EMA updates", 1.0f, motoPlan.scale, 0.001f)
    }

    @Test
    fun rideHistoryDefaultsLegacyItemsToMotoAndFiltersCleanly() {
        val legacyItem = RideHistoryItem(
            id = 1L,
            timeFormatted = "10:00",
            pickupAddress = "UBER: Rua A",
            dropoffAddress = "Rua B",
            priceText = "R$ 12,00",
            pricePerKmText = "R$ 2,00/km",
            hourlyRateText = "R$ 30/h",
            ratingText = "4,90",
            isInsideArea = true,
            reason = "ok"
        )
        val carroItem = legacyItem.copy(id = 2L, vehicleProfile = VehicleProfile.CARRO.key)
        val all = listOf(legacyItem, carroItem)

        assertEquals(VehicleProfile.MOTO.key, legacyItem.vehicleProfile)
        assertEquals(listOf(legacyItem), all.filter { it.vehicleProfile == VehicleProfile.MOTO.key })
        assertEquals(listOf(carroItem), all.filter { it.vehicleProfile == VehicleProfile.CARRO.key })
    }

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

    @Test
    fun configRepositoryIsolatesVehiclesAcrossSwitchesStaleSavesAndHistory() {
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "ligeirinho-veh-mod-${System.nanoTime()}").apply {
            mkdirs()
        }
        try {
            val prefs = InMemoryPrefs()
            // Simula instalação existente pré-v6 (chaves legadas sem prefixo de veículo)
            prefs.edit()
                .putBoolean("defaults_v2_applied", true)
                .putLong("min_price_per_km", java.lang.Double.doubleToRawLongBits(1.85))
                .putBoolean("v5_adaptive_driver_ocr_opt_in", false)
                .putInt("auto_accept_delay_seconds", 2)
                .putBoolean("mod_99_enabled", true)
                .putLong("km_per_unit", java.lang.Double.doubleToRawLongBits(42.0))
                .putString(
                    "ride_history_json",
                    """[{"id":100,"time":"08:00","pickup":"99: Rua Antiga","dropoff":"Rua B","price":"R$ 9,00","pricePerKm":"R$ 2,00/km","hourly":"R$ 30/h","rating":"4,9","inside":true,"reason":"ok"}]"""
                )
                .apply()
            ConfigRepository.invalidateCache()
            val repo = ConfigRepository(fakeContext(prefs, tmpDir))

            // (a) Configurações legadas chegam intactas em MOTO
            val motoInitial = repo.load()
            assertEquals(VehicleProfile.MOTO, motoInitial.vehicleProfile)
            assertEquals(1.85, motoInitial.minPricePerKm, 0.001)
            assertFalse(motoInitial.adaptiveDriverOcrEnabled)
            assertEquals(2, motoInitial.autoAcceptDelaySeconds)
            assertTrue(motoInitial.nineNineModuleEnabled)
            assertEquals(42.0, motoInitial.kmPerUnit, 0.001)

            // (b) Troca para CARRO e altera parâmetros exclusivos de CARRO
            val carroLoadedFuel = repo.switchVehicleProfile(VehicleProfile.CARRO)
            val carroCfg = repo.load()
            assertEquals(VehicleProfile.CARRO, carroCfg.vehicleProfile)
            repo.save(
                carroCfg.copy(
                    minPricePerKm = 2.60,
                    adaptiveDriverOcrEnabled = true,
                    nineNineModuleEnabled = false,
                    autoAcceptDelaySeconds = 5,
                    kmPerUnit = 11.5
                )
            )
            assertEquals(carroLoadedFuel.fuelType, repo.load().fuelType)

            // (d) Save atrasado com FilterConfig antigo de MOTO é ignorado por sameVehicleSession
            repo.save(motoInitial.copy(minPricePerKm = 9.99))
            assertEquals(VehicleProfile.CARRO, repo.load().vehicleProfile)
            assertEquals(2.60, repo.load().minPricePerKm, 0.001)

            // (c) Volta para MOTO e preserva 100% dos ajustes finos sem reaplicar preset
            repo.switchVehicleProfile(VehicleProfile.MOTO)
            val motoRestored = repo.load()
            assertEquals(VehicleProfile.MOTO, motoRestored.vehicleProfile)
            assertEquals(1.85, motoRestored.minPricePerKm, 0.001)
            assertFalse(motoRestored.adaptiveDriverOcrEnabled)
            assertEquals(2, motoRestored.autoAcceptDelaySeconds)
            assertTrue(motoRestored.nineNineModuleEnabled)
            assertEquals(42.0, motoRestored.kmPerUnit, 0.001)

            // Save atrasado da primeira sessão MOTO (vehicleRevision antigo) continua ignorado
            repo.save(motoInitial.copy(minPricePerKm = 7.77))
            assertEquals(1.85, repo.load().minPricePerKm, 0.001)

            // (e) Histórico separa MOTO e CARRO e preserva itens legados como "moto"
            val motoNew = RideHistoryItem(
                id = 200L, timeFormatted = "09:00", pickupAddress = "UBER: Rua M", dropoffAddress = "Rua N",
                priceText = "R$ 15,00", pricePerKmText = "R$ 2,50/km", hourlyRateText = "R$ 35/h",
                ratingText = "4,95", isInsideArea = true, reason = "ok", vehicleProfile = VehicleProfile.MOTO.key
            )
            val carroNew = motoNew.copy(id = 300L, pickupAddress = "UBER: Rua C", vehicleProfile = VehicleProfile.CARRO.key)
            repo.addRideHistory(motoNew)
            repo.addRideHistory(carroNew)

            assertEquals(listOf(200L, 100L), repo.getRideHistory(VehicleProfile.MOTO).map { it.id })
            assertEquals(listOf(300L), repo.getRideHistory(VehicleProfile.CARRO).map { it.id })
            assertEquals(3, repo.getRideHistory().size)
        } finally {
            ConfigRepository.invalidateCache()
            tmpDir.deleteRecursively()
        }
    }
}
