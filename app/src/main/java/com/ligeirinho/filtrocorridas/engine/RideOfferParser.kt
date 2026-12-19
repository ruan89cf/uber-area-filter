package com.ligeirinho.filtrocorridas.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.vision.text.Text
import kotlin.math.abs
import androidx.core.graphics.get

/**
 * Extrai ofertas (em espera ou em sequencia durante navegacao GPS), botao "Continuar aceitando solicitacoes",
 * tela de 5 estrelas ("Como foi sua corrida com Camila?"), etiqueta "Area de risco", R$/km, R$/h, KM total,
 * nota, enderecos limpos e localiza o botao de fechar ("X" circular ou "X Nao afeta a TA") combinando:
 * 1) Deteccao visual direta nos pixels do Bitmap (centro exato do circulo escuro com X branco em 6.3% ou 37.8%)
 * 2) BoundingBox do OCR quando o texto "Nao afeta a TA" esta visivel
 * 3) Lista multi-alvo (varredura topo + meio) para fechar a janela em 100% dos formatos!
 */
object RideOfferParser {

    private val acceptHints = listOf("aceitar", "aceitar corrida", "accept", "confirmar")
    private val continueHints = listOf(
        "continuar aceitando solicitacoes",
        "varias solicitacoes seguidas recusadas"
    )
    internal val COMMON_OWN_OVERLAY_MARKERS = listOf(
        "fora da area",
        "fora dos criterios",
        "dentro da area",
        "corrida entre zonas",
        "recusando",
        "recusa off",
        "aceitando",
        "voce decide",
        "aguardando leitura",
        "continuando online",
        "favoritar ",
        "salvo nos favoritos",
        "toque p/ salvar",
        "salvar rota nos favoritos",
        "algo deu errado agora",
        "toque aqui para marcar",
        "toque para marcar",
        "depois conte o que aconteceu",
        "embarque fora:",
        "destino fora:",
        "embarque e destino na area",
        "auto-recusa off",
        "zona proibida",
        "km total",
        "alerta de favorito",
        "/km •",
        "trava liberada",
        "aceitar se tocar",
        "aceito se tocar",
        "voce liberou",
        "depois da 99",
        "depois da uber",
        "encaixe apos",
        "lucro r$",
        "historico recente",
        "print silencioso",
        "limpar imagens",
        "prints salvos",
        "toque no card",
        "toque neste card",
        "emb:",
        "dest:",
        "embarque:",
        "destino:",
        "embarque ·",
        "destino ·",
        "confira os locais",
        "confira o embarque",
        "confira o destino",
        "na divisa:",
        "nao achado no mapa",
        "fora da area)",
        "/h liq",
        "/h lig",
        "/h liqg",
        "h liq.",
        "h lig.",
        "h liqg.",
        "depois da ",
        "local perto da divisa",
        "rua de divisa",
        "fora da lista de ruas",
        "bloqueado:",
        "permitida ",
        // card da Negocia ("Negocie: peca 24,30", "VOCE NEGOCIA", "NEGOCIANDO") - nunca ler como texto da 99
        "negocie",
        "voce negocia",
        "negociando",
        // linha do botao flutuante em corrida ("1 corrida 99") e o card cinza do transito
        "corrida 99",
        "corridas 99",
        "corrida uber",
        "corridas uber",
        "conferindo o transito",
        "conferindo transito",
        "ida e volta",
        "entre zonas",
        "retorno p/",
        "retorno a area",
        "leva p/",
        "volta p/",
        "rota real pior",
        "rota sai da area",
        "trajeto real",
        "conferindo trajeto",
        "rota sem resposta",
        "transito pior",
        "km reais",
        "a 99 dizia",
        "a uber dizia",
        "transito pesado",
        "transito ok",
        "transito agora",
        "transito sem resposta",
        "pausado",
        "duplo aceite bloquead",
        "em viagem (uber)",
        "em viagem (99)",
        "nas opcoes de corridas",
        "toque para selecionar uma",
        "conflito (",
        "busca real",
        "viagem real",
        "rota real",
        "local incerto",
        "zona ok:",
        "embarque duvidoso",
        "destino duvidoso",
        "destino aproximado",
        "conferindo rota",
        "conferindo...",
        "aceito se tocar",
        "ir p/ casa",
        "passarela ou endereco",
        "por dentro)",
        "por fora)",
        // Grade Fixa 4 Colunas (rotulos curtos do proprio card)
        "emb max",
        "emb real",
        "emb (real)",
        "emb n/lido",
        "min r$",
        "total real"
    )
    private val ownOverlayMarkers = COMMON_OWN_OVERLAY_MARKERS
    private val ratingScreenHints = listOf(
        "como foi sua corrida",
        "como foi a corrida",
        "avaliar como anonimo",
        "avaliacao anonima",
        "seu feedback sincero",
        "pode ajudar outros motoristas",
        "avalie",
        "avaliar passageiro",
        "enviar avaliacao",
        "deixe um elogio",
        // Sub-dialogos pos-corrida da 99 (1 estrela / lista de bloqueio / motivo)
        "adicionar passageiro",
        "lista de bloqueio",
        "bloquear passageiro",
        "a corrida foi pessima",
        "o que deu errado",
        "por favor, conte o que aconteceu",
        "voce nao recebera mais solicitacoes de corridas deste"
    )
    private val ratingScreenNegations = listOf(
        "avalie apos o termino",
        "avalie apos o fim",
        "apos o termino da corrida",
        "apos o fim da corrida"
    )
    private val activeRideHints = listOf(
        "cheguei",
        "iniciar corrida",
        "iniciar viagem",
        "deslize para iniciar",
        "passageiro a bordo",
        "finalizar corrida",
        "finalizar viagem",
        "ir para o passageiro",
        "em viagem",
        "chegada prevista",
        "a caminho do passageiro",
        "aguardando passageiro",
        // 99 (18/11): card logo depois do aceite e painel "Mais" da corrida em andamento (prints 59133-59135)
        "corrida aceita",
        "cancelar corrida",
        "recusar novas corridas",
        "gravacao inicia perto do embarque",
        // fim da viagem: "Vanessa chegou ao seu destino?"
        "chegou ao seu destino"
    )
    private val activeRideNegations = listOf(
        "outro motorista",
        "outro parceiro",
        "por outro",
        "mais disponivel",
        "indisponivel"
    )
    private val strongCancelledHints = listOf(
        "usuario cancelou",
        "passageiro cancelou",
        "remetente cancelou",
        "destinatario cancelou",
        "cliente cancelou",
        "voce cancelou a corrida",
        "voce cancelou a viagem",
        "voce cancelou a entrega",
        "corrida foi cancelada",
        "viagem foi cancelada",
        "entrega foi cancelada"
    )
    private val weakCancelledHints = listOf(
        "corrida cancelada",
        "viagem cancelada",
        "entrega cancelada",
        "solicitacao cancelada"
    )
    private val navHudSpeedRegex = Regex("""^\s*km/h\s*$""")

    private val nineNineIdleZeroFeeRegex = Regex("""\b0%\s+de\s+taxa(?!\s*99\b)\b""")

    private fun hasIdleHomeSignal(norms: List<String>): Boolean {
        val hasOfferCardTransition = norms.any { line ->
            line.contains("taxa99") ||
                line.contains("taxa 99") ||
                line.contains("tarifa base dinamica") ||
                line.contains("carregando")
        }
        return norms.any { line ->
            (!hasOfferCardTransition && line == "buscando") ||
                (nineNineIdleZeroFeeRegex.containsMatchIn(line) &&
                    !line.contains("taxa99") &&
                    !line.contains("taxa 99") &&
                    !line.contains("semanal")) ||
                nineNineTaTfRegex.containsMatchIn(line) ||
                nineNineIdleHomeHints.any { hint -> line.contains(hint) }
        }
    }

    private fun hasActiveNavigationHud(norms: List<String>, idleHome: Boolean): Boolean =
        !idleHome && norms.any { line ->
            (line.contains("chegada prevista") ||
                line.contains("iniciar corrida") ||
                line.contains("finalizar corrida") ||
                line.contains("ir para o passageiro") ||
                line.contains("a caminho do passageiro") ||
                line.contains("aguardando passageiro") ||
                line == "cheguei" ||
                navHudSpeedRegex.matches(line)) &&
                activeRideNegations.none { line.contains(it) }
        }

    private fun matchesCancelledScreen(norms: List<String>, idleHome: Boolean): Boolean {
        val hasStrong = norms.any { line ->
            val clean = TextNormalizer.withoutVoiceCancelShortcut(line)
            strongCancelledHints.any { clean.contains(it) }
        }
        if (hasStrong) return true
        if (hasActiveNavigationHud(norms, idleHome)) return false
        return norms.any { line ->
            val clean = TextNormalizer.withoutVoiceCancelShortcut(line)
            weakCancelledHints.any { clean.contains(it) }
        }
    }
    private val nineNineIdleHomeHints = listOf(
        "recompensas",
        "ganhos desta",
        "valor da ultima",
        "entrega moto",
        "area de alta demanda",
        "buscando somente",
        "buscando corridas",
        "procurando corridas"
    )
    // "TA: 80%" / "TF: 90%" sempre com fronteira de palavra — NUNCA substring solta "ta:" (senao casa com "Chegada previsTA:"!)
    private val nineNineTaTfRegex = Regex("""\bt[af]\s*:""")
    // Telas de pesquisa pos-avaliacao / motivo de cancelamento da 99 onde o fundo ainda deixa escapar "Chegada prevista"
    private val postRideSurveyHints = listOf(
        "compartilhar algum comentario",
        "gostou do local de embarque",
        "sobre a plataforma",
        "motivo do cancelamento"
    )

