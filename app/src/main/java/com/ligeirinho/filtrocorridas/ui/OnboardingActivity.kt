package com.ligeirinho.filtrocorridas.ui

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.ligeirinho.filtrocorridas.BuildConfig
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.account.AccountGate
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.core.content.edit

/**
 * Apresentacao para quem esta chegando (antes de criar a conta): 5 cartoes, cada um com uma mini tela animada
 * mostrando o que o app faz (oferta aceita/recusada, zonas no mapa, rota e transito, ganhos, teste gratis).
 * As ilustracoes ficam em OnboardingArt. Segue o tema do celular (claro ou escuro).
 */
class OnboardingActivity : AppCompatActivity() {

    companion object {
        private const val PREFS = "apresentacao"
        const val EXTRA_PREVIEW = "preview"
        /** Rever a apresentacao pelo perfil (ja logado): no fim so fecha. */
        const val EXTRA_TOUR = "tour"
        fun seen(context: Context) = context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("vista", false)
        private fun markSeen(context: Context) = context.getSharedPreferences(PREFS, MODE_PRIVATE).edit { putBoolean("vista", true) }

        fun openPreview(context: Context) {
            context.startActivity(Intent(context, OnboardingActivity::class.java).putExtra(EXTRA_PREVIEW, true))
        }

        fun openTour(context: Context) {
            context.startActivity(Intent(context, OnboardingActivity::class.java).putExtra(EXTRA_TOUR, true))
        }
    }

    private class Slide(val kicker: String, val title: String, val body: String, val art: (Context, AccountUi) -> View)

    private var trialDays = 7
    private var slides: List<Slide> = emptyList()

    private fun buildSlides(days: Int): List<Slide> {
        val apps = if (BuildConfig.IS_PLAY) "dos seus apps de corrida" else "da 99 e da Uber"
        return listOf(
            Slide(
                "FILTRO", "Só as corridas que valem a pena",
                "O Ligeirinho confere cada oferta $apps com as suas regras e recusa as ruins por você.",
                OnboardingArt::offers
            ),
            Slide(
                "ZONAS", "Você escolhe onde roda",
                "Desenhe no mapa onde você aceita corrida. Fora da sua área, o app recusa sozinho.",
                OnboardingArt::zones
            ),
            Slide(
                "ROTA", "Rota de verdade antes de aceitar",
                "Antes de aceitar, o app confere o trânsito e o caminho real. Nada de volta enorme.",
                OnboardingArt::route
            ),
            Slide(
                "GANHOS", "Veja quanto sobra no bolso",
                "R$ por hora e por km já sem a gasolina, e o lucro do dia, da semana e do mês.",
                OnboardingArt::earnings
            ),
            Slide(
                "TESTE GRÁTIS", "Comece hoje, sem pagar",
                "Crie sua conta e use tudo por ${AccountGate.trialDaysLabel(days)}. Seus ajustes ficam salvos, mesmo se você trocar de celular.",
                { ctx, accUi -> OnboardingArt.trial(ctx, accUi, days) }
            )
        )
    }

    private lateinit var ui: AccountUi
    private lateinit var pager: ViewPager2
    private lateinit var nextBtn: MaterialButton
    private lateinit var secondaryBtn: TextView
    private val dotViews = mutableListOf<View>()
    private var previewMode = false
    private var tourMode = false
    private var panelHeight = 0
    private var currentPage = -1

