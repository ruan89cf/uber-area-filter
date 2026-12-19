package com.ligeirinho.filtrocorridas

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.NineNineCaptureModule
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.EvaluationResult
import com.ligeirinho.filtrocorridas.engine.OfferCycleGuard
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.PickupGpsTracker
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.RideProgress
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressao dos 4 bugs reais encontrados nos logs de 10/12/2026:
 * 1) [MAPA-APRENDIDO] salvava GPS do destino como embarque por capturar no "Finalizar corrida" tardio
 * 2) OfferSignature.same() quebrava trava do OfferCycleGuard quando OCR inseria/omitía "de "
 * 3) Corrida fantasma #252 (+R$ 5,90) ao abrir lista de bloqueio na avaliacao + oferta velha de 11 min (#253)
 * 4) Aceite manual por cima da Auto-recusa (<= 20s) nao gravava nos [GANHOS] e puxava favorito velho de 22 min
 */
class LogFixesDec10Test {

    private class FakeLedgerStore : LedgerStore {
        val rows = LinkedHashMap<Long, EarningsStore.Entry>()
        val deletedIds = mutableListOf<Long>()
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

        override fun delete(id: Long): Boolean {
            deletedIds += id
            return rows.remove(id) != null
        }

        override fun addOnline(ts: Long, seconds: Long) {}
        override fun countOffer(ts: Long) {}
        override fun countRejected(ts: Long, reasonKeys: List<String>) {}
        override fun countAccepted(ts: Long) {}
        override fun openRidesSince(fromTs: Long): List<EarningsStore.Entry> =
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
        pickup: String = "Rua Joel Nunes, 26, Olaria",
        dropoff: String = "Rua Cardoso de Morais, 35, Bonsucesso",
        price: Double? = 9.20,
        pickupKm: Double? = 1.2,
        dropoffKm: Double? = 4.2,
        hourly: Double? = 37.0,
        fp: String = "fp-1",
        isOffer: Boolean = true,
        isActive: Boolean = false,
        isRating: Boolean = false,
        isIdle: Boolean = false,
        allTexts: List<String> = emptyList(),
        stageHeaderTexts: List<String> = emptyList()
    ): ParsedRideOffer {
        val total = if (pickupKm != null && dropoffKm != null) pickupKm + dropoffKm else null
        return ParsedRideOffer(
            isRideOffer = isOffer,
            isContinuePrompt = false,
            isRatingScreen = isRating,
            ratingPassengerName = if (isRating) "Marcella" else null,
            isInActiveRide = isActive,
            hasRiskAreaBadge = false,
            allTexts = allTexts,
            pickupAddress = pickup,
            dropoffAddress = dropoff,
            ridePrice = price,
            pickupDistanceKm = pickupKm,
            dropoffDistanceKm = dropoffKm,
            totalDistanceKm = total,
            pricePerKm = if (price != null && total != null && total > 0) price / total else null,
            hourlyRate = hourly,
            passengerRating = 4.90,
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
            appSource = app,
            isCancelledScreen = false,
            isIdleHomeScreen = isIdle,
            stageHeaderTexts = stageHeaderTexts
        )
    }

    // ==================== BUG #1 ====================

