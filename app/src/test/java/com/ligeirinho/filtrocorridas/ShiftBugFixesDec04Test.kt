package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.driver.NineNineCaptureModule
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaVerdictKind
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoCandidateRules
import com.ligeirinho.filtrocorridas.engine.GeoFix
import com.ligeirinho.filtrocorridas.engine.LocationRules
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.engine.StreetEvidence
import com.ligeirinho.filtrocorridas.engine.StreetKnowledge
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regressao dos 5 bugs reais do turno de 04/12/2026 (log 15:55–20:10, 50+ corridas):
 * 1) TrafficCheck em corrida encadeada + texto duplicado em doubtfulLine()
 * 2) Corrida encadeada aceita no dedo apos AVALIACAO -> TELA_LIVRE -> EM_VIAGEM + banner "gravacao" no Buscando
 * 3) Favoritar na tela de avaliacao usando a corrida concluida (nao oferta que tocou no meio da viagem)
 * 4) Lote duplo "70/72", typo OCR "Avernida" e margem de divisa (20m vs 17m)
 * 5) Marcadores do proprio card filtrados no OCR
 */
class ShiftBugFixesDec04Test {

    private class FakeStore : LedgerStore {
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

    private fun makeOffer(
        pickup: String = "Avenida Teixeira de Castro, 277, Bonsucesso",
        dropoff: String = "Rua Guatemala, 183, Penha",
        price: Double? = 8.80,
        pickupKm: Double? = 0.6,
        dropoffKm: Double? = 3.2,
        hourly: Double? = 39.6,
        fp: String = "fp-1",
        rating: Double? = 4.95,
        isOffer: Boolean = true,
        isActive: Boolean = false,
        isRating: Boolean = false,
        isIdle: Boolean = false,
        isCancelled: Boolean = false,
        allTexts: List<String> = emptyList()
    ): ParsedRideOffer {
        val total = if (pickupKm != null && dropoffKm != null) pickupKm + dropoffKm else null
        return ParsedRideOffer(
            isRideOffer = isOffer,
            isContinuePrompt = false,
            isRatingScreen = isRating,
            ratingPassengerName = if (isRating) "Andressa" else null,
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
            passengerRating = rating,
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
            fingerprint = fp,
            appSource = "99",
            isCancelledScreen = isCancelled,
            isIdleHomeScreen = isIdle
        )
    }

    private val baseCfg = FilterConfig(
        filterByHourlyRateEnabled = true,
        minHourlyRate = 30.0,
        useNetHourlyRate = false,
        filterByPickupDistEnabled = true,
        maxPickupDistanceKm = 2.0,
        filterByTotalDistEnabled = true,
        maxTotalDistanceKm = 8.0,
        trafficCheckEnabled = true,
        trafficMinTotalKm = 0.0
    )

    // ---- BUG 1 ----

    @Test
    fun doubtfulLinePrintsRealKmVsOriginalSaidKmNeverDuplicated() {
        val offer = makeOffer(pickupKm = 0.6, dropoffKm = 3.2, price = 8.80)
        val v = TrafficCheck.judge(
            offer = offer,
            trafficMinutes = 12.0,
            config = baseCfg,
            pickupKm = 2.1,
            rideKm = 3.2,
            pickupStraightKm = 1.6
        )
        assertTrue(v.pickupPinDoubtful)
        assertEquals(0.6, v.saidPickupKm!!, 0.001)
        val line = v.doubtfulLine()
        assertTrue("Esperado rota real 2,1 km e 99 diz 0,6 km, veio: $line", line.contains("rota real 2,1 km, a 99 diz 0,6 km"))
        assertFalse("Nao pode repetir 2,1 km nos dois lados: $line", line.contains("a 99 diz 2,1 km"))
    }

    @Test
    fun chainedRideWithoutOriginOverrideDoesNotFalseFlagPickupPinDoubtful() {
        // Caso real 19:17 / 19:35: em corrida (emCorrida=true), GPS no meio do trajeto esta a 2,1 km do embarque,
        // mas a 99 mede a busca (0,6 km) a partir do destino atual.
        val offer = makeOffer(pickupKm = 0.6, dropoffKm = 2.4, price = 8.80, hourly = 44.0)
        val v = TrafficCheck.judge(
            offer = offer,
            trafficMinutes = 10.0,
            config = baseCfg,
            pickupKm = 2.5,
            rideKm = 2.4,
            pickupStraightKm = 1.9,
            skipPickupPinCheck = true
        )
        assertFalse("Em corrida sem destino conhecido nao pode acusar embarque duvidoso", v.pickupPinDoubtful)
        assertTrue("Sem transito pesado deve passar: ${v.problems}", v.passes)
        assertEquals(0.6, v.realPickupKm!!, 0.001)
    }

