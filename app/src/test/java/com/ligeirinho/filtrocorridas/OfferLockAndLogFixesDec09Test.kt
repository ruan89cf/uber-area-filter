package com.ligeirinho.filtrocorridas

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.driver.NineNineCaptureModule
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.OfferCycleGuard
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressao dos erros reais dos logs de 08/12/2026 + trava de 7s / cache de oferta repetida:
 * 1) Perfil do passageiro ("Avalie após o término da corrida") nao e tela de avaliacao (#161)
 * 2) Atalho "Corrida cancelada" / "O corrida cancelada" sobre navegacao GPS nao cancela viagem (#181)
 * 3) Cancelamento de 99 Entrega ("Você cancelou a entrega") e reconhecido + Confirm
 * 4) OCR tolerante para "kn", "RŠ" e prefixos corrompidos "V7,20 1,x" / "B8,50 1,7x"
 * 5) RideLedgerTracker preserva preco ja lido quando releitura da mesma oferta perde o R$ (#177)
 * 6) OfferCycleGuard trava por 7s (nao volta card vermelho para verde/roxo) e reutiliza cache em toque repetido
 */
class OfferLockAndLogFixesDec09Test {

    private class FakeLedgerStore : LedgerStore {
        val rows = LinkedHashMap<Long, EarningsStore.Entry>()
        private var next = 1L
        override fun insert(e: EarningsStore.Entry): Long {
            val id = next++
            rows[id] = e.copy(id = id)
            return id
        }
        override fun setStatus(id: Long, status: String): Boolean {
            rows[id] = rows.getValue(id).copy(status = status)
            return true
        }
        override fun setMinutes(id: Long, minutes: Double): Boolean {
            rows[id] = rows.getValue(id).copy(minutes = minutes)
            return true
        }
        override fun addOnline(ts: Long, seconds: Long) {}
        override fun countOffer(ts: Long) {}
        override fun countRejected(ts: Long, reasonKeys: List<String>) {}
        override fun countAccepted(ts: Long) {}
        override fun openRidesSince(fromTs: Long) =
            rows.values.filter { it.status == EarningsStore.STATUS_OPEN && it.ts >= fromTs }.sortedBy { it.ts }
    }

    private fun line(text: String, yPct: Int): Pair<String, Rect> {
        val h = 2712
        val top = (h * yPct / 100f).toInt()
        return text to Rect().apply {
            left = 80
            this.top = top
            right = 1100
            bottom = top + 40
        }
    }

    private fun makeOffer(
        app: String = "99",
        pickup: String = "Rua Euclídes Faria, 92 - Ramos",
        dropoff: String = "Rua João Torquato, 37, Ramos",
        price: Double? = 8.50,
        pickupKm: Double? = 1.0,
        dropoffKm: Double? = 2.7,
        hourly: Double? = 42.0,
        fp: String = "fp-1",
        rating: Double? = 4.90
    ): ParsedRideOffer {
        val total = if (pickupKm != null && dropoffKm != null) pickupKm + dropoffKm else null
        return ParsedRideOffer(
            isRideOffer = true,
            isContinuePrompt = false,
            isRatingScreen = false,
            ratingPassengerName = null,
            isInActiveRide = false,
            hasRiskAreaBadge = false,
            allTexts = emptyList(),
            pickupAddress = pickup,
            dropoffAddress = dropoff,
            ridePrice = price,
            pickupDistanceKm = pickupKm,
            dropoffDistanceKm = dropoffKm,
            totalDistanceKm = total,
            pricePerKm = if (price != null && total != null && total > 0) price / total else null,
            hourlyRate = hourly,
            passengerRating = rating,
            isNewPassenger = false,
            addressCandidates = listOf(dropoff, pickup),
            rejectNode = null,
            rejectTapPoint = 1123f to 197f,
            secondaryRejectTapPoint = null,
            rejectTapTargets = listOf(1123f to 197f),
            hasNaoAfetaTaPill = false,
            acceptNode = null,
            acceptTapPoint = 608f to 2391f,
            continueNode = null,
            continueTapPoint = null,
            fingerprint = fp,
            appSource = app
        )
    }

