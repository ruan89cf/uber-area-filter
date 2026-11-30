package com.ligeirinho.filtrocorridas.engine

/**
 * Endereco do card (Uber/99) quebrado em partes:
 *   "CAPS III Fernando Diniz, Rua Leopoldina Rego, 754 - Penha"
 *     -> poi = "CAPS III Fernando Diniz", rua = "Rua Leopoldina Rego", numero = "754", bairro = "penha"
 *   "Rua Cuba, Penha, Rio de Janeiro" -> rua = "Rua Cuba", numero = null, bairro = "penha"
 *   "Olaria, Rio de Janeiro"           -> so bairro = "olaria"
 *
 * Tudo aqui e Kotlin puro (testavel no JVM sem Android).
 */
data class AddressParts(
    val raw: String,
    val poi: String?,
    val streetRaw: String?,
    val street: StreetKey?,
    val number: String?,
    val bairroRaw: String?,
    val bairro: String?,
    val cityRaw: String?,
    val city: String?,
    /** Largura de faixa de numero quando o card traz intervalo ("423-491" -> span = 68). */
    val numberRangeSpan: Int = 0
) {
    val hasStreet: Boolean get() = street != null
    val hasNumber: Boolean get() = !number.isNullOrBlank()

    /**
     * Consulta canonica para o Geocoder/AWS: "Rua X, 123, Bairro, Cidade, RJ" (ou Brasil fora do RJ).
     * Quando o card nao traz cidade, usa [defaultCity] (cidade da zona mais perto / GPS) em vez de
     * chutar "Rio de Janeiro" em corridas de Duque de Caxias ou outros municipios.
     */
    fun canonicalQuery(
        withNumber: Boolean = true,
        restrictToRj: Boolean = true,
        defaultCity: String? = null
    ): String? {
        val streetTxt = streetRaw?.let { AddressParser.expandAbbreviations(it) } ?: return null
        val parts = mutableListOf(streetTxt)
        if (withNumber && hasNumber) parts.add(number!!)
        bairroRaw?.let { parts.add(it) }
        val resolvedCity = cityRaw ?: defaultCity?.takeIf { it.isNotBlank() }
        if (restrictToRj) {
            resolvedCity?.let { parts.add(it) }
            parts.add("RJ")
        } else {
            resolvedCity?.let { parts.add(it) }
            parts.add("Brasil")
        }
        return parts.joinToString(", ")
    }

    /** Consulta para enderecos sem rua (POI e/ou bairro). */
    fun placeQuery(restrictToRj: Boolean = true, defaultCity: String? = null): String {
        val parts = mutableListOf<String>()
        poi?.let { AddressParser.cleanPoiForSearch(AddressParser.expandAbbreviations(it)) }
            ?.takeIf { it.isNotBlank() }
            ?.let { parts.add(it) }
        bairroRaw?.let { parts.add(it) }
        val resolvedCity = cityRaw ?: defaultCity?.takeIf { it.isNotBlank() }
        if (restrictToRj) {
            resolvedCity?.let { parts.add(it) }
            parts.add("RJ")
        } else {
            resolvedCity?.let { parts.add(it) }
            parts.add("Brasil")
        }
        return parts.joinToString(", ")
    }

    /** Consulta POI + rua + bairro quando a rua veio sem numero (ex.: "Estação de BRT Ibiapina, Rua Ibiapina, Olaria, RJ"). */
    fun poiWithStreetQuery(restrictToRj: Boolean = true, defaultCity: String? = null): String? {
        val cleanPoi = poi?.let { AddressParser.cleanPoiForSearch(AddressParser.expandAbbreviations(it)) }
            ?.takeIf { it.isNotBlank() } ?: return null
        val parts = mutableListOf(cleanPoi)
        streetRaw?.let { AddressParser.expandAbbreviations(it) }?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        bairroRaw?.let { parts.add(it) }
        val resolvedCity = cityRaw ?: defaultCity?.takeIf { it.isNotBlank() }
        if (restrictToRj) {
            resolvedCity?.let { parts.add(it) }
            parts.add("RJ")
        } else {
            resolvedCity?.let { parts.add(it) }
            parts.add("Brasil")
        }
        return parts.joinToString(", ")
    }
}

/** Chave comparavel de logradouro: tipo canonico ("rua", "avenida"...) + nucleo normalizado. */
data class StreetKey(val type: String?, val core: String) {
    fun display(): String = listOfNotNull(type, core).joinToString(" ")
}

object AddressParser {