    @Test
    fun chainedRideWithoutOriginStillChecksBlockedZoneOnRideLegAndHeavyTraffic() {
        val blocked = MapZone(
            id = 9L, name = "Comunidade", mode = ZoneMode.BLOCKED, shape = ZoneShape.POLYGON,
            points = listOf(-22.850 to -43.260, -22.850 to -43.255, -22.855 to -43.255, -22.855 to -43.260)
        )
        val cfgBlocked = baseCfg.copy(zonesEnabled = true, mapZones = listOf(blocked))
        val offer = makeOffer(pickupKm = 0.5, dropoffKm = 2.0, price = 7.00, hourly = 35.0)
        val rideCrossingBlocked = listOf(-22.848 to -43.257, -22.852 to -43.257, -22.857 to -43.257)
        val v = TrafficCheck.judge(
            offer = offer,
            trafficMinutes = 10.0,
            config = cfgBlocked,
            pickupKm = 2.8,
            rideKm = 2.0,
            pickupStraightKm = 2.0,
            pickupPath = listOf(-22.840 to -43.270, -22.848 to -43.257),
            ridePath = rideCrossingBlocked,
            skipPickupPinCheck = true
        )
        assertFalse(v.pickupPinDoubtful)
        assertFalse("Mesmo com skipPickupPinCheck, a perna da viagem cruzando area proibida deve ser barrada", v.passes)
        assertTrue(v.problems.any { it.contains("Comunidade") || it.contains("corta") })
    }

    // ---- BUG 2 & BUG 3 ----

    @Test
    fun fullChainedShiftCapturesManualQueuedRideAfterBriefIdleFlashAndFavoritesCompletedRide() {
        val store = FakeStore()
        val logs = mutableListOf<String>()
        val tracker = RideLedgerTracker(store) { logs += it }
        val t0 = 1_764_875_400_000L // ~19:10

        // 1) Corrida #1 (#172 da Andressa): 19:10 Rua Engenheiro Arthur Moura -> UNIGAMA, R$ 11,80
        val ride1 = makeOffer(
            pickup = "Rua Engenheiro Arthur Moura, 180, Olaria",
            dropoff = "UNIGAMA, Avenida Teixeira de Castro, 70/72, Bonsucesso",
            price = 11.80, pickupKm = 0.8, dropoffKm = 3.1, hourly = 42.0, fp = "r1", rating = 4.98
        )
        tracker.onScreen(ride1, t0)
        tracker.onOfferEvaluated(ride1, "INSIDE_AREA", 0.5, t0)
        tracker.onAccepted(ride1, t0)
        tracker.onScreen(makeOffer(isOffer = false, isActive = true, allTexts = listOf("Finalizar corrida", "UNIGAMA")), t0 + 30_000L)
        assertEquals("UNIGAMA, Avenida Teixeira de Castro, 70/72, Bonsucesso", tracker.currentDropoffAddress("99"))

        // 2) 19:17 Durante a corrida #1, toca a oferta #2 (Av. Teixeira de Castro, 277 -> Rua Guatemala, 183, R$ 8,80).
        // Motorista aceita NO DEDO (sem auto-aceite, pois antes deu embarque duvidoso).
        val ride2 = makeOffer(
            pickup = "Avenida Teixeira de Castro, 277, Bonsucesso",
            dropoff = "Rua Guatemala, 183, Penha",
            price = 8.80, pickupKm = 0.6, dropoffKm = 3.2, hourly = 39.6, fp = "r2", rating = 4.91
        )
        tracker.onScreen(ride2, t0 + 7 * 60_000L)
        tracker.onOfferEvaluated(ride2, "INSIDE_AREA", 0.4, t0 + 7 * 60_000L)

        // 3) 19:20:47 Tela de AVALIACAO da Andressa -> fecha corrida #1
        val tRating1 = t0 + 10 * 60_000L + 47_000L
        tracker.onScreen(makeOffer(isOffer = false, isRating = true), tRating1)
        assertEquals(EarningsStore.STATUS_DONE, store.rows.getValue(1).status)

        // BUG 3 CHECK: ❤️ Favoritar na tela de avaliacao da Andressa DEVE trazer a corrida #1 (Arthur Moura -> UNIGAMA),
        // NUNCA a oferta das 19:17 (Teixeira de Castro -> Guatemala)!
        val fav = tracker.lastCompletedFavoriteCandidate("99", tRating1 + 1_000L)
        assertNotNull("Favorito da corrida concluida deve existir", fav)
        assertTrue("Esperado Arthur Moura, veio: ${fav!!.pickupAddress}", fav.pickupAddress.contains("Arthur Moura"))
        assertTrue("Esperado UNIGAMA, veio: ${fav.dropoffAddress}", fav.dropoffAddress.contains("UNIGAMA"))
        assertEquals("R$ 11,80", fav.priceText)

        // 4) 19:20:51 Pisca TELA_LIVRE por 4s (como aconteceu as 19:40:04 no log real!) antes da corrida da fila abrir!
        tracker.onScreen(makeOffer(isOffer = false, isIdle = true), tRating1 + 4_000L)

        // 5) 19:20:55 Abre EM_VIAGEM da corrida #2 aceita no dedo 3m55s antes!
        tracker.onScreen(
            makeOffer(
                isOffer = false,
                isActive = true,
                allTexts = listOf("Ir para o passageiro", "Avenida Teixeira de Castro, 277", "Cheguei")
            ),
            tRating1 + 8_000L
        )
        assertEquals("Corrida #2 aceita no dedo na fila DEVE ser registrada nos Ganhos!", 2, store.rows.size)
        assertEquals(8.80, store.rows.getValue(2).amount, 0.01)
        assertEquals(EarningsStore.SOURCE_MANUAL, store.rows.getValue(2).source)
        assertEquals("Rua Guatemala, 183, Penha", tracker.currentDropoffAddress("99"))

        // 6) Corrida #2 termina normalmente
        tracker.onScreen(makeOffer(isOffer = false, isRating = true), tRating1 + 7 * 60_000L)
        assertEquals(EarningsStore.STATUS_DONE, store.rows.getValue(2).status)
        val fav2 = tracker.lastCompletedFavoriteCandidate("99", tRating1 + 7 * 60_000L + 1_000L)
        assertTrue(fav2!!.dropoffAddress.contains("Rua Guatemala, 183"))
    }

