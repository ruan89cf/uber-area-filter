package com.ligeirinho.filtrocorridas.platforms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformRegistryTest {

    @Test
    fun exactCaseSensitiveMatchAcceptsInDriverAndRejectsWrongCase() {
        val registry = PlatformProfileRegistry.default()

        val exact = registry.findPrimaryByExactPackage("sinet.startup.inDriver")
        assertNotNull("sinet.startup.inDriver deve casar exatamente", exact)
        assertEquals(PlatformId.INDRIVE, exact!!.platformId)
        assertTrue(exact.readyForPilot)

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
        val registry = PlatformProfileRegistry.default()
        val stablePkgs = listOf(
            "com.ubercab.driver",
            "COM.UBERCAB.DRIVER",
            "com.app99.driver",
            "com.taxis99.driver",
            "com.didiglobal.driver"
        )
        for (pkg in stablePkgs) {
            assertTrue(PlatformProfileRegistry.isProtectedStableDriverPackage(pkg))
            assertTrue(registry.findByExactPackage(pkg).isEmpty())

            var threw = false
            try {
                registry.withAdditionalBindings(
                    PlatformId.MACHINE_WL,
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
        val registry = PlatformProfileRegistry.default()
        val allIds = registry.allProfiles().map { it.platformId }.toSet()
        val expectedAll = setOf(
            PlatformId.IFOOD,
            PlatformId.INDRIVE,
            PlatformId.KEETA,
            PlatformId.URBANO_NORTE,
            PlatformId.LADY_DRIVER,
            PlatformId.MACHINE_WL,
            PlatformId.FABRICA704_WL
        )
        assertEquals(expectedAll, allIds)
        assertEquals(expectedAll, registry.defaultEnabledProfiles().map { it.platformId }.toSet())
        assertEquals(expectedAll, registry.pilotReadyProfiles().map { it.platformId }.toSet())

        val ifood = registry.findPrimaryByExactPackage("br.com.ifood.driver.app")!!
        assertEquals(OfferDomain.FOOD_DELIVERY, ifood.domain)
        assertEquals(OfferSurface.SINGLE_CARD, ifood.surface)
        assertEquals("BRL", ifood.currencyCode)
        assertEquals(setOf("km", "m"), ifood.distanceUnits)
        assertFalse(ifood.capabilities.hasPassengerRating)
        assertTrue(ifood.capabilities.supportsStackedOrders)
        assertFalse(ifood.capabilities.allowAutoActions)

        assertNotNull(registry.findPrimaryByExactPackage("com.sankuai.sailor.courier"))
        assertNotNull(registry.findPrimaryByExactPackage("br.com.urbanonorte.taxi.drivermachine"))
        assertNotNull(registry.findPrimaryByExactPackage("br.com.ladydriver.driver"))
        assertNotNull(registry.findPrimaryByExactPackage("machine.global.drivers"))
        assertNotNull(registry.findPrimaryByExactPackage("br.com.fabrica704.fabrica704.driver"))

        // White-label extensivel somente via PackageBinding explicito
        val extended = registry.withAdditionalBindings(
            PlatformId.MACHINE_WL,
            listOf(PackageBinding("br.com.coop.exemplo.driver", LayoutFamily.WHITE_LABEL_RIDE_CARD.familyId))
        )
        val matchedWl = extended.findPrimaryByExactPackage("br.com.coop.exemplo.driver")
        assertNotNull(matchedWl)
        assertEquals(PlatformId.MACHINE_WL, matchedWl!!.platformId)
        assertNull(extended.findPrimaryByExactPackage("br.com.coop.exemplo.Driver"))
    }

    @Test
    fun platformReaderSettingsDefaultOnForAllSevenPlatformsAndIsolatedFromStablePrefs() {
        assertEquals("ligeirinho_multiplatform_local_v1", PlatformReaderSettings.PREFS_NAME)
        assertFalse(PlatformReaderSettings.PREFS_NAME == "uber_area_filter_prefs")

        val store = InMemoryPlatformPreferencesStore()
        val settings = PlatformReaderSettings(store)
        assertTrue(settings.isAvailableInBuild)
        assertTrue(settings.isMasterEnabled())
        assertEquals(PlatformReaderSettings.DEFAULT_ENABLED_PLATFORMS, settings.getEnabledPlatforms())
        assertEquals(7, settings.getEnabledPlatforms().size)

        var changeEvents = 0
        settings.observeChanges { changeEvents++ }
        // Desligar 1 plataforma preserva as outras 6 ligadas!
        settings.setPlatformEnabled(PlatformId.KEETA, false)
        assertFalse(settings.isPlatformEnabled(PlatformId.KEETA))
        assertEquals(6, settings.getEnabledPlatforms().size)
        assertTrue(settings.isPlatformEnabled(PlatformId.IFOOD))

        settings.setMasterEnabled(false)
        assertFalse(settings.isMasterEnabled())
        assertTrue(settings.getEnabledPlatforms().isEmpty())
        assertTrue(changeEvents >= 2)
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