    @Test
    fun passengerProfileAvalieAposOTerminoIsNotRatingScreen() {
        // Log real 08/12 14:39:45: tela de perfil do passageiro aberta antes de iniciar a viagem #161
        val profileLines = listOf(
            line("14:39", 2),
            line("Rua Professor Lacé, 417, Ramos, Rio de Janeiro -", 8),
            line("Anderson", 53),
            line("5,00 * • 4 corridas 4 + meses", 57),
            line("v CPF verificado", 62),
            line("Avalie após o término da corrida", 88)
        )
        val parsedProfile = NineNineCaptureModule().parseOrderedLines(
            profileLines, null, 1220, 2712, FilterConfig(), includeLifecycleStates = true
        )
        assertFalse("Perfil com 'Avalie após o término da corrida' nao pode encerrar corrida", parsedProfile?.isRatingScreen == true)

        // Tela real de avaliacao ao fim da corrida (23:03:16) continua sendo reconhecida
        val realRatingLines = listOf(
            line("23:03", 2),
            line("Como foi sua corrida com yuri?", 68),
            line("Seu feedback sincero pode ajudar outros motoristas", 81),
            line("Avaliar como anônimo", 86),
            line("Pular", 92)
        )
        val parsedRating = NineNineCaptureModule().parseOrderedLines(
            realRatingLines, null, 1220, 2712, FilterConfig(), includeLifecycleStates = true
        )
        assertNotNull(parsedRating)
        assertTrue(parsedRating!!.isRatingScreen)
    }

    @Test
    fun bareCorridaCanceladaDuringActiveNavigationIsNotCancelled() {
        // Log real 08/12 22:30:31 (corrida #181) e 23:12:13: atalho no mapa sem "OK," durante navegacao
        val nav2230 = listOf(
            line("22:30", 2),
            line("Corrida cancelada", 49),
            line("52", 74),
            line("km/h", 76),
            line("R. Cardoso de Morais", 83),
            line("3 min 698 m", 89),
            line("• Chegada prevista: 22:33", 92)
        )
        val p1 = NineNineCaptureModule().parseOrderedLines(
            nav2230, null, 1220, 2712, FilterConfig(), includeLifecycleStates = true
        )
        assertNotNull(p1)
        assertFalse("Atalho sobre mapa em movimento (km/h + Chegada prevista) nao e cancelamento", p1!!.isCancelledScreen)
        assertTrue(p1.isInActiveRide)

        val nav2312 = listOf(
            line("23:12", 2),
            line("O corrida cancelada", 49),
            line("42", 74),
            line("km/h", 76),
            line("2 min 479 m", 89),
            line("• Chegada prevista: 23:14", 92)
        )
        val p2 = NineNineCaptureModule().parseOrderedLines(
            nav2312, null, 1220, 2712, FilterConfig(), includeLifecycleStates = true
        )
        assertNotNull(p2)
        assertFalse(p2!!.isCancelledScreen)
        assertTrue(p2.isInActiveRide)
    }

    @Test
    fun ninetyNineDeliveryCancellationIsRecognized() {
        // Log real 08/12 15:10:53: cancelamento de 99 Entrega
        val deliveryCancelLines = listOf(
            line("15:10", 2),
            line("Você cancelou a entrega", 8),
            line("Você cancelou a entrega antes de chegar ao endereço de", 11),
            line("coleta", 13),
            line("Política de cancelamento", 17),
            line("Ajuda", 23),
            line("Confirm", 91)
        )
        val parsed = NineNineCaptureModule().parseOrderedLines(
            deliveryCancelLines, null, 1220, 2712, FilterConfig(), includeLifecycleStates = true
        )
        assertNotNull(parsed)
        assertTrue(parsed!!.isCancelledScreen)
        assertTrue(parsed.isContinuePrompt)
    }

