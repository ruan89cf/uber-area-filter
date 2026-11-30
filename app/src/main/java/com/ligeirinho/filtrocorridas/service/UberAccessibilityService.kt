package com.ligeirinho.filtrocorridas.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.ligeirinho.filtrocorridas.adb.AdbPairingReceiver
import com.ligeirinho.filtrocorridas.adb.StandaloneAdbBridge
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.driver.CaptureMode
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.BlockedMatcher
import com.ligeirinho.filtrocorridas.engine.QuickAcceptPrice
import com.ligeirinho.filtrocorridas.engine.ChainPlanner
import com.ligeirinho.filtrocorridas.engine.CounterOfferFlow
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.DriverPresence
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.DualRideCoordinator
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.engine.HeartPromptPolicy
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
import com.ligeirinho.filtrocorridas.overlay.OverlayManager
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.shizuku.ShizukuTapBridge
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.ui.FavoritesActivity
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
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

    internal val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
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
    internal var lastRejectOfferAttempts: Int = 0
    internal var lastRejectOfferAt: Long = 0L
    private var lastLoggedNodeOffer: String = ""
    internal var lastUberOfferSeenAt: Long = 0L
    private var lastOfferSeenAt: Long = 0L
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

    internal data class VisibleDriverState(
        val isMonitored: Boolean,
        val resolvedPkg: String,
        val preferredAppSource: String?,
        val uberWindowBounds: Rect?,
        val hasFullscreenNonDriverApp: Boolean
    )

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
        ledger = RideLedgerTracker(EarningsStore.get(applicationContext)) { log(it) }
        ledger.restoreOpenRides(System.currentTimeMillis())
        OffCountdownOverlay.hide(applicationContext, "filtro religado")
        // Religado (bloco rapido, app ou Configuracoes): volta para ON
        if (!configRepository.load().isEnabled) configRepository.setRunStateQuick(RunState.ON)
        FilterTileService.requestRefresh(applicationContext)
        evaluator = AreaEvaluator(applicationContext)
        // Reserva da AWS (pelo servidor) para rua/numero e POIs/BRTs que o mapa do celular nao acha
        evaluator.remoteGeocoder = { q, lat, lng ->
            withContext(Dispatchers.IO) {
                com.ligeirinho.filtrocorridas.account.AccountGate.geocode(applicationContext, q, lat, lng, 1500, mode = "address")
            }
        }
        evaluator.remotePoiGeocoder = { q, lat, lng ->
            withContext(Dispatchers.IO) {
                com.ligeirinho.filtrocorridas.account.AccountGate.geocode(applicationContext, q, lat, lng, 1500, mode = "poi")
            }
        }
        evaluator.remoteLog = { msg -> log(msg) }
        chainPlanner = ChainPlanner { address -> evaluator.pointOf(address, configRepository.load()) }
        overlayManager = OverlayManager(this)
        ShizukuTapBridge.init(applicationContext)
        ensureNotificationChannel()
        val mode = CaptureMode.from(configRepository.load())
        lastLoggedModeLabel = mode.label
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

    internal class CrashLogHandler(
        private val next: Thread.UncaughtExceptionHandler?,
        private val onCrash: (Thread, Throwable) -> Unit
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            onCrash(t, e)
            next?.uncaughtException(t, e)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val eventType = event?.eventType ?: return
        if (!::configRepository.isInitialized || offRequested) return
        val pkg = event.packageName?.toString()?.lowercase().orEmpty()
        val config = configRepository.load()
        val now = System.currentTimeMillis()

        // 1. Mudanca na lista global de janelas (captura instantaneamente pop-up da Uber em 2o plano / SYSTEM_ALERT_WINDOW)
        if (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            val state = resolveVisibleDriverState(config, applyAntiOscillationHold = true)
            if (state.preferredAppSource == "UBER" && state.uberWindowBounds != null) {
                lastUberEventAt = now
                lastUberBackgroundProbeUntil = maxOf(lastUberBackgroundProbeUntil, now + 6000L)
                if (config.debugMode && config.xrayDiagnosticEnabled && now - lastXrayWinEventAt > 4000L) {
                    lastXrayWinEventAt = now
                    log("[RAIO-X WIN-EVENT] ev=WINDOWS_CHANGED | ${buildWindowsXraySummary()}")
                }
            }
            if (state.isMonitored) {
                currentForegroundPkg = state.resolvedPkg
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

        // 2. Sinais da Uber (1o plano ou popup em 2o plano sobre launcher/WhatsApp/99): abre sonda silenciosa sem piscar o pill
        // Ignora notificacoes comuns (promocoes/resumo) para nao disparar 7s de OCR em segundo plano a toa.
        if (eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
            config.uberModuleEnabled && uberPkgKeywords.any { pkg.contains(it) }
        ) {
            lastUberEventAt = now
            lastUberBackgroundProbeUntil = maxOf(lastUberBackgroundProbeUntil, now + 7000L)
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
            val resolvedPkg = state.resolvedPkg.ifEmpty { pkg }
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
            val screenW = resources.displayMetrics.widthPixels
            val screenH = resources.displayMetrics.heightPixels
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

        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val minCardWindowHeight = (screenH * 0.18f).toInt()
        val fullscreenHeight = (screenH * 0.72f).toInt()
        val now = System.currentTimeMillis()
        val ownPkg = packageName.lowercase()

        var topUberRect: Rect? = null
        var topUberLayer = Int.MIN_VALUE
        var top99Pkg = ""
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
                    }
                } else if (config.debugMode && debugExtraPkgKeywords.any { wPkg.contains(it) } && rect.height() >= minCardWindowHeight) {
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
                    hasFullscreenNonDriverApp = false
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
            overlayManager.hideBanner()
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
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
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
                    maybeLogStatus(now, config, state.isMonitored)

                    if (config.isEnabled && (state.isMonitored || hasQuietUberProbe)) {
                        scanActiveScreen(
                            config = config,
                            visibleState = state,
                            quietProbeOnly = !state.isMonitored
                        )
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Erro no scanner", e)
                    val t = System.currentTimeMillis()
                    if (t - lastScannerErrorLogAt > 10_000L) {
                        lastScannerErrorLogAt = t
                        val where = e.stackTrace.take(4).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" }
                        log("⚠ ERRO no leitor: ${e.javaClass.simpleName}: ${e.message} @ $where")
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
        if (config.debugMode && debugExtraPkgKeywords.any { pkg.contains(it) }) return true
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
        val frameStartedAt = System.currentTimeMillis()
        val bitmap = captureScreenBitmap() ?: return
        val visionText: Text
        val width: Int
        val height: Int
        val ocrParsed: ParsedRideOffer?
        val pendingShotBytes: ByteArray?
        try {
            val recognized = recognizeText(bitmap)
            statFrames++
            statOcrMsTotal += System.currentTimeMillis() - frameStartedAt
            width = bitmap.width
            height = bitmap.height
            visionText = recognized ?: return

            // "Voce esta online/offline": o painel de Ganhos so conta horas com voce online
            if (!quietProbeOnly && visibleState.isMonitored) {
                val lines = visionText.textBlocks.flatMap { it.lines }.map { it.text }
                DriverPresence.detect(lines)?.let { online ->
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

            ocrParsed = AppCaptureRouter.parseActiveScreen(
                visionText = visionText,
                bitmap = bitmap,
                screenWidth = width,
                screenHeight = height,
                config = config,
                preferredAppSource = visibleState.preferredAppSource,
                uberWindowBounds = visibleState.uberWindowBounds
            )
            // Captura silenciosa do print EXATO do momento em que a corrida aparece (antes do banner/recusa)
            pendingShotBytes = if (
                ocrParsed != null &&
                ocrParsed.isRideOffer &&
                config.saveRideScreenshotsEnabled &&
                ocrParsed.fingerprint != lastFingerprint &&
                ocrParsed.fingerprint != lastSavedShotFingerprint
            ) {
                // Tamanho cheio (serve para conferir leituras erradas); a compressao roda fora da linha da tela.
                // O bitmap so e liberado no finally abaixo, depois que a compressao termina.
                withContext(Dispatchers.Default) { encodeRideScreenshotJpeg(bitmap) }
            } else {
                null
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        if (ocrParsed == null) {
            statUnmatched++
            val now = System.currentTimeMillis()
            if (heartPromptPolicy.onScreenParsed(null, now) == HeartPromptPolicy.Action.HIDE) {
                overlayManager.hideHeartPrompt()
            }
            if (!quietProbeOnly) advanceCounterOfferJob(now)
            if (now - lastOfferSeenAt > 1200L && overlayManager.hideStickyBannerIfShowing()) {
                resetActiveBannerOffer()
            } else if (activeBannerApp.isNotEmpty() && now - lastOfferSeenAt > 2500L) {
                resetActiveBannerOffer()
            }
            if (config.debugMode && now - lastUnmatchedDebugAt > 3500L) {
                val snippet = visionText.textBlocks.flatMap { it.lines }
                    .map { it.text.trim() }
                    .filter { it.isNotEmpty() }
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
                        log("[RAIO-X OCR-NAO-CASADO] ${buildOcrXrayLines(visionText, height)}")
                    }
                }
            }
            return
        }

        if (ocrParsed.isRideOffer) {
            // Remove imediatamente o aviso de Favoritar/Marcar erro para nao tampar o R$ da oferta no print/OCR
            heartPromptPolicy.onRideOfferSeen()
            overlayManager.hideHeartPrompt()
            val now = System.currentTimeMillis()
            lastOfferSeenAt = now
            lastMonitoredConfirmedAt = now
            if (ocrParsed.appSource == "UBER") {
                lastUberOfferSeenAt = now
                if (quietProbeOnly) {
                    lastUberBackgroundProbeUntil = maxOf(lastUberBackgroundProbeUntil, now + 5000L)
                }
            }
        } else {
            val now = System.currentTimeMillis()
            // Com outro app em tela cheia na frente (ex.: WhatsApp/YouTube) e so um banner flutuante da 99/Uber
            // (ex.: "14 corrida(s) nas opcoes de corridas"), textos do WhatsApp/prints nao podem disparar
            // transicoes de ciclo (EM_VIAGEM / AVALIACAO / CANCELADA / OCIOSO).
            if (visibleState.hasFullscreenNonDriverApp && !ocrParsed.isContinuePrompt) {
                if (heartPromptPolicy.onMonitoredAppLeft() == HeartPromptPolicy.Action.HIDE) {
                    overlayManager.hideHeartPrompt()
                }
                if (now - lastOfferSeenAt > 1200L && overlayManager.hideStickyBannerIfShowing()) {
                    resetActiveBannerOffer()
                }
                return
            }
            val offerClearlyGone = ocrParsed.isInActiveRide || ocrParsed.isIdleHomeScreen ||
                ocrParsed.isRatingScreen || ocrParsed.isCancelledScreen ||
                (now - lastOfferSeenAt > 1200L)
            if (offerClearlyGone && overlayManager.hideStickyBannerIfShowing()) {
                resetActiveBannerOffer()
            } else if (activeBannerApp.isNotEmpty() && now - lastOfferSeenAt > 2500L) {
                resetActiveBannerOffer()
            }
        }

        if (config.debugMode && ocrParsed.allTexts.isNotEmpty() && ocrParsed.isRideOffer) {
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
            attachUberAccessibilityNodes(ocrParsed, width, height, config.debugMode)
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
                log("[RAIO-X OCR-OFERTA] ${buildOcrXrayLines(visionText, height)}")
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
                        log("[RAIO-X OCR-CICLO] ${buildOcrXrayLines(visionText, height)}")
                    }
                }
            }
        }

        processParsedScreen(
            parsed = resolvedParsed,
            config = config,
            source = "OCR-${resolvedParsed.appSource}",
            pendingShotBytes = pendingShotBytes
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
        pendingShotBytes: ByteArray? = null
    ) {
        val now = System.currentTimeMillis()
        if (parsed.isInActiveRide) lastActiveRideScreenAt = now
        runCatching { ledger.onScreen(parsed, now) }.onFailure { log("[GANHOS] ⚠ erro no ciclo: ${it.message}") }

        dualCoordinator.onScreenObserved(parsed, config, now)?.let { evt ->
            log(evt.message)
            if (evt.unlocked) {
                lastActiveRideScreenAt = 0L
                lastFingerprint = ""
                lastSavedShotFingerprint = ""
            }
            syncFloatingPill(config, true)
        }
        // Fim ou cancelamento real da corrida: limpa imediatamente a flag de "em corrida"
        // (antes ficava presa 90s e impedia GPS + aceite automatico de retorno a Zona 1 logo apos finalizar!)
        if ((parsed.isRatingScreen || parsed.isCancelledScreen || parsed.isIdleHomeScreen) &&
            dualCoordinator.primaryRide == null && !ledger.hasOpenRide(parsed.appSource)
        ) {
            lastActiveRideScreenAt = 0L
        }

        // Ciclo de vida do aviso ❤️ Favoritar / 🐞 Marcar erro:
        // na tela de 5 estrelas abre 1x e some imediatamente assim que o motorista finaliza/sai da avaliacao
        if (!parsed.isRideOffer) {
            when (heartPromptPolicy.onScreenParsed(parsed, now)) {
                HeartPromptPolicy.Action.SHOW_RATING -> {
                    triggerHeartPrompt(parsed.ratingPassengerName, fromRating = true)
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

        // A) Janela "Varias solicitacoes seguidas recusadas" -> clicar IMEDIATAMENTE e sem atraso em "Continuar aceitando solicitacoes"
        if (parsed.isContinuePrompt && !parsed.isRideOffer && config.autoClickContinueEnabled) {
            if (now - lastContinueClickAt > 800L) {
                lastContinueClickAt = now
                val clicked = performNodeOrTap(parsed.continueNode, parsed.continueTapPoint)
                log("[$source] Auto-clique imediato em 'Continuar aceitando solicitacoes' (sucesso=$clicked)")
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

    private fun triggerHeartPrompt(passengerName: String?, fromRating: Boolean) {
        if (!fromRating) {
            heartPromptPolicy.onManualOpen()
        }
        val candidate = configRepository.getLastCandidateForFavorite()
        val summary = if (candidate != null) {
            "⏰ ${candidate.timeFormatted} • ${candidate.pickupAddress.take(22)} ➔ ${candidate.dropoffAddress.take(22)}"
        } else {
            val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            "⏰ Horário $nowTime • Salvar rota nos Favoritos"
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
            }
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

    private suspend fun handleOffer(
        parsed: ParsedRideOffer,
        rawConfig: FilterConfig,
        source: String,
        pendingShotBytes: ByteArray? = null
    ) {
        // PAUSA: avalia e mostra o card normalmente, mas nenhuma acao de aceitar/recusar.
        // Zonas desligadas: so recusa o que esta fora dos filtros; nunca aceita/negocia sozinho (ver forActions).
        val config = rawConfig.forActions()
        val now = System.currentTimeMillis()
        val isSameOffer = parsed.fingerprint == lastFingerprint
        val appActionAt = lastActionAtByApp[parsed.appSource] ?: 0L
        // Oferta da 99/Uber na tela: o botao flutuante some para nao cobrir os valores (volta quando ela sai)
        overlayManager.hideFloatingWhileOffer(3000L)
        if (isSameOffer) {
            overlayManager.renewStickyBanner()
            if (parsed.fingerprint == lastNegotiateOnlyFingerprint && now - lastEvaluatedAt < 3500L) return
            if (!config.autoRejectEnabled && now - lastEvaluatedAt < 3500L) return
        }
        // Oferta nova: ja abre a conexao com o servidor enquanto avalia (o transito responde mais rapido)
        if (!isSameOffer && config.trafficCheckEnabled && now - lastServerWarmAt > 60_000L) {
            lastServerWarmAt = now
            serviceScope.launch(Dispatchers.IO) { com.ligeirinho.filtrocorridas.account.ServerApi.warmUp() }
        }

        // GPS do motorista so vale para ofertas "em espera": em corrida, a distancia ate o embarque
        // pode ser contada a partir do destino atual (e nao de onde o carro esta agora).
        val driverFix = if (dualCoordinator.primaryRide == null && now - lastActiveRideScreenAt > 90_000L) {
            DriverLocationProvider.current(applicationContext)
        } else {
            null
        }
        val evalStartedAt = System.currentTimeMillis()
        // Negocia: mesmas regras, mas com o R$/h minimo da Negocia quando ele esta ligado
        val ruleConfig = if (parsed.isNegotiable) config.forNegotiation() else config
        val inActiveRide = dualCoordinator.primaryRide != null || now - lastActiveRideScreenAt <= 90_000L
        // Onde voce esta agora (mesmo em corrida): decide se a corrida tira voce da sua zona
        val herePoint = (driverFix ?: runCatching { DriverLocationProvider.current(applicationContext) }.logFailure("gps", "Ler a posição do celular").getOrNull())?.let { it.lat to it.lng }
        val result = evaluator.evaluate(parsed, ruleConfig, driverFix, inActiveRide, herePoint)
        val evalMs = System.currentTimeMillis() - evalStartedAt
        val conflict = dualCoordinator.evaluateOfferConflict(parsed, config)

        // Protecao contra deterioracao de 1 letra no OCR durante a MESMA oferta ja em tela
        // (ex.: 20/11 10:23 "Rua Srg. Paulo de Araujo" -> UNCERTAIN, 1s depois OCR leu "Rua Srq." e auto-recusou):
        // se o card ainda esta visivel para a mesma oferta com decisao nao-recusa e o frame seguinte virou
        // OUTSIDE_AREA so por falha de endereco (sem violacao de preco/nota/distancia/bloqueio), mantem a decisao anterior.
        val prevDecision = activeBannerDecision
        if (result.decision == Decision.OUTSIDE_AREA &&
            prevDecision != null &&
            prevDecision != Decision.OUTSIDE_AREA &&
            prevDecision != Decision.UNKNOWN_KEEP &&
            now - activeBannerShownAt <= 8_000L &&
            isSameActiveBannerOffer(parsed) &&
            isAddressOnlyOutsideReason(result.reason)
        ) {
            overlayManager.renewStickyBanner()
            log("[OCR-ESTABILIDADE] [$source] Mantive $prevDecision na mesma oferta: leitura seguinte deteriorou (${result.reason.take(90)})")
            return
        }

        val wantsAutoReject = result.decision == Decision.OUTSIDE_AREA ||
            (result.decision == Decision.UNCERTAIN && config.rejectUncertainLocation) ||
            conflict.action == DualRideCoordinator.ConflictAction.AUTO_REJECT_OTHER_APP

        if (isSameOffer) {
            overlayManager.renewStickyBanner()
            if (parsed.fingerprint == lastNegotiateOnlyFingerprint && now - lastEvaluatedAt < 3500L) return
            if (!wantsAutoReject || !config.autoRejectEnabled) {
                if (now - lastEvaluatedAt < 3500L) return
            } else {
                val cooldownMs = if (parsed.appSource == "UBER") 1200L else 2200L
                if (now - appActionAt < cooldownMs) return
            }
        }

        lastFingerprint = parsed.fingerprint
        lastEvaluatedAt = now
        val appTag = "[${parsed.appSource}]"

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
                        (if (stage == RideProgress.Stage.PICKUP) "indo buscar / esperando o passageiro" else "etapa não lida") +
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
        if (!isSameOffer) logRouteSample(parsed, config, driverFix, decided.decision.name)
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
        val profitLabel = fuelEstimate?.let { est ->
            if (config.useNetHourlyRate && netHrText != null) {
                est.profitText
            } else {
                listOfNotNull(est.profitText, est.netHourlyText).joinToString(" · ").ifEmpty { null }
            }
        }
        val secondaryList = listOf(kmFmt, totKmFmt, ratingFmt, stopsFmt).filter { it.isNotEmpty() }

        var savedShotPath = ""
        if (!isSameOffer && (!parsed.pickupAddress.isNullOrBlank() || !parsed.dropoffAddress.isNullOrBlank() || parsed.ridePrice != null)) {
            val timeShort = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            savedShotPath = if (pendingShotBytes != null && config.saveRideScreenshotsEnabled) {
                val targetPath = ConfigRepository.buildRideScreenshotPath(this, now)
                val written = withContext(Dispatchers.IO) {
                    ConfigRepository.saveRideScreenshotBytesToPath(targetPath, pendingShotBytes)
                }
                if (written) {
                    lastSavedShotFingerprint = parsed.fingerprint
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
                screenshotPath = savedShotPath
            )
            configRepository.addRideHistory(historyItem)
        }

        val checklist = decided.checklistText.ifBlank { decided.reason }
        val bannerHideMs = config.bannerAutoHideSeconds.coerceIn(1, 30) * 1000L
        val sameBannerOffer = isSameActiveBannerOffer(parsed)

        // ---- "Aceitar se tocar de novo": corrida que voce liberou no botao do card ----
        val signature = OfferSignature.of(parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress)
        acceptOverrides.removeAll { it.until < now }
        val override = signature?.let { s -> acceptOverrides.firstOrNull { it.sig.matches(s) } }

        val blockedByConflict = conflictAction == DualRideCoordinator.ConflictAction.BLOCK_AUTO_ACCEPT_ONLY
        // Negocia que passa nas regras pelo valor do passageiro e aceita como corrida normal
        // Sem o valor da corrida lido nao da para conferir R$/km e R$/h: mostra o card e voce decide
        val willAutoAccept = parsed.ridePrice != null && conflictAction != DualRideCoordinator.ConflictAction.AUTO_REJECT_OTHER_APP && when (decided.decision) {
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
            val model = if (rawConfig.actionsPaused) {
                cardModel.copy(statusLabel = "PAUSADO · SÓ LEITURA", stickyWhileOfferVisible = true)
            } else {
                cardModel
            }
            if (sameBannerOffer) {
                if (overlayManager.isBannerVisible() && (model.stickyWhileOfferVisible || (now - activeBannerShownAt) < bannerHideMs)) {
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

        // Foto da corrida JUNTO com o card do filtro (para comparar o que o app decidiu com a oferta real)
        fun scheduleShotWithCard(statusText: String) {
            val path = savedShotPath
            if (path.isEmpty() || !config.showRideInfoBannerEnabled) return
            val caption = "Filtro: $statusText · " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
            overlayManager.captureRideCardBitmap { card ->
                if (card != null) {
                    serviceScope.launch(Dispatchers.IO) { composeShotWithCard(path, card, caption) }
                }
            }
        }

        if (override != null) {
            val activeConflictRide = conflict.activeRide
            val overrideBlockedByOtherApp = conflictAction == DualRideCoordinator.ConflictAction.AUTO_REJECT_OTHER_APP || blockedByConflict
            val priceCheck = QuickAcceptPrice.check(override.price, parsed.ridePrice)
            val priceDropped = priceCheck == QuickAcceptPrice.Check.DROPPED
            val priceUnread = priceCheck == QuickAcceptPrice.Check.UNREAD
            val overrideManualOnly = rawConfig.actionsPaused || overrideBlockedByOtherApp || priceDropped || priceUnread
            val oldPriceFmt = override.price?.let { String.format(PT_BR, "R$ %.2f", it) }.orEmpty()
            maybeShowBanner(
                RideCardModel(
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
                    stickyWhileOfferVisible = overrideManualOnly
                )
            )
            scheduleShotWithCard(if (overrideBlockedByOtherApp) "LIBERADA · EM VIAGEM" else "LIBERADA POR VOCÊ")
            if (rawConfig.actionsPaused) {
                log("[LIBERADA] $appTag A corrida que você liberou tocou de novo, mas o filtro está em PAUSA: mantive a liberação e só mostrei o card")
                return
            }
            if (priceDropped || priceUnread) {
                log("[LIBERADA] $appTag A corrida que você liberou tocou de novo " +
                    (if (priceDropped) "MAIS BARATA ($oldPriceFmt → $priceFmt)" else "sem valor lido") +
                    ": não aceitei sozinho, mostrei o card ↓ (a liberação continua valendo para o valor antigo)")
                return
            }
            if (overrideBlockedByOtherApp) {
                log("[LIBERADA] $appTag A corrida que você liberou tocou de novo, mas há corrida ativa na ${activeConflictRide?.appSource}: bloqueei duplo aceite e mantive o card")
                return
            }
            acceptOverrides.remove(override)
            lastActionAt = now
            lastActionAtByApp[parsed.appSource] = now
            if (config.humanDelayEnabled) delay(Random.nextLong(280L, 520L))
            if (!isOfferAppStillSafeToTap(config, parsed.appSource)) {
                log("[LIBERADA] $appTag aceite cancelado: janela mudou durante o atraso")
                return
            }
            val accepted = performAcceptForOffer(parsed)
            log("[LIBERADA] $appTag A corrida que você liberou tocou de novo: aceite disparado (sucesso=$accepted) • regras diziam: ${decided.reason}")
            if (accepted) registerAccepted(parsed, config, priceFmt, now)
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
            val status = if (config.autoRejectEnabled) "RECUSANDO CONFLITO" else "BLOQUEADO"
            maybeShowBanner(
                RideCardModel(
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
                    autoHideMs = bannerHideMs,
                    stickyWhileOfferVisible = !config.autoRejectEnabled
                )
            )
            scheduleShotWithCard(status)
            if (config.autoRejectEnabled) {
                ledger.onAutoRejected(parsed, "Conflito em corrida", now)
                executeSurgicalReject(parsed, config, appTag, now)
            }
            return
        }

        // Pintura por zona: card com a cor da zona de destino (so corridas aceitaveis/retorno/entre zonas; vermelho/laranja nunca mudam)
        val dropoffZone = decided.dropoffZoneId?.let { id -> config.mapZones.firstOrNull { it.id == id } }
        val zoneColorHex = if (config.zoneCardColorsEnabled) {
            dropoffZone?.cardColorHex?.takeIf { it.isNotBlank() }
        } else {
            null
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

        suspend fun showTrafficRejectedCard(traffic: TrafficCheck.Verdict, baseChecklist: String) {
            val status = if (config.autoRejectEnabled) "RECUSANDO" else "RECUSA OFF"
            val trafficHourlyText = traffic.netHourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h líq." }
                ?: traffic.hourlyNow?.let { "R$ ${FuelCalculator.hourlyAmount(it)}/h" }
                ?: hrFmt.ifEmpty { null }
            val redCard = RideCardModel(
                decision = Decision.OUTSIDE_AREA,
                appSource = parsed.appSource,
                title = if (traffic.problems.any { it.startsWith("Busca real") }) "Rota real pior que a da 99" else "Trânsito pesado agora",
                statusLabel = status,
                priceText = priceFmt.ifEmpty { null },
                hourlyText = trafficHourlyText,
                secondaryMetrics = secondaryList,
                fuelText = fuelEstimate?.costText,
                profitText = profitLabel,
                profitPositive = (fuelEstimate?.netProfit ?: 1.0) > 0.0,
                // Deixa claro que a ZONA estava certa: recusou so pela rota real / transito
                checklist = "✘ ${traffic.summary()}\n✔ Zona ok: recusei só pela rota real\n$baseChecklist",
                autoHideMs = bannerHideMs,
                stickyWhileOfferVisible = !config.autoRejectEnabled
            )
            // Recusa igual as outras, mas com o botao "Aceitar se tocar de novo" (so 99)
            if (config.showRideInfoBannerEnabled) {
                if (signature != null && parsed.appSource == "99") {
                    overlayManager.showRideCard(redCard.copy(quickActionLabel = QUICK_ACCEPT_LABEL)) { onQuickAcceptTapped(parsed, signature) }
                } else {
                    overlayManager.showRideCard(redCard, null)
                }
            }
            scheduleShotWithCard("TRÂNSITO")
            log("[TRANSITO] $appTag ${traffic.summary()}: abaixo das suas regras, não aceitei")
            if (config.autoRejectEnabled) {
                ledger.onAutoRejected(parsed, "Trânsito: ${traffic.summary()}", now)
                executeSurgicalReject(parsed, config, appTag, now)
            }
        }

        // 21/11: parecia passarela, mas o ponto do embarque no mapa nao confere com a 99 (endereco caiu errado?).
        // Nao aceita nem recusa sozinho: mostra o card e voce decide.
        fun showDoubtfulPickupCard(traffic: TrafficCheck.Verdict, baseCard: RideCardModel) {
            log("[TRANSITO] $appTag ${traffic.doubtfulLine()}: não aceitei nem recusei, você decide")
            if (!config.showRideInfoBannerEnabled) return
            val card = baseCard.copy(
                statusLabel = "EMBARQUE DUVIDOSO · VOCÊ DECIDE",
                checklist = "${traffic.doubtfulLine()}\n${baseCard.checklist}",
                stickyWhileOfferVisible = true
            )
            if (signature != null && parsed.appSource == "99") {
                overlayManager.showRideCard(card.copy(quickActionLabel = QUICK_ACCEPT_LABEL)) { onQuickAcceptTapped(parsed, signature) }
            } else {
                overlayManager.showRideCard(card, null)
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
            val willCheckNegTraffic = sendNow && TrafficCheck.shouldCheck(parsed, ruleConfig)
            val baseAsk = runningJob?.confirmedValue ?: negotiation.typedValue
            val askText = String.format(br, "%.2f", baseAsk)
            val negCardDecision = when (negotiateAtMinDecision) {
                Decision.RETURN_TO_AREA -> Decision.RETURN_TO_AREA
                Decision.INTER_ZONE -> Decision.INTER_ZONE
                else -> Decision.UNCERTAIN
            }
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
                stickyWhileOfferVisible = !sending && !alreadySent
            )
            maybeShowBanner(
                if (willCheckNegTraffic) negCard.copy(
                    zoneColorHex = TRAFFIC_CHECKING_HEX,
                    statusLabel = "CONFERINDO TRÂNSITO",
                    checklist = "🚦 Conferindo o trânsito antes de negociar…\n${negCard.checklist}"
                ) else negCard
            )
            scheduleShotWithCard(if (sending || alreadySent) "NEGOCIANDO" else "VOCÊ NEGOCIA")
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
                val traffic = checkTrafficBeforeAccept(parsed, ruleConfig, driverFix)
                if (traffic != null && traffic.pickupPinDoubtful) {
                    log("[NEGOCIA] $appTag embarque duvidoso no mapa: não enviei a contraproposta, você decide")
                    if (overlayManager.isBannerVisible()) {
                        overlayManager.updateRideCardContent(
                            negCard.copy(statusLabel = "EMBARQUE DUVIDOSO · VOCÊ DECIDE", checklist = "${traffic.doubtfulLine()}\n${negCard.checklist}")
                        )
                    }
                    return
                }
                if (traffic != null) {
                    val hasPickupDetour = traffic.problems.any { it.startsWith("Busca real") }
                    val adjusted = if (hasPickupDetour) null else NegotiationAdvisor.advise(traffic.offerNow, ruleConfig)
                    if (hasPickupDetour || adjusted == null || !adjusted.withinReach) {
                        showTrafficRejectedCard(traffic, checklist)
                        return
                    }
                    effectiveNeg = adjusted
                    val adjAskText = String.format(br, "%.2f", effectiveNeg.typedValue)
                    if (overlayManager.isBannerVisible()) {
                        overlayManager.updateRideCardContent(
                            negCard.copy(
                                title = "Negocie: pedindo $adjAskText",
                                checklist = ("🚦 ${traffic.okSummary()}" + "\n" +
                                    (NegotiationAdvisor.sendingLines(effectiveNeg, effectiveNeg.typedValue, false) + checklist).joinToString("\n"))
                            )
                        )
                    }
                }
            }
            val finalAskText = String.format(br, "%.2f", effectiveNeg.typedValue)
            lastActionAt = now
            lastActionAtByApp[parsed.appSource] = now
            if (config.humanDelayEnabled) delay(Random.nextLong(280L, 520L))
            if (!isOfferAppStillSafeToTap(config, parsed.appSource)) {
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

        when (decided.decision) {
            Decision.INSIDE_AREA, Decision.INTER_ZONE -> {
                val isInter = decided.decision == Decision.INTER_ZONE
                val isOutAndBack = isInter && decided.reason.contains("Ida e volta", ignoreCase = true)
                val active = conflict.activeRide
                val activeDest = active?.dropoffAddress?.ifBlank { active.pickupAddress }.orEmpty()
                val interZoneAutoOn = config.canAutoAcceptInterZone(decided.dropoffZoneId)
                val autoOn = (if (isInter) interZoneAutoOn else config.autoAcceptInsideArea) && parsed.ridePrice != null
                if (parsed.ridePrice == null && (if (isInter) interZoneAutoOn else config.autoAcceptInsideArea)) {
                    log("[OCR-${parsed.appSource}] Valor da corrida não lido: não aceitei sozinho (sem R$ não dá para conferir R$/km e R$/h)")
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
                val statusText = when {
                    blockedByConflict -> if (chainPlan != null) "VOCÊ DECIDE" else "DUPLO ACEITE BLOQUEADO"
                    autoOn -> "ACEITANDO"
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
                    autoHideMs = bannerHideMs,
                    stickyWhileOfferVisible = cardIsSticky
                )
                // Vai conferir o transito antes de aceitar: o card nasce CINZA ("conferindo") e so depois
                // fica na cor da zona (ok) ou vermelho (transito pesado)
                val willCheckTraffic = !blockedByConflict && autoOn && TrafficCheck.shouldCheck(parsed, ruleConfig)
                maybeShowBanner(
                    if (willCheckTraffic) insideCard.copy(
                        zoneColorHex = TRAFFIC_CHECKING_HEX,
                        statusLabel = "CONFERINDO TRÂNSITO",
                        checklist = "🚦 Conferindo o trânsito agora…\n${insideCard.checklist}"
                    ) else insideCard
                )
                scheduleShotWithCard(statusText)

                val lastAcceptAt = lastActionAtByApp[parsed.appSource] ?: 0L
                val label = if (isInter) "Auto-aceitar entre zonas" else "Auto-aceitar"
                if (isInter && !autoOn && TrafficCheck.shouldCheck(parsed, ruleConfig)) {
                    // Entre zonas (voce decide): confere a rota real e mostra no card se a 99 errou (passarela, volta, transito)
                    serviceScope.launch {
                        val v = checkTrafficBeforeAccept(parsed, ruleConfig, driverFix) ?: return@launch
                        if (parsed.fingerprint != lastFingerprint || !overlayManager.isBannerVisible()) return@launch
                        val line = if (v.pickupPinDoubtful) v.doubtfulLine() else if (v.passes) "🚦 ${v.okSummary()}" else "✘ ${v.summary()}"
                        overlayManager.updateRideCardContent(
                            insideCard.copy(
                                checklist = "$line\n${insideCard.checklist}",
                                // Mantem a cor da zona de destino (voce decide): so a linha avisa que a rota real e pior
                                statusLabel = if (v.passes) insideCard.statusLabel else "ROTA REAL PIOR · VOCÊ DECIDE",
                                quickActionLabel = quickLabel
                            )
                        )
                    }
                }
                if (blockedByConflict) {
                    log("🔒 $label bloqueado $appTag: em corrida no app ${active?.appSource} (Dest: $activeDest)${chainWaitNote?.let { " • $it" } ?: ""}")
                } else if (autoOn && now - lastAcceptAt > 1200L) {
                    lastActionAt = now
                    lastActionAtByApp[parsed.appSource] = now
                    // Ultimo criterio: o transito de agora. Em encaixe, parte do destino da corrida atual.
                    val trafficOffer = chainPlan?.adjusted ?: parsed
                    val trafficTried = TrafficCheck.shouldCheck(trafficOffer, ruleConfig)
                    val trafficStartedAt = System.currentTimeMillis()
                    val traffic = checkTrafficBeforeAccept(trafficOffer, ruleConfig, driverFix, chainPlan?.originPoint)
                    val trafficElapsedMs = System.currentTimeMillis() - trafficStartedAt
                    if (trafficTried && (traffic == null || traffic.passes) && overlayManager.isBannerVisible()) {
                        // Volta para a cor da zona com o resultado (ok ou sem resposta) antes do aceite
                        val line = traffic?.let { "🚦 ${it.okSummary()}" } ?: "🚦 Trânsito sem resposta: segui a 99"
                        overlayManager.updateRideCardContent(insideCard.copy(checklist = "$line\n${insideCard.checklist}"))
                    }
                    if (traffic != null && traffic.pickupPinDoubtful) {
                        showDoubtfulPickupCard(traffic, insideCard)
                        return
                    }
                    if (traffic != null && !traffic.passes) {
                        showTrafficRejectedCard(traffic, finalChecklist)
                        return
                    }
                    if (config.humanDelayEnabled) {
                        delay(Random.nextLong(280L, 520L))
                    }
                    if (!isOfferAppStillSafeToTap(config, parsed.appSource)) {
                        log("$label $appTag cancelado: janela mudou durante o atraso (protecao contra toque errado)")
                    } else if (trafficTried && trafficElapsedMs >= SLOW_TRAFFIC_RECHECK_MS && !isSameOfferStillOnScreen(parsed, config)) {
                        log("$label $appTag cancelado: a oferta saiu ou mudou na tela durante os ${trafficElapsedMs}ms do trânsito")
                    } else {
                        val accepted = performAcceptForOffer(parsed)
                        log("$label $appTag disparado em ${parsed.acceptTapPoint} (sucesso=$accepted)${if (chainPlan != null) " • ENCAIXE após ${chainPlan.activeApp}" else ""}")
                        if (accepted) registerAccepted(parsed, config, priceFmt, now)
                    }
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
                    stickyWhileOfferVisible = true
                )
                maybeShowBanner(returnCard)
                scheduleShotWithCard("RETORNO")
                if (TrafficCheck.shouldCheck(parsed, ruleConfig)) {
                    // Retorno p/ Zona 2+ (voce decide): confere a rota real em paralelo e avisa se houver passarela/transito
                    serviceScope.launch {
                        val v = checkTrafficBeforeAccept(parsed, ruleConfig, driverFix) ?: return@launch
                        if (parsed.fingerprint != lastFingerprint || !overlayManager.isBannerVisible()) return@launch
                        val line = if (v.pickupPinDoubtful) v.doubtfulLine() else if (v.passes) "🚦 ${v.okSummary()}" else "✘ ${v.summary()}"
                        overlayManager.updateRideCardContent(
                            returnCard.copy(
                                checklist = "$line\n${returnCard.checklist}",
                                statusLabel = if (v.passes) returnCard.statusLabel else "ROTA REAL PIOR · VOCÊ DECIDE",
                                quickActionLabel = quickLabel
                            )
                        )
                    }
                }
            }

            Decision.OUTSIDE_AREA -> {
                val status = if (config.autoRejectEnabled) "RECUSANDO" else "RECUSA OFF"
                maybeShowBanner(
                    RideCardModel(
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
                        autoHideMs = bannerHideMs,
                        stickyWhileOfferVisible = !config.autoRejectEnabled
                    )
                )
                scheduleShotWithCard(status)
                if (config.autoRejectEnabled) {
                    ledger.onAutoRejected(parsed, decided.reason, now)
                    executeSurgicalReject(parsed, config, appTag, now)
                }
            }

            Decision.UNCERTAIN -> {
                // Local incerto: NUNCA aceita sozinho. Recusa automatica so se voce ativou "Na dúvida, recusar".
                val rejectNow = config.rejectUncertainLocation && config.autoRejectEnabled
                val status = if (rejectNow) "RECUSANDO (DÚVIDA)" else "VOCÊ DECIDE"
                maybeShowBanner(
                    RideCardModel(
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
                        autoHideMs = bannerHideMs,
                        stickyWhileOfferVisible = !rejectNow
                    )
                )
                scheduleShotWithCard(status)
                if (rejectNow) {
                    ledger.onAutoRejected(parsed, decided.reason, now)
                    executeSurgicalReject(parsed, config, appTag, now)
                } else {
                    log("⚠ $appTag Local incerto: auto-aceite NAO disparado (${decided.reason})")
                }
            }

            Decision.UNKNOWN_KEEP -> {
                // Nao exibe o banner cinza "AGUARDANDO LEITURA" para nao poluir a tela (aguarda proximo frame OCR)
            }
        }
    }

    /**
     * Apos espera lenta do transito (>= 1,6 s), confirma rapidamente se a MESMA oferta ainda esta na tela
     * antes de tocar em Aceitar (evita aceitar outra corrida que entrou no lugar durante o atraso do 4G).
     */
    private suspend fun isSameOfferStillOnScreen(parsed: ParsedRideOffer, config: FilterConfig): Boolean {
        val bitmap = captureScreenBitmap() ?: return true
        return try {
            val visionText = recognizeText(bitmap) ?: return true
            val state = resolveVisibleDriverState(config, applyAntiOscillationHold = true)
            val fresh = AppCaptureRouter.parseActiveScreen(
                visionText = visionText,
                bitmap = bitmap,
                screenWidth = bitmap.width,
                screenHeight = bitmap.height,
                config = config,
                preferredAppSource = state.preferredAppSource,
                uberWindowBounds = state.uberWindowBounds
            ) ?: return false
            if (!fresh.isRideOffer || fresh.appSource != parsed.appSource) return false
            if (fresh.fingerprint == parsed.fingerprint) return true
            val sigA = OfferSignature.of(parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress)
            val sigB = OfferSignature.of(fresh.appSource, fresh.pickupAddress, fresh.dropoffAddress)
            sigA != null && sigB != null && sigA.matches(sigB)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.failure("oferta:conferir", "Conferir se a oferta ainda está na tela", e)
            true
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    internal fun fmtBr(v: Double): String = String.format(PT_BR, "%.2f", v)

    private var lastLicenseRefreshTryAt = 0L
    private var lastLicenseBlockedLogAt = 0L
    private var lastLicenseCardAt = 0L

    /**
     * Licenca assinada pelo servidor: valida, deste celular, dentro do prazo. Renova sozinha em segundo plano
     * (no maximo a cada 5 min). Sem licenca: nao le a tela e avisa (no card) para abrir o app.
     */
    private fun licenseAllowsWork(): Boolean {
        val now = System.currentTimeMillis()
        val ctx = applicationContext
        if (com.ligeirinho.filtrocorridas.account.AccountGate.needsRefresh(ctx) && now - lastLicenseRefreshTryAt > 5 * 60_000L) {
            lastLicenseRefreshTryAt = now
            serviceScope.launch(Dispatchers.IO) {
                val st = com.ligeirinho.filtrocorridas.account.AccountGate.refresh(ctx)
                log("[CONTA] Licença conferida no servidor: ${st?.status ?: "sem resposta"}${st?.message?.let { " ($it)" } ?: ""}")
            }
        }
        // A cada hora: manda para a conta os registros, ganhos e zonas que mudaram (fica na AWS)
        if (now - lastAccountSyncAt > 60 * 60_000L) {
            lastAccountSyncAt = now
            com.ligeirinho.filtrocorridas.account.SyncManager.syncInBackground(ctx)
        }
        if (com.ligeirinho.filtrocorridas.account.AccountGate.isLicensed(ctx)) return true
        if (now - lastLicenseBlockedLogAt > 10 * 60_000L) {
            lastLicenseBlockedLogAt = now
            log("[CONTA] Sem licença válida (login, plano ou internet): leitor de tela parado")
        }
        if (now - lastLicenseCardAt > 60_000L) {
            lastLicenseCardAt = now
            val accState = com.ligeirinho.filtrocorridas.account.AccountGate.state(ctx)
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
    private val TRAFFIC_CHECKING_HEX = "#64748B"

    private var lastTrafficFingerprint = ""
    private var lastTrafficConfigKey = ""
    private var lastTrafficAt = 0L
    private var lastTrafficVerdict: TrafficCheck.Verdict? = null

    /**
     * Tempo com o transito de agora (Google Routes) para a corrida que o app vai aceitar.
     * Devolve null quando nao deu para consultar (sem chave, sem GPS, sem internet, demorou mais de 2,5 s):
     * nesse caso o aceite segue pela estimativa da 99, como sempre.
     */
    private suspend fun checkTrafficBeforeAccept(
        parsed: ParsedRideOffer,
        config: FilterConfig,
        evalFix: DriverFix?,
        originOverride: Pair<Double, Double>? = null
    ): TrafficCheck.Verdict? {
        if (!TrafficCheck.shouldCheck(parsed, config)) return null
        val nowCheck = System.currentTimeMillis()
        val cfgKey = "${config.trafficVehicle}|${config.effectiveMinHourlyRate(parsed.appSource)}|${config.minPricePerKm}|${config.filterByPricePerKmEnabled}|${config.filterByPickupDistEnabled}|${config.maxPickupDistanceKm}|${config.useNetHourlyRate}|${originOverride != null}"
        if (parsed.fingerprint.isNotBlank() &&
            parsed.fingerprint == lastTrafficFingerprint &&
            cfgKey == lastTrafficConfigKey &&
            lastTrafficVerdict != null &&
            nowCheck - lastTrafficAt < TRAFFIC_CACHE_TTL_MS
        ) {
            return lastTrafficVerdict
        }
        val startedAt = System.currentTimeMillis()
        var why = "internet lenta"
        val verdict = withTimeoutOrNull(TRAFFIC_BUDGET_MS) {
            val me = originOverride ?: run {
                val fix = evalFix ?: runCatching { DriverLocationProvider.current(applicationContext) }.logFailure("gps", "Ler a posição do celular").getOrNull()
                fix?.let { it.lat to it.lng }
            } ?: run { why = "sem GPS"; return@withTimeoutOrNull null }
            val pickCandidates = parsed.pickupAddress?.let { a -> suspendRunCatching { evaluator.pointCandidatesOf(a, config) }.logFailure("motor:ponto", "Achar endereço da oferta no mapa").getOrNull() }.orEmpty()
            val pick = pickCandidates.firstOrNull()
                ?: run { why = "não achei o embarque no mapa"; return@withTimeoutOrNull null }
            val drop = parsed.dropoffAddress?.let { a -> suspendRunCatching { evaluator.pointOf(a, config) }.logFailure("motor:ponto", "Achar endereço da oferta no mapa").getOrNull() }
                ?: run { why = "não achei o destino no mapa"; return@withTimeoutOrNull null }
            fun straightKm(p: Pair<Double, Double>) = AreaEvaluator.haversineKm(me.first, me.second, p.first, p.second)
            // Roda a parte: se a internet travar, o prazo vence e o aceite segue sem esperar a conexao
            suspend fun routeFor(p: Pair<Double, Double>): TrafficCheck.Route? = serviceScope.async(Dispatchers.IO) {
                // Sempre pelo nosso servidor (so quem tem conta usa; a chave do mapa fica so la)
                com.ligeirinho.filtrocorridas.account.AccountGate.trafficRoute(
                    applicationContext, me, p, drop, TRAFFIC_BUDGET_MS.toInt(), car = config.trafficVehicle == "car"
                )
            }.await()
            val route = routeFor(pick) ?: run { why = "servidor não respondeu"; return@withTimeoutOrNull null }
            // Km reais de cada trecho: pega passarela / volta para atravessar que a 99 nao conta
            val first = TrafficCheck.judge(parsed, route.minutes, config, route.pickupKm, route.rideKm, straightKm(pick))
            if (!first.pickupPinDoubtful) return@withTimeoutOrNull first
            // 21/11: parecia passarela, mas o ponto do embarque nao confere com a 99. Tenta outro ponto do mesmo
            // endereco que confira (so nesse caso raro) e refaz a rota uma vez.
            val said = parsed.pickupDistanceKm ?: return@withTimeoutOrNull first
            val alt = pickCandidates.drop(1).firstOrNull { c ->
                TrafficCheck.pickupPinMatches(straightKm(c), said) &&
                    AreaEvaluator.haversineKm(c.first, c.second, pick.first, pick.second) > 0.15
            }
            if (alt == null) {
                log("[TRANSITO] [${parsed.appSource}] embarque duvidoso: ponto do mapa a ${String.format(Locale.US, "%.1f", straightKm(pick))} km em linha reta, a 99 diz ${String.format(Locale.US, "%.1f", said)} km; sem outro ponto")
                return@withTimeoutOrNull first
            }
            val route2 = routeFor(alt) ?: return@withTimeoutOrNull first
            val second = TrafficCheck.judge(parsed, route2.minutes, config, route2.pickupKm, route2.rideKm, straightKm(alt))
            log("[TRANSITO] [${parsed.appSource}] embarque duvidoso: troquei o ponto do mapa e refiz a rota (busca real ${String.format(Locale.US, "%.1f", route2.pickupKm ?: -1.0)} km)")
            second
        }
        val ms = System.currentTimeMillis() - startedAt
        // So guarda no cache respostas validas (falha de GPS/rede nao fica presa!) e com validade de 25 s
        if (verdict != null) {
            lastTrafficFingerprint = parsed.fingerprint
            lastTrafficConfigKey = cfgKey
            lastTrafficAt = System.currentTimeMillis()
            lastTrafficVerdict = verdict
        }
        if (verdict == null) {
            log("[TRANSITO] [${parsed.appSource}] sem resposta em ${ms} ms ($why): segui a estimativa da 99")
        } else {
            log("[TRANSITO] [${parsed.appSource}] ${verdict.summary()} em ${ms} ms • ${if (verdict.passes) "passa" else "NÃO passa"} nas regras")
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
    private fun registerAccepted(parsed: ParsedRideOffer, config: FilterConfig, priceFmt: String, now: Long) {
        val alreadyInActive = dualCoordinator.primaryRide != null || (now - lastActiveRideScreenAt <= 15_000L)
        ledger.onAccepted(parsed, now, alreadyInActiveRide = alreadyInActive)
        dualCoordinator.onRideAccepted(parsed, config, priceFmt, now)?.let { evt ->
            log(evt.message)
            syncFloatingPill(config, true)
        }
    }

    /**
     * Botao do card "Aceitar se tocar de novo":
     *  - se a oferta ainda esta na tela (ninguem recusou), aceita agora;
     *  - senao, guarda a corrida por 20 min: se ela tocar de novo, o app aceita sozinho.
     */
    private fun onQuickAcceptTapped(parsed: ParsedRideOffer, signature: OfferSignature) {
        serviceScope.launch {
            val now = System.currentTimeMillis()
            val cfg = configRepository.load()
            val stillOnScreen = lastFingerprint == parsed.fingerprint &&
                now - lastOfferSeenAt < 2500L &&
                lastRejectOfferFingerprint != parsed.fingerprint
            if (stillOnScreen && isOfferAppStillSafeToTap(cfg, parsed.appSource)) {
                val ok = performAcceptForOffer(parsed)
                log("[LIBERADA] Botão do card: oferta ainda na tela, aceite disparado (sucesso=$ok) • ${parsed.pickupAddress} → ${parsed.dropoffAddress}")
                if (ok) {
                    registerAccepted(parsed, cfg, parsed.ridePrice?.let { String.format(PT_BR, "R$ %.2f", it) } ?: "", now)
                    overlayManager.confirmQuickAction("✓ Aceita")
                    return@launch
                }
            }
            acceptOverrides.removeAll { it.sig.matches(signature) }
            acceptOverrides.add(AcceptOverride(signature, now + QUICK_ACCEPT_WINDOW_MS, parsed.ridePrice))
            log(
                "[LIBERADA] Você liberou esta corrida: se ela tocar de novo nos próximos ${QUICK_ACCEPT_WINDOW_MS / 60_000} min, " +
                    "o app aceita sozinho • ${parsed.appSource}: ${parsed.pickupAddress} → ${parsed.dropoffAddress}"
            )
            overlayManager.confirmQuickAction("✓ Validada: aceito se tocar de novo")
        }
    }

    internal val composeShotLock = Any()

    private fun resetActiveBannerOffer() {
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
        return addressesFuzzyMatch(activeBannerPickup, p) && addressesFuzzyMatch(activeBannerDropoff, d)
    }

    private fun addressesFuzzyMatch(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return true
        val na = com.ligeirinho.filtrocorridas.engine.TextNormalizer.normalize(a)
        val nb = com.ligeirinho.filtrocorridas.engine.TextNormalizer.normalize(b)
        val prefixLen = minOf(12, na.length, nb.length)
        if (prefixLen >= 6 && (nb.contains(na.take(prefixLen)) || na.contains(nb.take(prefixLen)))) return true
        val cmpLen = minOf(24, na.length, nb.length)
        return cmpLen >= 8 && com.ligeirinho.filtrocorridas.engine.GeoMath.boundedLevenshtein(na.take(cmpLen), nb.take(cmpLen), 2) <= 2
    }

    /** True quando a recusa e apenas por "Emb. fora / Dest. fora" sem violacao de preco, nota, distancia ou bloqueio. */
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

    override fun onInterrupt() {
        log("[SERVICO] O Android interrompeu a leitura de tela (onInterrupt)")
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
        if (::ledger.isInitialized) runCatching { ledger.flush() }
        log("Servico encerrado (onDestroy)")
        running = false
        FilterTileService.requestRefresh(applicationContext)
        if (::overlayManager.isInitialized) overlayManager.hideAll()
        heartPromptPolicy.reset()
        if (textRecognizerLazy.isInitialized()) runCatching { textRecognizer.close() }
        StandaloneAdbBridge.stopConnectAutoMonitor()
        ShizukuTapBridge.release(applicationContext)
        scannerLoopJob?.cancel()
        serviceScope.cancel()
        screenshotExecutor.shutdown()
    }

    companion object {
        /** Botao do card para VALIDAR a corrida: se ela tocar de novo, o app aceita (antes era o texto "Aceitar se tocar de novo"). */
        private const val QUICK_ACCEPT_LABEL = "✓"
        private const val QUICK_ACCEPT_WINDOW_MS = 20 * 60_000L
        /** Card da Negocia fica pelo menos 12 s: da tempo de ler quanto pedir antes de tocar no botao da 99. */
        internal const val NEGOTIATE_CARD_MIN_MS = 12_000L
        /** Tempo maximo esperando o transito antes de aceitar pela estimativa da 99. */
        // Ida ao nosso servidor (celular -> AWS -> mapas): 2,5 s cobre o 4G lento; sem resposta, segue a 99
        private const val TRAFFIC_BUDGET_MS = 2_500L
        /** Validade do cache do transito para a mesma oferta (evita resultado velho se tocar de novo minutos depois). */
        private const val TRAFFIC_CACHE_TTL_MS = 25_000L
        /** Se o transito demorou isso ou mais, confere rapidamente se a mesma oferta ainda esta na tela antes de aceitar. */
        private const val SLOW_TRAFFIC_RECHECK_MS = 1_600L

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
