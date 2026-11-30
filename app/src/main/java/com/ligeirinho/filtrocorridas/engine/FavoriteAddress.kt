package com.ligeirinho.filtrocorridas.engine

/**
 * Endereco de passageiro fixo (Favoritos): texto limpo para achar o ponto e para abrir a navegacao.
 *
 * "99: Rua Srg. Pinto de Oliveira, 50, Ramos" -> "Rua Sargento Pinto de Oliveira, 50, Ramos, Rio de Janeiro, RJ".
 * Antes ia "99: ..." com abreviacao e SEMPRE "Rio de Janeiro" (ate em corrida de Duque de Caxias), e o mapa
 * errava o numero (pino 140 m longe na favorita da giovanna, 20/11/2026).
 */
object FavoriteAddress {
    private val appPrefix = Regex("""^\s*(?:99|uber)\s*:\s*""", RegexOption.IGNORE_CASE)
    private val metroCity = Regex(
        """\b(rio de janeiro|duque de caxias|sao joao de meriti|nova iguacu|belford roxo|nilopolis|mesquita|""" +
            """niteroi|sao goncalo|mage|queimados|itaguai|seropedica|japeri|marica|itaborai|guapimirim|petropolis)\b"""
    )

    /** Tira o "99:" / "UBER:" que o app poe na frente do endereco. */
    fun clean(address: String): String = address.replace(appPrefix, "").trim()

    /** Sem endereco de verdade (o app grava "Embarque registrado as..." quando nao leu o endereco). */
    fun isPlaceholder(address: String): Boolean {
        val c = clean(address)
        return c.isBlank() || c.startsWith("Embarque registrado") || c == "Destino registrado" ||
            c == "Embarque" || c == "Destino"
    }

    /** Texto para o Google Maps / Geocoder: abreviacoes por extenso e a cidade certa. */
    fun mapsQuery(address: String): String {
        val c = clean(address)
        if (c.isBlank()) return c
        val expanded = AddressParser.expandAbbreviations(c).replace(Regex("""\s+"""), " ").trim()
        val hasCity = metroCity.containsMatchIn(TextNormalizer.normalize(expanded))
        return if (hasCity) "$expanded, RJ" else "$expanded, Rio de Janeiro, RJ"
    }
}