    @Test
    fun bug1_waitingPassengerCapturesRealPickupGpsAndLateFinalizarNeverOverwrites() {
        // Log real 10/12 Corrida #250 (09:26..09:41): Rua Joel Nunes, 26 -> Rua Cardoso de Morais, 35 (4,2 km)
        val tracker = PickupGpsTracker()
        val pickup = "Rua Joel Nunes, 26, Olaria"
        val dropoff = "Rua Cardoso de Morais, 35, Bonsucesso"
        val realPickup = -22.85078 to -43.27662
        val realDropoff = -22.86355 to -43.25416
        val midApproach = -22.85427 to -43.26770
        val t0 = 1_765_369_600_000L

        // 1) Indo buscar ainda a 1,2 km: "Cheguei no embarque" ja aparece no rodape, mas NAO pode capturar longe!
        val farPickupSnap = RideProgress.parse(
            listOf("3 min 1,2 km", "Chegada prevista: 09:30", "Cheguei no embarque"),
            t0
        )
        assertEquals(RideProgress.Stage.PICKUP, farPickupSnap.stage)
        assertFalse("1,2 km de distancia NAO e chegada ao embarque", farPickupSnap.hasPickupArrivalCue)
        assertNull(
            tracker.onActiveRideScreen("99", pickup, dropoff, farPickupSnap, t0) {
                PickupGpsTracker.GpsReading(midApproach.first, midApproach.second, 3.0, 1_000L)
            }
        )

        // 2) Aviso "Ainda nao chegou ao local de embarque" (09:46:02) NAO pode capturar!
        val notArrivedSnap = RideProgress.parse(
            listOf(
                "Ainda não chegou ao local de",
                "embarque",
                "Ao chegar ao local de embarque, deslize o botão",
                "\"Cheguei\". Do contrário, você não receberá a taxa de"
            ),
            t0 + 60_000L
        )
        assertFalse(notArrivedSnap.hasPickupArrivalCue)
        assertNull(
            tracker.onActiveRideScreen("99", pickup, dropoff, notArrivedSnap, t0 + 60_000L) {
                PickupGpsTracker.GpsReading(midApproach.first, midApproach.second, 3.0, 1_000L)
            }
        )

        // 3) 09:29:24: Motorista chegou no embarque e espera o passageiro ("Iniciar corrida" + contagem regressiva)
        val waitingSnap = RideProgress.parse(
            listOf(
                "Passaremos a cobrar uma taxa de espera do",
                "passageiro ao final da contagem regressiva",
                "Por favor, aguarde",
                "Se precisar, contate o passageiro",
                "Iniciar corrida"
            ),
            t0 + 180_000L
        )
        assertEquals(RideProgress.Stage.WAITING_PASSENGER, waitingSnap.stage)
        assertTrue(waitingSnap.hasPickupArrivalCue)
        val captured = tracker.onActiveRideScreen("99", pickup, dropoff, waitingSnap, t0 + 180_000L) {
            PickupGpsTracker.GpsReading(realPickup.first, realPickup.second, 2.0, 500L)
        }
        assertNotNull("Deve capturar GPS real do embarque em WAITING_PASSENGER", captured)
        assertEquals(PickupGpsTracker.CaptureSource.WAITING_PASSENGER, captured!!.source)
        assertEquals(realPickup.first, captured.lat, 1e-6)
        assertEquals(realPickup.second, captured.lng, 1e-6)

        // 4) 09:40:10: Chegando no destino (54 m), 99 mostra "Finalizar corrida" -> NUNCA sobrescreve o embarque!
        val lateFinishSnap = RideProgress.parse(
            listOf("1 min 54 m", "Chegada prevista: 09:41", "Finalizar corrida"),
            t0 + 840_000L
        )
        assertEquals(RideProgress.Stage.TRIP, lateFinishSnap.stage)
        assertNull(
            "Finalizar corrida tardio NUNCA pode sobrescrever GPS ja capturado em WAITING_PASSENGER",
            tracker.onActiveRideScreen("99", pickup, dropoff, lateFinishSnap, t0 + 840_000L) {
                PickupGpsTracker.GpsReading(realDropoff.first, realDropoff.second, 1.0, 500L)
            }
        )

        // 5) 09:41:00: Tela de avaliacao valida o embarque capturado contra o GPS do destino -> APROVADO com lat/lng reais do embarque
        val savedCap = tracker.getCaptureForRide(
            "99",
            TextNormalizer.fingerprintKey(pickup),
            TextNormalizer.fingerprintKey(dropoff),
            t0 + 890_000L
        )
        assertNotNull(savedCap)
        assertEquals(realPickup.first, savedCap!!.lat, 1e-6)
        assertEquals(realPickup.second, savedCap.lng, 1e-6)
        val validation = tracker.validateForRating(
            capture = savedCap,
            dropoffGps = realDropoff,
            ratingAtMs = t0 + 890_000L,
            offerDropoffDistanceKm = 4.2,
            offerTotalDistanceKm = 5.4
        )
        assertTrue("Embarque real distante do destino deve passar na validacao fisica", validation.valid)
    }

