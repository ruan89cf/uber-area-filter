package com.ligeirinho.filtrocorridas

import android.app.NotificationManager
import android.media.AudioManager
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.engine.OfferSignature
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.overlay.AddressSlot
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.MetricSlot
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.overlay.SlotState
import com.ligeirinho.filtrocorridas.overlay.StructuredRideData
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService
import com.ligeirinho.filtrocorridas.voice.RouteAlertPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes unitarios (JVM) para os itens 1, 6, 7 e 8 implementados na camada de servico/voz:
 * - Item 6: fallback de /v1/traffic sem resposta -> card PRETO OBSIDIANA manual ("VOCÊ DECIDE"), nunca auto-aceite.
 * - Item 7: voz ativa por padrao em corridas encadeadas (`voicePauseInRide = false`) e reabertura (`forceRefresh`) apos upgrade de veredito.
 * - Item 8: gate puro do alerta sonoro "Rota pior" (cooldown, DND, silencioso, vibrar com midia > 0 via STREAM_MUSIC, volume e escolha de stream/frase).
 */
class ServiceFixesV352Test {

    private fun sampleStructured(): StructuredRideData = StructuredRideData(
        priceText = "R$ 5,50",
        priceState = SlotState.OK,
        priceMeta = null,
        hourlyText = "R$ 41/h líq.",
        hourlyState = SlotState.OK,
        hourlyMeta = null,
        pricePerKmSlot = MetricSlot("R$ 2,29", "R$/km", SlotState.OK),
        totalDistanceSlot = MetricSlot("2,4 km", "Total", SlotState.OK),
        pickupDistanceSlot = MetricSlot("0,7 km", "Embarque", SlotState.OK),
        ratingSlot = MetricSlot("4,90", "Nota", SlotState.OK),
        alert = null,
        alerts = emptyList(),
        pickup = AddressSlot("Emb", "Padaria Zio Vito, Rua Uranos, 1397", SlotState.OK),
        dropoff = AddressSlot("Dest", "Olaria Atlético Clube, Box 1", SlotState.OK),
        compactExtraReason = null
    )

    private fun sampleZoneCard(): RideCardModel = RideCardModel(
        decision = Decision.INTER_ZONE,
        appSource = "99",
        title = "Entre zonas → OLÁRIA",
        statusLabel = "ACEITANDO",
        priceText = "R$ 5,50",
        hourlyText = "R$ 41/h líq.",
        checklist = "✔ Critérios ok",
        zoneColorHex = "#1D4ED8",
        stickyWhileOfferVisible = false,
        isCheckingRoute = true,
        structured = sampleStructured()
    )

    @Test
    fun item6_trafficTimeoutFallbackBuildsObsidianManualCard() {
        val base = sampleZoneCard()
        val card = UberAccessibilityService.buildAutoAcceptTrafficFallbackCard(
            baseCard = base,
            noRespNote = "🚦 Trajeto real sem resposta: confira no mapa",
            quotaExceeded = false,
            quickActionLabel = "✓"
        )
        assertEquals(Decision.UNCERTAIN, card.decision)
        assertEquals(
            "Fallback sem resposta deve aplicar Preto Obsidiana (Cinza -> Preto)",
            CardPalette.NO_TRAFFIC_RESPONSE_HEX,
            card.zoneColorHex
        )
        assertTrue(CardPalette.isNoTrafficResponseHex(card.zoneColorHex))
        assertEquals("ROTA SEM RESPOSTA · VOCÊ DECIDE", card.statusLabel)
        assertEquals("Rota sem resposta — confira", card.title)
        assertTrue(card.stickyWhileOfferVisible)
        assertFalse(card.isCheckingRoute)
        assertEquals("✓", card.quickActionLabel)
        assertTrue(card.checklist.contains("não aceitei sem conferir a rota"))
        assertNotNull(card.structured?.alert)
        assertEquals(SlotState.WARN, card.structured?.alert?.state)
    }

