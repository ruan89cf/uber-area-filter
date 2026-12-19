package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.OfferCycleGuard
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.ModePreset
import com.ligeirinho.filtrocorridas.model.PresetDefaults
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.overlay.CardLayoutMetrics
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes unitários (JVM) para os recursos da release v3.52:
 * 1) Recusa explícita pelo motorista (voz / manual) -> toque repetido com reajuste de tarifa e deslocamento GPS
 *    auto-recusa imediatamente em Vermelho puro (`RECUSANDO`, "Recusada antes · recusando"), sem voltar para "VOCÊ DECIDE".
 * 2) Auto-recusa do filtro (`userRejected = false`) mantém regras estritas (+R$ 0,50, GPS > 150 m, TTL > 90 s reavaliam).
 * 3) Controles completos de 3 níveis (`reject` | `decide` | `accept`) + margens configuráveis de distância (`>= 100 m`)
 *    e tempo (`>= 1 min`) no `TrafficCheck`, `FilterConfig`, `ModePreset` e card do serviço.
 */
class V352ReleaseFeaturesTest {

    private fun makeOffer(
        price: Double = 7.00,
        pickupKm: Double = 0.9,
        dropoffKm: Double = 2.4,
        hourly: Double? = null,
        pickup: String = "Rua Paranapanema, 1100, Olaria",
        dropoff: String = "Rua Sargento Aquino, 709",
        fp: String = "fp-${price}-${pickup.hashCode()}"
    ): ParsedRideOffer {
        val total = pickupKm + dropoffKm
        val effectiveHourly = hourly ?: (price / 13.0 * 60.0) // est = 11.0 min (13 - 2 wait)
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
            pricePerKm = price / total,
            hourlyRate = effectiveHourly,
            passengerRating = 4.92,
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
            fingerprint = fp
        )
    }

    // ------------------------------------------------------------------ 1. Recusa explícita repetida (06:59:00 -> 06:59:09 -> 06:59:27)

    @Test
    fun explicitVoiceRefusalAutoRejectsRepeatEvenWithPriceBumpAndGpsDrift() {
        val guard = OfferCycleGuard()
        val cfgKey = "cfg-v352"
        val driverAt065900 = -22.8450 to -43.2650
        // ~300 m ao norte (0.0027 deg lat ~= 300 m)
        val driverAt065927 = -22.8423 to -43.2650
        // ~1.2 km ao norte (dentro do limite de 1.5 km)
        val driverAt1200m = -22.8342 to -43.2650
        // ~1.8 km ao norte (acima do limite de 1.5 km)
        val driverAt1800m = -22.8288 to -43.2650

        val offer065900 = makeOffer(price = 7.00, pickupKm = 0.9, dropoffKm = 2.4, fp = "99|7.00|paranapanema|aquino")
        val eval = EvaluationResult(decision = Decision.INSIDE_AREA, reason = "Dentro da área")
        val worseVerdict = TrafficCheck.Verdict(
            trafficMinutes = 14.0,
            estimatedMinutes = 11.0,
            hourlyNow = null,
            passes = false,
            offerNow = offer065900,
            realPickupKm = 0.9,
            realRideKm = 3.9,
            problems = listOf("Viagem real 3,9 km (a 99 dizia 2,4): passarela ou volta"),
            routeChecked = true,
            timeChecked = false,
            routeFailed = true,
            timeFailed = false,
            resolvedAction = FilterConfig.TRAFFIC_ACTION_DECIDE
        )
        val rubyDecideCard = RideCardModel(
            decision = Decision.OUTSIDE_AREA,
            appSource = "99",
            title = "Trajeto real pior que o da 99",
            statusLabel = "ROTA REAL PIOR · VOCÊ DECIDE",
            priceText = "R$ 7,00",
            zoneColorHex = CardPalette.WORSE_ROUTE_HEX,
            stickyWhileOfferVisible = true,
            quickActionLabel = "✓"
        )

        val t0 = 1_000_000L // 06:59:00
        assertTrue(guard.inspect(offer065900, cfgKey, driverAt065900, t0) is OfferCycleGuard.CheckResult.EvaluateFresh)
        guard.lockActive(
            parsed = offer065900,
            configKey = cfgKey,
            wantsAutoReject = false,
            rejectReason = "Trânsito: Viagem real 3,9 km",
            routeCheckInFlight = false,
            finalizedCard = rubyDecideCard,
            finalizedDecision = Decision.OUTSIDE_AREA,
            nowMs = t0
        )
        guard.recordFinalized(
            OfferCycleGuard.CachedOfferDecision(
                appSource = "99",
                fingerprint = offer065900.fingerprint,
                signature = OfferSignature.of("99", offer065900.pickupAddress, offer065900.dropoffAddress),
                price = offer065900.ridePrice,
                totalDistanceKm = offer065900.totalDistanceKm,
                configKey = cfgKey,
                driverPoint = driverAt065900,
                offer = offer065900,
                evaluation = eval,
                card = rubyDecideCard,
                trafficVerdict = worseVerdict,
                outcome = OfferCycleGuard.ActionOutcome.MANUAL_CARD,
                rejectReason = "Trânsito: Viagem real 3,9 km",
                createdAtMs = t0
            ),
            updateActiveLock = true,
            cacheInRepeat = false
        )

        // 06:59:09: Motorista diz 'recusa' por voz -> grava com userRejected=true
        val committed = guard.commitUserRejectedToCache(t0 + 9_000L)
        assertNotNull(committed)
        assertTrue(committed!!.userRejected)
        assertEquals(OfferCycleGuard.ActionOutcome.AUTO_REJECT, committed.outcome)
        assertNull("Card gravado de recusa explícita deve ser Vermelho puro (zoneColorHex=null)", committed.card.zoneColorHex)
        guard.clearActiveLock()

        // 06:59:27 (18 s depois): mesma corrida toca com +R$ 0,50 (R$ 7,50) e 300 m de deslocamento GPS!
        val offer065927 = makeOffer(price = 7.50, pickupKm = 0.9, dropoffKm = 2.4, fp = "99|7.50|paranapanema|aquino")
        val hitRes = guard.inspect(offer065927, cfgKey, driverAt065927, t0 + 27_000L)
        assertTrue("Repetição após recusa por voz com +R$ 0,50 e 300 m GPS DEVE dar CacheHit", hitRes is OfferCycleGuard.CheckResult.CacheHit)
        val cached = (hitRes as OfferCycleGuard.CheckResult.CacheHit).cached
        assertEquals(OfferCycleGuard.ActionOutcome.AUTO_REJECT, cached.outcome)
        assertTrue(cached.userRejected)

        // Card exibido no CacheHit DEVE ser Vermelho puro RECUSANDO ("Recusada antes · recusando"), NUNCA Rubi-Vinho!
        val displayCard = UberAccessibilityService.buildCachedOfferDisplayCard(
            cached = cached,
            incomingPriceText = "R$ 7,50",
            bannerHideMs = 5_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            actionsPaused = false,
            autoRejectEnabled = true
        )
        assertEquals(Decision.OUTSIDE_AREA, displayCard.decision)
        assertNull("Nunca pode voltar para WORSE_ROUTE_HEX após recusa explícita", displayCard.zoneColorHex)
        assertEquals("RECUSANDO", displayCard.statusLabel)
        assertEquals("Recusada antes · recusando", displayCard.title)
        assertEquals("R$ 7,50", displayCard.priceText)
        assertFalse(displayCard.stickyWhileOfferVisible)
        assertNull(displayCard.quickActionLabel)

        // Também bate com 1,2 km de deslocamento, tarifa menor (R$ 6,50) e até 4 min depois (TTL = 5 min)
        assertTrue(guard.inspect(offer065927, cfgKey, driverAt1200m, t0 + 9_000L + 240_000L) is OfferCycleGuard.CheckResult.CacheHit)
        val lowerFare = offer065900.copy(ridePrice = 6.50, fingerprint = "99|6.50|paranapanema|aquino")
        assertTrue(guard.inspect(lowerFare, cfgKey, driverAt065927, t0 + 40_000L) is OfferCycleGuard.CheckResult.CacheHit)

        // Limites superiores: > 1,5 km GPS, salto > +R$ 3,00 e > +40%, ou > 5 min TTL -> EvaluateFresh
        assertTrue(guard.inspect(offer065927, cfgKey, driverAt1800m, t0 + 40_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
        val hugeBump = offer065900.copy(ridePrice = 11.50, fingerprint = "99|11.50|paranapanema|aquino")
        assertTrue(guard.inspect(hugeBump, cfgKey, driverAt065927, t0 + 40_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
        assertTrue(
            "Após 5 min (TTL expirado) deve reavaliar",
            guard.inspect(offer065927, cfgKey, driverAt065927, t0 + 9_000L + OfferCycleGuard.USER_REJECT_TTL_MS + 1_000L) is OfferCycleGuard.CheckResult.EvaluateFresh
        )
    }

    @Test
    fun nonUserAutoRejectStillReevaluatesOnPriceBumpGpsDriftOrShortTtl() {
        val guard = OfferCycleGuard()
        val cfgKey = "cfg-v352"
        val driverHere = -22.8450 to -43.2650
        val driver300m = -22.8423 to -43.2650
        val offer = makeOffer(price = 7.00, fp = "99|7.00|auto-reject")
        val card = RideCardModel(Decision.OUTSIDE_AREA, "99", "Fora dos critérios", "RECUSANDO")

        val t0 = 500_000L
        guard.lockActive(offer, cfgKey, wantsAutoReject = true, rejectReason = "R$/km baixo", routeCheckInFlight = false, nowMs = t0)
        guard.recordFinalized(
            OfferCycleGuard.CachedOfferDecision(
                appSource = "99",
                fingerprint = offer.fingerprint,
                signature = OfferSignature.of("99", offer.pickupAddress, offer.dropoffAddress),
                price = offer.ridePrice,
                totalDistanceKm = offer.totalDistanceKm,
                configKey = cfgKey,
                driverPoint = driverHere,
                offer = offer,
                evaluation = EvaluationResult(Decision.OUTSIDE_AREA, "R$/km baixo"),
                card = card,
                outcome = OfferCycleGuard.ActionOutcome.AUTO_REJECT,
                rejectReason = "R$/km baixo",
                createdAtMs = t0,
                userRejected = false
            ),
            updateActiveLock = true,
            cacheInRepeat = true
        )
        guard.clearActiveLock()

        // Mesmo preço e GPS próximo -> CacheHit (userRejected = false)
        val sameHit = guard.inspect(offer, cfgKey, driverHere, t0 + 20_000L)
        assertTrue(sameHit is OfferCycleGuard.CheckResult.CacheHit)
        assertFalse((sameHit as OfferCycleGuard.CheckResult.CacheHit).cached.userRejected)

        // +R$ 0,50 -> reavalia (pode ter passado nas regras agora!)
        val bumped = offer.copy(ridePrice = 7.50, fingerprint = "99|7.50|auto-reject")
        assertTrue(guard.inspect(bumped, cfgKey, driverHere, t0 + 20_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)

        // 300 m GPS (> 150 m) -> reavalia
        assertTrue(guard.inspect(offer, cfgKey, driver300m, t0 + 20_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)

        // 95 s (> 90 s TTL) -> reavalia
        assertTrue(guard.inspect(offer, cfgKey, driverHere, t0 + 95_000L) is OfferCycleGuard.CheckResult.EvaluateFresh)
    }

    // ------------------------------------------------------------------ 2. Margem de distância (100 m e 700 m) x 3 ações

    @Test
    fun trafficRouteMarginMetersAt100mAnd700mWithRejectDecideAccept() {
        val baseCfg = FilterConfig(
            zonesEnabled = true,
            filterByHourlyRateEnabled = false,
            filterByPricePerKmEnabled = false,
            filterByPickupDistEnabled = false,
            filterByTotalDistEnabled = false,
            trafficTimeAction = FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficTimeCheckEnabled = false
        )
        // Busca do card 0,20 km vs real 0,35 km (+150 m, 1,75x): falha em 100 m, passa em 700 m
        val shortDetourOffer = makeOffer(price = 7.00, pickupKm = 0.20, dropoffKm = 1.80)

        val v100Reject = TrafficCheck.judge(
            shortDetourOffer, trafficMinutes = 11.0,
            config = baseCfg.withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(trafficRouteMarginMeters = 100),
            pickupKm = 0.35, rideKm = 1.80, pickupStraightKm = 0.20
        )
        assertFalse(v100Reject.passes)
        assertTrue(v100Reject.routeFailed)
        assertFalse(v100Reject.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, v100Reject.resolvedAction)

        val v100Decide = TrafficCheck.judge(
            shortDetourOffer, trafficMinutes = 11.0,
            config = baseCfg.withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_DECIDE).copy(trafficRouteMarginMeters = 100),
            pickupKm = 0.35, rideKm = 1.80, pickupStraightKm = 0.20
        )
        assertFalse(v100Decide.passes)
        assertTrue(v100Decide.routeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, v100Decide.resolvedAction)

        val v100Accept = TrafficCheck.judge(
            shortDetourOffer, trafficMinutes = 11.0,
            config = baseCfg.withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_ACCEPT).copy(trafficRouteMarginMeters = 100),
            pickupKm = 0.35, rideKm = 1.80, pickupStraightKm = 0.20
        )
        assertTrue(v100Accept.passes)
        assertFalse(v100Accept.routeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, v100Accept.resolvedAction)

        val v700Pass = TrafficCheck.judge(
            shortDetourOffer, trafficMinutes = 11.0,
            config = baseCfg.withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(trafficRouteMarginMeters = 700),
            pickupKm = 0.35, rideKm = 1.80, pickupStraightKm = 0.20
        )
        assertTrue("+150 m deve passar com margem de 700 m", v700Pass.passes)
        assertFalse(v700Pass.routeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, v700Pass.resolvedAction)

        // Desvio grande: busca 1,00 km vs real 1,80 km (+800 m, 1,80x): falha em 700 m
        val bigDetourOffer = makeOffer(price = 9.00, pickupKm = 1.00, dropoffKm = 2.00)
        val v700Reject = TrafficCheck.judge(
            bigDetourOffer, trafficMinutes = 11.0,
            config = baseCfg.withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(trafficRouteMarginMeters = 700),
            pickupKm = 1.80, rideKm = 2.00, pickupStraightKm = 0.90
        )
        assertFalse(v700Reject.passes)
        assertTrue(v700Reject.routeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, v700Reject.resolvedAction)

        // Card de reprovação: REJECT -> Vermelho puro RECUSANDO; DECIDE -> Rubi-Vinho VOCÊ DECIDE
        val rejectCard = UberAccessibilityService.buildTrafficRejectedCard(
            appSource = "99",
            traffic = v700Reject,
            priceText = "R$ 9,00",
            hourlyText = "R$ 41/h",
            secondaryMetrics = emptyList(),
            fuelText = null,
            profitText = null,
            profitPositive = true,
            baseChecklist = "✔ Critérios ok",
            autoHideMs = 5_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            structured = null,
            zoneWasUncertain = false,
            quickAcceptLabel = "✓",
            actionsPaused = false,
            autoRejectEnabled = true
        )
        assertEquals(Decision.OUTSIDE_AREA, rejectCard.decision)
        assertNull("Modo REJECT deve usar Vermelho puro (zoneColorHex=null)", rejectCard.zoneColorHex)
        assertEquals("RECUSANDO", rejectCard.statusLabel)
        assertFalse(rejectCard.stickyWhileOfferVisible)
        assertNull(rejectCard.quickActionLabel)

        val decideCard = UberAccessibilityService.buildTrafficRejectedCard(
            appSource = "99",
            traffic = v100Decide,
            priceText = "R$ 7,00",
            hourlyText = "R$ 32/h",
            secondaryMetrics = emptyList(),
            fuelText = null,
            profitText = null,
            profitPositive = true,
            baseChecklist = "✔ Critérios ok",
            autoHideMs = 5_000L,
            anchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
            structured = null,
            zoneWasUncertain = false,
            quickAcceptLabel = "✓",
            actionsPaused = false,
            autoRejectEnabled = true
        )
        assertEquals(Decision.OUTSIDE_AREA, decideCard.decision)
        assertEquals(CardPalette.WORSE_ROUTE_HEX, decideCard.zoneColorHex)
        assertEquals("ROTA REAL PIOR · VOCÊ DECIDE", decideCard.statusLabel)
        assertTrue(decideCard.stickyWhileOfferVisible)
        assertEquals("✓", decideCard.quickActionLabel)
    }

    // ------------------------------------------------------------------ 3. Margem de tempo (1, 2, 5 min) x 3 ações

    @Test
    fun trafficTimeMarginMinutesAt1_2_5WithRejectDecideAccept() {
        val baseCfg = FilterConfig(
            zonesEnabled = true,
            filterByHourlyRateEnabled = false, // isola margem de minutos puros
            filterByPricePerKmEnabled = false,
            filterByPickupDistEnabled = false,
            filterByTotalDistEnabled = false,
            trafficRouteAction = FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficCheckEnabled = false
        )
        // Offer com est = 11.0 min (7.00 / (11+2) * 60 = 32.31/h)
        val offer = makeOffer(price = 7.00, pickupKm = 1.0, dropoffKm = 2.0)
        assertEquals(11.0, TrafficCheck.estimatedMinutes(offer)!!, 0.01)

        // +1 min efetivo (trafficMinutes = 14.0 -> effective = 12.0 vs est 11.0)
        val v1mReject = TrafficCheck.judge(
            offer, trafficMinutes = 14.0,
            config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(trafficTimeMarginMinutes = 1)
        )
        assertFalse(v1mReject.passes)
        assertTrue(v1mReject.timeFailed)
        assertFalse(v1mReject.routeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, v1mReject.resolvedAction)

        val v1mDecide = TrafficCheck.judge(
            offer, trafficMinutes = 14.0,
            config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_DECIDE).copy(trafficTimeMarginMinutes = 1)
        )
        assertFalse(v1mDecide.passes)
        assertTrue(v1mDecide.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, v1mDecide.resolvedAction)

        val v1mAccept = TrafficCheck.judge(
            offer, trafficMinutes = 14.0,
            config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_ACCEPT).copy(trafficTimeMarginMinutes = 1)
        )
        assertTrue(v1mAccept.passes)
        assertFalse(v1mAccept.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, v1mAccept.resolvedAction)

        // Mesmo +1 min passa quando margem = 2 min
        assertTrue(
            TrafficCheck.judge(
                offer, trafficMinutes = 14.0,
                config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(trafficTimeMarginMinutes = 2)
            ).passes
        )

        // +2 min efetivo (trafficMinutes = 15.0 -> effective = 13.0 vs est 11.0): falha em 2 min, passa em 5 min
        val v2mFail = TrafficCheck.judge(
            offer, trafficMinutes = 15.0,
            config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(trafficTimeMarginMinutes = 2)
        )
        assertFalse(v2mFail.passes)
        assertTrue(v2mFail.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, v2mFail.resolvedAction)

        assertTrue(
            TrafficCheck.judge(
                offer, trafficMinutes = 15.0,
                config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(trafficTimeMarginMinutes = 5)
            ).passes
        )

        // +5 min efetivo (trafficMinutes = 18.0 -> effective = 16.0 vs est 11.0): falha em 5 min (reject/decide), passa em accept
        val v5mReject = TrafficCheck.judge(
            offer, trafficMinutes = 18.0,
            config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(trafficTimeMarginMinutes = 5)
        )
        assertFalse(v5mReject.passes)
        assertTrue(v5mReject.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, v5mReject.resolvedAction)

        val v5mDecide = TrafficCheck.judge(
            offer, trafficMinutes = 18.0,
            config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_DECIDE).copy(trafficTimeMarginMinutes = 5)
        )
        assertFalse(v5mDecide.passes)
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, v5mDecide.resolvedAction)

        val v5mAccept = TrafficCheck.judge(
            offer, trafficMinutes = 18.0,
            config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_ACCEPT).copy(trafficTimeMarginMinutes = 5)
        )
        assertTrue(v5mAccept.passes)
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, v5mAccept.resolvedAction)

        // Mesmo abaixo da margem de minutos (margin=10 min), se R$/h cair abaixo do mínimo -> timeFailed=true!
        val vHourlyDrop = TrafficCheck.judge(
            offer, trafficMinutes = 15.0,
            config = baseCfg.withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_REJECT).copy(
                trafficTimeMarginMinutes = 10,
                filterByHourlyRateEnabled = true,
                minHourlyRate = 30.0,
                useNetHourlyRate = false
            )
        )
        assertFalse("Queda de R$/h pelo trânsito deve reprovar mesmo dentro da margem de minutos", vHourlyDrop.passes)
        assertTrue(vHourlyDrop.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, vHourlyDrop.resolvedAction)
    }

    // ------------------------------------------------------------------ 4. Precedência combinada (reject > decide > accept)

    @Test
    fun combinedRouteAndTimeActionPrecedenceRejectOverDecideOverAccept() {
        val baseCfg = FilterConfig(
            zonesEnabled = true,
            filterByHourlyRateEnabled = false,
            filterByPricePerKmEnabled = false,
            filterByPickupDistEnabled = false,
            filterByTotalDistEnabled = false,
            trafficRouteMarginMeters = 700,
            trafficTimeMarginMinutes = 2
        )
        val offer = makeOffer(price = 9.00, pickupKm = 1.0, dropoffKm = 2.0)

        // Rota = DECIDE, Tempo = REJECT
        val routeDecideTimeReject = baseCfg
            .withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_DECIDE)
            .withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_REJECT)

        // Só rota falha -> DECIDE
        val onlyRouteFails = TrafficCheck.judge(
            offer, trafficMinutes = 11.0, config = routeDecideTimeReject,
            pickupKm = 2.2, rideKm = 2.0, pickupStraightKm = 0.8
        )
        assertFalse(onlyRouteFails.passes)
        assertTrue(onlyRouteFails.routeFailed)
        assertFalse(onlyRouteFails.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, onlyRouteFails.resolvedAction)

        // Só tempo falha -> REJECT
        val onlyTimeFails = TrafficCheck.judge(
            offer, trafficMinutes = 18.0, config = routeDecideTimeReject,
            pickupKm = 1.0, rideKm = 2.0, pickupStraightKm = 0.8
        )
        assertFalse(onlyTimeFails.passes)
        assertFalse(onlyTimeFails.routeFailed)
        assertTrue(onlyTimeFails.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, onlyTimeFails.resolvedAction)

        // Ambos falham -> REJECT vence DECIDE!
        val bothFail1 = TrafficCheck.judge(
            offer, trafficMinutes = 18.0, config = routeDecideTimeReject,
            pickupKm = 2.2, rideKm = 2.0, pickupStraightKm = 0.8
        )
        assertFalse(bothFail1.passes)
        assertTrue(bothFail1.routeFailed)
        assertTrue(bothFail1.timeFailed)
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, bothFail1.resolvedAction)

        // Rota = REJECT, Tempo = DECIDE -> quando ambos falham, REJECT vence; quando só tempo falha, DECIDE
        val routeRejectTimeDecide = baseCfg
            .withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_REJECT)
            .withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_DECIDE)
        val bothFail2 = TrafficCheck.judge(
            offer, trafficMinutes = 18.0, config = routeRejectTimeDecide,
            pickupKm = 2.2, rideKm = 2.0, pickupStraightKm = 0.8
        )
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, bothFail2.resolvedAction)

        val timeOnlyDecide = TrafficCheck.judge(
            offer, trafficMinutes = 18.0, config = routeRejectTimeDecide,
            pickupKm = 1.0, rideKm = 2.0, pickupStraightKm = 0.8
        )
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, timeOnlyDecide.resolvedAction)

        // Ambos ACCEPT -> needsTrafficCheck = false, shouldCheck = false, judge passa
        val bothAccept = baseCfg
            .withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_ACCEPT)
            .withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_ACCEPT)
        assertFalse(bothAccept.needsTrafficCheck())
        assertFalse(TrafficCheck.shouldCheck(offer, bothAccept))
        val acceptVerdict = TrafficCheck.judge(
            offer, trafficMinutes = 25.0, config = bothAccept,
            pickupKm = 4.0, rideKm = 5.0, pickupStraightKm = 0.8
        )
        assertTrue(acceptVerdict.passes)
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, acceptVerdict.resolvedAction)
    }

    // ------------------------------------------------------------------ 5. FilterConfig + ModePreset retrocompatibilidade

    @Test
    fun configAndPresetHelpersStayInSyncAndPreserveLegacyDefaults() {
        // Legado: trafficCheckEnabled=false / trafficTimeCheckEnabled=false sem passar action -> effective = ACCEPT
        val legacyOff = FilterConfig(trafficCheckEnabled = false, trafficTimeCheckEnabled = false)
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, legacyOff.effectiveTrafficRouteAction())
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, legacyOff.effectiveTrafficTimeAction())
        assertFalse(legacyOff.needsTrafficCheck())

        // withTraffic*Action sincroniza booleans
        val toggled = legacyOff
            .withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_REJECT)
            .withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_DECIDE)
        assertTrue(toggled.trafficCheckEnabled)
        assertTrue(toggled.trafficTimeCheckEnabled)
        assertTrue(toggled.needsTrafficCheck())
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, toggled.effectiveTrafficRouteAction())
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, toggled.effectiveTrafficTimeAction())

        // Presets Moto vs Carro
        val motoDefault = PresetDefaults.defaultModePresets(VehicleProfile.MOTO).first()
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, motoDefault.effectiveTrafficRouteAction())
        assertEquals(700, motoDefault.trafficRouteMarginMeters)
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, motoDefault.effectiveTrafficTimeAction())
        assertEquals(2, motoDefault.trafficTimeMarginMinutes)

        val carroDefault = PresetDefaults.defaultModePresets(VehicleProfile.CARRO).first()
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, carroDefault.effectiveTrafficRouteAction())
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, carroDefault.effectiveTrafficTimeAction())

        // Round-trip JSON + retrocompatibilidade JSON legado (sem novos campos)
        val customPreset = motoDefault
            .withTrafficRouteAction(FilterConfig.TRAFFIC_ACTION_REJECT)
            .withTrafficTimeAction(FilterConfig.TRAFFIC_ACTION_DECIDE)
            .copy(trafficRouteMarginMeters = 300, trafficTimeMarginMinutes = 4)
        val reloaded = ModePreset.fromJson(customPreset.toJson(), defaultTrafficTime = false)!!
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, reloaded.trafficRouteAction)
        assertEquals(300, reloaded.trafficRouteMarginMeters)
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, reloaded.trafficTimeAction)
        assertEquals(4, reloaded.trafficTimeMarginMinutes)

        val appliedCfg = reloaded.applyTo(FilterConfig())
        assertEquals(FilterConfig.TRAFFIC_ACTION_REJECT, appliedCfg.trafficRouteAction)
        assertEquals(300, appliedCfg.trafficRouteMarginMeters)
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, appliedCfg.trafficTimeAction)
        assertEquals(4, appliedCfg.trafficTimeMarginMinutes)
        assertTrue(appliedCfg.trafficCheckEnabled)
        assertTrue(appliedCfg.trafficTimeCheckEnabled)

        val legacyJson = JSONObject()
            .put("id", "legado")
            .put("name", "Legado")
            .put("trafficCheckEnabled", true)
            .put("trafficTimeCheckEnabled", false)
        val fromLegacy = ModePreset.fromJson(legacyJson, defaultTrafficTime = false)!!
        assertEquals(FilterConfig.TRAFFIC_ACTION_DECIDE, fromLegacy.trafficRouteAction)
        assertEquals(700, fromLegacy.trafficRouteMarginMeters)
        assertEquals(FilterConfig.TRAFFIC_ACTION_ACCEPT, fromLegacy.trafficTimeAction)
        assertEquals(2, fromLegacy.trafficTimeMarginMinutes)
    }
}
