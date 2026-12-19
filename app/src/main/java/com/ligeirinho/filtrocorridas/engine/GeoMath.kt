package com.ligeirinho.filtrocorridas.engine

import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneShape
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Geometria pura (sem Android) usada pelo motor de localizacao.
 *
 * O conceito central e a PROFUNDIDADE (em metros) de um ponto dentro de uma zona:
 *  - positiva  = dentro da zona, a X metros da borda mais proxima
 *  - negativa  = fora da zona, a X metros da borda mais proxima
 *
 * Isso substitui o antigo "dentro OU ate 45 m fora" (tolerancia para FORA), que aprovava
 * pontos ja do lado de fora da divisa.
 */
object GeoMath {

    private const val M_PER_DEG_LAT = 110_574.0
    private const val M_PER_DEG_LNG_EQUATOR = 111_320.0

    /** Profundidade em metros do ponto na zona (positivo = dentro). */
    fun depthMeters(lat: Double, lng: Double, zone: MapZone): Double {
        return when (zone.shape) {
            ZoneShape.CIRCLE -> {
                if (zone.centerLat == 0.0 && zone.centerLng == 0.0) return Double.NEGATIVE_INFINITY
                zone.radiusMeters - AreaEvaluator.haversineKm(lat, lng, zone.centerLat, zone.centerLng) * 1000.0
            }
            ZoneShape.POLYGON -> polygonDepthMeters(lat, lng, zone.points)
        }
    }