    private val streetTypeCanon = linkedMapOf(
        "rua" to "rua", "r" to "rua",
        "avenida" to "avenida", "av" to "avenida", "avda" to "avenida",
        "estrada" to "estrada", "estr" to "estrada", "est" to "estrada",
        "travessa" to "travessa", "tv" to "travessa", "trav" to "travessa",
        "praca" to "praca", "pca" to "praca", "pc" to "praca",
        "largo" to "largo", "lgo" to "largo",
        "alameda" to "alameda", "al" to "alameda",
        "rodovia" to "rodovia", "rod" to "rodovia",
        "beco" to "beco",
        "viela" to "viela",
        "via" to "via",
        "ladeira" to "ladeira", "ld" to "ladeira",
        "servidao" to "servidao",
        "caminho" to "caminho",
        "praia" to "praia",
        "viaduto" to "viaduto",
        "vila" to null // "Vila da Penha" e bairro; nunca tratar como tipo de via
    )

    // Tipos que podem aparecer abreviados com ponto ("R.", "Av.", "Est.") ou por extenso
    private val streetPrefixRegex = Regex(
        """^(rua|r\.|avenida|av\.?|avda\.?|estrada|estr\.?|est\.|travessa|tv\.?|trav\.?|praca|pca\.?|pc\.|largo|lgo\.?|alameda|al\.|rodovia|rod\.?|beco|viela|via|ladeira|ld\.|servidao|caminho|praia|viaduto)(\s|$).*"""
    )

    private val titleExpansions = mapOf(
        "dr" to "doutor", "dra" to "doutora", "drq" to "doutora", "eng" to "engenheiro", "enq" to "engenheiro", "engo" to "engenheiro",
        "prof" to "professor", "profa" to "professora", "cel" to "coronel", "gen" to "general",
        "mal" to "marechal", "alm" to "almirante", "brig" to "brigadeiro", "brg" to "brigadeiro",
        "cmte" to "comandante", "comte" to "comandante", "comdte" to "comandante", "cmdte" to "comandante",
        "pref" to "prefeito", "mons" to "monsenhor",
        "pres" to "presidente", "sen" to "senador", "dep" to "deputado",
        "des" to "desembargador", "cap" to "capitao", "ten" to "tenente", "sgt" to "sargento",
        "srg" to "sargento", "srq" to "sargento", "sr9" to "sargento", "sarg" to "sargento", "sd" to "soldado",
        "maj" to "major", "pe" to "padre",
        "sta" to "santa", "sto" to "santo", "sra" to "senhora", "nsa" to "nossa", "n" to "nossa",
        "visc" to "visconde", "cons" to "conselheiro", "min" to "ministro", "gov" to "governador",
        "jr" to "junior", "dom" to "dom", "frei" to "frei", "irma" to "irma"
    )

    private val phonetic = listOf(
        "souza" to "sousa", "luiz" to "luis", "braz" to "bras", "teresa" to "tereza",
        "walter" to "valter", "waldir" to "valdir", "ypiranga" to "ipiranga", "rodriguez" to "rodrigues"
    )

    private val connectors = setOf("da", "de", "do", "das", "dos", "e", "d")

    private val cityTokensNoSpace = setOf(
        "riodejaneiro", "riode", "janeiro", "rj", "brasil", "brazil", "estadodoriodejaneiro", "riodejaneirorj"
    )

    private val brStateCodes = setOf(
        "ac", "al", "ap", "am", "ba", "ce", "df", "es", "go", "ma", "mt", "ms", "mg",
        "pa", "pb", "pr", "pe", "pi", "rj", "rn", "rs", "ro", "rr", "sc", "sp", "se", "to"
    )

    /** Municipios da Regiao Metropolitana do RJ e principais capitais/cidades do Brasil (para separar cidade de bairro). */
    private val metroCities = listOf(
        "duque de caxias", "nova iguacu", "belford roxo", "sao joao de meriti", "nilopolis",
        "mesquita", "queimados", "japeri", "seropedica", "itaguai", "mage", "guapimirim",
        "niteroi", "sao goncalo", "itaborai", "marica", "tangua", "rio bonito", "paracambi",
        "petropolis", "cachoeiras de macacu",
        "sao paulo", "guarulhos", "campinas", "sao bernardo do campo", "santo andre", "osasco",
        "sao jose dos campos", "ribeirao preto", "sorocaba", "santos", "jundiai", "barueri",
        "belo horizonte", "contagem", "uberlandia", "betim", "juiz de fora",
        "curitiba", "londrina", "maringa", "porto alegre", "caxias do sul", "canoas",
        "florianopolis", "joinville", "blumenau", "salvador", "feira de santana",
        "fortaleza", "recife", "olinda", "jaboatao dos guararapes", "brasilia",
        "goiania", "aparecida de goiania", "manaus", "belem", "ananindeua",
        "vitoria", "vila velha", "serra", "sao luis", "maceio", "natal", "teresina",
        "joao pessoa", "aracaju", "cuiaba", "campo grande", "palmas", "porto velho", "macapa", "boa vista", "rio branco"
    )

