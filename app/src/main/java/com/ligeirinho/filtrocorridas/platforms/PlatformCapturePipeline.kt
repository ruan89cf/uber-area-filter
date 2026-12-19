package com.ligeirinho.filtrocorridas.platforms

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
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Instantaneo imutavel de uma janela Android, permitindo testar 100% de PlatformWindowResolver na JVM.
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
        val profile: PlatformProfile,
        val windowBounds: OcrRect,
        val screenWidth: Int,
        val screenHeight: Int,
        val rotation: Int,
        val ownOverlayScreenRects: List<OcrRect>
    ) : WindowResolutionResult()

    data class PreemptedByStableDriver(val exactPackage: String) : WindowResolutionResult()
    data class AmbiguousOrOccluded(val reason: String) : WindowResolutionResult()
    data class NoEligiblePlatformWindow(val reason: String) : WindowResolutionResult()
}

/**
 * Resolvedor de janelas para plataformas externas em modo somente leitura.
 *
 * - Le packageName bruto case-sensitive direto de AccessibilityWindowInfo.
 * - Usa WindowMetrics (API 30+) para dimensoes reais de tela.
 * - Rejeita limites vazios, height <= 120 px, bolhas quadradas (type != TYPE_APPLICATION),
 *   PiP, janelas ocluidas ou foco ambiguo.
 * - Intersecta windowBounds com o bitmap em AMBOS X e Y, mesmo quando a largura e 100% da tela.
 */
object PlatformWindowResolver {

    const val MIN_WINDOW_HEIGHT_PX = 120
    private const val OCCLUSION_AREA_RATIO_THRESHOLD = 0.25
    private const val OWN_SETTINGS_FULLSCREEN_RATIO = 0.72

    fun resolveFromService(
        service: AccessibilityService,
        registry: PlatformProfileRegistry,
        enabledPlatforms: Set<PlatformId>
    ): WindowResolutionResult {
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return WindowResolutionResult.NoEligiblePlatformWindow("window_manager_unavailable")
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
     * Nucleo puro em Kotlin (100% testavel na JVM) para selecao deterministica de no maximo 1 janela externa.
     */
    fun resolveFromSnapshots(
        windows: List<WindowSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        rotation: Int = Surface.ROTATION_0,
        ownPackageName: String,
        registry: PlatformProfileRegistry,
        enabledPlatforms: Set<PlatformId>
    ): WindowResolutionResult {
        if (screenWidth <= 0 || screenHeight <= 0) {
            return WindowResolutionResult.AmbiguousOrOccluded("invalid_screen_dimensions")
        }
        if (enabledPlatforms.isEmpty()) {
            return WindowResolutionResult.NoEligiblePlatformWindow("no_enabled_platforms")
        }

        val sorted = windows.sortedByDescending { it.layer }
        val ownOverlayRects = mutableListOf<OcrRect>()
        val occludersAbove = mutableListOf<WindowSnapshot>()

        // 1. Coleta nossos overlays e verifica se ha qualquer janela visivel de Uber/99 -> preempcao imediata!
        for (win in sorted) {
            val pkg = win.exactPackage
            if (pkg == ownPackageName && win.type == WindowSnapshot.TYPE_ACCESSIBILITY_OVERLAY) {
                if (!win.bounds.isEmpty) ownOverlayRects.add(win.bounds)
                continue
            }
            if (pkg != null && PlatformProfileRegistry.isProtectedStableDriverPackage(pkg)) {
                if (!win.bounds.isEmpty && win.bounds.height > MIN_WINDOW_HEIGHT_PX && !isSquareFloatingBubble(win)) {
                    return WindowResolutionResult.PreemptedByStableDriver(pkg)
                }
            }
        }

        val ownSettingsMinHeight = (screenHeight * OWN_SETTINGS_FULLSCREEN_RATIO).toInt()
        val eligibleCandidates = mutableListOf<Pair<WindowSnapshot, PlatformProfile>>()

        // 2. Encontra a janela elegivel mais alta e checa oclusao / foco ambiguo / ajustes proprios acima.
        for (win in sorted) {
            val pkg = win.exactPackage
            if (pkg == ownPackageName && win.type == WindowSnapshot.TYPE_ACCESSIBILITY_OVERLAY) {
                continue
            }
            if (win.bounds.isEmpty) continue
            if (win.bounds.height <= MIN_WINDOW_HEIGHT_PX) continue
            if (win.isInPictureInPicture) continue
            if (isSquareFloatingBubble(win)) continue

            if (pkg == ownPackageName && win.type == WindowSnapshot.TYPE_APPLICATION && win.bounds.height >= ownSettingsMinHeight) {
                return WindowResolutionResult.AmbiguousOrOccluded("own_settings_foreground")
            }

            if (win.type == WindowSnapshot.TYPE_INPUT_METHOD) {
                occludersAbove.add(win)
                continue
            }

            val matchingProfiles = registry.findByExactPackage(pkg, onlyPilotReady = false)
                .filter { it.platformId in enabledPlatforms }

            if (matchingProfiles.isNotEmpty()) {
                if (matchingProfiles.size > 1) {
                    return WindowResolutionResult.AmbiguousOrOccluded("multiple_profiles_matched")
                }
                val profile = matchingProfiles[0]
                if (isOccludedByHigherWindows(win.bounds, occludersAbove)) {
                    return WindowResolutionResult.AmbiguousOrOccluded("candidate_occluded_by_higher_window")
                }
                eligibleCandidates.add(win to profile)
                continue
            }

            if (win.type == WindowSnapshot.TYPE_APPLICATION || win.type == WindowSnapshot.TYPE_SYSTEM) {
                occludersAbove.add(win)
            }
        }

        if (eligibleCandidates.isEmpty()) {
            return WindowResolutionResult.NoEligiblePlatformWindow("no_matching_platform_window")
        }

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
                    return WindowResolutionResult.AmbiguousOrOccluded("ambiguous_focus_between_windows")
                }
            }
        }

        val (win, profile) = chosen
        val rawPkg = win.exactPackage
            ?: return WindowResolutionResult.NoEligiblePlatformWindow("missing_package")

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
     * inclusive quando a largura da janela cobre 100% da tela.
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
 * Exclusao de overlays proprios e ruido monetario da barra de status
 * em nivel de Text.Line — NUNCA descarta TextBlock inteiro.
 */
