package com.ligeirinho.filtrocorridas

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.driver.NineNineCaptureModule
import com.ligeirinho.filtrocorridas.driver.UberCaptureModule
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.engine.RideOfferParser
import com.ligeirinho.filtrocorridas.engine.TrafficCheck
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes unitarios dos itens 2, 3, 4 e 5 da auditoria de 12/12/2026:
 * - Item 2: falso CANCELADA em piscar de 1s ("3 0% de Taxa99 semanal" + debounce TELA_LIVRE em corrida confirmada)
 * - Item 3: auto-recusa travando no botao flutuante do XRecorder em 1127x1193 no lugar do X no topo
 * - Item 4: OCR de preco com pontuacao dupla ("R$7,.1O 1,4x" -> R$ 7,10 em vez de R$ 7,00)
 * - Item 5: Uber "Est. de R$147/km" (virgula perdida -> R$ 1,47/km) e limites 0.30..30.0
 */
class ParserAndLedgerAuditDec12Test {

    private class FakeLedgerStore : LedgerStore {
        private var nextId = 1L
        val rows = LinkedHashMap<Long, EarningsStore.Entry>()

        override fun insert(entry: EarningsStore.Entry): Long {
            val id = nextId++
            rows[id] = entry.copy(id = id)
            return id
        }

        override fun setStatus(id: Long, status: String): Boolean {
            val cur = rows[id] ?: return false
            rows[id] = cur.copy(status = status)
            return true
        }

        override fun setMinutes(id: Long, minutes: Double): Boolean {
            val cur = rows[id] ?: return false
            rows[id] = cur.copy(minutes = minutes)
            return true
        }

        override fun delete(id: Long): Boolean = rows.remove(id) != null

        override fun openRidesSince(sinceMs: Long): List<EarningsStore.Entry> =
            rows.values.filter { it.status == EarningsStore.STATUS_OPEN && it.ts >= sinceMs }

        override fun countOffer(ts: Long) = Unit
        override fun countAccepted(ts: Long) = Unit
        override fun countRejected(ts: Long, reasonKeys: List<String>) = Unit
        override fun addOnline(ts: Long, seconds: Long) = Unit
    }

    private fun box(left: Int, top: Int, right: Int, bottom: Int): Rect = Rect().apply {
        this.left = left
        this.top = top
        this.right = right
        this.bottom = bottom
    }

    private fun screenOffer(
        offer: Boolean = false,
        active: Boolean = false,
        idle: Boolean = false,
        rating: Boolean = false,
        pickup: String = "Rua Juvenal Galeno, 57, Olaria",
        dropoff: String = "Rua Paranapanema, 1106, Olaria",
        price: Double = 9.70,
        hourly: Double = 70.0,
        fp: String = "fp-358",
        texts: List<String> = emptyList()
    ): ParsedRideOffer = ParsedRideOffer(
        isRideOffer = offer,
        isContinuePrompt = false,
        isRatingScreen = rating,
        ratingPassengerName = null,
        isInActiveRide = active,
        hasRiskAreaBadge = false,
        allTexts = texts,
        pickupAddress = if (offer) pickup else null,
        dropoffAddress = if (offer) dropoff else null,
        ridePrice = if (offer) price else null,
        pickupDistanceKm = if (offer) 1.2 else null,
        dropoffDistanceKm = if (offer) 1.2 else null,
        totalDistanceKm = if (offer) 2.4 else null,
        pricePerKm = if (offer) price / 2.4 else null,
        hourlyRate = if (offer) hourly else null,
        passengerRating = if (offer) 4.99 else null,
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
        isCancelledScreen = false,
        isIdleHomeScreen = idle
    )

    // ---- Item 2A: "3 0% de Taxa99 semanal" em tela "Carregando." NAO pode virar TELA_LIVRE ----

