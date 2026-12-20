package com.ligeirinho.filtrocorridas.platforms

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Eixo 1 (Plataforma): identidade explicita da plataforma externa observada.
 * Jamais mistura Uber/99 da camada estavel nem presume plataforma por fallback.
 */
enum class PlatformId(val telemetryKey: String) {
    IFOOD("ifood_beta"),
    INDRIVE("indrive_beta"),
    KEETA("keeta_beta"),
    URBANO_NORTE("urbano_norte_beta"),
    LADY_DRIVER("lady_driver_beta"),
    MACHINE_WL("machine_wl_beta"),
    FABRICA704_WL("fabrica704_wl_beta"),
    UBER_DELIVERY("uber_delivery_beta"),
    NINE_NINE_FOOD("99_food_beta"),
    NINE_NINE_OPTIONS("99_options_beta")
}

/**
 * Snapshot imutavel das metas do motorista usadas pelo card somente leitura de outras plataformas.
 * Desacopla platforms/ de FilterConfig e do motor estavel de Uber/99.
 */
data class PlatformGoalSnapshot(
    val filterByMinPriceEnabled: Boolean = false,
    val minRidePrice: Double = 5.0,
    val filterByPricePerKmEnabled: Boolean = true,
    val minPricePerKm: Double = 1.40,
    val filterByHourlyRateEnabled: Boolean = false,
    val minHourlyRate: Double = 25.0,
    val useNetHourlyRate: Boolean = true,
    val filterByRatingEnabled: Boolean = true,
    val minRating: Double = 4.75,
    val filterByPickupDistEnabled: Boolean = true,
    val maxPickupDistanceKm: Double = 3.0,
    val filterByTotalDistEnabled: Boolean = false,
    val maxTotalDistanceKm: Double = 20.0,
    val fuelCostEnabled: Boolean = true,
    val fuelPricePerUnit: Double = 6.29,
    val kmPerUnit: Double = 47.0,
    val showProfitMarginPct: Boolean = false,
    val showRatePerMin: Boolean = false,
    val cardMetricOrder: String = "km,hour,min,profit",
    val darkThemeEnabled: Boolean = false,
    val colorBlindMode: String = "normal"
)

/**
 * Eixo 2 (Pacote Android): vinculacao ESTRITAMENTE case-sensitive e integral.
 * Proibido usar contains(), lowercase() ou curingas.
 */
data class PackageBinding(
    val exactPackage: String,
    val familyId: String
) {
    init {
        require(exactPackage.isNotBlank()) { "exactPackage nao pode ser vazio" }
        require(familyId.isNotBlank()) { "familyId nao pode ser vazio" }
        require(!exactPackage.any { it.isWhitespace() }) { "exactPackage nao pode conter espacos: '$exactPackage'" }
        require('*' !in exactPackage && '?' !in exactPackage && '%' !in exactPackage) {
            "Curingas proibidos em PackageBinding: '$exactPackage'"
        }
        require('.' in exactPackage) { "exactPackage deve ser um nome de pacote Android valido: '$exactPackage'" }
    }

    /** Comparacao exata e sensivel a maiusculas/minusculas (ex.: sinet.startup.inDriver != sinet.startup.indriver). */
    fun matches(rawPackage: String?): Boolean = rawPackage != null && rawPackage == exactPackage
}

/**
 * Eixo 3 (Familia visual): estrategia de segmentacao e extracao independente do nome do app.
 */
enum class LayoutFamily(val familyId: String) {
    DELIVERY_SINGLE_CARD("delivery_single_card"),
    MULTI_CARD_OFFER_LIST("multi_card_offer_list"),
    NEGOTIABLE_RIDE_CARD("negotiable_ride_card"),
    WHITE_LABEL_RIDE_CARD("white_label_ride_card")
}

/**
 * Eixo 4 (Dominio): define quais campos fazem sentido (ex.: nota de passageiro nao se aplica a comida).
 */
enum class OfferDomain {
    PASSENGER_RIDE,
    PARCEL_DELIVERY,
    FOOD_DELIVERY
}

/**
 * Eixo 5 (Superficie): formato de apresentacao na tela, ortogonal a dominio e veiculo.
 */
enum class OfferSurface {
    SINGLE_CARD,
    NEGOTIABLE_CARD,
    MULTI_OFFER_LIST
}

/**
 * Retangulo puro em Kotlin com coordenadas inteiras [left, top, right, bottom).
 * Imune ao stub de android.graphics.Rect na JVM sob unitTests.isReturnDefaultValues = true.
 */
