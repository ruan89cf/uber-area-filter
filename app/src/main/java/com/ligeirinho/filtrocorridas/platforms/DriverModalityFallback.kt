package com.ligeirinho.filtrocorridas.platforms

/** Modalidades de leitura informativa em pacotes compartilhados. */
enum class DriverFallbackModality(
    val key: String,
    val displayName: String,
    val telemetryKey: String,
    val parentApp: String
) {
    UBER_DELIVERY("uber_delivery", "Uber Delivery", "uber_delivery_beta", "UBER"),
    NINE_NINE_FOOD("99_food", "99 Food", "99_food_beta", "99"),
    NINE_NINE_OPTIONS("99_options", "99 Opções", "99_options_beta", "99")
}

data class FallbackExtractionMatch(
    val modality: DriverFallbackModality,
    val profile: PlatformProfile,
    val observation: PlatformScreenObservation,
    val extraction: PlatformExtractionResult
)

/**
 * Extratores secundarios isolados (zero colisao, zero takeScreenshot extra, somente leitura)
 * para Uber Delivery, 99 Food e 99 Opcoes.
 *
 * Esses perfis NAO sao adicionados em PlatformProfileRegistry.packageBindings para manter
 * a denylist de pacotes Uber/99 100% inviolavel.
 */
object DriverModalityFallback {

    private val deliveryExtractor = DeliverySingleCardExtractor()
    private val multiCardExtractor = InDriveExtractor()

    // Evidência do produto no cabeçalho. Destinos comerciais nunca definem modalidade.
    private val deliveryHeader = Regex("""^uber\s*(?:direct|eats|delivery)(?:$|\s*[·•|:\-]|\s+entrega\b)""")
    private val foodHeader = Regex("""^99\s*food(?:$|\s*[·•|:\-]|\s+nova entrega\b)""")
    private val optionsHeader = Regex("""^(?:99\s+)?(?:opcoes de corridas?|radar de corridas|corridas disponiveis|escolher corrida)\b""")
    private val passengerHeader = Regex("""^(uber\s?(?:x|moto|comfort|black|flash|bag|pet|xl|prioridade|priority)|comfort|moto flash|99\s?(?:pop|plus|comfort|moto|negocia|electric|expresso))\b""")

    fun detectHeader(parentApp: String, texts: List<String>): DriverFallbackModality? {
        for (line in texts) {
            val text = PlatformTextParsing.fold(line)
            when (parentApp) {
                "UBER" -> if (deliveryHeader.containsMatchIn(text)) return DriverFallbackModality.UBER_DELIVERY
                "99" -> {
                    if (foodHeader.containsMatchIn(text)) return DriverFallbackModality.NINE_NINE_FOOD
                    if (optionsHeader.containsMatchIn(text)) return DriverFallbackModality.NINE_NINE_OPTIONS
                }
            }
        }
        return null
    }

    val UBER_DELIVERY_PROFILE = PlatformProfile(
        profileId = "uber_delivery_fallback_v1",
        platformId = PlatformId.UBER_DELIVERY,
        displayName = "Uber Delivery",
        packageBindings = emptyList(),
        layoutFamily = LayoutFamily.DELIVERY_SINGLE_CARD,
        domain = OfferDomain.FOOD_DELIVERY,
        surface = OfferSurface.SINGLE_CARD,
        capabilities = DomainCapabilities(
            hasPassengerRating = false,
            supportsStackedOrders = true,
            requiresDurationForHourlyRate = true,
            allowAutoActions = false
        ),
        enabledByDefault = true,
        readyForPilot = true
    )

    val NINE_NINE_FOOD_PROFILE = PlatformProfile(
        profileId = "99_food_fallback_v1",
        platformId = PlatformId.NINE_NINE_FOOD,
        displayName = "99 Food",
        packageBindings = emptyList(),
        layoutFamily = LayoutFamily.DELIVERY_SINGLE_CARD,
        domain = OfferDomain.FOOD_DELIVERY,
        surface = OfferSurface.SINGLE_CARD,
        capabilities = DomainCapabilities(
            hasPassengerRating = false,
            supportsStackedOrders = true,
            requiresDurationForHourlyRate = true,
            allowAutoActions = false
        ),
        enabledByDefault = true,
        readyForPilot = true
    )

    val NINE_NINE_OPTIONS_PROFILE = PlatformProfile(
        profileId = "99_options_fallback_v1",
        platformId = PlatformId.NINE_NINE_OPTIONS,
        displayName = "99 Opções",
        packageBindings = emptyList(),
        layoutFamily = LayoutFamily.MULTI_CARD_OFFER_LIST,
        domain = OfferDomain.PASSENGER_RIDE,
        surface = OfferSurface.MULTI_OFFER_LIST,
        capabilities = DomainCapabilities(
            hasPassengerRating = true,
            supportsStackedOrders = false,
            requiresDurationForHourlyRate = true,
            allowAutoActions = false
        ),
        enabledByDefault = true,
        readyForPilot = true
    )

    fun extractIfMatched(
        parentApp: String,
        exactPackage: String,
        ocrLines: List<OcrLine>,
        screenWidth: Int,
        screenHeight: Int,
        enabledModalities: Set<DriverFallbackModality>,
        sessionGen: Long = 1L,
        frameId: Long = 1L,
        monotonicMs: Long = 0L,
        profileForVehicle: (PlatformProfile) -> PlatformProfile = { it },
        extractors: Map<PlatformId, PlatformCardExtractor> = emptyMap()
    ): FallbackExtractionMatch? {
        if (ocrLines.isEmpty() || enabledModalities.isEmpty()) return null
        val app = parentApp.trim().uppercase()
        if (PlatformProfileRegistry.driverSource(exactPackage) != app) return null
        val modality = detectHeader(app, ocrLines.map { it.text }) ?: return null
        if (modality !in enabledModalities || ocrLines.any { passengerHeader.containsMatchIn(PlatformTextParsing.fold(it.text)) }) return null
        val fullBounds = OcrRect(0, 0, screenWidth.coerceAtLeast(1), screenHeight.coerceAtLeast(1))

        val baseObs = PlatformScreenObservation(
            sessionGen = sessionGen,
            frameId = frameId,
            monotonicMs = monotonicMs,
            exactPackage = exactPackage,
            windowId = 0,
            windowLayer = 0,
            rotation = 0,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            windowBounds = fullBounds,
            cropBounds = fullBounds,
            ocrLines = ocrLines
        )

        val baseProfile = when (modality) {
            DriverFallbackModality.UBER_DELIVERY -> UBER_DELIVERY_PROFILE
            DriverFallbackModality.NINE_NINE_FOOD -> NINE_NINE_FOOD_PROFILE
            DriverFallbackModality.NINE_NINE_OPTIONS -> NINE_NINE_OPTIONS_PROFILE
        }
        val profile = profileForVehicle(baseProfile)
        val extractor = extractors[profile.platformId] ?: if (modality == DriverFallbackModality.NINE_NINE_OPTIONS) multiCardExtractor else deliveryExtractor
        val result = extractor.extract(baseObs, profile)
        if (result.offers.isEmpty()) return null
        return FallbackExtractionMatch(modality, profile, baseObs, result)
    }
}
