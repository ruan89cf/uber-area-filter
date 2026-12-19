package com.ligeirinho.filtrocorridas.service

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import com.ligeirinho.filtrocorridas.driver.CaptureMode
import com.ligeirinho.filtrocorridas.platforms.AdaptiveScalePlanner
import com.ligeirinho.filtrocorridas.platforms.AndroidBitmapPreprocessor
import com.ligeirinho.filtrocorridas.platforms.FrameSimilarityGate
import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.platforms.PlatformTextParsing
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Resultado de leitura OCR adaptativa para Uber e 99 (coordenadas ja em tela cheia). */
data class DriverOcrResult(
    val orderedLines: List<Pair<String, Rect?>>,
    val rawTextLines: List<String>,
    val skippedSimilar: Boolean = false,
    val usedRetryPass: Boolean = false,
    val cropUsed: OcrRect = OcrRect.EMPTY,
    val scaleUsed: Float = 1.0f
)

/**
 * Pipeline adaptativo de OCR para Uber e 99 (fora dos 24 arquivos congelados de Moto):
 * - Pula OCR apenas em telas ociosas e estaticas (SAD 64x64 ultra-conservador <= 2.2, refresh 3,5 s).
 * - Recorta janela SOMENTE em SINGLE_UBER com bounds validos (em DUAL mantem tela cheia para nunca cegar a 99).
 * - Normaliza escala por EMA da altura mediana das linhas (~32 px alvo, retrato 1080 / paisagem 1920, teto 5,2 MP).
 * - Reprojeta cada Rect reconhecido de volta para o espaco exato do bitmap inteiro antes de AppCaptureRouter.
 * - Oferece 2a tentativa de OCR (0.9x) sobre o MESMO bitmap (zero takeScreenshot extra).
 * - Recicla todo bitmap temporario estritamente dentro de addOnCompleteListener do ML Kit.
 */
