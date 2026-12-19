package com.ligeirinho.filtrocorridas.engine

import java.util.Calendar

/**
 * Em que pe esta a corrida atual, lido da tela "em viagem" da 99/Uber:
 *  - etapa: indo BUSCAR o passageiro ou ja LEVANDO (passageiro no carro);
 *  - quantos minutos faltam, pela "Chegada prevista: 21:34" da navegacao.
 * Usado para saber se da para encaixar a proxima corrida do OUTRO app (ver [ChainPlanner]).
 */
object RideProgress {

    enum class Stage { PICKUP, WAITING_PASSENGER, TRIP, UNKNOWN }

    data class Snapshot(
        val stage: Stage,
        val etaMinutes: Int?,
        val remainingDistKm: Double? = null,
        val hasPickupArrivalCue: Boolean = false
    )

    private val tripHints = listOf(
        "finalizar corrida", "finalizar viagem", "concluir viagem", "encerrar corrida", "encerrar viagem"
    )
    private val notArrivedPickupNegations = listOf(
        "ainda nao chegou", "ao chegar ao local de embarque"
    )
    private val waitingPassengerHints = listOf(
        "iniciar corrida", "iniciar viagem", "deslize para iniciar",
        "aguardando passageiro", "chegou ao local", "passageiro a bordo",
        "final da contagem regressiva", "contate o passageiro",
        "por favor, aguarde", "por favor aguarde"
    )
    private val pickupHints = listOf(
        "cheguei", "a caminho do passageiro", "ir para o passageiro",
        "ir para o ponto de embarque", "buscar passageiro"
    )
    // "chegada prevista: 21:34" / "chegada as 21h34" / "chegada 21:34"
    private val etaRegex = Regex("""chegada\s*(?:prevista)?\s*(?:as|a)?\s*:?\s*(\d{1,2})\s*[:h]\s*(\d{2})""")
    // Barra de navegacao inferior: "2 min 1,3 km", "1 min 10 m", "1 min1O m", "min 527 m"
    private val navMinDistRegex = Regex("""\b(?:\d{1,3}\s*)?min\s*([0-9o]+(?:[.,][0-9o]+)?)\s*(km|m)\b""")
    private val standaloneMinRegex = Regex("""^\s*\d{1,3}\s*min\s*$""")
    private val standaloneDistRegex = Regex("""^\s*([0-9o]+(?:[.,][0-9o]+)?)\s*(km|m)\s*$""")
    private const val PICKUP_ARRIVAL_NEAR_KM = 0.10

    fun parse(texts: List<String>, nowMs: Long): Snapshot {
        val norms = texts.map { TextNormalizer.normalize(it) }
        val hasNotArrivedWarning = norms.any { n -> notArrivedPickupNegations.any { n.contains(it) } }
        val remainingDistKm = extractRemainingDistKm(norms)
        val hasTrip = norms.any { n -> tripHints.any { n.contains(it) } }
        val hasWaiting = !hasNotArrivedWarning && norms.any { n -> waitingPassengerHints.any { n.contains(it) } }
        val hasCheguei = !hasNotArrivedWarning && norms.any { it.contains("cheguei") }
        val hasPickup = norms.any { n -> pickupHints.any { n.contains(it) } }
        val eta = norms.firstNotNullOfOrNull { n ->
            etaRegex.find(n)?.let { m ->
                val h = m.groupValues[1].toIntOrNull()
                val min = m.groupValues[2].toIntOrNull()
                if (h != null && min != null && h in 0..23 && min in 0..59) minutesUntil(h, min, nowMs) else null
            }
        }
        val stage = when {
            hasTrip -> Stage.TRIP
            hasWaiting -> Stage.WAITING_PASSENGER
            hasPickup || hasNotArrivedWarning -> Stage.PICKUP
            else -> Stage.UNKNOWN
        }
        val nearPickupCheguei = hasCheguei && when {
            remainingDistKm != null -> remainingDistKm <= PICKUP_ARRIVAL_NEAR_KM
            else -> eta == null
        }
        val hasPickupArrivalCue = stage == Stage.WAITING_PASSENGER || (stage == Stage.PICKUP && nearPickupCheguei)
        return Snapshot(
            stage = stage,
            etaMinutes = eta,
            remainingDistKm = remainingDistKm,
            hasPickupArrivalCue = hasPickupArrivalCue
        )
    }

    private fun extractRemainingDistKm(norms: List<String>): Double? {
        for (n in norms) {
            val m = navMinDistRegex.find(n) ?: continue
            parseDistanceKm(m.groupValues[1], m.groupValues[2])?.let { return it }
        }
        val hasNavContext = norms.any { it.contains("chegada prevista") || standaloneMinRegex.matches(it) }
        if (hasNavContext) {
            for (n in norms) {
                val m = standaloneDistRegex.find(n) ?: continue
                parseDistanceKm(m.groupValues[1], m.groupValues[2])?.let { return it }
            }
        }
        return null
    }

    private fun parseDistanceKm(rawNum: String, unit: String): Double? {
        if (rawNum.none { it.isDigit() }) return null
        val cleaned = rawNum.replace('o', '0').replace(',', '.')
        val value = cleaned.toDoubleOrNull() ?: return null
        return when (unit) {
            "km" -> value.takeIf { it in 0.005..200.0 }
            "m" -> (value / 1000.0).takeIf { value in 1.0..9999.0 }
            else -> null
        }
    }

    /** Minutos do agora ate HH:MM (vira o dia se o horario ja passou ha mais de 5 min). */
    internal fun minutesUntil(hour: Int, minute: Int, nowMs: Long): Int? {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        var diff = cal.timeInMillis - nowMs
        if (diff < -5 * 60_000L) diff += 24 * 3_600_000L
        val mins = Math.round(diff / 60_000.0).toInt().coerceAtLeast(0)
        return mins.takeIf { it <= 180 }
    }
}

/**
 * "Voce esta online/offline" nas telas dos apps de motorista (Uber: "Procurando viagens", "Ficar online"...).
 * Serve para o painel de Ganhos parar de contar horas quando voce fica offline com o app aberto.
 */
object DriverPresence {
    private val onlineHints = listOf("voce esta online", "procurando viagens", "procurando corridas", "buscando corridas")
    private val offlineHints = listOf("voce esta offline", "voce esta off-line", "voce ficou offline", "voce ficou off-line")

    /** true = online, false = offline, null = a tela nao diz. */
    fun detect(texts: List<String>): Boolean? {
        val norms = texts.map { TextNormalizer.normalize(it).trim() }
        // Dialogo "A demanda esta alta... Voltar a ficar online / Ficar offline": ainda nao decidiu
        if (norms.any { it.contains("voltar a ficar online") }) return null
        val on = norms.any { n -> onlineHints.any { n.contains(it) } }
        val off = norms.any { n -> offlineHints.any { n.contains(it) } } || norms.any { it == "ficar online" }
        return when {
            on && !off -> true
            off && !on -> false
            else -> null
        }
    }
}
