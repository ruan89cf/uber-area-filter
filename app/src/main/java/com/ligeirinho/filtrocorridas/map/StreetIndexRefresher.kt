package com.ligeirinho.filtrocorridas.map

import com.ligeirinho.filtrocorridas.engine.GeoMath
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneStreetIndex
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * Mantem o indice de ruas internas/divisa em dia:
 * - logo apos salvar as zonas no mapa;
 * - ao abrir o app, se alguma zona ainda nao tem indice (ex.: zonas desenhadas na versao anterior)
 *   ou se a zona foi redesenhada.
 * Sem indice valido, o motor simplesmente nao aprova "so pelo nome" (fica mais conservador, nunca mais permissivo).
 *
 * Zona por zona (dono, 20/11/2026): cada zona e gravada assim que fica pronta; uma zona que falhar nao
 * derruba as outras. Roda num escopo proprio: sair da tela do mapa nao interrompe. Se as zonas forem salvas
 * de novo enquanto roda, refaz no final com as zonas novas (antes a 2a vez era ignorada).
 */
object StreetIndexRefresher {

    @Volatile
    private var running = false

    @Volatile
    private var again = false

    @Volatile
    private var lastFailedAttemptAt = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class Outcome(
        val zones: Int,
        val totalZones: Int,
        val internalStreets: Int,
        val touchingStreets: Int,
        val complete: Boolean,
        /** Nomes das zonas que ficaram incompletas (o app tenta de novo sozinho mais tarde). */
        val incompleteZones: List<String> = emptyList()
    )

    fun isStale(repository: ConfigRepository): Boolean {
        val cfg = repository.load()
        val allowed = cfg.mapZones.filter { it.mode == ZoneMode.ALLOWED }
        if (allowed.isEmpty()) return false
        return allowed.any { z ->
            val idx = cfg.streetIndex[z.id]
            idx == null || !idx.complete || idx.geometryHash != GeoMath.indexKeyFor(z, cfg.mapZones) ||
                idx.schemaVersion < ZoneStreetIndex.CURRENT_SCHEMA_VERSION
        }
    }

    /**
     * Roda fora da tela que chamou (o resultado chega pelo Deferred). [onProgress] recebe (zonas prontas, total)
     * a cada zona gravada.
     */
    fun launch(
        repository: ConfigRepository,
        force: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Deferred<Outcome?> = scope.async { refresh(repository, force, onProgress) }

    suspend fun refresh(
        repository: ConfigRepository,
        force: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Outcome? {
        if (running) {
            // Ja esta rodando: com as zonas recem-salvas, refaz assim que terminar
            if (force) again = true
            return null
        }
        if (!force) {
            if (!isStale(repository)) return null
            if (System.currentTimeMillis() - lastFailedAttemptAt < 10 * 60_000L) return null
        }
        running = true
        try {
            var outcome: Outcome?
            do {
                again = false
                outcome = runOnce(repository, onProgress)
            } while (again)
            return outcome
        } finally {
            running = false
        }
    }

    private suspend fun runOnce(
        repository: ConfigRepository,
        onProgress: (done: Int, total: Int) -> Unit
    ): Outcome? {
        val cfg = repository.load()
        val allowed = cfg.mapZones.filter { it.mode == ZoneMode.ALLOWED }
        val blocked = cfg.mapZones.filter { it.mode == ZoneMode.BLOCKED }
        if (allowed.isEmpty()) return null

        val doneIds = HashSet<Long>()
        val built = OpenFreeMapStreetFetcher.buildStreetIndex(allowed, blocked) { idx ->
            saveOne(repository, idx)
            doneIds += idx.zoneId
            runCatching { onProgress(doneIds.size, allowed.size) }
        }
        if (built.isEmpty()) {
            lastFailedAttemptAt = System.currentTimeMillis()
            return null
        }
        val incomplete = allowed.filter { built[it.id]?.complete != true }
        if (incomplete.isNotEmpty()) lastFailedAttemptAt = System.currentTimeMillis()
        return Outcome(
            zones = built.size,
            totalZones = allowed.size,
            internalStreets = built.values.sumOf { it.internalStreets.size },
            touchingStreets = built.values.sumOf { it.touchingStreets.size },
            complete = incomplete.isEmpty(),
            incompleteZones = incomplete.map { it.name }
        )
    }

    /** Grava UMA zona junto com as que ja estao gravadas (tira as de zonas que nao existem mais). */
    @Synchronized
    private fun saveOne(repository: ConfigRepository, idx: ZoneStreetIndex) {
        val existingIds = repository.load().mapZones.map { it.id }.toSet()
        if (idx.zoneId !in existingIds) return
        val merged = LinkedHashMap(repository.loadStreetIndex().filterKeys { it in existingIds })
        merged[idx.zoneId] = idx
        repository.saveStreetIndex(merged)
    }
}
