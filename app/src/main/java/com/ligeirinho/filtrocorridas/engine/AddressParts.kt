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
    val numberRangeSpan: Int = 0,
    /** Texto original da faixa ("423-491") para exibir na mensagem sem inventar numero do meio. */
    val numberRangeRaw: String? = null,
    /** true quando o card terminou com reticencias (".." / "…") cortando a rua no final. */
    val streetTruncated: Boolean = false,
    /** true quando o card terminou com reticencias (".." / "…") cortando o bairro no final ("Penha Cir..."). */
    val bairroTruncated: Boolean = false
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
        "avenida" to "avenida", "venida" to "avenida", "av" to "avenida", "avda" to "avenida",
        "estrada" to "estrada", "estr" to "estrada", "est" to "estrada",
        "travessa" to "travessa", "tv" to "travessa", "trav" to "travessa",
        "praca" to "praca", "pca" to "praca", "pc" to "praca", "pr" to "praca",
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

    // Tipos que podem aparecer abreviados com ponto ("R.", "Av.", "Est.", "Pr.") ou por extenso
    private val streetPrefixRegex = Regex(
        """^(rua|r\.|a?venida|av\.?|avda\.?|estrada|estr\.?|est\.|travessa|tv\.?|trav\.?|praca|pca\.?|pc\.|pr\.|largo|lgo\.?|alameda|al\.|rodovia|rod\.?|beco|viela|via|ladeira|ld\.|servidao|caminho|praia|viaduto)(\s|$).*"""
    )

    private val titleExpansions = mapOf(
        "dr" to "doutor", "dra" to "doutora", "drq" to "doutora", "eng" to "engenheiro", "enq" to "engenheiro", "engo" to "engenheiro",
        "prof" to "professor", "profa" to "professora", "cel" to "coronel", "gen" to "general",
        "mal" to "marechal", "alm" to "almirante", "brig" to "brigadeiro", "brg" to "brigadeiro",
        "cmte" to "comandante", "comte" to "comandante", "comdte" to "comandante", "cmdte" to "comandante",
        "pref" to "prefeito", "mons" to "monsenhor",
        "pres" to "presidente", "sen" to "senador", "dep" to "deputado",
        "des" to "desembargador", "cap" to "capitao", "ten" to "tenente", "sgt" to "sargento",
        "srg" to "sargento", "srq" to "sargento", "sr9" to "sargento", "sro" to "sargento", "sarg" to "sargento", "sd" to "soldado",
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
        "riodejaneiro", "riode", "janeiro", "rj", "brasil", "brazil", "estadodoriodejaneiro", "riodejaneirorj",
        "rijaneiro", "riojaneiro", "rdejaneiro", "riodejan", "riodejaneir", "riodejaneirot"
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
    // Numero seguido de complemento com hifen ou espaco ("324-Loja 14", "120-Bloco B", "699 Fundos", "156 C")
    private val numberWithComplementRegex = Regex(
        """^(?:n[o°ºp9]?\.?\s*)?(\d{1,5})\s*(?:[-–—]\s*|\s+)(?:(?:loja|lj\.?|sala|sl\.?|bloco|bl\.?|apto?\.?|casa|cs\.?|box|lote|lt\.?|quadra|qd\.?|andar|torre)(?:\b|[a-z0-9]{1,4}\b)|(?:fundos|frente|sobreloja|quiosque|terreo)\b).*$"""
    )
    // Faixa de numero no card ("423-491", "526-596"): vira numero medio com folga de faixa
    private val numberRangeSegmentRegex = Regex("""^(?:n[o°ºp9]?\.?\s*)?(\d{1,5})\s*[-–—]\s*(\d{1,5})\s*[a-z]?$""")
    // Lote duplo com barra ("70/72", "100/102") ou numero/apartamento ("50/102")
    private val numberSlashSegmentRegex = Regex("""^(?:n[o°ºp9]?\.?\s*)?(\d{1,5})\s*/\s*(\d{1,5})\s*[a-z]?$""")
    // Numero colado com a rua repetida pelo OCR ("159 Rua Teixeira Ribeiro")
    private val leadingNumberBeforeStreetRegex = Regex("""^(\d{1,5})\s*[a-z]?\s+(?:rua|r\.|avenida|av\.?|estrada|estr\.?|travessa|tv\.?|praca|p[cç]a\.?|rodovia|rod\.?)\b""")
    private val inlineNumberRegex = Regex("""^(.*?\D)[\s,.]+(?:[nN][oO°ºpP9]?\.?\s*)?(\d{1,5})\s*[a-zA-Z]?$""")
    // Numero no meio do segmento ("Estrada do Itarare 329 Complexo do Alemao"): nunca quebra datas ("Rua 24 de Maio")
    private val midSegmentNumberRegex = Regex(
        """^((?:rua|r\.|avenida|av\.?|estrada|estr\.?|travessa|tv\.?|praca|p[cç]a\.?|rodovia|rod\.?)\s+\S+(?:\s+\S+)*?)\s+(\d{1,5})[a-zA-Z]?\s+(?!(?:de|da|do|das|dos|e)\b)(\S.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val semNumeroRegex = Regex("""^s\s*/?\s*n[o°ºp9]?$""")
    // Complementos de endereco ("Loja B", "LojaD", "Loja A Sala", "N°1", "Casa 2", "Bloco A", "Apto 101", "Bairro"): nunca sao bairro.
    // "Quiosque" e "Casa" so contam como complemento quando curtos/numerados ("Quiosque 2", "Casa 3"), nunca POIs ("Quiosque RJ 40 Graus", "Casa de Festas").
    private val complementSegmentRegex = Regex(
        """^(?:(?:loja|lj\.?|sala|sl\.?|bloco|bl\.?|apto?\.?|apartamento|cs\.?|box|lote|lt\.?|quadra|qd\.?|andar|torre)(?:\b|[a-z0-9]{1,4}\b)|(?:casa|quiosque)(?:\s+(?:n[o°ºp9]?\.?\s*)?\d{1,4}[a-z]?|\s+[a-z])?$|(?:\bfundos|\bfrente|\bsobreloja|\bgalpao|\bpavimento|\bterreo|\banexo|\bedificio|\bed\.?|\bcondominio|\bcond\.?|\bn[o°º]\.?\s*\d|\bparte|\bunidade)\b.*|bairro$).*$"""
    )
    // Prefixos de POI/lugar que NAO sao rua sem tipo (ex.: "Parque Ari Barroso, 447", "Passarela 9, 6288")
    private val nonStreetPoiPrefixRegex = Regex(
        """^(?:parque|passarela|parada|estacao|brt|shopping|hospital|clinica|escola|colegio|creche|igreja|cemiterio|mercado|supermercado|condominio|conjunto|morro|comunidade|favela|buraco|terminal|aeroporto|clube|arena|praca|largo)\b"""
    )
    // Numero seguido de bairro ou nome de loja sem virgula ("250 Ramos", "84 MOTOESCOLA", "250 Penha Circular")
    // Nunca quebra preposicoes de data/nome ("15 de Novembro") nem rua repetida ("159 Rua ...")
    private val numberFollowedByTailRegex = Regex(
        """^(?:n[o°ºp9]?\.?\s*)?(\d{1,5})\s*[a-z]?\s+(?!(?:de|da|do|das|dos|e)\b)(?!(?:rua|r\.|avenida|av\.?|estrada|estr\.?|travessa|tv\.?|praca|p[cç]a\.?|rodovia|rod\.?)\b)(.+)$"""
    )
    // Nomes de estabelecimento/comercio colados apos o numero sem virgula ("84 MOTOESCOLA"): nunca sao bairro
    private val inlineStoreTailRegex = Regex(
        """\b(?:motoescola|autoescola|auto\s+escola|supermercado|mercado|padaria|farmacia|drogaria|clinica|hospital|escola|colegio|igreja|shopping|restaurante|lanchonete|barbearia|academia|oficina|borracharia|posto|banco|galpao)\b"""
    )
    // Ruido de OCR/etiqueta colado antes do nome da rua ("OÁrea de risco Rua ...", "OẢrea de risco ...", "O R. Jaci")
    private val ocrStreetLeadNoiseRegex = Regex(
        """^(?:[o09]?\s*[aáàâãäả]rea\s+de\s+risco\s+|(?:\d+\s*min(?:utos?)?\s*\([^)]*\)\s*)+|[o0]\s+(?=(?:rua|r\.|av\.?|avenida|estr\.?|estrada|tv\.?|travessa)\b))""",
        RegexOption.IGNORE_CASE
    )
    private val metroCityDisplay = metroCities.associateWith { city ->
        city.split(" ").joinToString(" ") { w ->
            if (w in connectors) w else w.replaceFirstChar { it.uppercaseChar() }
        }
    }

    private val nonAlnumSlashRegex = Regex("""[^a-z0-9/ ]""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val ocrDoubleAtildeRegex = Regex("""[āĀ][ãÃ]|[ãÃ][āĀ]""")
    private val ocrDoubleOtildeRegex = Regex("""[ōŌ][õÕ]|[õÕ][ōŌ]""")
    private val ocrZeroInsideWordRegex = Regex("""(?<=[A-Za-zÀ-ÿ])0(?=[A-Za-zÀ-ÿ]|$)""")
    private val ocrLeadingZeroWordRegex = Regex("""(?<=^|[\s,])0(?=[a-zà-ÿ]{3,})""")
    private val ocrLiBeforeLowerRegex = Regex("""\blI(?=[a-zà-ÿ])""")
    private val ocrLBeforeConsonantRegex = Regex("""\bl(?!(?:j|t|d|go|tda)\b)(?=[bcdfgjkmnpqrstvwxz])""")
    private val ocrAvernidaRegex = Regex("""(?<![A-Za-zÀ-ÿ])(?:avernida|[a-z]?avenita)\b""", RegexOption.IGNORE_CASE)
    private val truncatedCepRegex = Regex("""^\d{1,7}$""")
    private val shortNamedStreetCoreRegex = Regex("""^(?:\d{1,3}[a-z]?|[a-z](?:\s?\d{1,2})?)$""")
    private val thousandsDotRegex = Regex("""(?<=\d)\.(?=\d{3}(?!\d))""")
    private val streetColonRegex = Regex("""\b(rua|r|avenida|av|estrada|estr|travessa|tv|rodovia|rod):\s*""", RegexOption.IGNORE_CASE)
    private val spacedDashRegex = Regex("""\s+[-–—]\s+""")
    private val numberDashRegex = Regex("""(\d+[a-zA-Z]?)\s*[-–—]\s+""")
    // Referencia parentetica colada no numero ("Rua Tailândia, 11(R. Tailândia, 11", "Rua Baturité, 14(Baturité, 14)")
    private val numberGluedParenRegex = Regex("""(?<=\d)\s*\([^)]*\)?""")
    // Qualificadores de proximidade colados antes do numero ("Avenida X próximo ao 10", "Rua Y em frente ao 200")
    private val trailingProximityRegex = Regex(
        """\s+(?:pr[oó]x(?:imo|\.)?\s+(?:a|ao|à|de|do|da)|em\s+frente\s+(?:a|ao|à|de)|frente\s+(?:a|ao|à)|altura\s+(?:do|da|de)|alt\.?\s*(?:do|da|de)?|n[o°º]\.?)$""",
        RegexOption.IGNORE_CASE
    )
    // Cidades de palavra unica que tambem sao sobrenomes/palavras comuns em POIs ("dos Santos", "da Serra", "Vitória")
    private val ambiguousPoiCityNames = setOf("santos", "serra", "vitoria", "salvador", "natal", "belem", "palmas", "olinda")
    private val parentheticalRegex = Regex("""\s*\([^)]*\)""")
    private val transitPoiRegex = Regex("""\b(?:brt|metro|trem|estacao|terminal|parada)\b""")
    private val foreignParenRegex = Regex(
        """\b(?:the|park|square|station|center|brazil|school|hospital|mall|market|building|street|avenue)\b"""
    )

    internal fun cleanOcrTextGlitches(input: String): String = input
        .replace(ocrDoubleAtildeRegex, "ã")
        .replace(ocrDoubleOtildeRegex, "õ")
        .replace(ocrZeroInsideWordRegex, "o")
        .replace(ocrLeadingZeroWordRegex, "O")
        // OCR de texto portugues frequentemente le circunflexo/til como trema ("Önibus", "ALEMÄO", "Baiäo")
        .replace('Ö', 'Ô').replace('ö', 'ô')
        .replace('Ä', 'Ã').replace('ä', 'ã')
        .replace(ocrAvernidaRegex, "Avenida")

    private val descriptiveSubtitleRegex = Regex(
        """\b(?:24h|atendimento|emergencia|pronto\s+socorro|cirurgia|servicos|comercio|papelaria|bazar|distribuidora|administracao|enfermagem|radiologia|especialidades)\b"""
    )

    /**
     * Regra geral para ':' em POIs: corta apenas subtitulos descritivos/SEO ("Hospital X: Emergencia 24h, Cirurgia..."),
     * preservando identificadores curtos de local ("Ponto Final: Olaria", "Terminal: Alvorada", "Shopping X: Portaria B").
     */
    private fun stripDescriptiveColonSubtitle(text: String): String {
        val colonIdx = text.indexOf(':')
        if (colonIdx < 6) return text
        val rightRaw = text.substring(colonIdx + 1).trim()
        val rightNorm = normalizeLoose(rightRaw)
        val isDescriptive = rightRaw.contains(',') ||
            rightRaw.length > 35 ||
            descriptiveSubtitleRegex.containsMatchIn(rightNorm)
        return if (isDescriptive) text.substring(0, colonIdx).trim() else text
    }

    fun normalizeLoose(input: String): String =
        TextNormalizer.normalize(cleanOcrTextGlitches(input))
            .replace(nonAlnumSlashRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()

    fun parse(raw: String): AddressParts {
        val prepared = cleanOcrTextGlitches(raw)
            .replace("\n", " ")
            // Leitura da tela: "I" lido como "lI" ("Avenida lItaoca") ou "l" antes de consoante ("Rua ltacora")
            // sem corromper abreviacoes validas como lj., lt., ld., lgo., ltda
            .replace(ocrLiBeforeLowerRegex, "I")
            .replace(ocrLBeforeConsonantRegex, "I")
            // Milhar com ponto: "Estrada José Rucas, 1.465" -> 1465 (antes ficava "sem numero")
            .replace(thousandsDotRegex, "")
            // Remove subtitulo parentetico colado no numero ("11(R. Tailândia, 11", "90(Avenida Brasil, 8565)")
            .replace(numberGluedParenRegex, " ")
            // "Rua: Viçosa" / "Av: Brasil" -> "Rua Viçosa"
            .replace(streetColonRegex, "$1 ")
            // Separa "42 - Loja B", "83- Bonsucesso" e "540- N°1" em segmentos distintos para nao engolir o numero
            .replace(spacedDashRegex, ", ")
            .replace(numberDashRegex, "$1, ")
            .replace(multiSpaceRegex, " ")
            .trim()

        val rawEndsWithEllipsis = prepared.trimEnd().endsWith("..") || prepared.trimEnd().endsWith("…")
        var segments = prepared.split(",")
            .map { it.trim().trim('.', ';', ':') }
            .filter { it.isNotEmpty() }
            .toMutableList()
        if (rawEndsWithEllipsis && segments.size >= 2) {
            val lastNorm = normalizeLoose(segments.last())
            val prevNoSpace = normalizeLoose(segments[segments.size - 2]).replace(" ", "")
            val isTruncatedCep = segments.size >= 3 &&
                truncatedCepRegex.matches(lastNorm) &&
                (prevNoSpace in brStateCodes || prevNoSpace in cityTokensNoSpace)
            if (isTruncatedCep ||
                (lastNorm.length < 5 && numberSegmentRegex.find(TextNormalizer.normalize(segments.last())) == null)
            ) {
                segments.removeAt(segments.size - 1)
            }
        }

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
            if (noSpace == "rio" && city == null && segments.size >= 3) {
                // "Rua Iguaperiba, Brás de Pina, Rio" (card da Uber cortou "de Janeiro" no fim)
                segments.removeAt(segments.size - 1)
                city = "rio de janeiro"
                cityRaw = "Rio de Janeiro"
                continue
            }
            // "Penha Circular Rio de Janeiro" / "Ramos Ri Janeiro" (OCR sem virgula) -> corta o sufixo de cidade
            val suffixCut = Regex("""^(.*\S)\s+ri(?:o\s*de|\s+)janeiro(?:\s+[a-z]{1,2})?$""").find(norm)
            if (suffixCut != null && suffixCut.groupValues[1].length >= 3) {
                val idx = last.lowercase().lastIndexOf("ri")
                segments[segments.size - 1] = if (idx > 0) last.substring(0, idx).trim() else last
                city = city ?: "rio de janeiro"
                cityRaw = cityRaw ?: "Rio de Janeiro"
            }
            break
        }

        // 2) Logradouro (limpa ruido de OCR colado antes do tipo da via, ex.: "OÁrea de risco Rua ...", "O R. ...").
        // Exige streetKeyOf != null para nunca escolher um segmento truncado so com "Avenida" antes da rua real!
        // Quando o 1o segmento e "Praca/Largo ..." SEM numero e logo depois ha uma Rua/Avenida/Estrada/Travessa
        // (ex.: "Praça do Parque União, Rua Roberto da Silveira"), prefere a rua concreta e mantem a praca como POI.
        val concreteRoadRegex = Regex("""^(?:rua|r\.|a?venida|av\.?|avda\.?|estrada|estr\.?|est\.|travessa|tv\.?|trav\.?|alameda|al\.|rodovia|rod\.?|beco|viela)\s""")
        var streetIdx = -1
        for (i in segments.indices) {
            val cleaned = ocrStreetLeadNoiseRegex.replace(segments[i], "").trim()
            if (cleaned.length != segments[i].length && cleaned.isNotEmpty()) {
                val cleanNorm = TextNormalizer.normalize(cleaned)
                if (streetPrefixRegex.matches(cleanNorm) && !cleanNorm.startsWith("estacao") && streetKeyOf(cleaned) != null) {
                    segments[i] = cleaned
                    streetIdx = i
                    break
                }
            }
            val norm = TextNormalizer.normalize(segments[i])
            if (streetPrefixRegex.matches(norm) && !norm.startsWith("estacao") && streetKeyOf(segments[i]) != null) {
                streetIdx = i
                break
            }
        }
        var poiEndIdx = streetIdx
        if (streetIdx >= 0) {
            val pickedKey = streetKeyOf(segments[streetIdx])
            val pickedHasInlineNum = inlineNumberRegex.find(segments[streetIdx]) != null || midSegmentNumberRegex.find(segments[streetIdx]) != null
            val nextIsNum = segments.getOrNull(streetIdx + 1)?.let {
                val nn = TextNormalizer.normalize(it)
                numberSegmentRegex.find(nn) != null ||
                    numberWithComplementRegex.find(nn) != null ||
                    numberRangeSegmentRegex.find(nn) != null ||
                    numberSlashSegmentRegex.find(nn) != null ||
                    leadingNumberBeforeStreetRegex.find(nn) != null
            } == true
            if ((pickedKey?.type == "praca" || pickedKey?.type == "largo") && !pickedHasInlineNum && !nextIsNum) {
                for (j in (streetIdx + 1) until segments.size) {
                    val jNorm = TextNormalizer.normalize(segments[j])
                    if (concreteRoadRegex.containsMatchIn(jNorm) && !jNorm.startsWith("estacao") && streetKeyOf(segments[j]) != null) {
                        streetIdx = j
                        poiEndIdx = j
                        break
                    }
                }
            } else if (pickedKey != null && !pickedHasInlineNum && !nextIsNum) {
                // Rua repetida no nome do POI ("Bob's Burger - Rua Delfim Carlos, Rua Delfim Carlos, 350"):
                // pula para a ocorrencia da mesma rua que tem numero, sem duplicar a rua dentro do POI!
                for (j in (streetIdx + 1) until segments.size) {
                    val jKey = streetKeyOf(segments[j]) ?: continue
                    if (!looseMatch(pickedKey, jKey)) continue
                    val jHasInline = inlineNumberRegex.find(segments[j]) != null || midSegmentNumberRegex.find(segments[j]) != null
                    val jNextIsNum = segments.getOrNull(j + 1)?.let {
                        val nn = TextNormalizer.normalize(it)
                        numberSegmentRegex.find(nn) != null ||
                            numberWithComplementRegex.find(nn) != null ||
                            numberRangeSegmentRegex.find(nn) != null ||
                            numberSlashSegmentRegex.find(nn) != null ||
                            leadingNumberBeforeStreetRegex.find(nn) != null ||
                            numberFollowedByTailRegex.find(nn) != null
                    } == true
                    if (jHasInline || jNextIsNum) {
                        poiEndIdx = streetIdx
                        streetIdx = j
                        break
                    }
                }
            }
        }

        var streetRaw: String? = null
        var number: String? = null
        var numberRangeSpan = 0
        var numberRangeRaw: String? = null
        var poi: String? = null
        var bairroRaw: String? = null
        var streetTruncated = false
        var bairroTruncated = false

        if (streetIdx >= 0) {
            var streetSeg = segments[streetIdx]
            val inline = inlineNumberRegex.find(streetSeg)
            if (inline != null) {
                // "Rua Montevideu 782" ou "Avenida Prof. Plinio Bastos. 631" ou "Av. X próximo ao 10"
                val namePart = inline.groupValues[1].trim().trimEnd('.', ',').replace(trailingProximityRegex, "").trim()
                if (namePart.split(Regex("""\s+""")).size >= 2) {
                    number = inline.groupValues[2]
                    streetSeg = namePart
                }
            } else {
                val mid = midSegmentNumberRegex.find(streetSeg)
                if (mid != null) {
                    streetSeg = mid.groupValues[1].trim().replace(trailingProximityRegex, "").trim()
                    number = mid.groupValues[2]
                }
            }
            streetRaw = streetSeg
            if (poiEndIdx > 0) {
                poi = segments.subList(0, poiEndIdx).joinToString(", ").ifBlank { null }
            }
            val rest = segments.drop(streetIdx + 1).toMutableList()
            // Remove duplicata imediata da mesma rua antes do numero ("Rua X, Rua X, 350")
            val curStreetKey = streetKeyOf(streetSeg)
            while (number == null && rest.size >= 2 && curStreetKey != null) {
                val firstKey = streetKeyOf(rest.first())
                if (firstKey != null && looseMatch(curStreetKey, firstKey) &&
                    numberSegmentRegex.find(TextNormalizer.normalize(rest.first())) == null
                ) {
                    val dupInline = inlineNumberRegex.find(rest.first())
                    if (dupInline != null) {
                        number = dupInline.groupValues[2]
                        rest.removeAt(0)
                        break
                    }
                    rest.removeAt(0)
                } else {
                    break
                }
            }
            if (number == null && rest.isNotEmpty()) {
                val rawFirst = rest.first()
                // Limpa hifen solto no fim do segmento ("90-" -> "90") antes de conferir o numero
                val n = TextNormalizer.normalize(rawFirst).trimEnd('-', '–', '—', ' ')
                val m = numberSegmentRegex.find(n)
                val compM = if (m == null) numberWithComplementRegex.find(n) else null
                val rangeM = if (m == null && compM == null) numberRangeSegmentRegex.find(n) else null
                val slashM = if (m == null && compM == null && rangeM == null) numberSlashSegmentRegex.find(n) else null
                val lead = if (m == null && compM == null && rangeM == null && slashM == null) leadingNumberBeforeStreetRegex.find(n) else null
                val tailM = if (m == null && compM == null && rangeM == null && slashM == null && lead == null) {
                    numberFollowedByTailRegex.find(n)
                } else null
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
                        numberRangeRaw = "${minOf(a, b)}-${maxOf(a, b)}"
                    }
                    rest.removeAt(0)
                } else if (slashM != null) {
                    val a = slashM.groupValues[1].toIntOrNull()
                    val b = slashM.groupValues[2].toIntOrNull()
                    if (a != null && b != null) {
                        val span = kotlin.math.abs(b - a)
                        if (span in 1..6) {
                            // Lote duplo no mesmo imovel ("70/72", "100/102"): mantem paridade e span exato
                            number = minOf(a, b).toString()
                            numberRangeSpan = span
                            numberRangeRaw = "${minOf(a, b)}/${maxOf(a, b)}"
                        } else {
                            // Numero/apto ("50/102"): o numero da rua e o primeiro
                            number = a.toString()
                        }
                    }
                    rest.removeAt(0)
                } else if (lead != null) {
                    number = lead.groupValues[1]
                    rest.removeAt(0)
                } else if (tailM != null) {
                    // "250 Ramos" -> numero 250 + bairro "Ramos"; "84 MOTOESCOLA" -> numero 84 (loja ignorada como bairro)
                    number = tailM.groupValues[1]
                    val rawTail = rawFirst.replaceFirst(Regex("""^\s*(?:[nN][oO°ºpP9]?\.?\s*)?\d{1,5}\s*[a-zA-Z]?\s+"""), "").trim()
                    val tailNorm = TextNormalizer.normalize(rawTail)
                    val isStore = inlineStoreTailRegex.containsMatchIn(tailNorm) ||
                        (rawTail.length >= 5 && rawTail.none { it.isLowerCase() } && rawTail.any { it.isLetter() } && !rawTail.contains(' '))
                    if (rawTail.length >= 3 && !isStore) {
                        rest[0] = rawTail
                    } else {
                        rest.removeAt(0)
                    }
                } else if (semNumeroRegex.matches(n)) {
                    rest.removeAt(0)
                }
            }
            // Ignora complementos ("Loja B", "Loja A", "N°1") e ruas repetidas ("Rua Eng. Edmundo...", "241 Rua Ouricuri") ao extrair o bairro
            bairroRaw = rest.lastOrNull { seg ->
                val n = TextNormalizer.normalize(seg)
                numberSegmentRegex.find(n) == null &&
                    numberRangeSegmentRegex.find(n) == null &&
                    numberSlashSegmentRegex.find(n) == null &&
                    leadingNumberBeforeStreetRegex.find(n) == null &&
                    !semNumeroRegex.matches(n) &&
                    !complementSegmentRegex.matches(n) &&
                    !streetPrefixRegex.matches(n) &&
                    n.length >= 3
            }
            streetTruncated = rawEndsWithEllipsis && streetIdx == segments.lastIndex && number == null && bairroRaw == null
            bairroTruncated = rawEndsWithEllipsis && bairroRaw != null && segments.lastOrNull() == bairroRaw
        } else {
            // Rua sem tipo seguida de numero ("Delfim Carlos, 350, Olaria"): reconhece como rua sem prefixo (type = null)
            var bareStreetIdx = -1
            for (i in 0 until segments.size - 1) {
                val seg = segments[i]
                val nextNorm = TextNormalizer.normalize(segments[i + 1])
                val nextIsNum = numberSegmentRegex.find(nextNorm) != null ||
                    numberRangeSegmentRegex.find(nextNorm) != null ||
                    numberSlashSegmentRegex.find(nextNorm) != null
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
                // Subtitulos descritivos de comercio/hospital ("Caçula Bonsucesso - Papelaria, Bazar",
                // "Hospital Balbino: Pronto Atendimento, Emergência, Pronto Socorro"): nunca sao bairro
                val poiCategoryRegex = Regex(
                    """^(?:papelaria|bazar|distribuidora|loja\s+distribuidora|mat\s+construcao|emergencia|pronto\s+socorro|pronto\s+atendimento|comercio|servicos)\b.*$"""
                )
                val cleanedSegments = segments.map { seg -> stripDescriptiveColonSubtitle(seg) }
                val usable = cleanedSegments.filter { seg ->
                    val n = TextNormalizer.normalize(seg)
                    numberSegmentRegex.find(n) == null &&
                        !semNumeroRegex.matches(n) &&
                        !complementSegmentRegex.matches(n) &&
                        !poiCategoryRegex.matches(n) &&
                        n.length >= 3
                }
                val strippedExtra = cleanedSegments.size > usable.size || cleanedSegments.indices.any { cleanedSegments[it] != segments[it] }
                // Sigla curta toda em maiusculas apos " - " (ex.: "Parada de Ônibus CT - CCMN") ou sublocal de terminal
                // ("Terminal 2 :: Setor de Desembarque", "Plat. C", "Portaria B") e parte do POI, nao bairro!
                val lastNormUsable = usable.lastOrNull()?.let { normalizeLoose(it) }.orEmpty()
                val lastIsPoiSubPart = usable.size >= 2 && (
                    (!raw.contains(',') && usable.last().length in 2..5 && usable.last().all { it.isUpperCase() || it.isDigit() }) ||
                        Regex("""^(?:terminal|setor|plat(?:aforma)?|portaria|embarque|desembarque|estacao|ponto\s+final)\b""").containsMatchIn(lastNormUsable)
                    )
                if (usable.isNotEmpty()) {
                    if (lastIsPoiSubPart) {
                        poi = usable.joinToString(" - ")
                    } else if (usable.size == 1 && (strippedExtra || nonStreetPoiPrefixRegex.containsMatchIn(normalizeLoose(usable.first())))) {
                        poi = usable.first()
                    } else {
                        bairroRaw = usable.last()
                        if (usable.size > 1) poi = usable.dropLast(1).joinToString(", ")
                    }
                }
            }
        }

        // Cidade presente no nome do local antes da rua (ex.: "AmorSaúde Duque de Caxias Centro, Av. Pres. Vargas, 223 - Centro")
        // Ignora nomes de cidades que tambem sao sobrenomes/palavras comuns em POIs ("Diniz Batista dos Santos" != Santos-SP!)
        if (city == null && !poi.isNullOrBlank()) {
            val normPoi = " ${normalizeLoose(poi)} "
            val matchedCity = metroCities.firstOrNull { mc ->
                if (mc in ambiguousPoiCityNames) return@firstOrNull false
                val needle = " $mc "
                val idx = normPoi.indexOf(needle)
                if (idx < 0) return@firstOrNull false
                // Se for cidade de 1 palavra precedida de preposicao de sobrenome ("dos/da/do/de"), nao e cidade
                if (!mc.contains(' ')) {
                    val before = normPoi.substring(0, idx).trimEnd()
                    if (before.endsWith(" dos") || before.endsWith(" das") || before.endsWith(" do") || before.endsWith(" da") || before.endsWith(" de")) {
                        return@firstOrNull false
                    }
                }
                true
            }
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
            numberRangeSpan = numberRangeSpan,
            numberRangeRaw = numberRangeRaw,
            streetTruncated = streetTruncated,
            bairroTruncated = bairroTruncated
        )
    }

    /** Chave canonica de logradouro (vale para o texto do card e para os nomes do OpenStreetMap/Google). */
    fun streetKeyOf(name: String): StreetKey? {
        val tokens = normalizeLoose(name.replace(".", ". ")).split(" ").filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        var type: String? = null
        var startIdx = 0
        val first = tokens[0]
        if (tokens.size == 1 && streetTypeCanon[first] != null) return null
        if (streetTypeCanon.containsKey(first) && streetTypeCanon[first] != null && tokens.size >= 2) {
            type = streetTypeCanon[first]
            startIdx = 1
        }
        val coreTokens = tokens.drop(startIdx)
            .map { titleExpansions[it] ?: it }
            .map { tok -> phonetic.fold(tok) { acc, (a, b) -> if (acc == a) b else acc } }
            .filter { it !in connectors }
        val core = coreTokens.joinToString(" ").trim()
        val shortNamedStreet = type != null && shortNamedStreetCoreRegex.matches(core)
        if (core.length < 3 && !shortNamedStreet) return null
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
        // Inicial abreviada no nome da rua ("Avenida L Júnior" <-> "Avenida Lobo Júnior")
        val ta = a.core.split(' ').filter { it.isNotEmpty() }
        val tb = b.core.split(' ').filter { it.isNotEmpty() }
        if (ta.size == tb.size && ta.size >= 2) {
            var hasInitial = false
            var hasLongShared = false
            var allMatch = true
            for (i in ta.indices) {
                val x = ta[i]
                val y = tb[i]
                when {
                    x == y -> if (x.length >= 4) hasLongShared = true
                    x.length == 1 && y.length >= 3 && y.startsWith(x) -> hasInitial = true
                    y.length == 1 && x.length >= 3 && x.startsWith(y) -> hasInitial = true
                    else -> { allMatch = false; break }
                }
            }
            if (allMatch && hasInitial && hasLongShared) return true
        }
        return false
    }

    /**
     * Limpa nomes de estabelecimentos/POIs cortados pela tela ou repetidos pelo card da 99/Uber:
     * - "Delicias da Jack Confeitaria e Pizzaria Delicias da Jack Con" -> "Delicias da Jack Confeitaria e Pizzaria"
     * - "Delicias da Jack Confeitaria e P" -> "Delicias da Jack Confeitaria"
     */
    fun cleanPoiForSearch(raw: String): String {
        var text = stripDescriptiveColonSubtitle(cleanOcrTextGlitches(raw).replace("::", " ").replace(" | ", " ").trim())
        // Remove traducoes/subtitulos parenteticos ("Praça do Parque União(The Union Square Park)", "LBV ... (Escola da LBV no RJ)"),
        // mas preserva apelidos de estacoes de transporte ("Estação de BRT Ibiapina Olaria(Cacique de Ramos)")
        val isTransitPoi = transitPoiRegex.containsMatchIn(normalizeLoose(text))
        val cleanedParens = if (isTransitPoi) {
            text.replace(parentheticalRegex) { m ->
                val inner = m.value.trim().removePrefix("(").removeSuffix(")").trim()
                val innerNorm = normalizeLoose(inner)
                if (innerNorm.isBlank() || foreignParenRegex.containsMatchIn(innerNorm)) {
                    " "
                } else {
                    " ($inner)"
                }
            }.replace(multiSpaceRegex, " ").trim()
        } else {
            text.replace(parentheticalRegex, " ").replace(multiSpaceRegex, " ").trim()
        }
        if (cleanedParens.length >= 5) text = cleanedParens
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
    fun bairroCompatible(cardBairro: String?, geoText: String?, cardTruncated: Boolean = false): Boolean? {
        if (cardBairro.isNullOrBlank() || geoText.isNullOrBlank()) return null
        val a = normalizeBairro(cardBairro)
        val b = normalizeBairro(geoText)
        if (a.isEmpty() || b.isEmpty()) return null
        if (a == b || " $b ".contains(" $a ") || " $a ".contains(" $b ")) return true
        // Tolera 1 erro tipografico de OCR dentro de palavra longa (>= 6 letras) ou 1 letra inserida/omitida em
        // bairro de 5 letras ("Pernha Circular" <-> "Penha Circular", "Ranmos" <-> "Ramos"), sem confundir bairros curtos
        val wa = a.split(' ')
        val wb = b.split(' ')
        if (wa.size == wb.size) {
            var diffs = 0
            var allValid = true
            for (i in wa.indices) {
                if (wa[i] == wb[i]) continue
                diffs++
                val minL = minOf(wa[i].length, wb[i].length)
                val maxL = maxOf(wa[i].length, wb[i].length)
                val lenOk = minL >= 6 || (minL == 5 && maxL == 6)
                if (diffs > 1 || !lenOk ||
                    wa[i].any { it.isDigit() } || wb[i].any { it.isDigit() } ||
                    GeoMath.boundedLevenshtein(wa[i], wb[i], 1) > 1
                ) {
                    allValid = false
                    break
                }
            }
            if (allValid && diffs == 1) return true
        }
        // Bairro truncado no fim pelo card estreito da 99 ("Bonsuc" -> "Bonsucesso", "Penha Cir..." -> "Penha Circular")
        fun truncatedTailMatches(cardWords: List<String>, geoWords: List<String>): Boolean {
            if (cardWords.size < geoWords.size || geoWords.isEmpty()) return false
            val tail = cardWords.takeLast(geoWords.size)
            for (i in 0 until geoWords.lastIndex) {
                if (tail[i] != geoWords[i]) return false
            }
            val lastCard = tail.last()
            val lastGeo = geoWords.last()
            val minLen = if (cardTruncated) 2 else 5
            // OCR tambem corta 1-2 letras na margem direita sem reticencias ("Ramos" -> "Ramo"/"Ram", "Olaria" -> "Olar")
            val ocrRightClip = !cardTruncated && lastCard.length >= 3 &&
                lastGeo.length > lastCard.length && (lastGeo.length - lastCard.length) <= 2
            return (lastCard.length >= minLen || ocrRightClip) &&
                lastGeo.length > lastCard.length && lastGeo.startsWith(lastCard)
        }
        if (truncatedTailMatches(wa, wb)) return true
        return false
    }

    fun expandAbbreviations(raw: String): String {
        return raw
            .replace(Regex("""\bR\.\s*""", RegexOption.IGNORE_CASE), "Rua ")
            .replace(Regex("""^\s*venida\s+""", RegexOption.IGNORE_CASE), "Avenida ")
            .replace(Regex("""\bAv\.\s*""", RegexOption.IGNORE_CASE), "Avenida ")
            .replace(Regex("""\bEstr?\.\s*""", RegexOption.IGNORE_CASE), "Estrada ")
            .replace(Regex("""\bTv\.\s*""", RegexOption.IGNORE_CASE), "Travessa ")
            .replace(Regex("""\b(?:P[çc]a?|Pr)\.\s*""", RegexOption.IGNORE_CASE), "Praça ")
            .replace(Regex("""\bDr\.\s*""", RegexOption.IGNORE_CASE), "Doutor ")
            .replace(Regex("""\bDra\.\s*""", RegexOption.IGNORE_CASE), "Doutora ")
            .replace(Regex("""\bEn[gq]\.\s*""", RegexOption.IGNORE_CASE), "Engenheiro ")
            .replace(Regex("""\bProf\.\s*""", RegexOption.IGNORE_CASE), "Professor ")
            .replace(Regex("""\bSr[gq9o]\.\s*""", RegexOption.IGNORE_CASE), "Sargento ")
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
