package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

class CardPaletteTest {

    private fun minBgContrast(fg: Int, pal: CardPalette.Colors): Double =
        min(CardPalette.contrast(fg, pal.bgTop), CardPalette.contrast(fg, pal.bgBottom))

    @Test
    fun checkingRouteGrayRemainsUntouchedAndTakesPrecedence() {
        assertEquals("#52525B", CardPalette.CHECKING_ROUTE_HEX)
        assertTrue(CardPalette.isCheckingHex(CardPalette.CHECKING_ROUTE_HEX))
        assertTrue(CardPalette.isCheckingHex("#64748B"))
        assertFalse(CardPalette.isCheckingHex(CardPalette.WORSE_ROUTE_HEX))
        assertFalse(CardPalette.isCheckingHex(CardPalette.NO_TRAFFIC_RESPONSE_HEX))

        val day = CardPalette.build(CardPalette.parseHex(CardPalette.CHECKING_ROUTE_HEX), Decision.INSIDE_AREA, night = false)
        assertEquals("#4A4A52", CardPalette.toHex(day.bgTop))
        assertEquals("#38383F", CardPalette.toHex(day.bgBottom))
        assertEquals("#E4E4E7", CardPalette.toHex(day.accent))
        assertEquals("⟳", CardPalette.glyph(Decision.INSIDE_AREA, isChecking = true))
        assertEquals("⟳", CardPalette.glyph(Decision.OUTSIDE_AREA, zoneColorHex = CardPalette.CHECKING_ROUTE_HEX))

        val night = CardPalette.build(CardPalette.parseHex(CardPalette.CHECKING_ROUTE_HEX), Decision.INSIDE_AREA, night = true)
        assertEquals("#27272A", CardPalette.toHex(night.bgTop))
        assertEquals("#18181B", CardPalette.toHex(night.bgBottom))
        assertEquals("#A1A1AA", CardPalette.toHex(night.accent))

        // isChecking=true sempre vence qualquer sentinel/cor
        val overrideDay = CardPalette.build(CardPalette.parseHex(CardPalette.NO_TRAFFIC_RESPONSE_HEX), Decision.UNCERTAIN, night = false, isChecking = true)
        assertEquals("#4A4A52", CardPalette.toHex(overrideDay.bgTop))
    }

