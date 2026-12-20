package com.ligeirinho.filtrocorridas.audio

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.platforms.OfferVerdict
import com.ligeirinho.filtrocorridas.platforms.PlatformCardOffer
import java.util.Locale
import kotlin.math.roundToInt

/** Categoria sonora independente para novas ofertas (boa, atencao ou ruim). */
enum class AudioToneKind {
    GOOD,
    MEDIUM,
    BAD
}

/**
 * Feedback sonoro e resumo falado independente do microfone/Vosk.
 *
 * - Nao exige permissao RECORD_AUDIO nem download de modelo de voz offline.
 * - Inicializacao preguicosa (zero memoria/threads enquanto desligado).
 * - Respeita chamadas telefonicas e evita duplicar fala quando o comando por voz ja falou.
 */
class OfferAudioFeedback(private val context: Context) {

    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var pendingSpeech: String? = null
    private var pendingAt = 0L

    @Volatile
    private var lastToneAtMs: Long = 0L

    @Volatile
    private var lastSpeechAtMs: Long = 0L

    fun playClassificationSound(kind: AudioToneKind, nowMs: Long = System.currentTimeMillis()) {
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        if (shouldSuppressAudio(mode)) return
        if (nowMs - lastToneAtMs < TONE_COOLDOWN_MS) return
        lastToneAtMs = nowMs

        val (tone, durationMs) = when (kind) {
            AudioToneKind.GOOD -> ToneGenerator.TONE_PROP_ACK to 160
            AudioToneKind.MEDIUM -> ToneGenerator.TONE_PROP_BEEP to 140
            AudioToneKind.BAD -> ToneGenerator.TONE_PROP_NACK to 210
        }
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
            try {
                tg.startTone(tone, durationMs)
            } finally {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    { runCatching { tg.release() } },
                    (durationMs + 80).toLong()
                )
            }
        }
    }

    fun speakSummaryIfAllowed(
        text: String,
        voskAlreadySpeaking: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clean = text.trim()
        if (clean.isEmpty() || voskAlreadySpeaking) return
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        if (shouldSuppressAudio(mode)) return
        if (nowMs - lastSpeechAtMs < SPEECH_COOLDOWN_MS) return
        lastSpeechAtMs = nowMs

        val existing = tts
        if (existing != null && ttsReady) {
            runCatching {
                existing.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "offer_${nowMs}")
            }
            return
        }

        pendingAt = android.os.SystemClock.elapsedRealtime()
        pendingSpeech = clean
        if (existing == null) {
            runCatching {
                tts = TextToSpeech(context.applicationContext) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        val engine = tts
                        runCatching {
                            engine?.language = Locale.forLanguageTag("pt-BR")
                            engine?.setSpeechRate(1.12f)
                        }
                        ttsReady = true
                        val queued = pendingSpeech
                        pendingSpeech = null
                        if (!queued.isNullOrBlank() && android.os.SystemClock.elapsedRealtime() - pendingAt < 2000 &&
                        !shouldSuppressAudio(audioManager?.mode ?: AudioManager.MODE_NORMAL)) {
                            runCatching {
                                engine?.speak(queued, TextToSpeech.QUEUE_FLUSH, null, "offer_init_${System.currentTimeMillis()}")
                            }
                        }
                    }
                }
            }
        }
    }

    fun cancelSpeech() {
        pendingSpeech = null
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        pendingSpeech = null
        ttsReady = false
        val engine = tts
        tts = null
        if (engine != null) {
            runCatching {
                engine.stop()
                engine.shutdown()
            }
        }
    }

    companion object {
        const val TONE_COOLDOWN_MS = 1_200L
        const val SPEECH_COOLDOWN_MS = 1_500L

        fun shouldSuppressAudio(audioMode: Int): Boolean =
            audioMode == AudioManager.MODE_IN_CALL ||
                audioMode == AudioManager.MODE_IN_COMMUNICATION ||
                audioMode == AudioManager.MODE_RINGTONE

        fun toneForDecision(decision: Decision): AudioToneKind = when (decision) {
            Decision.INSIDE_AREA, Decision.INTER_ZONE -> AudioToneKind.GOOD
            Decision.RETURN_TO_AREA, Decision.UNCERTAIN, Decision.UNKNOWN_KEEP -> AudioToneKind.MEDIUM
            Decision.OUTSIDE_AREA -> AudioToneKind.BAD
        }

        fun toneForVerdict(verdict: OfferVerdict): AudioToneKind = when (verdict) {
            OfferVerdict.GOOD -> AudioToneKind.GOOD
            OfferVerdict.MEDIUM, OfferVerdict.PARTIAL -> AudioToneKind.MEDIUM
            OfferVerdict.BAD -> AudioToneKind.BAD
        }

        /** Monta resumo curto em PT-BR sem jamais inventar R$/h quando nao houver duracao real. */
        fun buildPlatformSpeechSummary(
            platformName: String,
            offer: PlatformCardOffer,
            verdict: OfferVerdict
        ): String {
            val parts = mutableListOf<String>()
            parts.add(platformName)

            val cents = offer.payout.primaryCents
            if (cents != null && cents > 0) {
                val reais = cents / 100
                val rem = cents % 100
                parts.add(if (rem > 0) "$reais reais e $rem" else "$reais reais")
            }

            offer.pricePerKmReais?.let { perKm ->
                val formatted = String.format(Locale.US, "%.2f", perKm).replace('.', ' ').let { s ->
                    val p = s.split(' ')
                    if (p.size == 2 && p[1] != "00") "${p[0]} reais e ${p[1]} por km" else "${p[0]} reais por km"
                }
                parts.add(formatted)
            }

            offer.hourlyRateReais?.let { hourly ->
                parts.add("${hourly.roundToInt()} reais por hora")
            }

            val tag = when (verdict) {
                OfferVerdict.GOOD -> "boa"
                OfferVerdict.BAD -> "abaixo da meta"
                OfferVerdict.PARTIAL -> "leitura parcial"
                OfferVerdict.MEDIUM -> ""
            }
            if (tag.isNotEmpty()) parts.add(tag)
            return parts.joinToString(", ")
        }
    }
}
