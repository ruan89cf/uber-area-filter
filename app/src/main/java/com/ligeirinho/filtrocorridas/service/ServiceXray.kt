package com.ligeirinho.filtrocorridas.service

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import com.google.mlkit.vision.text.Text
import kotlinx.coroutines.isActive

// Parte do UberAccessibilityService (funcoes de extensao: mesmo comportamento, so em outro arquivo).

internal fun UberAccessibilityService.buildWindowsXraySummary(): String {
    val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
    val rect = Rect()
    val list = try {
        windows?.sortedByDescending { it.layer }.orEmpty()
    } catch (_: Exception) {
        emptyList()
    }
    if (list.isEmpty()) return "janelas=0"
    return list.mapIndexedNotNull { idx, win ->
        win.getBoundsInScreen(rect)
        if (rect.height() < 40) return@mapIndexedNotNull null
        val pkg = win.root?.packageName?.toString()?.lowercase() ?: "(root-null)"
        val typeStr = when (win.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> "APP"
            AccessibilityWindowInfo.TYPE_SYSTEM -> "SYS"
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "A11Y"
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "IME"
            else -> "T${win.type}"
        }
        val pctH = ((rect.height() * 100f) / screenH).toInt()
        val flags = buildString {
            if (win.isActive) append("A")
            if (win.isFocused) append("F")
        }
        val title = win.title?.toString()?.trim()?.take(20)?.let { if (it.isNotEmpty()) " '$it'" else "" } ?: ""
        "#$idx $typeStr $pkg L=${win.layer} $flags [${rect.left},${rect.top}-${rect.right},${rect.bottom}](${pctH}%H)$title"
    }.take(8).joinToString(" | ").ifEmpty { "janelas-pequenas" }
}

internal fun UberAccessibilityService.buildOcrXrayLines(visionText: Text, screenHeight: Int): String {
    val h = screenHeight.coerceAtLeast(1)
    val sorted = visionText.textBlocks
        .flatMap { it.lines }
        .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
    return sorted.mapNotNull { line ->
        val raw = line.text.trim().replace("\n", " ")
        if (raw.isEmpty() || raw.contains("✔") || raw.contains("✘")) return@mapNotNull null
        val box = line.boundingBox
        if (box != null) {
            val pctY = ((box.centerY() * 100f) / h).toInt().coerceIn(0, 100)
            "@Y$pctY%[${box.top}..${box.bottom}]:\"$raw\""
        } else {
            "@Y?:\"$raw\""
        }
    }.take(45).joinToString(" | ") // 45: nomes do mapa nao empurram o card para fora do log
}
