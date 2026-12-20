package com.ligeirinho.filtrocorridas.sim

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.core.content.edit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Executor deterministico offline do Laboratorio v2 (APENAS DEBUG — nunca compilado no APK release).
 *
 * Garantias de isolamento:
 * - Usa exclusivamente `SharedPreferences("ligeirinho_lab_v2_isolated")` — NUNCA grava em `uber_area_filter_prefs`,
 *   NUNCA muta o historico real de corridas (`ride_history_json`) nem `EarningsStore`.
 * - Zero rede (geocoder remoto desativado, zero chamadas admin/api remotas, zero IA remota).
 * - Zero toques fisicos ou overlays de producao.
 * - Exporta caixas OCR 4-lados `[left, top, right, bottom]` e tempos de cada etapa em JSONL.
 */
class LabV2Runner(private val appContext: Context) {

    data class BatchSummary(
        val total: Int,
        val offers: Int,
        val errors: Int,
        val elapsedMs: Long,
        val resultsFile: File,
        val doneFile: File
    )

    private val isolatedPrefs = appContext.getSharedPreferences(ISOLATED_PREFS_NAME, Context.MODE_PRIVATE)

    suspend fun runBatch(
        simDir: File,
        onProgress: ((done: Int, total: Int, offers: Int, elapsedMs: Long) -> Unit)? = null
    ): BatchSummary {
        val outDir = File(simDir, "out").apply { mkdirs() }
        val resultsFile = File(outDir, "lab_v2_results.jsonl")
        val doneFile = File(outDir, "lab_v2_done.json")
        resultsFile.writeText("")
        if (doneFile.exists()) doneFile.delete()

        val entries = loadManifestEntries(simDir)
        val config = loadIsolatedConfig(simDir)
        val evaluator = AreaEvaluator(null).apply {
            // Estritamente offline: zero chamadas de rede/geocode/IA
            remoteGeocoder = { _, _, _ -> emptyList() }
            remotePoiGeocoder = { _, _, _ -> emptyList() }
        }

        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val compare = if (File(simDir, "compare_ocr").exists()) LabOcrComparison(recognizer) else null
        val batchStart = System.currentTimeMillis()
        var offerCount = 0
        var errorCount = 0

        try {
            for (index in entries.indices) {
                val entry = entries[index]
                val stepStart = System.currentTimeMillis()
                val id = entry.optString("id", "step_$index")
                val platform = entry.optString("platform", entry.optString("app", "unknown"))
                val screenClass = entry.optString("screenClass", entry.optString("kind", "offer"))
                val preferredApp = resolvePreferredApp(platform, entry.optString("app", ""))
                val relImage = entry.optString("image", "")
                val imgFile = if (relImage.isNotBlank()) File(simDir, relImage) else null

                if (imgFile == null || !imgFile.isFile) {
                    errorCount++
                    val errRec = JSONObject()
                        .put("index", index)
                        .put("id", id)
                        .put("platform", platform)
                        .put("screenClass", screenClass)
                        .put("error", "image_not_found: $relImage")
                    resultsFile.appendText(errRec.toString() + "\n")
                    continue
                }

                val decodeStart = System.currentTimeMillis()
                val bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(imgFile.absolutePath) }
                val decodeMs = System.currentTimeMillis() - decodeStart
                if (bitmap == null) {
                    errorCount++
                    val errRec = JSONObject()
                        .put("index", index)
                        .put("id", id)
                        .put("platform", platform)
                        .put("screenClass", screenClass)
                        .put("error", "bitmap_decode_failed: $relImage")
                    resultsFile.appendText(errRec.toString() + "\n")
                    continue
                }

                if (compare != null) {
                    val row = withContext(Dispatchers.Default) {
                        compare.run(bitmap, entry.getString("app"), config, index)
                    }.put("id", id)
                    if (row.has("error")) errorCount++
                    if (row.optJSONObject("original")?.optBoolean("offer") == true) offerCount++
                    resultsFile.appendText(row.toString() + "\n")
                    onProgress?.invoke(index + 1, entries.size, offerCount, System.currentTimeMillis() - batchStart)
                    continue
                }
                val width = bitmap.width
                val height = bitmap.height
                val ocrStart = System.currentTimeMillis()
                val visionText = runMlKitOcrSafe(recognizer, bitmap)
                val ocrMs = System.currentTimeMillis() - ocrStart

                if (visionText == null) {
                    errorCount++
                    val errRec = JSONObject()
                        .put("index", index)
                        .put("id", id)
                        .put("platform", platform)
                        .put("screenClass", screenClass)
                        .put("screenWidth", width)
                        .put("screenHeight", height)
                        .put("error", "ocr_failed")
                    resultsFile.appendText(errRec.toString() + "\n")
                    continue
                }

                val ocrLinesJson = extractOrderedOcrBoxes(visionText)
                val parseStart = System.currentTimeMillis()
                val parsed: ParsedRideOffer? = AppCaptureRouter.parseActiveScreen(
                    visionText = visionText,
                    bitmap = null,
                    screenWidth = width,
                    screenHeight = height,
                    config = config,
                    preferredAppSource = preferredApp
                )
                val parseMs = System.currentTimeMillis() - parseStart

                var evalMs = 0L
                var decisionName = ""
                var decisionReason = ""
                if (parsed?.isRideOffer == true) {
                    offerCount++
                    val evalStart = System.currentTimeMillis()
                    val eval = evaluator.evaluate(parsed, config)
                    evalMs = System.currentTimeMillis() - evalStart
                    decisionName = eval.decision.name
                    decisionReason = eval.reason
                }

                val totalMs = System.currentTimeMillis() - stepStart
                val durationSec = computeDurationSeconds(parsed)
                val rec = JSONObject()
                    .put("index", index)
                    .put("id", id)
                    .put("platform", platform)
                    .put("screenClass", screenClass)
                    .put("screenWidth", width)
                    .put("screenHeight", height)
                    .put("parsed", parsed != null)
                    .put("appSource", parsed?.appSource ?: "")
                    .put("isRideOffer", parsed?.isRideOffer == true)
                    .put("isContinuePrompt", parsed?.isContinuePrompt == true)
                    .put("isRatingScreen", parsed?.isRatingScreen == true)
                    .put("isCancelledScreen", parsed?.isCancelledScreen == true)
                    .put("isInActiveRide", parsed?.isInActiveRide == true)
                    .put("priceCents", parsed?.ridePrice?.let { (it * 100.0).roundToInt() } ?: JSONObject.NULL)
                    .put("pickupMeters", parsed?.pickupDistanceKm?.let { (it * 1000.0).roundToInt() } ?: JSONObject.NULL)
                    .put("dropoffMeters", parsed?.dropoffDistanceKm?.let { (it * 1000.0).roundToInt() } ?: JSONObject.NULL)
                    .put("totalMeters", parsed?.totalDistanceKm?.let { (it * 1000.0).roundToInt() } ?: JSONObject.NULL)
                    .put("durationSeconds", durationSec ?: JSONObject.NULL)
                    .put("rating", parsed?.passengerRating ?: JSONObject.NULL)
                    .put("pickup", parsed?.pickupAddress ?: "")
                    .put("dropoff", parsed?.dropoffAddress ?: "")
                    .put("hasMultipleStops", parsed?.hasMultipleStops == true)
                    .put("stopsCount", parsed?.stopsCount ?: 0)
                    .put("hasRiskAreaBadge", parsed?.hasRiskAreaBadge == true)
                    .put("decision", decisionName)
                    .put("reason", decisionReason)
                    .put(
                        "timings",
                        JSONObject()
                            .put("decodeMs", decodeMs)
                            .put("ocrMs", ocrMs)
                            .put("parseMs", parseMs)
                            .put("evalMs", evalMs)
                            .put("totalMs", totalMs)
                    )
                    .put("ocrLines", ocrLinesJson)

                resultsFile.appendText(rec.toString() + "\n")
                onProgress?.invoke(index + 1, entries.size, offerCount, System.currentTimeMillis() - batchStart)
            }
        } finally {
            runCatching { recognizer.close() }
        }

