package com.ligeirinho.filtrocorridas.vehicle

import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.*
import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import kotlin.math.abs

private val UNICODE_SPACE_REGEX = Regex("""[\u00A0\u2007\u202F]""")
private val SHARED_ACCEPT_CTA_REGEX = Regex("""(?i)^(?:Aceitar|Selecionar|Aceitar\s+por\s+R\$\s*\d{1,3}[.,]\d{2})$""")
private val SHARED_FARE_AMOUNT_REGEX = Regex("""^R\$\s*(\d{1,3}(?:\.\d{3})*[.,]\d{2})$""")
internal val SHARED_UNIT_RATE_LINE_REGEX = Regex("""(?i)^(?:Est\.\s+de\s+)?R\$\s*(\d{1,2}[.,]\d{2})\s*(?:/|por\s+)km$""")

internal fun normalizeUnicodeSpaces(lines: List<Pair<String, Rect?>>): Pair<List<Pair<String, Rect?>>, Boolean> {
    var changed = false
    val normalized = lines.map { (text, box) ->
        val cleaned = UNICODE_SPACE_REGEX.replace(text, " ")
        if (cleaned != text) changed = true
        cleaned to box
    }
    return normalized to changed
}

/**
 * Recuperação conservadora de preço para cartões altos cujo topo caiu acima do recorte
 * vertical do parser estável. Só atua quando TODAS as 5 evidências independentes concordam;
 * qualquer ausência ou ambiguidade resulta em abstenção (retorna o `ride` intacto).
 * Não modifica coordenadas de toque (`acceptTapPoint`, `rejectTapPoint`, etc.).
 */
internal fun recoverTallCardPrice(
    lines: List<Pair<String, Rect?>>,
    ride: ParsedRideOffer?,
    screenWidth: Int,
    screenHeight: Int,
    headerRegex: Regex
): ParsedRideOffer? {
    if (ride?.isRideOffer != true || ride.ridePrice != null) return ride
    val km = ride.totalDistanceKm?.takeIf { it > 0.0 } ?: return ride

    val (category, title) = lines.singleOrNull { headerRegex.matches(it.first.trim()) } ?: return ride
    if (title == null) return ride
    val isNineNineHeader = category.trim().startsWith("99")
    if (isNineNineHeader != (ride.appSource == "99")) return ride

    if (lines.count { SHARED_ACCEPT_CTA_REGEX.matches(it.first.trim()) } != 1) return ride

    val (rateText, rateBox) = lines.singleOrNull { SHARED_UNIT_RATE_LINE_REGEX.matches(it.first.trim()) } ?: return ride
    if (rateBox == null) return ride
    val lineHeight = (title.bottom - title.top).coerceAtLeast(1)
    if (rateBox.top - title.top !in 1..(lineHeight * 8)) return ride

    val (priceText, priceBox) = lines.singleOrNull { (text, box) ->
        box != null &&
            box.top >= title.bottom &&
            box.bottom <= rateBox.top &&
            text.contains("R$") &&
            !SHARED_UNIT_RATE_LINE_REGEX.matches(text.trim())
    } ?: return ride
    if (priceBox == null) return ride
    val isLandscapeOrSplit = screenWidth > screenHeight
    val aligned = if (isLandscapeOrSplit) {
        abs(priceBox.left - title.left) <= maxOf(title.width(), screenWidth / 3)
    } else {
        priceBox.left < title.right && priceBox.right > title.left
    }
    if (!aligned) return ride

    val rawFare = SHARED_FARE_AMOUNT_REGEX.matchEntire(priceText.trim())?.groupValues?.get(1) ?: return ride
    val price = rawFare.let { s ->
        if (',' in s) s.replace(".", "").replace(',', '.') else s
    }.toDoubleOrNull()?.takeIf { it > 0.0 } ?: return ride

    val perKm = SHARED_UNIT_RATE_LINE_REGEX.matchEntire(rateText.trim())
        ?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
        ?.takeIf { it > 0.0 } ?: return ride

    if (abs(price / km - perKm) > 0.08) return ride

    val totalMin = when {
        ride.pickupMinutes != null && ride.dropoffMinutes != null -> ride.pickupMinutes + ride.dropoffMinutes
        else -> null
    }?.takeIf { it > 0.0 }
    val computedHourly = totalMin?.let { price / (it / 60.0) }

    return ride.copy(
        ridePrice = price,
        pricePerKm = price / km,
        hourlyRate = ride.hourlyRate ?: computedHourly
    )
}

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

    open class Original : DriverLayout {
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
