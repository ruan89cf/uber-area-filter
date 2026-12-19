package com.ligeirinho.filtrocorridas.driver

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.text.Text
import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.model.FilterConfig

/**
 * Roteador central que despacha a leitura da tela para o modulo correspondente (Uber ou 99):
 * - Em modo exclusivo (apenas 99 ou apenas Uber), especializa o pipeline sem heuristicas cruzadas.
 * - Em modo simultaneo (99 + Uber), arbitra janelas e cards pelos marcadores estruturais reais de cada app.
 */
object AppCaptureRouter {

    private val uberModule = UberCaptureModule()
    private val nineNineModule = NineNineCaptureModule()

    private val uberEstMarkerRegex = Regex("""\best\.?\s*(?:de\s*)?(?:r\$|rs|\$)""", RegexOption.IGNORE_CASE)
    private val uberRatingBadgeRegex = Regex("""\b[345][.,]\d{2}\s*\(\s*\d+\s*\)""")
    private val nineNineCorridasRegex = Regex("""\b\d+\s*corridas?\b""", RegexOption.IGNORE_CASE)

    fun parseActiveScreen(
        visionText: Text,
        bitmap: Bitmap?,
        screenWidth: Int,
        screenHeight: Int,
        config: FilterConfig,
        preferredAppSource: String? = null,
        uberWindowBounds: Rect? = null,
        ownBannerRange: IntRange? = null
    ): ParsedRideOffer? {
        val orderedLines = visionText.textBlocks
            .flatMap { it.lines }
            .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
            .map { it.text to it.boundingBox }

        return parseOrderedLines(
            orderedLines = orderedLines,
            bitmap = bitmap,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            config = config,
            preferredAppSource = preferredAppSource,
            uberWindowBounds = uberWindowBounds,
            ownBannerRange = ownBannerRange
        )
    }

    internal fun parseOrderedLines(
        orderedLines: List<Pair<String, Rect?>>,
        bitmap: Bitmap?,
        screenWidth: Int,
        screenHeight: Int,
        config: FilterConfig,
        preferredAppSource: String? = null,
        uberWindowBounds: Rect? = null,
        ownBannerRange: IntRange? = null
    ): ParsedRideOffer? {
        val cleanLines = if (ownBannerRange != null) {
            orderedLines.filter { (raw, box) ->
                if (box == null) return@filter true
                val centerY = (box.top + box.bottom) / 2
                if (centerY !in ownBannerRange) return@filter true
                val norm = TextNormalizer.normalize(raw)
                norm.contains("nao afeta") || norm.contains("afeta a ta")
            }
        } else {
            orderedLines
        }
        return when (CaptureMode.from(config)) {
            CaptureMode.NONE -> null

            // Especializacao total 99: sem heuristicas da Uber que possam bloquear formatos novos ("Taxa99" + "2 min (584 m)").
            // Com 1 app so, toda tela lida e desse app: as etapas da corrida (em viagem, "Voce cancelou a corrida",
            // tela inicial) tambem voltam, senao o painel de Ganhos nao ve cancelamentos nem aceites feitos na mao.
            CaptureMode.SINGLE_99 -> nineNineModule.parseOrderedLines(
                orderedLines = cleanLines,
                bitmap = bitmap,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                config = config,
                strictSingleApp = true,
                includeLifecycleStates = true
            )

            // Especializacao total Uber: sem interferencia da 99 (cobre 1o plano e pop-up em 2o plano)
            CaptureMode.SINGLE_UBER -> {
                val parsed = uberModule.tryParseOrderedLinesWithBounds(
                    orderedLines = cleanLines,
                    bitmap = bitmap,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    windowBounds = uberWindowBounds,
                    strictSingleApp = true
                )
                if (parsed != null && parsed.isRideOffer) {
                    parsed
                } else {
                    uberModule.parseLifecycleState(cleanLines, uberWindowBounds)
                }
            }

            // Modo simultaneo (99 + Uber ativos juntos)
            CaptureMode.DUAL -> parseDualSimultaneous(
                orderedLines = cleanLines,
                bitmap = bitmap,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                config = config,
                preferredAppSource = preferredAppSource,
                uberWindowBounds = uberWindowBounds
            )
        }
    }