    private val currencyRegex = Regex("""(r\$|rs|\$)\s*(\d+([.,]\d{1,2})?)(\s*/\s*h(ora)?)?""", RegexOption.IGNORE_CASE)
    private val hourlyRateRegex = Regex("""(r\$|rs|\$)\s*(\d+([.,]\d{1,2})?)\s*/\s*h(?:ora)?(?:\b|$)""", RegexOption.IGNORE_CASE)
    private val distanceOrTimeRegex = Regex("""\b\d+([.,]\d+)?\s*(km|m|min|h)\b""", RegexOption.IGNORE_CASE)
    private val navBannerDistRegex = Regex("""^\d+([.,]\d+)?\s*(m|km)$""", RegexOption.IGNORE_CASE)
    private val legDistRegex = Regex("""\(\s*(\d+([.,]\d+)?)\s*(km[nr]?|m[nr]?)\b(?:\s*\))?""", RegexOption.IGNORE_CASE)
    private val legMinutesRegex = Regex("""\b(\d+)\s*min(?:uto[s]?)?\b""", RegexOption.IGNORE_CASE)
    private val minutesOnlyRegex = Regex("""^\s*(\d{1,3})\s*min(?:uto[s]?)?\s*$""", RegexOption.IGNORE_CASE)
    private val distanceOnlyRegex = Regex("""^\s*\(?\s*(\d+(?:[.,]\d+)?)\s*(km[nr]?|m[nr]?)\s*\)?\s*$""", RegexOption.IGNORE_CASE)
    private val surgeRegex = Regex("""\b\d+([.,]\d+)?\s*x\b""", RegexOption.IGNORE_CASE)
    private val ratingRegex = Regex("""\b([345][.,]\d{2})\b""")
    private val tripLegHeaderRegex = Regex(""".*\b\d+\s*min(?:uto[s]?)?\s*\(.*""", RegexOption.IGNORE_CASE)
    private val riskBadgeCleanRegex = Regex("""(?:[o09!•]\s*)?[aá]rea\s+de\s+risco\b""", RegexOption.IGNORE_CASE)
    private val ownOverlayChecklistLineRegex = Regex(
        """^[vx!]\s+(?:nota\s+\d|emb\.?\s+\d|embarque:|destino:|r\$\s*\d|passageiro novo)|\b[vx]\s+(?:nota\s+\d|emb\.?\s+\d|r\$\s*\d)"""
    )
    // Linha de combustivel do nosso proprio card ("R$ 1,69 de gasolina", "1,20 de etanol", ou "gasolina" solta).
    // Nunca casa com nomes reais de lugares como "Posto de Gasolina Passarela, Avenida Brasil,".
    internal val OWN_OVERLAY_FUEL_LINE_REGEX = Regex(
        """(?:r\$\s*\d|\d+[.,]\d{2})\s+(?:de\s+(?:gasolina|etanol|gnv|diesel|energia)\b|(?:gas|elet)\.(?:\s|$))|^\s*(?:gasolina|etanol|gnv|diesel|energia)\s*$""",
        RegexOption.IGNORE_CASE
    )

    /** Verdadeiro se a linha pertence ao nosso proprio overlay (usado no parser e no filtro de [NAO-RECONHECIDO]). */
    internal fun isOwnOverlayLine(raw: String, norm: String = TextNormalizer.normalize(raw)): Boolean =
        raw.contains("✔") ||
            raw.contains("✘") ||
            raw.contains("✓") ||
            raw.contains("✕") ||
            norm.contains("/km") ||
            norm.contains("xrecorder") ||
            norm.contains("gravado por") ||
            ownOverlayMarkers.any { norm.contains(it) } ||
            OWN_OVERLAY_FUEL_LINE_REGEX.containsMatchIn(norm) ||
            ownOverlayChecklistLineRegex.containsMatchIn(norm) ||
            norm == "on" ||
            norm == "pausa"
    // Numero de porta quebrado na linha seguinte ("DaLuz - Moda Feminina, Rua Sousa Barros,\n247")
    internal val WRAPPED_HOUSE_NUMBER_LINE_REGEX = Regex(
        """^(?:n[o°ºp9]?\.?\s*)?\d{1,5}[a-zA-Z]?(?:\s*[-–—/]\s*\d{1,5}[a-zA-Z]?)?$|^s\s*/?\s*n[o°º]?$""",
        RegexOption.IGNORE_CASE
    )
    private val passengerNameRegex = Regex("""como\s+foi\s+(?:sua\s+|a\s+)?corrida\s+com\s+([^?.\n!]+)""", RegexOption.IGNORE_CASE)
    private val uberEstBannerRegex = Regex("""\best\.?\s*(?:de\s*)?(?:r\$|rs|\$)""", RegexOption.IGNORE_CASE)
    private val uberRatingWithCountRegex = Regex("""\b[345][.,]\d{2}\s*\(\s*\d+\s*\)""")
    private val nineNineLegCountRegex = Regex("""\b\d+\s*corridas?\b""", RegexOption.IGNORE_CASE)

    fun parseFromOcr(
        visionText: Text,
        bitmap: Bitmap?,
        screenWidth: Int,
        screenHeight: Int,
        rejectHints: List<String>,
        strictSingleApp: Boolean = false
    ): ParsedRideOffer {
        val sortedLines = visionText.textBlocks
            .flatMap { it.lines }
            .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
            .map { it.text to it.boundingBox }

        return parseFromOrderedLines(
            sortedLines = sortedLines,
            bitmap = bitmap,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            rejectHints = rejectHints,
            strictSingleApp = strictSingleApp
        )
    }

    /** Titulo do aviso da 99, tolerante a ruido de OCR ("SeaUIdas", "solicitacÕes"). */
    internal fun isContinuePromptTitle(norm: String): Boolean =
        (norm.contains("solicitac") && norm.contains("recusadas") &&
            (norm.contains("varias") || norm.contains("seguidas"))) ||
            norm.contains("confirme se ainda quer receber") ||
            norm.contains("ainda quer receber solicitac") ||
            norm.contains("voce ainda esta conectado") ||
            norm.contains("voce ainda esta online") ||
            norm.contains("muitas solicitacoes recusadas") ||
            norm.contains("solicitacoes pausadas")

    /** Botao "Continuar aceitando solicitacoes" / "Continuar conectado" / "Ficar online" (99). */
    internal fun isContinueButtonText(norm: String): Boolean =
        norm.contains("continuar aceitando") ||
            norm.contains("continuar conectado") ||
            norm.contains("continuar online") ||
            norm.contains("continuar recebendo") ||
            norm.contains("manter conectado") ||
            norm.contains("ficar online") ||
            norm.contains("voltar a ficar online") ||
            (norm.startsWith("continuar") && norm.contains("solicitac"))

    /** Botao generico de confirmacao/dispensa ("Confirm", "Confirmar", "OK", "Entendi") usado pela 99 em telas de cancelamento/aviso. */
    internal fun isGenericConfirmDismissButton(norm: String): Boolean =
        norm == "confirm" ||
            norm == "confirmar" ||
            norm == "ok" ||
            norm == "ok entendi" ||
            norm == "entendi" ||
            norm == "continuar"

    /** Telas sensiveis onde NUNCA podemos clicar automaticamente em "Confirmar" (bloqueio de passageiro, Negocia, Pix, cancelar corrida). */
    private val unsafeConfirmScreenHints = listOf(
        "lista de bloqueio",
        "bloquear passageiro",
        "confirmar oferta",
        "sua oferta",
        "oferta feita pelo passageiro",
        "cancelar mesmo assim",
        "motivo do cancelamento",
        "conte o motivo",
        "via pix",
        "codigo qr",
        "resgate para",
        "transferencia",
        "sair da conta",
        "excluir conta"
    )

