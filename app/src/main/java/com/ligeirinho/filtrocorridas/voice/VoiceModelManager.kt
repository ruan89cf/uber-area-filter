package com.ligeirinho.filtrocorridas.voice

import android.content.Context
import com.ligeirinho.filtrocorridas.account.AccountGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Gerencia o pacote de voz offline PT-BR (vosk-model-small-pt-0.3, ~31 MB) sob demanda.
 * Baixado uma unica vez do S3 (sa-east-1) por assinantes do plano Profissional.
 */
object VoiceModelManager {

    private const val MODEL_DIR_NAME = "voice_model_pt"
    private val REQUIRED_FILES = listOf("final.mdl", "Gr.fst", "HCLr.fst", "mfcc.conf")

    fun modelDir(context: Context): File = File(context.applicationContext.filesDir, MODEL_DIR_NAME)

    fun isInstalled(context: Context): Boolean {
        val dir = modelDir(context)
        if (!dir.isDirectory) return false
        return REQUIRED_FILES.all { File(dir, it).let { f -> f.isFile && f.length() > 0L } }
    }

    fun installedSizeMb(context: Context): Double {
        val dir = modelDir(context)
        if (!dir.isDirectory) return 0.0
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return bytes / (1024.0 * 1024.0)
    }

    fun deleteModel(context: Context): Boolean {
        val dir = modelDir(context)
        return !dir.exists() || dir.deleteRecursively()
    }

    /**
     * Baixa o pacote de voz offline do S3, confere SHA-256 e extrai atomicamente em filesDir/voice_model_pt.
     */
    suspend fun downloadAndInstall(
        context: Context,
        onProgress: (percent: Int, status: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            onProgress(2, "Solicitando pacote de voz…")
            val (spec, err) = AccountGate.fetchVoiceModelSpec(app)
            if (spec == null) throw IllegalStateException(err ?: "Não foi possível obter o pacote de voz")

            val tmpZip = File(app.cacheDir, "voice_model_pt.zip.tmp")
            val tmpDir = File(app.filesDir, "${MODEL_DIR_NAME}_tmp")
            if (tmpZip.exists()) tmpZip.delete()
            if (tmpDir.exists()) tmpDir.deleteRecursively()

            try {
                onProgress(5, "Baixando pacote PT-BR (~31 MB)…")
                val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 45_000
                    instanceFollowRedirects = true
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    throw IllegalStateException("Falha no download do pacote (HTTP $code)")
                }
                val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: spec.sizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastPct = 5
                conn.inputStream.use { input ->
                    FileOutputStream(tmpZip).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            downloaded += n
                            if (totalBytes > 0L) {
                                val pct = (5 + (downloaded * 75L / totalBytes)).toInt().coerceIn(5, 80)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    val mb = downloaded / (1024.0 * 1024.0)
                                    val totMb = totalBytes / (1024.0 * 1024.0)
                                    onProgress(pct, String.format("Baixando… %.1f / %.1f MB", mb, totMb))
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                if (spec.sha256.isNotBlank()) {
                    onProgress(82, "Verificando integridade…")
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actualSha != spec.sha256) {
                        throw IllegalStateException("Download corrompido (SHA-256 inválido). Tente novamente.")
                    }
                }

                onProgress(86, "Extraindo motor offline…")
                tmpDir.mkdirs()
                val canonicalRoot = tmpDir.canonicalFile
                ZipInputStream(BufferedInputStream(FileInputStream(tmpZip))).use { zis ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        val rawName = entry.name.replace('\\', '/').trimStart('/')
                        // Remove a pasta raiz "vosk-model-small-pt-0.3/" do zip
                        val relPath = rawName.substringAfter('/', missingDelimiterValue = rawName)
                        if (relPath.isBlank()) {
                            zis.closeEntry()
                            continue
                        }
                        val outFile = File(tmpDir, relPath).canonicalFile
                        if (!outFile.path.startsWith(canonicalRoot.path + File.separator)) {
                            throw SecurityException("Entrada ZIP inválida: $rawName")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val n = zis.read(buf)
                                    if (n <= 0) break
                                    fos.write(buf, 0, n)
                                }
                            }
                        }
                        zis.closeEntry()
                    }
                }

                if (!REQUIRED_FILES.all { File(tmpDir, it).let { f -> f.isFile && f.length() > 0L } }) {
                    throw IllegalStateException("Pacote de voz incompleto após extração.")
                }

                val target = modelDir(app)
                if (target.exists()) target.deleteRecursively()
                if (!tmpDir.renameTo(target)) {
                    tmpDir.copyRecursively(target, overwrite = true)
                    tmpDir.deleteRecursively()
                }
                onProgress(100, "Pacote de voz PT-BR pronto!")
                target
            } finally {
                runCatching { if (tmpZip.exists()) tmpZip.delete() }
                runCatching { if (tmpDir.exists()) tmpDir.deleteRecursively() }
            }
        }
    }
}
