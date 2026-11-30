package com.ligeirinho.filtrocorridas.service

import android.content.Context
import android.os.PowerManager
import com.ligeirinho.filtrocorridas.engine.DriverFix
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import kotlinx.coroutines.launch
import java.util.Locale
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import com.ligeirinho.filtrocorridas.util.logFailure
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService.CrashLogHandler

// Parte do UberAccessibilityService (funcoes de extensao: mesmo comportamento, so em outro arquivo).

/** A cada 10 min: bateria, leituras, tempo medio de OCR, ofertas e corridas abertas (para achar gargalos). */
internal fun UberAccessibilityService.maybeLogStatus(now: Long, config: FilterConfig, monitored: Boolean) {
    if (statLastAt == 0L) { statLastAt = now; return }
    if (now - statLastAt < 10 * 60_000L) return
    val bm = getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
    val pct = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
    val charging = bm?.isCharging ?: false
    val avgOcr = if (statFrames > 0) statOcrMsTotal / statFrames else 0
    val rt = Runtime.getRuntime()
    val memMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
    // Celular no suporte, no sol: o Android segura o processador e a leitura fica lenta
    val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
    val heat = when (pm?.currentThermalStatus) {
        android.os.PowerManager.THERMAL_STATUS_NONE -> "normal"
        android.os.PowerManager.THERMAL_STATUS_LIGHT -> "morno"
        android.os.PowerManager.THERMAL_STATUS_MODERATE -> "QUENTE"
        android.os.PowerManager.THERMAL_STATUS_SEVERE -> "MUITO QUENTE"
        android.os.PowerManager.THERMAL_STATUS_CRITICAL,
        android.os.PowerManager.THERMAL_STATUS_EMERGENCY,
        android.os.PowerManager.THERMAL_STATUS_SHUTDOWN -> "CRÍTICO"
        null -> "?"
        else -> "CRÍTICO"
    }
    val screenOn = pm?.isInteractive ?: true
    log(
        "[STATUS] ${(now - statLastAt) / 60000} min: leituras=$statFrames (OCR médio ${avgOcr}ms) • ofertas avaliadas=$statOffers • " +
            "telas sem oferta=$statUnmatched • bateria=$pct%${if (charging) " carregando" else ""} • calor=$heat • " +
            "tela=${if (screenOn) "ligada" else "DESLIGADA"} • memória=${memMb}MB • " +
            "estado=${config.runState} • app motorista na frente=$monitored • corrida aberta=${ledger.hasOpenRide()}"
    )
    statFrames = 0; statOcrMsTotal = 0L; statOffers = 0; statUnmatched = 0; statLastAt = now
}

/** Travamento: grava a pilha no log antes do Android encerrar o app. */
internal fun UberAccessibilityService.installCrashLogger() {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    if (previous is CrashLogHandler) return
    Thread.setDefaultUncaughtExceptionHandler(CrashLogHandler(previous) { t, e ->
        runCatching {
            log("💥 TRAVAMENTO na thread '${t.name}': ${e.javaClass.simpleName}: ${e.message}\n" +
                e.stackTraceToString().lines().take(25).joinToString("\n"))
        }
    })
}

internal fun UberAccessibilityService.exitReasonLabel(reason: Int): String = when (reason) {
    android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "o próprio app encerrou (botão OFF / fim da contagem)"
    android.app.ApplicationExitInfo.REASON_SIGNALED -> "encerrado pelo sistema (sinal)"
    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "Android fechou por FALTA DE MEMÓRIA"
    android.app.ApplicationExitInfo.REASON_CRASH -> "TRAVOU (erro no app)"
    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "TRAVOU (erro nativo)"
    android.app.ApplicationExitInfo.REASON_ANR -> "TRAVOU (app sem responder)"
    android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "falhou ao iniciar"
    android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "uma permissão foi mudada"
    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android fechou por uso excessivo de bateria/processador"
    android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "fechado por pedido (forçar parada, limpar recentes ou atualização)"
    android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "você parou o app"
    android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "um serviço do qual o app depende parou"
    android.app.ApplicationExitInfo.REASON_OTHER -> "outro motivo do sistema"
    16 -> "atualização do app"
    15 -> "mudança no pacote do app"
    14 -> "congelado pelo sistema"
    else -> "motivo $reason"
}

/**
 * Medicao da rota (passarela): anota a posicao do motorista (GPS) e o ponto do embarque/destino no mapa,
 * junto com o km/min que a 99/Uber mostrou. Fica so no registro do celular; depois comparamos com a
 * rota de moto real. Roda em paralelo: nao atrasa a decisao nem o toque.
 */
internal fun UberAccessibilityService.logRouteSample(parsed: ParsedRideOffer, config: FilterConfig, evalFix: DriverFix?, decision: String) {
    val inRide = dualCoordinator.primaryRide != null || System.currentTimeMillis() - lastActiveRideScreenAt <= 90_000L
    val fix = evalFix ?: runCatching { DriverLocationProvider.current(applicationContext) }.logFailure("gps", "Ler a posição do celular").getOrNull()
    serviceScope.launch {
        fun pt(p: Pair<Double, Double>?) = p?.let { String.format(Locale.US, "%.5f,%.5f", it.first, it.second) } ?: "?"
        fun num(v: Double?, f: String) = v?.let { String.format(Locale.US, f, it) } ?: "?"
        val pick = parsed.pickupAddress?.let { a -> suspendRunCatching { evaluator.pointOf(a, config) }.logFailure("motor:ponto", "Achar endereço da oferta no mapa").getOrNull() }
        val drop = parsed.dropoffAddress?.let { a -> suspendRunCatching { evaluator.pointOf(a, config) }.logFailure("motor:ponto", "Achar endereço da oferta no mapa").getOrNull() }
        val me = fix?.let { String.format(Locale.US, "%.5f,%.5f ±%.0fm %ds", it.lat, it.lng, it.accuracyMeters, it.ageMs / 1000) } ?: "?"
        log(
            "[ROTA] ${parsed.appSource} | eu=$me | emb=${pt(pick)} ${num(parsed.pickupDistanceKm, "%.2f")}km " +
                "${num(parsed.pickupMinutes, "%.0f")}min | dest=${pt(drop)} ${num(parsed.dropoffDistanceKm, "%.2f")}km " +
                "${num(parsed.dropoffMinutes, "%.0f")}min | emCorrida=$inRide | decisao=$decision | " +
                "Emb=${parsed.pickupAddress.orEmpty().take(60)} | Dest=${parsed.dropoffAddress.orEmpty().take(60)}"
        )
    }
}
