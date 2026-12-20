package com.ligeirinho.filtrocorridas

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.OfferCycleGuard
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.overlay.CardLayoutMetrics
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.service.AutoActionDelay
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.ui.formatAppsSummaryDelay
import com.ligeirinho.filtrocorridas.ui.formatAutoActionDelay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Testes unitarios (JVM) para o controle de atraso configuravel (0 s rapido padrao .. 7 s)
 * antes de auto-aceite e auto-recusa: clamping, persistencia, debugSummary, formatacao de pilula/UI,
 * cards com contagem regressiva e cancelamento seguro durante a espera.
 */
class AutoActionDelayTest {

    private class InMemoryPrefs : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            map[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var cleared = false
            private val removed = LinkedHashSet<String>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    private fun fakeContext(prefs: InMemoryPrefs, tmpDir: File): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        override fun getExternalFilesDir(type: String?): File = tmpDir
        override fun getFilesDir(): File = tmpDir
    }

    private fun sampleOffer(price: Double = 8.50, app: String = "99"): ParsedRideOffer = ParsedRideOffer(
        isRideOffer = true,
        isContinuePrompt = false,
        isRatingScreen = false,
        ratingPassengerName = null,
        isInActiveRide = false,
        hasRiskAreaBadge = false,
        allTexts = emptyList(),
        pickupAddress = "Rua Uranos, 1200, Ramos",
        dropoffAddress = "Rua Cardoso de Morais, 350, Bonsucesso",
        ridePrice = price,
        pickupDistanceKm = 0.8,
        dropoffDistanceKm = 2.6,
        totalDistanceKm = 3.4,
        pricePerKm = price / 3.4,
        hourlyRate = 38.0,
        passengerRating = 4.91,
        isNewPassenger = false,
        addressCandidates = emptyList(),
        rejectNode = null,
        rejectTapPoint = null,
        secondaryRejectTapPoint = null,
        rejectTapTargets = emptyList(),
        hasNaoAfetaTaPill = false,
        acceptNode = null,
        acceptTapPoint = null,
        continueNode = null,
        continueTapPoint = null,
        fingerprint = "$app|$price|uranos|cardoso",
        appSource = app
    )

    // ------------------------------------------------------------------ 1. Defaults, clamping & debugSummary

    @Test
    fun defaultsAndClampingStayWithinZeroToSevenSeconds() {
        val defaultCfg = FilterConfig()
        assertEquals(0, defaultCfg.autoAcceptDelaySeconds)
        assertEquals(0, defaultCfg.autoRejectDelaySeconds)
        assertEquals(0, defaultCfg.effectiveAutoAcceptDelaySeconds())
        assertEquals(0, defaultCfg.effectiveAutoRejectDelaySeconds())

        assertEquals(0, FilterConfig.clampAutoActionDelaySeconds(-10))
        assertEquals(0, FilterConfig.clampAutoActionDelaySeconds(-1))
        assertEquals(0, FilterConfig.clampAutoActionDelaySeconds(0))
        assertEquals(1, FilterConfig.clampAutoActionDelaySeconds(1))
        assertEquals(4, FilterConfig.clampAutoActionDelaySeconds(4))
        assertEquals(7, FilterConfig.clampAutoActionDelaySeconds(7))
        assertEquals(7, FilterConfig.clampAutoActionDelaySeconds(12))
        assertEquals(7, FilterConfig.clampAutoActionDelaySeconds(999))

        val outOfRange = FilterConfig(autoAcceptDelaySeconds = -3, autoRejectDelaySeconds = 15)
        assertEquals(0, outOfRange.effectiveAutoAcceptDelaySeconds())
        assertEquals(7, outOfRange.effectiveAutoRejectDelaySeconds())
    }

    @Test
    fun debugSummaryIncludesClampedAutoActionDelays() {
        val defSummary = FilterConfig().debugSummary()
        assertEquals("0s", defSummary["atrasoAceite"])
        assertEquals("0s", defSummary["atrasoRecusa"])

        val customSummary = FilterConfig(autoAcceptDelaySeconds = 3, autoRejectDelaySeconds = 12).debugSummary()
        assertEquals("3s", customSummary["atrasoAceite"])
        assertEquals("7s", customSummary["atrasoRecusa"])
    }

