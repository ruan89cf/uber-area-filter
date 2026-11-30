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
 * NUMBER = o numero do card; NEIGHBOR = numero vizinho na mesma rua (o exato nao foi achado);
 * STREET = so a rua; AREA = bairro/ponto de referencia.
 */
enum class FixPrecision { NUMBER, NEIGHBOR, STREET, AREA }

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
    val rejectOnly: Boolean = false
)

/** Resultado da busca de endereco/local da AWS (pelo servidor). */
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
    val title: String? = null
)

/** Embarque: posicao do motorista + distancia que a 99/Uber mostrou ate o embarque. */
data class PickupHint(val lat: Double, val lng: Double, val accuracyMeters: Double, val km: Double) {
    /** O ponto achado no mapa fica na distancia certa do motorista? (linha reta <= rota; rota <= ~3x linha reta) */
    fun consistentWith(pLat: Double, pLng: Double): Boolean {
        val d = AreaEvaluator.haversineKm(lat, lng, pLat, pLng) * 1000.0
        val r = km * 1000.0
        return d <= r * 1.05 + accuracyMeters + 150.0 && d >= r * 0.3 - 250.0
    }

    companion object {
        fun from(fix: DriverFix?, pickupKm: Double?): PickupHint? {
            if (fix == null || pickupKm == null || pickupKm <= 0.0) return null
            if (fix.ageMs > LocationRules.DRIVER_MAX_AGE_MS || fix.accuracyMeters > LocationRules.DRIVER_MAX_ACCURACY_M) return null
            return PickupHint(fix.lat, fix.lng, fix.accuracyMeters, pickupKm)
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
    fun consistentWith(dLat: Double, dLng: Double): Boolean {
        val d = AreaEvaluator.haversineKm(pickupLat, pickupLng, dLat, dLng) * 1000.0
        val r = km * 1000.0
        return d <= r * 1.05 + pickupMarginM + 150.0 && d >= r * 0.30 - pickupMarginM - 250.0
    }

    companion object {
        const val MAX_ANCHOR_MARGIN_M = 450.0

        fun from(pickupAnchor: Pair<Double, Double>?, pickupMarginM: Double, dropoffKm: Double?): DropoffHint? {
            if (pickupAnchor == null || dropoffKm == null || dropoffKm <= 0.0) return null
            if (pickupMarginM > MAX_ANCHOR_MARGIN_M) return null
            return DropoffHint(pickupAnchor.first, pickupAnchor.second, pickupMarginM.coerceAtLeast(0.0), dropoffKm)
        }
    }
}

enum class StreetKnowledge { INTERNAL, TRUSTED, TOUCHES, NOT_IN_ZONE, UNKNOWN }

data class StreetEvidence(
    val knowledge: StreetKnowledge,
    val zone: MapZone? = null,
    val matchedName: String? = null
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
        homonymSuspected: Boolean = false
    ): AreaVerdict {
        val label = (parts.streetRaw ?: parts.poi ?: parts.bairroRaw ?: parts.raw).take(32)

        val topPrecision = fixes.minByOrNull { it.precision.ordinal }?.precision
        val topFixes = fixes.filter { it.precision == topPrecision }

        // 1. Zona proibida vence tudo
        for (f in topFixes) {
            for (b in blockedZones) {
                // Numero vizinho: a margem dele tambem vale contra a Zona Proibida
                if (GeoMath.depthMeters(f.lat, f.lng, b) >= -(BLOCKED_BUFFER_M + f.marginM)) {
                    return AreaVerdict(
                        AreaVerdictKind.OUTSIDE,
                        "Zona Proibida (${b.name})",
                        explicitBlocked = true
                    )
                }
            }
        }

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
            GeoMath.bestZoneDepth(f.lat, f.lng, allowedZones) ?: (allowedZones.first() to Double.NEGATIVE_INFINITY)

        val streetZone = street.zone
        val streetIsSafe = street.knowledge == StreetKnowledge.INTERNAL || street.knowledge == StreetKnowledge.TRUSTED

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
                            topPrecision == FixPrecision.NUMBER || topPrecision == FixPrecision.NEIGHBOR ||
                                topPrecision == FixPrecision.STREET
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
            val fmt = String.format(PT_BR, "%.0f m", primary.second)
            val canAccept = topFixes.none { it.rejectOnly }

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
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (bairro diverge: você decide)")
            }
            if (primary.second >= 0.0 && minD > NUMBER_OUTSIDE_DEPTH_M && streetIsSafe) {
                val z = streetZone ?: primary.first
                return AreaVerdict(AreaVerdictKind.INSIDE, label, z.id, z.name)
            }
            // Profundidade positiva = dentro da zona; negativa = fora (antes aparecia "-28 m", confuso)
            val side = if (primary.second >= 0.0) "por dentro" else "por fora"
            val absFmt = String.format(PT_BR, "%.0f m", kotlin.math.abs(primary.second))
            return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (na divisa: $absFmt $side)")
        }