    private val cepRegex = Regex("""^\d{5}-?\d{3}$""")
    private val numberSegmentRegex = Regex("""^(?:n[o°ºp9]?\.?\s*)?(\d{1,5})\s*[a-z]?$""")
    // Numero seguido de complemento com hifen ("324-Loja 14", "120-Bloco B")
    private val numberWithComplementRegex = Regex(
        """^(?:n[o°ºp9]?\.?\s*)?(\d{1,5})\s*[-–—]\s*(?:loja|lj\.?|sala|sl\.?|bloco|bl\.?|apto?\.?|casa|cs\.?|fundos|frente|box|lote|lt\.?|quadra|qd\.?|andar|terreo|torre)\b.*$"""
    )
    // Faixa de numero no card ("423-491", "526-596"): vira numero medio com folga de faixa
    private val numberRangeSegmentRegex = Regex("""^(?:n[o°ºp9]?\.?\s*)?(\d{1,5})\s*[-–—]\s*(\d{1,5})\s*[a-z]?$""")
    // Numero colado com a rua repetida pelo OCR ("159 Rua Teixeira Ribeiro")
    private val leadingNumberBeforeStreetRegex = Regex("""^(\d{1,5})\s*[a-z]?\s+(?:rua|r\.|avenida|av\.?|estrada|estr\.?|travessa|tv\.?|praca|p[cç]a\.?|rodovia|rod\.?)\b""")
    private val inlineNumberRegex = Regex("""^(.*?\D)[\s,.]+(?:[nN][oO°ºpP9]?\.?\s*)?(\d{1,5})\s*[a-zA-Z]?$""")
    // Numero no meio do segmento ("Estrada do Itarare 329 Complexo do Alemao"): nunca quebra datas ("Rua 24 de Maio")
    private val midSegmentNumberRegex = Regex(
        """^((?:rua|r\.|avenida|av\.?|estrada|estr\.?|travessa|tv\.?|praca|p[cç]a\.?|rodovia|rod\.?)\s+\S+(?:\s+\S+)*?)\s+(\d{1,5})[a-zA-Z]?\s+(?!(?:de|da|do|das|dos|e)\b)(\S.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val semNumeroRegex = Regex("""^s\s*/?\s*n[o°ºp9]?$""")
    // Complementos de endereco ("Loja B", "Loja A Sala", "N°1", "Casa 2", "Bloco A", "Apto 101"): nunca sao bairro
    private val complementSegmentRegex = Regex(
        """^(?:loja|lj\.?|sala|sl\.?|bloco|bl\.?|apto?\.?|apartamento|casa|cs\.?|fundos|frente|sobreloja|quiosque|box|lote|lt\.?|quadra|qd\.?|galpao|andar|pavimento|terreo|anexo|torre|edificio|ed\.?|condominio|cond\.?|n[o°º]\.?\s*\d|parte|unidade)\b.*$"""
    )
    // Prefixos de POI/lugar que NAO sao rua sem tipo (ex.: "Parque Ari Barroso, 447", "Passarela 9, 6288")
    private val nonStreetPoiPrefixRegex = Regex(
        """^(?:parque|passarela|parada|estacao|brt|shopping|hospital|clinica|escola|colegio|creche|igreja|cemiterio|mercado|supermercado|condominio|conjunto|morro|comunidade|favela|buraco|terminal|aeroporto|clube|arena|praca|largo)\b"""
    )
    // Ruido de OCR/etiqueta colado antes do nome da rua ("OÁrea de risco Rua ...", "O R. Jaci", "6 minutos (3.0 knm) Av. ...")
    private val ocrStreetLeadNoiseRegex = Regex(
        """^(?:[o0]?\s*[aá]rea\s+de\s+risco\s+|(?:\d+\s*min(?:utos?)?\s*\([^)]*\)\s*)+|[o0]\s+(?=(?:rua|r\.|av\.?|avenida|estr\.?|estrada|tv\.?|travessa)\b))""",
        RegexOption.IGNORE_CASE
    )
    private val metroCityDisplay = metroCities.associateWith { city ->
        city.split(" ").joinToString(" ") { w ->
            if (w in connectors) w else w.replaceFirstChar { it.uppercaseChar() }
        }
    }

    private val nonAlnumSlashRegex = Regex("""[^a-z0-9/ ]""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val ocrLiBeforeLowerRegex = Regex("""\blI(?=[a-zà-ÿ])""")
    private val ocrLBeforeConsonantRegex = Regex("""\bl(?!(?:j|t|d|go|tda)\b)(?=[bcdfgjkmnpqrstvwxz])""")
    private val thousandsDotRegex = Regex("""(?<=\d)\.(?=\d{3}(?!\d))""")
    private val streetColonRegex = Regex("""\b(rua|r|avenida|av|estrada|estr|travessa|tv|rodovia|rod):\s*""", RegexOption.IGNORE_CASE)
    private val spacedDashRegex = Regex("""\s+[-–—]\s+""")
    private val numberDashRegex = Regex("""(\d+[a-zA-Z]?)\s*[-–—]\s+""")

