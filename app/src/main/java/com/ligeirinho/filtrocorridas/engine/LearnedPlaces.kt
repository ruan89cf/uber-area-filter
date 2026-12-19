package com.ligeirinho.filtrocorridas.engine

import com.ligeirinho.filtrocorridas.model.LearnedPlace

/**
 * Regras puras (testaveis em JVM) para aprender e consultar coordenadas exatas confirmadas pelo motorista.
 *
 * Principios de seguranca:
 * 1) NUNCA salva rua generica sem numero nem estabelecimento (evita quebrar ruas longas/de divisa).
 * 2) So casa quando o endereco e especifico (rua+numero, estabelecimento/condominio ou rua+bloco/quadra)
 *    e nao ha conflito de bairro explicito.
 * 3) O ponto aprendido entra como coordenada exata e CONTINUA passando por todas as zonas permitidas,
 *    zonas proibidas e calculo de rota real (3 pontos).
 */
object LearnedPlaces {

    /** Precisao maxima aceita do GPS na hora do embarque/destino para oferecer o salvamento (metros). */
    const val MAX_CAPTURE_ACCURACY_M = 30.0

    /** Idade maxima do fix de GPS na hora da captura (ms). */
    const val MAX_CAPTURE_AGE_MS = 15_000L

    /** Distancia (m) abaixo da qual consideramos que o mesmo local ja foi aprendido naquela posicao. */
    const val ALREADY_LEARNED_RADIUS_M = 25.0

    private val blockLotRegex = Regex(
        """\b(bloco|bl|quadra|qd|lote|lt|torre|edificio|ed|condominio|cond|apt|apto)\s*[a-z0-9]+\b"""
    )

    private val genericPoiSet = setOf(
        "brasil", "brazil", "rio de janeiro", "rj", "sao paulo", "sp",
        "s n", "sn", "sem numero", "em breve", "proximo", "perto", "entrada", "saida"
    )

    data class PlaceSpec(
        val key: String,
        val label: String,
        val streetCore: String,
        val number: String,
        val neighborhood: String,
        val poiKey: String
    )

    private val trailingEdgeNoiseRegex = Regex("""(?:\s*[-–—]+\s*\|\s*|\s+\|\s*|\|\s*|\s+[-–—]+\s*)+$""")
    private val poiWordRegex = Regex("""[A-Za-zÀ-ÿ]+""")
    private val clippedFirstWordRegex = Regex("""^[a-zà-ÿ][a-zà-ÿ]{3,}$""")

    /** Remove ruido de borda direita do OCR ("-|", "|", " -") preservando numeros com barra ("70/72"). */
    internal fun stripTrailingEdgeNoise(text: String): String =
        text.trim().replace(trailingEdgeNoiseRegex, "").trimEnd(',', '-', '–', '—', '|', ' ')

    /**
     * Detecta POI provavelmente cortado na 1a letra pelo OCR junto ao icone esquerdo
     * (ex.: "inistério Noah", "upermarket Bonsucesso"): 1a palavra toda em minuscula (>= 4 letras)
     * acompanhada de outra palavra capitalizada no mesmo POI.
     * Preserva siglas curtas ("sms", "ubs", "brt"), camelCase ("iFood") e nomes tudo-minusculo ("bar do zé").
     */
    internal fun isLikelyTruncatedOcrPoi(rawAddress: String?): Boolean {
        val raw = rawAddress?.trim()?.replace(Regex("""^\s*(uber|99)\s*:\s*""", RegexOption.IGNORE_CASE), "")?.trim()
            ?.let { stripTrailingEdgeNoise(it) }
            ?: return false
        if (raw.length < 4) return false
        val parts = AddressParser.parse(raw)
        val cleanedPoi = parts.poi?.trim()?.let { p ->
            val head = p.substringBefore(',').trim()
            if (head.length >= 4) head else p
        } ?: return false
        val words = poiWordRegex.findAll(cleanedPoi).map { it.value }.toList()
        if (words.size < 2) return false
        val firstWord = words.first()
        if (!clippedFirstWordRegex.matches(firstWord)) return false
        return words.drop(1).any { w -> w.firstOrNull()?.isUpperCase() == true }
    }