    @Test
    fun bug1_lateFinalizarNearDropoffIsBlockedAndPhysicalSanityGuardDiscardsCoincidingPickup() {
        // Log real 10/12 Corrida #238 (07:02:11 -> 07:02:25): nunca vimos WAITING_PASSENGER;
        // "Finalizar corrida" so surgiu a 54m do destino, 14s antes da avaliacao!
        val tracker = PickupGpsTracker()
        val pickup = "Rua Engenheiro Arthur Moura, 456, Manguinhos"
        val dropoff = "Ultra Academia Bonsucesso, Rua Cardoso de Morais, 145"
        val dropoffGps = -22.86290 to -43.25396
        val t0 = 1_765_360_800_000L

        val lateFinishNearDropoff = RideProgress.parse(
            listOf("1 min 54 m", "Chegada prevista: 07:03", "Finalizar corrida"),
            t0 + 380_000L
        )
        assertEquals(RideProgress.Stage.TRIP, lateFinishNearDropoff.stage)
        assertEquals(0.054, lateFinishNearDropoff.remainingDistKm!!, 0.001)
        assertNull(
            "Sem transicao recente de PICKUP/WAITING e a <400m do destino, NAO pode capturar GPS de embarque",
            tracker.onActiveRideScreen("99", pickup, dropoff, lateFinishNearDropoff, t0 + 380_000L) {
                PickupGpsTracker.GpsReading(dropoffGps.first, dropoffGps.second, 4.0, 500L)
            }
        )

        // Mesmo que tivesse vindo de PICKUP, se ja faltam < 400 m (192 m em 08:38:45 #248), NAO captura em TRIP!
        val tracker2 = PickupGpsTracker()
        val nearPickup10m = RideProgress.parse(listOf("1 min 10 m", "Chegada prevista: 08:37", "Cheguei no embarque"), t0)
        assertTrue("1 min 10 m + Cheguei no embarque deve reconhecer chegada ao embarque", nearPickup10m.hasPickupArrivalCue)

        val tracker3 = PickupGpsTracker()
        val farApproach = RideProgress.parse(listOf("3 min 1,1 km", "Chegada prevista: 08:35", "Cheguei no embarque"), t0)
        tracker3.onActiveRideScreen("99", pickup, dropoff, farApproach, t0) {
            PickupGpsTracker.GpsReading(-22.850, -43.260, 4.0, 500L)
        }
        val nearDropoff192m = RideProgress.parse(listOf("2 min 192 m", "Chegada prevista: 08:40", "Finalizar corrida"), t0 + 30_000L)
        assertNull(
            "TRIP com < 400m restantes nao pode capturar embarque",
            tracker3.onActiveRideScreen("99", pickup, dropoff, nearDropoff192m, t0 + 30_000L) {
                PickupGpsTracker.GpsReading(dropoffGps.first, dropoffGps.second, 4.0, 500L)
            }
        )

        // Guarda fisica obrigatoria (validateForRating):
        // 1) Coincidiu com o destino (<250m) numa corrida com dropoffDistanceKm >= 0,6 km -> DESCARTA!
        val badPickupSameAsDropoff = PickupGpsTracker.Capture(
            pickupKey = TextNormalizer.fingerprintKey(pickup),
            dropoffKey = TextNormalizer.fingerprintKey(dropoff),
            lat = dropoffGps.first + 0.0005, // ~55 m do destino
            lng = dropoffGps.second,
            accuracyMeters = 4.0,
            atMs = t0 + 300_000L,
            source = PickupGpsTracker.CaptureSource.WAITING_PASSENGER
        )
        val resCoincide = tracker.validateForRating(
            capture = badPickupSameAsDropoff,
            dropoffGps = dropoffGps,
            ratingAtMs = t0 + 390_000L,
            offerDropoffDistanceKm = 1.9,
            offerTotalDistanceKm = 3.1
        )
        assertFalse("Embarque a <250m do destino em corrida de 1,9 km DEVE ser descartado", resCoincide.valid)
        assertTrue(
            "Log deve explicar descarte por coincidencia (<250m): ${resCoincide.discardLogMessage}",
            resCoincide.discardLogMessage.orEmpty().contains("[MAPA-APRENDIDO] descartei GPS do embarque: coincidiu com o destino (<250m")
        )

        // 2) totalDistanceKm >= 1,2 km e capturado < 60s antes do destino a < 250 m -> DESCARTA!
        val resShortTotal = tracker.validateForRating(
            capture = badPickupSameAsDropoff.copy(atMs = t0 + 360_000L),
            dropoffGps = dropoffGps,
            ratingAtMs = t0 + 390_000L,
            offerDropoffDistanceKm = null,
            offerTotalDistanceKm = 2.6
        )
        assertFalse(resShortTotal.valid)

        // 3) Flash tardio de TRIP_TRANSITION (< 45s antes da avaliacao) -> DESCARTA mesmo sem dropoffGps!
        val lateTripFlash = badPickupSameAsDropoff.copy(
            atMs = t0 + 376_000L,
            source = PickupGpsTracker.CaptureSource.TRIP_TRANSITION
        )
        val resLateFlash = tracker.validateForRating(
            capture = lateTripFlash,
            dropoffGps = null,
            ratingAtMs = t0 + 390_000L, // 14s depois
            offerDropoffDistanceKm = 1.9,
            offerTotalDistanceKm = 3.1
        )
        assertFalse("TRIP_TRANSITION capturado <45s antes da avaliacao DEVE ser descartado", resLateFlash.valid)
    }

