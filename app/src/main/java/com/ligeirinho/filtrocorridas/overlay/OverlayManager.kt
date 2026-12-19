package com.ligeirinho.filtrocorridas.overlay

import android.accessibilityservice.AccessibilityService
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToInt
import com.ligeirinho.filtrocorridas.util.AppLog
import androidx.core.graphics.toColorInt
import androidx.core.graphics.createBitmap
import com.ligeirinho.filtrocorridas.R

/**
 * Gerencia:
 * 1) Card de notificacao no topo (decisao + valores + checklist), em 3 niveis de informacao
 * 2) Botao flutuante discreto e arrastavel (ON / PAUSA) sobre a 99/Uber
 * 3) Botao flutuante de Coracao (Favoritar Passageiro/Horario) na tela de avaliacao
 *
 * Desenho pensado para leitura em menos de 1 segundo no transito:
 *  - ordem fixa de leitura: simbolo + cor da decisao -> valor e R$/h -> o que esta errado;
 *  - numeros em sans-serif medium com algarismos de largura fixa ("tnum"); "R$" e "/h" menores;
 *  - cor escolhida pelo motorista passa pelo CardPalette (fundo escuro travado, acento com contraste);
 *  - de noite (tema escuro do sistema ou 19h-6h) o card fica mais escuro e o texto nao e branco puro.
 */
class OverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    // Card de notificacao no topo
    private var bannerContainer: FrameLayout? = null
    private var cardContentLayout: LinearLayout? = null
    private var cardSweepOverlay: CardSweepOverlayView? = null
    private var cardWorseRouteBanner: LinearLayout? = null
    private var cardWorseRouteBannerText: TextView? = null
    private var cardWorseRouteBannerTag: TextView? = null
    private var cardWorseRouteBannerDivider: View? = null
    private var cardZoneFooterTopBorder: View? = null
    private var cardZoneFooterBand: LinearLayout? = null
    private var cardZoneFooterTitle: TextView? = null
    private var cardZoneFooterColorPill: TextView? = null
    private var cardZoneFooterAddr: TextView? = null
    private var cardAccentBar: View? = null
    private var cardBadge: TextView? = null
    private var cardAppChip: TextView? = null
    private var cardTitle: TextView? = null
    private var cardVoiceMic: android.widget.ImageView? = null
    private var cardVoiceMicAnimator: ObjectAnimator? = null
    private var cardStatusPill: TextView? = null
    private var cardInlineCheckSlot: View? = null
    private var cardStatusRowBelow: LinearLayout? = null
    private var cardStatusPillBelow: TextView? = null
    private var cardPriceRow: LinearLayout? = null
    private var cardPrice: TextView? = null
    private var cardHourly: TextView? = null
    private var cardHeroMetaRow: LinearLayout? = null
    private var cardPriceMeta: TextView? = null
    private var cardHourlyMeta: TextView? = null
    private var cardRejectReasonStrip: TextView? = null
    private var cardMetricGrid: LinearLayout? = null
    private var cardGridCells: List<GridCellViews> = emptyList()
    private var cardReason: TextView? = null
    private var cardMetrics: TextView? = null
    private var cardFuelRow: LinearLayout? = null
    private var cardFuel: TextView? = null
    private var cardProfit: TextView? = null
    private var cardDivider: View? = null
    private var cardAlertRow: TextView? = null
    private var cardPickupRow: TextView? = null
    private var cardDropoffRow: TextView? = null
    private var cardCompactExtraRow: TextView? = null
    private var cardChecks: TextView? = null
    private var cardDetails: LinearLayout? = null
    private var cardBody: LinearLayout? = null

    private data class GridCellViews(
        val container: LinearLayout,
        val valueTv: TextView,
        val subTv: TextView
    )
    private var cardProgressTrack: FrameLayout? = null
    private var cardProgress: View? = null
    private var cardProgressAnimator: ObjectAnimator? = null
    private var cardProgressScanAnimator: ObjectAnimator? = null
    private var lastCardVisualKey: String? = null
    private var hasActiveQuickSlot: Boolean = false
    private var quickConfirmedStatus: String? = null
    private var currentQuickCheckLightBg: Boolean = false
    private var currentQuickCheckSizeDp: Int = 28
    private val hideBannerRunnable = Runnable { hideBanner() }
    @Volatile
    private var bannerShowing: Boolean = false
    @Volatile
    private var bannerIsSticky: Boolean = false
    @Volatile
    private var bannerIsOfferCard: Boolean = false
    @Volatile
    private var bannerShownAtMs: Long = 0L
    @Volatile
    private var bannerScreenTopPx: Int = 0
    @Volatile
    private var bannerScreenBottomPx: Int = 0
    private var bannerParams: WindowManager.LayoutParams? = null

    // Botao ✓ tocavel alinhado no slot do cabecalho (0 dp fora do card): janela propria e tocavel,
    // porque o card deixa os toques passarem para a 99/Uber.
    private var quickView: FrameLayout? = null
    private var quickParams: WindowManager.LayoutParams? = null
    private var quickCallback: (() -> Unit)? = null
    private val removeQuickRunnable = Runnable { removeQuickView() }

    /** Sobreposicao nativa que desenha a varredura lateral de cor (antigo -> novo) sem duplicar TextViews. */
    private class CardSweepOverlayView(
        context: Context,
        private val targetContentView: View
    ) : View(context) {
        private var oldBitmap: Bitmap? = null
        private var progress: Float = 0f
        private var accentColor: Int = Color.WHITE
        private var animator: ValueAnimator? = null
        private val oldPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dstRect = android.graphics.RectF()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val bmp = oldBitmap?.takeIf { !it.isRecycled }
            val desiredW = targetContentView.measuredWidth.takeIf { it > 0 } ?: bmp?.width ?: 0
            val desiredH = targetContentView.measuredHeight.takeIf { it > 0 } ?: bmp?.height ?: 0
            setMeasuredDimension(
                resolveSize(desiredW, widthMeasureSpec),
                resolveSize(desiredH, heightMeasureSpec)
            )
        }

        fun startSweep(snapshot: Bitmap, newAccent: Int, durationMs: Long = 420L) {
            cancelAnimatorAndRecycle()
            oldBitmap = snapshot
            accentColor = newAccent
            progress = 0f
            visibility = VISIBLE
            requestLayout()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
                addUpdateListener { anim ->
                    progress = anim.animatedValue as Float
                    invalidate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        clear()
                    }
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        clear()
                    }
                })
                start()
            }
        }

        fun clear() {
            cancelAnimatorAndRecycle()
            visibility = GONE
        }

        private fun cancelAnimatorAndRecycle() {
            animator?.let {
                it.removeAllUpdateListeners()
                it.removeAllListeners()
                it.cancel()
            }
            animator = null
            oldBitmap?.let { bmp ->
                if (!bmp.isRecycled) bmp.recycle()
            }
            oldBitmap = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = oldBitmap ?: return
            if (bmp.isRecycled || width <= 0 || height <= 0) return
            val w = width.toFloat()
            val h = height.toFloat()
            val splitX = (w * progress).coerceIn(0f, w)
            val fadeAlpha = if (progress > 0.78f) {
                ((1f - ((progress - 0.78f) / 0.22f)) * 255f).roundToInt().coerceIn(0, 255)
            } else 255

            if (splitX < w && fadeAlpha > 0) {
                canvas.save()
                canvas.clipRect(splitX, 0f, w, h)
                oldPaint.alpha = fadeAlpha
                dstRect.set(0f, 0f, w, h)
                canvas.drawBitmap(bmp, null, dstRect, oldPaint)
                canvas.restore()
            }

            val beamW = 40f * resources.displayMetrics.density
            val left = splitX - beamW / 2f
            val right = splitX + beamW / 2f
            beamPaint.shader = LinearGradient(
                left, 0f, right, 0f,
                intArrayOf(0x00FFFFFF, 0xB8FFFFFF.toInt(), accentColor, 0x00FFFFFF),
                floatArrayOf(0f, 0.45f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(left.coerceAtLeast(0f), 0f, right.coerceAtMost(w), h, beamPaint)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            cancelAnimatorAndRecycle()
        }
    }

    // Fontes do card e dos avisos (alinhadas ao V7Kit):
    //  - Inter (tnum): numeros (R$, R$/h, R$/km, km, nota) para leitura rapida e largura fixa
    //  - Comfortaa: textos, titulos, pilulas, rotulos e enderecos (mesma fonte do app Ligeirinho)
    private fun loadFont(res: Int, fallback: Typeface): Typeface =
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(context, res) }.getOrNull() ?: fallback
    private val typefaceMedium: Typeface = loadFont(com.ligeirinho.filtrocorridas.R.font.inter_medium, Typeface.create("sans-serif-medium", Typeface.NORMAL))
    private val typefaceRegular: Typeface = loadFont(com.ligeirinho.filtrocorridas.R.font.inter_regular, Typeface.create("sans-serif", Typeface.NORMAL))
    private val typefaceSemiBold: Typeface = loadFont(com.ligeirinho.filtrocorridas.R.font.inter_semibold, Typeface.create("sans-serif-medium", Typeface.BOLD))
    private val typefaceBold: Typeface = loadFont(com.ligeirinho.filtrocorridas.R.font.inter_bold, Typeface.DEFAULT_BOLD)
    private val typefaceTextRegular: Typeface = loadFont(com.ligeirinho.filtrocorridas.R.font.comfortaa, typefaceRegular)
    private val typefaceTextMedium: Typeface = loadFont(com.ligeirinho.filtrocorridas.R.font.comfortaa_medium, typefaceMedium)
    private val typefaceTextSemiBold: Typeface = loadFont(com.ligeirinho.filtrocorridas.R.font.comfortaa_semibold, typefaceSemiBold)
    private val typefaceTextBold: Typeface = loadFont(com.ligeirinho.filtrocorridas.R.font.comfortaa_bold, typefaceBold)

    fun isBannerVisible(): Boolean = bannerShowing && bannerContainer != null

    fun isStickyBannerActive(): Boolean = bannerShowing && bannerIsSticky && bannerContainer != null

    fun visibleBannerVerticalRange(): IntRange? {
        if (!isBannerVisible()) return null
        val top = bannerScreenTopPx
        val bottom = bannerScreenBottomPx
        return if (bottom > top) top..bottom else null
    }

    /**
     * Retorna os retangulos em coordenadas de tela de todos os overlays atualmente anexados e visiveis
     * do Ligeirinho (card, botao ✓, pill flutuante, chip de trava, aviso de favoritos) para exclusao de OCR
     * na camada BETA sem alterar layout ou comportamento da camada estavel Moto.
     */
    fun currentOverlayExclusionRects(): List<OcrRect> {
        val out = mutableListOf<OcrRect>()
        fun collect(view: View?, lp: WindowManager.LayoutParams?) {
            if (view == null) return
            runCatching {
                if (!view.isAttachedToWindow || view.visibility != View.VISIBLE) return@runCatching
                val w = view.width
                val h = view.height
                if (w <= 0 || h <= 0) return@runCatching
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                val left = if (loc[0] == 0 && loc[1] == 0 && lp != null && (lp.x != 0 || lp.y != 0)) lp.x else loc[0]
                val top = if (loc[0] == 0 && loc[1] == 0 && lp != null && (lp.x != 0 || lp.y != 0)) lp.y else loc[1]
                val rect = OcrRect(left, top, left + w, top + h)
                if (!rect.isEmpty) out.add(rect)
            }
        }
        if (bannerShowing) {
            collect(bannerContainer, bannerParams)
            collect(quickView, quickParams)
        }
        collect(floatingRootView, floatingParams)
        collect(rideLockChipView, rideLockParams)
        collect(heartBannerView, null)
        return out
    }

    private fun updateBannerScreenBounds(v: View) {
        if (!bannerShowing || v.height <= 0) return
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val top = if (loc[1] > 0) loc[1] else (bannerParams?.y ?: 0)
        val bottom = top + v.height
        if (bottom > top) {
            bannerScreenTopPx = (top - dp(4)).coerceAtLeast(0)
            bannerScreenBottomPx = bottom + dp(6)
        }
    }

    // Botao flutuante discreto (ON/PAUSA) e chip opcional de trava em corrida (modo simultaneo)
    // Ampulheta: em cima o icone do app (abre o app), embaixo o estado ON/PAUSA. Uma janela so: arrasta junto.
    private var floatingRootView: LinearLayout? = null
    private var floatingPillView: TextView? = null
    private var floatingParams: WindowManager.LayoutParams? = null
    private var rideLockChipView: TextView? = null
    private var rideLockParams: WindowManager.LayoutParams? = null
    private var currentToggleCallback: (() -> Unit)? = null
    private var currentLongPressCallback: (() -> Unit)? = null
    private var currentOpenAppCallback: (() -> Unit)? = null
    private var currentRideLockReleaseCallback: (() -> Unit)? = null
    private var lastPillVisualState: Triple<com.ligeirinho.filtrocorridas.model.RunState, String?, String?>? = null
    /** Tamanho do botao flutuante (0 pequeno, 1 medio, 2 grande) com que a janela atual foi criada. */
    private var floatingSizeLevel = 1
    private val floatingScale: Float
        get() = when (floatingSizeLevel) { 0 -> 0.8f; 2 -> 1.25f; else -> 1f }
    /** dp do botao flutuante ja no tamanho escolhido */
    private fun fdp(value: Int): Int = (dp(value) * floatingScale).roundToInt()
    @Volatile
    private var ignorePillTouchesUntilMs: Long = 0L

    fun markAutomatedTapInProgress(blockMs: Long = 950L) {
        ignorePillTouchesUntilMs = System.currentTimeMillis() + blockMs
    }

    // O botao flutuante SOME enquanto a oferta da 99/Uber ou o card do filtro estao na tela: assim ele nunca
    // fica em cima dos valores da corrida (antes o motorista arrastava para o lado e esquecia la).
    private var floatingHiddenUntilMs = 0L
    private val restoreFloatingRunnable = Runnable { applyFloatingVisibility() }

    /** Oferta na tela agora: esconde o botao por `ms` (o servico chama a cada leitura enquanto ela aparece). */
    fun hideFloatingWhileOffer(ms: Long = 3000L) {
        mainHandler.post {
            floatingHiddenUntilMs = maxOf(floatingHiddenUntilMs, System.currentTimeMillis() + ms)
            applyFloatingVisibility()
        }
    }

    /** Mostra ou esconde o botao conforme o card/oferta (sempre na thread principal). */
    private fun applyFloatingVisibility() {
        val now = System.currentTimeMillis()
        val hide = (bannerShowing && bannerContainer != null) || now < floatingHiddenUntilMs
        floatingRootView?.visibility = if (hide) View.GONE else View.VISIBLE
        mainHandler.removeCallbacks(restoreFloatingRunnable)
        if (now < floatingHiddenUntilMs) mainHandler.postDelayed(restoreFloatingRunnable, floatingHiddenUntilMs - now + 30L)
    }

    private fun canRenderOverlay(): Boolean =
        context is AccessibilityService || Settings.canDrawOverlays(context)

    private fun overlayWindowType(): Int =
        if (context is AccessibilityService) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

    fun suppressOverlaysForTap(durationMs: Long = 260L) {
        val hideAction = {
            val bannerWasVisible = bannerShowing && bannerContainer?.visibility == View.VISIBLE
            val pillWasVisible = floatingRootView?.visibility == View.VISIBLE
            val lockWasVisible = rideLockChipView?.visibility == View.VISIBLE
            val quickWasVisible = quickView?.visibility == View.VISIBLE
            bannerContainer?.visibility = View.GONE
            floatingRootView?.visibility = View.GONE
            rideLockChipView?.visibility = View.GONE
            quickView?.visibility = View.GONE
            mainHandler.postDelayed({
                if (bannerWasVisible && bannerShowing) bannerContainer?.visibility = View.VISIBLE
                if (pillWasVisible) floatingRootView?.visibility = View.VISIBLE
                if (lockWasVisible) rideLockChipView?.visibility = View.VISIBLE
                if (quickWasVisible && bannerShowing) quickView?.visibility = View.VISIBLE
            }, durationMs)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            hideAction()
        } else {
            mainHandler.post { hideAction() }
        }
    }

    // Botao de Coracao (Favoritar na janela de avaliacao)
    private var heartBannerView: LinearLayout? = null
    private var heartLearnTextView: TextView? = null
    private var heartMarkTextView: TextView? = null
    private var heartSaveCallback: (() -> Unit)? = null
    private var heartLearnCallback: (() -> Unit)? = null
    private var heartMarkCallback: (() -> Unit)? = null
    private var heartUserActionCallback: (() -> Unit)? = null
    private var heartUserDismissedCallback: (() -> Unit)? = null
    private var heartAutoDismissedCallback: (() -> Unit)? = null
    private var heartTextView: TextView? = null
    private var heartActionCompleted: Boolean = false
    private var heartLearnSaved: Boolean = false
    private val hideHeartRunnable = Runnable {
        val cb = heartAutoDismissedCallback
        removeHeartPromptViewInternal()
        cb?.invoke()
    }

    /**
     * Compatibilidade: avisos simples (ex: alerta de Favorito) usando o card.
     */
    fun showRideStatus(
        decision: Decision,
        headline: String,
        metricsLine: String? = null,
        detailLine: String,
        autoHideMs: Long = 5000L
    ) {
        showRideCard(
            RideCardModel(
                decision = decision,
                title = headline,
                secondaryMetrics = listOfNotNull(metricsLine?.takeIf { it.isNotBlank() }),
                checklist = detailLine,
                autoHideMs = autoHideMs
            )
        )
    }

    fun showRideCard(model: RideCardModel, onQuickAction: (() -> Unit)? = null) {
        if (!canRenderOverlay()) return

        bannerShowing = true
        bannerIsSticky = model.stickyWhileOfferVisible
        bannerIsOfferCard = !model.appSource.isNullOrBlank()
        bannerShownAtMs = System.currentTimeMillis()
        mainHandler.post {
            mainHandler.removeCallbacks(hideBannerRunnable)
            var isNew = false
            val container = bannerContainer ?: createProfessionalCardView().also {
                bannerContainer = it
                isNew = true
                // Mantem o botao ✓ alinhado ao slot do cabecalho se a largura/altura do card mudar
                it.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
                    updateBannerScreenBounds(v)
                    if ((bottom - top) != (oldBottom - oldTop) && quickView != null) {
                        v.post { repositionQuickView(v) }
                    }
                }
                val lp = createBannerLayoutParams(model.anchorMode)
                try {
                    windowManager.addView(it, lp)
                    bannerParams = lp
                } catch (e: Exception) {
                    AppLog.failure("card:corrida", "Mostrar o card da corrida (permissão de sobrepor?)", e, context)
                    bannerContainer = null
                    bannerShowing = false
                    bannerIsSticky = false
                    bannerIsOfferCard = false
                    bannerShownAtMs = 0L
                    return@post
                }
            }
            val isChecking = isCheckingModel(model)
            val quickLabel = model.quickActionLabel
            quickConfirmedStatus = null
            if (quickLabel != null && onQuickAction != null) {
                quickCallback = onQuickAction
                hasActiveQuickSlot = true
            } else {
                removeQuickView()
                hasActiveQuickSlot = false
            }

            container.visibility = View.VISIBLE
            bindRideCardViews(container, model, allowSweep = !isNew)
            // Card na tela: o botao flutuante some (volta quando o card sair)
            applyFloatingVisibility()

            val effectiveHideMs = if (model.stickyWhileOfferVisible) {
                maxOf(STICKY_WATCHDOG_MS, model.autoHideMs)
            } else {
                model.autoHideMs
            }

            if (hasActiveQuickSlot && !isChecking) {
                container.postDelayed({ showQuickButton(container, effectiveHideMs) }, 60L)
            } else {
                removeQuickWindowOnly()
            }

            // ---- Animacao de entrada + barra de tempo restante / varredura pre-rota ----
            if (isNew) {
                container.alpha = 0f
                container.translationY = -dp(14).toFloat()
                container.animate().alpha(1f).translationY(0f).setDuration(190L).start()
            }
            startOrUpdateProgressBar(model, isChecking)

            mainHandler.postDelayed(hideBannerRunnable, effectiveHideMs)
            container.post { updateBannerScreenBounds(container) }
        }
    }

    /**
     * Mantem vivo um card maleavel ("VOCE DECIDE") enquanto a oferta da 99/Uber continuar tocando na tela.
     * Nao faz nada em cards automaticos (aceite/recusa), que seguem o tempo fixo configurado.
     */
    fun renewStickyBanner(extendMs: Long = STICKY_WATCHDOG_MS) {
        if (!bannerShowing || !bannerIsSticky) return
        mainHandler.post {
            if (!bannerShowing || !bannerIsSticky || bannerContainer == null) return@post
            mainHandler.removeCallbacks(hideBannerRunnable)
            mainHandler.postDelayed(hideBannerRunnable, extendMs)
            if (quickView != null) {
                mainHandler.removeCallbacks(removeQuickRunnable)
                mainHandler.postDelayed(removeQuickRunnable, extendMs + 500L)
            }
        }
    }

    /**
     * Fecha o card maleavel assim que a oferta da 99/Uber some da tela.
     * Devolve true se havia um card maleavel ativo (nao mexe em cards automaticos de aceite/recusa).
     */
    fun hideStickyBannerIfShowing(): Boolean {
        if (!bannerShowing || !bannerIsSticky) return false
        hideBanner()
        return true
    }

    /**
     * Fecha qualquer card de oferta ativo (tanto maleavel "VOCE DECIDE" quanto automatico
     * "RECUSANDO"/"ACEITANDO") assim que a oferta sai da tela, preservando avisos genericos
     * sem appSource (ex.: alertas de Favorito) e cards recem-exibidos dentro de [minAgeMs].
     */
    fun hideOfferBannerIfShowing(minAgeMs: Long = 0L): Boolean {
        if (!bannerShowing || !bannerIsOfferCard) return false
        if (minAgeMs > 0L && (System.currentTimeMillis() - bannerShownAtMs) < minAgeMs) return false
        hideBanner()
        return true
    }

    /**
     * Atualiza os dados de texto/metricas de um card ja visivel SEM resetar o temporizador
     * de fechamento (a menos que [resetAutoHideMs] seja informado); quando o estado/cor muda
     * (ex.: Cinza -> Veredito) e [allowSweep] e true, dispara varredura lateral.
     */
    fun updateRideCardContent(
        model: RideCardModel,
        allowSweep: Boolean = true,
        resetAutoHideMs: Long? = null
    ) {
        if (!canRenderOverlay() || !bannerShowing) return

        mainHandler.post {
            val container = bannerContainer ?: return@post
            if (!bannerShowing || container.visibility != View.VISIBLE) return@post
            val isChecking = isCheckingModel(model)
            val prevChecking = cardProgressScanAnimator?.isRunning == true
            if (!isChecking && quickConfirmedStatus == null && model.quickActionLabel != null && quickCallback != null) {
                hasActiveQuickSlot = true
            } else if (isChecking || model.quickActionLabel == null) {
                hasActiveQuickSlot = false
            }

            bindRideCardViews(container, model, allowSweep = allowSweep)

            if (resetAutoHideMs != null) {
                bannerIsSticky = model.stickyWhileOfferVisible
                val effectiveHideMs = if (model.stickyWhileOfferVisible) {
                    maxOf(STICKY_WATCHDOG_MS, resetAutoHideMs)
                } else {
                    resetAutoHideMs
                }
                mainHandler.removeCallbacks(hideBannerRunnable)
                mainHandler.postDelayed(hideBannerRunnable, effectiveHideMs)
                startOrUpdateProgressBar(model.copy(autoHideMs = effectiveHideMs), isChecking)
            } else if (isChecking != prevChecking) {
                startOrUpdateProgressBar(model, isChecking)
            }
            if (!isChecking && hasActiveQuickSlot && quickConfirmedStatus == null) {
                val hideMs = if (model.stickyWhileOfferVisible) maxOf(STICKY_WATCHDOG_MS, model.autoHideMs) else model.autoHideMs
                container.post { showQuickButton(container, hideMs) }
            } else if (isChecking || !hasActiveQuickSlot) {
                removeQuickWindowOnly()
            } else if (quickView != null) {
                container.post { repositionQuickView(container) }
            }

            container.post { updateBannerScreenBounds(container) }
        }
    }

    private fun isCheckingModel(model: RideCardModel): Boolean =
        model.isCheckingRoute ||
            CardPalette.isCheckingHex(model.zoneColorHex) ||
            model.statusLabel.trim().startsWith("CONFERINDO", ignoreCase = true)

    private fun startOrUpdateProgressBar(model: RideCardModel, isChecking: Boolean) {
        cardProgressAnimator?.cancel()
        cardProgressAnimator = null
        cardProgressScanAnimator?.cancel()
        cardProgressScanAnimator = null

        val track = cardProgressTrack ?: return
        val bar = cardProgress ?: return
        if (isChecking) {
            fun launchScan() {
                if (!bannerShowing || bannerContainer == null) return
                val trackW = track.width
                if (trackW <= 0) return
                val barW = (trackW * 0.44f).roundToInt().coerceAtLeast(dp(48))
                val lp = bar.layoutParams
                if (lp.width != barW) {
                    lp.width = barW
                    bar.layoutParams = lp
                }
                bar.pivotX = 0f
                bar.scaleX = 1f
                bar.translationX = -barW.toFloat()
                cardProgressScanAnimator = ObjectAnimator.ofFloat(bar, View.TRANSLATION_X, -barW.toFloat(), trackW.toFloat()).apply {
                    duration = 1100L
                    repeatCount = ObjectAnimator.INFINITE
                    repeatMode = ObjectAnimator.RESTART
                    interpolator = AccelerateDecelerateInterpolator()
                    start()
                }
            }
            if (track.width > 0) {
                launchScan()
            } else {
                track.post { launchScan() }
            }
            return
        }

        val lp = bar.layoutParams
        if (lp.width != FrameLayout.LayoutParams.MATCH_PARENT) {
            lp.width = FrameLayout.LayoutParams.MATCH_PARENT
            bar.layoutParams = lp
        }
        bar.translationX = 0f
        bar.pivotX = 0f
        bar.scaleX = 1f
        if (!model.stickyWhileOfferVisible) {
            cardProgressAnimator = ObjectAnimator.ofFloat(bar, View.SCALE_X, 1f, 0f).apply {
                duration = model.autoHideMs
                interpolator = LinearInterpolator()
                start()
            }
        }
    }

    // ------------------------------------------------------------------
    // Niveis de informacao e layout responsivo por resolucao + 3 tamanhos
    // ------------------------------------------------------------------

    private fun computeCardSpec(
        cfg: com.ligeirinho.filtrocorridas.model.FilterConfig?,
        anchorMode: CardLayoutMetrics.AnchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X
    ): CardLayoutMetrics.Spec {
        val dm = context.resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        val wDp = dm.widthPixels / density
        val hDp = dm.heightPixels / density
        val fontScale = context.resources.configuration.fontScale.takeIf { it > 0f } ?: 1f
        return CardLayoutMetrics.compute(wDp, hDp, fontScale, cfg?.bannerScale, anchorMode)
    }

    private fun setTextDp(tv: TextView, dpSize: Float) {
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dpSize)
    }

    private fun measureTextPx(
        text: CharSequence,
        dpSize: Float,
        tf: Typeface,
        letterSpacing: Float = 0f,
        tnum: Boolean = false
    ): Float {
        if (text.isEmpty()) return 0f
        val paint = TextPaint().apply {
            isAntiAlias = true
            typeface = tf
            textSize = dpSize * context.resources.displayMetrics.density
            this.letterSpacing = letterSpacing
            if (tnum) fontFeatureSettings = "tnum"
        }
        return Layout.getDesiredWidth(text, paint)
    }

    private fun applyStatusPillStyle(
        pill: TextView,
        label: String,
        dpSize: Float,
        bgColor: Int,
        strokeColor: Int,
        txtColor: Int,
        padH: Int,
        padV: Int
    ) {
        pill.text = label.uppercase()
        setTextDp(pill, dpSize)
        pill.setTextColor(txtColor)
        pill.setPadding(padH, padV, padH, padV)
        (pill.background as? GradientDrawable)?.apply {
            setColor(bgColor)
            setStroke(dp(1), strokeColor)
        }
    }

    private fun compactStatusLabel(raw: String): String {
        val t = raw.trim()
        if (t.isBlank()) return ""
        val up = t.uppercase()
        return when {
            up.startsWith("CONFERINDO") -> "CONFERINDO…"
            up == "RECUSA OFF" -> "VOCÊ DECIDE"
            up.contains("ROTA REAL PIOR") || up.contains("TRÂNSITO PIOR") || up.contains("TRANSITO PIOR") -> "VOCÊ DECIDE"
            up.contains("ROTA SEM RESPOSTA") || up.contains("LIMITE DE ROTAS") ->
                if (up.contains("NEGOCIA")) "VOCÊ NEGOCIA" else "VOCÊ DECIDE"
            up.contains("DUVIDOSO") || up.contains("DUVIDOSA") || up.contains("LOCAL INCERTO") -> "CONFIRA"
            up.contains("RECUSANDO CONFLITO") -> "CONFLITO"
            up.contains("RECUSANDO (DÚVIDA)") || up.contains("RECUSANDO (DUVIDA)") || up.contains("RECUSANDO (INCERTA)") -> "RECUSANDO"
            up.contains("SEM ÁREA DESENHADA") || up.contains("SEM AREA DESENHADA") -> "SEM ÁREA"
            up.contains("PAUSADO") -> "PAUSADO"
            up.contains("PREÇO BAIXOU") || up.contains("PRECO BAIXOU") -> "BAIXOU"
            up.contains("IR P/ CASA") -> "IR P/ CASA"
            up.contains("DUPLO ACEITE") -> "BLOQUEADO"
            else -> t
        }
    }

    private val duplicateMetricChipRegex = Regex("""(?i)^(nota\s|r\$\s?[\d.,]+/(h|km))""")

    private enum class Mark(val glyph: String, val priority: Int) {
        LOCK("■", 0),
        BAD("✕", 1),
        WARN("!", 2),
        ZONE("⇄", 3),
        INFO("▸", 4),
        NEUTRAL("", 5),
        OK("✓", 6)
    }

    private data class CheckItem(val mark: Mark, val text: String)

    private fun isNightNow(): Boolean {
        val ui = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (ui == Configuration.UI_MODE_NIGHT_YES) return true
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 19 || hour < 6
    }

    private fun userColorFor(decision: Decision, cfg: com.ligeirinho.filtrocorridas.model.FilterConfig?): Int? {
        if (cfg == null) return null
        val hex = when (decision) {
            Decision.INSIDE_AREA -> cfg.colorInsideHex
            Decision.INTER_ZONE -> cfg.colorInterZoneHex
            Decision.RETURN_TO_AREA -> cfg.colorYellowReturnHex
            Decision.OUTSIDE_AREA -> cfg.colorOutsideHex
            Decision.UNCERTAIN -> null
            Decision.UNKNOWN_KEEP -> null
        }
        return CardPalette.parseHex(hex)
    }

    private fun bindRideCardViews(wrapper: FrameLayout, model: RideCardModel, allowSweep: Boolean) {
        val contentLayout = cardContentLayout ?: return
        val cfg = runCatching { ConfigRepository(context).load() }.getOrNull()
        val spec = computeCardSpec(cfg, model.anchorMode)
        val preset = spec.preset
        val dm = context.resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        val innerWidthPx = spec.cardInnerWidthDp * density

        // Sincroniza largura/topo da janela do overlay com a resolucao, tamanho e ancora adaptativa
        bannerParams?.let { lp ->
            val wantedW = (spec.cardWidthDp * density).roundToInt()
            val wantedY = dp(spec.topOffsetDp)
            if (lp.width != wantedW || lp.y != wantedY) {
                lp.width = wantedW
                lp.y = wantedY
                runCatching { windowManager.updateViewLayout(wrapper, lp) }
            }
        }

        val night = isNightNow()
        val isChecking = isCheckingModel(model)
        val isWorseRoute = !isChecking && CardPalette.isWorseRouteHex(model.zoneColorHex)
        val isNoTrafficResponse = !isChecking && CardPalette.isNoTrafficResponseHex(model.zoneColorHex)
        val isPureReject = RideCardBuilder.isPureRejectionCard(model)
        val rejectReasonSummary = if (isPureReject) RideCardBuilder.buildRejectReasonSummary(model) else null
        val o1Signal = if (isWorseRoute) CardPalette.worseRouteBannerStyle(night) else null
        val z3Footer = if (
            !isChecking &&
            !isWorseRoute &&
            !isNoTrafficResponse &&
            !isPureReject &&
            model.decision == Decision.UNCERTAIN &&
            !model.destinationZoneName.isNullOrBlank()
        ) {
            CardPalette.zoneFooterColors(model.destinationZoneColorHex, night)
        } else {
            null
        }
        val showZoneFooterZ3 = z3Footer != null
        val destHexNorm = model.destinationZoneColorHex?.trim()?.uppercase().orEmpty()
        val visualStyle = when {
            isChecking -> "CHECKING"
            isWorseRoute -> "WORSE_ROUTE:$destHexNorm"
            isNoTrafficResponse -> "NO_TRAFFIC_RESPONSE"
            showZoneFooterZ3 -> "UNCERTAIN_Z3:$destHexNorm"
            else -> model.zoneColorHex?.trim()?.uppercase().orEmpty()
        }
        val colorBlindMode = ColorBlindMode.fromKey(cfg?.colorBlindMode)
        val visualKey = "${model.decision}:$visualStyle:$isChecking:$night:${colorBlindMode.key}"
        val sweepSnapshot = if (
            allowSweep &&
            lastCardVisualKey != null &&
            lastCardVisualKey != visualKey &&
            contentLayout.width > 0 &&
            contentLayout.height > 0
        ) {
            runCatching {
                createBitmap(contentLayout.width, contentLayout.height).also { bmp ->
                    contentLayout.draw(Canvas(bmp))
                }
            }.getOrNull()
        } else {
            null
        }

        val pal = if (isWorseRoute) {
            CardPalette.applyColorBlindMode(
                colors = CardPalette.buildWorseRouteCardPalette(model.destinationZoneColorHex, night),
                decision = model.decision,
                night = night,
                mode = colorBlindMode,
                isChecking = false,
                isWorseRoute = true,
                isNoTraffic = false
            )
        } else {
            val zoneColor = model.zoneColorHex?.takeIf { it.isNotBlank() }?.let { CardPalette.parseHex(it) }
            CardPalette.build(
                userArgb = zoneColor ?: userColorFor(model.decision, cfg),
                decision = model.decision,
                night = night,
                isChecking = isChecking,
                colorBlindMode = colorBlindMode
            )
        }
        currentQuickCheckLightBg = pal.isLightBg
        currentQuickCheckSizeDp = spec.inlineCheckDp

        // ---- Fundo, borda, tarja O1, barra lateral e barra de tempo ----
        val cardStrokePx = if (isWorseRoute) dp(2) else dp(1)
        val effectiveCardStroke = o1Signal?.border ?: pal.cardStroke
        (contentLayout.background as? GradientDrawable)?.apply {
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            colors = intArrayOf(pal.bgTop, pal.bgBottom)
            setStroke(cardStrokePx, effectiveCardStroke)
        }
        if (isWorseRoute && o1Signal != null) {
            cardWorseRouteBanner?.apply {
                visibility = View.VISIBLE
                setBackgroundColor(o1Signal.bannerBg)
                setPadding(dp(spec.padHDp), dp(5), dp(spec.padHDp), dp(5))
            }
            cardWorseRouteBannerDivider?.apply {
                visibility = View.VISIBLE
                setBackgroundColor(o1Signal.border)
            }
            val bannerHeadline = model.worseRouteBannerText?.takeIf { it.isNotBlank() } ?: model.title.uppercase()
            cardWorseRouteBannerText?.apply {
                text = "⚠ $bannerHeadline"
                setTextColor(o1Signal.bannerText)
                setTextDp(this, spec.alertDp.coerceIn(9.8f, 12.0f))
            }
            val bannerRightTag = if (model.statusLabel.contains("PAUSADO", ignoreCase = true)) "PAUSADO" else "VOCÊ DECIDE"
            cardWorseRouteBannerTag?.apply {
                text = bannerRightTag
                setTextColor(o1Signal.tagText)
                setTextDp(this, (spec.statusDp * 0.94f).coerceIn(8.2f, 10.2f))
                (background as? GradientDrawable)?.setColor(o1Signal.tagBg)
            }
        } else {
            cardWorseRouteBanner?.visibility = View.GONE
            cardWorseRouteBannerDivider?.visibility = View.GONE
        }
        cardAccentBar?.apply {
            setBackgroundColor(pal.accent)
            val barW = dp(spec.accentBarDp)
            if (layoutParams.width != barW) {
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { width = barW }
            }
        }
        cardProgressTrack?.apply {
            setBackgroundColor(pal.progressTrack)
            val wantedH = dp(if (isPureReject || isWorseRoute || showZoneFooterZ3) 4 else 3)
            if (layoutParams.height != wantedH) {
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { height = wantedH }
            }
        }
        cardProgress?.setBackgroundColor(o1Signal?.progressFill ?: z3Footer?.stroke ?: pal.progressFill)

        // ---- Cabecalho SEMPRE em 1 linha: [badge] [app] [titulo flexivel] [mic] [pilula de status] [slot ✓] ----
        val badgeSizePx = dp(spec.badgeDp)
        val badgeGapPx = dp(6)
        cardBadge?.apply {
            text = CardPalette.glyph(model.decision, isChecking = isChecking, zoneColorHex = model.zoneColorHex)
            setTextDp(this, (spec.badgeDp * 0.56f).coerceIn(10f, 16f))
            setTextColor(o1Signal?.glyphText ?: pal.glyphOnAccent)
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                width = badgeSizePx
                height = badgeSizePx
                marginEnd = badgeGapPx
            }
            (background as? GradientDrawable)?.setColor(o1Signal?.glyphBg ?: pal.accent)
        }

        val app = model.appSource?.uppercase()
        var appChipTotalPx = 0f
        cardAppChip?.apply {
            if (app.isNullOrBlank()) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                val label = if (app == "UBER") "Uber" else app
                text = label
                setTextDp(this, spec.chipDp)
                val cPadH = dp(5)
                val cPadV = dp(1)
                setPadding(cPadH, cPadV, cPadH, cPadV)
                val chipBg = background as? GradientDrawable
                if (app == "UBER") {
                    chipBg?.setColor(Color.BLACK)
                    chipBg?.setStroke(dp(1), "#E5E7EB".toColorInt())
                    setTextColor(Color.WHITE)
                } else {
                    chipBg?.setColor("#FFD200".toColorInt())
                    if (pal.isLightBg) {
                        chipBg?.setStroke(dp(1), 0x4809090B)
                    } else {
                        chipBg?.setStroke(0, Color.TRANSPARENT)
                    }
                    setTextColor("#111111".toColorInt())
                }
                val cMarginEnd = dp(6)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    marginStart = 0
                    marginEnd = cMarginEnd
                }
                appChipTotalPx = measureTextPx(label, spec.chipDp, typefaceTextBold) + cPadH * 2 + cMarginEnd + dp(2)
            }
        }

        val micSizePx = dp(spec.voiceMicDp)
        var micTotalPx = 0f
        cardVoiceMic?.apply {
            if (model.voiceListening) {
                visibility = View.VISIBLE
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = micSizePx
                    height = micSizePx
                    marginStart = dp(5)
                }
                setColorFilter(pal.pillText)
                (background as? GradientDrawable)?.apply {
                    setColor(pal.pillBg)
                    setStroke(dp(1), pal.pillStroke)
                }
                if (cardVoiceMicAnimator?.isRunning != true) {
                    cardVoiceMicAnimator?.cancel()
                    cardVoiceMicAnimator = ObjectAnimator.ofFloat(this, View.ALPHA, 1f, 0.42f).apply {
                        duration = 800L
                        repeatMode = ObjectAnimator.REVERSE
                        repeatCount = ObjectAnimator.INFINITE
                        start()
                    }
                }
                micTotalPx = (micSizePx + dp(5)).toFloat()
            } else {
                cardVoiceMicAnimator?.cancel()
                cardVoiceMicAnimator = null
                alpha = 1f
                visibility = View.GONE
            }
        }

        val showInlineSlot = hasActiveQuickSlot && !isChecking && quickConfirmedStatus == null
        var inlineCheckTotalPx = 0f
        cardInlineCheckSlot?.apply {
            if (showInlineSlot) {
                val slotPx = dp(spec.inlineCheckDp)
                visibility = View.INVISIBLE
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = slotPx
                    height = slotPx
                    marginStart = dp(5)
                }
                inlineCheckTotalPx = (slotPx + dp(5)).toFloat()
            } else {
                visibility = View.GONE
            }
        }

        val confirmedText = quickConfirmedStatus
        val statusRaw = when {
            confirmedText != null -> confirmedText
            isWorseRoute && !model.destinationZoneName.isNullOrBlank() -> "→ ${model.destinationZoneName}"
            isWorseRoute -> ""
            else -> compactStatusLabel(model.statusLabel)
        }
        val effectiveTitle = when {
            isWorseRoute && !model.destinationZoneName.isNullOrBlank() ->
                if (confirmedText == null) "Destino" else "Destino · ${model.destinationZoneName}"
            model.decision == Decision.UNCERTAIN && model.title == "Local incerto — confira" -> {
                val pickup = model.structured?.pickup?.state == SlotState.WARN
                val dropoff = model.structured?.dropoff?.state == SlotState.WARN
                when {
                    pickup && dropoff -> "Confira os locais"
                    pickup -> "Confira o embarque"
                    dropoff -> "Confira o destino"
                    else -> model.title
                }
            }
            else -> model.title
        }
        val sPadH = dp(6)
        val sPadV = dp(3)
        val fixedLeftPx = badgeSizePx + badgeGapPx + appChipTotalPx
        val reservedForTitlePx = dp(86).toFloat()
        val availPillPx = (innerWidthPx - fixedLeftPx - micTotalPx - inlineCheckTotalPx - reservedForTitlePx).coerceAtLeast(dp(64).toFloat())
        val rawStatusPx = if (statusRaw.isBlank()) 0f else {
            measureTextPx(statusRaw.uppercase(), spec.statusDp, typefaceTextBold, 0.04f) + sPadH * 2 + dp(4)
        }
        val fittedStatusDp = if (rawStatusPx > availPillPx && rawStatusPx > 0f) {
            (spec.statusDp * (availPillPx / rawStatusPx)).coerceIn(7.8f, spec.statusDp)
        } else {
            spec.statusDp
        }
        val finalStatusPx = if (statusRaw.isBlank()) 0f else {
            measureTextPx(statusRaw.uppercase(), fittedStatusDp, typefaceTextBold, 0.04f) + sPadH * 2 + dp(5)
        }

        cardStatusRowBelow?.visibility = View.GONE
        if (statusRaw.isBlank()) {
            cardStatusPill?.visibility = View.GONE
        } else {
            cardStatusPill?.let {
                it.visibility = View.VISIBLE
                val pBg = if (confirmedText != null) "#FF047857".toColorInt() else pal.pillBg
                val pStroke = if (confirmedText != null) "#FF6EE7B7".toColorInt() else pal.pillStroke
                val pTxt = if (confirmedText != null) Color.WHITE else pal.pillText
                applyStatusPillStyle(it, statusRaw, fittedStatusDp, pBg, pStroke, pTxt, sPadH, sPadV)
            }
        }

        val naturalTitlePx = measureTextPx(effectiveTitle, spec.titleDp, typefaceTextSemiBold)
        cardTitle?.apply {
            text = effectiveTitle
            setTextColor(pal.textPrimary)
            val availTitlePx = (innerWidthPx - fixedLeftPx - micTotalPx - finalStatusPx - inlineCheckTotalPx)
                .coerceAtLeast(dp(72).toFloat())
            val fittedTitleDp = if (naturalTitlePx > availTitlePx && naturalTitlePx > 0f) {
                (spec.titleDp * (availTitlePx / naturalTitlePx)).coerceIn((spec.titleDp - 2.2f).coerceAtLeast(10.5f), spec.titleDp)
            } else {
                spec.titleDp
            }
            setTextDp(this, fittedTitleDp)
            maxLines = 1
        }

        // ---- Valores: corrida (esq.) e R$/h (dir.), auto-ajustados para nunca cortar/sobrepor ----
        val structured = model.structured
        val effectivePriceText = (structured?.priceText ?: model.priceText).orEmpty()
        val effectiveHourlyText = (structured?.hourlyText ?: model.hourlyText).orEmpty()
        val hasPrice = effectivePriceText.isNotBlank() || effectiveHourlyText.isNotBlank()
        cardPriceRow?.visibility = if (hasPrice) View.VISIBLE else View.GONE
        if (hasPrice) {
            val priceSpan = if (structured != null) {
                heroPriceSpan(effectivePriceText, structured.priceState, pal)
            } else {
                moneySpan(effectivePriceText, pal.textPrimary, pal.textSecondary)
            }
            val hourlySpan = if (structured != null) {
                heroHourlySpan(effectiveHourlyText, structured.hourlyState, pal)
            } else {
                moneySpan(effectiveHourlyText, pal.accentText, pal.textSecondary)
            }
            val pricePx = measureTextPx(priceSpan, spec.heroDp, typefaceSemiBold, -0.01f, tnum = true)
            val hourlyPx = measureTextPx(hourlySpan, spec.heroDp, typefaceSemiBold, -0.01f, tnum = true)
            val heroDp = CardLayoutMetrics.fitPairFontDp(
                baseDp = spec.heroDp,
                minDp = 15f,
                leftPxAtBase = pricePx,
                rightPxAtBase = hourlyPx,
                gapPx = dp(10).toFloat(),
                innerWidthPx = innerWidthPx
            )
            cardPrice?.apply {
                text = priceSpan
                setTextDp(this, heroDp)
                visibility = if (priceSpan.isEmpty()) View.GONE else View.VISIBLE
            }
            cardHourly?.apply {
                text = hourlySpan
                setTextDp(this, heroDp)
                visibility = if (hourlySpan.isEmpty()) View.GONE else View.VISIBLE
            }
        }

        // ---- Sub-meta condicional do Hero (ex.: "mín R$ 7,00" à esq. / "mín 40" à dir.) ----
        val priceMeta = structured?.priceMeta?.takeIf { it.isNotBlank() }
        val hourlyMeta = structured?.hourlyMeta?.takeIf { it.isNotBlank() }
        val showHeroMeta = structured != null && (priceMeta != null || hourlyMeta != null)
        cardHeroMetaRow?.visibility = if (showHeroMeta) View.VISIBLE else View.GONE
        if (structured != null && (priceMeta != null || hourlyMeta != null)) {
            cardPriceMeta?.apply {
                text = priceMeta.orEmpty()
                setTextDp(this, spec.heroMetaDp)
                setTextColor(slotSemanticColor(structured.priceState, pal, pal.textSecondary))
                visibility = View.VISIBLE
            }
            cardHourlyMeta?.apply {
                text = hourlyMeta.orEmpty()
                setTextDp(this, spec.heroMetaDp)
                setTextColor(slotSemanticColor(structured.hourlyState, pal, pal.textSecondary))
                visibility = if (hourlyMeta != null) View.VISIBLE else View.GONE
            }
        }

        // ---- Faixa "Motivo em Destaque" (Proposta A — somente em cards puros de recusa) ----
        val rejectHeadline = rejectReasonSummary?.headline?.takeIf { it.isNotBlank() }
        var displayedReason: String? = null
        cardRejectReasonStrip?.apply {
            if (isPureReject && rejectHeadline != null) {
                visibility = View.VISIBLE
                val available = innerWidthPx - paddingLeft - paddingRight
                val full = buildRejectReasonSpannable(rejectHeadline, pal)
                val fullWidth = measureTextPx(full, spec.alertDp, typefaceTextBold)
                val useShort = fullWidth > available && rejectReasonSummary.shortHeadline != rejectHeadline
                val line = if (useShort) buildRejectReasonSpannable(rejectReasonSummary.shortHeadline, pal) else full
                text = line
                contentDescription = rejectHeadline
                val lineWidth = if (line === full) fullWidth else measureTextPx(line, spec.alertDp, typefaceTextBold)
                val fitted = CardLayoutMetrics.fitSingleLineDp(spec.alertDp, 10f, lineWidth, available)
                setTextDp(this, fitted)
                if (lineWidth * fitted / spec.alertDp <= available) {
                    displayedReason = if (useShort) rejectReasonSummary.shortHeadline else rejectHeadline
                }
                (background as? GradientDrawable)?.apply {
                    setColor(pal.reasonBg)
                    setStroke(dp(1), pal.reasonStroke)
                }
            } else {
                visibility = View.GONE
            }
        }

        // ---- Combustivel + Lucro: SEMPRE 1 linha (abrevia combustivel + ajusta fonte; nunca empilha em 2 linhas) ----
        val hasFuel = spec.showFuelRow &&
            (!model.fuelText.isNullOrBlank() || !model.profitText.isNullOrBlank())
        cardFuelRow?.visibility = if (hasFuel) View.VISIBLE else View.GONE
        if (hasFuel) {
            val fuelIcon = if (cfg?.fuelType == com.ligeirinho.filtrocorridas.model.FilterConfig.FUEL_ELETRICO) "⚡" else "⛽"
            val rawFuel = model.fuelText?.takeIf { it.isNotBlank() }
            var fuelSpan: CharSequence = rawFuel?.let { buildFuelSpan(it, fuelIcon, pal) } ?: ""
            val profitColor = if (model.profitPositive) pal.ok else pal.bad
            val profitSpan: CharSequence = model.profitText?.takeIf { it.isNotBlank() }?.let {
                SpannableStringBuilder("💰 ").append(splitValue(it, "Lucro ", profitColor, pal.textTertiary, valueFirst = false))
            } ?: ""

            val fuelGapPx = dp(8).toFloat()
            var fuelPx = measureTextPx(fuelSpan, spec.fuelDp, typefaceMedium, tnum = true)
            val profitPx = measureTextPx(profitSpan, spec.fuelDp, typefaceMedium, tnum = true)
            if (rawFuel != null && fuelPx + profitPx + fuelGapPx > innerWidthPx) {
                val compacted = compactFuelText(rawFuel)
                if (compacted != rawFuel) {
                    fuelSpan = buildFuelSpan(compacted, fuelIcon, pal)
                    fuelPx = measureTextPx(fuelSpan, spec.fuelDp, typefaceMedium, tnum = true)
                }
            }
            val fuelFontDp = CardLayoutMetrics.fitPairFontDp(
                baseDp = spec.fuelDp,
                minDp = 8.5f,
                leftPxAtBase = fuelPx,
                rightPxAtBase = profitPx,
                gapPx = fuelGapPx,
                innerWidthPx = innerWidthPx
            )

            cardFuelRow?.orientation = LinearLayout.HORIZONTAL
            cardFuel?.apply {
                text = fuelSpan
                setTextDp(this, fuelFontDp)
                visibility = if (fuelSpan.isEmpty()) View.GONE else View.VISIBLE
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            cardProfit?.apply {
                text = profitSpan
                setTextDp(this, fuelFontDp)
                visibility = if (profitSpan.isEmpty()) View.GONE else View.VISIBLE
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(8)
                }
            }
        }

        val showDivider: Boolean
        if (structured != null) {
            cardReason?.visibility = View.GONE
            cardMetrics?.visibility = View.GONE
            cardChecks?.visibility = View.GONE
            cardDetails?.visibility = View.GONE

            // ---- Faixa 3: Grade Fixa 4 Colunas (Col 0=R$/km, Col 1=Total/Paradas, Col 2=Emb km, Col 3=Nota ★) ----
            cardMetricGrid?.visibility = View.VISIBLE
            val gridGapPx = dp(3)
            val cellPadHPx = dp(4)
            val cellInnerPx = (((innerWidthPx - gridGapPx * 3f) / 4f) - cellPadHPx * 2f - dp(3))
                .coerceAtLeast(dp(36).toFloat())
            val slots = structured.gridSlots
            val dimNonBadCells = isPureReject && slots.any { it.state == SlotState.BAD }
            cardGridCells.forEachIndexed { idx, cell ->
                val slot = slots.getOrNull(idx) ?: MetricSlot("—", "", SlotState.NEUTRAL)
                cell.container.alpha = if (dimNonBadCells && (slot.state == SlotState.OK || slot.state == SlotState.NEUTRAL)) 0.90f else 1.0f
                val (bgColor, strokeColor) = when (slot.state) {
                    SlotState.BAD -> pal.cellBadBg to pal.cellBadStroke
                    SlotState.WARN -> pal.cellWarnBg to pal.cellWarnStroke
                    else -> pal.cellBg to pal.cellStroke
                }
                (cell.container.background as? GradientDrawable)?.apply {
                    setColor(bgColor)
                    setStroke(dp(1), strokeColor)
                }
                val valSpan = buildGridValueSpannable(slot, pal)
                val valPx = measureTextPx(valSpan, spec.gridValueDp, typefaceSemiBold, tnum = true)
                val fittedValDp = CardLayoutMetrics.fitSingleLineDp(spec.gridValueDp, 8.5f, valPx, cellInnerPx)
                cell.valueTv.apply {
                    text = valSpan
                    setTextDp(this, fittedValDp)
                    maxLines = 1
                    ellipsize = null
                }

                val subTypeface = if (slot.state == SlotState.BAD || slot.state == SlotState.WARN) {
                    typefaceTextMedium
                } else {
                    typefaceTextRegular
                }
                val subColor = when (slot.state) {
                    SlotState.BAD -> pal.bad
                    SlotState.WARN -> pal.warn
                    else -> pal.textTertiary
                }
                val subText = CardLayoutMetrics.keepTogether(slot.sublabel)
                val subPx = measureTextPx(subText, spec.gridSubDp, subTypeface)
                val fittedSubDp = CardLayoutMetrics.fitSingleLineDp(spec.gridSubDp, 7.2f, subPx, cellInnerPx)
                cell.subTv.apply {
                    text = subText
                    typeface = subTypeface
                    setTextColor(subColor)
                    setTextDp(this, fittedSubDp)
                    maxLines = 1
                    ellipsize = null
                }
            }

            // ---- Faixa 5 (Alerta especial) + Faixa 6 (Emb SEMPRE em cima, Dest SEMPRE embaixo) ----
            if (spec.showAddressPair) {
                cardCompactExtraRow?.visibility = View.GONE
                val activeAlert = RideCardBuilder.remainingAlertsAfterReasonStrip(model, isChecking, rejectReasonSummary).firstOrNull()
                cardAlertRow?.apply {
                    if (activeAlert != null && activeAlert.text.isNotBlank()) {
                        visibility = View.VISIBLE
                        text = buildAlertSpannable(activeAlert, pal)
                        setTextDp(this, spec.alertDp)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    } else {
                        visibility = View.GONE
                    }
                }
                val pickupSlot = structured.pickup
                cardPickupRow?.apply {
                    if (pickupSlot != null && pickupSlot.text.isNotBlank()) {
                        visibility = View.VISIBLE
                        text = buildAddressSpannable(RideCardBuilder.addressForDisplay(pickupSlot, displayedReason), pal)
                        setTextDp(this, spec.detailDp)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    } else {
                        visibility = View.GONE
                    }
                }
                val dropoffSlot = structured.dropoff
                val showDropoffInBody = !showZoneFooterZ3 && dropoffSlot != null && dropoffSlot.text.isNotBlank()
                cardDropoffRow?.apply {
                    if (showDropoffInBody) {
                        visibility = View.VISIBLE
                        text = buildAddressSpannable(RideCardBuilder.addressForDisplay(dropoffSlot, displayedReason), pal)
                        setTextDp(this, spec.detailDp)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    } else {
                        visibility = View.GONE
                    }
                }
                val hasAlert = activeAlert != null && activeAlert.text.isNotBlank()
                val hasPickup = pickupSlot != null && pickupSlot.text.isNotBlank()
                showDivider = hasAlert || hasPickup || showDropoffInBody
            } else {
                // ---- COMPACTO: Grade Fixa 4 Colunas + 1 linha condicional se houver erro fora da grade ----
                cardAlertRow?.visibility = View.GONE
                cardPickupRow?.visibility = View.GONE
                cardDropoffRow?.visibility = View.GONE
                val extra = if (spec.showCompactExtraReason && !(isPureReject && rejectHeadline != null)) {
                    (structured.compactExtraReason ?: RideCardBuilder.compactExtraReason(structured))
                        ?.takeUnless { isChecking && RideCardBuilder.isRedundantCheckingNote(it.text) }
                } else {
                    null
                }
                cardCompactExtraRow?.apply {
                    if (extra != null && extra.text.isNotBlank()) {
                        visibility = View.VISIBLE
                        text = buildAlertSpannable(extra, pal)
                        setTextDp(this, spec.reasonDp)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    } else {
                        visibility = View.GONE
                    }
                }
                showDivider = false
            }
        } else {
            // ---- Retrocompatibilidade (model.structured == null: avisos simples / Favoritos / Negocia abort) ----
            cardMetricGrid?.visibility = View.GONE
            cardGridCells.forEach { it.container.alpha = 1.0f }
            cardAlertRow?.visibility = View.GONE
            cardPickupRow?.visibility = View.GONE
            cardDropoffRow?.visibility = View.GONE
            cardCompactExtraRow?.visibility = View.GONE

            val (rawChips, rawDetails) = splitChecklist(model.checklist)
            val chips = rawChips.map { parseMark(it) }.sortedBy { it.mark.priority }
            val details = rawDetails.map { parseMark(it) }

            cardReason?.apply {
                if (preset != CardLayoutMetrics.SizePreset.COMPACT) {
                    visibility = View.GONE
                } else {
                    val problem = (chips + details)
                        .filter { it.mark.priority <= Mark.INFO.priority }
                        .minByOrNull { it.mark.priority }
                    val item = problem ?: details.firstOrNull() ?: CheckItem(Mark.OK, "Tudo dentro dos critérios")
                    visibility = View.VISIBLE
                    text = buildChecksSpannable(listOf(item), "", pal)
                    setTextDp(this, spec.reasonDp)
                    maxLines = spec.reasonMaxLines
                }
            }

            cardMetrics?.apply {
                if (preset == CardLayoutMetrics.SizePreset.COMPACT || model.secondaryMetrics.isEmpty()) {
                    visibility = View.GONE
                } else {
                    visibility = View.VISIBLE
                    text = model.secondaryMetrics.joinToString("  ·  ") { CardLayoutMetrics.keepTogether(it) }
                    setTextDp(this, spec.metricsDp)
                    setTextColor(pal.textSecondary)
                    maxLines = 1
                }
            }

            val shownChips = when (preset) {
                CardLayoutMetrics.SizePreset.COMPACT -> emptyList()
                CardLayoutMetrics.SizePreset.LARGE -> chips.filterNot {
                    it.mark == Mark.OK && duplicateMetricChipRegex.containsMatchIn(it.text.trim())
                }
                CardLayoutMetrics.SizePreset.NORMAL -> {
                    val problems = chips.filter { it.mark != Mark.OK }
                    val areaItems = details.filter { it.mark == Mark.OK || it.mark == Mark.BAD || it.mark == Mark.WARN }
                    val okCount = chips.count { it.mark == Mark.OK } + areaItems.count { it.mark == Mark.OK }
                    val total = chips.size + areaItems.size
                    if (okCount > 0) problems + CheckItem(Mark.OK, "$okCount/$total ok") else problems
                }
            }
            cardChecks?.apply {
                if (shownChips.isEmpty()) {
                    visibility = View.GONE
                } else {
                    visibility = View.VISIBLE
                    text = buildChecksSpannable(shownChips, "   ", pal, keepItemsIntact = true)
                    setTextDp(this, spec.checksDp)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            }

            val cleanDetails = details.filterNot { item ->
                RideCardBuilder.isRedundantCheckingNote(item.text)
            }.map { item ->
                val compactTxt = item.text
                    .replace("Embarque:", "Emb:")
                    .replace("Destino:", "Dest:")
                item.copy(text = compactTxt)
            }
            // Preserva a ordem natural (nunca inverte Dest: acima de Emb:!)
            val filteredDetails = when (preset) {
                CardLayoutMetrics.SizePreset.COMPACT -> emptyList()
                CardLayoutMetrics.SizePreset.NORMAL -> {
                    val urgent = cleanDetails.filter { it.mark == Mark.BAD || it.mark == Mark.WARN || it.mark == Mark.LOCK }
                    (if (urgent.isNotEmpty()) urgent else cleanDetails).take(spec.maxDetailLines.coerceAtLeast(1))
                }
                CardLayoutMetrics.SizePreset.LARGE -> cleanDetails.take(spec.maxDetailLines)
            }
            cardDetails?.let { box ->
                box.removeAllViews()
                if (filteredDetails.isEmpty()) {
                    box.visibility = View.GONE
                } else {
                    box.visibility = View.VISIBLE
                    filteredDetails.forEach { item ->
                        box.addView(TextView(context).apply {
                            text = buildChecksSpannable(listOf(item), "", pal)
                            setTextDp(this, spec.detailDp)
                            typeface = typefaceTextRegular
                            maxLines = spec.detailMaxLinesPerRow
                            ellipsize = TextUtils.TruncateAt.END
                            setLineSpacing(dp(1).toFloat(), 1f)
                            setPadding(0, dp(1), 0, dp(1))
                        })
                    }
                }
            }
            showDivider = preset != CardLayoutMetrics.SizePreset.COMPACT && (shownChips.isNotEmpty() || filteredDetails.isNotEmpty())
        }

        cardDivider?.apply {
            setBackgroundColor(pal.divider)
            visibility = if (showDivider) View.VISIBLE else View.GONE
        }

        // ---- Rodape bicolor Z3 (Local Incerto A3 com regiao de destino conhecida) ----
        if (z3Footer != null) {
            cardZoneFooterTopBorder?.apply {
                visibility = View.VISIBLE
                setBackgroundColor(z3Footer.stroke)
            }
            cardZoneFooterBand?.apply {
                visibility = View.VISIBLE
                setBackgroundColor(z3Footer.bg)
                setPadding(dp(spec.padHDp), dp(6), dp(spec.padHDp), dp(7))
            }
            cardZoneFooterTitle?.apply {
                text = "➔ DESTINO · ${model.destinationZoneName!!.uppercase()}"
                setTextColor(z3Footer.titleText)
                setTextDp(this, spec.alertDp.coerceIn(9.8f, 12.0f))
            }
            cardZoneFooterColorPill?.apply {
                text = z3Footer.colorLabel.uppercase()
                setTextColor(z3Footer.titleText)
                setTextDp(this, (spec.statusDp * 0.90f).coerceIn(8.0f, 10.0f))
                (background as? GradientDrawable)?.apply {
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1), z3Footer.stroke)
                }
            }
            val footerAddrText = structured?.dropoff?.text?.trim()?.takeIf { it.isNotBlank() && spec.showAddressPair }
            cardZoneFooterAddr?.apply {
                if (footerAddrText != null) {
                    visibility = View.VISIBLE
                    text = footerAddrText
                    setTextColor(z3Footer.addressText)
                    setTextDp(this, spec.detailDp)
                } else {
                    visibility = View.GONE
                }
            }
        } else {
            cardZoneFooterTopBorder?.visibility = View.GONE
            cardZoneFooterBand?.visibility = View.GONE
        }

        cardBody?.setPadding(dp(spec.padHDp), dp(spec.padTopDp), dp(spec.padHDp), dp(spec.padBottomDp))

        if (sweepSnapshot != null) {
            val sweepAccent = o1Signal?.border ?: z3Footer?.stroke ?: pal.accent
            cardSweepOverlay?.startSweep(sweepSnapshot, sweepAccent, 420L)
        } else if (allowSweep) {
            cardSweepOverlay?.clear()
        }
        lastCardVisualKey = visualKey
        if (quickView != null) {
            wrapper.post { repositionQuickView(wrapper) }
        }
    }

    fun showStatus(decision: Decision, message: String, autoHideMs: Long = 4500L) {
        val headline = when (decision) {
            Decision.INSIDE_AREA -> if (message.contains("Zonas desligadas")) "Dentro dos critérios" else "Dentro da área"
            Decision.INTER_ZONE -> "Corrida entre zonas"
            Decision.RETURN_TO_AREA -> "Retorno à área"
            Decision.OUTSIDE_AREA -> "Fora dos critérios"
            Decision.UNCERTAIN -> "Local incerto — confira"
            Decision.UNKNOWN_KEEP -> "Aviso do filtro"
        }
        showRideStatus(decision, headline, null, message, autoHideMs)
    }

    // ------------------------------------------------------------------
    // Botao ✓ rapido embutido no cabecalho (+0 dp fora do card)
    // ------------------------------------------------------------------

    private fun slotCenterOnScreen(wrapper: View, slot: View): Pair<Int, Int>? {
        if (wrapper.width <= 0 || slot.width <= 0 || slot.height <= 0 || slot.visibility != View.INVISIBLE) return null
        var xInWrapper = 0
        var yInWrapper = 0
        var cur: View? = slot
        while (cur != null && cur !== wrapper) {
            xInWrapper += cur.left
            yInWrapper += cur.top
            cur = cur.parent as? View
        }
        val screenW = context.resources.displayMetrics.widthPixels
        val cardLeft = ((screenW - wrapper.width) / 2).coerceAtLeast(0)
        val cardTopY = bannerParams?.y ?: dp(54)
        return (cardLeft + xInWrapper + slot.width / 2) to (cardTopY + yInWrapper + slot.height / 2)
    }

    private fun showQuickButton(card: View, autoHideMs: Long, attempt: Int = 0) {
        if (!bannerShowing || bannerContainer !== card || !hasActiveQuickSlot || quickConfirmedStatus != null) return
        val slot = cardInlineCheckSlot
        if (slot == null || card.height <= 0 || slot.width <= 0 || slot.visibility != View.INVISIBLE) {
            if (attempt < 6) card.postDelayed({ showQuickButton(card, autoHideMs, attempt + 1) }, 60L)
            return
        }
        val center = slotCenterOnScreen(card, slot) ?: return
        val circlePx = dp(currentQuickCheckSizeDp).coerceAtLeast(dp(26))
        val touchPx = maxOf(circlePx, dp(38))
        val targetX = (center.first - touchPx / 2).coerceAtLeast(0)
        val targetY = (center.second - touchPx / 2).coerceAtLeast(0)

        val view = quickView ?: FrameLayout(context).apply {
            val circle = TextView(context).apply {
                text = "✓"
                typeface = typefaceBold
                setTextDp(this, 15f)
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor("#FF047857".toColorInt())
                    setStroke(dp(2), if (currentQuickCheckLightBg) "#FF09090B".toColorInt() else "#F2FFFFFF".toColorInt())
                }
                elevation = dp(4).toFloat()
            }
            addView(circle, FrameLayout.LayoutParams(circlePx, circlePx, Gravity.CENTER))
            contentDescription = "Validar esta corrida: se ela tocar de novo, o app aceita"
            setOnClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                val cb = quickCallback
                quickCallback = null
                cb?.invoke()
            }
        }.also { v ->
            val lp = WindowManager.LayoutParams(
                touchPx,
                touchPx,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = targetX
                y = targetY
            }
            try {
                windowManager.addView(v, lp)
                quickView = v
                quickParams = lp
            } catch (e: Exception) {
                AppLog.failure("card:rapido", "Mostrar o botão rápido do card", e, context)
                return
            }
        }
        (view.getChildAt(0) as? TextView)?.let { circle ->
            (circle.background as? GradientDrawable)?.setStroke(
                dp(2),
                if (currentQuickCheckLightBg) "#FF09090B".toColorInt() else "#F2FFFFFF".toColorInt()
            )
            val clp = circle.layoutParams
            if (clp.width != circlePx || clp.height != circlePx) {
                clp.width = circlePx
                clp.height = circlePx
                circle.layoutParams = clp
            }
        }
        quickParams?.let { lp ->
            if (lp.x != targetX || lp.y != targetY || lp.width != touchPx || lp.height != touchPx) {
                lp.x = targetX
                lp.y = targetY
                lp.width = touchPx
                lp.height = touchPx
                runCatching { windowManager.updateViewLayout(view, lp) }
            }
        }
        view.visibility = View.VISIBLE
        mainHandler.removeCallbacks(removeQuickRunnable)
        mainHandler.postDelayed(removeQuickRunnable, autoHideMs + 1500L)
    }

    /** Troca o status do cabecalho para "✓ ACEITO SE TOCAR" sem abrir pílula fora do card. */
    fun confirmQuickAction(text: String, @Suppress("UNUSED_PARAMETER") hideAfterMs: Long = 2200L) {
        mainHandler.post {
            removeQuickView()
            val statusTxt = if (text.contains("Aceita", ignoreCase = true) && !text.contains("tocar", ignoreCase = true)) {
                "✓ ACEITA"
            } else {
                "✓ ACEITO SE TOCAR"
            }
            quickConfirmedStatus = statusTxt
            hasActiveQuickSlot = false
            cardInlineCheckSlot?.visibility = View.GONE
            val cfg = runCatching { ConfigRepository(context).load() }.getOrNull()
            val spec = computeCardSpec(cfg)
            cardStatusPill?.let { pill ->
                pill.visibility = View.VISIBLE
                applyStatusPillStyle(
                    pill = pill,
                    label = statusTxt,
                    dpSize = spec.statusDp,
                    bgColor = "#FF047857".toColorInt(),
                    strokeColor = "#FF6EE7B7".toColorInt(),
                    txtColor = Color.WHITE,
                    padH = dp(6),
                    padV = dp(2)
                )
            }
        }
    }

    private fun repositionQuickView(card: View) {
        val v = quickView ?: return
        val lp = quickParams ?: return
        val slot = cardInlineCheckSlot ?: return
        if (!bannerShowing || bannerContainer !== card || card.height <= 0) return
        val center = slotCenterOnScreen(card, slot) ?: return
        val newX = (center.first - lp.width / 2).coerceAtLeast(0)
        val newY = (center.second - lp.height / 2).coerceAtLeast(0)
        if (lp.x != newX || lp.y != newY) {
            lp.x = newX
            lp.y = newY
            runCatching { windowManager.updateViewLayout(v, lp) }
        }
    }

    private fun removeQuickWindowOnly() {
        mainHandler.removeCallbacks(removeQuickRunnable)
        quickView?.let { v -> runCatching { windowManager.removeView(v) } }
        quickView = null
        quickParams = null
    }

    private fun removeQuickView() {
        removeQuickWindowOnly()
        quickCallback = null
    }

    /**
     * Desenha o card que esta na tela numa imagem (para juntar com a foto da corrida).
     * Espera o card terminar de desenhar; devolve null se ele nao estiver visivel.
     */
    fun captureRideCardBitmap(delayMs: Long = 380L, onResult: (Bitmap?) -> Unit) {
        mainHandler.postDelayed({
            val v = bannerContainer
            val bmp = if (v != null && bannerShowing && v.width > 0 && v.height > 0) {
                runCatching {
                    createBitmap(v.width, v.height).also { b -> v.draw(Canvas(b)) }
                }.getOrNull()
            } else {
                null
            }
            onResult(bmp)
        }, delayMs)
    }

    fun hideBanner() {
        bannerShowing = false
        bannerIsSticky = false
        bannerIsOfferCard = false
        bannerShownAtMs = 0L
        bannerScreenTopPx = 0
        bannerScreenBottomPx = 0
        mainHandler.post {
            removeQuickView()
            mainHandler.removeCallbacks(hideBannerRunnable)
            cardProgressAnimator?.cancel()
            cardProgressAnimator = null
            cardProgressScanAnimator?.cancel()
            cardProgressScanAnimator = null
            cardVoiceMicAnimator?.cancel()
            cardVoiceMicAnimator = null
            cardSweepOverlay?.clear()
            lastCardVisualKey = null
            hasActiveQuickSlot = false
            quickConfirmedStatus = null
            bannerContainer?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {}
            }
            bannerContainer = null
            cardContentLayout = null
            cardSweepOverlay = null
            cardWorseRouteBanner = null
            cardWorseRouteBannerText = null
            cardWorseRouteBannerTag = null
            cardWorseRouteBannerDivider = null
            cardZoneFooterTopBorder = null
            cardZoneFooterBand = null
            cardZoneFooterTitle = null
            cardZoneFooterColorPill = null
            cardZoneFooterAddr = null
            bannerParams = null
            cardAccentBar = null
            cardBadge = null
            cardAppChip = null
            cardTitle = null
            cardVoiceMic = null
            cardStatusPill = null
            cardInlineCheckSlot = null
            cardStatusRowBelow = null
            cardStatusPillBelow = null
            cardPriceRow = null
            cardPrice = null
            cardHourly = null
            cardHeroMetaRow = null
            cardPriceMeta = null
            cardHourlyMeta = null
            cardRejectReasonStrip = null
            cardMetricGrid = null
            cardGridCells = emptyList()
            cardReason = null
            cardMetrics = null
            cardFuelRow = null
            cardFuel = null
            cardProfit = null
            cardDivider = null
            cardAlertRow = null
            cardPickupRow = null
            cardDropoffRow = null
            cardCompactExtraRow = null
            cardChecks = null
            cardDetails = null
            cardBody = null
            cardProgressTrack = null
            cardProgress = null
            // Card saiu: o botao flutuante volta (se nao tiver oferta na tela)
            applyFloatingVisibility()
        }
    }

    // ------------------------------------------------------------------
    // Helpers do card
    // ------------------------------------------------------------------

    /**
     * Separa o checklist em "chips" curtos (✔ Nota 4,95 • ✘ R$36/h) e linhas de detalhe (✔ Embarque: Rua X).
     */
    private fun splitChecklist(raw: String): Pair<List<String>, List<String>> {
        val chips = mutableListOf<String>()
        val details = mutableListOf<String>()
        raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            val parts = line.split("  •  ").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size > 1) {
                chips.addAll(parts)
            } else if (line.length <= 24 && (line.startsWith("✔") || line.startsWith("✘"))) {
                chips.add(line)
            } else {
                details.add(line)
            }
        }
        return chips to details
    }

    /** Le o simbolo do inicio do item (✔ ✘ ⚠ 🟡 🟣 📍 🔒...) e devolve categoria + texto limpo. */
    private fun parseMark(raw: String): CheckItem {
        val t = raw.trim()
        val prefixes = listOf(
            "✔️" to Mark.OK, "✔" to Mark.OK, "✅" to Mark.OK,
            "✘" to Mark.BAD, "❌" to Mark.BAD,
            "⚠️" to Mark.WARN, "⚠" to Mark.WARN, "🟡" to Mark.WARN,
            "🟣" to Mark.ZONE, "⇄" to Mark.ZONE, "↩" to Mark.ZONE,
            "📍" to Mark.INFO, "▸" to Mark.INFO, "🚦" to Mark.INFO,
            "🔒" to Mark.LOCK
        )
        for ((p, m) in prefixes) {
            if (t.startsWith(p)) {
                return CheckItem(m, t.removePrefix(p).removePrefix("️").trim())
            }
        }
        return CheckItem(Mark.NEUTRAL, t)
    }

    private fun markColor(mark: Mark, pal: CardPalette.Colors): Int? = when (mark) {
        Mark.OK -> pal.ok
        Mark.BAD -> pal.bad
        Mark.WARN, Mark.LOCK -> pal.warn
        Mark.ZONE -> pal.accent
        Mark.INFO -> pal.info
        Mark.NEUTRAL -> null
    }

    /**
     * Itens com simbolo colorido; "Embarque:" / "Destino:" ficam discretos e o endereco em destaque.
     * Itens reprovados ganham texto levemente avermelhado.
     */
    private val okRatioRegex = Regex("""(\d+)/(\d+) ok""")

    private fun buildChecksSpannable(
        items: List<CheckItem>,
        separator: String,
        pal: CardPalette.Colors,
        keepItemsIntact: Boolean = false
    ): CharSequence {
        val sb = SpannableStringBuilder()
        items.forEachIndexed { idx, item ->
            if (idx > 0) sb.append(separator)
            val iconColor = markColor(item.mark, pal)
            if (iconColor != null && item.mark.glyph.isNotEmpty()) {
                val s = sb.length
                sb.append(item.mark.glyph)
                sb.setSpan(ForegroundColorSpan(iconColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(android.text.style.TypefaceSpan(typefaceSemiBold), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(if (keepItemsIntact) "\u00A0" else "  ")
            }
            val body = if (keepItemsIntact) CardLayoutMetrics.keepTogether(item.text) else item.text
            val textColor = if (item.mark == Mark.BAD) pal.badText else pal.textPrimary
            val ratio = if (item.mark == Mark.OK) okRatioRegex.matchEntire(body) else null
            if (ratio != null) {
                val passed = ratio.groupValues[1].toInt()
                val total = ratio.groupValues[2].toInt()
                val s = sb.length
                sb.append(ratio.groupValues[1])
                sb.setSpan(ForegroundColorSpan(if (passed < total) pal.bad else pal.ok), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(android.text.style.TypefaceSpan(typefaceSemiBold), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val s2 = sb.length
                sb.append("/$total ok")
                sb.setSpan(ForegroundColorSpan(pal.textPrimary), s2, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                return@forEachIndexed
            }
            val colon = body.indexOf(':')
            if (colon in 1..18) {
                val s = sb.length
                sb.append(body.substring(0, colon + 1))
                sb.setSpan(ForegroundColorSpan(pal.textTertiary), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val s2 = sb.length
                sb.append(body.substring(colon + 1))
                sb.setSpan(ForegroundColorSpan(textColor), s2, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                val s = sb.length
                sb.append(body)
                sb.setSpan(ForegroundColorSpan(textColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    private fun slotSemanticColor(state: SlotState, pal: CardPalette.Colors, fallback: Int): Int = when (state) {
        SlotState.OK -> pal.ok
        SlotState.BAD -> pal.bad
        SlotState.WARN -> pal.warn
        SlotState.INFO -> pal.info
        SlotState.NEUTRAL -> fallback
    }

    private fun heroPriceSpan(raw: String, state: SlotState, pal: CardPalette.Colors): CharSequence {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        val (glyph, color) = when (state) {
            SlotState.BAD -> "✕ " to pal.bad
            SlotState.WARN -> "⚠ " to pal.warn
            else -> "" to pal.textPrimary
        }
        val sb = SpannableStringBuilder()
        if (glyph.isNotEmpty()) {
            val s = sb.length
            sb.append(glyph)
            sb.setSpan(RelativeSizeSpan(0.75f), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(color), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(android.text.style.TypefaceSpan(typefaceSemiBold), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        sb.append(moneySpan(text, color, pal.textSecondary))
        return sb
    }

    private fun heroHourlySpan(raw: String, state: SlotState, pal: CardPalette.Colors): CharSequence {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        val (glyph, color) = when (state) {
            SlotState.OK -> "✓ " to pal.ok
            SlotState.BAD -> "✕ " to pal.bad
            SlotState.WARN -> "⚠ " to pal.warn
            else -> "" to pal.accentText
        }
        val sb = SpannableStringBuilder()
        if (glyph.isNotEmpty()) {
            val s = sb.length
            sb.append(glyph)
            sb.setSpan(RelativeSizeSpan(0.75f), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(color), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(android.text.style.TypefaceSpan(typefaceSemiBold), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        sb.append(moneySpan(text, color, pal.textSecondary))
        return sb
    }

    private fun buildGridValueSpannable(slot: MetricSlot, pal: CardPalette.Colors): CharSequence {
        val glyph = RideCardBuilder.glyphFor(slot.state)
        val glyphColor = slotSemanticColor(slot.state, pal, pal.textPrimary)
        val sb = SpannableStringBuilder()
        if (glyph.isNotEmpty()) {
            val s = sb.length
            sb.append(glyph)
            sb.setSpan(ForegroundColorSpan(glyphColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("\u00A0")
        }
        val vs = sb.length
        sb.append(CardLayoutMetrics.keepTogether(slot.value))
        sb.setSpan(ForegroundColorSpan(pal.textPrimary), vs, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    private fun buildRejectReasonSpannable(headline: String, pal: CardPalette.Colors): CharSequence {
        val sb = SpannableStringBuilder()
        sb.append("✕")
        sb.setSpan(ForegroundColorSpan(pal.bad), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(android.text.style.TypefaceSpan(typefaceBold), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append("  ")
        val ts = sb.length
        sb.append(headline.trim())
        sb.setSpan(ForegroundColorSpan(pal.reasonText), ts, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    private fun buildAlertSpannable(alert: AlertSlot, pal: CardPalette.Colors): CharSequence {
        val sb = SpannableStringBuilder()
        val glyph = alert.glyph?.takeIf { it.isNotBlank() } ?: RideCardBuilder.glyphFor(alert.state)
        val glyphColor = slotSemanticColor(alert.state, pal, pal.textSecondary)
        if (glyph.isNotEmpty()) {
            val s = sb.length
            sb.append(glyph)
            sb.setSpan(ForegroundColorSpan(glyphColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(android.text.style.TypefaceSpan(typefaceSemiBold), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append("  ")
        }
        val body = alert.text.trim()
        val textColor = if (alert.state == SlotState.BAD) pal.badText else pal.textPrimary
        val colon = body.indexOf(':')
        if (colon in 1..18) {
            val s = sb.length
            sb.append(body.substring(0, colon + 1))
            sb.setSpan(ForegroundColorSpan(pal.textTertiary), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val s2 = sb.length
            sb.append(body.substring(colon + 1))
            sb.setSpan(ForegroundColorSpan(textColor), s2, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else {
            val s = sb.length
            sb.append(body)
            sb.setSpan(ForegroundColorSpan(textColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private fun buildAddressSpannable(slot: AddressSlot, pal: CardPalette.Colors): CharSequence {
        val sb = SpannableStringBuilder()
        val glyph = when (slot.state) {
            SlotState.OK -> "✓"
            SlotState.BAD -> "✕"
            SlotState.WARN -> "⚠"
            SlotState.INFO -> "⇄"
            SlotState.NEUTRAL -> "📍"
        }
        val glyphColor = when (slot.state) {
            SlotState.OK -> pal.ok
            SlotState.BAD -> pal.bad
            SlotState.WARN -> pal.warn
            SlotState.INFO -> pal.info
            SlotState.NEUTRAL -> pal.textTertiary
        }
        val gs = sb.length
        sb.append(glyph)
        sb.setSpan(ForegroundColorSpan(glyphColor), gs, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(android.text.style.TypefaceSpan(typefaceSemiBold), gs, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append("  ")
        val ls = sb.length
        sb.append(when (slot.label) {
            "Emb" -> "Embarque"
            "Dest" -> "Destino"
            else -> slot.label
        })
        sb.setSpan(android.text.style.TypefaceSpan(typefaceTextBold), ls, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(glyphColor), ls, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(" ·")
        val ts = sb.length
        sb.append(" ${slot.text.trim()}")
        val textColor = if (slot.state == SlotState.BAD) pal.badText else pal.textPrimary
        sb.setSpan(ForegroundColorSpan(textColor), ts, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    private fun compactFuelText(raw: String): String = raw
        .replace(" de gasolina", " gas.", ignoreCase = true)
        .replace(" de etanol", " etan.", ignoreCase = true)
        .replace(" de energia", " elét.", ignoreCase = true)
        .replace(" de diesel", " dies.", ignoreCase = true)
        .replace(" de GNV", " GNV", ignoreCase = true)

    private fun buildFuelSpan(rawFuel: String, fuelIcon: String, pal: CardPalette.Colors): CharSequence {
        val sb = SpannableStringBuilder("$fuelIcon ")
        val deIdx = rawFuel.indexOf(" de ")
        if (deIdx >= 0) {
            return sb.append(splitValue(rawFuel, " de ", pal.warn, pal.textTertiary, valueFirst = true))
        }
        val splitIdx = if (rawFuel.startsWith("R$ ")) {
            rawFuel.indexOf(' ', startIndex = 3)
        } else {
            rawFuel.indexOf(' ')
        }
        if (splitIdx in 1 until rawFuel.length) {
            val vs = sb.length
            sb.append(rawFuel.substring(0, splitIdx))
            sb.setSpan(ForegroundColorSpan(pal.warn), vs, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val ls = sb.length
            sb.append(rawFuel.substring(splitIdx))
            sb.setSpan(ForegroundColorSpan(pal.textTertiary), ls, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return sb
        }
        val vs = sb.length
        sb.append(rawFuel)
        sb.setSpan(ForegroundColorSpan(pal.warn), vs, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    /** "R$ 18,90" / "R$ 42/h líq." -> numero grande, "R$" e "/h líq." menores e discretos. */
    private fun moneySpan(raw: String, numberColor: Int, unitColor: Int): CharSequence {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        val sb = SpannableStringBuilder()
        var body = text
        if (body.startsWith("R$")) {
            val s = sb.length
            sb.append("R$ ")
            sb.setSpan(RelativeSizeSpan(0.5f), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(unitColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            body = body.removePrefix("R$").trim()
        }
        val slash = body.indexOf('/')
        val number = if (slash > 0) body.substring(0, slash).trim() else body
        val suffix = if (slash > 0) body.substring(slash) else ""
        val ns = sb.length
        sb.append(number)
        sb.setSpan(ForegroundColorSpan(numberColor), ns, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (suffix.isNotEmpty()) {
            val s = sb.length
            sb.append(suffix)
            sb.setSpan(RelativeSizeSpan(0.5f), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(unitColor), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /**
     * Divide um texto em parte "valor" (colorida) e parte "rotulo" (discreta):
     *  - valueFirst = true:  "R$ 1,20| de gasolina"   (corta antes do marcador)
     *  - valueFirst = false: "Lucro |R$ 17,70"         (marcador e o rotulo do inicio)
     */
    private fun splitValue(text: String, marker: String, valueColor: Int, labelColor: Int, valueFirst: Boolean): CharSequence {
        val sb = SpannableStringBuilder(text)
        val idx = text.indexOf(marker)
        if (idx < 0) {
            sb.setSpan(ForegroundColorSpan(valueColor), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return sb
        }
        if (valueFirst) {
            sb.setSpan(ForegroundColorSpan(valueColor), 0, idx, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(labelColor), idx, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else {
            val end = idx + marker.length
            sb.setSpan(ForegroundColorSpan(labelColor), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(valueColor), end, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    /**
     * Fundo do botao flutuante com ANEL DUPLO: anel escuro por fora (aparece em mapa claro)
     * e anel claro por dentro (aparece em mapa escuro).
     */
    private fun ringedPillBackground(fill: Int, innerRing: Int, radiusDp: Int): LayerDrawable {
        val outer = GradientDrawable().apply {
            cornerRadius = dp(radiusDp + 2).toFloat()
            setColor("#9E000000".toColorInt())
        }
        val inner = GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fill)
            setStroke(dp(2), innerRing)
        }
        return LayerDrawable(arrayOf<Drawable>(outer, inner)).apply {
            val inset = dp(2)
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    private fun pillLabel(dotColor: Int, label: String): CharSequence {
        val sb = SpannableStringBuilder("●  ")
        sb.setSpan(ForegroundColorSpan(dotColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(RelativeSizeSpan(0.8f), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(label)
        return sb
    }

    @SuppressLint("ClickableViewAccessibility")
    fun updateFloatingControl(
        visible: Boolean,
        runState: com.ligeirinho.filtrocorridas.model.RunState,
        onToggleFilter: () -> Unit,
        onLongPressFavorite: () -> Unit,
        rideLockBadgeText: String? = null,
        onReleaseRideLock: (() -> Unit)? = null,
        /** App na frente ("99" ou "UBER"): muda as cores do botao. */
        brand: String? = null,
        /** Toque no icone de cima: abre o app. */
        onOpenApp: (() -> Unit)? = null,
        /** Tamanho escolhido nos ajustes: 0 pequeno, 1 medio, 2 grande. */
        sizeLevel: Int = 1
    ) {
        if (!canRenderOverlay() || !visible) {
            hideFloatingControl()
            return
        }

        mainHandler.post {
            currentToggleCallback = onToggleFilter
            currentLongPressCallback = onLongPressFavorite
            currentOpenAppCallback = onOpenApp
            currentRideLockReleaseCallback = onReleaseRideLock

            val rideLine = rideLockBadgeText?.takeIf { it.isNotBlank() && onReleaseRideLock != null }
            val newVisualState = Triple(runState, rideLine, brand)
            // Mudou o tamanho nos ajustes: recria a janela no lugar onde ela estava
            val wantedSize = sizeLevel.coerceIn(0, 2)
            var keepPos: Pair<Int, Int>? = null
            if (floatingRootView != null && wantedSize != floatingSizeLevel) {
                keepPos = floatingParams?.let { it.x to it.y }
                floatingRootView?.let { v -> runCatching { windowManager.removeView(v) } }
                floatingRootView = null
                floatingPillView = null
                floatingParams = null
                lastPillVisualState = null
            }
            floatingSizeLevel = wantedSize
            if (floatingRootView != null && lastPillVisualState == newVisualState) {
                rideLineActive = rideLine != null
                return@post
            }

            if (floatingRootView == null) {
                val root = createFloatingControl()
                val params = createFloatingPillParams()
                keepPos?.let { (x, y) -> params.x = x; params.y = y }
                try {
                    windowManager.addView(root, params)
                } catch (e: Exception) {
                    AppLog.failure("card:flutuante", "Mostrar o botão flutuante (permissão de sobrepor?)", e, context)
                    floatingPillView = null
                    return@post
                }
                floatingRootView = root
                floatingParams = params
                // Criado com card/oferta na tela: ja nasce escondido
                applyFloatingVisibility()
            }
            val pill = floatingPillView ?: return@post
            lastPillVisualState = newVisualState

            // Na 99: ON amarelo (estilo 99) e PAUSA preto. Na Uber: ON preto e PAUSA ambar. OFF sempre vermelho.
            val is99 = brand == "99"
            when (runState) {
                com.ligeirinho.filtrocorridas.model.RunState.ON -> {
                    if (is99) {
                        pill.text = pillLabel("#0A7A3C".toColorInt(), "ON")
                        pill.setTextColor("#111111".toColorInt())
                        pill.background = ringedPillBackground("#F5FFD400".toColorInt(), "#B8111111".toColorInt(), 24)
                    } else {
                        pill.text = pillLabel("#06C167".toColorInt(), "ON")
                        pill.setTextColor(Color.WHITE)
                        pill.background = ringedPillBackground("#F2111111".toColorInt(), "#B8FFFFFF".toColorInt(), 24)
                    }
                    pill.contentDescription = "Filtro ligado. Toque para pausar (só leitura)."
                }
                com.ligeirinho.filtrocorridas.model.RunState.PAUSED -> {
                    // Continua lendo e mostrando o card, mas nao toca em nada
                    pill.text = pillLabel("#FFDD00".toColorInt(), "PAUSA")
                    pill.setTextColor(Color.WHITE)
                    pill.background = if (is99) {
                        ringedPillBackground("#F2111111".toColorInt(), "#B8FFD400".toColorInt(), 24)
                    } else {
                        ringedPillBackground("#F27A5800".toColorInt(), "#B8FFDD00".toColorInt(), 24)
                    }
                    pill.contentDescription = "Pausado: só lê as corridas. Toque para desligar a leitura de tela."
                }
                com.ligeirinho.filtrocorridas.model.RunState.OFF -> {
                    pill.text = pillLabel("#FFDAD5".toColorInt(), "OFF")
                    pill.setTextColor(Color.WHITE)
                    pill.background = ringedPillBackground("#F2D0101F".toColorInt(), "#B8FFFFFF".toColorInt(), 24)
                    pill.contentDescription = "Desligado."
                }
            }
            // Em corrida: linha pequena DENTRO do botao ("1 corrida 99"), em vez de um terceiro botao.
            // Tocar nessa linha libera a trava (como o antigo botao "🔒 99 ✕").
            rideLineActive = rideLine != null
            if (rideLine != null) {
                pill.text = SpannableStringBuilder(pill.text).append("\n").append(
                    SpannableStringBuilder("🔒 $rideLine").apply {
                        setSpan(RelativeSizeSpan(0.62f), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(android.text.style.ForegroundColorSpan((if (is99 && runState == com.ligeirinho.filtrocorridas.model.RunState.ON) "#7A4A00" else "#FDE68A").toColorInt()), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                )
                pill.contentDescription = "${pill.contentDescription} Em corrida: $rideLine. Toque na linha de baixo para liberar a trava."
            }
            pill.isSingleLine = rideLine == null
            pill.maxLines = if (rideLine == null) 1 else 2
            (pill.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                val h = if (rideLine == null) fdp(46) else fdp(60)
                if (lp.height != h) { lp.height = h; pill.layoutParams = lp }
            }
            pill.setPadding(fdp(10), 0, fdp(10), 0)
            // Garante que a janela acompanha o conteudo (texto sempre inteiro)
            floatingRootView?.let { root ->
                root.requestLayout()
                floatingParams?.let { lp -> runCatching { windowManager.updateViewLayout(root, lp) } }
            }

            // O terceiro botao (etiqueta da trava) nao existe mais: some se ainda estiver na tela
            updateRideLockChipOnMain(null, onReleaseRideLock)
        }
    }

    /** Botao mostrando "1 corrida 99" embaixo do ON (toque nessa linha libera a trava). */
    @Volatile
    private var rideLineActive = false

    private fun updateRideLockChipOnMain(badgeText: String?, onRelease: (() -> Unit)?) {
        currentRideLockReleaseCallback = onRelease
        if (badgeText.isNullOrBlank() || onRelease == null) {
            rideLockChipView?.let { v ->
                runCatching { windowManager.removeView(v) }
            }
            rideLockChipView = null
            rideLockParams = null
            return
        }

        val chip = rideLockChipView ?: createRideLockChip().also { created ->
            rideLockChipView = created
            val pillParams = floatingParams
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = pillParams?.x ?: dp(10)
                y = (pillParams?.y ?: dp(240)) + lockChipOffsetPx()
            }
            rideLockParams = params
            try {
                windowManager.addView(created, params)
            } catch (e: Exception) {
                AppLog.failure("card:em-corrida", "Mostrar o aviso de corrida em andamento", e, context)
                rideLockChipView = null
                rideLockParams = null
                return
            }
        }
        chip.text = badgeText
    }

    private fun createRideLockChip(): TextView {
        return TextView(context).apply {
            textSize = 12f
            typeface = typefaceTextMedium
            setTextColor("#FDE68A".toColorInt())
            minHeight = dp(40)
            gravity = Gravity.CENTER_VERTICAL
            background = ringedPillBackground("#F2262523".toColorInt(), "#E6F59E0B".toColorInt(), 18)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            elevation = dp(7).toFloat()
            setOnClickListener {
                if (System.currentTimeMillis() >= ignorePillTouchesUntilMs) {
                    currentRideLockReleaseCallback?.invoke()
                }
            }
        }
    }

    /** Posicao atual do botao flutuante (para o botao OFF aparecer no mesmo lugar). */
    fun floatingPillPosition(): Pair<Int, Int>? = floatingParams?.let { it.x to it.y }

    /** A etiqueta da trava 99/Uber fica logo abaixo da ampulheta. */
    private fun lockChipOffsetPx(): Int = floatingRootView?.height?.takeIf { it > 0 }?.plus(dp(6)) ?: dp(112)

    fun hideFloatingControl() {
        mainHandler.post {
            floatingRootView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {}
            }
            floatingRootView = null
            floatingPillView = null
            floatingParams = null
            lastPillVisualState = null
            rideLockChipView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {}
            }
            rideLockChipView = null
            rideLockParams = null
            currentToggleCallback = null
            currentLongPressCallback = null
            currentOpenAppCallback = null
            currentRideLockReleaseCallback = null
        }
    }

    fun showHeartFavoritePrompt(
        rideSummary: String,
        passengerName: String? = null,
        onSaveFavorite: () -> Unit,
        autoHideMs: Long = 10_000L,
        onMarkProblem: (() -> Unit)? = null,
        onUserAction: (() -> Unit)? = null,
        onUserDismissed: (() -> Unit)? = null,
        onAutoDismissed: (() -> Unit)? = null,
        learnPromptLabel: String? = null,
        onSaveLearnedPlace: (() -> Unit)? = null
    ) {
        if (!canRenderOverlay()) return

        val showAction = {
            mainHandler.removeCallbacks(hideHeartRunnable)
            heartActionCompleted = false
            heartLearnSaved = false
            heartSaveCallback = onSaveFavorite
            heartLearnCallback = onSaveLearnedPlace
            heartMarkCallback = onMarkProblem
            heartUserActionCallback = onUserAction
            heartUserDismissedCallback = onUserDismissed
            heartAutoDismissedCallback = onAutoDismissed
            if (heartBannerView == null) {
                val created = createHeartPromptView()
                heartBannerView = created
                try {
                    windowManager.addView(created, createHeartLayoutParams())
                } catch (e: Exception) {
                    AppLog.failure("card:coracao", "Mostrar o pedido do coração", e, context)
                    heartBannerView = null
                }
            }

            if (heartBannerView != null) {
                val title = if (!passengerName.isNullOrBlank()) {
                    "❤️ Favoritar $passengerName (Toque p/ salvar)"
                } else {
                    "❤️ Favoritar Passageiro/Horário (Toque p/ salvar)"
                }
                heartTextView?.text = context.getString(R.string.card_coracao_texto, title, rideSummary)
                heartLearnTextView?.apply {
                    if (!learnPromptLabel.isNullOrBlank() && onSaveLearnedPlace != null) {
                        text = learnPromptLabel
                        visibility = View.VISIBLE
                    } else {
                        visibility = View.GONE
                    }
                }
                heartMarkTextView?.apply {
                    text = context.getString(R.string.card_algo_deu_errado_agora_toque)
                    visibility = if (onMarkProblem != null) View.VISIBLE else View.GONE
                }
                mainHandler.postDelayed(hideHeartRunnable, autoHideMs)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showAction()
        } else {
            mainHandler.post { showAction() }
        }
    }

    /** Renova o watchdog enquanto a tela de avaliacao ainda esta aberta (nao reabre se ja fechou ou ja tocou). */
    fun renewHeartPromptWatchdog(watchdogMs: Long) {
        val action = {
            if (heartBannerView != null && !heartActionCompleted) {
                mainHandler.removeCallbacks(hideHeartRunnable)
                mainHandler.postDelayed(hideHeartRunnable, watchdogMs)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post { action() }
        }
    }

    fun hideHeartPrompt() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            removeHeartPromptViewInternal()
        } else {
            mainHandler.post { removeHeartPromptViewInternal() }
        }
    }

    private fun removeHeartPromptViewInternal() {
        mainHandler.removeCallbacks(hideHeartRunnable)
        heartBannerView?.let { view ->
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {}
        }
        heartBannerView = null
        heartTextView = null
        heartLearnTextView = null
        heartMarkTextView = null
        heartSaveCallback = null
        heartLearnCallback = null
        heartMarkCallback = null
        heartUserActionCallback = null
        heartUserDismissedCallback = null
        heartAutoDismissedCallback = null
        heartActionCompleted = false
        heartLearnSaved = false
    }

    fun hideAll() {
        hideBanner()
        hideFloatingControl()
        hideHeartPrompt()
    }

    private fun createProfessionalCardView(): FrameLayout {
        val outerBg = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(Color.TRANSPARENT)
        }
        val wrapper = FrameLayout(context).apply {
            background = outerBg
            elevation = dp(12).toFloat()
            clipToOutline = true
        }

        val bg = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor("#FF201F1D".toColorInt())
            setStroke(dp(1), "#5957DB9D".toColorInt())
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        cardContentLayout = root

        val middleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val accentBar = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(6), LinearLayout.LayoutParams.MATCH_PARENT)
        }
        cardAccentBar = accentBar

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(8), dp(13), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        cardBody = body

        fun rowParams(topDp: Int) = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(topDp) }

        // Linha 1: [simbolo] [chip do app] [titulo flexivel] [mic] [pilula de status] [slot ✓]
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = rowParams(0)
        }
        val badge = TextView(context).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(6) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val appChip = TextView(context).apply {
            typeface = typefaceTextBold
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply { cornerRadius = dp(5).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        }
        val titleView = TextView(context).apply {
            typeface = typefaceTextSemiBold
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        val voiceMic = android.widget.ImageView(context).apply {
            setImageResource(R.drawable.v7_ic_mic)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(5) }
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val statusPill = TextView(context).apply {
            typeface = typefaceTextBold
            letterSpacing = 0.04f
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(6), dp(3), dp(6), dp(3))
            background = GradientDrawable().apply { cornerRadius = dp(99).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(5) }
        }
        val inlineSlot = View(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginStart = dp(5) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val statusRowBelow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = rowParams(3)
        }
        val statusPillBelow = TextView(context).apply {
            typeface = typefaceTextBold
            letterSpacing = 0.04f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(dp(6), dp(3), dp(6), dp(3))
            background = GradientDrawable().apply { cornerRadius = dp(99).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        statusRowBelow.addView(statusPillBelow)

        cardBadge = badge
        cardTitle = titleView
        cardAppChip = appChip
        cardVoiceMic = voiceMic
        cardStatusPill = statusPill
        cardInlineCheckSlot = inlineSlot
        cardStatusRowBelow = statusRowBelow
        cardStatusPillBelow = statusPillBelow
        headerRow.addView(badge)
        headerRow.addView(appChip)
        headerRow.addView(titleView)
        headerRow.addView(voiceMic)
        headerRow.addView(statusPill)
        headerRow.addView(inlineSlot)

        // Linha 2: valor da corrida (esquerda) + R$/h (direita), alinhados pela base
        val priceRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = true
            layoutParams = rowParams(4)
        }
        val priceView = TextView(context).apply {
            typeface = typefaceSemiBold
            fontFeatureSettings = "tnum"
            letterSpacing = -0.01f
            includeFontPadding = false
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val hourlyView = TextView(context).apply {
            typeface = typefaceSemiBold
            fontFeatureSettings = "tnum"
            letterSpacing = -0.01f
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        cardPriceRow = priceRow
        cardPrice = priceView
        cardHourly = hourlyView
        priceRow.addView(priceView)
        priceRow.addView(hourlyView)

        // Sub-linha condicional do Hero (limites/avisos do Preco e do R$/h)
        val heroMetaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = rowParams(1)
        }
        val priceMetaView = TextView(context).apply {
            typeface = typefaceTextMedium
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val hourlyMetaView = TextView(context).apply {
            typeface = typefaceTextMedium
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        cardHeroMetaRow = heroMetaRow
        cardPriceMeta = priceMetaView
        cardHourlyMeta = hourlyMetaView
        heroMetaRow.addView(priceMetaView)
        heroMetaRow.addView(hourlyMetaView)

        // Faixa "Motivo em Destaque" (Proposta A — visivel somente no card de recusa)
        val rejectReasonStrip = TextView(context).apply {
            typeface = typefaceTextBold
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat() }
            visibility = View.GONE
            layoutParams = rowParams(4)
        }
        cardRejectReasonStrip = rejectReasonStrip

        // Faixa 3: Grade Fixa 4 Colunas (R$/km | Total/Paradas | Emb km | Nota ★)
        val metricGrid = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            visibility = View.GONE
            layoutParams = rowParams(4)
        }
        val cells = (0 until 4).map { idx ->
            val cellBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(4), dp(3), dp(4), dp(3))
                background = GradientDrawable().apply { cornerRadius = dp(8).toFloat() }
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    if (idx < 3) marginEnd = dp(3)
                }
            }
            val valTv = TextView(context).apply {
                typeface = typefaceSemiBold
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                maxLines = 1
                ellipsize = null
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val subTv = TextView(context).apply {
                typeface = typefaceTextRegular
                includeFontPadding = false
                maxLines = 1
                ellipsize = null
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(1) }
            }
            cellBox.addView(valTv)
            cellBox.addView(subTv)
            metricGrid.addView(cellBox)
            GridCellViews(cellBox, valTv, subTv)
        }
        cardMetricGrid = metricGrid
        cardGridCells = cells

        // Linha 3 (legado Compacto): o motivo principal em 1 linha
        val reasonView = TextView(context).apply {
            typeface = typefaceTextRegular
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = rowParams(4)
        }
        cardReason = reasonView

        // Linha 3 (legado): metricas secundarias
        val metricsView = TextView(context).apply {
            typeface = typefaceRegular
            fontFeatureSettings = "tnum"
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = rowParams(4)
        }
        cardMetrics = metricsView

        // Faixa 4: combustivel (esq.) + lucro (dir.) — sempre 1 linha
        val fuelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = rowParams(3)
        }
        val fuelView = TextView(context).apply {
            typeface = typefaceMedium
            fontFeatureSettings = "tnum"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val profitView = TextView(context).apply {
            typeface = typefaceMedium
            fontFeatureSettings = "tnum"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
        }
        cardFuelRow = fuelRow
        cardFuel = fuelView
        cardProfit = profitView
        fuelRow.addView(fuelView)
        fuelRow.addView(profitView)

        // Divisor + Faixa 5 (Alerta dedicado) + Faixa 6 (Emb em cima, Dest embaixo) + Compacto extra + Legado
        val divider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply { topMargin = dp(3); bottomMargin = dp(3) }
        }
        val alertRow = TextView(context).apply {
            typeface = typefaceTextMedium
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, dp(1))
            visibility = View.GONE
            layoutParams = rowParams(0)
        }
        val pickupRow = TextView(context).apply {
            typeface = typefaceTextRegular
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, dp(1))
            visibility = View.GONE
            layoutParams = rowParams(0)
        }
        val dropoffRow = TextView(context).apply {
            typeface = typefaceTextRegular
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, dp(1))
            visibility = View.GONE
            layoutParams = rowParams(0)
        }
        val compactExtraRow = TextView(context).apply {
            typeface = typefaceTextRegular
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
            visibility = View.GONE
            layoutParams = rowParams(3)
        }
        val checksView = TextView(context).apply {
            typeface = typefaceTextRegular
            setLineSpacing(dp(1).toFloat(), 1f)
            setPadding(0, 0, 0, dp(2))
        }
        val detailsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = rowParams(1)
        }
        cardDivider = divider
        cardAlertRow = alertRow
        cardPickupRow = pickupRow
        cardDropoffRow = dropoffRow
        cardCompactExtraRow = compactExtraRow
        cardChecks = checksView
        cardDetails = detailsBox

        body.addView(headerRow)
        body.addView(statusRowBelow)
        body.addView(rejectReasonStrip)
        body.addView(priceRow)
        body.addView(heroMetaRow)
        body.addView(metricGrid)
        body.addView(reasonView)
        body.addView(metricsView)
        body.addView(fuelRow)
        body.addView(divider)
        body.addView(alertRow)
        body.addView(pickupRow)
        body.addView(dropoffRow)
        body.addView(compactExtraRow)
        body.addView(checksView)
        body.addView(detailsBox)

        middleRow.addView(accentBar)
        middleRow.addView(body)

        // Barra de tempo restante / varredura pre-rota: trilho discreto + preenchimento na cor da decisao
        val progressFrame = FrameLayout(context).apply {
            clipChildren = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3))
        }
        val track = View(context).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        val progress = View(context).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        progressFrame.addView(track)
        progressFrame.addView(progress)
        cardProgressTrack = progressFrame
        cardProgress = progress

        // Tarja superior O1 (Sinal Obra: Preto + Amarelo) — visivel somente em Trajeto Real Pior
        val worseRouteBanner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(5), dp(12), dp(5))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val worseRouteBannerText = TextView(context).apply {
            typeface = typefaceTextBold
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val worseRouteBannerTag = TextView(context).apply {
            typeface = typefaceTextBold
            letterSpacing = 0.04f
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = GradientDrawable().apply { cornerRadius = dp(99).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        }
        worseRouteBanner.addView(worseRouteBannerText)
        worseRouteBanner.addView(worseRouteBannerTag)
        val worseRouteBannerDivider = View(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2))
        }
        cardWorseRouteBanner = worseRouteBanner
        cardWorseRouteBannerText = worseRouteBannerText
        cardWorseRouteBannerTag = worseRouteBannerTag
        cardWorseRouteBannerDivider = worseRouteBannerDivider

        // Rodape bicolor Z3 (Local Incerto A3 com regiao de destino conhecida)
        val zoneFooterTopBorder = View(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2))
        }
        val zoneFooterBand = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(7))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val zoneFooterHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val zoneFooterTitle = TextView(context).apply {
            typeface = typefaceTextBold
            letterSpacing = 0.03f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val zoneFooterColorPill = TextView(context).apply {
            typeface = typefaceTextBold
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(5), dp(1), dp(5), dp(1))
            background = GradientDrawable().apply { cornerRadius = dp(4).toFloat() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        }
        val zoneFooterAddr = TextView(context).apply {
            typeface = typefaceTextSemiBold
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        }
        zoneFooterHeaderRow.addView(zoneFooterTitle)
        zoneFooterHeaderRow.addView(zoneFooterColorPill)
        zoneFooterBand.addView(zoneFooterHeaderRow)
        zoneFooterBand.addView(zoneFooterAddr)
        cardZoneFooterTopBorder = zoneFooterTopBorder
        cardZoneFooterBand = zoneFooterBand
        cardZoneFooterTitle = zoneFooterTitle
        cardZoneFooterColorPill = zoneFooterColorPill
        cardZoneFooterAddr = zoneFooterAddr

        root.addView(worseRouteBanner)
        root.addView(worseRouteBannerDivider)
        root.addView(middleRow)
        root.addView(zoneFooterTopBorder)
        root.addView(zoneFooterBand)
        root.addView(progressFrame)

        val sweep = CardSweepOverlayView(context, root).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        cardSweepOverlay = sweep

        wrapper.addView(root)
        wrapper.addView(sweep)
        return wrapper
    }

    /**
     * Ampulheta flutuante: icone do app em cima (toque = abre o app), "pescoco" e o estado embaixo
     * (toque = ON -> PAUSA -> OFF). Segurar = "🐞 Algo deu errado?". Arrastar move tudo junto.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun createFloatingControl(): LinearLayout {
        val pill = TextView(context).apply {
            text = pillLabel("#06C167".toColorInt(), "ON")
            gravity = Gravity.CENTER
            // Largura fixa que cabe "● PAUSA": trocar ON <-> PAUSA nao muda o tamanho da janela (nao corta o texto)
            layoutParams = LinearLayout.LayoutParams(fdp(112), fdp(46))
            isSingleLine = true
            includeFontPadding = false
            minWidth = fdp(64)
            minHeight = fdp(44)
            setTextColor(Color.WHITE)
            textSize = 14f * floatingScale
            typeface = typefaceTextBold
            letterSpacing = 0.04f
            background = ringedPillBackground("#F2111111".toColorInt(), "#B8FFFFFF".toColorInt(), 24)
            setPadding(fdp(10), 0, fdp(10), 0)
            elevation = dp(8).toFloat()
        }
        floatingPillView = pill
        val logo = android.widget.ImageView(context).apply {
            // Pino de GPS roxo com funil (mesmo desenho do icone do app); a sombra ja vem no desenho
            setImageResource(com.ligeirinho.filtrocorridas.R.drawable.ic_logo_mark)
            contentDescription = "Abrir o Ligeirinho"
            layoutParams = LinearLayout.LayoutParams(fdp(54), fdp(54))
        }
        val neck = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat()
                setColor("#B8FFFFFF".toColorInt())
            }
            layoutParams = LinearLayout.LayoutParams(fdp(12), fdp(6))
        }

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(logo)
            addView(neck)
            addView(pill)

            var initialX = 0
            var initialY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false
            var longPressTriggered = false
            val longPressRunnable = Runnable {
                if (!moved) {
                    longPressTriggered = true
                    currentLongPressCallback?.invoke()
                }
            }

            setOnTouchListener { _, event ->
                val params = floatingParams ?: return@setOnTouchListener false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        longPressTriggered = false
                        mainHandler.postDelayed(longPressRunnable, 650L)
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > dp(8) || abs(dy) > dp(8)) {
                            moved = true
                            mainHandler.removeCallbacks(longPressRunnable)
                            val dm = context.resources.displayMetrics
                            val maxX = (dm.widthPixels - width.coerceAtLeast(dp(56))).coerceAtLeast(0)
                            val maxY = (dm.heightPixels - height.coerceAtLeast(dp(56))).coerceAtLeast(0)
                            params.x = (initialX + dx).coerceIn(0, maxX)
                            params.y = (initialY + dy).coerceIn(0, maxY)
                            try {
                                windowManager.updateViewLayout(this, params)
                                rideLockChipView?.let { lockView ->
                                    rideLockParams?.let { lp ->
                                        lp.x = params.x
                                        lp.y = params.y + lockChipOffsetPx()
                                        windowManager.updateViewLayout(lockView, lp)
                                    }
                                }
                            } catch (_: Exception) {}
                        }
                        true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        if (!moved &&
                            !longPressTriggered &&
                            event.action == MotionEvent.ACTION_UP &&
                            System.currentTimeMillis() >= ignorePillTouchesUntilMs
                        ) {
                            // Metade de cima (icone + pescoco) abre o app; o resto liga/pausa
                            val onLogo = event.y < logo.bottom + dp(3)
                            // Linha "1 corrida 99" (parte de baixo do botao): libera a trava da corrida
                            val onRideLine = rideLineActive && event.y > pill.top + pill.height * 0.58f
                            if (onLogo && currentOpenAppCallback != null) {
                                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                                currentOpenAppCallback?.invoke()
                            } else if (onRideLine && currentRideLockReleaseCallback != null) {
                                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                                currentRideLockReleaseCallback?.invoke()
                            } else {
                                currentToggleCallback?.invoke()
                            }
                        }
                        true
                    }

                    else -> false
                }
            }
        }
    }

    private fun createHeartPromptView(): LinearLayout {
        val spec = computeCardSpec(null)
        val promptDp = (13.2f * spec.textScale).coerceIn(11.5f, 15.0f)
        val bg = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor("#F522211F".toColorInt())
            setStroke(dp(1), "#66F48FB1".toColorInt())
        }

        // Dois botoes separados + fechar (X): evita tocar em Favoritar por engano ao tentar marcar bug na moto
        val txt = TextView(context).apply {
            setTextColor("#FCE4EC".toColorInt())
            setTextDp(this, promptDp)
            typeface = typefaceTextSemiBold
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(2).toFloat(), 1f)
            minHeight = dp(44)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor("#2EF48FB1".toColorInt())
                setStroke(dp(1), "#55F48FB1".toColorInt())
            }
            setOnClickListener {
                if (heartActionCompleted) return@setOnClickListener
                heartActionCompleted = true
                performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                heartUserActionCallback?.invoke()
                heartSaveCallback?.invoke()
                text = context.getString(R.string.card_salvo_nos_favoritos)
                mainHandler.removeCallbacks(hideHeartRunnable)
                mainHandler.postDelayed(hideHeartRunnable, 1400L)
            }
        }
        heartTextView = txt

        val closeBtn = TextView(context).apply {
            text = "✕"
            contentDescription = "Fechar aviso"
            setTextColor("#E0DBD3".toColorInt())
            setTextDp(this, 15f)
            typeface = typefaceBold
            gravity = Gravity.CENTER
            minWidth = dp(44)
            minHeight = dp(44)
            layoutParams = LinearLayout.LayoutParams(
                dp(44),
                LinearLayout.LayoutParams.MATCH_PARENT
            ).apply { marginStart = dp(8) }
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor("#22FFFFFF".toColorInt())
                setStroke(dp(1), "#38FFFFFF".toColorInt())
            }
            setOnClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                val cb = heartUserDismissedCallback
                removeHeartPromptViewInternal()
                cb?.invoke()
            }
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(txt)
            addView(closeBtn)
        }

        val learnView = TextView(context).apply {
            setTextColor("#B2F5EA".toColorInt())
            setTextDp(this, promptDp)
            typeface = typefaceTextSemiBold
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(44)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor("#2E14B8A6".toColorInt())
                setStroke(dp(1), "#6614B8A6".toColorInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener {
                if (heartLearnSaved) return@setOnClickListener
                heartLearnSaved = true
                performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                heartLearnCallback?.invoke()
                text = "✓ Local exato salvo no seu mapa!"
            }
        }
        heartLearnTextView = learnView

        val markView = TextView(context).apply {
            text = context.getString(R.string.card_algo_deu_errado_agora_toque_2)
            setTextColor("#FFE0B2".toColorInt())
            setTextDp(this, promptDp)
            typeface = typefaceTextSemiBold
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            minHeight = dp(44)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor("#2EFFB74D".toColorInt())
                setStroke(dp(1), "#55FFB74D".toColorInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener {
                if (heartActionCompleted) return@setOnClickListener
                heartActionCompleted = true
                performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                heartUserActionCallback?.invoke()
                heartMarkCallback?.invoke()
                text = context.getString(R.string.card_marcado_depois_conte_o_que)
                mainHandler.removeCallbacks(hideHeartRunnable)
                mainHandler.postDelayed(hideHeartRunnable, 1800L)
            }
        }
        heartMarkTextView = markView

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = bg
            elevation = dp(12).toFloat()
            addView(topRow)
            addView(learnView)
            addView(markView)
        }
    }

    private fun createBannerLayoutParams(
        anchorMode: CardLayoutMetrics.AnchorMode = CardLayoutMetrics.AnchorMode.BELOW_TOP_X
    ): WindowManager.LayoutParams {
        val cfg = runCatching { ConfigRepository(context).load() }.getOrNull()
        val spec = computeCardSpec(cfg, anchorMode)
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val maxCardWidth = (spec.cardWidthDp * density).roundToInt()
        // Android 17 (API 37) força alpha=0.80 em TYPE_APPLICATION_OVERLAY (type=2038) com FLAG_NOT_TOUCHABLE.
        // No servico real usamos TYPE_ACCESSIBILITY_OVERLAY (mantem passthrough de toque p/ 99/Uber);
        // no preview (MainActivity / Simulador), omitimos FLAG_NOT_TOUCHABLE para garantir 100% opacidade.
        val flags = if (context is AccessibilityService) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        }
        return WindowManager.LayoutParams(
            maxCardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(spec.topOffsetDp)
        }
    }

    private fun createFloatingPillParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(10)
            y = dp(240)
        }
    }

    private fun createHeartLayoutParams(): WindowManager.LayoutParams {
        val spec = computeCardSpec(null)
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val cardWidth = (spec.cardWidthDp * density).roundToInt()
        return WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(spec.topOffsetDp + 64)
        }
    }

    private fun dp(value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    companion object {
        /** Tempo de seguranca do card maleavel sem nova leitura da oferta (renovado a cada ~0,8 s enquanto toca). */
        const val STICKY_WATCHDOG_MS = 3_500L
    }
}