    @Test
    fun allSixApprovedStatesMatchSpecInDayAndNight() {
        // 2. Verde — Boa / Aceita (intocado)
        val greenDay = CardPalette.build(null, Decision.INSIDE_AREA, night = false)
        assertEquals("#065F46", CardPalette.toHex(greenDay.bgTop))
        assertEquals("#044735", CardPalette.toHex(greenDay.bgBottom))
        assertEquals("#6EE7B7", CardPalette.toHex(greenDay.accent))

        val greenNight = CardPalette.build(null, Decision.INSIDE_AREA, night = true)
        assertEquals("#0B2F23", CardPalette.toHex(greenNight.bgTop))
        assertEquals("#071F17", CardPalette.toHex(greenNight.bgBottom))
        assertEquals("#34D399", CardPalette.toHex(greenNight.accent))

        // Default config colorInsideHex (#0A2E1D) and Zone Verde (#16A34A) also map to Verde
        val greenZoneDay = CardPalette.build(CardPalette.parseHex("#16A34A"), Decision.INSIDE_AREA, night = false)
        assertEquals("#065F46", CardPalette.toHex(greenZoneDay.bgTop))
        assertEquals("#6EE7B7", CardPalette.toHex(greenZoneDay.accent))

        // 3. Vermelho V2 (Vermelho Sinal Vivo) — Fora dos critérios (RECUSANDO)
        val redDay = CardPalette.build(CardPalette.parseHex("#330A0A"), Decision.OUTSIDE_AREA, night = false)
        assertEquals("#CC1616", CardPalette.toHex(redDay.bgTop))
        assertEquals("#A61010", CardPalette.toHex(redDay.bgBottom))
        assertEquals("#FFFFFF", CardPalette.toHex(redDay.accent))
        assertEquals("✕", CardPalette.glyph(Decision.OUTSIDE_AREA))

        val redNight = CardPalette.build(CardPalette.parseHex("#330A0A"), Decision.OUTSIDE_AREA, night = true)
        assertEquals("#751010", CardPalette.toHex(redNight.bgTop))
        assertEquals("#500909", CardPalette.toHex(redNight.bgBottom))
        assertEquals("#FCA5A5", CardPalette.toHex(redNight.accent))

        // 4. Grafite + Vermelho Vivo (G1) — Trajeto Real Pior / Tempo Ruim (VOCÊ DECIDE)
        val worseHex = CardPalette.WORSE_ROUTE_HEX
        assertEquals("#5E1128", worseHex)
        assertTrue(CardPalette.isWorseRouteHex(worseHex))
        assertFalse(CardPalette.isNoTrafficResponseHex(worseHex))
        assertEquals("!", CardPalette.glyph(Decision.OUTSIDE_AREA, zoneColorHex = worseHex))

        val worseDay = CardPalette.build(CardPalette.parseHex(worseHex), Decision.OUTSIDE_AREA, night = false)
        assertEquals("#242833", CardPalette.toHex(worseDay.bgTop))
        assertEquals("#151821", CardPalette.toHex(worseDay.bgBottom))
        assertEquals("#EF4444", CardPalette.toHex(worseDay.accent))
        assertEquals("#EF4444", CardPalette.toHex(worseDay.cardStroke))
        assertEquals("#F87171", CardPalette.toHex(worseDay.pillStroke))
        assertEquals("#EF4444", CardPalette.toHex(worseDay.progressFill))

        val worseNight = CardPalette.build(CardPalette.parseHex(worseHex), Decision.OUTSIDE_AREA, night = true)
        assertEquals("#161922", CardPalette.toHex(worseNight.bgTop))
        assertEquals("#0C0E14", CardPalette.toHex(worseNight.bgBottom))
        assertEquals("#EF4444", CardPalette.toHex(worseNight.accent))

        // 5. Amarelo Solar Brilhante (A3) — Local Incerto / Retorno / Manual (VOCÊ DECIDE)
        val yellowDay = CardPalette.build(null, Decision.UNCERTAIN, night = false)
        assertEquals("#FDE047", CardPalette.toHex(yellowDay.bgTop))
        assertEquals("#FACC15", CardPalette.toHex(yellowDay.bgBottom))
        assertEquals("#09090B", CardPalette.toHex(yellowDay.accent))
        assertTrue(yellowDay.isLightBg)
        assertEquals("?", CardPalette.glyph(Decision.UNCERTAIN))

        val yellowNight = CardPalette.build(null, Decision.UNCERTAIN, night = true)
        assertEquals("#D8AD12", CardPalette.toHex(yellowNight.bgTop))
        assertEquals("#C4970C", CardPalette.toHex(yellowNight.bgBottom))
        assertEquals("#09090B", CardPalette.toHex(yellowNight.accent))
        assertTrue(yellowNight.isLightBg)

        // 6. Preto Obsidiana — Rota Sem Resposta (/v1/traffic timeout / 429) (intocado)
        val obsidianHex = CardPalette.NO_TRAFFIC_RESPONSE_HEX
        assertTrue(CardPalette.isNoTrafficResponseHex(obsidianHex))
        assertFalse(CardPalette.isWorseRouteHex(obsidianHex))
        assertEquals("!", CardPalette.glyph(Decision.UNCERTAIN, zoneColorHex = obsidianHex))

        val obsDay = CardPalette.build(CardPalette.parseHex(obsidianHex), Decision.UNCERTAIN, night = false)
        assertEquals("#111318", CardPalette.toHex(obsDay.bgTop))
        assertEquals("#08090C", CardPalette.toHex(obsDay.bgBottom))
        assertEquals("#94A3B8", CardPalette.toHex(obsDay.accent))
        assertEquals("#64748B", CardPalette.toHex(obsDay.cardStroke))
        assertEquals("#FFFFFF", CardPalette.toHex(obsDay.textPrimary))

        val obsNight = CardPalette.build(CardPalette.parseHex(obsidianHex), Decision.UNCERTAIN, night = true)
        assertEquals("#090B0E", CardPalette.toHex(obsNight.bgTop))
        assertEquals("#040507", CardPalette.toHex(obsNight.bgBottom))
        assertEquals("#CBD5E1", CardPalette.toHex(obsNight.accent))
    }

