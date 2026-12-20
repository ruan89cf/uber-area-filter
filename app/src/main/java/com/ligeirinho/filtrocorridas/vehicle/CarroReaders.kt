package com.ligeirinho.filtrocorridas.vehicle

import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.*

private val CAR_HEADER_REGEX = Regex(
    """(?i)^(?:Uber\s?(?:X|Comfort|Black|Flash|Bag|Pet|XL|Prioridade|X\s+Prioridade|Priority)|Comfort|Black|Flash|99\s?(?:Pop|Plus|Comfort|Negocia|Electric|Expresso))$"""
)
private val NEGOCIA_99_HEADER_REGEX = Regex("""(?i)\b99\s*negocia\b""")
private val NEGOCIA_CUE_REGEX = Regex("""(?i)\b(?:oferecer|ofereca|sua\s+oferta|aceitar\s+por|contraproposta)\b""")
private val MONEY_SHORT_REGEX = Regex("""R\$\s*\d{1,3}(?:[.,]\d{2})?""")

/**
 * Layouts independentes de Carro (UberX, Comfort, Black, Flash, Bag, Pet, XL, Prioridade,
 * 99Pop, 99Plus, 99Comfort, 99 Negocia).
 * Reutilizam normalização Unicode de espaços (`\u00a0`) e recuperação conservadora de preço
 * compartilhados em `VehicleReaders.kt`, mantendo os 24 arquivos congelados intactos.
 */
internal class CarroUberLayout : DriverLayout {
    override fun interpret(frame: DriverFrame, original: ParsedRideOffer?): ParsedRideOffer? {
        val (normalized, changed) = normalizeUnicodeSpaces(frame.lines)
        val base = if (changed) frame.copy(lines = normalized).readOriginal() else original
        return recoverTallCardPrice(normalized, base, frame.width, frame.height, CAR_HEADER_REGEX)
    }
}

internal class CarroNineNineLayout : DriverLayout {
    override fun interpret(frame: DriverFrame, original: ParsedRideOffer?): ParsedRideOffer? {
        val (normalized, changed) = normalizeUnicodeSpaces(frame.lines)
        val base = if (changed) frame.copy(lines = normalized).readOriginal() else original
        val withPrice = recoverTallCardPrice(normalized, base, frame.width, frame.height, CAR_HEADER_REGEX)
        if (withPrice?.isRideOffer == true && !withPrice.isNegotiable) {
            val foldedAll = normalized.map { PlatformTextParsing.fold(it.first) }
            val has99Negocia = foldedAll.any { NEGOCIA_99_HEADER_REGEX.containsMatchIn(it) }
            if (has99Negocia) {
                val hasCue = foldedAll.any { NEGOCIA_CUE_REGEX.containsMatchIn(it) }
                val bottomMoneyOptions = normalized.count { (text, box) ->
                    box != null &&
                        frame.height > 0 &&
                        box.top >= frame.height * 0.75 &&
                        MONEY_SHORT_REGEX.containsMatchIn(text) &&
                        !SHARED_UNIT_RATE_LINE_REGEX.matches(text.trim())
                }
                if (hasCue || bottomMoneyOptions >= 2) {
                    return withPrice.copy(isNegotiable = true)
                }
            }
        }
        return withPrice
    }
}

internal fun carroReaders() = VehicleReaders(
    vehicle = VehicleProfile.CARRO,
    uber = CarroUberLayout(),
    nineNine = CarroNineNineLayout(),
    extractors = mapOf(
        PlatformId.IFOOD to DeliverySingleCardExtractor(),
        PlatformId.KEETA to DeliverySingleCardExtractor(),
        PlatformId.INDRIVE to InDriveExtractor(),
        PlatformId.URBANO_NORTE to WhiteLabelRideExtractor(),
        PlatformId.LADY_DRIVER to WhiteLabelRideExtractor(),
        PlatformId.MACHINE_WL to WhiteLabelRideExtractor(),
        PlatformId.FABRICA704_WL to WhiteLabelRideExtractor(),
        PlatformId.UBER_DELIVERY to DeliverySingleCardExtractor(),
        PlatformId.NINE_NINE_FOOD to DeliverySingleCardExtractor(),
        PlatformId.NINE_NINE_OPTIONS to InDriveExtractor()
    )
)
