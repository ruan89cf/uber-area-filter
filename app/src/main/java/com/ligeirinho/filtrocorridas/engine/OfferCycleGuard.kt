package com.ligeirinho.filtrocorridas.engine

import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import kotlin.math.abs

/**
 * Trava anti-releitura (1–7 s) enquanto o card da oferta está na tela + cache curto (90 s)
 * para quando a 99 toca a mesma corrida uma 2ª vez em seguida:
 * - Impede que uma corrida cuja rota real deu ruim (card vermelho) volte a ficar verde/roxo
 *   enquanto o card da 99 ainda está aberto por causa de novas leituras de OCR.
 * - Zera a trava na hora quando a corrida sai da tela, é aceita ou é recusada.
 * - Reaproveita a decisão e o veredito da rota quando a mesma oferta volta a tocar logo depois
 *   com o mesmo preço, mesmas regras e posição próxima.
 */
class OfferCycleGuard(
    private val activeLockMs: Long = DEFAULT_ACTIVE_LOCK_MS,
    private val repeatCacheTtlMs: Long = DEFAULT_REPEAT_CACHE_TTL_MS,
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    private val maxGpsDriftKm: Double = DEFAULT_MAX_GPS_DRIFT_KM,
    private val activeStillVisibleGraceMs: Long = DEFAULT_STILL_VISIBLE_GRACE_MS,
    private val maxActiveLockMs: Long = DEFAULT_MAX_ACTIVE_LOCK_MS,
    private val userRejectTtlMs: Long = USER_REJECT_TTL_MS,
    private val userRejectMaxGpsDriftKm: Double = USER_REJECT_MAX_GPS_DRIFT_KM
) {
    enum class ActionOutcome {
        MANUAL_CARD,
        AUTO_REJECT,
        AUTO_ACCEPT
    }

    data class CachedOfferDecision(
        val appSource: String,
        val fingerprint: String,
        val signature: OfferSignature?,
        val price: Double?,
        val totalDistanceKm: Double?,
        val configKey: String,
        val driverPoint: Pair<Double, Double>?,
        val offer: ParsedRideOffer,
        val evaluation: EvaluationResult,
        val card: RideCardModel,
        val trafficVerdict: TrafficCheck.Verdict? = null,
        val trafficQuotaExceeded: Boolean = false,
        val outcome: ActionOutcome,
        val rejectReason: String? = null,
        val quickLabel: String? = null,
        val createdAtMs: Long,
        val rawFingerprint: String = fingerprint,
        val rawSignature: OfferSignature? = signature,
        val userRejected: Boolean = false
    )

    data class ActiveLock(
        val appSource: String,
        val fingerprint: String,
        val signature: OfferSignature?,
        val price: Double?,
        val totalDistanceKm: Double?,
        val configKey: String,
        var wantsAutoReject: Boolean,
        var rejectReason: String?,
        val lockedAtMs: Long,
        var lastSeenAtMs: Long,
        var routeCheckInFlight: Boolean,
        var finalizedCard: RideCardModel? = null,
        var finalizedDecision: Decision? = null,
        val rawFingerprint: String = fingerprint,
        val rawSignature: OfferSignature? = signature,
        val pickupNorm: String = "",
        val dropoffNorm: String = "",
        val rawPickupNorm: String = pickupNorm,
        val rawDropoffNorm: String = dropoffNorm,
        var pendingManualDecision: CachedOfferDecision? = null,
        var userRejected: Boolean = false
    )

    sealed class CheckResult {
        data class LockedOnScreen(val lock: ActiveLock) : CheckResult()
        data class CacheHit(val cached: CachedOfferDecision) : CheckResult()
        object EvaluateFresh : CheckResult()
    }

    private var activeLock: ActiveLock? = null
    private val repeatCache = ArrayList<CachedOfferDecision>()

    private fun signatureOf(parsed: ParsedRideOffer): OfferSignature? =
        OfferSignature.of(parsed.appSource, parsed.pickupAddress, parsed.dropoffAddress)

    private fun matchesOffer(
        appA: String,
        fpA: String,
        sigA: OfferSignature?,
        rawFpA: String,
        rawSigA: OfferSignature?,
        appB: String,
        fpB: String,
        sigB: OfferSignature?
    ): Boolean {
        if (!appA.equals(appB, ignoreCase = true)) return false
        if (fpB.isNotBlank() && (fpA == fpB || (rawFpA.isNotBlank() && rawFpA == fpB))) return true
        if (sigB != null) {
            if (sigA != null && sigA.matches(sigB)) return true
            if (rawSigA != null && rawSigA.matches(sigB)) return true
        }
        return false
    }

    private fun isIncompleteReadingCompleted(
        lockedPrice: Double?,
        lockedTotalKm: Double?,
        parsed: ParsedRideOffer
    ): Boolean {
        if (lockedPrice == null && parsed.ridePrice != null) return true
        if (lockedTotalKm == null && parsed.totalDistanceKm != null) return true
        return false
    }

    private fun priceChangedSignificantly(lockedPrice: Double?, newPrice: Double?): Boolean {
        if (lockedPrice == null || newPrice == null) return false
        return abs(lockedPrice - newPrice) >= 0.15
    }

    private fun degradedSameOfferMatches(lock: ActiveLock, parsed: ParsedRideOffer): Boolean {
        if (!lock.appSource.equals(parsed.appSource, ignoreCase = true)) return false
        val frameDegraded = parsed.totalDistanceKm == null || parsed.pickupDistanceKm == null || parsed.ridePrice == null
        val lockedComplete = lock.totalDistanceKm != null && lock.price != null
        if (!frameDegraded || !lockedComplete) return false
        val pNorm = TextNormalizer.normalize(parsed.pickupAddress.orEmpty())
        val dNorm = TextNormalizer.normalize(parsed.dropoffAddress.orEmpty())
        fun addrMatches(candidate: String, lockedA: String, lockedB: String): Boolean {
            if (candidate.length < 8) return false
            if (lockedA.isNotEmpty() && (lockedA == candidate || lockedA.contains(candidate) || candidate.contains(lockedA))) return true
            if (lockedB.isNotEmpty() && (lockedB == candidate || lockedB.contains(candidate) || candidate.contains(lockedB))) return true
            return false
        }
        return addrMatches(pNorm, lock.pickupNorm, lock.rawPickupNorm) ||
            addrMatches(dNorm, lock.dropoffNorm, lock.rawDropoffNorm)
    }

    private fun activeLockMatches(lock: ActiveLock, parsed: ParsedRideOffer, configKey: String, nowMs: Long): Boolean {
        if (lock.configKey != configKey) return false
        val elapsed = nowMs - lock.lockedAtMs
        val stillVisible = nowMs - lock.lastSeenAtMs <= activeStillVisibleGraceMs
        val withinWindow = ((elapsed <= activeLockMs) || stillVisible || lock.routeCheckInFlight) &&
            (elapsed <= maxActiveLockMs)
        if (!withinWindow) return false
        val sig = signatureOf(parsed)
        val directMatch = matchesOffer(
            lock.appSource, lock.fingerprint, lock.signature, lock.rawFingerprint, lock.rawSignature,
            parsed.appSource, parsed.fingerprint, sig
        )
        if (!directMatch) {
            return stillVisible && degradedSameOfferMatches(lock, parsed)
        }
        if (isIncompleteReadingCompleted(lock.price, lock.totalDistanceKm, parsed)) return false
        if (parsed.totalDistanceKm != null && priceChangedSignificantly(lock.price, parsed.ridePrice)) return false
        return true
    }

    @Synchronized
    fun inspect(
        parsed: ParsedRideOffer,
        configKey: String,
        driverPoint: Pair<Double, Double>?,
        nowMs: Long
    ): CheckResult {
        val lock = activeLock
        if (lock != null) {
            if (activeLockMatches(lock, parsed, configKey, nowMs)) {
                lock.lastSeenAtMs = nowMs
                return CheckResult.LockedOnScreen(lock)
            }
            activeLock = null
        }

        val sig = signatureOf(parsed)
        repeatCache.removeAll { entry ->
            val ttl = if (entry.userRejected) userRejectTtlMs else repeatCacheTtlMs
            nowMs - entry.createdAtMs > ttl
        }

        val hit = repeatCache.lastOrNull { entry ->
            if (entry.configKey != configKey) return@lastOrNull false
            if (!matchesOffer(
                    entry.appSource, entry.fingerprint, entry.signature, entry.rawFingerprint, entry.rawSignature,
                    parsed.appSource, parsed.fingerprint, sig
                )
            ) {
                return@lastOrNull false
            }
            val priceOk = if (entry.userRejected) {
                when {
                    entry.price == null || parsed.ridePrice == null -> true
                    parsed.ridePrice <= entry.price -> true
                    else -> {
                        val delta = parsed.ridePrice - entry.price
                        val maxBump = maxOf(
                            USER_REJECT_MAX_PRICE_BUMP_BRL,
                            entry.price * USER_REJECT_MAX_PRICE_BUMP_RATIO
                        )
                        delta <= maxBump + 1e-6
                    }
                }
            } else {
                when {
                    entry.price == null && parsed.ridePrice == null -> true
                    entry.price != null && parsed.ridePrice != null -> abs(entry.price - parsed.ridePrice) < 0.05
                    else -> false
                }
            }
            if (!priceOk) return@lastOrNull false
            val allowedDriftKm = if (entry.userRejected) userRejectMaxGpsDriftKm else maxGpsDriftKm
            val gpsOk = if (entry.driverPoint != null && driverPoint != null) {
                AreaEvaluator.haversineKm(
                    entry.driverPoint.first, entry.driverPoint.second,
                    driverPoint.first, driverPoint.second
                ) <= allowedDriftKm
            } else {
                true
            }
            gpsOk
        }

        return if (hit != null) CheckResult.CacheHit(hit) else CheckResult.EvaluateFresh
    }

    @Synchronized
    fun isCurrentlyLocked(parsed: ParsedRideOffer, configKey: String, nowMs: Long): Boolean {
        val lock = activeLock ?: return false
        return activeLockMatches(lock, parsed, configKey, nowMs)
    }

    @Synchronized
    fun lockActive(
        parsed: ParsedRideOffer,
        configKey: String,
        wantsAutoReject: Boolean,
        rejectReason: String?,
        routeCheckInFlight: Boolean,
        finalizedCard: RideCardModel? = null,
        finalizedDecision: Decision? = null,
        nowMs: Long,
        rawFingerprint: String = parsed.fingerprint,
        rawSignature: OfferSignature? = null,
        rawPickupAddress: String? = null,
        rawDropoffAddress: String? = null,
        userRejected: Boolean = false
    ) {
        val sig = signatureOf(parsed)
        val pNorm = TextNormalizer.normalize(parsed.pickupAddress.orEmpty())
        val dNorm = TextNormalizer.normalize(parsed.dropoffAddress.orEmpty())
        val rawPNorm = rawPickupAddress?.let { TextNormalizer.normalize(it) }.takeUnless { it.isNullOrEmpty() } ?: pNorm
        val rawDNorm = rawDropoffAddress?.let { TextNormalizer.normalize(it) }.takeUnless { it.isNullOrEmpty() } ?: dNorm
        activeLock = ActiveLock(
            appSource = parsed.appSource,
            fingerprint = parsed.fingerprint,
            signature = sig,
            price = parsed.ridePrice,
            totalDistanceKm = parsed.totalDistanceKm,
            configKey = configKey,
            wantsAutoReject = wantsAutoReject,
            rejectReason = rejectReason,
            lockedAtMs = nowMs,
            lastSeenAtMs = nowMs,
            routeCheckInFlight = routeCheckInFlight,
            finalizedCard = finalizedCard,
            finalizedDecision = finalizedDecision,
            rawFingerprint = rawFingerprint,
            rawSignature = rawSignature ?: sig,
            pickupNorm = pNorm,
            dropoffNorm = dNorm,
            rawPickupNorm = rawPNorm,
            rawDropoffNorm = rawDNorm,
            pendingManualDecision = null,
            userRejected = userRejected
        )
    }

    @Synchronized
    fun recordFinalized(cached: CachedOfferDecision, updateActiveLock: Boolean = true, cacheInRepeat: Boolean = true) {
        val matchedLock = activeLock?.takeIf { lock ->
            matchesOffer(
                lock.appSource, lock.fingerprint, lock.signature, lock.rawFingerprint, lock.rawSignature,
                cached.appSource, cached.fingerprint, cached.signature
            )
        }
        if (updateActiveLock && matchedLock != null) {
            matchedLock.routeCheckInFlight = false
            matchedLock.finalizedCard = cached.card
            matchedLock.finalizedDecision = cached.card.decision
            matchedLock.wantsAutoReject = cached.outcome == ActionOutcome.AUTO_REJECT
            matchedLock.rejectReason = cached.rejectReason
        }
        val eligForCache = cached.evaluation.decision != Decision.UNKNOWN_KEEP && !cached.offer.isNegotiable
        if (!cacheInRepeat) {
            if (matchedLock != null && eligForCache) {
                matchedLock.pendingManualDecision = cached
            }
            return
        }
        if (matchedLock != null) {
            matchedLock.pendingManualDecision = null
        }
        if (!eligForCache || cached.outcome == ActionOutcome.AUTO_ACCEPT) {
            return
        }
        repeatCache.removeAll { existing ->
            existing.appSource.equals(cached.appSource, ignoreCase = true) && (
                (existing.fingerprint.isNotBlank() && existing.fingerprint == cached.fingerprint) ||
                    (existing.signature != null && cached.signature != null && existing.signature.matches(cached.signature))
                )
        }
        repeatCache.add(cached)
        while (repeatCache.size > maxCacheEntries) {
            repeatCache.removeAt(0)
        }
    }

    @Synchronized
    fun hasPendingManualDecision(): Boolean = activeLock?.pendingManualDecision != null

    @Synchronized
    fun activeAppSource(): String? = activeLock?.appSource

    @Synchronized
    fun commitUserRejectedToCache(nowMs: Long): CachedOfferDecision? {
        val lock = activeLock ?: return null
        val pending = lock.pendingManualDecision ?: repeatCache.lastOrNull { existing ->
            matchesOffer(
                lock.appSource, lock.fingerprint, lock.signature, lock.rawFingerprint, lock.rawSignature,
                existing.appSource, existing.fingerprint, existing.signature
            )
        } ?: return null
        val rejectedCached = pending.copy(
            outcome = ActionOutcome.AUTO_REJECT,
            userRejected = true,
            rejectReason = pending.rejectReason ?: "Recusada antes pelo motorista",
            createdAtMs = nowMs,
            card = pending.card.copy(
                decision = Decision.OUTSIDE_AREA,
                zoneColorHex = null,
                title = "Recusada antes · recusando",
                statusLabel = "RECUSANDO",
                stickyWhileOfferVisible = false,
                destinationZoneName = null,
                destinationZoneColorHex = null,
                worseRouteBannerText = null,
                voiceListening = false,
                quickActionLabel = null
            )
        )
        repeatCache.removeAll { existing ->
            existing.appSource.equals(rejectedCached.appSource, ignoreCase = true) && (
                (existing.fingerprint.isNotBlank() && existing.fingerprint == rejectedCached.fingerprint) ||
                    (existing.signature != null && rejectedCached.signature != null && existing.signature.matches(rejectedCached.signature))
                )
        }
        repeatCache.add(rejectedCached)
        while (repeatCache.size > maxCacheEntries) {
            repeatCache.removeAt(0)
        }
        lock.pendingManualDecision = null
        lock.userRejected = true
        return rejectedCached
    }

    @Synchronized
    fun finishRouteCheckWithoutCache(parsed: ParsedRideOffer, card: RideCardModel? = null) {
        val lock = activeLock ?: return
        val sig = signatureOf(parsed)
        if (!matchesOffer(
                lock.appSource, lock.fingerprint, lock.signature, lock.rawFingerprint, lock.rawSignature,
                parsed.appSource, parsed.fingerprint, sig
            )
        ) {
            return
        }
        lock.routeCheckInFlight = false
        if (card != null) {
            lock.finalizedCard = card
            lock.finalizedDecision = card.decision
        }
    }

    @Synchronized
    fun isActiveOffer(parsed: ParsedRideOffer): Boolean {
        val lock = activeLock ?: return false
        val sig = signatureOf(parsed)
        return matchesOffer(
            lock.appSource, lock.fingerprint, lock.signature, lock.rawFingerprint, lock.rawSignature,
            parsed.appSource, parsed.fingerprint, sig
        ) || degradedSameOfferMatches(lock, parsed)
    }

    @Synchronized
    fun clearActiveLock() {
        activeLock = null
    }

    @Synchronized
    fun invalidateSignature(signature: OfferSignature) {
        repeatCache.removeAll { entry ->
            (entry.signature != null && entry.signature.matches(signature)) ||
                (entry.rawSignature != null && entry.rawSignature.matches(signature))
        }
        val lock = activeLock
        if (lock != null && (
                (lock.signature != null && lock.signature.matches(signature)) ||
                    (lock.rawSignature != null && lock.rawSignature.matches(signature))
                )
        ) {
            activeLock = null
        }
    }

    companion object {
        const val DEFAULT_ACTIVE_LOCK_MS = 7_000L
        const val DEFAULT_STILL_VISIBLE_GRACE_MS = 3_000L
        const val DEFAULT_MAX_ACTIVE_LOCK_MS = 25_000L
        const val DEFAULT_REPEAT_CACHE_TTL_MS = 90_000L
        const val DEFAULT_MAX_CACHE_ENTRIES = 16
        const val DEFAULT_MAX_GPS_DRIFT_KM = 0.15
        const val USER_REJECT_TTL_MS = 5 * 60_000L
        const val USER_REJECT_MAX_GPS_DRIFT_KM = 1.5
        const val USER_REJECT_MAX_PRICE_BUMP_BRL = 3.0
        const val USER_REJECT_MAX_PRICE_BUMP_RATIO = 0.40
    }
}
