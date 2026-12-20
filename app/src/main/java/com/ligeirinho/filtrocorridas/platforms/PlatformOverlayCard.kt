package com.ligeirinho.filtrocorridas.platforms

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Saida visual desacoplada para o coordenador de plataformas externas (injetavel em testes JVM).
 */
interface PlatformOverlaySink {
    fun show(
        cards: List<TrackedPlatformCard>,
        profile: PlatformProfile,
        goals: PlatformGoalSnapshot,
        completeness: ParseCompleteness,
        prePublishCheck: () -> Boolean
    )

    fun dismissImmediate()

    /**
     * Retorna retangulos na tela ocupados pelo overlay (incluindo janela transitoria de 100 ms
     * apos dismissImmediate para impedir vazamento residual no OCR da Moto).
     */
    fun currentExclusionRects(nowMonotonicMs: Long): List<OcrRect>
}

/**
 * Card informativo SOMENTE LEITURA para outras plataformas (selo BETA visivel no card).
 *
 * - TYPE_ACCESSIBILITY_OVERLAY com FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE (nunca intercepta toques).
 * - Usa PlatformOfferEvaluator para colorir pelas metas do motorista (respeitando tema escuro e daltonismo).
 * - Exibe R$, km, R$/km, R$/h SOMENTE quando duracao real existir, lucro estimado (+ margem % opcional),
 *   selo de pedidos agrupados e lista multi-cartao (ate 3 linhas).
 */
