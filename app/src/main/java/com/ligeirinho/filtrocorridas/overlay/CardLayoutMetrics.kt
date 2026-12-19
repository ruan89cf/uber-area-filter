package com.ligeirinho.filtrocorridas.overlay

import kotlin.math.roundToInt

/**
 * Calculos responsivos do card de notificacao (puro Kotlin, testavel em JVM).
 * Garante leitura limpa sem texto cortado/sumindo em qualquer resolucao (320 dp a tablet),
 * qualquer escala de fonte do Android e nos 3 tamanhos escolhidos pelo motorista (Compacto/Normal/Grande).
 */
object CardLayoutMetrics {

    enum class SizePreset(val levelScale: Float) {
        COMPACT(0.86f), // 0 = Compacto: simbolo, valores e motivo principal
        NORMAL(0.98f),  // 1 = Normal: metricas, combustivel/lucro, resumo e detalhes completos
        LARGE(1.08f);   // 2 = Grande: tudo maior, sem estourar largura nem cobrir o botao Aceitar

        companion object {
            fun fromScale(scale: Int?): SizePreset = when (scale ?: 1) {
                0 -> COMPACT
                2 -> LARGE
                else -> NORMAL
            }
        }
    }

    enum class AnchorMode {
        BELOW_TOP_X,
        TOP_OVER_GPS
    }

    fun resolveAnchorMode(
        appSource: String?,
        rejectTapYFraction: Float?,
        inActiveRide: Boolean,
        hasNaoAfetaTaPill: Boolean
    ): AnchorMode {
        // Fail-safe absoluto: se existe X real no topo (< 22% da altura), NUNCA cobrir o X!
        if (rejectTapYFraction != null && rejectTapYFraction < 0.22f) return AnchorMode.BELOW_TOP_X
        if (appSource.equals("UBER", ignoreCase = true)) return AnchorMode.TOP_OVER_GPS
        if (rejectTapYFraction != null && rejectTapYFraction >= 0.22f) return AnchorMode.TOP_OVER_GPS
        if (inActiveRide && hasNaoAfetaTaPill) return AnchorMode.TOP_OVER_GPS
        return AnchorMode.BELOW_TOP_X
    }

    data class Spec(
        val preset: SizePreset,
        val cardWidthDp: Float,
        val cardInnerWidthDp: Float,
        val padHDp: Int,
        val padTopDp: Int,
        val padBottomDp: Int,
        val topOffsetDp: Int,
        val accentBarDp: Int,
        val textScale: Float,
        val badgeDp: Int,
        val voiceMicDp: Int,
        val inlineCheckDp: Int,
        val titleDp: Float,
        val chipDp: Float,
        val statusDp: Float,
        val heroDp: Float,
        val reasonDp: Float,
        val metricsDp: Float,
        val fuelDp: Float,
        val checksDp: Float,
        val detailDp: Float,
        val maxDetailLines: Int,
        val detailMaxLinesPerRow: Int,
        val reasonMaxLines: Int,
        val heroMetaDp: Float,
        val gridValueDp: Float,
        val gridSubDp: Float,
        val alertDp: Float,
        val showFuelRow: Boolean,
        val showAddressPair: Boolean,
        val showCompactExtraReason: Boolean
    )

