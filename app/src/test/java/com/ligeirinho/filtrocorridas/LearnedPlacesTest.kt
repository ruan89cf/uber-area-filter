package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoFix
import com.ligeirinho.filtrocorridas.engine.LearnedPlaces
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.StreetEvidence
import com.ligeirinho.filtrocorridas.engine.StreetKnowledge
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedPlacesTest {

    @Test
    fun rejectsGenericNumberlessStreetWithoutPoi() {
        assertNull(LearnedPlaces.create("Rua Uranos, Ramos", -22.856, -43.259))
        assertNull(LearnedPlaces.create("Avenida Brasil, Bonsucesso", -22.861, -43.248))
        assertNull(LearnedPlaces.create("99: Rua Leopoldina Rêgo - Olaria", -22.851, -43.265))
    }

    @Test
    fun matchesSpecificStreetNumberAndPoiWithoutCollidingNeighborhoods() {
        val unigama = LearnedPlaces.create(
            "UNIGAMA - Centro Universitário Gama e Souza, Avenida Brasil, 5843",
            -22.86190, -43.24821, savedAt = 1000L
        )
        assertNotNull("Rua + numero deve ser aceita", unigama)

        val matchByDoor = LearnedPlaces.findMatch("Avenida Brasil, 5843, Bonsucesso", listOf(unigama!!))
        assertEquals(unigama.key, matchByDoor?.key)

        // Homonimo em bairros diferentes NAO pode colidir
        val sjRamos = LearnedPlaces.create("Rua São José, 50, Ramos", -22.852, -43.256, savedAt = 1000L)!!
        assertNull(
            "Bairro diferente (Centro vs Ramos) nao pode casar",
            LearnedPlaces.findMatch("Rua São José, 50, Centro", listOf(sjRamos))
        )
        assertNotNull(
            "Mesmo bairro deve casar",
            LearnedPlaces.findMatch("Rua Sao Jose, 50 - Ramos", listOf(sjRamos))
        )

        // POI sem numero (Cantinho do Ed)
        val cantinho = LearnedPlaces.create(
            "Cantinho do Ed, bloco 21 qd gh - R. Jorge Gonçalves de Araújo - Olaria",
            -22.85013, -43.27432, savedAt = 2000L
        )
        assertNotNull("POI especifico sem numero deve ser aceito", cantinho)
        assertNotNull(
            LearnedPlaces.findMatch("Cantinho do Ed, Rua Jorge Gonçalves de Araújo, Olaria", listOf(cantinho!!))
        )

        // Bloco/quadra em rua sem numero nem POI
        val bloco = LearnedPlaces.create(
            "Bloco 21, Rua Jorge Gonçalves de Araújo, Olaria",
            -22.85013, -43.27432, savedAt = 3000L
        )
        assertNotNull("Rua + bloco deve ser aceita", bloco)
        assertTrue(LearnedPlaces.isAlreadySavedNear("Bloco 21, Rua Jorge Gonçalves de Araújo, Olaria", -22.85015, -43.27432, listOf(bloco!!)))
        assertFalse(LearnedPlaces.isAlreadySavedNear("Bloco 21, Rua Jorge Gonçalves de Araújo, Olaria", -22.85100, -43.27432, listOf(bloco)))
    }

    @Test
    fun learnedPointApprovesEdgeWideRoadInsideZoneStillRespectsBlockedZoneAndOutsidePolygon() {
        val allowed = MapZone(
            id = 1L, name = "Bonsucesso", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
            points = listOf(
                -22.860 to -43.255,
                -22.860 to -43.245,
                -22.870 to -43.245,
                -22.870 to -43.255
            )
        )
        val blocked = MapZone(
            id = 2L, name = "Proibida", mode = ZoneMode.BLOCKED, shape = ZoneShape.POLYGON,
            points = listOf(
                -22.862 to -43.252,
                -22.862 to -43.250,
                -22.864 to -43.250,
                -22.864 to -43.252
            )
        )
        val parts = AddressParser.parse("UNIGAMA, Avenida Brasil, 5843, Bonsucesso")
        val wideStreet = StreetEvidence(StreetKnowledge.TOUCHES, isWideRoad = true)

        // 1) Ponto aprendido a 15 m da borda da zona verde em via larga -> INSIDE (nao fica mais UNCERTAIN)
        val edgeFix = GeoFix(lat = -22.86014, lng = -43.2480, precision = FixPrecision.NUMBER, fromUserLearned = true)
        val vIn = LocationRules.decide(parts, wideStreet, listOf(edgeFix), listOf(allowed), listOf(blocked))
        assertEquals(AreaVerdictKind.INSIDE, vIn.kind)
        assertEquals(1L, vIn.zoneId)

        // 2) Ponto aprendido dentro da Zona Proibida -> CONTINUA BLOQUEADO!
        val blockedFix = GeoFix(lat = -22.8630, lng = -43.2510, precision = FixPrecision.NUMBER, fromUserLearned = true)
        val vBlocked = LocationRules.decide(parts, wideStreet, listOf(blockedFix), listOf(allowed), listOf(blocked))
        assertEquals(AreaVerdictKind.OUTSIDE, vBlocked.kind)
        assertTrue(vBlocked.explicitBlocked)

        // 3) Ponto aprendido fora do poligono (ex.: motorista editou a zona depois) -> OUTSIDE!
        val outFix = GeoFix(lat = -22.8580, lng = -43.2480, precision = FixPrecision.NUMBER, fromUserLearned = true)
        val vOut = LocationRules.decide(parts, wideStreet, listOf(outFix), listOf(allowed), listOf(blocked))
        assertEquals(AreaVerdictKind.OUTSIDE, vOut.kind)
    }
}