object OverlayExclusion {

    const val DEFAULT_OUTWARD_MARGIN_PX = 2
    const val TOP_STATUS_BAR_RATIO = 0.075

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
     * Descarta linhas monetarias ("R$", "$", "€") presas nos 7,5% superiores da janela
     * (barra de status / notificacoes bancarias), preservando linhas nao monetarias.
     */
    fun filterTopStatusBarNoise(lines: List<OcrLine>, cropHeight: Int): OverlayFilterResult {
        if (lines.isEmpty() || cropHeight <= 0) {
            return OverlayFilterResult(keptLines = lines, droppedLines = emptyList())
        }
        val cutoffY = (cropHeight * TOP_STATUS_BAR_RATIO).roundToInt()
        val kept = mutableListOf<OcrLine>()
        val dropped = mutableListOf<OcrLine>()
        for (line in lines) {
            val inTopBand = !line.box.isEmpty && line.box.top <= cutoffY
            val hasCurrency = "R$" in line.text || "$" in line.text || "€" in line.text
            if (inTopBand && hasCurrency) {
                dropped.add(line)
            } else {
                kept.add(line)
            }
        }
        return OverlayFilterResult(keptLines = kept, droppedLines = dropped)
    }

    /**
     * Filtra rigorosamente no nivel de OcrLine (correspondente a ML Kit Text.Line).
     * Linhas vizinhas fora da area mascarada sao preservadas intactas.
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

sealed class PlatformCaptureOutcome {
    data class Success(val observation: PlatformScreenObservation) : PlatformCaptureOutcome()
    data object SkippedSimilar : PlatformCaptureOutcome()
    data object NoTriggerMatch : PlatformCaptureOutcome()
    data object SecureWindow : PlatformCaptureOutcome()
    data object RateLimited : PlatformCaptureOutcome()
    data class Failed(val reason: String, val errorCode: Int = 0) : PlatformCaptureOutcome()
    data object CancelledOrStale : PlatformCaptureOutcome()
}

/**
 * Gatilho opcional por viewIdResourceName antes do takeScreenshot:
 * - Quando triggerViewIds esta vazio, sempre permite captura (comportamento padrao).
 * - Quando preenchido, percorre a arvore com limite seguro (<= 120 nos, profundidade <= 10)
 *   para evitar tirar print enquanto nao ha cartao de oferta na tela.
 */
object PlatformTriggerGate {
    private const val MAX_VISITED_NODES = 120
    private const val MAX_DEPTH = 10

