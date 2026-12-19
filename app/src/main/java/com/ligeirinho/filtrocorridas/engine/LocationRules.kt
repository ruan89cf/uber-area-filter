package com.ligeirinho.filtrocorridas.engine

import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.util.PT_BR

/**
 * Regras de decisao geografica (Kotlin puro, testavel no JVM).
 *
 * Principio: so aprova (INSIDE) quando ha PROVA de que o endereco esta dentro da zona.
 * Quando as evidencias nao bastam, devolve UNCERTAIN — que NUNCA e aceito automaticamente.
 *
 * Evidencias, da mais forte para a mais fraca:
 *  1. Zona proibida (qualquer coordenada validada caindo nela ou a ate 25 m dela)  -> OUTSIDE
 *  2. Coordenada do NUMERO (rua + numero conferidos com o card, bairro sem conflito)
 *       >= 40 m dentro da divisa -> INSIDE | >= 40 m fora -> OUTSIDE | faixa da divisa -> depende da rua
 *  3. Rua INTERNA (traçado inteiro dentro da zona, calculado do mapa) ou rua confiavel (marcada por voce) -> INSIDE
 *  4. Rua de DIVISA (entra e sai da zona) sem numero -> UNCERTAIN
 *  5. Rua que nao encosta em nenhuma zona -> OUTSIDE
 *  6. So POI/bairro: so decide se o ponto estiver bem longe da divisa
 */
enum class AreaVerdictKind { INSIDE, OUTSIDE, UNCERTAIN }

data class AreaVerdict(
    val kind: AreaVerdictKind,
    val reason: String,
    val zoneId: Long? = null,
    val zoneName: String? = null,
    val explicitBlocked: Boolean = false
) {
    val ok: Boolean get() = kind == AreaVerdictKind.INSIDE
}

/**
 * NUMBER = o numero de porta do card; POI = ponto de referencia/estabelecimento/estacao/passarela (regra geral:
 * disco de 100 m dentro da borda externa do bloco); NEIGHBOR = numero vizinho na mesma rua; STREET = so a rua;
 * AREA = bairro/ponto generico.
 */
enum class FixPrecision { NUMBER, POI, NEIGHBOR, STREET, AREA }

/** Caixa que uma rua inteira ocupa no mapa. */
data class GeoBox(val south: Double, val west: Double, val north: Double, val east: Double)

data class GeoFix(
    val lat: Double,
    val lng: Double,
    val precision: FixPrecision,
    /** NEIGHBOR: o numero do card pode estar ate esta distancia (m) do ponto do numero vizinho. */
    val marginM: Double = 0.0,
    /** STREET: caixa que a rua inteira ocupa (a AWS informa quando acha so a rua). */
    val extent: GeoBox? = null,
    /**
     * Quando true (ex.: bairro divergente validado so por proximidade <= 2,5 km do bairro do card,
     * sem prova de distancia do GPS/corrida): serve SOMENTE para recusar (OUTSIDE), NUNCA para aceitar sozinho.
     */
    val rejectOnly: Boolean = false,
    /** true quando a coordenada do numero exato veio da base oficial de portas do IBGE (CNEFE NV_GEO 1-2). */
    val fromCnefe: Boolean = false,
    /** true quando a coordenada exata foi confirmada e salva pelo proprio motorista (GPS <= 30 m). */
    val fromUserLearned: Boolean = false
)

/** Resultado da busca de endereco/local da AWS/IBGE (pelo servidor). */
data class RemoteGeoHit(
    val lat: Double,
    val lng: Double,
    val street: String?,
    val number: String?,
    val district: String?,
    val subDistrict: String?,
    val locality: String?,
    val region: String?,
    val placeType: String?,
    /** So para placeType "Street": caixa que a rua inteira ocupa. */
    val bbox: GeoBox? = null,
    /** Nome do local/estabelecimento/estacao BRT retornado pela AWS (Places v2 Title). */
    val title: String? = null,
    /** Origem do ponto no servidor ("cnefe", "osm-poi", "aws", etc.). */
    val source: String? = null
)

/** Embarque: posicao do motorista + distancia que a 99/Uber mostrou ate o embarque. */
data class PickupHint(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Double,
    val km: Double,
    val ageMs: Long = 0L
) {
    /** Limite fisico superior: linha reta NUNCA pode ser maior que a rota (desconta deslocamento pela idade do GPS). */
    fun withinUpperBound(pLat: Double, pLng: Double): Boolean {
        val d = AreaEvaluator.haversineKm(lat, lng, pLat, pLng) * 1000.0
        val r = km * 1000.0
        val motionSlackM = (ageMs.coerceAtLeast(0L) / 1000.0) * 18.0
        return d <= r * 1.05 + accuracyMeters + motionSlackM + 150.0
    }

    /** Para ruas (placeType == Street com bbox): mede ate o ponto MAIS PROXIMO da caixa, nao o ponto medio. */
    fun withinUpperBoundBox(box: GeoBox): Boolean {
        val cLat = lat.coerceIn(box.south, box.north)
        val cLng = lng.coerceIn(box.west, box.east)
        return withinUpperBound(cLat, cLng)
    }

    /** O ponto achado no mapa fica na distancia certa do motorista? (linha reta <= rota; rota <= ~3x linha reta) */
    fun consistentWith(pLat: Double, pLng: Double): Boolean {
        val d = AreaEvaluator.haversineKm(lat, lng, pLat, pLng) * 1000.0
        val r = km * 1000.0
        val motionSlackM = (ageMs.coerceAtLeast(0L) / 1000.0) * 18.0
        return d <= r * 1.05 + accuracyMeters + motionSlackM + 150.0 && d >= r * 0.3 - 250.0
    }

    companion object {
        fun from(fix: DriverFix?, pickupKm: Double?): PickupHint? {
            if (fix == null || pickupKm == null || pickupKm <= 0.0) return null
            if (fix.ageMs > LocationRules.DRIVER_MAX_AGE_MS || fix.accuracyMeters > LocationRules.DRIVER_MAX_ACCURACY_M) return null
            return PickupHint(fix.lat, fix.lng, fix.accuracyMeters, pickupKm, fix.ageMs.coerceAtLeast(0L))
        }
    }
}

/**
 * Destino: ponto ja comprovado do embarque + distancia da corrida mostrada no card (embarque -> destino).
 * Usado para aceitar destino com bairro divergente (ex.: 99 diz Parque Duque, HERE/IBGE diz 25 de Agosto)
 * somente quando ha um unico candidato coerente na distancia certa da viagem.
 */
data class DropoffHint(
    val pickupLat: Double,
    val pickupLng: Double,
    val pickupMarginM: Double,
    val km: Double
) {
    /** Limite fisico superior: linha reta emb -> dest nunca pode exceder o km da corrida no card + folgas. */
    fun withinUpperBound(dLat: Double, dLng: Double): Boolean {
        val d = AreaEvaluator.haversineKm(pickupLat, pickupLng, dLat, dLng) * 1000.0
        val r = km * 1000.0
        return d <= r * 1.05 + pickupMarginM + 150.0
    }

    /** Para ruas (placeType == Street com bbox): mede ate o ponto MAIS PROXIMO da caixa, nao o ponto medio. */
    fun withinUpperBoundBox(box: GeoBox): Boolean {
        val cLat = pickupLat.coerceIn(box.south, box.north)
        val cLng = pickupLng.coerceIn(box.west, box.east)
        return withinUpperBound(cLat, cLng)
    }

    /** Prova positiva para superar bairro divergente: exige ancora precisa (<= MAX_ANCHOR_MARGIN_M). */
    fun consistentWith(dLat: Double, dLng: Double): Boolean {
        if (pickupMarginM > MAX_ANCHOR_MARGIN_M) return false
        val d = AreaEvaluator.haversineKm(pickupLat, pickupLng, dLat, dLng) * 1000.0
        val r = km * 1000.0
        return d <= r * 1.05 + pickupMarginM + 150.0 && d >= r * 0.30 - pickupMarginM - 250.0
    }

    companion object {
        const val MAX_ANCHOR_MARGIN_M = 450.0
        const val MAX_UPPER_BOUND_ANCHOR_M = 6000.0

        fun from(
            pickupAnchor: Pair<Double, Double>?,
            pickupMarginM: Double,
            dropoffKm: Double?,
            allowWideUpperBoundOnly: Boolean = false
        ): DropoffHint? {
            if (pickupAnchor == null || dropoffKm == null || dropoffKm <= 0.0) return null
            val limit = if (allowWideUpperBoundOnly) MAX_UPPER_BOUND_ANCHOR_M else MAX_ANCHOR_MARGIN_M
            if (pickupMarginM > limit) return null
            return DropoffHint(pickupAnchor.first, pickupAnchor.second, pickupMarginM.coerceAtLeast(0.0), dropoffKm)
        }
    }
}

enum class StreetKnowledge { INTERNAL, TRUSTED, TOUCHES, NOT_IN_ZONE, UNKNOWN }

data class StreetEvidence(
    val knowledge: StreetKnowledge,
    val zone: MapZone? = null,
    val matchedName: String? = null,
    /** TOUCHES porque o mesmo nome aparece em mais de um bloco de zonas e o mapa nao disse qual (item 0). */
    val sameNameElsewhere: Boolean = false,
    /** Via larga (motorway/trunk dos tiles): nunca interna; nº exige porta exata do IBGE ou GPS. */
    val isWideRoad: Boolean = false
)

/** Posicao atual do motorista (GPS do aparelho). */
data class DriverFix(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Double,
    val ageMs: Long
)

object LocationRules {

