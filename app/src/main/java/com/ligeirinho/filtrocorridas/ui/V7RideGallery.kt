package com.ligeirinho.filtrocorridas.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Galeria em tela cheia do historico de corridas:
 * - Swipe horizontal (ViewPager2) para trocar de foto sem precisar fechar e abrir cada card.
 * - Dois modos em tela cheia, alternados ao tocar na imagem:
 *     1) Com moldura (padrao): foto em proporcao nativa (sem esticar) dentro de moldura discreta,
 *        com botao X (fechar), botoes Voltar (<) e Ir (>), contador e botao flutuante "i" a esquerda.
 *     2) Sem moldura (tela cheia pura): ocupa 100% da tela na resolucao nativa sem distorcao;
 *        continua aceitando swipe lateral e um toque volta para a moldura.
 * - Botao flutuante "i" no lado esquerdo abre o modal com os dados adicionais e acoes da corrida.
 */
internal fun MainActivity.showV7RideGallery(items: List<RideHistoryItem>, startIndex: Int) {
    if (items.isEmpty() || isFinishing || isDestroyed) return
    val initialIdx = startIndex.coerceIn(0, items.lastIndex)
    val v = V7(this)
    val galleryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val dm = resources.displayMetrics
    val screenW = dm.widthPixels.coerceAtLeast(720)
    val screenH = dm.heightPixels.coerceAtLeast(1280)

    // Cache leve em memoria (~24 MB) para swipe instantaneo sem OOM
    val maxCacheKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 8L).toInt().coerceIn(12_000, 32_000)
    val bitmapCache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    dialog.window?.apply {
        setLayout(MATCH_PARENT, MATCH_PARENT)
        setBackgroundDrawableResource(android.R.color.transparent)
        WindowCompat.setDecorFitsSystemWindows(this, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            attributes = attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        @Suppress("DEPRECATION")
        statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(this, decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    var framedMode = true
    var topInset = v.dp(28)
    var bottomInset = v.dp(20)

    val root = FrameLayout(this).apply {
        setBackgroundColor(0xFF07090E.toInt())
        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    }

    // ---- ViewPager2 horizontal em tela cheia ----
    val pager = ViewPager2(this).apply {
        orientation = ViewPager2.ORIENTATION_HORIZONTAL
        offscreenPageLimit = 1
        layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    }
    root.addView(pager)

    // ---- Moldura superior: resumo compacto + contador + botao X ----
    val topBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(v.dp(16), topInset + v.dp(10), v.dp(16), v.dp(10))
    }
    val statusDot = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(v.cOkFill) }
        layoutParams = LinearLayout.LayoutParams(v.dp(8), v.dp(8)).apply { marginEnd = v.dp(8) }
    }
    val topTitle = TextView(this).apply {
        textSize = 13.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.WHITE)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    val topCounter = TextView(this).apply {
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(0xB8FFFFFF.toInt())
        fontFeatureSettings = "tnum"
        setPadding(v.dp(8), 0, 0, 0)
    }
    val topPill = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(v.dp(12), v.dp(7), v.dp(12), v.dp(7))
        background = glassPillDrawable(v, 99f, 0xCC111622.toInt(), 0x33FFFFFF)
        addView(statusDot)
        addView(topTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(topCounter, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }
    val closeBtn = FrameLayout(this).apply {
        background = glassCircleDrawable(v, 0xCC111622.toInt(), 0x40FFFFFF)
        contentDescription = "Fechar"
        addView(
            ImageView(context).apply {
                setImageResource(R.drawable.v7_ic_x)
                setColorFilter(Color.WHITE)
            },
            FrameLayout.LayoutParams(v.dp(18), v.dp(18), Gravity.CENTER)
        )
        setOnClickListener { dialog.dismiss() }
    }
    topBar.addView(topPill, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = v.dp(10) })
    topBar.addView(closeBtn, LinearLayout.LayoutParams(v.dp(40), v.dp(40)))
    root.addView(topBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))

    // ---- Moldura inferior: botoes Voltar (<) e Ir (>) + dica discreta ----
    val bottomBar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(v.dp(20), v.dp(10), v.dp(20), bottomInset + v.dp(14))
    }
    val prevBtn = makeNavArrowButton(this, v, isNext = false) {
        val cur = pager.currentItem
        if (cur > 0) pager.setCurrentItem(cur - 1, true)
    }
    val nextBtn = makeNavArrowButton(this, v, isNext = true) {
        val cur = pager.currentItem
        if (cur < items.lastIndex) pager.setCurrentItem(cur + 1, true)
    }
    val bottomHint = TextView(this).apply {
        text = "Deslize para trocar · Toque para tela cheia"
        textSize = 11.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(0xB8FFFFFF.toInt())
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    val navCluster = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(v.dp(8), v.dp(6), v.dp(8), v.dp(6))
        background = glassPillDrawable(v, 99f, 0xCC111622.toInt(), 0x33FFFFFF)
        addView(prevBtn, LinearLayout.LayoutParams(v.dp(38), v.dp(38)))
        addView(bottomHint, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = v.dp(8); marginEnd = v.dp(8)
        })
        addView(nextBtn, LinearLayout.LayoutParams(v.dp(38), v.dp(38)))
    }
    bottomBar.addView(navCluster, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    root.addView(bottomBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))

    // ---- Botao flutuante "i" no lado esquerdo da imagem (abre modal com dados adicionais) ----
    val infoFab = FrameLayout(this).apply {
        background = glassCircleDrawable(v, 0xE6111622.toInt(), 0x80FFFFFF.toInt())
        elevation = v.dpf(6f)
        contentDescription = "Informações adicionais da corrida"
        addView(
            ImageView(context).apply {
                setImageResource(R.drawable.v7_ic_info)
                setColorFilter(Color.WHITE)
            },
            FrameLayout.LayoutParams(v.dp(22), v.dp(22), Gravity.CENTER)
        )
        setOnClickListener {
            val curItem = items.getOrNull(pager.currentItem) ?: return@setOnClickListener
            v7RideSheet(curItem, showPhotoPreview = false)
        }
    }
    val infoFabLp = FrameLayout.LayoutParams(v.dp(46), v.dp(46), Gravity.START or Gravity.CENTER_VERTICAL).apply {
        marginStart = v.dp(10)
    }
    root.addView(infoFab, infoFabLp)

    // Atualiza chrome da moldura ao trocar de pagina
    fun updateChromeFor(position: Int) {
        val item = items.getOrNull(position) ?: return
        val isInter = item.reason.contains("Entre zonas", ignoreCase = true) || item.reason.contains("⇄")
        val dotColor = when {
            isInter -> v.cInter
            item.isInsideArea -> v.cOkFill
            else -> v.cBad
        }
        (statusDot.background as? GradientDrawable)?.setColor(dotColor)
        val app = when (item.appTag()) { "99" -> "99"; "UBER" -> "Uber"; else -> null }
        topTitle.text = listOfNotNull(
            item.timeFormatted.takeIf { it.isNotBlank() },
            app,
            item.priceText.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
        topCounter.text = "${position + 1}/${items.size}"
        prevBtn.alpha = if (position > 0) 1f else 0.30f
        prevBtn.isEnabled = position > 0
        nextBtn.alpha = if (position < items.lastIndex) 1f else 0.30f
        nextBtn.isEnabled = position < items.lastIndex
    }

    lateinit var adapter: RideGalleryAdapter

    fun syncVisibleHoldersMode() {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        for (i in 0 until rv.childCount) {
            val holder = rv.getChildViewHolder(rv.getChildAt(i)) as? RideGalleryHolder
            holder?.applyFrameMode(framedMode, topInset, bottomInset)
        }
    }

    fun setFramedMode(framed: Boolean) {
        if (framedMode == framed) return
        framedMode = framed
        val targetVis = if (framed) View.VISIBLE else View.GONE
        listOf(topBar, bottomBar, infoFab).forEach { bar ->
            bar.animate().cancel()
            if (framed) {
                bar.alpha = 0f
                bar.visibility = View.VISIBLE
                bar.animate().alpha(1f).setDuration(150L).start()
            } else {
                bar.animate().alpha(0f).setDuration(130L).withEndAction {
                    if (!framedMode) bar.visibility = targetVis
                }.start()
            }
        }
        dialog.window?.let { w ->
            val ctrl = WindowInsetsControllerCompat(w, w.decorView)
            if (framed) ctrl.show(WindowInsetsCompat.Type.systemBars())
            else ctrl.hide(WindowInsetsCompat.Type.systemBars())
        }
        syncVisibleHoldersMode()
    }

    adapter = RideGalleryAdapter(
        context = this,
        v = v,
        items = items,
        scope = galleryScope,
        cache = bitmapCache,
        maxW = screenW,
        maxH = screenH,
        isFramed = { framedMode },
        insetsProvider = { topInset to bottomInset },
        onToggleFrame = { setFramedMode(!framedMode) },
        onOpenInfo = { item -> v7RideSheet(item, showPhotoPreview = false) }
    )
    pager.adapter = adapter
    pager.setCurrentItem(initialIdx, false)
    updateChromeFor(initialIdx)

    pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            updateChromeFor(position)
        }
    })

    // Aplica insets reais do aparelho (entalhe/camera + barra de gestos)
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        topInset = sys.top
        bottomInset = sys.bottom
        topBar.setPadding(v.dp(16), topInset + v.dp(10), v.dp(16), v.dp(10))
        bottomBar.setPadding(v.dp(20), v.dp(10), v.dp(20), bottomInset + v.dp(14))
        syncVisibleHoldersMode()
        insets
    }

    dialog.setContentView(root)
    dialog.setOnDismissListener {
        galleryScope.cancel()
        bitmapCache.evictAll()
    }
    dialog.show()
}