    // ==================== BUG #2 ====================

    @Test
    fun bug2_offerSignatureToleratesInsertedDroppedShortWordAndKeepsCycleGuardLocked() {
        // Log real 10/12 10:07:23 vs 10:07:35 vs 10:07:37
        val pickup = "Rua Jorge Martins, 4, Olaria"
        val destWithoutDe = "CCS - Universidade Federal do Rio Janeiro"
        val destWithDe = "CCS - Universidade Federal do Rio de Janeiro"
        val destMissingC = "CS - Universidade Federal do Rio Janeiro"

        val sig1 = OfferSignature.of("99", pickup, destWithoutDe)!!
        val sig2 = OfferSignature.of("99", pickup, destWithDe)!!
        val sig3 = OfferSignature.of("99", pickup, destMissingC)!!

        assertTrue("Deve casar 'Rio Janeiro' com 'Rio de Janeiro'", sig1.matches(sig2))
        assertTrue("Simetria: 'Rio de Janeiro' com 'Rio Janeiro'", sig2.matches(sig1))
        assertTrue("Deve tolerar 'CS ... Rio Janeiro' vs 'CCS ... Rio de Janeiro' (4 edicoes em >=20 chars)", sig3.matches(sig2))

        // Numeros diferentes CONTINUAM bloqueados (zero falso positivo!)
        val num10Short = OfferSignature.of("99", "Rua X, 10", "Rua Y, 20")!!
        val num90Short = OfferSignature.of("99", "Rua X, 90", "Rua Y, 20")!!
        assertFalse("Numeros diferentes curtos ('Rua X 10' vs 'Rua X 90') NAO podem casar", num10Short.matches(num90Short))

        val num10Long = OfferSignature.of("99", "Rua Engenheiro Arthur Moura, 10, Manguinhos", "Rua Cardoso de Morais, 145, Bonsucesso")!!
        val num90Long = OfferSignature.of("99", "Rua Engenheiro Arthur Moura, 90, Manguinhos", "Rua Cardoso de Morais, 145, Bonsucesso")!!
        assertFalse("Numeros diferentes longos ('... 10' vs '... 90') NAO podem casar", num10Long.matches(num90Long))

        // OfferCycleGuard mantem a trava ativa quando o OCR re-le inserindo "de "
        val guard = OfferCycleGuard()
        val driverHere = -22.84435 to -43.26521
        val offer1 = makeOffer(
            pickup = pickup,
            dropoff = destWithoutDe,
            price = 17.00,
            pickupKm = 0.6,
            dropoffKm = 6.9,
            hourly = 60.0,
            fp = "99|17.0|jorge|ccs_rio_janeiro"
        )
        val offer2 = offer1.copy(
            dropoffAddress = destWithDe,
            fingerprint = "99|17.0|jorge|ccs_rio_de_janeiro"
        )
        guard.lockActive(
            parsed = offer1,
            configKey = "cfg-1",
            wantsAutoReject = false,
            rejectReason = null,
            routeCheckInFlight = false,
            finalizedCard = RideCardModel(Decision.UNCERTAIN, "99", "Local incerto", "VOCÊ DECIDE"),
            finalizedDecision = Decision.UNCERTAIN,
            nowMs = 10_000L
        )
        val check = guard.inspect(offer2, "cfg-1", driverHere, 12_000L)
        assertTrue("OfferCycleGuard DEVE manter LockedOnScreen quando OCR insere 'de '", check is OfferCycleGuard.CheckResult.LockedOnScreen)
    }

