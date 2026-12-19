package com.ligeirinho.filtrocorridas.engine

import com.ligeirinho.filtrocorridas.model.MapZone

/**
 * Como a rua do card aparece nas listas de ruas de um BLOCO (zonas verdes encostadas, ate 25 m).
 * knowledge: INTERNAL (interna em alguma zona do bloco e divisa em nenhuma), TOUCHES (listada, mas divisa
 * em alguma zona do bloco ou so pelo nome parecido) ou null (o bloco nao lista a rua).
 */
data class BlockStreet(
    val zones: List<MapZone>,
    val knowledge: StreetKnowledge?,
    val zone: MapZone? = null,
    val matchedName: String? = null,
    /** Todas as zonas do bloco tem lista de ruas confiavel (indice valido ou lista manual). */
    val listsComplete: Boolean = true,
    /**
     * O bloco lista uma rua com ESSE NOME (o tipo pode mudar: "Rua" x "Avenida"). false = so um nome parecido
     * (erro de leitura ou nome cortado), que conta como divisa mas nao como "mesmo nome em outra zona".
     */
    val sameName: Boolean = knowledge != null,
    /** Via larga (motorway/trunk dos tiles): nunca interna nem confiavel; nº exige porta exata do IBGE ou GPS. */
    val isWideRoad: Boolean = false
)

/** O que as listas dizem da rua do card, bloco a bloco, antes de saber onde o mapa achou o endereco. */
data class StreetLookup(
    val blocks: List<BlockStreet>,
    /** Rua marcada como confiavel pelo historico (★). */
    val trustedName: String? = null,
    /** Rua da lista manual de ruas permitidas. */
    val keywordName: String? = null,
    /** NOT_IN_ZONE ou UNKNOWN quando nenhuma lista cita a rua. */
    val noneKnowledge: StreetKnowledge = StreetKnowledge.UNKNOWN,
    /** O card nao tem rua (so POI ou bairro). */
    val noStreet: Boolean = false
) {
    /** Algum bloco listou esta rua como via larga (motorway/trunk dos tiles). */
    val isWideRoad: Boolean get() = blocks.any { it.isWideRoad }

    companion object {
        val NO_STREET = StreetLookup(emptyList(), noStreet = true)
    }
}

data class ResolvedStreet(
    val evidence: StreetEvidence,
    /** Sem ponto no mapa e o bairro do card fica longe do bloco onde a rua e interna: e outra rua de mesmo nome. */
    val homonym: Boolean
)

/**
 * Item 0 (aprovado pelo dono em 05/12/2026): RUA INTERNA VALE SO NO BLOCO ONDE ELA E INTERNA.
 * Antes, "Avenida Brasil, Ramos" (card sem cidade) virava rua interna por causa da Avenida Brasil de Caxias,
 * e com o aceite automatico ligado isso podia aceitar sozinho uma corrida na divisa do Rio.
 *
 *  - Com ponto no mapa: vale o bloco onde o ponto caiu (ou o mais perto, ate 2,5 km). Nesse bloco, rua de
 *    divisa e divisa (numero obrigatorio) e rua que nao esta na lista e "fora da lista".
 *  - Sem ponto: so aprova pelo nome se so um bloco tem rua com esse nome (o tipo pode mudar), ela e interna
 *    nele e o bairro do card fica a ate 2,5 km desse bloco. Nome so parecido em outro bloco nao conta.
 * Zonas encostadas (ate 25 m) contam como uma area so: ruas que cruzam a costura entre elas continuam internas.
 * Nao mudar sem perguntar ao dono.
 */
object StreetScope {

    /** Ponto do mapa a ate esta distancia de um bloco escolhe esse bloco (mesma folga do "bairro longe"). */
    const val POINT_PICKS_BLOCK_M = LocationRules.BAIRRO_FAR_M