private fun glassPillDrawable(v: V7, radiusDp: Float, fill: Int, stroke: Int): GradientDrawable =
    GradientDrawable().apply {
        cornerRadius = v.dpf(radiusDp)
        setColor(fill)
        setStroke(v.dp(1), stroke)
    }

private fun glassCircleDrawable(v: V7, fill: Int, stroke: Int): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        setStroke(v.dp(1.2f), stroke)
    }

private fun makeNavArrowButton(ctx: Context, v: V7, isNext: Boolean, onClick: () -> Unit): View =
    FrameLayout(ctx).apply {
        background = glassCircleDrawable(v, 0x26FFFFFF, 0x38FFFFFF)
        contentDescription = if (isNext) "Próxima corrida" else "Corrida anterior"
        addView(
            ImageView(ctx).apply {
                setImageResource(if (isNext) R.drawable.v7_ic_chevron_right else R.drawable.v7_ic_chevron_left)
                setColorFilter(Color.WHITE)
            },
            FrameLayout.LayoutParams(v.dp(18), v.dp(18), Gravity.CENTER)
        )
        setOnClickListener { onClick() }
    }

/**
 * Container que em modo moldura ajusta exatamente a proporcao nativa da imagem (sem esticar e sem barras
 * pretas dentro da borda arredondada), e em modo tela cheia ocupa 100% da tela com FIT_CENTER.
 */
