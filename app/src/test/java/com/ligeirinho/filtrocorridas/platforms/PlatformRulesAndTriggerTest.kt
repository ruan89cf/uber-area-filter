package com.ligeirinho.filtrocorridas.platforms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformRulesAndTriggerTest {

    @Test
    fun parseSafeJsonStripsScriptsAndBlocksProtectedPackages() {
        val raw = """
            {
              "version": 3,
              "updatedAt": 1700000000000,
              "overrides": {
                "IFOOD": {
                  "triggerViewIds": ["br.com.ifood.driver.app:id/offer_card", "bad id with space"],
                  "extraPositiveMarkers": ["Aceitar entrega agora", "a"],
                  "extraNegativeMarkers": ["Resumo semanal"],
                  "extraPackages": ["com.ubercab.driver", "com.app99.driver", "br.com.ifood.driver.alt"],
                  "script": "return 42",
                  "lua": "os.execute('rm')",
                  "sadThreshold": 99.0,
                  "forceRefreshMs": 100
                },
                "UNKNOWN": { "triggerViewIds": ["foo:id/bar"] }
              }
            }
        """.trimIndent()

        val parsed = PlatformRulesConfig.parseSafeJson(raw)
        assertEquals(3, parsed.version)
        assertEquals(1, parsed.overrides.size)
        val ov = parsed.overrides[PlatformId.IFOOD]!!
        assertEquals(listOf("br.com.ifood.driver.app:id/offer_card"), ov.triggerViewIds)
        assertEquals(listOf("Aceitar entrega agora"), ov.extraPositiveMarkers)
        assertEquals(listOf("Resumo semanal"), ov.extraNegativeMarkers)
        assertTrue(ov.extraPackages.isEmpty())
        assertEquals(20.0, ov.sadThreshold!!, 0.001)
        assertEquals(3_000L, ov.forceRefreshMs)

        val merged = parsed.applyToRegistry(PlatformProfileRegistry.default())
        val ifood = merged.findByPlatform(PlatformId.IFOOD)!!
        assertTrue(ifood.triggerViewIds.contains("br.com.ifood.driver.app:id/offer_card"))
        assertTrue(ifood.positiveMarkers.contains("Aceitar entrega agora"))
        assertTrue(ifood.negativeMarkers.contains("Resumo semanal"))
        assertNull(merged.findPrimaryByExactPackage("br.com.ifood.driver.alt"))
        assertEquals(20.0, ifood.sadThreshold!!, 0.001)
        assertEquals(3000L, ifood.forceRefreshMs)
        assertTrue(PlatformProfileRegistry.isProtectedStableDriverPackage("com.didi.driver"))
        assertNull(merged.findPrimaryByExactPackage("com.ubercab.driver"))
        assertNull(merged.findPrimaryByExactPackage("com.app99.driver"))
    }

    @Test
    fun parseSafeJsonHandlesInvalidJsonGracefully() {
        assertEquals(PlatformRulesConfig.EMPTY, PlatformRulesConfig.parseSafeJson("not json{{{"))
        assertEquals(PlatformRulesConfig.EMPTY, PlatformRulesConfig.parseSafeJson(""))
        assertEquals(PlatformRulesConfig.EMPTY, PlatformRulesConfig.parseSafeJson(null))
    }

    @Test
    fun triggerGatePassesWhenEmptyAndFiltersWhenPopulated() {
        assertTrue(PlatformTriggerGate.matchesAnyTrigger(emptyList(), emptyList()))
        assertFalse(
            PlatformTriggerGate.matchesAnyTrigger(
                listOf("br.com.ifood.driver.app:id/map_view"),
                listOf("br.com.ifood.driver.app:id/offer_card")
            )
        )
        assertTrue(
            PlatformTriggerGate.matchesAnyTrigger(
                listOf("br.com.ifood.driver.app:id/map_view", "br.com.ifood.driver.app:id/offer_card"),
                listOf("br.com.ifood.driver.app:id/offer_card")
            )
        )
    }
}