    // ==================== BUG #3 ====================

    @Test
    fun bug3_ratingBlockPassengerSubDialogsRecognizedAsRatingEvenIfFinalizarCorridaLeaks() {
        val nineNine = NineNineCaptureModule()
        val cfg = FilterConfig()

        // Log real 10/12 09:52:54: dialogo "Adicionar passageiro à lista de bloqueio" (mesmo com "Finalizar corrida" vazado no fundo)
        val blockDialogWithLeak = listOf(
            line("09:52", 2),
            line("Adicionar passageiro à lista de bloqueio", 70),
            line("Se adicionar este passageiro à lista de bloqueio, você", 73),
            line("não receberá mais solicitações de corridas dessa pessoa.", 75),
            line("Confirmar", 82),
            line("Cancelar", 89),
            line("Finalizar corrida", 90)
        )
        val pBlock = nineNine.parseOrderedLines(blockDialogWithLeak, null, 1220, 2712, cfg, includeLifecycleStates = true)
        assertNotNull(pBlock)
        assertTrue("Dialogo de lista de bloqueio deve ser reconhecido como isRatingScreen", pBlock!!.isRatingScreen)
        assertFalse("Dialogo de lista de bloqueio NAO pode vazar como isInActiveRide", pBlock.isInActiveRide)
        assertFalse("Dialogo de lista de bloqueio NUNCA pode ativar auto-clique em Confirmar", pBlock.isContinuePrompt)

        // Log real 10/12 09:53:01: sub-tela "A corrida foi péssima" / "O que aconteceu?"
        val badRatingSubScreen = listOf(
            line("09:53", 2),
            line("\"A corrida foi péssima", 35),
            line("O que aconteceu?", 48),
            line("Mal educado", 53),
            line("Por favor, conte o que aconteceu", 78),
            line("Finalizar corrida", 90)
        )
        val pBad = nineNine.parseOrderedLines(badRatingSubScreen, null, 1220, 2712, cfg, includeLifecycleStates = true)
        assertNotNull(pBad)
        assertTrue("'A corrida foi péssima' deve ser reconhecido como isRatingScreen", pBad!!.isRatingScreen)
        assertFalse(pBad.isInActiveRide)

        // Variacao com "O que deu errado" / "Bloquear passageiro"
        val whatWentWrong = listOf(
            line("09:53", 2),
            line("O que deu errado?", 40),
            line("Bloquear passageiro", 70),
            line("Finalizar corrida", 90)
        )
        val pWrong = nineNine.parseOrderedLines(whatWentWrong, null, 1220, 2712, cfg, includeLifecycleStates = true)
        assertNotNull(pWrong)
        assertTrue(pWrong!!.isRatingScreen)
        assertFalse(pWrong.isInActiveRide)
    }

