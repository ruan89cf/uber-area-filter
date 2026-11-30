package com.ligeirinho.filtrocorridas.util

/**
 * Privacidade do registro na versao da Play (motoristas que nao sao o dono): o registro fica so no
 * celular, mas pode ser exportado e mandado para alguem. Ponto exato de GPS ou de mapa (5-6 casas,
 * ~1 m) vira ~100 m (3 casas): ainda serve para entender a corrida, mas nao aponta uma casa.
 */
object LogPrivacy {
    /** Par "lat,lng" (virgula, ponto e virgula ou espaco entre eles) com 4 casas ou mais. */
    private val coordPair = Regex("""(-?\d{1,3}\.\d{3})\d+(\s*[,; ]\s*)(-?\d{1,3}\.\d{3})\d+""")

    /** Numero solto depois de lat=/lng=/lon= (ex.: "lat=-22.785432"). */
    private val coordNamed = Regex("""(?i)\b(lat|lng|lon)(\s*[=:]\s*)(-?\d{1,3}\.\d{3})\d+""")

    fun scrub(line: String): String {
        if (line.none { it == '.' }) return line
        val pairs = coordPair.replace(line) { m -> m.groupValues[1] + m.groupValues[2] + m.groupValues[3] }
        return coordNamed.replace(pairs) { m -> m.groupValues[1] + m.groupValues[2] + m.groupValues[3] }
    }
}
