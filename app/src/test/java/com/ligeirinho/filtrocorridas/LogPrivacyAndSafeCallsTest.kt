package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.util.LogPrivacy
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Registro da versao Play sem ponto exato; runCatching que nao engole o cancelamento. */
class LogPrivacyAndSafeCallsTest {

    @Test
    fun rotaPerdeAPrecisaoDoPonto() {
        val line = "[ROTA] 99 | eu=-22.78543,-43.30512 ±12m 3s | emb=-22.79001,-43.31234 1.20km 4min | dest=? 3.40km"
        val out = LogPrivacy.scrub(line)
        assertEquals("[ROTA] 99 | eu=-22.785,-43.305 ±12m 3s | emb=-22.790,-43.312 1.20km 4min | dest=? 3.40km", out)
    }

    @Test
    fun pontoComEspacoOuPontoEVirgulaTambem() {
        assertEquals("(-22.785, -43.305)", LogPrivacy.scrub("(-22.785432, -43.305129)"))
        assertEquals("-22.785;-43.305;", LogPrivacy.scrub("-22.7854321;-43.3051299;"))
        assertEquals("lat=-22.785 lng=-43.305", LogPrivacy.scrub("lat=-22.785432 lng=-43.305129"))
    }

    @Test
    fun precoKmENotaNaoMudam() {
        val line = "R$ 12.50 • 3.45 km • nota 4.98 • R$/km 2.10 • 14:05:33"
        assertEquals(line, LogPrivacy.scrub(line))
    }

    @Test
    fun suspendRunCatchingDeixaOCancelamentoPassar() {
        var passou = false
        try {
            suspendRunCatching<Int> { throw CancellationException("tela fechou") }
        } catch (_: CancellationException) {
            passou = true
        }
        assertTrue("cancelamento tem que subir, nao virar falha", passou)
    }

    @Test
    fun suspendRunCatchingGuardaOsOutrosErros() {
        val r = suspendRunCatching<Int> { throw IllegalStateException("x") }
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() is IllegalStateException)
        assertEquals(7, suspendRunCatching { 7 }.getOrNull())
    }
}