data class OcrRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isEmpty: Boolean get() = left >= right || top >= bottom
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val area: Long get() = width.toLong() * height.toLong()

    fun intersects(other: OcrRect): Boolean {
        if (isEmpty || other.isEmpty) return false
        return left < other.right && other.left < right && top < other.bottom && other.top < bottom
    }

    fun intersect(other: OcrRect): OcrRect? {
        if (!intersects(other)) return null
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return if (l < r && t < b) OcrRect(l, t, r, b) else null
    }

    fun intersectionArea(other: OcrRect): Long = intersect(other)?.area ?: 0L

    fun overlapRatioOverSelf(other: OcrRect): Double {
        val selfArea = area
        if (selfArea <= 0L) return 0.0
        return intersectionArea(other).toDouble() / selfArea.toDouble()
    }

    fun contains(x: Int, y: Int): Boolean {
        if (isEmpty) return false
        return x in left until right && y in top until bottom
    }

    fun union(other: OcrRect): OcrRect {
        if (isEmpty) return other
        if (other.isEmpty) return this
        return OcrRect(
            left = min(left, other.left),
            top = min(top, other.top),
            right = max(right, other.right),
            bottom = max(bottom, other.bottom)
        )
    }

    fun offset(dx: Int, dy: Int): OcrRect = OcrRect(left + dx, top + dy, right + dx, bottom + dy)

    fun expand(px: Int): OcrRect {
        if (isEmpty) return this
        return OcrRect(left - px, top - px, right + px, bottom + px)
    }

    companion object {
        val EMPTY = OcrRect(0, 0, 0, 0)

        fun boundingBox(rects: Collection<OcrRect>): OcrRect {
            var acc = EMPTY
            for (r in rects) {
                if (!r.isEmpty) acc = acc.union(r)
            }
            return acc
        }
    }
}

/** Linha imutavel de OCR em coordenadas do recorte da janela. */
data class OcrLine(
    val text: String,
    val box: OcrRect,
    val confidence: Float? = null
)

/** Estado explicito de cada campo extraido — jamais transformar ausencia em zero. */
enum class FieldState {
    OBSERVED,
    DERIVED,
    NOT_APPLICABLE,
    NOT_PROVIDED,
    OCR_MISSING,
    CONFLICTING
}

/** Qualidade estrutural da tela/cartao analisado. */
enum class ParseCompleteness {
    COMPLETE,
    PARTIAL_USABLE,
    LOADING,
    NON_OFFER,
    AMBIGUOUS
}

/**
 * Decomposicao monetaria em CENTAVOS inteiros.
 * Jamais soma adicional (+R$) incerto dentro da base ou do total anunciado.
 */
data class PayoutBreakdown(
    val displayedTotalCents: Int? = null,
    val baseCents: Int? = null,
    val bonusCents: Int? = null,
    val tipCents: Int? = null,
    val extraFeesCents: Int? = null,
    val addOnsIncluded: Boolean? = null,
    val currencyCode: String = "BRL",
    val state: FieldState = if (displayedTotalCents != null || baseCents != null) {
        FieldState.OBSERVED
    } else {
        FieldState.NOT_PROVIDED
    }
) {
    /** Valor principal confiavel em centavos (sem somar adicionais de inclusao desconhecida). */
    val primaryCents: Int?
        get() = when (state) {
            FieldState.CONFLICTING -> null
            else -> displayedTotalCents ?: baseCents
        }

    val primaryReais: Double? get() = primaryCents?.takeIf { it > 0 }?.let { it / 100.0 }

    val totalAddOnsCents: Int
        get() = (bonusCents ?: 0) + (tipCents ?: 0) + (extraFeesCents ?: 0)

    /** Adicionais que devem ser exibidos separadamente (quando nao estao garantidamente inclusos). */
    val separateAddOnsCents: Int
        get() = if (addOnsIncluded == true) 0 else totalAddOnsCents

    val hasUncertainAddOns: Boolean
        get() = addOnsIncluded == null && totalAddOnsCents > 0

    companion object {
        val MISSING = PayoutBreakdown(state = FieldState.NOT_PROVIDED)
        val CONFLICTING = PayoutBreakdown(state = FieldState.CONFLICTING)
    }
}

enum class DistanceSource {
    EXPLICIT_TOTAL,
    SUM_OF_LEGS,
    PARTIAL_ONLY
}

/**
 * Distancia em METROS inteiros.
 * Jamais soma total explicito com sub-trechos; em PARTIAL_ONLY totalMeters e sempre nulo.
 */
