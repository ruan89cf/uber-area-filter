package com.ligeirinho.filtrocorridas.platforms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodDeliveryTest {

    private val extractor = DeliverySingleCardExtractor()
    private val ifoodProfile = PlatformProfileRegistry.IFOOD_PROFILE

    private fun obs(lines: List<OcrLine>): PlatformScreenObservation = PlatformScreenObservation(
        sessionGen = 1L,
        frameId = 1L,
        monotonicMs = 10_000L,
        exactPackage = PlatformProfileRegistry.PKG_IFOOD_DRIVER,
        windowId = 10,
        windowLayer = 5,
        rotation = 0,
        screenWidth = 1080,
        screenHeight = 2400,
        windowBounds = OcrRect(0, 0, 1080, 2400),
        cropBounds = OcrRect(0, 0, 1080, 2400),
        ocrLines = lines
    )

    @Test
    fun parsesStandardIfoodOfferWithMissingEtaWithoutFabricatingHourlyRate() {
        val result = extractor.extract(
            obs(
                listOf(
                    OcrLine("Saldo R$ 142,80", OcrRect(700, 80, 1040, 130)),
                    OcrLine("Nova entrega", OcrRect(60, 1280, 420, 1330)),
                    OcrLine("R$ 12,80", OcrRect(60, 1360, 360, 1450)),
                    OcrLine("Total 3,2 km", OcrRect(420, 1380, 680, 1430)),
                    OcrLine("Coleta: Burger King - Centro", OcrRect(60, 1500, 820, 1550)),
                    OcrLine("Entrega: Rua das Flores, 240", OcrRect(60, 1580, 860, 1630)),
                    OcrLine("Aceitar rota", OcrRect(120, 1900, 960, 2020))
                )
            ),
            ifoodProfile
        )

        assertFalse(result.isConfirmedNegativeScreen)
        assertEquals(ParseCompleteness.COMPLETE, result.completeness)
        assertEquals(1, result.offers.size)

        val offer = result.offers[0]
        assertEquals(1280, offer.payout.displayedTotalCents) // ignorou Saldo R$ 142,80!
        assertEquals(3200, offer.distance.totalMeters)
        assertEquals(DistanceSource.EXPLICIT_TOTAL, offer.distance.source)
        assertEquals(4.0, offer.pricePerKmReais!!, 0.001)

        // Sem ETA -> NUNCA fabricar R$/h!
        assertEquals(DurationSource.NOT_PROVIDED, offer.duration.source)
        assertNull(offer.duration.totalSeconds)
        assertNull(offer.hourlyRateReais)

        // Nota de passageiro e sempre NOT_APPLICABLE em entregas
        assertNull(offer.passengerRating)
        assertEquals(FieldState.NOT_APPLICABLE, offer.ratingState)
        assertFalse(offer.isStackedOrder)
        assertEquals(1, offer.orderCount)

        // Resumo do overlay nao pode exibir "/h" sem duracao real
        val summary = PlatformOverlayCard.formatCardSummary(offer)
        assertTrue(summary.contains("R$ 12,80"))
        assertTrue(summary.contains("3,2 km"))
        assertFalse("Resumo nao deve fabricar R$/h: $summary", summary.contains("/h"))
    }

    @Test
    fun parsesStackedTwoOrderOfferWithoutConvertingToPassengerStops() {
        val result = extractor.extract(
            obs(
                listOf(
                    OcrLine("Rota agrupada · 2 entregas", OcrRect(60, 1220, 640, 1270)),
                    OcrLine("R$ 19,50", OcrRect(60, 1300, 360, 1390)),
                    OcrLine("Total: 5,0 km", OcrRect(420, 1320, 720, 1370)),
                    OcrLine("25 min", OcrRect(750, 1320, 960, 1370)),
                    OcrLine("Coleta 1: Pizzaria Bela Vista", OcrRect(60, 1440, 820, 1490)),
                    OcrLine("Coleta 2: Farmacia Central", OcrRect(60, 1510, 820, 1560)),
                    OcrLine("Entrega 1: Av. Brasil, 500", OcrRect(60, 1600, 820, 1650)),
                    OcrLine("Entrega 2: Bairro Pinheiros", OcrRect(60, 1670, 820, 1720)),
                    OcrLine("Aceitar", OcrRect(120, 1950, 960, 2060))
                )
            ),
            ifoodProfile
        )

        assertEquals(1, result.offers.size)
        val offer = result.offers[0]
        assertTrue(offer.isStackedOrder)
        assertEquals(2, offer.orderCount)
        assertEquals(1950, offer.payout.displayedTotalCents)
        assertEquals(5000, offer.distance.totalMeters)
        assertEquals(1500, offer.duration.totalSeconds)
        assertEquals(46.8, offer.hourlyRateReais!!, 0.01)
        assertEquals(FieldState.NOT_APPLICABLE, offer.ratingState)
        assertTrue(
            "Pedidos agrupados de comida nao viram paradas intermediarias de passageiro",
            offer.stops.none { it.kind == StopKind.INTERMEDIATE_STOP }
        )
        assertEquals(2, offer.stops.count { it.kind == StopKind.PICKUP })
        assertEquals(2, offer.stops.count { it.kind == StopKind.DROPOFF })
    }

    @Test
    fun separatesPlusBonusAndTipWithoutDoubleCountingOrCollapsing() {
        val result = extractor.extract(
            obs(
                listOf(
                    OcrLine("Nova entrega", OcrRect(60, 1260, 420, 1310)),
                    OcrLine("R$ 11,50", OcrRect(60, 1340, 340, 1430)),
                    OcrLine("+ R$ 3,00 bônus", OcrRect(380, 1360, 720, 1410)),
                    OcrLine("+R$ 2,50 gorjeta", OcrRect(60, 1450, 420, 1500)),
                    OcrLine("2,5 km", OcrRect(60, 1530, 240, 1580)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2040))
                )
            ),
            ifoodProfile
        )

        assertEquals(1, result.offers.size)
        val payout = result.offers[0].payout
        assertEquals(1150, payout.displayedTotalCents)
        assertEquals(1150, payout.baseCents)
        assertEquals(300, payout.bonusCents)
        assertEquals(250, payout.tipCents)
        assertNull("Inclusao desconhecida deve permanecer null", payout.addOnsIncluded)
        assertTrue(payout.hasUncertainAddOns)
        assertEquals(1150, payout.primaryCents) // Jamais soma +R$ incerto no total!
        assertEquals(550, payout.separateAddOnsCents)

        // Caso com inclusao explicita: nao duplica no total nem na base
        val includedResult = extractor.extract(
            obs(
                listOf(
                    OcrLine("Nova entrega", OcrRect(60, 1260, 420, 1310)),
                    OcrLine("R$ 15,00 (inclui R$ 3,00 bônus)", OcrRect(60, 1340, 860, 1420)),
                    OcrLine("3,0 km", OcrRect(60, 1500, 240, 1550)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2040))
                )
            ),
            ifoodProfile
        )
        val includedPayout = includedResult.offers[0].payout
        assertEquals(1500, includedPayout.displayedTotalCents)
        assertEquals(1200, includedPayout.baseCents)
        assertEquals(300, includedPayout.bonusCents)
        assertEquals(true, includedPayout.addOnsIncluded)
        assertEquals(0, includedPayout.separateAddOnsCents)
    }

    @Test
    fun neverSumsExplicitTotalWithSubLegsAndMarksPartialOnlyDistanceSafe() {
        // Total explicito + sub-trechos presentes -> usa SOMENTE o total explicito (3,2 km, NUNCA 6,4 km!)
        val withBoth = extractor.extract(
            obs(
                listOf(
                    OcrLine("Nova entrega", OcrRect(60, 1260, 420, 1310)),
                    OcrLine("R$ 16,00", OcrRect(60, 1340, 340, 1430)),
                    OcrLine("Distancia total: 3,2 km", OcrRect(60, 1460, 560, 1510)),
                    OcrLine("Ate a coleta: 800 m", OcrRect(60, 1530, 480, 1580)),
                    OcrLine("Ate o cliente: 2,4 km", OcrRect(60, 1600, 520, 1650)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2040))
                )
            ),
            ifoodProfile
        )
        val offerBoth = withBoth.offers[0]
        assertEquals(3200, offerBoth.distance.totalMeters)
        assertEquals(DistanceSource.EXPLICIT_TOTAL, offerBoth.distance.source)
        assertEquals(800, offerBoth.distance.toPickupMeters)
        assertEquals(2400, offerBoth.distance.deliveryMeters)
        assertEquals(5.0, offerBoth.pricePerKmReais!!, 0.001)

        // Apenas perna parcial ("Ate a coleta: 800 m") -> PARTIAL_ONLY, totalMeters == null, pricePerKmReais == null
        val partialOnly = extractor.extract(
            obs(
                listOf(
                    OcrLine("Nova entrega", OcrRect(60, 1260, 420, 1310)),
                    OcrLine("R$ 14,00", OcrRect(60, 1340, 340, 1430)),
                    OcrLine("Ate a coleta: 800 m", OcrRect(60, 1530, 480, 1580)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2040))
                )
            ),
            ifoodProfile
        )
        val offerPartial = partialOnly.offers[0]
        assertEquals(DistanceSource.PARTIAL_ONLY, offerPartial.distance.source)
        assertNull(offerPartial.distance.totalMeters)
        assertEquals(800, offerPartial.distance.toPickupMeters)
        assertNull(offerPartial.pricePerKmReais)
        assertEquals(ParseCompleteness.PARTIAL_USABLE, offerPartial.completeness)
    }

    @Test
    fun detectsPartialAndHiddenDestinationPrecision() {
        val regionHint = extractor.extract(
            obs(
                listOf(
                    OcrLine("Nova entrega", OcrRect(60, 1260, 420, 1310)),
                    OcrLine("R$ 13,00", OcrRect(60, 1340, 340, 1430)),
                    OcrLine("4,0 km", OcrRect(420, 1360, 620, 1410)),
                    OcrLine("Coleta: Mercado Bom Preço", OcrRect(60, 1500, 740, 1550)),
                    OcrLine("Destino: Região Zona Sul", OcrRect(60, 1580, 680, 1630)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2040))
                )
            ),
            ifoodProfile
        )
        val dropoffRegion = regionHint.offers[0].stops.last { it.kind == StopKind.DROPOFF }
        assertEquals(AddressPrecision.REGION_HINT, dropoffRegion.address!!.precision)

        val hiddenDest = extractor.extract(
            obs(
                listOf(
                    OcrLine("Nova entrega", OcrRect(60, 1260, 420, 1310)),
                    OcrLine("R$ 13,00", OcrRect(60, 1340, 340, 1430)),
                    OcrLine("4,0 km", OcrRect(420, 1360, 620, 1410)),
                    OcrLine("Coleta: Mercado Bom Preço", OcrRect(60, 1500, 740, 1550)),
                    OcrLine("Entrega: Endereço disponível após aceitar", OcrRect(60, 1580, 880, 1630)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2040))
                )
            ),
            ifoodProfile
        )
        val offerHidden = hiddenDest.offers[0]
        assertEquals(AddressPrecision.HIDDEN, offerHidden.stops.last { it.kind == StopKind.DROPOFF }.address!!.precision)
        assertEquals(ParseCompleteness.PARTIAL_USABLE, offerHidden.completeness)
    }

    @Test
    fun rejectsBalanceHistoryIdleActiveAndLoadingNegativeScreensWithZeroFalsePositives() {
        val negativeScreens = listOf(
            "wallet" to listOf(
                OcrLine("Carteira", OcrRect(60, 120, 340, 180)),
                OcrLine("Saldo disponível", OcrRect(60, 260, 460, 310)),
                OcrLine("R$ 245,60", OcrRect(60, 330, 420, 420)),
                OcrLine("Sacar via Pix", OcrRect(120, 600, 960, 700))
            ),
            "history" to listOf(
                OcrLine("Meus ganhos", OcrRect(60, 120, 420, 180)),
                OcrLine("Histórico de entregas", OcrRect(60, 240, 560, 290)),
                OcrLine("R$ 14,20 · 3,5 km", OcrRect(60, 400, 540, 450)),
                OcrLine("R$ 18,90 · 4,8 km", OcrRect(60, 520, 540, 570))
            ),
            "idle_map" to listOf(
                OcrLine("Você está disponível", OcrRect(120, 180, 760, 240)),
                OcrLine("Procurando pedidos", OcrRect(120, 260, 680, 310)),
                OcrLine("Ficar offline", OcrRect(240, 2100, 840, 2200))
            ),
            "active_delivery" to listOf(
                OcrLine("Confirmar entrega", OcrRect(120, 1960, 960, 2080)),
                OcrLine("Código de confirmação", OcrRect(80, 1500, 680, 1560)),
                OcrLine("R$ 14,50", OcrRect(80, 1300, 320, 1360))
            ),
            "cancelled" to listOf(
                OcrLine("Entrega cancelada", OcrRect(120, 1100, 720, 1170)),
                OcrLine("OK", OcrRect(380, 1360, 700, 1460))
            )
        )

        for ((name, screenLines) in negativeScreens) {
            val res = extractor.extract(obs(screenLines), ifoodProfile)
            assertTrue("Tela negativa '$name' deve produzir 0 ofertas", res.offers.isEmpty())
            assertEquals("Tela negativa '$name' deve ser NON_OFFER", ParseCompleteness.NON_OFFER, res.completeness)
            assertTrue("Tela negativa '$name' deve ser confirmada", res.isConfirmedNegativeScreen)
        }

        val loadingRes = extractor.extract(
            obs(
                listOf(
                    OcrLine("Carregando...", OcrRect(320, 1100, 760, 1170)),
                    OcrLine("Aguarde", OcrRect(380, 1200, 700, 1260))
                )
            ),
            ifoodProfile
        )
        assertTrue(loadingRes.offers.isEmpty())
        assertEquals(ParseCompleteness.LOADING, loadingRes.completeness)
        assertNotNull(loadingRes.reason)
    }
}
