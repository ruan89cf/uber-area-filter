package com.ligeirinho.filtrocorridas.service

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import com.ligeirinho.filtrocorridas.analytics.AppAnalytics
import android.accessibilityservice.GestureDescription
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import android.graphics.Path
import android.graphics.Rect
import android.location.Address
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.ligeirinho.filtrocorridas.adb.AdbPairingReceiver
import com.ligeirinho.filtrocorridas.adb.StandaloneAdbBridge
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.driver.CaptureMode
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.BlockedMatcher
import com.ligeirinho.filtrocorridas.engine.QuickAcceptPrice
import com.ligeirinho.filtrocorridas.engine.ChainPlanner
import com.ligeirinho.filtrocorridas.engine.CounterOfferFlow
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.DriverPresence
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.OfferCycleGuard
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DualRideCoordinator
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.engine.HeartPromptPolicy
import com.ligeirinho.filtrocorridas.engine.LearnedPlaces
import com.ligeirinho.filtrocorridas.engine.PickupGpsTracker
import com.ligeirinho.filtrocorridas.engine.NegotiationAdvisor
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.RideProgress
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.model.FavoriteRideItem
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.model.RunState
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.vehicle.VehicleReaders
import com.ligeirinho.filtrocorridas.overlay.AlertSlot
import com.ligeirinho.filtrocorridas.overlay.CardLayoutMetrics
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.OverlayManager
import com.ligeirinho.filtrocorridas.overlay.RideCardBuilder
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.overlay.SlotState
import com.ligeirinho.filtrocorridas.overlay.StructuredRideData
import com.ligeirinho.filtrocorridas.shizuku.ShizukuTapBridge
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.ui.FavoritesActivity
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.account.UsageTelemetry
import com.ligeirinho.filtrocorridas.audio.OfferAudioFeedback
import com.ligeirinho.filtrocorridas.platforms.AndroidPlatformFrameSource
import com.ligeirinho.filtrocorridas.platforms.DriverFallbackModality
import com.ligeirinho.filtrocorridas.platforms.DriverModalityFallback
import com.ligeirinho.filtrocorridas.platforms.OcrLine
import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.platforms.OfferCardEventType
import com.ligeirinho.filtrocorridas.platforms.OfferObservationDedup
import com.ligeirinho.filtrocorridas.platforms.PlatformEligibilityContext
import com.ligeirinho.filtrocorridas.platforms.PlatformGoalSnapshot
import com.ligeirinho.filtrocorridas.platforms.PlatformId
import com.ligeirinho.filtrocorridas.platforms.PlatformObserverCoordinator
import com.ligeirinho.filtrocorridas.platforms.PlatformOfferEvaluator
import com.ligeirinho.filtrocorridas.platforms.PlatformOverlayCard
import com.ligeirinho.filtrocorridas.platforms.PlatformProfileRegistry
import com.ligeirinho.filtrocorridas.platforms.PlatformReaderSettings
import com.ligeirinho.filtrocorridas.platforms.PlatformRulesStore
import com.ligeirinho.filtrocorridas.platforms.PlatformTelemetrySink
import com.ligeirinho.filtrocorridas.platforms.PlatformWindowResolver
import com.ligeirinho.filtrocorridas.platforms.WindowResolutionResult
import com.ligeirinho.filtrocorridas.voice.OfflineVoiceListener
import com.ligeirinho.filtrocorridas.voice.RouteAlertPlayer
import com.ligeirinho.filtrocorridas.voice.VoiceCommandParser
import com.ligeirinho.filtrocorridas.voice.VoiceModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.random.Random
import com.ligeirinho.filtrocorridas.util.PT_BR
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import com.ligeirinho.filtrocorridas.util.AppLog
import com.ligeirinho.filtrocorridas.util.logFailure
import androidx.core.content.edit
import com.ligeirinho.filtrocorridas.R

/**
 * Servico de acessibilidade principal:
 * - Leitura hibrida rapida (Acessibilidade + OCR ML Kit + Deteccao Visual de Pixels no Bitmap)
 * - Varredura Multi-Alvo para fechar ofertas em 100% dos formatos (circulo X no topo 6.3%, pilula ou circulo X em 37.8%)
 * - Deteccao blindada de janela ativa da 99 (nao perde o foco quando notificacoes/animacoes Flutter ocorrem)
 * - Auto-clique imediato em "Continuar aceitando solicitacoes"
 * - Botao ❤️ Favoritar na tela de 5 estrelas ("Como foi sua corrida com Camila?")
 * - Alertas automaticos 30, 20 e 10 minutos antes do horario de passageiros favoritos
 */
class UberAccessibilityService : AccessibilityService() {

    private val serviceExceptionHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        Log.e(TAG, "Erro não tratado em coroutine do serviço", e)
        AppLog.failure("servico:corotina", "Erro interno no serviço", e, applicationContext)
    }
    internal val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + serviceExceptionHandler)
    internal lateinit var configRepository: ConfigRepository
    internal lateinit var evaluator: AreaEvaluator
    internal lateinit var overlayManager: OverlayManager
    internal lateinit var ledger: RideLedgerTracker
    private lateinit var chainPlanner: ChainPlanner

    // "Aceitar se tocar de novo" (botao do card): corridas liberadas por voce, valem 20 min
    // price = valor da corrida quando voce liberou: se tocar de novo MAIS BARATA, nao aceita sozinho
    private data class AcceptOverride(val sig: OfferSignature, val until: Long, val price: Double? = null)
    private val acceptOverrides = mutableListOf<AcceptOverride>()
    private var lastBlockedTermsKey: String = ""
    // Ultima decisao (vai junto na marca "🐞 Algo deu errado")
    private var lastDecisionSummary: String = ""
    private val lastPresenceAt = HashMap<String, Long>()
    private val lastPresenceValue = HashMap<String, Boolean>()

    // Contadores para o log [STATUS] (a cada 10 min)
    internal var statFrames = 0
    internal var statOcrMsTotal = 0L
    internal var statOffers = 0
    internal var statUnmatched = 0
    internal var statLastAt = 0L
    internal val dualCoordinator = DualRideCoordinator()
    internal val textRecognizerLazy = lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    internal val textRecognizer get() = textRecognizerLazy.value

    private var scannerLoopJob: Job? = null
    private var currentForegroundPkg: String = ""
    private var lastLoggedPkg: String = ""
    private var lastLoggedMonitored: Boolean? = null
    private var lastLoggedModeLabel: String = ""
    private var lastFingerprint: String = ""
    private val offerCycleGuard = OfferCycleGuard()
    /** Negocia em que so o preco atrapalha: o app nao toca, entao nao precisa reavaliar a cada leitura. */
    private var lastNegotiateOnlyFingerprint: String = ""
    /** Contraproposta da Negocia em andamento (lapis -> valor -> Confirmar oferta). */
    internal var counterJob: CounterOfferFlow.Job? = null
    internal var lastManualEditorLogAt: Long = 0L
    internal var lastActiveRideScreenAt = 0L
    private var lastEvaluatedAt: Long = 0L
    internal var lastActionAt: Long = 0L
    internal val lastActionAtByApp = mutableMapOf<String, Long>()
    internal var lastRejectOfferFingerprint: String = ""
    internal var pendingRejectFingerprint: String = ""
    internal var lastRejectOfferAttempts: Int = 0
    internal var lastRejectOfferAt: Long = 0L
    private var lastLoggedNodeOffer: String = ""
    internal var lastUberOfferSeenAt: Long = 0L
    private var lastOfferSeenAt: Long = 0L
    private var consecutiveNullOcrTicks: Int = 0
    private var activeAsyncTrafficJob: Job? = null
    private val trafficChecksInFlight = java.util.concurrent.atomic.AtomicInteger(0)
    private var activeAutoActionJob: Job? = null
    private val autoActionSeq = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var activeAutoActionToken: Long = 0L
    @Volatile private var activeAutoActionKind: AutoActionDelay.ActionKind? = null
    @Volatile private var activeAutoActionApp: String = ""
    @Volatile private var activeAutoActionFingerprint: String = ""
    @Volatile private var activeAutoActionSignature: OfferSignature? = null
    @Volatile private var activeAutoActionConfirmedAtMs: Long = 0L
    @Volatile private var activeAutoActionLatestParsed: ParsedRideOffer? = null
    @Volatile internal var lastScreenshotAtMs: Long = 0L
    @Volatile internal var lastScreenshotErrorCode: Int = 0
    @Volatile private var lastVoiceAcceptedFingerprint: String = ""
    @Volatile private var lastVoiceAcceptedSignature: OfferSignature? = null
    @Volatile private var lastVoiceAcceptedApp: String = ""
    @Volatile private var lastVoiceAcceptedAt: Long = 0L
    private var lastOfferRejectTapPoint: Pair<Float, Float>? = null
    private var lastOfferAcceptTapPoint: Pair<Float, Float>? = null
    private var lastMonitoredConfirmedAt: Long = 0L
    private var lastUberBackgroundProbeUntil: Long = 0L
    private var activeBannerApp: String = ""
    private var activeBannerPrice: Double? = null
    private var activeBannerPickup: String = ""
    private var activeBannerDropoff: String = ""
    private var activeBannerDecision: Decision? = null
    private var activeBannerShownAt: Long = 0L
    private var lastContinueClickAt: Long = 0L
    private val heartPromptPolicy = HeartPromptPolicy()
    private var lastFavoriteAlertCheckAt: Long = 0L
    private var lastAdbWatchCheckAt: Long = 0L
    private var lastUberEventAt: Long = 0L
    private var lastUnmatchedDebugAt: Long = 0L
    private var lastXrayWinEventAt: Long = 0L
    private var lastXrayOfferFingerprint: String = ""
    private var lastSavedShotFingerprint: String = ""
    private var lastXrayCycleKey: String = ""
    private var lastXrayCycleAt: Long = 0L
    internal val sentFavoriteAlerts = mutableSetOf<String>()
    private val aiRescueCache = LinkedHashMap<String, AiAddressOrganizer.AiOfferResult?>(64, 0.75f, true)
    /** IA fora do ar/lenta: ate esse horario nao chama de novo (cada leitura da mesma oferta esperava 3-6 s). */
    @Volatile private var aiRescueBackoffUntil: Long = 0L
    /** Escuta offline PT-BR (Plano Profissional): so abre na janela de uma oferta em "VOCE DECIDE". */
    private var voiceListener: OfflineVoiceListener? = null
    private var routeAlertPlayer: RouteAlertPlayer? = null
    private var routeAlertJob: Job? = null
    private var activeVoiceFingerprint: String = ""
    private var lastVoiceAttemptFingerprint: String = ""
    private var lastVoiceAttemptAt: Long = 0L
    private var lastVoiceSkipLogKey: String = ""
    private var lastVoiceSkipLogAt: Long = 0L
    private var voiceHandledFingerprint: String = ""
    private var voiceHandledAt: Long = 0L

    // Leitor isolado de outras plataformas (somente observacao, 100% lazy e sem interferir em Uber/99 Moto)
    private val vehicleReadersByProfile = mutableMapOf<VehicleProfile, VehicleReaders>()
    private fun readersFor(vehicle: VehicleProfile): VehicleReaders =
        synchronized(vehicleReadersByProfile) {
            vehicleReadersByProfile.getOrPut(vehicle) { VehicleReaders.create(vehicle) }
        }
    private val driverAdaptiveOcrByProfile = mapOf(
        VehicleProfile.MOTO to DriverAdaptiveOcr(),
        VehicleProfile.CARRO to DriverAdaptiveOcr()
    )
    private fun adaptiveOcrFor(vehicle: VehicleProfile): DriverAdaptiveOcr =
        driverAdaptiveOcrByProfile.getValue(vehicle)
    private val platformSettingsByProfile = mutableMapOf<VehicleProfile, PlatformReaderSettings>()
    private fun platformSettingsFor(vehicle: VehicleProfile): PlatformReaderSettings =
        synchronized(platformSettingsByProfile) {
            platformSettingsByProfile.getOrPut(vehicle) { PlatformReaderSettings(this, vehicle) }
        }
    private var vehicleChangeHandle: AutoCloseable? = null
    @Volatile private var betaCoordinator: PlatformObserverCoordinator? = null
    @Volatile private var betaCoordinatorRegionalSig: String = ""
    private val driverFallbackDedup = OfferObservationDedup()
    private val driverFallbackOverlayLazy = lazy { PlatformOverlayCard(this) }
    @Volatile private var driverFallbackOverlayActive: Boolean = false
    private var fallbackOwner: String? = null
    private val driverFallbackFrameCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val offerAudioFeedbackLazy = lazy { OfferAudioFeedback(applicationContext) }
    private var lastOfferAudioFingerprint: String = ""

    // Telemetria agregada zero-PII (O(1) local) e guarda de mustUpdate em corrida ativa
    private var lastTelemetryOnlineTickAt: Long = 0L
    private var lastTelemetryRejectedFp: String = ""
    private var lastTelemetryRejectedAt: Long = 0L
    private var lastMustUpdateDeferLogAt: Long = 0L

    internal data class VisibleDriverState(
        val isMonitored: Boolean,
        val resolvedPkg: String,
        val preferredAppSource: String?,
        val uberWindowBounds: Rect?,
        val hasFullscreenNonDriverApp: Boolean,
        val nineNineWindowBounds: Rect? = null
    )

    private fun currentScreenSizePx(): Pair<Int, Int> {
        val wmBounds = runCatching {
            (getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.currentWindowMetrics?.bounds
        }.getOrNull()
        if (wmBounds != null && wmBounds.width() > 0 && wmBounds.height() > 0) {
            return wmBounds.width() to wmBounds.height()
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    // Somente apps de MOTORISTA (evita monitorar com.ubercab passageiro, com.taxis99 passageiro, uberchip, digio.uber...)
    private val nineNinePkgKeywords = listOf("com.app99.driver", "com.didiglobal.driver", "com.didi.driver")
    private val uberPkgKeywords = listOf("com.ubercab.driver")
    private val debugExtraPkgKeywords = listOf("photos", "gallery", "galeria")
    private val recorderOverlayKeywords = listOf("screenrecorder", "xrecorder", "azrecorder", "mobizen", "du.recorder")
    private val pipMediaKeywords = listOf("youtube", "netflix", "twitch", "primevideo", "disney", "pip", "vlc")
    private val ignoredTransientPackages = setOf(
        "android",
        "com.android.systemui",
        "com.google.android.inputmethod.latin",
        "com.google.android.gms",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        offRequested = false
        configRepository = ConfigRepository(applicationContext)
        vehicleChangeHandle?.close()
        vehicleChangeHandle = configRepository.observeVehicleChange { handleVehicleProfileChanged() }
        ledger = RideLedgerTracker(EarningsStore.get(applicationContext)) { log(it) }
        ledger.restoreOpenRides(System.currentTimeMillis())
        OffCountdownOverlay.hide(applicationContext, "filtro religado")
        // Religado (bloco rapido, app ou Configuracoes): volta para ON
        if (!configRepository.load().isEnabled) configRepository.setRunStateQuick(RunState.ON)
        migrateVoicePauseDefaultOnce()
        PlatformRulesStore.refreshIfStaleAsync(applicationContext, serviceScope) {
            serviceScope.launch {
                betaCoordinator?.shutdown()
                betaCoordinator = null
            }
        }
        FilterTileService.requestRefresh(applicationContext)
        evaluator = AreaEvaluator(applicationContext)
        // Reserva da AWS (pelo servidor) para rua/numero e POIs/BRTs que o mapa do celular nao acha
        evaluator.remoteGeocoder = { q, lat, lng ->
            withContext(Dispatchers.IO) {
                com.ligeirinho.filtrocorridas.account.AccountGate.geocode(applicationContext, q, lat, lng, 3000, mode = "address")
            }
        }
        evaluator.remotePoiGeocoder = { q, lat, lng ->
            withContext(Dispatchers.IO) {
                com.ligeirinho.filtrocorridas.account.AccountGate.geocode(applicationContext, q, lat, lng, 3000, mode = "poi")
            }
        }
        evaluator.remoteLog = { msg -> log(msg) }
        chainPlanner = ChainPlanner { address -> evaluator.pointOf(address, configRepository.load()) }
        overlayManager = OverlayManager(this)
        ShizukuTapBridge.init(applicationContext)
        ensureNotificationChannel()
        val initCfg = configRepository.load()
        val mode = CaptureMode.from(initCfg)
        lastLoggedModeLabel = mode.label
        if (initCfg.voiceCommandsEnabled && AccountGate.canUseVoice(applicationContext) && VoiceModelManager.isInstalled(applicationContext)) {
            ensureVoiceListener().warmUpAsync()
        }
        if (initCfg.needsTrafficCheck()) {
            serviceScope.launch(Dispatchers.IO) { ensureRouteAlertPlayer().warmUp() }
        }
        // O status do motor interno faz PING por socket: fora da thread principal, senao o Android
        // bloqueia e o log mostrava "nao pareado/desligado" mesmo com o motor rodando.
        serviceScope.launch(Dispatchers.IO) {
            val appCtx = applicationContext
            log(
                "Servico iniciado (Modo=${mode.label} | Motor interno: ${StandaloneAdbBridge.statusLabel(appCtx)} | " +
                    "Shizuku: ${ShizukuTapBridge.statusLabel(appCtx)})."
            )
            if (StandaloneAdbBridge.isPaired(appCtx) && !StandaloneAdbBridge.isDaemonAlive(appCtx)) {
                val res = StandaloneAdbBridge.connectAndStartDaemon(appCtx)
                if (res.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED) {
                    log("✔ ${res.detail}")
                }
            }
        }
        installCrashLogger()
        AppAnalytics.logFilterActivatedOnce(applicationContext)
        logSessionHeader()
        logPreviousExitReasons()
        startPeriodicScanner()
    }

    /** Cabecalho da sessao: versao, aparelho e TODAS as regras ativas (para reproduzir bugs pelo log). */
    private fun logSessionHeader() {
        val cfg = configRepository.load()
        lastConfigSummary = cfg.debugSummary()
        val version = runCatching {
            val pi = packageManager.getPackageInfo(packageName, 0)
            "${pi.versionName} (${pi.longVersionCode})"
        }.getOrDefault("?")
        log(
            "=== SESSAO v$version • ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} • " +
                "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) • " +
                "GPS=${DriverLocationProvider.current(applicationContext) != null} ==="
        )
        log("[CONFIG] " + lastConfigSummary.entries.joinToString(" | ") { "${it.key}=${it.value}" })
    }

    /** Registra so o que mudou nas regras (ex.: "autoRecusa: true -> false"). */
    private fun logConfigChanges(cfg: FilterConfig) {
        val now = cfg.debugSummary()
        val old = lastConfigSummary
        lastConfigSummary = now
        if (old.isEmpty()) return
        val diff = now.filter { (k, v) -> old[k] != v }.map { (k, v) -> "$k: ${old[k]} -> $v" }
        if (diff.isNotEmpty()) log("[CONFIG-MUDOU] " + diff.joinToString(" | "))
    }

    /**
     * Nome novo na lista de bloqueados (ex.: "caxias shopping"): procura o local no mapa uma vez para
     * bloquear tambem as entradas/nomes diferentes do mesmo lugar (rua + numero + raio de 150 m).
     */
    private fun maybeResolveBlockedTerms(config: FilterConfig) {
        val key = config.blockedKeywords.joinToString("|").lowercase()
        if (key == lastBlockedTermsKey) return
        lastBlockedTermsKey = key
        val pending = config.blockedKeywords.filter { t ->
            t.trim().length >= 4 &&
                !configRepository.isBlockedTermChecked(t) &&
                BlockedMatcher.addressKeyword(t) == null &&
                AddressParser.parse(t).street == null
        }
        if (pending.isEmpty()) return
        serviceScope.launch(Dispatchers.IO) {
            for (t in pending) {
                val place = suspendRunCatching { evaluator.resolveBlockedTerm(t, config) }
                    .logFailure("motor:bloqueado", "Procurar local bloqueado no mapa").getOrNull()
                configRepository.markBlockedTermChecked(t)
                if (place != null) {
                    configRepository.addBlockedPlaces(listOf(place)).forEach { p ->
                        log("[BLOQUEIO] Achei '${p.term}' no mapa: ${p.label}. Entradas com outro nome a até 150 m também ficam bloqueadas.")
                    }
                } else {
                    log("[BLOQUEIO] '${t.trim()}' não é um local com endereço no mapa (bairro/rua?): continua bloqueando pelo nome")
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val eventType = event?.eventType ?: return
        if (!::configRepository.isInitialized || offRequested) return
        val pkg = event.packageName?.toString()?.lowercase().orEmpty()
        val config = configRepository.load()
        val now = System.currentTimeMillis()

        // 1. Mudanca na lista global de janelas (captura instantaneamente pop-up da Uber em 2o plano / SYSTEM_ALERT_WINDOW)
        if (driverFallbackOverlayActive && eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            pkg.isNotEmpty() && pkg != packageName && pkg != fallbackOwner) dismissDriverFallbackOverlay()
        if (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            val state = resolveVisibleDriverState(config, applyAntiOscillationHold = true)
            if (driverFallbackOverlayActive && (!state.isMonitored || state.resolvedPkg != fallbackOwner)) {
                dismissDriverFallbackOverlay()
            }
            if (state.preferredAppSource == "UBER" && state.uberWindowBounds != null) {
                lastUberEventAt = now
                lastUberBackgroundProbeUntil = maxOf(lastUberBackgroundProbeUntil, now + 6000L)
                if (config.debugMode && config.xrayDiagnosticEnabled && now - lastXrayWinEventAt > 4000L) {
                    lastXrayWinEventAt = now
                    log("[RAIO-X WIN-EVENT] ev=WINDOWS_CHANGED | ${buildWindowsXraySummary()}")
                }
            }
            if (state.isMonitored) {
                betaCoordinator?.preemptNow("windows_changed_driver")
                currentForegroundPkg = state.resolvedPkg
            } else if (state.preferredAppSource == "UBER" && state.uberWindowBounds != null) {
                betaCoordinator?.preemptNow("windows_changed_uber_popup")
            }
            syncFloatingPill(config, state.isMonitored)
            return
        }

        if (pkg.isEmpty() || pkg == packageName.lowercase() || pkg in ignoredTransientPackages || pkg.contains("inputmethod")) {
            return
        }

        // Gravadores de tela flutuantes (XRecorder) e janelas PiP nao podem oscilar o foco nem derrubar o card
        if (isRecorderOrFloatingPipEvent(pkg)) {
            return
        }

        // Cliques manuais do motorista na 99/Uber (Aceitar ou X/Recusar) zeram a trava ativa e,
        // quando havia uma oferta em "Você decide" / "Rota real pior", gravam recusa manual no cache curto.
        if (eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            if (isTargetPackage(pkg, config) && now - lastActionAt > 700L) {
                runCatching {
                    val src = event.source
                    val rect = Rect()
                    src?.getBoundsInScreen(rect)
                    val joinedNorm = TextNormalizer.normalize(
                        buildString {
                            event.text.forEach { if (it != null) append(' ').append(it) }
                            event.contentDescription?.let { append(' ').append(it) }
                            src?.text?.let { append(' ').append(it) }
                            src?.contentDescription?.let { append(' ').append(it) }
                        }
                    )
                    val (screenW, screenH) = currentScreenSizePx()
                    fun closeTo(pt: Pair<Float, Float>?): Boolean {
                        if (pt == null || rect.isEmpty) return false
                        return hypot((rect.centerX() - pt.first).toDouble(), (rect.centerY() - pt.second).toDouble()) <= 180.0
                    }
                    val looksLikeAccept = joinedNorm.contains("aceitar") ||
                        joinedNorm.contains("accept") ||
                        joinedNorm.contains("tenho interesse") ||
                        closeTo(lastOfferAcceptTapPoint)
                    if (looksLikeAccept) {
                        val hadCountdown = cancelPendingAutoAction("toque manual em Aceitar")
                        offerCycleGuard.clearActiveLock()
                        if (hadCountdown && overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                            resetActiveBannerOffer()
                        }
                    } else {
                        val looksLikeRejectText = joinedNorm == "x" ||
                            joinedNorm.contains("fechar") ||
                            joinedNorm.contains("recusar") ||
                            joinedNorm.contains("cancelar") ||
                            joinedNorm.contains("close") ||
                            joinedNorm.contains("dismiss") ||
                            joinedNorm.contains("nao afeta")
                        val looksLikeTopRejectButton = !rect.isEmpty &&
                            rect.centerY() < screenH * 0.45f &&
                            rect.width() <= screenW * 0.45f &&
                            rect.height() <= screenH * 0.12f
                        val isActiveCountdownApp = activeAutoActionApp.isNotEmpty() && if (activeAutoActionApp.equals("UBER", true)) {
                            uberPkgKeywords.any { pkg.contains(it) }
                        } else {
                            nineNinePkgKeywords.any { pkg.contains(it) }
                        }
                        if (hasActiveAutoActionCountdown() &&
                            isActiveCountdownApp &&
                            (rect.isEmpty || rect.centerY() <= screenH * 0.70f) &&
                            (looksLikeRejectText || closeTo(lastOfferRejectTapPoint) || looksLikeTopRejectButton)
                        ) {
                            cancelPendingAutoAction("toque manual em Recusar")
                            offerCycleGuard.clearActiveLock()
                            if (overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                                resetActiveBannerOffer()
                            }
                        } else if (offerCycleGuard.hasPendingManualDecision() &&
                            offerCycleGuard.activeAppSource()?.let { activeApp ->
                                val expectedPkgMatch = if (activeApp.equals("UBER", true)) {
                                    uberPkgKeywords.any { pkg.contains(it) }
                                } else {
                                    nineNinePkgKeywords.any { pkg.contains(it) }
                                }
                                expectedPkgMatch
                            } == true &&
                            (rect.isEmpty || rect.centerY() <= screenH * 0.70f)
                        ) {
                            if (looksLikeRejectText || closeTo(lastOfferRejectTapPoint) || looksLikeTopRejectButton) {
                                offerCycleGuard.commitUserRejectedToCache(now)?.let { rejected ->
                                    ledger.onUserRejected(rejected.offer)
                                    recordTelemetryRejectedOnce(rejected.offer, config, now)
                                    log("[CACHE-OFERTA] Você recusou manualmente: salvei no cache caso toque de novo")
                                }
                                offerCycleGuard.clearActiveLock()
                            }
                        }
                    }
                }
            }
            return
        }

        // 2. Sinais da Uber (1o plano ou popup em 2o plano sobre launcher/WhatsApp/99): abre sonda silenciosa sem piscar o pill
        // Ignora notificacoes comuns (promocoes/resumo) para nao disparar 7s de OCR em segundo plano a toa.
        if (eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
            config.uberModuleEnabled && uberPkgKeywords.any { pkg.contains(it) }
        ) {
            lastUberEventAt = now
            lastUberBackgroundProbeUntil = maxOf(lastUberBackgroundProbeUntil, now + 7000L)
            betaCoordinator?.preemptNow("uber_probe_event")
            if (config.debugMode && config.xrayDiagnosticEnabled && now - lastXrayWinEventAt > 4000L) {
                lastXrayWinEventAt = now
                log("[RAIO-X WIN-EVENT] ev=$eventType pkg=$pkg | ${buildWindowsXraySummary()}")
            }
        }

        // Se o modulo Uber estiver desligado (modo 99_EXCLUSIVO), ignora completamente eventos da Uber
        val isEnabledDriverPkg = isTargetPackage(pkg, config)
        if (eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
            (isEnabledDriverPkg || eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        ) {
            val state = resolveVisibleDriverState(config, applyAntiOscillationHold = true)
            // Evita piscar "App em tela: com.app99.driver (ignorado)" quando as janelas estao em transicao por 1 quadro
            if (isEnabledDriverPkg && !state.isMonitored && !state.hasFullscreenNonDriverApp && state.resolvedPkg.isEmpty()) {
                return
            }
            val resolvedPkg = state.resolvedPkg.ifEmpty { pkg }
            if (state.isMonitored) {
                betaCoordinator?.preemptNow("driver_foreground_event")
            }
            if (state.isMonitored || state.hasFullscreenNonDriverApp || isEnabledDriverPkg) {
                currentForegroundPkg = resolvedPkg
            }
            syncFloatingPill(config, state.isMonitored)

            if (config.debugMode && (resolvedPkg != lastLoggedPkg || state.isMonitored != lastLoggedMonitored)) {
                lastLoggedPkg = resolvedPkg
                lastLoggedMonitored = state.isMonitored
                log("App em tela: $resolvedPkg (${if (state.isMonitored) "MONITORADO" else "ignorado"})")
            }
        }
    }

    private fun isRecorderOrFloatingPipEvent(pkg: String): Boolean {
        if (recorderOverlayKeywords.any { pkg.contains(it) }) {
            return true
        }
        if (pipMediaKeywords.any { pkg.contains(it) }) {
            val (screenW, screenH) = currentScreenSizePx()
            val winRect = Rect()
            var hasFullscreenWindow = false
            try {
                windows?.forEach { win ->
                    val wPkg = win.root?.packageName?.toString()?.lowercase().orEmpty()
                    if (wPkg == pkg) {
                        win.getBoundsInScreen(winRect)
                        if (winRect.height() >= (screenH * 0.72f).toInt() && winRect.width() >= (screenW * 0.85f).toInt()) {
                            hasFullscreenWindow = true
                        }
                    }
                }
            } catch (e: Exception) {
                AppLog.failure("janelas:gravador", "Ler janelas (gravador/janela flutuante)", e, everyMs = 10 * 60_000L)
            }
            if (!hasFullscreenWindow) return true
        }
        return false
    }

    private fun isUberWindowMatch(win: AccessibilityWindowInfo): Boolean {
        val wPkg = win.root?.packageName?.toString()?.lowercase().orEmpty()
        val wTitle = win.title?.toString()?.lowercase().orEmpty()
        return uberPkgKeywords.any { wPkg.contains(it) } ||
            (wPkg.isEmpty() && wTitle.contains("uber"))
    }

    private fun isNineNineWindowMatch(win: AccessibilityWindowInfo): Boolean {
        val wPkg = win.root?.packageName?.toString()?.lowercase().orEmpty()
        return nineNinePkgKeywords.any { wPkg.contains(it) }
    }

    private fun isFloatingUtilityPackage(pkg: String, rect: Rect, screenW: Int, screenH: Int, winType: Int): Boolean {
        if (pkg in ignoredTransientPackages || pkg.contains("inputmethod")) return true
        if (winType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY || winType == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return true
        if (recorderOverlayKeywords.any { pkg.contains(it) }) return true
        if (pipMediaKeywords.any { pkg.contains(it) } &&
            (rect.height() < (screenH * 0.72f).toInt() || rect.width() < (screenW * 0.85f).toInt())
        ) {
            return true
        }
        return false
    }

    /**
     * Fonte unica de verdade do estado visivel em tela usando Z-order real (win.layer decrescente):
     * - Em modo exclusivo (SINGLE_99 ou SINGLE_UBER), ignora completamente o outro app de corrida.
     * - Em modo simultaneo (DUAL), compara a camada visual real (win.layer) para nao oscilar nem deixar
     *   janelas pausadas da Uber/99 em segundo plano roubarem o foco.
     * - Ignora bolhas pequenas (< 18% da altura), gravador XRecorder e YouTube em PiP.
     */
    internal fun resolveVisibleDriverState(
        config: FilterConfig,
        applyAntiOscillationHold: Boolean = true
    ): VisibleDriverState {
        val mode = CaptureMode.from(config)
        if (mode == CaptureMode.NONE) {
            return VisibleDriverState(false, "", null, null, false)
        }

        val (screenW, screenH) = currentScreenSizePx()
        val minCardWindowHeight = (screenH * 0.18f).toInt()
        val fullscreenHeight = (screenH * 0.72f).toInt()
        val now = System.currentTimeMillis()
        val ownPkg = packageName.lowercase()

        var topUberRect: Rect? = null
        var topUberLayer = Int.MIN_VALUE
        var top99Pkg = ""
        var top99Rect: Rect? = null
        var top99Layer = Int.MIN_VALUE
        var topOtherFullscreenPkg = ""
        var topOtherFullscreenLayer = Int.MIN_VALUE
        var topOwnSettingsLayer = Int.MIN_VALUE

        try {
            val activeWindows = windows?.sortedByDescending { it.layer }.orEmpty()
            val rect = Rect()
            for (win in activeWindows) {
                val wPkg = win.root?.packageName?.toString()?.lowercase().orEmpty()
                win.getBoundsInScreen(rect)

                if (wPkg == ownPkg) {
                    if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        rect.height() >= fullscreenHeight &&
                        win.layer > topOwnSettingsLayer
                    ) {
                        topOwnSettingsLayer = win.layer
                    }
                    continue
                }

                if (isFloatingUtilityPackage(wPkg, rect, screenW, screenH, win.type)) {
                    continue
                }

                val isUberWin = (mode == CaptureMode.DUAL || mode == CaptureMode.SINGLE_UBER) &&
                    rect.height() >= minCardWindowHeight &&
                    isUberWindowMatch(win)
                val is99Win = (mode == CaptureMode.DUAL || mode == CaptureMode.SINGLE_99) &&
                    rect.height() >= minCardWindowHeight &&
                    isNineNineWindowMatch(win)

                if (isUberWin) {
                    val existingH = topUberRect?.height() ?: Int.MAX_VALUE
                    val candidateIsOverlay = rect.height() < fullscreenHeight
                    val existingIsFullscreen = topUberRect != null && existingH >= fullscreenHeight
                    if (topUberRect == null || win.layer > topUberLayer || (win.layer == topUberLayer && candidateIsOverlay && existingIsFullscreen)) {
                        topUberRect = Rect(rect)
                        topUberLayer = win.layer
                    }
                } else if (is99Win) {
                    // 21/11: janelinha estreita da 99 (bolha/atalho de voz "OK, corrida cancelada") por cima da
                    // NOSSA tela cheia nao e tela da 99 — fazia o app ler a propria tela e cancelar a corrida #29.
                    val narrow = rect.width() < (screenW * 0.70f).toInt() && rect.height() < fullscreenHeight
                    if (narrow && topOwnSettingsLayer > Int.MIN_VALUE) continue
                    if (win.layer > top99Layer) {
                        top99Layer = win.layer
                        top99Pkg = wPkg.ifEmpty { "com.app99.driver" }
                        top99Rect = Rect(rect)
                    }
                } else if (com.ligeirinho.filtrocorridas.BuildConfig.DEBUG && config.debugMode && debugExtraPkgKeywords.any { wPkg.contains(it) } && rect.height() >= minCardWindowHeight) {
                    if (win.layer > top99Layer) {
                        top99Layer = win.layer
                        top99Pkg = wPkg
                    }
                } else if (wPkg.isNotEmpty() && rect.height() >= fullscreenHeight && rect.width() >= (screenW * 0.80f).toInt()) {
                    if (win.layer > topOtherFullscreenLayer) {
                        topOtherFullscreenLayer = win.layer
                        topOtherFullscreenPkg = wPkg
                    }
                }
            }
        } catch (e: Exception) {
            AppLog.failure("janelas:estado", "Ler janelas para achar o app da corrida", e, everyMs = 10 * 60_000L)
        }

        val topDriverLayer = maxOf(topUberLayer, top99Layer)
        // Se a nossa propria tela de configuracao esta em tela cheia na frente e nao ha card Uber por cima, pausa captura
        if (topOwnSettingsLayer >= topDriverLayer && topOwnSettingsLayer > Int.MIN_VALUE) {
            return VisibleDriverState(
                isMonitored = false,
                resolvedPkg = ownPkg,
                preferredAppSource = null,
                uberWindowBounds = null,
                hasFullscreenNonDriverApp = true
            )
        }

        // Verifica se outro app em tela cheia (ex: Launcher, WhatsApp, Chrome, Settings) esta ACIMA dos apps de corrida
        val nonDriverOnTop = topOtherFullscreenLayer > topDriverLayer && topOtherFullscreenLayer > Int.MIN_VALUE
        val hasFullscreenNonDriver = nonDriverOnTop || topOwnSettingsLayer > topDriverLayer

        if (!hasFullscreenNonDriver) {
            if (topUberRect != null && (top99Layer == Int.MIN_VALUE || topUberLayer >= top99Layer)) {
                lastMonitoredConfirmedAt = now
                return VisibleDriverState(
                    isMonitored = true,
                    resolvedPkg = "com.ubercab.driver",
                    preferredAppSource = "UBER",
                    uberWindowBounds = topUberRect,
                    hasFullscreenNonDriverApp = false
                )
            }
            if (top99Layer > Int.MIN_VALUE) {
                lastMonitoredConfirmedAt = now
                return VisibleDriverState(
                    isMonitored = true,
                    resolvedPkg = top99Pkg,
                    preferredAppSource = "99",
                    uberWindowBounds = null,
                    hasFullscreenNonDriverApp = false,
                    nineNineWindowBounds = top99Rect
                )
            }
        }

        // Fallback via rootInActiveWindow quando windows estiver vazio/em transicao
        val rootPkg = rootInActiveWindow?.packageName?.toString()?.lowercase().orEmpty()
        if (rootPkg == ownPkg) {
            return VisibleDriverState(false, ownPkg, null, null, true)
        }
        if (rootPkg.isNotEmpty() &&
            !hasFullscreenNonDriver &&
            rootPkg !in ignoredTransientPackages &&
            !rootPkg.contains("inputmethod") &&
            !recorderOverlayKeywords.any { rootPkg.contains(it) } &&
            !pipMediaKeywords.any { rootPkg.contains(it) }
        ) {
            if (isTargetPackage(rootPkg, config)) {
                val src = if (uberPkgKeywords.any { rootPkg.contains(it) }) "UBER" else "99"
                lastMonitoredConfirmedAt = now
                return VisibleDriverState(true, rootPkg, src, null, false)
            }
        }

        // Hold curto anti-oscilacao (1,2s) caso nao haja app nao-monitorado cobrindo em tela cheia
        if (applyAntiOscillationHold &&
            !hasFullscreenNonDriver &&
            topOtherFullscreenPkg.isEmpty() &&
            now - lastMonitoredConfirmedAt < 1200L &&
            isTargetPackage(currentForegroundPkg, config)
        ) {
            val src = if (uberPkgKeywords.any { currentForegroundPkg.contains(it) }) "UBER" else "99"
            return VisibleDriverState(true, currentForegroundPkg, src, null, false)
        }

        val nonDriverPkg = topOtherFullscreenPkg.ifEmpty { rootPkg }
        return VisibleDriverState(
            isMonitored = false,
            resolvedPkg = nonDriverPkg,
            preferredAppSource = null,
            uberWindowBounds = null,
            hasFullscreenNonDriverApp = hasFullscreenNonDriver || topOtherFullscreenPkg.isNotEmpty()
        )
    }

    private fun detectScreenWindowContext(config: FilterConfig): Pair<String?, Rect?> {
        val state = resolveVisibleDriverState(config, applyAntiOscillationHold = true)
        return state.preferredAppSource to state.uberWindowBounds
    }

    /** App de motorista na frente, para as cores do botao: 99 = amarelo, Uber = preto. */
    private fun floatingBrand(config: FilterConfig): String {
        val pkg = currentForegroundPkg.lowercase()
        return when {
            uberPkgKeywords.any { pkg.contains(it) } -> "UBER"
            pkg.contains("99") -> "99"
            config.nineNineModuleEnabled && !config.uberModuleEnabled -> "99"
            else -> "UBER"
        }
    }

    /** Toque no icone da ampulheta: abre o Ligeirinho (sem passar pelas configuracoes do Android). */
    private fun openMainApp() {
        runCatching {
            val intent = Intent(this, com.ligeirinho.filtrocorridas.ui.MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            startActivity(intent)
            log("[BOTAO] Abri o app pelo ícone do botão flutuante")
        }.onFailure { log("[BOTAO] ⚠ Falha ao abrir o app: ${it.message}") }
    }

    private fun syncFloatingPill(config: FilterConfig, isMonitoredApp: Boolean) {
        if (offRequested || !::overlayManager.isInitialized) return
        if (!isMonitoredApp) {
            stopRouteAlert()
            stopVoiceWindow()
            consecutiveNullOcrTicks = 0
            cancelPendingAutoAction("saiu do app de corrida")
            activeAsyncTrafficJob?.cancel()
            activeAsyncTrafficJob = null
            offerCycleGuard.clearActiveLock()
            overlayManager.hideBanner()
            resetActiveBannerOffer()
            if (heartPromptPolicy.onMonitoredAppLeft() == HeartPromptPolicy.Action.HIDE) {
                overlayManager.hideHeartPrompt()
            }
        }
        val activeLock = if (dualCoordinator.isActive(config)) dualCoordinator.primaryRide else null
        // Fica DENTRO do botao ON, numa linha pequena embaixo (como o tempo do OFF): "1 corrida 99"
        val lockBadgeText = activeLock?.let { lock ->
            val n = if (dualCoordinator.queuedRide != null) 2 else 1
            "$n ${if (n == 1) "corrida" else "corridas"} ${lock.appSource}"
        }
        overlayManager.updateFloatingControl(
            // "O tempo todo": fica por cima de qualquer app (nao so da 99/Uber)
            visible = config.floatingButtonEnabled && (isMonitoredApp || config.floatingButtonAlwaysOnTop),
            sizeLevel = config.floatingButtonSize,
            runState = config.runState,
            onToggleFilter = {
                // Ciclo de 3 toques: ON -> PAUSA (so le) -> OFF (desliga a leitura de tela)
                val latest = configRepository.load()
                when (latest.runState) {
                    RunState.ON -> {
                        configRepository.setRunStateQuick(RunState.PAUSED)
                        betaCoordinator?.onPauseOrScreenOff()
                        dismissDriverFallbackOverlay()
                        cancelPendingAutoAction("filtro pausado no botão flutuante")
                        stopVoiceWindow()
                        offerCycleGuard.clearActiveLock()
                        overlayManager.hideBanner()
                        syncFloatingPill(latest.copy(actionsPaused = true), true)
                        log("Filtro em PAUSA pelo botao flutuante: so leitura, sem aceitar/recusar")
                    }
                    RunState.PAUSED -> turnOffScreenReading("botao flutuante")
                    RunState.OFF -> {
                        configRepository.setRunStateQuick(RunState.ON)
                        syncFloatingPill(latest.copy(isEnabled = true, actionsPaused = false), true)
                        log("Filtro LIGADO pelo botao flutuante")
                    }
                }
            },
            onLongPressFavorite = {
                triggerHeartPrompt(passengerName = null, fromRating = false)
            },
            rideLockBadgeText = lockBadgeText,
            brand = floatingBrand(config),
            onOpenApp = { openMainApp() },
            onReleaseRideLock = {
                val releasedApp = dualCoordinator.primaryRide?.appSource
                val rel = dualCoordinator.releaseManually()
                if (rel != null) {
                    if (releasedApp != null && ::ledger.isInitialized) {
                        runCatching { ledger.onManualUnlock(releasedApp, System.currentTimeMillis()) }
                    }
                    lastActiveRideScreenAt = 0L
                    lastFingerprint = ""
                    lastSavedShotFingerprint = ""
                    offerCycleGuard.clearActiveLock()
                    log(rel.message)
                    val latestCfg = configRepository.load()
                    syncFloatingPill(latestCfg, true)
                    overlayManager.showRideStatus(
                        decision = Decision.INSIDE_AREA,
                        headline = "Trava liberada",
                        detailLine = rel.message,
                        autoHideMs = 3000L
                    )
                }
            }
        )
    }

    /**
     * OFF: desliga o proprio servico de Acessibilidade (apps de banco deixam de reclamar).
     * Para religar: bloco "Filtro" nas Configuracoes rapidas ou o botao ligar dentro do app.
     */
    private fun turnOffScreenReading(origin: String) {
        if (offRequested) return
        offRequested = true
        dismissDriverFallbackOverlay()
        betaCoordinator?.preemptNow("service_off")
        UsageTelemetry.flushOnShiftEnd(applicationContext)
        cancelPendingAutoAction("filtro desligado")
        stopVoiceWindow()
        heartPromptPolicy.reset()
        configRepository.setRunStateQuick(RunState.OFF)
        log("Filtro DESLIGADO ($origin): leitura de tela desligada. Religue pelo bloco 'Filtro' das Configuracoes rapidas ou pelo app.")
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                android.widget.Toast.makeText(applicationContext, R.string.servico_filtro_desligado_leitura_de_tela,
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
            val pillPos = runCatching { overlayManager.floatingPillPosition() }.getOrNull()
            runCatching { overlayManager.hideAll() }
            runCatching { ledger.flush() }
            val cfgOff = configRepository.load()
            if (cfgOff.floatingButtonEnabled) {
                OffCountdownOverlay.show(applicationContext, cfgOff.offButtonMinutes, pillPos?.first, pillPos?.second)
            }
            FilterTileService.requestRefresh(applicationContext)
            disableSelf()
        }
    }

    private fun startPeriodicScanner() {
        scannerLoopJob?.cancel()
        consecutiveNullOcrTicks = 0
        cancelPendingAutoAction("scanner reiniciado", logIfCancelled = false)
        activeAsyncTrafficJob?.cancel()
        activeAsyncTrafficJob = null
        offerCycleGuard.clearActiveLock()
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        lastTelemetryOnlineTickAt = System.currentTimeMillis()
        scannerLoopJob = serviceScope.launch {
            while (isActive) {
                var nextDelayMs = 780L
                try {
                    val config = configRepository.load()
                    if (!config.isEnabled) {
                        // Desligado pela tela do app: solta a Acessibilidade de verdade
                        turnOffScreenReading("app")
                        break
                    }
                    // Tela apagada: nao gasta bateria tirando print nem rodando OCR
                    if (powerManager != null && !powerManager.isInteractive) {
                        betaCoordinator?.onPauseOrScreenOff()
                        dismissDriverFallbackOverlay()
                        lastTelemetryOnlineTickAt = System.currentTimeMillis()
                        if (heartPromptPolicy.onMonitoredAppLeft() == HeartPromptPolicy.Action.HIDE) {
                            overlayManager.hideHeartPrompt()
                        }
                        ledger.tickWork(System.currentTimeMillis(), config.runState)
                        delay(3000L)
                        continue
                    }
                    val now = System.currentTimeMillis()
                    if (heartPromptPolicy.isRatingPromptVisible()) {
                        // Aviso de favoritar aberto na avaliacao: le mais rapido (~0,55s) para sumir na hora ao finalizar
                        nextDelayMs = 550L
                    } else if (config.batterySaverInRide &&
                        (dualCoordinator.primaryRide != null || now - lastActiveRideScreenAt <= 15_000L) &&
                        now - lastOfferSeenAt > 4_000L
                    ) {
                        nextDelayMs = 1500L
                    }
                    logConfigChanges(config)
                    maybeResolveBlockedTerms(config)
                    val mode = CaptureMode.from(config)
                    if (!dualCoordinator.isActive(config) && (dualCoordinator.primaryRide != null || dualCoordinator.queuedRide != null)) {
                        dualCoordinator.reset()
                    }
                    if (mode.label != lastLoggedModeLabel) {
                        lastLoggedModeLabel = mode.label
                        log("Modo de captura atualizado: ${mode.label}")
                    }

                    if (config.favoriteAlertsEnabled && now - lastFavoriteAlertCheckAt > 25_000L) {
                        lastFavoriteAlertCheckAt = now
                        checkUpcomingFavoriteAlerts()
                    }

                    if (now - lastAdbWatchCheckAt > 5_000L) {
                        lastAdbWatchCheckAt = now
                        maybeAutoWatchStandaloneAdb(config)
                    }

                    val state = resolveVisibleDriverState(config, applyAntiOscillationHold = true)
                    val ownPkg = packageName.lowercase()
                    val inOwnSettings = rootInActiveWindow?.packageName?.toString()?.lowercase() == ownPkg ||
                        state.resolvedPkg == ownPkg

                    val hasQuietUberProbe = !inOwnSettings &&
                        config.uberModuleEnabled &&
                        (now <= lastUberBackgroundProbeUntil || now - lastUberOfferSeenAt < 3000L)

                    if (state.isMonitored && state.resolvedPkg.isNotEmpty()) {
                        currentForegroundPkg = state.resolvedPkg
                    }
                    // App em primeiro plano mudou (99 / Uber / outro): ajuda a entender "por que nao leu"
                    val fgKey = if (state.isMonitored) state.resolvedPkg else "outro:${state.resolvedPkg}"
                    if (fgKey != lastLoggedForeground) {
                        lastLoggedForeground = fgKey
                        val desc = if (state.isMonitored) state.resolvedPkg + " (monitorado)" else state.resolvedPkg.ifEmpty { "?" } + " (ignorado)"
                        log("[APP] Primeiro plano: $desc")
                    }
                    syncFloatingPill(config, state.isMonitored)
                    ledger.tickWork(now, config.runState)
                    maybeRecordTelemetryOnlineAndFlush(now, config)
                    maybeLogStatus(now, config, state.isMonitored)

                    val hasOpenStableRide = ledger.hasOpenRide() ||
                        dualCoordinator.primaryRide != null ||
                        dualCoordinator.queuedRide != null

                    if (driverFallbackOverlayActive && (!state.isMonitored || state.resolvedPkg != fallbackOwner ||
                            config.actionsPaused || hasOpenStableRide || !platformSettingsFor(config.vehicleProfile).isMasterEnabled())) {
                        dismissDriverFallbackOverlay()
                    }
                    if (config.isEnabled && (state.isMonitored || hasQuietUberProbe)) {
                        betaCoordinator?.preemptNow(if (state.isMonitored) "stable_driver_monitored" else "quiet_uber_probe")
                        scanActiveScreen(
                            config = config,
                            visibleState = state,
                            quietProbeOnly = !state.isMonitored
                        )
                    } else {
                        val isKeyguardLocked = keyguardManager?.isKeyguardLocked == true
                        val canRunBetaIdle = config.isEnabled &&
                            !config.actionsPaused &&
                            !state.isMonitored &&
                            !hasQuietUberProbe &&
                            !inOwnSettings &&
                            !isKeyguardLocked &&
                            !hasOpenStableRide &&
                            (now - lastActiveRideScreenAt > 15_000L)
                        if (canRunBetaIdle) {
                            val betaSettings = platformSettingsFor(config.vehicleProfile)
                            if (betaSettings.isAvailableInBuild &&
                                betaSettings.isMasterEnabled() &&
                                betaSettings.getEnabledPlatforms().isNotEmpty()
                            ) {
                                val eligibility = PlatformEligibilityContext(
                                    serviceEnabled = config.isEnabled,
                                    licenseValid = AccountGate.isLicensed(applicationContext),
                                    screenInteractive = powerManager?.isInteractive != false,
                                    keyguardLocked = isKeyguardLocked,
                                    userPaused = config.actionsPaused,
                                    hasActiveOrQueuedStableRide = hasOpenStableRide,
                                    hasQuietUberProbeActive = hasQuietUberProbe,
                                    hasPendingStableActions = hasActiveAutoActionCountdown() || isRouteCheckInFlight(),
                                    hasVisibleStableDriverWindow = state.isMonitored,
                                    isOwnSettingsOpen = inOwnSettings,
                                    hasStableOverlayVisible = overlayManager.isBannerVisible()
                                )
                                ensureBetaCoordinator(config.vehicleProfile).launchTickIfEligible(serviceScope, eligibility)
                            } else {
                                betaCoordinator?.preemptNow("beta_disabled")
                            }
                        } else {
                            betaCoordinator?.preemptNow("beta_ineligible_idle")
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Erro no scanner", e)
                    val t = System.currentTimeMillis()
                    if (t - lastScannerErrorLogAt > 10_000L) {
                        lastScannerErrorLogAt = t
                        val where = e.stackTrace.take(4).joinToString(" < ") {
                            "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}"
                        }
                        log("⚠ ERRO no leitor: ${AppLog.brief(e)} @ $where")
                    }
                }
                delay(nextDelayMs)
            }
        }
    }

    private fun isTargetPackage(pkg: String, config: FilterConfig): Boolean {
        if (pkg.isEmpty() || pkg == packageName.lowercase()) return false
        if (config.nineNineModuleEnabled && nineNinePkgKeywords.any { pkg.contains(it) }) return true
        if (config.uberModuleEnabled && uberPkgKeywords.any { pkg.contains(it) }) return true
        if (com.ligeirinho.filtrocorridas.BuildConfig.DEBUG && config.debugMode && debugExtraPkgKeywords.any { pkg.contains(it) }) return true
        return false
    }

    private suspend fun scanActiveScreen(
        config: FilterConfig,
        visibleState: VisibleDriverState,
        quietProbeOnly: Boolean = false
    ) {
        // Sem licenca valida (login, plano, este celular) o leitor de tela nao faz nada
        if (!licenseAllowsWork()) return
        // Usa exclusivamente takeScreenshot + ML Kit OCR + Roteador Modular (99 / Uber) + Inspecao Visual de Pixels
        // Uma janela de terceiro não é prova de oferta, mesmo após evento recente da Uber.
        if (quietProbeOnly && visibleState.uberWindowBounds == null) return
        val frameStartedAt = System.currentTimeMillis()
        val frameStartMono = android.os.SystemClock.elapsedRealtime()
        val readers = readersFor(config.vehicleProfile)
        val adaptiveOcr = adaptiveOcrFor(config.vehicleProfile)
        fun remainingMs() = DriverAdaptiveOcr.OCR_TIMEOUT_MS - (android.os.SystemClock.elapsedRealtime() - frameStartMono)
        fun stillCurrent(): Boolean {
            if (remainingMs() <= 0 || offRequested || !running) return false
            val latest = configRepository.load()
            if (!latest.isEnabled || latest.actionsPaused != config.actionsPaused || !latest.sameVehicleSession(config) || CaptureMode.from(latest) != CaptureMode.from(config)) return false
            val actual = resolveVisibleDriverState(latest, applyAntiOscillationHold = false)
            return actual.isMonitored && actual.resolvedPkg == visibleState.resolvedPkg &&
                actual.uberWindowBounds == visibleState.uberWindowBounds
        }
        val betaRects = buildList {
            addAll(betaCoordinator?.currentOverlayExclusionRects().orEmpty())
            if (driverFallbackOverlayLazy.isInitialized()) {
                addAll(driverFallbackOverlayLazy.value.currentExclusionRects(android.os.SystemClock.elapsedRealtime()))
            }
        }
        val ownBannerRange = QuietUberProbeGuard.mergeExclusionVerticalRange(
            stableRange = overlayManager.visibleBannerVerticalRange(),
            betaExclusionRects = betaRects
        )
        // Um título no nosso card não pode manter a própria modalidade ativa.
        fun outsideBeta(lines: List<Pair<String, Rect?>>) = if (betaRects.isEmpty()) lines else
            lines.filterNot { (_, box) -> box != null && betaRects.any { it.contains(box.centerX(), box.centerY()) } }
        val bitmap = captureScreenBitmapWithBetaCooldownRetry() ?: return
        val width = bitmap.width
        val height = bitmap.height
        val captureMode = CaptureMode.from(config)
        val effectiveOwnBannerRange = sanitizeOwnBannerRange(ownBannerRange, height)

        var legacyVisionText: Text? = null
        val orderedLines: List<Pair<String, Rect?>>
        val rawTextLines: List<String>
        var ocrParsed: ParsedRideOffer?

        if (config.adaptiveDriverOcrEnabled) {
            val pass1 = adaptiveOcr.recognizeFirstPass(
                bitmap = bitmap,
                packageKey = visibleState.resolvedPkg.ifBlank { visibleState.preferredAppSource ?: "driver" },
                captureMode = captureMode,
                uberWindowBounds = visibleState.uberWindowBounds,
                recognizer = textRecognizer,
                nineNineWindowBounds = visibleState.nineNineWindowBounds,
                allowSingle99Crop = true
            )
            if (pass1.failed || remainingMs() <= 0) return
            var curLines = outsideBeta(pass1.orderedLines)
            ocrParsed = withContext(Dispatchers.Default) {
                readers.parseOrderedLines(
                    orderedLines = curLines,
                    bitmap = bitmap,
                    screenWidth = width,
                    screenHeight = height,
                    config = config,
                    preferredAppSource = visibleState.preferredAppSource,
                    uberWindowBounds = visibleState.uberWindowBounds,
                    ownBannerRange = effectiveOwnBannerRange
                )
            }
            val firstTexts = curLines.map { it.first }
            val firstHeader = DriverModalityFallback.detectHeader(visibleState.preferredAppSource.orEmpty(), firstTexts)
            if (firstHeader == null && ocrParsed == null && remainingMs() > 0 &&
                DriverAdaptiveOcr.shouldAttemptSecondPass(firstTexts)) {
                val retryLines = kotlinx.coroutines.withTimeoutOrNull(remainingMs()) {
                    adaptiveOcr.recognizeSecondPassRetry(bitmap, pass1.cropUsed, pass1.scaleUsed, textRecognizer)
                }?.let { outsideBeta(it) } ?: return
                if (retryLines.isNotEmpty()) {
                    val retryParsed = withContext(Dispatchers.Default) {
                        readers.parseOrderedLines(
                            orderedLines = retryLines,
                            bitmap = bitmap,
                            screenWidth = width,
                            screenHeight = height,
                            config = config,
                            preferredAppSource = visibleState.preferredAppSource,
                            uberWindowBounds = visibleState.uberWindowBounds,
                            ownBannerRange = effectiveOwnBannerRange
                        )
                    }
                    if (retryParsed != null || DriverModalityFallback.detectHeader(
                            visibleState.preferredAppSource.orEmpty(), retryLines.map { it.first }) != null) {
                        ocrParsed = retryParsed
                        curLines = retryLines
                    }
                }
            }
            orderedLines = curLines
            rawTextLines = orderedLines.map { it.first }
        } else {
            val recognized = recognizeText(bitmap)
            legacyVisionText = recognized ?: return
            orderedLines = outsideBeta(legacyVisionText.textBlocks
                .flatMap { it.lines }
                .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
                .map { it.text to it.boundingBox })
            rawTextLines = orderedLines.map { it.first }
            ocrParsed = withContext(Dispatchers.Default) {
                readers.parseOrderedLines(
                    orderedLines = orderedLines,
                    bitmap = bitmap,
                    screenWidth = width,
                    screenHeight = height,
                    config = config,
                    preferredAppSource = visibleState.preferredAppSource,
                    uberWindowBounds = visibleState.uberWindowBounds,
                    ownBannerRange = effectiveOwnBannerRange
                )
            }
        }
        statFrames++
        statOcrMsTotal += System.currentTimeMillis() - frameStartedAt

        if (!stillCurrent()) {
            dismissDriverFallbackOverlay()
            return
        }
        // Um cabeçalho específico reserva o frame para leitura, mesmo se o parser estável o aceitou.
        // Desmarcar a modalidade suprime o cartão, sem devolver o frame às automações.
        val parent = visibleState.preferredAppSource.orEmpty()
        val header = DriverModalityFallback.detectHeader(parent, rawTextLines)
        if (header != null) {
            val pending = hasActiveAutoActionCountdown() || isRouteCheckInFlight()
            cancelPendingAutoAction("modalidade somente leitura")
            activeAsyncTrafficJob?.cancel()
            activeAsyncTrafficJob = null
            stopVoiceWindow()
            if (!quietProbeOnly && !pending && fallbackAllowed(config, header, visibleState.resolvedPkg)) {
                tryHandleDriverModalityFallback(config, visibleState, orderedLines, width, height)
            } else dismissDriverFallbackOverlay()
            return
        }
        if (driverFallbackOverlayActive) dismissDriverFallbackOverlay()

        // "Voce esta online/offline": o painel de Ganhos so conta horas com voce online
        if (!quietProbeOnly && visibleState.isMonitored) {
            DriverPresence.detect(rawTextLines)?.let { online ->
                val app = visibleState.preferredAppSource
                    ?: if (visibleState.resolvedPkg.contains("ubercab")) "UBER" else "99"
                val nowP = System.currentTimeMillis()
                if (lastPresenceValue[app] != online || nowP - (lastPresenceAt[app] ?: 0L) > 30_000L) {
                    lastPresenceValue[app] = online
                    lastPresenceAt[app] = nowP
                    ledger.onPresence(app, online, nowP)
                }
            }
        }

        val pendingShotBytes: ByteArray?
        val isPostVoiceAcceptResidual = ocrParsed != null &&
            ocrParsed.isRideOffer &&
            isWithinPostVoiceAcceptCooldown(ocrParsed, System.currentTimeMillis())
        val isLockedSameRide = (ocrParsed != null && ocrParsed.isRideOffer && offerCycleGuard.isActiveOffer(ocrParsed)) ||
            isPostVoiceAcceptResidual
        // Captura silenciosa do print LIMPO (sem o card do Ligeirinho por cima) no instante em que a oferta
        // ou aviso de Confirmar/Continuar aparece: pronto para o Historico e para o Simulador Ao Vivo!
        pendingShotBytes = if (
            ocrParsed != null &&
            config.saveRideScreenshotsEnabled &&
            (
                (ocrParsed.isRideOffer && !isLockedSameRide && ocrParsed.fingerprint != lastFingerprint && ocrParsed.fingerprint != lastSavedShotFingerprint) ||
                    (config.debugMode && (ocrParsed.isContinuePrompt || ocrParsed.isCancelledScreen) && System.currentTimeMillis() - lastContinueClickAt > 8_000L)
            )
        ) {
            withContext(Dispatchers.Default) { encodeRideScreenshotJpeg(bitmap) }
        } else {
            null
        }
        if (ocrParsed == null) {
            statUnmatched++
            consecutiveNullOcrTicks++
            val now = System.currentTimeMillis()
            if (heartPromptPolicy.onScreenParsed(null, now) == HeartPromptPolicy.Action.HIDE) {
                overlayManager.hideHeartPrompt()
            }
            if (!quietProbeOnly) advanceCounterOfferJob(now)
            if (evaluateUnmatchedNullFrame(
                    consecutiveNullTicks = consecutiveNullOcrTicks,
                    nowMs = now,
                    lastOfferSeenAtMs = lastOfferSeenAt,
                    routeCheckInFlight = isRouteCheckInFlight()
                ) == UnmatchedFrameAction.DISMISS_AND_CLEAR
            ) {
                val minAge = unmatchedBannerMinAgeMs(overlayManager.isStickyBannerActive())
                if (overlayManager.isBannerVisible()) {
                    if (overlayManager.hideOfferBannerIfShowing(minAgeMs = minAge)) {
                        resetActiveBannerOffer()
                    } else if (activeBannerApp.isEmpty()) {
                        offerCycleGuard.clearActiveLock()
                    }
                } else {
                    offerCycleGuard.clearActiveLock()
                    if (activeBannerApp.isNotEmpty()) {
                        resetActiveBannerOffer()
                    }
                }
            }
            if (config.debugMode && now - lastUnmatchedDebugAt > 3500L) {
                val snippet = rawTextLines
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .filterNot { raw -> RideOfferParser.isOwnOverlayLine(raw) }
                val lower = snippet.joinToString(" | ").lowercase()
                val hasOfferLook = lower.contains("tenho interesse") || lower.contains("exclusivo") ||
                    (lower.contains("r$") && (lower.contains("min") || lower.contains("aceitar") || lower.contains("km")))
                val hasXrayLifecycleLook = config.xrayDiagnosticEnabled && (
                    lower.contains("cancel") || lower.contains("finalizar") || lower.contains("cheguei") ||
                        lower.contains("aguardando") || lower.contains("iniciar viagem") ||
                        lower.contains("iniciar corrida") || lower.contains("em viagem") ||
                        lower.contains("offline") || lower.contains("off-line")
                    )
                val shouldLogUnmatched = (!quietProbeOnly && (hasOfferLook || hasXrayLifecycleLook)) ||
                    (quietProbeOnly && config.xrayDiagnosticEnabled && (hasOfferLook || lower.contains("cancel") || lower.contains("uber")))
                if (shouldLogUnmatched) {
                    lastUnmatchedDebugAt = now
                    log("OCR [NAO-RECONHECIDO] (probe=$quietProbeOnly, modo=${CaptureMode.from(config).label}, prefer=${visibleState.preferredAppSource ?: "N/A"}, fg=$currentForegroundPkg): ${snippet.take(10).joinToString(" | ")}")
                    if (config.xrayDiagnosticEnabled) {
                        log("[RAIO-X WIN-NAO-CASADO] ${buildWindowsXraySummary()}")
                        val xrayText = legacyVisionText
                        if (xrayText != null) {
                            log("[RAIO-X OCR-NAO-CASADO] ${buildOcrXrayLines(xrayText, height)}")
                        } else {
                            log("[RAIO-X OCR-NAO-CASADO] ${orderedLines.take(12).joinToString(" | ") { it.first }}")
                        }
                    }
                }
            }
            return
        }

        val probeVerdict = QuietUberProbeGuard.evaluate(
            parsed = ocrParsed,
            quietProbeOnly = quietProbeOnly,
            hasFullscreenNonDriverApp = visibleState.hasFullscreenNonDriverApp,
            hasUberWindowBounds = visibleState.uberWindowBounds != null
        )
        if (!probeVerdict.allowed) {
            if (visibleState.hasFullscreenNonDriverApp) {
                val nowGuard = System.currentTimeMillis()
                if (heartPromptPolicy.onMonitoredAppLeft() == HeartPromptPolicy.Action.HIDE) {
                    overlayManager.hideHeartPrompt()
                }
                if (nowGuard - lastOfferSeenAt > 1200L) {
                    cancelPendingAutoAction("app não monitorado em primeiro plano")
                    offerCycleGuard.clearActiveLock()
                    if (overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                        resetActiveBannerOffer()
                    }
                }
            }
            return
        }

        consecutiveNullOcrTicks = 0
        if (ocrParsed.isRideOffer) {
            // Nova oferta diferente na tela: limpa imediatamente qualquer banner antigo (ex.: RECUSANDO da oferta anterior)
            if (!isLockedSameRide && activeBannerApp.isNotEmpty() && !isSameActiveBannerOffer(ocrParsed)) {
                cancelPendingAutoAction("nova oferta na tela")
                if (overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                    resetActiveBannerOffer()
                }
            }
            // Remove imediatamente o aviso de Favoritar/Marcar erro para nao tampar o R$ da oferta no print/OCR
            heartPromptPolicy.onRideOfferSeen()
            overlayManager.hideHeartPrompt()
            val now = System.currentTimeMillis()
            lastOfferSeenAt = now
            lastMonitoredConfirmedAt = now
            ocrParsed.rejectTapPoint?.let { lastOfferRejectTapPoint = it }
            ocrParsed.acceptTapPoint?.let { lastOfferAcceptTapPoint = it }
            if (ocrParsed.appSource == "UBER") {
                lastUberOfferSeenAt = now
                if (quietProbeOnly) {
                    lastUberBackgroundProbeUntil = maxOf(lastUberBackgroundProbeUntil, now + 5000L)
                }
            }
        } else {
            val now = System.currentTimeMillis()
            // Com outro app em tela cheia na frente (ex.: iFood/inDrive/WhatsApp/YouTube) e so um banner flutuante
            // da 99/Uber, textos do app em 1o plano nunca podem disparar transicoes de ciclo nem auto-clique em OK/Continuar.
            if (visibleState.hasFullscreenNonDriverApp) {
                if (heartPromptPolicy.onMonitoredAppLeft() == HeartPromptPolicy.Action.HIDE) {
                    overlayManager.hideHeartPrompt()
                }
                if (now - lastOfferSeenAt > 1200L) {
                    cancelPendingAutoAction("app não monitorado em primeiro plano")
                    offerCycleGuard.clearActiveLock()
                    if (overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                        resetActiveBannerOffer()
                    }
                }
                return
            }
            val offerClearlyGone = ocrParsed.isInActiveRide || ocrParsed.isIdleHomeScreen ||
                ocrParsed.isRatingScreen || ocrParsed.isCancelledScreen || ocrParsed.isContinuePrompt ||
                (now - lastOfferSeenAt > 1200L)
            if (offerClearlyGone) {
                cancelPendingAutoAction("oferta saiu da tela")
                offerCycleGuard.clearActiveLock()
                val hideImmediately = ocrParsed.isContinuePrompt ||
                    ocrParsed.isRatingScreen ||
                    ocrParsed.isCancelledScreen ||
                    overlayManager.isStickyBannerActive()
                val minAge = if (hideImmediately) 0L else STALE_BANNER_MIN_AGE_MS
                if (overlayManager.hideOfferBannerIfShowing(minAgeMs = minAge)) {
                    resetActiveBannerOffer()
                }
            } else if (activeBannerApp.isNotEmpty() && now - lastOfferSeenAt > 2500L) {
                resetActiveBannerOffer()
            }
        }

        if (config.debugMode && ocrParsed.allTexts.isNotEmpty() && ocrParsed.isRideOffer && !isLockedSameRide) {
            val totalKmStr = ocrParsed.totalDistanceKm?.let { String.format(Locale.US, "%.1fkm", it) } ?: "?"
            val pickupKmStr = ocrParsed.pickupDistanceKm?.let { String.format(Locale.US, "%.1fkm", it) } ?: "?"
            val hrStr = ocrParsed.hourlyRate?.let { String.format(Locale.US, "R$%.0f/h", it) } ?: "?"
            val stopsStr = if (ocrParsed.hasMultipleStops) " | Paradas=${ocrParsed.stopsCount}" else ""
            val negStr = if (ocrParsed.isNegotiable) " | NEGOCIA" else ""
            val bgTag = if (quietProbeOnly) " [2o-PLANO]" else ""
            log(
                "OCR [${ocrParsed.appSource}]$bgTag (OFERTA$negStr): R$/km=${ocrParsed.pricePerKm?.let { String.format(Locale.US, "%.2f", it) } ?: "N/A"} | " +
                    "$hrStr | EmbKm=$pickupKmStr | Tot=$totalKmStr$stopsStr | Emb=${ocrParsed.pickupAddress ?: "N/A"} | Dest=${ocrParsed.dropoffAddress ?: "N/A"}"
            )
        }

        val resolvedParsed = if (ocrParsed.appSource == "UBER" && ocrParsed.isRideOffer) {
            withContext(Dispatchers.Default) {
                attachUberAccessibilityNodes(ocrParsed, width, height, config.debugMode)
            }
        } else {
            ocrParsed
        }

        if (config.debugMode && config.xrayDiagnosticEnabled) {
            if (resolvedParsed.isRideOffer && resolvedParsed.fingerprint != lastXrayOfferFingerprint) {
                lastXrayOfferFingerprint = resolvedParsed.fingerprint
                val rPt = resolvedParsed.rejectTapPoint?.let { "${it.first.toInt()}x${it.second.toInt()}" } ?: "?"
                val aPt = resolvedParsed.acceptTapPoint?.let { "${it.first.toInt()}x${it.second.toInt()}" } ?: "?"
                val bgTag = if (quietProbeOnly) " [2o-PLANO]" else ""
                log("[RAIO-X OFERTA ${resolvedParsed.appSource}]$bgTag X=$rPt Aceitar=$aPt | ${buildWindowsXraySummary()}")
                log("[RAIO-X OCR-OFERTA] ${legacyVisionText?.let { buildOcrXrayLines(it, height) } ?: orderedLines.take(12).joinToString(" | ") { it.first }}")
            } else if (!resolvedParsed.isRideOffer) {
                val cycleTag = when {
                    resolvedParsed.isCounterOfferEditor -> "CONTRAPROPOSTA"
                    resolvedParsed.isCancelledScreen -> "CANCELADA"
                    resolvedParsed.isRatingScreen -> "AVALIACAO"
                    resolvedParsed.isInActiveRide -> "EM_VIAGEM"
                    resolvedParsed.isIdleHomeScreen -> "OCIOSO"
                    resolvedParsed.isContinuePrompt -> "CONTINUAR"
                    else -> ""
                }
                if (cycleTag.isNotEmpty()) {
                    val nowX = System.currentTimeMillis()
                    val cycleKey = "${resolvedParsed.appSource}:$cycleTag"
                    val isIdleRepeat = cycleTag == "OCIOSO" && cycleKey == lastXrayCycleKey && dualCoordinator.primaryRide == null
                    if (!isIdleRepeat && (cycleKey != lastXrayCycleKey || nowX - lastXrayCycleAt > 6000L)) {
                        lastXrayCycleKey = cycleKey
                        lastXrayCycleAt = nowX
                        log("[RAIO-X CICLO $cycleKey] ${buildWindowsXraySummary()}")
                        log("[RAIO-X OCR-CICLO] ${legacyVisionText?.let { buildOcrXrayLines(it, height) } ?: orderedLines.take(12).joinToString(" | ") { it.first }}")
                    }
                }
            }
        }

        if (!stillCurrent()) return
        processParsedScreen(
            parsed = resolvedParsed,
            config = config,
            source = "OCR-${resolvedParsed.appSource}",
            pendingShotBytes = pendingShotBytes,
            allowContinuePrompt = QuietUberProbeGuard.shouldAllowContinuePrompt(
                hasFullscreenNonDriverApp = visibleState.hasFullscreenNonDriverApp,
                quietProbeOnly = quietProbeOnly
            )
        )
    }

    /**
     * Encontra nos nativos de Acessibilidade na janela ativa da Uber (`com.ubercab.driver`)
     * para clicar diretamente no botao [ X ] ("Fechar"/"Recusar") ou "Tenho interesse"/"Aceitar",
     * alem de refinar a coordenada exata de toque pelos boundsInScreen reais.
     */
    private fun attachUberAccessibilityNodes(
        parsed: ParsedRideOffer,
        screenWidth: Int,
        screenHeight: Int,
        debugMode: Boolean = false
    ): ParsedRideOffer {
        val candidateRoots = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { win ->
                val pkg = win.root?.packageName?.toString()?.lowercase().orEmpty()
                if (uberPkgKeywords.any { pkg.contains(it) }) {
                    win.root?.let { candidateRoots.add(it) }
                }
            }
        } catch (e: Exception) {
            AppLog.failure("janelas:uber", "Ler janelas da Uber", e, everyMs = 10 * 60_000L)
        }
        rootInActiveWindow?.let { root ->
            val pkg = root.packageName?.toString()?.lowercase().orEmpty()
            if (uberPkgKeywords.any { pkg.contains(it) } && candidateRoots.none { it == root }) {
                candidateRoots.add(root)
            }
        }
        if (candidateRoots.isEmpty()) return parsed

        var foundRejectNode: AccessibilityNodeInfo? = null
        var foundRejectExplicitLabel = false
        var foundRejectArea = Long.MAX_VALUE
        var foundRejectCenter: Pair<Float, Float>? = null
        var foundRejectSource = "NONE"
        var foundAcceptNode: AccessibilityNodeInfo? = null
        var foundAcceptCenter: Pair<Float, Float>? = null

        val closeLabels = listOf("fechar", "recusar", "dismiss", "close", "descartar", "ignorar", "cancelar")
        val acceptLabels = listOf("tenho interesse", "aceitar", "confirmar")
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        candidateRoots.forEach { queue.add(it) }
        val tmpRect = Rect()
        val topRightCandidates = mutableListOf<String>()
        var visited = 0

        while (queue.isNotEmpty() && visited < 2500) {
            val node = queue.removeFirst()
            visited++

            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.trim()?.lowercase().orEmpty()
            node.getBoundsInScreen(tmpRect)

            if (!tmpRect.isEmpty && tmpRect.width() > 0 && tmpRect.height() > 0) {
                val cx = tmpRect.exactCenterX()
                val cy = tmpRect.exactCenterY()

                if (debugMode &&
                    topRightCandidates.size < 6 &&
                    cx in (screenWidth * 0.72f)..(screenWidth * 0.98f) &&
                    cy in (screenHeight * 0.40f)..(screenHeight * 0.64f) &&
                    tmpRect.width() <= screenWidth * 0.30f &&
                    tmpRect.height() <= screenHeight * 0.14f &&
                    (node.isClickable || desc.isNotEmpty() || txt == "x")
                ) {
                    val cls = node.className?.toString()?.substringAfterLast('.') ?: "?"
                    topRightCandidates.add("$cls(clk=${node.isClickable},d='$desc',t='$txt',@${cx.toInt()}x${cy.toInt()})")
                }

                // 1. Procura o botao [ X ] exclusivamente dentro da faixa vertical do cabecalho do card (41%..64%)
                val isCloseDesc = closeLabels.any { desc.contains(it) || txt == it } || desc == "x" || txt == "x"
                val isInTopRightCorner = cx in (screenWidth * 0.78f)..(screenWidth * 0.96f) &&
                    cy in (screenHeight * 0.41f)..(screenHeight * 0.64f) &&
                    tmpRect.width() <= screenWidth * 0.20f &&
                    tmpRect.height() <= screenHeight * 0.10f

                if (isCloseDesc && cy in (screenHeight * 0.39f)..(screenHeight * 0.65f) && tmpRect.width() <= screenWidth * 0.28f) {
                    val clickableTarget = findClickableSelfOrParent(node) ?: node
                    clickableTarget.getBoundsInScreen(tmpRect)
                    val area = tmpRect.width().toLong() * tmpRect.height().toLong()
                    if (!tmpRect.isEmpty && (!foundRejectExplicitLabel || area < foundRejectArea)) {
                        foundRejectNode = clickableTarget
                        foundRejectExplicitLabel = true
                        foundRejectArea = area
                        foundRejectCenter = tmpRect.exactCenterX() to tmpRect.exactCenterY()
                        foundRejectSource = "NODE_DESC(${clickableTarget.className?.toString()?.substringAfterLast('.') ?: "?"})"
                    }
                } else if (!foundRejectExplicitLabel && node.isClickable && isInTopRightCorner) {
                    val area = tmpRect.width().toLong() * tmpRect.height().toLong()
                    if (area < foundRejectArea) {
                        foundRejectNode = node
                        foundRejectArea = area
                        foundRejectCenter = cx to cy
                        foundRejectSource = "NODE_SQUARE(${node.className?.toString()?.substringAfterLast('.') ?: "?"})"
                    }
                }

                // 2. Procura o botao "Tenho interesse" / "Aceitar" na parte inferior do card
                if (foundAcceptNode == null &&
                    cy > screenHeight * 0.65f &&
                    (acceptLabels.any { txt.contains(it) || desc.contains(it) })
                ) {
                    val clickableTarget = findClickableSelfOrParent(node) ?: node
                    foundAcceptNode = clickableTarget
                    val targetRect = Rect()
                    clickableTarget.getBoundsInScreen(targetRect)
                    if (!targetRect.isEmpty) {
                        foundAcceptCenter = targetRect.exactCenterX() to targetRect.exactCenterY()
                    }
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }

        val combinedTargets = (listOfNotNull(foundRejectCenter) + parsed.rejectTapTargets)
            .distinctBy { "${it.first.toInt()}x${it.second.toInt()}" }
        val effectiveRejectPoint = combinedTargets.firstOrNull() ?: parsed.rejectTapPoint
        if (debugMode) {
            val targetsStr = combinedTargets.joinToString(",") { "${it.first.toInt()}x${it.second.toInt()}" }
            log("UberRejectSrc=$foundRejectSource | alvos=[$targetsStr] | nos=$visited | janelas=${candidateRoots.size}")
            if (foundRejectSource == "NONE" && parsed.fingerprint != lastLoggedNodeOffer) {
                lastLoggedNodeOffer = parsed.fingerprint
                log("UberTopRightNodes(${topRightCandidates.size}): ${topRightCandidates.joinToString(" ; ")}")
            }
        }
        return parsed.copy(
            rejectNode = foundRejectNode,
            rejectTapPoint = effectiveRejectPoint,
            rejectTapTargets = combinedTargets,
            acceptNode = foundAcceptNode,
            acceptTapPoint = foundAcceptCenter ?: parsed.acceptTapPoint
        )
    }

    private fun findClickableSelfOrParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isClickable) return cur
            cur = cur.parent
            depth++
        }
        return null
    }

    private suspend fun processParsedScreen(
        parsed: ParsedRideOffer,
        config: FilterConfig,
        source: String,
        pendingShotBytes: ByteArray? = null,
        allowContinuePrompt: Boolean = true
    ) {
        val now = System.currentTimeMillis()
        if (parsed.isInActiveRide) lastActiveRideScreenAt = now
        val openBefore = ledger.openCount(parsed.appSource)
        runCatching { ledger.onScreen(parsed, now) }.onFailure {
            AppLog.failure("ganhos:ciclo", "Ganhos: erro no ciclo", it, applicationContext)
        }
        val openAfter = ledger.openCount(parsed.appSource)
        if (openAfter > openBefore && !parsed.isRideOffer) {
            UsageTelemetry.recordOfferAccepted(
                context = applicationContext,
                platformKey = parsed.appSource,
                auto = false,
                vehicle = configRepository.loadVehicleProfile().key,
                zonesEnabled = config.zonesEnabled
            )
        }

        dualCoordinator.onScreenObserved(parsed, config, now)?.let { evt ->
            log(evt.message)
            if (evt.unlocked) {
                lastActiveRideScreenAt = 0L
                lastFingerprint = ""
                lastSavedShotFingerprint = ""
                offerCycleGuard.clearActiveLock()
            }
            syncFloatingPill(config, true)
        }
        // Fim ou cancelamento real da corrida: limpa imediatamente a flag de "em corrida"
        // (antes ficava presa 90s e impedia GPS + aceite automatico de retorno a Zona 1 logo apos finalizar!)
        if ((parsed.isRatingScreen || parsed.isCancelledScreen || parsed.isIdleHomeScreen) &&
            dualCoordinator.primaryRide == null && !ledger.hasOpenRide(parsed.appSource)
        ) {
            lastActiveRideScreenAt = 0L
            activeRideDropoffCoords.remove(parsed.appSource)
        }

        // Captura GPS exato do embarque na chegada/espera pelo passageiro (WAITING_PASSENGER / "Cheguei" <= 100m),
        // nunca em tela de avaliacao nem sobrescrevendo no "Finalizar corrida" perto do destino.
        if (parsed.isInActiveRide && !parsed.isRatingScreen) {
            capturePickupGpsOnActiveRide(parsed, now)
        } else if (parsed.isCancelledScreen && !ledger.hasOpenRide(parsed.appSource)) {
            pickupGpsTracker.clearCapture(parsed.appSource)
        }

        // Ciclo de vida do aviso ❤️ Favoritar / 📍 Salvar local exato / 🐞 Marcar erro:
        // na tela de 5 estrelas abre 1x e some imediatamente assim que o motorista finaliza/sai da avaliacao
        if (!parsed.isRideOffer) {
            when (heartPromptPolicy.onScreenParsed(parsed, now)) {
                HeartPromptPolicy.Action.SHOW_RATING -> {
                    val dropGps = readAccurateFixForLearn()
                    triggerHeartPrompt(parsed.ratingPassengerName, fromRating = true, appSource = parsed.appSource, dropoffGps = dropGps)
                }
                HeartPromptPolicy.Action.RENEW_RATING_WATCHDOG -> {
                    overlayManager.renewHeartPromptWatchdog(HeartPromptPolicy.RATING_WATCHDOG_MS)
                }
                HeartPromptPolicy.Action.HIDE -> {
                    overlayManager.hideHeartPrompt()
                }
                HeartPromptPolicy.Action.NONE -> Unit
            }
        }

        // Tela do lapis da Negocia ("Sua oferta"): o app so mexe nela quando foi ele que abriu
        if (parsed.isCounterOfferEditor) {
            handleCounterOfferEditor(parsed, config, now)
            return
        }
        advanceCounterOfferJob(now)

        // A) Janela "Varias solicitacoes seguidas recusadas" ou aviso de cancelamento com "Confirm"/"Confirmar"/"Continuar conectado"
        if (allowContinuePrompt && parsed.isContinuePrompt && !parsed.isRideOffer && config.autoClickContinueEnabled) {
            if (now - lastContinueClickAt > 1200L) {
                lastContinueClickAt = now
                if (pendingShotBytes != null && config.saveRideScreenshotsEnabled && config.debugMode) {
                    val popupPath = ConfigRepository.buildPopupScreenshotPath(this, now)
                    serviceScope.launch(Dispatchers.IO) {
                        if (ConfigRepository.saveRideScreenshotBytesToPath(popupPath, pendingShotBytes)) {
                            val rec = org.json.JSONObject()
                                .put("ts", now)
                                .put("kind", if (parsed.isCancelledScreen) "cancel_confirm" else "continue_prompt")
                                .put("file", java.io.File(popupPath).name)
                                .put("app", parsed.appSource)
                                .put("tapX", parsed.continueTapPoint?.first?.toDouble() ?: org.json.JSONObject.NULL)
                                .put("tapY", parsed.continueTapPoint?.second?.toDouble() ?: org.json.JSONObject.NULL)
                            ConfigRepository.appendSimCaptureRecord(applicationContext, rec.toString())
                        }
                    }
                }
                val clicked = performNodeOrTap(parsed.continueNode, parsed.continueTapPoint)
                val ptTxt = parsed.continueTapPoint?.let { " em (${it.first.toInt()}x${it.second.toInt()})" }.orEmpty()
                val label = if (parsed.isCancelledScreen) "aviso de cancelamento (Confirm/Continuar)" else "'Continuar aceitando/conectado'"
                log("[$source] Auto-clique imediato em $label$ptTxt (sucesso=$clicked)")
            }
            return
        }

        // B) Janela de 5 Estrelinhas ("Como foi sua corrida com Camila?") -> ja tratada acima pelo HeartPromptPolicy
        if (parsed.isRatingScreen) {
            return
        }

        // C) Card de Oferta de Corrida (normal ou em sequencia durante navegacao GPS)
        if (parsed.isRideOffer) {
            handleOffer(parsed, config, source, pendingShotBytes)
        }
    }

    private data class OfferLearnHint(
        val app: String,
        val pickupKey: String,
        val dropoffKey: String,
        var pickupNeedsLearn: Boolean,
        var dropoffNeedsLearn: Boolean,
        val atMs: Long,
        var dropoffDistanceKm: Double? = null,
        var totalDistanceKm: Double? = null
    )

    private val recentLearnHints = ArrayDeque<OfferLearnHint>()
    private val pickupGpsTracker = PickupGpsTracker()

    private fun readAccurateFixForLearn(): Pair<Double, Double>? {
        val fix = runCatching { DriverLocationProvider.current(applicationContext) }.getOrNull() ?: return null
        if (fix.accuracyMeters > LearnedPlaces.MAX_CAPTURE_ACCURACY_M) return null
        if (fix.ageMs > LearnedPlaces.MAX_CAPTURE_AGE_MS) return null
        return fix.lat to fix.lng
    }

    private fun recordOfferLearnHint(
        app: String,
        pickup: String?,
        dropoff: String?,
        pickupNeedsLearn: Boolean,
        dropoffNeedsLearn: Boolean,
        now: Long,
        dropoffDistanceKm: Double? = null,
        totalDistanceKm: Double? = null
    ) {
        if (!pickupNeedsLearn && !dropoffNeedsLearn) return
        val pk = pickup?.let { TextNormalizer.fingerprintKey(it) }.orEmpty()
        val dk = dropoff?.let { TextNormalizer.fingerprintKey(it) }.orEmpty()
        if (pk.isEmpty() && dk.isEmpty()) return
        synchronized(recentLearnHints) {
            while (recentLearnHints.isNotEmpty() && now - recentLearnHints.first().atMs > 90 * 60_000L) {
                recentLearnHints.removeFirst()
            }
            val existing = recentLearnHints.lastOrNull { it.app == app && it.pickupKey == pk && it.dropoffKey == dk }
            if (existing != null) {
                existing.pickupNeedsLearn = existing.pickupNeedsLearn || pickupNeedsLearn
                existing.dropoffNeedsLearn = existing.dropoffNeedsLearn || dropoffNeedsLearn
                if (dropoffDistanceKm != null) existing.dropoffDistanceKm = dropoffDistanceKm
                if (totalDistanceKm != null) existing.totalDistanceKm = totalDistanceKm
            } else {
                recentLearnHints.addLast(
                    OfferLearnHint(
                        app = app,
                        pickupKey = pk,
                        dropoffKey = dk,
                        pickupNeedsLearn = pickupNeedsLearn,
                        dropoffNeedsLearn = dropoffNeedsLearn,
                        atMs = now,
                        dropoffDistanceKm = dropoffDistanceKm,
                        totalDistanceKm = totalDistanceKm
                    )
                )
                while (recentLearnHints.size > 24) recentLearnHints.removeFirst()
            }
        }
    }

    private fun capturePickupGpsOnActiveRide(parsed: ParsedRideOffer, now: Long) {
        val app = parsed.appSource
        val (pick, drop) = ledger.currentRideAddresses(app) ?: return
        val snap = RideProgress.parse(parsed.allTexts, now)
        val cap = pickupGpsTracker.onActiveRideScreen(
            app = app,
            pickupRaw = pick,
            dropoffRaw = drop,
            snap = snap,
            nowMs = now
        ) {
            runCatching { DriverLocationProvider.current(applicationContext) }.getOrNull()?.let { fix ->
                PickupGpsTracker.GpsReading(
                    lat = fix.lat,
                    lng = fix.lng,
                    accuracyMeters = fix.accuracyMeters,
                    ageMs = fix.ageMs
                )
            }
        }
        if (cap != null) {
            log("[MAPA-APRENDIDO] GPS exato do embarque capturado (±${cap.accuracyMeters.toInt()}m, ${cap.source.name}): ${pick.take(48)}")
        }
    }

    private fun triggerHeartPrompt(
        passengerName: String?,
        fromRating: Boolean,
        appSource: String? = null,
        dropoffGps: Pair<Double, Double>? = null
    ) {
        if (!fromRating) {
            heartPromptPolicy.onManualOpen()
        }
        val now = System.currentTimeMillis()
        val fallbackFav = configRepository.getLastCandidateForFavorite()
        val candidate = if (fromRating && !appSource.isNullOrBlank()) {
            ledger.resolveRatingFavoriteCandidate(appSource, now, fallbackFav)
        } else {
            val preferredApp = appSource?.takeIf { it.isNotBlank() }
            (preferredApp?.let { ledger.lastCompletedFavoriteCandidate(it, now) }
                ?: ledger.lastCompletedFavoriteCandidate("99", now)
                ?: ledger.lastCompletedFavoriteCandidate("UBER", now))
                ?: fallbackFav?.takeIf { cand ->
                    cand.isInsideArea && (cand.id <= 0L || now - cand.id <= RideLedgerTracker.FAVORITE_FALLBACK_MAX_AGE_MS)
                }
        }
        val summary = if (candidate != null) {
            "⏰ ${candidate.timeFormatted} • ${candidate.pickupAddress.take(22)} ➔ ${candidate.dropoffAddress.take(22)}"
        } else {
            val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            "⏰ Horário $nowTime • Salvar rota nos Favoritos"
        }

        // Oferece "📍 Salvar ponto exato" somente quando a corrida concluida teve embarque/destino incerto/duvidoso
        // e capturamos GPS preciso (<= 30 m) no embarque real (chegada/espera no embarque) e/ou no fim da corrida.
        var learnLabel: String? = null
        var onSaveLearn: (() -> Unit)? = null
        if (fromRating && candidate != null && !appSource.isNullOrBlank()) {
            val pickupRaw = candidate.pickupAddress.replace(Regex("""^\s*(uber|99)\s*:\s*""", RegexOption.IGNORE_CASE), "").trim()
            val dropoffRaw = candidate.dropoffAddress.trim()
            val pk = TextNormalizer.fingerprintKey(pickupRaw)
            val dk = TextNormalizer.fingerprintKey(dropoffRaw)
            val hint = synchronized(recentLearnHints) {
                recentLearnHints.lastOrNull {
                    it.app == appSource && now - it.atMs <= 90 * 60_000L &&
                        ((pk.isNotEmpty() && it.pickupKey == pk) || (dk.isNotEmpty() && it.dropoffKey == dk))
                }
            }
            val existingLearned = configRepository.loadLearnedPlaces()
            val toSave = mutableListOf<Pair<String, com.ligeirinho.filtrocorridas.model.LearnedPlace>>()
            if (hint?.pickupNeedsLearn == true) {
                val bGps = pickupGpsTracker.getCaptureForRide(appSource, pk, dk, now)
                if (bGps != null) {
                    val check = pickupGpsTracker.validateForRating(
                        capture = bGps,
                        dropoffGps = dropoffGps,
                        ratingAtMs = now,
                        offerDropoffDistanceKm = hint.dropoffDistanceKm,
                        offerTotalDistanceKm = hint.totalDistanceKm
                    )
                    if (!check.valid) {
                        check.discardLogMessage?.let { log(it) }
                        pickupGpsTracker.clearCapture(appSource)
                    } else if (!LearnedPlaces.isAlreadySavedNear(pickupRaw, bGps.lat, bGps.lng, existingLearned)) {
                        LearnedPlaces.create(pickupRaw, bGps.lat, bGps.lng, now)?.let { toSave += "Embarque" to it }
                    }
                }
            }
            if (hint?.dropoffNeedsLearn == true && dropoffGps != null) {
                if (!LearnedPlaces.isAlreadySavedNear(dropoffRaw, dropoffGps.first, dropoffGps.second, existingLearned)) {
                    LearnedPlaces.create(dropoffRaw, dropoffGps.first, dropoffGps.second, now)?.let { toSave += "Destino" to it }
                }
            }
            if (toSave.isNotEmpty()) {
                learnLabel = when (toSave.size) {
                    2 -> "📍 Salvar embarque e destino exatos no seu mapa"
                    else -> {
                        val (kind, place) = toSave.first()
                        "📍 Salvar ponto exato ($kind): ${place.label.take(36)}"
                    }
                }
                val placesToPersist = toSave.map { it.second }
                onSaveLearn = {
                    serviceScope.launch(Dispatchers.IO) {
                        configRepository.saveLearnedPlaces(placesToPersist)
                        com.ligeirinho.filtrocorridas.account.SyncManager.syncInBackground(applicationContext)
                        val desc = placesToPersist.joinToString(" | ") {
                            "${it.label} (${String.format(Locale.US, "%.5f,%.5f", it.lat, it.lng)})"
                        }
                        log("[MAPA-APRENDIDO] Salvo pelo motorista: $desc")
                    }
                }
            }
        }

        overlayManager.showHeartFavoritePrompt(
            rideSummary = summary,
            passengerName = passengerName,
            autoHideMs = if (fromRating) {
                HeartPromptPolicy.RATING_WATCHDOG_MS
            } else {
                HeartPromptPolicy.MANUAL_AUTO_HIDE_MS
            },
            onSaveFavorite = {
                serviceScope.launch {
                    saveCandidateToFavorites(candidate, passengerName)
                }
            },
            onMarkProblem = {
                markProblem(if (fromRating) "tela de avaliação" else "botão flutuante (segurar)")
            },
            onUserAction = {
                heartPromptPolicy.onUserActionTapped(System.currentTimeMillis())
            },
            onUserDismissed = {
                heartPromptPolicy.onUserDismissed()
            },
            onAutoDismissed = {
                heartPromptPolicy.onPromptAutoClosed()
            },
            learnPromptLabel = learnLabel,
            onSaveLearnedPlace = onSaveLearn
        )
    }

    /**
     * "🐞 Algo deu errado agora?": grava no log uma MARCA com tudo que o app sabia naquele instante,
     * para achar depois o momento exato do problema e corrigir o app.
     */
    private fun markProblem(source: String) {
        val cfg = runCatching { configRepository.load() }.getOrNull()
        val lock = dualCoordinator.primaryRide?.let { "${it.appSource} → ${it.dropoffAddress.take(40)}" } ?: "livre"
        val queued = dualCoordinator.queuedRide?.let { " (+fila ${it.appSource} → ${it.dropoffAddress.take(30)})" }.orEmpty()
        log(
            "[MARCA] 🐞 Você marcou um problema ($source) • estado=${cfg?.runState ?: "?"} • app na frente=$currentForegroundPkg • " +
                "trava=$lock$queued • corrida aberta no painel=${ledger.hasOpenRide()} • última oferta: ${lastDecisionSummary.ifBlank { "nenhuma" }}"
        )
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                android.widget.Toast.makeText(applicationContext, R.string.servico_problema_marcado_depois_conte_o, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Por que o app fechou da ultima vez (Android matou por memoria, travou, atualizacao...). */
    private fun logPreviousExitReasons() {
        runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val prefs = getSharedPreferences("diagnostico", Context.MODE_PRIVATE)
            val lastSeen = prefs.getLong("ultima_saida_registrada", 0L)
            val exits = am.getHistoricalProcessExitReasons(packageName, 0, 10)
                .filter { it.processName == packageName && it.timestamp > lastSeen }
                .sortedBy { it.timestamp }
            val fmt = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())
            exits.forEach { e ->
                val desc = e.description?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                log("[SAIDA] O app fechou em ${fmt.format(Date(e.timestamp))}: ${exitReasonLabel(e.reason)}$desc • memória ${e.pss / 1024}MB")
            }
            exits.maxOfOrNull { it.timestamp }?.let { prefs.edit { putLong("ultima_saida_registrada", it) } }
        }.onFailure { log("[SAIDA] não consegui ler o motivo do último fechamento: ${it.javaClass.simpleName}") }
    }

    private suspend fun tryAiRescueOffer(rawParsed: ParsedRideOffer): ParsedRideOffer {
        val cardLines = AiAddressOrganizer.extractCardLinesForAi(rawParsed.allTexts, rawParsed)
        val check = AiAddressOrganizer.inspect(rawParsed, cardLines)
        if (!check.needed) return rawParsed

        val cacheKey = "${rawParsed.appSource}|${cardLines.joinToString("\n")}"
        // Mesma oferta lida de novo com outra linha mudando no card: reaproveita pela impressao digital (sem nova chamada paga)
        val offerKey = "${rawParsed.appSource}#${rawParsed.fingerprint}"
        val cachedHit = synchronized(aiRescueCache) {
            when {
                aiRescueCache.containsKey(cacheKey) -> true to aiRescueCache[cacheKey]
                rawParsed.fingerprint.isNotBlank() && aiRescueCache.containsKey(offerKey) -> true to aiRescueCache[offerKey]
                else -> false to null
            }
        }
        if (cachedHit.first) {
            val cached = cachedHit.second
            return if (cached != null) AiAddressOrganizer.applyValidatedResult(rawParsed, cached) else rawParsed
        }
        // IA fora do ar ou lenta ha pouco: nao espera de novo a cada leitura (segue o texto lido no card, como na 3.42)
        if (System.currentTimeMillis() < aiRescueBackoffUntil) return rawParsed
        val startedAt = System.currentTimeMillis()
        // Roda a parte com prazo TOTAL (06/12): o HttpURLConnection aplica o prazo na conexao e de novo na leitura (ate ~6 s)
        val call = serviceScope.async(Dispatchers.IO) {
            runCatching {
                com.ligeirinho.filtrocorridas.account.AccountGate.aiParseOffer(
                    context = applicationContext,
                    lines = cardLines,
                    appSource = rawParsed.appSource,
                    timeoutMs = AI_RESCUE_BUDGET_MS.toInt()
                )
            }.getOrNull()
        }
        val remote = withTimeoutOrNull(AI_RESCUE_BUDGET_MS) { call.await() }
        val ms = System.currentTimeMillis() - startedAt
        if (remote == null) {
            call.cancel()
            aiRescueBackoffUntil = System.currentTimeMillis() + AI_RESCUE_BACKOFF_MS
            log(
                "[AI-RESCUE] [${rawParsed.appSource}] sem resposta em ${ms} ms (motivos=${check.reasons.joinToString(",")}): " +
                    "segui o texto lido no card; IA pausada por ${AI_RESCUE_BACKOFF_MS / 1000} s"
            )
            return rawParsed
        }
        // Cada trecho conferido so com as linhas dele e com o endereco que o parser ja leu daquele lado
        val safe = AiAddressOrganizer.validateAgainstRawOcr(remote, cardLines, rawParsed.pickupAddress, rawParsed.dropoffAddress)
        synchronized(aiRescueCache) {
            while (aiRescueCache.size >= 62) {
                val oldest = aiRescueCache.keys.firstOrNull() ?: break
                aiRescueCache.remove(oldest)
            }
            aiRescueCache[cacheKey] = safe
            if (rawParsed.fingerprint.isNotBlank()) aiRescueCache[offerKey] = safe
        }
        val rescued = AiAddressOrganizer.applyValidatedResult(rawParsed, safe)
        val changed = rescued.pickupAddress != rawParsed.pickupAddress || rescued.dropoffAddress != rawParsed.dropoffAddress
        log(
            "[AI-RESCUE] [${rawParsed.appSource}] motivos=${check.reasons.joinToString(",")} " +
                "ms=${safe.latencyMs} total=${ms} in=${safe.inputTokens} out=${safe.outputTokens} cached=${safe.cached} aplicado=$changed | " +
                "Emb='${rawParsed.pickupAddress.orEmpty()}'->'${rescued.pickupAddress.orEmpty()}' | " +
                "Dest='${rawParsed.dropoffAddress.orEmpty()}'->'${rescued.dropoffAddress.orEmpty()}'"
        )
        return rescued
    }

    private fun buildOfferCacheKey(
        parsed: ParsedRideOffer,
        rawConfig: FilterConfig,
        actionConfig: FilterConfig,
        inActiveRide: Boolean,
        conflict: DualRideCoordinator.ConflictDecision,
        hasOverride: Boolean
    ): String = listOf(
        rawConfig.runState.name,
        actionConfig.autoAcceptInsideArea,
        actionConfig.autoRejectEnabled,
        actionConfig.autoAcceptInterZone,
        actionConfig.autoAcceptInterZoneIds.sorted().joinToString(","),
        actionConfig.rejectUncertainLocation,
        actionConfig.zonesEnabled,
        actionConfig.requireBothPickupAndDropoff,
        actionConfig.allowInterZoneRides,
        actionConfig.yellowCardOutsideAreaEnabled,
        actionConfig.acceptRidesIntoArea,
        actionConfig.avBrasilOddSideOnly,
        actionConfig.reject99RiskAreaBadge,
        actionConfig.filterByRatingEnabled,
        actionConfig.minRating,
        actionConfig.rejectNewPassenger,
        actionConfig.filterByPickupDistEnabled,
        actionConfig.maxPickupDistanceKm,
        actionConfig.filterByTotalDistEnabled,
        actionConfig.maxTotalDistanceKm,
        actionConfig.filterByMinPriceEnabled,
        actionConfig.minRidePrice,
        actionConfig.filterByHourlyRateEnabled,
        actionConfig.effectiveMinHourlyRate(parsed.appSource),
        actionConfig.useNetHourlyRate,
        actionConfig.filterByPricePerKmEnabled,
        actionConfig.minPricePerKm,
        actionConfig.effectiveTrafficRouteAction(),
        actionConfig.effectiveTrafficRouteMarginMeters(),
        actionConfig.effectiveTrafficTimeAction(),
        actionConfig.effectiveTrafficTimeMarginMinutes(),
        actionConfig.trafficMinTotalKm,
        actionConfig.trafficVehicle,
        actionConfig.fuelCostEnabled,
        actionConfig.fuelPricePerUnit,
        actionConfig.kmPerUnit,
        actionConfig.zoneCardColorsEnabled,
        actionConfig.mapZones.hashCode(),
        actionConfig.blockedKeywords.hashCode(),
        actionConfig.trustedStreets.hashCode(),
        actionConfig.learnedPlaces.hashCode(),
        inActiveRide,
        conflict.action.name,
        conflict.activeRide?.appSource.orEmpty(),
        hasOverride
    ).joinToString("|")

    private suspend fun handleOffer(
        rawParsed: ParsedRideOffer,
        rawConfig: FilterConfig,
        source: String,
        pendingShotBytes: ByteArray? = null
    ) {
        // PAUSA: avalia e mostra o card normalmente, mas nenhuma acao de aceitar/recusar.
        // Zonas desligadas: so recusa o que esta fora dos filtros; nunca aceita/negocia sozinho (ver forActions).
        val config = rawConfig.forActions()
        val now = System.currentTimeMillis()
        if (isWithinPostVoiceAcceptCooldown(rawParsed, now)) {
            return
        }
        val appTag = "[${rawParsed.appSource}]"
        val appActionAt = lastActionAtByApp[rawParsed.appSource] ?: 0L
        // Oferta da 99/Uber na tela: o botao flutuante some para nao cobrir os valores (volta quando ela sai)
        overlayManager.hideFloatingWhileOffer(3000L)

        // GPS do motorista so vale para ofertas "em espera": em corrida, a distancia ate o embarque
        // pode ser contada a partir do destino atual (e nao de onde o carro esta agora).
        val driverFix = if (dualCoordinator.primaryRide == null && now - lastActiveRideScreenAt > 90_000L) {
            DriverLocationProvider.current(applicationContext)
        } else {
            null
        }
        val inActiveRide = dualCoordinator.primaryRide != null || now - lastActiveRideScreenAt <= 90_000L
        // Onde voce esta agora (mesmo em corrida): decide se a corrida tira voce da sua zona
        val herePoint = (driverFix ?: runCatching { DriverLocationProvider.current(applicationContext) }.logFailure("gps", "Ler a posição do celular").getOrNull())?.let { it.lat to it.lng }
        val rawConflict = dualCoordinator.evaluateOfferConflict(rawParsed, config)
        val rawSignature = OfferSignature.of(rawParsed.appSource, rawParsed.pickupAddress, rawParsed.dropoffAddress)
        acceptOverrides.removeAll { it.until < now }
        val rawOverride = rawSignature?.let { s -> acceptOverrides.firstOrNull { it.sig.matches(s) } }
        val offerCacheKey = buildOfferCacheKey(
            parsed = rawParsed,
            rawConfig = rawConfig,
            actionConfig = config,
            inActiveRide = inActiveRide,
            conflict = rawConflict,
            hasOverride = rawOverride != null
        )

        when (val guard = offerCycleGuard.inspect(rawParsed, offerCacheKey, herePoint, now)) {
            is OfferCycleGuard.CheckResult.LockedOnScreen -> {
                overlayManager.renewStickyBanner()
                if (isAutoActionCountdownActiveFor(rawParsed)) {
                    noteCountdownOfferConfirmed(rawParsed, now)
                    return
                }
                if (guard.lock.wantsAutoReject && !rawConfig.actionsPaused && (config.autoRejectEnabled || guard.lock.userRejected)) {
                    val cooldownMs = if (rawParsed.appSource == "UBER") 1200L else 2200L
                    if (now - appActionAt >= cooldownMs) {
                        executeSurgicalReject(rawParsed, config, appTag, now)
                    }
                }
                return
            }
            is OfferCycleGuard.CheckResult.CacheHit -> {
                if (rawOverride == null && !rawParsed.isNegotiable) {
                    val cached = guard.cached
                    val br = PT_BR
                    val incomingPriceFmt = rawParsed.ridePrice?.let { String.format(br, "R$ %.2f", it) } ?: ""
                    val priceFmt = incomingPriceFmt.ifEmpty {
                        cached.offer.ridePrice?.let { String.format(br, "R$ %.2f", it) } ?: ""
                    }
                    log(
                        "[CACHE-OFERTA] $appTag Mesma corrida tocou de novo (${(now - cached.createdAtMs) / 1000}s" +
                            "${if (cached.userRejected) ", recusada antes" else ""}): reaproveitei ${cached.outcome} (${cached.card.statusLabel}) sem retrabalho"
                    )
                    lastFingerprint = rawParsed.fingerprint.ifBlank { cached.fingerprint }
                    lastEvaluatedAt = now
                    lastDecisionSummary = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now)) +
                        " ${cached.offer.appSource} ${cached.card.decision}: ${cached.offer.pickupAddress.orEmpty().take(40)} → " +
                        "${cached.offer.dropoffAddress.orEmpty().take(40)} (${cached.evaluation.reason.take(100)})"
                    dualCoordinator.rememberCandidateOffer(cached.offer, priceFmt, now)
                    val ledgerFuel = cached.offer.totalDistanceKm?.let { km ->
                        FuelCalculator.estimate(km, cached.offer.ridePrice, cached.offer.hourlyRate, config, requireFuelDisplayEnabled = false)?.cost
                    }
                    ledger.onOfferEvaluated(cached.offer, cached.evaluation.decision.name, ledgerFuel, now)
                    UsageTelemetry.recordOfferSeen(
                        context = applicationContext,
                        platformKey = cached.offer.appSource,
                        vehicle = configRepository.loadVehicleProfile().key,
                        zonesEnabled = rawConfig.zonesEnabled
                    )
                    statOffers++

                    val pickNeedsLearn = cached.trafficVerdict?.pickupPinDoubtful == true ||
                        cached.evaluation.pickupCoordApprox ||
                        cached.evaluation.reason.contains("Emb. incerto", ignoreCase = true)
                    val dropNeedsLearn = cached.trafficVerdict?.dropoffPinDoubtful == true ||
                        cached.evaluation.dropoffCoordApprox ||
                        cached.evaluation.reason.contains("Dest. incerto", ignoreCase = true)
                    recordOfferLearnHint(
                        cached.offer.appSource,
                        cached.offer.pickupAddress,
                        cached.offer.dropoffAddress,
                        pickNeedsLearn,
                        dropNeedsLearn,
                        now,
                        dropoffDistanceKm = cached.offer.dropoffDistanceKm,
                        totalDistanceKm = cached.offer.totalDistanceKm
                    )

                    val bannerHideMs = config.bannerAutoHideSeconds.coerceIn(1, 30) * 1000L
                    val (_, cachedScreenH) = currentScreenSizePx()
                    val cachedRejectYFrac = rawParsed.rejectTapPoint?.second?.let { it / cachedScreenH.toFloat() }
                    val cachedAnchorMode = CardLayoutMetrics.resolveAnchorMode(
                        appSource = rawParsed.appSource,
                        rejectTapYFraction = cachedRejectYFrac,
                        inActiveRide = inActiveRide || rawParsed.isInActiveRide,
                        hasNaoAfetaTaPill = rawParsed.hasNaoAfetaTaPill
                    )
                    val sigForQuick = OfferSignature.of(cached.offer.appSource, cached.offer.pickupAddress, cached.offer.dropoffAddress) ?: rawSignature
                    val quickFallbackLabel = if (sigForQuick != null && rawParsed.appSource == "99") QUICK_ACCEPT_LABEL else null
                    val displayCard = buildCachedOfferDisplayCard(
                        cached = cached,
                        incomingPriceText = incomingPriceFmt.ifEmpty { null },
                        bannerHideMs = bannerHideMs,
                        anchorMode = cachedAnchorMode,
                        actionsPaused = rawConfig.actionsPaused,
                        autoRejectEnabled = config.autoRejectEnabled,
                        autoRejectDelaySeconds = config.effectiveAutoRejectDelaySeconds(),
                        autoAcceptDelaySeconds = config.effectiveAutoAcceptDelaySeconds(),
                        quickAcceptFallbackLabel = quickFallbackLabel
                    )
                    if (config.showRideInfoBannerEnabled) {
                        activeBannerApp = cached.offer.appSource
                        activeBannerPrice = rawParsed.ridePrice ?: cached.price
                        activeBannerPickup = cached.offer.pickupAddress?.trim()?.lowercase().orEmpty()
                        activeBannerDropoff = cached.offer.dropoffAddress?.trim()?.lowercase().orEmpty()
                        activeBannerDecision = displayCard.decision
                        activeBannerShownAt = now
                        val qCb: (() -> Unit)? = if (displayCard.quickActionLabel != null && sigForQuick != null) {
                            { onQuickAcceptTapped(rawParsed, sigForQuick) }
                        } else {
                            null
                        }
                        overlayManager.showRideCard(displayCard, qCb)
                    }
                    val lockedOfferForRepeat = cached.offer.copy(
                        ridePrice = rawParsed.ridePrice ?: cached.offer.ridePrice,
                        fingerprint = rawParsed.fingerprint.ifBlank { cached.offer.fingerprint }
                    )
                    offerCycleGuard.lockActive(
                        parsed = lockedOfferForRepeat,
                        configKey = offerCacheKey,
                        wantsAutoReject = cached.outcome == OfferCycleGuard.ActionOutcome.AUTO_REJECT,
                        rejectReason = cached.rejectReason,
                        routeCheckInFlight = false,
                        finalizedCard = displayCard,
                        finalizedDecision = displayCard.decision,
                        nowMs = now,
                        rawFingerprint = rawParsed.fingerprint,
                        rawSignature = rawSignature,
                        userRejected = cached.userRejected
                    )
                    when (cached.outcome) {
                        OfferCycleGuard.ActionOutcome.AUTO_REJECT -> {
                            val shouldRejectNow = !rawConfig.actionsPaused && (config.autoRejectEnabled || cached.userRejected)
                            if (shouldRejectNow) {
                                stopRouteAlert()
                                stopVoiceWindow()
                                val rejectWhy = if (cached.userRejected) {
                                    "Recusada antes · recusando"
                                } else {
                                    cached.rejectReason ?: cached.evaluation.reason
                                }
                                scheduleOrExecuteAutoReject(
                                    rawParsed = rawParsed,
                                    parsed = rawParsed,
                                    config = config,
                                    appTag = appTag,
                                    now = now,
                                    rejectReason = rejectWhy,
                                    card = displayCard,
                                    baseStatus = "RECUSANDO",
                                    ignoreAutoRejectFlag = cached.userRejected
                                )
                            } else if (!rawConfig.actionsPaused) {
                                maybeStartVoiceWindow(
                                    rawParsed, config, displayCard, appTag, priceFmt,
                                    cached.evaluation.dropoffCoord, inActiveRide,
                                    allowAccept = rawConflict.action != DualRideCoordinator.ConflictAction.BLOCK_AUTO_ACCEPT_ONLY,
                                    quickLabel = displayCard.quickActionLabel
                                )
                            }
                        }
                        OfferCycleGuard.ActionOutcome.AUTO_ACCEPT -> {
                            if (!rawConfig.actionsPaused && now - appActionAt > 1200L) {
                                stopVoiceWindow()
                                scheduleOrExecuteAutoAccept(
                                    rawParsed = rawParsed,
                                    parsed = rawParsed,
                                    config = config,
                                    appTag = appTag,
                                    label = "[CACHE-OFERTA]",
                                    now = now,
                                    priceFmt = priceFmt,
                                    dropoffCoord = cached.evaluation.dropoffCoord,
                                    card = displayCard,
                                    isInterZone = cached.evaluation.decision == Decision.INTER_ZONE,
                                    interZoneTargetId = cached.evaluation.dropoffZoneId,
                                    trafficTried = false,
                                    trafficStartedAt = now,
                                    acceptedOfferRecord = cached.offer
                                )
                            }
                        }
                        OfferCycleGuard.ActionOutcome.MANUAL_CARD -> {
                            val allowVoiceAccept = rawConflict.action != DualRideCoordinator.ConflictAction.BLOCK_AUTO_ACCEPT_ONLY ||
                                displayCard.title.startsWith("Encaixe")
                            val cachedWorseTraffic = cached.trafficVerdict?.takeIf { !it.anyPinDoubtful && !it.passes }
                            if (cachedWorseTraffic != null) {
                                triggerWorseRouteAlertAndVoice(
                                    parsed = rawParsed,
                                    traffic = cachedWorseTraffic,
                                    config = config,
                                    card = displayCard,
                                    appTag = appTag,
                                    priceFmt = priceFmt,
                                    dropoffCoord = cached.evaluation.dropoffCoord,
                                    inActiveRide = inActiveRide,
                                    allowAccept = allowVoiceAccept,
                                    quickLabel = displayCard.quickActionLabel,
                                    shouldStartVoice = !rawConfig.actionsPaused
                                )
                            } else if (!rawConfig.actionsPaused) {
                                maybeStartVoiceWindow(
                                    rawParsed, config, displayCard, appTag, priceFmt,
                                    cached.evaluation.dropoffCoord, inActiveRide,
                                    allowAccept = allowVoiceAccept,
                                    quickLabel = displayCard.quickActionLabel
                                )
                            }
                        }
                    }
                    return
                }
            }
            OfferCycleGuard.CheckResult.EvaluateFresh -> Unit
        }

        val parsed = tryAiRescueOffer(rawParsed)
        val isSameOffer = parsed.fingerprint == lastFingerprint
        // Oferta nova: ja abre a conexao com o servidor enquanto avalia (o trajeto/transito responde mais rapido)
        if (!isSameOffer && config.needsTrafficCheck() && now - lastServerWarmAt > 60_000L) {
            lastServerWarmAt = now
            serviceScope.launch(Dispatchers.IO) { com.ligeirinho.filtrocorridas.account.ServerApi.warmUp() }
        }

        val evalStartedAt = System.currentTimeMillis()
        // Negocia: mesmas regras, mas com o R$/h minimo da Negocia quando ele esta ligado
        val ruleConfig = if (parsed.isNegotiable) config.forNegotiation() else config
        val result = evaluator.evaluate(parsed, ruleConfig, driverFix, inActiveRide, herePoint)
        val evalMs = System.currentTimeMillis() - evalStartedAt
        val conflict = dualCoordinator.evaluateOfferConflict(parsed, config)

        // Protecao contra deterioracao de 1 letra no OCR durante a MESMA oferta ja em tela
        // (ex.: 20/11 10:23 "Rua Srg. Paulo de Araujo" -> UNCERTAIN, 1s depois OCR leu "Rua Srq." e auto-recusou):
        // se o card ainda esta visivel para a mesma oferta com decisao nao-recusa e o frame seguinte virou
        // OUTSIDE_AREA so por falha de endereco (sem violacao de preco/nota/distancia/bloqueio), mantem a decisao anterior.
        val prevDecision = activeBannerDecision
        val uncertainUpgradedWithGeoProof = prevDecision == Decision.UNCERTAIN &&
            isGeoProvenOutsideReason(result.reason)
        if (result.decision == Decision.OUTSIDE_AREA &&
            prevDecision != null &&
            prevDecision != Decision.OUTSIDE_AREA &&
            prevDecision != Decision.UNKNOWN_KEEP &&
            !uncertainUpgradedWithGeoProof &&
            now - activeBannerShownAt <= 8_000L &&
            isSameActiveBannerOffer(parsed) &&
            isAddressOnlyOutsideReason(result.reason)
        ) {
            overlayManager.renewStickyBanner()
            log("[OCR-ESTABILIDADE] [$source] Mantive $prevDecision na mesma oferta: leitura seguinte deteriorou (${result.reason.take(90)})")
            return
        }

        lastFingerprint = parsed.fingerprint
        lastEvaluatedAt = now

        // Nome bloqueado visto com rua+numero ("Caxias Shopping, Rodovia Washington Luiz, 2895"):
        // grava o endereco para pegar o mesmo lugar com outro nome ("Entrada norte, Rod. Washington Luiz, 2895")
        if (result.learnedBlockedPlaces.isNotEmpty()) {
            configRepository.addBlockedPlaces(result.learnedBlockedPlaces).forEach { p ->
                log("[BLOQUEIO] Aprendi o endereço de '${p.term}': ${p.label}. Outros nomes do mesmo lugar também ficam bloqueados.")
            }
        }

        // ---- Encaixe 99 <-> Uber: durante corrida no outro app, a busca e medida do DESTINO dela ----
        // Regra do motorista (18/11): so com o passageiro da corrida atual A BORDO (corrida iniciada) e
        // [o que falta dela] + [ida ate o proximo passageiro] <= limite (padrao 3 min). Fora disso, vale a trava.
        var chainPlan: ChainPlanner.Plan? = null
        var chainNote: String? = null
        var decided = result
        val activeForChain = conflict.activeRide
        if (config.chainAcrossAppsEnabled && activeForChain != null &&
            (conflict.action == DualRideCoordinator.ConflictAction.BLOCK_AUTO_ACCEPT_ONLY ||
                conflict.action == DualRideCoordinator.ConflictAction.AUTO_REJECT_OTHER_APP)
        ) {
            val activeLabel = if (activeForChain.appSource.equals("UBER", true)) "Uber" else activeForChain.appSource
            val stage = dualCoordinator.activeStage()
            if (stage != RideProgress.Stage.TRIP) {
                chainNote = "⛓ Encaixe só depois que o passageiro da $activeLabel embarcar (corrida iniciada)"
                log(
                    "[ENCAIXE] $appTag não encaixa: a corrida da ${activeForChain.appSource} ainda não começou (" +
                        (if (stage == RideProgress.Stage.PICKUP || stage == RideProgress.Stage.WAITING_PASSENGER) "indo buscar / esperando o passageiro" else "etapa não lida") +
                        ") -> vale a trava"
                )
            } else {
                val remaining = dualCoordinator.remainingMinutes(now)
                chainPlan = suspendRunCatching {
                    chainPlanner.plan(activeForChain.appSource, activeForChain.dropoffAddress, parsed, remaining, config.chainMaxWaitMin)
                }.logFailure("motor:encadear", "Planejar corrida encadeada").getOrNull()
                if (chainPlan != null) {
                    val chained = evaluator.evaluate(
                        chainPlan.adjusted,
                        ruleConfig,
                        null,
                        inActiveRide = true,
                        driverPoint = herePoint
                    )
                    decided = chained.copy(
                        checklistText = chainPlan.summary() + "\n" + chained.checklistText.ifBlank { chained.reason }
                    )
                    log(
                        "[ENCAIXE] $appTag durante corrida ${activeForChain.appSource} (passageiro a bordo): busca real ${chainPlan.chainKm} km " +
                            "(o card dizia ${parsed.pickupDistanceKm ?: "?"} km) • ${chainPlan.timeText()} • " +
                            "tempo ${if (chainPlan.waitOk) "OK" else "ESTOURA"} • regras: ${chained.decision} -> ${chained.reason}"
                    )
                } else {
                    chainNote = "⛓ Não consegui medir a busca a partir do destino da $activeLabel"
                    log("[ENCAIXE] $appTag não deu para medir a busca a partir do destino da ${activeForChain.appSource} (endereço não achado no mapa): vale a trava")
                }
            }
        }
        val chainAcceptable = chainPlan != null &&
            (decided.decision == Decision.INSIDE_AREA || decided.decision == Decision.INTER_ZONE)
        val conflictAction = when {
            chainPlan == null -> conflict.action
            // passou nas regras e cabe no tempo: aceita e vira a corrida #2 (fila)
            chainAcceptable && chainPlan.waitOk -> DualRideCoordinator.ConflictAction.ALLOW_AS_SEQUENTIAL
            // regras recusam (busca longe, R$/h baixo, fora da area...): recusa normal
            decided.decision == Decision.OUTSIDE_AREA -> DualRideCoordinator.ConflictAction.ALLOW
            // passou nas regras mas o tempo estoura (ou nao li quanto falta): vale a trava
            else -> conflict.action
        }

        // ---- Corrida "Negocia" da 99 ----
        // Passa nas regras pelo valor do passageiro: aceita como corrida normal.
        // So o preco atrapalha (com o minimo das suas regras ela passaria em tudo): o app pede o valor
        // minimo (lapis -> escreve o valor -> Confirmar oferta). Area, nota, bloqueio... = recusa normal.
        val negotiation = if (parsed.isNegotiable && chainPlan == null) {
            runCatching { NegotiationAdvisor.advise(parsed, ruleConfig) }.logFailure("motor:negocia", "Calcular a Negocia").getOrNull()
        } else {
            null
        }
        var negotiatePriceOnly = false
        var negotiateTooFar = false
        var negotiateAtMinDecision: Decision? = null
        var negotiateAtMinZoneId: Long? = null
        var negotiateAtMinReason = ""
        if (negotiation != null && !negotiation.passesAtPassengerPrice &&
            (decided.decision == Decision.OUTSIDE_AREA || decided.decision == Decision.UNCERTAIN)
        ) {
            val atMin = suspendRunCatching {
                evaluator.evaluate(NegotiationAdvisor.withPrice(parsed, negotiation.minPrice), ruleConfig, driverFix, inActiveRide, herePoint)
            }.logFailure("motor:negocia-avaliar", "Avaliar o preço mínimo da Negocia").getOrNull()
            val priceOnly = atMin != null && (
                atMin.decision == Decision.INSIDE_AREA ||
                    atMin.decision == Decision.INTER_ZONE ||
                    atMin.decision == Decision.RETURN_TO_AREA
                )
            negotiateAtMinDecision = atMin?.decision
            negotiateAtMinZoneId = atMin?.dropoffZoneId
            negotiateAtMinReason = atMin?.reason.orEmpty()
            negotiatePriceOnly = priceOnly && negotiation.withinReach
            negotiateTooFar = priceOnly && !negotiation.withinReach
        }

        log("[$source] Decisao: ${decided.decision} (${evalMs}ms, estado=${rawConfig.runState}, gps=${driverFix != null}) -> ${decided.reason} | ${decided.checklistText}")
        if (parsed.isRideOffer && parsed.ridePrice != null && decided.decision != Decision.UNKNOWN_KEEP &&
            !com.ligeirinho.filtrocorridas.BuildConfig.DEBUG
        ) {
            AppAnalytics.logOnce(applicationContext, AppAnalytics.Milestone.FIRST_OFFER)
        }
        if (negotiation != null) {
            val what = when {
                negotiatePriceOnly -> "só o preço atrapalha: ${NegotiationAdvisor.logText(negotiation)} • peço o mínimo, não recuso"
                negotiateTooFar -> "só o preço atrapalha, mas ${NegotiationAdvisor.logText(negotiation)}: longe demais (+${negotiation.raisePercent}%), recusa normal"
                negotiation.passesAtPassengerPrice && (decided.decision == Decision.INSIDE_AREA || decided.decision == Decision.INTER_ZONE) ->
                    "${NegotiationAdvisor.logText(negotiation)} • segue como corrida normal"
                negotiateAtMinDecision != null ->
                    "mesmo pedindo R$ ${String.format(PT_BR, "%.2f", negotiation.minPrice)} ela não passaria (${negotiateAtMinReason.take(90)}) • segue a regra normal"
                else -> "o problema não é o preço (${decided.reason.take(80)}) • segue a regra normal"
            }
            log("[NEGOCIA] [${parsed.appSource}] R$ ${String.format(PT_BR, "%.2f", negotiation.passengerPrice)} " +
                "(botões ${parsed.counterOfferPrices.joinToString("/") { String.format(PT_BR, "%.2f", it) }.ifEmpty { "não lidos" }}): $what")
        }
        lastDecisionSummary = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now)) +
            " ${parsed.appSource} ${decided.decision}: ${parsed.pickupAddress.orEmpty().take(40)} → " +
            "${parsed.dropoffAddress.orEmpty().take(40)} (${decided.reason.take(100)})"

        val br = PT_BR
        val priceFmt = parsed.ridePrice?.let { String.format(br, "R$ %.2f", it) } ?: ""
        dualCoordinator.rememberCandidateOffer(parsed, priceFmt, now)
        val ledgerFuel = parsed.totalDistanceKm?.let { km ->
            FuelCalculator.estimate(km, parsed.ridePrice, parsed.hourlyRate, config, requireFuelDisplayEnabled = false)?.cost
        }
        ledger.onOfferEvaluated(parsed, if (negotiatePriceOnly) "NEGOCIA" else decided.decision.name, ledgerFuel, now)
        if (!isSameOffer) {
            UsageTelemetry.recordOfferSeen(
                context = applicationContext,
                platformKey = parsed.appSource,
                vehicle = configRepository.loadVehicleProfile().key,
                zonesEnabled = rawConfig.zonesEnabled
            )
            logRouteSample(
                parsed, config, driverFix, decided.decision.name,
                knownPickup = decided.pickupCoords.firstOrNull(),
                knownDropoff = decided.dropoffCoord
            )
        }
        statOffers++
        val kmFmt = parsed.pricePerKm?.let { String.format(br, "R$ %.2f/km", it) } ?: ""
        val totKmFmt = parsed.totalDistanceKm?.let { String.format(br, "%.1f km", it) } ?: ""
        val ratingFmt = parsed.passengerRating?.let { String.format(br, "★ %.2f", it) }
            ?: if (parsed.isNewPassenger) "★ Novo" else ""
        val stopsFmt = if (parsed.hasMultipleStops) "🛑 ${parsed.stopsCount} parada(s)" else ""

        val fuelEstimate = FuelCalculator.estimate(parsed, config)
        val rawHrFmt = parsed.hourlyRate?.let { String.format(br, "R$ %.0f/h", it) } ?: ""
        val netHrText = fuelEstimate?.netHourlyText
        val hrFmt = if (config.useNetHourlyRate && netHrText != null) {
            netHrText
        } else {
            rawHrFmt
        }
        val parsedTotalMin = parsed.dropoffMinutes?.takeIf { it > 0 }?.let { ride ->
            parsed.pickupMinutes?.takeIf { it >= 0 }?.let { pickup -> (pickup + ride).roundToInt().takeIf { it > 0 } }
        }
        val profitLabel = RideCardBuilder.formatProfitText(
            fuelEstimate = fuelEstimate,
            ridePrice = parsed.ridePrice,
            showProfitMarginPct = config.showProfitMarginPct,
            showRatePerMin = config.showRatePerMin,
            durationMinutes = parsedTotalMin
        )
        val secondaryList = listOf(kmFmt, totKmFmt, ratingFmt, stopsFmt).filter { it.isNotEmpty() }

        var savedShotPath = ""
        if (!isSameOffer && (!parsed.pickupAddress.isNullOrBlank() || !parsed.dropoffAddress.isNullOrBlank() || parsed.ridePrice != null)) {
            if (parsed.fingerprint != lastOfferAudioFingerprint) {
                lastOfferAudioFingerprint = parsed.fingerprint
                if (config.offerSoundsEnabled) {
                    offerAudioFeedbackLazy.value.playClassificationSound(
                        OfferAudioFeedback.toneForDecision(decided.decision),
                        now
                    )
                }
                val voskSpeaking = config.voiceCommandsEnabled && config.voiceSpeakSummaryEnabled &&
                    AccountGate.canUseVoice(applicationContext) && VoiceModelManager.isInstalled(applicationContext)
                if (config.standaloneTtsSummaryEnabled && !voskSpeaking) {
                    val summary = VoiceCommandParser.buildShortSpeech(parsed)
                    if (summary.isNotBlank()) {
                        offerAudioFeedbackLazy.value.speakSummaryIfAllowed(summary, voskAlreadySpeaking = false, nowMs = now)
                    }
                }
            }
            val timeShort = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            savedShotPath = if (pendingShotBytes != null && config.shouldSaveScreenshotForDecision(decided.decision)) {
                val targetPath = ConfigRepository.buildRideScreenshotPath(this, now)
                val written = withContext(Dispatchers.IO) {
                    ConfigRepository.saveRideScreenshotBytesToPath(targetPath, pendingShotBytes)
                }
                if (written) {
                    lastSavedShotFingerprint = parsed.fingerprint
                    // Registra metadados da corrida junto do print limpo para replay direto no Simulador Ao Vivo
                    val simRec = org.json.JSONObject()
                        .put("ts", now)
                        .put("kind", "offer")
                        .put("file", java.io.File(targetPath).name)
                        .put("app", parsed.appSource)
                        .put("fingerprint", parsed.fingerprint)
                        .put("driverLat", herePoint?.first ?: org.json.JSONObject.NULL)
                        .put("driverLng", herePoint?.second ?: org.json.JSONObject.NULL)
                        .put("driverAcc", driverFix?.accuracyMeters ?: org.json.JSONObject.NULL)
                        .put("inActiveRide", inActiveRide)
                        .put("pickup", parsed.pickupAddress.orEmpty())
                        .put("dropoff", parsed.dropoffAddress.orEmpty())
                        .put("price", parsed.ridePrice ?: org.json.JSONObject.NULL)
                        .put("hourly", parsed.hourlyRate ?: org.json.JSONObject.NULL)
                        .put("pickupKm", parsed.pickupDistanceKm ?: org.json.JSONObject.NULL)
                        .put("totalKm", parsed.totalDistanceKm ?: org.json.JSONObject.NULL)
                        .put("rating", parsed.passengerRating ?: org.json.JSONObject.NULL)
                        .put("decision", decided.decision.name)
                        .put("reason", decided.reason)
                        .put("pickLat", decided.pickupCoords.firstOrNull()?.first ?: org.json.JSONObject.NULL)
                        .put("pickLng", decided.pickupCoords.firstOrNull()?.second ?: org.json.JSONObject.NULL)
                        .put("dropLat", decided.dropoffCoord?.first ?: org.json.JSONObject.NULL)
                        .put("dropLng", decided.dropoffCoord?.second ?: org.json.JSONObject.NULL)
                    ConfigRepository.appendSimCaptureRecord(applicationContext, simRec.toString())
                    targetPath
                } else {
                    ""
                }
            } else {
                ""
            }
            val historyItem = RideHistoryItem(
                id = now,
                timeFormatted = timeShort,
                pickupAddress = "${parsed.appSource}: ${parsed.pickupAddress.orEmpty()}",
                dropoffAddress = parsed.dropoffAddress.orEmpty(),
                priceText = priceFmt,
                pricePerKmText = kmFmt,
                hourlyRateText = hrFmt,
                ratingText = ratingFmt,
                isInsideArea = decided.decision == Decision.INSIDE_AREA || decided.decision == Decision.INTER_ZONE,
                reason = decided.reason,
                screenshotPath = savedShotPath,
                vehicleProfile = config.vehicleProfile.key
            )
            configRepository.addRideHistory(historyItem)
        }

        val checklist = decided.checklistText.ifBlank { decided.reason }
        val baseStructured = RideCardBuilder.fromEvaluation(chainPlan?.adjusted ?: parsed, ruleConfig, decided).let { s ->
            if (chainPlan != null) RideCardBuilder.withPrependAlert(s, chainPlan.summary(), SlotState.INFO, "⛓") else s
        }
        // Registra se embarque ou destino caiu em incerto/aproximado (para oferecer "📍 Salvar ponto exato" ao fim da corrida)
        val pickNeedsLearn = decided.pickupCoordApprox ||
            decided.reason.contains("Emb. incerto", ignoreCase = true) ||
            checklist.contains("⚠ Embarque", ignoreCase = true) ||
            (decided.decision == Decision.UNCERTAIN && !decided.reason.contains("Dest. incerto", ignoreCase = true))
        val dropNeedsLearn = decided.dropoffCoordApprox ||
            decided.reason.contains("Dest. incerto", ignoreCase = true) ||
            checklist.contains("⚠ Destino", ignoreCase = true) ||
            (decided.decision == Decision.UNCERTAIN && !decided.reason.contains("Emb. incerto", ignoreCase = true))
        recordOfferLearnHint(
            parsed.appSource,
            parsed.pickupAddress,
            parsed.dropoffAddress,
            pickNeedsLearn,
            dropNeedsLearn,
            now,
            dropoffDistanceKm = parsed.dropoffDistanceKm,
            totalDistanceKm = parsed.totalDistanceKm
        )

        val bannerHideMs = config.bannerAutoHideSeconds.coerceIn(1, 30) * 1000L
        val sameBannerOffer = isSameActiveBannerOffer(parsed)
        val (_, screenH) = currentScreenSizePx()
        val rejectYFrac = (parsed.rejectTapPoint?.second ?: rawParsed.rejectTapPoint?.second)?.let { it / screenH.toFloat() }
        val offerAnchorMode = CardLayoutMetrics.resolveAnchorMode(
            appSource = parsed.appSource,
            rejectTapYFraction = rejectYFrac,
            inActiveRide = inActiveRide || parsed.isInActiveRide,
            hasNaoAfetaTaPill = parsed.hasNaoAfetaTaPill || rawParsed.hasNaoAfetaTaPill
        )

        // ---- "Aceitar se tocar de novo": corrida que voce liberou no botao do card ----
        val signature = OfferSignature.of(parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress)
        acceptOverrides.removeAll { it.until < now }
        val override = signature?.let { s -> acceptOverrides.firstOrNull { it.sig.matches(s) } }

        val blockedByConflict = conflictAction == DualRideCoordinator.ConflictAction.BLOCK_AUTO_ACCEPT_ONLY
        val isOutAndBack = decided.decision == Decision.INTER_ZONE && decided.reason.contains("Ida e volta", ignoreCase = true)
        // Negocia que passa nas regras pelo valor do passageiro e aceita como corrida normal
        // Sem o valor da corrida lido, com criterio faltando ou em "Ida e volta", nao aceita sozinho (e mostra o botao discreto da 99)
        val willAutoAccept = parsed.ridePrice != null &&
            !decided.hasMissingEnabledFilter &&
            !isOutAndBack &&
            conflictAction != DualRideCoordinator.ConflictAction.AUTO_REJECT_OTHER_APP &&
            when (decided.decision) {
                Decision.INSIDE_AREA -> config.autoAcceptInsideArea && !blockedByConflict
                Decision.INTER_ZONE -> config.canAutoAcceptInterZone(decided.dropoffZoneId) && !blockedByConflict
                else -> false
            }
        // Botao discreto grudado no card: so quando o app NAO vai aceitar sozinho (as vezes o app erra).
        // Na Negocia em que so o preco atrapalha, nao: o botao aceitaria pelo valor baixo do passageiro.
        // So na 99: e ela que toca a mesma corrida de novo (a Uber nao repete a oferta)
        val quickLabel = if (override == null && !willAutoAccept && signature != null &&
            decided.decision != Decision.UNKNOWN_KEEP && !negotiatePriceOnly &&
            parsed.appSource == "99"
        ) QUICK_ACCEPT_LABEL else null
        val quickCallback: (() -> Unit)? = if (quickLabel != null && signature != null) {
            { onQuickAcceptTapped(parsed, signature) }
        } else {
            null
        }

        fun maybeShowBanner(cardModel: RideCardModel) {
            if (!config.showRideInfoBannerEnabled) return
            val anchored = if (cardModel.anchorMode != offerAnchorMode) cardModel.copy(anchorMode = offerAnchorMode) else cardModel
            val voiceListeningThis = activeVoiceFingerprint == parsed.fingerprint && voiceListener?.isListening == true
            val model = when {
                rawConfig.actionsPaused -> anchored.copy(statusLabel = "PAUSADO · SÓ LEITURA", stickyWhileOfferVisible = true, voiceListening = false)
                voiceListeningThis -> anchored.copy(stickyWhileOfferVisible = true, voiceListening = true)
                else -> anchored
            }
            if (sameBannerOffer) {
                if (overlayManager.isBannerVisible() && (model.stickyWhileOfferVisible || (now - activeBannerShownAt) < maxOf(bannerHideMs, model.autoHideMs))) {
                    overlayManager.updateRideCardContent(model)
                    if (model.stickyWhileOfferVisible) overlayManager.renewStickyBanner()
                }
                return
            }
            activeBannerApp = parsed.appSource
            activeBannerPrice = parsed.ridePrice
            activeBannerPickup = parsed.pickupAddress?.trim()?.lowercase().orEmpty()
            activeBannerDropoff = parsed.dropoffAddress?.trim()?.lowercase().orEmpty()
            activeBannerDecision = decided.decision
            activeBannerShownAt = now
            overlayManager.showRideCard(model.copy(quickActionLabel = quickLabel), quickCallback)
        }

        // Print limpo: mantem a foto original em resolucao nativa SEM colar o card do Ligeirinho por cima.
        // No Historico do app os dados da decisao ja aparecem abaixo da foto, e o print limpo pode ser
        // reutilizado diretamente no Simulador Ao Vivo sem interferir no OCR!
        fun scheduleShotWithCard(@Suppress("UNUSED_PARAMETER") statusText: String) {
            // Intencionalmente mantem o arquivo original limpo salvo em savedShotPath
        }

        fun lockCurrentOffer(
            wantsAutoReject: Boolean,
            rejectReason: String? = null,
            routeCheckInFlight: Boolean = false,
            finalizedCard: RideCardModel? = null,
            finalizedDecision: Decision? = null
        ) {
            offerCycleGuard.lockActive(
                parsed = parsed,
                configKey = offerCacheKey,
                wantsAutoReject = wantsAutoReject,
                rejectReason = rejectReason,
                routeCheckInFlight = routeCheckInFlight,
                finalizedCard = finalizedCard,
                finalizedDecision = finalizedDecision,
                nowMs = now,
                rawFingerprint = rawParsed.fingerprint,
                rawSignature = rawSignature,
                rawPickupAddress = rawParsed.pickupAddress,
                rawDropoffAddress = rawParsed.dropoffAddress
            )
        }

        fun recordOfferToGuard(
            card: RideCardModel,
            outcome: OfferCycleGuard.ActionOutcome,
            trafficVerdict: TrafficCheck.Verdict? = null,
            rejectReason: String? = null,
            cacheInRepeat: Boolean = true
        ) {
            val cardWithQuick = if (card.quickActionLabel == null && quickLabel != null) {
                card.copy(quickActionLabel = quickLabel)
            } else {
                card
            }
            offerCycleGuard.recordFinalized(
                OfferCycleGuard.CachedOfferDecision(
                    appSource = parsed.appSource,
                    fingerprint = parsed.fingerprint,
                    signature = signature ?: rawSignature,
                    price = parsed.ridePrice,
                    totalDistanceKm = parsed.totalDistanceKm,
                    configKey = offerCacheKey,
                    driverPoint = herePoint,
                    offer = parsed,
                    evaluation = decided,
                    card = cardWithQuick,
                    trafficVerdict = trafficVerdict,
                    trafficQuotaExceeded = lastTrafficQuotaExceeded,
                    outcome = outcome,
                    rejectReason = rejectReason,
                    quickLabel = cardWithQuick.quickActionLabel,
                    createdAtMs = now,
                    rawFingerprint = rawParsed.fingerprint,
                    rawSignature = rawSignature
                ),
                updateActiveLock = true,
                cacheInRepeat = cacheInRepeat
            )
        }

        if (override != null) {
            val activeConflictRide = conflict.activeRide
            val overrideBlockedByOtherApp = conflictAction == DualRideCoordinator.ConflictAction.AUTO_REJECT_OTHER_APP || blockedByConflict
            val priceCheck = QuickAcceptPrice.check(override.price, parsed.ridePrice)
            val priceDropped = priceCheck == QuickAcceptPrice.Check.DROPPED
            val priceUnread = priceCheck == QuickAcceptPrice.Check.UNREAD
            val overrideManualOnly = rawConfig.actionsPaused || overrideBlockedByOtherApp || priceDropped || priceUnread
            val oldPriceFmt = override.price?.let { String.format(PT_BR, "R$ %.2f", it) }.orEmpty()
            val overrideAlert = when {
                overrideBlockedByOtherApp -> AlertSlot(
                    "Em viagem na ${activeConflictRide?.appSource ?: "outro app"}: não dei duplo aceite",
                    SlotState.WARN,
                    "🔒"
                )
                priceDropped -> AlertSlot(
                    "Tocou mais barata: liberada por $oldPriceFmt, agora $priceFmt",
                    SlotState.WARN,
                    "↓"
                )
                priceUnread -> AlertSlot(
                    "Tocou de novo, mas não consegui ler o valor",
                    SlotState.BAD,
                    "✕"
                )
                else -> AlertSlot(
                    "Tocou de novo: você pediu para aceitar",
                    SlotState.OK,
                    "✓"
                )
            }
            val overrideStructured = RideCardBuilder.withPrependAlert(baseStructured, overrideAlert)
            val overrideCard = RideCardModel(
                    decision = Decision.INSIDE_AREA,
                    appSource = parsed.appSource,
                    title = when {
                        overrideBlockedByOtherApp -> "Liberada · em viagem (${activeConflictRide?.appSource ?: "?"})"
                        priceDropped -> "↓ Preço baixou: $oldPriceFmt → $priceFmt"
                        priceUnread -> "Liberada · não li o valor"
                        else -> "Você liberou esta corrida"
                    },
                    statusLabel = when {
                        priceDropped -> "↓ PREÇO BAIXOU · VOCÊ DECIDE"
                        overrideManualOnly -> "VOCÊ DECIDE"
                        else -> "ACEITANDO"
                    },
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = if (overrideBlockedByOtherApp) {
                        "🔒 Em viagem na ${activeConflictRide?.appSource ?: "outro app"}: não dei duplo aceite\n✔ Tocou de novo: você liberou antes\n$checklist"
                    } else if (priceDropped) {
                        "↓ Tocou de novo mais barata: você liberou por $oldPriceFmt, agora é $priceFmt. Não aceitei sozinho.\n$checklist"
                    } else if (priceUnread) {
                        "✘ Tocou de novo, mas não consegui ler o valor: não aceitei sozinho\n$checklist"
                    } else {
                        "✔ Tocou de novo: você pediu para aceitar\n$checklist"
                    },
                    autoHideMs = bannerHideMs,
                    stickyWhileOfferVisible = overrideManualOnly,
                    anchorMode = offerAnchorMode,
                    structured = overrideStructured
                )
            maybeShowBanner(overrideCard)
            scheduleShotWithCard(if (overrideBlockedByOtherApp) "LIBERADA · EM VIAGEM" else "LIBERADA POR VOCÊ")
            if (rawConfig.actionsPaused) {
                lockCurrentOffer(wantsAutoReject = false, finalizedCard = overrideCard, finalizedDecision = overrideCard.decision)
                log("[LIBERADA] $appTag A corrida que você liberou tocou de novo, mas o filtro está em PAUSA: mantive a liberação e só mostrei o card")
                return
            }
            if (priceDropped || priceUnread) {
                lockCurrentOffer(wantsAutoReject = false, finalizedCard = overrideCard, finalizedDecision = overrideCard.decision)
                maybeStartVoiceWindow(parsed, config, overrideCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = !overrideBlockedByOtherApp, quickLabel = quickLabel)
                val warnKey = "${parsed.appSource}|${parsed.fingerprint}|$priceDropped|$priceFmt"
                if (warnKey != lastLiberadaWarnKey || now - lastLiberadaWarnAt > 15_000L) {
                    lastLiberadaWarnKey = warnKey
                    lastLiberadaWarnAt = now
                    log("[LIBERADA] $appTag A corrida que você liberou tocou de novo " +
                        (if (priceDropped) "MAIS BARATA ($oldPriceFmt → $priceFmt)" else "sem valor lido") +
                        ": não aceitei sozinho, mostrei o card ↓ (a liberação continua valendo para o valor antigo)")
                }
                return
            }
            if (overrideBlockedByOtherApp) {
                lockCurrentOffer(wantsAutoReject = false, finalizedCard = overrideCard, finalizedDecision = overrideCard.decision)
                maybeStartVoiceWindow(parsed, config, overrideCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = false, quickLabel = quickLabel)
                log("[LIBERADA] $appTag A corrida que você liberou tocou de novo, mas há corrida ativa na ${activeConflictRide?.appSource}: bloqueei duplo aceite e mantive o card")
                return
            }
            stopVoiceWindow()
            acceptOverrides.remove(override)
            lastActionAt = now
            lastActionAtByApp[parsed.appSource] = now
            if (config.humanDelayEnabled) delay(Random.nextLong(280L, 520L))
            if (!isOfferAppStillSafeToTap(config, parsed.appSource)) {
                offerCycleGuard.clearActiveLock()
                log("[LIBERADA] $appTag aceite cancelado: janela mudou durante o atraso")
                return
            }
            val accepted = performAcceptForOffer(parsed)
            log("[LIBERADA] $appTag A corrida que você liberou tocou de novo: aceite disparado (sucesso=$accepted) • regras diziam: ${decided.reason}")
            if (accepted) registerAccepted(parsed, config, priceFmt, now, decided.dropoffCoord)
            else offerCycleGuard.clearActiveLock()
            return
        }

        // Opcao 2 do Controle de Conflito: recusa automaticamente TODAS as corridas do outro app durante viagem ativa
        if (conflictAction == DualRideCoordinator.ConflictAction.AUTO_REJECT_OTHER_APP) {
            val active = conflict.activeRide
            val activeDest = active?.dropoffAddress?.ifBlank { active.pickupAddress }.orEmpty()
            val conflictChecklist = buildString {
                append("🔒 Em viagem [${active?.appSource ?: "?"}]")
                if (activeDest.isNotBlank()) append(" → Dest: $activeDest")
                append("\n")
                chainNote?.let { append(it).append("\n") }
                chainPlan?.takeIf { !it.waitOk }?.let { append("⚠ Tempo: ").append(it.timeText()).append("\n") }
                append(checklist)
            }
            val conflictRejectDelaySec = if (config.autoRejectEnabled) config.effectiveAutoRejectDelaySeconds() else 0
            val baseConflictStatus = if (config.autoRejectEnabled) "RECUSANDO CONFLITO" else "BLOQUEADO"
            val status = if (config.autoRejectEnabled) {
                AutoActionDelay.formatCountdownStatus(baseConflictStatus, conflictRejectDelaySec, AutoActionDelay.ActionKind.AUTO_REJECT)
            } else {
                baseConflictStatus
            }
            val conflictAlertText = buildString {
                append("Em viagem [${active?.appSource ?: "?"}]")
                if (activeDest.isNotBlank()) append(" → Dest: $activeDest")
            }
            var conflictStructured = baseStructured
            chainPlan?.takeIf { !it.waitOk }?.let {
                conflictStructured = RideCardBuilder.withPrependAlert(conflictStructured, "Tempo: ${it.timeText()}", SlotState.WARN, "⚠")
            }
            chainNote?.let {
                conflictStructured = RideCardBuilder.withPrependAlert(conflictStructured, it, SlotState.INFO, "⛓")
            }
            conflictStructured = RideCardBuilder.withPrependAlert(conflictStructured, conflictAlertText, SlotState.BAD, "🔒")
            val conflictCard = RideCardModel(
                decision = Decision.OUTSIDE_AREA,
                appSource = parsed.appSource,
                title = "Conflito (${active?.appSource ?: "em corrida"})",
                statusLabel = status,
                priceText = priceFmt.ifEmpty { null },
                hourlyText = hrFmt.ifEmpty { null },
                secondaryMetrics = secondaryList,
                fuelText = fuelEstimate?.costText,
                profitText = profitLabel,
                profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                checklist = conflictChecklist,
                autoHideMs = AutoActionDelay.effectiveBannerHideMs(bannerHideMs, conflictRejectDelaySec),
                stickyWhileOfferVisible = !config.autoRejectEnabled,
                anchorMode = offerAnchorMode,
                structured = conflictStructured
            )
            maybeShowBanner(conflictCard)
            scheduleShotWithCard(baseConflictStatus)
            val conflictReason = "Conflito em corrida"
            lockCurrentOffer(
                wantsAutoReject = config.autoRejectEnabled,
                rejectReason = conflictReason,
                finalizedCard = conflictCard,
                finalizedDecision = Decision.OUTSIDE_AREA
            )
            recordOfferToGuard(
                card = conflictCard.copy(statusLabel = baseConflictStatus, autoHideMs = bannerHideMs),
                outcome = if (config.autoRejectEnabled) OfferCycleGuard.ActionOutcome.AUTO_REJECT else OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                rejectReason = conflictReason
            )
            if (config.autoRejectEnabled) {
                stopRouteAlert()
                stopVoiceWindow()
                scheduleOrExecuteAutoReject(
                    rawParsed = rawParsed,
                    parsed = parsed,
                    config = config,
                    appTag = appTag,
                    now = now,
                    rejectReason = conflictReason,
                    card = conflictCard.copy(quickActionLabel = quickLabel),
                    baseStatus = baseConflictStatus
                )
            } else if (!rawConfig.actionsPaused) {
                maybeStartVoiceWindow(parsed, config, conflictCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = false, quickLabel = null)
            }
            return
        }

        // Pintura por zona: card com a cor da zona de destino (so corridas aceitaveis/retorno/entre zonas; vermelho nunca muda)
        val dropoffZone = decided.dropoffZoneId?.let { id -> config.mapZones.firstOrNull { it.id == id } }
        val zoneColorHex = if (config.zoneCardColorsEnabled) {
            dropoffZone?.cardColorHex?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val destinationZoneName = dropoffZone?.name?.trim()?.takeIf { it.isNotBlank() }
        val destinationZoneColorHex = dropoffZone?.let { z ->
            if (config.zoneCardColorsEnabled) {
                z.cardColorHex.takeIf { it.isNotBlank() } ?: "#16A34A"
            } else {
                "#16A34A"
            }
        }
        val negotiateZoneColorHex = if (config.zoneCardColorsEnabled && negotiateAtMinZoneId != null) {
            config.mapZones.firstOrNull { it.id == negotiateAtMinZoneId }?.cardColorHex?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val chainApp = chainPlan?.activeApp?.let { if (it.equals("UBER", true)) "Uber" else it }
        val chainWaitNote = chainPlan?.let { p ->
            if (p.waitOk) null
            else if (p.remainingMin == null) "⚠ Não li quanto falta da $chainApp: não encaixa"
            else "⚠ ${p.timeText()}: não encaixa"
        } ?: chainNote

        suspend fun showTrafficRejectedCard(
            traffic: TrafficCheck.Verdict,
            baseChecklist: String,
            zoneWasUncertain: Boolean = false,
            baseStructuredForCard: StructuredRideData = baseStructured
        ) {
            val shouldAutoReject = traffic.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT &&
                !rawConfig.actionsPaused && config.autoRejectEnabled
            val trafficHourlyText = traffic.netHourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h líq." }
                ?: traffic.hourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h" }
                ?: hrFmt.ifEmpty { null }
            val redStructured = RideCardBuilder.withTrafficVerdict(
                baseStructuredForCard,
                traffic,
                ruleConfig,
                zoneWasUncertain = zoneWasUncertain
            )
            val trafficRejectDelaySec = if (shouldAutoReject) config.effectiveAutoRejectDelaySeconds() else 0
            val finalRedCard = buildTrafficRejectedCard(
                appSource = parsed.appSource,
                traffic = traffic,
                priceText = priceFmt.ifEmpty { null },
                hourlyText = trafficHourlyText,
                secondaryMetrics = secondaryList,
                fuelText = fuelEstimate?.costText,
                profitText = profitLabel,
                profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                baseChecklist = baseChecklist,
                autoHideMs = bannerHideMs,
                anchorMode = offerAnchorMode,
                structured = redStructured,
                zoneWasUncertain = zoneWasUncertain,
                quickAcceptLabel = if (signature != null && parsed.appSource == "99") QUICK_ACCEPT_LABEL else null,
                actionsPaused = rawConfig.actionsPaused,
                autoRejectEnabled = config.autoRejectEnabled,
                autoRejectDelaySeconds = trafficRejectDelaySec,
                destinationZoneName = destinationZoneName,
                destinationZoneColorHex = destinationZoneColorHex
            )
            activeBannerDecision = Decision.OUTSIDE_AREA
            val rejectMsg = "Trânsito: ${traffic.summary()}"
            if (shouldAutoReject) {
                stopRouteAlert()
                stopVoiceWindow()
                lockCurrentOffer(
                    wantsAutoReject = true,
                    rejectReason = rejectMsg,
                    routeCheckInFlight = false,
                    finalizedCard = finalRedCard,
                    finalizedDecision = Decision.OUTSIDE_AREA
                )
                recordOfferToGuard(
                    card = finalRedCard.copy(statusLabel = "RECUSANDO", autoHideMs = bannerHideMs),
                    outcome = OfferCycleGuard.ActionOutcome.AUTO_REJECT,
                    trafficVerdict = traffic,
                    rejectReason = rejectMsg,
                    cacheInRepeat = true
                )
                if (config.showRideInfoBannerEnabled) {
                    val quickCb: (() -> Unit)? = if (finalRedCard.quickActionLabel != null && signature != null) {
                        { onQuickAcceptTapped(parsed, signature) }
                    } else {
                        null
                    }
                    overlayManager.showRideCard(finalRedCard, quickCb)
                }
                scheduleShotWithCard("RECUSANDO")
                log("[TRANSITO] $appTag ${traffic.summary()}: ação configurada = RECUSAR -> auto-recusa${if (trafficRejectDelaySec > 0) " em ${trafficRejectDelaySec}s" else " imediata"}${if (zoneWasUncertain) " (oferta era incerta)" else ""}")
                scheduleOrExecuteAutoReject(
                    rawParsed = rawParsed,
                    parsed = parsed,
                    config = config,
                    appTag = appTag,
                    now = System.currentTimeMillis(),
                    rejectReason = rejectMsg,
                    card = finalRedCard,
                    baseStatus = "RECUSANDO"
                )
                return
            }
            lockCurrentOffer(
                wantsAutoReject = false,
                rejectReason = rejectMsg,
                routeCheckInFlight = false,
                finalizedCard = finalRedCard,
                finalizedDecision = Decision.OUTSIDE_AREA
            )
            recordOfferToGuard(
                card = finalRedCard,
                outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                trafficVerdict = traffic,
                rejectReason = rejectMsg,
                cacheInRepeat = false
            )
            // Aviso sem fechar a corrida: quem decide é o motorista (só vai pro cache se você recusar)
            if (config.showRideInfoBannerEnabled) {
                if (finalRedCard.quickActionLabel != null && signature != null) {
                    overlayManager.showRideCard(finalRedCard) { onQuickAcceptTapped(parsed, signature) }
                } else {
                    overlayManager.showRideCard(finalRedCard, null)
                }
            }
            scheduleShotWithCard("TRÂNSITO")
            log("[TRANSITO] $appTag ${traffic.summary()}: rota/trânsito ruim, não aceitei nem fechei — você decide${if (zoneWasUncertain) " (oferta era incerta)" else ""}")
            if (traffic.resolvedAction == FilterConfig.TRAFFIC_ACTION_DECIDE) {
                triggerWorseRouteAlertAndVoice(
                    parsed = parsed,
                    traffic = traffic,
                    config = config,
                    card = finalRedCard,
                    appTag = appTag,
                    priceFmt = priceFmt,
                    dropoffCoord = decided.dropoffCoord,
                    inActiveRide = inActiveRide,
                    allowAccept = !blockedByConflict,
                    quickLabel = finalRedCard.quickActionLabel,
                    shouldStartVoice = !rawConfig.actionsPaused
                )
            } else if (!rawConfig.actionsPaused) {
                maybeStartVoiceWindow(
                    parsed = parsed,
                    config = config,
                    baseCard = finalRedCard,
                    appTag = appTag,
                    priceFmt = priceFmt,
                    dropoffCoord = decided.dropoffCoord,
                    inActiveRide = inActiveRide,
                    allowAccept = !blockedByConflict,
                    quickLabel = finalRedCard.quickActionLabel
                )
            }
        }

        // Em Entre Zonas (sem auto-aceite) e Retorno a Area, se a rota real reprovar nas regras:
        // - resolvedAction == REJECT: card VERMELHO puro "RECUSANDO" (sem Rubi-Vinho) + auto-recusa imediata;
        // - resolvedAction == DECIDE: card RUBI-VINHO + OURO "ROTA REAL PIOR / TRÂNSITO PIOR · VOCÊ DECIDE".
        fun applyManualRouteVerdict(baseCard: RideCardModel, v: TrafficCheck.Verdict): RideCardModel {
            val isVoiceOn = activeVoiceFingerprint == parsed.fingerprint && voiceListener?.isListening == true
            val updatedStructured = baseCard.structured?.let {
                RideCardBuilder.withTrafficVerdict(it, v, ruleConfig)
            }
            if (v.anyPinDoubtful) {
                return baseCard.copy(
                    statusLabel = if (v.pickupPinDoubtful) "EMBARQUE DUVIDOSO · VOCÊ DECIDE" else "DESTINO DUVIDOSO · VOCÊ DECIDE",
                    checklist = "${v.doubtfulLine()}\n${baseCard.checklist}",
                    stickyWhileOfferVisible = true,
                    isCheckingRoute = false,
                    quickActionLabel = quickLabel,
                    voiceListening = isVoiceOn,
                    structured = updatedStructured
                )
            }
            if (!v.passes) {
                val trafficHourlyText = v.netHourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h líq." }
                    ?: v.hourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h" }
                    ?: baseCard.hourlyText
                val worseTitle = TrafficCheck.rejectedCardTitle(v.problems, v.source)
                if (v.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT) {
                    val autoRejNow = !rawConfig.actionsPaused && config.autoRejectEnabled
                    val rejectDelaySec = if (autoRejNow) config.effectiveAutoRejectDelaySeconds() else 0
                    val status = when {
                        rawConfig.actionsPaused -> "PAUSADO · SÓ LEITURA"
                        config.autoRejectEnabled -> AutoActionDelay.formatCountdownStatus("RECUSANDO", rejectDelaySec, AutoActionDelay.ActionKind.AUTO_REJECT)
                        else -> "RECUSA OFF"
                    }
                    return baseCard.copy(
                        decision = Decision.OUTSIDE_AREA,
                        zoneColorHex = null,
                        title = worseTitle,
                        statusLabel = status,
                        hourlyText = trafficHourlyText,
                        checklist = "✘ ${v.summary()}\n${baseCard.checklist}",
                        autoHideMs = if (autoRejNow) AutoActionDelay.effectiveBannerHideMs(baseCard.autoHideMs, rejectDelaySec) else baseCard.autoHideMs,
                        stickyWhileOfferVisible = !autoRejNow,
                        isCheckingRoute = false,
                        destinationZoneName = null,
                        destinationZoneColorHex = null,
                        worseRouteBannerText = null,
                        quickActionLabel = if (autoRejNow && rejectDelaySec <= 0) null else quickLabel,
                        voiceListening = false,
                        structured = updatedStructured
                    )
                }
                val isTimeOnlyFail = (!v.routeFailed && v.timeFailed) || (!v.routeChecked && v.timeChecked)
                return baseCard.copy(
                    decision = Decision.OUTSIDE_AREA,
                    zoneColorHex = CardPalette.WORSE_ROUTE_HEX,
                    title = worseTitle,
                    statusLabel = if (isTimeOnlyFail) "TRÂNSITO PIOR · VOCÊ DECIDE" else "ROTA REAL PIOR · VOCÊ DECIDE",
                    hourlyText = trafficHourlyText,
                    checklist = "✘ ${v.summary()}\n${baseCard.checklist}",
                    stickyWhileOfferVisible = true,
                    isCheckingRoute = false,
                    destinationZoneName = baseCard.destinationZoneName ?: destinationZoneName,
                    destinationZoneColorHex = baseCard.destinationZoneColorHex ?: destinationZoneColorHex,
                    worseRouteBannerText = TrafficCheck.worseRouteBannerText(v),
                    quickActionLabel = quickLabel,
                    voiceListening = isVoiceOn,
                    structured = updatedStructured
                )
            }
            return baseCard.copy(
                checklist = "🚦 ${v.okSummary()}\n${baseCard.checklist}",
                isCheckingRoute = false,
                quickActionLabel = quickLabel,
                voiceListening = isVoiceOn,
                structured = updatedStructured
            )
        }

        // 21/11: parecia passarela, mas o ponto do embarque no mapa nao confere com a 99 (endereco caiu errado?).
        // Nao aceita nem recusa sozinho: mostra o card e voce decide.
        fun showDoubtfulPickupCard(traffic: TrafficCheck.Verdict, baseCard: RideCardModel) {
            log("[TRANSITO] $appTag ${traffic.doubtfulLine()}: não aceitei nem recusei, você decide")
            val doubtfulStructured = baseCard.structured?.let {
                RideCardBuilder.withTrafficVerdict(it, traffic, ruleConfig)
            }
            val card = baseCard.copy(
                statusLabel = if (traffic.pickupPinDoubtful) "EMBARQUE DUVIDOSO · VOCÊ DECIDE" else "DESTINO DUVIDOSO · VOCÊ DECIDE",
                checklist = "${traffic.doubtfulLine()}\n${baseCard.checklist}",
                stickyWhileOfferVisible = true,
                quickActionLabel = if (signature != null && parsed.appSource == "99") QUICK_ACCEPT_LABEL else baseCard.quickActionLabel,
                structured = doubtfulStructured
            )
            activeBannerDecision = card.decision
            lockCurrentOffer(wantsAutoReject = false, routeCheckInFlight = false, finalizedCard = card, finalizedDecision = card.decision)
            recordOfferToGuard(card = card, outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD, trafficVerdict = traffic, cacheInRepeat = false)
            if (config.showRideInfoBannerEnabled) {
                if (signature != null && parsed.appSource == "99") {
                    overlayManager.showRideCard(card) { onQuickAcceptTapped(parsed, signature) }
                } else {
                    overlayManager.showRideCard(card, null)
                }
            }
            if (!rawConfig.actionsPaused) {
                maybeStartVoiceWindow(parsed, config, card, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = !blockedByConflict, quickLabel = quickLabel)
            }
        }

        // Negocia em que so o preco atrapalha: o app pede o valor minimo das suas regras.
        // So envia sozinho com o aceite automatico ligado (entre zonas: o aceite entre zonas) e sem trava 99/Uber;
        // senao mostra quanto pedir (com a cor da zona) e fica na tela enquanto a oferta durar.
        if (negotiatePriceOnly && negotiation != null) {
            lastNegotiateOnlyFingerprint = parsed.fingerprint
            val autoAllowed = when (negotiateAtMinDecision) {
                Decision.INTER_ZONE -> config.canAutoAcceptInterZone(negotiateAtMinZoneId)
                Decision.INSIDE_AREA -> config.autoAcceptInsideArea
                else -> false
            }
            val pencil = parsed.counterOfferPencilTap
            val runningJob = counterJob?.takeIf { it.fingerprint == parsed.fingerprint && now - it.startedAt < 60_000L }
            val sendNow = autoAllowed && !blockedByConflict && pencil != null && runningJob == null
            val sending = sendNow || runningJob?.active == true
            val alreadySent = runningJob?.stage == CounterOfferFlow.Stage.SENT
            val willCheckNegTraffic = sendNow && TrafficCheck.shouldCheck(parsed, ruleConfig, beforeAutoAccept = true)
            val baseAsk = runningJob?.confirmedValue ?: negotiation.typedValue
            val askText = String.format(br, "%.2f", baseAsk)
            val negCardDecision = when (negotiateAtMinDecision) {
                Decision.RETURN_TO_AREA -> Decision.RETURN_TO_AREA
                Decision.INTER_ZONE -> Decision.INTER_ZONE
                else -> Decision.UNCERTAIN
            }
            val negAlertText = if (sending || alreadySent) {
                "Negocie: mín ${String.format(br, "%.2f", negotiation.minPrice)} (+${negotiation.raisePercent}%) · " +
                    if (alreadySent) "pedido $askText enviado" else "pedindo $askText"
            } else {
                val hint = negotiation.button?.let { "botão ${String.format(br, "%.2f", it)}" } ?: "lápis $askText"
                "Negocie: mín ${String.format(br, "%.2f", negotiation.minPrice)} (+${negotiation.raisePercent}%) · $hint"
            }
            val negStructured = RideCardBuilder.withPrependAlert(baseStructured, negAlertText, SlotState.INFO, "💬")
            val negCard = RideCardModel(
                decision = negCardDecision,
                appSource = parsed.appSource,
                title = when {
                    alreadySent -> "Negocie: pedi $askText"
                    sending -> "Negocie: pedindo $askText"
                    else -> NegotiationAdvisor.title(negotiation)
                },
                statusLabel = if (sending || alreadySent) "NEGOCIANDO" else "VOCÊ NEGOCIA",
                priceText = priceFmt.ifEmpty { null },
                hourlyText = hrFmt.ifEmpty { null },
                secondaryMetrics = secondaryList,
                fuelText = fuelEstimate?.costText,
                profitText = profitLabel,
                profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                checklist = (
                    if (sending || alreadySent) {
                        NegotiationAdvisor.sendingLines(negotiation, baseAsk, alreadySent)
                    } else {
                        NegotiationAdvisor.cardLines(negotiation)
                    } + checklist
                    ).joinToString("\n"),
                zoneColorHex = negotiateZoneColorHex,
                autoHideMs = maxOf(bannerHideMs, NEGOTIATE_CARD_MIN_MS),
                stickyWhileOfferVisible = !sending && !alreadySent,
                anchorMode = offerAnchorMode,
                structured = negStructured
            )
            maybeShowBanner(
                if (willCheckNegTraffic) negCard.copy(
                    zoneColorHex = TRAFFIC_CHECKING_HEX,
                    statusLabel = "CONFERINDO TRÂNSITO",
                    checklist = "🚦 Conferindo o trânsito antes de negociar…\n${negCard.checklist}",
                    isCheckingRoute = true
                ) else negCard
            )
            scheduleShotWithCard(if (sending || alreadySent) "NEGOCIANDO" else "VOCÊ NEGOCIA")
            lockCurrentOffer(wantsAutoReject = false, routeCheckInFlight = willCheckNegTraffic, finalizedCard = negCard, finalizedDecision = negCard.decision)
            if (!sendNow) {
                if (runningJob == null && !alreadySent) {
                    val why = when {
                        !autoAllowed -> if (negotiateAtMinDecision == Decision.RETURN_TO_AREA) "zona adicional (você decide)" else "aceite automático desligado"
                        blockedByConflict -> "trava 99/Uber ligada (corrida em andamento)"
                        else -> "não achei o lápis na tela"
                    }
                    log("[NEGOCIA] $appTag não enviei a contraproposta ($why): mostrei quanto pedir")
                }
                return
            }
            // Confere transito/passarela ANTES de enviar contraproposta automatica:
            // se o desvio for grande ou o valor necessario passar de +50%, recusa em vez de pedir barato!
            var effectiveNeg = negotiation
            if (willCheckNegTraffic) {
                val traffic = checkTrafficBeforeAccept(
                    parsed, ruleConfig, driverFix,
                    beforeAutoAccept = true,
                    evalPickupCoords = decided.pickupCoords,
                    evalDropoffCoord = decided.dropoffCoord,
                    evalDropoffCoords = decided.dropoffCoords,
                    pickupApprox = decided.pickupCoordApprox,
                    dropoffApprox = decided.dropoffCoordApprox,
                    inActiveRide = inActiveRide
                )
                if (traffic != null && traffic.anyPinDoubtful) {
                    log("[NEGOCIA] $appTag embarque duvidoso no mapa: não enviei a contraproposta, você decide")
                    val doubtfulNegCard = negCard.copy(
                        statusLabel = if (traffic.pickupPinDoubtful) "EMBARQUE DUVIDOSO · VOCÊ DECIDE" else "DESTINO DUVIDOSO · VOCÊ DECIDE",
                        checklist = "${traffic.doubtfulLine()}\n${negCard.checklist}",
                        structured = negCard.structured?.let { RideCardBuilder.withTrafficVerdict(it, traffic, ruleConfig) }
                    )
                    offerCycleGuard.finishRouteCheckWithoutCache(parsed, doubtfulNegCard)
                    if (overlayManager.isBannerVisible()) {
                        overlayManager.updateRideCardContent(doubtfulNegCard)
                    }
                    return
                }
                if (traffic != null) {
                    val hasRouteBlock = TrafficCheck.isHardRouteBlock(traffic.problems)
                    val adjusted = if (hasRouteBlock) null else NegotiationAdvisor.advise(traffic.offerNow, ruleConfig)
                    if (hasRouteBlock || adjusted == null || !adjusted.withinReach) {
                        showTrafficRejectedCard(traffic, checklist)
                        return
                    }
                    effectiveNeg = adjusted
                    val adjAskText = String.format(br, "%.2f", effectiveNeg.typedValue)
                    val okNegStructured = RideCardBuilder.withPrependAlert(
                        baseStructured,
                        "Negocie: mín ${String.format(br, "%.2f", effectiveNeg.minPrice)} (+${effectiveNeg.raisePercent}%) · pedindo $adjAskText",
                        SlotState.INFO,
                        "💬"
                    ).let { RideCardBuilder.withTrafficVerdict(it, traffic, ruleConfig) }
                    val okNegCard = negCard.copy(
                        title = "Negocie: pedindo $adjAskText",
                        checklist = ("🚦 ${traffic.okSummary()}" + "\n" +
                            (NegotiationAdvisor.sendingLines(effectiveNeg, effectiveNeg.typedValue, false) + checklist).joinToString("\n")),
                        structured = okNegStructured
                    )
                    offerCycleGuard.finishRouteCheckWithoutCache(parsed, okNegCard)
                    if (overlayManager.isBannerVisible()) {
                        overlayManager.updateRideCardContent(okNegCard)
                    }
                } else {
                    val noRespNote = TrafficCheck.manualNoResponseNote(lastTrafficQuotaExceeded, ruleConfig)
                    val noRespNegCard = negCard.copy(
                        decision = Decision.UNCERTAIN,
                        zoneColorHex = CardPalette.NO_TRAFFIC_RESPONSE_HEX,
                        title = NegotiationAdvisor.title(negotiation),
                        statusLabel = if (lastTrafficQuotaExceeded) "LIMITE DE ROTAS · VOCÊ NEGOCIA" else "ROTA SEM RESPOSTA · VOCÊ NEGOCIA",
                        checklist = "$noRespNote\n" + (NegotiationAdvisor.cardLines(negotiation) + checklist).joinToString("\n"),
                        stickyWhileOfferVisible = true,
                        isCheckingRoute = false,
                        structured = negCard.structured?.let {
                            RideCardBuilder.withPrependAlert(it, noRespNote, SlotState.WARN, "⚠")
                        }
                    )
                    activeBannerDecision = Decision.UNCERTAIN
                    lockCurrentOffer(wantsAutoReject = false, routeCheckInFlight = false, finalizedCard = noRespNegCard, finalizedDecision = Decision.UNCERTAIN)
                    recordOfferToGuard(card = noRespNegCard, outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD, cacheInRepeat = false)
                    if (config.showRideInfoBannerEnabled) {
                        if (overlayManager.isBannerVisible()) {
                            overlayManager.updateRideCardContent(noRespNegCard)
                        } else {
                            overlayManager.showRideCard(noRespNegCard, null)
                        }
                    }
                    log("[NEGOCIA] $appTag $noRespNote: não enviei a contraproposta automaticamente — você decide")
                    return
                }
            }
            val finalAskText = String.format(br, "%.2f", effectiveNeg.typedValue)
            lastActionAt = now
            lastActionAtByApp[parsed.appSource] = now
            if (config.humanDelayEnabled) delay(Random.nextLong(280L, 520L))
            if (!isOfferAppStillSafeToTap(config, parsed.appSource)) {
                offerCycleGuard.clearActiveLock()
                log("[NEGOCIA] $appTag contraproposta cancelada: a janela mudou antes do toque no lápis")
                return
            }
            val tapped = dispatchTap(pencil.first, pencil.second)
            counterJob = CounterOfferFlow.Job(
                app = parsed.appSource,
                fingerprint = parsed.fingerprint,
                minPrice = effectiveNeg.minPrice,
                target = effectiveNeg.typedValue,
                startedAt = System.currentTimeMillis()
            )
            ledger.onCounterOffer(parsed.appSource, parsed.fingerprint, effectiveNeg.typedValue, now)
            log(
                "[NEGOCIA] $appTag toquei no lápis (${pencil.first.toInt()}x${pencil.second.toInt()}, sucesso=$tapped) para pedir " +
                    "R$ $finalAskText (mínimo das suas regras R$ ${String.format(br, "%.2f", effectiveNeg.minPrice)})"
            )
            return
        }
        // Linhas da Negocia no card: "valor ja passa" (card verde/zona) ou "precisaria +X%" (card vermelho)
        val negotiationLines = when {
            negotiation == null -> emptyList()
            negotiateTooFar -> NegotiationAdvisor.cardLines(negotiation)
            negotiation.passesAtPassengerPrice && (
                decided.decision == Decision.INSIDE_AREA ||
                    decided.decision == Decision.INTER_ZONE ||
                    decided.decision == Decision.RETURN_TO_AREA
                ) -> NegotiationAdvisor.cardLines(negotiation)
            else -> emptyList()
        }
        val baseWithNegStructured = negotiationLines.firstOrNull()?.let {
            RideCardBuilder.withPrependAlert(baseStructured, it, SlotState.INFO, "💬")
        } ?: baseStructured

        when (decided.decision) {
            Decision.INSIDE_AREA, Decision.INTER_ZONE -> {
                val isInter = decided.decision == Decision.INTER_ZONE
                val isOutAndBack = isInter && decided.reason.contains("Ida e volta", ignoreCase = true)
                val active = conflict.activeRide
                val activeDest = active?.dropoffAddress?.ifBlank { active.pickupAddress }.orEmpty()
                val interZoneAutoOn = config.canAutoAcceptInterZone(decided.dropoffZoneId)
                val rawAutoOn = if (isInter) interZoneAutoOn else config.autoAcceptInsideArea
                val autoOn = rawAutoOn && parsed.ridePrice != null && !isOutAndBack && !decided.hasMissingEnabledFilter
                if (rawAutoOn && !autoOn) {
                    when {
                        parsed.ridePrice == null ->
                            log("[OCR-${parsed.appSource}] Valor da corrida não lido: não aceitei sozinho (sem R$ não dá para conferir R$/km e R$/h)")
                        isOutAndBack ->
                            log("[OCR-${parsed.appSource}] Corrida ida e volta: não aceitei sozinho (você decide)")
                        decided.hasMissingEnabledFilter ->
                            log("[OCR-${parsed.appSource}] Critério(s) não lido(s) (${decided.missingEnabledFilters.joinToString(", ")}): não aceitei sozinho")
                    }
                }
                val titleText = when {
                    chainPlan != null -> if (blockedByConflict) "Encaixe? (${chainApp} em andamento)" else "Encaixe após a $chainApp"
                    blockedByConflict -> "🔒 Em viagem (${active?.appSource ?: "?"})"
                    isOutAndBack -> "Ida e volta (${dropoffZone?.name ?: "entre zonas"})"
                    isInter && dropoffZone != null -> "Entre zonas → ${dropoffZone.name}"
                    isInter -> "Corrida entre zonas"
                    !config.zonesEnabled -> "Dentro dos critérios"
                    else -> "Dentro da área"
                }
                val acceptDelaySec = if (!blockedByConflict && autoOn) config.effectiveAutoAcceptDelaySeconds() else 0
                val statusText = when {
                    blockedByConflict -> if (chainPlan != null) "VOCÊ DECIDE" else "DUPLO ACEITE BLOQUEADO"
                    autoOn -> AutoActionDelay.formatCountdownStatus("ACEITANDO", acceptDelaySec, AutoActionDelay.ActionKind.AUTO_ACCEPT)
                    else -> "VOCÊ DECIDE"
                }
                val finalChecklist = when {
                    chainPlan != null && chainWaitNote != null -> "$chainWaitNote\n$checklist"
                    chainPlan != null -> checklist
                    blockedByConflict -> "🔒 ${active?.appSource} ativo${if (activeDest.isNotBlank()) " (Dest: $activeDest)" else ""}\n" +
                        (chainWaitNote?.let { "$it\n" } ?: "") + checklist
                    else -> checklist
                }.let { base -> (negotiationLines + base).joinToString("\n") }
                val cardIsSticky = blockedByConflict || !autoOn
                var insideStructured = baseWithNegStructured
                if (chainPlan != null && chainWaitNote != null) {
                    insideStructured = RideCardBuilder.withPrependAlert(insideStructured, chainWaitNote, SlotState.WARN, "⚠")
                } else if (blockedByConflict) {
                    chainWaitNote?.let {
                        insideStructured = RideCardBuilder.withPrependAlert(insideStructured, it, SlotState.WARN, "⚠")
                    }
                    insideStructured = RideCardBuilder.withPrependAlert(
                        insideStructured,
                        "${active?.appSource} ativo${if (activeDest.isNotBlank()) " (Dest: $activeDest)" else ""}",
                        SlotState.WARN,
                        "🔒"
                    )
                }
                val insideCard = RideCardModel(
                    decision = decided.decision,
                    appSource = parsed.appSource,
                    title = titleText,
                    statusLabel = statusText,
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = finalChecklist,
                    zoneColorHex = zoneColorHex,
                    autoHideMs = AutoActionDelay.effectiveBannerHideMs(bannerHideMs, acceptDelaySec),
                    stickyWhileOfferVisible = cardIsSticky,
                    anchorMode = offerAnchorMode,
                    destinationZoneName = destinationZoneName,
                    destinationZoneColorHex = destinationZoneColorHex,
                    structured = insideStructured
                )
                // Vai conferir a rota real (3 pontos: Voce -> Embarque -> Destino) antes de aceitar sozinho:
                // o card nasce CINZA ("conferindo") e so depois fica na cor da zona (ok) ou vermelho (desvio/transito)
                val warmManualTraffic = if (!autoOn) {
                    lastTrafficVerdict?.takeIf {
                        parsed.fingerprint.isNotBlank() &&
                            parsed.fingerprint == lastTrafficFingerprint &&
                            now - lastTrafficAt < TRAFFIC_CACHE_TTL_MS
                    }
                } else null
                val initialInsideCard = if (warmManualTraffic != null) applyManualRouteVerdict(insideCard, warmManualTraffic) else insideCard
                val willCheckTraffic = !blockedByConflict && autoOn && TrafficCheck.shouldCheck(parsed, ruleConfig, beforeAutoAccept = true)
                val willCheckAsyncTraffic = !autoOn && TrafficCheck.shouldCheck(parsed, ruleConfig)
                val showCheckingInside = TrafficCheck.shouldShowCheckingCard(
                    willCheckSync = willCheckTraffic,
                    willCheckAsync = willCheckAsyncTraffic,
                    hasWarmVerdict = warmManualTraffic != null
                )
                val shownInitialInside = if (showCheckingInside) insideCard.copy(
                    zoneColorHex = TRAFFIC_CHECKING_HEX,
                    statusLabel = TrafficCheck.checkingCardStatus(ruleConfig),
                    checklist = "${TrafficCheck.checkingCardPrefix(ruleConfig)}\n${insideCard.checklist}",
                    isCheckingRoute = true
                ) else initialInsideCard
                maybeShowBanner(shownInitialInside)
                activeBannerDecision = shownInitialInside.decision
                scheduleShotWithCard(statusText)

                val lastAcceptAt = lastActionAtByApp[parsed.appSource] ?: 0L
                val label = if (isInter) "Auto-aceitar entre zonas" else "Auto-aceitar"
                val willRunSyncAutoAccept = !blockedByConflict && autoOn && now - lastAcceptAt > 1200L
                lockCurrentOffer(
                    wantsAutoReject = false,
                    routeCheckInFlight = (willCheckAsyncTraffic && warmManualTraffic == null) || (willRunSyncAutoAccept && willCheckTraffic),
                    finalizedCard = shownInitialInside,
                    finalizedDecision = shownInitialInside.decision
                )
                if (willCheckAsyncTraffic) {
                    // Modo manual (Entre Zonas ou Dentro da Área sem auto-aceite): nasce CINZA ("CONFERINDO TRAJETO REAL")
                    // enquanto consulta a rota; se piorar e reprovar, pinta de VERMELHO; se der timeout/sem internet (v == null),
                    // restaura o card colorido com nota de sem resposta.
                    activeAsyncTrafficJob?.cancel()
                    activeAsyncTrafficJob = serviceScope.launch {
                        val v = checkTrafficBeforeAccept(
                            parsed, ruleConfig, driverFix,
                            evalPickupCoords = decided.pickupCoords,
                            evalDropoffCoord = decided.dropoffCoord,
                            evalDropoffCoords = decided.dropoffCoords,
                            pickupApprox = decided.pickupCoordApprox,
                            dropoffApprox = decided.dropoffCoordApprox,
                            inActiveRide = inActiveRide
                        )
                        if (!offerCycleGuard.isActiveOffer(parsed) || !overlayManager.isBannerVisible()) return@launch
                        if (v == null) {
                            val noRespNote = TrafficCheck.manualNoResponseNote(lastTrafficQuotaExceeded, ruleConfig)
                            val restoredCard = buildManualTrafficNoResponseCard(
                                baseCard = insideCard,
                                noRespNote = noRespNote,
                                quotaExceeded = lastTrafficQuotaExceeded,
                                quickActionLabel = quickLabel,
                                voiceListening = activeVoiceFingerprint == parsed.fingerprint && voiceListener?.isListening == true
                            )
                            activeBannerDecision = restoredCard.decision
                            recordOfferToGuard(
                                card = restoredCard,
                                outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                                trafficVerdict = null,
                                cacheInRepeat = false
                            )
                            if (activeVoiceFingerprint == parsed.fingerprint) activeVoiceCard = restoredCard
                            overlayManager.updateRideCardContent(restoredCard)
                            if (!rawConfig.actionsPaused && !(activeVoiceFingerprint == parsed.fingerprint && voiceListener?.isListening == true)) {
                                maybeStartVoiceWindow(
                                    parsed, config, restoredCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide,
                                    allowAccept = !blockedByConflict || chainPlan != null,
                                    quickLabel = quickLabel,
                                    forceRefresh = true
                                )
                            }
                            return@launch
                        }
                        val updatedCard = applyManualRouteVerdict(insideCard, v)
                        val autoRejectByTraffic = !v.anyPinDoubtful && !v.passes &&
                            v.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT &&
                            !rawConfig.actionsPaused && config.autoRejectEnabled
                        if (autoRejectByTraffic) {
                            val rejectMsg = "Trânsito: ${v.summary()}"
                            val rejectDelaySec = config.effectiveAutoRejectDelaySeconds()
                            stopRouteAlert()
                            stopVoiceWindow()
                            activeBannerDecision = Decision.OUTSIDE_AREA
                            recordOfferToGuard(
                                card = updatedCard.copy(statusLabel = "RECUSANDO", autoHideMs = bannerHideMs),
                                outcome = OfferCycleGuard.ActionOutcome.AUTO_REJECT,
                                trafficVerdict = v,
                                rejectReason = rejectMsg,
                                cacheInRepeat = true
                            )
                            if (rejectDelaySec > 0) {
                                overlayManager.showRideCard(updatedCard, if (updatedCard.quickActionLabel != null) quickCallback else null)
                            } else {
                                overlayManager.updateRideCardContent(updatedCard)
                            }
                            log("[TRANSITO] $appTag ${v.summary()}: ação configurada = RECUSAR -> auto-recusa${if (rejectDelaySec > 0) " em ${rejectDelaySec}s" else " imediata"}")
                            scheduleOrExecuteAutoReject(
                                rawParsed = rawParsed,
                                parsed = parsed,
                                config = config,
                                appTag = appTag,
                                now = System.currentTimeMillis(),
                                rejectReason = rejectMsg,
                                card = updatedCard,
                                baseStatus = "RECUSANDO"
                            )
                            return@launch
                        }
                        if (v.anyPinDoubtful) {
                            log("[TRANSITO] $appTag ${v.doubtfulLine()}: card manual atualizado p/ duvidoso")
                        } else if (!v.passes) {
                            log("[TRANSITO] $appTag ${v.summary()}: card manual atualizado p/ vermelho — você decide")
                        }
                        activeBannerDecision = updatedCard.decision
                        recordOfferToGuard(
                            card = updatedCard,
                            outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                            trafficVerdict = v,
                            cacheInRepeat = false
                        )
                        if (activeVoiceFingerprint == parsed.fingerprint) activeVoiceCard = updatedCard
                        overlayManager.updateRideCardContent(updatedCard)
                        if (!v.anyPinDoubtful && !v.passes && v.resolvedAction == FilterConfig.TRAFFIC_ACTION_DECIDE) {
                            triggerWorseRouteAlertAndVoice(
                                parsed = parsed,
                                traffic = v,
                                config = config,
                                card = updatedCard,
                                appTag = appTag,
                                priceFmt = priceFmt,
                                dropoffCoord = decided.dropoffCoord,
                                inActiveRide = inActiveRide,
                                allowAccept = !blockedByConflict || chainPlan != null,
                                quickLabel = quickLabel,
                                shouldStartVoice = !rawConfig.actionsPaused
                            )
                        } else if (!rawConfig.actionsPaused && !(activeVoiceFingerprint == parsed.fingerprint && voiceListener?.isListening == true)) {
                            maybeStartVoiceWindow(
                                parsed, config, updatedCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide,
                                allowAccept = !blockedByConflict || chainPlan != null,
                                quickLabel = quickLabel,
                                forceRefresh = true
                            )
                        }
                    }
                } else if (!autoOn || blockedByConflict) {
                    val warmRejectVerdict = warmManualTraffic?.takeIf {
                        !it.anyPinDoubtful && !it.passes &&
                            it.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT &&
                            !rawConfig.actionsPaused && config.autoRejectEnabled
                    }
                    val warmAutoReject = warmRejectVerdict != null
                    recordOfferToGuard(
                        card = initialInsideCard,
                        outcome = if (warmAutoReject) OfferCycleGuard.ActionOutcome.AUTO_REJECT else OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                        trafficVerdict = warmManualTraffic,
                        rejectReason = warmRejectVerdict?.let { "Trânsito: ${it.summary()}" },
                        cacheInRepeat = warmAutoReject
                    )
                }
                if (blockedByConflict) {
                    log("🔒 $label bloqueado $appTag: em corrida no app ${active?.appSource} (Dest: $activeDest)${chainWaitNote?.let { " • $it" } ?: ""}")
                    val warmWorse = warmManualTraffic?.takeIf { !it.anyPinDoubtful && !it.passes }
                    if (warmWorse != null && warmWorse.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT && !rawConfig.actionsPaused && config.autoRejectEnabled) {
                        stopRouteAlert()
                        stopVoiceWindow()
                        val rejectMsg = "Trânsito: ${warmWorse.summary()}"
                        scheduleOrExecuteAutoReject(
                            rawParsed = rawParsed,
                            parsed = parsed,
                            config = config,
                            appTag = appTag,
                            now = now,
                            rejectReason = rejectMsg,
                            card = shownInitialInside,
                            baseStatus = "RECUSANDO"
                        )
                    } else if (warmWorse != null && warmWorse.resolvedAction == FilterConfig.TRAFFIC_ACTION_DECIDE) {
                        triggerWorseRouteAlertAndVoice(
                            parsed = parsed,
                            traffic = warmWorse,
                            config = config,
                            card = shownInitialInside,
                            appTag = appTag,
                            priceFmt = priceFmt,
                            dropoffCoord = decided.dropoffCoord,
                            inActiveRide = inActiveRide,
                            allowAccept = chainPlan != null,
                            quickLabel = quickLabel,
                            shouldStartVoice = !rawConfig.actionsPaused
                        )
                    } else if (!rawConfig.actionsPaused) {
                        maybeStartVoiceWindow(parsed, config, shownInitialInside, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = chainPlan != null, quickLabel = quickLabel)
                    }
                } else if (!autoOn) {
                    val warmWorse = warmManualTraffic?.takeIf { !it.anyPinDoubtful && !it.passes }
                    if (warmWorse != null && warmWorse.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT && !rawConfig.actionsPaused && config.autoRejectEnabled) {
                        stopRouteAlert()
                        stopVoiceWindow()
                        val rejectMsg = "Trânsito: ${warmWorse.summary()}"
                        scheduleOrExecuteAutoReject(
                            rawParsed = rawParsed,
                            parsed = parsed,
                            config = config,
                            appTag = appTag,
                            now = now,
                            rejectReason = rejectMsg,
                            card = shownInitialInside,
                            baseStatus = "RECUSANDO"
                        )
                    } else if (warmWorse != null && warmWorse.resolvedAction == FilterConfig.TRAFFIC_ACTION_DECIDE) {
                        triggerWorseRouteAlertAndVoice(
                            parsed = parsed,
                            traffic = warmWorse,
                            config = config,
                            card = shownInitialInside,
                            appTag = appTag,
                            priceFmt = priceFmt,
                            dropoffCoord = decided.dropoffCoord,
                            inActiveRide = inActiveRide,
                            allowAccept = true,
                            quickLabel = quickLabel,
                            shouldStartVoice = !rawConfig.actionsPaused
                        )
                    } else if (!rawConfig.actionsPaused) {
                        maybeStartVoiceWindow(parsed, config, shownInitialInside, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = true, quickLabel = quickLabel)
                    }
                } else if (autoOn && now - lastAcceptAt > 1200L) {
                    stopRouteAlert()
                    stopVoiceWindow()
                    // Ultimo criterio: rota real dos 3 pontos (Onde estou -> Embarque -> Destino).
                    val trafficOffer = chainPlan?.adjusted ?: parsed
                    val trafficTried = TrafficCheck.shouldCheck(trafficOffer, ruleConfig, beforeAutoAccept = true)
                    val trafficStartedAt = System.currentTimeMillis()
                    val traffic = checkTrafficBeforeAccept(
                        trafficOffer, ruleConfig, driverFix,
                        originOverride = chainPlan?.originPoint,
                        beforeAutoAccept = true,
                        evalPickupCoords = decided.pickupCoords,
                        evalDropoffCoord = decided.dropoffCoord,
                        evalDropoffCoords = decided.dropoffCoords,
                        pickupApprox = decided.pickupCoordApprox,
                        dropoffApprox = decided.dropoffCoordApprox,
                        inActiveRide = inActiveRide
                    )
                    val trafficElapsedMs = System.currentTimeMillis() - trafficStartedAt
                    // Item 6: se a consulta de rota/transito falhou ou venceu o prazo, NUNCA aceita sozinho —
                    // muda para card PRETO OBSIDIANA "ROTA SEM RESPOSTA · VOCÊ DECIDE" com voz e botao rapido.
                    if (trafficTried && traffic == null) {
                        if (trafficElapsedMs >= SLOW_TRAFFIC_RECHECK_MS && !isSameOfferStillOnScreen(rawParsed, config)) {
                            offerCycleGuard.clearActiveLock()
                            if (overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                                resetActiveBannerOffer()
                            }
                            log("[TRANSITO] $appTag aviso sem resposta cancelado: a oferta saiu ou mudou na tela durante os ${trafficElapsedMs} ms")
                            return
                        }
                        val noRespNote = TrafficCheck.manualNoResponseNote(lastTrafficQuotaExceeded, ruleConfig)
                        val fallbackQuickLabel = if (signature != null && parsed.appSource == "99") QUICK_ACCEPT_LABEL else null
                        val noRespCard = buildAutoAcceptTrafficFallbackCard(
                            baseCard = insideCard,
                            noRespNote = noRespNote,
                            quotaExceeded = lastTrafficQuotaExceeded,
                            quickActionLabel = fallbackQuickLabel
                        )
                        activeBannerDecision = Decision.UNCERTAIN
                        lockCurrentOffer(
                            wantsAutoReject = false,
                            routeCheckInFlight = false,
                            finalizedCard = noRespCard,
                            finalizedDecision = Decision.UNCERTAIN
                        )
                        recordOfferToGuard(
                            card = noRespCard,
                            outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                            trafficVerdict = null,
                            cacheInRepeat = false
                        )
                        if (config.showRideInfoBannerEnabled) {
                            if (fallbackQuickLabel != null && signature != null) {
                                overlayManager.showRideCard(noRespCard) { onQuickAcceptTapped(parsed, signature) }
                            } else {
                                overlayManager.showRideCard(noRespCard, null)
                            }
                        }
                        scheduleShotWithCard("SEM ROTA")
                        log("[TRANSITO] $appTag $noRespNote: não aceitei sozinho — você decide")
                        if (!rawConfig.actionsPaused) {
                            maybeStartVoiceWindow(
                                parsed, config, noRespCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide,
                                allowAccept = !blockedByConflict,
                                quickLabel = noRespCard.quickActionLabel,
                                forceRefresh = true
                            )
                        }
                        return
                    }
                    val okInsideCard = if (trafficTried && traffic != null) {
                        val line = "🚦 ${traffic.okSummary()}"
                        val okStructured = insideCard.structured?.let { base ->
                            RideCardBuilder.withTrafficVerdict(base, traffic, ruleConfig)
                        }
                        insideCard.copy(checklist = "$line\n${insideCard.checklist}", structured = okStructured)
                    } else {
                        insideCard
                    }
                    if (traffic != null && traffic.anyPinDoubtful) {
                        showDoubtfulPickupCard(traffic, insideCard)
                        return
                    }
                    if (traffic != null && !traffic.passes) {
                        showTrafficRejectedCard(traffic, finalChecklist, baseStructuredForCard = insideCard.structured ?: baseStructured)
                        return
                    }
                    if (trafficTried && acceptDelaySec > 0 && trafficElapsedMs >= SLOW_TRAFFIC_RECHECK_MS && !isSameOfferStillOnScreen(rawParsed, config)) {
                        offerCycleGuard.clearActiveLock()
                        if (overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                            resetActiveBannerOffer()
                        }
                        log("$label $appTag cancelado: a oferta saiu ou mudou na tela durante os ${trafficElapsedMs}ms de rota")
                        return
                    }
                    if (trafficTried && traffic != null && traffic.passes && overlayManager.isBannerVisible()) {
                        // Volta para a cor da zona com o resultado ok antes do aceite (estendendo o timer se houver contagem)
                        overlayManager.updateRideCardContent(
                            okInsideCard,
                            allowSweep = true,
                            resetAutoHideMs = if (acceptDelaySec > 0) okInsideCard.autoHideMs else null
                        )
                    }
                    recordOfferToGuard(
                        card = okInsideCard.copy(statusLabel = "ACEITANDO", autoHideMs = bannerHideMs),
                        outcome = OfferCycleGuard.ActionOutcome.AUTO_ACCEPT,
                        trafficVerdict = traffic,
                        cacheInRepeat = false
                    )
                    scheduleOrExecuteAutoAccept(
                        rawParsed = rawParsed,
                        parsed = parsed,
                        config = config,
                        appTag = appTag,
                        label = label,
                        now = now,
                        priceFmt = priceFmt,
                        dropoffCoord = decided.dropoffCoord,
                        card = okInsideCard,
                        isInterZone = isInter,
                        interZoneTargetId = decided.dropoffZoneId,
                        trafficTried = trafficTried,
                        trafficStartedAt = trafficStartedAt,
                        chainPlanActiveApp = chainPlan?.activeApp
                    )
                }
            }

            Decision.RETURN_TO_AREA -> {
                val returnChecklist = (negotiationLines + checklist).joinToString("\n")
                val returnTitle = if (dropoffZone != null) "Retorno p/ ${dropoffZone.name}" else "Retorno à área"
                val returnCard = RideCardModel(
                    decision = Decision.RETURN_TO_AREA,
                    appSource = parsed.appSource,
                    title = returnTitle,
                    statusLabel = "VOCÊ DECIDE",
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = returnChecklist,
                    zoneColorHex = zoneColorHex,
                    autoHideMs = bannerHideMs,
                    stickyWhileOfferVisible = true,
                    anchorMode = offerAnchorMode,
                    destinationZoneName = destinationZoneName,
                    destinationZoneColorHex = destinationZoneColorHex,
                    structured = baseWithNegStructured
                )
                val warmReturnTraffic = lastTrafficVerdict?.takeIf {
                    parsed.fingerprint.isNotBlank() &&
                        parsed.fingerprint == lastTrafficFingerprint &&
                        now - lastTrafficAt < TRAFFIC_CACHE_TTL_MS
                }
                val initialReturnCard = if (warmReturnTraffic != null) applyManualRouteVerdict(returnCard, warmReturnTraffic) else returnCard
                val willCheckReturnTraffic = TrafficCheck.shouldCheck(parsed, ruleConfig)
                val showCheckingReturn = TrafficCheck.shouldShowCheckingCard(
                    willCheckSync = false,
                    willCheckAsync = willCheckReturnTraffic,
                    hasWarmVerdict = warmReturnTraffic != null
                )
                val shownInitialReturn = if (showCheckingReturn) returnCard.copy(
                    zoneColorHex = TRAFFIC_CHECKING_HEX,
                    statusLabel = TrafficCheck.checkingCardStatus(ruleConfig),
                    checklist = "${TrafficCheck.checkingCardPrefix(ruleConfig)}\n${returnCard.checklist}",
                    isCheckingRoute = true
                ) else initialReturnCard
                maybeShowBanner(shownInitialReturn)
                activeBannerDecision = shownInitialReturn.decision
                scheduleShotWithCard("RETORNO")
                lockCurrentOffer(
                    wantsAutoReject = false,
                    routeCheckInFlight = willCheckReturnTraffic && warmReturnTraffic == null,
                    finalizedCard = shownInitialReturn,
                    finalizedDecision = shownInitialReturn.decision
                )
                val warmReturnWorse = warmReturnTraffic?.takeIf { !it.anyPinDoubtful && !it.passes }
                val warmReturnAutoReject = warmReturnWorse != null &&
                    warmReturnWorse.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT &&
                    !rawConfig.actionsPaused && config.autoRejectEnabled
                if (warmReturnAutoReject) {
                    stopRouteAlert()
                    stopVoiceWindow()
                    val rejectMsg = "Trânsito: ${warmReturnWorse.summary()}"
                    recordOfferToGuard(
                        card = initialReturnCard.copy(statusLabel = "RECUSANDO", autoHideMs = bannerHideMs),
                        outcome = OfferCycleGuard.ActionOutcome.AUTO_REJECT,
                        trafficVerdict = warmReturnWorse,
                        rejectReason = rejectMsg,
                        cacheInRepeat = true
                    )
                    scheduleOrExecuteAutoReject(
                        rawParsed = rawParsed,
                        parsed = parsed,
                        config = config,
                        appTag = appTag,
                        now = now,
                        rejectReason = rejectMsg,
                        card = shownInitialReturn,
                        baseStatus = "RECUSANDO"
                    )
                } else if (warmReturnWorse != null && warmReturnWorse.resolvedAction == FilterConfig.TRAFFIC_ACTION_DECIDE) {
                    triggerWorseRouteAlertAndVoice(
                        parsed = parsed,
                        traffic = warmReturnWorse,
                        config = config,
                        card = shownInitialReturn,
                        appTag = appTag,
                        priceFmt = priceFmt,
                        dropoffCoord = decided.dropoffCoord,
                        inActiveRide = inActiveRide,
                        allowAccept = !blockedByConflict || chainPlan != null,
                        quickLabel = quickLabel,
                        shouldStartVoice = !rawConfig.actionsPaused
                    )
                } else if (!rawConfig.actionsPaused) {
                    maybeStartVoiceWindow(parsed, config, shownInitialReturn, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = !blockedByConflict || chainPlan != null, quickLabel = quickLabel)
                }
                if (willCheckReturnTraffic && !warmReturnAutoReject) {
                    // Retorno p/ Zona 2+ (voce decide): nasce CINZA enquanto consulta a rota;
                    // se piorar e reprovar: RECUSAR auto-recusa direto; DECIDIR pinta de Rubi-Vinho;
                    // se der timeout/sem internet (v == null), restaura returnCard com aviso para conferir no mapa.
                    activeAsyncTrafficJob?.cancel()
                    activeAsyncTrafficJob = serviceScope.launch {
                        val v = checkTrafficBeforeAccept(
                            parsed, ruleConfig, driverFix,
                            evalPickupCoords = decided.pickupCoords,
                            evalDropoffCoord = decided.dropoffCoord,
                            evalDropoffCoords = decided.dropoffCoords,
                            pickupApprox = decided.pickupCoordApprox,
                            dropoffApprox = decided.dropoffCoordApprox,
                            inActiveRide = inActiveRide
                        )
                        if (!offerCycleGuard.isActiveOffer(parsed) || !overlayManager.isBannerVisible()) return@launch
                        if (v == null) {
                            val noRespNote = TrafficCheck.manualNoResponseNote(lastTrafficQuotaExceeded, ruleConfig)
                            val restoredCard = buildManualTrafficNoResponseCard(
                                baseCard = returnCard,
                                noRespNote = noRespNote,
                                quotaExceeded = lastTrafficQuotaExceeded,
                                quickActionLabel = quickLabel,
                                voiceListening = activeVoiceFingerprint == parsed.fingerprint && voiceListener?.isListening == true
                            )
                            activeBannerDecision = restoredCard.decision
                            recordOfferToGuard(
                                card = restoredCard,
                                outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                                trafficVerdict = null,
                                cacheInRepeat = false
                            )
                            if (activeVoiceFingerprint == parsed.fingerprint) activeVoiceCard = restoredCard
                            overlayManager.updateRideCardContent(restoredCard)
                            if (!rawConfig.actionsPaused && !(activeVoiceFingerprint == parsed.fingerprint && voiceListener?.isListening == true)) {
                                maybeStartVoiceWindow(
                                    parsed, config, restoredCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide,
                                    allowAccept = !blockedByConflict || chainPlan != null,
                                    quickLabel = quickLabel,
                                    forceRefresh = true
                                )
                            }
                            return@launch
                        }
                        val updatedCard = applyManualRouteVerdict(returnCard, v)
                        val autoRejectByTraffic = !v.anyPinDoubtful && !v.passes &&
                            v.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT &&
                            !rawConfig.actionsPaused && config.autoRejectEnabled
                        if (autoRejectByTraffic) {
                            val rejectMsg = "Trânsito: ${v.summary()}"
                            val rejectDelaySec = config.effectiveAutoRejectDelaySeconds()
                            stopRouteAlert()
                            stopVoiceWindow()
                            activeBannerDecision = Decision.OUTSIDE_AREA
                            recordOfferToGuard(
                                card = updatedCard.copy(statusLabel = "RECUSANDO", autoHideMs = bannerHideMs),
                                outcome = OfferCycleGuard.ActionOutcome.AUTO_REJECT,
                                trafficVerdict = v,
                                rejectReason = rejectMsg,
                                cacheInRepeat = true
                            )
                            if (rejectDelaySec > 0) {
                                overlayManager.showRideCard(updatedCard, if (updatedCard.quickActionLabel != null) quickCallback else null)
                            } else {
                                overlayManager.updateRideCardContent(updatedCard)
                            }
                            log("[TRANSITO] $appTag ${v.summary()}: ação configurada = RECUSAR -> auto-recusa${if (rejectDelaySec > 0) " em ${rejectDelaySec}s" else " imediata"}")
                            scheduleOrExecuteAutoReject(
                                rawParsed = rawParsed,
                                parsed = parsed,
                                config = config,
                                appTag = appTag,
                                now = System.currentTimeMillis(),
                                rejectReason = rejectMsg,
                                card = updatedCard,
                                baseStatus = "RECUSANDO"
                            )
                            return@launch
                        }
                        if (v.anyPinDoubtful) {
                            log("[TRANSITO] $appTag ${v.doubtfulLine()}: card manual atualizado p/ duvidoso")
                        } else if (!v.passes) {
                            log("[TRANSITO] $appTag ${v.summary()}: card manual atualizado p/ vermelho — você decide")
                        }
                        activeBannerDecision = updatedCard.decision
                        recordOfferToGuard(
                            card = updatedCard,
                            outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                            trafficVerdict = v,
                            cacheInRepeat = false
                        )
                        if (activeVoiceFingerprint == parsed.fingerprint) activeVoiceCard = updatedCard
                        overlayManager.updateRideCardContent(updatedCard)
                        if (!v.anyPinDoubtful && !v.passes && v.resolvedAction == FilterConfig.TRAFFIC_ACTION_DECIDE) {
                            triggerWorseRouteAlertAndVoice(
                                parsed = parsed,
                                traffic = v,
                                config = config,
                                card = updatedCard,
                                appTag = appTag,
                                priceFmt = priceFmt,
                                dropoffCoord = decided.dropoffCoord,
                                inActiveRide = inActiveRide,
                                allowAccept = !blockedByConflict || chainPlan != null,
                                quickLabel = quickLabel,
                                shouldStartVoice = !rawConfig.actionsPaused
                            )
                        } else if (!rawConfig.actionsPaused && !(activeVoiceFingerprint == parsed.fingerprint && voiceListener?.isListening == true)) {
                            maybeStartVoiceWindow(
                                parsed, config, updatedCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide,
                                allowAccept = !blockedByConflict || chainPlan != null,
                                quickLabel = quickLabel,
                                forceRefresh = true
                            )
                        }
                    }
                } else if (!warmReturnAutoReject) {
                    recordOfferToGuard(
                        card = initialReturnCard,
                        outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                        trafficVerdict = warmReturnTraffic,
                        cacheInRepeat = false
                    )
                }
            }

            Decision.OUTSIDE_AREA -> {
                val outsideRejectDelaySec = if (config.autoRejectEnabled) config.effectiveAutoRejectDelaySeconds() else 0
                val baseOutsideStatus = if (config.autoRejectEnabled) "RECUSANDO" else "RECUSA OFF"
                val status = if (config.autoRejectEnabled) {
                    AutoActionDelay.formatCountdownStatus(baseOutsideStatus, outsideRejectDelaySec, AutoActionDelay.ActionKind.AUTO_REJECT)
                } else {
                    baseOutsideStatus
                }
                val outsideCard = RideCardModel(
                    decision = Decision.OUTSIDE_AREA,
                    appSource = parsed.appSource,
                    title = if (chainPlan != null) "Encaixe ruim (após a $chainApp)" else "Fora dos critérios",
                    statusLabel = status,
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = (negotiationLines + checklist).joinToString("\n"),
                    autoHideMs = AutoActionDelay.effectiveBannerHideMs(bannerHideMs, outsideRejectDelaySec),
                    stickyWhileOfferVisible = !config.autoRejectEnabled,
                    anchorMode = offerAnchorMode,
                    structured = baseWithNegStructured
                )
                maybeShowBanner(outsideCard)
                scheduleShotWithCard(baseOutsideStatus)
                lockCurrentOffer(
                    wantsAutoReject = config.autoRejectEnabled,
                    rejectReason = decided.reason,
                    finalizedCard = outsideCard,
                    finalizedDecision = Decision.OUTSIDE_AREA
                )
                recordOfferToGuard(
                    card = outsideCard.copy(statusLabel = baseOutsideStatus, autoHideMs = bannerHideMs),
                    outcome = if (config.autoRejectEnabled) OfferCycleGuard.ActionOutcome.AUTO_REJECT else OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                    rejectReason = decided.reason
                )
                if (config.autoRejectEnabled) {
                    stopVoiceWindow()
                    scheduleOrExecuteAutoReject(
                        rawParsed = rawParsed,
                        parsed = parsed,
                        config = config,
                        appTag = appTag,
                        now = now,
                        rejectReason = decided.reason,
                        card = outsideCard.copy(quickActionLabel = quickLabel),
                        baseStatus = baseOutsideStatus
                    )
                } else if (!rawConfig.actionsPaused) {
                    maybeStartVoiceWindow(parsed, config, outsideCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = !blockedByConflict, quickLabel = quickLabel)
                }
            }

            Decision.UNCERTAIN -> {
                // Local incerto: NUNCA aceita sozinho. Recusa automatica direta se "Na duvida, recusar" estiver ligado.
                val rejectNow = config.rejectUncertainLocation && config.autoRejectEnabled
                val uncertainRejectDelaySec = if (rejectNow) config.effectiveAutoRejectDelaySeconds() else 0
                val baseUncertainStatus = if (rejectNow) "RECUSANDO (DÚVIDA)" else "VOCÊ DECIDE"
                val status = if (rejectNow) {
                    AutoActionDelay.formatCountdownStatus(baseUncertainStatus, uncertainRejectDelaySec, AutoActionDelay.ActionKind.AUTO_REJECT)
                } else {
                    baseUncertainStatus
                }
                val uncertainCard = RideCardModel(
                    decision = Decision.UNCERTAIN,
                    appSource = parsed.appSource,
                    title = "Local incerto — confira",
                    statusLabel = status,
                    priceText = priceFmt.ifEmpty { null },
                    hourlyText = hrFmt.ifEmpty { null },
                    secondaryMetrics = secondaryList,
                    fuelText = fuelEstimate?.costText,
                    profitText = profitLabel,
                    profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                    checklist = checklist,
                    autoHideMs = AutoActionDelay.effectiveBannerHideMs(bannerHideMs, uncertainRejectDelaySec),
                    stickyWhileOfferVisible = !rejectNow,
                    anchorMode = offerAnchorMode,
                    destinationZoneName = destinationZoneName,
                    destinationZoneColorHex = destinationZoneColorHex,
                    structured = baseStructured
                )
                if (rejectNow) {
                    stopVoiceWindow()
                    maybeShowBanner(uncertainCard)
                    scheduleShotWithCard(baseUncertainStatus)
                    lockCurrentOffer(
                        wantsAutoReject = true,
                        rejectReason = decided.reason,
                        finalizedCard = uncertainCard,
                        finalizedDecision = Decision.UNCERTAIN
                    )
                    recordOfferToGuard(
                        card = uncertainCard.copy(statusLabel = baseUncertainStatus, autoHideMs = bannerHideMs),
                        outcome = OfferCycleGuard.ActionOutcome.AUTO_REJECT,
                        rejectReason = decided.reason
                    )
                    scheduleOrExecuteAutoReject(
                        rawParsed = rawParsed,
                        parsed = parsed,
                        config = config,
                        appTag = appTag,
                        now = now,
                        rejectReason = decided.reason,
                        card = uncertainCard.copy(quickActionLabel = quickLabel),
                        baseStatus = baseUncertainStatus
                    )
                } else {
                    // Regra do dono (05/12/2026): toda oferta incerta que tem rua/local confere a rota real (3 pontos)
                    // ANTES de virar "VOCE DECIDE" — passarela, desvio fora da area ou transito ruim reprova direto!
                    val trafficOffer = chainPlan?.adjusted ?: parsed
                    val mustCheckRoute = TrafficCheck.shouldCheck(trafficOffer, ruleConfig, beforeAutoAccept = true) &&
                        TrafficCheck.hasRoutableAddresses(parsed, decided)
                    if (mustCheckRoute) {
                        val hasWarmCache = parsed.fingerprint.isNotBlank() &&
                            parsed.fingerprint == lastTrafficFingerprint &&
                            lastTrafficVerdict != null &&
                            System.currentTimeMillis() - lastTrafficAt < TRAFFIC_CACHE_TTL_MS
                        lockCurrentOffer(
                            wantsAutoReject = false,
                            routeCheckInFlight = !hasWarmCache,
                            finalizedCard = uncertainCard,
                            finalizedDecision = Decision.UNCERTAIN
                        )
                        if (!hasWarmCache) {
                            val routeOn = ruleConfig.effectiveTrafficRouteAction() != FilterConfig.TRAFFIC_ACTION_ACCEPT
                            val timeOn = ruleConfig.effectiveTrafficTimeAction() != FilterConfig.TRAFFIC_ACTION_ACCEPT
                            maybeShowBanner(
                                uncertainCard.copy(
                                    zoneColorHex = TRAFFIC_CHECKING_HEX,
                                    statusLabel = TrafficCheck.checkingCardStatus(ruleConfig),
                                    checklist = when {
                                        routeOn && timeOn -> "🚦 Conferindo trajeto real e trânsito antes de decidir…\n${uncertainCard.checklist}"
                                        routeOn -> "🚦 Conferindo trajeto real antes de decidir…\n${uncertainCard.checklist}"
                                        else -> "🚦 Conferindo tempo com trânsito antes de decidir…\n${uncertainCard.checklist}"
                                    },
                                    isCheckingRoute = true
                                )
                            )
                        }
                        val routeStartedAt = System.currentTimeMillis()
                        val traffic = checkTrafficBeforeAccept(
                            trafficOffer, ruleConfig, driverFix,
                            originOverride = chainPlan?.originPoint,
                            beforeAutoAccept = true,
                            evalPickupCoords = decided.pickupCoords,
                            evalDropoffCoord = decided.dropoffCoord,
                            evalDropoffCoords = decided.dropoffCoords,
                            pickupApprox = decided.pickupCoordApprox,
                            dropoffApprox = decided.dropoffCoordApprox,
                            inActiveRide = inActiveRide
                        )
                        when (TrafficCheck.resolveUncertainWithRoute(traffic)) {
                            TrafficCheck.UncertainRouteAction.REJECT_OUTSIDE_AREA -> {
                                val waitedMs = System.currentTimeMillis() - routeStartedAt
                                if (waitedMs >= SLOW_TRAFFIC_RECHECK_MS &&
                                    !isSameOfferStillOnScreen(rawParsed, config)
                                ) {
                                    offerCycleGuard.clearActiveLock()
                                    log("[TRANSITO] $appTag aviso pela rota cancelado: a oferta saiu ou mudou na tela durante os ${waitedMs} ms")
                                    return
                                }
                                showTrafficRejectedCard(traffic!!, checklist, zoneWasUncertain = true)
                                return
                            }
                            TrafficCheck.UncertainRouteAction.KEEP_UNCERTAIN_DOUBTFUL -> {
                                val doubtfulCard = uncertainCard.copy(
                                    statusLabel = "ROTA DUVIDOSA · VOCÊ DECIDE",
                                    checklist = "${traffic!!.doubtfulLine()}\n${uncertainCard.checklist}",
                                    structured = uncertainCard.structured?.let {
                                        RideCardBuilder.withTrafficVerdict(it, traffic, ruleConfig, zoneWasUncertain = true)
                                    }
                                )
                                activeBannerDecision = doubtfulCard.decision
                                if (overlayManager.isBannerVisible() && !hasWarmCache) {
                                    overlayManager.updateRideCardContent(doubtfulCard.copy(quickActionLabel = quickLabel))
                                } else {
                                    maybeShowBanner(doubtfulCard)
                                }
                                recordOfferToGuard(
                                    card = doubtfulCard,
                                    outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                                    trafficVerdict = traffic,
                                    cacheInRepeat = false
                                )
                                scheduleShotWithCard("ROTA DUVIDOSA")
                                log("⚠ $appTag Local incerto + rota duvidosa: ${traffic.doubtfulLine()} (${decided.reason})")
                                if (!rawConfig.actionsPaused) {
                                    maybeStartVoiceWindow(parsed, config, doubtfulCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = !blockedByConflict, quickLabel = quickLabel)
                                }
                            }
                            TrafficCheck.UncertainRouteAction.KEEP_UNCERTAIN_ROUTE_OK -> {
                                val approxTagRaw = if (decided.pickupCoordApprox || decided.dropoffCoordApprox) "aprox. pela rua" else null
                                val approxTag = approxTagRaw?.let { " ($it)" } ?: ""
                                val routeLine = traffic?.let { "🚦 ${it.okSummary()}$approxTag" }
                                    ?: if (lastTrafficQuotaExceeded) "⚠ Limite diário de rotas atingido: confira no mapa" else "🚦 Rota sem resposta: confira no mapa"
                                val enrichedStructured = uncertainCard.structured?.let { base ->
                                    if (traffic != null) {
                                        RideCardBuilder.withTrafficVerdict(
                                            base,
                                            traffic,
                                            ruleConfig,
                                            zoneWasUncertain = true,
                                            approxTag = approxTagRaw
                                        )
                                    } else {
                                        RideCardBuilder.withPrependAlert(
                                            base,
                                            routeLine,
                                            if (lastTrafficQuotaExceeded) SlotState.WARN else SlotState.INFO,
                                            if (lastTrafficQuotaExceeded) "⚠" else "🚦"
                                        )
                                    }
                                }
                                val enrichedCard = if (traffic == null) {
                                    buildManualTrafficNoResponseCard(
                                        baseCard = uncertainCard,
                                        noRespNote = routeLine,
                                        quotaExceeded = lastTrafficQuotaExceeded,
                                        quickActionLabel = uncertainCard.quickActionLabel,
                                        voiceListening = false
                                    )
                                } else {
                                    uncertainCard.copy(
                                        checklist = "$routeLine\n${uncertainCard.checklist}",
                                        isCheckingRoute = false,
                                        structured = enrichedStructured
                                    )
                                }
                                activeBannerDecision = enrichedCard.decision
                                if (overlayManager.isBannerVisible() && !hasWarmCache) {
                                    overlayManager.updateRideCardContent(enrichedCard.copy(quickActionLabel = quickLabel))
                                } else {
                                    maybeShowBanner(enrichedCard)
                                }
                                recordOfferToGuard(
                                    card = enrichedCard,
                                    outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                                    trafficVerdict = traffic,
                                    cacheInRepeat = false
                                )
                                scheduleShotWithCard(status)
                                log("⚠ $appTag Local incerto: auto-aceite NAO disparado (${decided.reason}) • $routeLine")
                                if (!rawConfig.actionsPaused) {
                                    maybeStartVoiceWindow(parsed, config, enrichedCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = !blockedByConflict, quickLabel = quickLabel)
                                }
                            }
                        }
                    } else {
                        maybeShowBanner(uncertainCard)
                        scheduleShotWithCard(status)
                        lockCurrentOffer(
                            wantsAutoReject = false,
                            finalizedCard = uncertainCard,
                            finalizedDecision = Decision.UNCERTAIN
                        )
                        recordOfferToGuard(
                            card = uncertainCard,
                            outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                            cacheInRepeat = false
                        )
                        log("⚠ $appTag Local incerto: auto-aceite NAO disparado (${decided.reason})")
                        if (!rawConfig.actionsPaused) {
                            maybeStartVoiceWindow(parsed, config, uncertainCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = !blockedByConflict, quickLabel = quickLabel)
                        }
                    }
                }
            }

            Decision.UNKNOWN_KEEP -> {
                if (decided.reason == AreaEvaluator.EMPTY_AREA_REASON) {
                    val baseChecks = decided.checklistText.ifBlank { "" }
                    val msg = buildString {
                        append("⚠ Desenhe uma área no mapa ou mude para Cidade Livre")
                        if (baseChecks.isNotBlank()) append("\n").append(baseChecks)
                    }
                    val emptyAreaStructured = RideCardBuilder.withPrependAlert(
                        baseStructured,
                        "Desenhe uma área no mapa ou mude para Cidade Livre",
                        SlotState.WARN,
                        "⚠"
                    )
                    val emptyAreaCard = RideCardModel(
                            decision = Decision.UNCERTAIN,
                            appSource = parsed.appSource,
                            title = "Desenhe sua área no mapa",
                            statusLabel = "SEM ÁREA DESENHADA · VOCÊ DECIDE",
                            priceText = priceFmt.ifEmpty { null },
                            hourlyText = hrFmt.ifEmpty { null },
                            secondaryMetrics = secondaryList,
                            fuelText = fuelEstimate?.costText,
                            profitText = profitLabel,
                            profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                            checklist = msg,
                            autoHideMs = bannerHideMs,
                            stickyWhileOfferVisible = true,
                            anchorMode = offerAnchorMode,
                            structured = emptyAreaStructured
                        )
                    maybeShowBanner(emptyAreaCard)
                    lockCurrentOffer(wantsAutoReject = false, finalizedCard = emptyAreaCard, finalizedDecision = emptyAreaCard.decision)
                    if (!rawConfig.actionsPaused) {
                        maybeStartVoiceWindow(parsed, config, emptyAreaCard, appTag, priceFmt, decided.dropoffCoord, inActiveRide, allowAccept = !blockedByConflict, quickLabel = quickLabel)
                    }
                }
                // Para outros UNKNOWN_KEEP (OCR incompleto), nao exibe o banner cinza para nao poluir a tela
            }
        }
    }

    private enum class OfferScreenCheck {
        SAME_OFFER,
        GONE_OR_CHANGED,
        CAPTURE_THROTTLED
    }

    private fun hasActiveAutoActionCountdown(): Boolean =
        activeAutoActionJob?.isActive == true && activeAutoActionToken != 0L

    private fun isAutoActionCountdownActiveFor(parsed: ParsedRideOffer): Boolean {
        if (!hasActiveAutoActionCountdown()) return false
        if (activeAutoActionApp.isNotEmpty() && !activeAutoActionApp.equals(parsed.appSource, ignoreCase = true)) {
            return false
        }
        if (activeAutoActionFingerprint.isNotBlank() && parsed.fingerprint.isNotBlank() &&
            activeAutoActionFingerprint == parsed.fingerprint
        ) {
            return true
        }
        val sig = OfferSignature.of(parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress)
        return activeAutoActionSignature != null && sig != null && activeAutoActionSignature!!.matches(sig)
    }

    private fun noteCountdownOfferConfirmed(parsed: ParsedRideOffer, nowMs: Long) {
        if (!isAutoActionCountdownActiveFor(parsed)) return
        activeAutoActionConfirmedAtMs = nowMs
        activeAutoActionLatestParsed = parsed
    }

    private fun cancelPendingAutoAction(reason: String, logIfCancelled: Boolean = true): Boolean {
        val job = activeAutoActionJob
        val wasActive = job?.isActive == true && activeAutoActionToken != 0L
        val kind = activeAutoActionKind
        val app = activeAutoActionApp
        autoActionSeq.incrementAndGet()
        activeAutoActionToken = 0L
        activeAutoActionJob = null
        activeAutoActionKind = null
        activeAutoActionApp = ""
        activeAutoActionFingerprint = ""
        activeAutoActionSignature = null
        activeAutoActionConfirmedAtMs = 0L
        activeAutoActionLatestParsed = null
        job?.cancel()
        if (wasActive && logIfCancelled && kind != null) {
            val tag = if (app.isNotBlank()) "[$app] " else ""
            log("${kind.labelPt} ${tag}cancelado durante contagem ($reason)")
        }
        return wasActive
    }

    private fun mergeFreshTapTargets(base: ParsedRideOffer): ParsedRideOffer {
        val latest = activeAutoActionLatestParsed?.takeIf { it.appSource.equals(base.appSource, ignoreCase = true) }
            ?: return base
        return base.copy(
            rejectNode = latest.rejectNode ?: base.rejectNode,
            rejectTapPoint = latest.rejectTapPoint ?: base.rejectTapPoint,
            rejectTapTargets = latest.rejectTapTargets.ifEmpty { base.rejectTapTargets },
            acceptNode = latest.acceptNode ?: base.acceptNode,
            acceptTapPoint = latest.acceptTapPoint ?: base.acceptTapPoint
        )
    }

    private suspend fun checkSameOfferSnapshot(parsed: ParsedRideOffer, config: FilterConfig): OfferScreenCheck {
        lastScreenshotErrorCode = 0
        val ownBannerRange = QuietUberProbeGuard.mergeExclusionVerticalRange(
            stableRange = overlayManager.visibleBannerVerticalRange(),
            betaExclusionRects = betaCoordinator?.currentOverlayExclusionRects().orEmpty()
        )
        val bitmap = captureScreenBitmapWithBetaCooldownRetry()
        if (bitmap == null) {
            return if (lastScreenshotErrorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                OfferScreenCheck.CAPTURE_THROTTLED
            } else {
                OfferScreenCheck.GONE_OR_CHANGED
            }
        }
        return try {
            val visionText = recognizeText(bitmap) ?: return OfferScreenCheck.GONE_OR_CHANGED
            val state = resolveVisibleDriverState(config, applyAntiOscillationHold = true)
            val effectiveOwnBannerRange = sanitizeOwnBannerRange(ownBannerRange, bitmap.height)
            val fresh = withContext(Dispatchers.Default) {
                readersFor(config.vehicleProfile).parseActiveScreen(
                    visionText = visionText,
                    bitmap = bitmap,
                    screenWidth = bitmap.width,
                    screenHeight = bitmap.height,
                    config = config,
                    preferredAppSource = state.preferredAppSource,
                    uberWindowBounds = state.uberWindowBounds,
                    ownBannerRange = effectiveOwnBannerRange
                )
            } ?: return OfferScreenCheck.GONE_OR_CHANGED
            if (!fresh.isRideOffer || !fresh.appSource.equals(parsed.appSource, ignoreCase = true)) {
                return OfferScreenCheck.GONE_OR_CHANGED
            }
            val matches = if (fresh.fingerprint.isNotBlank() && fresh.fingerprint == parsed.fingerprint) {
                true
            } else {
                val sigA = OfferSignature.of(parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress)
                val sigB = OfferSignature.of(fresh.appSource, fresh.pickupAddress, fresh.dropoffAddress)
                sigA != null && sigB != null && sigA.matches(sigB)
            }
            if (matches) {
                val enriched = if (fresh.appSource.equals("UBER", ignoreCase = true)) {
                    withContext(Dispatchers.Default) {
                        attachUberAccessibilityNodes(fresh, bitmap.width, bitmap.height, config.debugMode)
                    }
                } else {
                    fresh
                }
                activeAutoActionLatestParsed = enriched
                activeAutoActionConfirmedAtMs = System.currentTimeMillis()
                OfferScreenCheck.SAME_OFFER
            } else {
                OfferScreenCheck.GONE_OR_CHANGED
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.failure("oferta:conferir", "Conferir se a oferta ainda está na tela", e)
            OfferScreenCheck.GONE_OR_CHANGED
        }
    }

    /**
     * Apos espera lenta do transito (>= 1,6 s) ou contagem regressiva, confirma rapidamente se a MESMA oferta
     * ainda esta na tela antes de tocar (evita aceitar/recusar outra corrida que entrou no lugar).
     */
    private suspend fun isSameOfferStillOnScreen(parsed: ParsedRideOffer, config: FilterConfig): Boolean =
        checkSameOfferSnapshot(parsed, config) == OfferScreenCheck.SAME_OFFER

    private suspend fun verifySameOfferStillOnScreenForCountdown(
        rawParsed: ParsedRideOffer,
        config: FilterConfig,
        token: Long
    ): AutoActionDelay.AbortReason? {
        if (activeAutoActionToken != token) return AutoActionDelay.AbortReason.MANUAL_OVERRIDE
        return when (checkSameOfferSnapshot(rawParsed, config)) {
            OfferScreenCheck.SAME_OFFER -> null
            OfferScreenCheck.GONE_OR_CHANGED -> AutoActionDelay.AbortReason.OFFER_GONE
            OfferScreenCheck.CAPTURE_THROTTLED -> {
                val sinceConfirm = System.currentTimeMillis() - activeAutoActionConfirmedAtMs
                if (consecutiveNullOcrTicks == 0 && sinceConfirm in 0L..1200L && offerCycleGuard.isActiveOffer(rawParsed)) {
                    null
                } else {
                    delay(350L)
                    if (activeAutoActionToken != token) return AutoActionDelay.AbortReason.MANUAL_OVERRIDE
                    when (checkSameOfferSnapshot(rawParsed, config)) {
                        OfferScreenCheck.SAME_OFFER -> null
                        OfferScreenCheck.CAPTURE_THROTTLED -> {
                            val sinceConfirm2 = System.currentTimeMillis() - activeAutoActionConfirmedAtMs
                            if (consecutiveNullOcrTicks == 0 && sinceConfirm2 in 0L..1500L && offerCycleGuard.isActiveOffer(rawParsed)) {
                                null
                            } else {
                                AutoActionDelay.AbortReason.OFFER_GONE
                            }
                        }
                        OfferScreenCheck.GONE_OR_CHANGED -> AutoActionDelay.AbortReason.OFFER_GONE
                    }
                }
            }
        }
    }

    /**
     * Executa ou agenda a auto-recusa respeitando `config.autoRejectDelaySeconds`:
     * - 0 s (padrao): executa imediatamente o caminho rapido atual (`executeSurgicalReject`).
     * - 1..7 s: inicia contagem regressiva segura em background (sem travar o scanner), atualizando a pilula
     *   a cada segundo e abortando sem tocar nem gravar no ledger se a oferta sair, pausar ou o motorista intervir.
     */
    private suspend fun scheduleOrExecuteAutoReject(
        rawParsed: ParsedRideOffer,
        parsed: ParsedRideOffer,
        config: FilterConfig,
        appTag: String,
        now: Long,
        rejectReason: String,
        card: RideCardModel,
        baseStatus: String = "RECUSANDO",
        ignoreAutoRejectFlag: Boolean = false,
        initialCountdownShown: Boolean = true
    ) {
        val delaySec = AutoActionDelay.delaySecondsFor(config, AutoActionDelay.ActionKind.AUTO_REJECT)
        if (delaySec <= 0) {
            executeSurgicalReject(
                parsed = parsed,
                config = config,
                appTag = appTag,
                now = now,
                skipPreTapDelay = false,
                onWillTap = {
                    ledger.onAutoRejected(parsed, rejectReason, now)
                    recordTelemetryRejectedOnce(parsed, config, now)
                }
            )
            return
        }
        cancelPendingAutoAction("nova contagem de recusa", logIfCancelled = false)
        val token = autoActionSeq.incrementAndGet()
        val offerSig = OfferSignature.of(rawParsed.appSource, rawParsed.pickupAddress, rawParsed.dropoffAddress)
        val initialBannerShownAt = activeBannerShownAt
        activeAutoActionToken = token
        activeAutoActionKind = AutoActionDelay.ActionKind.AUTO_REJECT
        activeAutoActionApp = rawParsed.appSource
        activeAutoActionFingerprint = rawParsed.fingerprint
        activeAutoActionSignature = offerSig
        activeAutoActionConfirmedAtMs = System.currentTimeMillis()
        activeAutoActionLatestParsed = parsed

        activeAutoActionJob = serviceScope.launch {
            try {
                val res = AutoActionDelay.awaitCountdown(
                    delaySeconds = delaySec,
                    checkAbort = {
                        if (activeAutoActionToken != token) return@awaitCountdown AutoActionDelay.AbortReason.MANUAL_OVERRIDE
                        val latestRaw = configRepository.load()
                        AutoActionDelay.checkConfigAbort(
                            rawConfig = latestRaw,
                            kind = AutoActionDelay.ActionKind.AUTO_REJECT,
                            ignoreAutoRejectFlag = ignoreAutoRejectFlag
                        )?.let { return@awaitCountdown it }
                        val tickNow = System.currentTimeMillis()
                        if (offerSig != null && acceptOverrides.any { it.until >= tickNow && it.sig.matches(offerSig) }) {
                            return@awaitCountdown AutoActionDelay.AbortReason.MANUAL_OVERRIDE
                        }
                        if (!offerCycleGuard.isActiveOffer(rawParsed)) {
                            return@awaitCountdown AutoActionDelay.AbortReason.OFFER_GONE
                        }
                        if (activeBannerApp.isNotEmpty() &&
                            activeBannerShownAt != initialBannerShownAt &&
                            !isSameActiveBannerOffer(rawParsed) &&
                            !isSameActiveBannerOffer(parsed)
                        ) {
                            return@awaitCountdown AutoActionDelay.AbortReason.MANUAL_OVERRIDE
                        }
                        val latestActionCfg = latestRaw.forActions()
                        val tapPt = activeAutoActionLatestParsed?.rejectTapPoint ?: parsed.rejectTapPoint
                        if (!isOfferAppStillSafeToTap(latestActionCfg, rawParsed.appSource, tapPt)) {
                            return@awaitCountdown AutoActionDelay.AbortReason.WINDOW_CHANGED
                        }
                        null
                    },
                    finalScreenCheck = {
                        verifySameOfferStillOnScreenForCountdown(rawParsed, configRepository.load().forActions(), token)
                    },
                    onCountdownTick = { remainingSec ->
                        if (activeAutoActionToken != token) return@awaitCountdown
                        if (remainingSec == delaySec && initialCountdownShown) return@awaitCountdown
                        if (overlayManager.isBannerVisible()) {
                            val nextStatus = AutoActionDelay.formatCountdownStatus(baseStatus, remainingSec, AutoActionDelay.ActionKind.AUTO_REJECT)
                            val nextQuick = if (remainingSec > 0) card.quickActionLabel else null
                            overlayManager.updateRideCardContent(
                                card.copy(statusLabel = nextStatus, quickActionLabel = nextQuick),
                                allowSweep = false
                            )
                        }
                    }
                )
                when (res) {
                    is AutoActionDelay.Result.ProceedAfterDelay -> {
                        if (activeAutoActionToken != token) return@launch
                        val latestRaw = configRepository.load()
                        val latestActionCfg = latestRaw.forActions()
                        val tapOffer = mergeFreshTapTargets(parsed)
                        val fireNow = System.currentTimeMillis()
                        // Limpa o token antes do toque para permitir retry normal se o primeiro toque falhar
                        activeAutoActionToken = 0L
                        activeAutoActionJob = null
                        activeAutoActionKind = null
                        activeAutoActionApp = ""
                        activeAutoActionFingerprint = ""
                        activeAutoActionSignature = null
                        activeAutoActionConfirmedAtMs = 0L
                        activeAutoActionLatestParsed = null
                        log("Auto-recusa $appTag contagem concluída (${res.waitedMs}ms) -> disparando recusa")
                        executeSurgicalReject(
                            parsed = tapOffer,
                            config = latestActionCfg,
                            appTag = appTag,
                            now = fireNow,
                            skipPreTapDelay = true,
                            onWillTap = {
                                ledger.onAutoRejected(tapOffer, rejectReason, fireNow)
                                recordTelemetryRejectedOnce(tapOffer, latestActionCfg, fireNow)
                            }
                        )
                    }
                    is AutoActionDelay.Result.Aborted -> {
                        log("Auto-recusa $appTag cancelada durante contagem após ${res.waitedMs}ms (${res.reason.logDescription})")
                        if (activeAutoActionToken == token) {
                            if (offerCycleGuard.isActiveOffer(rawParsed)) {
                                offerCycleGuard.clearActiveLock()
                            }
                            val shouldHideBanner = res.reason == AutoActionDelay.AbortReason.OFFER_GONE ||
                                res.reason == AutoActionDelay.AbortReason.WINDOW_CHANGED ||
                                res.reason == AutoActionDelay.AbortReason.PAUSED ||
                                res.reason == AutoActionDelay.AbortReason.DISABLED
                            if (shouldHideBanner && (isSameActiveBannerOffer(rawParsed) || isSameActiveBannerOffer(parsed))) {
                                if (overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                                    resetActiveBannerOffer()
                                }
                            }
                        }
                    }
                    AutoActionDelay.Result.ProceedFast -> Unit
                }
            } finally {
                if (activeAutoActionToken == token) {
                    activeAutoActionToken = 0L
                    activeAutoActionJob = null
                    activeAutoActionKind = null
                    activeAutoActionApp = ""
                    activeAutoActionFingerprint = ""
                    activeAutoActionSignature = null
                    activeAutoActionConfirmedAtMs = 0L
                    activeAutoActionLatestParsed = null
                }
            }
        }
    }

    /**
     * Executa ou agenda o auto-aceite respeitando `config.autoAcceptDelaySeconds`:
     * - 0 s (padrao): preserva exatamente o caminho rapido atual.
     * - 1..7 s: aguarda em contagem regressiva segura atualizando a pilula ("ACEITANDO · 4s" -> ... -> "ACEITANDO")
     *   e abortando sem tocar nem registrar no ledger se a oferta sair, pausar ou o motorista cancelar manualmente.
     */
    private suspend fun scheduleOrExecuteAutoAccept(
        rawParsed: ParsedRideOffer,
        parsed: ParsedRideOffer,
        config: FilterConfig,
        appTag: String,
        label: String,
        now: Long,
        priceFmt: String,
        dropoffCoord: Pair<Double, Double>?,
        card: RideCardModel,
        isInterZone: Boolean,
        interZoneTargetId: Long?,
        trafficTried: Boolean,
        trafficStartedAt: Long,
        chainPlanActiveApp: String? = null,
        acceptedOfferRecord: ParsedRideOffer = parsed,
        initialCountdownShown: Boolean = true
    ) {
        val delaySec = AutoActionDelay.delaySecondsFor(config, AutoActionDelay.ActionKind.AUTO_ACCEPT)
        if (delaySec <= 0) {
            lastActionAt = now
            lastActionAtByApp[parsed.appSource] = now
            if (config.humanDelayEnabled) {
                delay(Random.nextLong(280L, 520L))
            }
            val totalWaitMs = System.currentTimeMillis() - trafficStartedAt
            if (!isOfferAppStillSafeToTap(config, parsed.appSource)) {
                offerCycleGuard.clearActiveLock()
                log("$label $appTag cancelado: janela mudou durante o atraso (protecao contra toque errado)")
            } else if (trafficTried && totalWaitMs >= SLOW_TRAFFIC_RECHECK_MS && !isSameOfferStillOnScreen(rawParsed, config)) {
                offerCycleGuard.clearActiveLock()
                log("$label $appTag cancelado: a oferta saiu ou mudou na tela durante os ${totalWaitMs}ms de espera")
            } else {
                val accepted = performAcceptForOffer(parsed)
                log("$label $appTag disparado em ${parsed.acceptTapPoint} (sucesso=$accepted)${if (chainPlanActiveApp != null) " • ENCAIXE após $chainPlanActiveApp" else ""}")
                if (accepted) registerAccepted(acceptedOfferRecord, config, priceFmt, now, dropoffCoord)
                else offerCycleGuard.clearActiveLock()
            }
            return
        }

        cancelPendingAutoAction("nova contagem de aceite", logIfCancelled = false)
        val token = autoActionSeq.incrementAndGet()
        val offerSig = OfferSignature.of(rawParsed.appSource, rawParsed.pickupAddress, rawParsed.dropoffAddress)
        val initialBannerShownAt = activeBannerShownAt
        activeAutoActionToken = token
        activeAutoActionKind = AutoActionDelay.ActionKind.AUTO_ACCEPT
        activeAutoActionApp = rawParsed.appSource
        activeAutoActionFingerprint = rawParsed.fingerprint
        activeAutoActionSignature = offerSig
        activeAutoActionConfirmedAtMs = System.currentTimeMillis()
        activeAutoActionLatestParsed = parsed

        activeAutoActionJob = serviceScope.launch {
            try {
                val res = AutoActionDelay.awaitCountdown(
                    delaySeconds = delaySec,
                    checkAbort = {
                        if (activeAutoActionToken != token) return@awaitCountdown AutoActionDelay.AbortReason.MANUAL_OVERRIDE
                        val latestRaw = configRepository.load()
                        AutoActionDelay.checkConfigAbort(
                            rawConfig = latestRaw,
                            kind = AutoActionDelay.ActionKind.AUTO_ACCEPT,
                            isInterZoneAccept = isInterZone,
                            interZoneTargetId = interZoneTargetId
                        )?.let { return@awaitCountdown it }
                        if (!offerCycleGuard.isActiveOffer(rawParsed)) {
                            return@awaitCountdown AutoActionDelay.AbortReason.OFFER_GONE
                        }
                        if (activeBannerApp.isNotEmpty() &&
                            activeBannerShownAt != initialBannerShownAt &&
                            !isSameActiveBannerOffer(rawParsed) &&
                            !isSameActiveBannerOffer(parsed)
                        ) {
                            return@awaitCountdown AutoActionDelay.AbortReason.MANUAL_OVERRIDE
                        }
                        if (!isOfferAppStillSafeToTap(latestRaw.forActions(), rawParsed.appSource)) {
                            return@awaitCountdown AutoActionDelay.AbortReason.WINDOW_CHANGED
                        }
                        null
                    },
                    finalScreenCheck = {
                        verifySameOfferStillOnScreenForCountdown(rawParsed, configRepository.load().forActions(), token)
                    },
                    onCountdownTick = { remainingSec ->
                        if (activeAutoActionToken != token) return@awaitCountdown
                        if (remainingSec == delaySec && initialCountdownShown) return@awaitCountdown
                        if (overlayManager.isBannerVisible()) {
                            val nextStatus = AutoActionDelay.formatCountdownStatus("ACEITANDO", remainingSec, AutoActionDelay.ActionKind.AUTO_ACCEPT)
                            overlayManager.updateRideCardContent(card.copy(statusLabel = nextStatus), allowSweep = false)
                        }
                    }
                )
                when (res) {
                    is AutoActionDelay.Result.ProceedAfterDelay -> {
                        if (activeAutoActionToken != token) return@launch
                        val latestActionCfg = configRepository.load().forActions()
                        val tapOffer = mergeFreshTapTargets(parsed)
                        val fireNow = System.currentTimeMillis()
                        activeAutoActionToken = 0L
                        activeAutoActionJob = null
                        activeAutoActionKind = null
                        activeAutoActionApp = ""
                        activeAutoActionFingerprint = ""
                        activeAutoActionSignature = null
                        activeAutoActionConfirmedAtMs = 0L
                        activeAutoActionLatestParsed = null
                        lastActionAt = fireNow
                        lastActionAtByApp[tapOffer.appSource] = fireNow
                        val accepted = performAcceptForOffer(tapOffer)
                        log("$label $appTag disparado após ${res.waitedMs}ms em ${tapOffer.acceptTapPoint} (sucesso=$accepted)${if (chainPlanActiveApp != null) " • ENCAIXE após $chainPlanActiveApp" else ""}")
                        if (accepted) registerAccepted(acceptedOfferRecord, latestActionCfg, priceFmt, fireNow, dropoffCoord)
                        else offerCycleGuard.clearActiveLock()
                    }
                    is AutoActionDelay.Result.Aborted -> {
                        log("$label $appTag cancelado durante contagem após ${res.waitedMs}ms (${res.reason.logDescription})")
                        if (activeAutoActionToken == token) {
                            if (offerCycleGuard.isActiveOffer(rawParsed)) {
                                offerCycleGuard.clearActiveLock()
                            }
                            val shouldHideBanner = res.reason == AutoActionDelay.AbortReason.OFFER_GONE ||
                                res.reason == AutoActionDelay.AbortReason.WINDOW_CHANGED ||
                                res.reason == AutoActionDelay.AbortReason.PAUSED ||
                                res.reason == AutoActionDelay.AbortReason.DISABLED
                            if (shouldHideBanner && (isSameActiveBannerOffer(rawParsed) || isSameActiveBannerOffer(parsed))) {
                                if (overlayManager.hideOfferBannerIfShowing(minAgeMs = 0L)) {
                                    resetActiveBannerOffer()
                                }
                            }
                        }
                    }
                    AutoActionDelay.Result.ProceedFast -> Unit
                }
            } finally {
                if (activeAutoActionToken == token) {
                    activeAutoActionToken = 0L
                    activeAutoActionJob = null
                    activeAutoActionKind = null
                    activeAutoActionApp = ""
                    activeAutoActionFingerprint = ""
                    activeAutoActionSignature = null
                    activeAutoActionConfirmedAtMs = 0L
                    activeAutoActionLatestParsed = null
                }
            }
        }
    }

    internal fun fmtBr(v: Double): String = String.format(PT_BR, "%.2f", v)

    private var lastLicenseRefreshTryAt = 0L
    private var licenseRefreshStartedAt = 0L
    private var lastLicenseBlockedLogAt = 0L
    private var lastLicenseCardAt = 0L
    private var lastLiberadaWarnKey = ""
    private var lastLiberadaWarnAt = 0L

    /**
     * Licenca assinada pelo servidor: valida, deste celular, dentro do prazo. Renova sozinha em segundo plano
     * (no maximo a cada 5 min). Sem licenca: nao le a tela e avisa (no card) para abrir o app.
     */
    private fun licenseAllowsWork(): Boolean {
        val now = System.currentTimeMillis()
        val ctx = applicationContext
        if (com.ligeirinho.filtrocorridas.account.AccountGate.needsRefresh(ctx) && now - lastLicenseRefreshTryAt > 5 * 60_000L) {
            lastLicenseRefreshTryAt = now
            licenseRefreshStartedAt = now
            serviceScope.launch(Dispatchers.IO) {
                val st = com.ligeirinho.filtrocorridas.account.AccountGate.refresh(ctx)
                log(com.ligeirinho.filtrocorridas.account.AccountGate.formatLicenseRefreshLog(st))
            }
        }
        // A cada hora: manda para a conta os registros, ganhos e zonas que mudaram (fica na AWS)
        if (now - lastAccountSyncAt > 60 * 60_000L) {
            lastAccountSyncAt = now
            com.ligeirinho.filtrocorridas.account.SyncManager.syncInBackground(ctx)
        }
        if (com.ligeirinho.filtrocorridas.account.AccountGate.isLicensed(ctx)) return true
        val accState = com.ligeirinho.filtrocorridas.account.AccountGate.state(ctx)
        val hasOpenRide = (::ledger.isInitialized && ledger.hasOpenRide()) || dualCoordinator.primaryRide != null
        if (QuietUberProbeGuard.shouldDeferMustUpdateForActiveRide(
                mustUpdate = accState?.mustUpdate == true,
                accountStatus = accState?.status,
                hasOpenRide = hasOpenRide
            )
        ) {
            if (now - lastMustUpdateDeferLogAt > 60_000L) {
                lastMustUpdateDeferLogAt = now
                log("[CONTA] Atualização obrigatória detectada com corrida em andamento: adiando bloqueio até o fim da corrida")
            }
            return true
        }
        // Ao abrir o app de manha apos a licenca vencer de madrugada, aguarda ate 8s pela renovacao em andamento
        // antes de exibir "Filtro parado" ou logar erro (continua retornando false ate validar!).
        if (com.ligeirinho.filtrocorridas.account.AccountGate.hasSession(ctx) && now - licenseRefreshStartedAt in 0L..8_000L) {
            return false
        }
        if (now - lastLicenseBlockedLogAt > 10 * 60_000L) {
            lastLicenseBlockedLogAt = now
            log("[CONTA] Sem licença válida (login, plano ou internet): leitor de tela parado")
        }
        if (now - lastLicenseCardAt > 60_000L) {
            lastLicenseCardAt = now
            val headline = if (accState?.mustUpdate == true) "Atualização obrigatória" else "Filtro parado"
            val detail = if (accState?.mustUpdate == true) {
                "Abra o Ligeirinho para instalar a nova versão"
            } else {
                accState?.message ?: "Abra o Ligeirinho: entre na conta ou confira seu plano"
            }
            overlayManager.showRideStatus(
                decision = Decision.UNCERTAIN,
                headline = headline,
                detailLine = detail,
                autoHideMs = 4000L
            )
        }
        return false
    }

    private var lastAccountSyncAt = System.currentTimeMillis() - 50 * 60_000L
    private var lastServerWarmAt = 0L

    /** Cinza do card enquanto o app confere o transito (antes de aceitar sozinho). */
    private val TRAFFIC_CHECKING_HEX = CardPalette.CHECKING_ROUTE_HEX

    private var lastTrafficFingerprint = ""
    private var lastTrafficConfigKey = ""
    private var lastTrafficAt = 0L
    private var lastTrafficVerdict: TrafficCheck.Verdict? = null
    @Volatile
    private var lastTrafficQuotaExceeded: Boolean = false
    /** Cache em memoria de rotas reais por coordenadas (90 s, 32 entradas): evita gastar cota quando o OCR oscila ou a oferta repete. */
    private val routeCoordCache = TrafficCheck.RouteCache(ttlMs = 90_000L, maxEntries = 32)
    /** Ultimo card renderizado durante escuta de voz (evita callback de voz sobrescrever card vermelho de rota pior). */
    @Volatile
    private var activeVoiceCard: RideCardModel? = null
    /** Coordenada do destino da corrida em andamento por app (para medir busca de corrida encadeada no mesmo app). */
    private val activeRideDropoffCoords = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Pair<Double, Double>>>()

    private suspend fun resolveSameAppChainOrigin(app: String, config: FilterConfig): Pair<Double, Double>? {
        val activeDrop = dualCoordinator.primaryRide
            ?.takeIf { it.appSource.equals(app, true) }
            ?.dropoffAddress
            ?.takeIf { it.isNotBlank() }
            ?: ledger.currentDropoffAddress(app)
            ?: return null
        activeRideDropoffCoords[app]?.let { (cachedAddr, cachedCoord) ->
            if (cachedAddr == activeDrop) return cachedCoord
        }
        val coord = suspendRunCatching { evaluator.pointOf(activeDrop, config) }
            .logFailure("motor:ponto", "Achar destino da corrida atual no mapa")
            .getOrNull()
        if (coord != null) activeRideDropoffCoords[app] = activeDrop to coord
        return coord
    }

    /**
     * Tempo com o transito de agora (Google Routes) para a corrida que o app vai aceitar.
     * Devolve null quando nao deu para consultar (sem chave, sem GPS, sem internet, demorou mais de 2,5 s):
     * nesse caso o aceite segue pela estimativa da 99, como sempre.
     */
    private suspend fun checkTrafficBeforeAccept(
        parsed: ParsedRideOffer,
        config: FilterConfig,
        evalFix: DriverFix?,
        originOverride: Pair<Double, Double>? = null,
        beforeAutoAccept: Boolean = false,
        evalPickupCoords: List<Pair<Double, Double>> = emptyList(),
        evalDropoffCoord: Pair<Double, Double>? = null,
        evalDropoffCoords: List<Pair<Double, Double>> = listOfNotNull(evalDropoffCoord),
        pickupApprox: Boolean = false,
        dropoffApprox: Boolean = false,
        inActiveRide: Boolean = false
    ): TrafficCheck.Verdict? {
        if (!TrafficCheck.shouldCheck(parsed, config, beforeAutoAccept = beforeAutoAccept)) return null
        val nowCheck = System.currentTimeMillis()
        val cfgKey = "${config.effectiveTrafficRouteAction()}|${config.effectiveTrafficRouteMarginMeters()}|${config.effectiveTrafficTimeAction()}|${config.effectiveTrafficTimeMarginMinutes()}|${config.trafficVehicle}|${config.trafficMinTotalKm}|${config.effectiveMinHourlyRate(parsed.appSource)}|${config.minPricePerKm}|${config.filterByPricePerKmEnabled}|${config.filterByPickupDistEnabled}|${config.maxPickupDistanceKm}|${config.filterByTotalDistEnabled}|${config.maxTotalDistanceKm}|${config.useNetHourlyRate}|${config.zonesEnabled}|${originOverride != null}|$inActiveRide|$pickupApprox|$dropoffApprox"
        if (parsed.fingerprint.isNotBlank() &&
            parsed.fingerprint == lastTrafficFingerprint &&
            cfgKey == lastTrafficConfigKey &&
            lastTrafficVerdict != null &&
            nowCheck - lastTrafficAt < TRAFFIC_CACHE_TTL_MS
        ) {
            return lastTrafficVerdict
        }
        val startedAt = System.currentTimeMillis()
        lastTrafficQuotaExceeded = false
        var why = "internet lenta"
        // 06/12: ultimo resultado ja medido. Se o prazo vencer nas sondas (pino alternativo, passarela), a 1a rota
        // ja reprovada NAO pode virar "sem resposta" e liberar o aceite: vale o que ja foi medido (como na 3.42).
        var partial: TrafficCheck.Verdict? = null
        trafficChecksInFlight.incrementAndGet()
        val fullVerdict = try {
            withTimeoutOrNull(TRAFFIC_BUDGET_MS) {
            // Em corrida no MESMO app, a 99/Uber mede a busca a partir do DESTINO da corrida atual (nao do GPS no meio da viagem).
            val effectiveOrigin = originOverride ?: if (inActiveRide) resolveSameAppChainOrigin(parsed.appSource, config) else null
            val skipPickupPinCheck = inActiveRide && effectiveOrigin == null
            val me = effectiveOrigin ?: run {
                val fix = evalFix ?: runCatching { DriverLocationProvider.current(applicationContext) }.logFailure("gps", "Ler a posição do celular").getOrNull()
                fix?.let { it.lat to it.lng }
            } ?: run { why = "sem GPS"; return@withTimeoutOrNull null }
            val pickCandidates = evalPickupCoords.ifEmpty {
                parsed.pickupAddress?.let { a -> suspendRunCatching { evaluator.pointCandidatesOf(a, config) }.logFailure("motor:ponto", "Achar endereço da oferta no mapa").getOrNull() }.orEmpty()
            }
            val pick = pickCandidates.firstOrNull()
                ?: run { why = "não achei o embarque no mapa"; return@withTimeoutOrNull null }
            val dropCandidates = evalDropoffCoords.ifEmpty {
                listOfNotNull(evalDropoffCoord).ifEmpty {
                    parsed.dropoffAddress?.let { a -> suspendRunCatching { evaluator.pointCandidatesOf(a, config) }.logFailure("motor:ponto", "Achar endereço da oferta no mapa").getOrNull() }.orEmpty()
                }
            }
            val drop = dropCandidates.firstOrNull()
                ?: run { why = "não achei o destino no mapa"; return@withTimeoutOrNull null }
            val effPickupApprox = pickupApprox || (evalPickupCoords.isEmpty() && parsed.pickupAddress?.let { a ->
                val p = com.ligeirinho.filtrocorridas.engine.AddressParser.parse(a)
                !p.hasNumber && p.poi.isNullOrBlank()
            } == true)
            val effDropoffApprox = dropoffApprox || (evalDropoffCoords.isEmpty() && evalDropoffCoord == null && parsed.dropoffAddress?.let { a ->
                val p = com.ligeirinho.filtrocorridas.engine.AddressParser.parse(a)
                !p.hasNumber && p.poi.isNullOrBlank()
            } == true)
            fun straightKm(p: Pair<Double, Double>) = AreaEvaluator.haversineKm(me.first, me.second, p.first, p.second)
            fun dropStraightKm(p: Pair<Double, Double>, d: Pair<Double, Double>) = AreaEvaluator.haversineKm(p.first, p.second, d.first, d.second)
            // Roda a parte: se a internet travar, o prazo vence e o aceite segue sem esperar a conexao.
            // Reaproveita cache por coordenadas (90 s) para nunca queimar cota em repeticao ou oscilacao de OCR.
            suspend fun routeFor(p: Pair<Double, Double>, d: Pair<Double, Double>): TrafficCheck.Route? {
                val useCar = config.trafficVehicle == "car"
                val cKey = TrafficCheck.routeCacheKey(me, p, d, useCar)
                routeCoordCache.get(cKey)?.let { return it }
                val res = serviceScope.async(Dispatchers.IO) {
                    // Sempre pelo nosso servidor (so quem tem conta usa; a chave do mapa fica so la)
                    com.ligeirinho.filtrocorridas.account.AccountGate.trafficRouteDetailed(
                        applicationContext, me, p, d, TRAFFIC_BUDGET_MS.toInt(), car = useCar
                    )
                }.await()
                if (res.route != null) {
                    routeCoordCache.put(cKey, res.route)
                    return res.route
                }
                if (res.quotaExceeded) {
                    lastTrafficQuotaExceeded = true
                    why = res.errorLabel ?: "limite diário de rotas atingido (429)"
                } else if (!res.errorLabel.isNullOrBlank()) {
                    why = res.errorLabel
                }
                return null
            }
            val route = routeFor(pick, drop) ?: return@withTimeoutOrNull null
            // Km reais e geometria das 2 pernas (Onde estou -> Embarque -> Destino): pega passarela, volta e desvio fora da area
            var activePick = pick
            var activeRoute = route
            var first = TrafficCheck.judge(
                parsed, route.minutes, config, route.pickupKm, route.rideKm, straightKm(pick),
                pickupPath = route.pickupPath, ridePath = route.ridePath, driverPoint = me,
                skipPickupPinCheck = skipPickupPinCheck,
                dropoffStraightKm = dropStraightKm(pick, drop),
                pickupApprox = effPickupApprox,
                dropoffApprox = effDropoffApprox
            )
            partial = first
            // 1) Se o pino do embarque ficou duvidoso/pista contraria, testa pino alternativo do embarque
            if (first.pickupPinDoubtful) {
                val said = parsed.pickupDistanceKm
                val alt = if (said != null) {
                    pickCandidates.drop(1).firstOrNull { c ->
                        TrafficCheck.pickupPinMatches(straightKm(c), said) &&
                            AreaEvaluator.haversineKm(c.first, c.second, pick.first, pick.second) > 0.012
                    }
                } else null
                if (alt == null) {
                    log("[TRANSITO] [${parsed.appSource}] embarque duvidoso: ponto do mapa a ${String.format(Locale.US, "%.1f", straightKm(pick))} km em linha reta, a 99 diz ${String.format(Locale.US, "%.1f", said ?: -1.0)} km; sem outro ponto")
                    if (!TrafficCheck.shouldRetryPickupBarrier(parsed, first, activeRoute.pickupKm, activeRoute.rideKm, skipPickupPinCheck)) {
                        return@withTimeoutOrNull first
                    }
                } else {
                    val route2 = routeFor(alt, drop) ?: return@withTimeoutOrNull first
                    activePick = alt
                    activeRoute = route2
                    first = TrafficCheck.judge(
                        parsed, route2.minutes, config, route2.pickupKm, route2.rideKm, straightKm(alt),
                        pickupPath = route2.pickupPath, ridePath = route2.ridePath, driverPoint = me,
                        skipPickupPinCheck = skipPickupPinCheck,
                        dropoffStraightKm = dropStraightKm(alt, drop),
                        pickupApprox = effPickupApprox,
                        dropoffApprox = effDropoffApprox
                    )
                    partial = first
                    log("[TRANSITO] [${parsed.appSource}] embarque duvidoso: troquei o ponto do mapa e refiz a rota (busca real ${String.format(Locale.US, "%.1f", route2.pickupKm ?: -1.0)} km)")
                }
            }
            // 1b) Se o EMBARQUE e barreira (BRT, passarela, estacao, Av. Brasil) e estourou busca ou corrida contra o card,
            //     testa em paralelo pinos alternativos + sonda de 65 m pro outro lado da via/trilho (~400 ms total).
            if (TrafficCheck.shouldRetryPickupBarrier(parsed, first, activeRoute.pickupKm, activeRoute.rideKm, skipPickupPinCheck)) {
                val pickCands = buildList<Pair<String, Pair<Double, Double>>> {
                    pickCandidates.drop(1)
                        .filter { c ->
                            val d = AreaEvaluator.haversineKm(c.first, c.second, activePick.first, activePick.second)
                            d in 0.012..0.40 && !TrafficCheck.isInProhibitedZone(c, config)
                        }
                        .take(2)
                        .forEachIndexed { i, c -> add("pino${i + 2}" to c) }
                    val refPt = if (skipPickupPinCheck) drop else me
                    TrafficCheck.barrierSideProbes(refPt, activePick, 65.0)
                        .filter { (_, pt) -> !TrafficCheck.isInProhibitedZone(pt, config) }
                        .forEach { add(it) }
                }.take(4)
                if (pickCands.isNotEmpty()) {
                    val probed = coroutineScope {
                        pickCands.map { (tag, candPt) ->
                            async { Triple(tag, candPt, routeFor(candPt, drop)) }
                        }.awaitAll()
                    }
                    val cardPick = parsed.pickupDistanceKm
                    val cardRide = TrafficCheck.saidRideKm(parsed)
                    var bestTag: String? = null
                    var bestPt = activePick
                    var bestRt = activeRoute
                    var bestVerdict = first
                    var bestErr = Double.MAX_VALUE
                    for ((tag, candPt, altRt) in probed) {
                        if (altRt == null) continue
                        if (!TrafficCheck.isBetterPickupRetry(
                                cardPick, cardRide, activeRoute.pickupKm, activeRoute.rideKm,
                                altRt.pickupKm, altRt.rideKm, skipPickupPinCheck
                            )
                        ) continue
                        val altVerdict = TrafficCheck.judge(
                            parsed, altRt.minutes, config, altRt.pickupKm, altRt.rideKm, straightKm(candPt),
                            pickupPath = altRt.pickupPath, ridePath = altRt.ridePath, driverPoint = me,
                            skipPickupPinCheck = skipPickupPinCheck,
                            dropoffStraightKm = dropStraightKm(candPt, drop),
                            pickupApprox = effPickupApprox,
                            dropoffApprox = effDropoffApprox
                        )
                        if (first.passes && !altVerdict.passes) continue
                        val err = (if (skipPickupPinCheck || cardPick == null || altRt.pickupKm == null) 0.0 else kotlin.math.abs(altRt.pickupKm - cardPick)) +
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
                        log(
                            "[TRANSITO] [${parsed.appSource}] embarque em barreira/pista contraria ($bestTag): " +
                                "busca ${String.format(Locale.US, "%.2f", activeRoute.pickupKm ?: -1.0)}->${String.format(Locale.US, "%.2f", bestRt.pickupKm ?: -1.0)} km, " +
                                "corrida ${String.format(Locale.US, "%.2f", activeRoute.rideKm ?: -1.0)}->${String.format(Locale.US, "%.2f", bestRt.rideKm ?: -1.0)} km"
                        )
                        activePick = bestPt
                        activeRoute = bestRt
                        first = bestVerdict
                        partial = first
                    }
                }
            }
            // 2) Se o destino deu volta gigante vs 99/Uber (ex.: Passarela 9, BRT Piscinao, Trem Olaria na pista/trilho contrario),
            //    testa em paralelo pinos alternativos do geocoder + sonda de 65 m pro outro lado da via/trilho antes de recusar!
            val cardDropKm = TrafficCheck.saidRideKm(parsed)
            val firstRideKm = activeRoute.rideKm
            if (cardDropKm != null && firstRideKm != null && TrafficCheck.shouldRetryDropoffPin(parsed, first, firstRideKm)) {
                val dropCands = buildList<Pair<String, Pair<Double, Double>>> {
                    dropCandidates.drop(1)
                        .filter { c ->
                            val d = AreaEvaluator.haversineKm(c.first, c.second, drop.first, drop.second)
                            d in 0.012..0.40 && !TrafficCheck.isInProhibitedZone(c, config)
                        }
                        .take(2)
                        .forEachIndexed { i, c -> add("pino${i + 2}" to c) }
                    if (TrafficCheck.isBarrierAddress(parsed.dropoffAddress)) {
                        TrafficCheck.barrierSideProbes(activePick, drop, 65.0)
                            .filter { (_, pt) -> !TrafficCheck.isInProhibitedZone(pt, config) }
                            .forEach { add(it) }
                    }
                }.take(4)
                if (dropCands.isNotEmpty()) {
                    val probed = coroutineScope {
                        dropCands.map { (tag, candPt) ->
                            async { Triple(tag, candPt, routeFor(activePick, candPt)) }
                        }.awaitAll()
                    }
                    var bestTag: String? = null
                    var bestVerdict = first
                    var bestRideKm: Double = firstRideKm
                    var bestErr = kotlin.math.abs(firstRideKm - cardDropKm)
                    for ((tag, candPt, altRt) in probed) {
                        val altRide = altRt?.rideKm ?: continue
                        if (!TrafficCheck.isBetterDropoffRetry(
                                cardDropKm, firstRideKm, altRide,
                                firstPickupKm = activeRoute.pickupKm,
                                retryPickupKm = altRt.pickupKm,
                                skipPickupPinCheck = skipPickupPinCheck
                            )
                        ) continue
                        val altVerdict = TrafficCheck.judge(
                            parsed, altRt.minutes, config, altRt.pickupKm, altRt.rideKm, straightKm(activePick),
                            pickupPath = altRt.pickupPath, ridePath = altRt.ridePath, driverPoint = me,
                            skipPickupPinCheck = skipPickupPinCheck,
                            dropoffStraightKm = dropStraightKm(activePick, candPt),
                            pickupApprox = effPickupApprox,
                            dropoffApprox = effDropoffApprox
                        )
                        if (first.passes && !altVerdict.passes) continue
                        val err = kotlin.math.abs(altRide - cardDropKm)
                        val betterPass = altVerdict.passes && !bestVerdict.passes
                        val samePassBetterErr = (altVerdict.passes == bestVerdict.passes || bestTag == null) && err < bestErr
                        if (bestTag == null || betterPass || samePassBetterErr) {
                            bestTag = tag
                            bestVerdict = altVerdict
                            bestRideKm = altRide
                            bestErr = err
                        }
                    }
                    if (bestTag != null) {
                        log(
                            "[TRANSITO] [${parsed.appSource}] destino na pista contraria/barreira ($bestTag): " +
                                "corrida ${String.format(Locale.US, "%.2f", firstRideKm)}->${String.format(Locale.US, "%.2f", bestRideKm)} km " +
                                "(card ${String.format(Locale.US, "%.2f", cardDropKm)} km)"
                        )
                        return@withTimeoutOrNull bestVerdict
                    }
                }
            }
            first
            }
        } finally {
            trafficChecksInFlight.decrementAndGet()
        }
        val verdict = fullVerdict ?: partial
        val cutShort = fullVerdict == null && verdict != null
        val ms = System.currentTimeMillis() - startedAt
        // So guarda no cache respostas validas (falha de GPS/rede nao fica presa!) e com validade de 25 s.
        // O resultado parcial tambem fica: outra leitura da mesma oferta nao pode virar aceite so porque a sonda coube no prazo.
        if (verdict != null) {
            if (verdict.pickupPinDoubtful || verdict.dropoffPinDoubtful) {
                recordOfferLearnHint(
                    parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress,
                    pickupNeedsLearn = verdict.pickupPinDoubtful,
                    dropoffNeedsLearn = verdict.dropoffPinDoubtful,
                    now = System.currentTimeMillis(),
                    dropoffDistanceKm = parsed.dropoffDistanceKm,
                    totalDistanceKm = parsed.totalDistanceKm
                )
            }
            lastTrafficFingerprint = parsed.fingerprint
            lastTrafficConfigKey = cfgKey
            lastTrafficAt = System.currentTimeMillis()
            lastTrafficVerdict = verdict
        }
        if (verdict == null) {
            val actionNote = if (beforeAutoAccept) "não aceitei sozinho — você decide" else "você decide"
            log("[TRANSITO] [${parsed.appSource}] sem resposta em ${ms} ms ($why): $actionNote")
        } else {
            val cutNote = if (cutShort) " (prazo venceu nas sondas: valeu a rota já medida)" else ""
            log("[TRANSITO] [${parsed.appSource}] ${verdict.summary()} em ${ms} ms$cutNote • ${if (verdict.passes) "passa" else "NÃO passa"} nas regras")
            if (config.saveRideScreenshotsEnabled) {
                val tRec = org.json.JSONObject()
                    .put("ts", System.currentTimeMillis())
                    .put("kind", "traffic")
                    .put("app", parsed.appSource)
                    .put("fingerprint", parsed.fingerprint)
                    .put("trafficMinutes", verdict.trafficMinutes)
                    .put("realPickupKm", verdict.realPickupKm ?: org.json.JSONObject.NULL)
                    .put("realRideKm", verdict.realRideKm ?: org.json.JSONObject.NULL)
                    .put("passes", verdict.passes)
                    .put("doubtful", verdict.anyPinDoubtful)
                    .put("summary", verdict.summary())
                ConfigRepository.appendSimCaptureRecord(applicationContext, tRec.toString())
            }
        }
        return verdict
    }

    internal fun findEditableNode(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 30) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findEditableNode(child, depth + 1)?.let { return it }
        }
        return null
    }

    /** Aceite que deu certo: painel de Ganhos + trava 99/Uber (1a corrida ou encaixe na fila). */
    private fun registerAccepted(
        parsed: ParsedRideOffer,
        config: FilterConfig,
        priceFmt: String,
        now: Long,
        dropoffCoord: Pair<Double, Double>? = null,
        auto: Boolean = true
    ) {
        stopRouteAlert()
        offerCycleGuard.clearActiveLock()
        val alreadyInActive = dualCoordinator.primaryRide != null || (now - lastActiveRideScreenAt <= 15_000L)
        if (!alreadyInActive && dropoffCoord != null && !parsed.dropoffAddress.isNullOrBlank()) {
            activeRideDropoffCoords[parsed.appSource] = parsed.dropoffAddress to dropoffCoord
        }
        ledger.onAccepted(parsed, now, alreadyInActiveRide = alreadyInActive)
        UsageTelemetry.recordOfferAccepted(
            context = applicationContext,
            platformKey = parsed.appSource,
            auto = auto,
            vehicle = configRepository.loadVehicleProfile().key,
            zonesEnabled = config.zonesEnabled
        )
        dualCoordinator.onRideAccepted(parsed, config, priceFmt, now)?.let { evt ->
            log(evt.message)
            syncFloatingPill(config, true)
        }
    }

    private fun ensureVoiceListener(): OfflineVoiceListener {
        return voiceListener ?: OfflineVoiceListener(applicationContext).also { voiceListener = it }
    }

    private fun ensureRouteAlertPlayer(): RouteAlertPlayer {
        return routeAlertPlayer ?: RouteAlertPlayer(applicationContext).also { routeAlertPlayer = it }
    }

    private fun stopRouteAlert() {
        routeAlertJob?.cancel()
        routeAlertJob = null
        routeAlertPlayer?.stop()
    }

    private fun stopVoiceWindow() {
        activeVoiceFingerprint = ""
        voiceListener?.stop()
    }

    /**
     * Migracao unica (v3.52): o padrao anterior pausava a voz em qualquer corrida ativa (`voicePauseInRide=true`),
     * impedindo aceitar/recusar ofertas encadeadas por voz. Desliga uma vez para respeitar o novo padrao sem
     * sobrescrever quem religar a opcao manualmente em Voz depois.
     */
    private fun migrateVoicePauseDefaultOnce() {
        runCatching {
            val migPrefs = applicationContext.getSharedPreferences(SERVICE_MIGRATION_PREFS, Context.MODE_PRIVATE)
            if (migPrefs.getBoolean(KEY_MIGRATED_VOICE_PAUSE_IN_RIDE, false)) return
            val cur = configRepository.load()
            if (cur.voicePauseInRide) {
                configRepository.save(cur.copy(voicePauseInRide = false))
                log("[VOZ] Migração única: pausa em corrida desligada por padrão (voz ativa em ofertas encadeadas; religue em Voz se quiser)")
            }
            migPrefs.edit().putBoolean(KEY_MIGRATED_VOICE_PAUSE_IN_RIDE, true).apply()
        }
    }

    private fun logVoiceSkipOnce(key: String, msg: String, nowMs: Long) {
        if (lastVoiceSkipLogKey == key && nowMs - lastVoiceSkipLogAt < 15_000L) return
        lastVoiceSkipLogKey = key
        lastVoiceSkipLogAt = nowMs
        log(msg)
    }

    /**
     * Toca o alerta sonoro de rota pior (bi-bipe + TTS "Rota pior") sem colidir com o microfone de voz:
     * pausa a escuta antes do alerta, loga [ALERTA-ROTA], aguarda dissipar o eco e reabre a janela de voz
     * (com `forceRefresh = true` e sem repetir o resumo falado por cima).
     */
    private fun triggerWorseRouteAlertAndVoice(
        parsed: ParsedRideOffer,
        traffic: TrafficCheck.Verdict,
        config: FilterConfig,
        card: RideCardModel,
        appTag: String,
        priceFmt: String,
        dropoffCoord: Pair<Double, Double>?,
        inActiveRide: Boolean,
        allowAccept: Boolean,
        quickLabel: String?,
        shouldStartVoice: Boolean
    ) {
        stopRouteAlert()
        stopVoiceWindow()
        val offerFp = parsed.fingerprint
        val phrase = RouteAlertPlayer.phraseFor(
            routeChecked = traffic.routeFailed || (traffic.routeChecked && !traffic.timeFailed),
            timeChecked = traffic.timeFailed || traffic.timeChecked
        )
        routeAlertJob = serviceScope.launch {
            val outcome = ensureRouteAlertPlayer().playWorseRouteAlert(
                fingerprint = offerFp,
                phrase = phrase,
                shouldContinue = { offerCycleGuard.isActiveOffer(parsed) }
            )
            when (outcome.gate) {
                RouteAlertPlayer.AlertGate.PLAY -> {
                    log("[ALERTA-ROTA] $appTag alerta sonoro '${outcome.phrase}' (bipe=${outcome.beepPlayed}, tts=${outcome.ttsSpoken}) • ${traffic.summary()}")
                    if (outcome.beepPlayed || outcome.ttsSpoken) {
                        delay(180L)
                    }
                }
                RouteAlertPlayer.AlertGate.SKIPPED_COOLDOWN -> Unit
                else -> {
                    log("[ALERTA-ROTA] $appTag alerta '${outcome.phrase}' silenciado (${outcome.gate.logLabel})")
                }
            }
            if (shouldStartVoice && offerCycleGuard.isActiveOffer(parsed) && overlayManager.isBannerVisible()) {
                maybeStartVoiceWindow(
                    parsed = parsed,
                    config = config,
                    baseCard = card,
                    appTag = appTag,
                    priceFmt = priceFmt,
                    dropoffCoord = dropoffCoord,
                    inActiveRide = inActiveRide,
                    allowAccept = allowAccept,
                    quickLabel = quickLabel,
                    forceRefresh = true,
                    skipSpeakSummary = true
                )
            }
        }
    }

    /**
     * Abre a janela curta (~9,5 s) de escuta 100% offline PT-BR (Plano Profissional) apenas quando
     * uma oferta aguarda decisao manual do motorista ("VOCE DECIDE" / "RECUSA OFF").
     */
    private fun maybeStartVoiceWindow(
        parsed: ParsedRideOffer,
        config: FilterConfig,
        baseCard: RideCardModel,
        appTag: String,
        priceFmt: String,
        dropoffCoord: Pair<Double, Double>?,
        inActiveRide: Boolean,
        allowAccept: Boolean,
        quickLabel: String?,
        forceRefresh: Boolean = false,
        skipSpeakSummary: Boolean = false
    ) {
        if (!config.voiceCommandsEnabled || !config.isEnabled || config.actionsPaused) return
        val nowMs = System.currentTimeMillis()
        if (!AccountGate.canUseVoice(applicationContext)) {
            logVoiceSkipOnce("plan:${parsed.fingerprint}", "[VOZ] $appTag escuta não iniciada: recurso indisponível no plano atual", nowMs)
            return
        }
        if (config.voicePauseInRide && inActiveRide) {
            logVoiceSkipOnce("in_ride:${parsed.fingerprint}", "[VOZ] $appTag escuta pausada: corrida ativa e 'Pausar com passageiro a bordo' ligado", nowMs)
            return
        }
        if (parsed.fingerprint.isBlank()) return
        if (!VoiceModelManager.isInstalled(applicationContext)) {
            logVoiceSkipOnce("no_model:${parsed.fingerprint}", "[VOZ] $appTag escuta não iniciada: pacote offline de voz não instalado", nowMs)
            return
        }
        val canAcceptNow = allowAccept && parsed.acceptTapPoint != null
        val canRejectNow = parsed.rejectTapPoint != null || parsed.rejectTapTargets.isNotEmpty()
        if (!canAcceptNow && !canRejectNow) return

        if (!shouldStartVoiceAttempt(
                fingerprint = parsed.fingerprint,
                nowMs = nowMs,
                voiceHandledFingerprint = voiceHandledFingerprint,
                voiceHandledAt = voiceHandledAt,
                lastVoiceAttemptFingerprint = lastVoiceAttemptFingerprint,
                lastVoiceAttemptAt = lastVoiceAttemptAt,
                forceRefresh = forceRefresh
            )
        ) {
            return
        }

        val listener = ensureVoiceListener()
        if (!listener.hasMicPermission()) {
            logVoiceSkipOnce("no_mic:${parsed.fingerprint}", "[VOZ] $appTag escuta não iniciada: sem permissão de microfone", nowMs)
            return
        }

        lastVoiceAttemptFingerprint = parsed.fingerprint
        lastVoiceAttemptAt = nowMs
        activeVoiceFingerprint = parsed.fingerprint
        activeVoiceCard = baseCard
        val offerFp = parsed.fingerprint
        val speakText = if (config.voiceSpeakSummaryEnabled && !skipSpeakSummary) {
            VoiceCommandParser.buildShortSpeech(parsed).takeIf { it.isNotBlank() }
        } else {
            null
        }

        listener.startWindow(
            timeoutMs = VOICE_LISTEN_WINDOW_MS,
            speakFirst = speakText,
            onListening = {
                serviceScope.launch(Dispatchers.Main) {
                    if (activeVoiceFingerprint == offerFp && lastFingerprint == offerFp && overlayManager.isBannerVisible()) {
                        val curCard = activeVoiceCard ?: baseCard
                        overlayManager.updateRideCardContent(
                            curCard.copy(voiceListening = true, quickActionLabel = quickLabel)
                        )
                    }
                }
            },
            onCommand = { action, spoken ->
                serviceScope.launch(Dispatchers.Main) {
                    val fireNow = System.currentTimeMillis()
                    if (activeVoiceFingerprint == offerFp) activeVoiceFingerprint = ""
                    if (voiceHandledFingerprint == offerFp && fireNow - voiceHandledAt < 8_000L) return@launch
                    val stillSameOffer = lastFingerprint == offerFp && fireNow - lastOfferSeenAt < 3_500L
                    val latestCfg = configRepository.load()
                    if (!stillSameOffer || !latestCfg.isEnabled || latestCfg.actionsPaused) {
                        log("[VOZ] $appTag comando '$spoken' ignorado: a oferta já saiu ou o filtro foi pausado")
                        return@launch
                    }
                    if (!isOfferAppStillSafeToTap(latestCfg, parsed.appSource)) {
                        log("[VOZ] $appTag comando '$spoken' cancelado: janela mudou antes do toque")
                        return@launch
                    }
                    voiceHandledFingerprint = offerFp
                    voiceHandledAt = fireNow
                    when (action) {
                        VoiceCommandParser.VoiceAction.ACCEPT -> {
                            if (!canAcceptNow) {
                                log("[VOZ] $appTag ouvi '$spoken', mas o aceite está bloqueado nesta oferta")
                                return@launch
                            }
                            if (overlayManager.isBannerVisible()) {
                                val curCard = activeVoiceCard ?: baseCard
                                overlayManager.updateRideCardContent(curCard.copy(statusLabel = "ACEITANDO POR VOZ", voiceListening = false))
                            }
                            lastActionAt = fireNow
                            lastActionAtByApp[parsed.appSource] = fireNow
                            recordPostVoiceAcceptCooldown(parsed, fireNow)
                            val ok = performAcceptForOffer(parsed)
                            log("[VOZ] $appTag Comando ACEITAR ('$spoken') disparado em ${parsed.acceptTapPoint} (sucesso=$ok)")
                            if (ok) {
                                recordPostVoiceAcceptCooldown(parsed, System.currentTimeMillis())
                                registerAccepted(parsed, latestCfg, priceFmt, fireNow, dropoffCoord, auto = false)
                            } else {
                                clearPostVoiceAcceptCooldown()
                            }
                        }
                        VoiceCommandParser.VoiceAction.REJECT -> {
                            if (!canRejectNow) {
                                log("[VOZ] $appTag ouvi '$spoken', mas não achei o botão de recusa na tela")
                                return@launch
                            }
                            if (overlayManager.isBannerVisible()) {
                                val curCard = activeVoiceCard ?: baseCard
                                overlayManager.updateRideCardContent(curCard.copy(statusLabel = "RECUSANDO POR VOZ", voiceListening = false))
                            }
                            log("[VOZ] $appTag Comando RECUSAR ('$spoken') disparado")
                            if (offerCycleGuard.commitUserRejectedToCache(fireNow) != null) {
                                log("[CACHE-OFERTA] Recusa por voz salva no cache caso toque de novo")
                            }
                            ledger.onAutoRejected(parsed, "Recusa por voz ('$spoken')", fireNow)
                            recordTelemetryRejectedOnce(parsed, latestCfg, fireNow)
                            executeSurgicalReject(parsed, latestCfg, appTag, fireNow)
                        }
                    }
                }
            },
            onFinished = { reason ->
                serviceScope.launch(Dispatchers.Main) {
                    if (activeVoiceFingerprint == offerFp) {
                        activeVoiceFingerprint = ""
                    }
                    if (reason != "matched") {
                        if (reason != "stopped") {
                            log("[VOZ] $appTag escuta encerrada (motivo=$reason)")
                        }
                        if (lastFingerprint == offerFp && overlayManager.isBannerVisible()) {
                            val curCard = activeVoiceCard ?: baseCard
                            overlayManager.updateRideCardContent(curCard.copy(voiceListening = false, quickActionLabel = quickLabel))
                        }
                    }
                }
            }
        )
    }

    /**
     * Botao do card "Aceitar se tocar de novo":
     *  - se a oferta ainda esta na tela (ninguem recusou), aceita agora;
     *  - senao, guarda a corrida por 20 min: se ela tocar de novo, o app aceita sozinho.
     */
    private fun onQuickAcceptTapped(parsed: ParsedRideOffer, signature: OfferSignature) {
        cancelPendingAutoAction("botão rápido ✓ do card")
        stopRouteAlert()
        stopVoiceWindow()
        serviceScope.launch {
            val now = System.currentTimeMillis()
            val cfg = configRepository.load()
            val stillOnScreen = lastFingerprint == parsed.fingerprint &&
                now - lastOfferSeenAt < 2500L &&
                lastRejectOfferFingerprint != parsed.fingerprint &&
                pendingRejectFingerprint != parsed.fingerprint
            if (stillOnScreen && isOfferAppStillSafeToTap(cfg, parsed.appSource)) {
                val ok = performAcceptForOffer(parsed)
                log("[LIBERADA] Botão do card: oferta ainda na tela, aceite disparado (sucesso=$ok) • ${parsed.pickupAddress} → ${parsed.dropoffAddress}")
                if (ok) {
                    registerAccepted(parsed, cfg, parsed.ridePrice?.let { String.format(PT_BR, "R$ %.2f", it) } ?: "", now, auto = false)
                    overlayManager.confirmQuickAction("✓ Aceita")
                    return@launch
                }
            }
            acceptOverrides.removeAll { it.sig.matches(signature) }
            acceptOverrides.add(AcceptOverride(signature, now + QUICK_ACCEPT_WINDOW_MS, parsed.ridePrice))
            offerCycleGuard.invalidateSignature(signature)
            log(
                "[LIBERADA] Você liberou esta corrida: se ela tocar de novo nos próximos ${QUICK_ACCEPT_WINDOW_MS / 60_000} min, " +
                    "o app aceita sozinho • ${parsed.appSource}: ${parsed.pickupAddress} → ${parsed.dropoffAddress}"
            )
            overlayManager.confirmQuickAction("✓ Validada: aceito se tocar de novo")
        }
    }

    internal val composeShotLock = Any()

    private fun isRouteCheckInFlight(): Boolean =
        activeAsyncTrafficJob?.isActive == true || trafficChecksInFlight.get() > 0

    private fun recordPostVoiceAcceptCooldown(parsed: ParsedRideOffer, atMs: Long) {
        lastVoiceAcceptedApp = parsed.appSource
        lastVoiceAcceptedFingerprint = parsed.fingerprint
        lastVoiceAcceptedSignature = OfferSignature.of(parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress)
        lastVoiceAcceptedAt = atMs
    }

    private fun clearPostVoiceAcceptCooldown() {
        lastVoiceAcceptedApp = ""
        lastVoiceAcceptedFingerprint = ""
        lastVoiceAcceptedSignature = null
        lastVoiceAcceptedAt = 0L
    }

    private fun isWithinPostVoiceAcceptCooldown(parsed: ParsedRideOffer, nowMs: Long): Boolean {
        val incomingSig = OfferSignature.of(parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress)
        return isWithinVoiceAcceptCooldown(
            incomingAppSource = parsed.appSource,
            incomingFingerprint = parsed.fingerprint,
            incomingSignature = incomingSig,
            nowMs = nowMs,
            acceptedAppSource = lastVoiceAcceptedApp,
            acceptedFingerprint = lastVoiceAcceptedFingerprint,
            acceptedSignature = lastVoiceAcceptedSignature,
            acceptedAtMs = lastVoiceAcceptedAt
        )
    }

    private fun resetActiveBannerOffer() {
        cancelPendingAutoAction("oferta encerrada", logIfCancelled = false)
        stopRouteAlert()
        stopVoiceWindow()
        consecutiveNullOcrTicks = 0
        activeAsyncTrafficJob?.cancel()
        activeAsyncTrafficJob = null
        offerCycleGuard.clearActiveLock()
        lastOfferRejectTapPoint = null
        lastOfferAcceptTapPoint = null
        lastVoiceAttemptFingerprint = ""
        activeBannerApp = ""
        activeBannerPrice = null
        activeBannerPickup = ""
        activeBannerDropoff = ""
        activeBannerDecision = null
        lastFingerprint = ""
        lastNegotiateOnlyFingerprint = ""
        lastSavedShotFingerprint = ""
    }

    private fun isSameActiveBannerOffer(parsed: ParsedRideOffer): Boolean {
        if (activeBannerApp.isEmpty() || activeBannerApp != parsed.appSource) return false
        if (activeBannerPrice != parsed.ridePrice) return false
        val p = parsed.pickupAddress?.trim()?.lowercase().orEmpty()
        val d = parsed.dropoffAddress?.trim()?.lowercase().orEmpty()
        if (activeBannerPickup.isEmpty() && activeBannerDropoff.isEmpty() && p.isEmpty() && d.isEmpty()) return false
        return addressesFuzzyMatch(activeBannerPickup, p) && addressesFuzzyMatch(activeBannerDropoff, d)
    }

    private fun addressesFuzzyMatch(a: String, b: String): Boolean {
        if (a.isEmpty() && b.isEmpty()) return true
        if (a.isEmpty() || b.isEmpty()) return false
        val na = com.ligeirinho.filtrocorridas.engine.TextNormalizer.normalize(a)
        val nb = com.ligeirinho.filtrocorridas.engine.TextNormalizer.normalize(b)
        val prefixLen = minOf(12, na.length, nb.length)
        if (prefixLen >= 6 && (nb.contains(na.take(prefixLen)) || na.contains(nb.take(prefixLen)))) return true
        val cmpLen = minOf(24, na.length, nb.length)
        return cmpLen >= 8 && com.ligeirinho.filtrocorridas.engine.GeoMath.boundedLevenshtein(na.take(cmpLen), nb.take(cmpLen), 2) <= 2
    }

    /** True quando a recusa e apenas por "Emb. fora / Dest. fora" sem violacao de preco, nota, distancia ou bloqueio. */
    private fun isGeoProvenOutsideReason(reason: String): Boolean {
        val norm = com.ligeirinho.filtrocorridas.engine.TextNormalizer.normalize(reason)
        if (norm.contains("nao achada no mapa")) return false
        return norm.contains("trecho fora") ||
            norm.contains("m fora da area") ||
            norm.contains("km fora da area") ||
            norm.contains("zona proibida")
    }

    private fun isAddressOnlyOutsideReason(reason: String): Boolean {
        val norm = com.ligeirinho.filtrocorridas.engine.TextNormalizer.normalize(reason)
        val hasAddrOutside = norm.contains("emb. fora") || norm.contains("dest. fora")
        if (!hasAddrOutside) return false
        val hasNonAddrViolation = norm.contains("nota") ||
            norm.contains("r$/") ||
            norm.contains("r$") ||
            norm.contains("emb. longe") ||
            norm.contains("km total") ||
            norm.contains("bloquead") ||
            norm.contains("proibid") ||
            norm.contains("area de risco") ||
            norm.contains("lado par") ||
            norm.contains("entre zonas") ||
            norm.contains("parada")
        return !hasNonAddrViolation
    }

    internal fun parsedRejectContains(bounds: Rect, pt: Pair<Float, Float>?): Boolean {
        if (pt == null) return true
        return bounds.contains(pt.first.toInt(), pt.second.toInt())
    }

    /**
     * Captura numa linha propria: copiar a imagem da tela (13 MB) para a memoria comum leva dezenas de
     * milissegundos e, na linha principal, travava a reacao do app a cada leitura.
     */
    internal val screenshotExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "CapturaDeTela").apply { isDaemon = true }
    }

    internal fun log(message: String) {
        Log.d(TAG, message)
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        ConfigRepository.appendLog("[$time] $message", applicationContext)
    }

    private fun betaPlatformTelemetryKey(id: PlatformId): String = id.telemetryKey

    private fun resolveTopNonOverlayExactPackageForBeta(): String? {
        val ownPkg = packageName
        val (_, screenH) = currentScreenSizePx()
        val wins = runCatching { windows }.getOrNull().orEmpty().sortedByDescending { it.layer }
        val rect = Rect()
        for (win in wins) {
            val pkg = runCatching { win.root?.packageName?.toString() }.getOrNull() ?: continue
            if (pkg == ownPkg && win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            win.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= PlatformWindowResolver.MIN_WINDOW_HEIGHT_PX) continue
            if (win.isInPictureInPictureMode) continue
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION && rect.width() == rect.height()) continue
            if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                rect.height() >= (screenH * 0.50f).toInt() &&
                pkg != ownPkg &&
                !PlatformProfileRegistry.isProtectedStableDriverPackage(pkg) &&
                !pkg.startsWith("android") &&
                !pkg.startsWith("com.android.") &&
                !pkg.startsWith("com.google.android.") &&
                !pkg.contains("launcher", ignoreCase = true) &&
                !PlatformProfileRegistry.default().isKnownPlatformPackage(pkg)
            ) {
                PlatformReaderSettings.recordLastExternalPackage(applicationContext, pkg)
            }
            return pkg
        }
        return null
    }

    private fun buildPlatformGoalSnapshot(cfg: FilterConfig?): PlatformGoalSnapshot {
        if (cfg == null) return PlatformGoalSnapshot()
        return PlatformGoalSnapshot(
            filterByMinPriceEnabled = cfg.filterByMinPriceEnabled,
            minRidePrice = cfg.minRidePrice,
            filterByPricePerKmEnabled = cfg.filterByPricePerKmEnabled,
            minPricePerKm = cfg.minPricePerKm,
            filterByHourlyRateEnabled = cfg.filterByHourlyRateEnabled,
            minHourlyRate = cfg.minHourlyRate,
            useNetHourlyRate = cfg.useNetHourlyRate,
            filterByRatingEnabled = cfg.filterByRatingEnabled,
            minRating = cfg.minRating,
            filterByPickupDistEnabled = cfg.filterByPickupDistEnabled,
            maxPickupDistanceKm = cfg.maxPickupDistanceKm,
            filterByTotalDistEnabled = cfg.filterByTotalDistEnabled,
            maxTotalDistanceKm = cfg.maxTotalDistanceKm,
            fuelCostEnabled = cfg.fuelCostEnabled,
            fuelPricePerUnit = cfg.fuelPricePerUnit,
            kmPerUnit = cfg.kmPerUnit,
            showProfitMarginPct = cfg.showProfitMarginPct,
            showRatePerMin = cfg.showRatePerMin,
            cardMetricOrder = cfg.cardMetricOrder,
            darkThemeEnabled = cfg.darkThemeEnabled,
            colorBlindMode = cfg.colorBlindMode
        )
    }

    private fun handleVehicleProfileChanged() {
        serviceScope.launch {
            val next = configRepository.loadVehicleProfile()
            betaCoordinator?.shutdown()
            betaCoordinator = null
            dismissDriverFallbackOverlay()
            cancelPendingAutoAction("troca de veículo para ${next.label}")
            activeAsyncTrafficJob?.cancel()
            activeAsyncTrafficJob = null
            stopVoiceWindow()
            offerCycleGuard.clearActiveLock()
            log("[VEICULO] Perfil ativo alternado para ${next.label}")
        }
    }

    private fun ensureBetaCoordinator(vehicle: VehicleProfile): PlatformObserverCoordinator {
        val settings = platformSettingsFor(vehicle)
        val regionalSig = settings.getCustomRegionalBindings()
            .sortedBy { it.exactPackage }
            .joinToString(",") { "${it.exactPackage}|${it.familyPlatformId.name}" }
        betaCoordinator?.let { existing ->
            if (existing.settings.vehicle == vehicle && betaCoordinatorRegionalSig == regionalSig) return existing
            existing.shutdown()
            betaCoordinator = null
        }
        val telemetrySink = object : PlatformTelemetrySink {
            override fun onPlatformObservation(
                platformId: PlatformId,
                parseOk: Boolean,
                incomplete: Boolean,
                hadError: Boolean,
                ocrMs: Long
            ) {
                val cfg = runCatching { configRepository.load() }.getOrNull()
                UsageTelemetry.recordBetaObservation(
                    context = applicationContext,
                    platformKey = betaPlatformTelemetryKey(platformId),
                    parseOk = parseOk,
                    incomplete = incomplete,
                    hadError = hadError,
                    ocrMs = ocrMs,
                    vehicle = vehicle.key,
                    zonesEnabled = cfg?.zonesEnabled ?: false
                )
            }
        }
        val readers = readersFor(vehicle)
        val frameSource = AndroidPlatformFrameSource(this)
        val platformOverlay = PlatformOverlayCard(this)
        val created = PlatformObserverCoordinator(
            settings = settings,
            registry = settings.applyCustomRegionalBindings(readers.registry(PlatformRulesStore.buildRegistry(this))),
            extractors = PlatformObserverCoordinator.defaultExtractors(),
            frameSource = frameSource,
            overlay = platformOverlay,
            windowResolver = { reg, enabled ->
                when (val resolved = PlatformWindowResolver.resolveFromService(this, reg, enabled)) {
                    is WindowResolutionResult.Matched -> {
                        val stableRects = if (::overlayManager.isInitialized) {
                            overlayManager.currentOverlayExclusionRects()
                        } else {
                            emptyList()
                        }
                        if (stableRects.isEmpty()) resolved
                        else resolved.copy(ownOverlayScreenRects = (resolved.ownOverlayScreenRects + stableRects).distinct())
                    }
                    else -> resolved
                }
            },
            currentExactPackageProvider = { resolveTopNonOverlayExactPackageForBeta() },
            goalsProvider = { buildPlatformGoalSnapshot(runCatching { configRepository.load() }.getOrNull()) },
            onNewOfferDisplayed = { profile, offer, verdict ->
                val cfg = runCatching { configRepository.load() }.getOrNull() ?: return@PlatformObserverCoordinator
                if (cfg.offerSoundsEnabled) {
                    offerAudioFeedbackLazy.value.playClassificationSound(OfferAudioFeedback.toneForVerdict(verdict))
                }
                if (cfg.standaloneTtsSummaryEnabled) {
                    val text = OfferAudioFeedback.buildPlatformSpeechSummary(profile.displayName, offer, verdict)
                    offerAudioFeedbackLazy.value.speakSummaryIfAllowed(text, voskAlreadySpeaking = false)
                }
            },
            telemetry = telemetrySink,
            platformExtractors = readers.extractors
        )
        betaCoordinatorRegionalSig = regionalSig
        betaCoordinator = created
        return created
    }

    /**
     * Protecao contra o cooldown fisico de 1 s do Android `takeScreenshot` quando a leitura de outras
     * plataformas acabou de capturar uma tela e a Uber/99 assumiu o primeiro plano logo em seguida.
     */
    private suspend fun captureScreenBitmapWithBetaCooldownRetry(): Bitmap? {
        val first = captureScreenBitmap()
        if (first != null) return first
        val lastBetaAt = betaCoordinator?.lastScreenshotAtMs ?: 0L
        if (QuietUberProbeGuard.shouldRetryMotoCaptureAfterBetaCooldown(
                nowMs = System.currentTimeMillis(),
                lastBetaScreenshotAtMs = lastBetaAt,
                lastErrorCode = lastScreenshotErrorCode,
                secureWindowErrorCode = ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
            )
        ) {
            delay(QuietUberProbeGuard.BETA_SCREENSHOT_RETRY_DELAY_MS)
            return captureScreenBitmap()
        }
        return null
    }

    private fun recordTelemetryRejectedOnce(parsed: ParsedRideOffer, config: FilterConfig, now: Long) {
        val fp = parsed.fingerprint.ifBlank { "${parsed.appSource}:${parsed.ridePrice}:${parsed.dropoffAddress}" }
        if (fp == lastTelemetryRejectedFp && now - lastTelemetryRejectedAt < 10_000L) return
        lastTelemetryRejectedFp = fp
        lastTelemetryRejectedAt = now
        UsageTelemetry.recordOfferRejected(
            context = applicationContext,
            platformKey = parsed.appSource,
            vehicle = configRepository.loadVehicleProfile().key,
            zonesEnabled = config.zonesEnabled
        )
    }

    private fun maybeRecordTelemetryOnlineAndFlush(now: Long, config: FilterConfig) {
        if (lastTelemetryOnlineTickAt <= 0L || now < lastTelemetryOnlineTickAt) {
            lastTelemetryOnlineTickAt = now
        } else if (config.runState == RunState.ON) {
            val elapsedMs = now - lastTelemetryOnlineTickAt
            if (elapsedMs >= 60_000L) {
                val wholeMin = (elapsedMs / 60_000L).toInt()
                val deltaMin = wholeMin.coerceIn(1, 15)
                lastTelemetryOnlineTickAt = if (wholeMin > 15) now else lastTelemetryOnlineTickAt + wholeMin * 60_000L
                UsageTelemetry.recordOnlineMinutes(
                    context = applicationContext,
                    deltaMinutes = deltaMin,
                    vehicle = configRepository.loadVehicleProfile().key,
                    zonesEnabled = config.zonesEnabled
                )
            }
        } else {
            lastTelemetryOnlineTickAt = now
        }
        UsageTelemetry.maybeFlushPeriodic(applicationContext)
    }

    private fun dismissDriverFallbackOverlay() {
        if (driverFallbackOverlayActive || driverFallbackOverlayLazy.isInitialized()) {
            if (driverFallbackOverlayActive && offerAudioFeedbackLazy.isInitialized()) offerAudioFeedbackLazy.value.cancelSpeech()
            driverFallbackOverlayActive = false
            fallbackOwner = null
            driverFallbackDedup.resetAll()
            if (driverFallbackOverlayLazy.isInitialized()) {
                driverFallbackOverlayLazy.value.dismissImmediate()
            }
        }
    }

    private fun fallbackAllowed(config: FilterConfig, modality: DriverFallbackModality, owner: String): Boolean =
        running && !offRequested && config.isEnabled && !config.actionsPaused &&
            platformSettingsFor(config.vehicleProfile).isFallbackModalityEnabled(modality) &&
            PlatformProfileRegistry.driverSource(owner) == modality.parentApp &&
            !ledger.hasOpenRide() && dualCoordinator.primaryRide == null && dualCoordinator.queuedRide == null &&
            !hasActiveAutoActionCountdown() && !isRouteCheckInFlight() && !overlayManager.isBannerVisible() &&
            (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked != true &&
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false &&
            AccountGate.isLicensed(applicationContext)

    private fun tryHandleDriverModalityFallback(
        config: FilterConfig,
        visibleState: VisibleDriverState,
        orderedLines: List<Pair<String, Rect?>>,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean {
        val enabled = platformSettingsFor(config.vehicleProfile).getEnabledFallbackModalities()
        if (enabled.isEmpty()) {
            dismissDriverFallbackOverlay()
            return false
        }
        val parentApp = visibleState.preferredAppSource
            ?: if (visibleState.resolvedPkg.contains("ubercab", ignoreCase = true)) "UBER" else "99"
        val ocrLines = orderedLines.mapNotNull { (text, box) ->
            if (text.isBlank()) return@mapNotNull null
            val ocrBox = if (box != null) OcrRect(box.left, box.top, box.right, box.bottom) else OcrRect(0, 0, screenWidth, 24)
            OcrLine(text = text, box = ocrBox)
        }
        val readers = readersFor(config.vehicleProfile)
        val match = DriverModalityFallback.extractIfMatched(
            parentApp = parentApp,
            exactPackage = visibleState.resolvedPkg.ifBlank { parentApp },
            ocrLines = ocrLines,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            enabledModalities = enabled,
            sessionGen = 1L,
            frameId = driverFallbackFrameCounter.incrementAndGet(),
            monotonicMs = android.os.SystemClock.elapsedRealtime(),
            profileForVehicle = readers::profile,
            extractors = readers.extractors
        )
        if (match == null) {
            dismissDriverFallbackOverlay()
            return false
        }
        val dedupDecision = driverFallbackDedup.processFrame(match.observation, match.extraction)
        if (!dedupDecision.shouldShowOverlay || dedupDecision.activeCards.isEmpty()) {
            if (dedupDecision.shouldHideOverlay) dismissDriverFallbackOverlay()
            return false
        }
        val goals = buildPlatformGoalSnapshot(config)
        val incomplete = match.extraction.completeness == com.ligeirinho.filtrocorridas.platforms.ParseCompleteness.PARTIAL_USABLE ||
            match.extraction.completeness == com.ligeirinho.filtrocorridas.platforms.ParseCompleteness.AMBIGUOUS
        UsageTelemetry.recordBetaObservation(
            context = applicationContext,
            platformKey = match.modality.telemetryKey,
            parseOk = true,
            incomplete = incomplete,
            hadError = false,
            ocrMs = 0L,
            vehicle = config.vehicleProfile.key,
            zonesEnabled = config.zonesEnabled
        )
        fallbackOwner = visibleState.resolvedPkg
        driverFallbackOverlayActive = true
        driverFallbackOverlayLazy.value.show(
            cards = dedupDecision.activeCards,
            profile = match.profile,
            goals = goals,
            completeness = match.extraction.completeness,
            prePublishCheck = {
                driverFallbackOverlayActive && fallbackOwner == visibleState.resolvedPkg &&
                    fallbackAllowed(configRepository.load(), match.modality, visibleState.resolvedPkg) &&
                    resolveVisibleDriverState(config, false).resolvedPkg == visibleState.resolvedPkg
            }
        )
        val newEv = dedupDecision.events.firstOrNull { it.type == OfferCardEventType.NEW_OFFER }
        if (newEv != null) {
            val evaluated = PlatformOfferEvaluator.evaluate(newEv.card.offer, match.profile, goals)
            if (config.offerSoundsEnabled) {
                offerAudioFeedbackLazy.value.playClassificationSound(OfferAudioFeedback.toneForVerdict(evaluated.verdict))
            }
            if (config.standaloneTtsSummaryEnabled) {
                val text = OfferAudioFeedback.buildPlatformSpeechSummary(match.modality.displayName, newEv.card.offer, evaluated.verdict)
                offerAudioFeedbackLazy.value.speakSummaryIfAllowed(text, voskAlreadySpeaking = false)
            }
        }
        return true
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        driverAdaptiveOcrByProfile.values.forEach { it.resetAll() }
        dismissDriverFallbackOverlay()
        betaCoordinator?.onConfigurationChanged()
    }

    override fun onInterrupt() {
        log("[SERVICO] O Android interrompeu a leitura de tela (onInterrupt)")
        driverAdaptiveOcrByProfile.values.forEach { it.resetAll() }
        dismissDriverFallbackOverlay()
        betaCoordinator?.onInterrupt()
        cancelPendingAutoAction("serviço interrompido")
        stopRouteAlert()
        stopVoiceWindow()
        offerCycleGuard.clearActiveLock()
        if (::overlayManager.isInitialized) overlayManager.hideAll()
        heartPromptPolicy.reset()
    }

    private fun maybeAutoWatchStandaloneAdb(config: FilterConfig) {
        val appCtx = applicationContext
        if (!config.uberModuleEnabled ||
            !StandaloneAdbBridge.isPaired(appCtx) ||
            !StandaloneAdbBridge.isWifiConnected(appCtx)
        ) {
            StandaloneAdbBridge.stopConnectAutoMonitor()
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            if (StandaloneAdbBridge.isDaemonAlive(appCtx)) {
                StandaloneAdbBridge.stopConnectAutoMonitor()
                return@launch
            }
            StandaloneAdbBridge.startConnectAutoMonitor(appCtx) { res ->
                if (res.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED) {
                    log("✔ ${res.detail}")
                    // Se fomos nos que ligamos a Depuracao por Wi-Fi, desligamos de novo: o motor continua rodando
                    SetupChecks.restoreWirelessDebuggingIfWeEnabled(appCtx)
                    AdbPairingReceiver.showResultNotification(appCtx, ok = true, message = res.detail)
                }
            }
            // Depois de reiniciar o celular: ja pareado + num Wi-Fi -> o proprio app liga a Depuracao por Wi-Fi
            // (o monitor acima conecta e sobe o motor). Precisa do pareamento feito nesta versao ou mais nova.
            if (SetupChecks.maybeAutoEnableWirelessDebugging(appCtx)) {
                log("Religando o motor interno sozinho (Depuração por Wi-Fi ligada pelo app)...")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { vehicleChangeHandle?.close() }
        vehicleChangeHandle = null
        betaCoordinator?.shutdown()
        betaCoordinator = null
        dismissDriverFallbackOverlay()
        driverAdaptiveOcrByProfile.values.forEach { it.resetAll() }
        if (offerAudioFeedbackLazy.isInitialized()) {
            offerAudioFeedbackLazy.value.shutdown()
        }
        UsageTelemetry.flushOnShiftEnd(applicationContext)
        if (::ledger.isInitialized) runCatching { ledger.flush() }
        log("Servico encerrado (onDestroy)")
        running = false
        FilterTileService.requestRefresh(applicationContext)
        if (::overlayManager.isInitialized) overlayManager.hideAll()
        stopRouteAlert()
        routeAlertPlayer?.release()
        routeAlertPlayer = null
        voiceListener?.release()
        voiceListener = null
        activeVoiceFingerprint = ""
        heartPromptPolicy.reset()
        if (textRecognizerLazy.isInitialized()) runCatching { textRecognizer.close() }
        StandaloneAdbBridge.stopConnectAutoMonitor()
        ShizukuTapBridge.release(applicationContext)
        scannerLoopJob?.cancel()
        cancelPendingAutoAction("serviço encerrado", logIfCancelled = false)
        activeAsyncTrafficJob?.cancel()
        activeAsyncTrafficJob = null
        consecutiveNullOcrTicks = 0
        clearPostVoiceAcceptCooldown()
        offerCycleGuard.clearActiveLock()
        serviceScope.cancel()
        screenshotExecutor.shutdown()
    }

    internal enum class UnmatchedFrameAction {
        KEEP,
        DISMISS_AND_CLEAR
    }

    companion object {
        /** Botao do card para VALIDAR a corrida: se ela tocar de novo, o app aceita (antes era o texto "Aceitar se tocar de novo"). */
        private const val QUICK_ACCEPT_LABEL = "✓"
        private const val QUICK_ACCEPT_WINDOW_MS = 20 * 60_000L
        private const val VOICE_LISTEN_WINDOW_MS = 9_500L
        private const val VOICE_HANDLED_COOLDOWN_MS = 8_000L
        private const val VOICE_ATTEMPT_DEDUP_MS = 25_000L
        /** Tempo minimo que um banner nao-sticky (RECUSANDO/ACEITANDO) permanece visivel antes de sumir na tela livre. */
        internal const val STALE_BANNER_MIN_AGE_MS = 900L
        /** Exige >=2 ticks consecutivos de OCR nulo + janela >2,5s antes de derrubar lock/banner por falha de leitura. */
        internal const val UNMATCHED_DISMISS_MIN_CONSECUTIVE_TICKS = 2
        internal const val UNMATCHED_DISMISS_ELAPSED_MS = 2_500L
        /** Guarda minima positiva para fechar banner (inclusive sticky) em OCR nulo (0L fica so para transicoes explicitas). */
        internal const val UNMATCHED_BANNER_MIN_AGE_MS = 1_500L
        /** Cooldown pos-aceite por voz para evitar reavaliacao residual enquanto a 99/Uber fecha o card da oferta. */
        internal const val VOICE_ACCEPT_COOLDOWN_MS = 2_500L
        /** Limites para detectar altura anômala do overlay (ex.: sweep MATCH_PARENT em WRAP_CONTENT) em visibleBannerVerticalRange(). */
        internal const val MAX_VALID_OWN_BANNER_HEIGHT_FRACTION = 0.45f
        internal const val MAX_VALID_OWN_BANNER_BOTTOM_FRACTION = 0.52f
        internal const val CLAMPED_OWN_BANNER_MAX_BOTTOM_FRACTION = 0.36f

        /**
         * Decide se um frame `ocrParsed == null` (nao-reconhecido) pode derrubar o lock e fechar o banner ativo:
         * - Nunca derruba enquanto ha consulta de rota/transito em andamento ([routeCheckInFlight]).
         * - Exige >= 2 ticks consecutivos de OCR nulo E janela > 2500 ms desde a ultima oferta vista.
         */
        internal fun evaluateUnmatchedNullFrame(
            consecutiveNullTicks: Int,
            nowMs: Long,
            lastOfferSeenAtMs: Long,
            routeCheckInFlight: Boolean
        ): UnmatchedFrameAction {
            if (routeCheckInFlight) return UnmatchedFrameAction.KEEP
            if (consecutiveNullTicks < UNMATCHED_DISMISS_MIN_CONSECUTIVE_TICKS) return UnmatchedFrameAction.KEEP
            if (nowMs - lastOfferSeenAtMs <= UNMATCHED_DISMISS_ELAPSED_MS) return UnmatchedFrameAction.KEEP
            return UnmatchedFrameAction.DISMISS_AND_CLEAR
        }

        /**
         * Em `ocrParsed == null`, nunca usa `0L` (mesmo para banners sticky): reserva `0L` apenas para transicoes
         * explicitas (`offerClearlyGone`: EM_VIAGEM, TELA_LIVRE, CANCELADA, AVALIACAO, continue-prompt, troca de app ou nova oferta).
         */
        internal fun unmatchedBannerMinAgeMs(@Suppress("UNUSED_PARAMETER") isStickyBanner: Boolean): Long =
            maxOf(STALE_BANNER_MIN_AGE_MS, UNMATCHED_BANNER_MIN_AGE_MS)

        /**
         * Sanitiza `ownBannerRange` antes de passar ao `AppCaptureRouter`: se o container do card inflou para
         * quase toda a tela durante a animacao de varredura (`CardSweepOverlayView`), limita o recorte ao topo
         * (<= 36% da tela) para jamais apagar o card da 99/Uber (`Y41%..Y88%`).
         */
        internal fun sanitizeOwnBannerRange(rawRange: IntRange?, screenHeight: Int): IntRange? {
            if (rawRange == null || screenHeight <= 0) return rawRange
            val span = rawRange.last - rawRange.first
            if (span <= 0) return null
            val maxValidSpan = (screenHeight * MAX_VALID_OWN_BANNER_HEIGHT_FRACTION).toInt()
            val maxValidBottom = (screenHeight * MAX_VALID_OWN_BANNER_BOTTOM_FRACTION).toInt()
            if (span <= maxValidSpan && rawRange.last <= maxValidBottom) {
                return rawRange
            }
            val clampedBottom = (screenHeight * CLAMPED_OWN_BANNER_MAX_BOTTOM_FRACTION).toInt()
            return if (rawRange.first < clampedBottom) {
                rawRange.first..clampedBottom
            } else {
                null
            }
        }

        /**
         * Bloqueia reavaliacao residual da mesma oferta por ~2,5s apos `[VOZ] Comando ACEITAR`, enquanto o app
         * de corrida anima o fechamento do card (mesmo fingerprint ou mesma assinatura de embarque/destino).
         */
        internal fun isWithinVoiceAcceptCooldown(
            incomingAppSource: String,
            incomingFingerprint: String,
            incomingSignature: OfferSignature?,
            nowMs: Long,
            acceptedAppSource: String,
            acceptedFingerprint: String,
            acceptedSignature: OfferSignature?,
            acceptedAtMs: Long,
            cooldownMs: Long = VOICE_ACCEPT_COOLDOWN_MS
        ): Boolean {
            if (acceptedAtMs <= 0L) return false
            val elapsed = nowMs - acceptedAtMs
            if (elapsed < 0L || elapsed >= cooldownMs) return false
            if (acceptedAppSource.isNotEmpty() && !acceptedAppSource.equals(incomingAppSource, ignoreCase = true)) {
                return false
            }
            if (acceptedFingerprint.isNotBlank() && incomingFingerprint.isNotBlank() && acceptedFingerprint == incomingFingerprint) {
                return true
            }
            if (acceptedSignature != null && incomingSignature != null && acceptedSignature.matches(incomingSignature)) {
                return true
            }
            return false
        }
        private const val SERVICE_MIGRATION_PREFS = "ligeirinho_service_migrations"
        private const val KEY_MIGRATED_VOICE_PAUSE_IN_RIDE = "migrated_voice_pause_in_ride_v352"
        /** Card da Negocia fica pelo menos 12 s: da tempo de ler quanto pedir antes de tocar no botao da 99. */
        internal const val NEGOTIATE_CARD_MIN_MS = 12_000L
        /** Tempo maximo esperando a rota/transito antes de devolver a oferta para "VOCE DECIDE" (nunca aceita sem conferir). */
        private const val TRAFFIC_BUDGET_MS = 3_200L

        /**
         * Constrói o card de oferta reaproveitada do cache (`OfferCycleGuard.CheckResult.CacheHit`).
         * - Para `AUTO_REJECT` (especialmente `userRejected = true`), garante Vermelho puro `RECUSANDO`
         *   (`zoneColorHex = null`, `Decision.OUTSIDE_AREA`) e NUNCA volta para Rubi-Vinho `VOCÊ DECIDE`.
         */
        internal fun buildCachedOfferDisplayCard(
            cached: OfferCycleGuard.CachedOfferDecision,
            incomingPriceText: String?,
            bannerHideMs: Long,
            anchorMode: CardLayoutMetrics.AnchorMode,
            actionsPaused: Boolean,
            autoRejectEnabled: Boolean,
            autoRejectDelaySeconds: Int = 0,
            autoAcceptDelaySeconds: Int = 0,
            quickAcceptFallbackLabel: String? = null
        ): RideCardModel {
            if (cached.outcome == OfferCycleGuard.ActionOutcome.AUTO_REJECT) {
                val shouldRejectNow = !actionsPaused && (autoRejectEnabled || cached.userRejected)
                val delaySec = if (shouldRejectNow) FilterConfig.clampAutoActionDelaySeconds(autoRejectDelaySeconds) else 0
                val status = when {
                    actionsPaused -> "PAUSADO · SÓ LEITURA"
                    shouldRejectNow -> AutoActionDelay.formatCountdownStatus("RECUSANDO", delaySec, AutoActionDelay.ActionKind.AUTO_REJECT)
                    else -> "RECUSA OFF"
                }
                val effHideMs = if (shouldRejectNow) AutoActionDelay.effectiveBannerHideMs(bannerHideMs, delaySec) else bannerHideMs
                val effectiveQuick = when {
                    !shouldRejectNow -> cached.card.quickActionLabel
                    delaySec > 0 -> cached.card.quickActionLabel ?: quickAcceptFallbackLabel
                    else -> null
                }
                return cached.card.copy(
                    decision = Decision.OUTSIDE_AREA,
                    zoneColorHex = null,
                    title = if (cached.userRejected) {
                        if (shouldRejectNow) "Recusada antes · recusando" else "Recusada antes"
                    } else {
                        cached.card.title
                    },
                    statusLabel = status,
                    priceText = incomingPriceText ?: cached.card.priceText,
                    autoHideMs = effHideMs,
                    stickyWhileOfferVisible = !shouldRejectNow,
                    isCheckingRoute = false,
                    destinationZoneName = null,
                    destinationZoneColorHex = null,
                    worseRouteBannerText = null,
                    voiceListening = false,
                    anchorMode = anchorMode,
                    quickActionLabel = effectiveQuick
                )
            }
            val cachedWorseTraffic = cached.trafficVerdict?.takeIf { !it.anyPinDoubtful && !it.passes }
            val isAutoAccept = !actionsPaused && cached.outcome == OfferCycleGuard.ActionOutcome.AUTO_ACCEPT
            val acceptDelaySec = if (isAutoAccept) FilterConfig.clampAutoActionDelaySeconds(autoAcceptDelaySeconds) else 0
            val baseCachedCard = cached.card.copy(
                statusLabel = if (isAutoAccept && acceptDelaySec > 0) {
                    AutoActionDelay.formatCountdownStatus("ACEITANDO", acceptDelaySec, AutoActionDelay.ActionKind.AUTO_ACCEPT)
                } else {
                    cached.card.statusLabel
                },
                priceText = incomingPriceText ?: cached.card.priceText,
                autoHideMs = if (isAutoAccept) AutoActionDelay.effectiveBannerHideMs(bannerHideMs, acceptDelaySec) else bannerHideMs,
                voiceListening = false,
                anchorMode = anchorMode,
                isCheckingRoute = false,
                zoneColorHex = if (cachedWorseTraffic != null) CardPalette.WORSE_ROUTE_HEX else cached.card.zoneColorHex,
                worseRouteBannerText = if (cachedWorseTraffic != null) {
                    cached.card.worseRouteBannerText ?: TrafficCheck.worseRouteBannerText(cachedWorseTraffic)
                } else {
                    cached.card.worseRouteBannerText
                }
            )
            return if (actionsPaused) {
                baseCachedCard.copy(statusLabel = "PAUSADO · SÓ LEITURA", stickyWhileOfferVisible = true)
            } else {
                baseCachedCard
            }
        }

        /**
         * Constrói o card de reprovação de rota/trânsito respeitando os 3 níveis (`reject` vs `decide`):
         * - `TRAFFIC_ACTION_REJECT`: Vermelho puro (`zoneColorHex = null`, `Decision.OUTSIDE_AREA`) + `RECUSANDO`.
         * - `TRAFFIC_ACTION_DECIDE`: Rubi-Vinho + Ouro (`CardPalette.WORSE_ROUTE_HEX`) + `VOCÊ DECIDE`.
         */
        internal fun buildTrafficRejectedCard(
            appSource: String,
            traffic: TrafficCheck.Verdict,
            priceText: String?,
            hourlyText: String?,
            secondaryMetrics: List<String>,
            fuelText: String?,
            profitText: String?,
            profitPositive: Boolean,
            baseChecklist: String,
            autoHideMs: Long,
            anchorMode: CardLayoutMetrics.AnchorMode,
            structured: StructuredRideData?,
            zoneWasUncertain: Boolean,
            quickAcceptLabel: String?,
            actionsPaused: Boolean,
            autoRejectEnabled: Boolean,
            autoRejectDelaySeconds: Int = 0,
            destinationZoneName: String? = null,
            destinationZoneColorHex: String? = null
        ): RideCardModel {
            val isTimeOnlyFail = (!traffic.routeFailed && traffic.timeFailed) || (!traffic.routeChecked && traffic.timeChecked)
            if (traffic.resolvedAction == FilterConfig.TRAFFIC_ACTION_REJECT) {
                val autoRejNow = !actionsPaused && autoRejectEnabled
                val delaySec = if (autoRejNow) FilterConfig.clampAutoActionDelaySeconds(autoRejectDelaySeconds) else 0
                val status = when {
                    actionsPaused -> "PAUSADO · SÓ LEITURA"
                    autoRejectEnabled -> AutoActionDelay.formatCountdownStatus("RECUSANDO", delaySec, AutoActionDelay.ActionKind.AUTO_REJECT)
                    else -> "RECUSA OFF"
                }
                val autoNote = if (isTimeOnlyFail) {
                    "✘ Trânsito pior que o permitido — recusando automaticamente"
                } else {
                    "✘ Rota real pior que o permitido — recusando automaticamente"
                }
                return RideCardModel(
                    decision = Decision.OUTSIDE_AREA,
                    appSource = appSource,
                    title = TrafficCheck.rejectedCardTitle(traffic.problems, traffic.source),
                    statusLabel = status,
                    priceText = priceText,
                    hourlyText = hourlyText,
                    secondaryMetrics = secondaryMetrics,
                    fuelText = fuelText,
                    profitText = profitText,
                    profitPositive = profitPositive,
                    checklist = "✘ ${traffic.summary()}\n$autoNote\n$baseChecklist",
                    zoneColorHex = null,
                    autoHideMs = if (autoRejNow) AutoActionDelay.effectiveBannerHideMs(autoHideMs, delaySec) else autoHideMs,
                    stickyWhileOfferVisible = !autoRejNow,
                    isCheckingRoute = false,
                    anchorMode = anchorMode,
                    quickActionLabel = if (autoRejNow && delaySec <= 0) null else quickAcceptLabel,
                    structured = structured
                )
            }
            val routeNote = if (zoneWasUncertain) {
                "⚠ Local incerto + rota real pior — você decide"
            } else {
                "✔ Critérios ok: não aceitei pela rota real — você decide"
            }
            return RideCardModel(
                decision = Decision.OUTSIDE_AREA,
                appSource = appSource,
                title = TrafficCheck.rejectedCardTitle(traffic.problems, traffic.source),
                statusLabel = if (isTimeOnlyFail) "TRÂNSITO PIOR · VOCÊ DECIDE" else "ROTA REAL PIOR · VOCÊ DECIDE",
                priceText = priceText,
                hourlyText = hourlyText,
                secondaryMetrics = secondaryMetrics,
                fuelText = fuelText,
                profitText = profitText,
                profitPositive = profitPositive,
                checklist = "✘ ${traffic.summary()}\n$routeNote\n$baseChecklist",
                zoneColorHex = CardPalette.WORSE_ROUTE_HEX,
                autoHideMs = autoHideMs,
                stickyWhileOfferVisible = true,
                isCheckingRoute = false,
                destinationZoneName = destinationZoneName,
                destinationZoneColorHex = destinationZoneColorHex,
                worseRouteBannerText = TrafficCheck.worseRouteBannerText(traffic),
                anchorMode = anchorMode,
                quickActionLabel = quickAcceptLabel,
                structured = structured
            )
        }

        /**
         * Item 6 (puro/testavel): quando `/v1/traffic` falha ou vence o prazo no caminho de auto-aceite,
         * converte a oferta em card PRETO OBSIDIANA manual ("ROTA SEM RESPOSTA · VOCÊ DECIDE") — nunca dispara auto-aceite.
         */
        internal fun buildAutoAcceptTrafficFallbackCard(
            baseCard: RideCardModel,
            noRespNote: String,
            quotaExceeded: Boolean,
            quickActionLabel: String?
        ): RideCardModel = baseCard.copy(
            decision = Decision.UNCERTAIN,
            zoneColorHex = CardPalette.NO_TRAFFIC_RESPONSE_HEX,
            title = if (quotaExceeded) "Limite de rotas — confira" else "Rota sem resposta — confira",
            statusLabel = if (quotaExceeded) "LIMITE DE ROTAS · VOCÊ DECIDE" else "ROTA SEM RESPOSTA · VOCÊ DECIDE",
            checklist = "$noRespNote\n✔ Critérios ok: não aceitei sem conferir a rota — você decide\n${baseCard.checklist}",
            stickyWhileOfferVisible = true,
            isCheckingRoute = false,
            worseRouteBannerText = null,
            quickActionLabel = quickActionLabel,
            structured = baseCard.structured?.let {
                RideCardBuilder.withPrependAlert(it, noRespNote, SlotState.WARN, "⚠")
            }
        )

        /**
         * Atualiza card manual apos consulta assincrona de rota retornar null (sem resposta/cota):
         * sai do estado cinza "conferindo" para PRETO OBSIDIANA (varredura Cinza -> Preto) com aviso de conferir no mapa.
         */
        internal fun buildManualTrafficNoResponseCard(
            baseCard: RideCardModel,
            noRespNote: String,
            quotaExceeded: Boolean,
            quickActionLabel: String?,
            voiceListening: Boolean
        ): RideCardModel = baseCard.copy(
            zoneColorHex = CardPalette.NO_TRAFFIC_RESPONSE_HEX,
            statusLabel = if (quotaExceeded) "LIMITE DE ROTAS · VOCÊ DECIDE" else "ROTA SEM RESPOSTA · VOCÊ DECIDE",
            checklist = "$noRespNote\n${baseCard.checklist}",
            stickyWhileOfferVisible = true,
            isCheckingRoute = false,
            worseRouteBannerText = null,
            quickActionLabel = quickActionLabel,
            voiceListening = voiceListening,
            structured = baseCard.structured?.let {
                RideCardBuilder.withPrependAlert(
                    it,
                    noRespNote,
                    if (quotaExceeded) SlotState.WARN else SlotState.INFO,
                    if (quotaExceeded) "⚠" else "🚦"
                )
            }
        )

        /**
         * Item 7 (puro/testavel): decide se uma nova janela de voz pode abrir para [fingerprint].
         * - Sempre respeita o bloqueio de 8 s apos um comando ja executado (`voiceHandledFingerprint`).
         * - Quando `forceRefresh = true` (ex.: card evoluiu de CINZA -> VERMELHO/LARANJA), ignora o dedup de 25 s.
         */
        internal fun shouldStartVoiceAttempt(
            fingerprint: String,
            nowMs: Long,
            voiceHandledFingerprint: String,
            voiceHandledAt: Long,
            lastVoiceAttemptFingerprint: String,
            lastVoiceAttemptAt: Long,
            forceRefresh: Boolean
        ): Boolean {
            if (fingerprint.isBlank()) return false
            if (voiceHandledFingerprint == fingerprint && nowMs - voiceHandledAt < VOICE_HANDLED_COOLDOWN_MS) return false
            if (!forceRefresh && lastVoiceAttemptFingerprint == fingerprint && nowMs - lastVoiceAttemptAt < VOICE_ATTEMPT_DEDUP_MS) {
                return false
            }
            return true
        }
        /** Validade do cache do transito para a mesma oferta (evita resultado velho se tocar de novo minutos depois). */
        private const val TRAFFIC_CACHE_TTL_MS = 25_000L
        /** Se o transito demorou isso ou mais, confere rapidamente se a mesma oferta ainda esta na tela antes de aceitar. */
        private const val SLOW_TRAFFIC_RECHECK_MS = 1_600L
        /** Prazo TOTAL da IA de endereco (conexao + resposta); vencido, decide com o texto lido no card. */
        private const val AI_RESCUE_BUDGET_MS = 2_500L
        /** Depois de uma falha/prazo vencido da IA, fica sem chamar por esse tempo (servidor fora ou lento). */
        private const val AI_RESCUE_BACKOFF_MS = 20_000L

        internal const val TAG = "UberFilter"

        /** true entre onServiceConnected e onDestroy: separa "ligado na Acessibilidade" de "rodando de verdade". */
        @Volatile
        var running: Boolean = false

        @Volatile
        private var offRequested: Boolean = false

        private var lastConfigSummary: Map<String, String> = emptyMap()
        private var lastLoggedForeground: String = ""
        private var lastScannerErrorLogAt: Long = 0L
        internal const val FAV_CHANNEL_ID = "uber_filter_favorites_alerts"
    }
}