data class DistanceSpec(
    val totalMeters: Int? = null,
    val toPickupMeters: Int? = null,
    val deliveryMeters: Int? = null,
    val source: DistanceSource = DistanceSource.PARTIAL_ONLY,
    val state: FieldState = if (totalMeters != null && totalMeters > 0 && source != DistanceSource.PARTIAL_ONLY) {
        if (source == DistanceSource.SUM_OF_LEGS) FieldState.DERIVED else FieldState.OBSERVED
    } else {
        FieldState.NOT_PROVIDED
    }
) {
    init {
        if (source == DistanceSource.PARTIAL_ONLY) {
            require(totalMeters == null) { "PARTIAL_ONLY nao pode preencher totalMeters" }
        }
    }

    val effectiveTotalMeters: Int?
        get() = if (source == DistanceSource.PARTIAL_ONLY || state == FieldState.CONFLICTING) {
            null
        } else {
            totalMeters?.takeIf { it > 0 }
        }

    val totalKm: Double? get() = effectiveTotalMeters?.let { it / 1000.0 }

    companion object {
        val MISSING = DistanceSpec(
            totalMeters = null,
            source = DistanceSource.PARTIAL_ONLY,
            state = FieldState.NOT_PROVIDED
        )
    }
}

enum class DurationSource {
    EXPLICIT_TOTAL,
    SUM_OF_LEGS,
    NOT_PROVIDED
}

/**
 * Duracao em SEGUNDOS inteiros.
 * Jamais fabrica R$/h quando totalSeconds for nulo ou source == NOT_PROVIDED.
 */
data class DurationSpec(
    val totalSeconds: Int? = null,
    val toPickupSeconds: Int? = null,
    val deliverySeconds: Int? = null,
    val source: DurationSource = DurationSource.NOT_PROVIDED,
    val state: FieldState = if (totalSeconds != null && totalSeconds > 0 && source != DurationSource.NOT_PROVIDED) {
        if (source == DurationSource.SUM_OF_LEGS) FieldState.DERIVED else FieldState.OBSERVED
    } else {
        FieldState.NOT_PROVIDED
    }
) {
    val effectiveTotalSeconds: Int?
        get() = if (source == DurationSource.NOT_PROVIDED || state == FieldState.CONFLICTING) {
            null
        } else {
            totalSeconds?.takeIf { it > 0 }
        }

    val totalMinutes: Double? get() = effectiveTotalSeconds?.let { it / 60.0 }

    companion object {
        val MISSING = DurationSpec(
            totalSeconds = null,
            source = DurationSource.NOT_PROVIDED,
            state = FieldState.NOT_PROVIDED
        )
    }
}

enum class AddressPrecision {
    EXACT_STREET,
    BAIRRO_ONLY,
    REGION_HINT,
    HIDDEN
}

data class AddressSpec(
    val rawText: String,
    val precision: AddressPrecision,
    val state: FieldState = if (precision == AddressPrecision.HIDDEN) FieldState.NOT_PROVIDED else FieldState.OBSERVED
)

enum class StopKind {
    PICKUP,
    DROPOFF,
    INTERMEDIATE_STOP
}

data class StopPoint(
    val kind: StopKind,
    val label: String? = null,
    val address: AddressSpec? = null,
    val orderIndex: Int = 0,
    val legMeters: Int? = null,
    val legSeconds: Int? = null
)

/**
 * Dados observacionais de negociacao (ex.: inDrive).
 * Separa tarifa proposta pelo passageiro de botoes de contraproposta (+R$ / Oferecer).
 */
data class NegotiationSpec(
    val passengerOfferCents: Int? = null,
    val quickOfferOptionsCents: List<Int> = emptyList(),
    val incrementOptionsCents: List<Int> = emptyList(),
    val minAllowedCents: Int? = null,
    val maxAllowedCents: Int? = null,
    val isEditable: Boolean = false,
    val state: FieldState = FieldState.OBSERVED
)

/** Capacidades de dominio da plataforma externa — allowAutoActions e sempre false no modo somente leitura. */
data class DomainCapabilities(
    val hasPassengerRating: Boolean,
    val supportsStackedOrders: Boolean,
    val requiresDurationForHourlyRate: Boolean,
    val allowAutoActions: Boolean = false
)

/**
 * Oferta observada em um unico cartao de plataforma externa (somente leitura).
 */
