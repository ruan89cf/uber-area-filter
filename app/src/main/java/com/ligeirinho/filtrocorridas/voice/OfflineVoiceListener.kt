package com.ligeirinho.filtrocorridas.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.sqrt

/**
 * Escuta 100% offline com gramatica fechada (Vosk PT-BR) apenas durante a janela de uma oferta
 * (ou no botao de teste em Ajustes).
 *
 * - Usa AudioSource.VOICE_RECOGNITION (supressao de ruido + cancelamento de eco + fone Bluetooth).
 * - Fecha o microfone imediatamente ao reconhecer "aceitar"/"recusar", ao chamar stop() ou no timeout.
 * - Nao grava nem envia nenhum audio.
 */
class OfflineVoiceListener(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val modelLock = Any()
    @Volatile private var voskModel: Model? = null
    @Volatile private var activeJob: Job? = null
    @Volatile private var activeRecord: AudioRecord? = null
    private val sessionSeq = AtomicInteger(0)
    private val listening = AtomicBoolean(false)

    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    val isListening: Boolean get() = listening.get()

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Pre-carrega o modelo offline em background (para a janela de oferta abrir em ~5 ms). */
    fun warmUpAsync() {
        if (!VoiceModelManager.isInstalled(appContext)) return
        scope.launch { ensureModelLoaded() }
    }

    private fun ensureModelLoaded(): Model? {
        voskModel?.let { return it }
        synchronized(modelLock) {
            voskModel?.let { return it }
            if (!VoiceModelManager.isInstalled(appContext)) return null
            return runCatching {
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                Model(VoiceModelManager.modelDir(appContext).absolutePath).also { voskModel = it }
            }.onFailure {
                Log.w(TAG, "Falha ao carregar modelo Vosk PT-BR", it)
            }.getOrNull()
        }
    }

    /**
     * Abre uma janela curta de escuta offline. Cancela qualquer janela anterior automaticamente.
     */
    fun startWindow(
        timeoutMs: Long = 9_500L,
        speakFirst: String? = null,
        onListening: () -> Unit = {},
        onPartial: (String) -> Unit = {},
        onCommand: (VoiceCommandParser.VoiceAction, String) -> Unit,
        onFinished: (reason: String) -> Unit = {}
    ) {
        val prevJob = activeJob
        stop()
        if (!hasMicPermission()) {
            onFinished("no_permission")
            return
        }
        val mySeq = sessionSeq.incrementAndGet()
        activeJob = scope.launch {
            // Aguarda encerramento do AudioRecord anterior antes de abrir o microfone de novo (evita mic_busy em reabertura)
            if (prevJob != null) {
                withTimeoutOrNull(450L) { prevJob.join() }
            }
            if (!isActive || sessionSeq.get() != mySeq) return@launch
            val model = ensureModelLoaded()
            if (model == null) {
                onFinished("no_model")
                return@launch
            }
            if (!isActive || sessionSeq.get() != mySeq) return@launch

            if (!speakFirst.isNullOrBlank()) {
                speakAndWait(speakFirst)
                if (!isActive || sessionSeq.get() != mySeq) return@launch
                // Pequena pausa para o eco do alto-falante/capacete dissipar antes de abrir o microfone
                delay(180L)
                if (!isActive || sessionSeq.get() != mySeq) return@launch
            }

            runRecognitionLoop(
                mySeq = mySeq,
                model = model,
                timeoutMs = timeoutMs,
                onListening = onListening,
                onPartial = onPartial,
                onCommand = onCommand,
                onFinished = onFinished
            )
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runRecognitionLoop(
        mySeq: Int,
        model: Model,
        timeoutMs: Long,
        onListening: () -> Unit,
        onPartial: (String) -> Unit,
        onCommand: (VoiceCommandParser.VoiceAction, String) -> Unit,
        onFinished: (String) -> Unit
    ) {
        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val bufferBytes = (minBuf * 2).coerceAtLeast(6400)
        fun createRecord(): AudioRecord? = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
        }.getOrNull()

        var record = createRecord()
        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record?.release() }
            // Breve retentativa caso o sistema ainda esteja liberando o foco/microfone da janela anterior
            delay(150L)
            if (sessionSeq.get() != mySeq) {
                onFinished("stopped")
                return
            }
            record = createRecord()
        }

        if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record?.release() }
            onFinished("mic_busy")
            return
        }

        val recognizer = runCatching {
            Recognizer(model, sampleRate.toFloat(), VoiceCommandParser.VOSK_GRAMMAR)
        }.getOrNull()
        if (recognizer == null) {
            runCatching { record.release() }
            onFinished("recognizer_error")
            return
        }

        activeRecord = record
        listening.set(true)
        var reason = "timeout"
        try {
            record.startRecording()
            onListening()
            val chunk = ShortArray(1600) // 100 ms @ 16 kHz
            val deadline = System.currentTimeMillis() + timeoutMs
            var lastPartialAction: VoiceCommandParser.VoiceAction? = null
            var partialStreak = 0
            var heardSpeech = false

            while (sessionSeq.get() == mySeq && System.currentTimeMillis() < deadline) {
                val read = record.read(chunk, 0, chunk.size)
                if (read <= 0) {
                    if (read < 0) {
                        reason = "read_error"
                        break
                    }
                    continue
                }
                // Gate leve de energia para nao acordar em silencio absoluto
                val rms = computeRms(chunk, read)
                if (rms >= 180.0) heardSpeech = true
                if (!heardSpeech) continue

                val isFinal = recognizer.acceptWaveForm(chunk, read)
                if (isFinal) {
                    val txt = VoiceCommandParser.extractVoskText(recognizer.result, isPartial = false)
                    if (txt.isNotBlank()) onPartial(txt)
                    val action = VoiceCommandParser.parse(txt)
                    if (action != null) {
                        reason = "matched"
                        onCommand(action, txt)
                        break
                    }
                    lastPartialAction = null
                    partialStreak = 0
                } else {
                    val pTxt = VoiceCommandParser.extractVoskText(recognizer.partialResult, isPartial = true)
                    if (pTxt.isNotBlank()) onPartial(pTxt)
                    val action = VoiceCommandParser.parse(pTxt)
                    if (action != null) {
                        if (action == lastPartialAction) {
                            partialStreak++
                        } else {
                            lastPartialAction = action
                            partialStreak = 1
                        }
                        // 2 chunks seguidos (~200 ms) confirmando o mesmo comando -> resposta imediata e sem falso positivo
                        if (partialStreak >= 2) {
                            reason = "matched"
                            onCommand(action, pTxt)
                            break
                        }
                    } else {
                        lastPartialAction = null
                        partialStreak = 0
                    }
                }
            }
            // Confere resultado final caso o usuario tenha terminado de falar exatamente no limite
            if (reason == "timeout" && sessionSeq.get() == mySeq && heardSpeech) {
                val finalTxt = VoiceCommandParser.extractVoskText(recognizer.finalResult, isPartial = false)
                val finalAction = VoiceCommandParser.parse(finalTxt)
                if (finalAction != null) {
                    reason = "matched"
                    onCommand(finalAction, finalTxt)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Erro na captura de voz offline", e)
            reason = "error"
        } finally {
            listening.set(false)
            if (activeRecord === record) activeRecord = null
            runCatching { record.stop() }
            runCatching { record.release() }
            runCatching { recognizer.close() }
            if (sessionSeq.get() != mySeq && reason == "timeout") reason = "stopped"
            onFinished(reason)
        }
    }

    private fun computeRms(samples: ShortArray, len: Int): Double {
        var sum = 0.0
        for (i in 0 until len) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / len.coerceAtLeast(1))
    }

    private suspend fun speakAndWait(text: String) {
        val engine = ensureTtsReady() ?: return
        withTimeoutOrNull(3_200L) {
            suspendCancellableCoroutine<Unit> { cont ->
                val uttId = "voz_${System.nanoTime()}"
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == uttId && cont.isActive) cont.resume(Unit)
                    }
                })
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0.9f)
                }
                val rc = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, uttId)
                if (rc != TextToSpeech.SUCCESS && cont.isActive) cont.resume(Unit)
                cont.invokeOnCancellation { runCatching { engine.stop() } }
            }
        }
    }

    private suspend fun ensureTtsReady(): TextToSpeech? {
        if (ttsReady && tts != null) return tts
        return withTimeoutOrNull(1_500L) {
            suspendCancellableCoroutine<TextToSpeech?> { cont ->
                var instance: TextToSpeech? = null
                instance = TextToSpeech(appContext) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        instance?.apply {
                            language = Locale("pt", "BR")
                            setSpeechRate(1.18f)
                            setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build()
                            )
                        }
                        tts = instance
                        ttsReady = true
                        if (cont.isActive) cont.resume(instance)
                    } else {
                        runCatching { instance?.shutdown() }
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }
    }

    /** Para a escuta e fecha o microfone imediatamente (mantem o modelo aquecido para a proxima oferta). */
    fun stop() {
        sessionSeq.incrementAndGet()
        runCatching { tts?.stop() }
        runCatching { activeRecord?.stop() }
        activeJob?.cancel()
        activeJob = null
        listening.set(false)
    }

    /** Descarrega o modelo da RAM (quando o usuario desliga o comando por voz). */
    fun unloadModel() {
        stop()
        synchronized(modelLock) {
            runCatching { voskModel?.close() }
            voskModel = null
        }
    }

    /** Libera tudo no onDestroy do servico ou Activity. */
    fun release() {
        unloadModel()
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
        scope.cancel()
    }

    companion object {
        private const val TAG = "OfflineVoice"
    }
}
