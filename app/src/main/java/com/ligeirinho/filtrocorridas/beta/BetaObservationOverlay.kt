package com.ligeirinho.filtrocorridas.beta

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
 * Saida visual desacoplada para o coordenador BETA (injetavel em testes JVM).
 */
interface BetaOverlaySink {
    fun show(
        cards: List<TrackedBetaCard>,
        profile: BetaPlatformProfile,
        completeness: ParseCompleteness,
        prePublishCheck: () -> Boolean
    )

    fun dismissImmediate()

    /**
     * Retorna retangulos na tela ocupados pelo overlay BETA (incluindo janela transitoria de 100 ms
     * apos dismissImmediate para impedir vazamento de frame residual no OCR da Moto ou BETA).
     */
    fun currentExclusionRects(nowMonotonicMs: Long): List<OcrRect>
}

/**
 * Overlay informativo estritamente SOMENTE LEITURA da camada BETA.
 *
 * - TYPE_ACCESSIBILITY_OVERLAY com FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE (nunca intercepta toques).
 * - Selo fixo "BETA · SOMENTE LEITURA".
 * - Exibe plataforma, resumo de cartao unico ou lista multi-cartao, R$, km, R$/km,
 *   R$/h SOMENTE quando duracao real existir (nunca sintetico), selo de pedido agrupado e nota de completude.
 * - Usa windowManager.removeViewImmediate() e mantem janela de exclusao transitoria de 100 ms apos fechamento.
 * - Valida prePublishCheck() na Main Thread imediatamente antes de addView/atualizacao.
 */
class BetaObservationOverlay(
    private val context: Context,
    private val monotonicClock: () -> Long = { SystemClock.elapsedRealtime() }
) : BetaOverlaySink {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dismissEpoch = AtomicLong(0L)

    @Volatile
    private var rootView: LinearLayout? = null

    @Volatile
    private var headerBadgeView: TextView? = null

    @Volatile
    private var bodyContainer: LinearLayout? = null

    @Volatile
    private var footerNoteView: TextView? = null

    @Volatile
    private var lastBoundsOnScreen: OcrRect? = null

    @Volatile
    private var dismissedAtMonotonicMs: Long = Long.MIN_VALUE

    override fun show(
        cards: List<TrackedBetaCard>,
        profile: BetaPlatformProfile,
        completeness: ParseCompleteness,
        prePublishCheck: () -> Boolean
    ) {
        if (cards.isEmpty()) {
            dismissImmediate()
            return
        }
        val expectedEpoch = dismissEpoch.get()
        val runnable = Runnable {
            // Revalidacao obrigatoria na Main Thread imediatamente antes de addView / update.
            if (dismissEpoch.get() != expectedEpoch || !prePublishCheck()) {
                return@Runnable
            }
            attachOrUpdateOnMain(cards, profile, completeness, prePublishCheck)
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
        headerBadgeView = null
        bodyContainer = null
        footerNoteView = null
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun attachOrUpdateOnMain(
        cards: List<TrackedBetaCard>,
        profile: BetaPlatformProfile,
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

        renderContent(cards, profile, completeness)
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
            val padV = dp(8)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6141A24"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#FF38BDF8"))
            }
        }

        val header = TextView(context).apply {
            setTextColor(Color.parseColor("#FF7DD3FC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
        }
        headerBadgeView = header
        outer.addView(header)

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        bodyContainer = body
        outer.addView(body)

        val footer = TextView(context).apply {
            setTextColor(Color.parseColor("#FFFCD34D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            visibility = View.GONE
            setPadding(0, dp(3), 0, 0)
        }
        footerNoteView = footer
        outer.addView(footer)

        return outer
    }

    private fun renderContent(
        cards: List<TrackedBetaCard>,
        profile: BetaPlatformProfile,
        completeness: ParseCompleteness
    ) {
        val countSuffix = if (cards.size > 1) " · ${cards.size} ofertas" else ""
        headerBadgeView?.text = "$READ_ONLY_BADGE · ${profile.displayName}$countSuffix"

        val body = bodyContainer ?: return
        body.removeAllViews()

        val displayCards = cards.take(MAX_MULTI_CARDS_DISPLAYED)
        for ((idx, tracked) in displayCards.withIndex()) {
            val lineView = TextView(context).apply {
                setTextColor(Color.parseColor("#FFF8FAFC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (cards.size == 1) 14f else 12.5f)
                typeface = if (cards.size == 1) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                text = formatCardSummary(tracked.offer, prefix = if (cards.size > 1) "#${idx + 1} " else "")
                if (idx > 0) setPadding(0, dp(3), 0, 0)
            }
            body.addView(lineView)
        }

        val hasPartial = completeness == ParseCompleteness.PARTIAL_USABLE ||
            cards.any { it.offer.completeness == ParseCompleteness.PARTIAL_USABLE }
        val hasUncertainAddOn = cards.any { it.offer.payout.hasUncertainAddOns }
        val notes = buildList {
            if (hasPartial) add("Leitura parcial")
            if (hasUncertainAddOn) add("+R$ adicional separado (inclusao incerta)")
        }
        val footer = footerNoteView
        if (footer != null) {
            if (notes.isNotEmpty()) {
                footer.text = notes.joinToString(" · ")
                footer.visibility = View.VISIBLE
            } else {
                footer.visibility = View.GONE
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    companion object {
        const val READ_ONLY_BADGE = "BETA · SOMENTE LEITURA"
        const val TRANSIENT_EXCLUSION_MS = 100L
        private const val MAX_MULTI_CARDS_DISPLAYED = 4

        /** Formatacao pura (testavel na JVM) garantindo zero fabricacao de R$/h sem duracao real. */
        fun formatCardSummary(offer: BetaCardOffer, prefix: String = ""): String {
            val parts = mutableListOf<String>()
            val primaryCents = offer.payout.primaryCents
            if (primaryCents != null) {
                val baseStr = BetaTextParsing.formatBrlFromCents(primaryCents)
                val sepAddOn = offer.payout.separateAddOnsCents
                val priceStr = if (sepAddOn > 0) {
                    val q = if (offer.payout.hasUncertainAddOns) "?" else ""
                    "$baseStr (+${BetaTextParsing.formatBrlFromCents(sepAddOn)}$q)"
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
