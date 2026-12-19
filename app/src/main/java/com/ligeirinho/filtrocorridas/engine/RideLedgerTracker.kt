package com.ligeirinho.filtrocorridas.engine

import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.model.RunState
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.ligeirinho.filtrocorridas.util.PT_BR
import com.ligeirinho.filtrocorridas.util.logFailure

/**
 * Transforma o que o leitor de tela ve em dados do painel de Ganhos:
 * - toda oferta avaliada conta como "oferta recebida"; recusa automatica conta com o motivo;
 * - aceite automatico (ou aceite no dedo, detectado pela tela "em viagem" logo depois da oferta)
 *   vira uma corrida com valor, km, minutos e combustivel estimado;
 * - tela de avaliacao / volta para a tela livre fecha a corrida (concluida, com a DURACAO real);
 *   tela de cancelamento (do passageiro ou sua) marca como cancelada (nao conta no ganho);
 * - fila por app: a 99 deixa aceitar a PROXIMA corrida durante a viagem; ela espera a atual terminar;
 * - corrida "fantasma" (o fim nunca apareceu) nao fica aberta para sempre: 45 min sem a tela da
 *   corrida = concluida; aceite que nunca virou viagem em 30 min = cancelado.
 *
 * Horas online (TURNO): conta enquanto chegam ofertas ou ha corrida em andamento. Um intervalo sem
 * nada de ate 20 min conta (esperando oferta); mais que isso e pausa e nao conta. Tela "Voce esta
 * offline" encerra o turno na hora. App de motorista aberto sozinho (offline) NAO conta mais.
 *
 * Cada passo vai para o log com o prefixo [GANHOS], [CICLO] ou [TURNO].
 */
