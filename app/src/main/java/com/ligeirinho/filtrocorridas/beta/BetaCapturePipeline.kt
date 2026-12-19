package com.ligeirinho.filtrocorridas.beta

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Instantaneo imutavel de uma janela Android, permitindo testar 100% de BetaWindowResolver na JVM.
 * Preserva exactPackage com a grafia original (case-sensitive) sem lowercase().
 */
data class WindowSnapshot(
    val windowId: Int,
    val type: Int,
    val layer: Int,
    val exactPackage: String?,
    val bounds: OcrRect,
    val isFocused: Boolean = false,
    val isActive: Boolean = false,
    val isInPictureInPicture: Boolean = false
) {
    companion object {
        const val TYPE_APPLICATION = AccessibilityWindowInfo.TYPE_APPLICATION
        const val TYPE_INPUT_METHOD = AccessibilityWindowInfo.TYPE_INPUT_METHOD
        const val TYPE_SYSTEM = AccessibilityWindowInfo.TYPE_SYSTEM
        const val TYPE_ACCESSIBILITY_OVERLAY = AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
    }
}

sealed class WindowResolutionResult {
    data class Matched(
        val windowId: Int,
        val windowLayer: Int,
        val exactPackage: String,
        val profile: BetaPlatformProfile,
        val windowBounds: OcrRect,
        val screenWidth: Int,
        val screenHeight: Int,
        val rotation: Int,
        val ownOverlayScreenRects: List<OcrRect>
    ) : WindowResolutionResult()

    data class PreemptedByStableDriver(val exactPackage: String) : WindowResolutionResult()
    data class AmbiguousOrOccluded(val reason: String) : WindowResolutionResult()
    data class NoEligibleBetaWindow(val reason: String) : WindowResolutionResult()
}

/**
 * Resolvedor de janelas da camada BETA.
 *
 * - Le packageName bruto case-sensitive direto de AccessibilityWindowInfo (nunca chama resolveVisibleDriverState).
 * - Usa WindowMetrics (API 30+) para dimensoes reais de tela.
 * - Rejeita limites vazios, height <= 120 px, bolhas quadradas (w == h quando type != TYPE_APPLICATION),
 *   PiP, janelas ocluidas ou foco ambiguo.
 * - Intersecta windowBounds com o bitmap em AMBOS X e Y, mesmo quando a largura e 100% (FULL).
 */
object BetaWindowResolver {

    const val MIN_WINDOW_HEIGHT_PX = 120
    private const val OCCLUSION_AREA_RATIO_THRESHOLD = 0.25
    private const val OWN_SETTINGS_FULLSCREEN_RATIO = 0.72

    fun resolveFromService(
        service: AccessibilityService,
        registry: BetaProfileRegistry,
        enabledPlatforms: Set<BetaPlatformId>
    ): WindowResolutionResult {
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return WindowResolutionResult.NoEligibleBetaWindow("window_manager_unavailable")
        val metricsBounds = wm.currentWindowMetrics.bounds
        val screenW = metricsBounds.width()
        val screenH = metricsBounds.height()
        if (screenW <= 0 || screenH <= 0) {
            return WindowResolutionResult.AmbiguousOrOccluded("invalid_window_metrics")
        }
        val rotation = runCatching { service.display?.rotation ?: Surface.ROTATION_0 }
            .getOrDefault(Surface.ROTATION_0)

        val rawWindows = runCatching { service.windows }.getOrNull().orEmpty()
        val rect = Rect()
        val snapshots = rawWindows.map { win ->
            win.getBoundsInScreen(rect)
            val rawPkg = runCatching { win.root?.packageName?.toString() }.getOrNull()
            WindowSnapshot(
                windowId = win.id,
                type = win.type,
                layer = win.layer,
                exactPackage = rawPkg,
                bounds = OcrRect(rect.left, rect.top, rect.right, rect.bottom),
                isFocused = win.isFocused,
                isActive = win.isActive,
                isInPictureInPicture = win.isInPictureInPictureMode
            )
        }

        return resolveFromSnapshots(
            windows = snapshots,
            screenWidth = screenW,
            screenHeight = screenH,
            rotation = rotation,
            ownPackageName = service.packageName,
            registry = registry,
            enabledPlatforms = enabledPlatforms
        )
    }