    @Test
    fun item6_trafficQuotaFallbackShowsQuotaStatusAndObsidianCard() {
        val base = sampleZoneCard()
        val card = UberAccessibilityService.buildAutoAcceptTrafficFallbackCard(
            baseCard = base,
            noRespNote = "⚠ Limite diário de rotas atingido: confira no mapa",
            quotaExceeded = true,
            quickActionLabel = null
        )
        assertEquals(Decision.UNCERTAIN, card.decision)
        assertEquals(CardPalette.NO_TRAFFIC_RESPONSE_HEX, card.zoneColorHex)
        assertEquals("LIMITE DE ROTAS · VOCÊ DECIDE", card.statusLabel)
        assertEquals("Limite de rotas — confira", card.title)
        assertTrue(card.stickyWhileOfferVisible)
        assertFalse(card.isCheckingRoute)
        assertNull(card.quickActionLabel)
    }

    @Test
    fun item6_manualNoResponseClearsCheckingStateUsesObsidianAndPrependsAlert() {
        val base = sampleZoneCard().copy(stickyWhileOfferVisible = true, statusLabel = "CONFERINDO TRAJETO REAL")
        val updated = UberAccessibilityService.buildManualTrafficNoResponseCard(
            baseCard = base,
            noRespNote = "🚦 Trajeto real sem resposta: confira no mapa",
            quotaExceeded = false,
            quickActionLabel = "✓",
            voiceListening = true
        )
        assertFalse(updated.isCheckingRoute)
        assertTrue(updated.stickyWhileOfferVisible)
        assertTrue(updated.voiceListening)
        assertEquals(CardPalette.NO_TRAFFIC_RESPONSE_HEX, updated.zoneColorHex)
        assertEquals("ROTA SEM RESPOSTA · VOCÊ DECIDE", updated.statusLabel)
        assertEquals("✓", updated.quickActionLabel)
        assertTrue(updated.checklist.startsWith("🚦 Trajeto real sem resposta"))
        assertEquals(SlotState.INFO, updated.structured?.alert?.state)

        val quotaUpdated = UberAccessibilityService.buildManualTrafficNoResponseCard(
            baseCard = base,
            noRespNote = "⚠ Limite diário de rotas atingido: confira no mapa",
            quotaExceeded = true,
            quickActionLabel = "✓",
            voiceListening = false
        )
        assertEquals(CardPalette.NO_TRAFFIC_RESPONSE_HEX, quotaUpdated.zoneColorHex)
        assertEquals("LIMITE DE ROTAS · VOCÊ DECIDE", quotaUpdated.statusLabel)
        assertEquals(SlotState.WARN, quotaUpdated.structured?.alert?.state)
    }

    @Test
    fun item7_voicePauseInRideDefaultsToFalseForQueuedOffers() {
        val defaultCfg = FilterConfig()
        assertFalse("Voz deve ficar liberada por padrão em ofertas encadeadas durante corrida", defaultCfg.voicePauseInRide)
    }

    @Test
    fun item7_voiceAttemptAllowsForceRefreshAfterCardUpgradeButRespectsHandledCooldown() {
        val fp = "9.0|4.94|tenpimentel|vergueiro"
        // Tentativa duplicada em < 25s sem forceRefresh -> bloqueada
        assertFalse(
            UberAccessibilityService.shouldStartVoiceAttempt(
                fingerprint = fp,
                nowMs = 10_000L,
                voiceHandledFingerprint = "",
                voiceHandledAt = 0L,
                lastVoiceAttemptFingerprint = fp,
                lastVoiceAttemptAt = 8_000L,
                forceRefresh = false
            )
        )
        // Upgrade de card (CINZA -> VERMELHO/LARANJA) com forceRefresh=true -> liberada!
        assertTrue(
            UberAccessibilityService.shouldStartVoiceAttempt(
                fingerprint = fp,
                nowMs = 10_000L,
                voiceHandledFingerprint = "",
                voiceHandledAt = 0L,
                lastVoiceAttemptFingerprint = fp,
                lastVoiceAttemptAt = 8_000L,
                forceRefresh = true
            )
        )
        // Comando ja executado nos ultimos 8s -> bloqueado mesmo com forceRefresh=true
        assertFalse(
            UberAccessibilityService.shouldStartVoiceAttempt(
                fingerprint = fp,
                nowMs = 10_000L,
                voiceHandledFingerprint = fp,
                voiceHandledAt = 5_000L,
                lastVoiceAttemptFingerprint = fp,
                lastVoiceAttemptAt = 4_000L,
                forceRefresh = true
            )
        )
        // Fingerprint vazio -> sempre bloqueado
        assertFalse(
            UberAccessibilityService.shouldStartVoiceAttempt(
                fingerprint = "",
                nowMs = 10_000L,
                voiceHandledFingerprint = "",
                voiceHandledAt = 0L,
                lastVoiceAttemptFingerprint = "",
                lastVoiceAttemptAt = 0L,
                forceRefresh = true
            )
        )
    }

