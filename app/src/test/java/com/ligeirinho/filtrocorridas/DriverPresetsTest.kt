package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ModePreset
import com.ligeirinho.filtrocorridas.model.PresetDefaults
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZonePreset
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverPresetsTest {

    @Test
    fun motoAndCarroDefaultsHaveCalibratedConsumptionAndTargets() {
        assertEquals(35.0, VehicleProfile.MOTO.defaultKmPerL, 0.01)
        assertEquals(10.0, VehicleProfile.CARRO.defaultKmPerL, 0.01)

        val moto = PresetDefaults.defaultModePresets(VehicleProfile.MOTO)
        val carro = PresetDefaults.defaultModePresets(VehicleProfile.CARRO)
        assertEquals(4, moto.size)
        assertEquals(4, carro.size)

        val motoEq = moto.first { it.id == "equilibrado" }
        val carroEq = carro.first { it.id == "equilibrado" }
        assertEquals(30.0, motoEq.minHourlyRate, 0.01)
        assertEquals(48.0, carroEq.minHourlyRate, 0.01)
        assertTrue(carroEq.minPricePerKm > motoEq.minPricePerKm)
    }

    @Test
    fun modePresetApplyAndSyncPreserveUnrelatedFilterConfigFields() {
        val zone = MapZone(
            id = 42L,
            name = "Centro Norte",
            mode = ZoneMode.ALLOWED,
            shape = ZoneShape.POLYGON,
            points = listOf(-22.90 to -43.20, -22.91 to -43.21, -22.92 to -43.19),
            streetNames = listOf("Rua A")
        )
        val base = FilterConfig(
            darkThemeEnabled = false,
            fuelPricePerUnit = 6.45,
            kmPerUnit = 10.0,
            mapZones = listOf(zone),
            blockedKeywords = listOf("Morro Alto")
        )
        val soFile = PresetDefaults.defaultModePresets(VehicleProfile.CARRO).first { it.id == "so_file" }
        val applied = soFile.applyTo(base)

        assertEquals(62.0, applied.minHourlyRate, 0.01)
        assertEquals(2.60, applied.minPricePerKm, 0.01)
        assertTrue(applied.rejectUberMultiStopRides)
        // Campos nao pertencentes a proposta continuam intactos
        assertFalse(applied.darkThemeEnabled)
        assertEquals(6.45, applied.fuelPricePerUnit, 0.01)
        assertEquals(10.0, applied.kmPerUnit, 0.01)
        assertEquals(listOf(zone), applied.mapZones)
        assertEquals(listOf("Morro Alto"), applied.blockedKeywords)

        val edited = applied.copy(minHourlyRate = 70.0, rejectNewPassenger = true)
        val synced = soFile.syncFrom(edited)
        assertEquals(70.0, synced.minHourlyRate, 0.01)
        assertTrue(synced.rejectNewPassenger)
    }

    @Test
    fun modePresetAndZonePresetJsonRoundTrip() {
        val orig = PresetDefaults.defaultModePresets(VehicleProfile.MOTO)
            .first { it.id == "noite_segura" }
            .copy(custom = true, linkedZonePresetId = "minha_area")
        val restored = ModePreset.fromJson(orig.toJson())
        assertNotNull(restored)
        assertEquals(orig, restored)

        val zone = MapZone(
            id = 7L,
            name = "Bela Vista",
            mode = ZoneMode.ALLOWED,
            shape = ZoneShape.POLYGON,
            points = listOf(-22.90 to -43.20, -22.91 to -43.21, -22.92 to -43.19),
            streetNames = listOf("Av Brasil")
        )
        val zp = ZonePreset(
            id = "z1",
            name = "Zona Sul",
            zonesEnabled = true,
            mapZones = listOf(zone),
            manualAllowedStreets = listOf("Rua X"),
            blockedKeywords = listOf("Beco Y")
        )
        val json = zp.toJson { list ->
            JSONArray().apply {
                list.forEach { z ->
                    put(JSONObject().put("id", z.id).put("name", z.name).put("mode", z.mode.name).put("shape", z.shape.name))
                }
            }
        }
        val zpBack = ZonePreset.fromJson(json) { raw ->
            val a = JSONArray(raw)
            (0 until a.length()).map { idx ->
                val o = a.getJSONObject(idx)
                MapZone(id = o.getLong("id"), name = o.getString("name"), mode = ZoneMode.valueOf(o.getString("mode")), shape = ZoneShape.valueOf(o.getString("shape")))
            }
        }
        assertNotNull(zpBack)
        assertEquals("Zona Sul", zpBack?.name)
        assertEquals(listOf("Rua X"), zpBack?.manualAllowedStreets)
        assertEquals(listOf("Beco Y"), zpBack?.blockedKeywords)
        assertEquals(1, zpBack?.mapZones?.size)
    }

    @Test
    fun initialZonePresetsMigrateExistingZonesAndStreets() {
        val zone = MapZone(
            id = 10L,
            name = "Principal",
            mode = ZoneMode.ALLOWED,
            shape = ZoneShape.POLYGON,
            points = listOf(-22.90 to -43.20, -22.91 to -43.21, -22.92 to -43.19),
            streetNames = listOf("Rua Interna")
        )
        val cfg = FilterConfig(
            zonesEnabled = true,
            mapZones = listOf(zone),
            manualAllowedStreets = listOf("Rua Manual"),
            blockedKeywords = listOf("Lugar Ruim")
        )
        val initial = PresetDefaults.buildInitialZonePresets(cfg)
        assertEquals(2, initial.size)

        val minhaArea = initial.first { it.id == "minha_area" }
        val cidadeLivre = initial.first { it.id == "cidade_livre" }
        assertTrue(minhaArea.zonesEnabled)
        assertEquals(listOf(zone), minhaArea.mapZones)
        assertFalse(cidadeLivre.zonesEnabled)
        assertEquals(listOf("Lugar Ruim"), cidadeLivre.blockedKeywords)

        val appliedFree = cidadeLivre.applyTo(cfg)
        assertFalse(appliedFree.zonesEnabled)
        assertTrue(appliedFree.mapZones.isEmpty())

        val appliedArea = minhaArea.applyTo(appliedFree)
        assertTrue(appliedArea.zonesEnabled)
        assertEquals(listOf("Rua Interna", "Rua Manual"), appliedArea.allowedKeywords)
        assertEquals(zone.points, appliedArea.polygonPoints)
    }

    @Test
    fun defaultPresetsUseProfessionalNamesAndMigrateLegacyNames() {
        val allDefaults = PresetDefaults.defaultModePresets(VehicleProfile.MOTO) +
            PresetDefaults.defaultModePresets(VehicleProfile.CARRO)
        assertTrue(allDefaults.none { it.name.contains("Filé", ignoreCase = true) })
        assertTrue(allDefaults.any { it.id == "so_file" && it.name == "Seletivo" })
        assertTrue(allDefaults.any { it.id == "giro_rapido" && it.name == "Fluxo Rápido" })

        val legacy = listOf(
            ModePreset(id = "giro_rapido", name = "Giro Rápido", custom = false, minHourlyRate = 27.0),
            ModePreset(id = "so_file", name = "Só Filé", custom = false, minHourlyRate = 45.0),
            ModePreset(id = "custom_1", name = "Só Filé Custom", custom = true, minHourlyRate = 50.0)
        )
        val (migrated, changed) = ConfigRepository.sanitizeModePresetNames(legacy)
        assertTrue(changed)
        assertEquals("Fluxo Rápido", migrated[0].name)
        assertEquals(27.0, migrated[0].minHourlyRate, 0.01)
        assertEquals("Seletivo", migrated[1].name)
        assertEquals(45.0, migrated[1].minHourlyRate, 0.01)
        assertEquals("Só Filé Custom", migrated[2].name)

        val (_, changedAgain) = ConfigRepository.sanitizeModePresetNames(migrated)
        assertFalse(changedAgain)
    }
}
