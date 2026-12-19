package com.ligeirinho.filtrocorridas

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoCandidateRules
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regressao completa dos casos reais do log USB de 02/12/2026 (Moto G86 5G, v3.40 -> v3.41):
 * - Falsos positivos de OCR [UBER] dentro da 99 (card superior 07:41, avaliacao 08:28, Central de ganhos 15:01/20:04)
 * - Vazamento do proprio card do Ligeirinho na oferta seguinte (10:49:16 "V Nota 4,86" vs 4,58 real e "K$5,00")
 * - KM/minutos corrompidos pelo OCR ("73 km" -> 7,3 km, "43 km" -> 4,3 km, "(5.5 km 9 Área", "(2,3 kmn)", "92 min (731 m)")
 * - Enderecos truncados/sujos ("OÁrea de risco", "LojaD", "Loja 101", "Avenida, Rua...", "11(R. Tailândia", "Bonsucess0",
 *   "Irnhaúma", "TV. Jorge Guimarāães", "Rua Sro. Silva Nunes")
 * - Corridas fantasmas #138 (17:40:31) e #150 (19:26:50) no RideLedgerTracker e falsos EM_VIAGEM pos-corrida (07:40:10, 09:08:16)
 */
class LogFixesDec02Test {

    private val dualCfg = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true)

    private fun box(top: Int, bottom: Int) = Rect().apply {
        left = 0; right = 1220; this.top = top; this.bottom = bottom
    }

    @Test
    fun topHalfNineNineMotoCard0741IsParsedAs99NotUber() {
        val lines = listOf(
            "Moto" to box(116, 160),
            "RS5,00 11x" to box(251, 379),
            "A R$1,36/km" to box(423, 468),
            "0% de Taxa99 semanal" to box(504, 554),
            "S R$0,74 Tarifa base dinâmica incl." to box(581, 632),
            "5,00 47 corridas" to box(720, 769),
            "Perfil Premium" to box(806, 850),
            "O5 min (1,9 km)" to box(953, 1003),
            "Estação de Trem Ramos, Rua Uranos, Ramos," to box(1014, 1067),
            "Rio de Janeiro" to box(1082, 1123),
            "4 min (1,8 km)" to box(1177, 1229),
            "Rua Maria da Glória, 324, Ramos" to box(1245, 1292),
            "Aceitar" to box(1400, 1443)
        )
        val parsed = AppCaptureRouter.parseOrderedLines(lines, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertNotNull(parsed)
        assertEquals("99", parsed!!.appSource)
        assertTrue(parsed.isRideOffer)
        assertEquals(5.00, parsed.ridePrice!!, 0.01)
        assertEquals(5.00, parsed.passengerRating!!, 0.01)
        assertEquals(3.7, parsed.totalDistanceKm!!, 0.05)
    }

    @Test
    fun nineNineNegativeRatingAndCentralDeGanhosNeverTriggerFakeUberOffer() {
        // 08:28:31: "Postura incorreta na moto" + "Confirmar"
        val badRating = listOf(
            "\"A corrida foi péssima\"" to box(928, 984),
            "Postura incorreta na moto" to box(1593, 1622),
            "Adicionar passageiro à lista de bloqueio" to box(2086, 2142),
            "Confirmar" to box(2417, 2461)
        )
        val p1 = AppCaptureRouter.parseOrderedLines(badRating, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertTrue(p1 == null || !p1.isRideOffer)

        // 15:01:31: "Central de ganhos" + "DiDi Elite Moto" + "R$118,81"
        val earningsCenter = listOf(
            "Central de ganhos" to box(179, 229),
            "0% de Taxa99" to box(394, 429),
            "Ganhos do dia (02 de dez)" to box(667, 708),
            "R$118,81" to box(753, 873),
            "99Abastece (Veja mais)" to box(1243, 1287),
            "DiDi Elite Moto" to box(1685, 1726),
            "Conta99" to box(2471, 2506)
        )
        val p2 = AppCaptureRouter.parseOrderedLines(earningsCenter, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertTrue(p2 == null || !p2.isRideOffer)
    }

    @Test
    fun ownOverlayChecklistDoesNotOverridePassengerRatingOrBlockKDollarPrice1049() {
        val lines = listOf(
            "Fora dos critérios 99" to box(375, 422),
            "RECUSANDO" to box(387, 411),
            "X R$26,47/h líg. (mín 30) X R$1,28/km (mín 1,30)" to box(768, 811),
            "V Nota 4,86 V Emb 1,1km" to box(817, 872),
            "X Embarque: Rua Jorge Martins (830 m fora da" to box(902, 945),
            "área)" to box(957, 998),
            "K$5,00" to box(1261, 1400),
            "R$1,17/km" to box(1443, 1491),
            "0% de Taxa99 semanal" to box(1521, 1564),
            "4,58 261 corridas" to box(1728, 1772),
            "6 min (2,1 km)" to box(1946, 1995),
            "CMS José Paranhos Fontenelle, Rua" to box(2010, 2054),
            "Leopoldina Rego, 700 - Olaria" to box(2062, 2121),
            "5 min (2,2 km)" to box(2160, 2206),
            "Rua Betânia, 44, Olaria" to box(2219, 2267),
            "Aceitar" to box(2370, 2412)
        )
        val parsed = AppCaptureRouter.parseOrderedLines(lines, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertNotNull(parsed)
        assertTrue(parsed!!.isRideOffer)
        assertEquals(5.00, parsed.ridePrice!!, 0.01)
        assertEquals(4.58, parsed.passengerRating!!, 0.01)
        assertEquals(4.3, parsed.totalDistanceKm!!, 0.05)
    }

    @Test
    fun corruptedKmMissingParenKmnAndGluedPin9MinutesAreRecovered() {
        // 07:46:00 ("14 min (73 km)" -> 7.3 km) & 07:37:37 ("6 min (2,3 kmn)")
        val offer73 = listOf(
            "Moto" to box(1200, 1240),
            "R$17,40" to box(1330, 1450),
            "0% de Taxa99 semanal" to box(1570, 1620),
            "4,92 200 corridas" to box(1780, 1830),
            "6 min (2,3 kmn) Área de risco" to box(2000, 2050),
            "Rua João Rêgo, 39, Olaria" to box(2070, 2115),
            "14 min (73 km)" to box(2155, 2205),
            "Rua Pereira Lopes, 202, Benfica" to box(2220, 2270),
            "Aceitar" to box(2370, 2412)
        )
        val p1 = AppCaptureRouter.parseOrderedLines(offer73, null, 1220, 2712, dualCfg, preferredAppSource = "99")!!
        assertEquals(2.3, p1.pickupDistanceKm!!, 0.02)
        assertEquals(7.3, p1.dropoffDistanceKm!!, 0.02)
        assertEquals(9.6, p1.totalDistanceKm!!, 0.05)

        // 07:40:58 ("11 min (5.5 km 9 Área de risco") + 16:59:47 ("92 min (731 m)OArea de risco") + "OÁrea de risco Rua..."
        val offerUnclosed = listOf(
            "Moto" to box(1200, 1240),
            "R$13,60" to box(1330, 1450),
            "0% de Taxa99 semanal" to box(1570, 1620),
            "4,89 150 corridas" to box(1780, 1830),
            "11 min (5.5 km 9 Área de risco" to box(2000, 2050),
            "OÁrea de risco Rua Tambaú, 146, Ramos" to box(2070, 2115),
            "92 min (731 m)OArea de risco" to box(2155, 2205),
            "Rua João Romariz, 342, Ramos" to box(2220, 2270),
            "Aceitar" to box(2370, 2412)
        )
        val p2 = AppCaptureRouter.parseOrderedLines(offerUnclosed, null, 1220, 2712, dualCfg, preferredAppSource = "99")!!
        assertTrue(p2.hasRiskAreaBadge)
        assertEquals(5.5, p2.pickupDistanceKm!!, 0.02)
        assertEquals(0.731, p2.dropoffDistanceKm!!, 0.01)
        assertEquals(2.0, p2.dropoffMinutes!!, 0.01)
        assertEquals("Rua Tambaú, 146, Ramos", p2.pickupAddress)
    }

    @Test
    fun addressOcrGlitchesComplementsAndAwsClassificationAreResolved() {
        // 19:03:45: "LojaD" sem espaco nao vira bairro, e "Supermarket Bonsucesso" comprova o bairro Bonsucesso no hit da rua!
        val a1 = AddressParser.parse("Supermarket Bonsucesso, Avenida Teixeira de Castro, 10 - LojaD")
        assertEquals("10", a1.number)
        assertNull(a1.bairro)
        val hit10 = RemoteGeoHit(-22.862, -43.253, "Avenida Teixeira de Castro", "10", "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointAddress")
        val fixes10 = GeoCandidateRules.classifyRemoteBatch(listOf(hit10), a1, restrictToRj = true, pickupHint = null, dropoffHint = null)
        assertEquals(1, fixes10.size)
        assertEquals(FixPrecision.NUMBER, fixes10.first().precision)
        assertFalse(fixes10.first().rejectOnly)

        // 07:43:10 ("Caçula Bonsucesso - Papelaria, Bazar") & 18:14:14 ("Hospital Balbino: Pronto Atendimento...") & 19:38:19 ("Pr. Clomir...")
        val cacula = AddressParser.parse("Caçula Bonsucesso - Papelaria, Bazar")
        assertEquals("Caçula Bonsucesso", cacula.poi)
        assertNull(cacula.bairro)

        val balbino = AddressParser.parse("Hospital Balbino: Pronto Atendimento, Emergência, Pronto Socorro")
        assertEquals("Hospital Balbino", balbino.poi)
        assertNull(balbino.bairro)

        val praca = AddressParser.parse("Cf Klebel de Oliveira Rocha, Pr. Clomir Teles Cerbino")
        assertEquals("praca", praca.street?.type)
        assertEquals("clomir teles cerbino", praca.street?.core)

        // 19:18:20: "Cultura lnglesa Bonsucesso, Loja 101" -> POI com bairro explicito no nome filtra filial do Centro
        val a2 = AddressParser.parse("Cultura lnglesa Bonsucesso, Loja 101")
        assertEquals("Cultura Inglesa Bonsucesso", a2.poi)
        assertNull(a2.bairro)
        val poiHits = listOf(
            RemoteGeoHit(-22.865, -43.254, null, null, "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Cultura Inglesa"),
            RemoteGeoHit(-22.790, -43.305, null, null, "Centro", null, "Duque de Caxias", "RJ", "PointOfInterest", title = "Cultura Inglesa")
        )
        val poiFixes = GeoCandidateRules.classifyRemoteBatch(poiHits, a2, restrictToRj = true)
        assertEquals(1, poiFixes.size)
        assertEquals(-22.865, poiFixes.first().lat, 0.001)
        assertFalse(poiFixes.first().rejectOnly)

        // 07:30:54: "Escola Municipal Edmundo Lins, Avenida, Rua Nossa Sra. das Graças, 699 Fundos"
        val a3 = AddressParser.parse("Escola Municipal Edmundo Lins, Avenida, Rua Nossa Sra. das Graças, 699 Fundos")
        assertEquals("nossa senhora gracas", a3.street?.core)
        assertEquals("699", a3.number)

        // 17:20:31: "Irnhaúma" ~ "Inhaúma" (mas "Bairro X" != "Bairro Y")
        assertEquals(true, AddressParser.bairroCompatible("Irnhaúma", "Inhaúma"))
        assertEquals(true, AddressParser.bairroCompatible("Manquinhos", "Manguinhos"))
        assertEquals(true, AddressParser.bairroCompatible("Bonsucess0", "Bonsucesso"))
        assertEquals(false, AddressParser.bairroCompatible("Bairro X", "Bairro Y"))

        // 07:54:20 & 16:59:47 & 09:47:02 & 18:14:09
        val a4 = AddressParser.parse("TV. Jorge Guimarāães, 48, Tv. Jorge Guimarāes")
        assertEquals("travessa", a4.street?.type)
        assertEquals("jorge guimaraes", a4.street?.core)
        assertEquals("48", a4.number)

        val a5 = AddressParser.parse("Rua Sro. Silva Nunes, 250, Ramos")
        assertEquals("sargento silva nunes", a5.street?.core)

        val a6 = AddressParser.parse("Rua Tailândia, 11(R. Tailândia, 11")
        assertEquals("tailandia", a6.street?.core)
        assertEquals("11", a6.number)
        assertNull(a6.bairro)
    }

    @Test
    fun unregisteredTripFollowedByRepeatedEmViagemFramesNeverCreatesPhantomRide138Or150() {
        val rows = LinkedHashMap<Long, EarningsStore.Entry>()
        var nextId = 1L
        val store = object : LedgerStore {
            override fun insert(e: EarningsStore.Entry): Long { val id = nextId++; rows[id] = e.copy(id = id); return id }
            override fun setStatus(id: Long, status: String): Boolean { rows[id] = rows.getValue(id).copy(status = status); return true }
            override fun setMinutes(id: Long, minutes: Double): Boolean { rows[id] = rows.getValue(id).copy(minutes = minutes); return true }
            override fun addOnline(ts: Long, seconds: Long) {}
            override fun countOffer(ts: Long) {}
            override fun countRejected(ts: Long, reasonKeys: List<String>) {}
            override fun countAccepted(ts: Long) {}
            override fun openRidesSince(fromTs: Long) = rows.values.filter { it.status == EarningsStore.STATUS_OPEN && it.ts >= fromTs }
        }
        val logs = mutableListOf<String>()
        val tracker = RideLedgerTracker(store) { logs += it }

        fun mkScreen(offer: Boolean = false, active: Boolean = false, rating: Boolean = false, price: Double? = null, fp: String = "") =
            ParsedRideOffer(
                isRideOffer = offer, isContinuePrompt = false, isRatingScreen = rating, ratingPassengerName = null,
                isInActiveRide = active, hasRiskAreaBadge = false, allTexts = emptyList(),
                pickupAddress = "Rua Srg. Pinto de Oliveira, 123, Ramos", dropoffAddress = "Rua Leopoldina Rego, 542, Olaria",
                ridePrice = price, pickupDistanceKm = 0.6, dropoffDistanceKm = 2.8, totalDistanceKm = 3.4,
                pricePerKm = 2.0, hourlyRate = 41.0, passengerRating = 4.9, isNewPassenger = false,
                addressCandidates = emptyList(), rejectNode = null, rejectTapPoint = null,
                secondaryRejectTapPoint = null, rejectTapTargets = emptyList(), hasNaoAfetaTaPill = false,
                acceptNode = null, acceptTapPoint = null, continueNode = null, continueTapPoint = null,
                fingerprint = fp, appSource = "99", isCancelledScreen = false, isIdleHomeScreen = false
            )

        // Viagem nao registrada (ex.: 19:23:08)
        tracker.onScreen(mkScreen(active = true), 10_000L)
        tracker.onScreen(mkScreen(active = true), 40_000L)
        // Oferta aparece durante a viagem (19:26:46..48)
        val offer = mkScreen(offer = true, price = 6.80, fp = "pinto123")
        tracker.onScreen(offer, 66_000L)
        tracker.onOfferEvaluated(offer, "UNCERTAIN", 0.46, 66_000L)
        // Oferta some e varios quadros EM_VIAGEM seguidos chegam a cada 1s (19:26:49, 19:26:50, 19:26:56...)
        for (dt in listOf(69_000L, 70_000L, 71_000L, 76_000L, 83_000L)) {
            tracker.onScreen(mkScreen(active = true), dt)
        }
        assertEquals("Nao pode registrar corrida fantasma 1s depois (#138/#150)!", 0, rows.size)
        assertTrue(logs.any { it.contains("voltar para a viagem não prova o aceite") })
    }

    @Test
    fun idleHomeScreenWith0PercentTaxaAndChegadaPrevistaResidueIsIdleNotActiveRide0740() {
        val lines = listOf(
            "R$77,31" to box(192, 253),
            "0% de Taxa 23:38:45" to box(336, 374),
            "• Chegada prevista: 07:40" to box(2237, 2277),
            "Mais >" to box(1840, 1873)
        )
        val parsed = AppCaptureRouter.parseOrderedLines(lines, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertNotNull(parsed)
        assertFalse(parsed!!.isInActiveRide)
        assertTrue(parsed.isIdleHomeScreen)
    }

    @Test
    fun replayMapaAwsFromLogWhenProvided() {
        val path = System.getenv("FILTRO_REPLAY_LOG") ?: return
        val f = File(path)
        if (!f.exists()) return
        // Verifica que os enderecos descartados por bug de OCR hoje agora parseiam corretamente
        val resolved = listOf(
            AddressParser.parse("Rua Relicario, 53, Irnhaúma"),
            AddressParser.parse("Rua da Proclamação, 411, Bonsucess0"),
            AddressParser.parse("Avenida Teixeira de Castro, 10, LojaD"),
            AddressParser.parse("Cultura lnglesa Bonsucesso, Loja 101"),
            AddressParser.parse("Escola Municipal Edmundo Lins, Avenida, Rua Nossa Sra. das Graças, 699 Fundos")
        )
        assertEquals(true, AddressParser.bairroCompatible(resolved[0].bairroRaw, "Inhaúma"))
        assertEquals("bonsucesso", resolved[1].bairro)
        assertNull(resolved[2].bairro)
        assertEquals("Cultura Inglesa Bonsucesso", resolved[3].poi)
        assertEquals("699", resolved[4].number)
    }

    @Test
    fun audit1080RidesEdgeCasesAreAllResolved() {
        // 1) Tela de Preferencias da Uber ("Aceitar dinheiro" + "Uber Moto") nunca vira oferta vazia (00:01:00)
        val uberPrefs = listOf(
            "4 Preferências" to box(399, 452),
            "Filtrar viagens com base nas preferências" to box(579, 622),
            "Uber Envios" to box(1285, 1328),
            "Uber Moto" to box(1767, 1806),
            "Filtros de viageme complementos" to box(2032, 2100),
            "Aceitar dinheiro" to box(2214, 2253),
            "Avaliação do usuário" to box(2435, 2493)
        )
        val prefsParsed = AppCaptureRouter.parseOrderedLines(uberPrefs, null, 1220, 2712, dualCfg, preferredAppSource = "UBER")
        assertTrue("Preferencias da Uber nao pode virar oferta!", prefsParsed == null || !prefsParsed.isRideOffer)

        // 2) Precos OCR "KS5,50 1,1x" (07:54:21) e "S7,40" (11:07:43) + distancias "(1.,8 km)" (07:25:41) e "(342 mn)" (08:39:29)
        val offerKs = listOf(
            "Moto" to box(1104, 1136),
            "KS5,50 1,1x" to box(1223, 1347),
            "R$1,66/km" to box(1383, 1432),
            "0% de Taxa99 semanal" to box(1461, 1505),
            "4,91 824 corridas" to box(1666, 1712),
            "4 min (1.,8 km)" to box(1943, 1996),
            "Rua Felisbelo Freire, 181, Ramos" to box(2010, 2054),
            "2 min (342 mn) Área de risco" to box(2101, 2150),
            "Rua Marques de Oliveira, 170, Ramos" to box(2158, 2208),
            "Aceitar" to box(2369, 2412)
        )
        val pKs = AppCaptureRouter.parseOrderedLines(offerKs, null, 1220, 2712, dualCfg, preferredAppSource = "99")!!
        assertTrue(pKs.isRideOffer)
        assertEquals(5.50, pKs.ridePrice!!, 0.01)
        assertEquals(1.8, pKs.pickupDistanceKm!!, 0.02)
        assertEquals(0.342, pKs.dropoffDistanceKm!!, 0.01)

        val offerBareS = listOf(
            "Moto" to box(1150, 1190),
            "S7,40" to box(1225, 1338),
            "R$1,37/km" to box(1382, 1432),
            "0% de Taxa99 semanal" to box(1461, 1505),
            "4,89 362 corridas" to box(1662, 1716),
            "4 min (1,6 km)" to box(1887, 1936),
            "Escola Municipal Pedro Lessa, R. Adail, 49 - Bonsucesso" to box(1951, 1996),
            "7 min (3,8 km)" to box(2101, 2150),
            "Rua Professor Luís Rondelli, 150, Olaria" to box(2159, 2212),
            "Aceitar" to box(2369, 2412)
        )
        val pBareS = AppCaptureRouter.parseOrderedLines(offerBareS, null, 1220, 2712, dualCfg, preferredAppSource = "99")!!
        assertTrue(pBareS.isRideOffer)
        assertEquals(7.40, pBareS.ridePrice!!, 0.01)

        // 3) "Pernha Circular" ~ "Penha Circular", "Ranmos" ~ "Ramos", ", Bairro" literal ignorado
        assertEquals(true, AddressParser.bairroCompatible("Pernha Circular", "Penha Circular"))
        assertEquals(true, AddressParser.bairroCompatible("Ranmos", "Ramos"))
        val pBairroLit = AddressParser.parse("Ministério Noah, Travessa Sargento Ferreira - I, Bairro")
        assertNull("Literal 'Bairro' nao pode virar bairro!", pBairroLit.bairro)
        assertEquals("sargento ferreira", pBairroLit.street?.core)

        // 4) "Praça do Parque União, Rua Roberto da Silveira" e "R. Roberto da Silveira" -> escolhe a rua concreta (14x no historico)
        val pParque = AddressParser.parse("Praça do Parque União(The Union Square Park), Rua Roberto da Silveira")
        assertEquals("rua", pParque.street?.type)
        assertEquals("roberto silveira", pParque.street?.core)
        assertNotNull(pParque.poi)
        val pParqueAbbr = AddressParser.parse("Praça do Parque União, R. Roberto da Silveira")
        assertEquals("rua", pParqueAbbr.street?.type)
        assertEquals("roberto silveira", pParqueAbbr.street?.core)
        // Mas praca COM numero continua sendo a rua principal!
        val pPracaNum = AddressParser.parse("Praça Panamericana, 31A, Penha")
        assertEquals("praca", pPracaNum.street?.type)
        assertEquals("31", pPracaNum.number)

        // 5) Inicial abreviada: "Avenida L Júnior, 2293, Penha Circular" casa com "Avenida Lobo Júnior 2293 (Penha Circular)"
        val pLobo = AddressParser.parse("Hospital Getúlio Vargas, Avenida L Júnior, 2293 - Penha Circular")
        val hitLobo = RemoteGeoHit(-22.83873, -43.28551, "Avenida Lobo Júnior", "2293", "Penha Circular", null, "Rio de Janeiro", "RJ", "PointAddress")
        val fixesLobo = GeoCandidateRules.classifyRemoteBatch(listOf(hitLobo), pLobo, restrictToRj = true)
        assertEquals(1, fixesLobo.size)
        assertEquals(FixPrecision.NUMBER, fixesLobo.first().precision)
        assertFalse(fixesLobo.first().rejectOnly)
    }

    @Test
    fun activeRideWithChegadaPrevistaNeverTriggersTaIdleHintDec03() {
        // 03/12 08:43:04 & 07:19:23: "Chegada previsTA: 08:47" continha substring "ta:" e cancelava 8/10 corridas!
        val navScreen = listOf(
            "Rua Carabú, 21A" to box(480, 525),
            "km/h" to box(2057, 2080),
            "A gravação inicia perto do embarque >" to box(2230, 2277),
            "4 min1,7 km" to box(2413, 2464),
            "• Chegada prevista: 08:47" to box(2489, 2531)
        )
        val parsed = AppCaptureRouter.parseOrderedLines(navScreen, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertNotNull(parsed)
        assertTrue("Navegacao com Chegada prevista deve ser EM_VIAGEM!", parsed!!.isInActiveRide)
        assertFalse("Chegada prevista NAO pode disparar TELA_LIVRE (ta:)!", parsed.isIdleHomeScreen)

        // Sem "gravacao inicia...", so "Chegada prevista: 08:47" + "km/h" tambem deve ser EM_VIAGEM
        val navScreenMidTrip = listOf(
            "Rua Araguari, 65" to box(485, 525),
            "km/h" to box(2057, 2080),
            "6 min 2,2 km" to box(2411, 2462),
            "• Chegada prevista: 08:52" to box(2490, 2532)
        )
        val parsedMid = AppCaptureRouter.parseOrderedLines(navScreenMidTrip, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertNotNull(parsedMid)
        assertTrue(parsedMid!!.isInActiveRide)
        assertFalse(parsedMid.isIdleHomeScreen)

        // Mas tela inicial real com "TA: 80%" continua sendo OCIOSO!
        val realTaIdle = listOf(
            "TA: 80%; TF: 90%" to box(486, 523),
            "Buscando corridas" to box(2100, 2150)
        )
        val parsedIdle = AppCaptureRouter.parseOrderedLines(realTaIdle, null, 1220, 2712, dualCfg, preferredAppSource = "99")
        assertNotNull(parsedIdle)
        assertTrue(parsedIdle!!.isIdleHomeScreen)
        assertFalse(parsedIdle.isInActiveRide)
    }

    @Test
    fun dec03LiveRunPoiClusterAndTruncatedAddressFixes() {
        // 07:37:10: BRT Piscinao de Ramos — retorno generico "Ramos" nao pode contaminar cluster do POI
        val brtParts = AddressParser.parse("Estação de BRT Piscinão de Ramos, Avenida Brasil,Ramos, Rio de Janeiro")
        val brtHits = listOf(
            RemoteGeoHit(-22.84299, -43.25095, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Piscinão de Ramos"),
            RemoteGeoHit(-22.85509, -43.26009, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Ramos")
        )
        val pickupHint = com.ligeirinho.filtrocorridas.engine.PickupHint(-22.84847, -43.25192, 5.0, 0.95)
        val brtFixes = GeoCandidateRules.classifyRemotePoiBatch(brtHits, brtParts, true, pickupHint, null, emptyList())
        assertEquals(1, brtFixes.size)
        assertEquals(-22.84299, brtFixes.first().lat, 0.001)
        assertFalse("BRT Piscinao de Ramos deve resolver sem rejectOnly!", brtFixes.first().rejectOnly)

        // 07:29:23: "venida Guilherme Maxwel, 575, Bonsuc" (sem A + bairro truncado)
        val pVenida = AddressParser.parse("venida Guilherme Maxwel, 575, Bonsuc")
        assertEquals("avenida", pVenida.street?.type)
        assertEquals("guilherme maxwel", pVenida.street?.core)
        assertEquals("575", pVenida.number)
        assertEquals("Avenida Guilherme Maxwel, 575, Bonsuc, Rio de Janeiro, RJ", pVenida.canonicalQuery(true, true, "Rio de Janeiro"))
        assertEquals(true, AddressParser.bairroCompatible("Bonsuc", "Bonsucesso"))

        // 07:00:06: "Imperial de São Cristó" truncado vs "São Cristóvão"
        assertEquals(true, AddressParser.bairroCompatible("Imperial de São Cristó", "São Cristóvão"))
        assertEquals(false, AddressParser.bairroCompatible("Bangu", "Bonsucesso"))

        // 07:44:42: BRT Piscinao de Ramos como DESTINO (sem pickupHint/dropoffHint!) com district=null na AWS
        val brtDestFixes = GeoCandidateRules.classifyRemotePoiBatch(brtHits, brtParts, true, null, null, emptyList())
        assertEquals(1, brtDestFixes.size)
        assertEquals(-22.84299, brtDestFixes.first().lat, 0.001)
        assertFalse("BRT Piscinao de Ramos como destino sem hint tambem deve resolver!", brtDestFixes.first().rejectOnly)

        // 08:05:45: Estacao de Trem Ramos (AWS devolve "Ramos (?)" + "Piscinao de Ramos (?)") -> escolhe Trem Ramos sem rejectOnly!
        val tremParts = AddressParser.parse("Estação de Trem Ramos, Rua Uranos, Ramos, Rio de Janeiro")
        val tremHits = listOf(
            RemoteGeoHit(-22.85509, -43.26009, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Ramos"),
            RemoteGeoHit(-22.84299, -43.25095, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Piscinão de Ramos")
        )
        val tremFixes = GeoCandidateRules.classifyRemotePoiBatch(tremHits, tremParts, true, null, null, emptyList())
        assertEquals(1, tremFixes.size)
        assertEquals(-22.85509, tremFixes.first().lat, 0.001)
        assertFalse("Estacao de Trem Ramos deve resolver sem rejectOnly!", tremFixes.first().rejectOnly)

        // 08:17:14 & 12:18:45: fix local rejectOnly=true (dentro da zona) nunca pode rebaixar fix validado AWS (rejectOnly=false)!
        val zone = com.ligeirinho.filtrocorridas.model.MapZone(
            id = 1L, name = "Zona 1",
            mode = com.ligeirinho.filtrocorridas.model.ZoneMode.ALLOWED,
            shape = com.ligeirinho.filtrocorridas.model.ZoneShape.POLYGON,
            points = listOf(-22.830 to -43.280, -22.830 to -43.240, -22.865 to -43.240, -22.865 to -43.280)
        )
        val partsLeo = AddressParser.parse("CMS José Paranhos Fontenelle, Rua Leopoldina Rego, 700 - Olaria")
        val mergedFixes = listOf(
            com.ligeirinho.filtrocorridas.engine.GeoFix(-22.84680, -43.26640, FixPrecision.NUMBER, rejectOnly = true),
            com.ligeirinho.filtrocorridas.engine.GeoFix(-22.84262, -43.26800, FixPrecision.NEIGHBOR, marginM = 120.0, rejectOnly = false)
        )
        val verdict = com.ligeirinho.filtrocorridas.engine.LocationRules.decide(
            partsLeo,
            com.ligeirinho.filtrocorridas.engine.StreetEvidence(com.ligeirinho.filtrocorridas.engine.StreetKnowledge.TOUCHES, zone),
            mergedFixes,
            listOf(zone),
            emptyList()
        )
        assertEquals(com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.INSIDE, verdict.kind)
    }

    @Test
    fun passarelaBrtAndBusStopPoiFixesAcross9Days() {
        // 1) Passarela 9, Bonsucesso (9x): nunca casa com "Passarela" generica em Niteroi (falta o digito "9")!
        val p9Parts = AddressParser.parse("Passarela 9, Bonsucesso")
        val p9Hits = listOf(
            RemoteGeoHit(-22.85651, -43.24780, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Passarela 9"),
            RemoteGeoHit(-22.89957, -43.10930, null, null, null, null, "Niterói", "RJ", "PointOfInterest", title = "Passarela")
        )
        val p9Fixes = GeoCandidateRules.classifyRemotePoiBatch(
            p9Hits, p9Parts, true, null, null, listOf(-22.861 to -43.257)
        )
        assertEquals("Passarela 9 deve rejeitar 'Passarela' sem numero!", 1, p9Fixes.size)
        assertEquals(-22.85651, p9Fixes.first().lat, 0.001)

        // 2) Estacao de BRT Penha 2: rejeita "Penha" sem o digito "2" e mantem apenas "Penha 2"
        val penha2Parts = AddressParser.parse("Estação de BRT Penha 2, Rua Monsenhor Alves Rocha - Penha, Rio de Janeiro")
        val penha2Hits = listOf(
            RemoteGeoHit(-22.841, -43.276, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Penha 2"),
            RemoteGeoHit(-22.840, -43.278, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Penha")
        )
        val penha2Fixes = GeoCandidateRules.classifyRemotePoiBatch(penha2Hits, penha2Parts, true, null, null, emptyList())
        assertEquals(1, penha2Fixes.size)
        assertEquals(-22.841, penha2Fixes.first().lat, 0.001)
        assertFalse(penha2Fixes.first().rejectOnly)

        // 3) Regra geral para ':' e trema de OCR: preserva identificadores curtos ("Ponto Final: ...", "Shopping X: Portaria B")
        // e corta apenas subtitulos descritivos/SEO ("Hospital Balbino: Pronto Atendimento, Emergencia...")
        val pfRamos = AddressParser.parse("Parada de Önibus Ponto Final: Ramos Piscinão de Ramos, Ramos")
        assertEquals(
            "Parada de Ônibus Ponto Final: Ramos Piscinão de Ramos, Ramos, Rio de Janeiro, RJ",
            pfRamos.placeQuery(true, "Rio de Janeiro")
        )
        val pfOlaria = AddressParser.parse("Parada de Önibus Ponto Final: Olaria :: Estação Olaria, Olaria")
        assertEquals(
            "Parada de Ônibus Ponto Final: Olaria Estação Olaria, Olaria, Rio de Janeiro, RJ",
            pfOlaria.placeQuery(true, "Rio de Janeiro")
        )
        val genericColon = AddressParser.parse("Shopping Nova América: Portaria B, Del Castilho")
        assertEquals(
            "Shopping Nova América: Portaria B, Del Castilho, Rio de Janeiro, RJ",
            genericColon.placeQuery(true, "Rio de Janeiro")
        )

        // 4) Parada de Onibus CT - CCMN (11x): "CCMN" nao vira bairro, fica junto do POI
        val ctParts = AddressParser.parse("Parada de Ônibus CT - CCMN")
        assertNull("Sigla CCMN nao pode virar bairro!", ctParts.bairro)
        assertEquals("Parada de Ônibus CT - CCMN", ctParts.poi)
        assertEquals("Parada de Ônibus CT - CCMN, Rio de Janeiro, RJ", ctParts.placeQuery(true, "Rio de Janeiro"))
    }

    @Test
    fun generalNotFoundFixesTruncatedStreetPoiFallbackUnresolvedSinglePoiAndCleanLabel() = kotlinx.coroutines.runBlocking {
        val zone = com.ligeirinho.filtrocorridas.model.MapZone(
            id = 1L, name = "Zona 1",
            mode = com.ligeirinho.filtrocorridas.model.ZoneMode.ALLOWED,
            shape = com.ligeirinho.filtrocorridas.model.ZoneShape.POLYGON,
            points = listOf(-22.830 to -43.280, -22.830 to -43.240, -22.865 to -43.240, -22.865 to -43.280)
        )
        val cfg = FilterConfig(
            zonesEnabled = true,
            mapZones = listOf(zone)
        )

        // 1) Rua cortada no card com POI completo ("Grau Técnico Bonsucesso..., Avenida Guilher.."):
        //    busca pela rua falha (extra vazio) -> fallback automatico busca SO pelo POI limpo!
        val eval1 = com.ligeirinho.filtrocorridas.engine.AreaEvaluator(null)
        val poiQueries1 = mutableListOf<String>()
        eval1.remoteGeocoder = { _, _, _ ->
            listOf(RemoteGeoHit(-22.81966, -43.40380, null, null, "Avenida", null, "Rio de Janeiro", "RJ", "District"))
        }
        eval1.remotePoiGeocoder = { q, _, _ ->
            poiQueries1 += q
            listOf(RemoteGeoHit(-22.86150, -43.25450, null, null, "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Grau Técnico Bonsucesso"))
        }
        val v1 = eval1.verdictFor("Grau Técnico Bonsucesso: Administração, Enfermagem e Radiologia, Avenida Guilher..", cfg)
        assertTrue("Deve chamar POI limpo quando rua truncada falhar!", poiQueries1.any { it.startsWith("Grau Técnico Bonsucesso") && !it.contains("Guilher") })
        assertEquals(com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.INSIDE, v1.kind)

        // 2) Texto sem virgula/sem rua que caiu em bairro ("Táxi Carioca Shopping Vicente de Carvalho"):
        //    promove para busca de POI na AWS em vez de ficar em "sem localizacao"!
        val eval2 = com.ligeirinho.filtrocorridas.engine.AreaEvaluator(null)
        val poiQueries2 = mutableListOf<String>()
        eval2.remotePoiGeocoder = { q, _, _ ->
            poiQueries2 += q
            listOf(RemoteGeoHit(-22.85000, -43.31000, null, null, "Vicente de Carvalho", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Carioca Shopping"))
        }
        val v2 = eval2.verdictFor("Táxi Carioca Shopping Vicente de Carvalho", cfg)
        assertTrue("Deve promover texto solto sem rua para busca de POI na AWS!", poiQueries2.isNotEmpty())
        assertEquals(com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.OUTSIDE, v2.kind)

        // 3) Quando remoteAttempted = false (corrida ja reprovou por preco/km), nao exibe "nao achada no mapa"
        val vSkipped = com.ligeirinho.filtrocorridas.engine.LocationRules.decide(
            AddressParser.parse("Rua Cacequi, 243, Brás de Pina"),
            com.ligeirinho.filtrocorridas.engine.StreetEvidence(com.ligeirinho.filtrocorridas.engine.StreetKnowledge.NOT_IN_ZONE),
            emptyList(),
            listOf(zone),
            emptyList(),
            remoteAttempted = false
        )
        assertEquals(com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.OUTSIDE, vSkipped.kind)
        assertFalse("Sem consulta remota nao deve dizer 'não achada no mapa'!", vSkipped.reason.contains("não achada no mapa"))
    }

    @Test
    fun liveAuditGeneralRulesFixes() {
        // 1) Sobrenome no POI ("dos Santos") nunca vira cidade Santos-SP!
        val clinica = AddressParser.parse("Clínica da Família Diniz Batista dos Santos, Avenida Brg. Trompowski, SN")
        assertNull("Sobrenome 'dos Santos' no POI nao pode virar cidade!", clinica.city)
        assertNull("Sobrenome 'dos Santos' no POI nao pode virar bairro!", clinica.bairro)
        assertEquals("brigadeiro trompowski", clinica.street?.core)

        // Mas cidade explicita depois de virgula ("Santos, SP") continua funcionando!
        val realSantos = AddressParser.parse("Rua XV de Novembro, 10, Centro, Santos, SP")
        assertEquals("santos", realSantos.city)
        assertEquals("centro", realSantos.bairro)

        // 2) "próximo ao 10" antes do numero e limpo do nome da rua
        val prox = AddressParser.parse("Avenida Governador Carlos Lacerda próximo ao 10, Maré")
        assertEquals("governador carlos lacerda", prox.street?.core)
        assertEquals("10", prox.number)
        assertEquals("mare", prox.bairro)

        // 3) Fragmento truncado < 5 letras com ".." ("- Tint..") nao vira bairro
        val tint = AddressParser.parse("ESTRELA DO RIO TINTAS - LOJA DISTRIBUIDORA MAT CONSTRUÇÃO - Tint..")
        assertNull("Fragmento truncado 'Tint..' nao pode virar bairro!", tint.bairro)

        // 4) Traducao parentetica limpa na busca de POI
        assertEquals(
            "Praça do Parque União",
            AddressParser.cleanPoiForSearch("Praça do Parque União(The Union Square Park)")
        )

        // 5) Prova cruzada POI + Rua vence divisa de bairro divergente (Higienopolis vs Bonsucesso / Olaria vs Penha)
        val dpParts = AddressParser.parse("21° DP Delegacia Policial, Avenida dos Democráticos, 1322 - Higienópolis")
        val dpHit = RemoteGeoHit(-22.87234, -43.25821, "Avenida dos Democráticos", "1322", "Bonsucesso", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "21 DP")
        val dpFixes = GeoCandidateRules.classifyRemotePoiBatch(listOf(dpHit), dpParts, true, null, null, emptyList())
        assertEquals(1, dpFixes.size)
        assertFalse(dpFixes.first().rejectOnly)

        // 6) Cluster coerente no mesmo bairro ate 800 m (entradas do mesmo shopping/hospital) +
        //    infraestrutura numerada unica sem district no OSM ("Passarela 11") + "onibus"/"final" em stopWords
        val cariocaParts = AddressParser.parse("Táxi Carioca Shopping pontc de Carvalho")
            .let { it.copy(poi = it.bairroRaw, bairroRaw = null, bairro = null) }
        val cariocaHits = listOf(
            RemoteGeoHit(-22.84938, -43.31104, "Avenida Vicente de Carvalho", "909", "Vicente de Carvalho", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Carioca Shopping"),
            RemoteGeoHit(-22.85368, -43.31432, "Avenida Pastor Martin Luther King Júnior", null, "Vicente de Carvalho", null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Shopping Carioca")
        )
        val cariocaFixes = GeoCandidateRules.classifyRemotePoiBatch(cariocaHits, cariocaParts, true, null, null, emptyList())
        assertEquals(2, cariocaFixes.size)
        assertTrue(cariocaFixes.none { it.rejectOnly })

        val pass11Parts = AddressParser.parse("Passarela 11, Ramos")
        val pass11Hits = listOf(
            RemoteGeoHit(-22.84721, -43.24751, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Passarela 11"),
            RemoteGeoHit(-22.73809, -43.48357, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Passarela")
        )
        val pass11Fixes = GeoCandidateRules.classifyRemotePoiBatch(pass11Hits, pass11Parts, true, null, null, emptyList())
        assertEquals(1, pass11Fixes.size)
        assertFalse(pass11Fixes.first().rejectOnly)

        val pfOlariaParts = AddressParser.parse("Parada de Önibus Ponto Final: Olaria :: Estação Olaria, Olaria")
        val pfOlariaHit = RemoteGeoHit(-22.84719, -43.26636, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Olaria")
        val pfOlariaFixes = GeoCandidateRules.classifyRemotePoiBatch(listOf(pfOlariaHit), pfOlariaParts, true, null, null, emptyList())
        assertEquals(1, pfOlariaFixes.size)
        assertFalse(pfOlariaFixes.first().rejectOnly)

        // 7) Titulos genericos ("Clinica da Familia", "Mercado", "Carioca") nunca contaminam o cluster do POI especifico!
        val cfHits = listOf(
            RemoteGeoHit(-22.84712, -43.24459, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Clínica da Família Diniz Batista"),
            RemoteGeoHit(-22.95029, -43.37164, null, null, null, null, "Rio de Janeiro", "RJ", "PointOfInterest", title = "Clinica da Familia")
        )
        val cfFixes = GeoCandidateRules.classifyRemotePoiBatch(cfHits, clinica, true, null, null, emptyList())
        assertEquals(1, cfFixes.size)
        assertEquals(-22.84712, cfFixes.first().lat, 0.0001)
    }
}
