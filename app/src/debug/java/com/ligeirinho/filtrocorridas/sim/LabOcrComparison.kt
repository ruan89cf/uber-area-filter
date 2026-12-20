package com.ligeirinho.filtrocorridas.sim

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.driver.CaptureMode
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.platforms.*
import com.ligeirinho.filtrocorridas.service.DriverAdaptiveOcr
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** Somente debug. Mesmo bitmap e configuração. Não grava imagens, textos nem endereços no resultado. */
internal class LabOcrComparison(private val recognizer: TextRecognizer) {
    private val adaptive = DriverAdaptiveOcr()

    private suspend fun original(bitmap: Bitmap): List<Pair<String, Rect?>>? =
        suspendCancellableCoroutine { continuation ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener { task ->
                if (continuation.isActive) continuation.resume(if (!task.isSuccessful) null else
                    task.result.textBlocks.flatMap { it.lines }
                        .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
                        .map { it.text to it.boundingBox })
            }
        }

    private data class Read(val row: JSONObject, val ride: ParsedRideOffer?)

    private suspend fun read(bitmap: Bitmap, app: String, config: FilterConfig, useAdaptive: Boolean): Read? {
        val start = SystemClock.elapsedRealtime()
        val key = if (app == "UBER") "com.ubercab.driver" else "com.app99.driver"
        val first = if (useAdaptive) adaptive.recognizeFirstPass(bitmap, key, CaptureMode.from(config), null, recognizer) else null
        if (first?.failed == true) return null
        var lines = first?.orderedLines ?: original(bitmap) ?: return null
        fun parse(input: List<Pair<String, Rect?>>) = AppCaptureRouter.parseOrderedLines(
            input, bitmap, bitmap.width, bitmap.height, config, app
        )
        var parsed = parse(lines)
        val retry = first != null && parsed == null &&
            DriverModalityFallback.detectHeader(app, first.rawTextLines) == null &&
            DriverAdaptiveOcr.shouldAttemptSecondPass(first.rawTextLines)
        if (retry && first != null) {
            val more = adaptive.recognizeSecondPassRetry(bitmap, first.cropUsed, first.scaleUsed, recognizer)
            if (more.isNotEmpty()) {
                val next = parse(more)
                if (next != null || DriverModalityFallback.detectHeader(app, more.map { it.first }) != null) {
                    lines = more
                    parsed = next
                }
            }
        }
        val header = DriverModalityFallback.detectHeader(app, lines.map { it.first })
        val ride = parsed.takeIf { header == null }
        val row = JSONObject().put("ms", SystemClock.elapsedRealtime() - start)
            .put("scale", first?.scaleUsed ?: 1f).put("retry", retry).put("lines", lines.size)
            .put("header", header?.name).put("source", ride?.appSource).put("offer", ride?.isRideOffer == true)
            .put("continue", ride?.isContinuePrompt == true).put("cancel", ride?.isCancelledScreen == true)
            .put("active", ride?.isInActiveRide == true).put("negocia", ride?.isNegotiable == true)
            .put("stops", ride?.stopsCount).put("price", ride?.ridePrice?.let { (it * 100).roundToInt() })
            .put("pickupM", ride?.pickupDistanceKm?.let { (it * 1000).roundToInt() })
            .put("dropM", ride?.dropoffDistanceKm?.let { (it * 1000).roundToInt() })
            .put("pickupMin", ride?.pickupMinutes).put("dropMin", ride?.dropoffMinutes)
            .put("rating", ride?.passengerRating).put("accept", ride?.acceptTapPoint != null)
            .put("reject", ride?.rejectTapPoint != null)
        if (app == "IFOOD") {
            val box = OcrRect(0, 0, bitmap.width, bitmap.height)
            val obs = PlatformScreenObservation(1, 1, 0, PlatformProfileRegistry.PKG_IFOOD_DRIVER, 1, 1, 0,
                bitmap.width, bitmap.height, box, box, ocrLines = lines.mapNotNull { (text, bounds) ->
                    bounds?.let { OcrLine(text, OcrRect(it.left, it.top, it.right, it.bottom)) }
                })
            val extraction = DeliverySingleCardExtractor().extract(obs, PlatformProfileRegistry.IFOOD_PROFILE)
            row.put("deliveryOffers", extraction.offers.size).put("deliveryStatus", extraction.completeness.name)
        }
        return Read(row, ride)
    }

    suspend fun run(bitmap: Bitmap, app: String, config: FilterConfig, index: Int): JSONObject {
        val row = JSONObject().put("w", bitmap.width).put("h", bitmap.height).put("app", app)
        suspend fun measure(new: Boolean) = withTimeoutOrNull(DriverAdaptiveOcr.OCR_TIMEOUT_MS) {
            read(bitmap, app, config, new)
        }
        val first = measure(index % 2 == 1)
        val second = measure(index % 2 == 0)
        val old = if (index % 2 == 0) first else second
        val new = if (index % 2 == 0) second else first
        if (old == null || new == null) row.put("error", "ocr_failed_or_timeout")
        else {
            row.put("samePickup", old.ride?.pickupAddress == new.ride?.pickupAddress)
            row.put("sameDropoff", old.ride?.dropoffAddress == new.ride?.dropoffAddress)
            bitmap.recycle()
        }
        return row.put("original", old?.row).put("adaptive", new?.row)
    }
}