    fun normalizeLoose(input: String): String =
        TextNormalizer.normalize(input)
            .replace(nonAlnumSlashRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()

    fun parse(raw: String): AddressParts {
        val prepared = raw
            .replace("\n", " ")
            // Leitura da tela: "I" lido como "lI" ("Avenida lItaoca") ou "l" antes de consoante ("Rua ltacora")
            // sem corromper abreviacoes validas como lj., lt., ld., lgo., ltda
            .replace(ocrLiBeforeLowerRegex, "I")
            .replace(ocrLBeforeConsonantRegex, "I")
            // Milhar com ponto: "Estrada José Rucas, 1.465" -> 1465 (antes ficava "sem numero")
            .replace(thousandsDotRegex, "")
            // "Rua: Viçosa" / "Av: Brasil" -> "Rua Viçosa"
            .replace(streetColonRegex, "$1 ")
            // Separa "42 - Loja B", "83- Bonsucesso" e "540- N°1" em segmentos distintos para nao engolir o numero
            .replace(spacedDashRegex, ", ")
            .replace(numberDashRegex, "$1, ")
            .replace(multiSpaceRegex, " ")
            .trim()

        var segments = prepared.split(",")
            .map { it.trim().trim('.', ';', ':') }
            .filter { it.isNotEmpty() }
            .toMutableList()

        // 1) Remove cidade/estado/pais/CEP do fim (RJ e todo o Brasil)
        var cityRaw: String? = null
        var city: String? = null
        var sawNonRjState = false
        while (segments.isNotEmpty()) {
            val last = segments.last()
            val norm = normalizeLoose(last)
            val noSpace = norm.replace(" ", "")
            if (noSpace in cityTokensNoSpace || cepRegex.matches(norm.replace(" ", ""))) {
                segments.removeAt(segments.size - 1)
                if (city == null && noSpace.startsWith("riode")) {
                    // "..., Duque de Caxias, Rio de Janeiro": aqui "Rio de Janeiro" e o ESTADO, a cidade vem antes
                    val prev = segments.lastOrNull()?.let { normalizeLoose(it) }
                    val prevIsOtherCity = prev != null && prev != "rio de janeiro" && metroCities.any { it == prev }
                    if (!prevIsOtherCity) {
                        city = "rio de janeiro"
                        cityRaw = "Rio de Janeiro"
                    }
                }
                continue
            }
            if (noSpace in brStateCodes && noSpace != "rj") {
                segments.removeAt(segments.size - 1)
                sawNonRjState = true
                continue
            }
            val metro = metroCities.firstOrNull { norm == it }
            if (metro != null && city == null) {
                city = metro
                cityRaw = last
                segments.removeAt(segments.size - 1)
                continue
            }
            if (sawNonRjState && city == null && segments.size >= 2 && !streetPrefixRegex.matches(TextNormalizer.normalize(last))) {
                city = norm
                cityRaw = last
                segments.removeAt(segments.size - 1)
                sawNonRjState = false
                continue
            }
            // "Penha Circular Rio de Janeiro" (OCR sem virgula) -> corta o sufixo de cidade
            val suffixCut = Regex("""^(.*\S)\s+rio\s*de\s*janeiro$""").find(norm)
            if (suffixCut != null && suffixCut.groupValues[1].length >= 3) {
                val idx = last.lowercase().lastIndexOf("rio")
                segments[segments.size - 1] = if (idx > 0) last.substring(0, idx).trim() else last
                city = city ?: "rio de janeiro"
                cityRaw = cityRaw ?: "Rio de Janeiro"
            }
            break
        }

        // 2) Logradouro (limpa ruido de OCR colado antes do tipo da via, ex.: "OÁrea de risco Rua ...", "O R. ...")
        var streetIdx = -1
        for (i in segments.indices) {
            val cleaned = ocrStreetLeadNoiseRegex.replace(segments[i], "").trim()
            if (cleaned.length != segments[i].length && cleaned.isNotEmpty()) {
                val cleanNorm = TextNormalizer.normalize(cleaned)
                if (streetPrefixRegex.matches(cleanNorm) && !cleanNorm.startsWith("estacao")) {
                    segments[i] = cleaned
                    streetIdx = i
                    break
                }
            }
            val norm = TextNormalizer.normalize(segments[i])
            if (streetPrefixRegex.matches(norm) && !norm.startsWith("estacao")) {
                streetIdx = i
                break
            }
        }

        var streetRaw: String? = null
        var number: String? = null
        var numberRangeSpan = 0
        var poi: String? = null
        var bairroRaw: String? = null

        if (streetIdx >= 0) {
            var streetSeg = segments[streetIdx]
            val inline = inlineNumberRegex.find(streetSeg)
            if (inline != null) {
                // "Rua Montevideu 782" ou "Avenida Prof. Plinio Bastos. 631" -> numero (so se sobrar >= 2 palavras)
                val namePart = inline.groupValues[1].trim().trimEnd('.', ',')
                if (namePart.split(Regex("""\s+""")).size >= 2) {
                    number = inline.groupValues[2]
                    streetSeg = namePart
                }
            } else {
                val mid = midSegmentNumberRegex.find(streetSeg)
                if (mid != null) {
                    streetSeg = mid.groupValues[1].trim()
                    number = mid.groupValues[2]
                }
            }
            streetRaw = streetSeg
            if (streetIdx > 0) {
                poi = segments.subList(0, streetIdx).joinToString(", ").ifBlank { null }
            }
            val rest = segments.drop(streetIdx + 1).toMutableList()
            if (number == null && rest.isNotEmpty()) {
                val n = TextNormalizer.normalize(rest.first())
                val m = numberSegmentRegex.find(n)
                val compM = if (m == null) numberWithComplementRegex.find(n) else null
                val rangeM = if (m == null && compM == null) numberRangeSegmentRegex.find(n) else null
                val lead = if (m == null && compM == null && rangeM == null) leadingNumberBeforeStreetRegex.find(n) else null
                if (m != null) {
                    number = m.groupValues[1]
                    rest.removeAt(0)
                } else if (compM != null) {
                    number = compM.groupValues[1]
                    rest.removeAt(0)
                } else if (rangeM != null) {
                    val a = rangeM.groupValues[1].toIntOrNull()
                    val b = rangeM.groupValues[2].toIntOrNull()
                    if (a != null && b != null && kotlin.math.abs(b - a) <= 150) {
                        number = ((a + b) / 2).toString()
                        numberRangeSpan = kotlin.math.abs(b - a)
                    }
                    rest.removeAt(0)
                } else if (lead != null) {
                    number = lead.groupValues[1]
                    rest.removeAt(0)
                } else if (semNumeroRegex.matches(n)) {
                    rest.removeAt(0)
                }
            }
            // Ignora complementos ("Loja B", "Loja A", "N°1") e ruas repetidas ("Rua Eng. Edmundo...") ao extrair o bairro
            bairroRaw = rest.lastOrNull { seg ->
                val n = TextNormalizer.normalize(seg)
                numberSegmentRegex.find(n) == null &&
                    numberRangeSegmentRegex.find(n) == null &&
                    !semNumeroRegex.matches(n) &&
                    !complementSegmentRegex.matches(n) &&
                    !streetPrefixRegex.matches(n) &&
                    n.length >= 3
            }
        } else {
            // Rua sem tipo seguida de numero ("Delfim Carlos, 350, Olaria"): reconhece como rua sem prefixo (type = null)
            var bareStreetIdx = -1
            for (i in 0 until segments.size - 1) {
                val seg = segments[i]
                val nextNorm = TextNormalizer.normalize(segments[i + 1])
                val nextIsNum = numberSegmentRegex.find(nextNorm) != null || numberRangeSegmentRegex.find(nextNorm) != null
                if (!nextIsNum) continue
                val norm = TextNormalizer.normalize(seg)
                val hasDigit = seg.any { it.isDigit() }
                if (!hasDigit &&
                    norm.length >= 4 &&
                    !complementSegmentRegex.matches(norm) &&
                    // so o COMECO precisa bater ("parque ari barroso" e lugar): matches() exigia o texto inteiro
                    !nonStreetPoiPrefixRegex.containsMatchIn(norm) &&
                    streetKeyOf(seg) != null
                ) {
                    bareStreetIdx = i
                    break
                }
            }
            if (bareStreetIdx >= 0) {
                streetRaw = segments[bareStreetIdx]
                if (bareStreetIdx > 0) {
                    poi = segments.subList(0, bareStreetIdx).joinToString(", ").ifBlank { null }
                }
                val rest = segments.drop(bareStreetIdx + 1).toMutableList()
                val n = TextNormalizer.normalize(rest.first())
                val m = numberSegmentRegex.find(n)
                val rangeM = if (m == null) numberRangeSegmentRegex.find(n) else null
                if (m != null) {
                    number = m.groupValues[1]
                    rest.removeAt(0)
                } else if (rangeM != null) {
                    val a = rangeM.groupValues[1].toIntOrNull()
                    val b = rangeM.groupValues[2].toIntOrNull()
                    if (a != null && b != null && kotlin.math.abs(b - a) <= 150) {
                        number = ((a + b) / 2).toString()
                        numberRangeSpan = kotlin.math.abs(b - a)
                    }
                    rest.removeAt(0)
                }
                bairroRaw = rest.lastOrNull { seg ->
                    val sn = TextNormalizer.normalize(seg)
                    numberSegmentRegex.find(sn) == null &&
                        numberRangeSegmentRegex.find(sn) == null &&
                        !semNumeroRegex.matches(sn) &&
                        !complementSegmentRegex.matches(sn) &&
                        sn.length >= 3
                }
            } else {
                val usable = segments.filter { seg ->
                    val n = TextNormalizer.normalize(seg)
                    numberSegmentRegex.find(n) == null && n.length >= 3
                }
                if (usable.isNotEmpty()) {
                    bairroRaw = usable.last()
                    if (usable.size > 1) poi = usable.dropLast(1).joinToString(", ")
                }
            }
        }

        // Cidade presente no nome do local antes da rua (ex.: "AmorSaúde Duque de Caxias Centro, Av. Pres. Vargas, 223 - Centro")
        if (city == null && !poi.isNullOrBlank()) {
            val normPoi = " ${normalizeLoose(poi)} "
            val matchedCity = metroCities.firstOrNull { mc -> normPoi.contains(" $mc ") }
            if (matchedCity != null) {
                city = matchedCity
                cityRaw = metroCityDisplay[matchedCity] ?: matchedCity
            }
        }

        // Se a cidade capturada e igual ao "bairro" (ex.: "Belford Roxo, Belford Roxo"), mantem como bairro tambem
        val bairroNorm = bairroRaw?.let { normalizeLoose(it) }?.takeIf { it.length >= 3 }
        if (bairroNorm == null && city != null && city != "rio de janeiro") {
            bairroRaw = cityRaw
        }

        return AddressParts(
            raw = raw,
            poi = poi,
            streetRaw = streetRaw,
            street = streetRaw?.let { streetKeyOf(it) },
            number = number,
            bairroRaw = bairroRaw,
            bairro = bairroRaw?.let { normalizeLoose(it) }?.takeIf { it.length >= 3 },
            cityRaw = cityRaw,
            city = city,
            numberRangeSpan = numberRangeSpan
        )
    }

    /** Chave canonica de logradouro (vale para o texto do card e para os nomes do OpenStreetMap/Google). */
    fun streetKeyOf(name: String): StreetKey? {
        val tokens = normalizeLoose(name.replace(".", ". ")).split(" ").filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        var type: String? = null
        var startIdx = 0
        val first = tokens[0]
        if (streetTypeCanon.containsKey(first) && streetTypeCanon[first] != null && tokens.size >= 2) {
            type = streetTypeCanon[first]
            startIdx = 1
        }
        val coreTokens = tokens.drop(startIdx)
            .map { titleExpansions[it] ?: it }
            .map { tok -> phonetic.fold(tok) { acc, (a, b) -> if (acc == a) b else acc } }
            .filter { it !in connectors }
        val core = coreTokens.joinToString(" ").trim()
        if (core.length < 3) return null
        return StreetKey(type, core)
    }

    private fun typesCompatible(a: StreetKey, b: StreetKey): Boolean =
        a.type == null || b.type == null || a.type == b.type

    /**
     * Comparacao ESTRITA (usada para aceitar so pelo nome): mesmo tipo e MESMO nucleo
     * (depois de normalizar acentos, abreviacoes "Dr."/"Sra." e grafias "Luiz"/"Luis").
     * Nao tolera erro de letra: "Santa Lucia" (interna) nunca aprova "Santa Luzia" (outra rua).
     * Nome lido com erro de OCR cai na comparacao frouxa -> vira "rua de divisa" (exige numero).
     */
    fun strictMatch(a: StreetKey, b: StreetKey): Boolean {
        if (!typesCompatible(a, b)) return false
        return a.core == b.core
    }

    /**
     * Comparacao FROUXA (usada so para saber se a rua "toca" a zona): tolera mais erro de OCR
     * e nomes truncados. Nunca aprova sozinha.
     */
    fun looseMatch(a: StreetKey, b: StreetKey): Boolean {
        if (!typesCompatible(a, b)) return false
        if (strictMatch(a, b)) return true
        val len = minOf(a.core.length, b.core.length)
        if (len >= 6 && GeoMath.boundedLevenshtein(a.core, b.core, 1) <= 1) return true
        if (len >= 8 && GeoMath.boundedLevenshtein(a.core, b.core, 2) <= 2) return true
        if (len >= 6) {
            val pa = " ${a.core} "
            val pb = " ${b.core} "
            if (pa.contains(pb) || pb.contains(pa)) return true
        }
        return false
    }

    /**
     * Limpa nomes de estabelecimentos/POIs cortados pela tela ou repetidos pelo card da 99/Uber:
     * - "Delicias da Jack Confeitaria e Pizzaria Delicias da Jack Con" -> "Delicias da Jack Confeitaria e Pizzaria"
     * - "Delicias da Jack Confeitaria e P" -> "Delicias da Jack Confeitaria"
     */
    fun cleanPoiForSearch(raw: String): String {
        var text = raw.trim()
        // Corta subtitulos promocionais depois de ":" ("Hospital CopaStar: Emergência 24h, Cirurgia...")
        val colonIdx = text.indexOf(':')
        if (colonIdx >= 6) {
            text = text.substring(0, colonIdx).trim()
        }
        // Corta categoria descritiva depois de " - " quando o nome principal ja tem >= 6 chars ("Caçula Bonsucesso - Papelaria, Bazar")
        val dashIdx = text.indexOf(" - ")
        if (dashIdx >= 6) {
            val right = normalizeLoose(text.substring(dashIdx + 3))
            if (Regex("""^(?:papelaria|bazar|loja|distribuidora|emergencia|pronto|comercio|servicos|entrada|saida)\b""").containsMatchIn(right)) {
                text = text.substring(0, dashIdx).trim()
            }
        }
        var words = text.replace(Regex("""\s+"""), " ").split(' ').filter { it.isNotBlank() }
        if (words.size >= 4) {
            val first2 = normalizeLoose("${words[0]} ${words[1]}")
            if (first2.length >= 5) {
                for (i in 2 until words.size - 1) {
                    if (normalizeLoose("${words[i]} ${words[i + 1]}") == first2) {
                        words = words.subList(0, i)
                        break
                    }
                }
            }
        }
        // Remove letra solta truncada no final ("... e P") e conectivos soltos ("de", "da", "do", "e")
        val dangling = setOf("e", "de", "da", "do", "dos", "das", "em", "na", "no", "a", "o")
        while (words.size >= 3) {
            val last = words.last()
            val lastNorm = normalizeLoose(last)
            val prevNorm = normalizeLoose(words[words.size - 2])
            if (lastNorm.length == 1 && !lastNorm[0].isDigit() && prevNorm in dangling) {
                words = words.dropLast(2)
            } else if (lastNorm in dangling) {
                words = words.dropLast(1)
            } else {
                break
            }
        }
        return words.joinToString(" ").trim()
    }

    /**
     * Mesmo nome com TIPO diferente ("Avenida Raul Soares" na 99 x "Rua Raul Soares" no mapa).
     * Em Caxias e a mesma rua (confirmado pelo dono, 20/11/2026). Nunca aprova sozinha:
     * so faz o app conferir o numero no mapa.
     */
    fun sameCoreAnyType(a: StreetKey, b: StreetKey): Boolean = a.core.length >= 4 && a.core == b.core

    /** Normaliza bairro expandindo titulos ("Dr. Laureano" == "Doutor Laureano") e "25" == "vinte e cinco". */
    private fun normalizeBairro(raw: String): String =
        normalizeLoose(raw.replace(".", ". "))
            .split(" ")
            .filter { it.isNotEmpty() }
            .map { tok ->
                when (tok) {
                    "25" -> "vinte e cinco"
                    else -> titleExpansions[tok] ?: tok
                }
            }
            .joinToString(" ")

    /** Bairro do card x bairro do Geocoder ("Penha" ~ "Penha Circular", "Dr. Laureano" ~ "Doutor Laureano"). */
    fun bairroCompatible(cardBairro: String?, geoText: String?): Boolean? {
        if (cardBairro.isNullOrBlank() || geoText.isNullOrBlank()) return null
        val a = normalizeBairro(cardBairro)
        val b = normalizeBairro(geoText)
        if (a.isEmpty() || b.isEmpty()) return null
        return a == b || " $b ".contains(" $a ") || " $a ".contains(" $b ")
    }

    fun expandAbbreviations(raw: String): String {
        return raw
            .replace(Regex("""\bR\.\s*""", RegexOption.IGNORE_CASE), "Rua ")
            .replace(Regex("""\bAv\.\s*""", RegexOption.IGNORE_CASE), "Avenida ")
            .replace(Regex("""\bEstr?\.\s*""", RegexOption.IGNORE_CASE), "Estrada ")
            .replace(Regex("""\bTv\.\s*""", RegexOption.IGNORE_CASE), "Travessa ")
            .replace(Regex("""\bP[çc]a?\.\s*""", RegexOption.IGNORE_CASE), "Praça ")
            .replace(Regex("""\bDr\.\s*""", RegexOption.IGNORE_CASE), "Doutor ")
            .replace(Regex("""\bDra\.\s*""", RegexOption.IGNORE_CASE), "Doutora ")
            .replace(Regex("""\bEn[gq]\.\s*""", RegexOption.IGNORE_CASE), "Engenheiro ")
            .replace(Regex("""\bProf\.\s*""", RegexOption.IGNORE_CASE), "Professor ")
            .replace(Regex("""\bSr[gq9]\.\s*""", RegexOption.IGNORE_CASE), "Sargento ")
            .replace(Regex("""\bSd\.\s*""", RegexOption.IGNORE_CASE), "Soldado ")
            .replace(Regex("""\bCel\.\s*""", RegexOption.IGNORE_CASE), "Coronel ")
            .replace(Regex("""\bBrg\.\s*""", RegexOption.IGNORE_CASE), "Brigadeiro ")
            .replace(Regex("""\bGen\.\s*""", RegexOption.IGNORE_CASE), "General ")
            .replace(Regex("""\bMal\.\s*""", RegexOption.IGNORE_CASE), "Marechal ")
            .replace(Regex("""\bAlm\.\s*""", RegexOption.IGNORE_CASE), "Almirante ")
            .replace(Regex("""\b(?:Cmte|Comte|Comdte|Cmdte)\.\s*""", RegexOption.IGNORE_CASE), "Comandante ")
            .replace(Regex("""\bCap\.\s*""", RegexOption.IGNORE_CASE), "Capitão ")
            .replace(Regex("""\bTen\.\s*""", RegexOption.IGNORE_CASE), "Tenente ")
            .replace(Regex("""\bMaj\.\s*""", RegexOption.IGNORE_CASE), "Major ")
            .replace(Regex("""\bSgt\.\s*""", RegexOption.IGNORE_CASE), "Sargento ")
            .replace(Regex("""\bBrig\.\s*""", RegexOption.IGNORE_CASE), "Brigadeiro ")
            .replace(Regex("""\bProfa\.\s*""", RegexOption.IGNORE_CASE), "Professora ")
            .replace(Regex("""\bPe\.\s*""", RegexOption.IGNORE_CASE), "Padre ")
            .replace(Regex("""\bSen\.\s*""", RegexOption.IGNORE_CASE), "Senador ")
            .replace(Regex("""\bDep\.\s*""", RegexOption.IGNORE_CASE), "Deputado ")
            .replace(Regex("""\bMin\.\s*""", RegexOption.IGNORE_CASE), "Ministro ")
            .replace(Regex("""\bGov\.\s*""", RegexOption.IGNORE_CASE), "Governador ")
            .replace(Regex("""\bVisc\.\s*""", RegexOption.IGNORE_CASE), "Visconde ")
            .replace(Regex("""\bCons\.\s*""", RegexOption.IGNORE_CASE), "Conselheiro ")
            .replace(Regex("""\bPref\.\s*""", RegexOption.IGNORE_CASE), "Prefeito ")
            .replace(Regex("""\bMons\.\s*""", RegexOption.IGNORE_CASE), "Monsenhor ")
            .replace(Regex("""\bPres\.\s*""", RegexOption.IGNORE_CASE), "Presidente ")
            .replace(Regex("""\bSra\.\s*""", RegexOption.IGNORE_CASE), "Senhora ")
            .replace(Regex("""\bSta\.\s*""", RegexOption.IGNORE_CASE), "Santa ")
            .replace(Regex("""\bSto\.\s*""", RegexOption.IGNORE_CASE), "Santo ")
            .replace(Regex("""\bJr\.?(?=\s|,|$)""", RegexOption.IGNORE_CASE), "Júnior")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}