        // 3b. Numero VIZINHO (dono, 20/11/2026): o 12 nao foi achado, mas o 10 da mesma rua foi. Numeros proximos
        //     ficam perto um do outro, entao o ponto do vizinho vale com folga (marginM, no minimo 100 m):
        //     dentro so se o vizinho estiver a 40 m + folga para dentro; vizinho fora da linha = fora.
        if (topPrecision == FixPrecision.NEIGHBOR) {
            val primary = depthOf(topFixes.first())
            val maxD = topFixes.maxOf { depthOf(it).second }
            val canAccept = topFixes.none { it.rejectOnly }
            val allDeep = canAccept && topFixes.all {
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
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (bairro diverge: você decide)")
            }
            if (!streetIsSafe) {
                return AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (nº vizinho perto da divisa)")
            }
            // Rua interna/confiavel com o vizinho perto da divisa: decide pelo nome (passo 4)
        }

        // 4a. Rua curta (ou trecho da rua no bairro) INTEIRA dentro ou INTEIRA fora da zona:
        //     a AWS/IBGE informa a caixa (bbox) que aquele trecho ocupa. Se toda a caixa cabe na zona
        //     com folga -> INSIDE; se toda a caixa fica fora com folga -> OUTSIDE.
        if (topPrecision == FixPrecision.STREET &&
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

        // 4. Sem coordenada do numero: decide pela rua
        return when (street.knowledge) {
            StreetKnowledge.INTERNAL, StreetKnowledge.TRUSTED -> {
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

            StreetKnowledge.TOUCHES -> {
                if (topPrecision == FixPrecision.STREET && topFixes.isNotEmpty() &&
                    topFixes.all { depthOf(it).second <= STREET_FAR_OUTSIDE_M }
                ) {
                    // O trecho dessa rua no bairro informado fica longe da zona
                    AreaVerdict(AreaVerdictKind.OUTSIDE, "$label (trecho fora da área)")
                } else if (parts.hasNumber) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (nº ${parts.number} não achado no mapa)")
                } else {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (rua de divisa sem nº)")
                }
            }

            StreetKnowledge.NOT_IN_ZONE -> {
                val mapSaysInside = topPrecision == FixPrecision.STREET &&
                    topFixes.any { GeoMath.unionDepthAtLeast(it.lat, it.lng, allowedZones, NUMBER_MIN_DEPTH_M) }
                if (mapSaysInside) {
                    AreaVerdict(AreaVerdictKind.UNCERTAIN, "$label (fora da lista de ruas)")
                } else if (topFixes.isEmpty()) {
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
        val best = GeoMath.bestZoneDepth(driver.lat, driver.lng, allowedZones) ?: return null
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
                val d = GeoMath.bestZoneDepth(lat, lng, allowedZones)?.second ?: Double.NEGATIVE_INFINITY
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

    fun classify(c: GeoCandidate, parts: AddressParts, restrictToRj: Boolean = true): FixPrecision? {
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
            geoBairro != null -> AddressParser.bairroCompatible(cardBairro, geoBairro)
            geoLine != null -> if (AddressParser.normalizeLoose(geoLine).contains(cardBairro)) true else null
            else -> null
        }
        if (bairroStatus == false) return null

        val cardStreet = parts.street ?: return FixPrecision.AREA

        val geoStreet = c.thoroughfare?.let { AddressParser.streetKeyOf(it) } ?: return null
        // "Avenida Raul Soares" (99) e "Rua Raul Soares" (mapa) sao a mesma rua (dono, 20/11/2026)
        if (!AddressParser.looseMatch(geoStreet, cardStreet) && !AddressParser.sameCoreAnyType(geoStreet, cardStreet)) return null

        val number = parts.number ?: return FixPrecision.STREET
        if (parts.numberRangeSpan > 0) {
            return if (rangeMarginM(parts, c.subThoroughfare ?: c.featureName) != null) FixPrecision.NEIGHBOR else FixPrecision.STREET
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
     */
    fun neighborMarginM(cardNumber: String, geoNumber: String?): Double? {
        val gap = numberGap(cardNumber, geoNumber) ?: return null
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
        bairroCenters: List<Pair<Double, Double>> = emptyList()
    ): List<GeoFix> {
        if (hits.isEmpty()) return emptyList()
        if (!parts.hasStreet && !parts.poi.isNullOrBlank()) {
            return classifyRemotePoiBatch(hits, parts, restrictToRj, pickupHint, dropoffHint, bairroCenters)
        }
        val sameStreet = hits.filter { remoteMatchesStreetAndRegion(it, parts, restrictToRj) }
        if (sameStreet.isEmpty()) return emptyList()

        // Candidatos que batem na prova de distancia (embarque ou destino): so podem aceitar se forem coerentes entre si
        val pickupMatches = if (pickupHint != null) sameStreet.filter { pickupHint.consistentWith(it.lat, it.lng) } else emptyList()
        val dropoffMatches = if (dropoffHint != null) sameStreet.filter { dropoffHint.consistentWith(it.lat, it.lng) } else emptyList()
        val pickupCoherent = pickupMatches.isNotEmpty() && isCoherentCluster(pickupMatches)
        val dropoffCoherent = dropoffMatches.isNotEmpty() && isCoherentCluster(dropoffMatches)

        val out = mutableListOf<GeoFix>()
        for (h in sameStreet) {
            val bairroOk = remoteBairroStatus(h, parts)
            val pickupOk = pickupCoherent && pickupHint?.consistentWith(h.lat, h.lng) == true
            val dropoffOk = dropoffCoherent && dropoffHint?.consistentWith(h.lat, h.lng) == true
            val bairroNearOk = bairroCenters.any { (bLat, bLng) ->
                AreaEvaluator.haversineKm(bLat, bLng, h.lat, h.lng) * 1000.0 <= BAIRRO_PROXIMITY_REJECT_ONLY_M
            }

            val rejectOnly = when {
                bairroOk == true -> false
                pickupOk || dropoffOk -> false
                bairroNearOk -> true
                else -> continue
            }

            val (prec, margin) = remotePrecisionOf(h, parts) ?: continue
            // Proximidade do bairro sem numero nao serve nem para recusar se for so centro da rua
            if (rejectOnly && prec == FixPrecision.STREET) continue
            val extent = if (prec == FixPrecision.STREET && !rejectOnly) {
                h.bbox.takeIf { h.placeType == "Street" }
            } else {
                null
            }
            out.add(GeoFix(h.lat, h.lng, prec, marginM = margin, extent = extent, rejectOnly = rejectOnly))
        }
        return out
    }

    private val poiStopWords = setOf(
        "de", "da", "do", "dos", "das", "em", "na", "no", "e",
        "estacao", "parada", "terminal", "brt", "ponto", "entrada", "saida", "acesso",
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
            .filter { it.length >= 2 && it !in poiStopWords }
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

        // Match direto sem espacos (ex.: "norteshopping" vs "norte shopping")
        val compactCard = normCard.replace(" ", "")
        val compactTitle = normTitle.replace(" ", "")
        if (compactCard.length >= 5 && (compactTitle.contains(compactCard) || compactCard.contains(compactTitle))) {
            return true
        }

        // Compara tokens relevantes (ignorando palavras genericas como "brt", "estacao", "shopping")
        val cardTokens = poiCoreTokens(cardPoi)
        val titleTokens = poiCoreTokens(title)
        if (cardTokens.isEmpty() || titleTokens.isEmpty()) return false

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
        val matching = hits.filter { remoteMatchesPoiAndRegion(it, parts, restrictToRj) }
        if (matching.isEmpty()) return emptyList()

        val pickupMatches = if (pickupHint != null) matching.filter { pickupHint.consistentWith(it.lat, it.lng) } else emptyList()
        val dropoffMatches = if (dropoffHint != null) matching.filter { dropoffHint.consistentWith(it.lat, it.lng) } else emptyList()
        val pickupCoherent = pickupMatches.isNotEmpty() && isCoherentCluster(pickupMatches)
        val dropoffCoherent = dropoffMatches.isNotEmpty() && isCoherentCluster(dropoffMatches)
        val allCoherent = isCoherentCluster(matching)

        val out = mutableListOf<GeoFix>()
        for (h in matching) {
            val bairroOk = remoteBairroStatus(h, parts)
            val pickupOk = pickupCoherent && pickupHint?.consistentWith(h.lat, h.lng) == true
            val dropoffOk = dropoffCoherent && dropoffHint?.consistentWith(h.lat, h.lng) == true
            val bairroNearOk = bairroCenters.any { (bLat, bLng) ->
                AreaEvaluator.haversineKm(bLat, bLng, h.lat, h.lng) * 1000.0 <= BAIRRO_PROXIMITY_REJECT_ONLY_M
            }

            val rejectOnly = when {
                bairroOk == true -> false
                pickupOk || dropoffOk -> false
                parts.bairro == null && allCoherent -> false
                bairroNearOk -> true
                else -> continue
            }
            out.add(GeoFix(h.lat, h.lng, FixPrecision.NUMBER, rejectOnly = rejectOnly))
        }
        return out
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

    private fun remoteMatchesStreetAndRegion(h: RemoteGeoHit, parts: AddressParts, restrictToRj: Boolean): Boolean {
        if (restrictToRj) {
            h.region?.let { st ->
                val n = AddressParser.normalizeLoose(st)
                if (n.isNotEmpty() && n != "rj" && !n.contains("rio de janeiro")) return false
            }
        }
        if (parts.city != null && h.locality != null && AddressParser.bairroCompatible(parts.city, h.locality) == false) return false
        val cardStreet = parts.street ?: return false
        val geoStreet = h.street?.let { AddressParser.streetKeyOf(it) } ?: return false
        return AddressParser.looseMatch(geoStreet, cardStreet) || AddressParser.sameCoreAnyType(geoStreet, cardStreet)
    }

    private fun remoteBairroStatus(h: RemoteGeoHit, parts: AddressParts): Boolean? = parts.bairro?.let { b ->
        val st = listOfNotNull(h.district, h.subDistrict).map { AddressParser.bairroCompatible(b, it) }
        when {
            st.any { it == true } -> true
            st.any { it == false } -> false
            else -> null
        }
    }

    private fun remotePrecisionOf(h: RemoteGeoHit, parts: AddressParts): Pair<FixPrecision, Double>? {
        val number = parts.number ?: return FixPrecision.STREET to 0.0
        if (parts.numberRangeSpan > 0) {
            val rm = rangeMarginM(parts, h.number)
            return if (rm != null) FixPrecision.NEIGHBOR to rm else FixPrecision.STREET to 0.0
        }
        if (numberMatches(number, h.number) || numberGap(number, h.number) == 0) return FixPrecision.NUMBER to 0.0
        val nm = neighborMarginM(number, h.number)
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
        return AddressParser.bairroCompatible(cardBairro, label) == true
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
