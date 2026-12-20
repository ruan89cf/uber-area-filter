package com.ligeirinho.filtrocorridas.ui

import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.util.PT_BR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

// V7: liga as telas novas (V7Operar/V7Zonas/V7Ganhos/V7Ajustes) ao MainActivity.
// Cada aba e remontada a partir do que esta salvo, como no prototipo (render()).

/** Sub-telas da aba Ajustes (V9: Hub com Meu perfil no topo + paginas focadas). */
internal enum class AjustesPage {
    HUB, REFERRAL, COMMUNITY, PROPOSTAS, COMBUSTIVEL, APPS, VOZ, VISUAL, PERMISSOES_OPCIONAIS, DIAGNOSTICO
}

/** Estado so da tela (o que nao e configuracao do filtro). */
internal class V7State {
    var pending = false
    var diagOpen = false
    var histFilter = "Todas"
    var histDayFilter = "TODOS"
    var histVehicleFilter = "ATIVO"
    var ganhosWeekday = -1 // -1 = Hoje (visao padrao), Calendar.MONDAY..Calendar.SUNDAY = filtro por dia da semana
    var streetsOpen = true
    var syncText: String? = null
    var stats: V7Stats? = null
    var statsLoading = false
    var ajustesPage = AjustesPage.HUB
    var ajustesKeepPageOnce = false
    var ajustesHubScrollY = 0
    var ajustesBack: androidx.activity.OnBackPressedCallback? = null
    var voiceDownloading = false
    var voiceDownloadPct = 0
    var voiceDownloadMsg: String? = null
    var voiceTestListening = false
    var voiceTestStatus: String? = null
    var voiceTestTone: V7.Tone = V7.Tone.MUT
    var referralData: com.ligeirinho.filtrocorridas.account.ReferralApi.ReferralDashboard? = null
    var referralLoading = false
    var referralError: String? = null
    var referralClaimInput = ""
    var referralClaimBusy = false
    var communityData: com.ligeirinho.filtrocorridas.account.ReferralApi.CommunityData? = null
    var communityLoading = false
    var communityError: String? = null
}

/** Resumo consolidado por dia da semana (ultimos 30 dias). */
internal data class WeekdayStat(
    val dayOfWeek: Int, // Calendar.MONDAY..Calendar.SUNDAY
    val shortLabel: String,
    val fullLabel: String,
    val daysCount: Int,
    val netTotal: Double,
    val netAvg: Double,
    val grossTotal: Double,
    val fuelTotal: Double,
    val expTotal: Double,
    val ridesTotal: Int,
    val hourlyAvg: Double,
    val perKmAvg: Double
)

/** Numeros de Ganhos (hoje, 7 dias e 30 dias separados por dia da semana), calculados fora da tela principal. */
internal data class V7Stats(
    val netToday: Double,
    val grossToday: Double,
    val fuelToday: Double,
    val expToday: Double,
    val hourlyToday: Double,
    val perKmToday: Double,
    val ridesToday: Int,
    val week: List<Pair<String, Double>>,
    val weekTotal: Double,
    val weekAvg: Double,
    val byWeekday: List<WeekdayStat> = emptyList()
)

internal fun br(v: Double, dec: Int): String = String.format(PT_BR, "%.${dec}f", v)
internal fun moneyBr(v: Double): String = "R$ " + br(v, 2)
internal fun moneyIntBr(v: Double): String = "R$ " + v.roundToInt()

/** Numero com casas so quando precisa ("35" e "35,5"). */
internal fun numBr(v: Double): String = if (v % 1.0 == 0.0) v.toInt().toString() else br(v, 1)

/** Monta a aba aberta de novo (no proximo quadro, juntando varios pedidos seguidos num so). */
internal fun MainActivity.scheduleV7Render() {
    if (!isUiReady() || v7.pending) return
    v7.pending = true
    binding.root.post {
        v7.pending = false
        renderV7()
    }
}

internal fun MainActivity.renderV7(tab: String? = binding.root.currentTabName) {
    if (!isUiReady() || isFinishing || isDestroyed) return
    when (tab ?: "tab_inicio") {
        "tab_inicio" -> renderV7Operar()
        "tab_zonas" -> renderV7Zonas()
        "tab_historico" -> renderV7Ganhos()
        "tab_ajustes" -> renderV7Ajustes()
    }
}

