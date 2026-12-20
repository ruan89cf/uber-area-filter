package com.ligeirinho.filtrocorridas.vehicle

import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.*
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig

/** Coordenadas originais da captura. O mesmo leitor é usado para oferta e reconfirmação. */
internal data class DriverFrame(
    val lines: List<Pair<String, Rect?>>,
    val bitmap: Bitmap?,
    val width: Int,
    val height: Int,
    val config: FilterConfig,
    val preferredSource: String?,
    val uberBounds: Rect?,
    val bannerRange: IntRange?
) {
    fun readOriginal(): ParsedRideOffer? = AppCaptureRouter.parseOrderedLines(
        lines, bitmap, width, height, config, preferredSource, uberBounds, bannerRange
    )
}

/** Cada variante pode especializar linhas, interpretação e alvos sem alterar o roteador estável. */
internal fun interface DriverLayout {
    fun interpret(frame: DriverFrame, original: ParsedRideOffer?): ParsedRideOffer?

    class Original : DriverLayout {
        override fun interpret(frame: DriverFrame, original: ParsedRideOffer?) = original
    }
}

internal class VehicleReaders(
    val vehicle: VehicleProfile,
    val uber: DriverLayout,
    val nineNine: DriverLayout,
    val extractors: Map<PlatformId, PlatformCardExtractor>,
    private val adaptProfile: (PlatformProfile) -> PlatformProfile = { it.copy() }
) {
    init {
        require(extractors.keys == PlatformId.entries.toSet())
    }

    fun profile(base: PlatformProfile): PlatformProfile = adaptProfile(base).also {
        require(it.platformId == base.platformId && it.packageBindings == base.packageBindings)
        require(!it.capabilities.allowAutoActions && it.layoutFamily == extractors.getValue(it.platformId).supportedFamily)
    }

    fun registry(base: PlatformProfileRegistry): PlatformProfileRegistry =
        PlatformProfileRegistry(base.allProfiles().map(::profile))

    fun parseOrderedLines(
        orderedLines: List<Pair<String, Rect?>>, bitmap: Bitmap?, screenWidth: Int, screenHeight: Int,
        config: FilterConfig, preferredAppSource: String? = null,
        uberWindowBounds: Rect? = null, ownBannerRange: IntRange? = null
    ): ParsedRideOffer? {
        if (config.vehicleProfile != vehicle) return null
        val frame = DriverFrame(orderedLines, bitmap, screenWidth, screenHeight, config,
            preferredAppSource, uberWindowBounds, ownBannerRange)
        val original = frame.readOriginal()
        // A oferta da Uber pode estar sobre a 99. A origem detectada prevalece sobre o pacote em foco.
        val source = original?.appSource ?: preferredAppSource
        val layout = when (source) {
            "UBER" -> if (config.uberModuleEnabled) uber else return null
            "99" -> if (config.nineNineModuleEnabled) nineNine else return null
            else -> return original
        }
        return layout.interpret(frame, original)?.takeIf { it.appSource == source }
    }

    fun parseActiveScreen(
        visionText: Text, bitmap: Bitmap?, screenWidth: Int, screenHeight: Int,
        config: FilterConfig, preferredAppSource: String? = null,
        uberWindowBounds: Rect? = null, ownBannerRange: IntRange? = null
    ) = parseOrderedLines(
        visionText.textBlocks.flatMap { it.lines }
            .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
            .map { it.text to it.boundingBox }, bitmap, screenWidth, screenHeight, config,
        preferredAppSource, uberWindowBounds, ownBannerRange
    )

    companion object {
        fun create(profile: VehicleProfile): VehicleReaders = when (profile) {
            VehicleProfile.MOTO -> motoReaders()
            VehicleProfile.CARRO -> carroReaders()
        }
    }
}
