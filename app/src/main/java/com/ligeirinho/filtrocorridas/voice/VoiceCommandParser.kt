package com.ligeirinho.filtrocorridas.voice

import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Gramatica fechada e interpretacao estrita de comandos de voz (Aceitar / Recusar).
 * Proibe palavras soltas como "sim" ou "nao" para evitar acionamento acidental em conversas.
 */
object VoiceCommandParser {

    enum class VoiceAction { ACCEPT, REJECT }

    /** Gramatica fechada enviada ao decodificador Vosk (so pontua estes comandos vs [unk]). */
    const val VOSK_GRAMMAR =
        """["aceitar","aceita","aceito","pegar","pega","recusar","recusa","recuso","rejeitar","rejeita","passar","passa","pular","pula","[unk]"]"""

    private val acceptTokens = setOf("aceitar", "aceita", "aceito", "pegar", "pega")
    private val rejectTokens = setOf("recusar", "recusa", "recuso", "rejeitar", "rejeita", "passar", "passa", "pular", "pula")

    fun parse(rawText: String?): VoiceAction? {
        if (rawText.isNullOrBlank()) return null
        val norm = TextNormalizer.normalize(rawText)
        if (norm.isBlank()) return null
        val tokens = norm.split(' ').filter { it.isNotBlank() && it != "unk" }
        if (tokens.isEmpty()) return null
        val hasAccept = tokens.any { it in acceptTokens }
        val hasReject = tokens.any { it in rejectTokens }
        return when {
            hasAccept && !hasReject -> VoiceAction.ACCEPT
            hasReject && !hasAccept -> VoiceAction.REJECT
            else -> null
        }
    }

    /** Extrai texto reconhecido do JSON do Vosk (`{"text": "..."}` ou `{"partial": "..."}`). */
    fun extractVoskText(json: String?, isPartial: Boolean): String {
        if (json.isNullOrBlank()) return ""
        return runCatching {
            val key = if (isPartial) "partial" else "text"
            org.json.JSONObject(json).optString(key).trim()
        }.getOrDefault("")
    }

    /** Resumo curto falado (~1,5 s) opcional antes de abrir o microfone: preco, R$/km e destino. */
    fun buildShortSpeech(offer: ParsedRideOffer): String {
        val parts = mutableListOf<String>()
        offer.ridePrice?.let { price ->
            val reais = price.toInt()
            val centavos = ((price - reais) * 100.0).roundToInt().coerceIn(0, 99)
            val txt = if (centavos == 0) "$reais reais" else "$reais e ${String.format(Locale.US, "%02d", centavos)}"
            parts += txt
        }
        offer.pricePerKm?.let { pkm ->
            val r = pkm.toInt()
            val c = ((pkm - r) * 100.0).roundToInt().coerceIn(0, 99)
            val txt = if (c == 0) "$r por quilômetro" else "$r e ${String.format(Locale.US, "%02d", c)} o quilômetro"
            parts += txt
        }
        val destRaw = offer.dropoffAddress?.takeIf { it.isNotBlank() }
        if (destRaw != null) {
            val parsed = AddressParser.parse(destRaw)
            val place = parsed.bairroRaw?.takeIf { it.isNotBlank() }
                ?: parsed.poi?.takeIf { it.isNotBlank() }
                ?: parsed.streetRaw?.takeIf { it.isNotBlank() }
            if (!place.isNullOrBlank()) {
                parts += place.take(36)
            }
        }
        return parts.joinToString(", ")
    }
}
