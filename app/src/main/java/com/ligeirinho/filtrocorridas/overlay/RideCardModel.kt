package com.ligeirinho.filtrocorridas.overlay

import com.ligeirinho.filtrocorridas.engine.Decision

/** Estado semantico de qualquer slot do card (independente da cor de fundo do card). */
enum class SlotState {
    NEUTRAL,
    OK,
    BAD,
    WARN,
    INFO
}

/** Uma celula fixa da Grade de 4 Colunas (ex.: value="1,25/km", sublabel="mín 1,30", state=BAD). */
data class MetricSlot(
    val value: String,
    val sublabel: String,
    val state: SlotState = SlotState.NEUTRAL
)

/** Uma linha de endereco em ordem imutavel (label="Emb" em cima, label="Dest" embaixo). */
data class AddressSlot(
    val label: String,
    val text: String,
    val state: SlotState = SlotState.NEUTRAL,
    val explicitBlocked: Boolean = false
)

/** Alerta especial dedicado da Faixa 5 (nunca compete com a grade nem expulsa enderecos). */
data class AlertSlot(
    val text: String,
    val state: SlotState = SlotState.INFO,
    val glyph: String? = null
)

/**
 * Dados 100% estruturados para a Grade Fixa Previsivel:
 *
 *  - Hero Esq = Preco (`priceText`, `priceState`, `priceMeta`)
 *  - Hero Dir = Ganho/h (`hourlyText`, `hourlyState`, `hourlyMeta`)
 *  - Grade Fixa 4 Colunas (ordem IMUTAVEL):
 *      Col 0 = R$/km (`pricePerKmSlot`)
 *      Col 1 = Total / Paradas (`totalDistanceSlot`)
 *      Col 2 = Embarque km (`pickupDistanceSlot`)
 *      Col 3 = Nota ★ (`ratingSlot`)
 *  - Faixa 5 condicional = Alerta especial dedicado (`alert` / `alerts`)
 *  - Faixa 6 imutavel = `pickup` SEMPRE em cima, `dropoff` SEMPRE embaixo
 *  - Compacto = `compactExtraReason` (1 linha so quando ha problema fora da grade)
 */
data class StructuredRideData(
    val priceText: String?,
    val priceState: SlotState = SlotState.NEUTRAL,
    val priceMeta: String? = null,
    val hourlyText: String?,
    val hourlyState: SlotState = SlotState.NEUTRAL,
    val hourlyMeta: String? = null,
    val pricePerKmSlot: MetricSlot,
    val totalDistanceSlot: MetricSlot,
    val pickupDistanceSlot: MetricSlot,
    val ratingSlot: MetricSlot,
    val alert: AlertSlot? = null,
    val alerts: List<AlertSlot> = listOfNotNull(alert),
    val pickup: AddressSlot? = null,
    val dropoff: AddressSlot? = null,
    val compactExtraReason: AlertSlot? = null
) {
    /** As 4 celulas na ordem fixa absoluta (0=R$/km, 1=Total/Paradas, 2=Emb km, 3=Nota). */
    val gridSlots: List<MetricSlot>
        get() = listOf(pricePerKmSlot, totalDistanceSlot, pickupDistanceSlot, ratingSlot)
}

/**
 * Modelo estruturado do card de notificacao profissional:
 *
 *  ▌ (✕) [99] Fora dos critérios                    [RECUSANDO]   (✓)
 *  ▌ R$ 6,60                                      ✕ R$ 23,47/h líq.
 *  ▌ mín R$ 7,00                                             mín 40
 *  ▌ [ ✕ 1,25/km |  5,3 km  | ✕ 2,4 km   | ✓ ★ 4,93 ]
 *  ▌ [  mín 1,30 |  Total   | Emb máx 2,0|   Nota   ]
 *  ▌ ⛽ R$ 0,73 de gasolina                        💰 Lucro R$ 5,87
 *  ▌ ───────────────────────────────────────────────────────────────
 *  ▌ [Alerta especial opcional — Rota/Trânsito/Risco/Bloqueio/Zona]
 *  ▌ ✓ Emb:  Rua João Silva, 150
 *  ▌ ✕ Dest: Avenida Itaóca (1,1 km fora da área)
 *  ▔▔▔▔▔▔▔▔▔▔▔▔▔ (barra de tempo restante)
 */
data class RideCardModel(
    val decision: Decision,
    val appSource: String? = null,
    val title: String,
    val statusLabel: String = "",
    val priceText: String? = null,
    val hourlyText: String? = null,
    val secondaryMetrics: List<String> = emptyList(),
    val fuelText: String? = null,
    val profitText: String? = null,
    val profitPositive: Boolean = true,
    val checklist: String = "",
    // Cor da zona de destino (pintura por zona); null = cor normal da decisao
    val zoneColorHex: String? = null,
    val autoHideMs: Long = 5000L,
    // true quando a corrida fica tocando para o motorista decidir: card fica na tela enquanto a oferta durar
    val stickyWhileOfferVisible: Boolean = false,
    // Botao discreto grudado embaixo do card (ex.: "Aceitar se tocar de novo"); null = sem botao
    val quickActionLabel: String? = null,
    // true enquanto o microfone offline esta aberto ouvindo "Aceitar" / "Recusar": exibe icone discreto no topo
    val voiceListening: Boolean = false,
    // Ancora adaptativa conforme a posicao do botao X da 99/Uber
    val anchorMode: CardLayoutMetrics.AnchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X,
    // true enquanto esta no estado cinza pre-rota ("CONFERINDO...")
    val isCheckingRoute: Boolean = false,
    // Nome e cor da regiao de destino (usado na variacao O1 de Trajeto Real Pior e no rodape Z3 de Local Incerto)
    val destinationZoneName: String? = null,
    val destinationZoneColorHex: String? = null,
    // Texto curto da tarja superior O1 (ex.: "TRAJETO PIOR · 4,4 km reais (99: 1,8)"); null = sem tarja O1
    val worseRouteBannerText: String? = null,
    // Dados estruturados da Grade Fixa Previsivel (null = fallback legado p/ avisos simples)
    val structured: StructuredRideData? = null
)
