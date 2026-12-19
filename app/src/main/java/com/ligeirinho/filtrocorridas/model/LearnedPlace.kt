package com.ligeirinho.filtrocorridas.model

/**
 * Local especifico (rua+numero ou estabelecimento/condominio) cuja coordenada GPS exata foi
 * confirmada pelo proprio motorista ao iniciar (embarque) ou encerrar (destino) uma corrida.
 * Salvo localmente e copiado para a conta do motorista (SyncManager) — nunca mistura usuarios.
 */
data class LearnedPlace(
    val key: String,
    val label: String,
    val lat: Double,
    val lng: Double,
    val savedAt: Long,
    val streetCore: String = "",
    val number: String = "",
    val neighborhood: String = "",
    val poiKey: String = ""
)