    @Test
    fun ocrFixesKnUnitAndRCaronSAndCorruptedPricePrefix() {
        // Log real 08/12 07:28:20: "RŠ1.20/km" e "5 min (2,1 kn)"
        val offer0728 = listOf(
            line("07:28", 2),
            line("Moto", 43),
            line("R$11,50", 49),
            line("RŠ1.20/km", 53),
            line("0% de Taxa99 semanal", 56),
            line("4,89 +999 corridas", 64),
            line("5 min (2,1 kn)", 72),
            line("Rua Srg. Adélino Cândido de Oliveira, 21, Olaria", 74),
            line("14 min (7,4 km)", 80),
            line("Rua Dr. Odilon Benévolo, 163, Benfica", 82),
            line("Aceitar", 88)
        )
        val p0728 = RideOfferParser.parseFromOrderedLines(offer0728, null, 1220, 2712, FilterConfig().rejectButtonHints)
        assertTrue(p0728.isRideOffer)
        assertEquals(2.1, p0728.pickupDistanceKm!!, 0.01)
        assertEquals(9.5, p0728.totalDistanceKm!!, 0.01)
        assertEquals(1.20, p0728.cardPricePerKm!!, 0.01)
        assertNotNull(p0728.pricePerKm)

        // Log real 15:33:26 ("V7,20 1,x") e 22:29:23 ("B8,50 1,7x"), sem confundir nota "4,93"
        assertEquals("R$7,20 1,x", RideOfferParser.fixCurrencyOcr("V7,20 1,x"))
        assertEquals("R$8,50 1,7x", RideOfferParser.fixCurrencyOcr("B8,50 1,7x"))
        assertEquals("4,93 753 corridas", RideOfferParser.fixCurrencyOcr("4,93 753 corridas"))
        assertEquals("4,93", RideOfferParser.fixCurrencyOcr("4,93"))
    }

    @Test
    fun ledgerPreservesKnownPriceWhenRereadLosesPrice() {
        val store = FakeLedgerStore()
        val tracker = RideLedgerTracker(store) {}
        val firstRead = makeOffer(price = 5.50, pickupKm = 1.4, dropoffKm = 2.3, hourly = 25.5, fp = "99|5.5|euclides|joao")
        val rereadNoPrice = makeOffer(price = null, pickupKm = 1.4, dropoffKm = 2.3, hourly = null, fp = "99|euclides|joao")

        tracker.onOfferEvaluated(firstRead, "INTER_ZONE", 0.50, 1_000L)
        tracker.onOfferEvaluated(rereadNoPrice, "INTER_ZONE", 0.50, 2_000L)

        // Motorista aceita no dedo -> tela EM_VIAGEM deve gravar R$ 5,50 (nunca R$ ?)
        val inTrip = firstRead.copy(isRideOffer = false, isInActiveRide = true, allTexts = listOf("Iniciar corrida"))
        tracker.onScreen(inTrip, 4_000L)

        assertEquals(1, store.rows.size)
        assertEquals(5.50, store.rows.getValue(1L).amount, 0.001)
        assertFalse(store.rows.getValue(1L).note.contains("valor não lido"))
    }

    private fun boxLine(text: String, top: Int, bottom: Int): Pair<String, Rect> =
        text to Rect().apply {
            left = 80
            this.top = top
            right = 1100
            this.bottom = bottom
        }