    const val BLOCKED_BUFFER_M = 25.0
    const val NUMBER_MIN_DEPTH_M = 40.0
    const val POI_MIN_DEPTH_M = 100.0
    const val NUMBER_OUTSIDE_DEPTH_M = -40.0
    const val PLACE_MIN_DEPTH_M = 250.0
    const val PLACE_OUTSIDE_DEPTH_M = -250.0
    const val STREET_FAR_OUTSIDE_M = -600.0
    const val STREET_CONTRADICTION_M = -400.0
    const val BAIRRO_ONLY_OUTSIDE_M = -1500.0
    const val BAIRRO_FAR_M = 2500.0
    const val DRIVER_MAX_AGE_MS = 20_000L
    const val DRIVER_MAX_ACCURACY_M = 60.0

    fun decide(
        parts: AddressParts,
        street: StreetEvidence,
        fixes: List<GeoFix>,
        allowedZones: List<MapZone>,
        blockedZones: List<MapZone>,
        driverEvidence: AreaVerdict? = null,
        homonymSuspected: Boolean = false,
        remoteAttempted: Boolean = true,
        distanceVetoed: Boolean = false
    ): AreaVerdict {
        val label = (parts.streetRaw ?: parts.poi ?: parts.bairroRaw ?: parts.raw).take(48).trimEnd(',', '-', ' ')

        val rawTopPrecision = fixes.minByOrNull { it.precision.ordinal }?.precision
        val rawTopFixes = fixes.filter { it.precision == rawTopPrecision }

        // 1. Zona proibida vence tudo (considera todos os fixes, inclusive rejectOnly)
        for (f in rawTopFixes) {
            val extraMargin = when (f.precision) {
                FixPrecision.POI -> POI_MIN_DEPTH_M
                else -> f.marginM
            }
            for (b in blockedZones) {
                // POI: disco inteiro de 100 m + 25 m (125 m); numero vizinho: folga + 25 m
                if (GeoMath.depthMeters(f.lat, f.lng, b) >= -(BLOCKED_BUFFER_M + extraMargin)) {
                    return AreaVerdict(
                        AreaVerdictKind.OUTSIDE,
                        "Zona Proibida (${b.name})",
                        explicitBlocked = true
                    )
                }
            }
        }

        // Fix rejectOnly (bairro divergente) serve SOMENTE para recusar se cair FORA da zona;
        // nunca pode envenenar/rebaixar um fix ja validado no bairro certo (rejectOnly=false) quando ambos estao dentro!
        val verifiedFixes = fixes.filter { !it.rejectOnly }
        val anyRejectOnlyOutside = allowedZones.isNotEmpty() && fixes.any { f ->
            f.rejectOnly && GeoMath.outerBlockDepthMeters(f.lat, f.lng, allowedZones) < 0.0
        }
        val effectiveFixes = if (verifiedFixes.isNotEmpty() && !anyRejectOnlyOutside) verifiedFixes else fixes
        val topPrecision = effectiveFixes.minByOrNull { it.precision.ordinal }?.precision
        val topFixes = effectiveFixes.filter { it.precision == topPrecision }

        if (allowedZones.isEmpty()) {
            // Sem zona verde: vale a lista manual de ruas e/ou so as zonas proibidas
            return when (street.knowledge) {
                StreetKnowledge.INTERNAL, StreetKnowledge.TRUSTED, StreetKnowledge.TOUCHES ->
                    AreaVerdict(AreaVerdictKind.INSIDE, street.matchedName ?: label)
                StreetKnowledge.NOT_IN_ZONE ->
                    AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (fora da lista)")
                StreetKnowledge.UNKNOWN -> if (topFixes.isNotEmpty() && blockedZones.isNotEmpty()) {
                    AreaVerdict(AreaVerdictKind.INSIDE, label)
                } else {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (sem localização)")
                }
            }
        }

        fun depthOf(f: GeoFix): Pair<MapZone, Double> =
            GeoMath.effectiveZoneDepth(f.lat, f.lng, allowedZones) ?: (allowedZones.first() to Double.NEGATIVE_INFINITY)

        // 1b. Ponto exato confirmado e salvo pelo proprio motorista (GPS <= 30 m no embarque/destino):
        // ja passou pela Zona Proibida no passo 1 acima; agora respeita exatamente o desenho atual das zonas verdes.
        val learnedFix = topFixes.firstOrNull { it.fromUserLearned && !it.rejectOnly }
        if (learnedFix != null) {
            val (zone, depth) = depthOf(learnedFix)
            return if (depth >= 0.0) {
                AreaVerdict(AreaVerdictKind.INSIDE, "$label (local salvo)", zone.id, zone.name)
            } else {
                AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (${outsideBy(depth)} fora da área · local salvo)")
            }
        }

        val streetZone = street.zone
        val streetIsSafe = !street.isWideRoad && (street.knowledge == StreetKnowledge.INTERNAL || street.knowledge == StreetKnowledge.TRUSTED)

        // 2. Evidencia pelo GPS do motorista (so para EMBARQUE; calculada fora daqui)
        if (driverEvidence != null) {
            if (driverEvidence.kind == AreaVerdictKind.OUTSIDE) return driverEvidence
            if (driverEvidence.kind == AreaVerdictKind.INSIDE) {
                val strongContradiction = topPrecision == FixPrecision.NUMBER &&
                    topFixes.any { depthOf(it).second <= NUMBER_OUTSIDE_DEPTH_M }
                return if (strongContradiction) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (GPS x mapa divergem)")
                } else if (allowedZones.size > 1) {
                    // Com zonas vizinhas, o GPS garante "dentro da uniao", mas o embarque pode estar
                    // na zona ao lado: se o mapa ou a lista de ruas identificar a zona exata, usa ela!
                    val mappedZone = topFixes
                        .takeIf {
                            topPrecision == FixPrecision.NUMBER || topPrecision == FixPrecision.POI ||
                                topPrecision == FixPrecision.NEIGHBOR || topPrecision == FixPrecision.STREET
                        }
                        ?.firstOrNull()
                        ?.let { depthOf(it) }
                        ?.takeIf { it.second >= 0.0 }
                        ?.first
                        ?: streetZone
                    if (mappedZone != null) {
                        driverEvidence.copy(zoneId = mappedZone.id, zoneName = mappedZone.name)
                    } else {
                        driverEvidence
                    }
                } else {
                    driverEvidence
                }
            }
        }

        // 3. Coordenada do numero
        if (topPrecision == FixPrecision.NUMBER) {
            val depths = topFixes.map { depthOf(it) }
            val primary = depths.first()
            val minD = depths.minOf { it.second }
            val maxD = depths.maxOf { it.second }
            val outerPrimary = GeoMath.outerBlockDepthMeters(topFixes.first().lat, topFixes.first().lng, allowedZones)
            val fmt = String.format(PT_BR, "%.0f m", primary.second)
            val canAccept = topFixes.none { it.rejectOnly }

            // Via larga (motorway/trunk dos tiles): com numero, so aprova com porta exata do IBGE (CNEFE)
            // >= 40 m da borda externa do bloco (ou pelo GPS no passo 2). Ponto fora continua recusa.
            if (street.isWideRoad) {
                val cnefeFixes = topFixes.filter { it.fromCnefe && !it.rejectOnly }
                if (cnefeFixes.isNotEmpty()) {
                    val cDepths = cnefeFixes.map { depthOf(it) }
                    val cPrimary = cDepths.first()
                    val cMaxD = cDepths.maxOf { it.second }
                    val cOuter = GeoMath.outerBlockDepthMeters(cnefeFixes.first().lat, cnefeFixes.first().lng, allowedZones)
                    val allCnefeDeep = cnefeFixes.all {
                        GeoMath.unionDepthAtLeast(it.lat, it.lng, allowedZones, NUMBER_MIN_DEPTH_M)
                    }
                    if (allCnefeDeep) {
                        return AreaVerdict(AreaVerdictKind.INSIDE, label, cPrimary.first.id, cPrimary.first.name)
                    }
                    if (cMaxD < 0.0) {
                        return AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (${outsideBy(cMaxD)} fora da área)")
                    }
                    val absFmt = String.format(PT_BR, "%.0f m", kotlin.math.abs(cOuter))
                    return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (via larga na divisa: $absFmt por dentro)")
                }
                // Porta exata nao existe no IBGE, mas ha numero VIZINHO oficial do IBGE na mesma pista (par/impar)
                // concordando com o pino do numero (ex.: Av. Brasil 5455 x vizinho IBGE 5493) e ambos >= 40 m dentro:
                val cnefeNeighbors = fixes.filter { it.precision == FixPrecision.NEIGHBOR && it.fromCnefe && !it.rejectOnly }
                if (canAccept && cnefeNeighbors.isNotEmpty()) {
                    val numAndNeighAgree = topFixes.all { tf ->
                        GeoMath.unionDepthAtLeast(tf.lat, tf.lng, allowedZones, NUMBER_MIN_DEPTH_M) &&
                            cnefeNeighbors.any { nf ->
                                GeoMath.unionDepthAtLeast(nf.lat, nf.lng, allowedZones, NUMBER_MIN_DEPTH_M) &&
                                    AreaEvaluator.haversineKm(tf.lat, tf.lng, nf.lat, nf.lng) * 1000.0 <= maxOf(150.0, nf.marginM)
                            }
                    }
                    if (numAndNeighAgree) {
                        return AreaVerdict(AreaVerdictKind.INSIDE, label, primary.first.id, primary.first.name)
                    }
                }
                if (maxD < 0.0) {
                    return AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (${outsideBy(maxD)} fora da área)")
                }
                // A porta do IBGE so-para-recusar (bairro diverge) sai de topFixes quando ha outro ponto validado:
                // olha a lista inteira para o texto nao dizer "sem porta exata" com a porta existindo (Av. Brasil 6505)
                val hasBlockedCnefe = topFixes.any { it.fromCnefe } || fixes.any { it.fromCnefe && it.rejectOnly }
                val wideMsg = when {
                    hasBlockedCnefe && distanceVetoed -> "$label (o mapa não bate com a distância do card)"
                    hasBlockedCnefe -> "$label (via larga: bairro diverge na porta do IBGE)"
                    else -> "$label (via larga: sem porta exata do IBGE)"
                }
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, wideMsg)
            }

