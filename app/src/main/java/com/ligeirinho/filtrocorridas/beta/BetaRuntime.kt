package com.ligeirinho.filtrocorridas.beta

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import com.ligeirinho.filtrocorridas.BuildConfig
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Armazenamento abstrato para BetaSettings (SharedPreferences em producao; mapa em memoria em testes JVM).
 */
interface BetaPreferencesStore {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getStringSet(key: String): Set<String>
    fun putStringSet(key: String, values: Set<String>)
    fun clear()
    fun registerListener(listener: () -> Unit): AutoCloseable
}

/** Implementacao Android usando SharedPreferences dedicado FORA de uber_area_filter_prefs. */
class AndroidBetaPreferencesStore(context: Context) : BetaPreferencesStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(BetaSettings.PREFS_NAME, Context.MODE_PRIVATE)

    // Referencia FORTE aos listeners registrados para impedir coleta pelo GC.
    private val strongListeners = CopyOnWriteArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        prefs.getBoolean(key, defaultValue)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun getStringSet(key: String): Set<String> =
        prefs.getStringSet(key, emptySet())?.toSet().orEmpty()

    override fun putStringSet(key: String, values: Set<String>) {
        prefs.edit().putStringSet(key, HashSet(values)).apply()
    }

    override fun clear() {
        prefs.edit().clear().commit()
    }

    override fun registerListener(listener: () -> Unit): AutoCloseable {
        val nativeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            listener()
        }
        strongListeners.add(nativeListener)
        prefs.registerOnSharedPreferenceChangeListener(nativeListener)
        return AutoCloseable {
            prefs.unregisterOnSharedPreferenceChangeListener(nativeListener)
            strongListeners.remove(nativeListener)
        }
    }
}

/** Implementacao pura em memoria para testes JVM sem Android Context. */
class InMemoryBetaPreferencesStore : BetaPreferencesStore {
    private val booleans = HashMap<String, Boolean>()
    private val stringSets = HashMap<String, Set<String>>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Synchronized
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = booleans[key] ?: defaultValue

    override fun putBoolean(key: String, value: Boolean) {
        synchronized(this) { booleans[key] = value }
        listeners.forEach { it() }
    }

    @Synchronized
    override fun getStringSet(key: String): Set<String> = stringSets[key]?.toSet().orEmpty()

    override fun putStringSet(key: String, values: Set<String>) {
        synchronized(this) { stringSets[key] = values.toSet() }
        listeners.forEach { it() }
    }

    override fun clear() {
        synchronized(this) {
            booleans.clear()
            stringSets.clear()
        }
        listeners.forEach { it() }
    }

    override fun registerListener(listener: () -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }
}

/**
 * Configuracoes locais da camada BETA:
 * - Armazenadas em SharedPreferences proprio ("ligeirinho_beta_local_v1"), FORA de uber_area_filter_prefs,
 *   impedindo que SyncManager suba ou restaure flags BETA na nuvem.
 * - Desligado de fabrica (masterEnabled = false, enabledPlatforms = emptySet()).
 * - Forca false quando BuildConfig.IS_PLAY == true, salvo override explicito em debug/teste.
 * - Expoe PREFS_NAME e clearAll(context) para AccountGate.deleteAccount.
 * - Mantem referencia forte ao OnSharedPreferenceChangeListener.
 */
