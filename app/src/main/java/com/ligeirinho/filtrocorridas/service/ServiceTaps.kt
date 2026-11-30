package com.ligeirinho.filtrocorridas.service

import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ligeirinho.filtrocorridas.adb.StandaloneAdbBridge
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.shizuku.ShizukuTapBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.random.Random
import com.ligeirinho.filtrocorridas.util.logFailure
import android.accessibilityservice.AccessibilityService.GestureResultCallback

// Parte do UberAccessibilityService (funcoes de extensao: mesmo comportamento, so em outro arquivo).

internal suspend fun UberAccessibilityService.executeSurgicalReject(
    parsed: ParsedRideOffer,
    config: FilterConfig,
    appTag: String,
    now: Long
) {
    dualCoordinator.forgetCandidateOffer(parsed.appSource)
    lastActionAt = now
    lastActionAtByApp[parsed.appSource] = now
    if (config.humanDelayEnabled) {
        delay(Random.nextLong(240L, 420L))
    } else if (parsed.appSource == "UBER") {
        // Aguarda 240ms para o BottomSheet da Uber terminar a animacao de subida antes do input tap
        delay(240L)
    }
    if (!isOfferAppStillSafeToTap(config, parsed.appSource, parsed.rejectTapPoint)) {
        log("Auto-recusa $appTag cancelada: janela mudou durante o atraso (protecao contra toque errado)")
        return
    }
    val attempts = if (parsed.fingerprint == lastRejectOfferFingerprint &&
        now - lastRejectOfferAt < 10_000L
    ) {
        lastRejectOfferAttempts + 1
    } else {
        lastRejectOfferFingerprint = parsed.fingerprint
        1
    }
    lastRejectOfferAttempts = attempts
    lastRejectOfferAt = now
    if (parsed.appSource == "UBER" && attempts > 2) {
        return
    }
    if (parsed.appSource != "UBER" && attempts > 3) {
        return
    }
    val (clicked, tappedPt) = performSinglePrecisionReject(parsed, attempt = attempts)
    val targets = parsed.rejectTapTargets.ifEmpty { listOfNotNull(parsed.rejectTapPoint) }
    val pt = tappedPt ?: (if (targets.isNotEmpty()) targets[(attempts - 1) % targets.size] else parsed.rejectTapPoint)
    log("Auto-recusa cirurgica $appTag #$attempts disparada em (${pt?.first?.toInt()}x${pt?.second?.toInt()}, alvos=${targets.size}, sucesso=$clicked)")
}

internal fun UberAccessibilityService.isOfferAppStillSafeToTap(
    config: FilterConfig,
    appSource: String,
    rejectTapPoint: Pair<Float, Float>? = null
): Boolean {
    val state = resolveVisibleDriverState(config, applyAntiOscillationHold = true)
    val ownPkg = packageName.lowercase()
    val rootPkg = rootInActiveWindow?.packageName?.toString()?.lowercase().orEmpty()
    val now = System.currentTimeMillis()
    return when (appSource) {
        "UBER" -> {
            val uBounds = state.uberWindowBounds
            val hasFloatingUberWindow = uBounds != null &&
                parsedRejectContains(uBounds, rejectTapPoint)
            if ((rootPkg == ownPkg || state.resolvedPkg == ownPkg) && !hasFloatingUberWindow) {
                false
            } else {
                config.uberModuleEnabled && (
                    state.preferredAppSource == "UBER" ||
                        hasFloatingUberWindow ||
                        (now - lastUberOfferSeenAt <= 2500L && state.resolvedPkg != ownPkg)
                    )
            }
        }
        "99" -> {
            if (rootPkg == ownPkg || state.resolvedPkg == ownPkg) {
                false
            } else {
                config.nineNineModuleEnabled && (
                    state.preferredAppSource == "99" ||
                        (!state.hasFullscreenNonDriverApp && state.preferredAppSource != "UBER" && state.uberWindowBounds == null)
                    )
            }
        }
        else -> rootPkg != ownPkg && state.resolvedPkg != ownPkg && state.isMonitored
    }
}

/**
 * Dispara APENAS 1 toque cirurgico por captura de tela no botao X.
 * Na 99 prioriza ACTION_CLICK no no nativo; na Uber prioriza toque via Shizuku (`input tap`)
 * se disponivel, com fallback para gesto estatico e ACTION_CLICK.
 */
