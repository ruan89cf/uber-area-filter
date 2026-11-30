package com.ligeirinho.filtrocorridas

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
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
            scroller?.smoothScrollTo(0, 0)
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
    // Barra de abas em pilula: a aba escolhida mostra icone + nome, as outras so o icone.
    // A BottomNavigationView continua no layout (escondida) e guarda qual aba esta escolhida:
    // tocar num item daqui so muda a aba dela, e o resto do app continua igual.
    // ------------------------------------------------------------------

    private var navRow: LinearLayout? = null
    private val navButtons = LinkedHashMap<Int, MaterialButton>()
    private var navShown = false

    private fun installNavRow() {
        val row = findViewById<LinearLayout>(R.id.navRow) ?: return
        val nav = bottomNav ?: return
        navRow = row
        row.removeAllViews()
        navButtons.clear()
        val inflater = LayoutInflater.from(context)
        for (i in 0 until nav.menu.size) {
            val item = nav.menu[i]
            val btn = inflater.inflate(R.layout.item_nav_tab, row, false) as MaterialButton
            btn.icon = item.icon?.constantState?.newDrawable()?.mutate()
            btn.tag = item.title
            btn.contentDescription = item.title
            btn.tooltipText = item.title
            btn.setOnClickListener { nav.selectedItemId = item.itemId }
            row.addView(btn)
            navButtons[item.itemId] = btn
        }
    }

    private fun updateNavRow(selectedId: Int, animate: Boolean) {
        val row = navRow ?: return
        if (animate) {
            TransitionManager.beginDelayedTransition(
                row, AutoTransition().setDuration(220).setInterpolator(UiPolish.EASE)
            )
        }
        val selBg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondaryContainer)
        val selFg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSecondaryContainer)
        val idle = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
        for ((id, btn) in navButtons) {
            val sel = id == selectedId
            btn.isSelected = sel
            btn.text = if (sel) btn.tag as? CharSequence else null
            btn.iconPadding = if (sel) dp(8) else 0
            btn.backgroundTintList = ColorStateList.valueOf(if (sel) selBg else Color.TRANSPARENT)
            btn.iconTint = ColorStateList.valueOf(if (sel) selFg else idle)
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