    @Test
    fun rejectedOrOutsideMidTripOfferIsNeverRegisteredAsManualQueuedRide() {
        val store = FakeStore()
        val tracker = RideLedgerTracker(store) {}
        val t0 = 1_764_875_400_000L
        val r1 = makeOffer(pickup = "Rua A, 10", dropoff = "Rua B, 20", price = 10.0, fp = "r1")
        tracker.onScreen(r1, t0)
        tracker.onOfferEvaluated(r1, "INSIDE_AREA", 0.3, t0)
        tracker.onAccepted(r1, t0)
        tracker.onScreen(makeOffer(isOffer = false, isActive = true), t0 + 10_000L)

        val bad = makeOffer(pickup = "Rua Longe, 999", dropoff = "Rua Fora, 50", price = 5.0, fp = "bad")
        tracker.onScreen(bad, t0 + 180_000L)
        tracker.onOfferEvaluated(bad, "OUTSIDE_AREA", 0.5, t0 + 180_000L)
        tracker.onAutoRejected(bad, "Fora da área", t0 + 180_500L)

        tracker.onScreen(makeOffer(isOffer = false, isRating = true), t0 + 300_000L)
        tracker.onScreen(makeOffer(isOffer = false, isIdle = true), t0 + 304_000L)
        tracker.onScreen(makeOffer(isOffer = false, isActive = true, allTexts = listOf("Finalizar corrida")), t0 + 310_000L)
        assertEquals("Oferta recusada/fora da area nunca pode virar corrida manual", 1, store.rows.size)
    }

