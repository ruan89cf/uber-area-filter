package com.ligeirinho.filtrocorridas.platforms

import java.text.Normalizer
import kotlin.math.roundToInt

/**
 * Utilitarios internos puros em Kotlin para normalizacao e leitura de moeda (BRL),
 * distancia (km/m), duracao (h/min), nota e precisao de endereco em plataformas externas.
 */
internal object PlatformTextParsing {

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val UNICODE_SPACE_REGEX = Regex("""[\u00A0\u2007\u202F]""")
    private val MULTI_SPACE_REGEX = Regex("""[\s\u00A0\u2007\u202F]+""")

    // Moeda BRL: opcional '+' antes de 'R$', captura valor com milhar ou decimal.
    private val CURRENCY_REGEX = Regex(
        """(?<![A-Za-z0-9])(\+\s*)?R\$\s*(\d{1,3}(?:\.\d{3})*(?:,\d{1,2})|\d+(?:[.,]\d{1,2})?)(?!\s*(?:/|por\s+)\s*(?:km|h|hora|min)\b)""",
        RegexOption.IGNORE_CASE
    )

    // Identifica taxas unitarias que NAO sao valor total da oferta (ex.: "R$ 2,50/km", "R$ 2,10 por km", "R$ 30/h").
    private val UNIT_RATE_REGEX = Regex(
        """R\$\s*\d+(?:[.,]\d{1,2})?\s*(?:/|por\s+)\s*(?:km|h|hora|min)\b""",
        RegexOption.IGNORE_CASE
    )

    private val KM_REGEX = Regex("""(?<![A-Za-z0-9])~?\s*(\d+(?:[.,]\d+)?)\s*km\b""", RegexOption.IGNORE_CASE)
    private val METER_REGEX = Regex("""(?<![A-Za-z0-9])~?\s*(\d{2,5})\s*m\b(?!\s*(?:in|es|ai|ar))""", RegexOption.IGNORE_CASE)

    // Duracao: "1 h 15 min", "1h20", "25 min", "12 minutos". Ignora contadores "00:35" ou "30s".
    private val HOURS_MIN_REGEX = Regex(
        """(?<![A-Za-z0-9])(\d{1,2})\s*h(?:ora|oras)?(?:\s*(\d{1,2})\s*(?:min|mins|m)?)?\b""",
        RegexOption.IGNORE_CASE
    )
    private val MINUTES_REGEX = Regex(
        """(?<![A-Za-z0-9])(\d{1,3})\s*(?:min|mins|minuto|minutos)\b""",
        RegexOption.IGNORE_CASE
    )
    private val COUNTDOWN_REGEX = Regex(
        """(?:\b\d{1,2}:\d{2}\b|\b\d{1,2}\s*(?:s|seg|segs|segundo|segundos)\b|expira|restam|restante)""",
        RegexOption.IGNORE_CASE
    )

    private val RATING_REGEX = Regex("""(?<![A-Za-z0-9.,])([1-5][.,]\d{1,2})(?![A-Za-z0-9.,])""")