    @Test
    fun sixStatesAreDistinctAndMeetReadabilityContrast() {
        for (night in listOf(false, true)) {
            val states = listOf(
                "checking" to CardPalette.build(CardPalette.parseHex(CardPalette.CHECKING_ROUTE_HEX), Decision.INSIDE_AREA, night, isChecking = true),
                "green" to CardPalette.build(null, Decision.INSIDE_AREA, night),
                "red" to CardPalette.build(null, Decision.OUTSIDE_AREA, night),
                "worseRoute" to CardPalette.build(CardPalette.parseHex(CardPalette.WORSE_ROUTE_HEX), Decision.OUTSIDE_AREA, night),
                "yellow" to CardPalette.build(null, Decision.UNCERTAIN, night),
                "obsidian" to CardPalette.build(CardPalette.parseHex(CardPalette.NO_TRAFFIC_RESPONSE_HEX), Decision.UNCERTAIN, night)
            )

            // Todos os 6 estados têm fundo topo e fundo base únicos
            assertEquals("Todos os 6 estados devem ter bgTop distinto (night=$night)", 6, states.map { it.second.bgTop }.toSet().size)
            assertEquals("Todos os 6 estados devem ter bgBottom distinto (night=$night)", 6, states.map { it.second.bgBottom }.toSet().size)

            // G1 (Grafite+Vermelho) é claramente diferente do Vermelho Sinal V2, do Amarelo A3, do Cinza e do Preto Obsidiana
            val red = states.first { it.first == "red" }.second
            val worse = states.first { it.first == "worseRoute" }.second
            val yellow = states.first { it.first == "yellow" }.second
            val checking = states.first { it.first == "checking" }.second
            val obsidian = states.first { it.first == "obsidian" }.second

            assertNotEquals(red.bgTop, worse.bgTop)
            assertNotEquals(red.accent, worse.accent)
            assertNotEquals(red.bgTop, yellow.bgTop)
            assertNotEquals(worse.bgTop, obsidian.bgTop)
            assertNotEquals(checking.bgTop, obsidian.bgTop)
            assertTrue(
                "Preto Obsidiana deve ser bem mais escuro que Cinza Conferindo (night=$night)",
                CardPalette.relativeLuminance(obsidian.bgTop) < CardPalette.relativeLuminance(checking.bgTop) * 0.45
            )

            for ((name, pal) in states) {
                val primaryContrast = minBgContrast(pal.textPrimary, pal)
                val minPrimary = if (name == "red" && !night) 5.5 else 7.0
                assertTrue(
                    "Contraste insuficiente do texto principal em $name (night=$night): $primaryContrast",
                    primaryContrast >= minPrimary
                )
                val accentTextContrast = minBgContrast(pal.accentText, pal)
                assertTrue(
                    "Contraste insuficiente de accentText em $name (night=$night): $accentTextContrast",
                    accentTextContrast >= 4.5
                )
            }
        }
    }

    @Test
    fun allSixZoneColorsRemainUntouchedAndHaveStrongContrast() {
        assertEquals(
            listOf(
                "Verde" to "#16A34A",
                "Azul" to "#1D4ED8",
                "Roxo" to "#6D28D9",
                "Ciano" to "#22D3EE",
                "Rosa" to "#DB2777",
                "Branco" to "#F8FAFC"
            ),
            CardPalette.ZONE_COLORS
        )
        val highLumZones = CardPalette.ZONE_COLORS.filter { (_, hex) ->
            val argb = CardPalette.parseHex(hex)!!
            CardPalette.relativeLuminance(argb) > 0.72
        }
        assertEquals("Apenas Branco (#F8FAFC) deve acionar tratamento de alta luminância no tema claro", listOf("Branco" to "#F8FAFC"), highLumZones)

        for ((name, hex) in CardPalette.ZONE_COLORS) {
            val argb = CardPalette.parseHex(hex)!!
            for (night in listOf(false, true)) {
                val pal = CardPalette.build(argb, Decision.INSIDE_AREA, night)
                val primaryContrast = minBgContrast(pal.textPrimary, pal)
                assertTrue("Zona $name (night=$night) texto principal contraste=$primaryContrast", primaryContrast >= 6.0)
            }
        }
    }