data class PlatformCardOffer(
    val platformId: PlatformId,
    val exactPackage: String,
    val profileId: String,
    val domain: OfferDomain,
    val surface: OfferSurface,
    val cardBounds: OcrRect,
    val explicitOrderId: String? = null,
    val payout: PayoutBreakdown,
    val distance: DistanceSpec,
    val duration: DurationSpec,
    val stops: List<StopPoint> = emptyList(),
    val orderCount: Int = 1,
    val isStackedOrder: Boolean = orderCount > 1,
    val passengerRating: Double? = null,
    val ratingState: FieldState = FieldState.NOT_APPLICABLE,
    val negotiation: NegotiationSpec? = null,
    val completeness: ParseCompleteness,
    val cardIndex: Int = 0,
    val evidenceLines: List<OcrLine> = emptyList(),
    val warnings: List<String> = emptyList()
) {
    /** R$/km calculado SOMENTE com preco valido e distancia total valida (nunca sobre perna parcial). */
    val pricePerKmReais: Double?
        get() {
            val cents = payout.primaryCents?.takeIf { it > 0 } ?: return null
            val meters = distance.effectiveTotalMeters ?: return null
            return (cents.toDouble() / 100.0) / (meters.toDouble() / 1000.0)
        }

    /** R$/h calculado SOMENTE com duracao real > 0 — jamais sintetico. */
    val hourlyRateReais: Double?
        get() {
            val cents = payout.primaryCents?.takeIf { it > 0 } ?: return null
            val seconds = duration.effectiveTotalSeconds ?: return null
            return (cents.toDouble() / 100.0) * 3600.0 / seconds.toDouble()
        }

    val pickupSummary: String?
        get() = stops.firstOrNull { it.kind == StopKind.PICKUP }?.let { it.address?.rawText ?: it.label }

    val dropoffSummary: String?
        get() = stops.lastOrNull { it.kind == StopKind.DROPOFF }?.let { it.address?.rawText ?: it.label }
}

/** Transformacao imutavel de coordenadas de tela (WindowMetrics) para o recorte do bitmap. */
data class CoordinateTransform(
    val screenWidth: Int,
    val screenHeight: Int,
    val bitmapWidth: Int,
    val bitmapHeight: Int,
    val cropInBitmap: OcrRect
) {
    val scaleX: Double get() = if (screenWidth > 0) bitmapWidth.toDouble() / screenWidth.toDouble() else 0.0
    val scaleY: Double get() = if (screenHeight > 0) bitmapHeight.toDouble() / screenHeight.toDouble() else 0.0
    val isValid: Boolean
        get() = screenWidth > 0 && screenHeight > 0 && bitmapWidth > 0 && bitmapHeight > 0 && !cropInBitmap.isEmpty

    /**
     * Projeta um retangulo em coordenadas de tela para o espaco do bitmap recortado,
     * arredondando PARA FORA (floor/ceil) para nunca vazar bordas de overlay ao OCR.
     */
    fun screenToCropOutward(screenRect: OcrRect, marginPx: Int = 0): OcrRect? {
        if (!isValid || screenRect.isEmpty) return null
        val bx0 = floor(screenRect.left * scaleX).toInt() - marginPx
        val by0 = floor(screenRect.top * scaleY).toInt() - marginPx
        val bx1 = ceil(screenRect.right * scaleX).toInt() + marginPx
        val by1 = ceil(screenRect.bottom * scaleY).toInt() + marginPx
        val inBitmap = OcrRect(bx0, by0, bx1, by1).intersect(cropInBitmap) ?: return null
        return inBitmap.offset(-cropInBitmap.left, -cropInBitmap.top)
    }
}

enum class ObservationQuality {
    GOOD,
    LOW_TEXT,
    OCCLUDED,
    SECURE_OR_FAILED,
    EMPTY
}

/** Observacao imutavel de uma unica janela capturada (zero referencias Android/Bitmap). */
data class PlatformScreenObservation(
    val sessionGen: Long,
    val frameId: Long,
    val monotonicMs: Long,
    val exactPackage: String,
    val windowId: Int,
    val windowLayer: Int,
    val rotation: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val windowBounds: OcrRect,
    val cropBounds: OcrRect,
    val excludedRectsInCrop: List<OcrRect> = emptyList(),
    val ocrLines: List<OcrLine>,
    val quality: ObservationQuality = if (ocrLines.isEmpty()) ObservationQuality.EMPTY else ObservationQuality.GOOD,
    val ocrDurationMs: Long = 0L
)

/** Resultado da extracao stateless sobre uma observacao de tela. */
data class PlatformExtractionResult(
    val profileId: String,
    val platformId: PlatformId,
    val completeness: ParseCompleteness,
    val offers: List<PlatformCardOffer>,
    val isConfirmedNegativeScreen: Boolean = false,
    val reason: String? = null
)

/** Contrato puro Kotlin para extratores por familia de layout. */
interface PlatformCardExtractor {
    val supportedFamily: LayoutFamily
    fun extract(observation: PlatformScreenObservation, profile: PlatformProfile): PlatformExtractionResult
}