    private val STREET_PREFIX_REGEX = Regex(
        """\b(?:rua|r\.|av\.?|avenida|travessa|tv\.?|alameda|estrada|est\.?|rodovia|rod\.?|praca|largo|viaduto|viela|beco|servidao)\b""",
        RegexOption.IGNORE_CASE
    )
    private val STREET_NUMBER_REGEX = Regex("""(?:,\s*|\bn[ºo°]?\s*)\d{1,5}\b""", RegexOption.IGNORE_CASE)

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9 ]+")

    data class MoneyMatch(
        val cents: Int,
        val hasPlusPrefix: Boolean,
        val startIndex: Int,
        val endIndex: Int
    )

    fun normalizeUnicodeSpaces(text: String): String = UNICODE_SPACE_REGEX.replace(text, " ")

    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(normalizeUnicodeSpaces(text), Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "")
            .lowercase()
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun normalizeAnchor(text: String): String =
        NON_ALNUM_REGEX.replace(fold(text), " ").replace(MULTI_SPACE_REGEX, " ").trim()

    fun isUnitRateOnly(text: String): Boolean {
        val normalized = normalizeUnicodeSpaces(text)
        val stripped = UNIT_RATE_REGEX.replace(normalized, "").trim()
        return UNIT_RATE_REGEX.containsMatchIn(normalized) && !CURRENCY_REGEX.containsMatchIn(stripped)
    }

    /** Extrai todas as ocorrencias monetarias BRL de uma linha em centavos inteiros. */
    fun extractMoneyMatches(text: String): List<MoneyMatch> {
        val normalized = normalizeUnicodeSpaces(text)
        val cleaned = UNIT_RATE_REGEX.replace(normalized, "   ")
        val results = mutableListOf<MoneyMatch>()
        for (m in CURRENCY_REGEX.findAll(cleaned)) {
            val plus = m.groupValues[1].isNotEmpty()
            val rawNum = m.groupValues[2]
            val cents = parseBrlToCents(rawNum) ?: continue
            if (cents in 50..500_000) {
                results.add(MoneyMatch(cents, plus, m.range.first, m.range.last + 1))
            }
        }
        return results
    }

    /** Fallback declarativo seguro: so executa [extraPriceRegexes] se o parser padrao nao achar valor. */
    fun extractMoneyMatchesWithExtras(text: String, extraPriceRegexes: List<String>): List<MoneyMatch> {
        val base = extractMoneyMatches(text)
        if (base.isNotEmpty() || extraPriceRegexes.isEmpty()) return base
        val normalized = normalizeUnicodeSpaces(text)
        for (rawRx in extraPriceRegexes) {
            if (!PlatformRulesConfig.isSafeDeclarativeRegex(rawRx)) continue
            val m = runCatching { Regex(rawRx, RegexOption.IGNORE_CASE).find(normalized) }.getOrNull() ?: continue
            val rawNum = m.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() } ?: continue
            val cents = parseBrlToCents(rawNum) ?: continue
            if (cents in 50..500_000) {
                return listOf(MoneyMatch(cents, hasPlusPrefix = false, m.range.first, m.range.last + 1))
            }
        }
        return emptyList()
    }

    fun parseBrlToCents(raw: String): Int? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        return when {
            ',' in s -> {
                val parts = s.split(',')
                if (parts.size != 2) return null
                val reaisStr = parts[0].replace(".", "")
                val centsStr = parts[1]
                val reais = reaisStr.toIntOrNull() ?: return null
                val cents = when (centsStr.length) {
                    1 -> (centsStr.toIntOrNull() ?: return null) * 10
                    2 -> centsStr.toIntOrNull() ?: return null
                    else -> return null
                }
                reais * 100 + cents
            }
            '.' in s -> {
                val parts = s.split('.')
                if (parts.size == 2 && parts[1].length in 1..2) {
                    val reais = parts[0].toIntOrNull() ?: return null
                    val cents = if (parts[1].length == 1) {
                        (parts[1].toIntOrNull() ?: return null) * 10
                    } else {
                        parts[1].toIntOrNull() ?: return null
                    }
                    reais * 100 + cents
                } else {
                    val reais = s.replace(".", "").toIntOrNull() ?: return null
                    reais * 100
                }
            }
            else -> {
                val reais = s.toIntOrNull() ?: return null
                reais * 100
            }
        }
    }

    /** Extrai todas as distancias em metros inteiros de uma linha (km e m). */
    fun extractDistancesMeters(text: String): List<Int> {
        val normalized = normalizeUnicodeSpaces(text)
        if (UNIT_RATE_REGEX.containsMatchIn(normalized) && !KM_REGEX.containsMatchIn(UNIT_RATE_REGEX.replace(normalized, ""))) {
            return emptyList()
        }
        val cleaned = UNIT_RATE_REGEX.replace(normalized, " ")
        val found = mutableListOf<Pair<Int, Int>>() // (offset, meters)
        for (m in KM_REGEX.findAll(cleaned)) {
            val num = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            val meters = (num * 1000.0).roundToInt()
            if (meters in 50..500_000) {
                found.add(m.range.first to meters)
            }
        }
        for (m in METER_REGEX.findAll(cleaned)) {
            val meters = m.groupValues[1].toIntOrNull() ?: continue
            if (meters in 20..50_000) {
                found.add(m.range.first to meters)
            }
        }
        return found.sortedBy { it.first }.map { it.second }
    }

    /** Fallback declarativo seguro: usa [extraDistanceRegexes] apenas quando o padrao nao encontra distancia. */
    fun extractDistancesMetersWithExtras(text: String, extraDistanceRegexes: List<String>): List<Int> {
        val base = extractDistancesMeters(text)
        if (base.isNotEmpty() || extraDistanceRegexes.isEmpty()) return base
        val normalized = normalizeUnicodeSpaces(text)
        for (rawRx in extraDistanceRegexes) {
            if (!PlatformRulesConfig.isSafeDeclarativeRegex(rawRx)) continue
            val m = runCatching { Regex(rawRx, RegexOption.IGNORE_CASE).find(normalized) }.getOrNull() ?: continue
            val rawVal = m.groupValues.getOrNull(1)?.trim()?.replace(',', '.') ?: continue
            val numeric = rawVal.toDoubleOrNull() ?: continue
            val isMeters = m.value.contains("m", ignoreCase = true) && !m.value.contains("km", ignoreCase = true)
            val meters = if (isMeters) numeric.roundToInt() else (numeric * 1000.0).roundToInt()
            if (meters in 20..500_000) return listOf(meters)
        }
        return emptyList()
    }

    private val nonEta = Regex("""\b(aceit\w*|recus\w*|respon\w*|expir\w*|restam?|restante|esper\w*|preparo|retir\w* em|ha|atras|online|offline|cancel\w*|limite|oferta valida|chega em)\b""")
    private val pickupTime = Regex("""\b(ate (?:a |o )?(?:coleta|loja|restaurante|embarque|passageiro|voce)|para coleta|coleta:|embarque:)""")
    private val tripTime = Regex("""\b(ate (?:o |a )?(?:cliente|entrega|destino)|para entrega|trecho entrega|entrega:|viagem:)""")
    private val totalTime = Regex("""\b(tempo total|duracao total|tempo estimado|duracao da (?:viagem|rota|entrega)|tempo de viagem|eta|total)\b""")
    private val combinedDistTime = Regex("""(?:km|m)\s*(?:/|em|·|•|\||-)\s*(?:\d{1,2}\s*h|\d{1,3}\s*(?:min|mins|minuto))""")
    private val timeOnly = Regex("""(?:\d{1,2}\s*h\s*)?(?:\d{1,3}\s*(?:min|minutos?|mins)|\d{1,2}\s*h)""")

    // A contagem de aceite e o tempo de preparo não fazem parte do deslocamento.
    fun offerDuration(lines: List<OcrLine>, extraDurationRegexes: List<String> = emptyList()): DurationSpec {
        val totals = mutableSetOf<Int>()
        val rowTimes = mutableListOf<Int>()
        val pickup = mutableListOf<Int>()
        val trip = mutableListOf<Int>()
        for (line in lines) {
            val text = fold(line.text)
            val values = extractDurationsSecondsWithExtras(text, extraDurationRegexes)
            if (values.isEmpty() || nonEta.containsMatchIn(text)) continue
            val isPickup = pickupTime.containsMatchIn(text)
            val isTrip = tripTime.containsMatchIn(text)
            when {
                isPickup && isTrip && values.size == 2 -> {
                    pickup.add(values.first())
                    trip.add(values.last())
                }
                values.size != 1 -> return DurationSpec.MISSING
                isPickup -> pickup.add(values.single())
                isTrip -> trip.add(values.single())
                totalTime.containsMatchIn(text) -> totals.add(values.single())
                combinedDistTime.containsMatchIn(text) && extractDistancesMeters(text).isNotEmpty() -> {
                    rowTimes.add(values.single())
                }
                timeOnly.matches(text) -> {
                    val row = lines.filter { it.box.top <= line.box.centerY && line.box.centerY < it.box.bottom }
                    if (row.none { nonEta.containsMatchIn(fold(it.text)) } &&
                        row.any { extractDistancesMeters(it.text).isNotEmpty() }) rowTimes.add(values.single())
                }
            }
        }
        if (totals.size > 1) return DurationSpec.MISSING
        totals.singleOrNull()?.let { return DurationSpec(totalSeconds = it, source = DurationSource.EXPLICIT_TOTAL) }
        if (pickup.size == 1 && trip.size == 1) {
            return DurationSpec(totalSeconds = pickup.single() + trip.single(), toPickupSeconds = pickup.single(),
                deliverySeconds = trip.single(), source = DurationSource.SUM_OF_LEGS)
        }
        if (pickup.isEmpty() && trip.isEmpty()) rowTimes.singleOrNull()?.let {
            return DurationSpec(totalSeconds = it, source = DurationSource.EXPLICIT_TOTAL)
        }
        return DurationSpec.MISSING
    }

    /** Extrai duracoes de trajeto em segundos inteiros (ignora contadores regressivos de oferta). */
    fun extractDurationsSeconds(text: String): List<Int> {
        val folded = fold(text)
        if (COUNTDOWN_REGEX.containsMatchIn(folded) && !MINUTES_REGEX.containsMatchIn(folded) && !HOURS_MIN_REGEX.containsMatchIn(folded)) {
            return emptyList()
        }
        val cleaned = UNIT_RATE_REGEX.replace(normalizeUnicodeSpaces(text), " ")
        val consumedRanges = mutableListOf<IntRange>()
        val found = mutableListOf<Pair<Int, Int>>()

        for (m in HOURS_MIN_REGEX.findAll(cleaned)) {
            val h = m.groupValues[1].toIntOrNull() ?: continue
            val min = m.groupValues[2].toIntOrNull() ?: 0
            if (h in 1..8 && min in 0..59) {
                val sec = h * 3600 + min * 60
                found.add(m.range.first to sec)
                consumedRanges.add(m.range)
            }
        }

        for (m in MINUTES_REGEX.findAll(cleaned)) {
            if (consumedRanges.any { m.range.first in it }) continue
            val mins = m.groupValues[1].toIntOrNull() ?: continue
            if (mins in 1..300) {
                found.add(m.range.first to mins * 60)
            }
        }
        return found.sortedBy { it.first }.map { it.second }
    }

    /** Fallback declarativo seguro: usa [extraDurationRegexes] (grupo 1 em minutos) quando o padrao nao acha duracao. */
    fun extractDurationsSecondsWithExtras(text: String, extraDurationRegexes: List<String>): List<Int> {
        val base = extractDurationsSeconds(text)
        if (base.isNotEmpty() || extraDurationRegexes.isEmpty()) return base
        val normalized = normalizeUnicodeSpaces(text)
        for (rawRx in extraDurationRegexes) {
            if (!PlatformRulesConfig.isSafeDeclarativeRegex(rawRx)) continue
            val m = runCatching { Regex(rawRx, RegexOption.IGNORE_CASE).find(normalized) }.getOrNull() ?: continue
            val mins = m.groupValues.getOrNull(1)?.trim()?.toIntOrNull() ?: continue
            if (mins in 1..300) return listOf(mins * 60)
        }
        return emptyList()
    }

    /** Extrai nota de passageiro (1.0..5.0) evitando confusao com R$, km ou min. */
    fun extractPassengerRating(text: String): Double? {
        if (CURRENCY_REGEX.containsMatchIn(text)) return null
        val cleaned = KM_REGEX.replace(text, " ")
        val folded = fold(cleaned)
        val hasStarOrReviewHint = '★' in text || '⭐' in text || "estrela" in folded ||
            "nota" in folded || Regex("""\(\d+\)""").containsMatchIn(text)
        for (m in RATING_REGEX.findAll(cleaned)) {
            val value = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            if (value in 1.0..5.0) {
                if (hasStarOrReviewHint || cleaned.trim().length <= 14) {
                    return value
                }
            }
        }
        return null
    }

    /** Classifica a precisao geografica de um texto de endereco. */
    fun classifyAddress(rawText: String): AddressSpec {
        val trimmed = rawText.trim()
        val folded = fold(trimmed)
        val precision = when {
            folded.isEmpty() ||
                "oculto" in folded ||
                "apos aceitar" in folded ||
                "disponivel apos" in folded ||
                "endereco protegido" in folded -> AddressPrecision.HIDDEN

            STREET_PREFIX_REGEX.containsMatchIn(folded) || STREET_NUMBER_REGEX.containsMatchIn(folded) ->
                AddressPrecision.EXACT_STREET

            "regiao" in folded || "zona " in folded || "proximo a" in folded ||
                "arredores" in folded || "area " in folded -> AddressPrecision.REGION_HINT

            else -> AddressPrecision.BAIRRO_ONLY
        }
        return AddressSpec(rawText = trimmed, precision = precision)
    }

    fun formatBrlFromCents(cents: Int): String {
        val abs = kotlin.math.abs(cents)
        val reais = abs / 100
        val rem = abs % 100
        val sign = if (cents < 0) "-" else ""
        return "${sign}R$ $reais,${rem.toString().padStart(2, '0')}"
    }
}