    @Test
    fun bug3_phantomBounceUnder25sRollsBackRestoresQueuedOfferAndNeverBindsStale11MinOffer() {
        // Replay exato 10/12 09:42:13 -> 09:53:21
        val store = FakeLedgerStore()
        val logs = mutableListOf<String>()
        val tracker = RideLedgerTracker(store) { logs += it }
        val tBase = 1_765_370_533_000L // 09:42:13

        // 1) 09:42:13: Oferta A ociosa (Supermercados Mundial, R$ 6,10) avaliada INTER_ZONE, motorista NAO aceitou
        val staleOfferA = makeOffer(
            pickup = "Supermercados Mundial Ramos, Rua Uranos, 945 - Ramos",
            dropoff = "Banco do Brasil, Avenida Nova York, 115 - Bonsucesso",
            price = 6.10, pickupKm = 2.3, dropoffKm = 1.8, fp = "offer-a-mundial"
        )
        tracker.onScreen(staleOfferA, tBase)
        tracker.onOfferEvaluated(staleOfferA, "INTER_ZONE", 0.57, tBase)
        tracker.onScreen(makeOffer(isOffer = false, isIdle = true), tBase + 15_000L) // 09:42:28 voltou livre

        // 2) 09:42:41..09:42:47: Corrida real #1 (Unisuam -> Rua Joaquim Gomes, R$ 6,10) aceita no dedo
        val ride1Offer = makeOffer(
            pickup = "Unisuam, Avenida Paris, 84 - Bonsucesso",
            dropoff = "Rua Joaquim Gomes, 329, Ramos",
            price = 6.10, pickupKm = 0.7, dropoffKm = 2.7, fp = "offer-b-unisuam"
        )
        tracker.onScreen(ride1Offer, tBase + 28_000L)
        tracker.onOfferEvaluated(ride1Offer, "INTER_ZONE", 0.47, tBase + 28_000L)
        tracker.onScreen(makeOffer(isOffer = false, isActive = true, allTexts = listOf("Chegada prevista: 09:52")), tBase + 34_000L)
        assertEquals(1, store.rows.size)
        val ride1Id = store.rows.keys.first()

        // 3) Durante a corrida #1 (ha 2 min do fim), motorista aceita manualmente na fila Offer C (Rua Araguari, 244, R$ 5,90)
        val tOfferC = tBase + 8 * 60_000L + 30_000L // ~09:50:43
        val queuedOfferC = makeOffer(
            pickup = "Rua Araguari, 244, Ramos",
            dropoff = "Rua Teixeira Ribeiro, 130, Ramos",
            price = 5.90, pickupKm = 0.9, dropoffKm = 1.7, fp = "offer-c-araguari"
        )
        tracker.onScreen(queuedOfferC, tOfferC)
        tracker.onOfferEvaluated(queuedOfferC, "INTER_ZONE", 0.36, tOfferC)
        tracker.onScreen(makeOffer(isOffer = false, isActive = true, allTexts = listOf("Finalizar corrida")), tOfferC + 5_000L)

        // 4) 09:52:44: Avaliacao da corrida #1 -> conclui #1
        val tRating1 = tBase + 10 * 60_000L + 31_000L // 09:52:44
        tracker.onScreen(makeOffer(isOffer = false, isRating = true), tRating1)
        assertEquals(EarningsStore.STATUS_DONE, store.rows.getValue(ride1Id).status)

        // 5) 09:52:54 (10s depois): 1 frame vazado de "Finalizar corrida" ao abrir bloqueio -> cria corrida fantasma
        val tLeak = tRating1 + 10_000L
        tracker.onScreen(makeOffer(isOffer = false, isActive = true, allTexts = listOf("1 min 10 m", "Finalizar corrida")), tLeak)
        assertEquals("Frame vazado abriu corrida temporaria", 2, store.rows.size)
        val phantomId = store.rows.keys.last()

        // 6) 09:53:01 (7s depois, < 25s!): tela de avaliacao volta!
        // DEVE desfazer a corrida fantasma (NUNCA CONCLUIDA, R$ 0 no ganho) e devolver Offer C a fila!
        val tReturnRating = tLeak + 7_000L
        tracker.onScreen(makeOffer(isOffer = false, isRating = true), tReturnRating)
        assertTrue("Corrida fantasma de 7s DEVE ser desfeita (delete)", phantomId in store.deletedIds)
        assertNull("Corrida fantasma nao pode permanecer no banco", store.rows[phantomId])
        assertEquals("Apenas corrida #1 deve estar como DONE", 1, store.rows.values.count { it.status == EarningsStore.STATUS_DONE })
        assertTrue(logs.any { it.contains("desfeita") && it.contains("fantasma") })

        // Favoritar ainda aponta para a corrida #1 real (Unisuam -> Joaquim Gomes), nunca a fantasma!
        val fav = tracker.lastCompletedFavoriteCandidate("99", tReturnRating + 1_000L)
        assertNotNull(fav)
        assertTrue(fav!!.pickupAddress.contains("Unisuam"))

        // 7) 09:53:17 TELA_LIVRE -> 09:53:21 comeca a corrida REAL da fila (Rua Araguari, 244)!
        tracker.onScreen(makeOffer(isOffer = false, isIdle = true), tReturnRating + 16_000L)
        val tRealStart = tReturnRating + 20_000L
        tracker.onScreen(
            makeOffer(
                isOffer = false,
                isActive = true,
                allTexts = listOf("2 min 984 m", "A gravação inicia perto do embarque >"),
                stageHeaderTexts = listOf("Rua Araguari, 244, Ramos, Rio de Janeiro - RJ,")
            ),
            tRealStart
        )
        assertEquals("Corrida real da fila (Rua Araguari) deve ser registrada com oferta restaurada", 2, store.rows.size)
        val realRide2 = store.rows.values.last()
        assertEquals(5.90, realRide2.amount, 0.001)
        assertTrue("Deve vincular Rua Araguari, nao Supermercados Mundial: ${realRide2.pickup}", realRide2.pickup.contains("Araguari"))
    }

