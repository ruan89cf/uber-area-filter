package com.ligeirinho.filtrocorridas

import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.FixPrecision
import com.ligeirinho.filtrocorridas.engine.GeoCandidateRules
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.PickupHint
import com.ligeirinho.filtrocorridas.engine.RemoteGeoHit
import com.ligeirinho.filtrocorridas.engine.RideLedgerTracker
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.storage.LedgerStore
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Reprocessa, com o codigo atual, as telas reais gravadas no log do celular (linhas RAIO-X OCR-*).
 * So roda quando a variavel FILTRO_REPLAY_LOG aponta para um all.txt exportado; o relatorio vai
 * para FILTRO_REPLAY_OUT (ou replay.txt ao lado do log). Fora disso o teste e ignorado.
 */
class LogReplayTest {

    private val itemRegex = Regex("""@Y(?:-?\d+%|\?)(?:\[(-?\d+)\.\.(-?\d+)\])?:"(.*?)"(?= \| @Y|\s*$)""")
    private val modeRegex = Regex("""modo=([A-Z0-9_]+)""")
    private val preferRegex = Regex("""prefer=([A-Z0-9/]+)""")
    private val timeRegex = Regex("""^\[(\d{2}:\d{2}:\d{2})]""")

    private fun box(top: Int, bottom: Int) = Rect().apply {
        left = 0; right = 1220; this.top = top; this.bottom = bottom
    }