class PlatformOverlayCard(
    private val context: Context,
    private val monotonicClock: () -> Long = { SystemClock.elapsedRealtime() }
) : PlatformOverlaySink {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dismissEpoch = AtomicLong(0L)

    @Volatile
    private var rootView: LinearLayout? = null

    @Volatile
    private var badgeView: TextView? = null

    @Volatile
    private var headerTitleView: TextView? = null

    @Volatile
    private var headerTagView: TextView? = null

    @Volatile
    private var bodyContainer: LinearLayout? = null

    @Volatile
    private var footerNoteView: TextView? = null

    @Volatile
    private var lastBoundsOnScreen: OcrRect? = null

    @Volatile
    private var dismissedAtMonotonicMs: Long = Long.MIN_VALUE

    override fun show(
        cards: List<TrackedPlatformCard>,
        profile: PlatformProfile,
        goals: PlatformGoalSnapshot,
        completeness: ParseCompleteness,
        prePublishCheck: () -> Boolean
    ) {
        if (cards.isEmpty()) {
            dismissImmediate()
            return
        }
        val expectedEpoch = dismissEpoch.get()
        val runnable = Runnable {
            if (dismissEpoch.get() != expectedEpoch || !prePublishCheck()) {
                return@Runnable
            }
            attachOrUpdateOnMain(cards, profile, goals, completeness, prePublishCheck)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run()
        } else {
            mainHandler.post(runnable)
        }
    }

    override fun dismissImmediate() {
        dismissEpoch.incrementAndGet()
        dismissedAtMonotonicMs = monotonicClock()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            removeViewNowOnMain()
        } else {
            mainHandler.postAtFrontOfQueue { removeViewNowOnMain() }
        }
    }

    override fun currentExclusionRects(nowMonotonicMs: Long): List<OcrRect> {
        val currentView = rootView
        if (currentView != null && currentView.isAttachedToWindow) {
            val loc = IntArray(2)
            currentView.getLocationOnScreen(loc)
            val w = currentView.width
            val h = currentView.height
            if (w > 0 && h > 0) {
                val rect = OcrRect(loc[0], loc[1], loc[0] + w, loc[1] + h)
                lastBoundsOnScreen = rect
                return listOf(rect)
            }
        }
        val prev = lastBoundsOnScreen ?: return emptyList()
        val elapsedSinceDismiss = nowMonotonicMs - dismissedAtMonotonicMs
        return if (elapsedSinceDismiss in 0L..TRANSIENT_EXCLUSION_MS) {
            listOf(prev)
        } else {
            emptyList()
        }
    }

    private fun removeViewNowOnMain() {
        val view = rootView ?: return
        val loc = IntArray(2)
        runCatching {
            if (view.isAttachedToWindow && view.width > 0 && view.height > 0) {
                view.getLocationOnScreen(loc)
                lastBoundsOnScreen = OcrRect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
            }
        }
        rootView = null
        badgeView = null
        headerTitleView = null
        headerTagView = null
        bodyContainer = null
        footerNoteView = null
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun attachOrUpdateOnMain(
        cards: List<TrackedPlatformCard>,
        profile: PlatformProfile,
        goals: PlatformGoalSnapshot,
        completeness: ParseCompleteness,
        prePublishCheck: () -> Boolean
    ) {
        if (!prePublishCheck()) return

        var container = rootView
        if (container == null) {
            container = buildContainerView()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(42)
            }
            if (!prePublishCheck()) return
            val added = runCatching { windowManager.addView(container, params) }.isSuccess
            if (!added) return
            rootView = container
        }

        renderContent(cards, profile, goals, completeness)
        container.post {
            if (container.isAttachedToWindow && container.width > 0 && container.height > 0) {
                val loc = IntArray(2)
                container.getLocationOnScreen(loc)
                lastBoundsOnScreen = OcrRect(loc[0], loc[1], loc[0] + container.width, loc[1] + container.height)
            }
        }
    }

    private fun buildContainerView(): LinearLayout {
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dp(12)
            val padV = dp(9)
            setPadding(padH, padV, padH, padV)
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val pill = TextView(context).apply {
            text = BADGE_LABEL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        badgeView = pill
        headerRow.addView(pill)

        val title = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerTitleView = title
        headerRow.addView(title)

        val tag = TextView(context).apply {
            text = READ_ONLY_TAG
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        }
        headerTagView = tag
        headerRow.addView(tag)

        outer.addView(headerRow)

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(5), 0, 0)
        }
        bodyContainer = body
        outer.addView(body)

        val footer = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            visibility = View.GONE
            setPadding(0, dp(4), 0, 0)
        }
        footerNoteView = footer
        outer.addView(footer)

        return outer
    }

    private fun renderContent(
        cards: List<TrackedPlatformCard>,
        profile: PlatformProfile,
        goals: PlatformGoalSnapshot,
        completeness: ParseCompleteness
    ) {
        val evaluated = cards.map { PlatformOfferEvaluator.evaluate(it.offer, profile, goals) }
        val dominantVerdict = when {
            evaluated.any { it.verdict == OfferVerdict.GOOD } && evaluated.size > 1 -> OfferVerdict.GOOD
            evaluated.size == 1 -> evaluated[0].verdict
            evaluated.any { it.verdict == OfferVerdict.BAD } -> OfferVerdict.BAD
            evaluated.any { it.verdict == OfferVerdict.PARTIAL } -> OfferVerdict.PARTIAL
            else -> OfferVerdict.MEDIUM
        }
        val theme = resolveCardTheme(dominantVerdict, goals.darkThemeEnabled, goals.colorBlindMode)

        rootView?.background = GradientDrawable().apply {
            setColor(theme.bgColor)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(2), theme.accentColor)
        }
        badgeView?.apply {
            setTextColor(theme.badgeTextColor)
            background = GradientDrawable().apply {
                setColor(theme.accentColor)
                cornerRadius = dp(6).toFloat()
            }
        }
        val countSuffix = if (evaluated.size > 1) " · ${evaluated.size} ofertas" else ""
        headerTitleView?.apply {
            text = "${profile.displayName}$countSuffix"
            setTextColor(theme.titleColor)
        }
        headerTagView?.setTextColor(theme.mutedColor)

        val body = bodyContainer ?: return
        body.removeAllViews()

        if (evaluated.size == 1) {
            renderSingleOfferBody(body, evaluated[0], goals, theme)
        } else {
            val displayItems = evaluated.take(MAX_MULTI_CARDS_DISPLAYED)
            for ((idx, item) in displayItems.withIndex()) {
                val glyph = verdictGlyph(item.verdict)
                val lineView = TextView(context).apply {
                    setTextColor(theme.primaryTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    text = "$glyph ${formatCardSummary(item.offer, prefix = "#${idx + 1} ")}"
                    if (idx > 0) setPadding(0, dp(3), 0, 0)
                }
                body.addView(lineView)
            }
        }

        val hasPartial = completeness == ParseCompleteness.PARTIAL_USABLE ||
            evaluated.any { it.offer.completeness == ParseCompleteness.PARTIAL_USABLE }
        val hasUncertainAddOn = evaluated.any { it.offer.payout.hasUncertainAddOns }
        val notes = buildList {
            if (evaluated.size == 1 && evaluated[0].failReasons.isNotEmpty()) {
                add(evaluated[0].failReasons.joinToString(" · "))
            }
            if (hasPartial) add("Leitura parcial")
            if (hasUncertainAddOn) add("+R$ adicional separado")
        }
        val footer = footerNoteView
        if (footer != null) {
            if (notes.isNotEmpty()) {
                footer.text = notes.joinToString(" · ")
                footer.setTextColor(theme.footerColor)
                footer.visibility = View.VISIBLE
            } else {
                footer.visibility = View.GONE
            }
        }
    }

    private fun renderSingleOfferBody(
        body: LinearLayout,
        item: EvaluatedOffer,
        goals: PlatformGoalSnapshot,
        theme: OverlayTheme
    ) {
        val offer = item.offer
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val priceStr = offer.payout.primaryCents?.let { PlatformTextParsing.formatBrlFromCents(it) } ?: "R$ —"
        val sepAddOn = offer.payout.separateAddOnsCents
        val priceLabel = if (sepAddOn > 0) {
            "$priceStr (+${PlatformTextParsing.formatBrlFromCents(sepAddOn)})"
        } else {
            priceStr
        }
        val priceView = TextView(context).apply {
            text = "${verdictGlyph(item.verdict)} $priceLabel"
            setTextColor(theme.primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(priceView)

        val distMeters = offer.distance.effectiveTotalMeters
        if (distMeters != null) {
            val distStr = if (distMeters >= 1000) {
                String.format(Locale.US, "%.1f km", distMeters / 1000.0).replace('.', ',')
            } else {
                "$distMeters m"
            }
            topRow.addView(TextView(context).apply {
                text = distStr
                setTextColor(theme.mutedColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
            })
        }
        body.addView(topRow)

        val pillsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        val orderedTokens = goals.cardMetricOrder
            .split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("km", "hour", "min", "profit") }

        val ratePerMin = if (goals.showRatePerMin) {
            val cents = offer.payout.primaryCents?.takeIf { it > 0 }
            val sec = offer.duration.effectiveTotalSeconds?.takeIf { it > 0 }
            if (cents != null && sec != null) {
                (cents.toDouble() / 100.0) / (sec.toDouble() / 60.0)
            } else null
        } else null

        for (token in orderedTokens) {
            when (token) {
                "km" -> offer.pricePerKmReais?.let { perKm ->
                    pillsRow.addView(metricChip(String.format(Locale.US, "R$ %.2f/km", perKm).replace('.', ','), item.perKmStatus, goals, theme))
                }
                // R$/h SOMENTE quando duracao real > 0 existir — jamais sintetico.
                "hour" -> (if (goals.useNetHourlyRate) item.netHourlyReais ?: offer.hourlyRateReais else offer.hourlyRateReais)?.let { hourly ->
                    pillsRow.addView(metricChip(String.format(Locale.US, "R$ %.0f/h", hourly), item.hourlyStatus, goals, theme))
                }
                // R$/min SOMENTE quando ligado E duracao real > 0 existir.
                "min" -> ratePerMin?.let { perMin ->
                    pillsRow.addView(metricChip(String.format(Locale.US, "R$ %.2f/min", perMin).replace('.', ','), item.hourlyStatus, goals, theme))
                }
                "profit" -> if (goals.cardMetricOrder.startsWith("profit")) {
                    item.netProfitReais?.let { profit ->
                        val shortLabel = String.format(Locale.US, "Líq R$ %.2f", profit).replace('.', ',')
                        pillsRow.addView(metricChip(shortLabel, MetricStatus.NA, goals, theme))
                    }
                }
            }
        }
        if (offer.isStackedOrder) {
            pillsRow.addView(metricChip("${offer.orderCount} pedidos", MetricStatus.NA, goals, theme))
        }
        if (offer.passengerRating != null && offer.ratingState == FieldState.OBSERVED) {
            pillsRow.addView(
                metricChip(
                    String.format(Locale.US, "★ %.2f", offer.passengerRating).replace('.', ','),
                    item.ratingStatus,
                    goals,
                    theme
                )
            )
        }
        if (pillsRow.childCount > 0) {
            body.addView(pillsRow)
        }

        val netProfit = item.netProfitReais
        if (netProfit != null && !goals.cardMetricOrder.startsWith("profit")) {
            val profitText = formatProfitLine(netProfit, item.profitMarginPct, goals.showProfitMarginPct)
            body.addView(TextView(context).apply {
                text = profitText
                setTextColor(theme.mutedColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(3), 0, 0)
            })
        }
    }

    private fun metricChip(
        label: String,
        status: MetricStatus,
        goals: PlatformGoalSnapshot,
        theme: OverlayTheme
    ): TextView {
        val chipColor = when (status) {
            MetricStatus.OK -> resolveStatusColor(OfferVerdict.GOOD, goals.colorBlindMode)
            MetricStatus.BAD -> resolveStatusColor(OfferVerdict.BAD, goals.colorBlindMode)
            MetricStatus.WARN -> Color.parseColor("#FFF59E0B")
            MetricStatus.NA -> Color.parseColor("#FF64748B")
        }
        return TextView(context).apply {
            text = label
            setTextColor(theme.primaryTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = GradientDrawable().apply {
                setColor(Color.argb(65, Color.red(chipColor), Color.green(chipColor), Color.blue(chipColor)))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), chipColor)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    private data class OverlayTheme(
        val bgColor: Int,
        val accentColor: Int,
        val badgeTextColor: Int,
        val titleColor: Int,
        val primaryTextColor: Int,
        val mutedColor: Int,
        val footerColor: Int
    )

    private fun resolveCardTheme(verdict: OfferVerdict, dark: Boolean, colorBlindMode: String): OverlayTheme {
        val accent = resolveStatusColor(verdict, colorBlindMode)
        val bg = when (verdict) {
            OfferVerdict.GOOD -> if (dark) Color.parseColor("#E6072518") else Color.parseColor("#F00A2E1D")
            OfferVerdict.BAD -> if (dark) Color.parseColor("#E62A0808") else Color.parseColor("#F03B0B0B")
            OfferVerdict.PARTIAL -> if (dark) Color.parseColor("#E62A1E05") else Color.parseColor("#F03B2806")
            OfferVerdict.MEDIUM -> if (dark) Color.parseColor("#E6141A24") else Color.parseColor("#F01E293B")
        }
        return OverlayTheme(
            bgColor = bg,
            accentColor = accent,
            badgeTextColor = Color.parseColor("#FF0F172A"),
            titleColor = Color.parseColor("#FFF8FAFC"),
            primaryTextColor = Color.parseColor("#FFF8FAFC"),
            mutedColor = Color.parseColor("#FFCBD5E1"),
            footerColor = Color.parseColor("#FFFCD34D")
        )
    }

    private fun resolveStatusColor(verdict: OfferVerdict, colorBlindMode: String): Int {
        val mode = colorBlindMode.trim().lowercase()
        val isRedGreenBlind = mode == "protanopia" || mode == "deuteranopia"
        val isBlueYellowBlind = mode == "tritanopia"
        return when (verdict) {
            OfferVerdict.GOOD -> when {
                isRedGreenBlind -> Color.parseColor("#FF38BDF8") // Azul claro acessivel
                isBlueYellowBlind -> Color.parseColor("#FF2DD4BF") // Turquesa acessivel
                else -> Color.parseColor("#FF4ADE80")
            }
            OfferVerdict.BAD -> when {
                isRedGreenBlind -> Color.parseColor("#FFFB923C") // Laranja acessivel
                else -> Color.parseColor("#FFF87171")
            }
            OfferVerdict.PARTIAL -> Color.parseColor("#FFFBBF24")
            OfferVerdict.MEDIUM -> Color.parseColor("#FF93C5FD")
        }
    }

    companion object {
        const val BADGE_LABEL = "BETA"
        const val READ_ONLY_TAG = "Somente leitura"
        const val TRANSIENT_EXCLUSION_MS = 100L
        private const val MAX_MULTI_CARDS_DISPLAYED = 3

        fun verdictGlyph(verdict: OfferVerdict): String = when (verdict) {
            OfferVerdict.GOOD -> "✓"
            OfferVerdict.BAD -> "✕"
            OfferVerdict.PARTIAL -> "!"
            OfferVerdict.MEDIUM -> "•"
        }

        fun formatProfitLine(netProfitReais: Double, marginPct: Int?, showMarginPct: Boolean): String {
            val formatted = String.format(Locale.US, "Lucro R$ %.2f", netProfitReais).replace('.', ',')
            return if (showMarginPct && marginPct != null) "$formatted ($marginPct%)" else formatted
        }

        /** Formatacao pura (testavel na JVM) garantindo zero fabricacao de R$/h sem duracao real. */
        fun formatCardSummary(offer: PlatformCardOffer, prefix: String = ""): String {
            val parts = mutableListOf<String>()
            val primaryCents = offer.payout.primaryCents
            if (primaryCents != null) {
                val baseStr = PlatformTextParsing.formatBrlFromCents(primaryCents)
                val sepAddOn = offer.payout.separateAddOnsCents
                val priceStr = if (sepAddOn > 0) {
                    val q = if (offer.payout.hasUncertainAddOns) "?" else ""
                    "$baseStr (+${PlatformTextParsing.formatBrlFromCents(sepAddOn)}$q)"
                } else {
                    baseStr
                }
                parts.add(priceStr)
            }

            val totalMeters = offer.distance.effectiveTotalMeters
            if (totalMeters != null) {
                val distStr = if (totalMeters >= 1000) {
                    String.format(Locale.US, "%.1f km", totalMeters / 1000.0).replace('.', ',')
                } else {
                    "$totalMeters m"
                }
                parts.add(distStr)
            }

            val perKm = offer.pricePerKmReais
            if (perKm != null) {
                parts.add(String.format(Locale.US, "R$ %.2f/km", perKm).replace('.', ','))
            }

            // R$/h SOMENTE quando houver duracao real > 0 — jamais sintetico.
            val hourly = offer.hourlyRateReais
            if (hourly != null) {
                parts.add(String.format(Locale.US, "R$ %.0f/h", hourly))
            }

            if (offer.isStackedOrder) {
                parts.add("${offer.orderCount} pedidos")
            }

            if (offer.passengerRating != null && offer.ratingState == FieldState.OBSERVED) {
                parts.add(String.format(Locale.US, "★ %.2f", offer.passengerRating).replace('.', ','))
            }

            return prefix + parts.joinToString(" · ")
        }
    }
}
