package com.ligeirinho.filtrocorridas.platforms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveFrameProcessorTest {

    @Test
    fun frameSimilarityGateSkipsIdenticalFramesUntilForceRefresh() {
        val gate = FrameSimilarityGate(sadThreshold = 4.5, forceRefreshMs = 15_000L)
        val sig1 = ByteArray(FrameSimilarityGate.SIGNATURE_BYTES) { (it % 200).toByte() }
        val sigNearlySame = ByteArray(FrameSimilarityGate.SIGNATURE_BYTES) { ((it % 200) + 1).toByte() }
        val sigChanged = ByteArray(FrameSimilarityGate.SIGNATURE_BYTES) { (((it % 200) + 30) % 255).toByte() }

        assertFalse(gate.shouldSkip(10, "br.com.ifood.driver.app", 1080, 2400, sig1, 1_000L))
        gate.recordAnalyzed(10, "br.com.ifood.driver.app", 1080, 2400, sig1, 1_000L)

        // Quadro quase identico dentro de 15 s -> pula OCR
        assertTrue(gate.shouldSkip(10, "br.com.ifood.driver.app", 1080, 2400, sigNearlySame, 5_000L))

        // Mudou a imagem (SAD alto) -> nao pula
        assertFalse(gate.shouldSkip(10, "br.com.ifood.driver.app", 1080, 2400, sigChanged, 5_000L))

        // Passou forceRefreshMs (15 s) -> forca nova leitura mesmo identico
        assertFalse(gate.shouldSkip(10, "br.com.ifood.driver.app", 1080, 2400, sig1, 16_000L))

        // Trocou janela ou pacote ou resolucao -> nao pula
        assertFalse(gate.shouldSkip(11, "br.com.ifood.driver.app", 1080, 2400, sig1, 5_000L))
        assertFalse(gate.shouldSkip(10, "sinet.startup.inDriver", 1080, 2400, sig1, 5_000L))
        assertFalse(gate.shouldSkip(10, "br.com.ifood.driver.app", 1220, 2712, sig1, 5_000L))

        // Reset limpa estado
        gate.reset()
        assertFalse(gate.shouldSkip(10, "br.com.ifood.driver.app", 1080, 2400, sig1, 5_000L))
    }

    @Test
    fun adaptiveScalePlannerNormalizesPortraitLandscapeCapAndEma() {
        val planner = AdaptiveScalePlanner()

        // Retrato pequeno (720x1600): referencia 1080 -> 1.5x
        val pSmall = planner.planScale(720, 1600, "br.com.ifood.driver.app")
        assertEquals(1.5f, pSmall.scale, 0.01f)
        assertEquals(1080, pSmall.targetWidth)

        // Paisagem (1280x720): referencia 1920 -> 1.5x
        val pLand = planner.planScale(1280, 720, "sinet.startup.inDriver")
        assertEquals(1.5f, pLand.scale, 0.01f)
        assertEquals(1920, pLand.targetWidth)

        // Tela muito grande respeita teto de 5,2 MP e piso de 0.5x
        val pHuge = planner.planScale(3000, 3000, "com.sankuai.sailor.courier")
        assertTrue(pHuge.targetWidth.toLong() * pHuge.targetHeight.toLong() <= AdaptiveScalePlanner.MAX_PIXELS)

        // Upscale maximo travado em 2.0x
        planner.updateObservedLineHeights("br.com.ifood.driver.app", listOf(10, 10, 10))
        val pCapped = planner.planScale(720, 1600, "br.com.ifood.driver.app")
        assertEquals(2.0f, pCapped.scale, 0.01f)

        // Unscale converte coordenadas de volta ao recorte original
        val scaledLines = listOf(OcrLine("R$ 15,00", OcrRect(200, 400, 400, 464)))
        val unscaled = AdaptiveScalePlanner.unscaleLines(scaledLines, 2.0f, 720, 1600)
        assertEquals(OcrRect(100, 200, 200, 232), unscaled.first().box)
    }

    @Test
    fun topStatusBarNoiseFilterDropsOnlyCurrencyInTopSevenPointFivePercent() {
        val lines = listOf(
            OcrLine("R$ 120,00 recebido", OcrRect(20, 40, 400, 80)), // topo (y=40 <= 180) -> descarta
            OcrLine("16:25", OcrRect(20, 30, 120, 70)), // topo sem moeda -> mantem
            OcrLine("R$ 18,50", OcrRect(20, 900, 300, 970)) // cartao -> mantem
        )
        val filtered = OverlayExclusion.filterTopStatusBarNoise(lines, cropHeight = 2400)
        assertEquals(1, filtered.droppedLines.size)
        assertEquals("R$ 120,00 recebido", filtered.droppedLines.first().text)
        assertEquals(2, filtered.keptLines.size)
        assertTrue(filtered.keptLines.any { it.text == "16:25" })
        assertTrue(filtered.keptLines.any { it.text == "R$ 18,50" })
    }
}