    fun resolve(
        lookup: StreetLookup,
        fixes: List<GeoFix>,
        bairroCenters: List<Pair<Double, Double>>
    ): ResolvedStreet {
        if (lookup.noStreet) return ResolvedStreet(StreetEvidence(StreetKnowledge.UNKNOWN), homonym = false)
        val blocks = lookup.blocks
        val listed = blocks.filter { it.knowledge != null }
        val named = listed.filter { it.sameName }

        // 1. Ponto do mapa (o melhor nivel de precisao). Ponto "so para recusar" (bairro divergente) nao escolhe bloco.
        val usable = fixes.filter { !it.rejectOnly }
        val topOrdinal = usable.minOfOrNull { it.precision.ordinal }
        val picks = LinkedHashSet<Int>()
        if (topOrdinal != null) {
            for (f in usable) {
                if (f.precision.ordinal != topOrdinal) continue
                var bestIdx = -1
                var bestDepth = Double.NEGATIVE_INFINITY
                blocks.forEachIndexed { i, b ->
                    val d = GeoMath.blockDepth(f.lat, f.lng, b.zones)
                    if (d > bestDepth) {
                        bestDepth = d
                        bestIdx = i
                    }
                }
                if (bestIdx >= 0 && bestDepth >= -POINT_PICKS_BLOCK_M) picks.add(bestIdx)
            }
        }
        val byPoint = picks.isNotEmpty()

        // 2. Bloco escolhido: o do ponto; sem ponto, o unico bloco que tem rua com esse nome
        val picked = picks.map { blocks[it] }
        val chosen: BlockStreet? = when {
            picked.size == 1 -> picked[0]
            // Pontos em blocos diferentes, mas a rua e interna (e nao via larga) em todos eles: dentro de qualquer jeito
            byPoint && picked.all { it.knowledge == StreetKnowledge.INTERNAL && !it.isWideRoad } -> picked[0]
            byPoint -> null
            named.size == 1 -> named[0]
            named.isEmpty() && listed.isNotEmpty() -> listed[0]   // so nome parecido: divisa, como antes
            else -> null
        }
        // O mapa achou a rua em blocos diferentes, ou (sem ponto) o mesmo nome esta em mais de um bloco
        val ambiguous = (byPoint && chosen == null) || (!byPoint && named.size > 1)
        val wide = when {
            chosen != null -> chosen.isWideRoad
            byPoint -> picked.any { it.isWideRoad }
            else -> listed.any { it.isWideRoad }
        }

        // 3. Sem ponto: o bairro do card longe (> 2,5 km) do bloco onde a rua e interna = outra rua de mesmo nome
        val homonym = !byPoint && chosen != null && chosen.knowledge == StreetKnowledge.INTERNAL && !wide &&
            bairroCenters.isNotEmpty() &&
            bairroCenters.all { (lat, lng) -> GeoMath.blockDepth(lat, lng, chosen.zones) < -LocationRules.BAIRRO_FAR_M }

        val firstZone = blocks.firstOrNull()?.zones?.firstOrNull()
        val evidence = when {
            chosen?.knowledge == StreetKnowledge.INTERNAL && !wide ->
                StreetEvidence(StreetKnowledge.INTERNAL, chosen.zone, chosen.matchedName)
            lookup.trustedName != null && !wide ->
                StreetEvidence(
                    StreetKnowledge.TRUSTED,
                    chosen?.zone ?: listed.firstOrNull()?.zone ?: firstZone,
                    lookup.trustedName
                )
            ambiguous && listed.isNotEmpty() ->
                StreetEvidence(
                    StreetKnowledge.TOUCHES, null, (named.firstOrNull() ?: listed.first()).matchedName,
                    sameNameElsewhere = true,
                    isWideRoad = wide
                )
            chosen?.knowledge == StreetKnowledge.TOUCHES || (chosen?.knowledge == StreetKnowledge.INTERNAL && wide) ->
                StreetEvidence(StreetKnowledge.TOUCHES, chosen.zone, chosen.matchedName, isWideRoad = wide)
            lookup.keywordName != null ->
                StreetEvidence(StreetKnowledge.TOUCHES, firstZone, lookup.keywordName, isWideRoad = wide)
            // O ponto caiu num bloco que nao lista a rua; a de mesmo nome e de outro bloco
            chosen != null && listed.isNotEmpty() ->
                StreetEvidence(if (chosen.listsComplete) StreetKnowledge.NOT_IN_ZONE else StreetKnowledge.UNKNOWN, isWideRoad = wide)
            else -> StreetEvidence(lookup.noneKnowledge, isWideRoad = wide)
        }
        return ResolvedStreet(evidence, homonym)
    }
}
