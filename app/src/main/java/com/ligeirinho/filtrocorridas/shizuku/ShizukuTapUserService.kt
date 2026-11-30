package com.ligeirinho.filtrocorridas.shizuku

import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Servico executado dentro do processo privilegiado (shell UID 2000) do Shizuku.
 * Executa `input tap` em nivel de sistema sem a marcacao de Acessibilidade.
 */
class ShizukuTapUserService : IShizukuTapService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun tap(x: Int, y: Int): Boolean {
        if (x !in 0..10000 || y !in 0..10000) return false
        return try {
            val proc = ProcessBuilder("/system/bin/input", "tap", x.toString(), y.toString())
                .redirectErrorStream(true)
                .redirectOutput(java.io.File("/dev/null"))
                .start()
            val finished = proc.waitFor(1500L, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                false
            } else {
                proc.exitValue() == 0
            }
        } catch (_: Throwable) {
            false
        }
    }
}