/** Liga o V7: chamado uma vez no onCreate, depois que as telas antigas foram preparadas. */
internal fun MainActivity.setupV7() {
    val backCb = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (binding.root.currentTabName == "tab_ajustes" && v7.ajustesPage != AjustesPage.HUB) {
                v7BackToAjustesHub()
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
    }
    v7.ajustesBack = backCb
    onBackPressedDispatcher.addCallback(this, backCb)

    binding.root.onTabShown = { tab ->
        if (tab == "tab_ajustes") {
            if (v7.ajustesKeepPageOnce) v7.ajustesKeepPageOnce = false
        } else {
            if (v7.ajustesPage == AjustesPage.VOZ) stopVoiceTestIfRunning()
            // Ao sair de Ajustes, a proxima entrada pela barra de abas abre no Hub (com Meu perfil no topo)
            v7.ajustesPage = AjustesPage.HUB
        }
        syncV7BackHandler()
        renderV7(tab)
    }
    binding.root.onTabReselected = { tab ->
        if (tab == "tab_ajustes" && v7.ajustesPage != AjustesPage.HUB) {
            v7BackToAjustesHub()
            true
        } else {
            false
        }
    }
    // As secoes antigas continuam escondidas; o que o codigo antigo liga e desliga nelas nao aparece
    binding.trialBanner.visibility = View.GONE
    binding.updateBanner.visibility = View.GONE
    binding.saveBar.visibility = View.GONE
    // Chaves e campos antigos nao guardam estado proprio: o que vale e o que esta salvo (loadConfigIntoUi).
    // Assim, ao girar ou trocar o tema, o Android nao "devolve" um valor velho e dispara um salvamento.
    fun noState(v: View) {
        if (v is EditText || v is MaterialSwitch || v is android.widget.CompoundButton) v.isSaveEnabled = false
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) noState(v.getChildAt(i))
    }
    noState(binding.rootContentLayout)
    refreshV7Stats()
    syncV7BackHandler()
    renderV7()
}

internal fun MainActivity.syncV7BackHandler() {
    v7.ajustesBack?.isEnabled =
        isUiReady() && binding.root.currentTabName == "tab_ajustes" && v7.ajustesPage != AjustesPage.HUB
}

internal fun MainActivity.v7GoAjustesPage(page: AjustesPage) {
    if (v7.ajustesPage == AjustesPage.VOZ && page != AjustesPage.VOZ) {
        stopVoiceTestIfRunning()
    }
    if (v7.ajustesPage == AjustesPage.HUB) {
        v7.ajustesHubScrollY = binding.rootScrollView.scrollY
    }
    v7.ajustesPage = page
    syncV7BackHandler()
    if (page == AjustesPage.REFERRAL) refreshV7Referral(force = false)
    if (page == AjustesPage.COMMUNITY) refreshV7Community(force = false)
    renderV7Ajustes()
    binding.rootScrollView.scrollTo(0, 0)
}

internal fun MainActivity.v7BackToAjustesHub() {
    if (v7.ajustesPage == AjustesPage.VOZ) stopVoiceTestIfRunning()
    v7.ajustesPage = AjustesPage.HUB
    syncV7BackHandler()
    renderV7Ajustes()
    val y = v7.ajustesHubScrollY
    binding.rootScrollView.post { binding.rootScrollView.scrollTo(0, y) }
}

/** Atalho de outra aba (ex.: Operar) direto para uma sub-tela de Ajustes. */
internal fun MainActivity.v7OpenAjustes(page: AjustesPage) {
    v7.ajustesHubScrollY = 0
    v7.ajustesPage = page
    v7.ajustesKeepPageOnce = true
    if (page == AjustesPage.REFERRAL) refreshV7Referral(force = false)
    if (page == AjustesPage.COMMUNITY) refreshV7Community(force = false)
    if (binding.root.currentTabName == "tab_ajustes") {
        v7.ajustesKeepPageOnce = false
        syncV7BackHandler()
        renderV7Ajustes()
        binding.rootScrollView.scrollTo(0, 0)
    } else {
        binding.root.selectTab(R.id.tab_ajustes)
        binding.rootScrollView.post { binding.rootScrollView.post { binding.rootScrollView.scrollTo(0, 0) } }
    }
}

/** Onde o aviso rapido aparece: em cima da barra de abas, sobre o conteudo. */
internal fun MainActivity.v7Toast(msg: String, undo: (() -> Unit)? = null, warn: Boolean = false) {
    val host = binding.rootScrollView.parent as? FrameLayout ?: return
    V7Toast.show(host, msg, undo, warn)
}

/** Liga ou desliga uma chave antiga (escondida) sem disparar o salvamento dela. */
internal fun MainActivity.v7SetSwitchQuiet(sw: MaterialSwitch, on: Boolean) {
    isUpdatingUi = true
    sw.isChecked = on
    isUpdatingUi = false
}

/**
 * Grava um numero num campo antigo (escondido) e salva tudo, como se o motorista tivesse digitado.
 * [enable] liga junto a chave da regra (escolher um valor = usar a regra).
 */