    /**
     * Nucleo puro em Kotlin (100% testavel na JVM) para selecao deterministica de no maximo 1 janela BETA.
     */
    fun resolveFromSnapshots(
        windows: List<WindowSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        rotation: Int = Surface.ROTATION_0,
        ownPackageName: String,
        registry: BetaProfileRegistry,
        enabledPlatforms: Set<BetaPlatformId>
    ): WindowResolutionResult {
        if (screenWidth <= 0 || screenHeight <= 0) {
            return WindowResolutionResult.AmbiguousOrOccluded("invalid_screen_dimensions")
        }
        if (enabledPlatforms.isEmpty()) {
            return WindowResolutionResult.NoEligibleBetaWindow("no_enabled_platforms")
        }

        val sorted = windows.sortedByDescending { it.layer }
        val ownOverlayRects = mutableListOf<OcrRect>()
        val occludersAbove = mutableListOf<WindowSnapshot>()

        // 1. Primeira passagem: coleta TODOS os nossos overlays (card BETA, pill flutuante, chip de trava)
        //    e verifica se ha qualquer janela visivel da camada estavel (Uber/99) -> preempcao imediata!
        for (win in sorted) {
            val pkg = win.exactPackage
            if (pkg == ownPackageName && win.type == WindowSnapshot.TYPE_ACCESSIBILITY_OVERLAY) {
                if (!win.bounds.isEmpty) ownOverlayRects.add(win.bounds)
                continue
            }
            if (pkg != null && BetaProfileRegistry.isProtectedStableDriverPackage(pkg)) {
                if (!win.bounds.isEmpty && win.bounds.height > MIN_WINDOW_HEIGHT_PX && !isSquareFloatingBubble(win)) {
                    return WindowResolutionResult.PreemptedByStableDriver(pkg)
                }
            }
        }

        val ownSettingsMinHeight = (screenHeight * OWN_SETTINGS_FULLSCREEN_RATIO).toInt()
        val eligibleCandidates = mutableListOf<Pair<WindowSnapshot, BetaPlatformProfile>>()

        // 2. Segunda passagem em ordem decrescente de layer: encontra a janela BETA mais alta elegivel
        //    e checa oclusao / foco ambiguo / tela propria de configuracoes acima.
        for (win in sorted) {
            val pkg = win.exactPackage
            if (pkg == ownPackageName && win.type == WindowSnapshot.TYPE_ACCESSIBILITY_OVERLAY) {
                continue
            }
            if (win.bounds.isEmpty) continue
            if (win.bounds.height <= MIN_WINDOW_HEIGHT_PX) continue
            if (win.isInPictureInPicture) continue
            if (isSquareFloatingBubble(win)) continue

            // Nossa propria tela cheia de ajustes acima bloqueia a BETA.
            if (pkg == ownPackageName && win.type == WindowSnapshot.TYPE_APPLICATION && win.bounds.height >= ownSettingsMinHeight) {
                return WindowResolutionResult.AmbiguousOrOccluded("own_settings_foreground")
            }

            // Teclado aberto (IME) ou dialogo de sistema cobrindo a tela torna o layout incerto.
            if (win.type == WindowSnapshot.TYPE_INPUT_METHOD) {
                occludersAbove.add(win)
                continue
            }

            // Correspondencia ESTRITAMENTE case-sensitive (exactPackage).
            val matchingProfiles = registry.findByExactPackage(pkg, onlyPilotReady = false)
                .filter { it.platformId in enabledPlatforms }

            if (matchingProfiles.isNotEmpty()) {
                if (matchingProfiles.size > 1) {
                    return WindowResolutionResult.AmbiguousOrOccluded("multiple_beta_profiles_matched")
                }
                val profile = matchingProfiles[0]
                if (isOccludedByHigherWindows(win.bounds, occludersAbove)) {
                    return WindowResolutionResult.AmbiguousOrOccluded("candidate_occluded_by_higher_window")
                }
                eligibleCandidates.add(win to profile)
                // Continua inspecionando apenas se houver outra janela BETA de mesmo layer em split-screen ambiguo
                continue
            }

            // Qualquer outra janela de app ou dialogo de sistema relevante acima conta como potencial oclusor.
            if (win.type == WindowSnapshot.TYPE_APPLICATION || win.type == WindowSnapshot.TYPE_SYSTEM) {
                occludersAbove.add(win)
            }
        }

        if (eligibleCandidates.isEmpty()) {
            return WindowResolutionResult.NoEligibleBetaWindow("no_matching_beta_window")
        }

        // Se ha duas janelas BETA visiveis no mesmo layer sem foco inequivoco -> foco ambiguo.
        val chosen = if (eligibleCandidates.size == 1) {
            eligibleCandidates[0]
        } else {
            val topLayer = eligibleCandidates.maxOf { it.first.layer }
            val topLayerMatches = eligibleCandidates.filter { it.first.layer == topLayer }
            if (topLayerMatches.size == 1) {
                topLayerMatches[0]
            } else {
                val focused = topLayerMatches.filter { it.first.isFocused || it.first.isActive }
                if (focused.size == 1) {
                    focused[0]
                } else {
                    return WindowResolutionResult.AmbiguousOrOccluded("ambiguous_focus_between_beta_windows")
                }
            }
        }

        val (win, profile) = chosen
        val rawPkg = win.exactPackage
            ?: return WindowResolutionResult.NoEligibleBetaWindow("missing_package")

        // Verifica se a janela tem intersecao valida com a tela real nos dois eixos (X e Y).
        val screenRect = OcrRect(0, 0, screenWidth, screenHeight)
        val clampedWindow = win.bounds.intersect(screenRect)
            ?: return WindowResolutionResult.AmbiguousOrOccluded("window_outside_screen")
        if (clampedWindow.height <= MIN_WINDOW_HEIGHT_PX) {
            return WindowResolutionResult.AmbiguousOrOccluded("clamped_window_too_short")
        }

        return WindowResolutionResult.Matched(
            windowId = win.windowId,
            windowLayer = win.layer,
            exactPackage = rawPkg,
            profile = profile,
            windowBounds = clampedWindow,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            rotation = rotation,
            ownOverlayScreenRects = ownOverlayRects
        )
    }

