package com.ligeirinho.filtrocorridas.beta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BetaRegistryTest {

    @Test
    fun exactCaseSensitiveMatchAcceptsInDriverAndRejectsWrongCase() {
        val registry = BetaProfileRegistry.default()

        val exact = registry.findPrimaryByExactPackage("sinet.startup.inDriver")
        assertNotNull("sinet.startup.inDriver deve casar exatamente", exact)
        assertEquals(BetaPlatformId.INDRIVE, exact!!.platformId)
        assertTrue(exact.readyForBetaPilot)

        // Grafia minuscula ou alterada JAMAIS pode casar
        assertTrue(registry.findByExactPackage("sinet.startup.indriver").isEmpty())
        assertTrue(registry.findByExactPackage("SINET.STARTUP.INDRIVER").isEmpty())
        assertTrue(registry.findByExactPackage("sinet.startup.InDriver").isEmpty())
        assertTrue(registry.findByExactPackage("BR.COM.IFOOD.DRIVER.APP").isEmpty())

        // Substring / contains / prefixo JAMAIS pode casar
        assertTrue(registry.findByExactPackage("sinet.startup.inDriver.clone").isEmpty())
        assertTrue(registry.findByExactPackage("fake.sinet.startup.inDriver").isEmpty())
        assertTrue(registry.findByExactPackage("br.com.ifood.driver.app.beta").isEmpty())
    }

    @Test
    fun packageBindingRejectsWildcardsAndInvalidNames() {
        val invalid = listOf(
            "",
            "   ",
            "br.com.machine.*",
            "br.com.machine.?",
            "br.com.machine.%app",
            "nodots",
            "br.com.ifood driver"
        )
        for (bad in invalid) {
            var threw = false
            try {
                PackageBinding(bad, LayoutFamily.WHITE_LABEL_RIDE_CARD.familyId)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("PackageBinding deveria rejeitar '$bad'", threw)
        }
    }

    @Test
    fun protectedStableDriverPackagesCanNeverBeRegisteredOrMatched() {
        val registry = BetaProfileRegistry.default()
        val stablePkgs = listOf(
            "com.ubercab.driver",
            "COM.UBERCAB.DRIVER",
            "com.app99.driver",
            "com.taxis99.driver",
            "com.didiglobal.driver"
        )
        for (pkg in stablePkgs) {
            assertTrue(BetaProfileRegistry.isProtectedStableDriverPackage(pkg))
            assertTrue(registry.findByExactPackage(pkg).isEmpty())

            var threw = false
            try {
                registry.withAdditionalBindings(
                    BetaPlatformId.MACHINE_WL,
                    listOf(PackageBinding(pkg, LayoutFamily.WHITE_LABEL_RIDE_CARD.familyId))
                )
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Registro BETA deveria bloquear pacote estavel '$pkg'", threw)
        }
    }

    @Test
    fun defaultProfilesPilotReadinessAndCurrencyMetadata() {
        val registry = BetaProfileRegistry.default()
        val pilotIds = registry.pilotReadyProfiles().map { it.platformId }.toSet()
        assertEquals(setOf(BetaPlatformId.IFOOD, BetaPlatformId.INDRIVE), pilotIds)

        val ifood = registry.findPrimaryByExactPackage("br.com.ifood.driver.app")!!
        assertEquals(OfferDomain.FOOD_DELIVERY, ifood.domain)
        assertEquals(OfferSurface.SINGLE_CARD, ifood.surface)
        assertEquals("BRL", ifood.currencyCode)
        assertEquals(setOf("km", "m"), ifood.distanceUnits)
        assertFalse(ifood.capabilities.hasPassengerRating)
        assertTrue(ifood.capabilities.supportsStackedOrders)
        assertFalse(ifood.capabilities.allowAutoActions)

        val keeta = registry.findPrimaryByExactPackage("com.sankuai.sailor.courier")!!
        assertFalse(keeta.readyForBetaPilot)

        val urbano = registry.findPrimaryByExactPackage("br.com.urbanonorte.taxi.drivermachine")!!
        assertFalse(urbano.readyForBetaPilot)

        val lady = registry.findPrimaryByExactPackage("br.com.ladydriver.driver")!!
        assertFalse(lady.readyForBetaPilot)

        // White-label extensivel somente via PackageBinding explicito
        val extended = registry.withAdditionalBindings(
            BetaPlatformId.MACHINE_WL,
            listOf(PackageBinding("br.com.coop.exemplo.driver", LayoutFamily.WHITE_LABEL_RIDE_CARD.familyId))
        )
        val matchedWl = extended.findPrimaryByExactPackage("br.com.coop.exemplo.driver")
        assertNotNull(matchedWl)
        assertEquals(BetaPlatformId.MACHINE_WL, matchedWl!!.platformId)
        assertNull(extended.findPrimaryByExactPackage("br.com.coop.exemplo.Driver"))
    }

    @Test
    fun betaSettingsAreOffByDefaultAndIsolatedFromStablePrefsAndPlayBuild() {
        assertEquals("ligeirinho_beta_local_v1", BetaSettings.PREFS_NAME)
        assertFalse(BetaSettings.PREFS_NAME == "uber_area_filter_prefs")

        // Sideload: desligado de fabrica
        val sideloadStore = InMemoryBetaPreferencesStore()
        val sideloadSettings = BetaSettings(sideloadStore, isPlayBuild = false, isDebugBuild = false)
        assertTrue(sideloadSettings.isAvailableInBuild)
        assertFalse(sideloadSettings.isMasterEnabled())
        assertTrue(sideloadSettings.getEnabledPlatforms().isEmpty())

        var changeEvents = 0
        sideloadSettings.observeChanges { changeEvents++ }
        sideloadSettings.setMasterEnabled(true)
        sideloadSettings.setPlatformEnabled(BetaPlatformId.IFOOD, true)
        assertTrue(sideloadSettings.isMasterEnabled())
        assertEquals(setOf(BetaPlatformId.IFOOD), sideloadSettings.getEnabledPlatforms())
        assertTrue(changeEvents >= 2)

        // Play release: SEMPRE forcado false mesmo com tentativa de ativacao ou override
        val playStore = InMemoryBetaPreferencesStore()
        playStore.putBoolean("beta_master_enabled", true)
        playStore.putStringSet("beta_enabled_platforms", setOf("IFOOD"))
        val playReleaseSettings = BetaSettings(playStore, isPlayBuild = true, isDebugBuild = false, allowPlayOverrideInDebug = true)
        assertFalse(playReleaseSettings.isAvailableInBuild)
        assertFalse(playReleaseSettings.isMasterEnabled())
        assertTrue(playReleaseSettings.getEnabledPlatforms().isEmpty())

        // Play debug sem override explicito: tambem forcado false
        val playDebugDefault = BetaSettings(playStore, isPlayBuild = true, isDebugBuild = true, allowPlayOverrideInDebug = false)
        assertFalse(playDebugDefault.isAvailableInBuild)
        assertFalse(playDebugDefault.isMasterEnabled())

        // Play debug COM override explicito em teste: permitido
        val playDebugOverride = BetaSettings(playStore, isPlayBuild = true, isDebugBuild = true, allowPlayOverrideInDebug = true)
        assertTrue(playDebugOverride.isAvailableInBuild)
        assertTrue(playDebugOverride.isMasterEnabled())
    }

    @Test
    fun ocrRectPureKotlinGeometryWorksDeterministicallyOnJvm() {
        val a = OcrRect(100, 200, 500, 400)
        val b = OcrRect(300, 300, 600, 500)
        assertEquals(400, a.width)
        assertEquals(200, a.height)
        assertEquals(300, a.centerX)
        assertEquals(300, a.centerY)
        assertTrue(a.intersects(b))
        assertEquals(OcrRect(300, 300, 500, 400), a.intersect(b))
        assertEquals(20_000L, a.intersectionArea(b))
        assertFalse(a.intersects(OcrRect(500, 200, 700, 400))) // [left, right) semi-aberto!
    }
}