    @Test
    fun bug3_stale11MinUnacceptedOfferIsNeverBoundFromQueuedPool() {
        val store = FakeLedgerStore()
        val tracker = RideLedgerTracker(store) {}
        val t0 = 1_765_370_533_000L

        // Oferta ociosa de 11 minutos atras (09:42:13) que o motorista NAO aceitou
        val staleOffer = makeOffer(
            pickup = "Supermercados Mundial Ramos, Rua Uranos, 945 - Ramos",
            dropoff = "Banco do Brasil, Avenida Nova York, 115 - Bonsucesso",
            price = 6.10, pickupKm = 2.3, dropoffKm = 1.8, fp = "stale-11m"
        )
        tracker.onScreen(staleOffer, t0)
        tracker.onOfferEvaluated(staleOffer, "INTER_ZONE", 0.57, t0)
        tracker.onScreen(makeOffer(isOffer = false, isIdle = true), t0 + 15_000L)

        // Outra corrida acontece e termina 10m30s depois
        val ride1 = makeOffer(
            pickup = "Unisuam, Avenida Paris, 84 - Bonsucesso",
            dropoff = "Rua Joaquim Gomes, 329, Ramos",
            price = 6.10, pickupKm = 0.7, dropoffKm = 2.7, fp = "r1"
        )
        tracker.onScreen(ride1, t0 + 28_000L)
        tracker.onOfferEvaluated(ride1, "INTER_ZONE", 0.47, t0 + 28_000L)
        tracker.onAccepted(ride1, t0 + 30_000L)
        tracker.onScreen(makeOffer(isOffer = false, isActive = true), t0 + 40_000L)
        tracker.onScreen(makeOffer(isOffer = false, isRating = true), t0 + 10 * 60_000L + 31_000L)
        tracker.onScreen(makeOffer(isOffer = false, isIdle = true), t0 + 11 * 60_000L + 4_000L)

        // 11 min depois entra em viagem sem oferta valida na fila: NUNCA pode puxar a oferta de 11 min atras!
        tracker.onScreen(
            makeOffer(isOffer = false, isActive = true, allTexts = listOf("Chegada prevista: 09:57")),
            t0 + 11 * 60_000L + 8_000L
        )
        assertEquals("Oferta nao aceita de 11 min atras NUNCA pode virar corrida #253", 1, store.rows.size)
    }

    // ==================== BUG #4 ====================