    fun matchesAnyTrigger(
        observedViewIds: Collection<String>,
        configuredTriggers: List<String>
    ): Boolean {
        if (configuredTriggers.isEmpty()) return true
        if (observedViewIds.isEmpty()) return false
        val wanted = configuredTriggers.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (wanted.isEmpty()) return true
        return observedViewIds.any { id -> id in wanted }
    }

    fun windowMatchesTriggers(
        service: AccessibilityService,
        windowId: Int,
        configuredTriggers: List<String>
    ): Boolean {
        if (configuredTriggers.isEmpty()) return true
        val wanted = configuredTriggers.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (wanted.isEmpty()) return true

        val targetWindow = runCatching { service.windows }.getOrNull()
            ?.firstOrNull { it.id == windowId } ?: return true
        val root = runCatching { targetWindow.root }.getOrNull() ?: return true

        val queue = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        var matched = false
        try {
            while (queue.isNotEmpty() && visited < MAX_VISITED_NODES) {
                val (node, depth) = queue.removeFirst()
                visited++
                val viewId = runCatching { node.viewIdResourceName }.getOrNull()
                if (viewId != null && viewId in wanted) {
                    matched = true
                    break
                }
                if (depth < MAX_DEPTH) {
                    val count = runCatching { node.childCount }.getOrDefault(0)
                    for (i in 0 until count) {
                        val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                        queue.add(child to (depth + 1))
                    }
                }
                if (node !== root && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    runCatching { node.recycle() }
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                val (node, _) = queue.removeFirst()
                if (node !== root && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    runCatching { node.recycle() }
                }
            }
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                runCatching { root.recycle() }
            }
        }
        return matched
    }
}

/**
 * Interface isolada de captura+OCR para plataformas externas (injetavel em testes JVM).
 */
interface PlatformFrameCaptureGateway {
    val lastScreenshotAtMs: Long
    val lastScreenshotErrorCode: Int

    suspend fun captureAndRecognize(
        matchedWindow: WindowResolutionResult.Matched,
        sessionGen: Long,
        extraOverlayScreenRects: List<OcrRect>,
        timeoutMs: Long,
        isStillValid: () -> Boolean
    ): PlatformCaptureOutcome

    fun resetVisualState() = Unit

