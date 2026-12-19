package com.ligeirinho.filtrocorridas.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * Captura e valida o GPS exato do EMBARQUE para o [MAPA-APRENDIDO].
 *
 * Corrige o bug critico de 10/12/2026: na navegacao da 99, o botao "Finalizar corrida" (Stage.TRIP)
 * so aparece quando o motorista ja esta a 10–200 m do DESTINO — capturar o embarque ali gravava
 * a coordenada do destino como se fosse o embarque.
 *
 * Regras:
 * 1) Captura o embarque real quando o motorista chega/aguarda no embarque (Stage.WAITING_PASSENGER ou
 *    "Cheguei" ja a <= 100 m do embarque).
 * 2) NUNCA sobrescreve um GPS de embarque ja capturado em WAITING_PASSENGER com um "Finalizar corrida" tardio.
 * 3) So permite fallback na transicao para Stage.TRIP se realmente veio de PICKUP/WAITING recentemente
 *    E ainda faltar >= 0,4 km para o destino.
 * 4) Na tela de avaliacao (quando dropoffGps e conhecido), aplica guarda fisica: descarta pickupGps
 *    se coincidiu com o destino (< 250 m) numa corrida de >= 0,6 km (ou total >= 1,2 km com captura < 60 s),
 *    ou se veio de um flash tardio de "Finalizar corrida" (< 45 s antes da avaliacao).
 */
class PickupGpsTracker {

    enum class CaptureSource {
        WAITING_PASSENGER,
        PICKUP_ARRIVAL_NEAR,
        TRIP_TRANSITION
    }

    data class GpsReading(
        val lat: Double,
        val lng: Double,
        val accuracyMeters: Double,
        val ageMs: Long
    )

    data class Capture(
        val pickupKey: String,
        val dropoffKey: String,
        val lat: Double,
        val lng: Double,
        val accuracyMeters: Double,
        val atMs: Long,
        val source: CaptureSource
    )

    data class ValidationResult(
        val valid: Boolean,
        val discardLogMessage: String? = null
    )

    private data class RideState(
        val pickupKey: String,
        val dropoffKey: String,
        val firstSeenAtMs: Long,
        var seenPickupStage: Boolean = false,
        var lastPickupStageAtMs: Long = 0L,
        var capture: Capture? = null
    )

    private val states = ConcurrentHashMap<String, RideState>()

    /**
     * Observa uma tela ativa de corrida (NAO avaliacao) e captura o GPS do embarque quando seguro.
     * Retorna a [Capture] recem-gravada (para log) ou null se nao houve nova captura.
     */
    @Synchronized
    fun onActiveRideScreen(
        app: String,
        pickupRaw: String,
        dropoffRaw: String,
        snap: RideProgress.Snapshot,
        nowMs: Long,
        readGps: () -> GpsReading?
    ): Capture? {
        val pk = TextNormalizer.fingerprintKey(pickupRaw)
        val dk = TextNormalizer.fingerprintKey(dropoffRaw)
        if (pk.isEmpty() && dk.isEmpty()) return null

        val key = app.uppercase()
        val prev = states[key]
        val state = if (prev != null &&
            prev.pickupKey == pk &&
            prev.dropoffKey == dk &&
            nowMs - prev.firstSeenAtMs <= MAX_RIDE_TRACK_MS
        ) {
            prev
        } else {
            RideState(pickupKey = pk, dropoffKey = dk, firstSeenAtMs = nowMs).also { states[key] = it }
        }

        val desiredSource: CaptureSource? = when (snap.stage) {
            RideProgress.Stage.WAITING_PASSENGER -> {
                state.seenPickupStage = true
                state.lastPickupStageAtMs = nowMs
                // Sempre captura na chegada/espera; pode refinar uma captura anterior de PICKUP_ARRIVAL_NEAR ou TRIP_TRANSITION,
                // mas depois que capturou WAITING_PASSENGER nao sobrescreve mais.
                if (state.capture?.source != CaptureSource.WAITING_PASSENGER) {
                    CaptureSource.WAITING_PASSENGER
                } else {
                    null
                }
            }
            RideProgress.Stage.PICKUP -> {
                state.seenPickupStage = true
                state.lastPickupStageAtMs = nowMs
                if (snap.hasPickupArrivalCue && state.capture == null) {
                    CaptureSource.PICKUP_ARRIVAL_NEAR
                } else {
                    null
                }
            }
            RideProgress.Stage.TRIP -> {
                // NUNCA sobrescreve um embarque ja capturado (especialmente WAITING_PASSENGER).
                if (state.capture != null) {
                    null
                } else {
                    val cameFromPickupRecently = state.seenPickupStage &&
                        (nowMs - state.lastPickupStageAtMs <= TRIP_TRANSITION_FROM_PICKUP_MAX_MS)
                    val notNearDropoff = snap.remainingDistKm == null ||
                        snap.remainingDistKm >= MIN_TRIP_TRANSITION_REMAINING_KM
                    val etaConsistent = snap.remainingDistKm != null ||
                        (snap.etaMinutes != null && snap.etaMinutes >= 2) ||
                        (snap.etaMinutes == null && state.seenPickupStage &&
                            nowMs - state.lastPickupStageAtMs <= TRIP_TRANSITION_NO_DIST_MAX_MS)
                    if (cameFromPickupRecently && notNearDropoff && etaConsistent) {
                        CaptureSource.TRIP_TRANSITION
                    } else {
                        null
                    }
                }
            }
            RideProgress.Stage.UNKNOWN -> null
        }

        val source = desiredSource ?: return null
        val fix = readGps() ?: return null
        if (!fix.lat.isFinite() || !fix.lng.isFinite() || (fix.lat == 0.0 && fix.lng == 0.0)) return null
        if (fix.accuracyMeters > LearnedPlaces.MAX_CAPTURE_ACCURACY_M || fix.ageMs > LearnedPlaces.MAX_CAPTURE_AGE_MS) {
            return null
        }
        val cap = Capture(
            pickupKey = pk,
            dropoffKey = dk,
            lat = fix.lat,
            lng = fix.lng,
            accuracyMeters = fix.accuracyMeters,
            atMs = nowMs,
            source = source
        )
        state.capture = cap
        return cap
    }