    /**
     * Calcula o recorte da janela no espaco do bitmap intersectando em AMBOS X e Y,
     * inclusive quando a largura da janela for 100% da tela (corrige a falha de FULL do GigU).
     */
    fun computeCropTransform(
        windowBounds: OcrRect,
        screenWidth: Int,
        screenHeight: Int,
        bitmapWidth: Int,
        bitmapHeight: Int
    ): CoordinateTransform? {
        if (windowBounds.isEmpty || screenWidth <= 0 || screenHeight <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) {
            return null
        }
        val scaleX = bitmapWidth.toDouble() / screenWidth.toDouble()
        val scaleY = bitmapHeight.toDouble() / screenHeight.toDouble()

        val rawLeft = floor(windowBounds.left * scaleX).toInt()
        val rawTop = floor(windowBounds.top * scaleY).toInt()
        val rawRight = ceil(windowBounds.right * scaleX).toInt()
        val rawBottom = ceil(windowBounds.bottom * scaleY).toInt()

        val bitmapRect = OcrRect(0, 0, bitmapWidth, bitmapHeight)
        val crop = OcrRect(rawLeft, rawTop, rawRight, rawBottom).intersect(bitmapRect) ?: return null
        if (crop.width <= 0 || crop.height <= 0) return null

        return CoordinateTransform(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            bitmapWidth = bitmapWidth,
            bitmapHeight = bitmapHeight,
            cropInBitmap = crop
        )
    }

    private fun isSquareFloatingBubble(win: WindowSnapshot): Boolean =
        win.type != WindowSnapshot.TYPE_APPLICATION &&
            win.bounds.width > 0 &&
            win.bounds.width == win.bounds.height