    @Test
    fun offerCycleGuardLocksWhileVisiblePreventsColorResetAndFollowsCacheRules() {
        val guard = OfferCycleGuard(
            activeLockMs = 7_000L,
            repeatCacheTtlMs = 90_000L,
            maxCacheEntries = 16,
            maxGpsDriftKm = 0.15,
            activeStillVisibleGraceMs = 3_000L,
            maxActiveLockMs = 25_000L
        )
        val cfgKey = "cfg-v1"
        val driverHere = -22.850 to -43.260
        val offer = makeOffer(price = 8.50, fp = "fp-99-a")
        val eval = EvaluationResult(decision = Decision.INTER_ZONE, reason = "Entre zonas", dropoffZoneId = 2L)
        val initialGreenPurpleCard = RideCardModel(
            decision = Decision.INTER_ZONE,
            appSource = "99",
            title = "Entre zonas → Olaria",
            statusLabel = "VOCÊ DECIDE",
            priceText = "R$ 8,50",
            stickyWhileOfferVisible = true
        )
        val redRouteWorseCard = initialGreenPurpleCard.copy(
            decision = Decision.OUTSIDE_AREA,
            zoneColorHex = null,
            title = "Trânsito pesado agora",
            statusLabel = "ROTA REAL PIOR · VOCÊ DECIDE"
        )
        val verdictBad = TrafficCheck.Verdict(
            trafficMinutes = 25.0,
            estimatedMinutes = 8.0,
            hourlyNow = 18.0,
            passes = false,
            offerNow = offer,
            problems = listOf("Trânsito agora: 23 min (a 99 dizia 8)")
        )

        // 1) Primeira leitura -> EvaluateFresh
        assertTrue(guard.inspect(offer, cfgKey, driverHere, 1_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
        guard.lockActive(
            parsed = offer,
            configKey = cfgKey,
            wantsAutoReject = false,
            rejectReason = null,
            routeCheckInFlight = true,
            finalizedCard = initialGreenPurpleCard,
            finalizedDecision = Decision.INTER_ZONE,
            nowMs = 1_000L
        )
        assertTrue(guard.inspect(offer, cfgKey, driverHere, 1_800L) is OfferCycleGuard.CheckResult.LockedOnScreen)

        // 2) Rota real piora e card vira VERMELHO (NAO vai direto pro cache se nao decidir)
        guard.recordFinalized(
            OfferCycleGuard.CachedOfferDecision(
                appSource = "99",
                fingerprint = offer.fingerprint,
                signature = OfferSignature.of(offer.appSource, offer.pickupAddress, offer.dropoffAddress),
                price = offer.ridePrice,
                totalDistanceKm = offer.totalDistanceKm,
                configKey = cfgKey,
                driverPoint = driverHere,
                offer = offer,
                evaluation = eval,
                card = redRouteWorseCard,
                trafficVerdict = verdictBad,
                outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                createdAtMs = 2_000L
            ),
            updateActiveLock = true,
            cacheInRepeat = false
        )
        assertTrue(guard.hasPendingManualDecision())

        // Releituras nos 7s e ALEM dos 7s (5,5s, 7,5s, 9,5s e 11,5s) enquanto o card continua aberto ficam travadas,
        // inclusive quando o OCR vem degradado/sem km e sem preco.
        val noisyReread = offer.copy(
            ridePrice = null,
            pickupDistanceKm = null,
            dropoffDistanceKm = null,
            totalDistanceKm = null,
            pickupAddress = "Campeões, 407 - Ramos B8,50",
            fingerprint = "fp-99-degraded"
        )
        val locked1 = guard.inspect(noisyReread, cfgKey, driverHere, 3_500L)
        assertTrue(locked1 is OfferCycleGuard.CheckResult.LockedOnScreen)
        assertEquals(Decision.OUTSIDE_AREA, (locked1 as OfferCycleGuard.CheckResult.LockedOnScreen).lock.finalizedDecision)

        assertTrue(guard.inspect(offer, cfgKey, driverHere, 5_500L) is OfferCycleGuard.CheckResult.LockedOnScreen)
        assertTrue(guard.inspect(offer, cfgKey, driverHere, 7_500L) is OfferCycleGuard.CheckResult.LockedOnScreen)

        val lockedPast7s = guard.inspect(offer, cfgKey, driverHere, 9_500L)
        assertTrue(lockedPast7s is OfferCycleGuard.CheckResult.LockedOnScreen)

        val lockedStillVisible = guard.inspect(offer, cfgKey, driverHere, 11_500L)
        assertTrue(lockedStillVisible is OfferCycleGuard.CheckResult.LockedOnScreen)

        // 3) Se o usuario NAO decidiu (oferta sumiu / aceitou) -> trava zera e NAO vai para o cache!
        guard.clearActiveLock()
        assertFalse(guard.hasPendingManualDecision())
        assertTrue(guard.inspect(offer, cfgKey, driverHere, 25_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)

        // 4) Agora o mesmo cenario, mas o usuario DECIDIU RECUSAR (toque no X ou voz) -> vai para o cache!
        guard.lockActive(
            parsed = offer,
            configKey = cfgKey,
            wantsAutoReject = false,
            rejectReason = null,
            routeCheckInFlight = false,
            finalizedCard = redRouteWorseCard,
            finalizedDecision = Decision.OUTSIDE_AREA,
            nowMs = 30_000L
        )
        guard.recordFinalized(
            OfferCycleGuard.CachedOfferDecision(
                appSource = "99",
                fingerprint = offer.fingerprint,
                signature = OfferSignature.of(offer.appSource, offer.pickupAddress, offer.dropoffAddress),
                price = offer.ridePrice,
                totalDistanceKm = offer.totalDistanceKm,
                configKey = cfgKey,
                driverPoint = driverHere,
                offer = offer,
                evaluation = eval,
                card = redRouteWorseCard,
                trafficVerdict = verdictBad,
                outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                createdAtMs = 30_500L
            ),
            updateActiveLock = true,
            cacheInRepeat = false
        )
        val committed = guard.commitUserRejectedToCache(32_000L)
        assertNotNull(committed)
        guard.clearActiveLock()

        val repeatAfterUserReject = guard.inspect(offer, cfgKey, -22.8503 to -43.2602, 50_000L)
        assertTrue(repeatAfterUserReject is OfferCycleGuard.CheckResult.CacheHit)
        val cachedRejected = (repeatAfterUserReject as OfferCycleGuard.CheckResult.CacheHit).cached
        assertEquals(OfferCycleGuard.ActionOutcome.AUTO_REJECT, cachedRejected.outcome)
        assertTrue(cachedRejected.userRejected)
        assertEquals(Decision.OUTSIDE_AREA, cachedRejected.card.decision)

        // 5) Na v3.52 recusa explicita tolera pequeno reajuste (+R$ 0,50) e deslocamento ate 1,5 km,
        // mas aumento grande (> +R$ 3,00 e > +40%), config alterada, GPS > 1,5 km ou override "✓" -> recalcula
        assertTrue(guard.inspect(offer.copy(ridePrice = 9.00, fingerprint = "fp-99-bump"), cfgKey, driverHere, 50_500L) is OfferCycleGuard.CheckResult.CacheHit)
        assertTrue(guard.inspect(offer.copy(ridePrice = 13.00, fingerprint = "fp-99-b"), cfgKey, driverHere, 51_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
        assertTrue(guard.inspect(offer, "cfg-v2", driverHere, 51_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
        assertTrue(guard.inspect(offer, cfgKey, -22.870 to -43.260, 51_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
        val sig = OfferSignature.of(offer.appSource, offer.pickupAddress, offer.dropoffAddress)!!
        guard.invalidateSignature(sig)
        assertTrue(guard.inspect(offer, cfgKey, driverHere, 52_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)

        // 6) Corrida que ja toca vermelha de cara (OUTSIDE_AREA, cacheInRepeat = true) entra direto no cache
        //    e mantem as travas estritas (reajuste >= R$ 0,05 e GPS > 150 m reavaliam)
        val badOffer = makeOffer(price = 5.00, pickup = "Rua A, 10 - Ramos", dropoff = "Rua B, 20 - Olaria", fp = "fp-bad-1")
        guard.lockActive(badOffer, cfgKey, wantsAutoReject = true, rejectReason = "Fora da área", routeCheckInFlight = false, nowMs = 60_000L)
        guard.recordFinalized(
            OfferCycleGuard.CachedOfferDecision(
                appSource = "99",
                fingerprint = badOffer.fingerprint,
                signature = OfferSignature.of(badOffer.appSource, badOffer.pickupAddress, badOffer.dropoffAddress),
                price = badOffer.ridePrice,
                totalDistanceKm = badOffer.totalDistanceKm,
                configKey = cfgKey,
                driverPoint = driverHere,
                offer = badOffer,
                evaluation = EvaluationResult(Decision.OUTSIDE_AREA, "Fora da área"),
                card = RideCardModel(Decision.OUTSIDE_AREA, "99", "Fora dos critérios", "RECUSANDO"),
                outcome = OfferCycleGuard.ActionOutcome.AUTO_REJECT,
                rejectReason = "Fora da área",
                createdAtMs = 60_000L
            ),
            updateActiveLock = true,
            cacheInRepeat = true
        )
        guard.clearActiveLock()
        val badRepeat = guard.inspect(badOffer, cfgKey, driverHere, 75_000L)
        assertTrue(badRepeat is OfferCycleGuard.CheckResult.CacheHit)
        assertEquals(OfferCycleGuard.ActionOutcome.AUTO_REJECT, (badRepeat as OfferCycleGuard.CheckResult.CacheHit).cached.outcome)
        assertFalse(badRepeat.cached.userRejected)
        assertTrue(guard.inspect(badOffer.copy(ridePrice = 5.50, fingerprint = "fp-bad-2"), cfgKey, driverHere, 76_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
        assertTrue(guard.inspect(badOffer, cfgKey, -22.860 to -43.260, 76_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)

        // 7) Primeira leitura sem preco -> segunda leitura traz o preco -> destrava e reavalia
        val partialOffer = makeOffer(price = null, fp = "fp-partial")
        guard.lockActive(partialOffer, cfgKey, wantsAutoReject = false, rejectReason = null, routeCheckInFlight = false, nowMs = 80_000L)
        val completedOffer = partialOffer.copy(ridePrice = 9.00, fingerprint = "fp-complete")
        assertTrue(guard.inspect(completedOffer, cfgKey, driverHere, 81_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
    }

    @Test
    fun appCaptureRouterIgnoresOwnRedBannerAndReadsOriginal075033Offer() {
        // Replay exato dos boxes de [07:50:33] quando o card vermelho grande estava em Y=340..1210
        val lines = listOf(
            boxLine("07:50", 46, 76),
            boxLine("X", 180, 219),
            boxLine("99 Rota sai da área / barreira", 349, 391),
            boxLine("ROTA REAL PIOR: VOCÊ DECIDE", 422, 456),
            boxLine("RS 8,80", 496, 578),
            boxLine("RS 21,61m liq.", 503, 574),
            boxLine("R$ 1,76/km", 606, 644),
            boxLine("5,0 km ★ 4,95", 606, 644),
            boxLine("8 R$ 0,69 de gasolina", 672, 715),
            boxLine("Lucro R$ 8,11", 670, 710),
            boxLine("X Busca real 3,8 km (a 99 dizia 1,9): passarela ou volta", 892, 930),
            boxLine("Busca sai 1,5 km fora da área (barreira/estação) • Trânsito", 943, 981),
            boxLine("agora: 20 min (a 99 dizia 11) · 7,6 km reais → R$ 21,61/h", 991, 1030),
            boxLine("v Embarque: Rua Sizenando Nabuco, 530, Manguinhos", 1054, 1091),
            boxLine("v Destino: Estação de BRT Santa Luzia, Avenida dos", 1111, 1148),
            boxLine("Campeões, 407 - Ramos", 1156, 1199),
            boxLine("B8,80 1,9x", 1275, 1412),
            boxLine("R$1,74/km", 1442, 1491),
            boxLine("0% de Taxa99 semanal", 1521, 1566),
            boxLine("4,95 259 corridas", 1728, 1771),
            boxLine("5 min (1,9 km)", 1946, 1995),
            boxLine("Rua Sizenando Nabuco, 530, Manguinhos", 2010, 2059),
            boxLine("6 min (3,1 km)", 2101, 2150),
            boxLine("Estação de BRT Santa Luzia, Avenida dos", 2165, 2214),
            boxLine("Campeões, 407 - Ramos", 2226, 2271),
            boxLine("Aceitar", 2369, 2414)
        )

        val cfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = false)
        val parsed = AppCaptureRouter.parseOrderedLines(
            orderedLines = lines,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            config = cfg,
            ownBannerRange = 340..1210
        )

        assertNotNull(parsed)
        assertTrue(parsed!!.isRideOffer)
        assertEquals(8.80, parsed.ridePrice ?: -1.0, 0.01)
        assertEquals(1.9, parsed.pickupDistanceKm ?: -1.0, 0.05)
        assertEquals(5.0, parsed.totalDistanceKm ?: -1.0, 0.05)
        assertTrue(parsed.pickupAddress.orEmpty().contains("Sizenando Nabuco", ignoreCase = true))
        assertFalse(parsed.pickupAddress.orEmpty().contains("Campeões", ignoreCase = true))
        assertTrue(parsed.dropoffAddress.orEmpty().contains("Santa Luzia", ignoreCase = true))
    }
}
