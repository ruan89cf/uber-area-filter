package com.ligeirinho.filtrocorridas.driver

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.model.FilterConfig

/**
 * Modulo dedicado para 99 Motorista.
 */
class NineNineCaptureModule : DriverCaptureModule {
    override val moduleId: String = "99"

    override fun isEnabled(config: FilterConfig): Boolean = config.nineNineModuleEnabled

    override fun tryParseScreen(
        visionText: Text,
        bitmap: Bitmap?,
        screenWidth: Int,
        screenHeight: Int,
        config: FilterConfig
    ): ParsedRideOffer? {
        val orderedLines = visionText.textBlocks
            .flatMap { it.lines }
            .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
            .map { it.text to it.boundingBox }
        return parseOrderedLines(orderedLines, bitmap, screenWidth, screenHeight, config, strictSingleApp = false)
    }

    internal fun parseOrderedLines(
        orderedLines: List<Pair<String, Rect?>>,
        bitmap: Bitmap?,
        screenWidth: Int,
        screenHeight: Int,
        config: FilterConfig,
        strictSingleApp: Boolean = false,
        includeLifecycleStates: Boolean = false
    ): ParsedRideOffer? {
        val parsed = RideOfferParser.parseFromOrderedLines(
            sortedLines = orderedLines,
            bitmap = bitmap,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            rejectHints = config.rejectButtonHints,
            strictSingleApp = strictSingleApp
        )
        // Tela "Sua oferta" (lapis da Negocia) tambem volta: o app so mexe nela quando foi ele que abriu
        val hasOfferOrPrompt = parsed.isRideOffer || parsed.isContinuePrompt || parsed.isRatingScreen ||
            parsed.isCounterOfferEditor
        val hasLifecycleState = includeLifecycleStates &&
            (parsed.isInActiveRide || parsed.isCancelledScreen || parsed.isIdleHomeScreen)
        return if (hasOfferOrPrompt || hasLifecycleState) {
            parsed.copy(appSource = "99")
        } else {
            null
        }
    }
}
