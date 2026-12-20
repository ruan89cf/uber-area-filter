package com.ligeirinho.filtrocorridas.platforms

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Comparador visual leve (64x64 tons de cinza, SAD medio) para pular OCR repetido em quadros estaticos.
 * Reseta automaticamente em preempcao, troca de janela/pacote ou alteracao geometrica.
 */
class FrameSimilarityGate(
    private val sadThreshold: Double = DEFAULT_SAD_THRESHOLD,
    private val forceRefreshMs: Long = DEFAULT_FORCE_REFRESH_MS
) {
    private data class SnapshotKey(
        val windowId: Int,
        val exactPackage: String,
        val cropWidth: Int,
        val cropHeight: Int
    )

    private var lastKey: SnapshotKey? = null
    private var lastSignature: ByteArray? = null
    private var lastOcrAtMs: Long = Long.MIN_VALUE

    @Synchronized
    fun shouldSkip(
        windowId: Int,
        exactPackage: String,
        cropWidth: Int,
        cropHeight: Int,
        signature: ByteArray,
        nowMonotonicMs: Long,
        threshold: Double = sadThreshold,
        maxAgeMs: Long = forceRefreshMs
    ): Boolean {
        if (signature.size != SIGNATURE_BYTES) return false
        val key = SnapshotKey(windowId, exactPackage, cropWidth, cropHeight)
        val prevKey = lastKey
        val prevSig = lastSignature
        val elapsed = nowMonotonicMs - lastOcrAtMs

        if (prevKey == key &&
            prevSig != null &&
            lastOcrAtMs != Long.MIN_VALUE &&
            elapsed in 0L until maxAgeMs
        ) {
            val sad = computeSad(prevSig, signature)
            if (sad < threshold) {
                return true
            }
        }
        return false
    }

    @Synchronized
    fun recordAnalyzed(
        windowId: Int,
        exactPackage: String,
        cropWidth: Int,
        cropHeight: Int,
        signature: ByteArray,
        nowMonotonicMs: Long
    ) {
        if (signature.size != SIGNATURE_BYTES) return
        lastKey = SnapshotKey(windowId, exactPackage, cropWidth, cropHeight)
        lastSignature = signature.copyOf()
        lastOcrAtMs = nowMonotonicMs
    }

    @Synchronized
    fun reset() {
        lastKey = null
        lastSignature = null
        lastOcrAtMs = Long.MIN_VALUE
    }

    companion object {
        const val SIGNATURE_SIDE = 64
        const val SIGNATURE_BYTES = SIGNATURE_SIDE * SIGNATURE_SIDE
        const val DEFAULT_SAD_THRESHOLD = 4.5
        const val DEFAULT_FORCE_REFRESH_MS = 15_000L

        /** Diferenca media absoluta (0.0..255.0) entre duas assinaturas 64x64 em bytes sem sinal. */
        fun computeSad(a: ByteArray, b: ByteArray): Double {
            if (a.isEmpty() || a.size != b.size) return Double.MAX_VALUE
            var sum = 0L
            for (i in a.indices) {
                val va = a[i].toInt() and 0xFF
                val vb = b[i].toInt() and 0xFF
                sum += abs(va - vb)
            }
            return sum.toDouble() / a.size.toDouble()
        }
    }
}

/** Plano de escala imutavel calculado para otimizar legibilidade do OCR sem estourar memoria. */
data class ScalePlan(
    val scale: Float,
    val targetWidth: Int,
    val targetHeight: Int,
    val reason: String
) {
    val requiresResize: Boolean get() = abs(scale - 1.0f) > 0.03f
}

/**
 * Planejador adaptativo de escala por pacote Android:
 * - Mantem media movel exponencial (EMA) da altura mediana das linhas reconhecidas em pixels do recorte.
 * - Busca manter a altura tipica das letras proxima de 32 px.
 * - Respeita base de largura 1080 (retrato) / 1920 (paisagem), teto de 5,2 MP e limites [0.5x .. 2.0x].
 */
