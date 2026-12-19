package com.ligeirinho.filtrocorridas.platforms

/**
 * Modalidades secundarias que compartilham o mesmo pacote Android de Uber ou 99.
 * Rodam APENAS em modo fallback somente leitura quando AppCaptureRouter retorna null,
 * garantindo zero colisao com Uber Moto e 99 Moto.
 */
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

    private val UBER_DELIVERY_MARKERS = listOf(
        "uber eats", "uber direct", "uber delivery", "entregas", "entrega",
        "coleta", "retirada", "restaurante", "pedido", "mercado", "farmacia"
    )
    private val UBER_PASSENGER_ONLY_EXCLUSIONS = listOf(
        "uberx", "uber moto", "comfort", "uber black", "moto flash"
    )
    private val NINE_NINE_FOOD_MARKERS = listOf(
        "99food", "99 food", "restaurante", "coleta", "retirada",
        "entrega de comida", "pedido", "lanche", "mercado"
    )
    private val NINE_NINE_OPTIONS_MARKERS = listOf(
        "opcoes de corrida", "opcoes de corridas", "radar de corridas",
        "radar", "corridas disponiveis", "escolher corrida"
    )

    val UBER_DELIVERY_PROFILE = PlatformProfile(
        profileId = "uber_delivery_fallback_v1",
        platformId = PlatformId.IFOOD, // placeholder de dominio FOOD_DELIVERY; telemetria usa modality.telemetryKey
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
        platformId = PlatformId.KEETA, // placeholder de dominio FOOD_DELIVERY; telemetria usa modality.telemetryKey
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
        platformId = PlatformId.INDRIVE, // placeholder de dominio MULTI_CARD; telemetria usa modality.telemetryKey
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
        monotonicMs: Long = 0L
    ): FallbackExtractionMatch? {
        if (ocrLines.isEmpty() || enabledModalities.isEmpty()) return null
        val app = parentApp.trim().uppercase()
        val foldedJoined = PlatformTextParsing.fold(ocrLines.joinToString("\n") { it.text })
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

        if (app == "UBER" && DriverFallbackModality.UBER_DELIVERY in enabledModalities) {
            val hasDeliveryCue = UBER_DELIVERY_MARKERS.any { it in foldedJoined }
            val hasPassengerOnly = UBER_PASSENGER_ONLY_EXCLUSIONS.any { it in foldedJoined } &&
                !foldedJoined.contains("uber eats") && !foldedJoined.contains("uber direct") && !foldedJoined.contains("restaurante")
            if (hasDeliveryCue && !hasPassengerOnly) {
                val res = deliveryExtractor.extract(baseObs, UBER_DELIVERY_PROFILE)
                if (res.offers.isNotEmpty()) {
                    return FallbackExtractionMatch(DriverFallbackModality.UBER_DELIVERY, UBER_DELIVERY_PROFILE, baseObs, res)
                }
            }
        }

        if (app == "99" && DriverFallbackModality.NINE_NINE_FOOD in enabledModalities) {
            val hasFoodCue = NINE_NINE_FOOD_MARKERS.any { it in foldedJoined }
            if (hasFoodCue) {
                val res = deliveryExtractor.extract(baseObs, NINE_NINE_FOOD_PROFILE)
                if (res.offers.isNotEmpty()) {
                    return FallbackExtractionMatch(DriverFallbackModality.NINE_NINE_FOOD, NINE_NINE_FOOD_PROFILE, baseObs, res)
                }
            }
        }

        if (app == "99" && DriverFallbackModality.NINE_NINE_OPTIONS in enabledModalities) {
            val hasOptionsCue = NINE_NINE_OPTIONS_MARKERS.any { it in foldedJoined }
            val res = multiCardExtractor.extract(baseObs, NINE_NINE_OPTIONS_PROFILE)
            if (res.offers.size >= 2 || (hasOptionsCue && res.offers.isNotEmpty())) {
                return FallbackExtractionMatch(DriverFallbackModality.NINE_NINE_OPTIONS, NINE_NINE_OPTIONS_PROFILE, baseObs, res)
            }
        }

        return null
    }
}