class RideLedgerTracker(
    private val store: LedgerStore,
    private val log: (String) -> Unit
) {
    private data class Candidate(
        val app: String,
        val ts: Long,
        val fingerprint: String,
        val price: Double?,
        val priceEstimated: Boolean,
        val km: Double,
        val pickupKm: Double,
        val minutes: Double,
        val fuelCost: Double,
        val pickup: String,
        val dropoff: String,
        val decision: String,
        val ratingText: String = "",
        var rejectedByUs: Boolean = false,
        val offeredDuringActiveRide: Boolean = false,
        val offeredDuringRideId: Long? = null
    )

    private data class CompletedRide(
        val app: String,
        val finishedAt: Long,
        val startedAt: Long,
        val pickup: String,
        val dropoff: String,
        val priceText: String,
        val ratingText: String
    )

    private data class OpenRide(
        val id: Long,
        val app: String,
        val acceptedAt: Long,
        val price: Double?,
        var confirmed: Boolean = false,
        var lastActiveSeenAt: Long = 0L,
        /** Quando virou a corrida atual (para corridas da fila, e o fim da anterior). */
        var startedAt: Long = acceptedAt,
        /** Minutos estimados da corrida (busca + viagem), pelo R$/h do card. */
        val estMinutes: Double = 0.0,
        /** Viu "Finalizar corrida" (passageiro a bordo): voltar para a tela livre depois disso = concluida. */
        var tripStarted: Boolean = false,
        /** Voltou da memoria depois de religar: so conta horas quando a tela dela aparecer de novo. */
        var restoredAt: Long = 0L,
        /** Corrida anterior ja em andamento mas nao registrada no banco: segura a vaga #1 para a corrida da fila. */
        val isPlaceholder: Boolean = false,
        /** Primeiro instante visto em TELA_LIVRE continua (evita corrida fantasma ou cancelamento em piscar de 1s). */
        var idleSinceAt: Long = 0L,
        /** Ultimo instante visto em TELA_LIVRE (reseta idleSinceAt se houver pausa longa entre dois piscares isolados). */
        var lastIdleSeenAt: Long = 0L,
        val pickup: String = "",
        val dropoff: String = "",
        val ratingText: String = "",
        val source: String = EarningsStore.SOURCE_AUTO,
        val originCandidate: Candidate? = null,
        /** Instante da avaliacao anterior caso esta corrida manual tenha nascido logo apos uma avaliacao (guarda fantasma < 25s). */
        val startedAfterRatingAt: Long = 0L,
        /** Instante em que subiu da fila para corrida atual (protege contra reabertura da avaliacao anterior em < 25s). */
        var promotedFromQueueAt: Long = 0L
    )

    private val candidates = HashMap<String, Candidate>()
    private val recentCandidates = HashMap<String, ArrayDeque<Candidate>>()
    private val open = HashMap<String, ArrayDeque<OpenRide>>()
    private val lastTag = HashMap<String, String>()
    private val lastEndEvent = HashMap<String, Pair<String, Long>>()
    /** Ultima avaliacao vista por app: NAO e apagada por um piscar rapido de TELA_LIVRE antes da corrida da fila. */
    private val lastRatingFinishedAt = HashMap<String, Long>()
    /** Ultima corrida concluida por app: usada pelo aviso ❤️ Favoritar na tela de avaliacao (nao misturar com oferta no meio da viagem). */
    private val lastCompletedRide = HashMap<String, CompletedRide>()
    private val lastFinishedRideId = HashMap<String, Long>()
    private val lastFinishedRideStartedAt = HashMap<String, Long>()
    private val countedOffers = LinkedHashSet<String>()
    private val countedRejects = LinkedHashSet<String>()
    private val noOfferInRideLogged = HashSet<String>()

    /**
     * Ultima tela de viagem vista SEM corrida registrada (corrida aceita fora do app). Some na avaliacao,
     * no cancelamento e na tela livre.
     */
    private val lastUnregisteredTripAt = HashMap<String, Long>()
    private val postRatingActiveGhostAt = HashMap<String, Long>()
    private val offerDuringTripLogged = HashSet<String>()

    // ---- Turno (horas online) ----
    private var lastTickAt = 0L
    private var committedMs = 0L
    private var gapPendingMs = 0L
    private var lastFlushAt = 0L
    private var lastWorkSignalAt = 0L
    private val lastSignalByApp = HashMap<String, Long>()
    private val presence = HashMap<String, Boolean>()
    private var shiftOpen = false
    private var lastExpireCheckAt = 0L

    private val br = PT_BR

    fun hasOpenRide(app: String? = null): Boolean =
        if (app == null) open.values.any { it.isNotEmpty() } else open[app]?.isNotEmpty() == true

    /** Quantas corridas abertas (atual + fila) o app tem. */
    fun openCount(app: String): Int = open[app]?.size ?: 0

    /** Endereco de destino da corrida em andamento deste app (usado como origem na conferencia de rota da proxima corrida encadeada). */
    fun currentDropoffAddress(app: String): String? =
        open[app]?.firstOrNull()?.takeIf { !it.isPlaceholder }?.dropoff?.takeIf { it.isNotBlank() }

    /** Par (embarque, destino) da corrida atual em andamento neste app (usado para capturar GPS no embarque real). */
    fun currentRideAddresses(app: String): Pair<String, String>? =
        open[app]?.firstOrNull()?.takeIf { !it.isPlaceholder && (it.pickup.isNotBlank() || it.dropoff.isNotBlank()) }
            ?.let { it.pickup to it.dropoff }

    /** Corrida que acabou de terminar neste app (ate 5 min): garante que ❤️ Favoritar salve a corrida avaliada, nao uma oferta no meio da viagem. */
    fun lastCompletedFavoriteCandidate(app: String, now: Long): RideHistoryItem? {
        val done = lastCompletedRide[app] ?: return null
        if (now - done.finishedAt > FAVORITE_COMPLETED_MAX_AGE_MS) return null
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(done.startedAt))
        return RideHistoryItem(
            id = done.startedAt,
            timeFormatted = timeFmt,
            pickupAddress = "${done.app}: ${done.pickup}",
            dropoffAddress = done.dropoff,
            priceText = done.priceText,
            pricePerKmText = "",
            hourlyRateText = "",
            ratingText = done.ratingText,
            isInsideArea = true,
            reason = "Corrida concluída"
        )
    }

    /** Verifica se uma oferta (com ou sem prefixo "99: ") foi recusada recentemente neste app. */
    fun wasRecentlyRejected(app: String, pickupRaw: String, dropoffRaw: String, now: Long): Boolean {
        val cleanPickup = pickupRaw.replace(Regex("""^\s*(uber|99)\s*:\s*""", RegexOption.IGNORE_CASE), "").trim()
        val cleanDropoff = dropoffRaw.trim()
        val direct = candidates[app]?.takeIf {
            it.rejectedByUs && now - it.ts <= 30 * 60_000L &&
                sameOfferAddresses(it.app, it.pickup, it.dropoff, app, cleanPickup, cleanDropoff)
        }
        if (direct != null) return true
        return recentCandidates[app].orEmpty().any {
            it.rejectedByUs && now - it.ts <= 30 * 60_000L &&
                sameOfferAddresses(it.app, it.pickup, it.dropoff, app, cleanPickup, cleanDropoff)
        }
    }

    /**
     * Candidato para ❤️ Favoritar na tela de avaliacao:
     * 1) Sempre prioriza a corrida realmente concluida nos ultimos 5 min.
     * 2) No fallback (se a corrida nao foi rastreada), NUNCA puxa oferta recusada ou mais velha que 3 min.
     */
    fun resolveRatingFavoriteCandidate(app: String, now: Long, fallback: RideHistoryItem?): RideHistoryItem? {
        lastCompletedFavoriteCandidate(app, now)?.let { return it }
        val cand = fallback ?: return null
        if (!cand.isInsideArea) return null
        if (cand.id <= 0L || now - cand.id > FAVORITE_FALLBACK_MAX_AGE_MS) return null
        if (wasRecentlyRejected(app, cand.pickupAddress, cand.dropoffAddress, now)) return null
        return cand
    }

    private fun queue(app: String): ArrayDeque<OpenRide> = open.getOrPut(app) { ArrayDeque() }

    /**
     * Depois que o servico religa (botao OFF, atualizacao, Android fechou o app), as corridas
     * abertas nos ultimos 90 min voltam para a memoria. Mais velhas que isso o app nao viu terminar:
     * entram como concluidas (e param de segurar o tempo online).
     */
    fun restoreOpenRides(now: Long) {
        val rows = runCatching { store.openRidesSince(now - 4 * 3_600_000L) }.getOrElse {
            log("[GANHOS] ⚠ Não consegui ler corridas abertas: ${com.ligeirinho.filtrocorridas.util.AppLog.brief(it)}")
            return
        }
        if (rows.isEmpty()) return
        val (recent, old) = rows.partition { now - it.ts <= RESTORE_MAX_AGE_MS }
        old.forEach { e ->
            runCatching { store.setStatus(e.id, EarningsStore.STATUS_DONE) }.logFailure("ganhos:status", "Ganhos: marcar corrida como concluída")
            log("[GANHOS] Corrida #${e.id} ${e.app} aberta desde ${(now - e.ts) / 60000} min: o fim não foi visto, ficou como CONCLUÍDA (corrija no painel se precisar)")
        }
        recent.forEach { e ->
            val q = queue(e.app)
            if (q.any { it.id == e.id }) return@forEach
            q.addLast(
                OpenRide(
                    id = e.id,
                    app = e.app,
                    acceptedAt = e.ts,
                    price = e.amount.takeIf { it > 0.0 },
                    // aceita ha mais de 2 min: quase certo que ja estava em andamento
                    confirmed = now - e.ts > 120_000L,
                    lastActiveSeenAt = now,
                    restoredAt = now,
                    pickup = e.pickup,
                    dropoff = e.dropoff
                )
            )
        }
        if (recent.isNotEmpty()) {
            log("[GANHOS] Retomei ${recent.size} corrida(s) aberta(s) depois de religar: " +
                recent.joinToString(", ") { "#${it.id} ${it.app}" })
        }
    }

    fun onOfferEvaluated(
        parsed: ParsedRideOffer,
        decision: String,
        fuelCost: Double?,
        now: Long
    ) {
        workSignal(parsed.appSource, now)
        val fp = parsed.fingerprint.ifBlank { "${parsed.appSource}:${parsed.ridePrice}:${parsed.dropoffAddress}" }
        if (remember(countedOffers, fp)) {
            runCatching { store.countOffer(now) }.logFailure("ganhos:oferta", "Ganhos: contar oferta recebida")
        }
        val pAddr = parsed.pickupAddress.orEmpty()
        val dAddr = parsed.dropoffAddress.orEmpty()
        val prevSame = (listOfNotNull(candidates[parsed.appSource]) + recentCandidates[parsed.appSource].orEmpty().reversed())
            .firstOrNull { prev ->
                now - prev.ts <= 20_000L &&
                    sameOfferAddresses(prev.app, prev.pickup, prev.dropoff, parsed.appSource, pAddr, dAddr)
            }
        val rawEstimated = parsed.ridePrice == null && parsed.estimatedPrice != null
        val rawPrice = parsed.ridePrice ?: parsed.estimatedPrice
        val preservePrevPrice = prevSame != null && prevSame.price != null && !prevSame.priceEstimated && (rawPrice == null || rawEstimated)
        val estimated = if (preservePrevPrice) false else rawEstimated
        val price = if (preservePrevPrice) prevSame.price else rawPrice
        val rawMinutes = if (price != null && parsed.hourlyRate != null && parsed.hourlyRate > 0.0) {
            price / parsed.hourlyRate * 60.0
        } else 0.0
        val minutes = if (rawMinutes <= 0.0 && prevSame != null && prevSame.minutes > 0.0) prevSame.minutes else rawMinutes
        val km = if ((parsed.totalDistanceKm ?: 0.0) <= 0.0 && prevSame != null && prevSame.km > 0.0) prevSame.km else (parsed.totalDistanceKm ?: 0.0)
        val pickupKm = if ((parsed.pickupDistanceKm ?: 0.0) <= 0.0 && prevSame != null && prevSame.pickupKm > 0.0) prevSame.pickupKm else (parsed.pickupDistanceKm ?: 0.0)
        val effectiveFuel = if ((fuelCost ?: 0.0) <= 0.0 && prevSame != null && prevSame.fuelCost > 0.0) prevSame.fuelCost else (fuelCost ?: 0.0)
        val ratingTxt = parsed.passengerRating?.let { String.format(br, "★ %.2f", it) }
            ?: if (parsed.isNewPassenger) "★ Novo" else ""
        val activeRide = open[parsed.appSource]?.firstOrNull()
        val offeredDuringRide = activeRide != null ||
            lastUnregisteredTripAt[parsed.appSource] != null ||
            prevSame?.offeredDuringActiveRide == true
        val offeredDuringId = activeRide?.id?.takeIf { !activeRide.isPlaceholder } ?: prevSame?.offeredDuringRideId
        val cand = Candidate(
            app = parsed.appSource,
            ts = now,
            fingerprint = fp,
            price = price,
            priceEstimated = estimated,
            km = km,
            pickupKm = pickupKm,
            minutes = minutes,
            fuelCost = effectiveFuel,
            pickup = pAddr,
            dropoff = dAddr,
            decision = decision,
            ratingText = ratingTxt,
            offeredDuringActiveRide = offeredDuringRide,
            offeredDuringRideId = offeredDuringId
        )
        candidates[parsed.appSource] = cand
        val hist = recentCandidates.getOrPut(parsed.appSource) { ArrayDeque() }
        hist.removeAll { it.fingerprint == fp || sameOffer(it, cand) }
        hist.addLast(cand)
        while (hist.size > 10) hist.removeFirst()
    }

    /**
     * Negocia: o app pediu outro valor (contraproposta). Se o passageiro aceitar, a corrida entra no
     * painel com o valor PEDIDO, e a janela de 2 min para ligar o aceite a oferta conta a partir de agora.
     */
    fun onCounterOffer(app: String, fingerprint: String, price: Double, now: Long) {
        val cand = candidates[app] ?: return
        if (fingerprint.isNotBlank() && cand.fingerprint != fingerprint) return
        val updated = cand.copy(price = price, priceEstimated = false, ts = now, decision = "NEGOCIA")
        candidates[app] = updated
        recentCandidates[app]?.let { hist ->
            hist.removeAll { it.fingerprint == updated.fingerprint }
            hist.addLast(updated)
        }
        log("[GANHOS] Negocia $app: pedi R$ ${String.format(PT_BR, "%.2f", price)}; se o passageiro aceitar, a corrida entra com esse valor")
    }

    fun onAutoRejected(parsed: ParsedRideOffer, reason: String, now: Long) {
        val fp = parsed.fingerprint.ifBlank { "${parsed.appSource}:${parsed.ridePrice}:${parsed.dropoffAddress}" }
        markCandidateRejected(parsed)
        if (remember(countedRejects, fp)) {
            runCatching { store.countRejected(now, reasonKeys(reason)) }.logFailure("ganhos:recusa", "Ganhos: contar oferta recusada")
        }
    }

    /** Motorista recusou manualmente no X: marca candidato como recusado sem inflar estatistica de auto-recusa. */
    fun onUserRejected(parsed: ParsedRideOffer) {
        markCandidateRejected(parsed)
    }

    private fun markCandidateRejected(parsed: ParsedRideOffer) {
        val fp = parsed.fingerprint.ifBlank { "${parsed.appSource}:${parsed.ridePrice}:${parsed.dropoffAddress}" }
        val pAddr = parsed.pickupAddress.orEmpty()
        val dAddr = parsed.dropoffAddress.orEmpty()
        candidates[parsed.appSource]?.takeIf {
            it.fingerprint == fp || sameOfferAddresses(it.app, it.pickup, it.dropoff, parsed.appSource, pAddr, dAddr)
        }?.rejectedByUs = true
        recentCandidates[parsed.appSource]?.forEach {
            if (it.fingerprint == fp || sameOfferAddresses(it.app, it.pickup, it.dropoff, parsed.appSource, pAddr, dAddr)) {
                it.rejectedByUs = true
            }
        }
    }

    fun onAccepted(parsed: ParsedRideOffer, now: Long, alreadyInActiveRide: Boolean = false) {
        val app = parsed.appSource
        val q = queue(app)
        // o mesmo aceite chega duas vezes (toque + confirmacao): ignora o repetido
        val newest = q.lastOrNull()
        if (newest != null && !newest.isPlaceholder && now - newest.acceptedAt < 15_000L) return
        val cand = candidates[app]
        if (cand == null) {
            log("[GANHOS] Aceite $app sem oferta lida: corrida não registrada")
            return
        }
        // Se o motorista ja estava em uma corrida que o app nao havia registrado (ex.: aceitou antes/manualmente),
        // ocupa a vaga #1 com um espaco reservado para que a nova corrida entre na fila e nao feche em 0 min!
        if (q.isEmpty() && alreadyInActiveRide) {
            q.addLast(
                OpenRide(
                    id = -1L,
                    app = app,
                    acceptedAt = now,
                    price = null,
                    confirmed = true,
                    lastActiveSeenAt = now,
                    startedAt = now,
                    tripStarted = true,
                    isPlaceholder = true
                )
            )
            log("[GANHOS] $app já estava em viagem sem registro anterior: colocando a nova corrida na fila")
        }
        val current = q.firstOrNull()
        createRide(cand, EarningsStore.SOURCE_AUTO, now)?.let { r ->
            if (current != null) {
                val curLabel = if (current.isPlaceholder) "a corrida em andamento" else "a corrida #${current.id}"
                log("[GANHOS] Corrida #${r.id} $app aceita durante $curLabel: fica na fila e começa quando ela terminar")
            }
        }
    }

    /** Quando o motorista solta a trava manualmente no botao flutuante, encerra a corrida aberta deste app. */
    fun onManualUnlock(app: String, now: Long) {
        val o = open[app]?.firstOrNull() ?: return
        val elapsedMin = (now - o.startedAt) / 60_000.0
        val status = if (!o.confirmed || (!o.tripStarted && elapsedMin < 2.0)) {
            EarningsStore.STATUS_CANCELLED
        } else {
            EarningsStore.STATUS_DONE
        }
        closeCurrent(app, status, "trava liberada manualmente", now)
    }

    /**
     * "Voce esta online/offline" lido na tela do app de motorista.
     * Offline encerra o turno na hora (o tempo parado com o app aberto e offline nao conta).
     */
    fun onPresence(app: String, online: Boolean, now: Long) {
        val prev = presence[app]
        presence[app] = online
        if (prev != online) log("[TURNO] $app: ${if (online) "você está ONLINE" else "você está OFFLINE"}")
        if (online) {
            workSignal(app, now)
            return
        }
        // Outro app ainda trabalhando (ofertas nos ultimos 5 min)? Entao o turno continua.
        val otherWorking = lastSignalByApp.any { (a, t) -> !a.equals(app, true) && now - t <= 5 * 60_000L && presence[a] != false }
        if (!otherWorking && !hasLiveRide(now)) endShift(now, "tela de offline ($app)")
    }

    /** Chamado para TODA tela lida (oferta, em viagem, avaliacao, cancelada, tela livre...). */
    fun onScreen(parsed: ParsedRideOffer, now: Long) {
        val app = parsed.appSource
        val tag = when {
            parsed.isRideOffer -> "OFERTA"
            parsed.isCancelledScreen -> "CANCELADA"
            parsed.isContinuePrompt -> "CONTINUAR"
            parsed.isRatingScreen -> "AVALIACAO"
            parsed.isInActiveRide -> "EM_VIAGEM"
            parsed.isIdleHomeScreen -> "TELA_LIVRE"
            parsed.isCounterOfferEditor -> "CONTRAPROPOSTA"
            else -> "OUTRA"
        }
        val prev = lastTag[app]
        if (prev != tag) {
            lastTag[app] = tag
            val q = open[app].orEmpty()
            val rideInfo = q.firstOrNull()?.let { o ->
                val queued = if (q.size > 1) ", fila: " + q.drop(1).joinToString(",") { "#${it.id}" } else ""
                " (corrida #${o.id} aberta, confirmada=${o.confirmed}$queued)"
            } ?: ""
            log("[CICLO] $app: ${prev ?: "-"} -> $tag$rideInfo")
        }
        // Tela livre sozinha nao prova que voce esta online (o app pode estar offline); o resto prova.
        if (tag != "OUTRA" && tag != "TELA_LIVRE") workSignal(app, now)
        if (tag == "AVALIACAO" || tag == "CANCELADA" || tag == "TELA_LIVRE") lastUnregisteredTripAt.remove(app)
        if (tag != "EM_VIAGEM") postRatingActiveGhostAt.remove(app)

        // Anti-tremor nas telas de fim: 1 quadro OCR piscando como OUTRA durante a avaliacao nao pode
        // destravar a dedup e fechar tambem a corrida #2 da fila.
        val prevEnd = lastEndEvent[app]
        val isRealNonEnd = tag == "EM_VIAGEM" || tag == "OFERTA" || tag == "TELA_LIVRE"
        if (tag != "AVALIACAO" && tag != "CANCELADA") {
            if (prevEnd != null && (isRealNonEnd || now - prevEnd.second > 4_000L)) {
                lastEndEvent.remove(app)
            }
        }

        when (tag) {
            "OFERTA" -> {
                val o = open[app]?.firstOrNull()
                if (o != null && !o.confirmed && !o.isPlaceholder && (o.idleSinceAt > 0L || prev == "TELA_LIVRE")) {
                    closeCurrent(
                        app,
                        EarningsStore.STATUS_CANCELLED,
                        "nova oferta na tela livre (aceite anterior não confirmou)",
                        now
                    )
                }
            }
            "EM_VIAGEM" -> {
                var o = open[app]?.firstOrNull()
                if (o != null && !o.confirmed && !o.isPlaceholder && prev == "OFERTA") {
                    val freshCand = candidates[app]?.takeIf { now - it.ts <= 30_000L && !it.rejectedByUs }
                        ?: recentCandidates[app]?.lastOrNull { now - it.ts <= 30_000L && !it.rejectedByUs }
                    if (freshCand != null && !sameOfferAsRide(freshCand, o)) {
                        closeCurrent(
                            app,
                            EarningsStore.STATUS_CANCELLED,
                            "aceite anterior não confirmou (entrou nova corrida)",
                            now
                        )
                        o = open[app]?.firstOrNull()
                    }
                }
                if (o != null) {
                    if (!o.confirmed) log("[GANHOS] Corrida #${o.id} $app confirmada na tela (em viagem)")
                    o.confirmed = true
                    o.idleSinceAt = 0L
                    o.lastIdleSeenAt = 0L
                    o.lastActiveSeenAt = now
                    o.restoredAt = 0L
                    if (!o.tripStarted && RideProgress.parse(parsed.allTexts, now).stage == RideProgress.Stage.TRIP) {
                        o.tripStarted = true
                        if (!o.isPlaceholder) log("[GANHOS] Corrida #${o.id} $app: passageiro a bordo (viagem iniciada)")
                    }
                } else {
                    val screenNorm = (parsed.allTexts + parsed.stageHeaderTexts)
                        .joinToString(" ") { TextNormalizer.normalize(it) }
                    val hasExplicitAcceptCue = screenNorm.contains("corrida aceita")

                    val directCand = candidates[app]?.takeIf { now - it.ts <= 120_000L && !it.rejectedByUs }
                        ?: recentCandidates[app]?.lastOrNull { now - it.ts <= 120_000L && !it.rejectedByUs }
                    // Se o filtro estava PAUSED/OUTSIDE_AREA, so vira corrida manual se acabou de sair da oferta (< 35s)
                    // Evita corrida fantasma quando a pesquisa pos-avaliacao pisca e puxa uma oferta antiga pausada.
                    val directValid = directCand?.takeIf { c ->
                        val isPausedOrRejectedStyle = c.decision == "PAUSED" || c.decision.startsWith("OUTSIDE")
                        !isPausedOrRejectedStyle || (now - c.ts <= 35_000L && (prev == "OFERTA" || hasExplicitAcceptCue))
                    }
                    // Corrida aceita manualmente NA FILA durante outra corrida: quando a anterior termina
                    // (AVALIACAO -> [possivel TELA_LIVRE rapida] -> EM_VIAGEM), a oferta pode ter sido lida ha ate 15 min.
                    val recentRatingAt = lastRatingFinishedAt[app]
                    val justFinishedRide = prev == "AVALIACAO" ||
                        (prevEnd != null && prevEnd.first == "AVALIACAO" && now - prevEnd.second <= 90_000L) ||
                        (recentRatingAt != null && now - recentRatingAt <= 120_000L)

                    // Bug #4 (10/12): motorista aceitou manualmente por cima da Auto-recusa (janela estrita de <= 20 s)
                    val manualOverrideRejected = if (directValid == null && !justFinishedRide && (hasExplicitAcceptCue || prev == "OFERTA")) {
                        val rej = candidates[app]?.takeIf { it.rejectedByUs && now - it.ts <= MANUAL_OVERRIDE_REJECTED_MAX_MS }
                            ?: recentCandidates[app]?.lastOrNull { it.rejectedByUs && now - it.ts <= MANUAL_OVERRIDE_REJECTED_MAX_MS }
                        rej?.takeIf { c ->
                            hasExplicitAcceptCue || !c.offeredDuringActiveRide
                        }
                    } else {
                        null
                    }
                    val effectiveDirect = directValid ?: manualOverrideRejected

                    val finishedId = lastFinishedRideId[app]
                    val finishedStart = lastFinishedRideStartedAt[app]
                    val queuedPool = if (effectiveDirect == null) {
                        recentCandidates[app].orEmpty().filter { c ->
                            if (c.rejectedByUs) return@filter false
                            if (c.decision == "PAUSED" || c.decision.startsWith("OUTSIDE")) return@filter false
                            val age = now - c.ts
                            if (age > QUEUED_MATCHED_MAX_AGE_MS) return@filter false
                            if (c.offeredDuringActiveRide) {
                                val fromOlderRide = finishedId != null && c.offeredDuringRideId != null && c.offeredDuringRideId != finishedId
                                !fromOlderRide
                            } else {
                                // Oferta ociosa/nao aceita: teto estrito de 3 min e nunca anterior a corrida recem-concluida
                                age <= UNACCEPTED_QUEUE_MAX_AGE_MS && (finishedStart == null || c.ts >= finishedStart)
                            }
                        }
                    } else emptyList()
                    val rawScreenJoined = if (effectiveDirect == null && lastUnregisteredTripAt[app] == null) {
                        (parsed.allTexts + parsed.stageHeaderTexts).joinToString(" ")
                    } else ""
                    val screenExpanded = if (rawScreenJoined.isNotEmpty()) {
                        AddressParser.normalizeLoose(AddressParser.expandAbbreviations(rawScreenJoined))
                    } else ""
                    val screenNormNoConnectors = if (screenExpanded.isNotEmpty()) {
                        screenExpanded
                            .split(" ")
                            .filter { it.isNotEmpty() && it !in STREET_CONNECTORS }
                            .joinToString(" ")
                    } else ""
                    val streetMatchedQueued = if (effectiveDirect == null && lastUnregisteredTripAt[app] == null) {
                        queuedPool.lastOrNull { c ->
                            val pKey = AddressParser.parse(c.pickup).street?.core?.takeIf { it.length >= 4 }
                            val dKey = AddressParser.parse(c.dropoff).street?.core?.takeIf { it.length >= 4 }
                            (!pKey.isNullOrBlank() && (screenNorm.contains(pKey) || screenExpanded.contains(pKey) || screenNormNoConnectors.contains(pKey))) ||
                                (!dKey.isNullOrBlank() && (screenNorm.contains(dKey) || screenExpanded.contains(dKey) || screenNormNoConnectors.contains(dKey)))
                        }
                    } else null
                    // Corrida aceita manualmente na fila durante a corrida recem-concluida: mesmo se a tela de navegacao
                    // ainda nao mostrar o nome da rua, vincula a oferta da fila por ate 15 min (ofertas ociosas fora de
                    // corrida continuam restritas ao teto estrito de 3 min em queuedPool).
                    val queuedCand = streetMatchedQueued ?: if (effectiveDirect == null && justFinishedRide) {
                        queuedPool.lastOrNull { c ->
                            c.offeredDuringActiveRide && now - c.ts <= QUEUED_MATCHED_MAX_AGE_MS
                        }
                    } else {
                        null
                    }
                    val validCand = effectiveDirect ?: queuedCand
                    // Oferta que apareceu DURANTE uma viagem que o app nao registrou (aceita fora do app): voltar
                    // para a tela de viagem nao prova que voce aceitou a nova. Se aceitou, ela entra quando a viagem
                    // dela comecar (avaliacao da atual -> viagem nova). 23/11: corrida #21 fantasma de R$ 10,70.
                    val tripBefore = lastUnregisteredTripAt[app]
                    val duringUnregisteredTrip = validCand != null && validCand === effectiveDirect &&
                        !hasExplicitAcceptCue &&
                        tripBefore != null && validCand.ts - tripBefore in 0L..120_000L
                    if (validCand != null && !duringUnregisteredTrip) {
                        if (validCand === manualOverrideRejected) {
                            validCand.rejectedByUs = false
                        }
                        val afterRatingAt = when {
                            prev == "AVALIACAO" -> prevEnd?.second ?: recentRatingAt ?: now
                            prevEnd != null && prevEnd.first == "AVALIACAO" && now - prevEnd.second <= 60_000L -> prevEnd.second
                            recentRatingAt != null && now - recentRatingAt <= 60_000L -> recentRatingAt
                            else -> 0L
                        }
                        postRatingActiveGhostAt.remove(app)
                        lastRatingFinishedAt.remove(app)
                        createRide(validCand, EarningsStore.SOURCE_MANUAL, now, startedAfterRatingAt = afterRatingAt)?.let { r ->
                            r.confirmed = true
                            r.lastActiveSeenAt = now
                        }
                    } else if (duringUnregisteredTrip) {
                        // Mantem lastUnregisteredTripAt intacto (nao sobrescreve com now!) para que no proximo
                        // quadro 1s depois (validCand.ts - tripBefore) continue em 0..120s e nao crie corrida fantasma (#138/#150).
                        if (offerDuringTripLogged.add(validCand.fingerprint)) {
                            log("[GANHOS] $app: oferta apareceu durante uma viagem que eu não registrei; voltar para a viagem não prova o aceite. Se você aceitou, registro quando a viagem dela começar")
                        }
                    } else {
                        val rightAfterRating = prev == "AVALIACAO" ||
                            (prevEnd != null && prevEnd.first == "AVALIACAO" && now - prevEnd.second <= 10_000L)
                        val firstGhost = postRatingActiveGhostAt[app]
                        if (rightAfterRating && firstGhost == null) {
                            postRatingActiveGhostAt[app] = now
                        } else if (firstGhost != null && now - firstGhost < 2_000L) {
                            // Aguarda confirmar 2s para ignorar resquicio de "Chegada prevista" pos-avaliacao (07:40:10)
                        } else {
                            lastUnregisteredTripAt[app] = now
                            if (noOfferInRideLogged.add("$app:${now / 600_000L}")) {
                                log("[GANHOS] $app em viagem, mas sem oferta lida nos últimos 2 min: não registrei (lance no painel se quiser)")
                            }
                        }
                    }
                }
            }
            // Telas de fim contam uma vez so: varias leituras seguidas da MESMA avaliacao/cancelamento
            // nao podem fechar tambem a corrida da fila que acabou de virar a atual (18/11: #33, #35, #37).
            "AVALIACAO" -> {
                val withinWindow = prevEnd != null && now - prevEnd.second <= 25_000L
                val duplicate = withinWindow && (prev == "AVALIACAO" || prevEnd.first == "AVALIACAO")
                val cur = open[app]?.firstOrNull()
                val isPhantomBounce = !duplicate && cur != null && !cur.isPlaceholder &&
                    cur.source == EarningsStore.SOURCE_MANUAL &&
                    cur.startedAfterRatingAt > 0L &&
                    now - cur.startedAt < PHANTOM_BOUNCE_MAX_MS
                val isPromotedQueueBounce = !duplicate && cur != null && !cur.isPlaceholder &&
                    cur.promotedFromQueueAt > 0L &&
                    now - cur.promotedFromQueueAt < PHANTOM_BOUNCE_MAX_MS
                lastEndEvent[app] = "AVALIACAO" to now
                lastRatingFinishedAt[app] = now
                when {
                    duplicate -> Unit
                    isPhantomBounce -> rollbackPhantomRide(app, cur, now)
                    isPromotedQueueBounce -> {
                        cur.confirmed = false
                        cur.tripStarted = false
                        log("[GANHOS] Corrida #${cur.id} $app mantida aberta (oscilação de ${(now - cur.promotedFromQueueAt) / 1000}s na avaliação anterior)")
                    }
                    else -> closeCurrent(app, EarningsStore.STATUS_DONE, "tela de avaliação", now)
                }
            }
            "CANCELADA" -> {
                val withinWindow = prevEnd != null && now - prevEnd.second <= 25_000L
                val duplicate = withinWindow && (prev == "CANCELADA" || prevEnd.first == "CANCELADA")
                lastEndEvent[app] = "CANCELADA" to now
                if (!duplicate) {
                    val q = open[app]
                    if (q != null && q.size > 1) {
                        // Com corrida na fila, quem cancela quase sempre e o passageiro da PROXIMA
                        // (o da atual ja esta no carro).
                        val r = q.removeLast()
                        finish(r, EarningsStore.STATUS_CANCELLED, "tela de cancelamento (era a corrida da fila)", now)
                    } else {
                        closeCurrent(app, EarningsStore.STATUS_CANCELLED, "tela de cancelamento", now)
                    }
                }
            }
            "TELA_LIVRE" -> {
                val o = open[app]?.firstOrNull()
                when {
                    o == null -> Unit
                    o.confirmed && now - o.lastActiveSeenAt > 15_000L -> {
                        // Exige TELA_LIVRE sustentada (>= 8s) tambem para corrida ja confirmada:
                        // evita falso CANCELADA em 1s de tela de transicao ("Carregando") ao voltar de outro app (#358).
                        if (o.idleSinceAt == 0L || (o.lastIdleSeenAt > 0L && now - o.lastIdleSeenAt > CONFIRMED_IDLE_GAP_RESET_MS)) {
                            o.idleSinceAt = now
                        }
                        o.lastIdleSeenAt = now
                        if (now - o.idleSinceAt >= CONFIRMED_IDLE_CLOSE_MS) {
                            // Voltou para a tela livre pouco depois do aceite e sem iniciar a viagem = cancelada
                            // (ex.: aceitou por engano e cancelou; a tela "Voce cancelou" pode nao aparecer)
                            val elapsedMin = (now - o.startedAt) / 60_000.0
                            if (!o.tripStarted && elapsedMin < maxOf(3.0, o.estMinutes * 0.4)) {
                                closeCurrent(
                                    app, EarningsStore.STATUS_CANCELLED,
                                    "voltou para a tela livre ${elapsedMin.toInt()} min depois do aceite, sem iniciar a viagem", now
                                )
                            } else {
                                closeCurrent(app, EarningsStore.STATUS_DONE, "voltou para a tela livre", now)
                            }
                        }
                    }
                    !o.confirmed -> {
                        if (o.idleSinceAt == 0L) o.idleSinceAt = now
                        o.lastIdleSeenAt = now
                        if (now - o.idleSinceAt >= UNCONFIRMED_IDLE_CANCEL_MS || now - o.startedAt > 90_000L) {
                            closeCurrent(app, EarningsStore.STATUS_CANCELLED, "aceite que não começou (tela livre sem viagem)", now)
                        }
                    }
                }
            }
        }
    }

    /** Chamado a cada volta do leitor (~1 s). Soma o tempo do turno e limpa corridas fantasmas. */
    fun tickWork(now: Long, runState: RunState) {
        val dt = if (lastTickAt > 0L) (now - lastTickAt).coerceIn(0L, 10_000L) else 0L
        lastTickAt = now
        if (now - lastExpireCheckAt > 30_000L) {
            lastExpireCheckAt = now
            expireStaleRides(now)
        }
        when {
            runState == RunState.OFF -> gapPendingMs = 0L
            // Corrida em andamento sempre conta (mesmo com o Waze na frente)
            hasLiveRide(now) -> {
                if (!shiftOpen) openShift(now, "corrida em andamento")
                committedMs += gapPendingMs + dt
                gapPendingMs = 0L
            }
            // Esperando a proxima oferta: so conta se ela vier em ate 20 min (senao foi pausa)
            shiftOpen && lastWorkSignalAt > 0L && now - lastWorkSignalAt <= MAX_GAP_MS -> gapPendingMs += dt
            shiftOpen -> endShift(lastWorkSignalAt, "mais de ${MAX_GAP_MS / 60_000} min sem oferta nem corrida")
        }
        if (committedMs >= 60_000L || (committedMs >= 1000L && now - lastFlushAt > 60_000L)) flush(now)
    }

    fun flush(now: Long = System.currentTimeMillis()) {
        val sec = committedMs / 1000L
        if (sec > 0L) {
            runCatching { store.addOnline(now, sec) }.logFailure("ganhos:online", "Ganhos: somar tempo online")
            committedMs -= sec * 1000L
        }
        lastFlushAt = now
    }

    /** Sinal de trabalho (oferta, tela da corrida, "voce esta online"): o intervalo desde o ultimo conta. */
    private fun workSignal(app: String?, now: Long) {
        if (!shiftOpen) {
            openShift(now, "primeira oferta/corrida")
        } else if (lastWorkSignalAt > 0L && now - lastWorkSignalAt <= MAX_GAP_MS) {
            committedMs += gapPendingMs
        }
        gapPendingMs = 0L
        lastWorkSignalAt = now
        if (app != null) lastSignalByApp[app] = now
    }

    private fun openShift(now: Long, why: String) {
        shiftOpen = true
        gapPendingMs = 0L
        lastWorkSignalAt = now
        log("[TURNO] Começou a contar horas online ($why)")
    }

    private fun endShift(at: Long, why: String) {
        if (!shiftOpen) return
        shiftOpen = false
        gapPendingMs = 0L
        log("[TURNO] Parou de contar horas: $why")
        flush(at.coerceAtLeast(lastFlushAt))
    }

    /** Corrida que de fato esta rolando (nao fantasma). */
    private fun hasLiveRide(now: Long): Boolean = open.values.any { q ->
        val o = q.firstOrNull() ?: return@any false
        if (o.restoredAt > 0L) return@any false // retomada e ainda nao vista: pode ser fantasma
        if (o.confirmed) {
            now - o.lastActiveSeenAt <= LIVE_NO_SCREEN_MS && now - o.startedAt <= LIVE_MAX_MS
        } else {
            now - o.startedAt <= 15 * 60_000L
        }
    }

    /** Fecha corridas que o app nao viu terminar, para nao ficarem abertas (e contando horas) para sempre. */
    private fun expireStaleRides(now: Long) {
        for ((app, q) in open) {
            val o = q.firstOrNull() ?: continue
            when {
                o.restoredAt > 0L && now - o.restoredAt > RESTORED_UNSEEN_MS ->
                    closeCurrent(app, EarningsStore.STATUS_DONE, "fim não visto (retomada depois de religar e a tela dela não voltou em ${RESTORED_UNSEEN_MS / 60_000} min)", o.restoredAt)
                o.confirmed && now - o.lastActiveSeenAt > LIVE_NO_SCREEN_MS ->
                    closeCurrent(app, EarningsStore.STATUS_DONE, "fim não visto (${LIVE_NO_SCREEN_MS / 60_000} min sem a tela da corrida)", o.lastActiveSeenAt)
                !o.confirmed && now - o.startedAt > UNCONFIRMED_MAX_MS ->
                    closeCurrent(app, EarningsStore.STATUS_CANCELLED, "aceite não confirmado em ${UNCONFIRMED_MAX_MS / 60_000} min", now)
            }
        }
    }

    /** Mesma oferta lida mais de uma vez (tolera pequenas variacoes de OCR via OfferSignature: ex. Nicaraqua/Nicaragua). */
    private fun sameOffer(a: Candidate, b: Candidate): Boolean =
        sameOfferAddresses(a.app, a.pickup, a.dropoff, b.app, b.pickup, b.dropoff)

    private fun sameOfferAsRide(c: Candidate, r: OpenRide): Boolean =
        sameOfferAddresses(c.app, c.pickup, c.dropoff, r.app, r.pickup, r.dropoff)

    private fun sameOfferAddresses(
        appA: String, pickupA: String, dropoffA: String,
        appB: String, pickupB: String, dropoffB: String
    ): Boolean {
        if (!appA.equals(appB, ignoreCase = true)) return false
        val pa = TextNormalizer.normalize(pickupA)
        val da = TextNormalizer.normalize(dropoffA)
        if (pa.isNotBlank() && da.isNotBlank() &&
            pa == TextNormalizer.normalize(pickupB) &&
            da == TextNormalizer.normalize(dropoffB)
        ) {
            return true
        }
        val sigA = OfferSignature.of(appA, pickupA, dropoffA)
        val sigB = OfferSignature.of(appB, pickupB, dropoffB)
        return sigA != null && sigB != null && sigA.matches(sigB)
    }

    private fun createRide(
        cand: Candidate,
        source: String,
        now: Long,
        startedAfterRatingAt: Long = 0L
    ): OpenRide? {
        val price = cand.price
        val note = when {
            price == null -> "valor não lido — confira"
            cand.priceEstimated -> "valor estimado pelo R\$/hora (preço não lido) — confira"
            cand.decision == "NEGOCIA" -> "Negocia: valor que o app pediu — confira se foi esse"
            else -> ""
        }
        val id = runCatching {
            store.insert(
                EarningsStore.Entry(
                    ts = now,
                    kind = EarningsStore.KIND_RIDE,
                    app = cand.app,
                    amount = price ?: 0.0,
                    km = cand.km,
                    pickupKm = cand.pickupKm,
                    minutes = cand.minutes,
                    fuelCost = cand.fuelCost,
                    status = EarningsStore.STATUS_OPEN,
                    source = source,
                    pickup = cand.pickup,
                    dropoff = cand.dropoff,
                    note = note
                )
            )
        }.getOrElse {
            log("[GANHOS] ⚠ Falha ao gravar corrida: ${it.javaClass.simpleName}: ${it.message}")
            return null
        }
        runCatching { store.countAccepted(now) }.logFailure("ganhos:contar", "Ganhos: contar corridas aceitas")
        candidates.remove(cand.app)
        // Tira tambem as outras leituras da MESMA oferta (ex.: 1a leitura sem o preco tem outra impressao digital):
        // senao uma delas vira corrida fantasma na proxima tela de viagem (23/11: #3 "R$ ?" igual a #2)
        recentCandidates[cand.app]?.removeAll { it.fingerprint == cand.fingerprint || sameOffer(it, cand) }
        // Corrida retomada depois de religar e que nao apareceu mais: nao pode ficar na frente da nova
        val head = open[cand.app]?.firstOrNull()
        if (head != null && head.restoredAt > 0L) {
            closeCurrent(cand.app, EarningsStore.STATUS_DONE, "fim não visto (retomada depois de religar; chegou corrida nova)", now)
        }
        val ride = OpenRide(
            id = id,
            app = cand.app,
            acceptedAt = now,
            price = price,
            estMinutes = cand.minutes,
            pickup = cand.pickup,
            dropoff = cand.dropoff,
            ratingText = cand.ratingText,
            source = source,
            originCandidate = cand,
            startedAfterRatingAt = startedAfterRatingAt
        )
        queue(cand.app).addLast(ride)
        val how = if (source == EarningsStore.SOURCE_AUTO) "aceite automático" else "aceite no dedo (detectado pela tela em viagem)"
        val priceTxt = when {
            price == null -> "R$ ?"
            cand.priceEstimated -> String.format(br, "~R$ %.2f (estimado pelo R\$/hora)", price)
            else -> String.format(br, "R$ %.2f", price)
        }
        log(
            "[GANHOS] Corrida #$id ${cand.app} registrada: $priceTxt" +
                String.format(br, " • %.1f km • %.0f min • comb. R$ %.2f", cand.km, cand.minutes, cand.fuelCost) +
                " • $how • decisão=${cand.decision} • ${cand.pickup} → ${cand.dropoff}"
        )
        return ride
    }

    /** Desfaz uma corrida fantasma nascida por vazamento de 1 frame durante a avaliacao (< 25s) e devolve a oferta a fila. */
    private fun rollbackPhantomRide(app: String, ride: OpenRide, now: Long) {
        open[app]?.removeFirstOrNull()
        runCatching { store.delete(ride.id) }.logFailure("ganhos:desfazer", "Ganhos: desfazer corrida fantasma")
        ride.originCandidate?.let { orig ->
            val hist = recentCandidates.getOrPut(app) { ArrayDeque() }
            if (hist.none { it.fingerprint == orig.fingerprint || sameOffer(it, orig) }) {
                hist.addLast(orig)
                while (hist.size > 10) hist.removeFirst()
            }
            if (candidates[app] == null) {
                candidates[app] = orig
            }
        }
        val elapsedSec = ((now - ride.startedAt) / 1000L).coerceAtLeast(0L)
        log("[GANHOS] Corrida #${ride.id} $app desfeita (oscilação fantasma de ${elapsedSec}s após avaliação; oferta devolvida à fila)")
    }

    private fun closeCurrent(app: String, status: String, why: String, now: Long) {
        val q = open[app] ?: return
        val o = q.removeFirstOrNull() ?: return
        finish(o, status, why, now)
        q.firstOrNull()?.let { next ->
            next.startedAt = now
            next.promotedFromQueueAt = now
            log("[GANHOS] Corrida #${next.id} $app (que estava na fila) agora é a corrida atual")
        }
    }

    private fun finish(o: OpenRide, status: String, why: String, now: Long) {
        if (o.isPlaceholder) {
            log("[GANHOS] Corrida anterior em andamento ${o.app} encerrada ($why)")
            return
        }
        runCatching { store.setStatus(o.id, status) }.logFailure("ganhos:status", "Ganhos: marcar fim da corrida")
        val minutes = (now - o.startedAt) / 60_000.0
        // Duracao real (do aceite ate a avaliacao): o painel mostra "tempo em corrida"
        if (status == EarningsStore.STATUS_DONE && minutes in 1.0..180.0) {
            runCatching { store.setMinutes(o.id, minutes) }.logFailure("ganhos:minutos", "Ganhos: gravar duração da corrida")
        }
        if (status == EarningsStore.STATUS_DONE) {
            lastFinishedRideId[o.app] = o.id
            lastFinishedRideStartedAt[o.app] = o.startedAt
            if (o.pickup.isNotBlank() || o.dropoff.isNotBlank()) {
                lastCompletedRide[o.app] = CompletedRide(
                    app = o.app,
                    finishedAt = now,
                    startedAt = o.startedAt,
                    pickup = o.pickup,
                    dropoff = o.dropoff,
                    priceText = o.price?.let { String.format(br, "R$ %.2f", it) }.orEmpty(),
                    ratingText = o.ratingText
                )
            }
        }
        val label = if (status == EarningsStore.STATUS_CANCELLED) "CANCELADA (não conta no ganho)" else "CONCLUÍDA"
        // Sem ver a viagem (ex.: fim nao visto logo apos o aceite) o tempo fica o estimado pela 99, nao "0 min"
        val timeText = if (status == EarningsStore.STATUS_DONE && minutes < 1.0) "tempo: o estimado pela 99" else "após ${minutes.toLong()} min"
        log("[GANHOS] Corrida #${o.id} ${o.app} $label por $why $timeText")
    }

    private fun remember(set: LinkedHashSet<String>, key: String): Boolean {
        if (!set.add(key)) return false
        if (set.size > 300) set.iterator().let { it.next(); it.remove() }
        return true
    }

    companion object {
        /** Intervalo maximo sem oferta/corrida que ainda conta como trabalho (esperando chamada). */
        const val MAX_GAP_MS = 20 * 60_000L
        /** Corrida restaurada so se foi aceita ha no maximo 90 min. */
        const val RESTORE_MAX_AGE_MS = 90 * 60_000L
        /** Sem ver a tela da corrida por 45 min = acabou sem o app ver. */
        const val LIVE_NO_SCREEN_MS = 45 * 60_000L
        const val LIVE_MAX_MS = 150 * 60_000L
        const val UNCONFIRMED_MAX_MS = 30 * 60_000L
        /** Tempo continuo em TELA_LIVRE para cancelar aceite/fila nao confirmado (preserva piscar rapido de 3 s). */
        const val UNCONFIRMED_IDLE_CANCEL_MS = 8_000L
        /** Tempo continuo em TELA_LIVRE para encerrar corrida ja confirmada (impede falso CANCELADA em piscar de 1 s). */
        const val CONFIRMED_IDLE_CLOSE_MS = 8_000L
        /** Se passaram >15 s entre dois quadros TELA_LIVRE isolados, reinicia a contagem de confirmacao. */
        const val CONFIRMED_IDLE_GAP_RESET_MS = 15_000L
        const val RESTORED_UNSEEN_MS = 20 * 60_000L
        const val FAVORITE_COMPLETED_MAX_AGE_MS = 5 * 60_000L
        /** Janela maxima para fallback de ❤️ Favoritar quando a corrida nao foi rastreada. */
        const val FAVORITE_FALLBACK_MAX_AGE_MS = 3 * 60_000L
        /** Janela maxima para desvincular oscilacao fantasma EM_VIAGEM -> AVALIACAO logo apos avaliacao anterior. */
        const val PHANTOM_BOUNCE_MAX_MS = 25_000L
        /** Teto estrito para ofertas ociosas (fora de corrida ativa) em queuedPool (3 min). */
        const val UNACCEPTED_QUEUE_MAX_AGE_MS = 3 * 60_000L
        /** Teto maximo para oferta da fila (tocada durante a corrida anterior) ao concluir a corrida anterior (15 min). */
        const val QUEUED_MATCHED_MAX_AGE_MS = 15 * 60_000L
        /** Janela estrita para aceite manual por cima da Auto-recusa (20 s). */
        const val MANUAL_OVERRIDE_REJECTED_MAX_MS = 20_000L
        private val STREET_CONNECTORS = setOf("da", "de", "do", "das", "dos", "e", "d")

        /** "✘ R$/h líq.: R$22 (mín R$30) • Emb. longe: 2,7km" -> ["R$/h líq.", "Emb. longe"] */
        fun reasonKeys(reason: String): List<String> =
            reason.replace("✘", "").replace("✔", "")
                .split("•", "|")
                .map { part ->
                    val p = part.trim()
                    val cut = p.indexOfFirst { it == ':' || it == '(' || it.isDigit() }
                    (if (cut > 0) p.substring(0, cut) else p).trim().trimEnd('-', ' ').take(24)
                }
                .filter { it.length >= 3 }
    }
}
