package com.ligeirinho.filtrocorridas.sim

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AddressParts
import com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.engine.HeartPromptPolicy
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.model.RunState
import com.ligeirinho.filtrocorridas.overlay.OverlayManager
import com.ligeirinho.filtrocorridas.overlay.RideCardBuilder
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.service.DriverLocationProvider
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import com.ligeirinho.filtrocorridas.util.PT_BR
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Simulador Ao Vivo (APENAS DEBUG — nunca compilado no APK release):
 * Exibe prints reais de corridas na tela inteira, executa o pipeline REAL do Ligeirinho
 * (ML Kit OCR + AppCaptureRouter + BitmapDetector + AreaEvaluator + TrafficCheck +
 * RideLedgerTracker + HeartPromptPolicy + OverlayManager) e desenha o ponto exato do toque.
 */
class LiveSimulatorActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var imageView: ImageView
    private lateinit var reticleView: TapReticleView
    private lateinit var hudView: TextView

    private lateinit var configRepository: ConfigRepository
    private lateinit var evaluator: AreaEvaluator
    private lateinit var overlayManager: OverlayManager
    private lateinit var ledger: RideLedgerTracker
    private val heartPolicy = HeartPromptPolicy()
    private val textRecognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private val simStore = InMemoryLedgerStore()
    private val simLogs = mutableListOf<String>()
    private val activeDropoffCoords = HashMap<String, Pair<String, Pair<Double, Double>>>()
    private val awsReplayHits = HashMap<String, List<RemoteGeoHit>>()
    private var liveBackendUrl: String = ""
    private var liveAdminToken: String = ""

    private var simDir: File = File("")
    private var manifest: JSONArray = JSONArray()
    private var simClockMs: Long = 1_764_871_200_000L // base timestamp
    private var lastActiveRideAt: Long = 0L

    private val stepReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_STEP -> {
                    val idx = intent.getIntExtra("index", -1)
                    if (idx in 0 until manifest.length()) {
                        scope.launch { runStep(idx, manifest.getJSONObject(idx)) }
                    } else {
                        Log.w(TAG, "SIM_STEP index fora do intervalo: $idx / ${manifest.length()}")
                    }
                }
                ACTION_AUDIT_ALL -> {
                    scope.launch { runAuditAll() }
                }
                ACTION_LAB_V2 -> {
                    val overrideDir = intent.getStringExtra("sim_dir")?.takeIf { it.isNotBlank() }?.let(::File) ?: simDir
                    scope.launch { runLabV2Batch(overrideDir) }
                }
                ACTION_FINISH -> {
                    if (::overlayManager.isInitialized) {
                        overlayManager.hideBanner()
                        overlayManager.hideHeartPrompt()
                    }
                    if (::ledger.isInitialized) {
                        writeFinalSummary()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        imageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        reticleView = TapReticleView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        hudView = TextView(this).apply {
            setBackgroundColor(Color.argb(210, 12, 18, 28))
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setPadding(24, 12, 24, 18)
            text = "SIMULADOR AO VIVO • inicializando..."
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        root.addView(imageView)
        root.addView(reticleView)
        root.addView(hudView)
        setContentView(root)

        val dirExtra = intent.getStringExtra("sim_dir")
        simDir = if (!dirExtra.isNullOrBlank()) File(dirExtra) else File(getExternalFilesDir(null), "sim")
        File(simDir, "out").mkdirs()

        // Modo Laboratorio v2 isolado: NAO toca uber_area_filter_prefs, NAO carrega backend/IA, NAO grava historico
        if (intent.getBooleanExtra("lab_v2", false)) {
            val labFilter = IntentFilter().apply {
                addAction(ACTION_LAB_V2)
                addAction(ACTION_FINISH)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(stepReceiver, labFilter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(stepReceiver, labFilter)
            }
            hudView.text = "LAB V2 ISOLADO • pronto (${LabV2Runner.ISOLATED_PREFS_NAME})"
            File(simDir, "out/ready.json").writeText(
                JSONObject()
                    .put("ready", true)
                    .put("mode", "lab_v2")
                    .put("isolatedPrefs", LabV2Runner.ISOLATED_PREFS_NAME)
                    .put("networkEnabled", false)
                    .toString(2)
            )
            if (intent.getBooleanExtra("auto_run", false)) {
                scope.launch { runLabV2Batch(simDir) }
            }
            return
        }

        configRepository = ConfigRepository(applicationContext)
        overlayManager = OverlayManager(this)
        // Prévia sem fotos, localização, conta ou serviço de acessibilidade.
        val preview = intent.getStringExtra("preview_card")
        if (preview != null) {
            val decision = Decision.entries.firstOrNull { it.name == preview } ?: Decision.OUTSIDE_AREA
            val sample = com.ligeirinho.filtrocorridas.ui.previewRideCard(
                FilterConfig().withInitialActions(false), decision, trafficHeavy = preview == "TRAFFIC"
            )
            hudView.text = "PRÉVIA · DADOS FICTÍCIOS"
            overlayManager.showRideCard(sample.copy(autoHideMs = 15000L))
            return
        }
        ledger = RideLedgerTracker(simStore) { line ->
            simLogs.add(line)
            Log.i(TAG, line)
        }

        // 1) Importa zonas + indice de ruas + configuracoes reais do usuario (zones.json.gz)
        importZonesBackup(File(simDir, "zones.json.gz"))

        // 2) Carrega manifest, backend admin opcional (para chamar IBGE/AWS/Gemini AO VIVO!) e tabela replay
        loadLiveBackendConfig(File(simDir, "live_backend.json"))
        loadAwsReplayTable(File(simDir, "aws_replay.json"))
        val manifestFile = File(simDir, "manifest.json")
        if (manifestFile.exists()) {
            manifest = JSONArray(manifestFile.readText())
        }

        evaluator = AreaEvaluator(applicationContext).apply {
            remoteGeocoder = { query, nearLat, nearLng ->
                if (liveBackendUrl.isNotBlank() && liveAdminToken.isNotBlank()) {
                    withContext(Dispatchers.IO) { callAdminGeocode(query, nearLat, nearLng, mode = "address") } ?: lookupAwsReplay(query)
                } else {
                    lookupAwsReplay(query)
                }
            }
            remotePoiGeocoder = { query, nearLat, nearLng ->
                if (liveBackendUrl.isNotBlank() && liveAdminToken.isNotBlank()) {
                    withContext(Dispatchers.IO) { callAdminGeocode(query, nearLat, nearLng, mode = "poi") } ?: lookupAwsReplay(query)
                } else {
                    lookupAwsReplay(query)
                }
            }
            remoteLog = { line ->
                simLogs.add(line)
                Log.i(TAG, line)
            }
        }

        val filter = IntentFilter().apply {
            addAction(ACTION_STEP)
            addAction(ACTION_AUDIT_ALL)
            addAction(ACTION_LAB_V2)
            addAction(ACTION_FINISH)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stepReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(stepReceiver, filter)
        }

        val cfg = configRepository.load()
        hudView.text = "SIM PRONTO • ${manifest.length()} cenas • ${cfg.mapZones.size} zonas • ${cfg.streetIndex.size} índices"
        File(simDir, "out/ready.json").writeText(
            JSONObject()
                .put("ready", true)
                .put("steps", manifest.length())
                .put("zones", cfg.mapZones.size)
                .put("streetIndexes", cfg.streetIndex.size)
                .put("minHourly", cfg.minHourlyRate)
                .put("useNetHourly", cfg.useNetHourlyRate)
                .put("maxPickupKm", cfg.maxPickupDistanceKm)
                .toString(2)
        )
        Log.i(TAG, "SIMULADOR PRONTO: ${manifest.length()} cenas, ${cfg.mapZones.size} zonas")
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(stepReceiver) }
        if (::overlayManager.isInitialized) {
            overlayManager.hideBanner()
            overlayManager.hideHeartPrompt()
        }
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runLabV2Batch(targetDir: File) {
        hudView.text = "LAB V2 ISOLADO • executando lote offline..."
        val runner = LabV2Runner(applicationContext)
        val summary = runner.runBatch(targetDir) { done, total, offers, elapsedMs ->
            if (done % 5 == 0 || done == total) {
                hudView.text = "LAB V2 $done/$total • ofertas=$offers • ${elapsedMs / 1000}s (isolado)"
            }
        }
        hudView.text = "LAB V2 CONCLUÍDO • ${summary.total} cenas • ofertas=${summary.offers} • erros=${summary.errors}"
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctrl ->
                ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    private fun importZonesBackup(gzFile: File) {
        if (!gzFile.exists()) {
            Log.w(TAG, "zones.json.gz nao encontrado em ${gzFile.absolutePath}")
            return
        }
        try {
            val raw = GZIPInputStream(FileInputStream(gzFile)).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(raw)
            val prefs = applicationContext.getSharedPreferences("uber_area_filter_prefs", Context.MODE_PRIVATE)
            val zoneKeys = listOf("map_zones_json", "polygon_points", "zone_street_index_json", "trusted_streets", "blocked_places_json")
            prefs.edit {
                for (k in zoneKeys) {
                    if (json.has(k)) putString(k, json.getString(k))
                }
                json.optJSONObject("settings_json")?.let { settings ->
                    for (k in settings.keys()) {
                        if (k in zoneKeys || k == "ride_history_json" || k == "favorite_rides_json") continue
                        val e = settings.optJSONObject(k) ?: continue
                        when (e.optString("t")) {
                            "b" -> putBoolean(k, e.optBoolean("v"))
                            "i" -> putInt(k, e.optInt("v"))
                            "l" -> putLong(k, e.optLong("v"))
                            "f" -> putFloat(k, e.optDouble("v").toFloat())
                            "s" -> putString(k, e.optString("v"))
                            "ss" -> {
                                val arr = e.optJSONArray("v")
                                if (arr != null) {
                                    putStringSet(k, (0 until arr.length()).map { arr.optString(it) }.toSet())
                                }
                            }
                        }
                    }
                }
                // Garante modo ON, banner visivel e captura 99 + Uber ligada para a simulacao
                putBoolean("enabled", true)
                putBoolean("actions_paused", false)
                putBoolean("mod_99_enabled", true)
                putBoolean("mod_uber_enabled", true)
                putBoolean("show_ride_info_banner", true)
                putBoolean("auto_accept_inside", true)
                putBoolean("auto_reject", true)
                putInt("banner_auto_hide_seconds", 12)
            }
            ConfigRepository.invalidateCache()
            Log.i(TAG, "Backup real do usuario importado com sucesso!")
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao importar zones.json.gz", e)
        }
    }

    private fun loadLiveBackendConfig(file: File) {
        if (!file.exists()) return
        runCatching {
            val obj = JSONObject(file.readText())
            liveBackendUrl = obj.optString("baseUrl").trim().trimEnd('/')
            liveAdminToken = obj.optString("adminToken").trim()
            if (liveBackendUrl.isNotBlank() && liveAdminToken.isNotBlank()) {
                Log.i(TAG, "Backend AO VIVO configurado: $liveBackendUrl")
            }
        }
    }

    private fun loadAwsReplayTable(file: File) {
        if (!file.exists()) return
        try {
            val obj = JSONObject(file.readText())
            for (key in obj.keys()) {
                val arr = obj.optJSONArray(key) ?: continue
                val list = mutableListOf<RemoteGeoHit>()
                for (i in 0 until arr.length()) {
                    val h = arr.getJSONObject(i)
                    list += RemoteGeoHit(
                        lat = h.getDouble("lat"),
                        lng = h.getDouble("lng"),
                        street = h.optString("street").ifBlank { null },
                        number = h.optString("number").ifBlank { null },
                        district = h.optString("district").ifBlank { null },
                        subDistrict = h.optString("subDistrict").ifBlank { null },
                        locality = h.optString("locality").ifBlank { "Rio de Janeiro" },
                        region = h.optString("region").ifBlank { "RJ" },
                        placeType = h.optString("placeType").ifBlank { "PointAddress" },
                        title = h.optString("title").ifBlank { null },
                        source = h.optString("source").ifBlank { null }
                    )
                }
                awsReplayHits[TextNormalizer.normalize(key)] = list
            }
            Log.i(TAG, "Tabela AWS replay carregada: ${awsReplayHits.size} endereços")
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao carregar aws_replay.json", e)
        }
    }

    private fun lookupAwsReplay(query: String): List<RemoteGeoHit> {
        val norm = TextNormalizer.normalize(query)
        awsReplayHits[norm]?.let { return it }
        return awsReplayHits.entries.firstOrNull { (k, _) ->
            norm.contains(k) || k.contains(norm)
        }?.value ?: emptyList()
    }

    private suspend fun runStep(index: Int, step: JSONObject) {
        val startedAt = System.currentTimeMillis()
        val id = step.optString("id", "step_$index")
        val label = step.optString("label", id)
        val kind = step.optString("kind", "offer")
        val deltaSec = step.optLong("deltaSec", 15L)
        simClockMs += deltaSec * 1000L
        val simNow = simClockMs

        // Limpa sobreposicoes anteriores antes de exibir a nova cena
        overlayManager.hideBanner()
        overlayManager.hideHeartPrompt()
        reticleView.clear()

        val imgFile = File(simDir, step.getString("image"))
        val bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(imgFile.absolutePath) }
        if (bitmap == null) {
            writeStepResult(index, JSONObject().put("id", id).put("error", "bitmap_not_found: ${imgFile.absolutePath}"))
            return
        }
        imageView.setImageBitmap(bitmap)

        val loadedCfg = configRepository.load()
        val config = loadedCfg.copy(
            isEnabled = true,
            actionsPaused = false,
            autoAcceptInsideArea = true,
            autoRejectEnabled = true,
            rejectUncertainLocation = step.optBoolean("rejectUncertainLocation", loadedCfg.rejectUncertainLocation),
            showRideInfoBannerEnabled = true,
            bannerAutoHideSeconds = 12
        )

        // 1) REAL ML Kit OCR no bitmap exibido!
        val ocrStart = System.currentTimeMillis()
        val visionText = runMlKitOcr(bitmap)
        val ocrMs = System.currentTimeMillis() - ocrStart

        // 2) REAL AppCaptureRouter (NineNineCaptureModule + NineNineBitmapDetector)!
        val preferredApp = step.optString("app", "99")
        val rawParsed = AppCaptureRouter.parseActiveScreen(
            visionText = visionText,
            bitmap = bitmap,
            screenWidth = bitmap.width,
            screenHeight = bitmap.height,
            config = config,
            preferredAppSource = preferredApp
        )

        // 2b) REAL AiAddressOrganizer -> Gemini 3.5 Flash-Lite AO VIVO quando disparar!
        var aiRescueApplied = false
        var aiRescueReasons = emptyList<String>()
        var aiRescueLatencyMs = 0L
        val parsed = if (rawParsed?.isRideOffer == true) {
            val orderedTexts = visionText.textBlocks.flatMap { it.lines }
                .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
                .map { it.text }
            val cardLines = AiAddressOrganizer.extractCardLinesForAi(orderedTexts, rawParsed)
            val check = AiAddressOrganizer.inspect(rawParsed, cardLines)
            aiRescueReasons = check.reasons
            if (check.needed && liveBackendUrl.isNotBlank() && liveAdminToken.isNotBlank()) {
                val aiResp = withContext(Dispatchers.IO) {
                    callAdminAiParse("$liveBackendUrl/admin/api/ai-parse", liveAdminToken, rawParsed.appSource, cardLines)
                }
                val rawAi = aiResp.first
                if (rawAi != null) {
                    aiRescueLatencyMs = rawAi.latencyMs
                    val validated = AiAddressOrganizer.validateAgainstRawOcr(rawAi, cardLines)
                    val merged = AiAddressOrganizer.applyValidatedResult(rawParsed, validated)
                    aiRescueApplied = merged.pickupAddress != rawParsed.pickupAddress || merged.dropoffAddress != rawParsed.dropoffAddress
                    merged
                } else {
                    rawParsed
                }
            } else {
                rawParsed
            }
        } else {
            rawParsed
        }

        val out = JSONObject()
            .put("index", index)
            .put("id", id)
            .put("label", label)
            .put("kind", kind)
            .put("ocrMs", ocrMs)
            .put("bitmapSize", "${bitmap.width}x${bitmap.height}")
            .put("ocrLines", visionText.textBlocks.flatMap { it.lines }.size)

        if (parsed == null) {
            out.put("parsed", false)
            hudView.text = "#${index + 1}/${manifest.length()} $label • NÃO RECONHECIDO (${ocrMs}ms)"
            writeStepResult(index, out)
            return
        }

        // 3) REAL RideLedgerTracker + HeartPromptPolicy!
        ledger.onScreen(parsed, simNow)
        if (parsed.isInActiveRide) {
            lastActiveRideAt = simNow
        } else if ((parsed.isRatingScreen || parsed.isCancelledScreen || parsed.isIdleHomeScreen) && !ledger.hasOpenRide(parsed.appSource)) {
            lastActiveRideAt = 0L
            activeDropoffCoords.remove(parsed.appSource)
        }

        val screenType = when {
            parsed.isRideOffer -> "OFERTA"
            parsed.isCancelledScreen && parsed.isContinuePrompt -> "CANCELADA+CONFIRMAR"
            parsed.isRatingScreen -> "AVALIACAO"
            parsed.isCancelledScreen -> "CANCELADA"
            parsed.isContinuePrompt -> "CONTINUAR"
            parsed.isInActiveRide -> "EM_VIAGEM"
            parsed.isIdleHomeScreen -> "TELA_LIVRE"
            else -> "OUTRA"
        }

        out.put("parsed", true)
            .put("screenType", screenType)
            .put("isContinuePrompt", parsed.isContinuePrompt)
            .put("isCancelledScreen", parsed.isCancelledScreen)
            .put("app", parsed.appSource)
            .put("price", parsed.ridePrice ?: JSONObject.NULL)
            .put("hourly", parsed.hourlyRate ?: JSONObject.NULL)
            .put("pickupKm", parsed.pickupDistanceKm ?: JSONObject.NULL)
            .put("totalKm", parsed.totalDistanceKm ?: JSONObject.NULL)
            .put("rating", parsed.passengerRating ?: JSONObject.NULL)
            .put("pickup", parsed.pickupAddress ?: "")
            .put("dropoff", parsed.dropoffAddress ?: "")
            .put("ratingPassenger", parsed.ratingPassengerName ?: "")
            .put("acceptTap", parsed.acceptTapPoint?.let { "${it.first.roundToInt()}x${it.second.roundToInt()}" } ?: "")
            .put("rejectTap", parsed.rejectTapPoint?.let { "${it.first.roundToInt()}x${it.second.roundToInt()}" } ?: "")
            .put("continueTap", parsed.continueTapPoint?.let { "${it.first.roundToInt()}x${it.second.roundToInt()}" } ?: "")

        // Caso A: Tela de Avaliacao -> mostra ❤️ Favoritar usando corrida concluida (Bug 3!)
        if (parsed.isRatingScreen) {
            val heartAction = heartPolicy.onScreenParsed(parsed, simNow)
            val fav = ledger.lastCompletedFavoriteCandidate(parsed.appSource, simNow)
                ?: configRepository.getLastCandidateForFavorite()
            val summary = fav?.let {
                "⏰ ${it.timeFormatted} • ${it.pickupAddress.take(24)} ➔ ${it.dropoffAddress.take(24)}"
            } ?: "Salvar rota nos Favoritos"
            overlayManager.showHeartFavoritePrompt(
                rideSummary = summary,
                passengerName = parsed.ratingPassengerName,
                autoHideMs = 15_000L,
                onSaveFavorite = {},
                onMarkProblem = {}
            )
            out.put("heartAction", heartAction.name)
            out.put("favoriteSummary", summary)
            out.put("favoritePickup", fav?.pickupAddress ?: "")
            out.put("favoriteDropoff", fav?.dropoffAddress ?: "")
            hudView.text = "#${index + 1}/${manifest.length()} AVALIAÇÃO (${parsed.ratingPassengerName ?: "?"}) • ❤ $summary"
            delay(320L)
            writeStepResult(index, out)
            return
        }

        // Caso B: Aviso de Continuar / Cancelada com botao Confirm/Confirmar/Continuar conectado!
        if (parsed.isContinuePrompt && !parsed.isRideOffer) {
            heartPolicy.onScreenParsed(parsed, simNow)
            val tap = parsed.continueTapPoint
            if (tap != null && imageView.width > 0 && imageView.height > 0) {
                val sx = tap.first * imageView.width / bitmap.width.toFloat()
                val sy = tap.second * imageView.height / bitmap.height.toFloat()
                reticleView.setTarget(
                    PointF(sx, sy),
                    Color.parseColor("#38BDF8"),
                    if (parsed.isCancelledScreen) "TOQUE: CONFIRMAR (CANCELADA)" else "TOQUE: CONTINUAR"
                )
            }
            val earningsTotal = simStore.doneAmount()
            val ridesCount = simStore.rows.size
            val doneCount = simStore.doneCount()
            out.put("action", "AUTO_CLICK_CONTINUE")
                .put("openRides", ledger.openCount(parsed.appSource))
                .put("ledgerTotalRides", ridesCount)
                .put("ledgerDoneRides", doneCount)
                .put("ledgerEarnings", earningsTotal)
            hudView.text = String.format(
                PT_BR,
                "#%d/%d %s • %s → AUTO_CLICK_CONTINUE • abertas=%d",
                index + 1, manifest.length(), label.take(24), screenType, ledger.openCount(parsed.appSource)
            )
            delay(320L)
            writeStepResult(index, out)
            return
        }

        // Caso B2: Outras telas de ciclo (EM_VIAGEM, TELA_LIVRE, CANCELADA sem botao)
        if (!parsed.isRideOffer) {
            heartPolicy.onScreenParsed(parsed, simNow)
            val earningsTotal = simStore.doneAmount()
            val ridesCount = simStore.rows.size
            val doneCount = simStore.doneCount()
            out.put("openRides", ledger.openCount(parsed.appSource))
            out.put("ledgerTotalRides", ridesCount)
            out.put("ledgerDoneRides", doneCount)
            out.put("ledgerEarnings", earningsTotal)
            hudView.text = String.format(
                PT_BR,
                "#%d/%d %s • %s • abertas=%d • Ganhos: R$ %.2f (%d/%d)",
                index + 1, manifest.length(), label, screenType, ledger.openCount(parsed.appSource),
                earningsTotal, doneCount, ridesCount
            )
            delay(250L)
            writeStepResult(index, out)
            return
        }

        // Caso C: OFERTA DE CORRIDA -> GPS real + AreaEvaluator + TrafficCheck + OverlayManager + Reticle!
        val liveFix = runCatching { DriverLocationProvider.current(applicationContext) }.getOrNull()
        val hasStepGps = step.has("driverLat") && step.has("driverLng")
        val driverFix = if (hasStepGps) {
            DriverFix(step.getDouble("driverLat"), step.getDouble("driverLng"), 5.0, 500L)
        } else {
            liveFix
        }
        val inActiveRide = step.optBoolean("inActiveRide", ledger.hasOpenRide(parsed.appSource) || (lastActiveRideAt > 0L && simNow - lastActiveRideAt <= 90_000L))
        val evalFix = if (!inActiveRide) driverFix else null
        val herePoint = driverFix?.let { it.lat to it.lng }

        val evalStart = System.currentTimeMillis()
        val remoteLogStart = simLogs.size
        val ruleConfig = if (parsed.isNegotiable) config.forNegotiation() else config
        val decided = evaluator.evaluate(parsed, ruleConfig, evalFix, inActiveRide, herePoint)
        val evalMs = System.currentTimeMillis() - evalStart
        val stepRemoteLogs = if (simLogs.size > remoteLogStart) simLogs.subList(remoteLogStart, simLogs.size).toList() else emptyList()

        val priceFmt = parsed.ridePrice?.let { String.format(PT_BR, "R$ %.2f", it) } ?: ""
        val kmFmt = parsed.pricePerKm?.let { String.format(PT_BR, "R$ %.2f/km", it) } ?: ""
        val totKmFmt = parsed.totalDistanceKm?.let { String.format(PT_BR, "%.1f km", it) } ?: ""
        val ratingFmt = parsed.passengerRating?.let { String.format(PT_BR, "★ %.2f", it) }
            ?: if (parsed.isNewPassenger) "★ Novo" else ""
        val fuelEstimate = FuelCalculator.estimate(parsed, config)
        val rawHrFmt = parsed.hourlyRate?.let { String.format(PT_BR, "R$ %.0f/h", it) } ?: ""
        val hrFmt: String = if (config.useNetHourlyRate && !fuelEstimate?.netHourlyText.isNullOrBlank()) {
            fuelEstimate.netHourlyText.orEmpty()
        } else {
            rawHrFmt
        }
        val profitLabel = fuelEstimate?.profitText
        val secondaryList = listOf(kmFmt, totKmFmt, ratingFmt).filter { it.isNotEmpty() }
        val baseStructured = RideCardBuilder.fromEvaluation(parsed, ruleConfig, decided)

        // Salva candidato no historico (como UberAccessibilityService faz — testa Bug 3 depois!)
        configRepository.addRideHistory(
            RideHistoryItem(
                id = simNow,
                timeFormatted = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(simNow)),
                pickupAddress = "${parsed.appSource}: ${parsed.pickupAddress.orEmpty()}",
                dropoffAddress = parsed.dropoffAddress.orEmpty(),
                priceText = priceFmt,
                pricePerKmText = kmFmt,
                hourlyRateText = hrFmt,
                ratingText = ratingFmt,
                isInsideArea = decided.decision == Decision.INSIDE_AREA || decided.decision == Decision.INTER_ZONE,
                reason = decided.reason
            )
        )
        ledger.onOfferEvaluated(parsed, decided.decision.name, fuelEstimate?.cost, simNow)

        // TrafficCheck REAL (espelho exato de UberAccessibilityService: roda em INSIDE/INTER_ZONE E TAMBEM ANTES DE UNCERTAIN!)
        var trafficVerdict: TrafficCheck.Verdict? = null
        var liveRoute: TrafficCheck.Route? = null
        var trafficOriginMode = "none"
        var uncertainRouteAction = ""
        val isUncertainRoutable = decided.decision == Decision.UNCERTAIN &&
            !config.rejectUncertainLocation &&
            TrafficCheck.shouldCheck(parsed, ruleConfig, beforeAutoAccept = true) &&
            TrafficCheck.hasRoutableAddresses(parsed, decided)
        val isApprovedForTraffic = (decided.decision == Decision.INSIDE_AREA || decided.decision == Decision.INTER_ZONE) &&
            TrafficCheck.shouldCheck(parsed, ruleConfig, beforeAutoAccept = true)
        val hasLiveTraffic = liveBackendUrl.isNotBlank() && liveAdminToken.isNotBlank()
        val wantsTraffic = (isApprovedForTraffic || isUncertainRoutable) && (hasLiveTraffic || step.has("trafficMinutes"))
        if (wantsTraffic) {
            val activeOrigin = if (inActiveRide) resolveActiveOrigin(parsed.appSource, ruleConfig) else null
            val skipPin = inActiveRide && activeOrigin == null
            trafficOriginMode = when {
                !inActiveRide -> "gps_driver"
                activeOrigin != null -> "active_dropoff"
                else -> "skip_pin_in_ride"
            }
            val originPt = activeOrigin ?: herePoint
            val pickCandidates = decided.pickupCoords.ifEmpty {
                parsed.pickupAddress?.let { a -> runCatching { evaluator.pointCandidatesOf(a, ruleConfig) }.getOrNull() }.orEmpty()
            }
            val pickPt = pickCandidates.firstOrNull()
                ?: if (step.has("pickLat") && step.has("pickLng")) step.getDouble("pickLat") to step.getDouble("pickLng") else null
            val dropCandidates = decided.dropoffCoords.ifEmpty {
                listOfNotNull(decided.dropoffCoord).ifEmpty {
                    parsed.dropoffAddress?.let { a -> runCatching { evaluator.pointCandidatesOf(a, ruleConfig) }.getOrNull() }.orEmpty()
                }
            }
            val dropPt = dropCandidates.firstOrNull()
                ?: if (step.has("dropLat") && step.has("dropLng")) step.getDouble("dropLat") to step.getDouble("dropLng") else null
            val straightKm = if (originPt != null && pickPt != null) {
                AreaEvaluator.haversineKm(originPt.first, originPt.second, pickPt.first, pickPt.second)
            } else null
            val dropStraightKm = if (pickPt != null && dropPt != null) {
                AreaEvaluator.haversineKm(pickPt.first, pickPt.second, dropPt.first, dropPt.second)
            } else null
            val effPickApprox = decided.pickupCoordApprox || (decided.pickupCoords.isEmpty() && parsed.pickupAddress?.let { a ->
                val p = AddressParser.parse(a); !p.hasNumber && p.poi.isNullOrBlank()
            } == true)
            val effDropApprox = decided.dropoffCoordApprox || (decided.dropoffCoords.isEmpty() && decided.dropoffCoord == null && parsed.dropoffAddress?.let { a ->
                val p = AddressParser.parse(a); !p.hasNumber && p.poi.isNullOrBlank()
            } == true)

            if (hasLiveTraffic && originPt != null && pickPt != null && dropPt != null) {
                liveRoute = withContext(Dispatchers.IO) { callAdminTraffic(originPt, pickPt, dropPt) }
                val lr = liveRoute
                if (lr != null) {
                    var firstVerdict = TrafficCheck.judge(
                        offer = parsed,
                        trafficMinutes = lr.minutes,
                        config = ruleConfig,
                        pickupKm = lr.pickupKm,
                        rideKm = lr.rideKm,
                        pickupStraightKm = straightKm,
                        pickupPath = lr.pickupPath,
                        ridePath = lr.ridePath,
                        driverPoint = originPt,
                        skipPickupPinCheck = skipPin,
                        dropoffStraightKm = dropStraightKm,
                        pickupApprox = effPickApprox,
                        dropoffApprox = effDropApprox
                    )
                    // Espelho exato de UberAccessibilityService: testa embarque/destino em barreira (BRT, passarela, trem, Av. Brasil)
                    var activePickPt: Pair<Double, Double> = pickPt
                    var activeRoute: TrafficCheck.Route = lr
                    if (TrafficCheck.shouldRetryPickupBarrier(parsed, firstVerdict, activeRoute.pickupKm, activeRoute.rideKm, skipPin)) {
                        val pickCands = buildList<Pair<String, Pair<Double, Double>>> {
                            pickCandidates.drop(1)
                                .filter { c ->
                                    val d = AreaEvaluator.haversineKm(c.first, c.second, activePickPt.first, activePickPt.second)
                                    d in 0.012..0.40 && !TrafficCheck.isInProhibitedZone(c, ruleConfig)
                                }
                                .take(2)
                                .forEachIndexed { i, c -> add("pino${i + 2}" to c) }
                            val refPt = if (skipPin) dropPt else originPt
                            TrafficCheck.barrierSideProbes(refPt, activePickPt, 65.0)
                                .filter { (_, pt) -> !TrafficCheck.isInProhibitedZone(pt, ruleConfig) }
                                .forEach { add(it) }
                        }.take(4)
                        if (pickCands.isNotEmpty()) {
                            val probed = coroutineScope {
                                pickCands.map { (tag, candPt) ->
                                    async(Dispatchers.IO) { Triple(tag, candPt, callAdminTraffic(originPt, candPt, dropPt)) }
                                }.awaitAll()
                            }
                            val cardPick = parsed.pickupDistanceKm
                            val cardRide = parsed.dropoffDistanceKm
                            var bestTag: String? = null
                            var bestPt = activePickPt
                            var bestRt = activeRoute
                            var bestVerdict = firstVerdict
                            var bestErr = Double.MAX_VALUE
                            for ((tag, candPt, altRt) in probed) {
                                if (altRt == null) continue
                                if (!TrafficCheck.isBetterPickupRetry(
                                        cardPick, cardRide, activeRoute.pickupKm, activeRoute.rideKm,
                                        altRt.pickupKm, altRt.rideKm, skipPin
                                    )
                                ) continue
                                val altPickStraight = AreaEvaluator.haversineKm(originPt.first, originPt.second, candPt.first, candPt.second)
                                val altDropStraight = AreaEvaluator.haversineKm(candPt.first, candPt.second, dropPt.first, dropPt.second)
                                val altVerdict = TrafficCheck.judge(
                                    offer = parsed,
                                    trafficMinutes = altRt.minutes,
                                    config = ruleConfig,
                                    pickupKm = altRt.pickupKm,
                                    rideKm = altRt.rideKm,
                                    pickupStraightKm = altPickStraight,
                                    pickupPath = altRt.pickupPath,
                                    ridePath = altRt.ridePath,
                                    driverPoint = originPt,
                                    skipPickupPinCheck = skipPin,
                                    dropoffStraightKm = altDropStraight,
                                    pickupApprox = effPickApprox,
                                    dropoffApprox = effDropApprox
                                )
                                val err = (if (skipPin || cardPick == null || altRt.pickupKm == null) 0.0 else kotlin.math.abs(altRt.pickupKm - cardPick)) +
                                    (if (cardRide == null || altRt.rideKm == null) 0.0 else kotlin.math.abs(altRt.rideKm - cardRide))
                                val betterPass = altVerdict.passes && !bestVerdict.passes
                                val samePassBetterErr = (altVerdict.passes == bestVerdict.passes || bestTag == null) && err < bestErr
                                if (bestTag == null || betterPass || samePassBetterErr) {
                                    bestTag = tag
                                    bestPt = candPt
                                    bestRt = altRt
                                    bestVerdict = altVerdict
                                    bestErr = err
                                }
                            }
                            if (bestTag != null) {
                                simLogs.add("[TRANSITO] embarque em barreira ($bestTag): busca ${String.format(Locale.US, "%.2f", activeRoute.pickupKm ?: -1.0)}->${String.format(Locale.US, "%.2f", bestRt.pickupKm ?: -1.0)} km, corrida ${String.format(Locale.US, "%.2f", activeRoute.rideKm ?: -1.0)}->${String.format(Locale.US, "%.2f", bestRt.rideKm ?: -1.0)} km")
                                activePickPt = bestPt
                                activeRoute = bestRt
                                liveRoute = bestRt
                                firstVerdict = bestVerdict
                            }
                        }
                    }
                    val cardDropKm = parsed.dropoffDistanceKm
                    val firstRideKm = activeRoute.rideKm
                    if (cardDropKm != null && firstRideKm != null && TrafficCheck.shouldRetryDropoffPin(parsed, firstVerdict, firstRideKm)) {
                        val dropCands = buildList<Pair<String, Pair<Double, Double>>> {
                            dropCandidates.drop(1)
                                .filter { c ->
                                    val d = AreaEvaluator.haversineKm(c.first, c.second, dropPt.first, dropPt.second)
                                    d in 0.012..0.40 && !TrafficCheck.isInProhibitedZone(c, ruleConfig)
                                }
                                .take(2)
                                .forEachIndexed { i, c -> add("pino${i + 2}" to c) }
                            if (TrafficCheck.isBarrierAddress(parsed.dropoffAddress)) {
                                TrafficCheck.barrierSideProbes(activePickPt, dropPt, 65.0)
                                    .filter { (_, pt) -> !TrafficCheck.isInProhibitedZone(pt, ruleConfig) }
                                    .forEach { add(it) }
                            }
                        }.take(4)
                        if (dropCands.isNotEmpty()) {
                            val probed = coroutineScope {
                                dropCands.map { (tag, candPt) ->
                                    async(Dispatchers.IO) { Triple(tag, candPt, callAdminTraffic(originPt, activePickPt, candPt)) }
                                }.awaitAll()
                            }
                            var bestTag: String? = null
                            var bestVerdict = firstVerdict
                            var bestRt = activeRoute
                            var bestRideKm: Double = firstRideKm
                            var bestErr = kotlin.math.abs(firstRideKm - cardDropKm)
                            for ((tag, candPt, altRt) in probed) {
                                val altRide = altRt?.rideKm ?: continue
                                if (!TrafficCheck.isBetterDropoffRetry(cardDropKm, firstRideKm, altRide)) continue
                                val altPickStraight = AreaEvaluator.haversineKm(originPt.first, originPt.second, activePickPt.first, activePickPt.second)
                                val altDropStraight = AreaEvaluator.haversineKm(activePickPt.first, activePickPt.second, candPt.first, candPt.second)
                                val altVerdict = TrafficCheck.judge(
                                    offer = parsed,
                                    trafficMinutes = altRt.minutes,
                                    config = ruleConfig,
                                    pickupKm = altRt.pickupKm,
                                    rideKm = altRt.rideKm,
                                    pickupStraightKm = altPickStraight,
                                    pickupPath = altRt.pickupPath,
                                    ridePath = altRt.ridePath,
                                    driverPoint = originPt,
                                    skipPickupPinCheck = skipPin,
                                    dropoffStraightKm = altDropStraight,
                                    pickupApprox = effPickApprox,
                                    dropoffApprox = effDropApprox
                                )
                                val err = kotlin.math.abs(altRide - cardDropKm)
                                val betterPass = altVerdict.passes && !bestVerdict.passes
                                val samePassBetterErr = (altVerdict.passes == bestVerdict.passes || bestTag == null) && err < bestErr
                                if (bestTag == null || betterPass || samePassBetterErr) {
                                    bestTag = tag
                                    bestVerdict = altVerdict
                                    bestRt = altRt
                                    bestRideKm = altRide
                                    bestErr = err
                                }
                            }
                            if (bestTag != null) {
                                firstVerdict = bestVerdict
                                liveRoute = bestRt
                                simLogs.add("[TRANSITO] destino em barreira ($bestTag): ${String.format(Locale.US, "%.2f", firstRideKm)}->${String.format(Locale.US, "%.2f", bestRideKm)} km (card ${String.format(Locale.US, "%.2f", cardDropKm)} km)")
                            }
                        }
                    }
                    trafficVerdict = firstVerdict
                }
            } else if (step.has("trafficMinutes")) {
                val realPickKm = if (activeOrigin != null && step.has("chainedPickupKm")) {
                    step.getDouble("chainedPickupKm")
                } else {
                    step.optDouble("trafficPickupKm", parsed.pickupDistanceKm ?: 0.5)
                }
                val realRideKm = step.optDouble("trafficRideKm", parsed.dropoffDistanceKm ?: 2.0)
                val realTrafficMin = if (activeOrigin != null && step.has("chainedTrafficMinutes")) {
                    step.getDouble("chainedTrafficMinutes")
                } else {
                    step.getDouble("trafficMinutes")
                }
                trafficVerdict = TrafficCheck.judge(
                    offer = parsed,
                    trafficMinutes = realTrafficMin,
                    config = ruleConfig,
                    pickupKm = realPickKm,
                    rideKm = realRideKm,
                    pickupStraightKm = straightKm,
                    driverPoint = originPt,
                    skipPickupPinCheck = skipPin,
                    dropoffStraightKm = dropStraightKm,
                    pickupApprox = effPickApprox,
                    dropoffApprox = effDropApprox
                )
            }
            if (decided.decision == Decision.UNCERTAIN) {
                uncertainRouteAction = TrafficCheck.resolveUncertainWithRoute(trafficVerdict).name
            }
        }

        // Monta card REAL e acao resultante (com promocao UNCERTAIN -> OUTSIDE_AREA quando rota reprova!)
        val dropZone = decided.dropoffZoneId?.let { zid -> config.mapZones.firstOrNull { it.id == zid } }
        val baseChecklist = decided.checklistText.ifBlank { decided.reason }
        var actionTaken = "DECIDE"
        var finalDecisionName = decided.decision.name
        var tapPt: Pair<Float, Float>? = null
        var tapIsAccept = false
        var cardModel: RideCardModel

        val uncertainPromotedToReject = decided.decision == Decision.UNCERTAIN &&
            TrafficCheck.resolveUncertainWithRoute(trafficVerdict) == TrafficCheck.UncertainRouteAction.REJECT_OUTSIDE_AREA

        when {
            uncertainPromotedToReject && trafficVerdict != null -> {
                finalDecisionName = Decision.OUTSIDE_AREA.name
                actionTaken = "UNCERTAIN_PROMOTED_TO_ROUTE_REJECT"
                tapPt = parsed.rejectTapPoint
                tapIsAccept = false
                ledger.onAutoRejected(parsed, trafficVerdict.summary(), simNow)
                cardModel = RideCardModel(
                    decision = Decision.OUTSIDE_AREA,
                    appSource = parsed.appSource,
                    title = "Rota / passarela reprovada",
                    statusLabel = "RECUSANDO (ROTA)",
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = trafficVerdict.netHourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h líq." }
                        ?: trafficVerdict.hourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h" }
                        ?: hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = "✘ ${trafficVerdict.summary()}\n$baseChecklist",
                    autoHideMs = 15_000L,
                    stickyWhileOfferVisible = true,
                    structured = RideCardBuilder.withTrafficVerdict(baseStructured, trafficVerdict, ruleConfig, zoneWasUncertain = true)
                )
            }
            trafficVerdict != null && trafficVerdict.pickupPinDoubtful -> {
                finalDecisionName = Decision.UNCERTAIN.name
                actionTaken = if (decided.decision == Decision.UNCERTAIN) "UNCERTAIN_ROUTE_DOUBTFUL" else "DOUBTFUL_PICKUP"
                cardModel = RideCardModel(
                    decision = Decision.UNCERTAIN,
                    appSource = parsed.appSource,
                    title = "Embarque duvidoso",
                    statusLabel = "EMBARQUE DUVIDOSO · VOCÊ DECIDE",
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = "${trafficVerdict.doubtfulLine()}\n$baseChecklist",
                    autoHideMs = 15_000L,
                    stickyWhileOfferVisible = true,
                    structured = RideCardBuilder.withTrafficVerdict(baseStructured, trafficVerdict, ruleConfig, zoneWasUncertain = decided.decision == Decision.UNCERTAIN)
                )
            }
            trafficVerdict != null && !trafficVerdict.passes -> {
                finalDecisionName = Decision.OUTSIDE_AREA.name
                actionTaken = "TRAFFIC_REJECT"
                tapPt = parsed.rejectTapPoint
                tapIsAccept = false
                ledger.onAutoRejected(parsed, trafficVerdict.summary(), simNow)
                cardModel = RideCardModel(
                    decision = Decision.OUTSIDE_AREA,
                    appSource = parsed.appSource,
                    title = "Trânsito / rota pior",
                    statusLabel = "RECUSANDO (ROTA)",
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = trafficVerdict.netHourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h líq." }
                        ?: trafficVerdict.hourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h" }
                        ?: hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = "✘ ${trafficVerdict.summary()}\n$baseChecklist",
                    autoHideMs = 15_000L,
                    stickyWhileOfferVisible = true,
                    structured = RideCardBuilder.withTrafficVerdict(baseStructured, trafficVerdict, ruleConfig)
                )
            }
            decided.decision == Decision.INSIDE_AREA || decided.decision == Decision.INTER_ZONE -> {
                val manualAcceptOnly = step.optBoolean("simulateManualAccept", false)
                val isOutAndBack = decided.decision == Decision.INTER_ZONE && decided.reason.contains("Ida e volta", ignoreCase = true)
                val autoAccept = !manualAcceptOnly && !isOutAndBack && (decided.decision == Decision.INSIDE_AREA || config.canAutoAcceptInterZone(decided.dropoffZoneId))
                actionTaken = when {
                    manualAcceptOnly -> "MANUAL_ACCEPT_SIM"
                    autoAccept -> "AUTO_ACCEPT"
                    else -> "USER_DECIDE"
                }
                if (autoAccept) {
                    tapPt = parsed.acceptTapPoint
                    tapIsAccept = true
                    ledger.onAccepted(parsed, simNow, alreadyInActiveRide = inActiveRide)
                    val dropCoord = decided.dropoffCoord
                        ?: if (step.has("dropLat") && step.has("dropLng")) step.getDouble("dropLat") to step.getDouble("dropLng") else null
                    if (!inActiveRide && dropCoord != null && !parsed.dropoffAddress.isNullOrBlank()) {
                        activeDropoffCoords[parsed.appSource] = parsed.dropoffAddress to dropCoord
                    }
                }
                val tLine = trafficVerdict?.let { "🚦 ${it.okSummary()}\n" }.orEmpty()
                cardModel = RideCardModel(
                    decision = decided.decision,
                    appSource = parsed.appSource,
                    title = if (decided.decision == Decision.INTER_ZONE) "Entre zonas → ${dropZone?.name ?: "Zona"}" else "Dentro da área",
                    statusLabel = if (autoAccept) "ACEITANDO" else "VOCÊ DECIDE",
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = "$tLine$baseChecklist",
                    zoneColorHex = dropZone?.cardColorHex,
                    autoHideMs = 15_000L,
                    stickyWhileOfferVisible = true,
                    structured = trafficVerdict?.let { RideCardBuilder.withTrafficVerdict(baseStructured, it, ruleConfig) } ?: baseStructured
                )
            }
            decided.decision == Decision.RETURN_TO_AREA -> {
                actionTaken = "RETURN_USER_DECIDE"
                cardModel = RideCardModel(
                    decision = Decision.RETURN_TO_AREA,
                    appSource = parsed.appSource,
                    title = "Retorno p/ ${dropZone?.name ?: "área"}",
                    statusLabel = "VOCÊ DECIDE",
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = baseChecklist,
                    zoneColorHex = dropZone?.cardColorHex,
                    autoHideMs = 15_000L,
                    stickyWhileOfferVisible = true,
                    structured = baseStructured
                )
            }
            decided.decision == Decision.OUTSIDE_AREA -> {
                actionTaken = "AUTO_REJECT"
                tapPt = parsed.rejectTapPoint
                tapIsAccept = false
                ledger.onAutoRejected(parsed, decided.reason, simNow)
                cardModel = RideCardModel(
                    decision = Decision.OUTSIDE_AREA,
                    appSource = parsed.appSource,
                    title = "Fora dos critérios",
                    statusLabel = "RECUSANDO",
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = baseChecklist,
                    autoHideMs = 15_000L,
                    stickyWhileOfferVisible = true,
                    structured = baseStructured
                )
            }
            else -> {
                val shouldRejectUncertain = config.rejectUncertainLocation && config.autoRejectEnabled &&
                    decided.decision == Decision.UNCERTAIN
                if (shouldRejectUncertain) {
                    actionTaken = "AUTO_REJECT_UNCERTAIN"
                    tapPt = parsed.rejectTapPoint
                    tapIsAccept = false
                    ledger.onAutoRejected(parsed, decided.reason, simNow)
                } else {
                    actionTaken = "UNCERTAIN_USER_DECIDE"
                }
                cardModel = RideCardModel(
                    decision = Decision.UNCERTAIN,
                    appSource = parsed.appSource,
                    title = "Local incerto",
                    statusLabel = if (shouldRejectUncertain) "RECUSANDO (INCERTA)" else "VOCÊ DECIDE",
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = baseChecklist,
                    autoHideMs = 15_000L,
                    stickyWhileOfferVisible = true,
                    structured = baseStructured
                )
            }
        }

        // Mostra o card REAL do OverlayManager + desenha o alvo exato do toque na tela!
        overlayManager.showRideCard(cardModel)
        if (tapPt != null && imageView.width > 0 && imageView.height > 0) {
            val sx = tapPt.first * imageView.width / bitmap.width.toFloat()
            val sy = tapPt.second * imageView.height / bitmap.height.toFloat()
            reticleView.setTarget(
                PointF(sx, sy),
                if (tapIsAccept) Color.parseColor("#22C55E") else Color.parseColor("#EF4444"),
                if (tapIsAccept) "TOQUE: ACEITAR" else "TOQUE: RECUSAR X"
            )
        }

        val totalMs = System.currentTimeMillis() - startedAt
        hudView.text = String.format(
            PT_BR,
            "#%d/%d %s • %s → %s • OCR=%dms Eval=%dms • emCorrida=%s • Ganhos R$ %.2f (%d)",
            index + 1, manifest.length(), label.take(26), decided.decision.name, actionTaken,
            ocrMs, evalMs, if (inActiveRide) "SIM" else "não", simStore.doneAmount(), simStore.rows.size
        )

        out.put("decision", finalDecisionName)
            .put("initialDecision", decided.decision.name)
            .put("reason", decided.reason)
            .put("checklist", decided.checklistText)
            .put("action", actionTaken)
            .put("uncertainRouteAction", uncertainRouteAction)
            .put("aiRescueApplied", aiRescueApplied)
            .put("aiRescueReasons", JSONArray(aiRescueReasons))
            .put("aiRescueLatencyMs", aiRescueLatencyMs)
            .put("inActiveRide", inActiveRide)
            .put("evalMs", evalMs)
            .put("totalMs", totalMs)
            .put("liveGpsPresent", liveFix != null)
            .put("hasRiskAreaBadge", parsed.hasRiskAreaBadge)
            .put("hasMultipleStops", parsed.hasMultipleStops)
            .put("dropoffZoneId", decided.dropoffZoneId ?: JSONObject.NULL)
            .put("pickupCoords", JSONArray(decided.pickupCoords.map { String.format(Locale.US, "%.5f,%.5f", it.first, it.second) }))
            .put("dropoffCoord", decided.dropoffCoord?.let { String.format(Locale.US, "%.5f,%.5f", it.first, it.second) } ?: "")
            .put("pickupCoordApprox", decided.pickupCoordApprox)
            .put("dropoffCoordApprox", decided.dropoffCoordApprox)
            .put("remoteLogs", JSONArray(stepRemoteLogs))
            .put("trafficOriginMode", trafficOriginMode)
            .put("trafficMinutes", liveRoute?.minutes ?: JSONObject.NULL)
            .put("trafficPickupKm", liveRoute?.pickupKm ?: JSONObject.NULL)
            .put("trafficRideKm", liveRoute?.rideKm ?: JSONObject.NULL)
            .put("trafficPasses", trafficVerdict?.passes ?: JSONObject.NULL)
            .put("trafficDoubtful", trafficVerdict?.pickupPinDoubtful ?: false)
            .put("trafficLine", trafficVerdict?.let { if (it.pickupPinDoubtful) it.doubtfulLine() else if (it.passes) it.okSummary() else it.summary() } ?: "")
            .put("openRides", ledger.openCount(parsed.appSource))
            .put("ledgerTotalRides", simStore.rows.size)
            .put("ledgerDoneRides", simStore.doneCount())
            .put("ledgerEarnings", simStore.doneAmount())

        val uiDelayMs = step.optLong("uiDelayMs", 350L)
        if (uiDelayMs > 0L) delay(uiDelayMs)
        writeStepResult(index, out)
    }

    private suspend fun resolveActiveOrigin(app: String, config: FilterConfig): Pair<Double, Double>? {
        val addr = ledger.currentDropoffAddress(app) ?: return null
        activeDropoffCoords[app]?.let { (cached, pt) -> if (cached == addr) return pt }
        val pt = runCatching { evaluator.pointOf(addr, config) }.getOrNull()
        if (pt != null) activeDropoffCoords[app] = addr to pt
        return pt
    }

    private suspend fun runMlKitOcr(bitmap: Bitmap): Text = suspendCancellableCoroutine { cont ->
        val input = InputImage.fromBitmap(bitmap, 0)
        textRecognizer.process(input)
            .addOnSuccessListener { txt -> if (cont.isActive) cont.resume(txt) }
            .addOnFailureListener { e ->
                Log.e(TAG, "ML Kit OCR falhou", e)
                if (cont.isActive) cont.resume(Text("", emptyList<Text.TextBlock>()))
            }
    }

    private fun writeStepResult(index: Int, json: JSONObject) {
        val outFile = File(simDir, "out/step_$index.json")
        outFile.writeText(json.toString(2))
        Log.i(TAG, "[SIM-STEP-$index] ${json.optString("id")} -> ${json.optString("decision", json.optString("screenType"))} / ${json.optString("action")}")
    }

    private fun writeFinalSummary() {
        val ridesArr = JSONArray()
        simStore.rows.values.forEach { e ->
            ridesArr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("app", e.app)
                    .put("amount", e.amount)
                    .put("status", e.status)
                    .put("source", e.source)
                    .put("pickup", e.pickup)
                    .put("dropoff", e.dropoff)
            )
        }
        val summary = JSONObject()
            .put("totalRides", simStore.rows.size)
            .put("doneRides", simStore.doneCount())
            .put("doneEarnings", simStore.doneAmount())
            .put("rides", ridesArr)
            .put("logs", JSONArray(simLogs.takeLast(200)))
        File(simDir, "out/summary.json").writeText(summary.toString(2))
    }

    private class TapReticleView(context: Context) : View(context) {
        private var point: PointF? = null
        private var color: Int = Color.GREEN
        private var label: String = ""
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 2f, Color.BLACK)
        }

        fun setTarget(p: PointF, c: Int, text: String) {
            point = p
            color = c
            label = text
            invalidate()
        }

        fun clear() {
            point = null
            label = ""
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val p = point ?: return
            fillPaint.color = Color.argb(85, Color.red(color), Color.green(color), Color.blue(color))
            ringPaint.color = color
            canvas.drawCircle(p.x, p.y, 68f, fillPaint)
            canvas.drawCircle(p.x, p.y, 68f, ringPaint)
            canvas.drawCircle(p.x, p.y, 18f, ringPaint)
            canvas.drawLine(p.x - 90f, p.y, p.x + 90f, p.y, ringPaint)
            canvas.drawLine(p.x, p.y - 90f, p.x, p.y + 90f, ringPaint)
            if (label.isNotEmpty()) {
                val tx = (p.x - textPaint.measureText(label) / 2f).coerceIn(24f, width - textPaint.measureText(label) - 24f)
                val ty = if (p.y > height * 0.8f) p.y - 86f else p.y + 108f
                canvas.drawText(label, tx, ty, textPaint)
            }
        }
    }

    private class InMemoryLedgerStore : LedgerStore {
        val rows = LinkedHashMap<Long, EarningsStore.Entry>()
        private var next = 1L
        override fun insert(e: EarningsStore.Entry): Long {
            val id = next++
            rows[id] = e.copy(id = id)
            return id
        }
        override fun setStatus(id: Long, status: String): Boolean {
            val cur = rows[id] ?: return false
            rows[id] = cur.copy(status = status)
            return true
        }
        override fun setMinutes(id: Long, minutes: Double): Boolean {
            val cur = rows[id] ?: return false
            rows[id] = cur.copy(minutes = minutes)
            return true
        }
        override fun addOnline(ts: Long, seconds: Long) {}
        override fun countOffer(ts: Long) {}
        override fun countRejected(ts: Long, reasonKeys: List<String>) {}
        override fun countAccepted(ts: Long) {}
        override fun openRidesSince(fromTs: Long): List<EarningsStore.Entry> =
            rows.values.filter { it.status == EarningsStore.STATUS_OPEN && it.ts >= fromTs }

        fun doneCount(): Int = rows.values.count { it.status == EarningsStore.STATUS_DONE }
        fun doneAmount(): Double = rows.values.filter { it.status == EarningsStore.STATUS_DONE }.sumOf { it.amount }
    }

    private fun partsToJson(p: AddressParts?): JSONObject {
        if (p == null) return JSONObject()
        return JSONObject()
            .put("streetRaw", p.streetRaw ?: "")
            .put("streetCore", p.street?.core ?: "")
            .put("streetType", p.street?.type ?: "")
            .put("number", p.number ?: "")
            .put("numberRangeRaw", p.numberRangeRaw ?: "")
            .put("bairroRaw", p.bairroRaw ?: "")
            .put("bairro", p.bairro ?: "")
            .put("poi", p.poi ?: "")
            .put("streetTruncated", p.streetTruncated)
            .put("bairroTruncated", p.bairroTruncated)
    }

    /**
     * Modo auditoria em lote (SIM_AUDIT_ALL): roda ML Kit OCR + AppCaptureRouter + AddressParser
     * em TODAS as imagens do manifest.json sem delay de UI nem screencap, gravando tudo em out/audit_results.jsonl.
     */
    private suspend fun runAuditAll() {
        val outFile = File(simDir, "out/audit_results.jsonl")
        val doneFile = File(simDir, "out/audit_done.json")
        outFile.writeText("")
        doneFile.delete()
        val loadedCfg = configRepository.load()
        val config = loadedCfg.copy(
            isEnabled = true,
            actionsPaused = false,
            showRideInfoBannerEnabled = false
        )
        // Config opcional para chamar Amazon Nova Micro real na Lambda (/admin/api/ai-parse) durante a auditoria
        val aiBenchCfg = runCatching {
            val f = File(simDir, "ai_bench.json")
            if (f.exists()) JSONObject(f.readText()) else null
        }.getOrNull()
        val aiBenchUrl = aiBenchCfg?.optString("url").orEmpty().trim()
        val aiBenchToken = aiBenchCfg?.optString("adminToken").orEmpty().trim()
        val aiBenchEnabled = aiBenchUrl.isNotBlank() && aiBenchToken.isNotBlank()

        val total = manifest.length()
        val t0 = System.currentTimeMillis()
        var offerCount = 0
        var aiCalls = 0
        var aiAppliedCount = 0
        for (i in 0 until total) {
            val step = manifest.getJSONObject(i)
            val id = step.optString("id", "step_$i")
            val relImg = step.getString("image")
            val preferredApp = step.optString("app", "99")
            val imgFile = File(simDir, relImg)
            val bitmap = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(imgFile.absolutePath) }
            if (bitmap == null) {
                outFile.appendText(JSONObject().put("index", i).put("id", id).put("image", relImg).put("error", "decode_failed").toString() + "\n")
                continue
            }
            val ocrStart = System.currentTimeMillis()
            val visionText = runMlKitOcr(bitmap)
            val ocrMs = System.currentTimeMillis() - ocrStart
            val localParsed = AppCaptureRouter.parseActiveScreen(
                visionText = visionText,
                bitmap = bitmap,
                screenWidth = bitmap.width,
                screenHeight = bitmap.height,
                config = config,
                preferredAppSource = preferredApp
            )
            val h = bitmap.height.coerceAtLeast(1)
            val orderedTexts = visionText.textBlocks.flatMap { it.lines }
                .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
            val rawLines = orderedTexts.map { ln ->
                val b = ln.boundingBox
                val yPct = if (b != null) (b.centerY() * 100 / h) else -1
                val top = b?.top ?: 0
                val bot = b?.bottom ?: 0
                "@Y$yPct%[$top..$bot]: ${ln.text}"
            }

            // Resgate hibrido (Amazon Nova Micro) SOMENTE quando AiAddressOrganizer.inspect sinaliza texto baguncado
            val cardLinesForAi = if (localParsed?.isRideOffer == true) {
                AiAddressOrganizer.extractCardLinesForAi(orderedTexts.map { it.text }, localParsed)
            } else {
                emptyList()
            }
            val rescueCheck = if (localParsed?.isRideOffer == true) {
                AiAddressOrganizer.inspect(localParsed, cardLinesForAi)
            } else {
                AiAddressOrganizer.RescueCheck(false, emptyList())
            }

            var finalParsed = localParsed
            var aiApplied = false
            var aiLatencyMs = 0L
            var aiInTok = 0
            var aiOutTok = 0
            var aiCached = false
            var aiModel = ""
            var aiError = ""
            if (localParsed != null && rescueCheck.needed && aiBenchEnabled) {
                aiCalls++
                val aiResp = withContext(Dispatchers.IO) {
                    callAdminAiParse(aiBenchUrl, aiBenchToken, localParsed.appSource, cardLinesForAi)
                }
                if (aiResp.first != null) {
                    val rawAi = aiResp.first!!
                    val validated = AiAddressOrganizer.validateAgainstRawOcr(rawAi, cardLinesForAi)
                    val merged = AiAddressOrganizer.applyValidatedResult(localParsed, validated)
                    aiApplied = merged.pickupAddress != localParsed.pickupAddress || merged.dropoffAddress != localParsed.dropoffAddress
                    if (aiApplied) aiAppliedCount++
                    finalParsed = merged
                    aiLatencyMs = rawAi.latencyMs
                    aiInTok = rawAi.inputTokens
                    aiOutTok = rawAi.outputTokens
                    aiCached = rawAi.cached
                    aiModel = rawAi.model
                } else {
                    aiError = aiResp.second
                }
            }

            val parsed = finalParsed
            val screenType = when {
                parsed == null -> "NULL"
                parsed.isRideOffer -> "OFERTA"
                parsed.isCancelledScreen && parsed.isContinuePrompt -> "CANCELADA+CONFIRMAR"
                parsed.isRatingScreen -> "AVALIACAO"
                parsed.isCancelledScreen -> "CANCELADA"
                parsed.isContinuePrompt -> "CONTINUAR"
                parsed.isInActiveRide -> "EM_VIAGEM"
                parsed.isIdleHomeScreen -> "TELA_LIVRE"
                else -> "OUTRA"
            }
            if (parsed?.isRideOffer == true) offerCount++
            val localPickParts = localParsed?.pickupAddress?.takeIf { it.isNotBlank() }?.let { AddressParser.parse(it) }
            val localDropParts = localParsed?.dropoffAddress?.takeIf { it.isNotBlank() }?.let { AddressParser.parse(it) }
            val pickParts = parsed?.pickupAddress?.takeIf { it.isNotBlank() }?.let { AddressParser.parse(it) }
            val dropParts = parsed?.dropoffAddress?.takeIf { it.isNotBlank() }?.let { AddressParser.parse(it) }
            val rec = JSONObject()
                .put("index", i)
                .put("id", id)
                .put("image", relImg)
                .put("expectedApp", preferredApp)
                .put("bitmapSize", "${bitmap.width}x${bitmap.height}")
                .put("ocrMs", ocrMs)
                .put("parsed", parsed != null)
                .put("screenType", screenType)
                .put("app", parsed?.appSource ?: "")
                .put("isRideOffer", parsed?.isRideOffer == true)
                .put("price", parsed?.ridePrice ?: JSONObject.NULL)
                .put("pricePerKm", parsed?.pricePerKm ?: JSONObject.NULL)
                .put("cardPricePerKm", parsed?.cardPricePerKm ?: JSONObject.NULL)
                .put("hourly", parsed?.hourlyRate ?: JSONObject.NULL)
                .put("pickupKm", parsed?.pickupDistanceKm ?: JSONObject.NULL)
                .put("dropoffKm", parsed?.dropoffDistanceKm ?: JSONObject.NULL)
                .put("totalKm", parsed?.totalDistanceKm ?: JSONObject.NULL)
                .put("rating", parsed?.passengerRating ?: JSONObject.NULL)
                .put("isNew", parsed?.isNewPassenger == true)
                .put("hasRiskBadge", parsed?.hasRiskAreaBadge == true)
                .put("hasMultipleStops", parsed?.hasMultipleStops == true)
                .put("localPickup", localParsed?.pickupAddress ?: "")
                .put("localDropoff", localParsed?.dropoffAddress ?: "")
                .put("localPickupParsed", partsToJson(localPickParts))
                .put("localDropoffParsed", partsToJson(localDropParts))
                .put("pickup", parsed?.pickupAddress ?: "")
                .put("dropoff", parsed?.dropoffAddress ?: "")
                .put("pickupParsed", partsToJson(pickParts))
                .put("dropoffParsed", partsToJson(dropParts))
                .put("aiRescueNeeded", rescueCheck.needed)
                .put("aiRescueReasons", JSONArray(rescueCheck.reasons))
                .put("aiRescueApplied", aiApplied)
                .put("aiLatencyMs", aiLatencyMs)
                .put("aiInputTokens", aiInTok)
                .put("aiOutputTokens", aiOutTok)
                .put("aiCached", aiCached)
                .put("aiModel", aiModel)
                .put("aiError", aiError)
                .put("rawOcrLines", JSONArray(rawLines))
            outFile.appendText(rec.toString() + "\n")
            bitmap.recycle()
            if ((i + 1) % 10 == 0 || i + 1 == total) {
                hudView.text = "AUDIT ${i + 1}/$total • ofertas=$offerCount • IA=$aiCalls(ok=$aiAppliedCount) • ${(System.currentTimeMillis() - t0) / 1000}s"
            }
        }
        val elapsedMs = System.currentTimeMillis() - t0
        doneFile.writeText(
            JSONObject()
                .put("done", true)
                .put("total", total)
                .put("offers", offerCount)
                .put("aiCalls", aiCalls)
                .put("aiApplied", aiAppliedCount)
                .put("elapsedMs", elapsedMs)
                .toString(2)
        )
        Log.i(TAG, "[SIM-AUDIT] Concluido: $total imagens ($offerCount ofertas, IA=$aiCalls/$aiAppliedCount) em ${elapsedMs}ms")
    }

    private fun callAdminGeocode(
        query: String,
        nearLat: Double,
        nearLng: Double,
        mode: String
    ): List<RemoteGeoHit>? {
        return try {
            val conn = (java.net.URL("$liveBackendUrl/admin/api/geocode").openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3000
                readTimeout = 4500
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("x-admin-token", liveAdminToken)
            }
            val body = JSONObject()
                .put("q", query)
                .put("mode", mode)
                .put("near", JSONArray().put(nearLat).put(nearLng))
                .toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code !in 200..299) return null
            val j = JSONObject(text)
            if (!j.optBoolean("ok", false)) return null
            val arr = j.optJSONArray("results") ?: return emptyList()
            val topSrc = j.optString("source").ifBlank { null }
            val out = ArrayList<RemoteGeoHit>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val lat = o.optDouble("lat")
                val lng = o.optDouble("lng")
                if (lat.isNaN() || lng.isNaN()) continue
                fun s(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotBlank() }
                val bbox = o.optJSONArray("bbox")?.takeIf { it.length() == 4 }?.let { b ->
                    val w = b.optDouble(0); val so = b.optDouble(1); val e = b.optDouble(2); val n = b.optDouble(3)
                    if (listOf(w, so, e, n).any { it.isNaN() }) null else com.ligeirinho.filtrocorridas.engine.GeoBox(so, w, n, e)
                }
                out += RemoteGeoHit(
                    lat, lng, s("street"), s("number"), s("district"), s("subDistrict"),
                    s("locality"), s("region"), s("type"), bbox, s("title"), source = s("src") ?: topSrc
                )
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    private fun callAdminTraffic(
        driver: Pair<Double, Double>,
        pickup: Pair<Double, Double>,
        dropoff: Pair<Double, Double>
    ): TrafficCheck.Route? {
        return try {
            val conn = (java.net.URL("$liveBackendUrl/admin/api/traffic").openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3000
                readTimeout = 4500
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("x-admin-token", liveAdminToken)
            }
            fun arr(p: Pair<Double, Double>) = JSONArray().put(p.first).put(p.second)
            val body = JSONObject()
                .put("driver", arr(driver))
                .put("pickup", arr(pickup))
                .put("dropoff", arr(dropoff))
                .toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code !in 200..299) return null
            val j = JSONObject(text)
            if (!j.optBoolean("ok", false)) return null
            val minutes = j.optDouble("minutes").takeIf { !it.isNaN() } ?: return null
            fun km(k: String) = if (j.isNull(k)) null else j.optDouble(k).takeIf { !it.isNaN() }?.div(1000.0)
            fun path(k: String): List<Pair<Double, Double>> {
                val arr = j.optJSONArray(k) ?: return emptyList()
                val pts = ArrayList<Pair<Double, Double>>(arr.length())
                for (i in 0 until arr.length()) {
                    val pt = arr.optJSONArray(i) ?: continue
                    if (pt.length() >= 2) {
                        val lat = pt.optDouble(0); val lng = pt.optDouble(1)
                        if (!lat.isNaN() && !lng.isNaN()) pts += lat to lng
                    }
                }
                return pts
            }
            TrafficCheck.Route(
                minutes = minutes,
                pickupKm = km("pickupMeters"),
                rideKm = km("rideMeters"),
                pickupPath = path("pickupPath"),
                ridePath = path("ridePath")
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun callAdminAiParse(
        endpointUrl: String,
        adminToken: String,
        appSource: String,
        lines: List<String>
    ): Pair<AiAddressOrganizer.AiOfferResult?, String> {
        return try {
            val conn = (java.net.URL(endpointUrl).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 4000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("x-admin-token", adminToken)
            }
            val arr = JSONArray()
            lines.take(20).forEach { arr.put(it) }
            val body = JSONObject()
                .put("app", appSource)
                .put("hintCity", "Rio de Janeiro")
                .put("lines", arr)
                .toString()
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code !in 200..299) return null to "HTTP_$code:${text.take(120)}"
            val j = JSONObject(text)
            if (!j.optBoolean("ok", false)) return null to j.optString("message", "not_ok")
            fun leg(k: String): AiAddressOrganizer.AiLegResult {
                val o = j.optJSONObject(k) ?: return AiAddressOrganizer.AiLegResult()
                return AiAddressOrganizer.AiLegResult(
                    poi = o.optString("poi").trim(),
                    street = o.optString("street").trim(),
                    number = o.optString("number").trim(),
                    bairro = o.optString("bairro").trim(),
                    city = o.optString("city").trim(),
                    assembled = o.optString("assembled").trim()
                )
            }
            AiAddressOrganizer.AiOfferResult(
                pickup = leg("pickup"),
                dropoff = leg("dropoff"),
                model = j.optString("model"),
                latencyMs = j.optLong("latencyMs", 0L),
                inputTokens = j.optInt("inputTokens", 0),
                outputTokens = j.optInt("outputTokens", 0),
                cached = j.opt("cached") != null && j.opt("cached") != false && j.optString("cached") != "false"
            ) to ""
        } catch (e: Exception) {
            null to "${e.javaClass.simpleName}:${e.message.orEmpty().take(100)}"
        }
    }

    companion object {
        private const val TAG = "LiveSim"
        const val ACTION_STEP = "com.ligeirinho.filtrocorridas.SIM_STEP"
        const val ACTION_AUDIT_ALL = "com.ligeirinho.filtrocorridas.SIM_AUDIT_ALL"
        const val ACTION_LAB_V2 = "com.ligeirinho.filtrocorridas.SIM_LAB_V2"
        const val ACTION_FINISH = "com.ligeirinho.filtrocorridas.SIM_FINISH"
    }
}