        val elapsedMs = System.currentTimeMillis() - batchStart
        isolatedPrefs.edit {
            putLong("last_run_at_ms", System.currentTimeMillis())
            putInt("last_run_total", entries.size)
            putInt("last_run_offers", offerCount)
            putInt("last_run_errors", errorCount)
        }

        doneFile.writeText(
            JSONObject()
                .put("done", true)
                .put("mode", "lab_v2")
                .put("isolatedPrefs", ISOLATED_PREFS_NAME)
                .put("networkEnabled", false)
                .put("aiEnabled", false)
                .put("tapsEnabled", false)
                .put("total", entries.size)
                .put("offers", offerCount)
                .put("errors", errorCount)
                .put("elapsedMs", elapsedMs)
                .toString(2)
        )
        Log.i(TAG, "LabV2 concluido (isolado=$ISOLATED_PREFS_NAME): total=${entries.size}, ofertas=$offerCount, erros=$errorCount, ${elapsedMs}ms")
        return BatchSummary(entries.size, offerCount, errorCount, elapsedMs, resultsFile, doneFile)
    }

    private fun loadManifestEntries(simDir: File): List<JSONObject> {
        val jsonlFile = File(simDir, "manifest_v2.jsonl")
        if (jsonlFile.isFile) {
            return jsonlFile.readLines(Charsets.UTF_8)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
        }
        val jsonFile = File(simDir, "manifest.json")
        if (!jsonFile.isFile) return emptyList()
        val raw = jsonFile.readText(Charsets.UTF_8).trim()
        if (raw.startsWith("[")) {
            val arr = JSONArray(raw)
            return (0 until arr.length()).mapNotNull { idx -> arr.optJSONObject(idx) }
        }
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val arr = obj.optJSONArray("entries") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { idx -> arr.optJSONObject(idx) }
    }

    private fun loadIsolatedConfig(simDir: File): FilterConfig {
        val cfgFile = File(simDir, "lab_v2_config.json")
        if (cfgFile.isFile) {
            runCatching {
                val j = JSONObject(cfgFile.readText(Charsets.UTF_8))
                isolatedPrefs.edit {
                    putBoolean("uber_enabled", j.optBoolean("uberModuleEnabled", true))
                    putBoolean("99_enabled", j.optBoolean("nineNineModuleEnabled", true))
                    putFloat("min_per_km", j.optDouble("minPricePerKm", 1.40).toFloat())
                }
            }
        }
        return FilterConfig(
            isEnabled = true,
            actionsPaused = true,
            autoAcceptInsideArea = false,
            autoRejectEnabled = false,
            autoClickContinueEnabled = false,
            uberModuleEnabled = isolatedPrefs.getBoolean("uber_enabled", true),
            nineNineModuleEnabled = isolatedPrefs.getBoolean("99_enabled", true),
            zonesEnabled = false,
            trafficCheckEnabled = false,
            trafficTimeCheckEnabled = false,
            showRideInfoBannerEnabled = false,
            saveRideScreenshotsEnabled = false,
            minPricePerKm = isolatedPrefs.getFloat("min_per_km", 1.40f).toDouble()
        )
    }

    private fun resolvePreferredApp(platform: String, appFallback: String): String {
        val p = platform.trim().lowercase()
        return when {
            p.startsWith("uber") -> "UBER"
            p.startsWith("99") -> "99"
            appFallback.equals("UBER", ignoreCase = true) -> "UBER"
            appFallback.equals("99", ignoreCase = true) -> "99"
            else -> "99"
        }
    }

    private fun computeDurationSeconds(parsed: ParsedRideOffer?): Int? {
        if (parsed == null) return null
        val pMin = parsed.pickupMinutes
        val dMin = parsed.dropoffMinutes
        val totalMin = when {
            pMin != null && dMin != null -> pMin + dMin
            dMin != null -> dMin
            pMin != null -> pMin
            else -> null
        } ?: return null
        return (totalMin * 60.0).roundToInt()
    }

    private fun extractOrderedOcrBoxes(visionText: Text): JSONArray {
        val ordered = visionText.textBlocks.flatMap { it.lines }
            .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
        val arr = JSONArray()
        for (line in ordered) {
            val b = line.boundingBox ?: continue
            arr.put(
                JSONObject()
                    .put("text", line.text)
                    .put(
                        "rect",
                        JSONArray()
                            .put(b.left)
                            .put(b.top)
                            .put(b.right)
                            .put(b.bottom)
                    )
            )
        }
        return arr
    }

    /**
     * Executa ML Kit OCR e recicla o [Bitmap] exclusivamente dentro de `addOnCompleteListener`,
     * evitando crash nativo por reciclagem prematura em cancelamento de coroutine.
     */
    private suspend fun runMlKitOcrSafe(
        recognizer: com.google.mlkit.vision.text.TextRecognizer,
        bitmap: Bitmap
    ): Text? = suspendCancellableCoroutine { cont ->
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            .addOnFailureListener { err ->
                Log.w(TAG, "ML Kit OCR falhou no LabV2: ${err.message}")
                if (cont.isActive) cont.resume(null)
            }
            .addOnCompleteListener {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
    }

    companion object {
        private const val TAG = "LabV2Runner"
        const val ISOLATED_PREFS_NAME = "ligeirinho_lab_v2_isolated"
    }
}