internal suspend fun UberAccessibilityService.performSinglePrecisionReject(parsed: ParsedRideOffer, attempt: Int = 1): Pair<Boolean, Pair<Float, Float>?> {
    val targets = parsed.rejectTapTargets.ifEmpty { listOfNotNull(parsed.rejectTapPoint) }
    val target = if (targets.isNotEmpty()) targets[(attempt - 1) % targets.size] else null

    if (!parsed.appSource.equals("UBER", ignoreCase = true)) {
        // Da 3a tentativa em diante: toque de dedo (gesto) com leve deslocamento dentro do X.
        if (attempt >= 3 && target != null) {
            val shift = if (attempt % 2 == 0) -18f else 14f
            val tx = target.first + shift
            val ty = target.second + shift / 2f
            clearHeadsUpOver(tx, ty)
            return dispatchTap(tx, ty) to (tx to ty)
        }
        parsed.rejectNode?.let { n ->
            if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true to target
            }
        }
        if (target != null) {
            clearHeadsUpOver(target.first, target.second)
            return dispatchTap(target.first, target.second) to target
        }
        return false to null
    }

    if (attempt >= 2 && parsed.rejectNode != null &&
        !ShizukuTapBridge.hasPermission() &&
        !withContext(Dispatchers.IO) { StandaloneAdbBridge.isDaemonAlive(applicationContext) }
    ) {
        val nodeClicked = runCatching {
            parsed.rejectNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }.logFailure("acao:recusar", "Tocar em Recusar pelo botão da tela").getOrDefault(false)
        if (nodeClicked) return true to null
    }
    if (target != null) {
        clearHeadsUpOver(target.first, target.second)
        return performUberTap(target.first, target.second) to target
    }
    parsed.rejectNode?.let { n ->
        val rect = Rect()
        n.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            val pt = rect.exactCenterX() to rect.exactCenterY()
            clearHeadsUpOver(pt.first, pt.second)
            return performUberTap(pt.first, pt.second) to pt
        }
    }
    return false to null
}

internal suspend fun UberAccessibilityService.performAcceptForOffer(parsed: ParsedRideOffer): Boolean {
    if (parsed.appSource.equals("UBER", ignoreCase = true)) {
        parsed.acceptTapPoint?.let { (x, y) ->
            return performUberTap(x, y)
        }
        parsed.acceptNode?.let { n ->
            val rect = Rect()
            n.getBoundsInScreen(rect)
            if (!rect.isEmpty) {
                return performUberTap(rect.exactCenterX(), rect.exactCenterY())
            }
        }
        return false
    }
    return performNodeOrTap(parsed.acceptNode, parsed.acceptTapPoint)
}

internal suspend fun UberAccessibilityService.performUberTap(x: Float, y: Float): Boolean {
    overlayManager.markAutomatedTapInProgress(950L)
    val standaloneOk = withContext(Dispatchers.IO) {
        StandaloneAdbBridge.tryTap(applicationContext, x, y)
    }
    if (standaloneOk) {
        log("✔ Toque Independente (ADB) entregue em (${x.toInt()}x${y.toInt()})")
        return true
    }
    if (ShizukuTapBridge.hasPermission()) {
        val tapped = withContext(Dispatchers.IO) {
            ShizukuTapBridge.tryTap(applicationContext, x, y)
        }
        if (tapped) {
            log("✔ Toque via Shizuku entregue em (${x.toInt()}x${y.toInt()})")
            return true
        }
    }
    return dispatchTap(x, y)
}

internal fun UberAccessibilityService.performNodeOrTap(
    node: AccessibilityNodeInfo?,
    tapPoint: Pair<Float, Float>?
): Boolean {
    node?.let { n ->
        if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        val rect = Rect()
        n.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            return dispatchTap(rect.exactCenterX(), rect.exactCenterY())
        }
    }
    tapPoint?.let { (x, y) ->
        return dispatchTap(x, y)
    }
    return false
}

/**
 * Notificacao do Android (heads-up) por cima do ponto do toque: o toque caia nela e nao na 99
 * (18/11 19:09 e 19:38: recusa precisou de 3 a 5 toques). Arrasta a notificacao para cima antes de tocar.
 */
internal suspend fun UberAccessibilityService.clearHeadsUpOver(x: Float, y: Float): Boolean {
    val wins = runCatching { windows }.getOrNull() ?: return false
    val r = Rect()
    for (w in wins) {
        if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
        w.getBoundsInScreen(r)
        // a barra de status (ate ~130 px) nao conta; a notificacao e bem mais alta
        if (r.height() < 150 || !r.contains(x.toInt(), y.toInt())) continue
        val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull().orEmpty().lowercase()
        if (!pkg.contains("systemui")) continue
        val cx = r.exactCenterX()
        val path = Path().apply {
            moveTo(cx, r.exactCenterY())
            lineTo(cx, (r.top - 20).coerceAtLeast(1).toFloat())
        }
        overlayManager.markAutomatedTapInProgress(950L)
        val ok = dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, 180L)).build(),
            null,
            null
        )
        log("[RECUSA] Notificação do Android cobrindo o toque (${r.left},${r.top}-${r.right},${r.bottom}): arrastei para cima antes de tocar (ok=$ok)")
        delay(380L)
        return ok
    }
    return false
}

internal fun UberAccessibilityService.dispatchTap(x: Float, y: Float): Boolean {
    overlayManager.markAutomatedTapInProgress(950L)
    // Toque 100% estatico (ponto unico sem lineTo) para compatibilidade com Jetpack Compose
    val path = Path().apply {
        moveTo(x, y)
    }
    val gesture = GestureDescription.Builder()
        .addStroke(GestureDescription.StrokeDescription(path, 0L, 100L))
        .build()
    val callback = object : GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
            log("✔ Toque entregue em (${x.toInt()}x${y.toInt()})")
        }

        override fun onCancelled(gestureDescription: GestureDescription?) {
            log("⚠️ Gesto cancelado pelo Android em (${x.toInt()}x${y.toInt()})")
        }
    }
    return dispatchGesture(gesture, callback, null)
}
