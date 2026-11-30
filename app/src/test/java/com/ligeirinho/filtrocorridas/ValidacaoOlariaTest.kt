package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.GeoBox
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.map.OpenFreeMapStreetFetcher
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Validacao em massa (pedido do dono, 20/11/2026). So roda quando existe app/build/validacao/RODAR.
 * O conteudo de RODAR e a subpasta da zona (ex.: "olaria2", "caxias"); vazio = a pasta validacao/ (Olaria original).
 * Na pasta: enderecos.txt, zona.json (ou olaria_zona.json) e, depois da fase 1, respostas.tsv (ou aws_respostas.tsv).
 * Cada endereco passa pela logica REAL do app: lista de ruas da zona (mapa aberto) + reserva do servidor
 * (IBGE + AWS, respostas ja buscadas). No PC nao existe o mapa do celular: e o caso "o celular nao achou".
 * Fase 1: anota em aws_pedidos.tsv o que o app perguntaria ao servidor. Fase 2: grava veredictos.tsv.
 */
class ValidacaoOlariaTest {

    private val base = File("build/validacao")

    @Test
    fun validarEnderecos() = runBlocking {
        val marker = File(base, "RODAR")
        assumeTrue("validacao so roda sob pedido", marker.exists())
        val sub = marker.readText().trim()
        val dir = if (sub.isEmpty()) base else File(base, sub)
        val enderecos = File(dir, "enderecos.txt")
        assumeTrue("faltam os enderecos", enderecos.exists())

        val zoneFile = File(dir, "zona.json").takeIf { it.exists() } ?: File(dir, "olaria_zona.json")
        val pts = Regex("""\[\s*(-?\d+\.\d+)\s*,\s*(-?\d+\.\d+)\s*\]""")
            .findAll(zoneFile.readText())
            .map { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }
            .toList()
        val zone = MapZone(id = 1L, name = sub.ifEmpty { "Olaria" }, mode = ZoneMode.ALLOWED, shape = ZoneShape.POLYGON, points = pts)

        // Ruas da zona pelo mesmo codigo que o app usa ao salvar a zona
        val index = OpenFreeMapStreetFetcher.buildStreetIndex(listOf(zone), emptyList())[1L]
            ?: error("nao consegui montar a lista de ruas da zona")
        File(dir, "indice.tsv").writeText(
            buildString {
                append("completo\t${index.complete}\n")
                index.internalStreets.forEach { append("interna\t$it\n") }
                index.touchingStreets.filter { it !in index.internalStreets }.forEach { append("divisa\t$it\n") }
            },
            Charsets.UTF_8
        )
        val cfg = FilterConfig(
            filterByHourlyRateEnabled = false, filterByPickupDistEnabled = false,
            mapZones = listOf(zone), streetIndex = mapOf(1L to index)
        )

        val answers = loadAnswers(File(dir, "respostas.tsv").takeIf { it.exists() } ?: File(dir, "aws_respostas.tsv"))
        val centers = loadCenters(File(dir, "bairros_centro.tsv"))
        val asked = LinkedHashMap<String, Pair<Double, Double>>()
        val ev = AreaEvaluator(null)
        ev.remoteGeocoder = { q, la, ln ->
            answers[q] ?: run {
                synchronized(asked) { asked[q] = la to ln }
                null
            }
        }
        // Centro do bairro do card (no celular vem do mapa do Google): prova "bairro vizinho", so para recusar
        ev.bairroCenterResolver = { b, _ -> centers[AddressParser.normalizeLoose(b)] ?: emptyList() }

        val out = StringBuilder()
        for (addr in enderecos.readLines(Charsets.UTF_8).map { it.trim() }.filter { it.isNotEmpty() }) {
            val parts = AddressParser.parse(addr)
            val v = ev.verdictFor(addr, cfg)
            out.append(
                listOf(
                    addr, parts.streetRaw.orEmpty(), parts.number.orEmpty(), parts.bairroRaw.orEmpty(),
                    parts.cityRaw.orEmpty(), v.kind.name, v.reason,
                    parts.canonicalQuery(withNumber = true, restrictToRj = true).orEmpty()
                ).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
            ).append('\n')
        }
        File(dir, "veredictos.tsv").writeText(out.toString(), Charsets.UTF_8)
        File(dir, "aws_pedidos.tsv").writeText(
            asked.entries.joinToString("\n") { "${it.key}\t${it.value.first}\t${it.value.second}" },
            Charsets.UTF_8
        )
    }

    /** query \t hits (hits separados por \u001e; campos por \u001f: lat,lng,rua,num,bairro,subbairro,cidade,uf,tipo,caixa) */
    private fun loadAnswers(f: File): Map<String, List<RemoteGeoHit>> {
        if (!f.exists()) return emptyMap()
        val out = HashMap<String, List<RemoteGeoHit>>()
        for (line in f.readLines(Charsets.UTF_8)) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val q = line.substring(0, tab)
            val rest = line.substring(tab + 1)
            out[q] = if (rest.isBlank()) emptyList() else rest.split('\u001e').mapNotNull { h ->
                val c = h.split('\u001f')
                if (c.size < 10) return@mapNotNull null
                fun s(i: Int) = c[i].takeIf { it.isNotBlank() }
                val box = s(9)?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 4 }
                    ?.let { b -> GeoBox(b[1], b[0], b[3], b[2]) }
                RemoteGeoHit(c[0].toDouble(), c[1].toDouble(), s(2), s(3), s(4), s(5), s(6), s(7), s(8), box)
            }
        }
        return out
    }

    /** bairro (normalizado) \t lat \t lng */
    private fun loadCenters(f: File): Map<String, List<Pair<Double, Double>>> {
        if (!f.exists()) return emptyMap()
        val out = HashMap<String, MutableList<Pair<Double, Double>>>()
        for (line in f.readLines(Charsets.UTF_8)) {
            val c = line.split('\t')
            if (c.size < 3) continue
            val la = c[1].toDoubleOrNull() ?: continue
            val ln = c[2].toDoubleOrNull() ?: continue
            out.getOrPut(c[0]) { mutableListOf() }.add(la to ln)
        }
        return out
    }
}