    private fun isOccludedByHigherWindows(candidate: OcrRect, occluders: List<WindowSnapshot>): Boolean {
        for (occ in occluders) {
            val inter = candidate.intersect(occ.bounds) ?: continue
            // Qualquer janela superior cobrindo o centro ou >= 25% da area do cartao torna a leitura insegura.
            if (occ.bounds.contains(candidate.centerX, candidate.centerY)) return true
            if (candidate.overlapRatioOverSelf(inter) >= OCCLUSION_AREA_RATIO_THRESHOLD) return true
        }
        return false
    }
}

data class OverlayFilterResult(
    val keptLines: List<OcrLine>,
    val droppedLines: List<OcrLine>
) {
    val hadExclusion: Boolean get() = droppedLines.isNotEmpty()
}

/**
 * Exclusao de overlays proprios (BetaObservationOverlay, pill flutuante, chip de trava)
 * em nivel de Text.Line — NUNCA descarta TextBlock inteiro!
 */
object OverlayExclusion {

    const val DEFAULT_OUTWARD_MARGIN_PX = 2

    fun mapScreenRectsToCropOutward(
        overlayScreenRects: List<OcrRect>,
        transform: CoordinateTransform,
        marginPx: Int = DEFAULT_OUTWARD_MARGIN_PX
    ): List<OcrRect> {
        if (!transform.isValid || overlayScreenRects.isEmpty()) return emptyList()
        return overlayScreenRects.mapNotNull { rect ->
            transform.screenToCropOutward(rect, marginPx = marginPx)
        }
    }

    /**
     * Filtra rigorosamente no nivel de OcrLine (correspondente a ML Kit Text.Line).
     * Linhas vizinhas no mesmo bloco visual fora da area mascarada sao preservadas intactas.
     */
    fun filterLines(
        lines: List<OcrLine>,
        excludedRectsInCrop: List<OcrRect>
    ): OverlayFilterResult {
        if (excludedRectsInCrop.isEmpty() || lines.isEmpty()) {
            return OverlayFilterResult(keptLines = lines, droppedLines = emptyList())
        }
        val kept = mutableListOf<OcrLine>()
        val dropped = mutableListOf<OcrLine>()
        for (line in lines) {
            val hitsOverlay = !line.box.isEmpty && excludedRectsInCrop.any { mask -> line.box.intersects(mask) }
            if (hitsOverlay) {
                dropped.add(line)
            } else {
                kept.add(line)
            }
        }
        return OverlayFilterResult(keptLines = kept, droppedLines = dropped)
    }

    /** Extrai OcrLines imutaveis em nivel de Text.Line a partir do resultado do ML Kit. */
    fun extractLinesFromMlKitText(text: Text): List<OcrLine> {
        val out = mutableListOf<OcrLine>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                val box = OcrRect(r.left, r.top, r.right, r.bottom)
                if (!box.isEmpty && line.text.isNotBlank()) {
                    out.add(OcrLine(text = line.text, box = box))
                }
            }
        }
        return out
    }
}

sealed class BetaCaptureOutcome {
    data class Success(val observation: BetaScreenObservation) : BetaCaptureOutcome()
    data object SecureWindow : BetaCaptureOutcome()
    data object RateLimited : BetaCaptureOutcome()
    data class Failed(val reason: String, val errorCode: Int = 0) : BetaCaptureOutcome()
    data object CancelledOrStale : BetaCaptureOutcome()
}

/**
 * Interface isolada de captura+OCR para a camada BETA (injetavel em testes JVM sem Android/ML Kit).
 */
interface BetaFrameCaptureGateway {
    val lastScreenshotAtMs: Long
    val lastScreenshotErrorCode: Int

    suspend fun captureAndRecognize(
        matchedWindow: WindowResolutionResult.Matched,
        sessionGen: Long,
        extraOverlayScreenRects: List<OcrRect>,
        timeoutMs: Long,
        isStillValid: () -> Boolean
    ): BetaCaptureOutcome

    fun close()
}