class AdaptiveScalePlanner(
    private val targetTextHeightPx: Float = TARGET_TEXT_HEIGHT_PX,
    private val emaAlpha: Float = DEFAULT_EMA_ALPHA,
    private val maxPixels: Long = MAX_PIXELS
) {
    private val emaLineHeightByPackage = HashMap<String, Float>()

    @Synchronized
    fun getObservedLineHeightPx(exactPackage: String): Float? = emaLineHeightByPackage[exactPackage]

    @Synchronized
    fun planScale(cropWidth: Int, cropHeight: Int, exactPackage: String): ScalePlan {
        if (cropWidth <= 0 || cropHeight <= 0) {
            return ScalePlan(1.0f, cropWidth.coerceAtLeast(1), cropHeight.coerceAtLeast(1), "invalid")
        }

        val observedHeight = emaLineHeightByPackage[exactPackage]
        val isLandscape = cropWidth > cropHeight
        val baseWidth = if (isLandscape) LANDSCAPE_REF_WIDTH.toFloat() else PORTRAIT_REF_WIDTH.toFloat()

        var rawScale = if (observedHeight != null && observedHeight > 4f) {
            targetTextHeightPx / observedHeight
        } else {
            baseWidth / cropWidth.toFloat()
        }

        val reason = if (observedHeight != null && observedHeight > 4f) "ema_text_height" else "reference_width"
        rawScale = rawScale.coerceIn(MIN_SCALE, MAX_SCALE)

        val projectedPixels = (cropWidth.toDouble() * rawScale) * (cropHeight.toDouble() * rawScale)
        val cappedScale = if (projectedPixels > maxPixels.toDouble()) {
            min(rawScale, sqrt(maxPixels.toDouble() / (cropWidth.toDouble() * cropHeight.toDouble())).toFloat())
                .coerceAtLeast(MIN_SCALE)
        } else {
            rawScale
        }

        val finalScale = if (abs(cappedScale - 1.0f) <= 0.03f) 1.0f else cappedScale
        val targetW = (cropWidth * finalScale).roundToInt().coerceAtLeast(1)
        val targetH = (cropHeight * finalScale).roundToInt().coerceAtLeast(1)
        return ScalePlan(
            scale = finalScale,
            targetWidth = targetW,
            targetHeight = targetH,
            reason = if (cappedScale < rawScale) "${reason}_pixel_cap" else reason
        )
    }

    /** Alimenta a EMA com alturas de linha JA convertidas de volta para pixels do recorte original. */
    @Synchronized
    fun updateObservedLineHeights(exactPackage: String, lineHeightsInCropPx: List<Int>) {
        val valid = lineHeightsInCropPx.filter { it in 6..300 }.sorted()
        if (valid.isEmpty()) return
        val median = valid[valid.size / 2].toFloat()
        val prev = emaLineHeightByPackage[exactPackage]
        emaLineHeightByPackage[exactPackage] = if (prev == null) {
            median
        } else {
            prev * (1f - emaAlpha) + median * emaAlpha
        }
    }

    @Synchronized
    fun reset(exactPackage: String? = null) {
        if (exactPackage == null) {
            emaLineHeightByPackage.clear()
        } else {
            emaLineHeightByPackage.remove(exactPackage)
        }
    }

    companion object {
        const val TARGET_TEXT_HEIGHT_PX = 32f
        const val DEFAULT_EMA_ALPHA = 0.25f
        const val PORTRAIT_REF_WIDTH = 1080
        const val LANDSCAPE_REF_WIDTH = 1920
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 2.0f
        const val RETRY_SCALE_FACTOR = 0.9f
        const val MAX_PIXELS = 5_200_000L

        /** Converte as caixas reconhecidas numa imagem escalada de volta ao espaco do recorte original. */
        fun unscaleLines(lines: List<OcrLine>, scale: Float, cropWidth: Int, cropHeight: Int): List<OcrLine> {
            if (lines.isEmpty() || abs(scale - 1.0f) <= 0.001f || scale <= 0f) return lines
            val inv = 1.0 / scale.toDouble()
            return lines.mapNotNull { line ->
                val l = (line.box.left * inv).roundToInt().coerceIn(0, max(0, cropWidth - 1))
                val t = (line.box.top * inv).roundToInt().coerceIn(0, max(0, cropHeight - 1))
                val r = (line.box.right * inv).roundToInt().coerceIn(l + 1, max(l + 1, cropWidth))
                val b = (line.box.bottom * inv).roundToInt().coerceIn(t + 1, max(t + 1, cropHeight))
                val box = OcrRect(l, t, r, b)
                if (box.isEmpty) null else line.copy(box = box)
            }
        }

        /** Verifica rapidamente se a 1a passagem OCR ja contem sinais uteis de oferta (preco ou distancia). */
        fun hasQuickOfferSignal(lines: List<OcrLine>): Boolean {
            if (lines.isEmpty()) return false
            var hasMoney = false
            var hasDistance = false
            for (line in lines) {
                if (!hasMoney && PlatformTextParsing.extractMoneyMatches(line.text).isNotEmpty()) {
                    hasMoney = true
                }
                if (!hasDistance && PlatformTextParsing.extractDistancesMeters(line.text).isNotEmpty()) {
                    hasDistance = true
                }
                if (hasMoney && hasDistance) return true
            }
            return false
        }

        /** Pontua uma passagem OCR para escolher o melhor resultado entre a 1a passagem e o retry 0.9x. */
        fun scoreLines(lines: List<OcrLine>): Int {
            if (lines.isEmpty()) return 0
            var score = lines.size.coerceAtMost(20)
            if (lines.any { PlatformTextParsing.extractMoneyMatches(it.text).isNotEmpty() }) score += 40
            if (lines.any { PlatformTextParsing.extractDistancesMeters(it.text).isNotEmpty() }) score += 25
            if (lines.any { PlatformTextParsing.extractDurationsSeconds(it.text).isNotEmpty() }) score += 10
            return score
        }
    }
}

/** Helpers Android para gerar assinatura visual 64x64 e escalar bitmaps de forma segura. */
object AndroidBitmapPreprocessor {

    fun computeLumaSignature(bitmap: Bitmap): ByteArray {
        val side = FrameSimilarityGate.SIGNATURE_SIDE
        val tiny = if (bitmap.width == side && bitmap.height == side) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, side, side, true)
        }
        val pixels = IntArray(side * side)
        try {
            tiny.getPixels(pixels, 0, side, 0, 0, side, side)
        } finally {
            if (tiny !== bitmap && !tiny.isRecycled) tiny.recycle()
        }
        val out = ByteArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            // Luminancia aproximada BT.601 em 0..255
            out[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
        }
        return out
    }

    fun scaleIfNeeded(source: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
        val w = targetWidth.coerceAtLeast(1)
        val h = targetHeight.coerceAtLeast(1)
        if (source.width == w && source.height == h) return source
        return Bitmap.createScaledBitmap(source, w, h, true)
    }
}
