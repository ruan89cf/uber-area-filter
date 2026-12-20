package com.ligeirinho.filtrocorridas.service

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import com.ligeirinho.filtrocorridas.driver.CaptureMode
import com.ligeirinho.filtrocorridas.platforms.AdaptiveScalePlanner
import com.ligeirinho.filtrocorridas.platforms.AndroidBitmapPreprocessor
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
    val failed: Boolean = false,
    val cropUsed: OcrRect = OcrRect.EMPTY,
    val scaleUsed: Float = 1.0f
)

/** Uber/99 sempre passam pelo OCR. O SAD fica restrito às plataformas externas. */
class DriverAdaptiveOcr(
    private val scalePlanner: AdaptiveScalePlanner = AdaptiveScalePlanner()
) {
    fun resetAll() = scalePlanner.reset()

    suspend fun recognizeFirstPass(
        bitmap: Bitmap,
        packageKey: String,
        captureMode: CaptureMode,
        uberWindowBounds: Rect?,
        recognizer: TextRecognizer,
        nineNineWindowBounds: Rect? = null,
        allowSingle99Crop: Boolean = false
    ): DriverOcrResult {
        val fullW = bitmap.width
        val fullH = bitmap.height
        val safeUberBounds = uberWindowBounds?.let {
            OcrRect(it.left, it.top, it.right, it.bottom)
        }
        val safe99Bounds = nineNineWindowBounds?.let {
            OcrRect(it.left, it.top, it.right, it.bottom)
        }
        val crop = computeSafeCrop(
            screenW = fullW,
            screenH = fullH,
            captureMode = captureMode,
            uberWindowBounds = safeUberBounds,
            nineNineWindowBounds = safe99Bounds,
            allowSingle99Crop = allowSingle99Crop
        )

        val plan = scalePlanner.planScale(crop.width, crop.height, packageKey)
        val isFullUnscaled = (crop.left == 0 && crop.top == 0 && crop.width == fullW && crop.height == fullH && !plan.requiresResize)

        val prepared = if (isFullUnscaled) null else
            prepareCroppedScaledBitmap(bitmap, crop, plan.targetWidth, plan.targetHeight)
        // Registrar a geometria da imagem realmente entregue ao ML Kit, antes do callback de reciclagem.
        val input = prepared ?: bitmap
        val inputW = input.width
        val inputH = input.height
        val usedCrop = if (prepared == null) OcrRect(0, 0, fullW, fullH) else crop
        val usedScale = if (prepared == null) 1f else plan.scale
        val visionText = if (prepared == null) recognizeWithoutRecycle(bitmap, recognizer)
            else recognizeAndRecycleOnComplete(prepared, recognizer)
        if (visionText == null) return DriverOcrResult(emptyList(), emptyList(), failed = true)

        val projected = projectVisionTextToFullScreen(visionText, usedCrop, inputW, inputH, fullW, fullH)
        val lineHeightsInCrop = projected.mapNotNull { (_, r) ->
            r?.let { ((it.bottom - it.top).coerceAtLeast(0)) }
        }
        if (lineHeightsInCrop.isNotEmpty()) {
            scalePlanner.updateObservedLineHeights(packageKey, lineHeightsInCrop)
        }

        val ordered = projected.sortedWith(compareBy({ it.second?.top ?: 0 }, { it.second?.left ?: 0 }))
        return DriverOcrResult(
            orderedLines = ordered,
            rawTextLines = ordered.map { it.first },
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
        val inputW = prepared.width
        val inputH = prepared.height
        val visionText = recognizeAndRecycleOnComplete(prepared, recognizer) ?: return emptyList()

        return projectVisionTextToFullScreen(visionText, safeCrop, inputW, inputH, fullW, fullH)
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
        var owned: Bitmap? = null
        try {
            val scaled = AndroidBitmapPreprocessor.scaleIfNeeded(cropped, targetW, targetH)
            owned = if (scaled === source) source.copy(Bitmap.Config.ARGB_8888, false) else scaled
            owned
        } finally {
            if (cropped !== source && cropped !== owned && !cropped.isRecycled) cropped.recycle()
        }
    }.getOrNull()

    private fun projectVisionTextToFullScreen(
        visionText: Text,
        cropInFull: OcrRect,
        inputW: Int,
        inputH: Int,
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
                        scale = inputW.toFloat() / cropInFull.width,
                    scaleY = inputH.toFloat() / cropInFull.height,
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
        const val OCR_TIMEOUT_MS = 4_000L
        private const val MIN_VALID_CROP_HEIGHT = 120

        private val SECOND_PASS_CUES = listOf(
            "r$", "min", "km", "aceitar", "tenho interesse", "exclusivo",
            "taxa99", "taxa 99", "escolher", "entrega", "coleta", "retirada", "pedido"
        )

        /**
         * Recorta para a janela da Uber em SINGLE_UBER, ou para a janela da 99 em SINGLE_99
         * quando [allowSingle99Crop] estiver ativo (Moto e Carro em split-screen / janela flutuante;
         * em tela cheia o recorte coincide com o frame inteiro).
         * Em DUAL (Uber + 99 juntos) mantem sempre tela cheia para nunca esconder o outro app.
         */
        fun computeSafeCrop(
            screenW: Int,
            screenH: Int,
            captureMode: CaptureMode,
            uberWindowBounds: OcrRect?,
            nineNineWindowBounds: OcrRect? = null,
            allowSingle99Crop: Boolean = false
        ): OcrRect {
            val full = OcrRect(0, 0, screenW.coerceAtLeast(1), screenH.coerceAtLeast(1))
            val targetBounds = when (captureMode) {
                CaptureMode.SINGLE_UBER -> uberWindowBounds
                CaptureMode.SINGLE_99 -> if (allowSingle99Crop) nineNineWindowBounds else null
                else -> null
            }
            if (targetBounds == null || targetBounds.isEmpty) {
                return full
            }
            val clamped = targetBounds.intersect(full) ?: return full
            return if (clamped.width >= 200 && clamped.height > MIN_VALID_CROP_HEIGHT) clamped else full
        }

        /** Projeta uma caixa reconhecida em imagem recortada/escalada de volta para pixels de tela cheia. */
        fun projectBoxToFullScreen(
            boxInScaled: OcrRect,
            cropInFull: OcrRect,
            scale: Float,
            fullW: Int,
            fullH: Int,
            scaleY: Float = scale
        ): OcrRect {
            val sx = scale.takeIf { it > 0.05f && it.isFinite() }?.toDouble() ?: 1.0
            val sy = scaleY.takeIf { it > 0.05f && it.isFinite() }?.toDouble() ?: 1.0
            val maxX = cropInFull.right.coerceIn(1, max(1, fullW))
            val maxY = cropInFull.bottom.coerceIn(1, max(1, fullH))
            val l = (cropInFull.left + (boxInScaled.left / sx).roundToInt()).coerceIn(cropInFull.left.coerceIn(0, maxX - 1), maxX - 1)
            val t = (cropInFull.top + (boxInScaled.top / sy).roundToInt()).coerceIn(cropInFull.top.coerceIn(0, maxY - 1), maxY - 1)
            val r = (cropInFull.left + (boxInScaled.right / sx).roundToInt()).coerceIn(l + 1, maxX)
            val b = (cropInFull.top + (boxInScaled.bottom / sy).roundToInt()).coerceIn(t + 1, maxY)
            return OcrRect(l, t, r, b)
        }

        fun shouldAttemptSecondPass(rawLines: List<String>): Boolean {
            if (rawLines.isEmpty()) return true
            val folded = PlatformTextParsing.fold(rawLines.joinToString(" "))
            return SECOND_PASS_CUES.any { it in folded }
        }
    }
}