    /**
     * Extrai uma chave especifica do endereco. Devolve null se o endereco for generico
     * (ex.: so "Rua Uranos, Ramos" ou "Av. Brasil, Bonsucesso" sem numero nem estabelecimento).
     */
    fun extractSpec(rawAddress: String?): PlaceSpec? {
        val raw = rawAddress?.trim()
            ?.replace(Regex("""^\s*(uber|99)\s*:\s*""", RegexOption.IGNORE_CASE), "")
            ?.let { stripTrailingEdgeNoise(it) }
        if (raw.isNullOrBlank() || raw.length < 4) return null

        val parts = AddressParser.parse(raw)
        val streetCore = parts.street?.core?.trim().orEmpty()
        val number = parts.number?.trim()?.lowercase().orEmpty()
        val neighborhood = parts.bairro?.let { TextNormalizer.fingerprintKey(it) }.orEmpty()
        val cleanedPoi = parts.poi?.trim()?.let { p ->
            // Remove complementos apos virgula (ex.: "Cantinho do Ed, bloco 21 qd gh" -> "Cantinho do Ed")
            val head = p.substringBefore(',').trim()
            if (head.length >= 4) head else p
        }
        val rawPoiKey = cleanedPoi?.let { TextNormalizer.fingerprintKey(it) }.orEmpty()
        val poiKey = if (rawPoiKey.length >= 4 && rawPoiKey !in genericPoiSet) rawPoiKey else ""

        val normFull = TextNormalizer.fingerprintKey(raw)
        val blockLotKey = if (streetCore.length >= 3 && number.isEmpty()) {
            blockLotRegex.findAll(normFull).map { it.value.trim() }.distinct().take(2).joinToString(" ")
        } else {
            ""
        }

        val key = when {
            streetCore.length >= 3 && number.isNotEmpty() -> {
                if (neighborhood.isNotEmpty()) "st|$streetCore|$number|$neighborhood" else "st|$streetCore|$number"
            }
            poiKey.isNotEmpty() -> {
                val anchor = streetCore.ifEmpty { neighborhood }
                if (anchor.isNotEmpty()) "poi|$poiKey|$anchor" else "poi|$poiKey"
            }
            streetCore.length >= 3 && blockLotKey.isNotEmpty() -> {
                if (neighborhood.isNotEmpty()) "blk|$streetCore|$blockLotKey|$neighborhood" else "blk|$streetCore|$blockLotKey"
            }
            else -> return null
        }

        val cleanLabel = stripTrailingEdgeNoise(raw.replace(Regex("""\s+"""), " ")).take(72).trimEnd(',', '-', '|', ' ')
        return PlaceSpec(
            key = key,
            label = cleanLabel,
            streetCore = streetCore,
            number = number,
            neighborhood = neighborhood,
            poiKey = poiKey
        )
    }

    /** Cria um LearnedPlace pronto para salvar, se o endereco for especifico e as coordenadas forem validas. */
    fun create(
        rawAddress: String?,
        lat: Double,
        lng: Double,
        savedAt: Long = System.currentTimeMillis()
    ): LearnedPlace? {
        if (!lat.isFinite() || !lng.isFinite() || (lat == 0.0 && lng == 0.0)) return null
        val spec = extractSpec(rawAddress) ?: return null
        // Quando a chave depende de POI (sem nº de porta), bloqueia gravacao de POI com 1a letra cortada pelo OCR
        if (spec.key.startsWith("poi|") && isLikelyTruncatedOcrPoi(rawAddress)) return null
        return LearnedPlace(
            key = spec.key,
            label = spec.label,
            lat = lat,
            lng = lng,
            savedAt = savedAt,
            streetCore = spec.streetCore,
            number = spec.number,
            neighborhood = spec.neighborhood,
            poiKey = spec.poiKey
        )
    }

    private fun neighborhoodCompatible(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return true
        return a == b
    }

    /** Procura um ponto exato ja aprendido pelo motorista para este endereco (mais recente primeiro). */
    fun findMatch(rawAddress: String?, places: List<LearnedPlace>): LearnedPlace? {
        if (places.isEmpty()) return null
        val spec = extractSpec(rawAddress) ?: return null
        val ordered = if (places.size <= 1) places else places.sortedByDescending { it.savedAt }

        // 1) Chave exata
        ordered.firstOrNull { p ->
            p.key == spec.key && neighborhoodCompatible(p.neighborhood, spec.neighborhood)
        }?.let { return it }

        // 2) Rua + numero exatos (ex.: "UNIGAMA, Av. Brasil, 5843" <-> "Av. Brasil, 5843, Bonsucesso")
        if (spec.streetCore.length >= 3 && spec.number.isNotEmpty()) {
            ordered.firstOrNull { p ->
                p.streetCore == spec.streetCore &&
                    p.number == spec.number &&
                    neighborhoodCompatible(p.neighborhood, spec.neighborhood)
            }?.let { return it }
        }

        // 3) Mesmo POI/estabelecimento/condominio na mesma rua ou bairro
        if (spec.poiKey.length >= 4) {
            ordered.firstOrNull { p ->
                p.poiKey == spec.poiKey &&
                    (p.streetCore.isEmpty() || spec.streetCore.isEmpty() || p.streetCore == spec.streetCore) &&
                    neighborhoodCompatible(p.neighborhood, spec.neighborhood)
            }?.let { return it }
        }

        return null
    }

    /** Verdadeiro se este endereco ja esta salvo perto (<= 25 m) da coordenada capturada. */
    fun isAlreadySavedNear(
        rawAddress: String?,
        lat: Double,
        lng: Double,
        places: List<LearnedPlace>
    ): Boolean {
        val existing = findMatch(rawAddress, places) ?: return false
        val distM = AreaEvaluator.haversineKm(existing.lat, existing.lng, lat, lng) * 1000.0
        return distM <= ALREADY_LEARNED_RADIUS_M
    }
}