private class GalleryImageStage(context: Context) : FrameLayout(context) {
    var framed: Boolean = true
    var imageRatio: Float = 0f // width / height da captura real

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec)
        val maxH = MeasureSpec.getSize(heightMeasureSpec)
        if (!framed || imageRatio <= 0.05f || maxW <= 0 || maxH <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val boxRatio = maxW.toFloat() / maxH.toFloat()
        val targetW: Int
        val targetH: Int
        if (imageRatio > boxRatio) {
            targetW = maxW
            targetH = (maxW / imageRatio).roundToInt().coerceAtMost(maxH)
        } else {
            targetH = maxH
            targetW = (maxH * imageRatio).roundToInt().coerceAtMost(maxW)
        }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY)
        )
    }
}

private class RideGalleryHolder(
    val pageRoot: FrameLayout,
    val stage: GalleryImageStage,
    val imageView: ImageView,
    val loader: ProgressBar,
    val emptyCard: LinearLayout,
    val emptyTitle: TextView,
    val emptySub: TextView,
    val emptyInfoBtn: View,
    val v: V7
) : RecyclerView.ViewHolder(pageRoot) {

    var loadJob: Job? = null
    var boundPath: String = ""

    fun applyFrameMode(framed: Boolean, topInset: Int, bottomInset: Int) {
        stage.framed = framed
        if (framed) {
            // Espaco limpo para a moldura (barra superior, barra inferior e margem lateral indicando swipe)
            pageRoot.setPadding(v.dp(24), topInset + v.dp(64), v.dp(24), bottomInset + v.dp(74))
            stage.background = GradientDrawable().apply {
                cornerRadius = v.dpf(18f)
                setColor(0xFF0E121B.toInt())
                setStroke(v.dp(1.5f), 0x47FFFFFF)
            }
            stage.foreground = GradientDrawable().apply {
                cornerRadius = v.dpf(18f)
                setColor(Color.TRANSPARENT)
                setStroke(v.dp(1.5f), 0x47FFFFFF)
            }
            stage.outlineProvider = ViewOutlineProvider.BACKGROUND
            stage.clipToOutline = true
        } else {
            pageRoot.setPadding(0, 0, 0, 0)
            stage.background = null
            stage.foreground = null
            stage.clipToOutline = false
        }
        stage.requestLayout()
    }
}