    @Synchronized
    fun getCaptureForRide(app: String, pickupKey: String, dropoffKey: String, nowMs: Long): Capture? {
        val cap = states[app.uppercase()]?.capture ?: return null
        if (nowMs - cap.atMs > MAX_RIDE_TRACK_MS) return null
        val matches = (pickupKey.isNotEmpty() && cap.pickupKey == pickupKey) ||
            (dropoffKey.isNotEmpty() && cap.dropoffKey == dropoffKey)
        return if (matches) cap else null
    }

    @Synchronized
    fun clearCapture(app: String) {
        states.remove(app.uppercase())
    }

    /**
     * Guarda fisica obrigatoria antes de oferecer/salvar o GPS do embarque na tela de avaliacao.
     */
    fun validateForRating(
        capture: Capture,
        dropoffGps: Pair<Double, Double>?,
        ratingAtMs: Long,
        offerDropoffDistanceKm: Double?,
        offerTotalDistanceKm: Double?
    ): ValidationResult {
        val ageBeforeRatingMs = ratingAtMs - capture.atMs
        if (ageBeforeRatingMs < MIN_AGE_BEFORE_RATING_MS) {
            return ValidationResult(
                valid = false,
                discardLogMessage = "[MAPA-APRENDIDO] descartei GPS do embarque: capturado na tela de avaliação (${(ageBeforeRatingMs / 1000L).coerceAtLeast(0L)}s)"
            )
        }
        if (capture.source == CaptureSource.TRIP_TRANSITION && ageBeforeRatingMs < LATE_TRIP_FLASH_GUARD_MS) {
            return ValidationResult(
                valid = false,
                discardLogMessage = "[MAPA-APRENDIDO] descartei GPS do embarque: 'finalizar corrida' tardio (${ageBeforeRatingMs / 1000L}s antes da avaliação)"
            )
        }
        if (dropoffGps != null) {
            val distKm = AreaEvaluator.haversineKm(capture.lat, capture.lng, dropoffGps.first, dropoffGps.second)
            if (distKm < SAME_AS_DROPOFF_MAX_KM) {
                val tripTooLongToCoincide = (offerDropoffDistanceKm != null && offerDropoffDistanceKm >= MIN_DROPOFF_DIST_FOR_COINCIDENCE_KM) ||
                    (offerTotalDistanceKm != null && offerTotalDistanceKm >= MIN_TOTAL_DIST_FOR_COINCIDENCE_KM && ageBeforeRatingMs < COINCIDENCE_SHORT_AGE_MS) ||
                    (capture.source == CaptureSource.TRIP_TRANSITION && ageBeforeRatingMs < COINCIDENCE_SHORT_AGE_MS)
                if (tripTooLongToCoincide) {
                    return ValidationResult(
                        valid = false,
                        discardLogMessage = "[MAPA-APRENDIDO] descartei GPS do embarque: coincidiu com o destino (<250m, ${(distKm * 1000.0).toInt()}m)"
                    )
                }
            }
        }
        return ValidationResult(valid = true)
    }

    companion object {
        const val MAX_RIDE_TRACK_MS = 90 * 60_000L
        const val TRIP_TRANSITION_FROM_PICKUP_MAX_MS = 90_000L
        const val TRIP_TRANSITION_NO_DIST_MAX_MS = 30_000L
        const val MIN_TRIP_TRANSITION_REMAINING_KM = 0.4
        const val MIN_AGE_BEFORE_RATING_MS = 5_000L
        const val LATE_TRIP_FLASH_GUARD_MS = 45_000L
        const val SAME_AS_DROPOFF_MAX_KM = 0.25
        const val MIN_DROPOFF_DIST_FOR_COINCIDENCE_KM = 0.6
        const val MIN_TOTAL_DIST_FOR_COINCIDENCE_KM = 1.2
        const val COINCIDENCE_SHORT_AGE_MS = 60_000L
    }
}
