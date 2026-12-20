package com.ligeirinho.filtrocorridas.vehicle

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.*
import kotlin.math.abs

private val UNICODE_SPACE_REGEX = Regex("""[\u00A0\u2007\u202F]""")

private val CAR_HEADER_REGEX = Regex(
    """(?i)^(?:Uber\s?(?:X|Comfort|Black|Flash|Bag|Pet|XL|Prioridade|X\s+Prioridade|Priority)|Comfort|Black|Flash|99\s?(?:Pop|Plus|Comfort|Negocia|Electric|Expresso))$"""
)
private val ACCEPT_CTA_REGEX = Regex("""(?i)^(?:Aceitar|Selecionar|Aceitar\s+por\s+R\$\s*\d{1,3}[.,]\d{2})$""")
private val FARE_AMOUNT_REGEX = Regex("""^R\$\s*(\d{1,3}(?:\.\d{3})*[.,]\d{2})$""")
private val UNIT_RATE_LINE_REGEX = Regex("""(?i)^(?:Est\.\s+de\s+)?R\$\s*(\d{1,2}[.,]\d{2})\s*(?:/|por\s+)km$""")
private val NEGOCIA_99_HEADER_REGEX = Regex("""(?i)\b99\s*negocia\b""")
private val NEGOCIA_CUE_REGEX = Regex("""(?i)\b(?:oferecer|ofereca|sua\s+oferta|aceitar\s+por|contraproposta)\b""")
private val MONEY_SHORT_REGEX = Regex("""R\$\s*\d{1,3}(?:[.,]\d{2})?""")

private fun normalizeLinesForCarro(lines: List<Pair<String, Rect?>>): Pair<List<Pair<String, Rect?>>, Boolean> {
    var changed = false
    val normalized = lines.map { (text, box) ->
        val cleaned = UNICODE_SPACE_REGEX.replace(text, " ")
        if (cleaned != text) changed = true
        cleaned to box
    }
    return normalized to changed
}

/**
 * Recuperação conservadora de preço para cartões altos de Carro cujo topo caiu acima do recorte
 * vertical do parser estável. Só atua quando TODAS as 5 evidências independentes concordam;
 * qualquer ausência ou ambiguidade resulta em abstenção (retorna o `ride` intacto).
 * Não modifica coordenadas de toque (`acceptTapPoint`, `rejectTapPoint`, etc.).
 */
private fun recoverTallCardPrice(
    lines: List<Pair<String, Rect?>>,
    ride: ParsedRideOffer?
): ParsedRideOffer? {
    if (ride?.isRideOffer != true || ride.ridePrice != null) return ride
    val km = ride.totalDistanceKm?.takeIf { it > 0.0 } ?: return ride

    val (category, title) = lines.singleOrNull { CAR_HEADER_REGEX.matches(it.first.trim()) } ?: return ride
    if (title == null) return ride
    val isNineNineHeader = category.trim().startsWith("99")
    if (isNineNineHeader != (ride.appSource == "99")) return ride

    if (lines.count { ACCEPT_CTA_REGEX.matches(it.first.trim()) } != 1) return ride

    val (rateText, rateBox) = lines.singleOrNull { UNIT_RATE_LINE_REGEX.matches(it.first.trim()) } ?: return ride
    if (rateBox == null) return ride
    val lineHeight = (title.bottom - title.top).coerceAtLeast(1)
    if (rateBox.top - title.top !in 1..(lineHeight * 8)) return ride

    val (priceText, priceBox) = lines.singleOrNull { (text, box) ->
        box != null &&
            box.top >= title.bottom &&
            box.bottom <= rateBox.top &&
            text.contains("R$") &&
            !UNIT_RATE_LINE_REGEX.matches(text.trim())
    } ?: return ride
    if (priceBox == null || priceBox.left >= title.right || priceBox.right <= title.left) return ride

    val rawFare = FARE_AMOUNT_REGEX.matchEntire(priceText.trim())?.groupValues?.get(1) ?: return ride
    val price = rawFare.let { s ->
        if (',' in s) s.replace(".", "").replace(',', '.') else s
    }.toDoubleOrNull()?.takeIf { it > 0.0 } ?: return ride

    val perKm = UNIT_RATE_LINE_REGEX.matchEntire(rateText.trim())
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

/**
 * Layouts independentes de Carro (UberX, Comfort, Black, Flash, Bag, Pet, XL, Prioridade,
 * 99Pop, 99Plus, 99Comfort, 99 Negocia).
 * Aplicam normalização Unicode de espaços (`\u00a0`) e recuperação conservadora de preço
 * exclusivamente no módulo Carro, mantendo o módulo Moto 100% congelado.
 */
internal class CarroUberLayout : DriverLayout {
    override fun interpret(frame: DriverFrame, original: ParsedRideOffer?): ParsedRideOffer? {
        val (normalized, changed) = normalizeLinesForCarro(frame.lines)
        val base = if (changed) frame.copy(lines = normalized).readOriginal() else original
        return recoverTallCardPrice(normalized, base)
    }
}

internal class CarroNineNineLayout : DriverLayout {
    override fun interpret(frame: DriverFrame, original: ParsedRideOffer?): ParsedRideOffer? {
        val (normalized, changed) = normalizeLinesForCarro(frame.lines)
        val base = if (changed) frame.copy(lines = normalized).readOriginal() else original
        val withPrice = recoverTallCardPrice(normalized, base)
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
                        !UNIT_RATE_LINE_REGEX.matches(text.trim())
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