class BetaSettings(
    private val store: BetaPreferencesStore,
    private val isPlayBuild: Boolean = BuildConfig.IS_PLAY,
    private val isDebugBuild: Boolean = BuildConfig.DEBUG,
    private val allowPlayOverrideInDebug: Boolean = false
) {
    constructor(
        context: Context,
        isPlayBuild: Boolean = BuildConfig.IS_PLAY,
        isDebugBuild: Boolean = BuildConfig.DEBUG,
        allowPlayOverrideInDebug: Boolean = false
    ) : this(AndroidBetaPreferencesStore(context), isPlayBuild, isDebugBuild, allowPlayOverrideInDebug)

    // Referencia forte para a inscricao ativa do observador de mudancas.
    private var activeObservationHandle: AutoCloseable? = null

    val isAvailableInBuild: Boolean
        get() = !isPlayBuild || (allowPlayOverrideInDebug && isDebugBuild)

    fun isMasterEnabled(): Boolean {
        if (!isAvailableInBuild) return false
        return store.getBoolean(KEY_MASTER_ENABLED, false)
    }

    fun setMasterEnabled(enabled: Boolean) {
        if (!isAvailableInBuild) {
            store.putBoolean(KEY_MASTER_ENABLED, false)
            return
        }
        store.putBoolean(KEY_MASTER_ENABLED, enabled)
    }

    fun getEnabledPlatforms(): Set<BetaPlatformId> {
        if (!isAvailableInBuild || !isMasterEnabled()) return emptySet()
        return store.getStringSet(KEY_ENABLED_PLATFORMS)
            .mapNotNull { name -> runCatching { BetaPlatformId.valueOf(name) }.getOrNull() }
            .toSet()
    }

    fun isPlatformEnabled(platformId: BetaPlatformId): Boolean =
        platformId in getEnabledPlatforms()

    fun setPlatformEnabled(platformId: BetaPlatformId, enabled: Boolean) {
        if (!isAvailableInBuild) return
        val current = store.getStringSet(KEY_ENABLED_PLATFORMS).toMutableSet()
        if (enabled) current.add(platformId.name) else current.remove(platformId.name)
        store.putStringSet(KEY_ENABLED_PLATFORMS, current)
    }

    fun setEnabledPlatforms(platforms: Set<BetaPlatformId>) {
        if (!isAvailableInBuild) return
        store.putStringSet(KEY_ENABLED_PLATFORMS, platforms.map { it.name }.toSet())
    }

    fun observeChanges(listener: () -> Unit) {
        stopObserving()
        activeObservationHandle = store.registerListener(listener)
    }

    fun stopObserving() {
        runCatching { activeObservationHandle?.close() }
        activeObservationHandle = null
    }

    fun clear() {
        store.clear()
    }

    companion object {
        const val PREFS_NAME = "ligeirinho_beta_local_v1"
        private const val KEY_MASTER_ENABLED = "beta_master_enabled"
        private const val KEY_ENABLED_PLATFORMS = "beta_enabled_platforms"

        /** Limpeza obrigatoria para AccountGate.deleteAccount (LGPD / Google Play). */
        fun clearAll(context: Context) {
            runCatching {
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            }
        }
    }
}

/**
 * Disjuntor de seguranca da sessao BETA:
 * - Bloqueia a sessao apos 3 erros/timeouts consecutivos.
 * - Bloqueia IMEDIATAMENTE na 1a violacao de isolamento.
 * - Sem religamento automatico durante o turno.
 */
class BetaCircuitBreaker(
    private val maxConsecutiveErrors: Int = MAX_CONSECUTIVE_ERRORS
) {
    @Volatile
    private var locked: Boolean = false

    @Volatile
    private var lockReason: String? = null

    private var consecutiveErrors: Int = 0
    private var isolationViolations: Int = 0

    fun isLocked(): Boolean = locked
    fun getLockReason(): String? = lockReason

    @Synchronized
    fun getConsecutiveErrorCount(): Int = consecutiveErrors

    @Synchronized
    fun getIsolationViolationCount(): Int = isolationViolations

    @Synchronized
    fun recordSuccess() {
        if (!locked) {
            consecutiveErrors = 0
        }
    }

    /** Registra falha/timeout consecutivo. Retorna true se o disjuntor travou a sessao. */
    @Synchronized
    fun recordError(reason: String): Boolean {
        if (locked) return true
        consecutiveErrors += 1
        if (consecutiveErrors >= maxConsecutiveErrors) {
            locked = true
            lockReason = "consecutive_errors($consecutiveErrors): $reason"
            return true
        }
        return false
    }

    /** Trava IMEDIATAMENTE na 1a violacao de isolamento. */
    @Synchronized
    fun recordIsolationViolation(reason: String): Boolean {
        isolationViolations += 1
        locked = true
        lockReason = "isolation_violation: $reason"
        return true
    }

    /** Somente para reinicio explicito de turno / testes (nunca chamado automaticamente). */
    @Synchronized
    fun resetForNewShift() {
        locked = false
        lockReason = null
        consecutiveErrors = 0
    }

    companion object {
        const val MAX_CONSECUTIVE_ERRORS = 3
    }
}

