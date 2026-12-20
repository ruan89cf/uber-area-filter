package com.ligeirinho.filtrocorridas.vehicle

import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.*

private val MOTO_HEADER_REGEX = Regex(
    """(?i)^(?:Uber\s?(?:Moto(?:\s+Flash)?|Flash(?:\s+Moto)?|Envios?)|Moto(?:\s+Flash)?|Flash(?:\s+Moto)?|99\s?(?:Moto|Entrega(?:\s+Moto)?|Negocia))$"""
)

/**
 * Wrapper conservador para Moto (Uber Moto / 99 Moto):
 * 1. Normaliza espaços não quebráveis Unicode (`\u00A0`, `\u2007`, `\u202F` -> `' '`) antes de
 *    delegar aos módulos congelados `UberCaptureModule` / `NineNineCaptureModule`.
 * 2. Aplica fallback conservador [recoverTallCardPrice] (com as 5 checagens corroboradoras +
 *    tolerância horizontal em paisagem/tela dividida) SOMENTE quando `isRideOffer && ridePrice == null`.
 *    Se o leitor congelado da Moto já devolveu um preço, retorna `base` intacto.
 * Estende [DriverLayout.Original] para preservar compatibilidade com os contratos de Moto.
 */
internal class MotoEnhancedLayout : DriverLayout.Original() {
    override fun interpret(frame: DriverFrame, original: ParsedRideOffer?): ParsedRideOffer? {
        val (normalized, changed) = normalizeUnicodeSpaces(frame.lines)
        val base = if (changed) frame.copy(lines = normalized).readOriginal() else original
        if (base?.isRideOffer != true || base.ridePrice != null) return base
        return recoverTallCardPrice(normalized, base, frame.width, frame.height, MOTO_HEADER_REGEX)
    }
}

internal fun motoReaders() = VehicleReaders(
    vehicle = VehicleProfile.MOTO,
    uber = MotoEnhancedLayout(),
    nineNine = MotoEnhancedLayout(),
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
