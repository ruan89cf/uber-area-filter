package com.ligeirinho.filtrocorridas

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.chip.Chip
import com.ligeirinho.filtrocorridas.ui.UiPolish
import androidx.core.view.size
import androidx.core.view.isVisible
import androidx.core.view.get

/**
 * Raiz do painel principal (activity_main.xml).
 * Trocas de aba usam coreografia direcional (direita <-> esquerda) com resposta tatil,
 * lembrando a posicao de rolagem de cada aba.
 */
class SectionTabsLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private var bottomNav: BottomNavigationView? = null
    private var content: ViewGroup? = null
    private var scroller: ScrollView? = null
    private var jumpBar: HorizontalScrollView? = null
    private var jumpRow: LinearLayout? = null
    private var currentTab: String? = null
    private var currentTabIndex: Int = 0

    /** Nome da aba aberta ("tab_inicio", "tab_zonas", "tab_historico" ou "tab_ajustes"). */
    val currentTabName: String? get() = currentTab
    private val scrollByTab = HashMap<String, Int>()
    private var pendingDirection: Int = 0
    private var animateTabChanges = false

    override fun onFinishInflate() {
        super.onFinishInflate()
        bottomNav = findViewById<BottomNavigationView>(R.id.bottomNav)
        content = findViewById<ViewGroup>(R.id.rootContentLayout)
        scroller = findViewById<ScrollView>(R.id.rootScrollView)
        installJumpBar()
        installNavRow()

        bottomNav?.setOnItemSelectedListener { item ->
            val newIndex = tabIndexOf(item.itemId)
            pendingDirection = when {
                newIndex > currentTabIndex -> 1
                newIndex < currentTabIndex -> -1
                else -> 0
            }
            currentTabIndex = newIndex
            if (suppressNextAnimation) {
                suppressNextAnimation = false
                animateTabChanges = false
                showTab(item.itemId)
                return@setOnItemSelectedListener true
            }
            bottomNav?.let { UiPolish.tick(it) }
            rememberScroll()
            animateTabChanges = true
            showTab(item.itemId)
            val target = currentTab?.let { scrollByTab[it] } ?: 0
            scroller?.scrollTo(0, 0)
            scroller?.post { scroller?.post { scroller?.scrollTo(0, target) } }
            true
        }
        bottomNav?.setOnItemReselectedListener {
            bottomNav?.let { UiPolish.tick(it) }
            val handled = currentTab?.let { tab -> onTabReselected?.invoke(tab) } == true
            if (!handled) scroller?.smoothScrollTo(0, 0)
        }
        syncWithSelectedTab()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncWithSelectedTab()
    }

    private fun tabIndexOf(itemId: Int): Int {
        val menu = bottomNav?.menu ?: return 0
        for (i in 0 until menu.size) {
            if (menu[i].itemId == itemId) return i
        }
        return 0
    }

    private fun rememberScroll() {
        val tab = currentTab ?: return
        scrollByTab[tab] = scroller?.scrollY ?: 0
    }

    private var suppressNextAnimation = false

    fun selectTab(itemId: Int) {
        val nav = bottomNav ?: return
        if (nav.selectedItemId != itemId) {
            nav.selectedItemId = itemId
        }
    }

    fun selectTabSilently(itemId: Int) {
        val nav = bottomNav ?: return
        suppressNextAnimation = true
        if (nav.selectedItemId == itemId) {
            suppressNextAnimation = false
            showTab(itemId)
        } else {
            nav.selectedItemId = itemId
        }
    }

    private fun syncWithSelectedTab() {
        bottomNav?.let {
            currentTabIndex = tabIndexOf(it.selectedItemId)
            showTab(it.selectedItemId)
        }
    }

    private fun showTab(itemId: Int) {
        val tabName = try {
            resources.getResourceEntryName(itemId)
        } catch (e: Resources.NotFoundException) {
            return
        }
        currentTab = tabName
        applyTo(this, tabName)
        content?.let { applyTo(it, tabName) }
        onTabShown?.invoke(tabName)
        updatePageTitle(itemId, tabName)
        updateNavRow(itemId, animate = navShown)
        navShown = true
        rebuildJumpChips(tabName)
        if (animateTabChanges) {
            animateTabChanges = false
            val dir = pendingDirection
            pendingDirection = 0
            content?.let { group ->
                val shown = (0 until group.childCount).map { group.getChildAt(it) }.filter { it.isVisible }
                UiPolish.animateDirectionalEntrance(shown, dir)
            }
        }
    }

    // ------------------------------------------------------------------
    // Barra de abas V7 (prototipo): 4 abas, todas com icone (22dp) e nome (12sp).
    // A aberta fica azul num fundo azul-claro arredondado (16dp).
    // A BottomNavigationView continua no layout (escondida) e guarda qual aba esta escolhida:
    // tocar num item daqui so muda a aba dela, e o resto do app continua igual.
    // ------------------------------------------------------------------

    private var navRow: LinearLayout? = null
    private val navButtons = LinkedHashMap<Int, LinearLayout>()
    private var navShown = false

    /** Avisado sempre que uma aba aparece (o V7 monta o conteudo dela nessa hora). */
    var onTabShown: ((String) -> Unit)? = null

    /** Avisado quando a pessoa toca de novo na aba ja aberta (devolva true se ja tratou). */
    var onTabReselected: ((String) -> Boolean)? = null

    private fun installNavRow() {
        val row = findViewById<LinearLayout>(R.id.navRow) ?: return
        val nav = bottomNav ?: return
        navRow = row
        row.removeAllViews()
        navButtons.clear()
        for (i in 0 until nav.menu.size) {
            val item = nav.menu[i]
            val btn = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = android.view.Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = item.title
                foreground = android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(0x1F000000),
                    null,
                    android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = dp(16).toFloat()
                    }
                )
                addView(android.widget.ImageView(context).apply {
                    setImageDrawable(item.icon?.constantState?.newDrawable()?.mutate())
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LayoutParams(dp(22), dp(22)))
                addView(TextView(context).apply {
                    text = item.title
                    textSize = 12f
                    typeface = UiPolish.Fonts.bold(context)
                    includeFontPadding = false
                    maxLines = 1
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
                setOnClickListener { nav.selectedItemId = item.itemId }
            }
            row.addView(btn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                if (i > 0) marginStart = dp(4)
            })
            navButtons[item.itemId] = btn
        }
    }

    private fun updateNavRow(selectedId: Int, animate: Boolean) {
        val selBg = androidx.core.content.ContextCompat.getColor(context, R.color.v7_primary_soft)
        val selFg = androidx.core.content.ContextCompat.getColor(context, R.color.v7_primary)
        val idle = androidx.core.content.ContextCompat.getColor(context, R.color.v7_muted)
        for ((id, btn) in navButtons) {
            val sel = id == selectedId
            btn.isSelected = sel
            btn.background = if (sel) android.graphics.drawable.GradientDrawable().apply {
                setColor(selBg)
                cornerRadius = dp(16).toFloat()
            } else null
            val fg = if (sel) selFg else idle
            (btn.getChildAt(0) as? android.widget.ImageView)?.imageTintList = ColorStateList.valueOf(fg)
            (btn.getChildAt(1) as? TextView)?.setTextColor(fg)
            btn.stateDescription = if (sel) context.getString(R.string.tab_selecionada) else null
        }
    }

    /** Titulo grande do topo: nome do app em Operar e nome da aba nas outras telas. */
    private fun updatePageTitle(itemId: Int, tabName: String) {
        val isHome = tabName == TAB_HOME
        val title = findViewById<TextView>(R.id.txtPageTitle)
        if (title != null) {
            title.text = if (isHome) {
                context.getString(R.string.app_name)
            } else {
                bottomNav?.menu?.findItem(itemId)?.title ?: ""
            }
        }
        findViewById<View>(com.ligeirinho.filtrocorridas.R.id.imgBrandBadge)?.visibility =
            if (isHome) View.VISIBLE else View.GONE
        findViewById<View>(com.ligeirinho.filtrocorridas.R.id.txtProBadge)?.visibility = View.GONE
        findViewById<View>(com.ligeirinho.filtrocorridas.R.id.btnVehiclePill)?.visibility =
            if (isHome) View.VISIBLE else View.GONE
        if (isHome) {
            findViewById<View>(com.ligeirinho.filtrocorridas.R.id.txtTopStatus)?.visibility = View.GONE
        }
    }

    private fun applyTo(group: ViewGroup, tabName: String) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            val tag = child.tag as? String ?: continue
            if (!tag.startsWith(TAB_PREFIX)) continue
            val belongs = tag.split(',').any { it.trim() == tabName }
            child.visibility = if (belongs) View.VISIBLE else View.GONE
        }
    }

    private fun installJumpBar() {
        val sc = scroller ?: return
        val index = indexOfChild(sc)
        if (index < 0) return
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(dp(16), 0, dp(16), dp(4))
        }
        val bar = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            visibility = View.GONE
            addView(row)
        }
        addView(bar, index, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        jumpBar = bar
        jumpRow = row
    }

    private fun rebuildJumpChips(tabName: String) {
        val row = jumpRow ?: return
        val bar = jumpBar ?: return
        val group = content ?: return
        row.removeAllViews()
        if (!SHOW_JUMP_BAR) {
            bar.visibility = View.GONE
            return
        }

        val sections = mutableListOf<Pair<String, View>>()
        for (i in 0 until group.childCount) {
            val card = group.getChildAt(i)
            val tag = card.tag as? String ?: continue
            if (!tag.split(',').any { it.trim() == tabName }) continue
            val title = findHeading(card)?.text?.toString()?.takeIf { it.isNotBlank() } ?: continue
            sections.add(title to card)
        }

        if (sections.size < 3) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE
        sections.forEachIndexed { idx, (title, card) ->
            val chip = Chip(context).apply {
                text = title
                isCheckable = false
                isClickable = true
                setEnsureMinTouchTargetSize(true)
                setOnClickListener {
                    scroller?.smoothScrollTo(0, (card.top - dp(8)).coerceAtLeast(0))
                }
            }
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                if (idx > 0) marginStart = dp(8)
            }
            row.addView(chip, lp)
        }
        bar.scrollTo(0, 0)
    }

    private fun findHeading(view: View): TextView? {
        if (view is TextView && view.isAccessibilityHeading) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findHeading(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val TAB_PREFIX = "tab_"
        const val TAB_HOME = "tab_inicio"
        const val SHOW_JUMP_BAR = false
    }
}