    private fun parseDualSimultaneous(
        orderedLines: List<Pair<String, Rect?>>,
        bitmap: Bitmap?,
        screenWidth: Int,
        screenHeight: Int,
        config: FilterConfig,
        preferredAppSource: String?,
        uberWindowBounds: Rect?
    ): ParsedRideOffer? {
        val offerZoneLines = orderedLines.filter { (_, box) ->
            box == null || box.top >= (screenHeight * 0.24f).toInt()
        }
        val lowerZoneLines = orderedLines.filter { (_, box) ->
            box == null || box.top >= (screenHeight * 0.42f).toInt()
        }

        fun isNineNineMarker(norm: String): Boolean {
            return norm == "escolher" ||
                norm.contains("escolha uma") ||
                norm.contains("100% dos ganhos") ||
                norm.contains("nao afeta a ta") ||
                norm.contains("taxa99") ||
                norm.contains("taxa 99") ||
                norm.contains("/hora") ||
                norm.contains("tarifa base dinamica") ||
                norm.contains("perfil essencial") ||
                norm.contains("cpf e cartao") ||
                norm.contains("99 abastece") ||
                norm.startsWith("moto nova") ||
                nineNineCorridasRegex.containsMatchIn(norm)
        }

        fun isUberMarker(raw: String, norm: String): Boolean {
            return norm == "tenho interesse" ||
                norm == "exclusivo" ||
                norm == "verificado" ||
                uberEstMarkerRegex.containsMatchIn(norm) ||
                uberRatingBadgeRegex.containsMatchIn(raw)
        }

        val hasStrong99 = offerZoneLines.any { (raw, _) -> isNineNineMarker(TextNormalizer.normalize(raw)) }
        val hasLowerCard99 = lowerZoneLines.any { (raw, _) -> isNineNineMarker(TextNormalizer.normalize(raw)) }
        val hasStrongUber = offerZoneLines.any { (raw, _) -> isUberMarker(raw, TextNormalizer.normalize(raw)) }
        val hasLowerCardUber = lowerZoneLines.any { (raw, _) -> isUberMarker(raw, TextNormalizer.normalize(raw)) } &&
            !hasLowerCard99

        val tryUberFirst = preferredAppSource == "UBER" ||
            uberWindowBounds != null ||
            hasLowerCardUber ||
            (preferredAppSource != "99" && hasStrongUber && !hasStrong99)

        var triedUber = false
        if (tryUberFirst) {
            triedUber = true
            val uberOffer = uberModule.tryParseOrderedLinesWithBounds(
                orderedLines = orderedLines,
                bitmap = bitmap,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                windowBounds = uberWindowBounds,
                strictSingleApp = false
            )
            if (uberOffer != null && uberOffer.isRideOffer) {
                return uberOffer
            }
        }

        // Nunca bloqueia 99 por "X min (Y km/m)" (99 tambem usa "2 min (584 m)" e "6 min (2,4 km)")!
        val strictlyBlockedByUber = (hasLowerCardUber && !hasLowerCard99) ||
            (hasStrongUber && !hasStrong99 && (preferredAppSource == "UBER" || uberWindowBounds != null))

        var nineNineLifecycleFallback: ParsedRideOffer? = null
        if (!strictlyBlockedByUber) {
            val nineNineParsed = nineNineModule.parseOrderedLines(
                orderedLines = orderedLines,
                bitmap = bitmap,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                config = config,
                strictSingleApp = false,
                includeLifecycleStates = true
            )
            if (nineNineParsed != null) {
                val nineNineOwnsLifecycle = preferredAppSource != "UBER" || hasStrong99
                val isActionable = nineNineParsed.isRideOffer ||
                    (nineNineParsed.isContinuePrompt && (!nineNineParsed.isCancelledScreen || nineNineOwnsLifecycle)) ||
                    (nineNineParsed.isRatingScreen && nineNineOwnsLifecycle) ||
                    nineNineParsed.isCounterOfferEditor
                if (isActionable) {
                    return nineNineParsed
                }
                nineNineLifecycleFallback = nineNineParsed
            }
        }

        // Rede de seguranca: se a 99 estava em foco, primeiro verifica se e tela de ciclo da 99 (em viagem, avaliacao,
        // cancelada, mapa livre) ANTES do fallback da Uber, para nao confundir barra de navegacao da 99 ("3 min - 1 km",
        // "Finalizar corrida") com card da Uber sem preco.
        val hasUberOfferOverlayHint = hasStrongUber || uberWindowBounds != null ||
            (offerZoneLines.any { (raw, _) -> TextNormalizer.normalize(raw).let { it == "aceitar" || it.contains("tenho interesse") } } &&
                offerZoneLines.any { (raw, _) -> raw.contains("R$", ignoreCase = true) })

        if (preferredAppSource == "99" && !hasUberOfferOverlayHint) {
            (nineNineLifecycleFallback ?: nineNineModule.parseOrderedLines(
                orderedLines = orderedLines,
                bitmap = bitmap,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                config = config,
                strictSingleApp = false,
                includeLifecycleStates = true
            ))?.let { return it }
        }

        // Rede de seguranca: se a 99 estava em foco mas a Uber abriu card flutuante em 2o plano sem janela reportada pelo Android
        if (!triedUber) {
            val uberFallback = uberModule.tryParseOrderedLinesWithBounds(
                orderedLines = orderedLines,
                bitmap = bitmap,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                windowBounds = null,
                strictSingleApp = false
            )
            if (uberFallback != null && uberFallback.isRideOffer) {
                return uberFallback
            }
        }

        // Estado da tela (em viagem, cancelada, mapa livre): sempre, nao so com a trava ligada.
        // A trava decide sozinha se usa (DualRideCoordinator.isActive); o painel de Ganhos precisa sempre.
        if (preferredAppSource == "UBER" || uberWindowBounds != null) {
            uberModule.parseLifecycleState(orderedLines, uberWindowBounds)?.let { return it }
        }
        if (preferredAppSource == "99" || hasStrong99) {
            (nineNineLifecycleFallback ?: nineNineModule.parseOrderedLines(
                orderedLines = orderedLines,
                bitmap = bitmap,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                config = config,
                strictSingleApp = false,
                includeLifecycleStates = true
            ))?.let { return it }
        }

        return null
    }
}