class DriverAdaptiveOcr(
    private val similarityGate: FrameSimilarityGate = FrameSimilarityGate(
        sadThreshold = IDLE_SAD_THRESHOLD,
        forceRefreshMs = IDLE_FORCE_REFRESH_MS
    ),
    private val scalePlanner: AdaptiveScalePlanner = AdaptiveScalePlanner()
) {
    @Volatile
    private var lastAnalyzedSignature: ByteArray? = null

    @Volatile
    private var lastAnalyzedKeyW: Int = 0

    @Volatile
    private var lastAnalyzedKeyH: Int = 0

    @Volatile
    private var lastAnalyzedPkg: String = ""

    @Volatile
    private var lastAnalyzedAtMs: Long = Long.MIN_VALUE

    @Volatile
    private var idleSkipInvalidated: Boolean = true

    fun invalidateIdleSkip() {
        idleSkipInvalidated = true
        similarityGate.reset()
    }

    fun resetAll() {
        idleSkipInvalidated = true
        lastAnalyzedSignature = null
        lastAnalyzedAtMs = Long.MIN_VALUE
        similarityGate.reset()
        scalePlanner.reset()
    }

    suspend fun recognizeFirstPass(
        bitmap: Bitmap,
        packageKey: String,
        captureMode: CaptureMode,
        uberWindowBounds: Rect?,
        allowIdleSkip: Boolean,
        recognizer: TextRecognizer,
        nowMonotonicMs: Long
    ): DriverOcrResult {
        val fullW = bitmap.width
        val fullH = bitmap.height
        val safeBounds = uberWindowBounds?.let {
            OcrRect(it.left, it.top, it.right, it.bottom)
        }
        val crop = computeSafeCrop(fullW, fullH, captureMode, safeBounds)

        val lumaSig = if (allowIdleSkip) {
            runCatching { AndroidBitmapPreprocessor.computeLumaSignature(bitmap) }.getOrNull()
        } else {
            null
        }

        if (allowIdleSkip && !idleSkipInvalidated && lumaSig != null) {
            if (similarityGate.shouldSkip(
                    windowId = captureMode.ordinal,
                    exactPackage = packageKey,
                    cropWidth = fullW,
                    cropHeight = fullH,
                    signature = lumaSig,
                    nowMonotonicMs = nowMonotonicMs
                )
            ) {
                return DriverOcrResult(
                    orderedLines = emptyList(),
                    rawTextLines = emptyList(),
                    skippedSimilar = true,
                    cropUsed = crop,
                    scaleUsed = 1.0f
                )
            }
        }

        idleSkipInvalidated = false
        val plan = scalePlanner.planScale(crop.width, crop.height, packageKey)
        val isFullUnscaled = (crop.left == 0 && crop.top == 0 && crop.width == fullW && crop.height == fullH && !plan.requiresResize)

        val visionText: Text? = if (isFullUnscaled) {
            recognizeWithoutRecycle(bitmap, recognizer)
        } else {
            val prepared = prepareCroppedScaledBitmap(bitmap, crop, plan.targetWidth, plan.targetHeight)
            if (prepared == null) {
                recognizeWithoutRecycle(bitmap, recognizer)
            } else {
                recognizeAndRecycleOnComplete(prepared, recognizer)
            }
        }

        if (visionText == null) {
            return DriverOcrResult(
                orderedLines = emptyList(),
                rawTextLines = emptyList(),
                cropUsed = crop,
                scaleUsed = if (isFullUnscaled) 1.0f else plan.scale
            )
        }

        val usedScale = if (isFullUnscaled) 1.0f else plan.scale
        val usedCrop = if (isFullUnscaled) OcrRect(0, 0, fullW, fullH) else crop

        val projected = projectVisionTextToFullScreen(visionText, usedCrop, usedScale, fullW, fullH)
        val lineHeightsInCrop = projected.mapNotNull { (_, r) ->
            r?.let { ((it.bottom - it.top).coerceAtLeast(0)) }
        }
        if (lineHeightsInCrop.isNotEmpty()) {
            scalePlanner.updateObservedLineHeights(packageKey, lineHeightsInCrop)
        }

        // Atualiza assinatura para o proximo tick ocioso (sem bloquear se allowIdleSkip=false).
        val recordedSig = lumaSig ?: runCatching { AndroidBitmapPreprocessor.computeLumaSignature(bitmap) }.getOrNull()
        if (recordedSig != null) {
            lastAnalyzedSignature = recordedSig
            lastAnalyzedKeyW = fullW
            lastAnalyzedKeyH = fullH
            lastAnalyzedPkg = packageKey
            lastAnalyzedAtMs = nowMonotonicMs
            similarityGate.recordAnalyzed(
                windowId = captureMode.ordinal,
                exactPackage = packageKey,
                cropWidth = fullW,
                cropHeight = fullH,
                signature = recordedSig,
                nowMonotonicMs = nowMonotonicMs
            )
        }

        val ordered = projected.sortedWith(compareBy({ it.second?.top ?: 0 }, { it.second?.left ?: 0 }))
        return DriverOcrResult(
            orderedLines = ordered,
            rawTextLines = ordered.map { it.first },
            skippedSimilar = false,
            usedRetryPass = false,
            cropUsed = usedCrop,
            scaleUsed = usedScale
        )
    }

    /**
     * Segunda tentativa de OCR (0.9x relativa) sobre o MESMO bitmap (zero takeScreenshot extra).
     * Retorna linhas ja reprojetadas em coordenadas de tela cheia.
     */
    suspend fun recognizeSecondPassRetry(
        bitmap: Bitmap,
        crop: OcrRect,
        baseScale: Float,
        recognizer: TextRecognizer
    ): List<Pair<String, Rect?>> {
        val fullW = bitmap.width
        val fullH = bitmap.height
        val safeCrop = if (crop.isEmpty) OcrRect(0, 0, fullW, fullH) else crop
        val retryScale = (baseScale * AdaptiveScalePlanner.RETRY_SCALE_FACTOR)
            .coerceIn(AdaptiveScalePlanner.MIN_SCALE, AdaptiveScalePlanner.MAX_SCALE)
        if (abs(retryScale - baseScale) <= 0.02f) return emptyList()

        val targetW = (safeCrop.width * retryScale).roundToInt().coerceAtLeast(1)
        val targetH = (safeCrop.height * retryScale).roundToInt().coerceAtLeast(1)
        val prepared = prepareCroppedScaledBitmap(bitmap, safeCrop, targetW, targetH) ?: return emptyList()
        val visionText = recognizeAndRecycleOnComplete(prepared, recognizer) ?: return emptyList()

        return projectVisionTextToFullScreen(visionText, safeCrop, retryScale, fullW, fullH)
            .sortedWith(compareBy({ it.second?.top ?: 0 }, { it.second?.left ?: 0 }))
    }

    private fun prepareCroppedScaledBitmap(
        source: Bitmap,
        crop: OcrRect,
        targetW: Int,
        targetH: Int
    ): Bitmap? = runCatching {
        val cropped = if (crop.left == 0 && crop.top == 0 && crop.width == source.width && crop.height == source.height) {
            source
        } else {
            Bitmap.createBitmap(source, crop.left, crop.top, crop.width, crop.height)
        }
        val scaled = AndroidBitmapPreprocessor.scaleIfNeeded(cropped, targetW, targetH)
        if (scaled !== cropped && cropped !== source && !cropped.isRecycled) {
            runCatching { cropped.recycle() }
        }
        if (scaled === source) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            scaled
        }
    }.getOrNull()

    private fun projectVisionTextToFullScreen(
        visionText: Text,
        cropInFull: OcrRect,
        scale: Float,
        fullW: Int,
        fullH: Int
    ): List<Pair<String, Rect?>> {
        val out = mutableListOf<Pair<String, Rect?>>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val b = line.boundingBox
                val mapped = if (b != null) {
                    val proj = projectBoxToFullScreen(
                        boxInScaled = OcrRect(b.left, b.top, b.right, b.bottom),
                        cropInFull = cropInFull,
                        scale = scale,
                        fullW = fullW,
                        fullH = fullH
                    )
                    Rect(proj.left, proj.top, proj.right, proj.bottom)
                } else {
                    null
                }
                out.add(line.text to mapped)
            }
        }
        return out
    }

    private suspend fun recognizeWithoutRecycle(bitmap: Bitmap, recognizer: TextRecognizer): Text? =
        withTimeoutOrNull(OCR_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                try {
                    val image = InputImage.fromBitmap(bitmap, 0)
                    recognizer.process(image)
                        .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                        .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }

    private suspend fun recognizeAndRecycleOnComplete(bitmap: Bitmap, recognizer: TextRecognizer): Text? =
        withTimeoutOrNull(OCR_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val image = try {
                    InputImage.fromBitmap(bitmap, 0)
                } catch (_: Throwable) {
                    if (!bitmap.isRecycled) runCatching { bitmap.recycle() }
                    if (cont.isActive) cont.resume(null)
                    return@suspendCancellableCoroutine
                }
                try {
                    recognizer.process(image)
                        .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                        .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
                        .addOnCompleteListener {
                            if (!bitmap.isRecycled) runCatching { bitmap.recycle() }
                        }
                } catch (_: Throwable) {
                    if (!bitmap.isRecycled) runCatching { bitmap.recycle() }
                    if (cont.isActive) cont.resume(null)
                }
            }
        }

    companion object {
        const val IDLE_SAD_THRESHOLD = 2.2
        const val IDLE_FORCE_REFRESH_MS = 3_500L
        const val OCR_TIMEOUT_MS = 4_000L
        private const val MIN_VALID_CROP_HEIGHT = 120

        private val SECOND_PASS_CUES = listOf(
            "r$", "min", "km", "aceitar", "tenho interesse", "exclusivo",
            "taxa99", "taxa 99", "escolher", "entrega", "coleta", "retirada", "pedido"
        )

        /**
         * Recorta para a janela da Uber SOMENTE em modo exclusivo SINGLE_UBER com limites validos.
         * Em DUAL (Uber + 99 juntos) mantem sempre tela cheia para nunca esconder ofertas da 99.
         */
        fun computeSafeCrop(
            screenW: Int,
            screenH: Int,
            captureMode: CaptureMode,
            uberWindowBounds: OcrRect?
        ): OcrRect {
            val full = OcrRect(0, 0, screenW.coerceAtLeast(1), screenH.coerceAtLeast(1))
            if (captureMode != CaptureMode.SINGLE_UBER || uberWindowBounds == null || uberWindowBounds.isEmpty) {
                return full
            }
            val clamped = uberWindowBounds.intersect(full) ?: return full
            return if (clamped.width >= 200 && clamped.height > MIN_VALID_CROP_HEIGHT) clamped else full
        }

        /** Projeta uma caixa reconhecida em imagem recortada/escalada de volta para pixels de tela cheia. */
        fun projectBoxToFullScreen(
            boxInScaled: OcrRect,
            cropInFull: OcrRect,
            scale: Float,
            fullW: Int,
            fullH: Int
        ): OcrRect {
            val safeScale = if (scale > 0.05f && scale.isFinite()) scale.toDouble() else 1.0
            val l = (cropInFull.left + (boxInScaled.left / safeScale).roundToInt()).coerceIn(0, max(0, fullW - 1))
            val t = (cropInFull.top + (boxInScaled.top / safeScale).roundToInt()).coerceIn(0, max(0, fullH - 1))
            val r = (cropInFull.left + (boxInScaled.right / safeScale).roundToInt()).coerceIn(l + 1, max(l + 1, fullW))
            val b = (cropInFull.top + (boxInScaled.bottom / safeScale).roundToInt()).coerceIn(t + 1, max(t + 1, fullH))
            return OcrRect(l, t, r, b)
        }

        /** Pula OCR em quadro parado SOMENTE quando nao ha card, rota, acao pendente nem probe silencioso. */
        fun canSkipIdleFrame(
            allowIdleSkip: Boolean,
            quietProbeOnly: Boolean,
            bannerVisible: Boolean,
            routeCheckInFlight: Boolean,
            pendingAutoAction: Boolean,
            lastFrameWasIdleNonOffer: Boolean
        ): Boolean =
            allowIdleSkip &&
                !quietProbeOnly &&
                !bannerVisible &&
                !routeCheckInFlight &&
                !pendingAutoAction &&
                lastFrameWasIdleNonOffer

        /** Dispara 2a tentativa (0.9x) quando OCR vier vazio ou com pista parcial de oferta. */
        fun shouldAttemptSecondPass(rawLines: List<String>): Boolean {
            if (rawLines.isEmpty()) return true
            val folded = PlatformTextParsing.fold(rawLines.joinToString(" "))
            return SECOND_PASS_CUES.any { it in folded }
        }
    }
}