    private fun color(res: Int) = ContextCompat.getColor(this, res)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Voltar (botao e gesto): o Android 16+ nao chama mais onBackPressed(), so este callback
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })
        previewMode = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        tourMode = intent.getBooleanExtra(EXTRA_TOUR, false)
        trialDays = AccountGate.trialDays(this)
        slides = buildSlides(trialDays)
        ui = AccountUi(this)
        val dm = resources.displayMetrics
        panelHeight = ui.dp(((dm.heightPixels / dm.density) * 0.43f).toInt().coerceIn(250, 380))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(color(R.color.fi_background))
        }

        // Topo: icone, nome estilizado e "Pular"
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(20), ui.dp(12), ui.dp(8), ui.dp(4))
            addView(ImageView(this@OnboardingActivity).apply {
                setImageResource(R.drawable.logo_ligeirinho)
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: android.graphics.Outline) {
                        outline.setRoundRect(0, 0, v.width, v.height, ui.dp(11).toFloat())
                    }
                }
                layoutParams = LinearLayout.LayoutParams(ui.dp(36), ui.dp(36))
            })
            addView(WordmarkView(this@OnboardingActivity).apply {
                textSizeSp = 21f
                contentDescription = if (previewMode) "Ligeirinho (prévia)" else "Ligeirinho"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(10) }
            })
            addView(MaterialButton(this@OnboardingActivity, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = if (previewMode || tourMode) "Fechar" else "Pular"
                isAllCaps = false
                textSize = 14f
                typeface = ui.fontSemiBold
                setTextColor(ui.muted)
                setOnClickListener { if (previewMode || tourMode) finish() else finishTo(register = false) }
            })
        }

        pager = ViewPager2(this).apply {
            adapter = SlideAdapter()
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            // paralaxe: a ilustracao anda mais devagar que o cartao; o texto some ao arrastar
            setPageTransformer { page, position ->
                page.findViewWithTag<View>("art_inner")?.translationX = -position * page.width * 0.35f
                page.findViewWithTag<View>("text_block")?.alpha = (1f - abs(position) * 1.4f).coerceIn(0f, 1f)
            }
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = updatePage(position)
            })
        }

        val dots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(6), 0, ui.dp(18))
        }
        slides.indices.forEach {
            val v = View(this).apply {
                background = GradientDrawable().apply { cornerRadius = ui.dp(99).toFloat() }
                layoutParams = LinearLayout.LayoutParams(ui.dp(7), ui.dp(7)).apply {
                    marginStart = ui.dp(4)
                    marginEnd = ui.dp(4)
                }
            }
            dotViews += v
            dots.addView(v)
        }

        nextBtn = MaterialButton(this).apply {
            isAllCaps = false
            textSize = 15.5f
            typeface = ui.fontBold
            cornerRadius = ui.dp(27)
            insetTop = 0
            insetBottom = 0
            setTextColor(ui.onPrimary)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(54))
            setOnClickListener {
                if (pager.currentItem < slides.lastIndex) {
                    pager.setCurrentItem(pager.currentItem + 1, true)
                } else if (tourMode) {
                    finish()
                } else {
                    finishTo(register = true)
                }
            }
        }

        secondaryBtn = TextView(this).apply {
            text = getString(R.string.apresentacao_ja_tenho_conta)
            textSize = 14.5f
            typeface = ui.fontBold
            setTextColor(ui.primary)
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(14), 0, ui.dp(4))
            setOnClickListener { finishTo(register = false) }
        }

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(22), ui.dp(2), ui.dp(22), ui.dp(18))
            addView(dots)
            addView(nextBtn)
            addView(secondaryBtn)
        }

        root.addView(topRow)
        root.addView(pager)
        root.addView(bottom)
        setContentView(root)
        updatePage(0)
        lifecycleScope.launch {
            val fresh = AccountGate.fetchPublicTrialDays(this@OnboardingActivity)
            if (fresh != trialDays) {
                trialDays = fresh
                slides = buildSlides(fresh)
                val lastIdx = slides.lastIndex
                pager.adapter?.notifyItemChanged(lastIdx)
                if (pager.currentItem == lastIdx) animatePage(lastIdx, attempt = 0)
            }
        }
    }

    private fun updatePage(position: Int) {
        val pink = OnboardingArt.PINK
        val idle = if (ui.isDark) 0xFF4A4A52.toInt() else 0xFFCFCFD6.toInt()
        dotViews.forEachIndexed { idx, v ->
            val active = idx == position
            (v.background as GradientDrawable).setColor(if (active) pink else idle)
            val from = v.layoutParams.width
            val to = ui.dp(if (active) 24 else 7)
            if (from != to) {
                ValueAnimator.ofInt(from, to).apply {
                    duration = 260L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        v.layoutParams = v.layoutParams.apply { width = it.animatedValue as Int }
                    }
                }.start()
            }
        }
        val last = position == slides.lastIndex
        val pinkEnd = last && !tourMode
        nextBtn.text = when {
            !last -> "Próximo"
            tourMode -> "Entendi"
            else -> "Criar conta grátis"
        }
        nextBtn.backgroundTintList = ColorStateList.valueOf(if (pinkEnd) OnboardingArt.PINK else ui.primary)
        nextBtn.setTextColor(if (pinkEnd) 0xFFFFFFFF.toInt() else ui.onPrimary)
        secondaryBtn.visibility = if (last && !tourMode) View.VISIBLE else View.INVISIBLE
        if (position != currentPage) {
            currentPage = position
            animatePage(position, attempt = 0)
        }
    }

    /** Anima a ilustracao e o texto do cartao que acabou de aparecer. */
    private fun animatePage(position: Int, attempt: Int) {
        val rv = pager.getChildAt(0) as? RecyclerView
        val page = rv?.findViewHolderForAdapterPosition(position)?.itemView
        if (page == null || page.width == 0) {
            if (attempt < 10) pager.postDelayed({ animatePage(position, attempt + 1) }, 40L)
            return
        }
        OnboardingArt.animateIn(page)
        page.findViewWithTag<View>("text_block")?.let { t ->
            t.translationY = ui.dp(16).toFloat()
            t.animate().translationY(0f).setDuration(380L).setStartDelay(120L).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun finishTo(register: Boolean) {
        if (previewMode) {
            AccountActivity.openPreview(
                this,
                if (register) AccountActivity.SCREEN_REGISTER else AccountActivity.SCREEN_LOGIN
            )
            finish()
            return
        }
        markSeen(this)
        startActivity(
            Intent(this, AccountActivity::class.java)
                .putExtra("locked", true)
                .putExtra("screen", if (register) AccountActivity.SCREEN_REGISTER else AccountActivity.SCREEN_LOGIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    private fun handleBack() {
        if (pager.currentItem > 0) {
            pager.setCurrentItem(pager.currentItem - 1, true)
        } else if (previewMode || tourMode) {
            finish()
        } else {
            finishAffinity()
        }
    }

    private inner class SlideAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = slides.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val scroll = ScrollView(parent.context).apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = true
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            return object : RecyclerView.ViewHolder(scroll) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val s = slides[position]
            val scroll = holder.itemView as ScrollView
            val ctx = scroll.context
            scroll.removeAllViews()
            val page = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8))
            }

            // Quadro com o degrade da marca e a mini tela animada
            val panel = FrameLayout(ctx).apply {
                background = OnboardingArt.panelBackground(ctx)
                clipToOutline = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            panel.addView(s.art(ctx, ui).apply { tag = "art_inner" },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            page.addView(panel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeight))

            page.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                tag = "text_block"
                setPadding(ui.dp(4), ui.dp(22), ui.dp(4), 0)
                addView(TextView(ctx).apply {
                    text = s.kicker
                    textSize = 12f
                    typeface = ui.fontBold
                    letterSpacing = 0.12f
                    setTextColor(if (ui.isDark) 0xFFFF6FA3.toInt() else OnboardingArt.PINK)
                })
                addView(TextView(ctx).apply {
                    text = s.title
                    textSize = 26f
                    typeface = ui.fontBold
                    isAccessibilityHeading = true
                    setTextColor(ui.fg)
                    setLineSpacing(ui.dp(1).toFloat(), 1f)
                    setPadding(0, ui.dp(6), 0, 0)
                })
                addView(TextView(ctx).apply {
                    text = s.body
                    textSize = 16f
                    typeface = ui.fontMedium
                    setTextColor(ui.muted)
                    setLineSpacing(ui.dp(4).toFloat(), 1f)
                    setPadding(0, ui.dp(10), 0, 0)
                })
            })
            scroll.addView(page)
        }
    }
}
