package com.ligeirinho.filtrocorridas.engine

import android.view.accessibility.AccessibilityNodeInfo

data class ParsedRideOffer(
    val isRideOffer: Boolean,
    val isContinuePrompt: Boolean,
    val isRatingScreen: Boolean,
    val ratingPassengerName: String?,
    val isInActiveRide: Boolean,
    val hasRiskAreaBadge: Boolean,
    val allTexts: List<String>,
    val pickupAddress: String?,
    val dropoffAddress: String?,
    val ridePrice: Double?,
    val pickupDistanceKm: Double?,
    val dropoffDistanceKm: Double?,
    val totalDistanceKm: Double?,
    val pricePerKm: Double?,
    val hourlyRate: Double?,
    val passengerRating: Double?,
    val isNewPassenger: Boolean,
    val addressCandidates: List<String>,
    val rejectNode: AccessibilityNodeInfo?,
    val rejectTapPoint: Pair<Float, Float>?,
    val secondaryRejectTapPoint: Pair<Float, Float>?,
    val rejectTapTargets: List<Pair<Float, Float>>,
    val hasNaoAfetaTaPill: Boolean,
    val acceptNode: AccessibilityNodeInfo?,
    val acceptTapPoint: Pair<Float, Float>?,
    val continueNode: AccessibilityNodeInfo?,
    val continueTapPoint: Pair<Float, Float>?,
    val fingerprint: String,
    val appSource: String = "99",
    val hasMultipleStops: Boolean = false,
    val stopsCount: Int = 0,
    val isCancelledScreen: Boolean = false,
    val isIdleHomeScreen: Boolean = false,
    /** Quando o preco nao foi lido: R$/hora do card x minutos estimados (so para o painel de Ganhos). */
    val estimatedPrice: Double? = null,
    /** Minutos lidos nos trechos do card ("6 min (2,7 km)"), sem correcao. */
    val pickupMinutes: Double? = null,
    val dropoffMinutes: Double? = null,
    /** Corrida "Negocia" da 99: o passageiro propos o valor e o motorista pode pedir mais. */
    val isNegotiable: Boolean = false,
    /** Valores sugeridos pela 99 para a contraproposta (ex: R$22,19 / R$23,24 / R$24,30). */
    val counterOfferPrices: List<Double> = emptyList(),
    /** Onde fica o lapis da Negocia (4o botao da fileira de valores sugeridos). */
    val counterOfferPencilTap: Pair<Float, Float>? = null,
    /** Tela "Sua oferta" (lapis da Negocia aberto, teclado na tela). */
    val isCounterOfferEditor: Boolean = false,
    /** Valor que aparece no campo da tela "Sua oferta" (pode ser so a dica cinza com o valor do passageiro). */
    val editorValue: Double? = null,
    val editorPlusTap: Pair<Float, Float>? = null,
    val editorConfirmTap: Pair<Float, Float>? = null,
    /** R$/km impresso diretamente no card da 99 (ex.: "R$1,69/km") para conferencia cruzada de leitura OCR (C.3). */
    val cardPricePerKm: Double? = null,
    /** Textos do topo da tela (< 30% altura: ex. endereco do embarque/destino na barra da navegacao da 99). */
    val stageHeaderTexts: List<String> = emptyList()
)
