package com.ligeirinho.filtrocorridas.driver

import android.graphics.Bitmap
import com.google.mlkit.vision.text.Text
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig

/**
 * Arquitetura Modular de Captura por Aplicativo:
 * - Modulo 1: NineNineCaptureModule (99 Motorista)
 * - Modulo 2: UberCaptureModule (Uber Driver — suporta card em 1o plano, janela flutuante sobreposta e corridas com Paradas)
 * - Extensivel para futuros modulos (ex: iFood Entregador, Indrive, Lalamove)
 */
enum class CaptureMode(val label: String) {
    SINGLE_99("99_EXCLUSIVO"),
    SINGLE_UBER("UBER_EXCLUSIVO"),
    DUAL("DUPLO_SIMULTANEO"),
    NONE("DESATIVADO");

    companion object {
        fun from(config: FilterConfig): CaptureMode = when {
            config.nineNineModuleEnabled && config.uberModuleEnabled -> DUAL
            config.nineNineModuleEnabled -> SINGLE_99
            config.uberModuleEnabled -> SINGLE_UBER
            else -> NONE
        }
    }
}

interface DriverCaptureModule {
    val moduleId: String
    fun isEnabled(config: FilterConfig): Boolean
    fun tryParseScreen(
        visionText: Text,
        bitmap: Bitmap?,
        screenWidth: Int,
        screenHeight: Int,
        config: FilterConfig
    ): ParsedRideOffer?
}