    fun close()
}

/**
 * Fonte de quadros Android isolada para plataformas externas:
 * - Executor single-thread dedicado "CapturaPlataformas" (criado sob demanda).
 * - Instancia dedicada de ML Kit TextRecognizer (nao compartilha textRecognizer da Moto).
 * - Comparador visual 64x64 (FrameSimilarityGate) para economizar OCR em quadros parados.
 * - Escala adaptativa por EMA da altura mediana das linhas (~32 px alvo) + 2a passagem 0.9x no mesmo recorte.
 * - Recicla cada Bitmap entregue ao ML Kit SOMENTE dentro de addOnCompleteListener.
 */
class AndroidPlatformFrameSource(
    private val service: AccessibilityService,
    private val similarityGate: FrameSimilarityGate = FrameSimilarityGate(),
    private val scalePlanner: AdaptiveScalePlanner = AdaptiveScalePlanner(),
    private val monotonicClock: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClock: () -> Long = { System.currentTimeMillis() }
) : PlatformFrameCaptureGateway {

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
            Thread(runnable, "CapturaPlataformas").apply { isDaemon = true }
        }
    }

    private val recognizerLazy = lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private fun executor(): ExecutorService = executorLazy.value
    private fun recognizer(): TextRecognizer = recognizerLazy.value

    override fun resetVisualState() {
        similarityGate.reset()
    }

    override suspend fun captureAndRecognize(
        matchedWindow: WindowResolutionResult.Matched,
        sessionGen: Long,
        extraOverlayScreenRects: List<OcrRect>,
        timeoutMs: Long,
        isStillValid: () -> Boolean
    ): PlatformCaptureOutcome {
        if (closed.get() || !isStillValid()) return PlatformCaptureOutcome.CancelledOrStale

        // Gatilho opcional por viewIdResourceName: evita consumir takeScreenshot quando nao ha oferta visivel.
        if (matchedWindow.profile.triggerViewIds.isNotEmpty() &&
            !PlatformTriggerGate.windowMatchesTriggers(
                service = service,
                windowId = matchedWindow.windowId,
                configuredTriggers = matchedWindow.profile.triggerViewIds
            )
        ) {
            return PlatformCaptureOutcome.NoTriggerMatch
        }

        val shot = takeSoftwareScreenshot(timeoutMs)
        if (!isStillValid()) {
            if (shot is RawShotResult.Ok && !shot.bitmap.isRecycled) {
                shot.bitmap.recycle()
            }
            return PlatformCaptureOutcome.CancelledOrStale
        }

        val fullBitmap = when (shot) {
            is RawShotResult.Ok -> shot.bitmap
            is RawShotResult.Failure -> return when (shot.errorCode) {
                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> PlatformCaptureOutcome.SecureWindow
                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> PlatformCaptureOutcome.RateLimited
                else -> PlatformCaptureOutcome.Failed("take_screenshot_error_${shot.errorCode}", shot.errorCode)
            }
            RawShotResult.TimedOut -> return PlatformCaptureOutcome.Failed("take_screenshot_timeout")
        }

        val transform = PlatformWindowResolver.computeCropTransform(
            windowBounds = matchedWindow.windowBounds,
            screenWidth = matchedWindow.screenWidth,
            screenHeight = matchedWindow.screenHeight,
            bitmapWidth = fullBitmap.width,
            bitmapHeight = fullBitmap.height
        )
        if (transform == null) {
            if (!fullBitmap.isRecycled) fullBitmap.recycle()
            return PlatformCaptureOutcome.Failed("invalid_crop_transform")
        }

        val crop = transform.cropInBitmap
        val croppedBitmap: Bitmap = try {
            Bitmap.createBitmap(fullBitmap, crop.left, crop.top, crop.width, crop.height)
        } catch (e: Throwable) {
            if (!fullBitmap.isRecycled) fullBitmap.recycle()
            return PlatformCaptureOutcome.Failed("crop_failed_${e.javaClass.simpleName}")
        }
        if (croppedBitmap !== fullBitmap && !fullBitmap.isRecycled) {
            fullBitmap.recycle()
        }

        if (!isStillValid() || closed.get()) {
            if (!croppedBitmap.isRecycled) croppedBitmap.recycle()
            return PlatformCaptureOutcome.CancelledOrStale
        }

        // 1. Pula OCR em quadros praticamente identicos (64x64 tons de cinza) dentro do limite de refresh.
        val nowMono = monotonicClock()
        val lumaSignature = runCatching { AndroidBitmapPreprocessor.computeLumaSignature(croppedBitmap) }.getOrNull()
        if (lumaSignature != null && similarityGate.shouldSkip(
                windowId = matchedWindow.windowId,
                exactPackage = matchedWindow.exactPackage,
                cropWidth = crop.width,
                cropHeight = crop.height,
                signature = lumaSignature,
                nowMonotonicMs = nowMono
            )
        ) {
            if (!croppedBitmap.isRecycled) croppedBitmap.recycle()
            return PlatformCaptureOutcome.SkippedSimilar
        }

        // 2. Planejamento adaptativo de escala (alvo ~32 px de altura de texto, retrato 1080 / paisagem 1920, teto 5,2 MP).
        val plan = scalePlanner.planScale(crop.width, crop.height, matchedWindow.exactPackage)
        val ocrStartMs = monotonicClock()

        val pass1Input = runCatching {
            if (plan.requiresResize) {
                val scaled = AndroidBitmapPreprocessor.scaleIfNeeded(croppedBitmap, plan.targetWidth, plan.targetHeight)
                if (scaled !== croppedBitmap) {
                    scaled
                } else {
                    croppedBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: croppedBitmap
                }
            } else {
                croppedBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: croppedBitmap
            }
        }.getOrElse {
            if (!croppedBitmap.isRecycled) croppedBitmap.recycle()
            return PlatformCaptureOutcome.Failed("pass1_bitmap_failed")
        }
        // Se plan.requiresResize criou bitmap intermediario diferente da copia, o GC cuida apenas apos liberar a copia;
        // mas para nao manter intermediario vivo, reciclamos croppedBitmap somente se nao precisarmos da 2a passagem.
        val pass1Text = recognizeAndRecycleOnComplete(pass1Input, timeoutMs)
        var bestLines = if (pass1Text != null) {
            AdaptiveScalePlanner.unscaleLines(
                lines = OverlayExclusion.extractLinesFromMlKitText(pass1Text),
                scale = plan.scale,
                cropWidth = crop.width,
                cropHeight = crop.height
            )
        } else {
            emptyList()
        }

        // 3. Segunda passagem OCR (escala 0.9x relativa) no MESMO recorte quando a 1a nao achou sinal util.
        var attemptedRetry = false
        if (isStillValid() && !closed.get() && !AdaptiveScalePlanner.hasQuickOfferSignal(bestLines)) {
            attemptedRetry = true
            val retryScale = (plan.scale * AdaptiveScalePlanner.RETRY_SCALE_FACTOR)
                .coerceIn(AdaptiveScalePlanner.MIN_SCALE, AdaptiveScalePlanner.MAX_SCALE)
            val retryW = (crop.width * retryScale).roundToInt().coerceAtLeast(1)
            val retryH = (crop.height * retryScale).roundToInt().coerceAtLeast(1)
            val pass2Input = runCatching {
                val scaled = AndroidBitmapPreprocessor.scaleIfNeeded(croppedBitmap, retryW, retryH)
                if (scaled === croppedBitmap) {
                    croppedBitmap.copy(Bitmap.Config.ARGB_8888, false) ?: croppedBitmap
                } else {
                    scaled
                }
            }.getOrNull()
            if (pass2Input != null) {
                val pass2Text = recognizeAndRecycleOnComplete(pass2Input, timeoutMs)
                if (pass2Text != null) {
                    val pass2Lines = AdaptiveScalePlanner.unscaleLines(
                        lines = OverlayExclusion.extractLinesFromMlKitText(pass2Text),
                        scale = retryScale,
                        cropWidth = crop.width,
                        cropHeight = crop.height
                    )
                    if (AdaptiveScalePlanner.scoreLines(pass2Lines) > AdaptiveScalePlanner.scoreLines(bestLines)) {
                        bestLines = pass2Lines
                    }
                }
            }
        }

        // Recorte base nao sera mais usado apos as passagens (cada copia ja foi reciclada no addOnCompleteListener).
        if (!croppedBitmap.isRecycled && croppedBitmap !== pass1Input) {
            runCatching { croppedBitmap.recycle() }
        }

        val ocrElapsedMs = (monotonicClock() - ocrStartMs).coerceAtLeast(0L)
        if (!isStillValid() || closed.get()) {
            return PlatformCaptureOutcome.CancelledOrStale
        }
        if (pass1Text == null && !attemptedRetry) {
            return PlatformCaptureOutcome.Failed("mlkit_ocr_failed_or_timeout")
        }

        // Registra assinatura SOMENTE apos analise concluida (evita congelar frame com erro transitorio).
        if (lumaSignature != null) {
            similarityGate.recordAnalyzed(
                windowId = matchedWindow.windowId,
                exactPackage = matchedWindow.exactPackage,
                cropWidth = crop.width,
                cropHeight = crop.height,
                signature = lumaSignature,
                nowMonotonicMs = nowMono
            )
        }

        // Atualiza EMA com alturas das linhas reconhecidas em coordenadas do recorte original.
        if (bestLines.isNotEmpty()) {
            scalePlanner.updateObservedLineHeights(
                exactPackage = matchedWindow.exactPackage,
                lineHeightsInCropPx = bestLines.map { it.box.height }
            )
        }

        val allOwnOverlays = matchedWindow.ownOverlayScreenRects + extraOverlayScreenRects
        val excludedInCrop = OverlayExclusion.mapScreenRectsToCropOutward(allOwnOverlays, transform)
        val noStatusBarNoise = OverlayExclusion.filterTopStatusBarNoise(bestLines, crop.height).keptLines
        val filtered = OverlayExclusion.filterLines(noStatusBarNoise, excludedInCrop)

        val observation = PlatformScreenObservation(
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
        return PlatformCaptureOutcome.Success(observation)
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
     * Executa ML Kit garantindo que o Bitmap seja reciclado EXCLUSIVAMENTE no addOnCompleteListener
     * (evita crash nativo sob cancelamento ou timeout de coroutine).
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
        similarityGate.reset()
        if (recognizerLazy.isInitialized()) {
            runCatching { recognizerLazy.value.close() }
        }
        if (executorLazy.isInitialized()) {
            runCatching { executorLazy.value.shutdownNow() }
        }
    }
}