    @Test
    fun rejectionV2PaletteMatchesExactSpecAndMeetsContrast() {
        // Tanto userArgb=null quanto #330A0A e #B71C1C devem entregar exatamente a paleta V2 (Dia e Noite)
        for (userArgb in listOf(null, CardPalette.parseHex("#330A0A"), CardPalette.parseHex("#B71C1C"))) {
            val day = CardPalette.build(userArgb, Decision.OUTSIDE_AREA, night = false)
            assertEquals(0xFFCC1616.toInt(), day.bgTop)
            assertEquals(0xFFA61010.toInt(), day.bgBottom)
            assertEquals(0xFFFFFFFF.toInt(), day.accent)
            assertEquals(0xFFFFFFFF.toInt(), day.accentText)
            assertEquals(0xFFFFFFFF.toInt(), day.cardStroke)
            assertEquals(0x946E0808.toInt(), day.pillBg)
            assertEquals(0xFFFFFFFF.toInt(), day.pillStroke)
            assertEquals(0xFFFFFFFF.toInt(), day.pillText)
            assertEquals(0xFFFFFFFF.toInt(), day.textPrimary)
            assertEquals(0xFFFFF5F5.toInt(), day.textSecondary)
            assertEquals(0xFFFFEDED.toInt(), day.textTertiary)
            assertEquals(0xFFDCFCE7.toInt(), day.ok)
            assertEquals(0xFFFEF9C3.toInt(), day.bad)
            assertEquals(0xFFFFFFFF.toInt(), day.badText)
            assertEquals(0xFFFEF9C3.toInt(), day.warn)
            assertEquals(0xFFE0F2FE.toInt(), day.info)
            assertEquals(0xFFF3E8FF.toInt(), day.purple)
            assertEquals(0xFF8A0E0E.toInt(), day.cellBg)
            assertEquals(0x3DFFFFFF, day.cellStroke)
            assertEquals(0xFF850D0D.toInt(), day.cellBadBg)
            assertEquals(0xFFFEF9C3.toInt(), day.cellBadStroke)
            assertEquals(0x94540606.toInt(), day.reasonBg)
            assertEquals(0xA6FFFFFF.toInt(), day.reasonStroke)
            assertEquals(0xFFFFFFFF.toInt(), day.reasonText)
            assertEquals(0x3DFFFFFF, day.progressTrack)
            assertEquals(0xFFFFFFFF.toInt(), day.progressFill)
            assertEquals(0xFFA61010.toInt(), day.glyphOnAccent)
            assertEquals(0x3DFFFFFF, day.divider)
            assertFalse(day.isLightBg)

            // Contraste V2 Dia (Sol) — todos os tokens >= WCAG AA 4.5:1
            assertTrue("V2 Dia textPrimary >= 5.5:1 on bgTop", CardPalette.contrast(day.textPrimary, day.bgTop) >= 5.5)
            assertTrue("V2 Dia textPrimary >= 7.0:1 on bgBottom", CardPalette.contrast(day.textPrimary, day.bgBottom) >= 7.0)
            assertTrue("V2 Dia textSecondary >= 4.5:1", minBgContrast(day.textSecondary, day) >= 4.5)
            assertTrue("V2 Dia textTertiary >= 4.5:1", minBgContrast(day.textTertiary, day) >= 4.5)
            assertTrue("V2 Dia bad >= 4.5:1", minBgContrast(day.bad, day) >= 4.5)
            assertTrue("V2 Dia ok >= 4.5:1", minBgContrast(day.ok, day) >= 4.5)
            assertTrue("V2 Dia textPrimary on cellBg >= 7:1", CardPalette.contrast(day.textPrimary, day.cellBg) >= 7.0)
            assertTrue("V2 Dia textPrimary on cellBadBg >= 7:1", CardPalette.contrast(day.textPrimary, day.cellBadBg) >= 7.0)
            assertTrue("V2 Dia bad on cellBadBg >= 7:1", CardPalette.contrast(day.bad, day.cellBadBg) >= 7.0)
            assertTrue("V2 Dia glyphOnAccent on accent >= 7:1", CardPalette.contrast(day.glyphOnAccent, day.accent) >= 7.0)
            val dayReasonComposite = CardPalette.blend(day.bgTop, CardPalette.opaque(day.reasonBg), CardPalette.alphaOf(day.reasonBg) / 255f)
            assertTrue("V2 Dia reasonText on reasonBg >= 7:1", CardPalette.contrast(day.reasonText, dayReasonComposite) >= 7.0)

            val night = CardPalette.build(userArgb, Decision.OUTSIDE_AREA, night = true)
            assertEquals(0xFF751010.toInt(), night.bgTop)
            assertEquals(0xFF500909.toInt(), night.bgBottom)
            assertEquals(0xFFFCA5A5.toInt(), night.accent)
            assertEquals(0xFFFEE2E2.toInt(), night.accentText)
            assertEquals(0xFFFCA5A5.toInt(), night.cardStroke)
            assertEquals(0x42FCA5A5, night.pillBg)
            assertEquals(0xFFFEE2E2.toInt(), night.pillStroke)
            assertEquals(0xFFFFFFFF.toInt(), night.pillText)
            assertEquals(0xFFFFFFFF.toInt(), night.textPrimary)
            assertEquals(0xFFFEE2E2.toInt(), night.textSecondary)
            assertEquals(0xFFFECACA.toInt(), night.textTertiary)
            assertEquals(0xFF86EFAC.toInt(), night.ok)
            assertEquals(0xFFFEF08A.toInt(), night.bad)
            assertEquals(0xFFFFFFFF.toInt(), night.badText)
            assertEquals(0xFFFDE047.toInt(), night.warn)
            assertEquals(0xFF7DD3FC.toInt(), night.info)
            assertEquals(0xFFC4B5FD.toInt(), night.purple)
            assertEquals(0xFF4B0808.toInt(), night.cellBg)
            assertEquals(0x29FFFFFF, night.cellStroke)
            assertEquals(0xFF821313.toInt(), night.cellBadBg)
            assertEquals(0xFFFEF08A.toInt(), night.cellBadStroke)
            assertEquals(0x99360606.toInt(), night.reasonBg)
            assertEquals(0x94FECACA.toInt(), night.reasonStroke)
            assertEquals(0xFFFFFFFF.toInt(), night.reasonText)
            assertEquals(0x2EFFFFFF, night.progressTrack)
            assertEquals(0xFFFCA5A5.toInt(), night.progressFill)
            assertEquals(0xFF500909.toInt(), night.glyphOnAccent)
            assertEquals(0x2EFFFFFF, night.divider)
            assertFalse(night.isLightBg)

            // Contraste V2 Noite + baixa luminancia (< 0.045)
            assertTrue("V2 Noite lum < 0.045", CardPalette.relativeLuminance(night.bgTop) < 0.045)
            assertTrue("V2 Noite accent >= 4.5:1", minBgContrast(night.accent, night) >= 4.5)
            assertTrue("V2 Noite textPrimary >= 7:1", minBgContrast(night.textPrimary, night) >= 7.0)
            assertTrue("V2 Noite accentText >= 7:1", minBgContrast(night.accentText, night) >= 7.0)
            assertTrue("V2 Noite textSecondary >= 7:1", minBgContrast(night.textSecondary, night) >= 7.0)
            assertTrue("V2 Noite textTertiary >= 7:1", minBgContrast(night.textTertiary, night) >= 7.0)
            assertTrue("V2 Noite ok >= 7:1", minBgContrast(night.ok, night) >= 7.0)
            assertTrue("V2 Noite bad >= 7:1", minBgContrast(night.bad, night) >= 7.0)
            assertTrue("V2 Noite warn >= 7:1", minBgContrast(night.warn, night) >= 7.0)
            assertTrue("V2 Noite textPrimary on cellBg >= 7:1", CardPalette.contrast(night.textPrimary, night.cellBg) >= 7.0)
            assertTrue("V2 Noite textPrimary on cellBadBg >= 7:1", CardPalette.contrast(night.textPrimary, night.cellBadBg) >= 7.0)
            assertTrue("V2 Noite bad on cellBadBg >= 5:1", CardPalette.contrast(night.bad, night.cellBadBg) >= 5.0)
            assertTrue("V2 Noite glyphOnAccent on accent >= 7:1", CardPalette.contrast(night.glyphOnAccent, night.accent) >= 7.0)
            val nightReasonComposite = CardPalette.blend(night.bgTop, CardPalette.opaque(night.reasonBg), CardPalette.alphaOf(night.reasonBg) / 255f)
            assertTrue("V2 Noite reasonText on reasonBg >= 7:1", CardPalette.contrast(night.reasonText, nightReasonComposite) >= 7.0)
        }
    }