    fun compute(
        screenWidthDp: Float,
        screenHeightDp: Float,
        fontScale: Float,
        bannerScale: Int?,
        anchorMode: AnchorMode = AnchorMode.BELOW_TOP_X
    ): Spec {
        val preset = SizePreset.fromScale(bannerScale)
        val safeW = screenWidthDp.coerceAtLeast(280f)
        val safeH = screenHeightDp.coerceAtLeast(480f)

        // Telas estreitas (320-360 dp) aproveitam 96% da largura; telas muito largas limitam a 460 dp.
        val widthFrac = when {
            safeW <= 360f -> 0.96f
            safeW >= 480f -> 0.90f
            else -> 0.94f
        }
        val cardWidthDp = (safeW * widthFrac).coerceAtMost(460f)

        // Adapta a fonte a largura/altura real da tela e segura a escala de sistema para nunca explodir o HUD.
        val widthFactor = (safeW / 390f).coerceIn(0.80f, 1.06f)
        val heightFactor = when {
            safeH < 640f -> 0.90f
            safeH < 720f -> 0.95f
            else -> 1.0f
        }
        val sysFontFactor = fontScale.coerceIn(0.90f, 1.10f)
        val scaleBase = widthFactor * heightFactor * sysFontFactor
        val sf = preset.levelScale * scaleBase

        val isCompactH = safeH < 800f
        val accentBarDp = 6
        val padHDp = if (isCompactH) (if (preset == SizePreset.COMPACT) 10 else 11) else (if (preset == SizePreset.COMPACT) 12 else 13)
        val padTopDp = if (isCompactH) 7 else (if (preset == SizePreset.LARGE) 9 else 8)
        val padBottomDp = if (isCompactH) 6 else (if (preset == SizePreset.LARGE) 8 else 7)
        val cardInnerWidthDp = (cardWidthDp - accentBarDp - padHDp * 2).coerceAtLeast(200f)

        val topOffsetDp = when (anchorMode) {
            AnchorMode.TOP_OVER_GPS -> 6
            AnchorMode.BELOW_TOP_X -> when {
                safeH < 660f -> 36
                safeH < 760f -> 49
                else -> 54
            }
        }

        val inlineCheckDp = when (preset) {
            SizePreset.COMPACT -> if (isCompactH) 26 else 28
            SizePreset.NORMAL -> if (isCompactH) 27 else 30
            SizePreset.LARGE -> if (isCompactH) 28 else 31
        }

        val heroBase = when (preset) {
            SizePreset.COMPACT -> if (isCompactH) 18.5f else 21.5f
            SizePreset.NORMAL -> if (isCompactH) 20.5f else 24.5f
            SizePreset.LARGE -> if (isCompactH) 22.2f else 27.4f
        }
        val heroDp = (heroBase * scaleBase).coerceIn(17f, 30f)

        return Spec(
            preset = preset,
            cardWidthDp = cardWidthDp,
            cardInnerWidthDp = cardInnerWidthDp,
            padHDp = padHDp,
            padTopDp = padTopDp,
            padBottomDp = padBottomDp,
            topOffsetDp = topOffsetDp,
            accentBarDp = accentBarDp,
            textScale = sf,
            badgeDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 19f else 21f) * scaleBase).roundToInt().coerceIn(18, 26)
                SizePreset.NORMAL -> ((if (isCompactH) 20f else 22f) * scaleBase).roundToInt().coerceIn(18, 27)
                SizePreset.LARGE -> ((if (isCompactH) 21f else 24f) * scaleBase).roundToInt().coerceIn(19, 28)
            },
            voiceMicDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 19f else 20f) * scaleBase).roundToInt().coerceIn(18, 24)
                SizePreset.NORMAL -> ((if (isCompactH) 19f else 21f) * scaleBase).roundToInt().coerceIn(18, 25)
                SizePreset.LARGE -> ((if (isCompactH) 20f else 22f) * scaleBase).roundToInt().coerceIn(18, 26)
            },
            inlineCheckDp = inlineCheckDp,
            titleDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 12.2f else 13.5f) * scaleBase).coerceIn(11.5f, 16.0f)
                SizePreset.NORMAL -> ((if (isCompactH) 12.8f else 14.2f) * scaleBase).coerceIn(11.8f, 16.5f)
                SizePreset.LARGE -> ((if (isCompactH) 13.4f else 15.2f) * scaleBase).coerceIn(12.2f, 17.0f)
            },
            chipDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 8.8f else 9.4f) * scaleBase).coerceIn(8.5f, 11.2f)
                SizePreset.NORMAL -> ((if (isCompactH) 9.0f else 9.8f) * scaleBase).coerceIn(8.6f, 11.5f)
                SizePreset.LARGE -> ((if (isCompactH) 9.2f else 10.2f) * scaleBase).coerceIn(8.8f, 11.8f)
            },
            statusDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 8.4f else 9.0f) * scaleBase).coerceIn(8.2f, 11.0f)
                SizePreset.NORMAL -> ((if (isCompactH) 8.6f else 9.2f) * scaleBase).coerceIn(8.4f, 11.2f)
                SizePreset.LARGE -> ((if (isCompactH) 8.8f else 9.6f) * scaleBase).coerceIn(8.5f, 11.5f)
            },
            heroDp = heroDp,
            reasonDp = ((if (isCompactH) 10.6f else 11.6f) * scaleBase).coerceIn(10.0f, 15.2f),
            metricsDp = when (preset) {
                SizePreset.COMPACT -> 10.0f
                SizePreset.NORMAL -> ((if (isCompactH) 10.4f else 11.8f) * scaleBase).coerceIn(10.0f, 14.0f)
                SizePreset.LARGE -> ((if (isCompactH) 10.8f else 12.4f) * scaleBase).coerceIn(10.2f, 14.5f)
            },
            fuelDp = when (preset) {
                SizePreset.COMPACT -> 9.8f
                SizePreset.NORMAL -> ((if (isCompactH) 10.3f else 11.4f) * scaleBase).coerceIn(9.8f, 13.5f)
                SizePreset.LARGE -> ((if (isCompactH) 10.6f else 12.0f) * scaleBase).coerceIn(10.0f, 14.0f)
            },
            checksDp = when (preset) {
                SizePreset.COMPACT -> 9.8f
                SizePreset.NORMAL -> ((if (isCompactH) 10.3f else 11.4f) * scaleBase).coerceIn(9.8f, 13.5f)
                SizePreset.LARGE -> ((if (isCompactH) 10.6f else 12.0f) * scaleBase).coerceIn(10.0f, 14.0f)
            },
            detailDp = when (preset) {
                SizePreset.COMPACT -> 10.0f
                SizePreset.NORMAL -> ((if (isCompactH) 10.4f else 11.5f) * scaleBase).coerceIn(10.0f, 13.8f)
                SizePreset.LARGE -> ((if (isCompactH) 10.7f else 12.3f) * scaleBase).coerceIn(10.2f, 14.2f)
            },
            maxDetailLines = when (preset) {
                SizePreset.COMPACT -> 0
                SizePreset.NORMAL -> 1
                SizePreset.LARGE -> 2
            },
            detailMaxLinesPerRow = 1,
            reasonMaxLines = 1,
            heroMetaDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 8.4f else 9.0f) * scaleBase).coerceIn(8.0f, 10.6f)
                SizePreset.NORMAL -> ((if (isCompactH) 8.8f else 9.6f) * scaleBase).coerceIn(8.2f, 11.2f)
                SizePreset.LARGE -> ((if (isCompactH) 9.2f else 10.2f) * scaleBase).coerceIn(8.5f, 11.8f)
            },
            gridValueDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 10.4f else 11.2f) * scaleBase).coerceIn(9.5f, 13.0f)
                SizePreset.NORMAL -> ((if (isCompactH) 11.2f else 12.4f) * scaleBase).coerceIn(10.0f, 14.2f)
                SizePreset.LARGE -> ((if (isCompactH) 11.8f else 13.4f) * scaleBase).coerceIn(10.5f, 15.2f)
            },
            gridSubDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 8.2f else 8.8f) * scaleBase).coerceIn(7.8f, 10.4f)
                SizePreset.NORMAL -> ((if (isCompactH) 8.6f else 9.4f) * scaleBase).coerceIn(8.0f, 11.0f)
                SizePreset.LARGE -> ((if (isCompactH) 9.0f else 10.0f) * scaleBase).coerceIn(8.2f, 11.6f)
            },
            alertDp = when (preset) {
                SizePreset.COMPACT -> ((if (isCompactH) 9.6f else 10.2f) * scaleBase).coerceIn(9.2f, 12.2f)
                SizePreset.NORMAL -> ((if (isCompactH) 10.0f else 10.8f) * scaleBase).coerceIn(9.5f, 12.8f)
                SizePreset.LARGE -> ((if (isCompactH) 10.4f else 11.5f) * scaleBase).coerceIn(9.8f, 13.6f)
            },
            showFuelRow = preset != SizePreset.COMPACT,
            showAddressPair = preset != SizePreset.COMPACT,
            showCompactExtraReason = preset == SizePreset.COMPACT
        )
    }

    /** Decide se a pilula de status cabe confortavelmente na mesma linha do titulo ou deve descer para linha propria. */
    fun statusFitsInline(
        innerWidthPx: Float,
        fixedLeftPx: Float,
        titleWidthPx: Float,
        statusWidthPx: Float,
        voiceMicPx: Float,
        gapPx: Float
    ): Boolean {
        if (statusWidthPx <= 0f) return true
        // Permite reducao suave de ate ~14% no titulo antes de jogar o status para a segunda faixa,
        // garantindo que nem o titulo nem o status sejam cortados na lateral.
        val minTitlePx = minOf(titleWidthPx * 0.86f, innerWidthPx * 0.62f)
        val needed = fixedLeftPx + minTitlePx + voiceMicPx + statusWidthPx + gapPx
        return needed <= innerWidthPx
    }

    /** Ajusta o tamanho da fonte de dois textos lado a lado (ex.: preco + R$/h) para caber sem cortar. */
    fun fitPairFontDp(
        baseDp: Float,
        minDp: Float,
        leftPxAtBase: Float,
        rightPxAtBase: Float,
        gapPx: Float,
        innerWidthPx: Float
    ): Float {
        val total = leftPxAtBase + rightPxAtBase + gapPx
        if (total <= innerWidthPx || total <= 0f) return baseDp
        val availableForText = (innerWidthPx - gapPx).coerceAtLeast(1f)
        val textSum = (leftPxAtBase + rightPxAtBase).coerceAtLeast(1f)
        val ratio = availableForText / textSum
        return (baseDp * ratio).coerceIn(minDp, baseDp)
    }

    /** Decide se combustivel + lucro ficam na mesma linha (com possivel reducao leve) ou empilham em 2 linhas. */
    data class PairLayout(val fontDp: Float, val stackVertically: Boolean)

    fun resolveFuelRowLayout(
        baseDp: Float,
        minInlineDp: Float,
        leftPxAtBase: Float,
        rightPxAtBase: Float,
        gapPx: Float,
        innerWidthPx: Float
    ): PairLayout {
        if (leftPxAtBase <= 0f || rightPxAtBase <= 0f) {
            return PairLayout(baseDp, stackVertically = false)
        }
        val total = leftPxAtBase + rightPxAtBase + gapPx
        if (total <= innerWidthPx) return PairLayout(baseDp, stackVertically = false)
        val fitted = fitPairFontDp(baseDp, minInlineDp, leftPxAtBase, rightPxAtBase, gapPx, innerWidthPx)
        val scaledTotal = (leftPxAtBase + rightPxAtBase) * (fitted / baseDp) + gapPx
        return if (scaledTotal <= innerWidthPx * 1.01f) {
            PairLayout(fitted, stackVertically = false)
        } else {
            PairLayout(baseDp, stackVertically = true)
        }
    }

    /**
     * Ajusta o tamanho da fonte de um unico texto (ex.: celula da Grade Fixa 4 Colunas)
     * para caber em 1 linha sem reticencias dentro de [maxWidthPx].
     */
    fun fitSingleLineDp(
        baseDp: Float,
        minDp: Float,
        textPxAtBase: Float,
        maxWidthPx: Float
    ): Float {
        val safeMin = minDp.coerceAtMost(baseDp)
        if (textPxAtBase <= 0f || maxWidthPx <= 0f) return baseDp
        if (textPxAtBase <= maxWidthPx) return baseDp
        val ratio = maxWidthPx / textPxAtBase
        return (baseDp * ratio).coerceIn(safeMin, baseDp)
    }

    /** Troca espacos internos de um chip por NBSP para nunca quebrar no meio (ex.: "✘ Emb\n0,6km"). */
    fun keepTogether(text: String): String = text.trim().replace(' ', '\u00A0')
}