            val allDeepInside = canAccept && topFixes.all {
                GeoMath.unionDepthAtLeast(it.lat, it.lng, allowedZones, NUMBER_MIN_DEPTH_M)
            }
            if (allDeepInside) {
                return AreaVerdict(AreaVerdictKind.INSIDE, label, primary.first.id, primary.first.name)
            }
            // Regra do dono (20/11/2026): caiu FORA da linha da zona, mesmo 1 metro, e "fora da area" (nao "incerto").
            // Rua interna so segura como "incerto" se o desvio for pequeno (<= 250 m); se o numero validado caiu
            // longe (> 250 m fora, ex.: homonimo no Centro a -7701 m ou Av. Brasil -804 m), recusa direto!
            if (maxD < 0.0) {
                return if (streetIsSafe && maxD > -250.0) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (mapa: fora $fmt, rua interna)")
                } else {
                    AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (${outsideBy(maxD)} fora da área)")
                }
            }
            if (!canAccept) {
                val msg = if (distanceVetoed) "$label (o mapa não bate com a distância do card)" else "$label (bairro diverge: você decide)"
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, msg)
            }
            if (primary.second >= 0.0 && minD > NUMBER_OUTSIDE_DEPTH_M && streetIsSafe) {
                val z = streetZone ?: primary.first
                return AreaVerdict(AreaVerdictKind.INSIDE, label, z.id, z.name)
            }
            // Profundidade positiva = dentro da zona (ate a borda externa do bloco); negativa = fora
            val shown = if (outerPrimary >= 0.0) outerPrimary else primary.second
            val side = if (shown >= 0.0) "por dentro" else "por fora"
            val absFmt = String.format(PT_BR, "%.0f m", kotlin.math.abs(shown))
            val gap = gapNote(topFixes.first().lat, topFixes.first().lng, allowedZones)
            return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (na divisa: $absFmt $side$gap)")
        }

        // 3a. Ponto de referencia / POI (regra geral, sem lista de palavras: disco de 100 m ate a borda externa do bloco;
        //     ponto fora da linha continua recusa automatica; Zona Proibida ja verificada a 125 m no passo 1).
        if (topPrecision == FixPrecision.POI) {
            val depths = topFixes.map { depthOf(it) }
            val primary = depths.first()
            val maxD = depths.maxOf { it.second }
            val canAccept = topFixes.none { it.rejectOnly }
            val allDeepInside = canAccept && topFixes.all {
                GeoMath.unionDepthAtLeast(it.lat, it.lng, allowedZones, POI_MIN_DEPTH_M)
            }
            if (allDeepInside) {
                return AreaVerdict(AreaVerdictKind.INSIDE, label, primary.first.id, primary.first.name)
            }
            if (maxD < 0.0) {
                // Barreira viaria/ferroviaria (Passarela, BRT, Estacao de Trem) cujo pino unico cai no canteiro central
                // ou pista contraria a <= 45 m da borda (ex.: Passarela 9 a 8-30 m da Av. Brasil): nao recusa no escuro,
                // envia para UNCERTAIN para a conferencia obrigatoria de rota + sonda paralela de 65 m decidir o lado real.
                // (Zona Proibida ja foi bloqueada com margem de 125 m no passo 1 acima.)
                if (TrafficCheck.isBarrierAddress(parts.raw) && maxD >= -45.0) {
                    return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (na divisa da via: ${outsideBy(maxD)} fora)")
                }
                return AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (${outsideBy(maxD)} fora da área)")
            }
            if (!canAccept) {
                val msg = if (distanceVetoed) "$label (o mapa não bate com a distância do card)" else "$label (bairro diverge: você decide)"
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, msg)
            }
            // Texto com o lado certo (antes "local a X m da borda" usava abs() e escondia o ponto que estava fora)
            val minD = depths.minOf { it.second }
            if (minD < 0.0) {
                val inFmt = String.format(PT_BR, "%.0f m", maxD)
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (pontos divergem: um $inFmt por dentro, outro ${outsideBy(minD)} fora)")
            }
            val firstFix = topFixes.first()
            val outerM = GeoMath.outerBlockDepthMeters(firstFix.lat, firstFix.lng, allowedZones)
            val shown = if (outerM >= 0.0) outerM else primary.second
            val side = if (shown >= 0.0) "por dentro" else "fora"
            val absFmt = String.format(PT_BR, "%.0f m", kotlin.math.abs(shown))
            val gap = gapNote(firstFix.lat, firstFix.lng, allowedZones)
            return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (local a $absFmt $side da borda$gap)")
        }

        // 3b. Numero VIZINHO (dono, 20/11/2026): o 12 nao foi achado, mas o 10 da mesma rua foi. Numeros proximos
        //     ficam perto um do outro, entao o ponto do vizinho vale com folga (marginM, no minimo 100 m):
        //     dentro so se o vizinho estiver a 40 m + folga para dentro; vizinho fora da linha = fora.
        //     Em via larga, exige porta vizinha oficial do IBGE (CNEFE) na mesma pista (par/impar) e com folga.
        if (topPrecision == FixPrecision.NEIGHBOR) {
            val primary = depthOf(topFixes.first())
            val maxD = topFixes.maxOf { depthOf(it).second }
            val canAccept = topFixes.none { it.rejectOnly }
            if (street.isWideRoad) {
                val cnefeNeighbors = topFixes.filter { it.fromCnefe && !it.rejectOnly }
                if (canAccept && cnefeNeighbors.isNotEmpty() && cnefeNeighbors.all {
                    GeoMath.unionDepthAtLeast(it.lat, it.lng, allowedZones, NUMBER_MIN_DEPTH_M + it.marginM)
                }) {
                    val cPrimary = depthOf(cnefeNeighbors.first())
                    return AreaVerdict(AreaVerdictKind.INSIDE, label, cPrimary.first.id, cPrimary.first.name)
                }
            }
            val allDeep = !street.isWideRoad && canAccept && topFixes.all {
                GeoMath.unionDepthAtLeast(it.lat, it.lng, allowedZones, NUMBER_MIN_DEPTH_M + it.marginM)
            }
            if (allDeep) {
                return AreaVerdict(AreaVerdictKind.INSIDE, label, primary.first.id, primary.first.name)
            }
            if (maxD < 0.0) {
                return if (streetIsSafe) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (nº vizinho fora ${outsideBy(maxD)}, rua interna)")
                } else {
                    AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (nº vizinho ${outsideBy(maxD)} fora da área)")
                }
            }
            if (!canAccept) {
                val msg = if (distanceVetoed) "$label (o mapa não bate com a distância do card)" else "$label (bairro diverge: você decide)"
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, msg)
            }
            if (street.isWideRoad) {
                val wideMsg = if (fixes.any { it.fromCnefe && it.rejectOnly }) "via larga: bairro diverge na porta do IBGE" else "via larga: sem porta exata do IBGE"
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label ($wideMsg)")
            }
            if (!streetIsSafe) {
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (nº vizinho perto da divisa)")
            }
            // Rua interna/confiavel com o vizinho perto da divisa: decide pelo nome (passo 4)
        }

        // 4a. Rua curta (ou trecho da rua no bairro) INTEIRA dentro ou INTEIRA fora da zona:
        //     a AWS/IBGE informa a caixa (bbox) que aquele trecho ocupa. Se toda a caixa cabe na zona
        //     com folga -> INSIDE; se toda a caixa fica fora com folga -> OUTSIDE. Via larga nunca usa bbox.
        if (topPrecision == FixPrecision.STREET &&
            !street.isWideRoad &&
            (street.knowledge == StreetKnowledge.TOUCHES ||
                street.knowledge == StreetKnowledge.NOT_IN_ZONE ||
                street.knowledge == StreetKnowledge.UNKNOWN)
        ) {
            val wholeIn = topFixes.firstOrNull { f -> !f.rejectOnly && f.extent?.let { wholeStreetInside(it, allowedZones, blockedZones) } == true }
            if (wholeIn != null) {
                val z = depthOf(wholeIn).first
                return AreaVerdict(AreaVerdictKind.INSIDE, label, z.id, z.name)
            }
            if (street.knowledge == StreetKnowledge.TOUCHES &&
                topFixes.any { it.extent != null } &&
                topFixes.all { f ->
                    f.extent?.let { wholeStreetOutside(it, allowedZones) } ?: (depthOf(f).second <= -50.0)
                }
            ) {
                return AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (trecho do bairro fora da área)")
            }
        }

        // 4. Sem coordenada do numero: decide pela rua (se todos os pontos foram vetados por distancia fisica -> incerto!)
        if (topFixes.isEmpty() && distanceVetoed) {
            return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (o mapa não bate com a distância do card)")
        }
        val numLabel = parts.numberRangeRaw ?: parts.number
        return when (street.knowledge) {
            StreetKnowledge.INTERNAL, StreetKnowledge.TRUSTED -> {
                if (street.isWideRoad) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (via larga sem porta do IBGE)")
                } else {
                    val streetConfirmed = topPrecision == FixPrecision.STREET || topPrecision == FixPrecision.NEIGHBOR
                    val farAway = streetConfirmed &&
                        topFixes.isNotEmpty() &&
                        topFixes.all { depthOf(it).second < STREET_CONTRADICTION_M }
                    // Sem confirmacao da rua no bairro do card E sinal de homonimo
                    // (mesma rua achada em outro bairro longe da area, ou bairro do card longe da area)
                    val homonym = !streetConfirmed && homonymSuspected
                    if (farAway || homonym) {
                        AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (rua homônima?)")
                    } else {
                        val z = streetZone ?: allowedZones.first()
                        val tag = if (street.knowledge == StreetKnowledge.TRUSTED) " ★" else ""
                        AreaVerdict(AreaVerdictKind.INSIDE, "${street.matchedName ?: label}$tag", z.id, z.name)
                    }
                }
            }

            StreetKnowledge.TOUCHES -> {
                if (!street.isWideRoad && topPrecision == FixPrecision.STREET && topFixes.isNotEmpty() &&
                    topFixes.all { depthOf(it).second <= STREET_FAR_OUTSIDE_M }
                ) {
                    // O trecho dessa rua no bairro informado fica longe da zona
                    AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (trecho fora da área)")
                } else if (parts.hasNumber) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (nº $numLabel não achado no mapa)")
                } else if (street.isWideRoad) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (via larga sem nº)")
                } else if (street.sameNameElsewhere) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (mesmo nome em outra zona, sem nº)")
                } else {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (rua de divisa sem nº)")
                }
            }

            StreetKnowledge.NOT_IN_ZONE -> {
                val mapSaysInside = topPrecision == FixPrecision.STREET &&
                    topFixes.any { GeoMath.unionDepthAtLeast(it.lat, it.lng, allowedZones, NUMBER_MIN_DEPTH_M) }
                if (mapSaysInside) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (fora da lista de ruas)")
                } else if (topFixes.isEmpty() && remoteAttempted) {
                    // Nem o mapa do celular nem o da AWS acharam: continua fora (tolerancia zero)
                    AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (fora da área: não achada no mapa)")
                } else {
                    AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (fora da área)")
                }
            }

            StreetKnowledge.UNKNOWN -> decideWithoutStreetKnowledge(parts, label, topPrecision, topFixes, allowedZones, ::depthOf)
        }
    }

    private fun decideWithoutStreetKnowledge(
        parts: AddressParts,
        label: String,
        topPrecision: FixPrecision?,
        topFixes: List<GeoFix>,
        allowedZones: List<MapZone>,
        depthOf: (GeoFix) -> Pair<MapZone, Double>
    ): AreaVerdict {
        if (topFixes.isEmpty() || topPrecision == null) {
            return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (sem localização)")
        }
        val depths = topFixes.map { depthOf(it) }
        val maxD = depths.maxOf { it.second }
        val primary = depths.first()

        return when {
            // Tem rua, mas nao ha lista de ruas da zona: so o centro da rua no bairro
            parts.hasStreet -> when {
                maxD <= STREET_FAR_OUTSIDE_M -> AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (fora da área)")
                else -> AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (sem nº e sem lista de ruas)")
            }
            // Ponto de referencia (POI) + bairro
            parts.poi != null -> when {
                topFixes.all { GeoMath.unionDepthAtLeast(it.lat, it.lng, allowedZones, PLACE_MIN_DEPTH_M) } ->
                    AreaVerdict(AreaVerdictKind.INSIDE, label, primary.first.id, primary.first.name)
                // Barreira viaria/ferroviaria (Passarela, BRT, Estacao) a <= 45 m da borda no mapa local -> UNCERTAIN (confere rota)
                maxD < 0.0 && TrafficCheck.isBarrierAddress(parts.raw) && maxD >= -45.0 ->
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (na divisa da via: ${outsideBy(maxD)} fora)")
                // Fora da linha (qualquer distancia) = fora da area (regra do dono, 20/11/2026)
                maxD < 0.0 -> AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (${outsideBy(maxD)} fora da área)")
                else -> AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (local perto da divisa)")
            }
            // So o bairro: o bairro inteiro pode passar da divisa, entao nunca aprova so por ele
            else -> when {
                maxD <= BAIRRO_ONLY_OUTSIDE_M -> AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (bairro fora da área)")
                else -> AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (só bairro, sem rua)")
            }
        }
    }

    /**
     * Prova geometrica para o EMBARQUE usando o GPS do motorista:
     * a distancia de rota ate o embarque (lida no card) e sempre >= a distancia em linha reta.
     * Se o motorista esta mais fundo dentro da zona do que essa distancia (com folga de 50% para erro de OCR,
     * + precisao do GPS + 100 m), o embarque esta garantidamente dentro. O raciocinio inverso prova "fora".
     */
    fun driverPickupEvidence(
        driver: DriverFix?,
        pickupDistanceKm: Double?,
        allowedZones: List<MapZone>,
        blockedZones: List<MapZone>
    ): AreaVerdict? {
        if (driver == null || pickupDistanceKm == null || pickupDistanceKm <= 0.0) return null
        if (driver.ageMs > DRIVER_MAX_AGE_MS || driver.accuracyMeters > DRIVER_MAX_ACCURACY_M) return null
        if (allowedZones.isEmpty()) return null

        val radius = pickupDistanceKm * 1000.0 * 1.5 + driver.accuracyMeters + 100.0
        val best = GeoMath.effectiveZoneDepth(driver.lat, driver.lng, allowedZones) ?: return null
        val blockedNear = blockedZones.any { GeoMath.depthMeters(driver.lat, driver.lng, it) >= -radius }

        if (!blockedNear && GeoMath.unionDepthAtLeast(driver.lat, driver.lng, allowedZones, radius)) {
            return AreaVerdict(
                AreaVerdictKind.INSIDE,
                "Emb. a ${fmtKm(pickupDistanceKm)} de você (dentro)",
                best.first.id,
                best.first.name
            )
        }
        if (best.second <= -radius) {
            return AreaVerdict(
                AreaVerdictKind.OUTSIDE,
                "Emb. a ${fmtKm(pickupDistanceKm)} de você, fora da área"
            )
        }
        return null
    }

    private fun fmtKm(km: Double): String = String.format(PT_BR, "%.1f km", km)

    /**
     * A caixa (bbox) do trecho da rua no bairro fica 100% FORA de todas as zonas permitidas com folga (>= 50 m)?
     * Confere a caixa toda a cada ~50 m para nunca errar em zonas com reentrancias.
     */
    fun wholeStreetOutside(box: GeoBox, allowedZones: List<MapZone>): Boolean {
        if (allowedZones.isEmpty()) return false
        val heightM = (box.north - box.south) * 111_320.0
        val widthM = (box.east - box.west) * 111_320.0 * kotlin.math.cos(Math.toRadians((box.north + box.south) / 2.0))
        if (heightM < 0.0 || widthM < 0.0 || heightM > WHOLE_STREET_MAX_M || widthM > WHOLE_STREET_MAX_M) return false
        val steps = kotlin.math.ceil(maxOf(heightM, widthM) / 50.0).toInt().coerceIn(2, 30)
        for (i in 0..steps) {
            val lat = box.south + (box.north - box.south) * i / steps
            for (j in 0..steps) {
                val lng = box.west + (box.east - box.west) * j / steps
                val d = GeoMath.outerBlockDepthMeters(lat, lng, allowedZones)
                if (d > -50.0) return false
            }
        }
        return true
    }

    /** Rua maior que isso (lado da caixa) nao e "rua curta": a caixa de uma avenida comprida nao prova nada. */
    const val WHOLE_STREET_MAX_M = 1500.0

    /**
     * A rua inteira (caixa que ela ocupa) fica dentro das zonas verdes com 40 m de folga e longe de Zona Proibida?
     * Confere a caixa toda a cada ~50 m (zona com "dente" para dentro nao passa).
     */
    fun wholeStreetInside(box: GeoBox, allowedZones: List<MapZone>, blockedZones: List<MapZone>): Boolean {
        if (allowedZones.isEmpty()) return false
        val heightM = (box.north - box.south) * 111_320.0
        val widthM = (box.east - box.west) * 111_320.0 * kotlin.math.cos(Math.toRadians((box.north + box.south) / 2.0))
        if (heightM < 0.0 || widthM < 0.0 || heightM > WHOLE_STREET_MAX_M || widthM > WHOLE_STREET_MAX_M) return false
        val steps = kotlin.math.ceil(maxOf(heightM, widthM) / 50.0).toInt().coerceIn(2, 30)
        for (i in 0..steps) {
            val lat = box.south + (box.north - box.south) * i / steps
            for (j in 0..steps) {
                val lng = box.west + (box.east - box.west) * j / steps
                if (!GeoMath.unionDepthAtLeast(lat, lng, allowedZones, NUMBER_MIN_DEPTH_M)) return false
                if (blockedZones.any { GeoMath.depthMeters(lat, lng, it) >= -BLOCKED_BUFFER_M }) return false
            }
        }
        return true
    }

    /**
     * Ponto FORA do desenho que a fresta entre zonas (3.43, ate 45 m) conta como dentro: o texto avisa quanto esta fora,
     * para o log nao dizer so "por dentro" (ex.: Passarela de Olaria, 12,9 m fora -> "38 m por dentro"). Muda so o texto.
     */
    internal fun gapNote(lat: Double, lng: Double, zones: List<MapZone>): String {
        val drawn = GeoMath.bestZoneDepth(lat, lng, zones)?.second ?: return ""
        return if (drawn < 0.0) "; fresta: ${outsideBy(drawn)} fora do desenho" else ""
    }

    /** Profundidade negativa (metros fora) -> "350 m" / "1,8 km": quanto falta para voltar a area. */
    internal fun outsideBy(depthMeters: Double): String {
        val m = kotlin.math.abs(depthMeters)
        // Ate 10 m mostra o valor real (antes "5 m fora" aparecia como "0 m fora")
        return if (m < 10.0) String.format(PT_BR, "%.0f m", kotlin.math.ceil(m))
        else if (m < 1000.0) String.format(PT_BR, "%.0f m", (m / 10.0).toInt() * 10.0)
        else String.format(PT_BR, "%.1f km", m / 1000.0)
    }
}