    internal fun parseFromOrderedLines(
        sortedLines: List<Pair<String, Rect?>>,
        bitmap: Bitmap?,
        screenWidth: Int,
        screenHeight: Int,
        rejectHints: List<String>,
        strictSingleApp: Boolean = false
    ): ParsedRideOffer {
        val normalizedRejectHints = rejectHints.map { TextNormalizer.normalize(it) }

        val texts = mutableListOf<String>()
        val textTops = mutableListOf<Int?>()
        var hasAcceptButton = false
        var hasPriceOrDistance = false
        var hasNaoAfetaTa = false
        var naoAfetaBox: Rect? = null
        var ocrTopCloseBox: Rect? = null
        var ocrMidCloseBox: Rect? = null
        var offerHeaderTop: Int? = null
        var hasTopNavigationText = false
        var ocrAcceptCenter: Pair<Float, Float>? = null
        var midAcceptCenter: Pair<Float, Float>? = null
        var ocrContinueCenter: Pair<Float, Float>? = null
        var ocrGenericConfirmCenter: Pair<Float, Float>? = null
        var continueDetected = false
        var hasDisconnectOption = false
        var hasUnsafeConfirmContext = false
        var hasPreFilteredUberBanner = false
        // Negocia: botao "Aceitar por R$X", fileira de valores sugeridos (lapis no fim) e a tela "Sua oferta"
        var acceptByBox: Rect? = null
        var counterRowBox: Rect? = null
        var editorPlusBox: Rect? = null
        var editorConfirmBox: Rect? = null
        var extractedCardPricePerKm: Double? = null
        var extractedCardPricePerKmTop: Int? = null
        val topTexts = mutableListOf<String>()
        val topTextTops = mutableListOf<Int?>()

        for ((rawText, box) in sortedLines) {
            val raw = rawText.trim()
            if (raw.isEmpty()) continue

            val norm = TextNormalizer.normalize(raw)
            if ((box == null || box.top >= screenHeight * 0.30f) &&
                (uberEstBannerRegex.containsMatchIn(norm) || uberRatingWithCountRegex.containsMatchIn(raw))
            ) {
                hasPreFilteredUberBanner = true
            }
            // Aviso "Varias solicitacoes seguidas recusadas" / botao "Continuar aceitando solicitacoes" / "Continuar conectado":
            // checado ANTES do filtro do nosso card (o marcador "aceitando" do selo ACEITANDO descartava
            // a linha do botao) e antes do corte de topo (o titulo do aviso fica em ~11% da altura).
            if (unsafeConfirmScreenHints.any { norm.contains(it) }) {
                hasUnsafeConfirmContext = true
            }
            if (norm == "desconectar" || norm == "ficar offline") {
                hasDisconnectOption = true
            }
            if (isContinuePromptTitle(norm)) {
                continueDetected = true
                continue
            }
            if (isContinueButtonText(norm) && (box == null || box.top > screenHeight * 0.55f)) {
                continueDetected = true
                if (box != null) {
                    ocrContinueCenter = box.exactCenterX() to box.exactCenterY()
                }
                continue
            }
            if (isGenericConfirmDismissButton(norm) && (box == null || box.top >= screenHeight * 0.68f)) {
                if (box != null && ocrGenericConfirmCenter == null) {
                    ocrGenericConfirmCenter = box.exactCenterX() to box.exactCenterY()
                } else if (box == null && ocrGenericConfirmCenter == null) {
                    ocrGenericConfirmCenter = (screenWidth * 0.50f) to (screenHeight * 0.905f)
                }
            }
            // C.3 (05/12): extrai o R$/km impresso no card da 99 ("R$1,74/km" em Y~52%) ANTES do filtro de "/km"
            // que descarta a linha do nosso proprio overlay (que fica no topo < 30% ou tem checklist/gasolina).
            if (extractedCardPricePerKm == null &&
                norm.contains("/km") &&
                (box == null || box.top >= screenHeight * 0.30f) &&
                !raw.contains("✔") && !raw.contains("✘") &&
                !raw.contains("✓") && !raw.contains("✕") &&
                !ownOverlayChecklistLineRegex.containsMatchIn(norm) &&
                !norm.contains("min ") && !norm.contains("lucro") && !norm.contains("gasolina") && !norm.contains("km total")
            ) {
                extractedCardPricePerKm = extractCardPricePerKm(listOf(raw))
                if (extractedCardPricePerKm != null) {
                    extractedCardPricePerKmTop = box?.top
                }
            }
            if (isOwnOverlayLine(raw, norm)) {
                continue
            }

            // 1. Detecta se existe a caixa preta de navegacao GPS no topo (ex: "289 m", "43 m")
            if (box != null && box.top < screenHeight * 0.22f && navBannerDistRegex.matches(norm)) {
                hasTopNavigationText = true
            }

            // 2. Detecta a pilula "X Nao afeta a TA" em qualquer altura (topo 6.3% ou meio 37.8%)
            if (norm.contains("nao afeta") || norm.contains("afeta a ta")) {
                hasNaoAfetaTa = true
                if (box != null) {
                    naoAfetaBox = box
                }
            }

            // 2b. Detecta o icone "X" isolado no canto direito (topo Y3.5%..13% ou meio Y25%..50%)
            if (box != null && isCloseButtonSymbol(raw) && box.left >= screenWidth * 0.78f) {
                if (ocrTopCloseBox == null && box.top >= screenHeight * 0.035f && box.bottom <= screenHeight * 0.13f) {
                    ocrTopCloseBox = box
                } else if (ocrMidCloseBox == null && box.top >= screenHeight * 0.25f && box.bottom <= screenHeight * 0.50f) {
                    ocrMidCloseBox = box
                }
            }

            // 3. Ignora o topo da tela (< 30%) para leitura de precos/notas/enderecos do card:
            // Isso impede 100% que o OCR leia o botao de saldo "R$ 0,00", nosso proprio card de status no topo
            // ou o nome da rua da barra preta de navegacao GPS como se fossem dados da corrida!
            if (box != null && box.top < screenHeight * 0.30f) {
                // O topo nao entra na leitura da oferta, mas as telas de fim ficam la em cima
                // ("Voce cancelou a corrida" a 8% da altura): guarda so para reconhecer a etapa
                topTexts.add(raw)
                topTextTops.add(box.top)
                continue
            }

            texts.add(raw)
            textTops.add(box?.top)

            if (box != null) {
                if (offerHeaderTop == null &&
                    (cardCategoryAnchorRegex.containsMatchIn(norm) || currencyRegex.containsMatchIn(fixCurrencyOcr(raw)))
                ) {
                    offerHeaderTop = box.top
                }
                if (acceptByBox == null && norm.startsWith("aceitar por")) {
                    acceptByBox = box
                } else if (acceptByBox != null && counterRowBox == null && box.top >= acceptByBox.bottom &&
                    currencyRegex.containsMatchIn(raw)
                ) {
                    counterRowBox = box
                }
                if (editorPlusBox == null && editorStepPlusRegex.matches(norm)) editorPlusBox = box
                if (editorConfirmBox == null && norm.contains("confirmar oferta")) editorConfirmBox = box
            }

            if (currencyRegex.containsMatchIn(fixCurrencyOcr(raw)) || distanceOrTimeRegex.containsMatchIn(raw)) {
                hasPriceOrDistance = true
            }

            if (acceptHints.any { norm == it || norm.startsWith("aceitar") } && !norm.contains("continuar")) {
                if (box == null || box.top > screenHeight * 0.68f) {
                    hasAcceptButton = true
                    if (box != null && ocrAcceptCenter == null) {
                        ocrAcceptCenter = box.exactCenterX() to box.exactCenterY()
                    }
                } else if (box.top >= screenHeight * 0.45f && midAcceptCenter == null) {
                    midAcceptCenter = box.exactCenterX() to box.exactCenterY()
                }
            }
        }

        // Card da 99 Moto desenhado na metade superior da tela (Y5%..Y52%, com "Taxa99" no topo e "Aceitar" ~Y52%)
        val hasTopNineNineOffer = topTexts.any {
            val n = TextNormalizer.normalize(it)
            n.contains("taxa99") || n.contains("taxa 99") || n.contains("tarifa base dinamica")
        }
        val isTopNineNineOffer = hasTopNineNineOffer && !hasAcceptButton && midAcceptCenter != null
        val effectiveTexts = if (isTopNineNineOffer) {
            hasAcceptButton = true
            ocrAcceptCenter = midAcceptCenter
            topTexts + texts
        } else {
            texts
        }
        val effectiveTextTops = if (isTopNineNineOffer) topTextTops + textTops else textTops
        val popupMinPriceTop = if (!isTopNineNineOffer && naoAfetaBox != null && naoAfetaBox.top > screenHeight * 0.25f) {
            naoAfetaBox.top - (screenHeight * 0.02f).toInt()
        } else {
            null
        }

        val fallbackAcceptTap = (screenWidth * 0.50f) to (screenHeight * 0.89f)
        val fallbackContinueTap = (screenWidth * 0.50f) to (screenHeight * 0.835f)

        // Botao generico "Confirm" / "Confirmar" / "OK" / "Entendi" no rodape de avisos da 99
        // (ex.: tela "Passageiro cancelou. TF nao afetada" com "Confirm" em Y=91%, ou tela com "Desconectar").
        // So ativa se NAO houver contexto sensivel (lista de bloqueio, Negocia, Pix, cancelar corrida).
        val rawStageNorms = (effectiveTexts + topTexts).map { TextNormalizer.normalize(it) }
        val looksLikeCancelScreen = matchesCancelledScreen(rawStageNorms, hasIdleHomeSignal(rawStageNorms))
        val safeGenericConfirm = !hasUnsafeConfirmContext &&
            ocrGenericConfirmCenter != null &&
            (continueDetected || hasDisconnectOption || looksLikeCancelScreen)
        val finalContinueDetected = !hasUnsafeConfirmContext && (continueDetected || safeGenericConfirm)
        val finalContinueTap = ocrContinueCenter
            ?: (if (safeGenericConfirm) ocrGenericConfirmCenter else null)
            ?: fallbackContinueTap

        val baseResult = buildOfferResult(
            texts = effectiveTexts,
            hasAcceptButton = hasAcceptButton,
            hasPriceOrDistance = hasPriceOrDistance,
            continueDetected = finalContinueDetected,
            hasNaoAfetaTa = hasNaoAfetaTa,
            hasPreFilteredUberBanner = hasPreFilteredUberBanner,
            strictSingleApp = strictSingleApp,
            normalizedRejectHints = normalizedRejectHints,
            rejectNode = null,
            rejectTapPoint = null,
            secondaryRejectTapPoint = null,
            rejectTapTargets = emptyList(),
            acceptNode = null,
            acceptTapPoint = ocrAcceptCenter ?: fallbackAcceptTap,
            continueNode = null,
            continueTapPoint = finalContinueTap,
            topTexts = topTexts,
            cardPricePerKmOverride = extractedCardPricePerKm,
            textTops = effectiveTextTops,
            popupMinPriceTop = popupMinPriceTop,
            cardPricePerKmTop = extractedCardPricePerKmTop,
            screenHeight = screenHeight
        )

        // Varredura de pixels do botao X so quando realmente e oferta da 99 (poupa CPU/bateria em tela ociosa)
        val result = if (baseResult.isRideOffer) {
            val rejectTargets = computeRobustRejectTargets(
                bitmap = bitmap,
                w = screenWidth,
                h = screenHeight,
                naoAfetaBox = naoAfetaBox,
                hasTopNavText = hasTopNavigationText,
                ocrTopCloseBox = ocrTopCloseBox,
                ocrMidCloseBox = ocrMidCloseBox,
                offerHeaderTop = offerHeaderTop
            )
            val primaryRejectTap = rejectTargets.firstOrNull() ?: ((screenWidth * 0.922f) to (screenHeight * 0.063f))
            baseResult.copy(rejectTapPoint = primaryRejectTap, rejectTapTargets = rejectTargets)
        } else {
            baseResult
        }

        return when {
            result.isCounterOfferEditor -> result.copy(
                editorValue = readEditorValue(topTexts + texts),
                editorPlusTap = editorPlusBox?.let { centerOf(it) },
                editorConfirmTap = editorConfirmBox?.let { centerOf(it) }
            )
            // Lapis = 4o botao da fileira de valores (prints 59192/59196: X = 87,7% da largura).
            // Sem a fileira lida, ela fica 6,3% da altura abaixo do centro do "Aceitar por R$X".
            result.isNegotiable -> {
                val row = counterRowBox
                val acc = acceptByBox
                val pencil = when {
                    row != null -> (screenWidth * PENCIL_X_FRACTION) to ((row.top + row.bottom) / 2f)
                    acc != null -> (screenWidth * PENCIL_X_FRACTION) to ((acc.top + acc.bottom) / 2f + screenHeight * 0.063f)
                    else -> null
                }
                result.copy(counterOfferPencilTap = pencil?.takeIf { it.second < screenHeight * 0.97f })
            }
            else -> result
        }
    }

