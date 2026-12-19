package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer
import com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer.AiLegResult
import com.ligeirinho.filtrocorridas.engine.AiAddressOrganizer.AiOfferResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Revisao de 06/12 (Claude): a IA de endereco nunca pode criar prova que o card nao tem.
 * Cada trecho so usa palavras e numeros das proprias linhas; numero de preco/nota/outro trecho/complemento nao vale;
 * se o parser ja leu o endereco daquele lado, a IA nao cria numero; destino igual ao embarque e descartado.
 */
class AiRescueGuardDec06Test {

    private val card = listOf(
        "4,95 (321)",
        "R$ 23,50",
        "6 min (2,4 km)",
        "Rua Sao Jose - Madureira",
        "12 min (4,5 km)",
        "Rua Uranos, 15 - Olaria",
        "Aceitar"
    )

    private fun ai(pickup: AiLegResult = AiLegResult(), dropoff: AiLegResult = AiLegResult()) =
        AiOfferResult(pickup = pickup, dropoff = dropoff)

    @Test
    fun numeroDaNotaOuDoPrecoNaoViraPorta() {
        for (n in listOf("321", "95", "23", "50")) {
            val out = AiAddressOrganizer.validateAgainstRawOcr(
                ai(pickup = AiLegResult(street = "Rua Sao Jose", number = n, bairro = "Madureira")),
                card, localPickup = "Rua Sao Jose - Madureira", localDropoff = "Rua Uranos, 15 - Olaria"
            )
            assertEquals("numero $n veio da nota/preco", "", out.pickup.number)
            assertEquals("Rua Sao Jose", out.pickup.street)
        }
    }

    @Test
    fun numeroDoOutroTrechoNaoVale() {
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(pickup = AiLegResult(street = "Rua Sao Jose", number = "15", bairro = "Madureira")),
            card, localPickup = "Rua Sao Jose - Madureira", localDropoff = "Rua Uranos, 15 - Olaria"
        )
        assertEquals("", out.pickup.number)
    }

    @Test
    fun numeroDoProprioTrechoVale() {
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(dropoff = AiLegResult(street = "Rua Uranos", number = "15", bairro = "Olaria")),
            card, localPickup = "Rua Sao Jose - Madureira", localDropoff = "Rua Uranos, 15 - Olaria"
        )
        assertEquals("Rua Uranos, 15, Olaria", out.dropoff.canonicalAddress())
    }

    @Test
    fun iaNaoCriaNumeroQueOParserNaoViuNoTrecho() {
        val lines = listOf("6 min (2,4 km)", "Rua Uranos - Olaria", "650", "12 min (4,5 km)", "Rua Curua, 86 - Penha")
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(pickup = AiLegResult(street = "Rua Uranos", number = "650", bairro = "Olaria")),
            lines, localPickup = "Rua Uranos - Olaria", localDropoff = "Rua Curua, 86 - Penha"
        )
        assertEquals("", out.pickup.number)
    }

    @Test
    fun numeroSoltoNoTextoQueOParserLeuVale() {
        val lines = listOf("6 min (2,4 km)", "Rua Leopoldina Rego 662 Olaria", "12 min (4,5 km)", "Rua Curua, 86 - Penha")
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(pickup = AiLegResult(street = "Rua Leopoldina Rego", number = "662", bairro = "Olaria")),
            lines, localPickup = "Rua Leopoldina Rego 662 Olaria", localDropoff = "Rua Curua, 86 - Penha"
        )
        assertEquals("Rua Leopoldina Rego, 662, Olaria", out.pickup.canonicalAddress())
    }

    @Test
    fun complementoNaoViraNumero() {
        val lines = listOf("6 min (2,4 km)", "Rua Uranos, Bloco 2 - Olaria", "12 min (4,5 km)", "Rua Curua, 86 - Penha")
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(pickup = AiLegResult(street = "Rua Uranos", number = "2", bairro = "Olaria")),
            lines, localPickup = "Rua Uranos, Bloco 2 - Olaria", localDropoff = "Rua Curua, 86 - Penha"
        )
        assertEquals("", out.pickup.number)
    }

    @Test
    fun destinoQueFaltavaNaoPodeSerCopiaDoEmbarque() {
        val lines = listOf("6 min (2,4 km)", "Rua Leopoldina Rego, 650, Olaria", "12 min (4,5 km)", "Rua Leopoldina Rego, 650, Olaria")
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(
                pickup = AiLegResult(street = "Rua Leopoldina Rego", number = "650", bairro = "Olaria"),
                dropoff = AiLegResult(street = "Rua Leopoldina Rego", number = "650", bairro = "Olaria")
            ),
            lines, localPickup = "Rua Leopoldina Rego, 650, Olaria", localDropoff = null
        )
        assertEquals("", out.dropoff.canonicalAddress())
    }

    @Test
    fun destinoQueFaltavaSemOsDoisCabecalhosNaoEntra() {
        val lines = listOf("6 min (2,4 km)", "Rua Leopoldina Rego, 650, Olaria", "Rua Uranos, 15 - Olaria")
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(dropoff = AiLegResult(street = "Rua Uranos", number = "15", bairro = "Olaria")),
            lines, localPickup = "Rua Leopoldina Rego, 650, Olaria", localDropoff = null
        )
        assertEquals("", out.dropoff.canonicalAddress())
    }

    @Test
    fun palavraInventadaNaRuaDerrubaARua() {
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(pickup = AiLegResult(street = "Rua Sao Jose Operario", bairro = "Madureira")),
            card, localPickup = "Rua Sao Jose - Madureira", localDropoff = "Rua Uranos, 15 - Olaria"
        )
        assertEquals("", out.pickup.street)
    }

    @Test
    fun ruaDoOutroTrechoNaoVale() {
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(pickup = AiLegResult(street = "Rua Uranos", bairro = "Olaria")),
            card, localPickup = "Rua Sao Jose - Madureira", localDropoff = "Rua Uranos, 15 - Olaria"
        )
        assertEquals("", out.pickup.street)
        assertEquals("", out.pickup.bairro)
    }

    @Test
    fun abreviacaoDeTituloEErroDeUmaLetraContinuamValendo() {
        val lines = listOf("6 min (2,4 km)", "R. Cel. Moreira Cesar, 100 - Centr0", "12 min (4,5 km)", "Rua Curua, 86 - Penha")
        val out = AiAddressOrganizer.validateAgainstRawOcr(
            ai(pickup = AiLegResult(street = "Rua Coronel Moreira Cesar", number = "100", bairro = "Centro")),
            lines, localPickup = "R. Cel. Moreira Cesar, 100 - Centr0", localDropoff = "Rua Curua, 86 - Penha"
        )
        assertEquals("Rua Coronel Moreira Cesar, 100, Centro", out.pickup.canonicalAddress())
    }
}