/**
 * Contexto imutavel fornecido pela camada de servico (Wave 3) a cada tick ocioso,
 * desacoplando beta/ de DualRideCoordinator, RideLedgerTracker, AccountGate e PowerManager.
 */
data class BetaEligibilityContext(
    val serviceEnabled: Boolean = true,
    val licenseValid: Boolean = true,
    val screenInteractive: Boolean = true,
    val keyguardLocked: Boolean = false,
    val userPaused: Boolean = false,
    val hasActiveOrQueuedStableRide: Boolean = false,
    val hasQuietUberProbeActive: Boolean = false,
    val hasPendingStableActions: Boolean = false,
    val hasVisibleStableDriverWindow: Boolean = false,
    val isOwnSettingsOpen: Boolean = false,
    val hasStableOverlayVisible: Boolean = false
)

data class BetaGuardDecision(
    val eligible: Boolean,
    val reason: String? = null
)

object BetaSessionGuard {
    fun evaluate(
        settings: BetaSettings,
        circuitBreaker: BetaCircuitBreaker,
        ctx: BetaEligibilityContext
    ): BetaGuardDecision {
        if (!settings.isAvailableInBuild) return BetaGuardDecision(false, "disabled_in_build")
        if (!settings.isMasterEnabled()) return BetaGuardDecision(false, "master_disabled")
        if (settings.getEnabledPlatforms().isEmpty()) return BetaGuardDecision(false, "no_enabled_platforms")
        if (circuitBreaker.isLocked()) return BetaGuardDecision(false, "circuit_breaker_locked")
        if (!ctx.serviceEnabled) return BetaGuardDecision(false, "service_disabled")
        if (!ctx.licenseValid) return BetaGuardDecision(false, "license_invalid")
        if (!ctx.screenInteractive) return BetaGuardDecision(false, "screen_off")
        if (ctx.keyguardLocked) return BetaGuardDecision(false, "keyguard_locked")
        if (ctx.userPaused) return BetaGuardDecision(false, "user_paused")
        if (ctx.hasActiveOrQueuedStableRide) return BetaGuardDecision(false, "active_or_queued_stable_ride")
        if (ctx.hasQuietUberProbeActive) return BetaGuardDecision(false, "quiet_uber_probe_active")
        if (ctx.hasPendingStableActions) return BetaGuardDecision(false, "pending_stable_actions")
        if (ctx.hasVisibleStableDriverWindow) return BetaGuardDecision(false, "stable_driver_visible")
        if (ctx.isOwnSettingsOpen) return BetaGuardDecision(false, "own_settings_open")
        if (ctx.hasStableOverlayVisible) return BetaGuardDecision(false, "stable_overlay_visible")
        return BetaGuardDecision(true, null)
    }
}

enum class BetaCoordinatorState {
    DISABLED,
    IDLE,
    CAPTURING,
    SHOWING,
    SUSPENDED,
    LOCKED_BY_ERROR
}

/**
 * Coordenador principal do sandbox de observacao BETA (somente leitura).
 *
 * Garantias:
 * - Contador de geracao monotonico AtomicLong: preemptNow() incrementa sincronamente e chama overlay.dismissImmediate().
 * - Cadencia minima >= 1.800 ms (respeita o piso fisico de 1.000 ms do takeScreenshot do Android).
 * - Revalida geracao + pacote exato apos captura, apos OCR e na Main Thread antes de addView.
 * - Zero enfileiramento (no maximo 1 captura ativa), zero retry continuo, zero log de texto de tela.
 * - Expoe lastBetaScreenshotAtMs para o scanner da Moto fazer retry curto se encontrar erro 3 logo apos a BETA.
 */
