package com.ligeirinho.filtrocorridas.engine

import kotlin.math.abs

/**
 * Organizador Hibrido de OCR (Amazon Nova Micro via AWS Bedrock):
 * - So dispara quando a captura/parser local encontra texto baguncado, incompleto, contaminado ou sem numero.
 * - Guarda deterministica anti-alucinacao no cliente: NENHUM numero inventado pela IA e aceito se os digitos
 *   nao existirem literalmente nas linhas de endereco do OCR bruto.
 * - A IA NUNCA toma decisao de aceitar/recusar: apenas devolve endereco limpo para AddressParser + AreaEvaluator.
 */
object AiAddressOrganizer {

    data class AiLegResult(
        val poi: String = "",
        val street: String = "",
        val number: String = "",
        val bairro: String = "",
        val city: String = "",
        val assembled: String = ""
    ) {
        fun canonicalAddress(): String {
            if (assembled.isNotBlank()) return assembled
            return listOf(poi, street, number, bairro, city).filter { it.isNotBlank() }.joinToString(", ")
        }
    }

    data class AiOfferResult(
        val pickup: AiLegResult,
        val dropoff: AiLegResult,
        val model: String = "",
        val latencyMs: Long = 0L,
        val inputTokens: Int = 0,
        val outputTokens: Int = 0,
        val cached: Boolean = false
    )

    data class RescueCheck(
        val needed: Boolean,
        val reasons: List<String>
    )