    @Test
    fun bug4_manualAcceptWithin20sOverridesAutoRejectAndPreventsStaleFavoriteFallback() {
        // Log real 10/12 09:01:01 -> 09:01:04 -> 09:10:58
        val store = FakeLedgerStore()
        val tracker = RideLedgerTracker(store) {}
        val t0 = 1_765_368_061_000L // 09:01:01

        val offer = makeOffer(
            pickup = "Rua Dias Raposo, 114, Ramos",
            dropoff = "Moto Taxi da Grota, Rua Joaquim de Queiroz - Complexo do Alemão",
            price = 5.90, pickupKm = 0.9, dropoffKm = 2.5, hourly = 35.0, fp = "dias-raposo"
        )
        tracker.onScreen(offer, t0)
        tracker.onOfferEvaluated(offer, "OUTSIDE_AREA", 0.46, t0)
        // 09:01:02: Auto-recusa disparou e marcou rejectedByUs = true
        tracker.onAutoRejected(offer, "Dest. fora (Rua Joaquim de Queiroz)", t0 + 1_000L)

        // 09:01:04 (2s depois, <= 20s): Motorista aceitou manualmente por cima ("Corrida aceita")
        tracker.onScreen(
            makeOffer(
                isOffer = false,
                isActive = true,
                allTexts = listOf("Corrida aceita", "Carregando..", "Rua Dias Raposo, 114, Ramos")
            ),
            t0 + 3_000L
        )
        assertEquals("Aceite manual <= 20s por cima da Auto-recusa DEVE gravar nos [GANHOS]", 1, store.rows.size)
        val recorded = store.rows.values.first()
        assertEquals(5.90, recorded.amount, 0.001)
        assertEquals(EarningsStore.SOURCE_MANUAL, recorded.source)
        assertTrue(recorded.pickup.contains("Dias Raposo"))

        // 09:10:56: Corrida termina na tela de avaliacao
        val tRating = t0 + 9 * 60_000L + 55_000L
        tracker.onScreen(makeOffer(isOffer = false, isRating = true), tRating)
        assertEquals(EarningsStore.STATUS_DONE, store.rows.getValue(recorded.id).status)

        // 09:10:58: ❤️ Favoritar deve devolver a corrida real concluida (Dias Raposo), NUNCA a oferta velha das 08:48!
        val staleFallback22m = RideHistoryItem(
            id = tRating - 22 * 60_000L,
            timeFormatted = "08:48",
            pickupAddress = "99: Rua Tambaú, 151, Ramos",
            dropoffAddress = "Rua Cardoso de Morais, 118, Bonsucesso",
            priceText = "R$ 8,00",
            pricePerKmText = "R$ 2,11/km",
            hourlyRateText = "R$ 40/h",
            ratingText = "★ 4,79",
            isInsideArea = true,
            reason = "Entre zonas"
        )
        val fav = tracker.resolveRatingFavoriteCandidate("99", tRating + 2_000L, staleFallback22m)
        assertNotNull(fav)
        assertTrue("Deve favoritar a corrida real (Dias Raposo): ${fav!!.pickupAddress}", fav.pickupAddress.contains("Dias Raposo"))

        // Caso 2: Mesmo se nenhuma corrida estivesse registrada, fallback de 22 min ou recusado NUNCA e retornado!
        val emptyTracker = RideLedgerTracker(FakeLedgerStore()) {}
        assertNull(
            "Fallback de 22 min (> 3 min) nunca pode ser oferecido no pos-corrida",
            emptyTracker.resolveRatingFavoriteCandidate("99", tRating, staleFallback22m)
        )
        val recentRejectedFallback = staleFallback22m.copy(id = tRating - 60_000L, isInsideArea = false)
        assertNull(
            "Fallback recusado (isInsideArea=false) nunca pode ser oferecido no pos-corrida",
            emptyTracker.resolveRatingFavoriteCandidate("99", tRating, recentRejectedFallback)
        )

        // Caso 3: Oferta auto-recusada ha > 20s (25s) NAO pode ser puxada pelo fallback de aceite manual!
        val lateStore = FakeLedgerStore()
        val lateTracker = RideLedgerTracker(lateStore) {}
        lateTracker.onScreen(offer, t0)
        lateTracker.onOfferEvaluated(offer, "OUTSIDE_AREA", 0.46, t0)
        lateTracker.onAutoRejected(offer, "Dest. fora", t0 + 1_000L)
        lateTracker.onScreen(makeOffer(isOffer = false, isActive = true, allTexts = listOf("Corrida aceita")), t0 + 25_000L)
        assertEquals("Recusa > 20s atras nao deve ser vinculada", 0, lateStore.rows.size)
    }
}
