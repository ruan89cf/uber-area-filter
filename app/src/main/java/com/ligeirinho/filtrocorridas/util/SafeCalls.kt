package com.ligeirinho.filtrocorridas.util

import android.content.Context
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Igual ao runCatching, mas deixa passar o cancelamento da corrotina (tela fechada, servico parado).
 * O runCatching comum "engole" o cancelamento e o codigo segue como se fosse um erro qualquer
 * (ex.: mostra "Sem conexao" numa tela que ja fechou). Use em volta de chamadas suspend.
 */
inline fun <T> suspendRunCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}

/** Registro do app (o mesmo arquivo que o servico usa): falhas que antes sumiam sem deixar rastro. */
object AppLog {
    private val lastAt = ConcurrentHashMap<String, Long>()

    /** Uma linha no formato do registro: "[HH:mm:ss] mensagem". */
    fun line(msg: String, context: Context? = null) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        ConfigRepository.appendLog("[$time] $msg", context)
    }

    /**
     * Falha resumida: so o tipo do erro e onde aconteceu no nosso codigo. Nunca a mensagem do erro,
     * que pode trazer endereco, nome ou resposta do servidor (privacidade do registro).
     */
    fun brief(e: Throwable): String {
        val frame = e.stackTrace.firstOrNull { it.className.startsWith("com.ligeirinho.") }
            ?: e.stackTrace.firstOrNull {
                val c = it.className
                !c.startsWith("java.") && !c.startsWith("javax.") &&
                    !c.startsWith("kotlin.") && !c.startsWith("kotlinx.") &&
                    !c.startsWith("android.") && !c.startsWith("androidx.") &&
                    !c.startsWith("dalvik.") && !c.startsWith("com.android.")
            }
        return e.javaClass.simpleName + (frame?.let { " em $it" } ?: "")
    }

    /**
     * Registra "⚠ [o que falhou]: tipo em lugar". A mesma [key] so entra de novo depois de [everyMs]
     * (uma falha que se repete a cada leitura nao enche o registro).
     */
    fun failure(key: String, what: String, e: Throwable, context: Context? = null, everyMs: Long = 60_000L) {
        if (allow(key, everyMs)) line("⚠ $what: ${brief(e)}", context)
    }

    /** Linha que nao se repete: a mesma [key] so entra de novo depois de [everyMs]. */
    fun throttled(key: String, msg: String, context: Context? = null, everyMs: Long = 60_000L) {
        if (allow(key, everyMs)) line(msg, context)
    }

    private fun allow(key: String, everyMs: Long): Boolean {
        val now = System.currentTimeMillis()
        val prev = lastAt[key]
        if (prev != null && now - prev < everyMs) return false
        lastAt[key] = now
        return true
    }
}

/** Atalho: `runCatching { ... }.logFailure("chave", "o que falhou")`. Devolve o mesmo Result. */
fun <T> Result<T>.logFailure(key: String, what: String, context: Context? = null, everyMs: Long = 60_000L): Result<T> {
    exceptionOrNull()?.let { if (it !is CancellationException) AppLog.failure(key, what, it, context, everyMs) }
    return this
}
