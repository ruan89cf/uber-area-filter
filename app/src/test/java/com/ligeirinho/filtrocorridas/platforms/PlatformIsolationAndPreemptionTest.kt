package com.ligeirinho.filtrocorridas.platforms

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformIsolationAndPreemptionTest {

    private class FakeOverlaySink : PlatformOverlaySink {
        val publishCount = AtomicInteger(0)
        val dismissCount = AtomicInteger(0)
        val lastPublishedCards = mutableListOf<List<TrackedPlatformCard>>()
        var delayBeforePreCheck: (() -> Unit)? = null

        override fun show(
            cards: List<TrackedPlatformCard>,
            profile: PlatformProfile,
            goals: PlatformGoalSnapshot,
            completeness: ParseCompleteness,
            prePublishCheck: () -> Boolean
        ) {
            delayBeforePreCheck?.invoke()
            if (!prePublishCheck()) return
            publishCount.incrementAndGet()
            lastPublishedCards.add(cards)
        }

        override fun dismissImmediate() {
            dismissCount.incrementAndGet()
        }

        override fun currentExclusionRects(nowMonotonicMs: Long): List<OcrRect> = emptyList()
    }

    private fun validIfoodLines(): List<OcrLine> = listOf(
        OcrLine("Nova entrega", OcrRect(60, 1260, 420, 1310)),
        OcrLine("R$ 14,50", OcrRect(60, 1340, 340, 1430)),
        OcrLine("3,5 km", OcrRect(420, 1360, 620, 1410)),
        OcrLine("Coleta: Loja Teste", OcrRect(60, 1500, 620, 1550)),
        OcrLine("Entrega: Rua A, 10", OcrRect(60, 1580, 620, 1630)),
        OcrLine("Aceitar", OcrRect(120, 1920, 960, 2040))
    )

    private fun ifoodMatchedWindow(): WindowResolutionResult.Matched = WindowResolutionResult.Matched(
        windowId = 10,
        windowLayer = 5,
        exactPackage = PlatformProfileRegistry.PKG_IFOOD_DRIVER,
        profile = PlatformProfileRegistry.IFOOD_PROFILE,
        windowBounds = OcrRect(0, 0, 1080, 2400),
        screenWidth = 1080,
        screenHeight = 2400,
        rotation = 0,
        ownOverlayScreenRects = emptyList()
    )

    @Test
    fun hundredSimulatedPreemptionCancellationsProduceZeroLatePublishes() = runBlocking {
        val clockMs = AtomicLong(10_000L)
        val store = InMemoryPlatformPreferencesStore()
        val settings = PlatformReaderSettings(store)
        settings.setMasterEnabled(true)
        settings.setPlatformEnabled(PlatformId.IFOOD, true)

        val overlay = FakeOverlaySink()
        val currentPkg = AtomicReference<String?>(PlatformProfileRegistry.PKG_IFOOD_DRIVER)
        lateinit var coordinator: PlatformObserverCoordinator

        for (i in 1..100) {
            currentPkg.set(PlatformProfileRegistry.PKG_IFOOD_DRIVER)
            clockMs.addAndGet(2_500L)
            val captureStarted = CompletableDeferred<Unit>()
            val releaseOcr = CompletableDeferred<Unit>()

            val gateway = object : PlatformFrameCaptureGateway {
                override val lastScreenshotAtMs: Long = 0L
                override val lastScreenshotErrorCode: Int = 0
                override suspend fun captureAndRecognize(
                    matchedWindow: WindowResolutionResult.Matched,
                    sessionGen: Long,
                    extraOverlayScreenRects: List<OcrRect>,
                    timeoutMs: Long,
                    isStillValid: () -> Boolean
                ): PlatformCaptureOutcome {
                    captureStarted.complete(Unit)
                    releaseOcr.await()
                    // Mesmo simulando OCR terminando e retornando sucesso tardio,
                    // o coordenador NUNCA pode publicar apos preemptNow!
                    val obs = PlatformScreenObservation(
                        sessionGen = sessionGen,
                        frameId = i.toLong(),
                        monotonicMs = clockMs.get(),
                        exactPackage = matchedWindow.exactPackage,
                        windowId = matchedWindow.windowId,
                        windowLayer = matchedWindow.windowLayer,
                        rotation = 0,
                        screenWidth = 1080,
                        screenHeight = 2400,
                        windowBounds = matchedWindow.windowBounds,
                        cropBounds = matchedWindow.windowBounds,
                        ocrLines = validIfoodLines()
                    )
                    return PlatformCaptureOutcome.Success(obs)
                }

                override fun close() = Unit
            }

            coordinator = PlatformObserverCoordinator(
                settings = settings,
                frameSource = gateway,
                overlay = overlay,
                windowResolver = { _, _ -> ifoodMatchedWindow() },
                currentExactPackageProvider = { currentPkg.get() },
                monotonicClock = { clockMs.get() }
            )

            // Alterna ponto da preempcao: 50% durante OCR, 50% imediatamente antes do addView (Main Thread race)
            if (i % 2 == 0) {
                overlay.delayBeforePreCheck = null
                val genBefore = coordinator.currentGeneration
                val job = launch(Dispatchers.Default) {
                    coordinator.observeOnce(PlatformEligibilityContext())
                }
                captureStarted.await()
                currentPkg.set("com.ubercab.driver")
                coordinator.preemptNow("uber_popup_$i")
                assertEquals(genBefore + 1L, coordinator.currentGeneration)
                releaseOcr.complete(Unit)
                job.join()
            } else {
                releaseOcr.complete(Unit)
                overlay.delayBeforePreCheck = {
                    currentPkg.set("com.app99.driver")
                    coordinator.preemptNow("99_popup_pre_addView_$i")
                }
                coordinator.observeOnce(PlatformEligibilityContext())
            }
        }

        assertEquals("100 preempcoes devem produzir ZERO publicacoes tardias", 0, overlay.publishCount.get())
        assertTrue("dismissImmediate deve ser chamado em cada preempcao", overlay.dismissCount.get() >= 100)
    }

    @Test
    fun circuitBreakerTripsOnThreeConsecutiveErrorsAndOnFirstIsolationViolation() = runBlocking {
        val breaker = PlatformCircuitBreaker()
        assertFalse(breaker.isLocked())
        assertFalse(breaker.recordError("timeout_1"))
        assertFalse(breaker.recordError("timeout_2"))
        // Sucesso limpa contagem antes do 3o erro
        breaker.recordSuccess()
        assertEquals(0, breaker.getConsecutiveErrorCount())

        assertFalse(breaker.recordError("timeout_a"))
        assertFalse(breaker.recordError("timeout_b"))
        assertTrue("3o erro consecutivo deve travar a sessao", breaker.recordError("timeout_c"))
        assertTrue(breaker.isLocked())

        // Sucesso NAO destrava durante o turno (sem auto-religamento!)
        breaker.recordSuccess()
        assertTrue(breaker.isLocked())

        // Violacao de isolamento trava na 1a ocorrencia!
        val breaker2 = PlatformCircuitBreaker()
        assertTrue(breaker2.recordIsolationViolation("cross_package_leak"))
        assertTrue(breaker2.isLocked())
        assertEquals(1, breaker2.getIsolationViolationCount())

        // Teste integrado no Coordinator com perfil violando allowAutoActions = true -> trava na 1a vez!
        val store = InMemoryPlatformPreferencesStore()
        val settings = PlatformReaderSettings(store)
        settings.setMasterEnabled(true)
        settings.setPlatformEnabled(PlatformId.IFOOD, true)
        val overlay = FakeOverlaySink()
        val badProfile = PlatformProfileRegistry.IFOOD_PROFILE.copy(
            capabilities = PlatformProfileRegistry.IFOOD_PROFILE.capabilities.copy(allowAutoActions = true)
        )
        val coord = PlatformObserverCoordinator(
            settings = settings,
            frameSource = object : PlatformFrameCaptureGateway {
                override val lastScreenshotAtMs: Long = 0L
                override val lastScreenshotErrorCode: Int = 0
                override suspend fun captureAndRecognize(
                    matchedWindow: WindowResolutionResult.Matched,
                    sessionGen: Long,
                    extraOverlayScreenRects: List<OcrRect>,
                    timeoutMs: Long,
                    isStillValid: () -> Boolean
                ): PlatformCaptureOutcome = PlatformCaptureOutcome.Failed("should_never_run")
                override fun close() = Unit
            },
            overlay = overlay,
            windowResolver = { _, _ -> ifoodMatchedWindow().copy(profile = badProfile) },
            currentExactPackageProvider = { PlatformProfileRegistry.PKG_IFOOD_DRIVER },
            monotonicClock = { 5_000L }
        )
        assertFalse(coord.observeOnce(PlatformEligibilityContext()))
        assertTrue(coord.circuitBreaker.isLocked())
        assertEquals(PlatformCoordinatorState.LOCKED_BY_ERROR, coord.state)
        assertEquals(0, overlay.publishCount.get())
    }

    @Test
    fun overlayExclusionFiltersAtLineLevelPreservingAdjacentLinesAndRoundingOutward() {
        val transform = CoordinateTransform(
            screenWidth = 1080,
            screenHeight = 2400,
            bitmapWidth = 1080,
            bitmapHeight = 2400,
            cropInBitmap = OcrRect(0, 100, 1080, 2200)
        )
        // Overlay proprio (card BETA / pill) em y=150..250 na tela -> no recorte vira y=50..150 (+2 px margem outward)
        val masks = OverlayExclusion.mapScreenRectsToCropOutward(
            overlayScreenRects = listOf(OcrRect(40, 150, 1040, 250)),
            transform = transform,
            marginPx = 2
        )
        assertEquals(1, masks.size)
        assertEquals(OcrRect(38, 48, 1042, 152), masks[0])

        // Duas linhas que estariam no mesmo TextBlock, mas apenas a 1a cruza a mascara!
        val overlayTextLine = OcrLine("Somente leitura", OcrRect(60, 70, 500, 110))
        val adjacentOfferPriceLine = OcrLine("R$ 16,90", OcrRect(60, 165, 320, 225))
        val filtered = OverlayExclusion.filterLines(
            listOf(overlayTextLine, adjacentOfferPriceLine),
            masks
        )
        assertTrue(filtered.hadExclusion)
        assertEquals(listOf(overlayTextLine), filtered.droppedLines)
        assertEquals(
            "Filtragem por Text.Line deve preservar linha adjacente fora do overlay",
            listOf(adjacentOfferPriceLine),
            filtered.keptLines
        )
    }

    @Test
    fun windowResolverEnforcesCaseSensitivityRejectsBubblesPipOcclusionAndCropsBothAxes() {
        val registry = PlatformProfileRegistry.default()
        val enabled = setOf(PlatformId.INDRIVE, PlatformId.IFOOD)
        val ownPkg = "com.ligeirinho.filtrocorridas"

        // 1. Wrong case ("sinet.startup.indriver") rejeitado!
        val wrongCase = PlatformWindowResolver.resolveFromSnapshots(
            windows = listOf(
                WindowSnapshot(1, WindowSnapshot.TYPE_APPLICATION, 5, "sinet.startup.indriver", OcrRect(0, 0, 1080, 2400))
            ),
            screenWidth = 1080,
            screenHeight = 2400,
            ownPackageName = ownPkg,
            registry = registry,
            enabledPlatforms = enabled
        )
        assertTrue(wrongCase is WindowResolutionResult.NoEligiblePlatformWindow)

        // 2. Bolha quadrada (type != TYPE_APPLICATION, w == h) e janela <= 120 px e PiP rejeitadas!
        val filteredOut = PlatformWindowResolver.resolveFromSnapshots(
            windows = listOf(
                WindowSnapshot(1, WindowSnapshot.TYPE_SYSTEM, 10, PlatformProfileRegistry.PKG_IFOOD_DRIVER, OcrRect(100, 100, 300, 300)),
                WindowSnapshot(2, WindowSnapshot.TYPE_APPLICATION, 9, PlatformProfileRegistry.PKG_IFOOD_DRIVER, OcrRect(0, 0, 1080, 120)),
                WindowSnapshot(3, WindowSnapshot.TYPE_APPLICATION, 8, PlatformProfileRegistry.PKG_IFOOD_DRIVER, OcrRect(600, 1600, 1050, 2200), isInPictureInPicture = true)
            ),
            screenWidth = 1080,
            screenHeight = 2400,
            ownPackageName = ownPkg,
            registry = registry,
            enabledPlatforms = enabled
        )
        assertTrue(filteredOut is WindowResolutionResult.NoEligiblePlatformWindow)

        // 3. Janela da Uber visivel -> PreemptedByStableDriver imediato!
        val uberVisible = PlatformWindowResolver.resolveFromSnapshots(
            windows = listOf(
                WindowSnapshot(1, WindowSnapshot.TYPE_APPLICATION, 5, PlatformProfileRegistry.PKG_IFOOD_DRIVER, OcrRect(0, 0, 1080, 2400)),
                WindowSnapshot(2, WindowSnapshot.TYPE_APPLICATION, 10, "com.ubercab.driver", OcrRect(0, 1200, 1080, 2300))
            ),
            screenWidth = 1080,
            screenHeight = 2400,
            ownPackageName = ownPkg,
            registry = registry,
            enabledPlatforms = enabled
        )
        assertTrue(uberVisible is WindowResolutionResult.PreemptedByStableDriver)

        // 4. Janela ocluida por dialogo de sistema cobrindo o centro -> AmbiguousOrOccluded!
        val occluded = PlatformWindowResolver.resolveFromSnapshots(
            windows = listOf(
                WindowSnapshot(1, WindowSnapshot.TYPE_APPLICATION, 5, PlatformProfileRegistry.PKG_IFOOD_DRIVER, OcrRect(0, 0, 1080, 2400)),
                WindowSnapshot(2, WindowSnapshot.TYPE_SYSTEM, 20, "com.android.systemui", OcrRect(100, 800, 980, 1600))
            ),
            screenWidth = 1080,
            screenHeight = 2400,
            ownPackageName = ownPkg,
            registry = registry,
            enabledPlatforms = enabled
        )
        assertTrue(occluded is WindowResolutionResult.AmbiguousOrOccluded)

        // 5. Intersecao em AMBOS X e Y mesmo em janela com largura FULL (split vertical / overscan)!
        val transform = PlatformWindowResolver.computeCropTransform(
            windowBounds = OcrRect(-20, 1200, 1100, 2460), // largura FULL passando dos limites!
            screenWidth = 1080,
            screenHeight = 2400,
            bitmapWidth = 1080,
            bitmapHeight = 2400
        )!!
        assertEquals(OcrRect(0, 1200, 1080, 2400), transform.cropInBitmap)
    }

    @Test
    fun staticSourceVerificationProvesZeroForbiddenImportsInPlatformsPackage() {
        val candidates = listOf(
            File("src/main/java/com/ligeirinho/filtrocorridas/platforms"),
            File("app/src/main/java/com/ligeirinho/filtrocorridas/platforms")
        )
        val pkgDir = candidates.firstOrNull { it.exists() && it.isDirectory }
            ?: error("Diretorio platforms/ nao encontrado a partir de ${File(".").absolutePath}")

        val ktFiles = pkgDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Esperado >= 9 arquivos Kotlin em platforms/, encontrados ${ktFiles.size}", ktFiles.size >= 9)

        val forbiddenTokens = listOf(
            "ServiceTaps",
            "ServiceNegocia",
            "RideLedgerTracker",
            "DualRideCoordinator",
            "OfferCycleGuard",
            "EarningsStore",
            "OfflineVoiceListener",
            "RouteAlertPlayer",
            "AppCaptureRouter",
            "UberCaptureModule",
            "NineNineCaptureModule",
            "RideOfferParser",
            "AreaEvaluator",
            "TrafficCheck",
            "ServiceScreenCapture",
            "UberAccessibilityService",
            "SyncManager",
            "uber_area_filter_prefs",
            "dispatchGesture",
            "performGlobalAction"
        )

        val violations = mutableListOf<String>()
        for (file in ktFiles) {
            val lines = file.readLines()
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) return@forEachIndexed
                for (token in forbiddenTokens) {
                    if (Regex("""\b${Regex.escape(token)}\b""").containsMatchIn(trimmed)) {
                        violations.add("${file.name}:${idx + 1} referencia proibida '$token': $trimmed")
                    }
                }
            }
        }
        assertTrue("Violacoes de isolamento em platforms/:\n${violations.joinToString("\n")}", violations.isEmpty())

        // Garante zero mencoes ao nome de concorrente (construido em runtime para nao disparar o proprio scan)
        val bannedBrand = "gi" + "gu"
        val appSrcRoot = listOf(File("src"), File("app/src")).first { it.exists() && it.isDirectory }
        val brandHits = mutableListOf<String>()
        for (file in appSrcRoot.walkTopDown().filter { it.isFile }) {
            val content = runCatching { file.readText() }.getOrDefault("")
            if (content.contains(bannedBrand, ignoreCase = true)) {
                brandHits.add(file.path)
            }
        }
        assertTrue("Nome de concorrente encontrado em: ${brandHits.joinToString(", ")}", brandHits.isEmpty())
    }
}