/**
 * Validacao dos candidatos do Geocoder contra o texto do card.
 * Um candidato so vira evidencia se for o MESMO logradouro (e, quando houver, o mesmo bairro/cidade).
 * Isso elimina o erro antigo de aceitar o 4º/5º palpite do Geocoder ou um homonimo em outro bairro.
 */
object GeoCandidateRules {

    fun classify(c: GeoCandidate, parts: AddressParts, restrictToRj: Boolean = true, isWideRoad: Boolean = false): FixPrecision? {
        // Estado: exige RJ apenas quando as zonas desenhadas ficam no RJ
        if (restrictToRj) {
            c.adminArea?.let { st ->
                val n = AddressParser.normalizeLoose(st)
                if (n.isNotEmpty() && n != "rj" && !n.contains("rio de janeiro")) return null
            }
        }
        // Cidade do card x cidade do resultado (ex.: "Belford Roxo" no card nao aceita resultado no Rio)
        if (parts.city != null) {
            val geoCity = c.locality ?: c.subAdminArea
            if (geoCity != null && AddressParser.bairroCompatible(parts.city, geoCity) == false) return null
        }
        // Bairro do card x bairro do resultado
        val cardBairro: String? = parts.bairro
        val geoBairro: String? = c.subLocality
        val geoLine: String? = c.addressLine
        val bairroStatus: Boolean? = when {
            cardBairro == null -> null
            geoBairro != null -> AddressParser.bairroCompatible(cardBairro, geoBairro, cardTruncated = parts.bairroTruncated)
            geoLine != null -> if (AddressParser.normalizeLoose(geoLine).contains(cardBairro)) true else null
            else -> null
        }
        if (bairroStatus == false) return null

        val cardStreet = parts.street ?: return FixPrecision.AREA

        val geoStreet = c.thoroughfare?.let { AddressParser.streetKeyOf(it) } ?: return null
        // "Avenida Raul Soares" (99) e "Rua Raul Soares" (mapa) sao a mesma rua (dono, 20/11/2026),
        // mas em VIA LARGA (motorway/trunk, ex.: Avenida Brasil) nunca aceita tipo diferente ("Rua Brasil 7" != "Av. Brasil 8")!
        val streetMatches = AddressParser.looseMatch(geoStreet, cardStreet) ||
            (!isWideRoad && AddressParser.sameCoreAnyType(geoStreet, cardStreet)) ||
            (isWideRoad && (geoStreet.type == null || cardStreet.type == null) && AddressParser.sameCoreAnyType(geoStreet, cardStreet))
        if (!streetMatches) return null

        val number = parts.number ?: return FixPrecision.STREET
        if (parts.numberRangeSpan > 0) {
            val geoNum = c.subThoroughfare ?: c.featureName
            if (parts.numberRangeSpan <= 6) {
                val gap = numberGap(number, geoNum)
                if (gap != null && gap <= parts.numberRangeSpan) return FixPrecision.NUMBER
            }
            return if (rangeMarginM(parts, geoNum) != null) FixPrecision.NEIGHBOR else FixPrecision.STREET
        }
        if (numberMatches(number, c.subThoroughfare ?: c.featureName) || numberGap(number, c.subThoroughfare) == 0) {
            return FixPrecision.NUMBER
        }
        // Mesma rua, outro numero perto (o mapa devolveu o vizinho): vale com folga
        return if (neighborMarginM(number, c.subThoroughfare) != null) FixPrecision.NEIGHBOR else FixPrecision.STREET
    }

