package com.ligeirinho.filtrocorridas.platforms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InDriveMultiCardTest {

    private val extractor = InDriveExtractor()
    private val inDriveProfile = PlatformProfileRegistry.INDRIVE_PROFILE

    private fun obs(lines: List<OcrLine>): PlatformScreenObservation = PlatformScreenObservation(
        sessionGen = 1L,
        frameId = 1L,
        monotonicMs = 20_000L,
        exactPackage = PlatformProfileRegistry.PKG_INDRIVE,
        windowId = 20,
        windowLayer = 5,
        rotation = 0,
        screenWidth = 1080,
        screenHeight = 2400,
        windowBounds = OcrRect(0, 0, 1080, 2400),
        cropBounds = OcrRect(0, 0, 1080, 2400),
        ocrLines = lines
    )

    @Test
    fun segmentsThreeSimultaneousCardsWithZeroCrossCardMixing() {
        val result = extractor.extract(
            obs(
                listOf(
                    OcrLine("Solicitações de corrida", OcrRect(60, 120, 620, 180)),
                    // Card 1
                    OcrLine("R$ 22,00", OcrRect(60, 260, 320, 320)),
                    OcrLine("★ 4,9", OcrRect(820, 265, 1000, 315)),
                    OcrLine("1,2 km", OcrRect(60, 340, 240, 385)),
                    OcrLine("5,0 km", OcrRect(280, 340, 460, 385)),
                    OcrLine("Rua das Flores, 100", OcrRect(60, 400, 740, 445)),
                    OcrLine("Av. Paulista, 1500", OcrRect(60, 460, 740, 505)),
                    // Card 2
                    OcrLine("R$ 15,50", OcrRect(60, 660, 320, 720)),
                    OcrLine("★ 4,7", OcrRect(820, 665, 1000, 715)),
                    OcrLine("600 m", OcrRect(60, 740, 240, 785)),
                    OcrLine("2,8 km", OcrRect(280, 740, 460, 785)),
                    OcrLine("Rua Augusta, 40", OcrRect(60, 800, 740, 845)),
                    OcrLine("Bairro Pinheiros", OcrRect(60, 860, 740, 905)),
                    // Card 3
                    OcrLine("R$ 31,00", OcrRect(60, 1060, 320, 1120)),
                    OcrLine("★ 4,85", OcrRect(820, 1065, 1000, 1115)),
                    OcrLine("2,0 km", OcrRect(60, 1140, 240, 1185)),
                    OcrLine("8,0 km", OcrRect(280, 1140, 460, 1185)),
                    OcrLine("Av. Brasil, 200", OcrRect(60, 1200, 740, 1245)),
                    OcrLine("Aeroporto Congonhas", OcrRect(60, 1260, 740, 1305))
                )
            ),
            inDriveProfile
        )

        assertEquals(3, result.offers.size)
        assertEquals(ParseCompleteness.COMPLETE, result.completeness)

        // Faixas estritamente disjuntas em Y
        assertTrue(result.offers[0].cardBounds.bottom <= result.offers[1].cardBounds.top)
        assertTrue(result.offers[1].cardBounds.bottom <= result.offers[2].cardBounds.top)

        // Card 1: R$ 22,00 · 6,2 km · 4,9 · Flores -> Paulista
        val c1 = result.offers[0]
        assertEquals(2200, c1.payout.primaryCents)
        assertEquals(6200, c1.distance.totalMeters)
        assertEquals(4.9, c1.passengerRating!!, 0.001)
        assertEquals("Rua das Flores, 100", c1.pickupSummary)
        assertEquals("Av. Paulista, 1500", c1.dropoffSummary)
        assertNull(c1.hourlyRateReais)

        // Card 2: R$ 15,50 · 3,4 km · 4,7 · Augusta -> Pinheiros
        val c2 = result.offers[1]
        assertEquals(1550, c2.payout.primaryCents)
        assertEquals(3400, c2.distance.totalMeters)
        assertEquals(4.7, c2.passengerRating!!, 0.001)
        assertEquals("Rua Augusta, 40", c2.pickupSummary)
        assertEquals("Bairro Pinheiros", c2.dropoffSummary)

        // Card 3: R$ 31,00 · 10,0 km · 4,85 · Brasil -> Congonhas
        val c3 = result.offers[2]
        assertEquals(3100, c3.payout.primaryCents)
        assertEquals(10000, c3.distance.totalMeters)
        assertEquals(4.85, c3.passengerRating!!, 0.001)
        assertEquals("Av. Brasil, 200", c3.pickupSummary)
        assertEquals("Aeroporto Congonhas", c3.dropoffSummary)
    }

    @Test
    fun handlesSwappedAndTightlySpacedSimilarPriceCardsWithoutMixingFields() {
        // Cartoes com espacamento vertical identico (15 px entre todas as linhas) e precos trocados/parecidos!
        val result = extractor.extract(
            obs(
                listOf(
                    // Card A (mais barato no topo, igual espacamento)
                    OcrLine("R$ 18,00", OcrRect(60, 260, 300, 305)),
                    OcrLine("3,0 km", OcrRect(60, 320, 260, 365)),
                    OcrLine("Rua Alfa, 10", OcrRect(60, 380, 620, 425)),
                    OcrLine("Av. Beta, 20", OcrRect(60, 440, 620, 485)),
                    // Card B (preco quase identico, apenas 15 px abaixo!)
                    OcrLine("R$ 18,50", OcrRect(60, 500, 300, 545)),
                    OcrLine("7,0 km", OcrRect(60, 560, 260, 605)),
                    OcrLine("Rua Gama, 30", OcrRect(60, 620, 620, 665)),
                    OcrLine("Av. Delta, 40", OcrRect(60, 680, 620, 725))
                )
            ),
            inDriveProfile
        )

        assertEquals(2, result.offers.size)
        val a = result.offers[0]
        val b = result.offers[1]

        assertEquals(1800, a.payout.primaryCents)
        assertEquals(3000, a.distance.totalMeters)
        assertEquals("Rua Alfa, 10", a.pickupSummary)
        assertEquals("Av. Beta, 20", a.dropoffSummary)

        assertEquals(1850, b.payout.primaryCents)
        assertEquals(7000, b.distance.totalMeters)
        assertEquals("Rua Gama, 30", b.pickupSummary)
        assertEquals("Av. Delta, 40", b.dropoffSummary)
    }

    @Test
    fun distinguishesPassengerProposedPriceFromCounterOfferButtonsInExpandedNegotiableCard() {
        val result = extractor.extract(
            obs(
                listOf(
                    OcrLine("R$ 20,00", OcrRect(60, 360, 380, 440)),
                    OcrLine("★ 4,92", OcrRect(800, 370, 1000, 420)),
                    OcrLine("1,5 km", OcrRect(60, 470, 250, 515)),
                    OcrLine("6,5 km", OcrRect(290, 470, 480, 515)),
                    OcrLine("18 min", OcrRect(520, 470, 700, 515)),
                    OcrLine("Rua Vergueiro, 1000", OcrRect(60, 540, 820, 590)),
                    OcrLine("Shopping Ibirapuera", OcrRect(60, 610, 820, 660)),
                    OcrLine("Aceitar por R$ 20,00", OcrRect(100, 1400, 980, 1500)),
                    OcrLine("Oferecer sua tarifa", OcrRect(260, 1540, 820, 1590)),
                    OcrLine("R$ 22", OcrRect(80, 1620, 340, 1700)),
                    OcrLine("R$ 24", OcrRect(400, 1620, 660, 1700)),
                    OcrLine("R$ 26", OcrRect(720, 1620, 980, 1700)),
                    OcrLine("+R$ 2", OcrRect(120, 1730, 440, 1800)),
                    OcrLine("+R$ 4", OcrRect(560, 1730, 880, 1800))
                )
            ),
            inDriveProfile
        )

        assertEquals("Cartao negociavel expandido deve gerar exatamente 1 oferta", 1, result.offers.size)
        val offer = result.offers[0]
        assertEquals(OfferSurface.NEGOTIABLE_CARD, offer.surface)
        assertEquals(2000, offer.payout.primaryCents)
        assertEquals(8000, offer.distance.totalMeters)
        assertEquals(2.5, offer.pricePerKmReais!!, 0.001)
        assertEquals(1080, offer.duration.totalSeconds)
        assertEquals(66.666, offer.hourlyRateReais!!, 0.05)

        val neg = offer.negotiation!!
        assertEquals(2000, neg.passengerOfferCents)
        assertEquals(listOf(2200, 2400, 2600), neg.quickOfferOptionsCents)
        assertEquals(listOf(200, 400), neg.incrementOptionsCents)
        assertTrue(neg.isEditable)
    }

    @Test
    fun handlesScrolledPartialCardSafelyWithoutLeakingToNeighbors() {
        val result = extractor.extract(
            obs(
                listOf(
                    // Fragmento superior rolado (sem preco visivel!) — NAO pode vazar para o card completo abaixo
                    OcrLine("Av. Fantasma, 999", OcrRect(60, 160, 680, 205)),
                    OcrLine("Aceitar", OcrRect(120, 220, 960, 280)),
                    // Card completo no centro
                    OcrLine("R$ 25,00", OcrRect(60, 440, 340, 500)),
                    OcrLine("5,0 km", OcrRect(60, 520, 260, 565)),
                    OcrLine("Rua Real, 50", OcrRect(60, 580, 660, 625)),
                    OcrLine("Av. Destino, 500", OcrRect(60, 640, 660, 685)),
                    // Card inferior parcialmente rolado (preco + distancia + 1 endereco, destino cortado)
                    OcrLine("R$ 17,00", OcrRect(60, 1020, 340, 1080)),
                    OcrLine("4,0 km", OcrRect(60, 1100, 260, 1145)),
                    OcrLine("Rua Parcial, 77", OcrRect(60, 1160, 660, 1205))
                )
            ),
            inDriveProfile
        )

        assertEquals(2, result.offers.size)
        val complete = result.offers[0]
        assertEquals(2500, complete.payout.primaryCents)
        assertEquals("Rua Real, 50", complete.pickupSummary)
        assertEquals("Av. Destino, 500", complete.dropoffSummary)
        assertEquals(ParseCompleteness.COMPLETE, complete.completeness)

        val partial = result.offers[1]
        assertEquals(1700, partial.payout.primaryCents)
        assertEquals(4000, partial.distance.totalMeters)
        assertEquals("Rua Parcial, 77", partial.pickupSummary)
        assertNull(partial.dropoffSummary)
        assertEquals(ParseCompleteness.PARTIAL_USABLE, partial.completeness)
    }

    @Test
    fun rejectsInDriveNegativeScreensWithZeroFalsePositives() {
        val negatives = listOf(
            listOf(OcrLine("Meus ganhos", OcrRect(60, 120, 460, 180)), OcrLine("R$ 320,00", OcrRect(60, 260, 400, 340))),
            listOf(OcrLine("Nenhuma solicitação", OcrRect(120, 900, 880, 960)), OcrLine("Procurando corridas", OcrRect(120, 980, 880, 1040))),
            listOf(OcrLine("A caminho do passageiro", OcrRect(60, 1600, 820, 1660)), OcrLine("R$ 19,00", OcrRect(60, 1700, 320, 1760))),
            listOf(OcrLine("Corrida cancelada", OcrRect(120, 1000, 780, 1070)))
        )

        for (screen in negatives) {
            val res = extractor.extract(obs(screen), inDriveProfile)
            assertTrue(res.offers.isEmpty())
            assertTrue(res.isConfirmedNegativeScreen)
            assertEquals(ParseCompleteness.NON_OFFER, res.completeness)
        }

        val loading = extractor.extract(
            obs(listOf(OcrLine("Atualizando solicitações...", OcrRect(120, 900, 880, 960)))),
            inDriveProfile
        )
        assertTrue(loading.offers.isEmpty())
        assertFalse(loading.isConfirmedNegativeScreen)
        assertEquals(ParseCompleteness.LOADING, loading.completeness)
    }
}