private class RideGalleryAdapter(
    private val context: Context,
    private val v: V7,
    private val items: List<RideHistoryItem>,
    private val scope: CoroutineScope,
    private val cache: LruCache<String, Bitmap>,
    private val maxW: Int,
    private val maxH: Int,
    private val isFramed: () -> Boolean,
    private val insetsProvider: () -> Pair<Int, Int>,
    private val onToggleFrame: () -> Unit,
    private val onOpenInfo: (RideHistoryItem) -> Unit
) : RecyclerView.Adapter<RideGalleryHolder>() {

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RideGalleryHolder {
        val pageRoot = FrameLayout(context).apply {
            layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            setOnClickListener { onToggleFrame() }
        }
        val stage = GalleryImageStage(context).apply {
            layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER)
        }
        val imageView = ImageView(context).apply {
            // FIT_CENTER garante proporcao 1:1 da tela capturada, NUNCA estica nem corta
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER)
            setOnClickListener { onToggleFrame() }
        }
        val loader = ProgressBar(context).apply {
            isIndeterminate = true
            layoutParams = FrameLayout.LayoutParams(v.dp(34), v.dp(34), Gravity.CENTER)
            visibility = View.GONE
        }
        val emptyTitle = TextView(context).apply {
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val emptySub = TextView(context).apply {
            textSize = 13f
            setTextColor(0xB3FFFFFF.toInt())
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
        }
        val emptyInfoBtn = TextView(context).apply {
            text = "Ver detalhes e ações"
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(v.dp(18), v.dp(10), v.dp(18), v.dp(10))
            background = glassPillDrawable(v, 99f, v.cPrimaryFill, 0x33FFFFFF)
        }
        val emptyCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(v.dp(24), v.dp(24), v.dp(24), v.dp(24))
            visibility = View.GONE
            addView(emptyTitle)
            addView(emptySub, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topDp(v, 8) })
            addView(emptyInfoBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topDp(v, 18) })
        }

        stage.addView(imageView)
        stage.addView(loader)
        stage.addView(emptyCard, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        pageRoot.addView(stage)

        return RideGalleryHolder(pageRoot, stage, imageView, loader, emptyCard, emptyTitle, emptySub, emptyInfoBtn, v)
    }

    override fun onBindViewHolder(holder: RideGalleryHolder, position: Int) {
        val item = items[position]
        holder.loadJob?.cancel()
        val (topIn, botIn) = insetsProvider()
        val path = item.screenshotPath.trim()
        holder.boundPath = path
        holder.emptyInfoBtn.setOnClickListener { onOpenInfo(item) }

        val file = path.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
        if (file == null) {
            holder.stage.imageRatio = 0f
            holder.imageView.setImageDrawable(null)
            holder.imageView.visibility = View.GONE
            holder.loader.visibility = View.GONE
            holder.emptyCard.visibility = View.VISIBLE
            holder.emptyTitle.text = "Sem foto salva desta corrida"
            holder.emptySub.text = buildString {
                append(item.cleanPickup().ifBlank { "Embarque —" })
                append("\n→ ")
                append(item.dropoffAddress.ifBlank { "Destino —" })
                if (item.reason.isNotBlank()) append("\n\n${item.reason}")
            }
            holder.applyFrameMode(isFramed(), topIn, botIn)
            return
        }

        holder.emptyCard.visibility = View.GONE
        holder.imageView.visibility = View.VISIBLE

        val cached = cache.get(path)
        if (cached != null && !cached.isRecycled) {
            holder.loader.visibility = View.GONE
            holder.stage.imageRatio = cached.width.toFloat() / cached.height.coerceAtLeast(1).toFloat()
            holder.imageView.setImageBitmap(cached)
            holder.applyFrameMode(isFramed(), topIn, botIn)
            return
        }

        holder.stage.imageRatio = 0f
        holder.imageView.setImageDrawable(null)
        holder.loader.visibility = View.VISIBLE
        holder.applyFrameMode(isFramed(), topIn, botIn)

        holder.loadJob = scope.launch {
            val bmp = withContext(Dispatchers.IO) { decodeScaledToScreen(file, maxW, maxH) }
            if (holder.boundPath != path) return@launch
            holder.loader.visibility = View.GONE
            if (bmp != null) {
                cache.put(path, bmp)
                holder.stage.imageRatio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()
                holder.imageView.setImageBitmap(bmp)
                val (ti, bi) = insetsProvider()
                holder.applyFrameMode(isFramed(), ti, bi)
            } else {
                holder.imageView.visibility = View.GONE
                holder.emptyCard.visibility = View.VISIBLE
                holder.emptyTitle.text = "Não consegui abrir a foto"
                holder.emptySub.text = item.reason.ifBlank { "Toque no botão i para ver os detalhes." }
            }
        }
    }

    override fun onViewRecycled(holder: RideGalleryHolder) {
        holder.loadJob?.cancel()
        holder.loadJob = null
        holder.imageView.setImageDrawable(null)
    }

    private fun decodeScaledToScreen(file: File, targetW: Int, targetH: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return@runCatching null
        // Mantem resolucao nativa da tela (inSampleSize=1 para capturas do proprio aparelho)
        var sample = 1
        while (w / (sample * 2) >= targetW && h / (sample * 2) >= targetH) {
            sample *= 2
        }
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }.getOrNull()
}

private fun LinearLayout.LayoutParams.topDp(v: V7, dpVal: Int) {
    topMargin = v.dp(dpVal)
}