/**
 * Fonte de quadros Android totalmente isolada para a camada BETA:
 * - Executor single-thread dedicado "BetaCaptura" (criado sob demanda, nunca compartilha "CapturaDeTela").
 * - Instancia dedicada de ML Kit TextRecognizer (nunca compartilha textRecognizer da Moto).
 * - Callback proprio de AccessibilityService.takeScreenshot (NUNCA toca em ServiceScreenCapture.kt nem muta seus campos).
 * - Recicla o Bitmap recortado SOMENTE dentro de addOnCompleteListener do ML Kit (NUNCA em finally de coroutine cancelada!).
 */
class AndroidBetaFrameSource(
    private val service: AccessibilityService,
    private val monotonicClock: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClock: () -> Long = { System.currentTimeMillis() }
) : BetaFrameCaptureGateway {

    @Volatile
    override var lastScreenshotAtMs: Long = 0L
        private set

    @Volatile
    override var lastScreenshotErrorCode: Int = 0
        private set

    private val frameCounter = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    private val executorLazy = lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "BetaCaptura").apply { isDaemon = true }
        }
    }

    private val recognizerLazy = lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private fun executor(): ExecutorService = executorLazy.value
    private fun recognizer(): TextRecognizer = recognizerLazy.value

    override suspend fun captureAndRecognize(
        matchedWindow: WindowResolutionResult.Matched,
        sessionGen: Long,
        extraOverlayScreenRects: List<OcrRect>,
        timeoutMs: Long,
        isStillValid: () -> Boolean
    ): BetaCaptureOutcome {
        if (closed.get() || !isStillValid()) return BetaCaptureOutcome.CancelledOrStale

        val shot = takeSoftwareScreenshot(timeoutMs)
        if (!isStillValid()) {
            if (shot is RawShotResult.Ok && !shot.bitmap.isRecycled) {
                shot.bitmap.recycle()
            }
            return BetaCaptureOutcome.CancelledOrStale
        }

        val fullBitmap = when (shot) {
            is RawShotResult.Ok -> shot.bitmap
            is RawShotResult.Failure -> return when (shot.errorCode) {
                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> BetaCaptureOutcome.SecureWindow
                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> BetaCaptureOutcome.RateLimited
                else -> BetaCaptureOutcome.Failed("take_screenshot_error_${shot.errorCode}", shot.errorCode)
            }
            RawShotResult.TimedOut -> return BetaCaptureOutcome.Failed("take_screenshot_timeout")
        }

        val transform = BetaWindowResolver.computeCropTransform(
            windowBounds = matchedWindow.windowBounds,
            screenWidth = matchedWindow.screenWidth,
            screenHeight = matchedWindow.screenHeight,
            bitmapWidth = fullBitmap.width,
            bitmapHeight = fullBitmap.height
        )
        if (transform == null) {
            if (!fullBitmap.isRecycled) fullBitmap.recycle()
            return BetaCaptureOutcome.Failed("invalid_crop_transform")
        }

        val crop = transform.cropInBitmap
        val croppedBitmap: Bitmap = try {
            Bitmap.createBitmap(fullBitmap, crop.left, crop.top, crop.width, crop.height)
        } catch (e: Throwable) {
            if (!fullBitmap.isRecycled) fullBitmap.recycle()
            return BetaCaptureOutcome.Failed("crop_failed_${e.javaClass.simpleName}")
        }
        if (croppedBitmap !== fullBitmap && !fullBitmap.isRecycled) {
            fullBitmap.recycle()
        }

        if (!isStillValid() || closed.get()) {
            if (!croppedBitmap.isRecycled) croppedBitmap.recycle()
            return BetaCaptureOutcome.CancelledOrStale
        }

        // A partir daqui, o ciclo de vida de croppedBitmap pertence EXCLUSIVAMENTE ao addOnCompleteListener do ML Kit.
        val ocrStartMs = monotonicClock()
        val mlKitText = recognizeAndRecycleOnComplete(croppedBitmap, timeoutMs)
        val ocrElapsedMs = (monotonicClock() - ocrStartMs).coerceAtLeast(0L)

        if (!isStillValid() || closed.get()) {
            return BetaCaptureOutcome.CancelledOrStale
        }
        if (mlKitText == null) {
            return BetaCaptureOutcome.Failed("mlkit_ocr_failed_or_timeout")
        }

        val rawLines = OverlayExclusion.extractLinesFromMlKitText(mlKitText)
        val allOwnOverlays = matchedWindow.ownOverlayScreenRects + extraOverlayScreenRects
        val excludedInCrop = OverlayExclusion.mapScreenRectsToCropOutward(allOwnOverlays, transform)
        val filtered = OverlayExclusion.filterLines(rawLines, excludedInCrop)

        val observation = BetaScreenObservation(
            sessionGen = sessionGen,
            frameId = frameCounter.incrementAndGet(),
            monotonicMs = monotonicClock(),
            exactPackage = matchedWindow.exactPackage,
            windowId = matchedWindow.windowId,
            windowLayer = matchedWindow.windowLayer,
            rotation = matchedWindow.rotation,
            screenWidth = matchedWindow.screenWidth,
            screenHeight = matchedWindow.screenHeight,
            windowBounds = matchedWindow.windowBounds,
            cropBounds = OcrRect(0, 0, crop.width, crop.height),
            excludedRectsInCrop = excludedInCrop,
            ocrLines = filtered.keptLines,
            quality = if (filtered.keptLines.isEmpty()) ObservationQuality.EMPTY else ObservationQuality.GOOD,
            ocrDurationMs = ocrElapsedMs
        )
        return BetaCaptureOutcome.Success(observation)
    }

    private sealed class RawShotResult {
        data class Ok(val bitmap: Bitmap) : RawShotResult()
        data class Failure(val errorCode: Int) : RawShotResult()
        data object TimedOut : RawShotResult()
    }

    private suspend fun takeSoftwareScreenshot(timeoutMs: Long): RawShotResult {
        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                try {
                    service.takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        executor(),
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val hwBuffer = screenshot.hardwareBuffer
                                var hwBitmap: Bitmap? = null
                                try {
                                    hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    val softBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                    lastScreenshotAtMs = wallClock()
                                    lastScreenshotErrorCode = 0
                                    if (cont.isActive && softBitmap != null) {
                                        cont.resume(RawShotResult.Ok(softBitmap))
                                    } else {
                                        if (softBitmap != null && !softBitmap.isRecycled) softBitmap.recycle()
                                        if (cont.isActive) cont.resume(RawShotResult.Failure(-1))
                                    }
                                } catch (_: Throwable) {
                                    if (cont.isActive) cont.resume(RawShotResult.Failure(-2))
                                } finally {
                                    if (hwBitmap != null && !hwBitmap.isRecycled) hwBitmap.recycle()
                                    runCatching { hwBuffer.close() }
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                lastScreenshotErrorCode = errorCode
                                if (cont.isActive) {
                                    cont.resume(RawShotResult.Failure(errorCode))
                                }
                            }
                        }
                    )
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(RawShotResult.Failure(-3))
                }
            }
        }
        return result ?: RawShotResult.TimedOut
    }

    /**
     * Executa ML Kit garantindo que croppedBitmap seja reciclado EXCLUSIVAMENTE no addOnCompleteListener
     * (jamais no finally da coroutine sob cancelamento/timeout, evitando crash nativo).
     */
    private suspend fun recognizeAndRecycleOnComplete(bitmap: Bitmap, timeoutMs: Long): Text? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val image = try {
                    InputImage.fromBitmap(bitmap, 0)
                } catch (_: Throwable) {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    if (cont.isActive) cont.resume(null)
                    return@suspendCancellableCoroutine
                }

                try {
                    recognizer().process(image)
                        .addOnSuccessListener { result ->
                            if (cont.isActive) cont.resume(result)
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume(null)
                        }
                        .addOnCanceledListener {
                            if (cont.isActive) cont.resume(null)
                        }
                        .addOnCompleteListener {
                            if (!bitmap.isRecycled) {
                                runCatching { bitmap.recycle() }
                            }
                        }
                } catch (_: Throwable) {
                    if (!bitmap.isRecycled) runCatching { bitmap.recycle() }
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (recognizerLazy.isInitialized()) {
            runCatching { recognizerLazy.value.close() }
        }
        if (executorLazy.isInitialized()) {
            runCatching { executorLazy.value.shutdownNow() }
        }
    }
}