    @Test
    fun worseRouteG1PaletteMatchesExactSpecAndMeetsContrast() {
        assertEquals("#5E1128", CardPalette.WORSE_ROUTE_HEX)
        val sentinel = CardPalette.parseHex(CardPalette.WORSE_ROUTE_HEX)

        val day = CardPalette.build(sentinel, Decision.OUTSIDE_AREA, night = false)
        assertEquals(0xFF242833.toInt(), day.bgTop)
        assertEquals(0xFF151821.toInt(), day.bgBottom)
        assertEquals(0xFFEF4444.toInt(), day.accent)
        assertEquals(0xFFFCA5A5.toInt(), day.accentText)
        assertEquals(0xFFEF4444.toInt(), day.cardStroke)
        assertEquals(0x38EF4444, day.pillBg)
        assertEquals(0xFFF87171.toInt(), day.pillStroke)
        assertEquals(0xFFFEE2E2.toInt(), day.pillText)
        assertEquals(0xFFFFFFFF.toInt(), day.textPrimary)
        assertEquals(0xFFE2E8F0.toInt(), day.textSecondary)
        assertEquals(0xFFCBD5E1.toInt(), day.textTertiary)
        assertEquals(0xFF4ADE80.toInt(), day.ok)
        assertEquals(0xFFFCA5A5.toInt(), day.bad)
        assertEquals(0xFFFEE2E2.toInt(), day.badText)
        assertEquals(0xFFFDE047.toInt(), day.warn)
        assertEquals(0xFF7DD3FC.toInt(), day.info)
        assertEquals(0xFFC4B5FD.toInt(), day.purple)
        assertEquals(0xFF191D26.toInt(), day.cellBg)
        assertEquals(0x47EF4444, day.cellStroke)
        assertEquals(0xFF4C1D24.toInt(), day.cellBadBg)
        assertEquals(0xFFF87171.toInt(), day.cellBadStroke)
        assertEquals(0x24FFFFFF, day.progressTrack)
        assertEquals(0xFFEF4444.toInt(), day.progressFill)
        assertEquals(0xFFFFFFFF.toInt(), day.glyphOnAccent)
        assertEquals(0x4DEF4444, day.divider)
        assertFalse(day.isLightBg)

        assertTrue("G1 Dia textPrimary >= 12:1", minBgContrast(day.textPrimary, day) >= 12.0)
        assertTrue("G1 Dia accentText >= 7:1", minBgContrast(day.accentText, day) >= 7.0)
        assertTrue("G1 Dia textPrimary on cellBg >= 12:1", CardPalette.contrast(day.textPrimary, day.cellBg) >= 12.0)
        assertTrue("G1 Dia textPrimary on cellBadBg >= 12:1", CardPalette.contrast(day.textPrimary, day.cellBadBg) >= 12.0)
        assertTrue("G1 Dia bad on cellBadBg >= 7:1", CardPalette.contrast(day.bad, day.cellBadBg) >= 7.0)

        val night = CardPalette.build(sentinel, Decision.OUTSIDE_AREA, night = true)
        assertEquals(0xFF161922.toInt(), night.bgTop)
        assertEquals(0xFF0C0E14.toInt(), night.bgBottom)
        assertEquals(0xFFEF4444.toInt(), night.accent)
        assertEquals(0xFFFCA5A5.toInt(), night.accentText)
        assertEquals(0xFFEF4444.toInt(), night.cardStroke)
        assertEquals(0x38EF4444, night.pillBg)
        assertEquals(0xFFF87171.toInt(), night.pillStroke)
        assertEquals(0xFFFEE2E2.toInt(), night.pillText)
        assertEquals(0xFFF8FAFC.toInt(), night.textPrimary)
        assertEquals(0xFFCBD5E1.toInt(), night.textSecondary)
        assertEquals(0xFF94A3B8.toInt(), night.textTertiary)
        assertEquals(0xFF4ADE80.toInt(), night.ok)
        assertEquals(0xFFF87171.toInt(), night.bad)
        assertEquals(0xFFFECACA.toInt(), night.badText)
        assertEquals(0xFFFBBF24.toInt(), night.warn)
        assertEquals(0xFF7DD3FC.toInt(), night.info)
        assertEquals(0xFFC4B5FD.toInt(), night.purple)
        assertEquals(0xFF10131B.toInt(), night.cellBg)
        assertEquals(0x3DEF4444, night.cellStroke)
        assertEquals(0xFF3E151B.toInt(), night.cellBadBg)
        assertEquals(0xFFF87171.toInt(), night.cellBadStroke)
        assertEquals(0x1FFFFFFF, night.progressTrack)
        assertEquals(0xFFEF4444.toInt(), night.progressFill)
        assertEquals(0xFFFFFFFF.toInt(), night.glyphOnAccent)
        assertEquals(0x42EF4444, night.divider)
        assertFalse(night.isLightBg)

        assertTrue("G1 Noite textPrimary >= 14:1", minBgContrast(night.textPrimary, night) >= 14.0)
        assertTrue("G1 Noite accentText >= 7:1", minBgContrast(night.accentText, night) >= 7.0)
        assertTrue("G1 Noite textPrimary on cellBg >= 14:1", CardPalette.contrast(night.textPrimary, night.cellBg) >= 14.0)
        assertTrue("G1 Noite textPrimary on cellBadBg >= 12:1", CardPalette.contrast(night.textPrimary, night.cellBadBg) >= 12.0)
        assertTrue("G1 Noite bad on cellBadBg >= 5:1", CardPalette.contrast(night.bad, night.cellBadBg) >= 5.0)
    }

