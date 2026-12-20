package com.ligeirinho.filtrocorridas

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.DeliverySingleCardExtractor
import com.ligeirinho.filtrocorridas.platforms.DriverModalityFallback
import com.ligeirinho.filtrocorridas.platforms.DurationSource
import com.ligeirinho.filtrocorridas.platforms.InDriveExtractor
import com.ligeirinho.filtrocorridas.platforms.OcrLine
import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.platforms.OfferSurface
import com.ligeirinho.filtrocorridas.platforms.ParseCompleteness
import com.ligeirinho.filtrocorridas.platforms.PlatformProfileRegistry
import com.ligeirinho.filtrocorridas.platforms.PlatformScreenObservation
import com.ligeirinho.filtrocorridas.platforms.PlatformTextParsing
import com.ligeirinho.filtrocorridas.platforms.WhiteLabelRideExtractor
import com.ligeirinho.filtrocorridas.vehicle.VehicleReaders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkAuditFixesTest {

    private fun obs(pkg: String, lines: List<OcrLine>, w: Int = 1080, h: Int = 2400) = PlatformScreenObservation(
        sessionGen = 1L,
        frameId = 1L,
        monotonicMs = 1_000L,
        exactPackage = pkg,
        windowId = 1,
        windowLayer = 1,
        rotation = 0,
        screenWidth = w,
        screenHeight = h,
        windowBounds = OcrRect(0, 0, w, h),
        cropBounds = OcrRect(0, 0, w, h),
        ocrLines = lines
    )

    private fun carScene(
        label: String,
        start: Int,
        w: Int = 1080,
        h: Int = 2400,
        withButton: Boolean = true,
        priceText: String = "R$ 24,00",
        rateText: String = if (label.startsWith("99")) "R$ 3,00/km" else "Est. de R$ 3,00/km",
        extraNegociaCue: Boolean = false
    ): List<Pair<String, Rect?>> {
        val uber = !label.startsWith("99")
        val lines = mutableListOf<Pair<String, Rect?>>()
        fun line(text: String, y: Int, x: Int = 65, end: Int = 910, size: Int = 20) {
            lines += text to Rect().apply {
                left = w * x / 1000
                right = w * end / 1000
                top = h * y / 1000
                bottom = h * (y + size) / 1000
            }
        }
        line("R$ 127,50", 45, 320, 690)
        line(label, start, 65, 380)
        if (uber) line("Exclusivo", start, 405, 690)
        line(priceText, start + 40, 65, 570, 38)
        line(rateText, start + 92)
        if (!uber) line("0% de Taxa99 semanal", start + 120)
        line(if (uber) "4,94 (211)" else "4,94 • 211 corridas", start + 150)
        line("4 min (1,5 km)", 660)
        line("Rua das Flores, 100 - Centro", 695)
        line("12 min (6,5 km)", 755)
        line("Rua das Palmeiras, 70 - Centro", 790)
        if (withButton) {
            if (extraNegociaCue) {
                line("Aceitar", 850)
                line("R$ 26,00", 924, 90, 380)
                line("R$ 28,00", 924, 410, 690)
            } else {
                line("Aceitar", 895)
            }
        }
        return lines
    }

    @Test
    fun unicodeSpacesAreNormalizedInPlatformTextParsingAndCarroUberLayout() {
        assertEquals("uber comfort", PlatformTextParsing.fold("Uber\u00A0Comfort"))
        assertEquals("radar de viagens encontrado", PlatformTextParsing.fold("Radar\u00A0de\u00A0viagens\u202Fencontrado"))

        val carro = VehicleReaders.create(VehicleProfile.CARRO)
        val cfg = FilterConfig(vehicleProfile = VehicleProfile.CARRO, uberModuleEnabled = true, nineNineModuleEnabled = true)
        val lines = carScene("Uber\u00A0Comfort", start = 140)
        val ride = carro.parseOrderedLines(lines, null, 1080, 2400, cfg, "UBER")

        assertNotNull(ride)
        assertTrue(ride!!.isRideOffer)
        assertEquals(24.0, ride.ridePrice)
        assertEquals(3.0, ride.pricePerKm!!, 0.01)
    }

    @Test
    fun tallCardPriceRecoveryWorksOnlyForCarroAndAbstainsOnConflict() {
        val moto = VehicleReaders.create(VehicleProfile.MOTO)
        val carro = VehicleReaders.create(VehicleProfile.CARRO)
        val motoCfg = FilterConfig(vehicleProfile = VehicleProfile.MOTO, uberModuleEnabled = true, nineNineModuleEnabled = true)
        val carroCfg = FilterConfig(vehicleProfile = VehicleProfile.CARRO, uberModuleEnabled = true, nineNineModuleEnabled = true)

        for (cat in listOf("UberX", "Uber Comfort", "Uber Black", "99Pop", "99Plus")) {
            val src = if (cat.startsWith("99")) "99" else "UBER"
            val tallLines = carScene(cat, start = 140)

            val motoRide = moto.parseOrderedLines(tallLines, null, 1080, 2400, motoCfg, src)
            val carroRide = carro.parseOrderedLines(tallLines, null, 1080, 2400, carroCfg, src)

            // Moto permanece inalterado (comportamento congelado), Carro recupera preço corroborado por R$/km
            assertNull("Moto must stay unchanged for $cat", motoRide?.ridePrice)
            assertEquals("Carro must recover price for $cat", 24.0, carroRide?.ridePrice)
            assertEquals(3.0, carroRide!!.pricePerKm!!, 0.01)
        }

        // Conflito matemático entre preço e R$/km -> abstém!
        val conflictLines = carScene("UberX", start = 140, priceText = "R$ 42,00", rateText = "Est. de R$ 3,00/km")
        val conflictRide = carro.parseOrderedLines(conflictLines, null, 1080, 2400, carroCfg, "UBER")
        assertNull(conflictRide?.ridePrice)
    }

    @Test
    fun carroNineNineLayoutDetects99NegociaWithoutAcceptFor() {
        val carro = VehicleReaders.create(VehicleProfile.CARRO)
        val cfg = FilterConfig(vehicleProfile = VehicleProfile.CARRO, uberModuleEnabled = true, nineNineModuleEnabled = true)
        val lines = carScene("99 Negocia", start = 400, extraNegociaCue = true)
        val ride = carro.parseOrderedLines(lines, null, 1080, 2400, cfg, "99")

        assertNotNull(ride)
        assertTrue(ride!!.isRideOffer)
        assertTrue(ride.isNegotiable)
        assertEquals(24.0, ride.ridePrice)
    }

    @Test
    fun driverModalityFallbackProtectsAllPassengerCarCategories() {
        assertNull(DriverModalityFallback.detectHeader("UBER", listOf("Uber Comfort")))
        val linesUber = listOf(
            OcrLine("Uber Direct", OcrRect(40, 100, 400, 150)),
            OcrLine("Uber Flash", OcrRect(40, 160, 400, 210)),
            OcrLine("R$ 15,00", OcrRect(40, 250, 300, 310)),
            OcrLine("Aceitar", OcrRect(100, 1900, 980, 2000))
        )
        assertNull(
            DriverModalityFallback.extractIfMatched(
                "UBER", "com.ubercab.driver", linesUber, 1080, 2400,
                DriverModalityFallback.UBER_DELIVERY_PROFILE.let { setOf(com.ligeirinho.filtrocorridas.platforms.DriverFallbackModality.UBER_DELIVERY) }
            )
        )
        val lines99 = listOf(
            OcrLine("99Food", OcrRect(40, 100, 400, 150)),
            OcrLine("99Plus", OcrRect(40, 160, 400, 210)),
            OcrLine("R$ 18,00", OcrRect(40, 250, 300, 310)),
            OcrLine("Aceitar", OcrRect(100, 1900, 980, 2000))
        )
        assertNull(
            DriverModalityFallback.extractIfMatched(
                "99", "com.app99.driver", lines99, 1080, 2400,
                setOf(com.ligeirinho.filtrocorridas.platforms.DriverFallbackModality.NINE_NINE_FOOD)
            )
        )
    }

    @Test
    fun p0UrbanoNortePorKmIsExcludedFromFareCandidates() {
        assertTrue(PlatformTextParsing.isUnitRateOnly("R$ 2,10 por km"))
        assertTrue(PlatformTextParsing.extractMoneyMatches("R$ 2,10 por km").isEmpty())
        val mixed = PlatformTextParsing.extractMoneyMatches("R$ 18,50 • R$ 2,10 por km")
        assertEquals(listOf(1850), mixed.map { it.cents })

        val extractor = WhiteLabelRideExtractor()
        val result = extractor.extract(
            obs(
                PlatformProfileRegistry.PKG_URBANO_NORTE,
                listOf(
                    OcrLine("R$ 2,10 por km", OcrRect(60, 1180, 500, 1250)),
                    OcrLine("R$ 18,50", OcrRect(60, 1260, 420, 1340)),
                    OcrLine("8,8 km", OcrRect(60, 1360, 300, 1410)),
                    OcrLine("Rua A, 10 - Centro", OcrRect(60, 1440, 700, 1490)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2030))
                )
            ),
            PlatformProfileRegistry.URBANO_NORTE_PROFILE
        )
        assertEquals(1, result.offers.size)
        assertEquals(1850, result.offers.single().payout.displayedTotalCents)
    }

    @Test
    fun p0IfoodAndKeetaDeliveryMarkersAndCombinedDurationWork() {
        val delivery = DeliverySingleCardExtractor()
        // iFood: ignora Total do período / Ganhos do horário / Rota em andamento, reconhece Promo, 2 Paradas e "3,5 km em 18 min"
        val ifoodRes = delivery.extract(
            obs(
                PlatformProfileRegistry.PKG_IFOOD_DRIVER,
                listOf(
                    OcrLine("Total do período: R$ 84,20", OcrRect(40, 220, 620, 260)),
                    OcrLine("Ganhos do horário: R$ 21,00", OcrRect(40, 270, 620, 310)),
                    OcrLine("Rota em andamento: R$ 11,00", OcrRect(40, 320, 620, 360)),
                    OcrLine("Confira nova rota", OcrRect(60, 1220, 560, 1270)),
                    OcrLine("Valor da rota", OcrRect(60, 1280, 400, 1320)),
                    OcrLine("R$ 14,50", OcrRect(60, 1330, 380, 1420)),
                    OcrLine("Promo R$ 3,00", OcrRect(420, 1350, 740, 1400)),
                    OcrLine("3,5 km em 18 min", OcrRect(60, 1440, 500, 1490)),
                    OcrLine("2 Paradas", OcrRect(60, 1500, 320, 1545)),
                    OcrLine("Coleta: Pet Shop Central", OcrRect(60, 1560, 700, 1610)),
                    OcrLine("Entrega: Rua das Acácias, 22", OcrRect(60, 1620, 700, 1670)),
                    OcrLine("Pegar rota", OcrRect(120, 1920, 960, 2030))
                )
            ),
            PlatformProfileRegistry.IFOOD_PROFILE
        )
        assertEquals(1, ifoodRes.offers.size)
        val ifoodOffer = ifoodRes.offers.single()
        assertEquals(1450, ifoodOffer.payout.displayedTotalCents)
        assertEquals(300, ifoodOffer.payout.bonusCents)
        assertEquals(3500, ifoodOffer.distance.totalMeters)
        assertEquals(18 * 60, ifoodOffer.duration.totalSeconds)
        assertEquals(DurationSource.EXPLICIT_TOTAL, ifoodOffer.duration.source)
        assertTrue(ifoodOffer.isStackedOrder)
        assertEquals(2, ifoodOffer.orderCount)

        // Keeta: ignora "Ganhos de hoje (est.)", aceita "Quero esse" + "entrega combinada"
        val keetaRes = delivery.extract(
            obs(
                PlatformProfileRegistry.PKG_KEETA_COURIER,
                listOf(
                    OcrLine("Ganhos de hoje (est.): R$ 92,00", OcrRect(40, 220, 680, 265)),
                    OcrLine("Valor (est.)", OcrRect(60, 1260, 360, 1300)),
                    OcrLine("R$ 12,80", OcrRect(60, 1310, 380, 1400)),
                    OcrLine("entrega combinada", OcrRect(420, 1330, 820, 1380)),
                    OcrLine("2,4 km total", OcrRect(60, 1420, 380, 1470)),
                    OcrLine("Coleta: Restaurante Bom", OcrRect(60, 1490, 700, 1540)),
                    OcrLine("Entrega: Av. Brasil, 500", OcrRect(60, 1550, 700, 1600)),
                    OcrLine("Quero esse", OcrRect(120, 1920, 960, 2030))
                )
            ),
            PlatformProfileRegistry.KEETA_PROFILE
        )
        assertEquals(1, keetaRes.offers.size)
        assertEquals(1280, keetaRes.offers.single().payout.displayedTotalCents)
        assertTrue(keetaRes.offers.single().isStackedOrder)

        // KeetaBox é tela não-oferta
        val keetaBox = delivery.extract(
            obs(
                PlatformProfileRegistry.PKG_KEETA_COURIER,
                listOf(
                    OcrLine("KeetaBox", OcrRect(60, 400, 300, 460)),
                    OcrLine("R$ 25,00", OcrRect(60, 500, 300, 560)),
                    OcrLine("Pegar", OcrRect(120, 1920, 960, 2030))
                )
            ),
            PlatformProfileRegistry.KEETA_PROFILE
        )
        assertEquals(ParseCompleteness.NON_OFFER, keetaBox.completeness)
        assertTrue(keetaBox.offers.isEmpty())
    }

    @Test
    fun p1Fabrica704CombinedDurationAndMultiBidListWork() {
        val dur1 = PlatformTextParsing.offerDuration(listOf(OcrLine("12km/25min", OcrRect(60, 1400, 400, 1450))))
        val dur2 = PlatformTextParsing.offerDuration(listOf(OcrLine("12 km / 25 min", OcrRect(60, 1400, 400, 1450))))
        assertEquals(25 * 60, dur1.totalSeconds)
        assertEquals(25 * 60, dur2.totalSeconds)

        val wl = WhiteLabelRideExtractor()
        val res = wl.extract(
            obs(
                PlatformProfileRegistry.PKG_FABRICA_704,
                listOf(
                    // Card 1
                    OcrLine("Valor de referência: R$ 18,00", OcrRect(60, 420, 720, 465)),
                    OcrLine("Valor do Lance: R$ 21,00", OcrRect(60, 475, 720, 535)),
                    OcrLine("Estimativa (Cliente): 1,5 km", OcrRect(60, 545, 720, 585)),
                    OcrLine("Estimativa (Viagem): 6,5 km / 18 min", OcrRect(60, 595, 720, 635)),
                    OcrLine("Rua A, 10 - Centro", OcrRect(60, 645, 720, 685)),
                    OcrLine("Aceitar", OcrRect(120, 700, 960, 780)),
                    // Card 2
                    OcrLine("Valor de referência: R$ 25,00", OcrRect(60, 1220, 720, 1265)),
                    OcrLine("Valor do Lance: R$ 29,00", OcrRect(60, 1275, 720, 1335)),
                    OcrLine("Estimativa (Cliente): 2,0 km", OcrRect(60, 1345, 720, 1385)),
                    OcrLine("Estimativa (Viagem): 10,0 km / 24 min", OcrRect(60, 1395, 720, 1435)),
                    OcrLine("Rua B, 20 - Centro", OcrRect(60, 1445, 720, 1485)),
                    OcrLine("Aceitar", OcrRect(120, 1500, 960, 1580))
                )
            ),
            PlatformProfileRegistry.FABRICA704_WL_PROFILE
        )
        assertEquals(2, res.offers.size)
        assertEquals(OfferSurface.MULTI_OFFER_LIST, res.offers[0].surface)
        assertEquals(2100, res.offers[0].payout.displayedTotalCents)
        assertEquals(1500, res.offers[0].distance.toPickupMeters)
        assertEquals(6500, res.offers[0].distance.deliveryMeters)
        assertEquals(2900, res.offers[1].payout.displayedTotalCents)
    }

    @Test
    fun p1InDriveImperativeMarkersAndNegativeScreensWork() {
        val extractor = InDriveExtractor()
        val offerRes = extractor.extract(
            obs(
                PlatformProfileRegistry.PKG_INDRIVE,
                listOf(
                    OcrLine("Ofereça sua tarifa", OcrRect(60, 1200, 620, 1250)),
                    OcrLine("R$ 19,00", OcrRect(60, 1270, 380, 1360)),
                    OcrLine("4,2 km", OcrRect(420, 1290, 640, 1340)),
                    OcrLine("Sugira sua tarifa", OcrRect(60, 1380, 520, 1430)),
                    OcrLine("Rua das Flores, 100 - Centro", OcrRect(60, 1450, 820, 1500)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2030))
                )
            ),
            PlatformProfileRegistry.INDRIVE_PROFILE
        )
        assertEquals(1, offerRes.offers.size)
        assertNotNull(offerRes.offers.single().negotiation)
        assertTrue(offerRes.offers.single().negotiation!!.isEditable)

        // Telas negativas reais PT-BR do inDrive
        val negatives = listOf(
            "Você ofereceu R$ 22,00, por favor, aguarde",
            "Procurando pedidos…",
            "Estou aqui"
        )
        for (neg in negatives) {
            val res = extractor.extract(
                obs(
                    PlatformProfileRegistry.PKG_INDRIVE,
                    listOf(
                        OcrLine(neg, OcrRect(60, 500, 900, 560)),
                        OcrLine("R$ 22,00", OcrRect(60, 600, 360, 680)),
                        OcrLine("Aceitar", OcrRect(120, 1920, 960, 2030))
                    )
                ),
                PlatformProfileRegistry.INDRIVE_PROFILE
            )
            assertFalse("Expected non-offer for '$neg'", res.offers.isNotEmpty())
        }
    }
}