class BetaObserverCoordinator(
    val settings: BetaSettings,
    val registry: BetaProfileRegistry = BetaProfileRegistry.default(),
    private val extractors: Map<LayoutFamily, BetaCardExtractor> = defaultExtractors(),
    private val frameSource: BetaFrameCaptureGateway,
    private val overlay: BetaOverlaySink,
    private val windowResolver: (BetaProfileRegistry, Set<BetaPlatformId>) -> WindowResolutionResult,
    private val currentExactPackageProvider: () -> String?,
    private val telemetry: BetaTelemetrySink = BetaTelemetrySink.NOOP,
    val circuitBreaker: BetaCircuitBreaker = BetaCircuitBreaker(),
    private val dedup: BetaObservationDedup = BetaObservationDedup(),
    private val monotonicClock: () -> Long = { SystemClock.elapsedRealtime() },
    private val minCadenceMs: Long = DEFAULT_MIN_CADENCE_MS,
    private val captureTimeoutMs: Long = DEFAULT_CAPTURE_TIMEOUT_MS
) {
    init {
        require(minCadenceMs >= MIN_ALLOWED_CADENCE_MS) {
            "Cadencia BETA deve ser >= ${MIN_ALLOWED_CADENCE_MS} ms (recebido $minCadenceMs ms)"
        }
        settings.observeChanges { onSettingsChanged() }
    }

    private val generation = AtomicLong(0L)
    private val inFlight = AtomicBoolean(false)
    private val shutdownFlag = AtomicBoolean(false)

    @Volatile
    private var lastCaptureAttemptMonotonicMs: Long = Long.MIN_VALUE

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    var state: BetaCoordinatorState = if (settings.isMasterEnabled()) {
        BetaCoordinatorState.IDLE
    } else {
        BetaCoordinatorState.DISABLED
    }
        private set

    val currentGeneration: Long get() = generation.get()

    /** Timestamp wall-clock da ultima captura BETA bem-sucedida (para retry curto da Moto no erro 3). */
    val lastBetaScreenshotAtMs: Long get() = frameSource.lastScreenshotAtMs

    val lastBetaScreenshotErrorCode: Int get() = frameSource.lastScreenshotErrorCode

    /** Retangulos do overlay BETA (incluindo janela transitoria de 100 ms apos fechamento) para exclusao na Moto. */
    fun currentBetaOverlayExclusionRects(): List<OcrRect> =
        overlay.currentExclusionRects(monotonicClock())

    /**
     * Preempcao sincrona imediata (chamada quando Uber/99 aparece, usuario pausa, configuracao muda ou desliga).
     * Incrementa a geracao atomicamente e remove o overlay imediatamente sem esperar OCR em andamento.
     */
    fun preemptNow(@Suppress("UNUSED_PARAMETER") reason: String = "preempt") {
        generation.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        overlay.dismissImmediate()
        dedup.resetAll()
        state = when {
            circuitBreaker.isLocked() -> BetaCoordinatorState.LOCKED_BY_ERROR
            !settings.isMasterEnabled() -> BetaCoordinatorState.DISABLED
            else -> BetaCoordinatorState.SUSPENDED
        }
    }

    fun onSettingsChanged() {
        if (!settings.isMasterEnabled() || settings.getEnabledPlatforms().isEmpty()) {
            preemptNow("settings_disabled")
        } else {
            preemptNow("settings_changed")
            if (!circuitBreaker.isLocked()) {
                state = BetaCoordinatorState.IDLE
            }
        }
    }

    fun onConfigurationChanged() = preemptNow("configuration_changed")

    fun onPauseOrScreenOff() = preemptNow("pause_or_screen_off")

    fun onInterrupt() = preemptNow("service_interrupt")

    /**
     * Dispara um ciclo assincrono de observacao BETA a partir de um CoroutineScope sem bloquear o chamador.
     * Sem fila: se ja ha ciclo em andamento ou dentro da cadencia minima, retorna false imediatamente.
     */
    fun launchTickIfEligible(
        scope: CoroutineScope,
        eligibility: BetaEligibilityContext
    ): Boolean {
        if (shutdownFlag.get()) return false
        val guard = BetaSessionGuard.evaluate(settings, circuitBreaker, eligibility)
        if (!guard.eligible) {
            if (state == BetaCoordinatorState.SHOWING || state == BetaCoordinatorState.CAPTURING) {
                preemptNow(guard.reason ?: "ineligible")
            } else {
                state = when {
                    circuitBreaker.isLocked() -> BetaCoordinatorState.LOCKED_BY_ERROR
                    !settings.isMasterEnabled() -> BetaCoordinatorState.DISABLED
                    else -> BetaCoordinatorState.SUSPENDED
                }
            }
            return false
        }

        val nowMs = monotonicClock()
        if (lastCaptureAttemptMonotonicMs != Long.MIN_VALUE &&
            (nowMs - lastCaptureAttemptMonotonicMs) < minCadenceMs
        ) {
            return false
        }
        if (!inFlight.compareAndSet(false, true)) return false

        activeJob = scope.launch {
            try {
                runSingleCycleLocked()
            } finally {
                inFlight.set(false)
            }
        }
        return true
    }

    /**
     * Executa um unico ciclo observacional (chamavel diretamente em testes suspensos ou via launchTickIfEligible).
     * Retorna true se publicou/manteve cards validos no overlay; false caso descartado/suspenso/preemptado.
     */
    suspend fun observeOnce(eligibility: BetaEligibilityContext): Boolean {
        if (shutdownFlag.get()) return false
        val guard = BetaSessionGuard.evaluate(settings, circuitBreaker, eligibility)
        if (!guard.eligible) {
            if (state == BetaCoordinatorState.SHOWING || state == BetaCoordinatorState.CAPTURING) {
                preemptNow(guard.reason ?: "ineligible")
            } else {
                state = when {
                    circuitBreaker.isLocked() -> BetaCoordinatorState.LOCKED_BY_ERROR
                    !settings.isMasterEnabled() -> BetaCoordinatorState.DISABLED
                    else -> BetaCoordinatorState.SUSPENDED
                }
            }
            return false
        }

        val nowMs = monotonicClock()
        if (lastCaptureAttemptMonotonicMs != Long.MIN_VALUE &&
            (nowMs - lastCaptureAttemptMonotonicMs) < minCadenceMs
        ) {
            return false
        }
        if (!inFlight.compareAndSet(false, true)) return false
        return try {
            runSingleCycleLocked()
        } finally {
            inFlight.set(false)
        }
    }

    private suspend fun runSingleCycleLocked(): Boolean {
        val enabledPlatforms = settings.getEnabledPlatforms()
        val resolved = windowResolver(registry, enabledPlatforms)
        val matched = when (resolved) {
            is WindowResolutionResult.PreemptedByStableDriver -> {
                preemptNow("stable_driver_window_${resolved.exactPackage}")
                return false
            }
            is WindowResolutionResult.AmbiguousOrOccluded -> {
                overlay.dismissImmediate()
                state = BetaCoordinatorState.SUSPENDED
                return false
            }
            is WindowResolutionResult.NoEligibleBetaWindow -> {
                overlay.dismissImmediate()
                dedup.onWindowLost()
                state = BetaCoordinatorState.IDLE
                return false
            }
            is WindowResolutionResult.Matched -> resolved
        }

        // Violacao de isolamento: jamais permitir perfil com allowAutoActions == true ou pacote Uber/99.
        if (matched.profile.capabilities.allowAutoActions ||
            BetaProfileRegistry.isProtectedStableDriverPackage(matched.exactPackage)
        ) {
            circuitBreaker.recordIsolationViolation("forbidden_profile_or_package:${matched.exactPackage}")
            preemptNow("isolation_violation")
            return false
        }

        val extractor = extractors[matched.profile.layoutFamily]
        if (extractor == null) {
            state = BetaCoordinatorState.IDLE
            return false
        }

        val myGen = generation.get()
        val expectedPackage = matched.exactPackage
        val expectedPlatform = matched.profile.platformId
        lastCaptureAttemptMonotonicMs = monotonicClock()
        state = BetaCoordinatorState.CAPTURING

        val extraOverlays = overlay.currentExclusionRects(monotonicClock())

        val outcome = try {
            frameSource.captureAndRecognize(
                matchedWindow = matched,
                sessionGen = myGen,
                extraOverlayScreenRects = extraOverlays,
                timeoutMs = captureTimeoutMs,
                isStillValid = {
                    !shutdownFlag.get() &&
                        !circuitBreaker.isLocked() &&
                        generation.get() == myGen &&
                        currentExactPackageProvider() == expectedPackage
                }
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val tripped = circuitBreaker.recordError("capture_exception:${t.javaClass.simpleName}")
            telemetry.onBetaObservation(expectedPlatform, parseOk = false, incomplete = false, hadError = true, ocrMs = 0L)
            if (tripped) preemptNow("circuit_breaker_tripped")
            return false
        }

        // Revalidacao #1 (apos captura + OCR): geracao + pacote exato + circuito.
        if (shutdownFlag.get() || circuitBreaker.isLocked() ||
            generation.get() != myGen ||
            currentExactPackageProvider() != expectedPackage
        ) {
            return false
        }

        val observation = when (outcome) {
            is BetaCaptureOutcome.Success -> outcome.observation
            BetaCaptureOutcome.CancelledOrStale -> return false
            BetaCaptureOutcome.SecureWindow -> {
                overlay.dismissImmediate()
                state = BetaCoordinatorState.SUSPENDED
                return false
            }
            BetaCaptureOutcome.RateLimited -> {
                // Erro 3 do Android e throttle transitorio; nao trava circuito, apenas aguarda proximo ciclo.
                state = BetaCoordinatorState.IDLE
                return false
            }
            is BetaCaptureOutcome.Failed -> {
                val tripped = circuitBreaker.recordError(outcome.reason)
                telemetry.onBetaObservation(expectedPlatform, parseOk = false, incomplete = false, hadError = true, ocrMs = 0L)
                if (tripped) {
                    preemptNow("circuit_breaker_tripped")
                } else {
                    overlay.dismissImmediate()
                    state = BetaCoordinatorState.IDLE
                }
                return false
            }
        }

        val extraction = try {
            extractor.extract(observation, matched.profile)
        } catch (t: Throwable) {
            val tripped = circuitBreaker.recordError("extract_exception:${t.javaClass.simpleName}")
            telemetry.onBetaObservation(expectedPlatform, parseOk = false, incomplete = false, hadError = true, ocrMs = observation.ocrDurationMs)
            if (tripped) preemptNow("circuit_breaker_tripped")
            return false
        }

        // Violacao de isolamento: toda oferta emitida deve pertencer ao pacote exato esperado.
        if (extraction.offers.any { it.exactPackage != expectedPackage || BetaProfileRegistry.isProtectedStableDriverPackage(it.exactPackage) }) {
            circuitBreaker.recordIsolationViolation("cross_package_offer_leak")
            preemptNow("isolation_violation")
            return false
        }

        // Revalidacao #2 (apos extracao, antes de dedup/publicacao).
        if (shutdownFlag.get() || circuitBreaker.isLocked() ||
            generation.get() != myGen ||
            currentExactPackageProvider() != expectedPackage
        ) {
            return false
        }

        circuitBreaker.recordSuccess()
        val parseOk = extraction.offers.isNotEmpty()
        val incomplete = extraction.completeness == ParseCompleteness.PARTIAL_USABLE ||
            extraction.completeness == ParseCompleteness.AMBIGUOUS
        telemetry.onBetaObservation(
            platformId = expectedPlatform,
            parseOk = parseOk,
            incomplete = incomplete,
            hadError = false,
            ocrMs = observation.ocrDurationMs
        )

        val dedupDecision = dedup.processFrame(observation, extraction)

        // Revalidacao #3 (antes de despachar ao overlay + recheck na Main Thread antes de addView).
        val prePublishCheck: () -> Boolean = {
            !shutdownFlag.get() &&
                !circuitBreaker.isLocked() &&
                generation.get() == myGen &&
                settings.isMasterEnabled() &&
                expectedPlatform in settings.getEnabledPlatforms() &&
                currentExactPackageProvider() == expectedPackage
        }

        if (!prePublishCheck()) {
            return false
        }

        return if (dedupDecision.shouldShowOverlay && dedupDecision.activeCards.isNotEmpty()) {
            overlay.show(
                cards = dedupDecision.activeCards,
                profile = matched.profile,
                completeness = extraction.completeness,
                prePublishCheck = prePublishCheck
            )
            state = BetaCoordinatorState.SHOWING
            true
        } else {
            if (dedupDecision.shouldHideOverlay) {
                overlay.dismissImmediate()
            }
            state = if (dedupDecision.suspendedByEmptyOrFailure) {
                BetaCoordinatorState.SUSPENDED
            } else {
                BetaCoordinatorState.IDLE
            }
            false
        }
    }

    /** Encerramento limpo para UberAccessibilityService.onDestroy() — fecha TextRecognizer e executor proprios. */
    fun shutdown() {
        if (!shutdownFlag.compareAndSet(false, true)) return
        preemptNow("shutdown")
        settings.stopObserving()
        frameSource.close()
        state = BetaCoordinatorState.DISABLED
    }

    companion object {
        const val DEFAULT_MIN_CADENCE_MS = 1_800L
        const val MIN_ALLOWED_CADENCE_MS = 1_800L
        const val DEFAULT_CAPTURE_TIMEOUT_MS = 3_500L

        fun defaultExtractors(): Map<LayoutFamily, BetaCardExtractor> = mapOf(
            LayoutFamily.DELIVERY_SINGLE_CARD to DeliverySingleCardExtractor(),
            LayoutFamily.MULTI_CARD_OFFER_LIST to InDriveExtractor(),
            LayoutFamily.NEGOTIABLE_RIDE_CARD to InDriveExtractor(),
            LayoutFamily.WHITE_LABEL_RIDE_CARD to WhiteLabelRideExtractor()
        )

        /**
         * Ponto de entrada pronto para o integrador da Wave 3 instanciar em UberAccessibilityService
         * com 100% dos recursos dedicados e inicializacao lazy (zero alocacao quando BETA desligada).
         */
        fun createForService(
            service: AccessibilityService,
            telemetry: BetaTelemetrySink = BetaTelemetrySink.NOOP,
            registry: BetaProfileRegistry = BetaProfileRegistry.default()
        ): BetaObserverCoordinator {
            val settings = BetaSettings(service)
            val frameSource = AndroidBetaFrameSource(service)
            val overlay = BetaObservationOverlay(service)
            return BetaObserverCoordinator(
                settings = settings,
                registry = registry,
                extractors = defaultExtractors(),
                frameSource = frameSource,
                overlay = overlay,
                windowResolver = { reg, enabled ->
                    BetaWindowResolver.resolveFromService(service, reg, enabled)
                },
                currentExactPackageProvider = {
                    resolveTopNonOverlayExactPackage(service)
                },
                telemetry = telemetry
            )
        }

        private fun resolveTopNonOverlayExactPackage(service: AccessibilityService): String? {
            val ownPkg = service.packageName
            val wins = runCatching { service.windows }.getOrNull().orEmpty()
                .sortedByDescending { it.layer }
            val rect = android.graphics.Rect()
            for (win in wins) {
                val pkg = runCatching { win.root?.packageName?.toString() }.getOrNull() ?: continue
                if (pkg == ownPkg && win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                win.getBoundsInScreen(rect)
                if (rect.width() <= 0 || rect.height() <= BetaWindowResolver.MIN_WINDOW_HEIGHT_PX) continue
                if (win.isInPictureInPictureMode) continue
                if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION && rect.width() == rect.height()) continue
                return pkg
            }
            return null
        }
    }
}
