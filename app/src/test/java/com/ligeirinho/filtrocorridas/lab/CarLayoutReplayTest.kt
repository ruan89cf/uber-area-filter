package com.ligeirinho.filtrocorridas.lab

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.model.FilterConfig
import org.junit.Assert.*
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import org.junit.Test

/** Simula linhas já reconhecidas. Não testa o ML Kit, cores, alvos de toque ou capturas reais. */
class CarLayoutReplayTest {
    private val both = FilterConfig(uberModuleEnabled = true, nineNineModuleEnabled = true)
    private val screens = listOf(720 to 1280, 1080 to 2400, 1220 to 2712)
    private val categories = listOf("UberX", "Comfort", "Black", "99Pop", "99Plus", "99 Negocia")

    // Alturas em milésimos da tela. Altera a posição do cabeçalho e do preço,
    // mantendo os dois trechos e a ação na metade inferior do cartão.
    private fun scene(
        label: String, width: Int, height: Int, start: Int, withButton: Boolean = true
    ): List<Pair<String, Rect?>> {
        val uber = !label.startsWith("99")
        val lines = mutableListOf<Pair<String, Rect?>>()
        fun line(text: String, y: Int, x: Int = 65, end: Int = 910, size: Int = 20) {
            lines += text to Rect().apply {
                left = width * x / 1000
                right = width * end / 1000
                top = height * y / 1000
                bottom = height * (y + size) / 1000
            }
        }
        line("R$ 127,50", 45, 320, 690)
        line(label, start, 65, 380)
        if (uber) line("Exclusivo", start, 405, 690)
        line("R$ 24,00", start + 40, 65, 570, 38)
        line(if (uber) "Est. de R$ 3,00/km" else "R$ 3,00/km", start + 92)
        if (!uber) line("0% de Taxa99 semanal", start + 120)
        line(if (uber) "4,94 (211)" else "4,94 • 211 corridas", start + 150)
        line("4 min (1,5 km)", 660)
        line("Rua das Flores, 100 - Centro", 695)
        line("12 min (6,5 km)", 755)
        line("Rua das Palmeiras, 70 - Centro", 790)
        if (withButton) {
            if (label == "99 Negocia") {
                line("Aceitar por R$ 24,00", 850)
                line("R$ 26,00", 924, 90, 380)
                line("R$ 28,00", 924, 410, 690)
            } else line("Aceitar", 895)
        }
        return lines
    }

    // Apenas laboratório. Sugere um valor já impresso, sem modificar a oferta ou os toques.
    private fun anchoredPrice(lines: List<Pair<String, Rect?>>, ride: ParsedRideOffer?): Double? {
        if (ride?.isRideOffer != true || ride.ridePrice != null) return null
        val km = ride.totalDistanceKm?.takeIf { it > 0 } ?: return null
        val header = Regex("(?i)^(Uber ?X|(?:Uber )?Comfort|(?:Uber )?Black|99 ?(?:Pop|Plus))$")
        val amount = Regex("""R\$\s*(\d{1,3}[.,]\d{2})""")
        val rate = Regex("""(?i)(?:Est\. de )?R\$\s*(\d{1,2}[.,]\d{2})\s*/km""")
        val (category, title) = lines.singleOrNull { header.matches(it.first.trim()) } ?: return null
        if (title == null || category.startsWith("99") != (ride.appSource == "99")) return null
        if (lines.count { it.first.trim().equals("Aceitar", true) } != 1) return null
        val (rateText, rateBox) = lines.singleOrNull { rate.matches(it.first.trim()) } ?: return null
        if (rateBox == null) return null
        val lineHeight = (title.bottom - title.top).coerceAtLeast(1)
        if (rateBox.top - title.top !in 1..(lineHeight * 8)) return null
        val (priceText, priceBox) = lines.singleOrNull { (text, box) ->
            box != null && box.top >= title.bottom && box.bottom <= rateBox.top && text.contains("R$")
        } ?: return null
        if (priceBox == null || priceBox.left >= title.right || priceBox.right <= title.left) return null
        val price = amount.matchEntire(priceText.trim())?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
            ?: return null
        val perKm = rate.matchEntire(rateText.trim())!!.groupValues[1].replace(',', '.').toDouble()
        return price.takeIf { it > 0 && kotlin.math.abs(it / km - perKm) <= 0.05 }
    }

    @Test
    fun compareCardPositions() {
        for (label in categories) {
            val source = if (label.startsWith("99")) "99" else "UBER"
            for (start in listOf(140, 220, 260, 340, 460)) {
                var missing = 0
                for ((w, h) in screens) {
                    val lines = scene(label, w, h, start)
                    val id = "$label $w×$h topo=$start"
                    val ride = AppCaptureRouter.parseOrderedLines(lines, null, w, h, both, source)
                    assertTrue(id, ride?.isRideOffer == true)
                    requireNotNull(ride)
                    assertEquals(id, source, ride.appSource)
                    assertEquals(id, 1.5, ride.pickupDistanceKm)
                    assertEquals(id, 4.0, ride.pickupMinutes)
                    assertEquals(id, 6.5, ride.dropoffDistanceKm)
                    assertEquals(id, 12.0, ride.dropoffMinutes)
                    assertEquals(id, label == "99 Negocia", ride.isNegotiable)
                    val suggestion = anchoredPrice(lines, ride)
                    if (ride.ridePrice == null) missing++ else assertNull(id, suggestion)
                    if (start >= 340 || label == "99 Negocia") assertEquals(id, 24.0, ride.ridePrice)
                    assertEquals(id, 24.0, ride.ridePrice ?: suggestion)
                }
                println("$label topo=$start sem preço no original=$missing")
            }
        }
    }

    @Test
    fun abstainOnConflictingOrMissingEvidence() {
        for (label in listOf("UberX", "99Pop")) {
            val source = if (label == "UberX") "UBER" else "99"
            val lines = scene(label, 1080, 2400, 140)
            val ride = requireNotNull(AppCaptureRouter.parseOrderedLines(lines, null, 1080, 2400, both, source))
                .copy(ridePrice = null)
            val price = lines.single { it.first == "R$ 24,00" }
            val variants = listOf(
                lines - price,
                lines + ("R$ 18,00" to price.second),
                lines - price + ("R$ 42,00" to price.second),
                lines - price + ("R$ 24,00" to Rect().apply { left = 900; right = 990; top = 432; bottom = 523 }),
                lines + lines.first { it.first == label },
                lines.filterNot { it.first.contains("/km") },
                lines.filterNot { it.first == "Aceitar" }
            )
            for (variant in variants) assertNull(label, anchoredPrice(variant, ride))
        }
    }

    @Test
    fun noRecoveryForCardWithoutExplicitButton() {
        for (label in listOf("99Pop", "99Plus", "99 Negocia")) {
            for ((w, h) in screens) {
                val lines = scene(label, w, h, 460, withButton = false)
                val ride = AppCaptureRouter.parseOrderedLines(lines, null, w, h, both, "99")
                val found = ride?.isRideOffer == true
                println("$label $w sem botão, oferta=$found")
                assertNull(anchoredPrice(lines, ride))
            }
        }
    }
}