    private val streetPrefixWordRegex = Regex(
        """\b(?:rua|r\.|avenida|av\.?|avda\.?|estrada|estr\.?|travessa|tv\.?|trav\.?|rodovia|rod\.?|beco|bc\.?|viela|alameda)\b""",
        RegexOption.IGNORE_CASE
    )
    private val garbledStreetPrefixRegex = Regex(
        """(?<![a-zA-ZÀ-ÿ])(?:[a-z]?aveni[dt]a|avernida|estrad[a-z]|traves[a-z])\b""",
        RegexOption.IGNORE_CASE
    )
    private val badBairroNoiseRegex = Regex(
        """\b(?:rio\s+de\s+janeiro|ri\s+janeiro|espera\s+media|na\s+retirada|area\s+de\s+risco|min|minutos?|km|knm|rua|avenida|estrada|travessa)\b|\d{3,}""",
        RegexOption.IGNORE_CASE
    )
    private val legLeakRegex = Regex(
        """\b\d{1,3}\s*min(?:uto[s]?)?\s*\([^)]*\)""",
        RegexOption.IGNORE_CASE
    )
    private val metaLineRegex = Regex(
        """(?:r\$\s*\d|/km\b|/h\b|corridas?\b|taxa\s*99|tarifa\s+base|espera\s+media|na\s+retirada|perfil\s+|verificad|exclusivo|aceitar|tenho\s+interesse|nao\s+afeta|\b[345][.,]\d{2}\s*\(\d+\))""",
        RegexOption.IGNORE_CASE
    )
    private val legHeaderLooseRegex = Regex(
        """\b[0-9Il|!]{1,3}\s*min(?:uto[s]?)?\s*(?:\(|[•·.*\-])""",
        RegexOption.IGNORE_CASE
    )
    private val cepRegex = Regex("""\b\d{5}-?\d{3}\b""")
    private val digitTokenRegex = Regex("""\d{1,5}""")
    private val thousandsDotRegex = Regex("""(?<=\d)\.(?=\d{3}(?!\d))""")
    private val singleNumRegex = Regex("""^(?:n[o°º]?\.?\s*)?(\d{1,5})\s*[a-zA-Z]?$""")
    private val rangeNumRegex = Regex("""^(\d{1,5})\s*([-–—/])\s*(\d{1,5})$""")
    // Digito que costuma ser nome de POI/complemento (nao numero de porta perdido)
    private val nonHouseNumberContextRegex = Regex(
        """\b(?:loja|lj\.?|sala|sl\.?|bloco|bl\.?|apto?\.?|ap\.?|casa|box|lote|lt\.?|quadra|qd\.?|andar|torre|passarela|br|rj|km|linha|graus|24h|360|100%|rua|av\.?|avenida|travessa|via|posto|port[aã]o|portaria|galp[aã]o|esta[cç][aã]o|plataforma|setor|pavilh[aã]o|m[oó]dulo|pr[eé]dio|edif[ií]cio|ed\.?|conjunto|cj\.?|entrada|acesso|terminal|ponto|armaz[eé]m)\s*\d+\b|\b\d+\s*(?:graus|h|horas?|anos?|%|m\b|km\b|min\b)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Decide de forma deterministica e ultrarrapida (< 0,2 ms) se uma oferta precisa de resgate pela IA.
     * Em 95%+ das ofertas limpas retorna needed=false (custo R$ 0,00, latencia 0 ms).
     */
    fun inspect(parsed: ParsedRideOffer, rawCardLines: List<String>): RescueCheck {
        if (!parsed.isRideOffer) return RescueCheck(false, emptyList())
        val reasons = mutableListOf<String>()

        val hasNonMetaLines = rawCardLines.count { line ->
            val n = AddressParser.normalizeLoose(line)
            n.length >= 4 && !metaLineRegex.containsMatchIn(n)
        } >= 2

        val pickup = parsed.pickupAddress?.trim().orEmpty()
        val dropoff = parsed.dropoffAddress?.trim().orEmpty()

        if (pickup.isBlank() && hasNonMetaLines) reasons += "missing_pickup"
        if (dropoff.isBlank() && hasNonMetaLines) reasons += "missing_dropoff"

        if (pickup.isNotBlank()) inspectSide("pickup", pickup, reasons)
        if (dropoff.isNotBlank()) inspectSide("dropoff", dropoff, reasons)

        return RescueCheck(reasons.isNotEmpty(), reasons)
    }

    private fun inspectSide(side: String, raw: String, reasons: MutableList<String>) {
        val parts = AddressParser.parse(raw)
        val trimmed = raw.trim()

        if (trimmed.endsWith(",")) {
            reasons += "${side}_trailing_comma"
        }
        if (legLeakRegex.containsMatchIn(trimmed)) {
            reasons += "${side}_leg_header_leak"
        }
        if (parts.street == null && (streetPrefixWordRegex.containsMatchIn(trimmed) || garbledStreetPrefixRegex.containsMatchIn(trimmed))) {
            reasons += "${side}_missed_street"
        }
        if (parts.street == null && parts.poi.isNullOrBlank()) {
            // Ex.: "8108, Maré" (so bairro ou so numero+bairro)
            if (digitTokenRegex.containsMatchIn(trimmed) || trimmed.contains(",")) {
                reasons += "${side}_no_street_no_poi"
            }
        }
        if (!parts.bairroRaw.isNullOrBlank()) {
            val bNorm = AddressParser.normalizeLoose(parts.bairroRaw)
            if (bNorm == "rio" || badBairroNoiseRegex.containsMatchIn(bNorm)) {
                reasons += "${side}_noisy_bairro"
            }
        }
        // Duas ou mais vias realmente distintas misturadas na mesma linha (ignora repeticao da mesma rua no card)
        val streetMentions = streetPrefixWordRegex.findAll(trimmed).count()
        if (streetMentions >= 3) {
            reasons += "${side}_multi_street_collision"
        } else if (streetMentions == 2 && parts.street != null) {
            val segs = trimmed.replace(Regex("""\s+[-–—]\s+"""), ", ")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val distinctKeys = mutableListOf<StreetKey>()
            for (seg in segs) {
                val m = streetPrefixWordRegex.find(seg) ?: continue
                val key = AddressParser.streetKeyOf(seg.substring(m.range.first)) ?: continue
                if (distinctKeys.none { AddressParser.looseMatch(it, key) }) {
                    distinctKeys.add(key)
                }
            }
            if (distinctKeys.size >= 2) {
                reasons += "${side}_two_distinct_streets"
            }
        }
        // Rua achada mas sem numero, apesar de existir numero solto apos a rua no texto
        if (parts.street != null && !parts.hasNumber) {
            val stripped = nonHouseNumberContextRegex.replace(trimmed.replace(cepRegex, " "), " ")
            val afterStreet = parts.streetRaw?.let { sr ->
                val idx = stripped.indexOf(sr, ignoreCase = true)
                if (idx >= 0) stripped.substring(idx + sr.length) else ""
            }.orEmpty()
            if (Regex("""(?<!\d)\d{1,5}(?!\d)""").containsMatchIn(afterStreet)) {
                reasons += "${side}_unparsed_number"
            }
        }
    }

    /**
     * Recorta apenas as linhas relevantes do card da oferta (~8..16 linhas) para enviar a IA,
     * removendo topo do mapa, status bar e nosso proprio overlay (mantem custo minimo e privacidade).
     */
    fun extractCardLinesForAi(allOrderedLines: List<String>, parsed: ParsedRideOffer): List<String> {
        val base = parsed.allTexts.ifEmpty { allOrderedLines }
        val filtered = base
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { raw ->
                val norm = TextNormalizer.normalize(raw)
                raw.contains("✔") || raw.contains("✘") ||
                    RideOfferParser.COMMON_OWN_OVERLAY_MARKERS.any { norm.contains(it) } ||
                    RideOfferParser.OWN_OVERLAY_FUEL_LINE_REGEX.containsMatchIn(norm)
            }
        // Comeca a partir do primeiro cabecalho de trecho (ou da linha imediatamente anterior) para nao mandar lixo de cima
        val firstLegIdx = filtered.indexOfFirst { legHeaderLooseRegex.containsMatchIn(it) }
        val sliced = if (firstLegIdx > 0) filtered.drop((firstLegIdx - 1).coerceAtLeast(0)) else filtered
        return sliced.take(18)
    }

    /**
     * Guarda deterministica anti-alucinacao no cliente Android (revisao de 06/12):
     * - cada trecho e conferido SO contra as linhas daquele trecho (do cabecalho "N min (X km)" dele ate o proximo);
     *   sem achar os 2 cabecalhos, so contra o endereco que o parser local ja leu daquele lado (sem ele, nada entra);
     * - rua/bairro/POI: TODAS as palavras precisam existir no trecho (palavra inteira; 1 letra de erro de OCR;
     *   palavra cortada no fim da linha; titulo abreviado como Cel./Gen./Dr.);
     * - numero: precisa estar no proprio trecho, fora de preco/nota/km/CEP e de complemento (bloco, apto, lote...);
     *   se o parser ja leu o endereco daquele lado, o numero precisa estar nesse texto (a IA nao cria numero);
     * - destino da IA igual ao embarque e descartado (a IA copiou um trecho no outro).
     * Antes a conferencia usava o card inteiro: rua/numero de um trecho (ou da nota "4,95 (321)") passavam no outro.
     */
    fun validateAgainstRawOcr(
        raw: AiOfferResult,
        rawCardLines: List<String>,
        localPickup: String? = null,
        localDropoff: String? = null
    ): AiOfferResult {
        val segments = legSegments(rawCardLines)

        fun validateLeg(leg: AiLegResult, segLines: List<String>?, local: String?): AiLegResult {
            val localText = local?.trim().orEmpty()
            val anchorLines = segLines ?: listOfNotNull(localText.takeIf { it.isNotEmpty() })
            if (anchorLines.isEmpty()) return AiLegResult()
            val anchorTokens = anchorLines
                .flatMap { AddressParser.normalizeLoose(it.replace(legLeakRegex, " ")).split(" ") }
                .filter { it.isNotEmpty() }
                .toSet()
            val poi = validateText(leg.poi, anchorTokens, isStreet = false)
            val street = validateText(leg.street, anchorTokens, isStreet = true)
            val segDigits = extractAllowedAddressDigits(anchorLines)
            val allowedDigits = if (localText.isEmpty()) segDigits else segDigits intersect extractAllowedAddressDigits(listOf(localText))
            val number = if (street.isNotBlank()) validateNumber(leg.number, allowedDigits) else ""
            var bairro = validateText(leg.bairro, anchorTokens, isStreet = false)
            val city = validateText(leg.city, anchorTokens, isStreet = false)
            val bNorm = AddressParser.normalizeLoose(bairro)
            if (bNorm == "rio de janeiro" || bNorm == "ri janeiro" || bNorm == "rio" || bNorm == "rj") {
                bairro = ""
            }
            val assembled = listOf(poi, street, number, bairro, city).filter { it.isNotBlank() }.joinToString(", ")
            return AiLegResult(poi = poi, street = street, number = number, bairro = bairro, city = city, assembled = assembled)
        }

        val pickup = validateLeg(raw.pickup, segments?.first, localPickup)
        var dropoff = validateLeg(raw.dropoff, segments?.second, localDropoff)
        val dropKey = AddressParser.normalizeLoose(dropoff.canonicalAddress())
        if (dropKey.isNotEmpty()) {
            val sameAsPickup = dropKey == AddressParser.normalizeLoose(pickup.canonicalAddress()) ||
                dropKey == AddressParser.normalizeLoose(localPickup.orEmpty())
            val localSame = dropKey == AddressParser.normalizeLoose(localDropoff.orEmpty())
            if (sameAsPickup && !localSame) dropoff = AiLegResult()
        }
        return raw.copy(pickup = pickup, dropoff = dropoff)
    }

    /** Linhas de cada trecho: [cabecalho do embarque, cabecalho do destino) e [cabecalho do destino, fim). null sem os 2 cabecalhos. */
    internal fun legSegments(lines: List<String>): Pair<List<String>, List<String>>? {
        val heads = lines.indices.filter { legHeaderLooseRegex.containsMatchIn(lines[it]) }
        if (heads.size < 2) return null
        return lines.subList(heads[0], heads[1]) to lines.subList(heads[1], lines.size)
    }

    private fun extractAllowedAddressDigits(lines: List<String>): Set<String> {
        val out = HashSet<String>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            // Preco/nota/km: testa tambem no texto COM pontuacao ("r$ 23,50", "4,95 (321)", "/km"),
            // porque o normalizeLoose apaga "$ , ( )" e a regex nunca casava (06/12)
            if (metaLineRegex.containsMatchIn(TextNormalizer.normalize(line)) ||
                metaLineRegex.containsMatchIn(AddressParser.normalizeLoose(line))
            ) continue
            val cleaned = line
                .replace(legLeakRegex, " ")
                .replace(cepRegex, " ")
                .replace(thousandsDotRegex, "")
                .replace(nonHouseNumberContextRegex, " ")
            if (legHeaderLooseRegex.containsMatchIn(line) && cleaned.count { it.isLetter() } < 3) continue
            for (m in digitTokenRegex.findAll(cleaned)) {
                out.add(m.value)
            }
        }
        return out
    }

    private fun validateNumber(rawNum: String, allowedDigits: Set<String>): String {
        val s = rawNum.trim().replace(thousandsDotRegex, "")
        if (s.isEmpty()) return ""
        singleNumRegex.find(s)?.let { m ->
            val d = m.groupValues[1]
            return if (d in allowedDigits) d else ""
        }
        rangeNumRegex.find(s)?.let { m ->
            val a = m.groupValues[1]
            val sep = if (m.groupValues[2] == "/") "/" else "-"
            val b = m.groupValues[3]
            return if (a in allowedDigits && b in allowedDigits) "$a$sep$b" else ""
        }
        return ""
    }

    private fun validateText(rawVal: String, anchorTokens: Set<String>, isStreet: Boolean): String {
        val clean = rawVal.replace(Regex("""[\r\n\t]+"""), " ").replace(Regex("""\s+"""), " ").trim().take(90)
        if (clean.isEmpty()) return ""
        val norm = AddressParser.normalizeLoose(clean)
        if (norm.isEmpty()) return ""
        if (Regex("""(?:espera media|na retirada|area de risco|taxa\s*99|tarifa base|nao afeta)""").containsMatchIn(norm)) {
            return ""
        }
        val core = if (isStreet) {
            norm.replace(Regex("""^(?:rua|r|avenida|av|avda|estrada|estr|est|travessa|tv|trav|praca|pca|largo|alameda|al|rodovia|rod|beco|bc|viela|via|ladeira|servidao|caminho|praia|viaduto)\s+"""), "").trim()
        } else {
            norm
        }
        val words = core.split(" ").filter {
            (it.length >= 3 && it !in connectorWords) || (isStreet && it.matches(Regex("""^\d{1,3}$""")))
        }
        if (words.isEmpty()) {
            return if (isStreet && core.matches(Regex("""^[a-z0-9]{1,2}$""")) && core in anchorTokens) clean else ""
        }
        // TODAS as palavras precisam existir no proprio trecho (antes bastava metade, como pedaco de texto do card inteiro:
        // "Rua Sao Jose Operario" passava com "Rua Sao Jose", e "rego" casava dentro de "corrego")
        return if (words.all { isTokenGrounded(it, anchorTokens) }) clean else ""
    }

    private val connectorWords = setOf("das", "dos")

    // A IA escreve o titulo por extenso; o card costuma abreviar ("R. Cel. Moreira Cesar")
    private val titleAbbreviations: Map<String, Set<String>> = mapOf(
        "coronel" to setOf("cel", "cor"),
        "general" to setOf("gen", "gal"),
        "doutor" to setOf("dr"),
        "doutora" to setOf("dra"),
        "professor" to setOf("prof"),
        "professora" to setOf("prof", "profa"),
        "presidente" to setOf("pres", "pdte"),
        "marechal" to setOf("mal", "mar"),
        "almirante" to setOf("alm"),
        "tenente" to setOf("ten", "tte"),
        "sargento" to setOf("sgt", "sarg", "srg"),
        "capitao" to setOf("cap", "capt"),
        "comendador" to setOf("com", "comend"),
        "engenheiro" to setOf("eng", "engo"),
        "deputado" to setOf("dep"),
        "senador" to setOf("sen"),
        "vereador" to setOf("ver"),
        "visconde" to setOf("visc"),
        "conselheiro" to setOf("cons"),
        "desembargador" to setOf("des"),
        "ministro" to setOf("min"),
        "governador" to setOf("gov"),
        "monsenhor" to setOf("mons"),
        "padre" to setOf("pe", "pdr"),
        "santa" to setOf("sta"),
        "santo" to setOf("sto"),
        "senhora" to setOf("sra"),
        "nossa" to setOf("n", "ns", "nsa", "nsra"),
        "sao" to setOf("s"),
        "dom" to setOf("d"),
        "dona" to setOf("d", "da"),
        "frei" to setOf("fr")
    )

    private fun isTokenGrounded(token: String, anchorTokens: Set<String>): Boolean {
        if (token in anchorTokens) return true
        titleAbbreviations[token]?.let { abbr -> if (abbr.any { it in anchorTokens }) return true }
        if (token.length >= 4) {
            for (rt in anchorTokens) {
                // 1 letra de erro de OCR
                if (rt.length >= 4 && editDistAtMost1(token, rt)) return true
                // palavra cortada no fim da linha do card ("Leopoldi" -> "Leopoldina")
                if (rt.length >= 5 && token.startsWith(rt)) return true
            }
        }
        return false
    }

    private fun editDistAtMost1(a: String, b: String): Boolean {
        if (a == b) return true
        if (abs(a.length - b.length) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++; j++
            } else {
                edits++
                if (edits > 1) return false
                when {
                    a.length > b.length -> i++
                    b.length > a.length -> j++
                    else -> { i++; j++ }
                }
            }
        }
        return true
    }

    /**
     * Aplica o resultado validado da IA SOMENTE onde melhora objetivamente o endereco capturado localmente
     * (nunca regride um endereco que ja tinha rua + numero + bairro limpos).
     */
    fun applyValidatedResult(parsed: ParsedRideOffer, validated: AiOfferResult): ParsedRideOffer {
        val newPickup = pickBetterAddress(parsed.pickupAddress, validated.pickup.canonicalAddress())
        val newDropoff = pickBetterAddress(parsed.dropoffAddress, validated.dropoff.canonicalAddress())
        if (newPickup == parsed.pickupAddress && newDropoff == parsed.dropoffAddress) return parsed
        val candidates = buildList {
            if (!newDropoff.isNullOrBlank()) add(newDropoff)
            if (!newPickup.isNullOrBlank()) add(newPickup)
            parsed.addressCandidates.forEach { if (it != newPickup && it != newDropoff) add(it) }
        }
        return parsed.copy(
            pickupAddress = newPickup,
            dropoffAddress = newDropoff,
            addressCandidates = candidates
        )
    }

    private fun pickBetterAddress(current: String?, aiCandidate: String): String? {
        if (aiCandidate.isBlank()) return current
        if (current.isNullOrBlank()) return aiCandidate
        val curScore = addressQualityScore(current)
        val aiScore = addressQualityScore(aiCandidate)
        return if (aiScore > curScore) aiCandidate else current
    }

    internal fun addressQualityScore(raw: String): Int {
        val parts = AddressParser.parse(raw)
        var score = 0
        if (parts.street != null) score += 40
        if (parts.hasNumber) score += 30
        if (!parts.bairro.isNullOrBlank()) score += 15
        if (!parts.poi.isNullOrBlank()) score += 8
        // Penalidades por sujeira/anomalia
        val trimmed = raw.trim()
        if (trimmed.endsWith(",")) score -= 12
        if (legLeakRegex.containsMatchIn(trimmed)) score -= 25
        if (!parts.bairroRaw.isNullOrBlank()) {
            val bNorm = AddressParser.normalizeLoose(parts.bairroRaw)
            if (bNorm == "rio" || badBairroNoiseRegex.containsMatchIn(bNorm)) score -= 22
        }
        val streetMentions = streetPrefixWordRegex.findAll(trimmed).count()
        if (streetMentions >= 3) score -= 25
        else if (streetMentions == 2) {
            val segs = trimmed.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val distinctKeys = segs.mapNotNull { seg ->
                if (streetPrefixWordRegex.containsMatchIn(seg)) AddressParser.streetKeyOf(seg)?.core else null
            }.distinct()
            if (distinctKeys.size >= 2) score -= 20
        }
        if (parts.street == null && (streetPrefixWordRegex.containsMatchIn(trimmed) || garbledStreetPrefixRegex.containsMatchIn(trimmed))) {
            score -= 18
        }
        return score
    }
}