internal fun MainActivity.v7SetNumber(field: EditText, value: Double, decimals: Int, enable: MaterialSwitch? = null) {
    isUpdatingUi = true
    field.setText(
        if (decimals == 0) value.roundToInt().toString()
        else String.format(java.util.Locale.US, "%.${decimals}f", value)
    )
    if (enable != null) enable.isChecked = true
    isUpdatingUi = false
    saveConfigFromUi(silent = true)
    scheduleV7Render()
}

/** Faixa do topo: teste gratis acabando ou versao nova (mesmas regras do aviso antigo). */
internal fun MainActivity.v7Banner(v: V7): View? {
    val st = AccountGate.state(this) ?: return null
    val trial = st.status == "trial"
    val hasNew = st.hasUpdate && st.latestVersionCode > com.ligeirinho.filtrocorridas.BuildConfig.VERSION_CODE
    if (!trial && !hasNew) return null
    val isPlay = com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY
    val title: String
    val sub: String
    val cta: String
    val onClick: () -> Unit
    if (trial) {
        val days = AccountUi.daysLeft(st.until)
        title = if (days == 1L) "Teste grátis · falta 1 dia" else "Teste grátis · faltam $days dias"
        sub = "Assine agora e os dias que faltam somam no plano."
        cta = "Ver planos"
        onClick = { AccountActivity.open(this, locked = false, screen = AccountActivity.SCREEN_PLANS) }
    } else {
        val verName = st.latestVersionName.ifBlank { st.latestVersionCode.toString() }
        title = "Versão $verName disponível"
        sub = st.updateMessage.ifBlank { if (isPlay) "Atualize para ter as melhorias." else "Toque para baixar e instalar." }
        cta = getString(R.string.painel_atualizar)
        onClick = {
            if (isPlay) AccountDialogs.openStoreListing(this)
            else AccountActivity.open(this, locked = false, screen = AccountActivity.SCREEN_UPDATE)
        }
    }
    return v.hbox().apply {
        setPadding(v.dp(14), v.dp(12), v.dp(12), v.dp(12))
        background = if (trial) v.shape(v.cWarnSoft, 16f, v.cWarnBorder) else v.shape(v.cPrimarySoft, 16f, v.cPrimaryBorder)
        val texts = v.vbox()
        texts.addView(v.tv(title, 14f, 800, v.cText))
        texts.addView(v.tv(sub, 12.5f, 400, v.cMuted, line = 1.35f), v.lp(top = v.dp(1)))
        addView(texts, v.lp(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(v.button(cta, V7.Btn.PRIMARY, small = true, onClick = onClick), v.lp(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, start = v.dp(10)))
    }
}

/** Le os ganhos de hoje e dos ultimos 7 dias (mesma conta do resumo antigo) e remonta a tela. */
internal fun MainActivity.refreshV7Stats() {
    if (v7.statsLoading) return
    v7.statsLoading = true
    lifecycleScope.launch(Dispatchers.IO) {
        val stats = runCatching { computeV7Stats() }.getOrNull()
        withContext(Dispatchers.Main) {
            v7.statsLoading = false
            if (isFinishing || isDestroyed) return@withContext
            if (stats != null) v7.stats = stats
            scheduleV7Render()
        }
    }
}

private fun MainActivity.computeV7Stats(): V7Stats {
    val store = EarningsStore.get(this)
    val todayStart = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }
    val from30Cal = (todayStart.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, -29) }
    val from7Cal = (todayStart.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, -6) }
    val from30Ts = from30Cal.timeInMillis
    val entries = runCatching { store.entriesSince(from30Ts) }.getOrDefault(emptyList())
    val dayStats = runCatching { store.daysSince(EarningsStore.dayKey(from30Ts)) }.getOrDefault(emptyList())
    val dayStatsByKey = dayStats.associateBy { it.day }
    val todayKey = EarningsStore.dayKey(System.currentTimeMillis())
    val dayNames = arrayOf("Dom", "Seg", "Ter", "Qua", "Qui", "Sex", "Sáb")
    val week = ArrayList<Pair<String, Double>>(7)
    for (i in 0..6) {
        val dCal = (from7Cal.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, i) }
        val dk = EarningsStore.dayKey(dCal.timeInMillis)
        val dayEntries = entries.filter { !it.recurring && EarningsStore.dayKey(it.ts) == dk && it.status != EarningsStore.STATUS_CANCELLED }
        val gross = dayEntries.filter { it.kind == EarningsStore.KIND_RIDE || it.kind == EarningsStore.KIND_INCOME }.sumOf { it.amount }
        val fuel = dayEntries.filter { it.kind == EarningsStore.KIND_RIDE }.sumOf { it.fuelCost }
        val exp = dayEntries.filter { it.kind == EarningsStore.KIND_EXPENSE }.sumOf { it.amount }
        val label = if (i == 6) "Hoje" else dayNames[dCal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
        week += label to (gross - fuel - exp).coerceAtLeast(0.0)
    }
    val todayEntries = entries.filter { !it.recurring && EarningsStore.dayKey(it.ts) == todayKey && it.status != EarningsStore.STATUS_CANCELLED }
    val todayRides = todayEntries.filter { it.kind == EarningsStore.KIND_RIDE }
    val grossToday = todayRides.sumOf { it.amount } + todayEntries.filter { it.kind == EarningsStore.KIND_INCOME }.sumOf { it.amount }
    val fuelToday = todayRides.sumOf { it.fuelCost }
    val expToday = todayEntries.filter { it.kind == EarningsStore.KIND_EXPENSE }.sumOf { it.amount }
    val netToday = grossToday - fuelToday - expToday
    val kmToday = todayRides.sumOf { it.km + it.pickupKm }
    val todayStat = dayStatsByKey[todayKey]
    val hoursToday = when {
        todayStat != null && todayStat.manualMin > 0 -> todayStat.manualMin / 60.0
        todayStat != null && todayStat.onlineSec > 60L -> todayStat.onlineSec / 3600.0
        else -> todayRides.sumOf { it.minutes } / 60.0
    }

    // Separacao dos ganhos por dia da semana (ultimos 30 dias, ordem Seg..Dom)
    val weekdayOrder = listOf(
        Triple(java.util.Calendar.MONDAY, "Seg", "Segundas"),
        Triple(java.util.Calendar.TUESDAY, "Ter", "Terças"),
        Triple(java.util.Calendar.WEDNESDAY, "Qua", "Quartas"),
        Triple(java.util.Calendar.THURSDAY, "Qui", "Quintas"),
        Triple(java.util.Calendar.FRIDAY, "Sex", "Sextas"),
        Triple(java.util.Calendar.SATURDAY, "Sáb", "Sábados"),
        Triple(java.util.Calendar.SUNDAY, "Dom", "Domingos")
    )
    val entriesByDay = entries.filter { !it.recurring && it.status != EarningsStore.STATUS_CANCELLED }
        .groupBy { EarningsStore.dayKey(it.ts) }
    val byWeekday = weekdayOrder.map { (dow, shortLbl, fullLbl) ->
        var daysWorked = 0
        var grossSum = 0.0
        var fuelSum = 0.0
        var expSum = 0.0
        var kmSum = 0.0
        var hoursSum = 0.0
        var ridesSum = 0
        for (i in 0..29) {
            val dCal = (from30Cal.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, i) }
            if (dCal.get(java.util.Calendar.DAY_OF_WEEK) != dow) continue
            val dk = EarningsStore.dayKey(dCal.timeInMillis)
            val de = entriesByDay[dk].orEmpty()
            val ds = dayStatsByKey[dk]
            val rList = de.filter { it.kind == EarningsStore.KIND_RIDE }
            val g = rList.sumOf { it.amount } + de.filter { it.kind == EarningsStore.KIND_INCOME }.sumOf { it.amount }
            val f = rList.sumOf { it.fuelCost }
            val x = de.filter { it.kind == EarningsStore.KIND_EXPENSE }.sumOf { it.amount }
            val h = when {
                ds != null && ds.manualMin > 0 -> ds.manualMin / 60.0
                ds != null && ds.onlineSec > 60L -> ds.onlineSec / 3600.0
                else -> rList.sumOf { it.minutes } / 60.0
            }
            if (g > 0.0 || x > 0.0 || h >= 0.16) {
                daysWorked++
                grossSum += g
                fuelSum += f
                expSum += x
                kmSum += rList.sumOf { it.km + it.pickupKm }
                hoursSum += h
                ridesSum += rList.size
            }
        }
        val netSum = grossSum - fuelSum - expSum
        WeekdayStat(
            dayOfWeek = dow,
            shortLabel = shortLbl,
            fullLabel = fullLbl,
            daysCount = daysWorked,
            netTotal = netSum,
            netAvg = if (daysWorked > 0) netSum / daysWorked else 0.0,
            grossTotal = grossSum,
            fuelTotal = fuelSum,
            expTotal = expSum,
            ridesTotal = ridesSum,
            hourlyAvg = if (hoursSum > 0.05) netSum / hoursSum else 0.0,
            perKmAvg = if (kmSum > 0.1) grossSum / kmSum else 0.0
        )
    }

    val previous = week.dropLast(1).map { it.second }.filter { it > 0.0 }
    return V7Stats(
        netToday = netToday,
        grossToday = grossToday,
        fuelToday = fuelToday,
        expToday = expToday,
        hourlyToday = if (hoursToday > 0.05) netToday / hoursToday else 0.0,
        perKmToday = if (kmToday > 0.1) grossToday / kmToday else 0.0,
        ridesToday = todayRides.size,
        week = week,
        weekTotal = week.sumOf { it.second },
        weekAvg = if (previous.isEmpty()) 0.0 else previous.average(),
        byWeekday = byWeekday
    )
}