    internal const val PENCIL_X_FRACTION = 0.877f

    // "+0,5" da tela "Sua oferta" (o OCR as vezes le "+O,5")
    private val editorStepPlusRegex = Regex("""^\+\s*[0oO]\s*[,.]\s*5$""")
    // Campo do valor: "R$23,9", "R$ 23,60", "R$|23,60" (cursor) ou so "23,60"
    private val editorFieldRegex = Regex(
        """^\s*(?:(?:r\$|rs|\$)\s*)?[|lI!]?\s*(\d{1,4}(?:[.,]\d{1,2})?)\s*[|lI!]?\s*$""",
        RegexOption.IGNORE_CASE
    )

    private fun centerOf(box: Rect): Pair<Float, Float> = ((box.left + box.right) / 2f) to ((box.top + box.bottom) / 2f)

    /** Valor do campo da tela "Sua oferta": a linha so com o valor, entre o titulo e "Confirmar oferta". */
    internal fun readEditorValue(texts: List<String>): Double? {
        val norms = texts.map { TextNormalizer.normalize(it) }
        val start = norms.indexOfFirst { it.startsWith("sua oferta") || it.contains("oferta feita pelo passageiro") }
        if (start < 0) return null
        val end = norms.indexOfFirst { it.contains("confirmar oferta") }.let { if (it < 0) texts.size else it }
        for (i in (start + 1) until end) {
            val line = fixCurrencyOcr(texts[i]).trim()
            if (line.startsWith("+") || line.startsWith("-") || line.startsWith("–")) continue
            val m = editorFieldRegex.find(line) ?: continue
            val v = m.groupValues[1].replace(",", ".").toDoubleOrNull() ?: continue
            if (v >= 2.0) return v
        }
        return null
    }

    private fun isCloseButtonSymbol(raw: String): Boolean {
        val t = raw.trim()
        return t.equals("x", ignoreCase = true) || t == "✕" || t == "×" || t == "✖"
    }

    /**
     * Decide os alvos de fechamento ("X" / "X Nao afeta a TA") sem travar em botoes flutuantes de terceiros
     * (ex.: XRecorder na borda direita em Y=44% quando o X real da 99 esta no topo em Y=7%).
     */
    internal fun selectRejectTargets(
        w: Int,
        h: Int,
        isGpsNavTopBar: Boolean,
        naoAfetaBox: Rect?,
        topCircleFound: Pair<Float, Float>?,
        midCircleFound: Pair<Float, Float>?,
        ocrTopCloseBox: Rect? = null,
        ocrMidCloseBox: Rect? = null,
        effectiveCardTop: Float? = null,
        defaultTopX: Float = w * 0.922f,
        defaultTopY: Float = h * 0.063f,
        defaultMidX: Float = w * 0.915f,
        defaultMidY: Float = h * 0.378f
    ): List<Pair<Float, Float>> {
        val topX = topCircleFound?.first ?: defaultTopX
        val topY = topCircleFound?.second ?: defaultTopY
        val validMidCircle = midCircleFound?.takeIf { (_, y) ->
            effectiveCardTop == null || y < effectiveCardTop - h * 0.004f
        }
        val validOcrMidBox = ocrMidCloseBox?.takeIf { box ->
            val cy = (box.top + box.bottom) / 2f
            effectiveCardTop == null || cy < effectiveCardTop - h * 0.004f
        }
        val midX = validMidCircle?.first
            ?: validOcrMidBox?.let { (it.left + it.right) / 2f }
            ?: defaultMidX
        val midY = validMidCircle?.second
            ?: validOcrMidBox?.let { (it.top + it.bottom) / 2f }
            ?: effectiveCardTop?.let { (it - h * 0.030f).coerceIn(h * 0.29f, h * 0.47f) }
            ?: defaultMidY

        // Se o OCR leu diretamente "Nao afeta a TA", usa a altura Y exata da pilula, sempre na direita segura,
        // e inclui alvo alternativo no lado esquerdo da pilula (onde fica o icone X na 99 em viagem) para retentativa.
        if (naoAfetaBox != null) {
            val exactY = (naoAfetaBox.top + naoAfetaBox.bottom) / 2f
            val safeRightX = if (exactY > h * 0.20f) midX else topX
            val leftIconX = (naoAfetaBox.left + 20f).coerceIn(w * 0.50f, w * 0.88f)
            return if (kotlin.math.abs(safeRightX - leftIconX) > 36f) {
                listOf(safeRightX to exactY, leftIconX to exactY)
            } else {
                listOf(safeRightX to exactY)
            }
        }

        if (!isGpsNavTopBar) {
            if (topCircleFound != null) {
                return listOf(topX to topY)
            }
            if (ocrTopCloseBox != null) {
                return listOf(centerOf(ocrTopCloseBox))
            }
            if (validOcrMidBox != null) {
                return listOf(centerOf(validOcrMidBox))
            }
            return listOf(defaultTopX to defaultTopY)
        }

        return listOf(midX to midY)
    }

    /**
     * Inspeciona os pixels reais do Bitmap + OCR para determinar O UNICO ponto cirurgico de fechamento:
     * - Sem barra preta do GPS no topo (modo espera): X = 92.2%, Y = 6.3% (jamais toca em 62.8% onde fica o saldo R$ 0,00
     *   e jamais toca no meio da tela apos o card fechar ou em botoes flutuantes de terceiros como XRecorder).
     * - Com barra preta do GPS no topo (em corrida ativa): X = 91.5%, Y = 37.8% acima do card (jamais toca em 6.3% no topo
     *   para NUNCA puxar/descer a barra preta de navegacao GPS!).
     */
    private fun computeRobustRejectTargets(
        bitmap: Bitmap?,
        w: Int,
        h: Int,
        naoAfetaBox: Rect?,
        hasTopNavText: Boolean,
        ocrTopCloseBox: Rect? = null,
        ocrMidCloseBox: Rect? = null,
        offerHeaderTop: Int? = null
    ): List<Pair<Float, Float>> {
        var isGpsNavTopBar = hasTopNavText

        var topCircleFound: Pair<Float, Float>? = null
        var midCircleFound: Pair<Float, Float>? = null
        var detectedCardTop: Float? = null

        if (bitmap != null && !bitmap.isRecycled && bitmap.width == w && bitmap.height == h) {
            // 1. Verifica se o topo da tela (x: 10%..45%, y: 5%..11%) tem a placa preta do GPS
            var darkTopPixels = 0
            var totalTopSampled = 0
            val yStartTop = (h * 0.05f).toInt().coerceIn(0, h - 1)
            val yEndTop = (h * 0.11f).toInt().coerceIn(0, h - 1)
            val xStartTop = (w * 0.10f).toInt().coerceIn(0, w - 1)
            val xEndTop = (w * 0.45f).toInt().coerceIn(0, w - 1)

            var y = yStartTop
            while (y < yEndTop) {
                var x = xStartTop
                while (x < xEndTop) {
                    val c = bitmap[x, y]
                    totalTopSampled++
                    if (Color.red(c) < 45 && Color.green(c) < 45 && Color.blue(c) < 45) {
                        darkTopPixels++
                    }
                    x += 6
                }
                y += 6
            }
            if (totalTopSampled > 0) {
                val ratio = darkTopPixels.toFloat() / totalTopSampled.toFloat()
                isGpsNavTopBar = ratio > 0.45f || hasTopNavText
            }

            // 2. Se NAO ha placa preta do GPS no topo, procura o circulo escuro X no canto superior direito
            if (!isGpsNavTopBar) {
                topCircleFound = findDarkButtonCentroid(
                    bitmap = bitmap,
                    xMin = (w * 0.86f).toInt(),
                    xMax = (w * 0.975f).toInt(),
                    yMin = (h * 0.035f).toInt(),
                    yMax = (h * 0.105f).toInt()
                )
            }

            // 3. Só varre o meio da tela (acima do card escuro) quando há sinal de card no meio
            // (barra GPS no topo, pilula "Nao afeta a TA" no meio ou "X" lido pelo OCR no meio).
            // Nunca executa o fallback solto 28%..49% abaixo do topo do card (evita travar em XRecorder/bolhas flutuantes).
            val hasMidCloseCue = isGpsNavTopBar ||
                (naoAfetaBox != null && (naoAfetaBox.top + naoAfetaBox.bottom) / 2f > h * 0.20f) ||
                ocrMidCloseBox != null
            if (hasMidCloseCue) {
                detectedCardTop = findNineNineDarkCardTopEdge(bitmap, w, h)
                val effectiveTop = listOfNotNull(detectedCardTop, offerHeaderTop?.toFloat()).minOrNull()
                if (effectiveTop != null) {
                    val bandMaxY = (effectiveTop - h * 0.008f).coerceIn(h * 0.28f, h * 0.50f).toInt()
                    val bandMinY = (effectiveTop - h * 0.095f).coerceIn(h * 0.24f, bandMaxY.toFloat()).toInt()
                    midCircleFound = findDarkButtonCentroid(
                        bitmap = bitmap,
                        xMin = (w * 0.84f).toInt(),
                        xMax = (w * 0.975f).toInt(),
                        yMin = bandMinY,
                        yMax = bandMaxY
                    )
                } else {
                    midCircleFound = findDarkButtonCentroid(
                        bitmap = bitmap,
                        xMin = (w * 0.85f).toInt(),
                        xMax = (w * 0.975f).toInt(),
                        yMin = (h * 0.28f).toInt(),
                        yMax = (h * 0.49f).toInt()
                    )
                }
            }
        }

        val effectiveCardTop = listOfNotNull(detectedCardTop, offerHeaderTop?.toFloat()).minOrNull()
        return selectRejectTargets(
            w = w,
            h = h,
            isGpsNavTopBar = isGpsNavTopBar,
            naoAfetaBox = naoAfetaBox,
            topCircleFound = topCircleFound,
            midCircleFound = midCircleFound,
            ocrTopCloseBox = ocrTopCloseBox,
            ocrMidCloseBox = ocrMidCloseBox,
            effectiveCardTop = effectiveCardTop
        )
    }

