package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoFix
import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.StreetEvidence
import com.ligeirinho.filtrocorridas.engine.StreetKnowledge
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes de fronteira exata da regra de barreira viaria de 45 m (LocationRules.kt:421-429, B1):
 * - Barreira (Passarela, BRT, Estacao de Trem) fora da borda a 44 m ou 45 m -> UNCERTAIN ("na divisa da via")
 * - Barreira fora da borda a 46 m (> 45 m) -> OUTSIDE ("fora da area")
 * - POI generico (nao-barreira) a 4 m ou 44 m fora -> OUTSIDE (tolerancia zero!)
 * - Zona Proibida tem prioridade absoluta (passo 1, margem 125 m para POI), mesmo em barreira a <= 45 m!
 */
class BarrierBoundaryTest {

    private val centerLat = -22.8500
    private val centerLng = -43.2600
    private val radiusM = 500.0
    private val metersPerDegLat = 111_194.92664455873

    private val allowedCircle = MapZone(
        id = 1L,
        name = "Zona Permitida",
        mode = ZoneMode.ALLOWED,
        shape = ZoneShape.CIRCLE,
        centerLat = centerLat,
        centerLng = centerLng,
        radiusMeters = radiusM
    )

    private val noStreet = StreetEvidence(StreetKnowledge.UNKNOWN)

    /** Cria um GeoFix POI exatamente a [outsideMeters] metros ao norte da borda externa do circulo permitido. */
    private fun poiOutsideNorth(outsideMeters: Double): GeoFix {
        val lat = centerLat + (radiusM + outsideMeters) / metersPerDegLat
        return GeoFix(lat, centerLng, FixPrecision.POI)
    }

    @Test
    fun barrierPoiRespectsExact44m45m46mBoundary() {
        val passarela = AddressParser.parse("Passarela 13, Avenida Brasil - Ramos")
        assertTrue("Passarela 13 deve ser reconhecida como barreira", TrafficCheck.isBarrierAddress(passarela.raw))

        // 44 m fora (maxD ~= -44.0 >= -45.0) -> UNCERTAIN
        val fix44 = poiOutsideNorth(44.0)
        val depth44 = GeoMath.depthMeters(fix44.lat, fix44.lng, allowedCircle)
        assertTrue("Esperava depth ~ -44 m, foi $depth44", depth44 in -44.2..-43.8)
        val v44 = LocationRules.decide(passarela, noStreet, listOf(fix44), listOf(allowedCircle), emptyList())
        assertEquals("Barreira a 44 m fora deve ficar UNCERTAIN: ${v44.reason}", AreaVerdictKind.UNCERTAIN, v44.kind)
        assertTrue(v44.reason, v44.reason.contains("na divisa da via"))

        // 45 m fora (maxD >= -45.0, limite inclusivo da regra `maxD >= -45.0`) -> UNCERTAIN
        val fix45 = poiOutsideNorth(44.95)
        val depth45 = GeoMath.depthMeters(fix45.lat, fix45.lng, allowedCircle)
        assertTrue("Esperava depth dentro do limite inclusivo [-45.0, -44.9], foi $depth45", depth45 >= -45.0 && depth45 <= -44.9)
        val v45 = LocationRules.decide(passarela, noStreet, listOf(fix45), listOf(allowedCircle), emptyList())
        assertEquals("Barreira no limite de 45 m deve ficar UNCERTAIN: ${v45.reason}", AreaVerdictKind.UNCERTAIN, v45.kind)
        assertTrue(v45.reason, v45.reason.contains("na divisa da via"))

        // 46 m fora (maxD ~= -46.0 < -45.0) -> OUTSIDE
        val fix46 = poiOutsideNorth(46.0)
        val depth46 = GeoMath.depthMeters(fix46.lat, fix46.lng, allowedCircle)
        assertTrue("Esperava depth ~ -46 m (< -45.0), foi $depth46", depth46 < -45.5 && depth46 > -46.5)
        val v46 = LocationRules.decide(passarela, noStreet, listOf(fix46), listOf(allowedCircle), emptyList())
        assertEquals("Barreira a 46 m fora deve ser OUTSIDE: ${v46.reason}", AreaVerdictKind.OUTSIDE, v46.kind)
        assertTrue(v46.reason, v46.reason.contains("fora da área"))
    }

    @Test
    fun genericPoiOutsideHasZeroToleranceEvenWithin45m() {
        val genericPoi = AddressParser.parse("Mercado Central, Ramos")
        assertFalse("POI generico nao pode ser tratado como barreira", TrafficCheck.isBarrierAddress(genericPoi.raw))

        for (outsideM in listOf(4.0, 20.0, 44.0)) {
            val fix = poiOutsideNorth(outsideM)
            val v = LocationRules.decide(genericPoi, noStreet, listOf(fix), listOf(allowedCircle), emptyList())
            assertEquals("POI generico a ${outsideM}m fora deve ser OUTSIDE: ${v.reason}", AreaVerdictKind.OUTSIDE, v.kind)
            assertTrue(v.reason, v.reason.contains("fora da área"))
        }
    }

    @Test
    fun blockedZoneTakesPriorityOver45mBarrierRule() {
        val passarela = AddressParser.parse("Passarela 13, Avenida Brasil - Ramos")
        // Zona Proibida com borda sul a apenas 80 m do ponto da Passarela (< 125 m de margem de seguranca POI)
        val blockedCircle = MapZone(
            id = 99L,
            name = "Comunidade Proibida",
            mode = ZoneMode.BLOCKED,
            shape = ZoneShape.CIRCLE,
            centerLat = centerLat + (radiusM + 10.0 + 180.0) / metersPerDegLat,
            centerLng = centerLng,
            radiusMeters = 100.0
        )

        val fix10mOut = poiOutsideNorth(10.0)
        val vWithoutBlocked = LocationRules.decide(passarela, noStreet, listOf(fix10mOut), listOf(allowedCircle), emptyList())
        assertEquals("Sem zona proibida, Passarela a 10 m fora e UNCERTAIN", AreaVerdictKind.UNCERTAIN, vWithoutBlocked.kind)

        val vWithBlocked = LocationRules.decide(passarela, noStreet, listOf(fix10mOut), listOf(allowedCircle), listOf(blockedCircle))
        assertEquals("Com zona proibida a <125 m, deve vencer e recusar como OUTSIDE: ${vWithBlocked.reason}", AreaVerdictKind.OUTSIDE, vWithBlocked.kind)
        assertTrue("Deve marcar explicitBlocked=true: ${vWithBlocked.reason}", vWithBlocked.explicitBlocked)
    }
}
