package com.ligeirinho.filtrocorridas.adb

import java.io.InputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Daemon leve executado dentro do proprio APK via `app_process` no usuario `shell` (UID 2000).
 * Escuta em loopback local `127.0.0.1:47831` protegido por token secreto aleatorio (evita bloqueio
 * SELinux de `unix_stream_socket connectto` no Android 15 e funciona normalmente no 4G/5G).
 */
object StandaloneTapDaemon {

    const val DEFAULT_PORT = 47831
    private const val MAX_LINE_BYTES = 256
    private const val TAP_TIMEOUT_MS = 1500L

    private fun readBoundedLine(input: InputStream): String? {
        val buf = ByteArray(MAX_LINE_BYTES)
        var len = 0
        while (len < MAX_LINE_BYTES) {
            val b = input.read()
            if (b == -1) return if (len == 0) null else String(buf, 0, len, Charsets.UTF_8)
            if (b == '\n'.code) break
            if (b != '\r'.code) buf[len++] = b.toByte()
        }
        return String(buf, 0, len, Charsets.UTF_8)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val port = args.getOrNull(0)?.toIntOrNull() ?: DEFAULT_PORT
        val token = args.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return
        val tokenBytes = token.toByteArray(Charsets.UTF_8)

        val server = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8)
            }
        } catch (_: Throwable) {
            return
        }

        var running = true
        while (running) {
            var client: Socket? = null
            try {
                client = server.accept()
                client.soTimeout = 2000
                val input = client.inputStream
                val writer = PrintWriter(OutputStreamWriter(client.outputStream, Charsets.UTF_8), true)
                val deadline = System.currentTimeMillis() + 6000L
                var commands = 0
                while (running && commands < 16 && System.currentTimeMillis() < deadline) {
                    val line = readBoundedLine(input) ?: break
                    commands++
                    val parts = line.trim().split(Regex("""\s+"""))
                    val provided = parts.firstOrNull().orEmpty().toByteArray(Charsets.UTF_8)
                    if (!MessageDigest.isEqual(provided, tokenBytes)) {
                        writer.println("UNAUTHORIZED")
                        break
                    }
                    when (parts.getOrNull(1)?.uppercase()) {
                        "PING" -> writer.println("PONG")
                        "TAP" -> {
                            val x = parts.getOrNull(2)?.toIntOrNull()
                            val y = parts.getOrNull(3)?.toIntOrNull()
                            if (x != null && y != null && x in 0..10000 && y in 0..10000) {
                                val ok = runCatching {
                                    val proc = ProcessBuilder("/system/bin/input", "tap", x.toString(), y.toString())
                                        .redirectErrorStream(true)
                                        .redirectOutput(java.io.File("/dev/null"))
                                        .start()
                                    val finished = proc.waitFor(TAP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                                    if (!finished) {
                                        proc.destroyForcibly()
                                        false
                                    } else {
                                        proc.exitValue() == 0
                                    }
                                }.getOrDefault(false)
                                writer.println(if (ok) "OK" else "ERR")
                            } else {
                                writer.println("ERR")
                            }
                        }
                        "STOP" -> {
                            writer.println("BYE")
                            running = false
                            break
                        }
                        else -> writer.println("UNKNOWN")
                    }
                }
            } catch (_: Throwable) {
                // Ignora erro transiente de cliente e continua aceitando
            } finally {
                runCatching { client?.close() }
            }
        }
        runCatching { server.close() }
    }
}