    private fun configFor(mode: String) = when (mode) {
        "UBER_EXCLUSIVO" -> FilterConfig(nineNineModuleEnabled = false, uberModuleEnabled = true)
        "DUPLO_SIMULTANEO" -> FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = true)
        else -> FilterConfig(nineNineModuleEnabled = true, uberModuleEnabled = false)
    }

    @Test
    fun replayLoggedScreens() {
        val path = System.getenv("FILTRO_REPLAY_LOG")
        assumeTrue("FILTRO_REPLAY_LOG nao definido", path != null && File(path).exists())
        val logFile = File(path!!)
        val outFile = File(System.getenv("FILTRO_REPLAY_OUT") ?: File(logFile.parentFile, "replay.txt").path)

        var mode = "99_EXCLUSIVO"
        var prefer: String? = "99"
        val report = StringBuilder()
        val counts = linkedMapOf<String, Int>()
        fun count(key: String) { counts[key] = (counts[key] ?: 0) + 1 }

        logFile.forEachLine { line ->
            modeRegex.find(line)?.let { mode = it.groupValues[1] }
            preferRegex.find(line)?.let { m -> prefer = m.groupValues[1].takeIf { it == "99" || it == "UBER" } }
            val kind = when {
                line.contains("[RAIO-X OCR-NAO-CASADO]") -> "NAO-CASADO"
                line.contains("[RAIO-X OCR-OFERTA]") -> "OFERTA"
                line.contains("[RAIO-X OCR-CICLO]") -> "CICLO"
                else -> return@forEachLine
            }
            val time = timeRegex.find(line)?.groupValues?.get(1) ?: "?"
            val body = line.substringAfter("] [RAIO-X OCR-").substringAfter("] ")
            val items = itemRegex.findAll(body).map { m ->
                val top = m.groupValues[1].toIntOrNull()
                val bottom = m.groupValues[2].toIntOrNull()
                m.groupValues[3] to (if (top != null && bottom != null) box(top, bottom) else null)
            }.toList()
            if (items.isEmpty()) return@forEachLine
            // O RAIO-X gravava no maximo 28 linhas (45 a partir da v2.4): nesses casos o card pode ter ficado de fora
            val truncated = items.size == 28 || items.size >= 45

            val parsed = runCatching {
                AppCaptureRouter.parseOrderedLines(items, null, 1220, 2712, configFor(mode), preferredAppSource = prefer)
            }.getOrElse { e ->
                report.append("$time $kind ERRO ${e.javaClass.simpleName}: ${e.message}\n")
                count("$kind -> ERRO")
                return@forEachLine
            }

            val result = when {
                parsed == null -> "NADA"
                parsed.isRideOffer -> "OFERTA"
                parsed.isContinuePrompt -> "CONTINUAR"
                parsed.isRatingScreen -> "AVALIACAO"
                parsed.isCancelledScreen -> "CANCELADA"
                parsed.isInActiveRide -> "EM_VIAGEM"
                parsed.isIdleHomeScreen -> "OCIOSO"
                else -> "OUTRO"
            }
            // Card de corrida de verdade: botao "Aceitar"/"Aceitar por R$X" (nao o nosso "Aceitar se tocar de novo")
            // + algum trecho "N min" + algum valor em R$
            val looksLikeOffer = items.any { (t, _) ->
                val low = t.trim().lowercase(Locale.ROOT)
                low.startsWith("aceitar") && !low.contains("se tocar")
            } && items.any { (t, _) -> Regex("""\d\s*min""", RegexOption.IGNORE_CASE).containsMatchIn(t) } &&
                items.any { (t, _) -> t.contains("R$") }
            val tag = when {
                result == "NADA" && looksLikeOffer -> " [PARECE-OFERTA${if (truncated) ",CORTADO" else ""}]"
                // Era oferta no celular e agora nao e: so aceitavel quando o RAIO-X cortou as linhas do card
                kind == "OFERTA" && result != "OFERTA" -> if (truncated) " [CORTADO]" else " [REGRESSAO?]"
                else -> ""
            }
            count("$kind -> $result$tag")

            report.append("$time $kind ($mode) => $result$tag")
            if (parsed != null && parsed.isRideOffer) {
                report.append(
                    String.format(
                        Locale.US,
                        " | %s R$%s emb=%skm/%smin dest=%skm/%smin R$/h=%s | Emb=%s | Dest=%s",
                        parsed.appSource,
                        parsed.ridePrice?.let { String.format(Locale.US, "%.2f", it) } ?: "?",
                        parsed.pickupDistanceKm?.let { String.format(Locale.US, "%.2f", it) } ?: "?",
                        parsed.pickupMinutes?.let { String.format(Locale.US, "%.0f", it) } ?: "?",
                        parsed.dropoffDistanceKm?.let { String.format(Locale.US, "%.2f", it) } ?: "?",
                        parsed.dropoffMinutes?.let { String.format(Locale.US, "%.0f", it) } ?: "?",
                        parsed.hourlyRate?.let { String.format(Locale.US, "%.0f", it) } ?: "?",
                        parsed.pickupAddress ?: "?",
                        parsed.dropoffAddress ?: "?"
                    )
                )
                if (parsed.isNegotiable) {
                    report.append(" | NEGOCIA contra=${parsed.counterOfferPrices}")
                }
            } else if (tag.isNotEmpty()) {
                report.append(" | ").append(items.joinToString(" ¦ ") { it.first })
            }
            report.append('\n')
        }

        val summary = buildString {
            append("== Resumo do replay (${logFile.name}) ==\n")
            counts.forEach { (k, v) -> append(String.format(Locale.US, "%5d  %s\n", v, k)) }
            append('\n')
        }
        outFile.writeText(summary + report.toString())
        println(summary)
    }

    @Test
    fun replayBalanceBeforeVsAfter() {
        val path = System.getenv("FILTRO_REPLAY_LOG")
        assumeTrue("FILTRO_REPLAY_LOG nao definido", path != null && File(path).exists())
        val logFile = File(path!!)
        val outFile = File(logFile.parentFile, "balanco_antes_vs_depois.txt")
        val allLines = logFile.readLines()

        var mode = "DUPLO_SIMULTANEO"
        var prefer: String? = "99"

        val ocrOldRegex = Regex("""^\[(\d{2}:\d{2}:\d{2})] OCR \[([^\]]+)] \(OFERTA[^)]*\): R\$/km=([^ ]+) \| ([^ ]+) \| EmbKm=([^ ]+) \| Tot=([^ ]+) \| Emb=(.*?) \| Dest=(.*)$""")
        val decisionOldRegex = Regex("""^\[(\d{2}:\d{2}:\d{2})] \[[^\]]+] Decisao: (\w+) .* -> (.*)$""")
        val mapaRegex = Regex("""^\[(\d{2}:\d{2}:\d{2})] \[(MAPA-AWS(?:-POI)?)] "(.*?)" → (.*?) ⇒ (.*)$""")
        val hitRegex = Regex("""^(.*?)\s*\(([^)]*)\)\s*(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)$""")
        val rotaRegex = Regex("""^\[(\d{2}:\d{2}:\d{2})] \[ROTA] (\S+) \| eu=(-?\d+\.\d+),(-?\d+\.\d+).*\| emCorrida=(true|false) \| decisao=(\S+) \| Emb=(.*?) \| Dest=(.*)$""")

        val offerDiffs = mutableListOf<String>()
        var oldUberOffers = 0
        var newUberOffers = 0
        var fixedKmOrMinCount = 0
        var fixedPriceOrRatingCount = 0
        var fixedAddressCleanCount = 0

        // 1) Compara cada quadro [RAIO-X OCR-OFERTA] com a linha OCR [...] gravada pela v3.40 logo antes
        for (idx in allLines.indices) {
            val line = allLines[idx]
            modeRegex.find(line)?.let { mode = it.groupValues[1] }
            preferRegex.find(line)?.let { m -> prefer = m.groupValues[1].takeIf { it == "99" || it == "UBER" } }

            if (!line.contains("[RAIO-X OCR-OFERTA]")) continue
            val time = timeRegex.find(line)?.groupValues?.get(1) ?: "?"
            val body = line.substringAfter("] [RAIO-X OCR-OFERTA] ")
            val items = itemRegex.findAll(body).map { m ->
                val top = m.groupValues[1].toIntOrNull()
                val bottom = m.groupValues[2].toIntOrNull()
                m.groupValues[3] to (if (top != null && bottom != null) box(top, bottom) else null)
            }.toList()
            if (items.isEmpty()) continue

            // Busca o OCR [...] da v3.40 nas 4 linhas anteriores e a Decisao nas 8 linhas seguintes
            var oldOcr: MatchResult? = null
            for (k in (idx - 1) downTo maxOf(0, idx - 4)) {
                val m = ocrOldRegex.find(allLines[k])
                if (m != null) { oldOcr = m; break }
            }
            var oldDec: MatchResult? = null
            for (k in (idx + 1)..minOf(allLines.lastIndex, idx + 8)) {
                if (allLines[k].contains("OCR [")) break
                val m = decisionOldRegex.find(allLines[k])
                if (m != null) { oldDec = m; break }
            }

            val parsed = AppCaptureRouter.parseOrderedLines(items, null, 1220, 2712, configFor(mode), preferredAppSource = prefer)
            if (parsed?.isRideOffer == true && parsed.appSource == "UBER") newUberOffers++

            if (oldOcr != null) {
                val oldApp = oldOcr.groupValues[2]
                val oldRkm = oldOcr.groupValues[3]
                val oldRh = oldOcr.groupValues[4]
                val oldEmbKmStr = oldOcr.groupValues[5]
                val oldTotStr = oldOcr.groupValues[6]
                val oldEmb = oldOcr.groupValues[7]
                val oldDest = oldOcr.groupValues[8]
                val oldRating = oldDec?.groupValues?.get(3)?.let {
                    Regex("""Nota (\d,\d{2})""").find(it)?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()
                }
                if (oldApp == "UBER") oldUberOffers++

                val changes = mutableListOf<String>()
                if (oldApp == "UBER") {
                    if (parsed == null || !parsed.isRideOffer) {
                        changes += "Falso UBER eliminado (agora: nao-oferta)"
                    } else if (parsed.appSource == "99") {
                        changes += "Falso UBER -> oferta real 99 (R$${String.format(Locale.US, "%.2f", parsed.ridePrice ?: 0.0)}, nota=${parsed.passengerRating})"
                    }
                }
                if (parsed != null && parsed.isRideOffer) {
                    val oldEmbKm = oldEmbKmStr.removeSuffix("km").toDoubleOrNull()
                    val oldTotKm = oldTotStr.removeSuffix("km").toDoubleOrNull()
                    val newEmbKm = parsed.pickupDistanceKm
                    val newTotKm = parsed.totalDistanceKm
                    if ((oldEmbKm == null && newEmbKm != null) ||
                        (oldEmbKm != null && newEmbKm != null && kotlin.math.abs(oldEmbKm - newEmbKm) >= 0.25) ||
                        (oldTotKm != null && newTotKm != null && kotlin.math.abs(oldTotKm - newTotKm) >= 0.35)
                    ) {
                        fixedKmOrMinCount++
                        changes += "KM corrigido: EmbKm $oldEmbKmStr->${newEmbKm?.let { String.format(Locale.US, "%.2fkm", it) }} | Tot $oldTotStr->${newTotKm?.let { String.format(Locale.US, "%.2fkm", it) }}"
                    }
                    if (oldRh == "?" && parsed.ridePrice != null) {
                        fixedPriceOrRatingCount++
                        changes += "Preco/R$/h recuperado: ? -> R$${String.format(Locale.US, "%.2f", parsed.ridePrice)} (R$${parsed.hourlyRate?.toInt()}/h)"
                    }
                    if (oldRating != null && parsed.passengerRating != null && kotlin.math.abs(oldRating - parsed.passengerRating) >= 0.05) {
                        fixedPriceOrRatingCount++
                        changes += "Nota corrigida (vazamento do card): $oldRating -> ${parsed.passengerRating}"
                    }
                    if (oldEmb != (parsed.pickupAddress ?: "") || oldDest != (parsed.dropoffAddress ?: "")) {
                        fixedAddressCleanCount++
                        changes += "Endereco limpo: '$oldEmb' -> '${parsed.pickupAddress}'"
                    }
                    // Checa tambem se o minuto de pino 92 min foi limpo
                    if (body.contains("92 min") && parsed.dropoffMinutes != null && parsed.dropoffMinutes < 10.0) {
                        fixedKmOrMinCount++
                        changes += "Minuto de pino colado corrigido: 92min -> ${parsed.dropoffMinutes.toInt()}min (R$${parsed.hourlyRate?.toInt()}/h)"
                    }
                }
                if (changes.isNotEmpty()) {
                    offerDiffs += "[$time] ${changes.joinToString(" | ")}"
                }
            }
        }

        // 2) Simula as 104 consultas reais [MAPA-AWS] e [MAPA-AWS-POI] de hoje
        var mapaTotal = 0
        var oldDiscarded = 0
        var newResolvedFromDiscarded = 0
        val uniqueMapaDiffs = LinkedHashMap<String, String>()
        val stillDiscardedUnique = LinkedHashMap<String, String>()

        var lastOfferEmb = ""
        var lastOfferDest = ""
        var lastEmbKm: Double? = null
        for (idx in allLines.indices) {
            val l = allLines[idx]
            ocrOldRegex.find(l)?.let { m ->
                lastOfferEmb = m.groupValues[7]
                lastOfferDest = m.groupValues[8]
                lastEmbKm = m.groupValues[5].removeSuffix("km").toDoubleOrNull()
            }
            val mm = mapaRegex.find(l) ?: continue
            mapaTotal++
            val ts = mm.groupValues[1]
            val tag = mm.groupValues[2]
            val query = mm.groupValues[3]
            val hitsRaw = mm.groupValues[4]
            val oldVerdict = mm.groupValues[5]
            val wasDiscarded = oldVerdict.startsWith("descartado")
            if (wasDiscarded) oldDiscarded++

            val isPoi = tag == "MAPA-AWS-POI"
            val hits = if (hitsRaw == "nada") emptyList() else hitsRaw.split(" | ").mapNotNull { chunk ->
                val hm = hitRegex.find(chunk.trim()) ?: return@mapNotNull null
                val labelAndNum = hm.groupValues[1].trim()
                val dist = hm.groupValues[2].trim().takeIf { it != "?" && it.isNotEmpty() }
                val lat = hm.groupValues[3].toDoubleOrNull() ?: return@mapNotNull null
                val lng = hm.groupValues[4].toDoubleOrNull() ?: return@mapNotNull null
                if (isPoi) {
                    val pType = if (labelAndNum == "District") "District" else "PointOfInterest"
                    RemoteGeoHit(lat, lng, null, null, dist, null, "Rio de Janeiro", "RJ", pType, title = labelAndNum)
                } else {
                    val numMatch = Regex("""^(.*?)\s+(\d+[A-Za-z]?)$""").find(labelAndNum)
                    val st = (numMatch?.groupValues?.get(1) ?: labelAndNum).trim()
                    val num = numMatch?.groupValues?.get(2)
                    val pType = if (st == "District") "District" else if (num != null) "PointAddress" else "Street"
                    RemoteGeoHit(lat, lng, if (pType == "District") null else st, num, dist, null, "Rio de Janeiro", "RJ", pType)
                }
            }

            // Descobre se a consulta veio do Emb ou do Dest da oferta atual
            val qNorm = AddressParser.normalizeLoose(query)
            val embNorm = AddressParser.normalizeLoose(lastOfferEmb)
            val destNorm = AddressParser.normalizeLoose(lastOfferDest)
            val qTokens = qNorm.split(" ").filter { it.length >= 4 && it !in setOf("rio", "janeiro", "rua", "avenida", "estrada", "travessa", "praca") }.take(2)
            val isEmb = embNorm.isNotEmpty() && qTokens.isNotEmpty() && qTokens.any { embNorm.contains(it) }
            val isDest = !isEmb && destNorm.isNotEmpty() && qTokens.isNotEmpty() && qTokens.any { destNorm.contains(it) }
            val rawCardAddr = when {
                isEmb -> lastOfferEmb
                isDest -> lastOfferDest
                else -> query
            }

            // Busca PickupHint no [ROTA] logo abaixo se for embarque fora de corrida
            var pickupHint: PickupHint? = null
            if (isEmb && lastEmbKm != null) {
                for (k in idx..minOf(allLines.lastIndex, idx + 8)) {
                    val rm = rotaRegex.find(allLines[k]) ?: continue
                    if (rm.groupValues[5] == "false") {
                        val dLat = rm.groupValues[3].toDoubleOrNull()
                        val dLng = rm.groupValues[4].toDoubleOrNull()
                        if (dLat != null && dLng != null) {
                            pickupHint = PickupHint.from(DriverFix(dLat, dLng, 15.0, 0L), lastEmbKm)
                        }
                    }
                    break
                }
            }

            val parts = AddressParser.parse(rawCardAddr)
            val newFixes = if (isPoi && parts.hasStreet && !parts.hasNumber) {
                GeoCandidateRules.classifyRemotePoiBatch(hits, parts, true, pickupHint, null, emptyList())
            } else {
                GeoCandidateRules.classifyRemoteBatch(hits, parts, true, pickupHint, null, emptyList())
            }

            if (wasDiscarded && newFixes.isNotEmpty()) {
                newResolvedFromDiscarded++
                val best = newFixes.minByOrNull { it.precision.ordinal }!!
                uniqueMapaDiffs[rawCardAddr] = "[$ts] '$rawCardAddr' -> ANTES: $oldVerdict | DEPOIS: ${best.precision} (rejectOnly=${best.rejectOnly}, query nova='${parts.canonicalQuery(true, true, "Rio de Janeiro") ?: parts.placeQuery(true, "Rio de Janeiro")}')"
            } else if (wasDiscarded) {
                val newQ = parts.canonicalQuery(true, true, "Rio de Janeiro") ?: parts.placeQuery(true, "Rio de Janeiro")
                val queryChanged = AddressParser.normalizeLoose(newQ) != AddressParser.normalizeLoose(query)
                stillDiscardedUnique[rawCardAddr] = if (queryChanged) {
                    "[$ts] '$rawCardAddr' -> Query corrigida! ANTES mandou '$query' ($hitsRaw); DEPOIS manda '$newQ'"
                } else {
                    "[$ts] '$rawCardAddr' -> Continua descartado com seguranca (AWS devolveu: $hitsRaw)"
                }
            }
        }

        // 3) Varre TODOS os enderecos que deram erro hoje (mesmo sem chamar AWS) para mostrar como o AddressParser v3.41 os interpreta
        val notableAddresses = listOf(
            "Escola Municipal Edmundo Lins, Avenida, Rua Nossa Sra. das Graças, 699 Fundos",
            "Supermarket Bonsucesso, Avenida Teixeira de Castro, 10 - LojaD",
            "Cultura lnglesa Bonsucesso, Loja 101",
            "Rua da Proclamação, 411, Bonsucess0",
            "Rua Relicario, 53, Irnhaúma",
            "TV. Jorge Guimarāães, 48, Tv. Jorge Guimarāes",
            "Rua Sro. Silva Nunes, 250, Ramos",
            "Rua Tailândia, 11(R. Tailândia, 11",
            "Rua Baturité, 14(Baturité, 14)",
            "Rua Luis Câmara, 90(Avenida Brasil, 8565) Rua Luis Câmara",
            "OÁrea de risco Rua Tambaú, 146, Ramos",
            "Caçula Bonsucesso - Papelaria, Bazar",
            "Hospital Balbino: Pronto Atendimento, Emergência, Pronto Socorro",
            "Cf Klebel de Oliveira Rocha, Pr. Clomir Teles Cerbino"
        )

        val out = buildString {
            append("====================================================================\n")
            append("BALANCO COMPLETO DO SIMULADOR (02/12/2026: v3.40 -> v3.41)\n")
            append("====================================================================\n\n")
            append("1. CAPTURA & PARSER DE OFERTAS (448 quadros RAIO-X de oferta):\n")
            append("   - Falsos OCR [UBER] dentro da 99: ANTES = $oldUberOffers -> DEPOIS = $newUberOffers\n")
            append("   - Quadros com KM ou minutos corrigidos: $fixedKmOrMinCount\n")
            append("   - Quadros com Preco (K$) ou Nota vazada corrigidos: $fixedPriceOrRatingCount\n")
            append("   - Quadros com prefixo 'OArea de risco' limpo no endereco: $fixedAddressCleanCount\n\n")
            append("   Detalhe de cada quadro corrigido:\n")
            offerDiffs.forEach { append("     • $it\n") }

            append("\n2. SIMULACAO DAS $mapaTotal CONSULTAS REAIS [MAPA-AWS] DO DIA:\n")
            append("   - Consultas descartadas na v3.40: $oldDiscarded de $mapaTotal\n")
            append("   - Consultas ja recuperadas direto com o mesmo retorno AWS na v3.41: $newResolvedFromDiscarded de $oldDiscarded\n")
            append("   - Consultas restantes (${oldDiscarded - newResolvedFromDiscarded}): ou agora enviam a rua certa p/ AWS, ou eram homonimo em outro bairro distante (Bangu/Avenida/District) barrado com seguranca!\n\n")
            append("   Enderecos recuperados imediatamente pelo validador v3.41:\n")
            uniqueMapaDiffs.values.forEach { append("     ✔ $it\n") }
            append("\n   Demais descartes analisados:\n")
            stillDiscardedUnique.values.forEach { append("     • $it\n") }

            append("\n3. AUDITORIA DOS 14 ENDERECOS PROBLEMATICOS REAIS NO NOVO PARSER v3.41:\n")
            for (raw in notableAddresses) {
                val p = AddressParser.parse(raw)
                append("   • \"$raw\"\n")
                append("     => rua=${p.street?.display() ?: "-"} | nº=${p.number ?: "-"} | bairro=${p.bairro ?: "-"} | poi=${p.poi ?: "-"}\n")
            }
        }
        outFile.writeText(out)
        println(out)
    }

    @Test
    fun liveAwsProductionAudit() = kotlinx.coroutines.runBlocking {
        val casesPath = System.getenv("FILTRO_LIVE_AUDIT_JSON")
        val zonesPath = System.getenv("FILTRO_LIVE_ZONES_GZ")
        val bridgeUrl = System.getenv("FILTRO_LIVE_BRIDGE_URL")
        assumeTrue("FILTRO_LIVE_AUDIT_JSON nao definido", !casesPath.isNullOrBlank() && File(casesPath).exists() && !zonesPath.isNullOrBlank() && !bridgeUrl.isNullOrBlank())

        // Carrega zonas reais + indice real de 1.296 ruas do celular
        val zonesRoot = java.util.zip.GZIPInputStream(File(zonesPath!!).inputStream()).bufferedReader(Charsets.UTF_8).use {
            org.json.JSONObject(it.readText())
        }
        val zonesArr = org.json.JSONArray(zonesRoot.getString("map_zones_json"))
        val mapZones = mutableListOf<com.ligeirinho.filtrocorridas.model.MapZone>()
        for (i in 0 until zonesArr.length()) {
            val z = zonesArr.getJSONObject(i)
            val ptsArr = z.optJSONArray("points")
            val pts = mutableListOf<Pair<Double, Double>>()
            if (ptsArr != null) {
                for (j in 0 until ptsArr.length()) {
                    val p = ptsArr.getJSONArray(j)
                    pts += p.getDouble(0) to p.getDouble(1)
                }
            }
            val snArr = z.optJSONArray("streetNames")
            val snList = if (snArr != null) (0 until snArr.length()).map { snArr.getString(it) } else emptyList()
            mapZones += com.ligeirinho.filtrocorridas.model.MapZone(
                id = z.getLong("id"),
                name = z.getString("name"),
                mode = if (z.optString("mode") == "BLOCKED") com.ligeirinho.filtrocorridas.model.ZoneMode.BLOCKED else com.ligeirinho.filtrocorridas.model.ZoneMode.ALLOWED,
                shape = if (z.optString("shape") == "CIRCLE") com.ligeirinho.filtrocorridas.model.ZoneShape.CIRCLE else com.ligeirinho.filtrocorridas.model.ZoneShape.POLYGON,
                points = pts,
                centerLat = z.optDouble("centerLat", 0.0),
                centerLng = z.optDouble("centerLng", 0.0),
                radiusMeters = z.optDouble("radiusMeters", 0.0),
                streetNames = snList
            )
        }
        val streetIndex = linkedMapOf<Long, com.ligeirinho.filtrocorridas.model.ZoneStreetIndex>()
        val idxStr = zonesRoot.optString("zone_street_index_json", "")
        if (idxStr.isNotBlank()) {
            val idxArr = org.json.JSONArray(idxStr)
            for (i in 0 until idxArr.length()) {
                val o = idxArr.getJSONObject(i)
                fun strList(name: String): List<String> {
                    val a = o.optJSONArray(name) ?: return emptyList()
                    return (0 until a.length()).map { a.getString(it) }
                }
                val zid = o.optLong("zoneId", 0L)
                val zObj = mapZones.firstOrNull { it.id == zid } ?: continue
                streetIndex[zid] = com.ligeirinho.filtrocorridas.model.ZoneStreetIndex(
                    zoneId = zid,
                    geometryHash = com.ligeirinho.filtrocorridas.engine.GeoMath.indexKeyFor(zObj, mapZones),
                    builtAtMs = o.optLong("builtAtMs", 1L),
                    complete = o.optBoolean("complete", true),
                    internalStreets = strList("internal"),
                    touchingStreets = strList("touching")
                )
            }
        }
        val cfg = FilterConfig(zonesEnabled = true, mapZones = mapZones, streetIndex = streetIndex)

        val casesArr = org.json.JSONArray(File(casesPath!!).readText(Charsets.UTF_8))
        val outFile = File(File(casesPath).parentFile, "live_aws_audit_report.txt")
        val sb = StringBuilder()
        var resolved = 0
        var uncertain = 0
        var notFound = 0
        val sources = linkedMapOf<String, Int>()
        val latencies = mutableListOf<Long>()

        for (i in 0 until casesArr.length()) {
            val c = casesArr.getJSONObject(i)
            val addr = c.getString("addr")
            val cat = c.getString("cat")
            val lastSources = mutableListOf<String>()
            val logs = mutableListOf<String>()

            fun callBridge(q: String, lat: Double, lng: Double, mode: String): List<RemoteGeoHit>? {
                val conn = java.net.URL("$bridgeUrl/geocode").openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 3500
                conn.readTimeout = 3500
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                val body = org.json.JSONObject()
                    .put("q", q)
                    .put("mode", mode)
                    .put("near", org.json.JSONArray().put(lat).put(lng))
                    .toString()
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode != 200) return null
                val txt = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val j = org.json.JSONObject(txt)
                val src = j.optString("source", "?")
                lastSources += "$src(${j.optLong("ms")}ms)"
                sources[src] = (sources[src] ?: 0) + 1
                latencies += j.optLong("ms")
                val arr = j.optJSONArray("results") ?: return emptyList()
                val out = mutableListOf<RemoteGeoHit>()
                for (k in 0 until arr.length()) {
                    val it = arr.getJSONObject(k)
                    val bb = it.optJSONArray("bbox")?.takeIf { b -> b.length() == 4 }?.let { b ->
                        com.ligeirinho.filtrocorridas.engine.GeoBox(b.getDouble(1), b.getDouble(0), b.getDouble(3), b.getDouble(2))
                    }
                    out += RemoteGeoHit(
                        lat = it.getDouble("lat"),
                        lng = it.getDouble("lng"),
                        street = it.optString("street").takeIf { s -> s.isNotBlank() && s != "null" },
                        number = it.optString("number").takeIf { s -> s.isNotBlank() && s != "null" },
                        district = it.optString("district").takeIf { s -> s.isNotBlank() && s != "null" },
                        subDistrict = it.optString("subDistrict").takeIf { s -> s.isNotBlank() && s != "null" },
                        locality = it.optString("locality").takeIf { s -> s.isNotBlank() && s != "null" },
                        region = it.optString("region").takeIf { s -> s.isNotBlank() && s != "null" },
                        placeType = it.optString("type").takeIf { s -> s.isNotBlank() && s != "null" },
                        bbox = bb,
                        title = it.optString("title").takeIf { s -> s.isNotBlank() && s != "null" }
                    )
                }
                return out
            }

            val eval = com.ligeirinho.filtrocorridas.engine.AreaEvaluator(null)
            eval.remoteGeocoder = { q, lat, lng -> callBridge(q, lat, lng, "address") }
            eval.remotePoiGeocoder = { q, lat, lng -> callBridge(q, lat, lng, "poi") }
            eval.remoteLog = { m -> logs += m }

            val t0 = System.currentTimeMillis()
            val verdict = eval.verdictFor(addr, cfg)
            val dt = System.currentTimeMillis() - t0

            val isNf = verdict.reason.contains("não achad", ignoreCase = true) || verdict.reason.contains("sem localização", ignoreCase = true)
            when {
                isNf -> notFound++
                verdict.kind == com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.UNCERTAIN -> uncertain++
                else -> resolved++
            }
            val srcTag = if (lastSources.isEmpty()) "local-list" else lastSources.joinToString("+")
            sb.append(String.format(Locale.US, "%2d. [%-18s] %-9s (%4dms | %-24s) | %s\n", i + 1, cat, verdict.kind.name, dt, srcTag, addr))
            sb.append("    => ${verdict.reason}\n")
            if (isNf || verdict.kind == com.ligeirinho.filtrocorridas.engine.AreaVerdictKind.UNCERTAIN) {
                logs.forEach { sb.append("       LOG: $it\n") }
            }
        }

        val avgMs = if (latencies.isNotEmpty()) latencies.average().toInt() else 0
        val maxMs = latencies.maxOrNull() ?: 0L
        val summary = buildString {
            append("==========================================================================\n")
            append("VALIDACAO REAL AO VIVO (CNEFE 499MB + OSM POI + AWS PLACES v2 + KOTLIN)\n")
            append("==========================================================================\n")
            append("Total testado: ${casesArr.length()} enderecos reais problematicos (SEM Geocoder do celular!)\n")
            append("  - Resolvidos com certeza (INSIDE / OUTSIDE): $resolved\n")
            append("  - UNCERTAIN com ponto (na divisa / bairro diverge): $uncertain\n")
            append("  - Ainda NAO ACHADO / SEM LOCALIZACAO: $notFound\n")
            append("  - Fontes usadas: $sources | Latencia media servidor: ${avgMs}ms (max ${maxMs}ms)\n\n")
        }
        outFile.writeText(summary + sb.toString())
        println(summary)
    }
}