    fun polygonDepthMeters(lat: Double, lng: Double, polygon: List<Pair<Double, Double>>): Double {
        if (polygon.size < 3) return Double.NEGATIVE_INFINITY
        val mLng = M_PER_DEG_LNG_EQUATOR * cos(Math.toRadians(lat)).coerceAtLeast(0.2)
        // Projeta tudo em metros com origem no proprio ponto (erro desprezivel na escala de bairros)
        var inside = false
        var minDist2 = Double.MAX_VALUE
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val xi = (polygon[i].second - lng) * mLng
            val yi = (polygon[i].first - lat) * M_PER_DEG_LAT
            val xj = (polygon[j].second - lng) * mLng
            val yj = (polygon[j].first - lat) * M_PER_DEG_LAT

            // Ray casting com o ponto na origem
            if ((yi > 0.0) != (yj > 0.0)) {
                val xCross = xi + (0.0 - yi) * (xj - xi) / (yj - yi)
                if (xCross > 0.0) inside = !inside
            }

            // Distancia da origem ao segmento (xi,yi)-(xj,yj)
            val dx = xj - xi
            val dy = yj - yi
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 1e-9) 0.0 else ((-xi) * dx + (-yi) * dy) / len2
            val tc = min(1.0, max(0.0, t))
            val px = xi + tc * dx
            val py = yi + tc * dy
            val d2 = px * px + py * py
            if (d2 < minDist2) minDist2 = d2
            j = i
        }
        val dist = sqrt(minDist2)
        return if (inside) dist else -dist
    }

    /** Melhor (maior) profundidade entre as zonas e a zona correspondente. */
    fun bestZoneDepth(lat: Double, lng: Double, zones: List<MapZone>): Pair<MapZone, Double>? {
        var best: Pair<MapZone, Double>? = null
        for (z in zones) {
            val d = depthMeters(lat, lng, z)
            if (best == null || d > best.second) best = z to d
        }
        return best
    }

    /**
     * Profundidade efetiva (m) do ponto no conjunto de zonas permitidas e a zona correspondente.
     *
     * Mantem tolerancia ZERO fora de qualquer borda externa real (< 0 -> recusa).
     * Apenas quando o ponto cai EXATAMENTE numa fresta interna (ex.: linha do trem/passarela de ate 45 m)
     * ensanduichada entre duas zonas verdes diferentes do MESMO bloco contiguo (angulo >= 150 graus e
     * pontos mais proximos afastados da borda externa), devolve a zona mais proxima com a profundidade
     * positiva ate a borda externa real do bloco.
     */
    fun effectiveZoneDepth(lat: Double, lng: Double, zones: List<MapZone>): Pair<MapZone, Double>? {
        val best = bestZoneDepth(lat, lng, zones) ?: return null
        if (best.second >= 0.0 || zones.size < 2) return best
        val gap = internalBlockGapMatch(lat, lng, zones) ?: return best
        return gap
    }

    /**
     * Profundidade EXATA (m) do ponto ate a BORDA DE FORA do bloco de zonas verdes encostadas.
     *
     * Regra do dono (05/12/2026):
     * - Tolerancia ZERO para fora: se o ponto caiu fora de todas as zonas verdes (< 0), devolve a
     *   profundidade negativa (recusa), sem arredondar para fora — exceto se estiver estritamente
     *   ensanduichado numa fresta interna (<= 45 m, angulo >= 150 graus) entre duas zonas do mesmo bloco.
     * - Se o ponto JA esta dentro de uma zona verde (>= 0) e o bloco tem zonas encostadas, ignora apenas
     *   os trechos internos de costura (cuja normal para fora entra em outra zona do mesmo bloco a ate 45 m)
     *   e mede a distancia exata ate a borda externa real (sem criar buracos em cantos em T).
     */
    fun outerBlockDepthMeters(lat: Double, lng: Double, zones: List<MapZone>): Double {
        if (zones.isEmpty()) return Double.NEGATIVE_INFINITY
        var bestIdx = -1
        var best = Double.NEGATIVE_INFINITY
        for (i in zones.indices) {
            val d = depthMeters(lat, lng, zones[i])
            if (d > best) {
                best = d
                bestIdx = i
            }
        }
        if (bestIdx < 0) return best
        if (best < 0.0) {
            return internalBlockGapMatch(lat, lng, zones)?.second ?: best
        }
        if (zones.size == 1) return best

        val blocks = zoneBlockIndicesCached(zones)
        val blockIndices = blocks.firstOrNull { bestIdx in it } ?: return best
        if (blockIndices.size <= 1) return best

        val blockZones = blockIndices.map { zones[it] }
        val outerSegments = outerSegmentsForBlock(blockZones)
        if (outerSegments.isEmpty()) return best

        val outerDist = distanceToSegmentsMeters(lat, lng, outerSegments)
        return if (outerDist < Double.MAX_VALUE) outerDist else best
    }

    /**
     * O ponto esta pelo menos [radiusMeters] dentro da borda externa da UNIAO das zonas?
     * (zonas vizinhas desenhadas lado a lado contam como uma area so; ponto fora da borda externa = false).
     */
    fun unionDepthAtLeast(lat: Double, lng: Double, zones: List<MapZone>, radiusMeters: Double): Boolean {
        if (zones.isEmpty()) return false
        val d = outerBlockDepthMeters(lat, lng, zones)
        if (d < 0.0) return false
        return radiusMeters <= 0.0 || d >= radiusMeters
    }

    private const val OUTER_SUBSEG_MAX_M = 10.0
    /** Largura maxima de fresta interna (ex.: linha ferrea entre duas zonas do mesmo bloco). */
    const val INTERNAL_SEAM_MAX_GAP_M = 45.0
    /** Cosseno maximo para duas zonas em lados opostos do ponto (cos(150 graus) = -0.8660254). */
    private const val INTERNAL_GAP_MIN_COS = -0.8660254037844386
    /** Pontos de borda a menos de 2 m de um segmento externo real nao sao tratados como fresta interna. */
    private const val OUTER_RIM_GUARD_M = 2.0
    private val SEAM_RAY_STEPS_M = doubleArrayOf(1.5, 5.0, 10.0, 15.0, 20.0, 25.0, 30.0, 35.0, 40.0, INTERNAL_SEAM_MAX_GAP_M)
    private val blockIndicesCache = HashMap<String, List<List<Int>>>()
    private val outerSegmentsCache = HashMap<String, List<DoubleArray>>()

    private fun zonesCacheKey(zones: List<MapZone>): String =
        zones.joinToString(";") { "${it.id}:${it.mode.name}:${zoneGeometryHash(it)}" }

    private fun zoneBlockIndicesCached(zones: List<MapZone>): List<List<Int>> {
        val key = zonesCacheKey(zones)
        return synchronized(blockIndicesCache) {
            blockIndicesCache.getOrPut(key) {
                if (blockIndicesCache.size > 32) blockIndicesCache.clear()
                zoneBlockIndices(zones)
            }
        }
    }

    /**
     * Detecta se um ponto fora de todas as zonas individuais caiu estritamente ensanduichado
     * numa fresta interna (<= [INTERNAL_SEAM_MAX_GAP_M]) entre duas zonas diferentes do MESMO bloco.
     *
     * Protecoes contra falso positivo em bordas externas:
     * 1. As duas zonas devem pertencer ao mesmo bloco contiguo (ja se encostam em algum trecho a <= 25 m).
     * 2. Soma das distancias do ponto ate as duas bordas <= 45 m.
     * 3. Vetores ate as duas bordas em direcoes opostas (angulo >= 150 graus, cos <= -0.866).
     * 4. Nenhum dos dois pontos mais proximos na borda pode estar colado (< 2 m) num segmento da borda externa
     *    (evita aceitar ponto do lado de fora da boca de uma fresta, ex.: Av. Brasil).
     */
    private fun internalBlockGapMatch(lat: Double, lng: Double, zones: List<MapZone>): Pair<MapZone, Double>? {
        if (zones.size < 2) return null
        val blocks = zoneBlockIndicesCached(zones)
        val mLng = M_PER_DEG_LNG_EQUATOR * cos(Math.toRadians(lat)).coerceAtLeast(0.2)

        for (blockIndices in blocks) {
            if (blockIndices.size < 2) continue
            val candidates = ArrayList<Pair<MapZone, DoubleArray>>()
            for (idx in blockIndices) {
                val z = zones[idx]
                val d = depthMeters(lat, lng, z)
                if (d < 0.0 && -d < INTERNAL_SEAM_MAX_GAP_M) {
                    val c = closestBoundaryVectorLocal(lat, lng, z, mLng) ?: continue
                    if (c[2] > 1e-6 && c[2] < INTERNAL_SEAM_MAX_GAP_M) {
                        candidates.add(z to c)
                    }
                }
            }
            if (candidates.size < 2) continue

            val blockZones = blockIndices.map { zones[it] }
            val outerSegments = outerSegmentsForBlock(blockZones)
            var bestPairZone: MapZone? = null
            var bestPairSpan = Double.POSITIVE_INFINITY

            for (i in 0 until candidates.size) {
                val (z1, v1) = candidates[i]
                for (j in i + 1 until candidates.size) {
                    val (z2, v2) = candidates[j]
                    val span = v1[2] + v2[2]
                    if (span > INTERNAL_SEAM_MAX_GAP_M) continue
                    val cosAngle = (v1[0] * v2[0] + v1[1] * v2[1]) / (v1[2] * v2[2])
                    if (cosAngle > INTERNAL_GAP_MIN_COS) continue

                    // Bloqueia a boca externa da fresta: ambos os pontos de ancora precisam estar na costura interna.
                    if (outerSegments.isNotEmpty()) {
                        val c1Lat = lat + v1[1] / M_PER_DEG_LAT
                        val c1Lng = lng + v1[0] / mLng
                        val c2Lat = lat + v2[1] / M_PER_DEG_LAT
                        val c2Lng = lng + v2[0] / mLng
                        if (distanceToSegmentsMeters(c1Lat, c1Lng, outerSegments) < OUTER_RIM_GUARD_M ||
                            distanceToSegmentsMeters(c2Lat, c2Lng, outerSegments) < OUTER_RIM_GUARD_M
                        ) {
                            continue
                        }
                    }

                    if (span < bestPairSpan) {
                        bestPairSpan = span
                        bestPairZone = if (v1[2] <= v2[2]) z1 else z2
                    }
                }
            }

            if (bestPairZone != null) {
                val outerDist = if (outerSegments.isNotEmpty()) {
                    distanceToSegmentsMeters(lat, lng, outerSegments)
                } else {
                    0.0
                }
                val depth = if (outerDist < Double.MAX_VALUE) outerDist else 0.0
                return bestPairZone to depth
            }
        }
        return null
    }

    /** Vetor local em metros [dx, dy, dist] de (lat, lng) ate o ponto mais proximo da borda da zona. */
    private fun closestBoundaryVectorLocal(
        lat: Double,
        lng: Double,
        zone: MapZone,
        mLng: Double
    ): DoubleArray? = when (zone.shape) {
        ZoneShape.CIRCLE -> {
            if (zone.centerLat == 0.0 && zone.centerLng == 0.0 || zone.radiusMeters <= 0.0) null
            else {
                val cx = (zone.centerLng - lng) * mLng
                val cy = (zone.centerLat - lat) * M_PER_DEG_LAT
                val dc = kotlin.math.hypot(cx, cy)
                if (dc <= 1e-6) doubleArrayOf(zone.radiusMeters, 0.0, zone.radiusMeters)
                else {
                    val scale = (dc - zone.radiusMeters) / dc
                    val px = cx * scale
                    val py = cy * scale
                    doubleArrayOf(px, py, kotlin.math.hypot(px, py))
                }
            }
        }
        ZoneShape.POLYGON -> {
            val polygon = zone.points
            if (polygon.size < 3) null
            else {
                var minDist2 = Double.MAX_VALUE
                var bestPx = 0.0
                var bestPy = 0.0
                var j = polygon.size - 1
                for (i in polygon.indices) {
                    val xi = (polygon[i].second - lng) * mLng
                    val yi = (polygon[i].first - lat) * M_PER_DEG_LAT
                    val xj = (polygon[j].second - lng) * mLng
                    val yj = (polygon[j].first - lat) * M_PER_DEG_LAT
                    val dx = xj - xi
                    val dy = yj - yi
                    val len2 = dx * dx + dy * dy
                    val t = if (len2 <= 1e-9) 0.0 else ((-xi) * dx + (-yi) * dy) / len2
                    val tc = min(1.0, max(0.0, t))
                    val px = xi + tc * dx
                    val py = yi + tc * dy
                    val d2 = px * px + py * py
                    if (d2 < minDist2) {
                        minDist2 = d2
                        bestPx = px
                        bestPy = py
                    }
                    j = i
                }
                if (minDist2 < Double.MAX_VALUE) doubleArrayOf(bestPx, bestPy, sqrt(minDist2)) else null
            }
        }
    }

    private fun distanceToSegmentsMeters(lat: Double, lng: Double, segments: List<DoubleArray>): Double {
        val mLng = M_PER_DEG_LNG_EQUATOR * cos(Math.toRadians(lat)).coerceAtLeast(0.2)
        var minDist2 = Double.MAX_VALUE
        for (seg in segments) {
            val x1 = (seg[1] - lng) * mLng
            val y1 = (seg[0] - lat) * M_PER_DEG_LAT
            val x2 = (seg[3] - lng) * mLng
            val y2 = (seg[2] - lat) * M_PER_DEG_LAT
            val dx = x2 - x1
            val dy = y2 - y1
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 1e-9) 0.0 else ((-x1) * dx + (-y1) * dy) / len2
            val tc = min(1.0, max(0.0, t))
            val px = x1 + tc * dx
            val py = y1 + tc * dy
            val d2 = px * px + py * py
            if (d2 < minDist2) minDist2 = d2
        }
        return if (minDist2 < Double.MAX_VALUE) sqrt(minDist2) else Double.MAX_VALUE
    }

    /**
     * Precalcula os subsegmentos da borda EXTERNA real de um bloco de zonas verdes encostadas:
     * cada aresta e subdividida em trechos de <= 10 m; um trecho so e descartado como costura interna
     * quando seu ponto medio ja cai estritamente dentro de outra zona do bloco OU quando um raio lançado
     * ao longo da normal PARA FORA da zona entra em outra zona do mesmo bloco a ate [INTERNAL_SEAM_MAX_GAP_M] (45 m).
     *
     * O raio pela normal externa evita dois problemas:
     * 1) Nao trata costuras de linha ferrea de 26-45 m (ex.: Zona 1 x Zona 4 em Olaria) como borda externa.
     * 2) Nao apaga segmentos da borda externa em cantos em T (ex.: Zona 1 x Zona 2 na Av. Brasil).
     * Cada item e [lat1, lng1, lat2, lng2].
     */
    private fun outerSegmentsForBlock(blockZones: List<MapZone>): List<DoubleArray> {
        val key = zonesCacheKey(blockZones)
        return synchronized(outerSegmentsCache) {
            outerSegmentsCache.getOrPut(key) {
                if (outerSegmentsCache.size > 32) outerSegmentsCache.clear()
                val out = ArrayList<DoubleArray>()
                for (zi in blockZones.indices) {
                    val z = blockZones[zi]
                    val ring = boundaryRingOf(z)
                    if (ring.size < 3) continue
                    val others = blockZones.filterIndexed { idx, _ -> idx != zi }
                    for (i in ring.indices) {
                        val a = ring[i]
                        val b = ring[(i + 1) % ring.size]
                        val midLat = (a.first + b.first) / 2.0
                        val mLng = M_PER_DEG_LNG_EQUATOR * cos(Math.toRadians(midLat)).coerceAtLeast(0.2)
                        val ex = (b.second - a.second) * mLng
                        val ey = (b.first - a.first) * M_PER_DEG_LAT
                        val segM = kotlin.math.hypot(ex, ey)
                        if (segM <= 1e-6) continue
                        val nx1 = -ey / segM
                        val ny1 = ex / segM
                        val steps = max(1, kotlin.math.ceil(segM / OUTER_SUBSEG_MAX_M).toInt().coerceAtMost(400))
                        for (s in 0 until steps) {
                            val t0 = s.toDouble() / steps
                            val t1 = (s + 1).toDouble() / steps
                            val tm = (t0 + t1) / 2.0
                            val mLat = a.first + (b.first - a.first) * tm
                            val mLngPt = a.second + (b.second - a.second) * tm
                            if (isInternalSeamMidpoint(mLat, mLngPt, nx1, ny1, mLng, z, others)) continue
                            out.add(
                                doubleArrayOf(
                                    a.first + (b.first - a.first) * t0,
                                    a.second + (b.second - a.second) * t0,
                                    a.first + (b.first - a.first) * t1,
                                    a.second + (b.second - a.second) * t1
                                )
                            )
                        }
                    }
                }
                out
            }
        }
    }

    private fun isInternalSeamMidpoint(
        mLat: Double,
        mLngPt: Double,
        nx1: Double,
        ny1: Double,
        mLng: Double,
        self: MapZone,
        others: List<MapZone>
    ): Boolean {
        if (others.isEmpty()) return false
        // Ja esta estritamente dentro de outra zona do bloco -> costura interna
        if (others.any { o -> depthMeters(mLat, mLngPt, o) > 0.0 }) return true

        // Descobre qual dos dois vetores normais aponta PARA FORA da propria zona
        var outX = 0.0
        var outY = 0.0
        var foundOut = false
        for (probe in doubleArrayOf(1.0, 0.25)) {
            val d1 = depthMeters(mLat + ny1 * probe / M_PER_DEG_LAT, mLngPt + nx1 * probe / mLng, self)
            val d2 = depthMeters(mLat - ny1 * probe / M_PER_DEG_LAT, mLngPt - nx1 * probe / mLng, self)
            if (d1 < 0.0 && d2 >= 0.0) {
                outX = nx1
                outY = ny1
                foundOut = true
                break
            }
            if (d2 < 0.0 && d1 >= 0.0) {
                outX = -nx1
                outY = -ny1
                foundOut = true
                break
            }
        }
        if (!foundOut) return false

        // Marcha ao longo da normal externa: se entrar em outra zona do bloco a ate 45 m, e costura interna.
        for (stepM in SEAM_RAY_STEPS_M) {
            val pLat = mLat + outY * stepM / M_PER_DEG_LAT
            val pLng = mLngPt + outX * stepM / mLng
            if (others.any { o -> depthMeters(pLat, pLng, o) > 0.0 }) return true
            if (stepM > 2.0 && depthMeters(pLat, pLng, self) > 0.0) return false
        }
        return false
    }

    private fun boundaryRingOf(zone: MapZone): List<Pair<Double, Double>> = when (zone.shape) {
        ZoneShape.POLYGON -> zone.points
        ZoneShape.CIRCLE -> {
            if (zone.centerLat == 0.0 && zone.centerLng == 0.0 || zone.radiusMeters <= 0.0) {
                emptyList()
            } else {
                val n = 72
                val mLng = M_PER_DEG_LNG_EQUATOR * cos(Math.toRadians(zone.centerLat)).coerceAtLeast(0.2)
                List(n) { k ->
                    val ang = 2.0 * Math.PI * k / n
                    (zone.centerLat + zone.radiusMeters * kotlin.math.cos(ang) / M_PER_DEG_LAT) to
                        (zone.centerLng + zone.radiusMeters * kotlin.math.sin(ang) / mLng)
                }
            }
        }
    }

    /** Zonas verdes a ate esta distancia uma da outra formam um BLOCO (contam como uma area so). */
    const val ZONE_BLOCK_TOLERANCE_M = 25.0

    /**
     * Distancia exata (m) entre duas zonas: 0 quando se encostam ou se sobrepoem.
     * Zona invalida (circulo sem centro, poligono com menos de 3 pontos) = infinito.
     */
    fun zoneGapMeters(a: MapZone, b: MapZone): Double {
        val refA = zoneRefPoint(a) ?: return Double.POSITIVE_INFINITY
        val refB = zoneRefPoint(b) ?: return Double.POSITIVE_INFINITY
        val lat0 = (refA.first + refB.first) / 2.0
        val lng0 = (refA.second + refB.second) / 2.0
        val mLng = M_PER_DEG_LNG_EQUATOR * cos(Math.toRadians(lat0)).coerceAtLeast(0.2)
        fun xy(p: Pair<Double, Double>) = doubleArrayOf((p.second - lng0) * mLng, (p.first - lat0) * M_PER_DEG_LAT)
        return when {
            a.shape == ZoneShape.CIRCLE && b.shape == ZoneShape.CIRCLE -> {
                val ca = xy(a.centerLat to a.centerLng)
                val cb = xy(b.centerLat to b.centerLng)
                max(0.0, kotlin.math.hypot(ca[0] - cb[0], ca[1] - cb[1]) - a.radiusMeters - b.radiusMeters)
            }
            a.shape == ZoneShape.CIRCLE -> circlePolygonGap(a, b)
            b.shape == ZoneShape.CIRCLE -> circlePolygonGap(b, a)
            else -> polygonGap(a.points.map { xy(it) }, b.points.map { xy(it) })
        }
    }

    /**
     * Blocos de zonas encostadas (ate [toleranceM]): zonas vizinhas desenhadas lado a lado formam um bloco;
     * zonas separadas (ex.: Rio x Caxias) ficam em blocos diferentes. Mantem a ordem das zonas.
     */
    fun zoneBlocks(zones: List<MapZone>, toleranceM: Double = ZONE_BLOCK_TOLERANCE_M): List<List<MapZone>> =
        zoneBlockIndices(zones, toleranceM).map { block -> block.map { zones[it] } }

    /** Mesmo que [zoneBlocks], devolvendo as posicoes das zonas na lista. */
    fun zoneBlockIndices(zones: List<MapZone>, toleranceM: Double = ZONE_BLOCK_TOLERANCE_M): List<List<Int>> {
        if (zones.isEmpty()) return emptyList()
        val parent = IntArray(zones.size) { it }
        fun find(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            return r
        }
        // Caixa so para poligonos (a do circulo limita o raio a 15 km): pula pares claramente longe
        val marginDeg = toleranceM / M_PER_DEG_LAT + 0.0002
        val boxes = zones.map { if (it.shape == ZoneShape.POLYGON) zoneExpandedBox(it, marginDeg) else null }
        for (i in zones.indices) {
            for (j in i + 1 until zones.size) {
                val bi = boxes[i]
                val bj = boxes[j]
                if (bi != null && bj != null &&
                    (bi.north < bj.south || bi.south > bj.north || bi.east < bj.west || bi.west > bj.east)
                ) continue
                if (zoneGapMeters(zones[i], zones[j]) <= toleranceM) {
                    val ri = find(i)
                    val rj = find(j)
                    if (ri != rj) parent[maxOf(ri, rj)] = minOf(ri, rj)
                }
            }
        }
        val groups = LinkedHashMap<Int, MutableList<Int>>()
        for (i in zones.indices) groups.getOrPut(find(i)) { mutableListOf() }.add(i)
        return groups.values.toList()
    }

    /** Maior profundidade do ponto entre as zonas de um bloco. */
    fun blockDepth(lat: Double, lng: Double, block: List<MapZone>): Double {
        var best = Double.NEGATIVE_INFINITY
        for (z in block) {
            val d = depthMeters(lat, lng, z)
            if (d > best) best = d
        }
        return best
    }

    private fun zoneRefPoint(z: MapZone): Pair<Double, Double>? = when (z.shape) {
        ZoneShape.CIRCLE -> if (z.centerLat == 0.0 && z.centerLng == 0.0) null else z.centerLat to z.centerLng
        ZoneShape.POLYGON -> if (z.points.size < 3) null else z.points.first()
    }

    private fun circlePolygonGap(circle: MapZone, polygon: MapZone): Double {
        val d = polygonDepthMeters(circle.centerLat, circle.centerLng, polygon.points)
        return if (d >= 0.0) 0.0 else max(0.0, -d - circle.radiusMeters)
    }

    private fun polygonGap(a: List<DoubleArray>, b: List<DoubleArray>): Double {
        if (pointInRing(a[0], b) || pointInRing(b[0], a)) return 0.0
        var best = Double.MAX_VALUE
        for (i in a.indices) {
            val p1 = a[i]
            val p2 = a[(i + 1) % a.size]
            for (k in b.indices) {
                val d = segmentDistance(p1, p2, b[k], b[(k + 1) % b.size])
                if (d < best) {
                    best = d
                    if (best == 0.0) return 0.0
                }
            }
        }
        return best
    }

    private fun pointInRing(p: DoubleArray, ring: List<DoubleArray>): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val xi = ring[i][0]
            val yi = ring[i][1]
            val xj = ring[j][0]
            val yj = ring[j][1]
            if ((yi > p[1]) != (yj > p[1]) && p[0] < xi + (p[1] - yi) * (xj - xi) / (yj - yi)) inside = !inside
            j = i
        }
        return inside
    }

    private fun segmentDistance(a: DoubleArray, b: DoubleArray, c: DoubleArray, d: DoubleArray): Double {
        fun orient(p: DoubleArray, q: DoubleArray, r: DoubleArray) =
            (q[0] - p[0]) * (r[1] - p[1]) - (q[1] - p[1]) * (r[0] - p[0])
        val o1 = orient(a, b, c)
        val o2 = orient(a, b, d)
        val o3 = orient(c, d, a)
        val o4 = orient(c, d, b)
        if (((o1 > 0.0 && o2 < 0.0) || (o1 < 0.0 && o2 > 0.0)) && ((o3 > 0.0 && o4 < 0.0) || (o3 < 0.0 && o4 > 0.0))) return 0.0
        return minOf(
            minOf(pointSegmentDistance(c, a, b), pointSegmentDistance(d, a, b)),
            minOf(pointSegmentDistance(a, c, d), pointSegmentDistance(b, c, d))
        )
    }

    private fun pointSegmentDistance(p: DoubleArray, a: DoubleArray, b: DoubleArray): Double {
        val dx = b[0] - a[0]
        val dy = b[1] - a[1]
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 1e-12) 0.0 else (((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len2).coerceIn(0.0, 1.0)
        return kotlin.math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy)
    }

    /** Distancia de Levenshtein limitada (retorna limit+1 quando passar do limite). */
    fun boundedLevenshtein(a: String, b: String, limit: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (k in 1..b.length) {
                val cost = if (a[i - 1] == b[k - 1]) 0 else 1
                cur[k] = min(min(cur[k - 1] + 1, prev[k] + 1), prev[k - 1] + cost)
                if (cur[k] < rowMin) rowMin = cur[k]
            }
            if (rowMin > limit) return limit + 1
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[b.length]
    }

    /**
     * Chave de validade do indice de ruas de uma zona: muda se ESSA zona mudar ou se alguma zona
     * VIZINHA (verde ou vermelha, cujas caixas com folga de ~500 m se encostam) for criada/apagada/redesenhada.
     * Editar uma zona em Caxias nao invalida mais as zonas do Rio (a 15 km de distancia).
     */
    fun indexKeyFor(zone: MapZone, allZones: List<MapZone>): String {
        val box = zoneExpandedBox(zone, INDEX_NEIGHBOR_MARGIN_DEG)
        val neighbors = if (box == null) {
            allZones
        } else {
            allZones.filter { other ->
                other.id == zone.id || zoneExpandedBox(other, INDEX_NEIGHBOR_MARGIN_DEG)?.let { ob ->
                    !(ob.north < box.south || ob.south > box.north || ob.east < box.west || ob.west > box.east)
                } == true
            }
        }
        val setHash = neighbors
            .sortedBy { it.id }
            .joinToString(";") { "${it.id}:${it.mode.name}:${zoneGeometryHash(it)}" }
            .hashCode()
            .toString(16)
        return zoneGeometryHash(zone) + "|" + setHash
    }

    private const val INDEX_NEIGHBOR_MARGIN_DEG = 0.0045 // ~500 m (mesma folga da varredura de ruas)

    private fun zoneExpandedBox(zone: MapZone, marginDeg: Double): GeoBox? = when (zone.shape) {
        ZoneShape.POLYGON -> {
            if (zone.points.size < 3) null
            else GeoBox(
                south = zone.points.minOf { it.first } - marginDeg,
                west = zone.points.minOf { it.second } - marginDeg,
                north = zone.points.maxOf { it.first } + marginDeg,
                east = zone.points.maxOf { it.second } + marginDeg
            )
        }
        ZoneShape.CIRCLE -> {
            if (zone.centerLat == 0.0 && zone.centerLng == 0.0) null
            else {
                val r = zone.radiusMeters.coerceIn(50.0, 15_000.0)
                val dLat = r / M_PER_DEG_LAT + marginDeg
                val dLng = r / (M_PER_DEG_LNG_EQUATOR * cos(Math.toRadians(zone.centerLat)).coerceAtLeast(0.2)) + marginDeg
                GeoBox(
                    south = zone.centerLat - dLat,
                    west = zone.centerLng - dLng,
                    north = zone.centerLat + dLat,
                    east = zone.centerLng + dLng
                )
            }
        }
    }

    /** Hash estavel da geometria da zona (para invalidar o indice de ruas quando a zona for redesenhada). */
    fun zoneGeometryHash(zone: MapZone): String {
        val sb = StringBuilder()
        sb.append(zone.shape.name).append('|')
        if (zone.shape == ZoneShape.CIRCLE) {
            sb.append(String.format(java.util.Locale.US, "%.5f,%.5f,%.0f", zone.centerLat, zone.centerLng, zone.radiusMeters))
        } else {
            zone.points.forEach { (la, ln) ->
                sb.append(String.format(java.util.Locale.US, "%.5f,%.5f;", la, ln))
            }
        }
        return sb.toString().hashCode().toString(16)
    }

    /**
     * Verifica se as zonas configuradas ficam no estado do Rio de Janeiro.
     * Sem zonas desenhadas, assume RJ por compatibilidade; com zonas em outro estado (SP, MG, BA...),
     * libera a geocodificacao para todo o Brasil sem travar em "Rio de Janeiro, RJ".
     */
    fun isRioDeJaneiroArea(zones: List<MapZone>): Boolean {
        if (zones.isEmpty()) return true
        for (z in zones) {
            if (z.shape == ZoneShape.CIRCLE) {
                if (z.centerLat in -23.4..-20.7 && z.centerLng in -45.0..-40.9) return true
            } else {
                if (z.points.any { (lat, lng) -> lat in -23.4..-20.7 && lng in -45.0..-40.9 }) return true
            }
        }
        return false
    }
}
