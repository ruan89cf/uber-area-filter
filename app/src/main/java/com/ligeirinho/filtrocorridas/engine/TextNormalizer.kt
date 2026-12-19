package com.ligeirinho.filtrocorridas.engine

import java.text.Normalizer
import java.util.Locale

/**
 * Utilitario para normalizar textos (remove acentos, converte para minusculas e limpa espacos).
 */
object TextNormalizer {
    private val diacriticsRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val whitespaceRegex = Regex("\\s+")
    private val nonAlphaNumRegex = Regex("[^a-z0-9]+")

    // Atalho de voz da 99 ("OK, corrida cancelada") fica fixo no mapa durante a viagem e o OCR
    // as vezes junta com a rua do lado ("R OK, corrida cancelada", "Glorin OK, corrida cancelada").
    // 21/11: tambem grudado sem espaco na palavra de antes ("Esperar um instarOK, corrida cancelada").
    private val voiceCancelShortcutRegex = Regex("""(?:ok|\bo)\b\W{0,3}(corrida|viagem) cancelada""")

    /** Remove o atalho de voz "ok, corrida cancelada" de uma linha ja normalizada. */
    fun withoutVoiceCancelShortcut(norm: String): String = voiceCancelShortcutRegex.replace(norm, " ")

    fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFD)
        return diacriticsRegex.replace(decomposed, "")
            .lowercase(Locale.ROOT)
            .replace(whitespaceRegex, " ")
            .trim()
    }

    /** Chave estavel para comparar a mesma oferta entre frames de OCR (ignora virgulas, hifens e espacos soltos). */
    fun fingerprintKey(input: String): String =
        nonAlphaNumRegex.replace(normalize(input), " ").trim()
}