    @Test
    fun idleBuscandoScreenWithResidualRecordingBannerIsNotActiveRide() {
        // Caso real 18:17:45 e 19:21:10: tela Buscando da 99 mantendo o banner residual "A gravacao inicia perto do embarque >"
        val lines = listOf(
            "18:17",
            "Buscando",
            "A gravação inicia perto do embarque >",
            "99 Abastece",
            "TA 42% · TF 98%"
        ).map { it to null }
        val parsed = NineNineCaptureModule().parseOrderedLines(
            lines, null, 1080, 2400, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertNotNull(parsed)
        assertFalse("Tela Buscando com aviso residual de gravacao NAO e EM_VIAGEM", parsed!!.isInActiveRide)
        assertTrue("Deve ser reconhecida como TELA_LIVRE", parsed.isIdleHomeScreen)
    }

    // ---- BUG 4 ----

    @Test
    fun slashDualLot70Slash72ResolvesAsExactNumberAndAptSlashKeepsStreetNumber() {
        val unigama = AddressParser.parse("UNIGAMA - Centro Universitário Gama e Souza, Avenida Teixeira de Castro, 70/72, Bonsucesso")
        assertEquals("70", unigama.number)
        assertEquals(2, unigama.numberRangeSpan)
        assertEquals("teixeira castro", unigama.street?.core)
        assertEquals("bonsucesso", unigama.bairro)

        val awsHit72 = RemoteGeoHit(
            lat = -22.8615, lng = -43.2552,
            street = "Avenida Teixeira de Castro", number = "72",
            district = "Bonsucesso", subDistrict = null,
            locality = "Rio de Janeiro", region = "RJ", placeType = "PointAddress"
        )
        val prec = GeoCandidateRules.classifyRemote(awsHit72, unigama)
        assertEquals("Lote duplo 70/72 batendo com 72 na AWS deve ter precisao NUMBER (sem folga de 100m)", FixPrecision.NUMBER, prec)

        // Numero/apartamento ("50/102"): numero da rua = 50, span = 0
        val apt = AddressParser.parse("Rua Uranos, 50/102, Olaria")
        assertEquals("50", apt.number)
        assertEquals(0, apt.numberRangeSpan)

        // Faixa longa ("423-491"): continua NEIGHBOR por seguranca
        val wide = AddressParser.parse("Rua Uranos, 423-491, Olaria")
        assertEquals(68, wide.numberRangeSpan)
        val awsWide = RemoteGeoHit(
            lat = -22.845, lng = -43.265,
            street = "Rua Uranos", number = "457",
            district = "Olaria", subDistrict = null,
            locality = "Rio de Janeiro", region = "RJ", placeType = "PointAddress"
        )
        assertEquals(FixPrecision.NEIGHBOR, GeoCandidateRules.classifyRemote(awsWide, wide))
    }

    @Test
    fun ocrTypoAvernidaExtractsNumberFromDuplicatedStreet() {
        val parsed = AddressParser.parse("Avenida Guilherme Maxwel, 547 Avernida Guilherme Maxwel, 547, Bonsucesso")
        assertEquals("guilherme maxwel", parsed.street?.core)
        assertEquals("547", parsed.number)
    }

    @Test
    fun borderDepthRequires40mToOuterBorderKeeping24mUncertainAndBlocked25mSafe() {
        val zone = MapZone(
            id = 1L, name = "Zona 1", mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON,
            points = listOf(
                -22.8400 to -43.2650,
                -22.8400 to -43.2550,
                -22.8300 to -43.2550,
                -22.8300 to -43.2650
            )
        )
        val parts = AddressParser.parse("Rua Uranos, 991, Olaria")
        val touching = StreetEvidence(StreetKnowledge.TOUCHES, zone, "Rua Uranos")

        // ~45 m dentro da divisa sul (-22.8400 + 0.00041 deg ≈ 45.3 m) -> INSIDE!
        val at45m = LocationRules.decide(parts, touching, listOf(GeoFix(-22.83959, -43.2600, FixPrecision.NUMBER)), listOf(zone), emptyList())
        assertEquals("Numero exato a 45m por dentro deve aprovar", AreaVerdictKind.INSIDE, at45m.kind)

        // ~24 m dentro da divisa sul (borda externa real, sem zona vizinha) -> UNCERTAIN (regra A.1: 40 m)!
        val at24m = LocationRules.decide(parts, touching, listOf(GeoFix(-22.83978, -43.2600, FixPrecision.NUMBER)), listOf(zone), emptyList())
        assertEquals("Numero a 24m da borda externa deve ficar UNCERTAIN (40 m)", AreaVerdictKind.UNCERTAIN, at24m.kind)
    }

    // ---- BUG 5 ----

    @Test
    fun ownOverlayMarkersFilterDoubtfulAndBorderCardsFromOcr() {
        val markers = RideOfferParser.COMMON_OWN_OVERLAY_MARKERS
        assertTrue(markers.any { "embarque duvidoso no mapa: rota real 2,1 km".contains(it) })
        assertTrue(markers.any { "conferindo rota (3 pontos)".contains(it) })
        assertTrue(markers.any { "passarela ou endereco errado?".contains(it) })
        assertTrue(markers.any { "rua uranos (24 m por dentro)".contains(it) })
        assertTrue(markers.any { "rua x (18 m por fora)".contains(it) })
    }

    // ---- BOTAO CONFIRM / CONFIRMAR / CONTINUAR CONECTADO (log 04/12 L589, L943, L1098, L2244) ----

    @Test
    fun cancelScreenWithConfirmButtonClosesLedgerAsCancelledAndTriggersAutoClick() {
        // Caso real L943/L1098 (18:17:42 e 18:22:17): 99 mostra botao "Confirm" em ingles no rodape (Y=91%)
        val lines = listOf(
            "18:22" to null,
            "Passageiro cancelou. TF não afetada" to null,
            "Taxa de Deslocamento" to null,
            "+R$3,52" to null,
            "Política de cancelamento" to null,
            "Passageiro cancelou a corrida." to null,
            "Confirm" to null
        )
        val parsed = NineNineCaptureModule().parseOrderedLines(
            lines, null, 1220, 2712, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertNotNull(parsed)
        assertTrue("Deve manter isCancelledScreen=true para os Ganhos", parsed!!.isCancelledScreen)
        assertTrue("Deve ativar isContinuePrompt=true para clicar em Confirm", parsed.isContinuePrompt)
        assertFalse(parsed.isRideOffer)
        assertNotNull(parsed.continueTapPoint)

        // RideLedgerTracker DEVE fechar a corrida aberta como CANCELADA (nao engolir como CONTINUAR!)
        val store = FakeStore()
        val tracker = RideLedgerTracker(store) {}
        val r1 = makeOffer(price = 9.50, fp = "c1")
        tracker.onScreen(r1, 1000L)
        tracker.onOfferEvaluated(r1, "INSIDE_AREA", 0.3, 1000L)
        tracker.onAccepted(r1, 1000L)
        tracker.onScreen(makeOffer(isOffer = false, isActive = true), 15_000L)
        tracker.onScreen(parsed, 60_000L)
        assertEquals(EarningsStore.STATUS_CANCELLED, store.rows.getValue(1).status)
    }

    @Test
    fun cancelScreenWithContinuarConectadoTriggersCancelAndAutoClick() {
        // Caso real L589 (18:09:36): "Passageiro cancelou a corrida." + "Continuar conectado" + "Desconectar"
        val lines = listOf(
            "18:09" to null,
            "Passageiro cancelou a corrida." to null,
            "Continuar conectado" to null,
            "Desconectar" to null
        )
        val parsed = NineNineCaptureModule().parseOrderedLines(
            lines, null, 1220, 2712, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertNotNull(parsed)
        assertTrue(parsed!!.isCancelledScreen)
        assertTrue(parsed.isContinuePrompt)
        assertFalse(parsed.isRideOffer)
    }

    @Test
    fun availabilityPromptWithConfirmarAndDesconectarTriggersAutoClick() {
        val lines = listOf(
            "18:40" to null,
            "Confirme se ainda quer receber solicitações de corridas." to null,
            "Confirmar" to null,
            "Desconectar" to null
        )
        val parsed = NineNineCaptureModule().parseOrderedLines(
            lines, null, 1220, 2712, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertNotNull(parsed)
        assertTrue(parsed!!.isContinuePrompt)
        assertFalse(parsed.isRideOffer)
    }

    @Test
    fun unsafeConfirmScreensNeverAutoClickBlockListOrNegociaOrCancelReason() {
        // Caso real master_all_days.txt:L8579: bloquear passageiro TEM botao "Confirmar" — NUNCA clicar!
        val blockPassenger = listOf(
            "11:10" to null,
            "Adicionar passageiro à lista de bloqueio" to null,
            "Confirmar" to null,
            "Cancelar" to null
        )
        val pBlock = NineNineCaptureModule().parseOrderedLines(
            blockPassenger, null, 1220, 2712, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertFalse("NUNCA auto-clicar Confirmar em lista de bloqueio!", pBlock?.isContinuePrompt == true)

        // Tela "Sua oferta / Confirmar oferta" da Negocia — NUNCA virar isContinuePrompt!
        val negocia = listOf(
            "Sua oferta" to null,
            "R$ 15,00" to null,
            "Confirmar oferta" to null
        )
        val pNeg = NineNineCaptureModule().parseOrderedLines(
            negocia, null, 1220, 2712, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertFalse("NUNCA auto-clicar Confirmar oferta como ContinuePrompt!", pNeg?.isContinuePrompt == true)
    }
}
