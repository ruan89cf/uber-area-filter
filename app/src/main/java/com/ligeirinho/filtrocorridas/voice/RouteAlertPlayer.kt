package com.ligeirinho.filtrocorridas.voice

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Alerta sonoro curto para rota real / transito pior ("Rota pior"):
 * - Bi-bipe curto via [ToneGenerator] (STREAM_NOTIFICATION ou STREAM_MUSIC) + TTS PT-BR "Rota pior".
 * - Funciona mesmo com o resumo falado da voz desligado (`voiceSpeakSummaryEnabled = false`).
 * - Em modo Vibrar (`RINGER_MODE_VIBRATE`), permite tocar via `STREAM_MUSIC` se o volume de midia > 0
 *   (motoqueiro com celular no vibrar + intercomunicador/fone Bluetooth); com midia = 0, silencia.
 * - Sempre respeita modo silencioso (`RINGER_MODE_SILENT`), volume zerado e Nao Perturbe (DND).
 * - Deduplica por fingerprint para nao repetir em releituras OCR da mesma oferta.
 * - Sempre liberado em [release] no onDestroy do servico.
 */
class RouteAlertPlayer(
    context: Context,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    enum class AlertGate(val logLabel: String) {
        PLAY("ok"),
        SKIPPED_COOLDOWN("cooldown"),
        SKIPPED_DND("nao_perturbe"),
        SKIPPED_SILENT("silencioso"),
        SKIPPED_VIBRATE("vibrar"),
        SKIPPED_ZERO_VOLUME("volume_zero")
    }

    data class PlayOutcome(
        val gate: AlertGate,
        val phrase: String,
        val beepPlayed: Boolean = false,
        val ttsSpoken: Boolean = false
    )

    private val appContext = context.applicationContext
    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var lastFingerprint: String = ""
    @Volatile private var lastAlertAtMs: Long = 0L
    private val stateLock = Any()

    /** Pre-aquecimento leve do TTS em segundo plano (nao bloqueia a oferta). */
    suspend fun warmUp() {
        withContext(Dispatchers.IO) {
            ensureTtsReady()
        }
    }

    /**
     * Toca bi-bipe + fala [phrase] ("Rota pior") respeitando mudo/DND e cooldown por oferta.
     * Deve ser chamado com o microfone de voz ja pausado para nao captar o proprio alerta.
     */
    suspend fun playWorseRouteAlert(
        fingerprint: String,
        phrase: String = DEFAULT_PHRASE,
        nowMs: Long = System.currentTimeMillis(),
        shouldContinue: () -> Boolean = { true }
    ): PlayOutcome {
        val audioManager = runCatching {
            appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
        val notificationManager = runCatching {
            appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        }.getOrNull()

        val ringerMode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        val dndFilter = runCatching {
            notificationManager?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)
        val notifVol = audioManager?.getStreamVolume(AudioManager.STREAM_NOTIFICATION) ?: 1
        val musicVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 1

        val gate = synchronized(stateLock) {
            val g = evaluateGate(
                fingerprint = fingerprint,
                nowMs = nowMs,
                lastFingerprint = lastFingerprint,
                lastAlertAtMs = lastAlertAtMs,
                cooldownMs = cooldownMs,
                ringerMode = ringerMode,
                dndFilter = dndFilter,
                notifVolume = notifVol,
                musicVolume = musicVol
            )
            if (g == AlertGate.PLAY) {
                lastFingerprint = fingerprint
                lastAlertAtMs = nowMs
            }
            g
        }
        if (gate != AlertGate.PLAY) {
            return PlayOutcome(gate = gate, phrase = phrase)
        }

        val streamType = selectToneStream(
            notifVolume = notifVol,
            musicVolume = musicVol,
            ringerMode = ringerMode
        )
        return withContext(Dispatchers.IO) {
            if (!shouldContinue()) {
                return@withContext PlayOutcome(gate = AlertGate.PLAY, phrase = phrase)
            }
            val beepOk = playDoubleBeep(streamType, shouldContinue)
            val ttsOk = if (shouldContinue()) {
                speakAndWait(phrase, streamType)
            } else {
                false
            }
            PlayOutcome(
                gate = AlertGate.PLAY,
                phrase = phrase,
                beepPlayed = beepOk,
                ttsSpoken = ttsOk
            )
        }
    }

    private suspend fun playDoubleBeep(streamType: Int, shouldContinue: () -> Boolean): Boolean {
        var tg: ToneGenerator? = null
        return try {
            tg = ToneGenerator(streamType, BEEP_VOLUME_PERCENT)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, BEEP_PULSE_MS)
            delay(BEEP_PULSE_MS.toLong() + BEEP_GAP_MS)
            if (shouldContinue()) {
                tg.startTone(ToneGenerator.TONE_PROP_BEEP, BEEP_PULSE_MS)
                delay(BEEP_PULSE_MS.toLong() + BEEP_TAIL_MS)
            }
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Falha ao tocar bi-bipe de rota pior", e)
            false
        } finally {
            runCatching { tg?.release() }
        }
    }

    private suspend fun speakAndWait(text: String, streamType: Int): Boolean {
        val engine = ensureTtsReady() ?: return false
        return withTimeoutOrNull(TTS_SPEAK_TIMEOUT_MS) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val uttId = "rota_${System.nanoTime()}"
                val audioUsage = if (streamType == AudioManager.STREAM_MUSIC) {
                    AudioAttributes.USAGE_MEDIA
                } else {
                    AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                }
                runCatching {
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(audioUsage)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == uttId && cont.isActive) cont.resume(true)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == uttId && cont.isActive) cont.resume(false)
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == uttId && cont.isActive) cont.resume(false)
                    }
                })
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0.95f)
                    putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, streamType)
                }
                val rc = runCatching {
                    engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, uttId)
                }.getOrDefault(TextToSpeech.ERROR)
                if (rc != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
                cont.invokeOnCancellation { runCatching { engine.stop() } }
            }
        } ?: false
    }

    private suspend fun ensureTtsReady(): TextToSpeech? {
        if (ttsReady && tts != null) return tts
        return withTimeoutOrNull(TTS_INIT_TIMEOUT_MS) {
            suspendCancellableCoroutine<TextToSpeech?> { cont ->
                var instance: TextToSpeech? = null
                try {
                    instance = TextToSpeech(appContext) { status ->
                        if (status == TextToSpeech.SUCCESS) {
                            instance?.apply {
                                language = Locale.forLanguageTag("pt-BR")
                                setSpeechRate(1.15f)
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
                } catch (e: Throwable) {
                    Log.w(TAG, "Falha ao iniciar TTS de alerta de rota", e)
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    /** Interrompe fala imediatamente (ex.: usuario ja aceitou/recusou ou a oferta saiu). */
    fun stop() {
        runCatching { tts?.stop() }
    }

    /** Libera recursos do TTS no onDestroy do servico. */
    fun release() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
    }

    companion object {
        private const val TAG = "RouteAlertPlayer"
        const val DEFAULT_PHRASE = "Rota pior"
        const val TRAFFIC_ONLY_PHRASE = "Trânsito pior"
        const val DEFAULT_COOLDOWN_MS = 10_000L
        private const val BEEP_VOLUME_PERCENT = 85
        private const val BEEP_PULSE_MS = 110
        private const val BEEP_GAP_MS = 90L
        private const val BEEP_TAIL_MS = 60L
        private const val TTS_INIT_TIMEOUT_MS = 1_500L
        private const val TTS_SPEAK_TIMEOUT_MS = 2_400L

        /** Frase curta falada no alerta: "Rota pior" (ou "Trânsito pior" se somente tempo com transito reprovou). */
        fun phraseFor(routeChecked: Boolean, timeChecked: Boolean): String =
            if (!routeChecked && timeChecked) TRAFFIC_ONLY_PHRASE else DEFAULT_PHRASE

        /**
         * Escolhe o stream de audio do alerta:
         * - Em modo Vibrar (`RINGER_MODE_VIBRATE`), força `STREAM_MUSIC` (notificações ficam mudas no vibrar,
         *   enquanto mídia/Bluetooth do capacete continua audível).
         * - No modo Normal, usa `STREAM_NOTIFICATION` quando audível; senão faz fallback para `STREAM_MUSIC`.
         */
        internal fun selectToneStream(
            notifVolume: Int,
            musicVolume: Int,
            ringerMode: Int = AudioManager.RINGER_MODE_NORMAL
        ): Int = when {
            ringerMode == AudioManager.RINGER_MODE_VIBRATE -> AudioManager.STREAM_MUSIC
            notifVolume > 0 -> AudioManager.STREAM_NOTIFICATION
            else -> AudioManager.STREAM_MUSIC
        }

        /** Regra pura (testavel em JVM) para decidir se o alerta sonoro pode tocar agora. */
        internal fun evaluateGate(
            fingerprint: String,
            nowMs: Long,
            lastFingerprint: String,
            lastAlertAtMs: Long,
            cooldownMs: Long,
            ringerMode: Int,
            dndFilter: Int,
            notifVolume: Int,
            musicVolume: Int
        ): AlertGate {
            if (fingerprint.isNotBlank() && fingerprint == lastFingerprint && nowMs - lastAlertAtMs < cooldownMs) {
                return AlertGate.SKIPPED_COOLDOWN
            }
            if (dndFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
                dndFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS
            ) {
                return AlertGate.SKIPPED_DND
            }
            if (ringerMode == AudioManager.RINGER_MODE_SILENT) {
                return AlertGate.SKIPPED_SILENT
            }
            if (ringerMode == AudioManager.RINGER_MODE_VIBRATE) {
                return if (musicVolume > 0) AlertGate.PLAY else AlertGate.SKIPPED_ZERO_VOLUME
            }
            if (notifVolume <= 0 && musicVolume <= 0) {
                return AlertGate.SKIPPED_ZERO_VOLUME
            }
            return AlertGate.PLAY
        }
    }
}
