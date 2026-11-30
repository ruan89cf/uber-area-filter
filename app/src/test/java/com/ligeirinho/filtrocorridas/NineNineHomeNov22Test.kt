package com.ligeirinho.filtrocorridas

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.model.FilterConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 22/11 11:10 e 11:15: tela inicial da 99 (desconectado), com os cartoes de Recompensas ("R$15 | Moto").
 * O app leu essa tela como oferta da Uber: a linha "R$15 Moto" parecia o selo "Moto" do cartao da Uber.
 * Posicoes reais das linhas na tela (1220x2712), tiradas do RAIO-X do log.
 */
class NineNineHomeNov22Test {

    private val dual = FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true)

    private fun box(top: Int, bottom: Int) = Rect().apply { left = 40; right = 1180; this.top = top; this.bottom = bottom }

    private fun isOffer(lines: List<Pair<String, Rect?>>, prefer: String?): Boolean =
        AppCaptureRouter.parseOrderedLines(lines, null, 1220, 2712, dual, preferredAppSource = prefer)?.isRideOffer == true

    private val home1110 = listOf(
        "11:10" to box(49, 76),
        "R\$0,00" to box(195, 251),
        "Recompensas (2)" to box(414, 466),
        "Ganhe até R\$76 >" to box(420, 452),
        "R\$250 garantidos | Moto," to box(587, 635),
        "0/25 solicitações" to box(612, 665),
        "Entrega Moto, Entrega Food" to box(646, 683),
        "o/23 Entrega Food" to box(675, 724),
        "TA: 80%; TF 90%" to box(707, 742),
        "R\$15| Moto" to box(888, 937),
        "O/19 solicitação(ões)" to box(900, 950),
        "Termina às 23:59" to box(964, 995),
        "L" to box(1113, 1212),
        "RUranos" to box(1225, 1378),
        "ON" to box(1303, 1332),
        "A" to box(1516, 1585),
        "2,3X-2,7X EXO DO" to box(1523, 1591),
        "EMÄO" to box(1577, 1628),
        "Veja quais comportamentos" to box(1693, 1735),
        "podem ser trabalhados esta sem..." to box(1744, 1785),
        ".,2X-1,.." to box(1782, 1820),
        "A" to box(1916, 1952),
        "Próximo Pacote 0% de Taxa" to box(1919, 1963),
        "%" to box(1963, 1987),
        "pronto" to box(1991, 2040),
        "Aceite uma corrida para renovar. Toque para ver ou" to box(2079, 2123),
        "alterar o pacote." to box(2132, 2174),
        "Conectar" to box(2424, 2495),
        "<" to box(2622, 2666)
    )

    private val home1115 = listOf(
        "NR 5Gl 4" to box(38, 82),
        "11:15 O" to box(46, 78),
        "I|)" to box(195, 248),
        "R\$0,00" to box(196, 255),
        "Recompensas (2)" to box(297, 352),
        "Ganhe até RS76 >" to box(304, 336),
        "R\$250 garantidos Moto," to box(473, 520),
        "0/25 solicitações" to box(496, 548),
        "Entrega Moto, Entrega Food" to box(530, 567),
        "0/23 Entrega Food" to box(559, 606),
        "TA: 80%; TF 90%" to box(589, 626),
        "R\$15 Moto" to box(772, 819),
        "o/19 solicitação(ões)" to box(781, 836),
        "TeL 23:59" to box(839, 888),
        "T" to box(1000, 1026),
        "ON" to box(1006, 1035),
        "NHA" to box(1120, 1159),
        "4 1,7X-2,1X" to box(1136, 1177),
        "arasi" to box(1240, 1319),
        "A" to box(1269, 1338),
        "RUrang" to box(1290, 1423),
        "4 1,4X-1,8X" to box(1364, 1409),
        "Veja quais comportamentos" to box(1446, 1488),
        "podem ser trabalhados esta sem..." to box(1498, 1537),
        "Próximo Pacote 0% de Taxa" to box(1671, 1725),
        "%" to box(1716, 1740),
        "pronto" to box(1742, 1792),
        "Aceite uma corrida para renovar. Toque para ver ou" to box(1834, 1872),
        "alterar o pacote." to box(1885, 1927),
        "Linhe" to box(1973, 2031),
        "MA" to box(1980, 2016),
        "Solicitações (15) Nova" to box(2145, 2206),
        "Mais >" to box(2156, 2190),
        "Conectar" to box(2431, 2492),
        "<" to box(2622, 2666)
    )

    @Test
    fun rewardsCardOnNineNineHomeIsNotAnUberOffer() {
        for (prefer in listOf("99", null)) {
            assertFalse("11:10 prefer=$prefer", isOffer(home1110, prefer))
            assertFalse("11:15 prefer=$prefer", isOffer(home1115, prefer))
        }
    }

    // Controle: o selo "Moto" sozinho na linha continua marcando o cartao da Uber
    @Test
    fun realUberCardWithMotoBadgeStillParses() {
        val uber = listOf(
            "Moto" to box(1500, 1550),
            "R\$ 9,80" to box(1580, 1660),
            "4,93 (210)" to box(1680, 1720),
            "4 min (1.2 km) de distância" to box(1750, 1790),
            "Rua Uranos, 1181, Ramos" to box(1800, 1840),
            "12 min (5.1 km) de viagem" to box(1870, 1910),
            "Avenida Brasil, 5000, Bonsucesso" to box(1920, 1960),
            "Aceitar" to box(2380, 2450)
        )
        val p = AppCaptureRouter.parseOrderedLines(uber, null, 1220, 2712, dual, preferredAppSource = "UBER")
        assertNotNull(p)
        assertTrue(p!!.isRideOffer)
        assertEquals("UBER", p.appSource)
        assertEquals(9.80, p.ridePrice!!, 0.01)
    }
}