    @Test
    fun configRepositoryRoundTripsAndClampsAutoActionDelays() {
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "ligeirinho-delay-test-${System.nanoTime()}").apply {
            mkdirs()
        }
        try {
            val prefs = InMemoryPrefs()
            val ctx = fakeContext(prefs, tmpDir)
            ConfigRepository.invalidateCache()
            val repo = ConfigRepository(ctx)

            // Instalacao nova: padrao rapido (0 s)
            val initial = repo.load()
            assertEquals(0, initial.autoAcceptDelaySeconds)
            assertEquals(0, initial.autoRejectDelaySeconds)

            // Salva valores dentro da faixa e recarrega do disco
            repo.save(initial.copy(autoAcceptDelaySeconds = 4, autoRejectDelaySeconds = 6))
            ConfigRepository.invalidateCache()
            val loaded = repo.load()
            assertEquals(4, loaded.autoAcceptDelaySeconds)
            assertEquals(6, loaded.autoRejectDelaySeconds)

            // Salva valores fora da faixa -> gravados e recarregados com clamping 0..7
            repo.save(loaded.copy(autoAcceptDelaySeconds = -2, autoRejectDelaySeconds = 20))
            ConfigRepository.invalidateCache()
            val clampedAfterSave = repo.load()
            assertEquals(0, clampedAfterSave.autoAcceptDelaySeconds)
            assertEquals(7, clampedAfterSave.autoRejectDelaySeconds)

            // Pref corrompida manualmente no disco (chave por veiculo) -> clamping seguro no load()
            prefs.edit()
                .putInt("v6_moto_auto_accept_delay_seconds", 42)
                .putInt("v6_moto_auto_reject_delay_seconds", -7)
                .apply()
            ConfigRepository.invalidateCache()
            val clampedFromDisk = repo.load()
            assertEquals(7, clampedFromDisk.autoAcceptDelaySeconds)
            assertEquals(0, clampedFromDisk.autoRejectDelaySeconds)

            // Pref legada (sem prefixo de veiculo) corrompida -> clamping seguro na migracao
            val legacyPrefs = InMemoryPrefs()
            legacyPrefs.edit()
                .putBoolean("defaults_v2_applied", true)
                .putInt("auto_accept_delay_seconds", 42)
                .putInt("auto_reject_delay_seconds", -7)
                .apply()
            ConfigRepository.invalidateCache()
            val clampedFromLegacy = ConfigRepository(fakeContext(legacyPrefs, tmpDir)).load()
            assertEquals(7, clampedFromLegacy.autoAcceptDelaySeconds)
            assertEquals(0, clampedFromLegacy.autoRejectDelaySeconds)
        } finally {
            ConfigRepository.invalidateCache()
            tmpDir.deleteRecursively()
        }
    }

    // ------------------------------------------------------------------ 2. Formatting (pill, UI badge & hub summary)

    @Test
    fun countdownStatusAndUiLabelsFormatCleanly() {
        assertEquals("ACEITANDO · 5s", AutoActionDelay.formatCountdownStatus("ACEITANDO", 5, AutoActionDelay.ActionKind.AUTO_ACCEPT))
        assertEquals("ACEITANDO · 1s", AutoActionDelay.formatCountdownStatus("ACEITANDO", 1, AutoActionDelay.ActionKind.AUTO_ACCEPT))
        assertEquals("ACEITANDO", AutoActionDelay.formatCountdownStatus("ACEITANDO", 0, AutoActionDelay.ActionKind.AUTO_ACCEPT))

        assertEquals("RECUSANDO · 4s", AutoActionDelay.formatCountdownStatus("RECUSANDO", 4, AutoActionDelay.ActionKind.AUTO_REJECT))
        assertEquals("RECUSANDO", AutoActionDelay.formatCountdownStatus("RECUSANDO", 0, AutoActionDelay.ActionKind.AUTO_REJECT))

        assertEquals("CONFLITO · 3s", AutoActionDelay.formatCountdownStatus("RECUSANDO CONFLITO", 3, AutoActionDelay.ActionKind.AUTO_REJECT))
        assertEquals("RECUSANDO CONFLITO", AutoActionDelay.formatCountdownStatus("RECUSANDO CONFLITO", 0, AutoActionDelay.ActionKind.AUTO_REJECT))

        assertEquals("RECUSANDO · 2s", AutoActionDelay.formatCountdownStatus("RECUSANDO (DÚVIDA)", 2, AutoActionDelay.ActionKind.AUTO_REJECT))
        assertEquals("RECUSANDO (DÚVIDA)", AutoActionDelay.formatCountdownStatus("RECUSANDO (DÚVIDA)", 0, AutoActionDelay.ActionKind.AUTO_REJECT))

        assertEquals("Rápido", formatAutoActionDelay(-1))
        assertEquals("Rápido", formatAutoActionDelay(0))
        assertEquals("1 s", formatAutoActionDelay(1))
        assertEquals("7 s", formatAutoActionDelay(7))
        assertEquals("7 s", formatAutoActionDelay(15))

        assertEquals("", formatAppsSummaryDelay(0, 0))
        assertEquals(" · atraso 4 s", formatAppsSummaryDelay(4, 4))
        assertEquals(" · 2 s/5 s", formatAppsSummaryDelay(2, 5))
        assertEquals(" · aceite 3 s", formatAppsSummaryDelay(3, 0))
        assertEquals(" · recusa 6 s", formatAppsSummaryDelay(0, 6))
    }

    @Test
    fun effectiveBannerHideMsExtendsOnlyWhenCountdownActive() {
        assertEquals(3_000L, AutoActionDelay.effectiveBannerHideMs(3_000L, 0))
        assertEquals(5_000L, AutoActionDelay.effectiveBannerHideMs(5_000L, -1))
        assertEquals(7_500L, AutoActionDelay.effectiveBannerHideMs(3_000L, 5))
        assertEquals(9_500L, AutoActionDelay.effectiveBannerHideMs(5_000L, 7))
        assertEquals(9_500L, AutoActionDelay.effectiveBannerHideMs(5_000L, 12))
        assertEquals(12_000L, AutoActionDelay.effectiveBannerHideMs(12_000L, 3))
    }

    @Test
    fun cachedAndTrafficRejectCardsKeepQuickActionDuringDelayAndFastModeUnchanged() {
        val offer = sampleOffer(price = 7.50, app = "99")
        val cachedReject = OfferCycleGuard.CachedOfferDecision(
            appSource = "99",
            fingerprint = offer.fingerprint,
            signature = OfferSignature.of("99", offer.pickupAddress, offer.dropoffAddress),
            price = offer.ridePrice,
            totalDistanceKm = offer.totalDistanceKm,
            configKey = "cfg",
            driverPoint = null,
            offer = offer,
            evaluation = EvaluationResult(Decision.OUTSIDE_AREA, "R$/km baixo"),
            card = RideCardModel(Decision.OUTSIDE_AREA, "99", "Fora dos critérios", "RECUSANDO"),
            outcome = OfferCycleGuard.ActionOutcome.AUTO_REJECT,
            rejectReason = "R$/km baixo",
            createdAtMs = 10_000L,
            userRejected = false
        )

        val fastCard = UberAccessibilityService.buildCachedOfferDisplayCard(
            cached = cachedReject,
            incomingPriceText = "R$ 7,50",
            bannerHideMs = 4_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            actionsPaused = false,
            autoRejectEnabled = true,
            autoRejectDelaySeconds = 0,
            quickAcceptFallbackLabel = "✓"
        )
        assertEquals("RECUSANDO", fastCard.statusLabel)
        assertEquals(4_000L, fastCard.autoHideMs)
        assertNull(fastCard.quickActionLabel)

        val delayedCard = UberAccessibilityService.buildCachedOfferDisplayCard(
            cached = cachedReject,
            incomingPriceText = "R$ 7,50",
            bannerHideMs = 4_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            actionsPaused = false,
            autoRejectEnabled = true,
            autoRejectDelaySeconds = 5,
            quickAcceptFallbackLabel = "✓"
        )
        assertEquals("RECUSANDO · 5s", delayedCard.statusLabel)
        assertEquals(7_500L, delayedCard.autoHideMs)
        assertEquals("✓", delayedCard.quickActionLabel)

        val verdict = TrafficCheck.Verdict(
            trafficMinutes = 16.0,
            estimatedMinutes = 10.0,
            hourlyNow = 24.0,
            passes = false,
            offerNow = offer,
            realPickupKm = 1.0,
            realRideKm = 4.2,
            problems = listOf("Viagem real 4,2 km"),
            routeChecked = true,
            timeChecked = false,
            routeFailed = true,
            timeFailed = false,
            resolvedAction = FilterConfig.TRAFFIC_ACTION_REJECT
        )
        val delayedTrafficCard = UberAccessibilityService.buildTrafficRejectedCard(
            appSource = "99",
            traffic = verdict,
            priceText = "R$ 7,50",
            hourlyText = "R$ 24/h",
            secondaryMetrics = emptyList(),
            fuelText = null,
            profitText = null,
            profitPositive = true,
            baseChecklist = "",
            autoHideMs = 4_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            structured = null,
            zoneWasUncertain = false,
            quickAcceptLabel = "✓",
            actionsPaused = false,
            autoRejectEnabled = true,
            autoRejectDelaySeconds = 4
        )
        assertEquals("RECUSANDO · 4s", delayedTrafficCard.statusLabel)
        assertEquals(6_500L, delayedTrafficCard.autoHideMs)
        assertEquals("✓", delayedTrafficCard.quickActionLabel)
    }

    // ------------------------------------------------------------------ 3. Runtime countdown loop & safety abort conditions

    @Test
    fun zeroDelayReturnsProceedFastImmediatelyWithoutTicksOrScreenCheck() = runBlocking {
        val ticks = mutableListOf<Int>()
        var sleeps = 0
        var finalChecks = 0

        val resZero = AutoActionDelay.awaitCountdown(
            delaySeconds = 0,
            sleeper = { sleeps++ },
            checkAbort = { null },
            finalScreenCheck = { finalChecks++; null },
            onCountdownTick = { ticks += it }
        )
        assertEquals(AutoActionDelay.Result.ProceedFast, resZero)
        assertTrue(ticks.isEmpty())
        assertEquals(0, sleeps)
        assertEquals(0, finalChecks)

        val resNegative = AutoActionDelay.awaitCountdown(
            delaySeconds = -5,
            sleeper = { sleeps++ },
            checkAbort = { null },
            finalScreenCheck = { finalChecks++; null },
            onCountdownTick = { ticks += it }
        )
        assertEquals(AutoActionDelay.Result.ProceedFast, resNegative)
        assertTrue(ticks.isEmpty())
        assertEquals(0, sleeps)
        assertEquals(0, finalChecks)
    }

    @Test
    fun delayedCountdownEmitsWholeSecondTicksAndCompletesAfterFinalCheck() = runBlocking {
        var virtualNow = 10_000L
        val ticks = mutableListOf<Int>()
        var finalChecks = 0

        val res = AutoActionDelay.awaitCountdown(
            delaySeconds = 4,
            tickMs = 200L,
            clockMs = { virtualNow },
            sleeper = { step -> virtualNow += step },
            checkAbort = { null },
            finalScreenCheck = {
                finalChecks++
                null
            },
            onCountdownTick = { ticks += it }
        )

        assertEquals(AutoActionDelay.Result.ProceedAfterDelay(waitedMs = 4_000L), res)
        assertEquals(listOf(4, 3, 2, 1, 0), ticks)
        assertEquals(1, finalChecks)
    }

    @Test
    fun delayAboveSevenSecondsIsClampedToSevenSecondsInCountdown() = runBlocking {
        var virtualNow = 0L
        val ticks = mutableListOf<Int>()

        val res = AutoActionDelay.awaitCountdown(
            delaySeconds = 12,
            tickMs = 250L,
            clockMs = { virtualNow },
            sleeper = { step -> virtualNow += step },
            checkAbort = { null },
            onCountdownTick = { ticks += it }
        )

        assertEquals(AutoActionDelay.Result.ProceedAfterDelay(waitedMs = 7_000L), res)
        assertEquals(listOf(7, 6, 5, 4, 3, 2, 1, 0), ticks)
    }

    @Test
    fun countdownAbortsSafelyWhenOfferDisappearsMidCountdown() = runBlocking {
        var virtualNow = 1_000L
        val ticks = mutableListOf<Int>()
        var finalChecks = 0

        val res = AutoActionDelay.awaitCountdown(
            delaySeconds = 5,
            tickMs = 200L,
            clockMs = { virtualNow },
            sleeper = { step -> virtualNow += step },
            checkAbort = {
                if (virtualNow >= 2_400L) AutoActionDelay.AbortReason.OFFER_GONE else null
            },
            finalScreenCheck = {
                finalChecks++
                null
            },
            onCountdownTick = { ticks += it }
        )

        assertTrue(res is AutoActionDelay.Result.Aborted)
        val aborted = res as AutoActionDelay.Result.Aborted
        assertEquals(AutoActionDelay.AbortReason.OFFER_GONE, aborted.reason)
        assertEquals(1_400L, aborted.waitedMs)
        assertEquals(0, finalChecks)
        assertFalse("Nunca deve emitir tick 0 quando abortado", ticks.contains(0))
        assertEquals(listOf(5, 4), ticks)
    }

    @Test
    fun countdownAbortsSafelyWhenFinalScreenCheckDetectsOfferGone() = runBlocking {
        var virtualNow = 500L
        val ticks = mutableListOf<Int>()

        val res = AutoActionDelay.awaitCountdown(
            delaySeconds = 3,
            tickMs = 200L,
            clockMs = { virtualNow },
            sleeper = { step -> virtualNow += step },
            checkAbort = { null },
            finalScreenCheck = { AutoActionDelay.AbortReason.OFFER_GONE },
            onCountdownTick = { ticks += it }
        )

        assertEquals(AutoActionDelay.Result.Aborted(AutoActionDelay.AbortReason.OFFER_GONE, waitedMs = 3_000L), res)
        assertEquals(listOf(3, 2, 1), ticks)
    }

    @Test
    fun countdownAbortsOnPauseDisabledManualOverrideAndWindowChanged() = runBlocking {
        val zoneAllowed = MapZone(id = 10L, name = "Olaria", mode = ZoneMode.ALLOWED, shape = ZoneShape.CIRCLE)
        val activeCfg = FilterConfig(
            isEnabled = true,
            actionsPaused = false,
            zonesEnabled = true,
            mapZones = listOf(zoneAllowed),
            autoAcceptInsideArea = true,
            autoRejectEnabled = true,
            autoAcceptInterZone = true,
            autoAcceptInterZoneIds = setOf(10L)
        )

        // Config ativa -> sem aborto
        assertNull(AutoActionDelay.checkConfigAbort(activeCfg, AutoActionDelay.ActionKind.AUTO_ACCEPT))
        assertNull(AutoActionDelay.checkConfigAbort(activeCfg, AutoActionDelay.ActionKind.AUTO_ACCEPT, isInterZoneAccept = true, interZoneTargetId = 10L))
        assertNull(AutoActionDelay.checkConfigAbort(activeCfg, AutoActionDelay.ActionKind.AUTO_REJECT))

        // Pausado / desligado
        assertEquals(
            AutoActionDelay.AbortReason.PAUSED,
            AutoActionDelay.checkConfigAbort(activeCfg.copy(actionsPaused = true), AutoActionDelay.ActionKind.AUTO_REJECT)
        )
        assertEquals(
            AutoActionDelay.AbortReason.DISABLED,
            AutoActionDelay.checkConfigAbort(activeCfg.copy(isEnabled = false), AutoActionDelay.ActionKind.AUTO_ACCEPT)
        )

        // Acao desligada (e excecao de userRejected na repeticao)
        assertEquals(
            AutoActionDelay.AbortReason.ACTION_DISABLED,
            AutoActionDelay.checkConfigAbort(activeCfg.copy(autoAcceptInsideArea = false), AutoActionDelay.ActionKind.AUTO_ACCEPT)
        )
        assertEquals(
            AutoActionDelay.AbortReason.ACTION_DISABLED,
            AutoActionDelay.checkConfigAbort(activeCfg, AutoActionDelay.ActionKind.AUTO_ACCEPT, isInterZoneAccept = true, interZoneTargetId = 99L)
        )
        assertEquals(
            AutoActionDelay.AbortReason.ACTION_DISABLED,
            AutoActionDelay.checkConfigAbort(activeCfg.copy(autoRejectEnabled = false), AutoActionDelay.ActionKind.AUTO_REJECT)
        )
        assertNull(
            "Recusa explicita repetida (userRejected) continua ativa quando nao pausado",
            AutoActionDelay.checkConfigAbort(
                activeCfg.copy(autoRejectEnabled = false),
                AutoActionDelay.ActionKind.AUTO_REJECT,
                ignoreAutoRejectFlag = true
            )
        )

        // Aborto por override manual durante contagem
        var now1 = 0L
        val overrideRes = AutoActionDelay.awaitCountdown(
            delaySeconds = 5,
            tickMs = 200L,
            clockMs = { now1 },
            sleeper = { now1 += it },
            checkAbort = { if (now1 >= 600L) AutoActionDelay.AbortReason.MANUAL_OVERRIDE else null }
        )
        assertEquals(AutoActionDelay.Result.Aborted(AutoActionDelay.AbortReason.MANUAL_OVERRIDE, waitedMs = 600L), overrideRes)

        // Aborto por mudanca de janela durante contagem
        var now2 = 0L
        val windowRes = AutoActionDelay.awaitCountdown(
            delaySeconds = 5,
            tickMs = 200L,
            clockMs = { now2 },
            sleeper = { now2 += it },
            checkAbort = { if (now2 >= 1_000L) AutoActionDelay.AbortReason.WINDOW_CHANGED else null }
        )
        assertEquals(AutoActionDelay.Result.Aborted(AutoActionDelay.AbortReason.WINDOW_CHANGED, waitedMs = 1_000L), windowRes)
    }
}