    /** Numero vizinho: ate 100 numeros de diferenca na mesma rua. */
    const val MAX_NEIGHBOR_GAP = 100

    /** Folga minima do numero vizinho (dono: "as vezes a distancia pode ser 100 metros, mas nao e para tanto"). */
    const val NEIGHBOR_MIN_MARGIN_M = 100.0

    /** Proximidade maxima (m) do centro do bairro do card para permitir APENAS recusa quando o bairro diverge. */
    const val BAIRRO_PROXIMITY_REJECT_ONLY_M = 2_500.0

    /** Distancia maxima (m) entre candidatos para considerar "um unico candidato coerente" na prova de distancia. */
    const val COHERENT_CANDIDATE_SPREAD_M = 300.0

    /** Diferenca entre o numero do card e o do mapa (null se algum nao tem numero). */
    internal fun numberGap(cardNumber: String, geoNumber: String?): Int? {
        val a = Regex("""\d+""").find(cardNumber)?.value?.toIntOrNull() ?: return null
        val b = geoNumber?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() } ?: return null
        return kotlin.math.abs(a - b)
    }

    /**
     * Folga (m) para usar o ponto de um numero vizinho: no Brasil o numero costuma ser a distancia em metros
     * do inicio da rua; usamos 2 m por numero de diferenca, nunca menos de 100 m. null = nao e vizinho.
     * Em via larga dividida (ex.: Av. Brasil), exige mesma paridade (impar x par = pista contraria).
     */
    fun neighborMarginM(cardNumber: String, geoNumber: String?, requireSameParity: Boolean = false): Double? {
        val a = Regex("""\d+""").find(cardNumber)?.value?.toIntOrNull() ?: return null
        val b = geoNumber?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() } ?: return null
        if (requireSameParity && (a % 2 != b % 2)) return null
        val gap = kotlin.math.abs(a - b)
        if (gap == 0 || gap > MAX_NEIGHBOR_GAP) return null
        return maxOf(NEIGHBOR_MIN_MARGIN_M, 2.0 * gap)
    }

    /** Folga (m) quando o proprio card trouxe uma faixa de numeros ("423-491"): nunca vira NUMBER sem folga. */
    fun rangeMarginM(parts: AddressParts, geoNumber: String?): Double? {
        val cardNum = parts.number ?: return null
        val gap = numberGap(cardNum, geoNumber) ?: return null
        val effectiveGap = gap + (parts.numberRangeSpan + 1) / 2
        if (effectiveGap > MAX_NEIGHBOR_GAP + 75) return null
        return maxOf(NEIGHBOR_MIN_MARGIN_M, 2.0 * effectiveGap)
    }

    /**
     * Resultado da AWS/IBGE: so vira evidencia se for a MESMA rua do card (o tipo pode mudar: Avenida x Rua)
     * E (mesmo bairro OU, no embarque, a distancia ate o motorista bate com a do card).
     * A AWS erra feio as vezes (devolveu "Travessa Almerinda Freitas", em Madureira, para "Travessa Lino de
     * Freitas", em Olaria): por isso nunca vale sem conferir o nome.
     */
    fun classifyRemote(h: RemoteGeoHit, parts: AddressParts, restrictToRj: Boolean = true, hint: PickupHint? = null): FixPrecision? {
        if (!remoteMatchesStreetAndRegion(h, parts, restrictToRj)) return null
        val bairroOk = remoteBairroStatus(h, parts)
        val hintOk = hint?.consistentWith(h.lat, h.lng) == true
        if (bairroOk != true && !hintOk) return null
        return remotePrecisionOf(h, parts)?.first
    }

    /**
     * Classifica um lote de resultados da AWS/IBGE aplicando as 3 regras de seguranca:
     * 1) Mesmo bairro por texto -> evidencia completa (aceita ou recusa).
     * 2) Bairro divergente ou ausente + prova de distancia (PickupHint no embarque OU DropoffHint no destino)
     *    + UM UNICO candidato coerente (todos os hits da rua que batem na distancia ficam a <= 300 m entre si)
     *    -> evidencia completa (aceita ou recusa).
     * 3) Bairro divergente sem prova de distancia, mas a <= 2,5 km do centro do bairro do card
     *    -> evidencia `rejectOnly = true` (serve SOMENTE para recusar se cair fora da zona; NUNCA aceita sozinho).
     */
    fun classifyRemoteBatch(
        hits: List<RemoteGeoHit>,
        parts: AddressParts,
        restrictToRj: Boolean = true,
        pickupHint: PickupHint? = null,
        dropoffHint: DropoffHint? = null,
        bairroCenters: List<Pair<Double, Double>> = emptyList(),
        localRefFixes: List<GeoFix> = emptyList(),
        isWideRoad: Boolean = false
    ): List<GeoFix> {
        if (hits.isEmpty()) return emptyList()
        if (!parts.hasStreet && !parts.poi.isNullOrBlank()) {
            return classifyRemotePoiBatch(hits, parts, restrictToRj, pickupHint, dropoffHint, bairroCenters)
        }
        val sameStreet = hits.filter { remoteMatchesStreetAndRegion(it, parts, restrictToRj, isWideRoad = isWideRoad) }
        if (sameStreet.isEmpty()) return emptyList()

        val precisions = sameStreet.mapNotNull { h -> remotePrecisionOf(h, parts, isWideRoad = isWideRoad)?.let { h to it } }
        if (precisions.isEmpty()) return emptyList()

        // Candidatos que batem na prova de distancia (embarque ou destino): avalia coerencia dentro da
        // MELHOR precisao disponivel (NUMBER nao pode ser envenenado por NEIGHBOR/STREET > 300 m, ex.: Av. Brasil 6505).
        val pickupAll = if (pickupHint != null) precisions.filter { pickupHint.consistentWith(it.first.lat, it.first.lng) } else emptyList()
        val pickupBestPrec = pickupAll.minByOrNull { it.second.first.ordinal }?.second?.first
        val pickupBestHits = if (pickupBestPrec != null) pickupAll.filter { it.second.first == pickupBestPrec }.map { it.first } else emptyList()
        val pickupCoherent = pickupBestHits.isNotEmpty() && isCoherentCluster(pickupBestHits)

        val dropoffAll = if (dropoffHint != null) precisions.filter { dropoffHint.consistentWith(it.first.lat, it.first.lng) } else emptyList()
        val dropoffBestPrec = dropoffAll.minByOrNull { it.second.first.ordinal }?.second?.first
        val dropoffBestHits = if (dropoffBestPrec != null) dropoffAll.filter { it.second.first == dropoffBestPrec }.map { it.first } else emptyList()
        val dropoffCoherent = dropoffBestHits.isNotEmpty() && isCoherentCluster(dropoffBestHits)

        // Sem bairro no card (ex.: "Av. Brasil, 5085" em corrida ativa, sem pickupHint):
        // se o IBGE/AWS achou um unico numero exato coerente E o Geocoder local tambem convergiu <= 300 m, confirma!
        val exactNumberHits = precisions.filter { it.second.first == FixPrecision.NUMBER }.map { it.first }
        val exactNumberCoherent = exactNumberHits.isNotEmpty() && isCoherentCluster(exactNumberHits)

        val normPoiPadded = parts.poi?.let { " ${AddressParser.normalizeLoose(it)} " }
        fun poiExplicitlyMentionsHitDistrict(h: RemoteGeoHit): Boolean {
            if (parts.bairro != null || normPoiPadded == null) return false
            return listOfNotNull(h.district, h.subDistrict).any { d ->
                val dn = AddressParser.normalizeLoose(d)
                dn.length >= 4 && normPoiPadded.contains(" $dn ")
            }
        }
        val districtMatchedStreet = sameStreet.filter { poiExplicitlyMentionsHitDistrict(it) }
        val poiDistrictStreetCoherent = districtMatchedStreet.isNotEmpty() && isCoherentCluster(districtMatchedStreet)

        val out = mutableListOf<GeoFix>()
        for ((h, precPair) in precisions) {
            val (prec, margin) = precPair
            val bairroOk = remoteBairroStatus(h, parts) ?: if (poiDistrictStreetCoherent && poiExplicitlyMentionsHitDistrict(h)) true else null
            // B.4: limite fisico superior da distancia do card nunca pode aprovar um ponto longe demais.
            // Para placeType=="Street" com bbox, mede ate o ponto mais proximo da caixa (nao o ponto medio da avenida).
            // Se o bairro explicito do card bate (ex.: destino real fora da area), mantem apenas rejectOnly=true.
            val bbox = h.bbox
            val useBox = h.placeType.equals("Street", ignoreCase = true) && bbox != null
            val violatesDistance = (pickupHint != null && !(if (useBox) pickupHint.withinUpperBoundBox(bbox) else pickupHint.withinUpperBound(h.lat, h.lng))) ||
                (dropoffHint != null && !(if (useBox) dropoffHint.withinUpperBoundBox(bbox) else dropoffHint.withinUpperBound(h.lat, h.lng)))
            if (violatesDistance && bairroOk != true) continue

            val pickupOk = pickupCoherent && prec == pickupBestPrec && pickupHint?.consistentWith(h.lat, h.lng) == true
            val dropoffOk = dropoffCoherent && prec == dropoffBestPrec && dropoffHint?.consistentWith(h.lat, h.lng) == true
            val localNumberAgrees = parts.bairro == null && prec == FixPrecision.NUMBER && exactNumberCoherent &&
                localRefFixes.any { lf ->
                    !lf.rejectOnly &&
                        (lf.precision == FixPrecision.NUMBER || lf.precision == FixPrecision.NEIGHBOR) &&
                        AreaEvaluator.haversineKm(lf.lat, lf.lng, h.lat, h.lng) * 1000.0 <= COHERENT_CANDIDATE_SPREAD_M
                }
            val bairroNearOk = bairroCenters.any { (bLat, bLng) ->
                AreaEvaluator.haversineKm(bLat, bLng, h.lat, h.lng) * 1000.0 <= BAIRRO_PROXIMITY_REJECT_ONLY_M
            }

            val rejectOnly = when {
                violatesDistance -> true
                bairroOk == true -> false
                pickupOk || dropoffOk -> false
                localNumberAgrees -> false
                bairroNearOk -> true
                else -> continue
            }

            // Proximidade do bairro sem numero nao serve nem para recusar se for so centro da rua
            if (rejectOnly && prec == FixPrecision.STREET) continue
            val extent = if (prec == FixPrecision.STREET && !rejectOnly) {
                h.bbox.takeIf { h.placeType == "Street" }
            } else {
                null
            }
            val isCnefe = (prec == FixPrecision.NUMBER || prec == FixPrecision.NEIGHBOR) &&
                h.source.equals("cnefe", ignoreCase = true)
            out.add(GeoFix(h.lat, h.lng, prec, marginM = margin, extent = extent, rejectOnly = rejectOnly, fromCnefe = isCnefe))
        }
        return out
    }

    /**
     * B.4: true somente quando algum hit que REALMENTE casou com a rua/POI do card foi descartado
     * por exceder o limite fisico superior da distancia mostrada no card (evita falso veto de POIs aleatorios).
     */
    fun anyMatchedDistanceVeto(
        hits: List<RemoteGeoHit>,
        parts: AddressParts,
        restrictToRj: Boolean,
        pickupHint: PickupHint?,
        dropoffHint: DropoffHint?,
        isPoi: Boolean,
        isWideRoad: Boolean = false
    ): Boolean {
        if (hits.isEmpty() || (pickupHint == null && dropoffHint == null)) return false
        return hits.any { h ->
            val matched = if (isPoi) {
                remoteMatchesPoiAndRegion(h, parts, restrictToRj) ||
                    (parts.hasStreet && remoteMatchesStreetAndRegion(h, parts, restrictToRj, isWideRoad = isWideRoad))
            } else {
                remoteMatchesStreetAndRegion(h, parts, restrictToRj, isWideRoad = isWideRoad)
            }
            if (!matched) return@any false
            val bbox = h.bbox
            val useBox = !isPoi && h.placeType.equals("Street", ignoreCase = true) && bbox != null
            (pickupHint != null && !(if (useBox) pickupHint.withinUpperBoundBox(bbox) else pickupHint.withinUpperBound(h.lat, h.lng))) ||
                (dropoffHint != null && !(if (useBox) dropoffHint.withinUpperBoundBox(bbox) else dropoffHint.withinUpperBound(h.lat, h.lng)))
        }
    }

    private val poiStopWords = setOf(
        "de", "da", "do", "dos", "das", "em", "na", "no", "e",
        "estacao", "parada", "terminal", "brt", "trem", "metro", "onibus", "ponto", "final", "pf",
        "taxi", "sentido", "entrada", "saida", "acesso",
        "shopping", "hospital", "clinica", "supermercado", "mercado", "atacadista",
        "escola", "colegio", "igreja", "praca", "parque", "clube", "posto", "loja"
    )

    private val digitWords = mapOf(
        "um" to "1", "uma" to "1", "dois" to "2", "duas" to "2", "tres" to "3",
        "quatro" to "4", "cinco" to "5", "seis" to "6", "sete" to "7", "oito" to "8", "nove" to "9", "dez" to "10"
    )

    private fun poiCoreTokens(text: String): Set<String> =
        AddressParser.normalizeLoose(text)
            .split(' ')
            .map { digitWords[it] ?: it }
            .filter { (it.length >= 2 || it.all { ch -> ch.isDigit() }) && it !in poiStopWords }
            .toSet()

    private fun remoteMatchesRegionAndCity(h: RemoteGeoHit, parts: AddressParts, restrictToRj: Boolean): Boolean {
        if (restrictToRj) {
            h.region?.let { st ->
                val n = AddressParser.normalizeLoose(st)
                if (n.isNotEmpty() && n != "rj" && !n.contains("rio de janeiro")) return false
            }
        }
        if (parts.city != null && h.locality != null && AddressParser.bairroCompatible(parts.city, h.locality) == false) return false
        return true
    }

    private val genericOnlyPoiTokens = setOf(
        "municipal", "estadual", "federal", "familia", "geral", "central", "regional",
        "centro", "unidade", "educacional", "publico", "comunitario"
    )

    private fun remoteMatchesPoiAndRegion(h: RemoteGeoHit, parts: AddressParts, restrictToRj: Boolean): Boolean {
        if (!remoteMatchesRegionAndCity(h, parts, restrictToRj)) return false

        // Acao 2a: Intersection (cruzamento de 2 ruas, ex.: "Av. Brasil & Av. Lobo Júnior") na mesma rua do card!
        if (h.placeType.equals("Intersection", ignoreCase = true) && parts.hasStreet) {
            val cardStreet = parts.street ?: return false
            val titleNorm = AddressParser.normalizeLoose(h.title.orEmpty())
            val geoStreet = h.street?.let { AddressParser.streetKeyOf(it) }
            if (geoStreet != null && (AddressParser.looseMatch(geoStreet, cardStreet) || AddressParser.sameCoreAnyType(geoStreet, cardStreet))) {
                return true
            }
            return cardStreet.core.length >= 4 && titleNorm.contains(cardStreet.core)
        }

        // Acao 2b: PointAddress retornado pelo /v2/search-text na MESMA rua do card (ex.: quartel dos bombeiros -> Av. N. Sra. da Penha, 42)
        if (h.placeType.equals("PointAddress", ignoreCase = true) && parts.hasStreet) {
            return remoteMatchesStreetAndRegion(h, parts, restrictToRj)
        }

        if (!h.placeType.equals("PointOfInterest", ignoreCase = true)) return false
        val cardPoi = parts.poi?.let { AddressParser.cleanPoiForSearch(it) }?.takeIf { it.isNotBlank() } ?: return false
        val title = h.title?.takeIf { it.isNotBlank() } ?: return false

        val normCard = AddressParser.normalizeLoose(cardPoi)
        val normTitle = AddressParser.normalizeLoose(title)
        if (normCard.isEmpty() || normTitle.isEmpty()) return false

        // Se o card pede estacao/BRT/metro/trem, nunca aceita comercio/cemiterio que so repete o nome do bairro
        val isTransitCard = Regex("""\b(?:brt|metro|trem|estacao|terminal|parada)\b""").containsMatchIn(normCard)
        if (isTransitCard && Regex("""\b(?:cemiterio|tinturaria|drogaria|farmacia|padaria|chaveiro|supermercado|igreja)\b""").containsMatchIn(normTitle)) {
            return false
        }

        // Match exato curto (ex.: "C&A" == "C&A")
        if (normCard == normTitle) return true

        val cardTokens = poiCoreTokens(cardPoi)
        val titleTokens = poiCoreTokens(title)
        if (cardTokens.isEmpty() || titleTokens.isEmpty()) return false

        // Se o titulo retornado pela AWS for SOMENTE o nome do bairro (ex.: "Ramos" para "Estação de BRT Piscinão de Ramos"),
        // rejeita ANTES do match compacto quando o POI do card tem outra palavra propria ("piscinao") — evita contaminar o cluster!
        // Excecao: quando o segmento principal do POI antes da virgula casa EXATAMENTE com o titulo da estacao
        // (ex.: "Estacão de Trem Penha Circular, Salviano Valente" -> head="Penha Circular" == title="Penha Circular").
        val cardHeadTokens = if (cardPoi.contains(',')) poiCoreTokens(cardPoi.substringBefore(',')) else cardTokens
        val exactHeadMatch = cardHeadTokens.isNotEmpty() && titleTokens == cardHeadTokens
        val bairroTokens = parts.bairro?.let { poiCoreTokens(it) }.orEmpty()
        if (!exactHeadMatch && bairroTokens.isNotEmpty() && titleTokens.isNotEmpty() &&
            titleTokens.all { it in bairroTokens } && cardTokens.any { it !in bairroTokens }
        ) {
            return false
        }

        // Se o POI do card especifica um numero curto de identificacao ("Passarela 9", "Passarela 13", "BRT Penha 2", "Terminal 2"),
        // rejeita candidatos genericos que NAO trazem esse numero (ex.: "Passarela" em Niteroi ou "Penha" sem "2")!
        val cardDigits = cardTokens.filter { it.length in 1..2 && it.all { ch -> ch.isDigit() } }
        if (cardDigits.isNotEmpty()) {
            val titleDigits = titleTokens.filter { it.all { ch -> ch.isDigit() } }.toSet()
            if (cardDigits.any { it !in titleDigits }) return false
        }

        // Match direto sem espacos (ex.: "norteshopping" vs "norte shopping").
        // Quando o titulo e apenas SUBSTRING de um POI maior do card, exige palavra propria nao generica
        // (impede "Clinica da Familia" ou "Escola Municipal" ou "Carioca" de casarem com outro local especifico).
        val compactCard = normCard.replace(" ", "")
        val compactTitle = normTitle.replace(" ", "")
        if (compactCard.length >= 5) {
            if (compactTitle.contains(compactCard)) return true
            val titleHasSpecific = titleTokens.any { it !in genericOnlyPoiTokens }
            val minSubLen = if (cardTokens.size >= 3 && titleTokens.size == 1) 12 else 8
            if (titleHasSpecific && compactTitle.length >= minSubLen && compactCard.contains(compactTitle)) {
                return true
            }
        }

        // Match compacto so das palavras proprias (ex.: "Shopping Rio Sul" -> "riosul" em "riosulshoppingcenter")
        val compactCore = cardTokens.joinToString("")
        if (compactCore.length >= 5 && compactTitle.contains(compactCore)) return true

        val districtTokens = listOfNotNull(h.district, h.subDistrict).flatMap { poiCoreTokens(it) }.toSet()
        val matchedTitleTokens = cardTokens.filter { ct ->
            titleTokens.any { tt -> tt == ct || (ct.length >= 4 && tt.startsWith(ct)) || (tt.length >= 4 && ct.startsWith(tt)) }
        }
        if (matchedTitleTokens.isEmpty()) return false
        // 2+ palavras proprias (>= 4 letras) em comum no titulo ja confirmam o estabelecimento ("Gama + Souza", "Tutti + Quitute")
        if (matchedTitleTokens.count { it.length >= 4 } >= 2) return true
        // Se o card trouxe "Guanabara Penha", "guanabara" bate no titulo e "penha" pode bater no bairro
        val matchedTotal = cardTokens.count { ct ->
            (titleTokens + districtTokens).any { tt -> tt == ct || (ct.length >= 4 && tt.startsWith(ct)) || (tt.length >= 4 && ct.startsWith(tt)) }
        }
        return matchedTotal * 2 >= cardTokens.size
    }

    /**
     * Classifica POIs/BRTs/estabelecimentos retornados pelo AWS Places v2 (/v2/search-text):
     * - Exige placeType == "PointOfInterest" + nome compativel (nunca aceita "District" nem outro estabelecimento).
     * - Se o card trouxe bairro: vale com mesmo bairro, prova de distancia coerente, ou bairro vizinho (so para recusar).
     * - Se o card NAO trouxe bairro: vale com prova de distancia coerente OU quando todos os POIs compativeis formam
     *   um unico ponto coerente (<= 300 m, evitando confundir redes com varias filiais).
     */
    internal fun classifyRemotePoiBatch(
        hits: List<RemoteGeoHit>,
        parts: AddressParts,
        restrictToRj: Boolean,
        pickupHint: PickupHint?,
        dropoffHint: DropoffHint?,
        bairroCenters: List<Pair<Double, Double>>
    ): List<GeoFix> {
        val rawMatching = hits.filter { remoteMatchesPoiAndRegion(it, parts, restrictToRj) }
        if (rawMatching.isEmpty()) return emptyList()

        // Quando um hit casa EXATAMENTE com os tokens do POI (ex.: "Estacao de Trem Ramos" -> "Ramos")
        // e outro traz palavra extra diferente ("Piscinao de Ramos" a 1,6 km), prefere o match exato.
        val cardPoiClean = parts.poi?.let { AddressParser.cleanPoiForSearch(it) }
        val cardPoiTokens = cardPoiClean?.let { poiCoreTokens(it) }.orEmpty()
        val cardPoiHeadTokens = cardPoiClean?.takeIf { it.contains(',') }?.let { poiCoreTokens(it.substringBefore(',')) }.orEmpty()
        val exactTokenHits = if (cardPoiTokens.isNotEmpty()) {
            rawMatching.filter { h ->
                val tt = h.title?.let { poiCoreTokens(it) }
                tt == cardPoiTokens || (cardPoiHeadTokens.isNotEmpty() && tt == cardPoiHeadTokens)
            }
        } else {
            emptyList()
        }
        val matching = if (exactTokenHits.isNotEmpty()) exactTokenHits else rawMatching

        val pickupMatches = if (pickupHint != null) matching.filter { pickupHint.consistentWith(it.lat, it.lng) } else emptyList()
        val dropoffMatches = if (dropoffHint != null) matching.filter { dropoffHint.consistentWith(it.lat, it.lng) } else emptyList()
        val pickupCoherent = pickupMatches.isNotEmpty() && isCoherentPoiCluster(pickupMatches)
        val dropoffCoherent = dropoffMatches.isNotEmpty() && isCoherentPoiCluster(dropoffMatches)
        val allCoherent = isCoherentPoiCluster(matching)
        val cardHasIdentifyingDigit = cardPoiTokens.any { it.length in 1..2 && it.all(Char::isDigit) }

        val normPoiPadded = parts.poi?.let { " ${AddressParser.normalizeLoose(it)} " }
        fun poiExplicitlyMentionsHitDistrict(h: RemoteGeoHit): Boolean {
            if (parts.bairro != null || normPoiPadded == null) return false
            return listOfNotNull(h.district, h.subDistrict).any { d ->
                val dn = AddressParser.normalizeLoose(d)
                dn.length >= 4 && normPoiPadded.contains(" $dn ")
            }
        }
        // Estacoes de BRT/Trem na AWS costumam vir com district=null ("Piscinao de Ramos (?)", "Ramos (?)"):
        // quando o proprio titulo da estacao traz o bairro do card e todos os hits formam um unico ponto coerente, confirma o bairro!
        fun titleMentionsCardBairro(h: RemoteGeoHit): Boolean {
            val cb = parts.bairro ?: return false
            if (h.district != null || h.subDistrict != null) return false
            val tn = h.title?.let { " ${AddressParser.normalizeLoose(it)} " } ?: return false
            return cb.length >= 4 && tn.contains(" $cb ")
        }
        val anyPoiDistrictMatch = matching.any { poiExplicitlyMentionsHitDistrict(it) }
        val districtMatchedSubset = if (anyPoiDistrictMatch) matching.filter { poiExplicitlyMentionsHitDistrict(it) } else emptyList()
        val poiDistrictCoherent = districtMatchedSubset.isNotEmpty() && isCoherentPoiCluster(districtMatchedSubset)

        val out = mutableListOf<GeoFix>()
        for (h in matching) {
            val bairroOk = remoteBairroStatus(h, parts) ?: when {
                poiDistrictCoherent && poiExplicitlyMentionsHitDistrict(h) -> true
                allCoherent && titleMentionsCardBairro(h) -> true
                else -> null
            }
            // B.4: limite fisico superior da distancia do card nunca aprova um ponto longe demais (nem com hit unico!).
            // Se o bairro explicito do card bate, mantem apenas rejectOnly=true (recusa se fora, nunca aprova se dentro).
            val violatesDistance = (pickupHint != null && !pickupHint.withinUpperBound(h.lat, h.lng)) ||
                (dropoffHint != null && !dropoffHint.withinUpperBound(h.lat, h.lng))
            if (violatesDistance && bairroOk != true) continue

            if (anyPoiDistrictMatch && !poiExplicitlyMentionsHitDistrict(h) && pickupHint == null && dropoffHint == null) {
                continue
            }
            // Prova cruzada POI + Rua: se o card trouxe POI E rua (ex.: "21° DP, Av. dos Democráticos", "BRT Ibiapina, Rua Ibiapina")
            // e o hit bate nos DOIS dentro de um unico cluster coerente, vence divergencia de divisa de bairro entre Google e HERE!
            val sameStreetConfirmed = parts.hasStreet && allCoherent && remoteMatchesStreetAndRegion(h, parts, restrictToRj)
            // Infraestrutura numerada unica sem metadado de bairro no provedor (ex.: "Passarela 11" no OSM com district=null):
            // so vale se bairroOk==null (ausente, nunca divergente!), unico ponto na regiao e match exato dos tokens + numero.
            val uniqueNumberedNoDistrict = bairroOk == null && allCoherent && exactTokenHits.isNotEmpty() && cardHasIdentifyingDigit
            val pickupOk = pickupCoherent && pickupHint?.consistentWith(h.lat, h.lng) == true
            val dropoffOk = dropoffCoherent && dropoffHint?.consistentWith(h.lat, h.lng) == true
            val bairroNearOk = bairroCenters.any { (bLat, bLng) ->
                AreaEvaluator.haversineKm(bLat, bLng, h.lat, h.lng) * 1000.0 <= BAIRRO_PROXIMITY_REJECT_ONLY_M
            }

            val rejectOnly = when {
                violatesDistance -> true
                bairroOk == true -> false
                sameStreetConfirmed -> false
                pickupOk || dropoffOk -> false
                parts.bairro == null && allCoherent -> false
                uniqueNumberedNoDistrict -> false
                bairroNearOk -> true
                else -> continue
            }
            // Regra geral de POI (05/12/2026): POI nunca vira FixPrecision.NUMBER — usa disco geral de 100 m
            // ate a borda externa do bloco (125 m de Zona Proibida), protegendo passarelas/BRTs/viadutos sem lista de palavras.
            out.add(GeoFix(h.lat, h.lng, FixPrecision.POI, rejectOnly = rejectOnly))
        }
        return out
    }

    /**
     * Cluster coerente de POIs: ate 300 m por padrao; ate 800 m quando TODOS os hits compartilham
     * exatamente o mesmo bairro (entradas/estacao do mesmo shopping, hospital ou campus — e o decide()
     * ainda confere todos os pontos contra a zona).
     */
    private fun isCoherentPoiCluster(hits: List<RemoteGeoHit>): Boolean {
        if (hits.size <= 1) return true
        val nonNull = hits.mapNotNull { h -> h.district?.takeIf { it.isNotBlank() }?.let { h to it } }
        val sameDistrict = nonNull.isNotEmpty() &&
            nonNull.indices.all { i ->
                (i + 1 until nonNull.size).all { j -> AddressParser.bairroCompatible(nonNull[i].second, nonNull[j].second) == true }
            } &&
            hits.filter { it.district.isNullOrBlank() }.all { missing ->
                nonNull.any { (ref, _) ->
                    AreaEvaluator.haversineKm(missing.lat, missing.lng, ref.lat, ref.lng) * 1000.0 <= COHERENT_CANDIDATE_SPREAD_M
                }
            }
        val maxSpreadM = if (sameDistrict) 800.0 else COHERENT_CANDIDATE_SPREAD_M
        for (i in hits.indices) {
            for (j in i + 1 until hits.size) {
                val d = AreaEvaluator.haversineKm(hits[i].lat, hits[i].lng, hits[j].lat, hits[j].lng) * 1000.0
                if (d > maxSpreadM) return false
            }
        }
        return true
    }

    private fun isCoherentCluster(hits: List<RemoteGeoHit>): Boolean {
        for (i in hits.indices) {
            for (j in i + 1 until hits.size) {
                val d = AreaEvaluator.haversineKm(hits[i].lat, hits[i].lng, hits[j].lat, hits[j].lng) * 1000.0
                if (d > COHERENT_CANDIDATE_SPREAD_M) return false
            }
        }
        return true
    }

    private fun remoteMatchesStreetAndRegion(
        h: RemoteGeoHit,
        parts: AddressParts,
        restrictToRj: Boolean,
        isWideRoad: Boolean = false
    ): Boolean {
        if (restrictToRj) {
            h.region?.let { st ->
                val n = AddressParser.normalizeLoose(st)
                if (n.isNotEmpty() && n != "rj" && !n.contains("rio de janeiro")) return false
            }
        }
        if (parts.city != null && h.locality != null && AddressParser.bairroCompatible(parts.city, h.locality) == false) return false
        val cardStreet = parts.street ?: return false
        val geoStreet = h.street?.let { AddressParser.streetKeyOf(it) } ?: return false
        if (AddressParser.looseMatch(geoStreet, cardStreet)) return true
        if (isWideRoad && geoStreet.type != null && cardStreet.type != null && geoStreet.type != cardStreet.type) return false
        return AddressParser.sameCoreAnyType(geoStreet, cardStreet)
    }

    private fun remoteBairroStatus(h: RemoteGeoHit, parts: AddressParts): Boolean? = parts.bairro?.let { b ->
        val st = listOfNotNull(h.district, h.subDistrict).map { AddressParser.bairroCompatible(b, it, cardTruncated = parts.bairroTruncated) }
        when {
            st.any { it == true } -> true
            st.any { it == false } -> false
            else -> null
        }
    }

    private fun remotePrecisionOf(h: RemoteGeoHit, parts: AddressParts, isWideRoad: Boolean = false): Pair<FixPrecision, Double>? {
        val number = parts.number ?: return FixPrecision.STREET to 0.0
        if (parts.numberRangeSpan > 0) {
            if (parts.numberRangeSpan <= 6) {
                val gap = numberGap(number, h.number)
                if (gap != null && gap <= parts.numberRangeSpan) return FixPrecision.NUMBER to 0.0
            }
            val rm = rangeMarginM(parts, h.number)
            return if (rm != null) FixPrecision.NEIGHBOR to rm else FixPrecision.STREET to 0.0
        }
        if (numberMatches(number, h.number) || numberGap(number, h.number) == 0) return FixPrecision.NUMBER to 0.0
        val nm = neighborMarginM(number, h.number, requireSameParity = isWideRoad)
        return if (nm != null) FixPrecision.NEIGHBOR to nm else FixPrecision.STREET to 0.0
    }

    /** Resultado do Geocoder que descreve o BAIRRO do card (para saber se o bairro fica longe da area). */
    fun isBairroResult(c: GeoCandidate, parts: AddressParts, restrictToRj: Boolean = true): Boolean {
        val cardBairro = parts.bairro ?: return false
        if (restrictToRj) {
            c.adminArea?.let { st ->
                val n = AddressParser.normalizeLoose(st)
                if (n.isNotEmpty() && n != "rj" && !n.contains("rio de janeiro")) return false
            }
        }
        val label = c.subLocality ?: c.featureName ?: return false
        return AddressParser.bairroCompatible(cardBairro, label, cardTruncated = parts.bairroTruncated) == true
    }

    /** Mesma rua do card, mas o Geocoder diz que ela fica em OUTRO bairro (indicio de homonimo). */
    fun isSameStreetInOtherBairro(c: GeoCandidate, parts: AddressParts, restrictToRj: Boolean = true): Boolean {
        val cardStreet = parts.street ?: return false
        val cardBairro = parts.bairro ?: return false
        val geoBairro = c.subLocality ?: return false
        if (restrictToRj) {
            c.adminArea?.let { st ->
                val n = AddressParser.normalizeLoose(st)
                if (n.isNotEmpty() && n != "rj" && !n.contains("rio de janeiro")) return false
            }
        }
        val geoStreet = c.thoroughfare?.let { AddressParser.streetKeyOf(it) } ?: return false
        if (!AddressParser.strictMatch(geoStreet, cardStreet)) return false
        return AddressParser.bairroCompatible(cardBairro, geoBairro) == false
    }

    /**
     * Sem bairro no card, a coordenada do numero so vale se todos os candidatos concordarem (<= 300 m):
     * evita homonimo dentro da caixa de busca.
     */
    fun applyConsistency(fixes: List<GeoFix>, parts: AddressParts): List<GeoFix> {
        if (parts.bairro != null) return fixes
        var out = fixes
        for (p in listOf(FixPrecision.NUMBER, FixPrecision.NEIGHBOR)) {
            val numberFixes = out.filter { it.precision == p }
            if (numberFixes.size < 2) continue
            var spread = 0.0
            for (i in numberFixes.indices) {
                for (j in i + 1 until numberFixes.size) {
                    val d = AreaEvaluator.haversineKm(numberFixes[i].lat, numberFixes[i].lng, numberFixes[j].lat, numberFixes[j].lng)
                    if (d > spread) spread = d
                }
            }
            if (spread <= 0.3) continue
            out = out.map { if (it.precision == p) it.copy(precision = FixPrecision.STREET, marginM = 0.0) else it }
        }
        return out
    }

    internal fun numberMatches(cardNumber: String, geoText: String?): Boolean {
        if (geoText.isNullOrBlank()) return false
        val target = cardNumber.trimStart('0').ifEmpty { "0" }
        val nums = Regex("""\d+""").findAll(geoText).map { it.value.trimStart('0').ifEmpty { "0" } }.toList()
        if (nums.any { it == target }) return true
        // Faixa "210-220" (mesma paridade = mesmo lado da rua)
        val range = Regex("""(\d+)\s*-\s*(\d+)""").find(geoText)
        if (range != null) {
            val a = range.groupValues[1].toIntOrNull()
            val b = range.groupValues[2].toIntOrNull()
            val n = target.toIntOrNull()
            if (a != null && b != null && n != null && n in minOf(a, b)..maxOf(a, b) && (n - a) % 2 == 0) return true
        }
        return false
    }
}