    @Test
    fun solarYellowA3PaletteMatchesExactSpecAcrossDecisionsAndYellowHexes() {
        assertEquals(48f, CardPalette.fallbackHue(Decision.RETURN_TO_AREA), 0.01f)
        assertEquals(48f, CardPalette.fallbackHue(Decision.UNCERTAIN), 0.01f)
        assertEquals(48f, CardPalette.fallbackHue(Decision.UNKNOWN_KEEP), 0.01f)

        val defaultYellowHex = FilterConfig().colorYellowReturnHex
        assertEquals("#3B2806", defaultYellowHex)
        val defaultYellowHue = CardPalette.rgbToHsl(CardPalette.parseHex(defaultYellowHex)!!)[0]
        assertTrue("Default colorYellowReturnHex (#3B2806) deve cair em 36..66 (matiz=$defaultYellowHue)", defaultYellowHue in 36f..66f)

        val cases = listOf(
            null to Decision.UNCERTAIN,
            null to Decision.RETURN_TO_AREA,
            null to Decision.UNKNOWN_KEEP,
            CardPalette.parseHex(defaultYellowHex) to Decision.RETURN_TO_AREA,
            CardPalette.parseHex("#FACC15") to Decision.INSIDE_AREA
        )

        for ((userArgb, decision) in cases) {
            val day = CardPalette.build(userArgb, decision, night = false)
            assertEquals(0xFFFDE047.toInt(), day.bgTop)
            assertEquals(0xFFFACC15.toInt(), day.bgBottom)
            assertEquals(0xFF09090B.toInt(), day.accent)
            assertEquals(0xFF09090B.toInt(), day.accentText)
            assertEquals(0xFF09090B.toInt(), day.cardStroke)
            assertEquals(0xFF09090B.toInt(), day.pillBg)
            assertEquals(0xFF09090B.toInt(), day.pillStroke)
            assertEquals(0xFFFEF08A.toInt(), day.pillText)
            assertEquals(0xFF09090B.toInt(), day.textPrimary)
            assertEquals(0xFF18181B.toInt(), day.textSecondary)
            assertEquals(0xFF27272A.toInt(), day.textTertiary)
            assertEquals(0xFF065F46.toInt(), day.ok)
            assertEquals(0xFF7F1D1D.toInt(), day.bad)
            assertEquals(0xFF7F1D1D.toInt(), day.badText)
            assertEquals(0xFF713F12.toInt(), day.warn)
            assertEquals(0xFF0C4A6E.toInt(), day.info)
            assertEquals(0xFF4C1D95.toInt(), day.purple)
            assertEquals(0xFFFEED8E.toInt(), day.cellBg)
            assertEquals(0x2E09090B, day.cellStroke)
            assertEquals(0xFFF0B432.toInt(), day.cellBadBg)
            assertEquals(0xFF7F1D1D.toInt(), day.cellBadStroke)
            assertEquals(0x3309090B, day.progressTrack)
            assertEquals(0xFF09090B.toInt(), day.progressFill)
            assertEquals(0xFFFDE047.toInt(), day.glyphOnAccent)
            assertEquals(0x3309090B, day.divider)
            assertTrue(day.isLightBg)

            assertTrue("A3 Dia textPrimary >= 12:1", minBgContrast(day.textPrimary, day) >= 12.0)
            assertTrue("A3 Dia textTertiary >= 9:1", minBgContrast(day.textTertiary, day) >= 9.0)
            assertTrue("A3 Dia ok >= 4.5:1", minBgContrast(day.ok, day) >= 4.5)
            assertTrue("A3 Dia bad >= 4.5:1", minBgContrast(day.bad, day) >= 4.5)
            assertTrue("A3 Dia bad on cellBadBg >= 4.5:1", CardPalette.contrast(day.bad, day.cellBadBg) >= 4.5)
            assertTrue("A3 Dia warn >= 4.5:1", minBgContrast(day.warn, day) >= 4.5)
            assertTrue("A3 Dia textPrimary on cellBg >= 14:1", CardPalette.contrast(day.textPrimary, day.cellBg) >= 14.0)
            assertTrue("A3 Dia textPrimary on cellBadBg >= 10:1", CardPalette.contrast(day.textPrimary, day.cellBadBg) >= 10.0)
            assertTrue("A3 Dia glyphOnAccent on accent >= 14:1", CardPalette.contrast(day.glyphOnAccent, day.accent) >= 14.0)

            val night = CardPalette.build(userArgb, decision, night = true)
            assertEquals(0xFFD8AD12.toInt(), night.bgTop)
            assertEquals(0xFFC4970C.toInt(), night.bgBottom)
            assertEquals(0xFF09090B.toInt(), night.accent)
            assertEquals(0xFF09090B.toInt(), night.accentText)
            assertEquals(0xFFFEF08A.toInt(), night.cardStroke)
            assertEquals(0xFF09090B.toInt(), night.pillBg)
            assertEquals(0xFF09090B.toInt(), night.pillStroke)
            assertEquals(0xFFFEF08A.toInt(), night.pillText)
            assertEquals(0xFF09090B.toInt(), night.textPrimary)
            assertEquals(0xFF141417.toInt(), night.textSecondary)
            assertEquals(0xFF18181B.toInt(), night.textTertiary)
            assertEquals(0xFF042411.toInt(), night.ok)
            assertEquals(0xFF4C0808.toInt(), night.bad)
            assertEquals(0xFF4C0808.toInt(), night.badText)
            assertEquals(0xFF351202.toInt(), night.warn)
            assertEquals(0xFF072940.toInt(), night.info)
            assertEquals(0xFF310654.toInt(), night.purple)
            assertEquals(0xFFE2C242.toInt(), night.cellBg)
            assertEquals(0x3809090B, night.cellStroke)
            assertEquals(0xFFDCA72E.toInt(), night.cellBadBg)
            assertEquals(0xFF4C0808.toInt(), night.cellBadStroke)
            assertEquals(0x3809090B, night.progressTrack)
            assertEquals(0xFF09090B.toInt(), night.progressFill)
            assertEquals(0xFFFEF08A.toInt(), night.glyphOnAccent)
            assertEquals(0x3809090B, night.divider)
            assertTrue(night.isLightBg)

            assertTrue("A3 Noite textPrimary >= 7:1", minBgContrast(night.textPrimary, night) >= 7.0)
            assertTrue("A3 Noite textTertiary >= 4.5:1", minBgContrast(night.textTertiary, night) >= 4.5)
            assertTrue("A3 Noite bad >= 4.5:1", minBgContrast(night.bad, night) >= 4.5)
            assertTrue("A3 Noite bad on cellBadBg >= 4.5:1", CardPalette.contrast(night.bad, night.cellBadBg) >= 4.5)
            assertTrue("A3 Noite warn >= 4.5:1", minBgContrast(night.warn, night) >= 4.5)
            assertTrue("A3 Noite ok >= 4.5:1", minBgContrast(night.ok, night) >= 4.5)
            assertTrue("A3 Noite textPrimary on cellBg >= 8:1", CardPalette.contrast(night.textPrimary, night.cellBg) >= 8.0)
            assertTrue("A3 Noite textPrimary on cellBadBg >= 7:1", CardPalette.contrast(night.textPrimary, night.cellBadBg) >= 7.0)
            assertTrue("A3 Noite pillText on pillBg >= 14:1", CardPalette.contrast(night.pillText, night.pillBg) >= 14.0)
            assertTrue("A3 Noite glyphOnAccent on accent >= 14:1", CardPalette.contrast(night.glyphOnAccent, night.accent) >= 14.0)
        }
    }
}
