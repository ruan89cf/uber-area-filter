package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.driver.CaptureMode
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.platforms.DriverFallbackModality
import com.ligeirinho.filtrocorridas.platforms.DriverModalityFallback
import com.ligeirinho.filtrocorridas.platforms.FieldState
import com.ligeirinho.filtrocorridas.platforms.OcrLine
import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.service.DriverAdaptiveOcr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverAdaptiveOcrAndFallbackTest {

    @Test
    fun originalDriverOcrIsTheDefault() {
        assertFalse(FilterConfig().adaptiveDriverOcrEnabled)
    }

    @Test
    fun computeSafeCropRestrictsToUberOnlyInSingleUberMode() {
        val uberBounds = OcrRect(0, 1200, 1080, 2320)

        // SINGLE_UBER com limites validos -> recorta para a janela da Uber
        val singleCrop = DriverAdaptiveOcr.computeSafeCrop(1080, 2400, CaptureMode.SINGLE_UBER, uberBounds)
        assertEquals(uberBounds, singleCrop)

        // DUAL -> SEMPRE tela cheia para nunca cegar a 99 atras do pop-up da Uber
        val dualCrop = DriverAdaptiveOcr.computeSafeCrop(1080, 2400, CaptureMode.DUAL, uberBounds)
        assertEquals(OcrRect(0, 0, 1080, 2400), dualCrop)

        // SINGLE_99 -> tela cheia
        val n99Crop = DriverAdaptiveOcr.computeSafeCrop(1080, 2400, CaptureMode.SINGLE_99, uberBounds)
        assertEquals(OcrRect(0, 0, 1080, 2400), n99Crop)

        // Limite minusculo/invalido -> cai de volta para tela cheia
        val tinyCrop = DriverAdaptiveOcr.computeSafeCrop(1080, 2400, CaptureMode.SINGLE_UBER, OcrRect(0, 0, 1080, 80))
        assertEquals(OcrRect(0, 0, 1080, 2400), tinyCrop)
    }

    @Test
    fun projectBoxToFullScreenAccuratelyInvertsCropAndScale() {
        val crop = OcrRect(0, 1000, 1080, 2200)

        // Escala 1.5x: box (150, 300, 450, 390) -> crop (100, 200, 300, 260) -> tela (100, 1200, 300, 1260)
        val p15 = DriverAdaptiveOcr.projectBoxToFullScreen(OcrRect(150, 300, 450, 390), crop, 1.5f, 1080, 2400)
        assertEquals(OcrRect(100, 1200, 300, 1260), p15)

        // Escala 0.9x (retry)
        val p09 = DriverAdaptiveOcr.projectBoxToFullScreen(OcrRect(90, 180, 270, 234), crop, 0.9f, 1080, 2400)
        assertEquals(OcrRect(100, 1200, 300, 1260), p09)

        // Escala 1.0x sem crop
        val p10 = DriverAdaptiveOcr.projectBoxToFullScreen(OcrRect(100, 200, 300, 260), OcrRect(0, 0, 1080, 2400), 1.0f, 1080, 2400)
        assertEquals(OcrRect(100, 200, 300, 260), p10)
    }

    @Test
    fun roundedRetryDimensionsUseIndependentAxesAndStayInCrop() {
        val crop = OcrRect(30, 201, 1031, 1934)
        val input = OcrRect(0, 0, 901, 1560)
        assertEquals(crop, DriverAdaptiveOcr.projectBoxToFullScreen(
            input, crop, 901f / 1001, 1080, 2400, 1560f / 1733))
        assertEquals(crop, DriverAdaptiveOcr.projectBoxToFullScreen(
            OcrRect(-5, -5, 910, 1590), crop, .9f, 1080, 2400))
    }

    @Test
    fun shouldAttemptSecondPassTriggersOnEmptyOrPartialOfferCues() {
        assertTrue(DriverAdaptiveOcr.shouldAttemptSecondPass(emptyList()))
        assertTrue(DriverAdaptiveOcr.shouldAttemptSecondPass(listOf("Exclusivo", "R$ 18,50")))
        assertTrue(DriverAdaptiveOcr.shouldAttemptSecondPass(listOf("Nova entrega", "Coleta 800 m")))
        assertFalse(DriverAdaptiveOcr.shouldAttemptSecondPass(listOf("Você está offline", "Ver ganhos da semana")))
    }

    @Test
    fun fallbackMatchesUberDeliveryWithoutTouchingPassengerUberX() {
        val all = DriverFallbackModality.entries.toSet()
        val deliveryLines = listOf(
            OcrLine("Uber Direct · Entrega", OcrRect(60, 1200, 500, 1250)),
            OcrLine("R$ 16,20", OcrRect(60, 1300, 320, 1390)),
            OcrLine("4,2 km", OcrRect(420, 1320, 620, 1370)),
            OcrLine("Coleta: Restaurante Sabor", OcrRect(60, 1450, 720, 1500)),
            OcrLine("Entrega: Rua das Flores, 45", OcrRect(60, 1530, 720, 1580)),
            OcrLine("Aceitar", OcrRect(120, 1900, 960, 2000))
        )
        val match = DriverModalityFallback.extractIfMatched(
            parentApp = "UBER",
            exactPackage = "com.ubercab.driver",
            ocrLines = deliveryLines,
            screenWidth = 1080,
            screenHeight = 2400,
            enabledModalities = all
        )
        assertNotNull(match)
        assertEquals(DriverFallbackModality.UBER_DELIVERY, match!!.modality)
        assertEquals(1620, match.extraction.offers.first().payout.primaryCents)
        assertEquals(FieldState.NOT_APPLICABLE, match.extraction.offers.first().ratingState)

        // Passageiro comum UberX JAMAIS deve casar como Uber Delivery!
        val uberXLines = listOf(
            OcrLine("UberX", OcrRect(60, 1200, 300, 1250)),
            OcrLine("R$ 16,20", OcrRect(60, 1300, 320, 1390)),
            OcrLine("4,2 km", OcrRect(420, 1320, 620, 1370)),
            OcrLine("Aceitar", OcrRect(120, 1900, 960, 2000))
        )
        assertNull(
            DriverModalityFallback.extractIfMatched(
                parentApp = "UBER",
                exactPackage = "com.ubercab.driver",
                ocrLines = uberXLines,
                screenWidth = 1080,
                screenHeight = 2400,
                enabledModalities = all
            )
        )
    }

    @Test
    fun fallbackMatchesNineNineFoodAndOptionsSeparately() {
        val all = DriverFallbackModality.entries.toSet()

        val foodLines = listOf(
            OcrLine("99Food · Nova entrega", OcrRect(60, 1200, 520, 1250)),
            OcrLine("R$ 12,80", OcrRect(60, 1300, 320, 1390)),
            OcrLine("3,1 km", OcrRect(420, 1320, 620, 1370)),
            OcrLine("Coleta: Pizzaria Central", OcrRect(60, 1450, 720, 1500)),
            OcrLine("Entrega: Av. Brasil, 200", OcrRect(60, 1530, 720, 1580)),
            OcrLine("Aceitar", OcrRect(120, 1900, 960, 2000))
        )
        val foodMatch = DriverModalityFallback.extractIfMatched(
            parentApp = "99",
            exactPackage = "com.app99.driver",
            ocrLines = foodLines,
            screenWidth = 1080,
            screenHeight = 2400,
            enabledModalities = all
        )
        assertNotNull(foodMatch)
        assertEquals(DriverFallbackModality.NINE_NINE_FOOD, foodMatch!!.modality)
        assertEquals(1280, foodMatch.extraction.offers.first().payout.primaryCents)

        val optionsLines = listOf(
            OcrLine("Opções de corridas", OcrRect(60, 120, 560, 180)),
            OcrLine("R$ 18,00", OcrRect(60, 360, 300, 420)),
            OcrLine("4,5 km", OcrRect(380, 370, 560, 415)),
            OcrLine("Rua A, 100 - Centro", OcrRect(60, 440, 720, 490)),
            OcrLine("Av. B, 200 - Norte", OcrRect(60, 510, 720, 560)),
            OcrLine("R$ 26,50", OcrRect(60, 820, 300, 880)),
            OcrLine("7,8 km", OcrRect(380, 830, 560, 875)),
            OcrLine("Rua C, 300 - Sul", OcrRect(60, 900, 720, 950)),
            OcrLine("Av. D, 400 - Leste", OcrRect(60, 970, 720, 1020))
        )
        val optMatch = DriverModalityFallback.extractIfMatched(
            parentApp = "99",
            exactPackage = "com.app99.driver",
            ocrLines = optionsLines,
            screenWidth = 1080,
            screenHeight = 2400,
            enabledModalities = all
        )
        assertNotNull(optMatch)
        assertEquals(DriverFallbackModality.NINE_NINE_OPTIONS, optMatch!!.modality)
        assertEquals(2, optMatch.extraction.offers.size)
        assertEquals(1800, optMatch.extraction.offers[0].payout.primaryCents)
        assertEquals(2650, optMatch.extraction.offers[1].payout.primaryCents)
    }

    @Test
    fun commercialAddressAloneCannotClaimPassengerOffer() {
        for (kind in listOf("UberX", "Uber Moto", "99Pop", "99 Moto", "99 Negocia")) {
            val uber = kind.startsWith("Uber")
            for (poi in listOf("Restaurante Central", "Farmácia", "Mercado")) {
                val lines = listOf(kind, "R$ 18,00", poi, "4,2 km", "Aceitar")
                    .mapIndexed { i, text -> OcrLine(text, OcrRect(60, 1150 + 73*i, 900, 1198 + 73*i)) }
                assertNull(DriverModalityFallback.extractIfMatched(
                    if (uber) "UBER" else "99", if (uber) "com.ubercab.driver" else "com.app99.driver",
                    lines, 1080, 2400, DriverFallbackModality.entries.toSet()))
            }
        }
        assertNull(DriverModalityFallback.detectHeader("99", listOf("99 Negocia", "R$ 18,00", "R$ 26,50")))
        assertEquals(DriverFallbackModality.UBER_DELIVERY, DriverModalityFallback.detectHeader("UBER", listOf(
            "Uber Direct", "R$ 15,00", "4 min (1,2 km) de distância", "Viagem de 12 min (4,0 km)", "Aceitar")))
    }

    @Test
    fun countdownAndWaitingDoNotCreateHourlyRates() {
        fun offer(vararg extra: String) = DriverModalityFallback.extractIfMatched(
            "99", "com.app99.driver",
            (listOf("99Food", "Nova entrega", "R$ 18,00", "Distância total 6 km") + extra)
                .mapIndexed { i, text -> OcrLine(text, OcrRect(60, 1150 + 73*i, 900, 1198 + 73*i)) },
            1080, 2400, DriverFallbackModality.entries.toSet())!!.extraction.offers.single()
        for (timer in listOf("Aceite em 2 min", "Tempo de espera 5 min", "Preparo 10 min", "Até a loja 5 min")) {
            assertNull(offer(timer).hourlyRateReais)
        }
        assertEquals(1500, offer("Tempo estimado até a loja 5 min", "Entrega: 20 min").duration.totalSeconds)
        assertEquals(1800, offer("Tempo total 30 min", "Aceite em 2 min").duration.totalSeconds)
        assertEquals("99_food_beta", DriverModalityFallback.NINE_NINE_FOOD_PROFILE.platformId.telemetryKey)
    }
}