    @Test
    fun item8_routeAlertGateRespectsCooldownDndSilentVibrateAndVolume() {
        val fp = "9.0|4.94|tenpimentel|vergueiro"
        assertEquals(
            RouteAlertPlayer.AlertGate.PLAY,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 10_000L,
                lastFingerprint = "",
                lastAlertAtMs = 0L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                notifVolume = 5,
                musicVolume = 8
            )
        )
        // Mesmo fingerprint dentro do cooldown de 10s
        assertEquals(
            RouteAlertPlayer.AlertGate.SKIPPED_COOLDOWN,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 15_000L,
                lastFingerprint = fp,
                lastAlertAtMs = 10_000L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                notifVolume = 5,
                musicVolume = 8
            )
        )
        // Outro fingerprint imediato -> toca normalmente
        assertEquals(
            RouteAlertPlayer.AlertGate.PLAY,
            RouteAlertPlayer.evaluateGate(
                fingerprint = "10.2|4.94|paranhos|vergueiro",
                nowMs = 11_000L,
                lastFingerprint = fp,
                lastAlertAtMs = 10_000L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                notifVolume = 5,
                musicVolume = 8
            )
        )
        // Nao Perturbe total / somente alarmes -> silenciado
        assertEquals(
            RouteAlertPlayer.AlertGate.SKIPPED_DND,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 25_000L,
                lastFingerprint = fp,
                lastAlertAtMs = 10_000L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                notifVolume = 5,
                musicVolume = 8
            )
        )
        assertEquals(
            RouteAlertPlayer.AlertGate.SKIPPED_DND,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 25_000L,
                lastFingerprint = fp,
                lastAlertAtMs = 10_000L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                notifVolume = 5,
                musicVolume = 8
            )
        )
        // Silencioso -> sempre silenciado mesmo com volume de midia > 0
        assertEquals(
            RouteAlertPlayer.AlertGate.SKIPPED_SILENT,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 25_000L,
                lastFingerprint = "",
                lastAlertAtMs = 0L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_SILENT,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                notifVolume = 0,
                musicVolume = 8
            )
        )
        // Vibrar + volume de midia > 0 (sem DND) -> PLAY via STREAM_MUSIC (fone/capacete Bluetooth!)
        assertEquals(
            RouteAlertPlayer.AlertGate.PLAY,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 25_000L,
                lastFingerprint = "",
                lastAlertAtMs = 0L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                notifVolume = 0,
                musicVolume = 8
            )
        )
        // Vibrar + volume de midia zerado -> SKIPPED_ZERO_VOLUME (mesmo se notifVolume reportar > 0)
        assertEquals(
            RouteAlertPlayer.AlertGate.SKIPPED_ZERO_VOLUME,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 25_000L,
                lastFingerprint = "",
                lastAlertAtMs = 0L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                notifVolume = 5,
                musicVolume = 0
            )
        )
        // Vibrar + midia > 0 + DND -> silenciado (SKIPPED_DND)
        assertEquals(
            RouteAlertPlayer.AlertGate.SKIPPED_DND,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 25_000L,
                lastFingerprint = "",
                lastAlertAtMs = 0L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_NONE,
                notifVolume = 0,
                musicVolume = 8
            )
        )
        assertEquals(
            RouteAlertPlayer.AlertGate.SKIPPED_DND,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 25_000L,
                lastFingerprint = "",
                lastAlertAtMs = 0L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALARMS,
                notifVolume = 0,
                musicVolume = 8
            )
        )
        // Normal + volumes zerados -> silenciado
        assertEquals(
            RouteAlertPlayer.AlertGate.SKIPPED_ZERO_VOLUME,
            RouteAlertPlayer.evaluateGate(
                fingerprint = fp,
                nowMs = 25_000L,
                lastFingerprint = "",
                lastAlertAtMs = 0L,
                cooldownMs = RouteAlertPlayer.DEFAULT_COOLDOWN_MS,
                ringerMode = AudioManager.RINGER_MODE_NORMAL,
                dndFilter = NotificationManager.INTERRUPTION_FILTER_ALL,
                notifVolume = 0,
                musicVolume = 0
            )
        )
    }

    @Test
    fun item8_routeAlertPhraseAndStreamSelection() {
        assertEquals("Rota pior", RouteAlertPlayer.phraseFor(routeChecked = true, timeChecked = false))
        assertEquals("Rota pior", RouteAlertPlayer.phraseFor(routeChecked = true, timeChecked = true))
        assertEquals("Trânsito pior", RouteAlertPlayer.phraseFor(routeChecked = false, timeChecked = true))
        assertEquals(AudioManager.STREAM_NOTIFICATION, RouteAlertPlayer.selectToneStream(notifVolume = 4, musicVolume = 8))
        assertEquals(AudioManager.STREAM_MUSIC, RouteAlertPlayer.selectToneStream(notifVolume = 0, musicVolume = 8))
        // No modo Vibrar, sempre escolhe STREAM_MUSIC mesmo se notifVolume > 0
        assertEquals(
            AudioManager.STREAM_MUSIC,
            RouteAlertPlayer.selectToneStream(
                notifVolume = 5,
                musicVolume = 8,
                ringerMode = AudioManager.RINGER_MODE_VIBRATE
            )
        )
    }

    // ---- v3.53: flicker em 1 frame OCR [NAO-RECONHECIDO], in-flight route check, minAge positivo e cooldown pos-voz ----

    @Test
    fun v353_singleNullOcrTickNeverDismissesAndRequiresTwoConsecutivePast2500ms() {
        val lastOfferAt = 10_000L

        // 1 unico frame null (mesmo ja passando > 2500ms desde lastOfferSeenAt) -> NUNCA fecha banner nem limpa lock
        assertEquals(
            UberAccessibilityService.UnmatchedFrameAction.KEEP,
            UberAccessibilityService.evaluateUnmatchedNullFrame(
                consecutiveNullTicks = 1,
                nowMs = lastOfferAt + 3_500L,
                lastOfferSeenAtMs = lastOfferAt,
                routeCheckInFlight = false
            )
        )

        // 2 frames consecutivos, mas ainda dentro de <= 2500ms -> KEEP
        assertEquals(
            UberAccessibilityService.UnmatchedFrameAction.KEEP,
            UberAccessibilityService.evaluateUnmatchedNullFrame(
                consecutiveNullTicks = 2,
                nowMs = lastOfferAt + 2_500L,
                lastOfferSeenAtMs = lastOfferAt,
                routeCheckInFlight = false
            )
        )

        // 2+ frames consecutivos E > 2500ms, mas com consulta de rota/transito em andamento -> KEEP!
        assertEquals(
            UberAccessibilityService.UnmatchedFrameAction.KEEP,
            UberAccessibilityService.evaluateUnmatchedNullFrame(
                consecutiveNullTicks = 3,
                nowMs = lastOfferAt + 4_000L,
                lastOfferSeenAtMs = lastOfferAt,
                routeCheckInFlight = true
            )
        )

        // 2+ frames consecutivos E > 2500ms E sem rota em andamento -> DISMISS_AND_CLEAR
        assertEquals(
            UberAccessibilityService.UnmatchedFrameAction.DISMISS_AND_CLEAR,
            UberAccessibilityService.evaluateUnmatchedNullFrame(
                consecutiveNullTicks = 2,
                nowMs = lastOfferAt + 2_501L,
                lastOfferSeenAtMs = lastOfferAt,
                routeCheckInFlight = false
            )
        )

        // Guarda minima de idade do banner em ocrParsed == null NUNCA pode ser 0L (nem para sticky!)
        assertTrue(
            "Sticky banner em OCR nulo precisa de minAge >= 1500ms (nunca 0L)",
            UberAccessibilityService.unmatchedBannerMinAgeMs(isStickyBanner = true) >= 1_500L
        )
        assertTrue(
            "Banner normal em OCR nulo tambem usa guarda positiva >= 1500ms",
            UberAccessibilityService.unmatchedBannerMinAgeMs(isStickyBanner = false) >= 1_500L
        )
    }

    @Test
    fun v353_sanitizeOwnBannerRangeClampsFullscreenSweepBlowupPreservingNormalBanners() {
        val h = 2712
        // Banner normal no topo (TOP_OVER_GPS e BELOW_TOP_X) -> preservado intacto
        assertEquals(150..740, UberAccessibilityService.sanitizeOwnBannerRange(150..740, h))
        assertEquals(290..870, UberAccessibilityService.sanitizeOwnBannerRange(290..870, h))
        assertNull(UberAccessibilityService.sanitizeOwnBannerRange(null, h))

        // Banner inflado para a tela inteira durante animacao de varredura (125..2737 em tela 2712px)
        val sanitized = UberAccessibilityService.sanitizeOwnBannerRange(125..2737, h)
        assertNotNull(sanitized)
        assertEquals(125, sanitized!!.first)
        assertTrue(
            "Range sanitizado deve ficar restrito ao topo (<= 36% = 976px) e nunca cobrir o card da 99 em Y41% (1093px)",
            sanitized.last <= (h * 0.37f).toInt() && sanitized.last < 1093
        )
    }

    @Test
    fun v353_postVoiceAcceptCooldownBlocksResidualRereadFor2500msWithoutBlockingOtherOffers() {
        val acceptedAt = 50_000L
        val fp = "5.1|4.87|broarteburguer|ruafilomenanunes"
        val sig = OfferSignature.of(
            "99",
            "Bro Arte & Burguer, Rua Leopoldina Rego, 288 - loja F",
            "Rua Filomena Nunes, 402, Olaria"
        )
        assertNotNull(sig)

        // Releitura imediata da mesma oferta (0ms, 800ms, 2499ms) -> bloqueada
        assertTrue(
            UberAccessibilityService.isWithinVoiceAcceptCooldown(
                incomingAppSource = "99",
                incomingFingerprint = fp,
                incomingSignature = sig,
                nowMs = acceptedAt + 0L,
                acceptedAppSource = "99",
                acceptedFingerprint = fp,
                acceptedSignature = sig,
                acceptedAtMs = acceptedAt
            )
        )
        assertTrue(
            UberAccessibilityService.isWithinVoiceAcceptCooldown(
                incomingAppSource = "99",
                incomingFingerprint = fp,
                incomingSignature = sig,
                nowMs = acceptedAt + 2_499L,
                acceptedAppSource = "99",
                acceptedFingerprint = fp,
                acceptedSignature = sig,
                acceptedAtMs = acceptedAt
            )
        )

        // Oscilacao de OCR no preco/nota durante fechamento da 99 (fingerprint diferente, mesma OfferSignature) -> ainda bloqueada!
        assertTrue(
            UberAccessibilityService.isWithinVoiceAcceptCooldown(
                incomingAppSource = "99",
                incomingFingerprint = "5.1|4.88|broarteburguer|ruafilomenanunes",
                incomingSignature = sig,
                nowMs = acceptedAt + 900L,
                acceptedAppSource = "99",
                acceptedFingerprint = fp,
                acceptedSignature = sig,
                acceptedAtMs = acceptedAt
            )
        )

        // Apos 2500ms -> cooldown expira e libera
        assertFalse(
            UberAccessibilityService.isWithinVoiceAcceptCooldown(
                incomingAppSource = "99",
                incomingFingerprint = fp,
                incomingSignature = sig,
                nowMs = acceptedAt + 2_500L,
                acceptedAppSource = "99",
                acceptedFingerprint = fp,
                acceptedSignature = sig,
                acceptedAtMs = acceptedAt
            )
        )

        // Outra corrida diferente dentro dos 2500ms -> NAO bloqueada
        val otherSig = OfferSignature.of(
            "99",
            "Rua Barros Barreto, 47, Bonsucesso",
            "Rua Felisbelo Freire, 479, Ramos"
        )
        assertFalse(
            UberAccessibilityService.isWithinVoiceAcceptCooldown(
                incomingAppSource = "99",
                incomingFingerprint = "6.0|4.93|barrosbarreto|felisbelofreire",
                incomingSignature = otherSig,
                nowMs = acceptedAt + 400L,
                acceptedAppSource = "99",
                acceptedFingerprint = fp,
                acceptedSignature = sig,
                acceptedAtMs = acceptedAt
            )
        )

        // Oferta de outro app (UBER) dentro dos 2500ms -> NAO bloqueada
        assertFalse(
            UberAccessibilityService.isWithinVoiceAcceptCooldown(
                incomingAppSource = "UBER",
                incomingFingerprint = fp,
                incomingSignature = sig,
                nowMs = acceptedAt + 400L,
                acceptedAppSource = "99",
                acceptedFingerprint = fp,
                acceptedSignature = sig,
                acceptedAtMs = acceptedAt
            )
        )
    }
}
