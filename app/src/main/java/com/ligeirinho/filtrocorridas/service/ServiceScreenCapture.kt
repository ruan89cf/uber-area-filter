package com.ligeirinho.filtrocorridas.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import android.graphics.Rect
import android.util.Log
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import com.ligeirinho.filtrocorridas.util.AppLog
import androidx.core.graphics.toColorInt
import androidx.core.graphics.createBitmap
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService.Companion.TAG
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR

// Parte do UberAccessibilityService (funcoes de extensao: mesmo comportamento, so em outro arquivo).

internal fun UberAccessibilityService.encodeRideScreenshotJpeg(bitmap: Bitmap): ByteArray? {
    return try {
        ByteArrayOutputStream().use { baos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 78, baos)
            baos.toByteArray()
        }
    } catch (e: Exception) {
        AppLog.failure("print:jpeg", "Comprimir a foto da oferta", e, everyMs = 10 * 60_000L)
        null
    }
}

/**
 * Junta o card do filtro (em cima) com a foto da oferta (embaixo) no MESMO arquivo da foto,
 * para comparar o que o app decidiu com o que a 99/Uber mostrou.
 */
internal fun UberAccessibilityService.composeShotWithCard(path: String, card: Bitmap, caption: String) {
    synchronized(composeShotLock) {
        var shot: Bitmap? = null
        var out: Bitmap? = null
        try {
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            shot = BitmapFactory.decodeFile(path, opts) ?: return
            val w = shot.width
            val pad = (w * 0.03f).toInt()
            val cardW = w - pad * 2
            val cardScale = cardW.toFloat() / card.width.coerceAtLeast(1)
            val cardH = (card.height * cardScale).toInt().coerceAtLeast(1)
            val capH = (w * 0.07f).toInt()
            out = createBitmap(w, pad + capH + cardH + pad + shot.height)
            val canvas = Canvas(out)
            canvas.drawColor("#101010".toColorInt())
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = "#CCFFFFFF".toColorInt()
                textSize = capH * 0.55f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            canvas.drawText(caption, pad.toFloat(), pad + capH * 0.7f, textPaint)
            canvas.drawBitmap(card, null, Rect(pad, pad + capH, pad + cardW, pad + capH + cardH), Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.drawBitmap(shot, 0f, (pad + capH + cardH + pad).toFloat(), null)
            FileOutputStream(path).use { out.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        } catch (e: Throwable) {
            log("⚠ Foto com o card: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            if (shot != null && !shot.isRecycled) shot.recycle()
            if (out != null && !out.isRecycled) out.recycle()
            if (!card.isRecycled) card.recycle()
        }
    }
}

internal suspend fun UberAccessibilityService.captureScreenBitmap(): Bitmap? = suspendCancellableCoroutine { cont ->
    try {
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            screenshotExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val hwBuffer = screenshot.hardwareBuffer
                    var hwBitmap: Bitmap? = null
                    try {
                        val colorSpace = screenshot.colorSpace
                        hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                        val softBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                        lastScreenshotAtMs = System.currentTimeMillis()
                        lastScreenshotErrorCode = 0
                        if (cont.isActive) {
                            cont.resume(softBitmap)
                        } else if (softBitmap != null && !softBitmap.isRecycled) {
                            softBitmap.recycle()
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Falha ao converter screenshot", e)
                        if (cont.isActive) cont.resume(null)
                    } finally {
                        if (hwBitmap != null && !hwBitmap.isRecycled) hwBitmap.recycle()
                        runCatching { hwBuffer.close() }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    lastScreenshotErrorCode = errorCode
                    // 3 = pedido rapido demais (normal no ciclo); os outros dizem por que a leitura parou
                    if (errorCode != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        AppLog.throttled("print:falha:$errorCode", "⚠ Captura de tela recusada pelo Android (código $errorCode${screenshotErrorName(errorCode)})", everyMs = 10 * 60_000L)
                    }
                    if (cont.isActive) cont.resume(null)
                }
            }
        )
    } catch (e: Exception) {
        AppLog.failure("print:pedir", "Pedir a captura de tela", e, everyMs = 10 * 60_000L)
        if (cont.isActive) cont.resume(null)
    }
}

internal fun UberAccessibilityService.screenshotErrorName(code: Int): String = when (code) {
    ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> ": erro interno"
    ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> ": sem acesso de Acessibilidade"
    ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> ": tela inválida"
    ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> ": janela inválida"
    ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> ": app protegido contra print"
    else -> ""
}

internal suspend fun UberAccessibilityService.recognizeText(bitmap: Bitmap): Text? =
    kotlinx.coroutines.withTimeoutOrNull(4_000L) {
        suspendCancellableCoroutine { cont ->
            val image = InputImage.fromBitmap(bitmap, 0)
            textRecognizer.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
                .addOnCanceledListener {
                    if (cont.isActive) cont.resume(null)
                }
        }
    }
