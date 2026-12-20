package com.ligeirinho.filtrocorridas.platforms

import com.ligeirinho.filtrocorridas.model.VehicleProfile

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Armazenamento abstrato para PlatformReaderSettings (SharedPreferences em producao; mapa em memoria em testes JVM).
 */
interface PlatformPreferencesStore {
    fun contains(key: String): Boolean
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getStringSet(key: String): Set<String>
    fun putStringSet(key: String, values: Set<String>)
    fun clear()
    fun registerListener(listener: () -> Unit): AutoCloseable
}

/** Implementacao Android usando SharedPreferences dedicado FORA de uber_area_filter_prefs. */
class AndroidPlatformPreferencesStore(context: Context) : PlatformPreferencesStore {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PlatformReaderSettings.PREFS_NAME, Context.MODE_PRIVATE)

    // Referencia FORTE aos listeners registrados para impedir coleta pelo GC.
    private val strongListeners = CopyOnWriteArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun contains(key: String): Boolean = prefs.contains(key)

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
class InMemoryPlatformPreferencesStore : PlatformPreferencesStore {
    private val booleans = HashMap<String, Boolean>()
    private val stringSets = HashMap<String, Set<String>>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Synchronized
    override fun contains(key: String): Boolean = key in booleans || key in stringSets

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
 * Configuracoes locais de leitura de outras plataformas (somente observacao, zero toques):
 * - Armazenadas em SharedPreferences proprio ("ligeirinho_multiplatform_local_v1"), FORA de uber_area_filter_prefs.
 * - Disponivel em AMBOS os canais (sideload e Google Play) por ser estritamente somente leitura.
 * - Ligado por padrao com todas as 7 plataformas independentes ativas para teste imediato.
 * - Desligar uma plataforma preserva as demais 6 ativas.
 */
class PlatformReaderSettings(
    private val store: PlatformPreferencesStore,
    val vehicle: VehicleProfile = VehicleProfile.MOTO
) {
    constructor(context: Context, vehicle: VehicleProfile = VehicleProfile.MOTO) : this(AndroidPlatformPreferencesStore(context), vehicle)

    private fun scoped(key: String) = "v6_" + vehicle.key + "_" + key
    private fun stored(key: String) = scoped(key).takeIf { store.contains(it) } ?: key

    private var activeObservationHandle: AutoCloseable? = null

    val isAvailableInBuild: Boolean = true

    fun isMasterEnabled(): Boolean = store.getBoolean(stored(KEY_MASTER_ENABLED), true)

    fun setMasterEnabled(enabled: Boolean) {
        store.putBoolean(scoped(KEY_MASTER_ENABLED), enabled)
    }

    fun getEnabledPlatforms(): Set<PlatformId> {
        if (!isMasterEnabled()) return emptySet()
        if (!store.contains(stored(KEY_ENABLED_PLATFORMS))) {
            return DEFAULT_ENABLED_PLATFORMS
        }
        return store.getStringSet(stored(KEY_ENABLED_PLATFORMS))
            .mapNotNull { name -> runCatching { PlatformId.valueOf(name) }.getOrNull() }
            .toSet()
    }

    fun isPlatformEnabled(platformId: PlatformId): Boolean =
        platformId in getEnabledPlatforms()

    fun setPlatformEnabled(platformId: PlatformId, enabled: Boolean) {
        val current = if (!store.contains(stored(KEY_ENABLED_PLATFORMS))) {
            DEFAULT_ENABLED_PLATFORMS.map { it.name }.toMutableSet()
        } else {
            store.getStringSet(stored(KEY_ENABLED_PLATFORMS)).toMutableSet()
        }
        if (enabled) current.add(platformId.name) else current.remove(platformId.name)
        store.putStringSet(scoped(KEY_ENABLED_PLATFORMS), current)
    }

    fun setEnabledPlatforms(platforms: Set<PlatformId>) {
        store.putStringSet(scoped(KEY_ENABLED_PLATFORMS), platforms.map { it.name }.toSet())
    }

    fun getEnabledFallbackModalities(): Set<DriverFallbackModality> {
        if (!isMasterEnabled()) return emptySet()
        if (!store.contains(stored(KEY_ENABLED_FALLBACK_MODALITIES))) {
            return DEFAULT_ENABLED_FALLBACK_MODALITIES
        }
        return store.getStringSet(stored(KEY_ENABLED_FALLBACK_MODALITIES))
            .mapNotNull { name -> runCatching { DriverFallbackModality.valueOf(name) }.getOrNull() }
            .toSet()
    }

    fun isFallbackModalityEnabled(modality: DriverFallbackModality): Boolean =
        modality in getEnabledFallbackModalities()

    fun setFallbackModalityEnabled(modality: DriverFallbackModality, enabled: Boolean) {
        val current = if (!store.contains(stored(KEY_ENABLED_FALLBACK_MODALITIES))) {
            DEFAULT_ENABLED_FALLBACK_MODALITIES.map { it.name }.toMutableSet()
        } else {
            store.getStringSet(stored(KEY_ENABLED_FALLBACK_MODALITIES)).toMutableSet()
        }
        if (enabled) current.add(modality.name) else current.remove(modality.name)
        store.putStringSet(scoped(KEY_ENABLED_FALLBACK_MODALITIES), current)
    }

    data class CustomRegionalBinding(
        val exactPackage: String,
        val familyPlatformId: PlatformId
    )

    fun getCustomRegionalBindings(): List<CustomRegionalBinding> {
        val raw = store.getStringSet(scoped(KEY_CUSTOM_REGIONAL_PACKAGES))
        return raw.mapNotNull { entry ->
            val parts = entry.split('|')
            if (parts.size != 2) return@mapNotNull null
            val pkg = parts[0].trim()
            val family = runCatching { PlatformId.valueOf(parts[1].trim()) }.getOrNull() ?: return@mapNotNull null
            if (family != PlatformId.MACHINE_WL && family != PlatformId.FABRICA704_WL) return@mapNotNull null
            if (!SAFE_PACKAGE_REGEX.matches(pkg) || isDisallowedCustomPackage(pkg, "")) return@mapNotNull null
            CustomRegionalBinding(pkg, family)
        }.sortedBy { it.exactPackage }
    }

    fun addCustomRegionalPackage(
        rawPackage: String,
        family: PlatformId,
        ownPackageName: String = ""
    ): Boolean {
        if (family != PlatformId.MACHINE_WL && family != PlatformId.FABRICA704_WL) return false
        val pkg = rawPackage.trim()
        if (!SAFE_PACKAGE_REGEX.matches(pkg)) return false
        if (isDisallowedCustomPackage(pkg, ownPackageName)) return false
        if (PlatformProfileRegistry.default().isKnownPlatformPackage(pkg)) return false
        val current = store.getStringSet(scoped(KEY_CUSTOM_REGIONAL_PACKAGES))
            .filterNot { it.startsWith("$pkg|") }
            .toMutableSet()
        if (current.size >= MAX_CUSTOM_REGIONAL_PACKAGES) return false
        current.add("$pkg|${family.name}")
        store.putStringSet(scoped(KEY_CUSTOM_REGIONAL_PACKAGES), current)
        return true
    }

    fun removeCustomRegionalPackage(rawPackage: String) {
        val pkg = rawPackage.trim()
        val updated = store.getStringSet(scoped(KEY_CUSTOM_REGIONAL_PACKAGES))
            .filterNot { it.startsWith("$pkg|") }
            .toSet()
        store.putStringSet(scoped(KEY_CUSTOM_REGIONAL_PACKAGES), updated)
    }

    fun applyCustomRegionalBindings(registry: PlatformProfileRegistry): PlatformProfileRegistry {
        val custom = getCustomRegionalBindings()
        if (custom.isEmpty()) return registry
        var acc = registry
        for (binding in custom) {
            val targetProfile = acc.findByPlatform(binding.familyPlatformId) ?: continue
            val alreadyBound = acc.isKnownPlatformPackage(binding.exactPackage)
            if (alreadyBound) continue
            val added = runCatching {
                acc.withAdditionalBindings(
                    binding.familyPlatformId,
                    listOf(PackageBinding(binding.exactPackage, targetProfile.layoutFamily.familyId))
                )
            }.getOrNull()
            if (added != null) acc = added
        }
        return acc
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
        const val PREFS_NAME = "ligeirinho_multiplatform_local_v1"
        const val LEGACY_PREFS_NAME = "ligeirinho_beta_local_v1"
        private const val KEY_MASTER_ENABLED = "multiplatform_master_enabled"
        private const val KEY_ENABLED_PLATFORMS = "multiplatform_enabled_platforms"
        private const val KEY_ENABLED_FALLBACK_MODALITIES = "multiplatform_enabled_fallback_modalities"
        private const val KEY_CUSTOM_REGIONAL_PACKAGES = "custom_regional_packages"
        private const val KEY_LAST_EXTERNAL_PACKAGE = "last_external_package"
        private const val MAX_CUSTOM_REGIONAL_PACKAGES = 15
        private val SAFE_PACKAGE_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$""")

        private fun isDisallowedCustomPackage(pkg: String, ownPackageName: String): Boolean {
            if (PlatformProfileRegistry.isProtectedStableDriverPackage(pkg)) return true
            val lower = pkg.lowercase()
            if (ownPackageName.isNotBlank() && lower == ownPackageName.lowercase()) return true
            return lower == "android" ||
                lower.startsWith("com.android.") ||
                lower.startsWith("com.google.android.") ||
                lower.contains("launcher")
        }

        fun recordLastExternalPackage(context: Context, exactPackage: String) {
            val pkg = exactPackage.trim()
            if (!SAFE_PACKAGE_REGEX.matches(pkg)) return
            if (isDisallowedCustomPackage(pkg, context.packageName)) return
            runCatching {
                context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_EXTERNAL_PACKAGE, pkg)
                    .apply()
            }
        }

        fun getLastExternalPackage(context: Context): String? = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_EXTERNAL_PACKAGE, null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() && SAFE_PACKAGE_REGEX.matches(it) }
        }.getOrNull()

        val DEFAULT_ENABLED_FALLBACK_MODALITIES: Set<DriverFallbackModality> =
            DriverFallbackModality.entries.toSet()

        val DEFAULT_ENABLED_PLATFORMS: Set<PlatformId> = setOf(
            PlatformId.IFOOD,
            PlatformId.INDRIVE,
            PlatformId.KEETA,
            PlatformId.URBANO_NORTE,
            PlatformId.LADY_DRIVER,
            PlatformId.MACHINE_WL,
            PlatformId.FABRICA704_WL
        )

        /** Limpeza obrigatoria para AccountGate.deleteAccount (LGPD / Google Play). */
        fun clearAll(context: Context) {
            listOf(PREFS_NAME, LEGACY_PREFS_NAME).forEach { name ->
                runCatching {
                    context.applicationContext
                        .getSharedPreferences(name, Context.MODE_PRIVATE)
                        .edit()
                        .clear()
                        .commit()
                }
            }
        }
    }
}

/**
 * Disjuntor de seguranca da sessao de outras plataformas:
 * - Bloqueia a sessao apos 3 erros/timeouts consecutivos.
 * - Bloqueia IMEDIATAMENTE na 1a violacao de isolamento.
 */
class PlatformCircuitBreaker(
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

    @Synchronized
    fun recordIsolationViolation(reason: String): Boolean {
        isolationViolations += 1
        locked = true
        lockReason = "isolation_violation: $reason"
        return true
    }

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

/** Contexto imutavel fornecido pelo servico a cada tick ocioso. */
data class PlatformEligibilityContext(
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

data class PlatformGuardDecision(
    val eligible: Boolean,
    val reason: String? = null
)

object PlatformSessionGuard {
    fun evaluate(
        settings: PlatformReaderSettings,
        circuitBreaker: PlatformCircuitBreaker,
        ctx: PlatformEligibilityContext
    ): PlatformGuardDecision {
        if (!settings.isAvailableInBuild) return PlatformGuardDecision(false, "disabled_in_build")
        if (!settings.isMasterEnabled()) return PlatformGuardDecision(false, "master_disabled")
        if (settings.getEnabledPlatforms().isEmpty()) return PlatformGuardDecision(false, "no_enabled_platforms")
        if (circuitBreaker.isLocked()) return PlatformGuardDecision(false, "circuit_breaker_locked")
        if (!ctx.serviceEnabled) return PlatformGuardDecision(false, "service_disabled")
        if (!ctx.licenseValid) return PlatformGuardDecision(false, "license_invalid")
        if (!ctx.screenInteractive) return PlatformGuardDecision(false, "screen_off")
        if (ctx.keyguardLocked) return PlatformGuardDecision(false, "keyguard_locked")
        if (ctx.userPaused) return PlatformGuardDecision(false, "user_paused")
        if (ctx.hasActiveOrQueuedStableRide) return PlatformGuardDecision(false, "active_or_queued_stable_ride")
        if (ctx.hasQuietUberProbeActive) return PlatformGuardDecision(false, "quiet_uber_probe_active")
        if (ctx.hasPendingStableActions) return PlatformGuardDecision(false, "pending_stable_actions")
        if (ctx.hasVisibleStableDriverWindow) return PlatformGuardDecision(false, "stable_driver_visible")
        if (ctx.isOwnSettingsOpen) return PlatformGuardDecision(false, "own_settings_open")
        if (ctx.hasStableOverlayVisible) return PlatformGuardDecision(false, "stable_overlay_visible")
        return PlatformGuardDecision(true, null)
    }
}

enum class PlatformCoordinatorState {
    DISABLED,
    IDLE,
    CAPTURING,
    SHOWING,
    SUSPENDED,
    LOCKED_BY_ERROR
}

/**
 * Coordenador principal de leitura multiplataforma (somente leitura, com card BETA).
 *
 * - Inicializacao lazy: zero threads/ML Kit alocados ate uma janela elegivel aparecer.
 * - Preempcao sincrona via AtomicLong quando Uber/99 assume o primeiro plano ou em pausa.
 * - Cadencia minima >= 1.800 ms respeitando o piso fisico de 1.000 ms do Android.
 * - Suporta SkippedSimilar (64x64 SAD) preservando o overlay atual sem repetir OCR.
 */
class PlatformObserverCoordinator(
    val settings: PlatformReaderSettings,
    val registry: PlatformProfileRegistry = PlatformProfileRegistry.default(),
    private val extractors: Map<LayoutFamily, PlatformCardExtractor> = defaultExtractors(),
    private val frameSource: PlatformFrameCaptureGateway,
    private val overlay: PlatformOverlaySink,
    private val windowResolver: (PlatformProfileRegistry, Set<PlatformId>) -> WindowResolutionResult,
    private val currentExactPackageProvider: () -> String?,
    private val goalsProvider: () -> PlatformGoalSnapshot = { PlatformGoalSnapshot() },
    private val onNewOfferDisplayed: ((PlatformProfile, PlatformCardOffer, OfferVerdict) -> Unit)? = null,
    private val telemetry: PlatformTelemetrySink = PlatformTelemetrySink.NOOP,
    val circuitBreaker: PlatformCircuitBreaker = PlatformCircuitBreaker(),
    private val dedup: OfferObservationDedup = OfferObservationDedup(),
    private val monotonicClock: () -> Long = { SystemClock.elapsedRealtime() },
    private val minCadenceMs: Long = DEFAULT_MIN_CADENCE_MS,
    private val captureTimeoutMs: Long = DEFAULT_CAPTURE_TIMEOUT_MS,
    private val platformExtractors: Map<PlatformId, PlatformCardExtractor> = emptyMap()
) {
    init {
        require(minCadenceMs >= MIN_ALLOWED_CADENCE_MS) {
            "Cadencia deve ser >= ${MIN_ALLOWED_CADENCE_MS} ms (recebido $minCadenceMs ms)"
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
    var state: PlatformCoordinatorState = if (settings.isMasterEnabled()) {
        PlatformCoordinatorState.IDLE
    } else {
        PlatformCoordinatorState.DISABLED
    }
        private set

    val currentGeneration: Long get() = generation.get()

    val lastScreenshotAtMs: Long get() = frameSource.lastScreenshotAtMs

    val lastScreenshotErrorCode: Int get() = frameSource.lastScreenshotErrorCode

    /** Retangulos do overlay (incluindo janela transitoria de 100 ms) para exclusao na Moto. */
    fun currentOverlayExclusionRects(): List<OcrRect> =
        overlay.currentExclusionRects(monotonicClock())

    /** Preempcao sincrona imediata com incremento atomico de geracao e remocao imediata do card. */
    fun preemptNow(@Suppress("UNUSED_PARAMETER") reason: String = "preempt") {
        generation.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        overlay.dismissImmediate()
        dedup.resetAll()
        frameSource.resetVisualState()
        state = when {
            circuitBreaker.isLocked() -> PlatformCoordinatorState.LOCKED_BY_ERROR
            !settings.isMasterEnabled() -> PlatformCoordinatorState.DISABLED
            else -> PlatformCoordinatorState.SUSPENDED
        }
    }

    fun onSettingsChanged() {
        if (!settings.isMasterEnabled() || settings.getEnabledPlatforms().isEmpty()) {
            preemptNow("settings_disabled")
        } else {
            preemptNow("settings_changed")
            if (!circuitBreaker.isLocked()) {
                state = PlatformCoordinatorState.IDLE
            }
        }
    }

    fun onConfigurationChanged() = preemptNow("configuration_changed")

    fun onPauseOrScreenOff() = preemptNow("pause_or_screen_off")

    fun onInterrupt() = preemptNow("service_interrupt")

    fun launchTickIfEligible(
        scope: CoroutineScope,
        eligibility: PlatformEligibilityContext
    ): Boolean {
        if (shutdownFlag.get()) return false
        val guard = PlatformSessionGuard.evaluate(settings, circuitBreaker, eligibility)
        if (!guard.eligible) {
            if (state == PlatformCoordinatorState.SHOWING || state == PlatformCoordinatorState.CAPTURING) {
                preemptNow(guard.reason ?: "ineligible")
            } else {
                state = when {
                    circuitBreaker.isLocked() -> PlatformCoordinatorState.LOCKED_BY_ERROR
                    !settings.isMasterEnabled() -> PlatformCoordinatorState.DISABLED
                    else -> PlatformCoordinatorState.SUSPENDED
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

    suspend fun observeOnce(eligibility: PlatformEligibilityContext): Boolean {
        if (shutdownFlag.get()) return false
        val guard = PlatformSessionGuard.evaluate(settings, circuitBreaker, eligibility)
        if (!guard.eligible) {
            if (state == PlatformCoordinatorState.SHOWING || state == PlatformCoordinatorState.CAPTURING) {
                preemptNow(guard.reason ?: "ineligible")
            } else {
                state = when {
                    circuitBreaker.isLocked() -> PlatformCoordinatorState.LOCKED_BY_ERROR
                    !settings.isMasterEnabled() -> PlatformCoordinatorState.DISABLED
                    else -> PlatformCoordinatorState.SUSPENDED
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
                frameSource.resetVisualState()
                state = PlatformCoordinatorState.SUSPENDED
                return false
            }
            is WindowResolutionResult.NoEligiblePlatformWindow -> {
                overlay.dismissImmediate()
                dedup.onWindowLost()
                frameSource.resetVisualState()
                state = PlatformCoordinatorState.IDLE
                return false
            }
            is WindowResolutionResult.Matched -> resolved
        }

        if (matched.profile.capabilities.allowAutoActions ||
            PlatformProfileRegistry.isProtectedStableDriverPackage(matched.exactPackage)
        ) {
            circuitBreaker.recordIsolationViolation("forbidden_profile_or_package:${matched.exactPackage}")
            preemptNow("isolation_violation")
            return false
        }

        val extractor = platformExtractors[matched.profile.platformId] ?: extractors[matched.profile.layoutFamily]
        if (extractor == null) {
            state = PlatformCoordinatorState.IDLE
            return false
        }

        val myGen = generation.get()
        val expectedPackage = matched.exactPackage
        val expectedPlatform = matched.profile.platformId
        val wasShowing = state == PlatformCoordinatorState.SHOWING
        lastCaptureAttemptMonotonicMs = monotonicClock()
        state = PlatformCoordinatorState.CAPTURING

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
            telemetry.onPlatformObservation(expectedPlatform, parseOk = false, incomplete = false, hadError = true, ocrMs = 0L)
            if (tripped) preemptNow("circuit_breaker_tripped")
            return false
        }

        if (shutdownFlag.get() || circuitBreaker.isLocked() ||
            generation.get() != myGen ||
            currentExactPackageProvider() != expectedPackage
        ) {
            return false
        }

        val observation = when (outcome) {
            is PlatformCaptureOutcome.Success -> outcome.observation
            PlatformCaptureOutcome.SkippedSimilar -> {
                circuitBreaker.recordSuccess()
                state = if (wasShowing) PlatformCoordinatorState.SHOWING else PlatformCoordinatorState.IDLE
                return wasShowing
            }
            PlatformCaptureOutcome.NoTriggerMatch -> {
                overlay.dismissImmediate()
                dedup.onWindowLost()
                frameSource.resetVisualState()
                state = PlatformCoordinatorState.IDLE
                return false
            }
            PlatformCaptureOutcome.CancelledOrStale -> return false
            PlatformCaptureOutcome.SecureWindow -> {
                overlay.dismissImmediate()
                state = PlatformCoordinatorState.SUSPENDED
                return false
            }
            PlatformCaptureOutcome.RateLimited -> {
                state = if (wasShowing) PlatformCoordinatorState.SHOWING else PlatformCoordinatorState.IDLE
                return false
            }
            is PlatformCaptureOutcome.Failed -> {
                val tripped = circuitBreaker.recordError(outcome.reason)
                telemetry.onPlatformObservation(expectedPlatform, parseOk = false, incomplete = false, hadError = true, ocrMs = 0L)
                if (tripped) {
                    preemptNow("circuit_breaker_tripped")
                } else {
                    overlay.dismissImmediate()
                    state = PlatformCoordinatorState.IDLE
                }
                return false
            }
        }

        val extraction = try {
            extractor.extract(observation, matched.profile)
        } catch (t: Throwable) {
            val tripped = circuitBreaker.recordError("extract_exception:${t.javaClass.simpleName}")
            telemetry.onPlatformObservation(expectedPlatform, parseOk = false, incomplete = false, hadError = true, ocrMs = observation.ocrDurationMs)
            if (tripped) preemptNow("circuit_breaker_tripped")
            return false
        }

        if (extraction.offers.any { it.exactPackage != expectedPackage || PlatformProfileRegistry.isProtectedStableDriverPackage(it.exactPackage) }) {
            circuitBreaker.recordIsolationViolation("cross_package_offer_leak")
            preemptNow("isolation_violation")
            return false
        }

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
        telemetry.onPlatformObservation(
            platformId = expectedPlatform,
            parseOk = parseOk,
            incomplete = incomplete,
            hadError = false,
            ocrMs = observation.ocrDurationMs
        )

        val dedupDecision = dedup.processFrame(observation, extraction)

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
            val currentGoals = goalsProvider()
            overlay.show(
                cards = dedupDecision.activeCards,
                profile = matched.profile,
                goals = currentGoals,
                completeness = extraction.completeness,
                prePublishCheck = prePublishCheck
            )
            state = PlatformCoordinatorState.SHOWING
            val newOfferEvent = dedupDecision.events.firstOrNull { it.type == OfferCardEventType.NEW_OFFER }
            val callback = onNewOfferDisplayed
            if (newOfferEvent != null && callback != null) {
                val evaluated = PlatformOfferEvaluator.evaluate(newOfferEvent.card.offer, matched.profile, currentGoals)
                runCatching { callback.invoke(matched.profile, newOfferEvent.card.offer, evaluated.verdict) }
            }
            true
        } else {
            if (dedupDecision.shouldHideOverlay) {
                overlay.dismissImmediate()
            }
            state = if (dedupDecision.suspendedByEmptyOrFailure) {
                PlatformCoordinatorState.SUSPENDED
            } else {
                PlatformCoordinatorState.IDLE
            }
            false
        }
    }

    fun shutdown() {
        if (!shutdownFlag.compareAndSet(false, true)) return
        preemptNow("shutdown")
        settings.stopObserving()
        frameSource.close()
        state = PlatformCoordinatorState.DISABLED
    }

    companion object {
        const val DEFAULT_MIN_CADENCE_MS = 1_800L
        const val MIN_ALLOWED_CADENCE_MS = 1_800L
        const val DEFAULT_CAPTURE_TIMEOUT_MS = 3_500L

        fun defaultExtractors(): Map<LayoutFamily, PlatformCardExtractor> = mapOf(
            LayoutFamily.DELIVERY_SINGLE_CARD to DeliverySingleCardExtractor(),
            LayoutFamily.MULTI_CARD_OFFER_LIST to InDriveExtractor(),
            LayoutFamily.NEGOTIABLE_RIDE_CARD to InDriveExtractor(),
            LayoutFamily.WHITE_LABEL_RIDE_CARD to WhiteLabelRideExtractor()
        )

        fun createForService(
            service: AccessibilityService,
            goalsProvider: () -> PlatformGoalSnapshot = { PlatformGoalSnapshot() },
            telemetry: PlatformTelemetrySink = PlatformTelemetrySink.NOOP,
            registry: PlatformProfileRegistry = PlatformProfileRegistry.default(),
            vehicle: VehicleProfile = VehicleProfile.MOTO
        ): PlatformObserverCoordinator {
            val settings = PlatformReaderSettings(service, vehicle)
            val frameSource = AndroidPlatformFrameSource(service)
            val overlay = PlatformOverlayCard(service)
            return PlatformObserverCoordinator(
                settings = settings,
                registry = registry,
                extractors = defaultExtractors(),
                frameSource = frameSource,
                overlay = overlay,
                windowResolver = { reg, enabled ->
                    PlatformWindowResolver.resolveFromService(service, reg, enabled)
                },
                currentExactPackageProvider = {
                    resolveTopNonOverlayExactPackage(service)
                },
                goalsProvider = goalsProvider,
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
                if (rect.width() <= 0 || rect.height() <= PlatformWindowResolver.MIN_WINDOW_HEIGHT_PX) continue
                if (win.isInPictureInPictureMode) continue
                if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION && rect.width() == rect.height()) continue
                return pkg
            }
            return null
        }
    }
}