    /**
     * Detecta dinamicamente a borda superior do card escuro da 99 (#242830..#3A3F4A),
     * que sobe/desce conforme a quantidade de linhas do endereco (ex: 58407 vs 58409).
     */
    private fun findNineNineDarkCardTopEdge(bitmap: Bitmap, w: Int, h: Int): Float? {
        return try {
            val sampleXs = listOf(0.18f, 0.25f, 0.32f, 0.40f).map { (w * it).toInt().coerceIn(0, w - 1) }
            val startY = (h * 0.54f).toInt().coerceIn(0, h - 1)
            val endY = (h * 0.26f).toInt().coerceIn(0, h - 1)
            if (startY <= endY) return null

            fun isNineNineDarkCard(c: Int): Boolean {
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                return r in 26..75 && g in 28..80 && b in 34..90 && (maxC - minC) <= 24
            }

            // Confirma que a amostra inferior esta dentro do card escuro da 99
            val insideDarkCount = sampleXs.count { x -> isNineNineDarkCard(bitmap[x, startY]) }
            if (insideDarkCount < 3) return null

            var y = startY
            while (y >= endY) {
                val nonDarkCount = sampleXs.count { x ->
                    val c = bitmap[x, y]
                    val brightness = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
                    brightness >= 115 || !isNineNineDarkCard(c)
                }
                if (nonDarkCount >= 3) {
                    val verifyAbove = (y - (h * 0.012f).toInt()).coerceAtLeast(endY)
                    val stillNonDark = sampleXs.count { x ->
                        val c = bitmap[x, verifyAbove]
                        (Color.red(c) + Color.green(c) + Color.blue(c)) / 3 >= 115 || !isNineNineDarkCard(c)
                    }
                    if (stillNonDark >= 3) {
                        return y.toFloat()
                    }
                }
                y -= 4
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Encontra o centro geometrico (centroide) dos pixels cinza-escuro/preto (#22252A) do botao X da 99.
     */
    private fun findDarkButtonCentroid(
        bitmap: Bitmap,
        xMin: Int,
        xMax: Int,
        yMin: Int,
        yMax: Int
    ): Pair<Float, Float>? {
        val w = bitmap.width
        val h = bitmap.height
        val x0 = xMin.coerceIn(0, w - 1)
        val x1 = xMax.coerceIn(0, w - 1)
        val y0 = yMin.coerceIn(0, h - 1)
        val y1 = yMax.coerceIn(0, h - 1)

        var sumX = 0L
        var sumY = 0L
        var count = 0

        var y = y0
        while (y <= y1) {
            var x = x0
            while (x <= x1) {
                val c = bitmap[x, y]
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                // Cor exata do circulo/pilula escura da 99 (#22252A -> R:20..58, G:20..60, B:24..66)
                if (r in 20..58 && g in 20..60 && b in 24..66 && abs(r - g) <= 10) {
                    sumX += x
                    sumY += y
                    count++
                }
                x += 3
            }
            y += 3
        }

        // Precisa de pelo menos 45 pixels amostrados para confirmar que o botao escuro esta ali
        if (count >= 45) {
            return (sumX.toFloat() / count) to (sumY.toFloat() / count)
        }
        return null
    }

    private fun buildOfferResult(
        texts: List<String>,
        hasAcceptButton: Boolean,
        hasPriceOrDistance: Boolean,
        continueDetected: Boolean,
        hasNaoAfetaTa: Boolean,
        hasPreFilteredUberBanner: Boolean,
        strictSingleApp: Boolean,
        normalizedRejectHints: List<String>,
        rejectNode: AccessibilityNodeInfo?,
        rejectTapPoint: Pair<Float, Float>?,
        secondaryRejectTapPoint: Pair<Float, Float>?,
        rejectTapTargets: List<Pair<Float, Float>>,
        acceptNode: AccessibilityNodeInfo?,
        acceptTapPoint: Pair<Float, Float>?,
        continueNode: AccessibilityNodeInfo?,
        continueTapPoint: Pair<Float, Float>?,
        topTexts: List<String> = emptyList(),
        cardPricePerKmOverride: Double? = null,
        textTops: List<Int?> = emptyList(),
        popupMinPriceTop: Int? = null,
        cardPricePerKmTop: Int? = null,
        screenHeight: Int = 0
    ): ParsedRideOffer {
        val legs = extractLegsInfo(texts)
        val pickup = legs.pickup
        val dropoff = legs.dropoff
        val pickupDistKm = legs.pickupDistKm
        val dropoffDistKm = legs.dropoffDistKm
        val pickupMinutes = legs.pickupMinutes
        val dropoffMinutes = legs.dropoffMinutes
        val hasRiskBadge = legs.hasRiskBadge

        // KM Total = KM de Buscar (pickupDistKm) + KM de Levar (dropoffDistKm).
        // Quando os dois trechos (embarque + destino) foram lidos mas a distancia de UM deles falhou no OCR,
        // nao usa apenas o outro trecho como KM total (senao infla falsamente o R$/km).
        val totalDistKm = when {
            pickupDistKm != null && dropoffDistKm != null -> pickupDistKm + dropoffDistKm
            pickup != null && dropoff != null -> null
            else -> dropoffDistKm ?: pickupDistKm
        }

        val (rating, isNewPassenger) = extractPassengerRating(texts)
        val rawCardHourlyRate = extractHourlyRate(texts)
        val rawCardPricePerKm = cardPricePerKmOverride ?: extractCardPricePerKm(texts)
        val rawPrice = extractMainRidePriceInfo(
            texts = texts,
            textTops = textTops,
            popupMinPriceTop = popupMinPriceTop,
            cardPricePerKmTop = cardPricePerKmTop,
            screenHeight = screenHeight,
            cardPricePerKm = rawCardPricePerKm,
            totalDistKm = totalDistKm
        )
        val initialPrice = rawPrice?.first

        // Calculo Real de R$/h com piso fisico minimo por KM (evita "8 min para 12 km" ou R$/h < 8 lido errado)
        val waitMinutes = 2.0
        val sanitizedRawHourly = rawCardHourlyRate?.takeIf { it in 10.0..250.0 }
        // Descarta minutos obviamente corrompidos pelo OCR (ex: "2 min" lido como "200 min" para 1,6 km -> R$2/h)
        val validPickupMin = pickupMinutes?.takeIf { mins ->
            val maxReasonable = kotlin.math.max(35.0, (pickupDistKm ?: 2.0) * 12.0)
            mins in 0.5..maxReasonable
        }
        val validDropoffMin = dropoffMinutes?.takeIf { mins ->
            val maxReasonable = kotlin.math.max(70.0, (dropoffDistKm ?: 4.0) * 12.0)
            mins in 0.5..maxReasonable
        }
        val effPickupMin = when {
            validPickupMin != null && pickupDistKm != null -> kotlin.math.max(validPickupMin, pickupDistKm * 1.4)
            validPickupMin != null -> validPickupMin
            pickupDistKm != null && sanitizedRawHourly == null -> kotlin.math.max(2.0, pickupDistKm * 2.4)
            else -> null
        }
        val effDropoffMin = when {
            validDropoffMin != null && dropoffDistKm != null -> kotlin.math.max(validDropoffMin, dropoffDistKm * 1.4)
            validDropoffMin != null -> validDropoffMin
            dropoffDistKm != null && sanitizedRawHourly == null -> kotlin.math.max(2.0, dropoffDistKm * 2.4)
            else -> null
        }

        // Corrige R$ sem virgula quando o OCR perde o separador decimal ("R$ 5,40" -> "R$ 540")
        val estMinutesForPriceCheck = when {
            effPickupMin != null && effDropoffMin != null -> effPickupMin + effDropoffMin + waitMinutes
            totalDistKm != null && totalDistKm > 0.2 -> totalDistKm * 2.2 + waitMinutes
            else -> null
        }
        val expectedPrice = if (sanitizedRawHourly != null && estMinutesForPriceCheck != null) {
            sanitizedRawHourly * (estMinutesForPriceCheck / 60.0)
        } else {
            null
        }
        val ridePrice = recoverMissingDecimalPrice(
            rawValue = initialPrice,
            hasDecimal = rawPrice?.second ?: true,
            totalDistKm = totalDistKm,
            expectedPrice = expectedPrice
        )

        val pricePerKm = if (ridePrice != null && totalDistKm != null && totalDistKm > 0.1) {
            ridePrice / totalDistKm
        } else {
            null
        }

        val hourlyRate = if (ridePrice != null && ridePrice > 0.0) {
            when {
                effPickupMin != null && effDropoffMin != null && (effPickupMin + effDropoffMin) > 0.0 -> {
                    val totalMinWithWait = effPickupMin + effDropoffMin + waitMinutes
                    (ridePrice / totalMinWithWait) * 60.0
                }
                sanitizedRawHourly != null -> {
                    val baseMin = (ridePrice / sanitizedRawHourly) * 60.0
                    val totalMinWithWait = baseMin + waitMinutes
                    (ridePrice / totalMinWithWait) * 60.0
                }
                totalDistKm != null && totalDistKm > 0.1 -> {
                    val estDrivingMin = totalDistKm * 2.4 // ~25 km/h media urbana (buscar + levar)
                    val totalMinWithWait = estDrivingMin + waitMinutes
                    (ridePrice / totalMinWithWait) * 60.0
                }
                else -> sanitizedRawHourly
            }
        } else {
            sanitizedRawHourly
        }

        val normAll = texts.map { TextNormalizer.normalize(it) }
        val isTripRadarList = normAll.any {
            it == "escolher" || it.contains("escolha uma") || it.contains("99 abastece")
        }
        val hasStrongNineNineEvidence = normAll.any {
            it == "escolher" ||
                it.contains("100% dos ganhos") ||
                it.contains("nao afeta a ta") ||
                it.contains("taxa99") ||
                it.contains("taxa 99") ||
                it.contains("/hora") ||
                it.contains("tarifa base dinamica") ||
                it.contains("perfil essencial") ||
                it.contains("cpf e cartao") ||
                nineNineLegCountRegex.containsMatchIn(it)
        }
        val hasExclusivoBadge = normAll.any { it == "exclusivo" }
        val hasVerificadoBadge = normAll.any { it == "verificado" }
        val hasUberExclusiveMarker = !hasStrongNineNineEvidence &&
            (hasPreFilteredUberBanner ||
                normAll.any { line ->
                    uberEstBannerRegex.containsMatchIn(line) || line == "tenho interesse"
                } || (!strictSingleApp && hasExclusivoBadge && hasVerificadoBadge))
        val hasRealCardEvidence = (pickup != null && dropoff != null) ||
            (sanitizedRawHourly != null && ridePrice != null && pickup != null)
        val hasAcceptedOrActiveBanner = normAll.any {
            it.contains("corrida aceita") || it.contains("cheguei no embarque") ||
                it.contains("finalizar corrida") || it.contains("iniciar corrida")
        }
        // Corrida "Negocia" da 99: botao "Aceitar por R$X" e, embaixo dele, os valores sugeridos
        // para pedir mais ("R$22,19 R$23,24" + "R$24,30"; o lapis abre o teclado para digitar outro).
        val acceptByIdx = normAll.indexOfFirst { it.startsWith("aceitar por") }
        val isNegotiable = acceptByIdx >= 0 || normAll.any { it.startsWith("moto negocia") }
        val counterOfferPrices = if (acceptByIdx >= 0) {
            texts.drop(acceptByIdx + 1)
                .flatMap { line ->
                    currencyRegex.findAll(fixCurrencyOcr(line))
                        .mapNotNull { it.groupValues[2].replace(",", ".").toDoubleOrNull() }
                        .toList()
                }
                .filter { v -> ridePrice == null || (v > ridePrice + 0.009 && v <= ridePrice * 2.0) }
                .distinct()
                .sorted()
                .take(3)
        } else {
            emptyList()
        }
        // Tela "Sua oferta / Confirmar oferta" (lapis da Negocia, teclado aberto): nunca e oferta para tocar
        val isCounterOfferEditor = normAll.any {
            it.contains("confirmar oferta") || it.startsWith("sua oferta") || it.contains("oferta feita pelo passageiro")
        }
        val isOffer = !hasAcceptedOrActiveBanner &&
            !isCounterOfferEditor &&
            hasAcceptButton &&
            hasRealCardEvidence &&
            !isTripRadarList &&
            !hasUberExclusiveMarker &&
            hasPriceOrDistance

        // Etapas da corrida olham tambem o topo da tela (titulos de "cancelada" / avaliacao / em viagem)
        val normStage = normAll + topTexts.map { TextNormalizer.normalize(it) }
        val isRatingScreen = !isOffer && !continueDetected && normStage.any { line ->
            ratingScreenHints.any { hint -> line.contains(hint) } &&
                ratingScreenNegations.none { neg -> line.contains(neg) }
        }
        val ratingPassengerName = if (isRatingScreen) {
            extractRatingPassengerName(texts + topTexts)
        } else {
            null
        }

        val hasIdleHomeSignal = hasIdleHomeSignal(normStage)
        // "OK, corrida cancelada" fica fixo no mapa da 99 durante a viagem (atalho de voz): nao e cancelamento.
        // Mantem isCancelledScreen=true mesmo quando ha botao "Confirm" / "Continuar conectado" (isContinuePrompt=true),
        // para o RideLedgerTracker registrar o cancelamento nos Ganhos ANTES do auto-clique fechar o aviso!
        val isCancelledScreen = !isOffer && matchesCancelledScreen(normStage, hasIdleHomeSignal)

        val isPostRideSurvey = normStage.any { line ->
            postRideSurveyHints.any { hint -> line.contains(hint) }
        }
        val isInActiveRide = !isOffer && !continueDetected && !isRatingScreen && !isCancelledScreen &&
            !isPostRideSurvey && normStage.any { line ->
                activeRideHints.any { hint ->
                    line.contains(hint) &&
                        !(hasIdleHomeSignal && (hint == "chegada prevista" || hint == "gravacao inicia perto do embarque"))
                } &&
                    // "Corrida aceita por outro motorista" / "nao esta mais disponivel" nao e corrida sua
                    activeRideNegations.none { line.contains(it) }
            }

        val isIdleHomeScreen = !isOffer &&
            !continueDetected &&
            !isRatingScreen &&
            !isCancelledScreen &&
            !isInActiveRide &&
            hasIdleHomeSignal

        val addressCandidates = buildList {
            if (!dropoff.isNullOrBlank()) add(dropoff)
            if (!pickup.isNullOrBlank()) add(pickup)
            texts.distinct().forEach { line ->
                val norm = TextNormalizer.normalize(line)
                if (line.length >= 6 &&
                    line != dropoff &&
                    line != pickup &&
                    !acceptHints.any { norm == it } &&
                    !normalizedRejectHints.any { norm == it } &&
                    !currencyRegex.matches(line.trim())
                ) {
                    add(line)
                }
            }
        }

        val fingerprint = listOfNotNull(
            ridePrice?.toString(),
            rating?.toString(),
            if (isNewPassenger) "new" else null,
            pickup?.let { TextNormalizer.fingerprintKey(it) }?.ifBlank { null },
            dropoff?.let { TextNormalizer.fingerprintKey(it) }?.ifBlank { null }
        ).joinToString("|").ifEmpty { texts.take(6).joinToString("|") { TextNormalizer.fingerprintKey(it) } }

        return ParsedRideOffer(
            isRideOffer = isOffer,
            isContinuePrompt = continueDetected,
            isRatingScreen = isRatingScreen,
            ratingPassengerName = ratingPassengerName,
            isInActiveRide = isInActiveRide,
            hasRiskAreaBadge = hasRiskBadge,
            allTexts = texts,
            pickupAddress = pickup,
            dropoffAddress = dropoff,
            ridePrice = ridePrice,
            pickupDistanceKm = pickupDistKm,
            dropoffDistanceKm = dropoffDistKm,
            totalDistanceKm = totalDistKm,
            pricePerKm = pricePerKm,
            hourlyRate = hourlyRate,
            passengerRating = rating,
            isNewPassenger = isNewPassenger,
            addressCandidates = addressCandidates,
            rejectNode = rejectNode,
            rejectTapPoint = rejectTapPoint,
            secondaryRejectTapPoint = secondaryRejectTapPoint,
            rejectTapTargets = rejectTapTargets,
            hasNaoAfetaTaPill = hasNaoAfetaTa,
            acceptNode = acceptNode,
            acceptTapPoint = acceptTapPoint,
            continueNode = continueNode,
            continueTapPoint = continueTapPoint,
            fingerprint = fingerprint,
            isCancelledScreen = isCancelledScreen,
            isIdleHomeScreen = isIdleHomeScreen,
            estimatedPrice = if (ridePrice == null) expectedPrice?.takeIf { it in 3.0..400.0 } else null,
            pickupMinutes = pickupMinutes,
            dropoffMinutes = dropoffMinutes,
            isNegotiable = isOffer && isNegotiable,
            counterOfferPrices = if (isOffer) counterOfferPrices else emptyList(),
            isCounterOfferEditor = isCounterOfferEditor && !continueDetected,
            cardPricePerKm = rawCardPricePerKm,
            stageHeaderTexts = topTexts
        )
    }

    private fun extractRatingPassengerName(texts: List<String>): String? {
        for (line in texts) {
            val match = passengerNameRegex.find(line)
            if (match != null) {
                val name = match.groupValues[1].trim()
                if (name.isNotEmpty() && name.length <= 30) {
                    return name
                }
            }
        }
        return null
    }

    private val decimalPartRegex = Regex("""[.,]\d{1,2}\b""")

    /**
     * Recupera o separador decimal perdido pelo OCR em valores grandes sem virgula/ponto
     * (ex: "R$ 750" quando Est. R$3,41/km * 2,2km = R$7,50; ou "R$ 540" quando 2,1km = R$5,40).
     */
    internal fun recoverMissingDecimalPrice(
        rawValue: Double?,
        hasDecimal: Boolean,
        totalDistKm: Double?,
        expectedPrice: Double?
    ): Double? {
        val price = rawValue ?: return null
        if (hasDecimal || price < 100.0) return price
        val divided = kotlin.math.round((price / 100.0) * 100.0) / 100.0
        if (expectedPrice != null && expectedPrice > 1.0) {
            if (price > expectedPrice * 4.5 && divided in (expectedPrice * 0.45)..(expectedPrice * 2.2)) {
                return divided
            }
        }
        if (totalDistKm != null && totalDistKm > 0.2) {
            val rawPerKm = price / totalDistKm
            val divPerKm = divided / totalDistKm
            if (rawPerKm > 30.0 && divPerKm in 0.45..15.0) {
                return divided
            }
        }
        return price
    }

    private val currencyDoublePunctRegex = Regex("""(?<=\d)\s*[.,]\s*[.,]+\s*(?=[0-9Oo])""")
    private val currencyOcrRegex = Regex("""((?:r\$|rs|\$)\s*)([0-9Oo]{1,4}(?:[.,][0-9Oo]{1,2})?)""", RegexOption.IGNORE_CASE)
    private val ocrCurrencyAccentedSRegex = Regex("""(?<![A-Za-zÀ-ÿ])[RrKk][ŠšŞşŚś]\s*(?=[0-9Oo])""")
    private val ocrCurrencyKPrefixRegex = Regex("""(?<![A-Za-zÀ-ÿ])[Kk][Ss$]\s*(?=[0-9Oo])""")
    // Linha de preco da 99 onde o "R" foi cortado ("S7,40", "V7,20 1,x", "B8,50 1,7x"), nunca bate em nota "4,93 211 corridas"
    private val ocrCurrencyBareSPrefixRegex = Regex(
        """^\s*(?:[Ss]\s*(?=[0-9Oo]{1,3}[.,][0-9Oo]{2}(?:\s+[+*]?\d+(?:[.,]\d*)?x)?\s*$)|[BbVv]\s*(?=(?:[5-9]|[1-9][0-9Oo]{1,2})[.,][0-9Oo]{2}(?:\s+[+*]?\d+(?:[.,]\d*)?x)?\s*$|[0-9Oo]{1,3}[.,][0-9Oo]{2}\s+[+*]?\d+(?:[.,]\d*)?x\s*$))"""
    )

    /** "R$ 5O,00" -> "R$ 50,00", "R$7,.1O 1,4x" -> "R$7,10 1,4x", "RŠ1.20" / "K$5,00" -> "R$5,00", "S7,40" / "V7,20 1,x" -> "R$7,20 1,x". */
    internal fun fixCurrencyOcr(line: String): String {
        var withR = currencyDoublePunctRegex.replace(line, ",")
        withR = ocrCurrencyAccentedSRegex.replace(withR) { "R$" }
        withR = ocrCurrencyKPrefixRegex.replace(withR) { "R$" }
        withR = ocrCurrencyBareSPrefixRegex.replace(withR) { "R$" }
        return currencyOcrRegex.replace(withR) { m ->
            val num = m.groupValues[2]
            if (num.any { it.isDigit() }) m.groupValues[1] + num.replace('O', '0').replace('o', '0') else m.value
        }
    }

    private data class PriceCandidate(
        val index: Int,
        val value: Double,
        val hasDecimal: Boolean,
        val top: Int?
    )

    private val cardCategoryAnchorRegex = Regex(
        """^(?:99\s*)?(?:moto|pop|comfort|plus|entrega|negocia|taxi|uber\s*x|uberx|flash)\b""",
        RegexOption.IGNORE_CASE
    )

    private fun extractMainRidePriceInfo(
        texts: List<String>,
        textTops: List<Int?> = emptyList(),
        popupMinPriceTop: Int? = null,
        cardPricePerKmTop: Int? = null,
        screenHeight: Int = 0,
        cardPricePerKm: Double? = null,
        totalDistKm: Double? = null
    ): Pair<Double, Boolean>? {
        val headerEndIdx = texts.indices.firstOrNull { idx ->
            val raw = texts[idx]
            val norm = TextNormalizer.normalize(raw)
            tripLegHeaderRegex.matches(raw) || norm.startsWith("aceitar") || norm == "accept"
        } ?: texts.size

        val allCands = mutableListOf<PriceCandidate>()
        for (i in texts.indices) {
            val rawLine = texts[i]
            val line = fixCurrencyOcr(rawLine)
            val trimmed = line.trimStart()
            if (trimmed.startsWith("+")) continue
            val norm = TextNormalizer.normalize(line)
            if (norm.contains("/h") || norm.contains("tarifa") || norm.contains("taxa") ||
                norm.contains("liq") || norm.contains("lucro") || line.contains("•") || line.contains("★")
            ) {
                continue
            }
            val match = currencyRegex.find(line) ?: continue
            val valNum = match.groupValues[2].replace(",", ".").toDoubleOrNull()
            if (valNum != null && valNum >= 3.0) {
                allCands.add(
                    PriceCandidate(
                        index = i,
                        value = valNum,
                        hasDecimal = decimalPartRegex.containsMatchIn(match.groupValues[2]),
                        top = textTops.getOrNull(i)
                    )
                )
            }
        }
        if (allCands.isEmpty()) return null

        val headerCands = allCands.filter { it.index < headerEndIdx }
        var pool = if (headerCands.isNotEmpty()) headerCands else allCands
        if (pool.size == 1) return pool[0].value to pool[0].hasDecimal

        // Em pop-up da 99 (naoAfetaBox abaixo de Y25%), prioriza precos abaixo/alinhados ao card (ignora WhatsApp acima)
        if (popupMinPriceTop != null) {
            val belowPopup = pool.filter { it.top != null && it.top >= popupMinPriceTop }
            if (belowPopup.isNotEmpty()) pool = belowPopup
        }
        // Quando ainda houver 2+ valores no cabecalho, ancora em Moto/Pop/Entrega, R$/km ou Taxa99
        if (pool.size >= 2) {
            val catIdx = (0 until headerEndIdx).firstOrNull { idx ->
                cardCategoryAnchorRegex.containsMatchIn(TextNormalizer.normalize(texts[idx]))
            }
            if (catIdx != null) {
                val afterCat = pool.filter { it.index > catIdx }
                if (afterCat.isNotEmpty()) pool = afterCat
            }
        }
        if (pool.size >= 2 && cardPricePerKmTop != null && screenHeight > 0) {
            val nearRkm = pool.filter { it.top != null && abs(it.top - cardPricePerKmTop) <= screenHeight * 0.14f }
            if (nearRkm.isNotEmpty()) pool = nearRkm
        }
        if (pool.size >= 2) {
            val taxaIdx = (0 until headerEndIdx).firstOrNull { idx ->
                val n = TextNormalizer.normalize(texts[idx])
                n.contains("taxa99") || n.contains("taxa 99")
            }
            if (taxaIdx != null) {
                val nearTaxa = pool.filter { abs(it.index - taxaIdx) <= 2 }
                if (nearTaxa.isNotEmpty()) pool = nearTaxa
            }
        }
        if (pool.size >= 2 && cardPricePerKm != null && cardPricePerKm > 0.25 && totalDistKm != null && totalDistKm > 0.2) {
            val consistent = pool.filter { c ->
                val calc = c.value / totalDistKm
                abs(calc - cardPricePerKm) / cardPricePerKm <= 0.20
            }
            if (consistent.size == 1) pool = consistent
        }
        val best = pool.first()
        return best.value to best.hasDecimal
    }

    private val cardPricePerKmRegex = Regex("""(?:R\$|RS|R5|K\$)\s*(\d{1,2}[.,]\d{1,2})\s*/\s*km\b""", RegexOption.IGNORE_CASE)

    private fun extractCardPricePerKm(texts: List<String>): Double? {
        for (rawLine in texts) {
            val line = fixCurrencyOcr(rawLine)
            val norm = TextNormalizer.normalize(line)
            if (norm.contains("min ") || norm.contains("lucro") || norm.contains("gasolina")) continue
            val match = cardPricePerKmRegex.find(line) ?: continue
            val value = match.groupValues[1].replace(",", ".").toDoubleOrNull()
            if (value != null && value in 0.30..30.0) {
                return value
            }
        }
        return null
    }

    private fun extractHourlyRate(texts: List<String>): Double? {
        for (line in texts) {
            val match = hourlyRateRegex.find(line) ?: continue
            val value = match.groupValues[2].replace(",", ".").toDoubleOrNull()
            if (value != null && value in 10.0..250.0) {
                return value
            }
        }
        return null
    }

    private fun extractPassengerRating(texts: List<String>): Pair<Double?, Boolean> {
        var isNew = false
        var fallbackRating: Double? = null
        for (line in texts) {
            val norm = TextNormalizer.normalize(line)
            if (norm.contains("passageiro novo")) {
                isNew = true
            }
            if (norm.contains("nota ") || norm.contains("emb ") || norm.contains("embarque") || norm.contains("destino") || norm.contains("/h")) {
                continue
            }
            val cleaned = line
                .replace(currencyRegex, " ")
                .replace(surgeRegex, " ")
                .replace(distanceOrTimeRegex, " ")

            val match = ratingRegex.find(cleaned)
            if (match != null) {
                val value = match.groupValues[1].replace(",", ".").toDoubleOrNull()
                if (value != null && value in 3.0..5.0) {
                    if (norm.contains("corrida")) {
                        return value to isNew
                    }
                    if (fallbackRating == null) fallbackRating = value
                }
            }
        }
        return fallbackRating to isNew
    }

    private data class LegsExtractResult(
        val pickup: String?,
        val dropoff: String?,
        val pickupDistKm: Double?,
        val dropoffDistKm: Double?,
        val pickupMinutes: Double?,
        val dropoffMinutes: Double?,
        val hasRiskBadge: Boolean
    )

    // Icone redondo do trecho (verde = embarque, laranja = destino) que o OCR le como letra/simbolo
    // logo antes dos minutos. Visual novo da 99 (18/11): "O6 min (2,7 km)", "O 4 min", "O6min", "9 4 min".
    private val legIconGluedRegex = Regex("""^\s*[OoQ](?=\d{1,3}\s*min)""", RegexOption.IGNORE_CASE)
    private val legIconLooseRegex = Regex("""^\s*(?:[A-Za-z]|[^\w\s(]{1,2})\s+(?=\d{1,3}\s*min)""", RegexOption.IGNORE_CASE)
    private val legPinNineLooseRegex = Regex("""^\s*9\s+(?=\d{1,2}\s*min)""", RegexOption.IGNORE_CASE)

    /** Tira o icone do trecho lido como texto ("O6 min (2,7 km)" -> "6 min (2,7 km)"). */
    internal fun stripLegIconNoise(raw: String): String {
        var s = raw.trim()
        // "3 mirn (1 km)" / "5 rnin": o OCR troca "in" por "irn"/"rn" (19/11 15:58 a oferta inteira foi ignorada)
        s = legMinTypoRegex.replace(s, "min")
        // "a10 min (7,1 km)": letra solta grudada antes do numero
        s = legLetterBeforeMinutesRegex.replace(s, "")
        s = legIconGluedRegex.replace(s, "")
        s = legIconLooseRegex.replace(s, "")
        s = legPinNineLooseRegex.replace(s, "")
        return s
    }

    private val legMinTypoRegex = Regex("""(?<=\d\s?)(?:mirn|m1rn|rnin|rnirn)(?=\s*\()""", RegexOption.IGNORE_CASE)
    // "a10 min (7,1 km)" / "HA2 min (1 km)": 1 ou 2 letras do icone do trecho grudadas antes do numero
    private val legLetterBeforeMinutesRegex = Regex("""^[A-Za-z]{1,2}(?=\d{1,3}\s*min)""")

    private val legFiveAsSRegex = Regex("""^\s*[Ss]\s*(min(?:uto[s]?)?\s*\()""", RegexOption.IGNORE_CASE)
    // Minutos ilegiveis mas km lido ("J min (1,4 km)", "min (2,9 km)"): vira "0 min" = tempo desconhecido
    // (minutos 0 sao descartados no R$/h, que passa a usar o km). Sem isso a corrida inteira era ignorada.
    private val legUnreadableMinutesRegex = Regex("""^\s*(?:[A-Za-z]{1,2}\s*)?(min(?:uto[s]?)?\s*\(\s*\d)""", RegexOption.IGNORE_CASE)

    private val spacedDecimalRegex = Regex("""(\d)\s*([.,])\s*(\d)""")
    private val doublePunctDecimalRegex = Regex("""(\d)\s*[.,]{2}\s*(\d)""")
    private val leadingDotDecimalRegex = Regex("""(?<=[\s(\-•·*])[.,](\d)""")
    private val ocrKmUnitTypoRegex = Regex("""(?<=\d\s?)(?:knm|kmn|kmr|krn|krm|kn)\b""", RegexOption.IGNORE_CASE)
    private val minOcrDigitsRegex = Regex("""\b([0-9Il|!Oo]{1,3})\s*(min(?:uto[s]?)?)""", RegexOption.IGNORE_CASE)
    private val distOcrDigitsRegex = Regex("""\(\s*([0-9Il|!Oo]+(?:[.,][0-9Il|!Oo]+)?)\s*(km[nr]?|m[nr]?)\b(?:\s*\))?""", RegexOption.IGNORE_CASE)
    private val ocrOneCharsRegex = Regex("""[Il|!]""")
    private val ocrZeroCharsRegex = Regex("""[Oo]""")

    private fun normalizeLegOcrNoise(raw: String): String {
        var s = stripLegIconNoise(raw)
        // "S min (3,1 km)": o 5 lido como S (so quando e o trecho inteiro "N min (X km)")
        s = legFiveAsSRegex.replace(s) { m -> "5 ${m.groupValues[1]}" }
        s = legUnreadableMinutesRegex.replace(s) { m -> "0 ${m.groupValues[1]}" }
        // "(1.,8 km)" -> "(1,8 km)", "(.8 km)" -> "(0,8 km)", "(1.5 knm)" -> "(1.5 km)"
        s = s.replace(doublePunctDecimalRegex, "$1,$2")
        s = s.replace(leadingDotDecimalRegex, "0,$1")
        s = s.replace(ocrKmUnitTypoRegex, "km")
        s = s.replace(spacedDecimalRegex, "$1$2$3")
        // Digitos trocados por letras parecidas antes de "min": I/l/|/! -> 1 e O/o -> 0 ("1O min", "l2 min")
        s = s.replace(minOcrDigitsRegex) { m ->
            val rawNum = m.groupValues[1]
            if (rawNum.any { it.isDigit() } || rawNum.all { it in "Il|!" }) {
                val digits = rawNum.replace(ocrOneCharsRegex, "1").replace(ocrZeroCharsRegex, "0")
                "$digits ${m.groupValues[2]}"
            } else {
                m.value
            }
        }
        s = s.replace(distOcrDigitsRegex) { m ->
            val rawNum = m.groupValues[1]
            val normUnit = if (m.groupValues[2].lowercase().startsWith("km")) "km" else "m"
            val hadCloseParen = m.value.trimEnd().endsWith(")")
            val close = if (hadCloseParen) ")" else ""
            if (rawNum.any { it.isDigit() }) {
                val fixedNum = rawNum.replace(ocrOneCharsRegex, "1").replace(ocrZeroCharsRegex, "0")
                "($fixedNum $normUnit$close"
            } else if (normUnit != m.groupValues[2]) {
                "($rawNum $normUnit$close"
            } else {
                m.value
            }
        }
        return s
    }

    /**
     * Limpa digito de pino "9" colado sem espaco antes dos minutos ("92 min (731 m)" -> 2.0 min).
     */
    internal fun sanitizeGluedPinMinutes(rawMin: Double?, distKm: Double?): Double? {
        if (rawMin == null || distKm == null || rawMin < 90.0 || rawMin > 99.0) return rawMin
        val stripped = rawMin - 90.0
        val maxPlausibleForPin9 = maxOf(25.0, distKm * 15.0)
        val maxReasonableStripped = maxOf(15.0, distKm * 12.0)
        return if (rawMin > maxPlausibleForPin9 && stripped in 1.0..maxReasonableStripped) stripped else rawMin
    }

    /**
     * Recupera virgula perdida pelo OCR em distancias em km sem separador decimal quando a velocidade
     * seria fisicamente impossivel (ex.: "14 min (73 km)" = 312 km/h -> 7,3 km; "8 min (43 km)" -> 4,3 km).
     */
    internal fun recoverMissingDecimalKm(rawNum: Double, rawToken: String, unit: String, minutes: Double?): Double {
        if (!unit.startsWith("km") || rawToken.contains('.') || rawToken.contains(',')) return rawNum
        if (rawNum !in 10.0..999.0 || minutes == null || minutes !in 1.0..60.0) return rawNum
        val hours = minutes / 60.0
        val speedKmh = rawNum / hours
        if (speedKmh > 110.0) {
            val div = rawNum / 10.0
            val divSpeed = div / hours
            if (divSpeed in 4.0..95.0) return div
        }
        return rawNum
    }

    private fun extractLegsInfo(texts: List<String>): LegsExtractResult {
        val legAddresses = mutableListOf<String?>()
        val legDistances = mutableListOf<Double?>()
        val legMinutes = mutableListOf<Double?>()
        var hasRiskBadge = false

        for (t in texts) {
            // "Área de risco" (o OCR as vezes le "9ÁTea de risco")
            if (TextNormalizer.normalize(t).contains("ea de risco")) {
                hasRiskBadge = true
            }
        }

        // Pre-normaliza uma unica vez por linha e combina cabecalhos quebrados ("2 min" + "(584 m)")
        val preNormalized = texts.map { normalizeLegOcrNoise(it) }
        val normalizedTexts = ArrayList<String>(preNormalized.size)
        var idx = 0
        while (idx < preNormalized.size) {
            val cur = preNormalized[idx]
            val next = if (idx + 1 < preNormalized.size) preNormalized[idx + 1] else null
            if (minutesOnlyRegex.matches(cur) && next != null && distanceOnlyRegex.matches(next)) {
                normalizedTexts.add("$cur $next")
                idx += 2
            } else {
                normalizedTexts.add(cur)
                idx++
            }
        }

        var i = 0
        while (i < normalizedTexts.size) {
            val line = normalizedTexts[i].trim()
            if (tripLegHeaderRegex.matches(line)) {
                val minMatch = legMinutesRegex.find(line)
                val rawMin = minMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()

                val distMatch = legDistRegex.find(line)
                val rawToken = distMatch?.groupValues?.getOrNull(1)
                val rawNum = rawToken?.replace(",", ".")?.toDoubleOrNull()
                val unit = distMatch?.groupValues?.getOrNull(3)?.lowercase()

                val rawDistKm = if (rawNum != null && unit != null) {
                    if (unit.startsWith("m")) rawNum / 1000.0 else rawNum
                } else {
                    null
                }
                val parsedMin = sanitizeGluedPinMinutes(rawMin, rawDistKm)
                val parsedDist = if (rawNum != null && unit != null) {
                    val fixedNum = recoverMissingDecimalKm(rawNum, rawToken, unit, parsedMin)
                    if (unit.startsWith("m")) fixedNum / 1000.0 else fixedNum
                } else {
                    null
                }
                legDistances.add(parsedDist)
                legMinutes.add(parsedMin)

                val addrParts = mutableListOf<String>()
                var j = i + 1
                while (j < normalizedTexts.size && addrParts.size < 3) {
                    val rawCandidate = normalizedTexts[j].trim()
                    val norm = TextNormalizer.normalize(rawCandidate)
                    if (tripLegHeaderRegex.matches(rawCandidate) ||
                        acceptHints.any { norm == it || norm.startsWith("aceitar") } ||
                        norm.contains("taxa99") ||
                        norm.contains("taxa 99") ||
                        norm.contains("perfil essencial") ||
                        norm.contains("cpf e cartao")
                    ) {
                        break
                    }
                    val cleaned = rawCandidate.replace(riskBadgeCleanRegex, "").trim()
                    val lastAddr = addrParts.lastOrNull().orEmpty().trimEnd()
                    val isWrappedNumber = addrParts.isNotEmpty() &&
                        WRAPPED_HOUSE_NUMBER_LINE_REGEX.matches(cleaned) &&
                        (lastAddr.endsWith(",") || !lastAddr.any { it.isDigit() })
                    val isCommaContinuation = addrParts.isNotEmpty() &&
                        lastAddr.endsWith(",") &&
                        cleaned.length >= 3 &&
                        cleaned.any { it.isLetterOrDigit() }
                    if (cleaned.length >= 4 || isWrappedNumber || isCommaContinuation) {
                        addrParts.add(cleaned)
                    }
                    j++
                }
                val joinedAddr = if (addrParts.isNotEmpty()) {
                    LearnedPlaces.stripTrailingEdgeNoise(addrParts.joinToString(" ")).takeIf { it.isNotBlank() }
                } else {
                    null
                }
                legAddresses.add(joinedAddr)
                i = j
            } else {
                i++
            }
        }
        return LegsExtractResult(
            pickup = legAddresses.getOrNull(0),
            dropoff = if (legAddresses.size > 2) legAddresses.lastOrNull() else legAddresses.getOrNull(1),
            pickupDistKm = legDistances.getOrNull(0),
            dropoffDistKm = if (legDistances.size > 2) {
                legDistances.drop(1).filterNotNull().takeIf { it.isNotEmpty() }?.sum()
            } else {
                legDistances.getOrNull(1)
            },
            pickupMinutes = legMinutes.getOrNull(0),
            dropoffMinutes = if (legMinutes.size > 2) {
                legMinutes.drop(1).filterNotNull().takeIf { it.isNotEmpty() }?.sum()
            } else {
                legMinutes.getOrNull(1)
            },
            hasRiskBadge = hasRiskBadge
        )
    }
}
