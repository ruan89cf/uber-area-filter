package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.driver.NineNineCaptureModule
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.model.FilterConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerAndLifecycleTest {

    @Test
    fun reasonKeysSplitsViolations() {
        val keys = RideLedgerTracker.reasonKeys("✘ R$/h líq.: R$22 (mín R$30) • Emb. longe: 2,7km (máx 2,5km) • Nota 4,70 (mín 4,80)")
        assertEquals(listOf("R$/h líq.", "Emb. longe", "Nota"), keys)
    }

    // Mapa da 99 em viagem (log 17/11 09:21): o atalho "OK, corrida cancelada" fica fixo na tela
    @Test
    fun okCorridaCanceladaChipIsNotACancellation() {
        val lines = listOf(
            "09:21", "R. Dona Isabel", "OK, corrida cancelada", "1 min 48 m",
            "Chegada prevista: 09:22", "Finalizar corrida"
        ).map { it to null }
        val parsed = NineNineCaptureModule().parseOrderedLines(lines, null, 1220, 2712, FilterConfig())
        if (parsed != null) {
            assertFalse(parsed.isCancelledScreen)
            assertTrue(parsed.isInActiveRide)
        }
    }

    // 21/11 08:56: atalho de voz da 99 por cima da NOSSA tela, grudado no texto "Esperar um instante"
    @Test
    fun okCorridaCanceladaGluedToPreviousWordIsNotACancellation() {
        val lines = listOf(
            "08:56", "Ligeirinho", "Filtro ligado", "Ações automáticas", "Aceitar automaticamente",
            "Recusar automaticamente", "Tocar em \"Continuar\"", "Esperar um instarOK, corrida cancelada",
            "Botão flutuante", "Apps monitorados", "99 Motorista", "Uber Driver"
        ).map { it to null }
        val parsed = NineNineCaptureModule().parseOrderedLines(lines, null, 1220, 2712, FilterConfig())
        assertFalse(parsed?.isCancelledScreen == true)
    }

    @Test
    fun offButtonDefaultsToTenMinutes() {
        assertEquals(10, FilterConfig().offButtonMinutes)
    }
}