    @Test
    fun item2_loadingOfferCardWithTaxa99SemanalIsNotIdleHomeScreen() {
        // Caso real 12/12 12:33:06 (#358): ao voltar do Ligeirinho para a 99, 1 frame mostrou "Carregando." + "3 0% de Taxa99 semanal"
        val loadingLines = listOf(
            "12:33" to box(40, 38, 180, 77),
            "X" to box(1100, 181, 1150, 219),
            "Moto" to box(80, 1212, 220, 1252),
            "Carregando." to box(450, 1328, 760, 1376),
            "R\$9,7" to box(80, 1326, 360, 1450),
            "O R\$4,15/km" to box(80, 1501, 360, 1549),
            "3 0% de Taxa99 semanal" to box(80, 1576, 560, 1624),
            "R\$O,95 Tarifa base dinâmica inc." to box(80, 1647, 740, 1697),
            "t 4,99 456 corridas" to box(80, 1787, 500, 1831),
            "Perfil Premiumn" to box(80, 1864, 420, 1912),
            "O3 min (1,2 km)" to box(80, 2003, 420, 2053),
            "Rua Juvenal Galeno, 57, Olaria" to box(80, 2067, 820, 2114),
            "O 3 min (1,2 km)" to box(80, 2158, 420, 2210),
            "Rua Paranapanema, 1106 , Olaria" to box(80, 2224, 820, 2271),
            "0Buscando" to box(450, 2361, 760, 2415)
        )
        val parsed = NineNineCaptureModule().parseOrderedLines(
            loadingLines, null, 1220, 2712, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertFalse(
            "Tela de transicao com '3 0% de Taxa99 semanal' e 'Carregando.' NAO pode virar TELA_LIVRE",
            parsed?.isIdleHomeScreen == true
        )

        // Mesmo quando o OCR le "Buscando" limpo no botao do card carregando, nao deve virar TELA_LIVRE
        val loadingWithCleanBuscando = loadingLines.dropLast(1) + ("Buscando" to box(450, 2361, 760, 2415))
        val parsed2 = NineNineCaptureModule().parseOrderedLines(
            loadingWithCleanBuscando, null, 1220, 2712, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertFalse(
            "Card da 99 em transicao com 'Buscando' no rodape NAO pode virar TELA_LIVRE",
            parsed2?.isIdleHomeScreen == true
        )
    }

    @Test
    fun item2_realHomeWithPacoteZeroTaxaStillDetectsIdleHome() {
        val homeLines = listOf(
            "11:10" to box(40, 49, 180, 76),
            "Próximo Pacote 0% de Taxa" to box(80, 1919, 760, 1963),
            "Conectar" to box(420, 2424, 800, 2495)
        )
        val parsed = NineNineCaptureModule().parseOrderedLines(
            homeLines, null, 1220, 2712, FilterConfig(), strictSingleApp = true, includeLifecycleStates = true
        )
        assertNotNull(parsed)
        assertTrue("Banner real 'Proximo Pacote 0% de Taxa' na home deve continuar sendo TELA_LIVRE", parsed!!.isIdleHomeScreen)
    }

    // ---- Item 2B: Debounce de TELA_LIVRE em corrida ja confirmada (#358) ----

    @Test
    fun item2_confirmedRideSurvives1sIdleFlickerAfterReturningFromOtherApp() {
        val store = FakeLedgerStore()
        val logs = mutableListOf<String>()
        val tracker = RideLedgerTracker(store) { logs += it }

        val t0 = 1_700_000_000_000L
        val offer = screenOffer(offer = true)
        tracker.onScreen(offer, t0)
        tracker.onOfferEvaluated(offer, "UNCERTAIN", 0.33, t0)
        tracker.onAccepted(offer, t0)
        // Confirmada EM_VIAGEM 4s depois (12:32:41)
        tracker.onScreen(screenOffer(active = true), t0 + 4_000L)
        assertEquals(EarningsStore.STATUS_OPEN, store.rows.getValue(1L).status)

        // 25s depois (12:33:06): 1 quadro isolado de TELA_LIVRE ao voltar do Ligeirinho -> NAO pode cancelar!
        tracker.onScreen(screenOffer(idle = true), t0 + 29_000L)
        assertEquals(
            "Piscar isolado de 1s em TELA_LIVRE nao pode cancelar corrida confirmada #358",
            EarningsStore.STATUS_OPEN,
            store.rows.getValue(1L).status
        )

        // 1s depois (12:33:07): volta EM_VIAGEM -> corrida permanece aberta e zera contador de TELA_LIVRE
        tracker.onScreen(screenOffer(active = true), t0 + 30_000L)
        assertEquals(EarningsStore.STATUS_OPEN, store.rows.getValue(1L).status)
        assertTrue(tracker.hasOpenRide("99"))
        assertFalse("Nao deve logar 'sem oferta lida nos ultimos 2 min'", logs.any { it.contains("sem oferta lida") })
    }

    @Test
    fun item2_confirmedRideStillClosesAfterSustainedIdleAndResetsAcrossIsolatedFlickers() {
        val store = FakeLedgerStore()
        val tracker = RideLedgerTracker(store) {}

        val t0 = 1_700_000_000_000L
        val offer = screenOffer(offer = true)
        tracker.onScreen(offer, t0)
        tracker.onOfferEvaluated(offer, "INSIDE_AREA", 0.33, t0)
        tracker.onAccepted(offer, t0)
        tracker.onScreen(screenOffer(active = true), t0 + 4_000L)

        // Piscar isolado em +25s e outro isolado 20s depois (+45s) -> intervalo >15s reinicia janela, continua OPEN
        tracker.onScreen(screenOffer(idle = true), t0 + 25_000L)
        tracker.onScreen(screenOffer(idle = true), t0 + 45_000L)
        assertEquals(EarningsStore.STATUS_OPEN, store.rows.getValue(1L).status)

        // TELA_LIVRE sustentada por >= 8s (+45s -> +53s) -> agora fecha como CANCELADA (sem iniciar viagem)
        tracker.onScreen(screenOffer(idle = true), t0 + 49_000L)
        assertEquals(EarningsStore.STATUS_OPEN, store.rows.getValue(1L).status)
        tracker.onScreen(screenOffer(idle = true), t0 + 53_500L)
        assertEquals(EarningsStore.STATUS_CANCELLED, store.rows.getValue(1L).status)
    }

    // ---- Item 3: Auto-recusa nao pode travar no botao flutuante do XRecorder em 1127x1193 ----

    @Test
    fun item3_normalOfferPrefersTopCloseButtonAndIgnoresMidScreenXRecorderBlob() {
        val w = 1220
        val h = 2712
        val topXBox = box(1095, 182, 1148, 226) // @Y7%[182..226]:"X" do log 09:30:24

        // Caso A: topCircleFound falhou no pixel scan, mas OCR leu "X" no topo e XRecorder formou bolha escura em 1127x1193
        val targetsWithOcrTop = RideOfferParser.selectRejectTargets(
            w = w,
            h = h,
            isGpsNavTopBar = false,
            naoAfetaBox = null,
            topCircleFound = null,
            midCircleFound = 1127f to 1193f,
            ocrTopCloseBox = topXBox,
            ocrMidCloseBox = null,
            effectiveCardTop = 1212f
        )
        assertEquals(1, targetsWithOcrTop.size)
        assertEquals(1121.5f, targetsWithOcrTop[0].first, 1.0f)
        assertEquals(204.0f, targetsWithOcrTop[0].second, 1.0f)

        // Caso B: nem topCircleFound nem OCR "X" no topo, mas sem GPS nav nem "Nao afeta" -> volta pro padrao do topo, NUNCA 1127x1193!
        val targetsFallbackTop = RideOfferParser.selectRejectTargets(
            w = w,
            h = h,
            isGpsNavTopBar = false,
            naoAfetaBox = null,
            topCircleFound = null,
            midCircleFound = 1127f to 1193f,
            ocrTopCloseBox = null,
            ocrMidCloseBox = null,
            effectiveCardTop = 1212f
        )
        assertEquals(1, targetsFallbackTop.size)
        assertTrue("Sem barra GPS, Y deve ficar no topo (<250), veio ${targetsFallbackTop[0].second}", targetsFallbackTop[0].second < 250f)
    }

    @Test
    fun item3_inRideGpsNavUsesValidMidButtonAboveCardAndRejectsBlobBelowCardTop() {
        val w = 1220
        val h = 2712

        // Com GPS nav no topo e bolha valida acima do card (cardTop=1180, X=1116x1080) -> usa 1116x1080
        val validMid = RideOfferParser.selectRejectTargets(
            w = w,
            h = h,
            isGpsNavTopBar = true,
            naoAfetaBox = null,
            topCircleFound = null,
            midCircleFound = 1116f to 1080f,
            effectiveCardTop = 1180f
        )
        assertEquals(1116f, validMid[0].first, 0.5f)
        assertEquals(1080f, validMid[0].second, 0.5f)

        // Com GPS nav no topo mas blob do XRecorder abaixo do topo do card (1193 > 1180) -> descarta blob e calcula acima do card!
        val invalidBelowCard = RideOfferParser.selectRejectTargets(
            w = w,
            h = h,
            isGpsNavTopBar = true,
            naoAfetaBox = null,
            topCircleFound = null,
            midCircleFound = 1127f to 1193f,
            effectiveCardTop = 1180f
        )
        assertTrue(
            "Blob abaixo do cardTop (1193) nao pode ser escolhido; esperado acima de 1180, veio ${invalidBelowCard[0].second}",
            invalidBelowCard[0].second < 1160f
        )
    }

    @Test
    fun item3_parseOrderedLinesUsesOcrTopRightXWhenBitmapIsNull() {
        // Caso real 09:30:24 com OCR "X" em @Y7%[182..226]
        val lines = listOf(
            "09:30" to box(40, 46, 170, 76),
            "X" to box(1095, 182, 1148, 226),
            "Moto" to box(80, 1212, 220, 1249),
            "R\$11.o0" to box(80, 1310, 420, 1447),
            "R\$1,67/km" to box(80, 1497, 360, 1546),
            "3 0% de Taxa99 semanal" to box(80, 1575, 560, 1619),
            "t 4,92 697 corridas" to box(80, 1782, 480, 1824),
            "5 min (1,8 km)" to box(80, 1995, 420, 2047),
            "Rua Pirangi, 324, Olaria" to box(80, 2056, 760, 2109),
            "9 min (4,7 km)" to box(80, 2152, 420, 2195),
            "Vila Jesuânia, 28, Inhaúma" to box(80, 2210, 760, 2261),
            "Aceitar" to box(460, 2354, 760, 2402)
        )
        val parsed = RideOfferParser.parseFromOrderedLines(
            sortedLines = lines,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            rejectHints = FilterConfig.DEFAULT_REJECT_HINTS,
            strictSingleApp = true
        )
        assertTrue(parsed.isRideOffer)
        assertNotNull(parsed.rejectTapPoint)
        assertEquals(1121.5f, parsed.rejectTapPoint!!.first, 1.0f)
        assertEquals(204.0f, parsed.rejectTapPoint!!.second, 1.0f)
    }

    // ---- Item 4: Preco com pontuacao dupla ("R$7,.1O 1,4x" -> R$ 7,10) ----

    @Test
    fun item4_fixCurrencyOcrAndParserHandleDoublePunctuationInFare() {
        assertEquals("R\$7,10 1,4x", RideOfferParser.fixCurrencyOcr("R\$7,.1O 1,4x"))
        assertEquals("R\$9,50", RideOfferParser.fixCurrencyOcr("R\$9.,5O"))
        assertEquals("R\$7,10 1,4x", RideOfferParser.fixCurrencyOcr("S7,.1O 1,4x"))
        assertEquals("carregando..ok", RideOfferParser.fixCurrencyOcr("carregando..ok"))

        // Caso real 12/12 09:30:37 (log L518): "R$7,.1O 1,4x" deve ler 7.10 e R$/km ~2.82 (nao 7.00 / 2.79)
        val lines = listOf(
            "X Não afeta a TA" to box(720, 178, 1150, 223),
            "Moto" to box(80, 1151, 220, 1193),
            "R\$7,.1O 1,4x" to box(80, 1273, 520, 1400),
            "R\$2,82/km" to box(80, 1435, 360, 1485),
            "3 0% de Taxa99 semanal" to box(80, 1520, 560, 1564),
            "4,96 +999 corridas" to box(80, 1728, 480, 1771),
            "5 min (1,8 km)" to box(80, 1943, 420, 1993),
            "STUDIO POWER FIT, Rua Paranapanema, 975 - Olaria" to box(80, 2006, 980, 2059),
            "2 min (713 m)" to box(80, 2158, 420, 2210),
            "Rua Eça de Queirós, 74, Penha" to box(80, 2224, 780, 2273),
            "Aceitar" to box(460, 2369, 760, 2412)
        )
        val parsed = RideOfferParser.parseFromOrderedLines(
            sortedLines = lines,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            rejectHints = FilterConfig.DEFAULT_REJECT_HINTS,
            strictSingleApp = true
        )
        assertTrue(parsed.isRideOffer)
        assertNotNull(parsed.ridePrice)
        assertEquals(7.10, parsed.ridePrice!!, 0.001)
        assertEquals(2.825, parsed.pricePerKm!!, 0.01)
    }

    // ---- Item 5: Uber "Est. de R$147/km" recupera 1.47/km e aplica limites 0.30..30.0 ----

    @Test
    fun item5_uberExtractEstimatedPerKmRecoversMissingDecimalAndEnforcesBounds() {
        val uber = UberCaptureModule()
        assertEquals(1.47, uber.extractEstimatedPerKm(listOf("Est. de R\$147/km"))!!, 0.001)
        assertEquals(1.47, uber.extractEstimatedPerKm(listOf("Est. de R\$1,47/km"))!!, 0.001)
        assertEquals(1.75, uber.extractEstimatedPerKm(listOf("Est. de R\$1,75/knm"))!!, 0.001)
        assertEquals(0.84, uber.extractEstimatedPerKm(listOf("Est. de R\$084/km"))!!, 0.001)
        assertEquals(12.50, uber.extractEstimatedPerKm(listOf("Est. de R\$1250/km"))!!, 0.001)
        assertNull("Lixo fora de 0.30..30.0 deve retornar null", uber.extractEstimatedPerKm(listOf("Est. de R\$9999/km")))
        assertNull("Valor < 0.30 deve retornar null", uber.extractEstimatedPerKm(listOf("Est. de R\$0,15/km")))
    }

    @Test
    fun item5_uberOfferWithMissingDecimalEstPerKmDoesNotTriggerFalseDivergence() {
        // Caso real 11/12 22:54:56 (log L1938): R$ 13,05 / 8,9 km = R$ 1,47/km, OCR leu "Est. de R$147/km"
        val lines = listOf(
            "Radar de Viagens" to box(80, 985, 520, 1032),
            "Moto" to box(80, 1175, 220, 1216),
            "R\$ 13,05" to box(80, 1267, 420, 1405),
            "Est. de R\$147/km" to box(80, 1439, 460, 1485),
            "4,88 (1338)" to box(80, 1528, 360, 1576),
            "Verificado" to box(420, 1533, 680, 1568),
            "10 min (5.3 km)" to box(80, 1795, 460, 1871),
            "R. Arquimedes Memória, Vila da Penha, Rio de Janeiro" to box(80, 1891, 980, 1935),
            "7 minutos (3.6 km)" to box(80, 2024, 520, 2101),
            "Rua Cordovil, 1142, Parada de Lucas, Rio de Janeiro" to box(80, 2122, 980, 2163),
            "Tenho interesse" to box(380, 2346, 840, 2389)
        )
        val parsed = UberCaptureModule().tryParseOrderedLinesWithBounds(
            orderedLines = lines,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            windowBounds = null,
            strictSingleApp = true
        )
        assertNotNull(parsed)
        assertTrue(parsed!!.isRideOffer)
        assertEquals(13.05, parsed.ridePrice!!, 0.001)
        assertEquals(1.47, parsed.cardPricePerKm!!, 0.001)
        assertFalse(
            "Com R\$147/km recuperado para R\$1,47/km, NAO pode disparar divergencia falsa de R\$/km",
            TrafficCheck.hasDivergentPricePerKm(parsed)
        )
    }

    // ---- Street Fix B: Janela de 15 min para corrida da fila aceita durante corrida ativa (12/12 17:24:59 -> 17:28:35) ----

    @Test
    fun streetFixB_queuedOfferManuallyAcceptedDuringRideRegistersAfter3m35sAndUpTo15Min() {
        val store = FakeLedgerStore()
        val logs = mutableListOf<String>()
        val tracker = RideLedgerTracker(store) { logs += it }

        val tStart375 = 1_797_106_800_000L // 17:20:00
        // 1) Corrida #375 em andamento
        val ride375 = screenOffer(
            offer = true,
            pickup = "CADS, Rua Comte. Vergueiro da Cruz, 315 - Olaria",
            dropoff = "Rua Leopoldina Rego, 697, Penha",
            price = 8.40,
            hourly = 48.0,
            fp = "ride-375"
        )
        tracker.onScreen(ride375, tStart375)
        tracker.onOfferEvaluated(ride375, "INSIDE_AREA", 0.35, tStart375)
        tracker.onAccepted(ride375, tStart375)
        tracker.onScreen(screenOffer(active = true, texts = listOf("Finalizar corrida")), tStart375 + 2_000L)
        assertEquals(1, store.rows.size)

        // 2) 17:24:59: Oferta encadeada (R$ 7,10, Rua Honório Bicalho, 26) toca durante a #375 e o motorista aceita manualmente
        val tQueuedOffer = tStart375 + 4 * 60_000L + 59_000L // 17:24:59
        val queuedOffer = screenOffer(
            offer = true,
            pickup = "Avenida Prof. Plínio Bastos, 640 - Olaria",
            dropoff = "Estação do Faz de Conta - Unidade 1, Rua Honório Bicalho, 26",
            price = 7.10,
            hourly = 53.0,
            fp = "queued-honorio-710"
        )
        tracker.onScreen(queuedOffer, tQueuedOffer)
        tracker.onOfferEvaluated(queuedOffer, "INSIDE_AREA", 0.30, tQueuedOffer)
        // Motorista aceita no dedo -> volta para EM_VIAGEM da #375
        tracker.onScreen(screenOffer(active = true, texts = listOf("Finalizar corrida")), tQueuedOffer + 8_000L)

        // 3) 17:28:23: #375 termina na tela de avaliacao
        val tRating375 = tQueuedOffer + 3 * 60_000L + 24_000L // 17:28:23
        tracker.onScreen(screenOffer(rating = true), tRating375)
        assertEquals(EarningsStore.STATUS_DONE, store.rows.getValue(1L).status)

        // 4) 17:28:29: piscar rapido em TELA_LIVRE antes da fila assumir
        tracker.onScreen(screenOffer(idle = true), tRating375 + 6_000L)

        // 5) 17:28:35 (3m36s depois da oferta 17:24:59): EM_VIAGEM sem o nome da rua na tela -> DEVE registrar a corrida da fila!
        val tQueuedStart = tQueuedOffer + 3 * 60_000L + 36_000L // 17:28:35
        tracker.onScreen(
            screenOffer(active = true, texts = listOf("1 min 241 m", "Chegue antes de 17:34")),
            tQueuedStart
        )
        assertEquals("Corrida da fila aceita 3m36s antes DEVE ser registrada nos [GANHOS]", 2, store.rows.size)
        val registered = store.rows.getValue(2L)
        assertEquals(7.10, registered.amount, 0.001)
        assertEquals(EarningsStore.SOURCE_MANUAL, registered.source)
        assertEquals(EarningsStore.STATUS_OPEN, registered.status)
        assertTrue(registered.dropoff.contains("Honório Bicalho"))
        assertFalse(
            "Nao pode logar 'sem oferta lida nos ultimos 2 min' para oferta valida da fila",
            logs.any { it.contains("sem oferta lida") }
        )

        // 6) Mesmo com abreviacao 'Prof.' na tela (caso real 17:28:35) ou ate 14 min depois, tambem vincula corretamente
        val store14m = FakeLedgerStore()
        val tracker14m = RideLedgerTracker(store14m) {}
        tracker14m.onScreen(ride375, tStart375)
        tracker14m.onOfferEvaluated(ride375, "INSIDE_AREA", 0.35, tStart375)
        tracker14m.onAccepted(ride375, tStart375)
        tracker14m.onScreen(screenOffer(active = true), tStart375 + 2_000L)
        tracker14m.onScreen(queuedOffer, tQueuedOffer)
        tracker14m.onOfferEvaluated(queuedOffer, "INSIDE_AREA", 0.30, tQueuedOffer)
        tracker14m.onScreen(screenOffer(active = true), tQueuedOffer + 5_000L)
        tracker14m.onScreen(screenOffer(rating = true), tQueuedOffer + 14 * 60_000L)
        tracker14m.onScreen(
            screenOffer(active = true, texts = listOf("Avenida Prof. Plínio Bastos, 640 - Olaria, Rio de")),
            tQueuedOffer + 14 * 60_000L + 10_000L
        )
        assertEquals("Oferta da fila dentro da janela de 15 min (14m10s) DEVE registrar", 2, store14m.rows.size)
        assertEquals(7.10, store14m.rows.getValue(2L).amount, 0.001)
    }

    @Test
    fun streetFixB_idleUnqueuedStaleOfferAndExpired16MinQueuedOfferAreNotBound() {
        val t0 = 1_797_106_800_000L

        // Caso A: oferta ociosa (NAO tocada durante corrida ativa) de 4 min atras -> continua bloqueada (> 3 min)
        val idleStore = FakeLedgerStore()
        val idleTracker = RideLedgerTracker(idleStore) {}
        val staleIdleOffer = screenOffer(
            offer = true,
            pickup = "Rua Uranos, 945, Ramos",
            dropoff = "Avenida Nova York, 115, Bonsucesso",
            price = 6.10,
            fp = "idle-4m"
        )
        idleTracker.onScreen(staleIdleOffer, t0)
        idleTracker.onOfferEvaluated(staleIdleOffer, "INSIDE_AREA", 0.30, t0)
        idleTracker.onScreen(screenOffer(idle = true), t0 + 10_000L)
        idleTracker.onScreen(
            screenOffer(active = true, texts = listOf("Rua Uranos, 945, Ramos")),
            t0 + 4 * 60_000L
        )
        assertEquals("Oferta ociosa fora de corrida (> 3 min) NAO pode ser vinculada", 0, idleStore.rows.size)

        // Caso B: oferta da fila com > 15 min (16 min) -> expira e nao vincula
        val expStore = FakeLedgerStore()
        val expTracker = RideLedgerTracker(expStore) {}
        val activeRide = screenOffer(offer = true, fp = "r-active")
        expTracker.onScreen(activeRide, t0)
        expTracker.onOfferEvaluated(activeRide, "INSIDE_AREA", 0.30, t0)
        expTracker.onAccepted(activeRide, t0)
        expTracker.onScreen(screenOffer(active = true), t0 + 2_000L)

        val oldQueued = screenOffer(
            offer = true,
            pickup = "Avenida Prof. Plínio Bastos, 640 - Olaria",
            dropoff = "Rua Honório Bicalho, 26",
            price = 7.10,
            fp = "queued-16m"
        )
        expTracker.onScreen(oldQueued, t0 + 60_000L)
        expTracker.onOfferEvaluated(oldQueued, "INSIDE_AREA", 0.30, t0 + 60_000L)
        expTracker.onScreen(screenOffer(active = true), t0 + 65_000L)
        expTracker.onScreen(screenOffer(rating = true), t0 + 17 * 60_000L)
        expTracker.onScreen(screenOffer(active = true, texts = listOf("1 min 241 m")), t0 + 17 * 60_000L + 5_000L)
        assertEquals("Oferta da fila > 15 min (16m05s) NAO pode ser vinculada", 1, expStore.rows.size)
    }

    @Test
    fun frame190615_nineNineOfferWithOwnOverlayAboveMustStillParseAsOffer() {
        // Frame real 13/12 19:06:15 [RAIO-X OCR-NAO-CASADO] (screen 1220x2712, modo DUPLO_SIMULTANEO, prefer=99)
        val lines190615 = listOf(
            "Vo 56,l" to box(80, 41, 300, 76),
            "19:06 O" to box(40, 45, 220, 78),
            "& 99" to box(240, 45, 360, 77),
            "(VOCÊ DECIDE" to box(720, 172, 1020, 207),
            "99 Entre zonas → CASA" to box(80, 178, 650, 214),
            "s47,09i" to box(640, 256, 1000, 360),
            "RS 7,50" to box(80, 266, 400, 343),
            "R$" to box(560, 293, 630, 331),
            "v 2,38/km" to box(80, 372, 300, 413),
            "v0,4 km" to box(640, 372, 860, 412),
            "3,2 km" to box(360, 376, 580, 413),
            "R$/km" to box(80, 415, 300, 445),
            "Total" to box(360, 420, 560, 443),
            "Embarque" to box(640, 420, 880, 450),
            "Nota" to box(920, 420, 1080, 443),
            "Lucro R$ 7,08" to box(80, 475, 480, 511),
            "B R$ 0,42 de gasolina" to box(520, 477, 1040, 513),
            "Trajeto real ok: 3,2 km reais" to box(80, 551, 900, 590),
            "V Emb: Bar da Banda de Olaria, Quadra do igpc de ol." to box(80, 611, 1100, 652),
            "Dest: Quadra da Imperatriz, Rua Professor Lacé, 235" to box(80, 679, 1100, 714),
            "MAF" to box(400, 886, 520, 934),
            "Moto" to box(80, 1093, 240, 1132),
            "R$7,50" to box(80, 1218, 420, 1340),
            "41,5x" to box(450, 1272, 620, 1330),
            "R$2,52/km" to box(80, 1382, 340, 1433),
            "3 0% de Taxa99 semanal" to box(80, 1461, 620, 1505),
            "R$0,85 Tarifa base dinâmica inc." to box(80, 1532, 760, 1582),
            "t 4,94 617 corridas" to box(80, 1669, 540, 1712),
            "V CPFe Cartão verif." to box(80, 1749, 560, 1793),
            "2 min (408 m)" to box(120, 1883, 460, 1936),
            "Bar da Banda de Olaria, Quadra do iapc de" to box(120, 1951, 1080, 1997),
            "olaria" to box(120, 2010, 320, 2049),
            "5 min (2,6 km)" to box(120, 2101, 460, 2150),
            "Quadra da Imperatriz, Rua Professor Lacé," to box(120, 2165, 1080, 2211),
            "235 - Ramos" to box(120, 2224, 420, 2265),
            "Aceitar" to box(480, 2370, 740, 2412),
            "<" to box(220, 2622, 280, 2666)
        )
        val dualCfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true)

        val parsedWithoutRange = AppCaptureRouter.parseOrderedLines(
            orderedLines = lines190615,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            config = dualCfg,
            preferredAppSource = "99",
            uberWindowBounds = null,
            ownBannerRange = null
        )
        assertNotNull("Frame 19:06:15 sem ownBannerRange deve casar como oferta 99", parsedWithoutRange)
        assertTrue("Frame 19:06:15 sem ownBannerRange: isRideOffer", parsedWithoutRange!!.isRideOffer)
        assertEquals("99", parsedWithoutRange.appSource)
        assertEquals(7.50, parsedWithoutRange.ridePrice!!, 0.001)
        assertEquals(3.008, parsedWithoutRange.totalDistanceKm!!, 0.02)

        val parsedWithRange = AppCaptureRouter.parseOrderedLines(
            orderedLines = lines190615,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            config = dualCfg,
            preferredAppSource = "99",
            uberWindowBounds = null,
            ownBannerRange = 150..740
        )
        assertNotNull("Frame 19:06:15 com ownBannerRange deve casar como oferta 99", parsedWithRange)
        assertTrue("Frame 19:06:15 com ownBannerRange: isRideOffer", parsedWithRange!!.isRideOffer)
        assertEquals("99", parsedWithRange.appSource)
        assertEquals(7.50, parsedWithRange.ridePrice!!, 0.001)

        // Causa raiz exata do OCR [NAO-RECONHECIDO] em 19:06:15: durante a animacao de varredura do card,
        // um ownBannerRange inflado para a tela inteira (125..2737) descartava todo o card da 99 -> null.
        val blownUpRange = 125..2737
        val parsedWithBlownUpRaw = AppCaptureRouter.parseOrderedLines(
            orderedLines = lines190615,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            config = dualCfg,
            preferredAppSource = "99",
            uberWindowBounds = null,
            ownBannerRange = blownUpRange
        )
        assertNull("Sem sanitizacao, ownBannerRange inflado (125..2737) reproduz o descarte null de 19:06:15", parsedWithBlownUpRaw)

        // Com sanitizeOwnBannerRange (v3.53), o card da 99 em Y41%..Y88% e preservado integralmente!
        val sanitizedRange = UberAccessibilityService.sanitizeOwnBannerRange(blownUpRange, 2712)
        val parsedWithSanitizedRange = AppCaptureRouter.parseOrderedLines(
            orderedLines = lines190615,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            config = dualCfg,
            preferredAppSource = "99",
            uberWindowBounds = null,
            ownBannerRange = sanitizedRange
        )
        assertNotNull("Com ownBannerRange sanitizado, frame 19:06:15 deve casar normalmente como oferta 99", parsedWithSanitizedRange)
        assertTrue(parsedWithSanitizedRange!!.isRideOffer)
        assertEquals("99", parsedWithSanitizedRange.appSource)
        assertEquals(7.50, parsedWithSanitizedRange.ridePrice!!, 0.001)
        assertEquals(3.008, parsedWithSanitizedRange.totalDistanceKm!!, 0.02)
    }

    @Test
    fun frame110141_nineNineOfferWithOwnOverlayAndSanitizedBannerRangeParsesCleanly() {
        // Frame real 13/12 11:01:41 [RAIO-X OCR-NAO-CASADO] (screen 1220x2712, modo DUPLO_SIMULTANEO, prefer=99)
        val lines110141 = listOf(
            "11:01" to box(40, 49, 180, 76),
            "(VOCÊ DECIDE" to box(720, 174, 1020, 208),
            "99 Entre zonas → BON." to box(80, 178, 660, 217),
            "RS 5,50" to box(80, 267, 380, 344),
            "v 1,5 km" to box(640, 369, 860, 412),
            "v 1,51/km" to box(80, 372, 300, 413),
            "3,6 km" to box(360, 376, 580, 413),
            "8 R$ 0,50 de gasolina" to box(520, 476, 1040, 514),
            "Ğ Lucro R$ 5,00" to box(80, 476, 480, 513),
            "Trajeto real ok: 3,6 km reais" to box(80, 551, 900, 589),
            "v Emb: Hospital Balbino: Pronto Atendimento, Emergê." to box(80, 611, 1100, 651),
            "v Dest: Dona Quitanda Restaurante e Pizzaria, Rua Car." to box(80, 676, 1100, 715),
            "MARÉ" to box(400, 820, 580, 874),
            "COMPLEXO DO" to box(300, 989, 640, 1034),
            "Moto" to box(80, 1093, 240, 1132),
            "R$5,50 1,1x" to box(80, 1216, 480, 1352),
            "R$1,52/km" to box(80, 1382, 340, 1432),
            "3 0% de Taxa99 semanal" to box(80, 1461, 620, 1505),
            "9 R$0,85 Tarifa base dinâmica incl." to box(80, 1535, 760, 1582),
            "t 4,97 592 corridas" to box(80, 1669, 540, 1712),
            "OPerfil Premium" to box(80, 1746, 520, 1794),
            "4 min (1,5 km)" to box(120, 1883, 460, 1936),
            "Hospital Balbino: Pronto Atendimento," to box(120, 1947, 1080, 1998),
            "Emergência, Pronto Socorro" to box(120, 2012, 820, 2059),
            "3 min (2,1 km)" to box(120, 2096, 460, 2155),
            "Dona Quitanda Restaurante e Pizzaria, Rua" to box(120, 2165, 1080, 2209),
            "Cardoso de Morais, 364 - Bonsucesso" to box(120, 2224, 980, 2268),
            "Aceitar" to box(480, 2370, 740, 2412)
        )
        val dualCfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true)
        val sanitizedRange = UberAccessibilityService.sanitizeOwnBannerRange(125..2737, 2712)
        val parsed = AppCaptureRouter.parseOrderedLines(
            orderedLines = lines110141,
            bitmap = null,
            screenWidth = 1220,
            screenHeight = 2712,
            config = dualCfg,
            preferredAppSource = "99",
            uberWindowBounds = null,
            ownBannerRange = sanitizedRange
        )
        assertNotNull("Frame 11:01:41 com ownBannerRange sanitizado deve casar como oferta 99", parsed)
        assertTrue(parsed!!.isRideOffer)
        assertEquals("99", parsed.appSource)
        assertEquals(5.50, parsed.ridePrice!!, 0.001)
        assertEquals(3.6, parsed.totalDistanceKm!!, 0.02)
    }
}
