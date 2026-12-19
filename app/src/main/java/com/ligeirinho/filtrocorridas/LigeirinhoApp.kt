package com.ligeirinho.filtrocorridas

import android.app.Application
import android.content.Context
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.util.AppLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Inicializacao global do processo: registra travamentos fatais de qualquer tela ou servico
 * diretamente no disco (sincrono) antes do encerramento do processo pelo Android.
 */
class LigeirinhoApp : Application() {

    override fun onCreate() {
        super.onCreate()
        installGlobalCrashLogger(this)
        com.ligeirinho.filtrocorridas.push.PushRegistrar.ensureNotificationChannel(this)
    }

    companion object {
        private class GlobalCrashHandler(
            private val appCtx: Context,
            private val next: Thread.UncaughtExceptionHandler?
        ) : Thread.UncaughtExceptionHandler {
            override fun uncaughtException(t: Thread, e: Throwable) {
                runCatching {
                    val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    val frames = e.stackTrace.take(25).joinToString("\n") {
                        "  at ${it.className}.${it.methodName}(${it.fileName ?: "?"}:${it.lineNumber})"
                    }
                    ConfigRepository.appendLogSync(
                        "[$time] 💥 TRAVAMENTO na thread '${t.name}': ${AppLog.brief(e)}\n$frames",
                        appCtx
                    )
                }
                next?.uncaughtException(t, e)
            }
        }

        fun installGlobalCrashLogger(context: Context) {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            if (prev is GlobalCrashHandler) return
            Thread.setDefaultUncaughtExceptionHandler(GlobalCrashHandler(context.applicationContext, prev))
        }
    }
}
