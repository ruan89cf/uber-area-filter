package com.ligeirinho.filtrocorridas.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.adb.AdbPairingReceiver
import com.ligeirinho.filtrocorridas.adb.StandaloneAdbBridge
import com.ligeirinho.filtrocorridas.setup.OemSettingsNavigator
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.setup.SetupChecks.A11y
import com.ligeirinho.filtrocorridas.shizuku.ShizukuTapBridge
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Assistente de configuração para quem nunca mexeu em "modo desenvolvedor".
 *
 * Cada passo mostra o estado REAL agora, o que fazer em poucos passos curtos (com o caminho do
 * fabricante do celular) e um botão que abre exatamente a tela certa. Nada de explicar o funcionamento:
 * só o que a pessoa precisa tocar para resolver.
 * Ao voltar de qualquer tela do Android a lista se atualiza sozinha (a cada 2,5 s enquanto aberta).
 *
 * Depois do pareamento do motor interno, o app ganha WRITE_SECURE_SETTINGS e passa a fazer
 * sozinho o que antes exigia navegar nas Configurações (ligar a Acessibilidade, ligar a
 * Depuração por Wi-Fi depois de reiniciar).
 */
class SetupWizardActivity : AppCompatActivity() {

    private enum class Kind { REQUIRED, RECOMMENDED, OPTIONAL }

    private class Step(
        val key: String,
        val title: String,
        val kind: Kind,
        val done: Boolean,
        val doneText: String,
        val body: (LinearLayout) -> Unit,
        val doneExtra: ((LinearLayout) -> Unit)? = null
    )

    private lateinit var repository: ConfigRepository
    private lateinit var stepsBox: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var txtProgress: TextView
    private lateinit var txtSubtitle: TextView
    private lateinit var btnDone: MaterialButton

    private var last: SetupChecks.Snapshot? = null
    private var renderedOnce = false
    private var refreshing = false
    private var focusUberPending = false
    private var pendingPairAfterNotif = false
    private var notifPermLaunchAtMs = 0L
    private var fgLocPermLaunchAtMs = 0L
    private var bgLocPermLaunchAtMs = 0L
    private val guide = SetupChecks.brandGuide()
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 2500L)
        }
    }

    private val backgroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        if (!ok) {
            val prefs = getPreferences(Context.MODE_PRIVATE)
            val elapsed = System.currentTimeMillis() - bgLocPermLaunchAtMs
            val askedBefore = prefs.getBoolean(PREF_BG_LOC_DENIED_ONCE, false)
            val rationale = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            when {
                rationale -> {
                    prefs.edit { putBoolean(PREF_BG_LOC_DENIED_ONCE, true) }
                    toast("Para confirmar embarques em segundo plano, escolha “Permitir o tempo todo”.")
                }
                askedBefore || elapsed < 400L -> {
                    val hint = "Abra Permissões > Localização > Permitir o tempo todo."
                    toast(hint)
                    SetupChecks.open(this, SetupChecks.appDetailsIntents(this), hint)
                }
                else -> {
                    toast("Localização em segundo plano não liberada.")
                }
            }
        }
        refresh(force = true)
    }

    private val locationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        val background = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        if (fine && !background) {
            askBackgroundLocation()
            return@registerForActivityResult
        }
        if (!fine) {
            val prefs = getPreferences(Context.MODE_PRIVATE)
            val elapsed = System.currentTimeMillis() - fgLocPermLaunchAtMs
            val askedBefore = prefs.getBoolean(PREF_FG_LOC_DENIED_ONCE, false)
            val rationaleFine = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
            val rationaleCoarse = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
            when {
                coarse -> {
                    if (rationaleFine) {
                        prefs.edit { putBoolean(PREF_FG_LOC_DENIED_ONCE, true) }
                        toast("Ative a localização precisa para confirmar ruas na divisa.")
                    } else if (askedBefore || elapsed < 400L) {
                        val hint = "Abra Permissões > Localização > Permitir o tempo todo (com localização precisa)."
                        toast(hint)
                        SetupChecks.open(this, SetupChecks.appDetailsIntents(this), hint)
                    } else {
                        toast("Ative a localização precisa para confirmar ruas na divisa.")
                    }
                }
                rationaleFine || rationaleCoarse -> {
                    prefs.edit { putBoolean(PREF_FG_LOC_DENIED_ONCE, true) }
                    toast("Localização não liberada. Ela ajuda a confirmar embarques e ruas na divisa.")
                }
                askedBefore || elapsed < 400L -> {
                    val hint = "A localização foi bloqueada pelo Android. Abra Permissões > Localização > Permitir o tempo todo."
                    toast(hint)
                    SetupChecks.open(this, SetupChecks.appDetailsIntents(this), hint)
                }
                else -> toast("Localização não liberada.")
            }
        }
        refresh(force = true)
    }

    private val notificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        val resumePair = pendingPairAfterNotif
        pendingPairAfterNotif = false
        if (!ok) {
            val prefs = getPreferences(Context.MODE_PRIVATE)
            val elapsed = System.currentTimeMillis() - notifPermLaunchAtMs
            val askedBefore = prefs.getBoolean(PREF_NOTIF_DENIED_ONCE, false)
            val rationale = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            when {
                rationale -> {
                    prefs.edit { putBoolean(PREF_NOTIF_DENIED_ONCE, true) }
                    toast(
                        if (resumePair) "Libere as notificações para receber o campo do código."
                        else "Notificações não liberadas. Você pode ativar quando quiser."
                    )
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && (askedBefore || elapsed < 400L) -> {
                    val hint = "As notificações foram bloqueadas pelo Android. Ative em Configurações > Notificações."
                    toast(hint)
                    SetupChecks.open(this, SetupChecks.notificationIntents(this), hint)
                }
                else -> toast("Notificações não liberadas.")
            }
        } else if (resumePair) {
            startPairingFlow(last?.wifi ?: StandaloneAdbBridge.isWifiConnected(this))
        }
        refresh(force = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        repository = ConfigRepository(this)
        val mode = if (repository.load().darkThemeEnabled) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup_wizard)

        stepsBox = findViewById(R.id.wizardSteps)
        scroll = findViewById(R.id.wizardScroll)
        progress = findViewById(R.id.progressWizard)
        txtProgress = findViewById(R.id.txtWizardProgress)
        txtSubtitle = findViewById(R.id.txtWizardSubtitle)
        btnDone = findViewById(R.id.btnWizardDone)

        focusUberPending = intent.getBooleanExtra(EXTRA_FOCUS_UBER, false)
        txtSubtitle.text = getString(R.string.config_celular_android, guide.brand, Build.VERSION.RELEASE)

        findViewById<MaterialButton>(R.id.btnWizardBack).setOnClickListener { finish() }
        btnDone.setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(poll)
        handler.post(poll)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(poll)
    }

    private fun refresh(force: Boolean = false) {
        if (refreshing) return
        refreshing = true
        val cfg = repository.load()
        lifecycleScope.launch(Dispatchers.IO) {
            val snap = runCatching { SetupChecks.snapshot(this@SetupWizardActivity, cfg) }.getOrNull()
            withContext(Dispatchers.Main) {
                refreshing = false
                if (snap != null && (force || snap != last)) {
                    last = snap
                    render(snap)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Montagem dos passos
    // ------------------------------------------------------------------

    private fun render(s: SetupChecks.Snapshot) {
        val steps = buildSteps(s)
        stepsBox.removeAllViews()
        stepsBox.addView(appChoiceCard(s))
        var number = 0
        var uberCard: View? = null
        steps.forEach { step ->
            number++
            val card = stepCard(number, step)
            stepsBox.addView(card)
            if (step.key == "uber") uberCard = card
        }
        stepsBox.addView(caption("Notificações, bateria e testar o card são opcionais — quando quiser, ficam em Ajustes › Permissões opcionais.").apply {
            setPadding(dp(6), dp(2), dp(6), dp(8))
        })
        if (!renderedOnce) {
            renderedOnce = true
            UiPolish.animateEntrance((0 until stepsBox.childCount).map { stepsBox.getChildAt(it) })
            UiPolish.attachSpringTouch(btnDone)
        }

        val counted = steps.filter { it.kind != Kind.OPTIONAL }
        val doneCount = counted.count { it.done }
        progress.max = counted.size.coerceAtLeast(1)
        progress.setProgressCompat(doneCount, true)
        txtProgress.text = when {
            s.pendingRequired > 0 -> "$doneCount de ${counted.size} prontos · " +
                if (s.pendingRequired > 1) "faltam ${s.pendingRequired} obrigatórios" else "falta 1 obrigatório"
            doneCount < counted.size -> "$doneCount de ${counted.size} prontos · o filtro já funciona"
            else -> "Tudo pronto ✓"
        }
        btnDone.text = getString(if (s.pendingRequired == 0) R.string.wizard_done_ready else R.string.wizard_done_later)

        if (focusUberPending) {
            focusUberPending = false
            uberCard?.let { target -> scroll.post { scroll.smoothScrollTo(0, (target.top - dp(8)).coerceAtLeast(0)) } }
        }
    }

    private fun appChoiceCard(s: SetupChecks.Snapshot): View {
        val card = MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = color(R.color.fi_outline_variant)
            setCardBackgroundColor(color(R.color.fi_surface_container_low))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(16), dp(16))
        }
        inner.addView(TextView(this).apply {
            text = "Em quais apps você vai rodar?"
            setTextAppearance(R.style.TextAppearance_Filtro_ItemTitle)
            isAccessibilityHeading = true
        })
        inner.addView(caption(
            if (!s.moduleUber) "Só 2 passos rápidos — a configuração da Uber fica escondida. Você pode ligar a Uber depois em Ajustes."
            else "Inclui o passo da Uber (configura uma vez só). Se rodar só na 99 por enquanto, escolha Só 99."
        ))

        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(color(R.color.fi_surface_container_high))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val choices = listOf(
            Triple("Só 99", true, false),
            Triple("99 e Uber", true, true),
            Triple("Só Uber", false, true)
        )
        choices.forEachIndexed { idx, (label, use99, useUber) ->
            val selected = s.module99 == use99 && s.moduleUber == useUber
            val pill = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                minHeight = dp(44)
                textSize = 13.5f
                typeface = UiPolish.Fonts.bold(this@SetupWizardActivity)
                setTextColor(color(if (selected) R.color.fi_on_primary else R.color.fi_on_surface_variant))
                background = if (selected) GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(color(R.color.fi_primary))
                } else null
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(4)
                }
                isSelected = selected
                setOnClickListener {
                    if (!selected) {
                        UiPolish.tick(it)
                        selectApps(use99, useUber)
                    }
                }
            }
            seg.addView(pill)
        }
        inner.addView(seg)
        card.addView(inner)
        return card
    }

    private fun selectApps(use99: Boolean, useUber: Boolean) {
        val current = repository.load()
        repository.save(
            current.copy(
                nineNineModuleEnabled = use99,
                uberModuleEnabled = useUber
            )
        )
        refresh(force = true)
    }

    private fun buildSteps(s: SetupChecks.Snapshot): List<Step> {
        val steps = mutableListOf<Step>()
        val label = getString(R.string.accessibility_service_label)

        // 1. Acessibilidade (obrigatório) ---------------------------------------------
        steps += Step(
            key = "a11y",
            title = "Ligar o leitor de corridas",
            kind = Kind.REQUIRED,
            done = s.a11y == A11y.RUNNING,
            doneText = "Funcionando.",
            body = { box -> if (s.a11y == A11y.ON_NOT_RUNNING) a11yStoppedBody(box, s, label) else a11yOffBody(box, s, label) }
        )

        // 2. Localização (obrigatório) ------------------------------------------------
        steps += Step(
            key = "location",
            title = "Permitir localização",
            kind = Kind.REQUIRED,
            done = s.locationOk,
            doneText = "Liberada.",
            body = { box ->
                box.addView(para("Para confirmar o **embarque** e as **ruas na divisa** da sua área com precisão."))
                box.addView(primary("Permitir localização") { requestLocation() })
                box.addView(caption("Na segunda tela, escolha “Permitir o tempo todo”."))
            }
        )

        // 3. Toque automático na Uber (só aparece quando a Uber está ligada) ----------
        if (s.moduleUber) {
            val ready = s.uberTapReady && !s.lastTapRefused
            steps += Step(
                key = "uber",
                title = "Toque automático na Uber",
                kind = if (s.uberTapRequired) Kind.REQUIRED else Kind.RECOMMENDED,
                done = ready,
                doneText = when {
                    s.daemonAlive -> "Ligado. Pode desligar o Wi-Fi: continua funcionando no 4G/5G."
                    else -> "Ligado pelo Shizuku."
                },
                body = { box -> uberBody(box, s) },
                doneExtra = { box -> uberDoneExtra(box, s) }
            )
        }
        return steps
    }

    private fun a11yStoppedBody(box: LinearLayout, s: SetupChecks.Snapshot, label: String) {
        box.addView(para("O Android **parou o leitor** (acontece depois de atualizar o app)."))
        if (s.writeSecureSettings) {
            box.addView(primary("Religar agora") { restartAccessibility() })
        }
        box.addView(numbered(listOf(
            "Toque em **Abrir Acessibilidade** e entre em **$label**.",
            "**Desligue** a chave e **ligue de novo**.",
            "Se voltar a parar, libere a **bateria** em **Ajustes › Permissões opcionais**."
        )))
        box.addView(caption("Caminho na ${guide.brand}: ${guide.accessibilityPath}."))
        box.addView(
            if (s.writeSecureSettings) secondary("Abrir Acessibilidade") { openAccessibility() }
            else primary("Abrir Acessibilidade") { openAccessibility() }
        )
        if (guide.needsOemBackgroundButton) {
            box.addView(tonal(oemBackgroundButtonLabel()) { openOemBackgroundSettings() })
        }
    }

    private fun a11yOffBody(box: LinearLayout, s: SetupChecks.Snapshot, label: String) {
        box.addView(para("Sem isso, o app **não vê as corridas**."))
        if (s.writeSecureSettings) {
            box.addView(primary("Ligar agora") { enableAccessibility() })
            box.addView(caption("Ou faça à mão:"))
        }
        if (s.restrictedLikely) box.addView(restrictedSettingsNote(highlight = true))
        box.addView(numbered(listOf(
            "Toque em **Abrir Acessibilidade**.",
            "Siga: **${guide.accessibilityPath}** (procure por **$label**).",
            "Ligue a chave e toque em **Permitir**."
        )))
        box.addView(
            if (s.writeSecureSettings) secondary("Abrir Acessibilidade") { openAccessibility() }
            else primary("Abrir Acessibilidade") { openAccessibility() }
        )
        if (guide.needsOemBackgroundButton) {
            box.addView(tonal(oemBackgroundButtonLabel()) { openOemBackgroundSettings() })
        }
        if (!s.restrictedLikely && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !s.writeSecureSettings) {
            box.addView(restrictedSettingsNote(highlight = false))
        }
    }

    private fun uberBody(box: LinearLayout, s: SetupChecks.Snapshot) {
        if (s.daemonAlive && s.lastTapRefused) {
            box.addView(para("O Android **recusou o último toque** na Uber."))
            box.addView(note(guide.tapExtra ?: "Nas Opções do desenvolvedor, ligue a opção de segurança de depuração ou de toques (algumas marcas pedem isso). Depois volte aqui."))
            box.addView(secondary("Abrir Opções do desenvolvedor") {
                SetupChecks.open(this, SetupChecks.developerOptionsIntents(highlightWireless = false), guide.devOptionsPath)
            })
            return
        }

        box.addView(para("Para aceitar e recusar sozinho na Uber, faça esta configuração **uma vez só** (uns 3 minutos)."))

        // a) Modo desenvolvedor
        box.addView(checkRow(s.devOptions, "Modo desenvolvedor ligado"))
        if (!s.devOptions) {
            box.addView(numbered(listOf(
                "Toque em **Abrir Sobre o telefone**.",
                "Toque **7 vezes** em **${guide.buildLabel}** (se pedir, digite a senha).",
                "Apareceu “Você agora é um desenvolvedor”? Volte para cá."
            )))
            box.addView(primary("Abrir Sobre o telefone") {
                SetupChecks.open(this, SetupChecks.aboutPhoneIntents(), guide.aboutPath)
            })
            box.addView(caption("Não abriu? O caminho é: ${guide.aboutPath}."))
        }

        // b) Wi-Fi
        box.addView(checkRow(s.wifi, "Conectado a um Wi-Fi"))
        if (!s.wifi && !s.daemonAlive) {
            box.addView(para("Conecte em qualquer Wi-Fi. Só é preciso agora; depois funciona no 4G/5G."))
            box.addView(secondary("Abrir Wi-Fi") { SetupChecks.open(this, SetupChecks.wifiIntents()) })
        }

        // c) Pareamento
        box.addView(checkRow(s.adbPaired, "Pareado com o celular (uma vez só)"))
        if (s.devOptions && !s.adbPaired) {
            if (!s.notificationsOk) {
                box.addView(note("Ao tocar em **Parear agora**, o app vai pedir permissão de **notificações** — é por elas que você digita o código."))
            }
            box.addView(numbered(listOf(
                "Toque em **Parear agora**. Vão abrir as **Opções do desenvolvedor**.",
                "Ligue a **Depuração por Wi-Fi** (ou “Depuração sem fio”) e toque em **Permitir**.",
                "Toque no nome **Depuração por Wi-Fi** e depois em **Parear dispositivo com código**.",
                "**Sem fechar o código**, puxe a barra de notificações e toque em **Digitar código** no aviso do Ligeirinho."
            )))
            box.addView(primary("Parear agora") { pairNow(s) })
            box.addView(secondary("Digitar o código aqui (tela dividida)") { manualCodeDialog() })
        }

        // d) Motor
        box.addView(checkRow(s.daemonAlive, "Toque automático ligado"))
        if (s.adbPaired && !s.daemonAlive) {
            if (s.writeSecureSettings) {
                box.addView(para("Toque em **Ligar agora** e o app faz o resto" +
                    (if (s.wifi) "." else " (conecte num Wi-Fi antes).")))
                box.addView(primary("Ligar agora") { startEngine(auto = true) })
            } else {
                box.addView(numbered(listOf(
                    "Num Wi-Fi, ligue a **Depuração por Wi-Fi**.",
                    "Volte para cá: o app conecta sozinho em alguns segundos."
                )))
                box.addView(primary("Abrir Depuração por Wi-Fi") { startEngine(auto = false) })
                box.addView(secondary("Conectar agora") { connectNow() })
            }
        }

        guide.tapExtra?.let { box.addView(note(it)) }
        shizukuNote(box, s)
    }

    private fun uberDoneExtra(box: LinearLayout, s: SetupChecks.Snapshot) {
        if (!s.daemonAlive) return
        if (s.writeSecureSettings) {
            val sw = MaterialSwitch(this).apply {
                text = getString(R.string.config_religar_o_motor_sozinho_depois)
                isChecked = SetupChecks.isAutoRestartEnabled(this@SetupWizardActivity)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    SetupChecks.setAutoRestartEnabled(this@SetupWizardActivity, checked)
                }
            }
            box.addView(sw)
        } else {
            box.addView(caption("Quer que ele religue sozinho depois de reiniciar o celular? Libere os atalhos uma vez (num Wi-Fi, com a Depuração por Wi-Fi ligada)."))
            box.addView(secondary("Liberar atalhos") { grantShortcuts() })
        }
    }

    private fun shizukuNote(box: LinearLayout, s: SetupChecks.Snapshot) {
        if (s.shizuku == ShizukuTapBridge.State.NOT_INSTALLED) return
        box.addView(note("Já usa o **Shizuku**? Ele também serve para a Uber. Agora: ${ShizukuTapBridge.statusLabel(this)}."))
        val action = when (s.shizuku) {
            ShizukuTapBridge.State.NO_PERMISSION -> "Autorizar no Shizuku"
            ShizukuTapBridge.State.NOT_RUNNING, ShizukuTapBridge.State.DENIED -> "Abrir o Shizuku"
            else -> null
        } ?: return
        box.addView(secondary(action) {
            if (s.shizuku == ShizukuTapBridge.State.NO_PERMISSION) {
                ShizukuTapBridge.requestPermission()
            } else {
                packageManager.getLaunchIntentForPackage(ShizukuTapBridge.SHIZUKU_PACKAGE)?.let { startActivity(it) }
                if (s.shizuku == ShizukuTapBridge.State.DENIED) {
                    toast("No Shizuku, abra “Apps autorizados” e ligue o Ligeirinho.")
                }
            }
        })
    }

    private fun restrictedSettingsNote(highlight: Boolean): View {
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        inner.addView(para(
            if (highlight) "**Vai aparecer “Configuração restrita”.** Libere uma vez:"
            else "**Apareceu “Configuração restrita”?** Libere uma vez:"
        ))
        inner.addView(numbered(listOf(
            "Tente ligar a chave e toque em **OK** no aviso.",
            "Toque em **Abrir dados do app**.",
            guide.restrictedPath,
            "Volte e ligue a chave."
        )))
        inner.addView(secondary("Abrir dados do app") {
            SetupChecks.open(this, SetupChecks.appDetailsIntents(this), guide.restrictedPath)
        })
        return boxed(inner)
    }

    // ------------------------------------------------------------------
    // Ações
    // ------------------------------------------------------------------

    private fun oemBackgroundButtonLabel(): String =
        if (guide.family == OemSettingsNavigator.OemFamily.XIAOMI_MIUI_HYPEROS) {
            "Inicialização automática e pop-up"
        } else {
            "Permissões da ${guide.brand}"
        }

    private fun openOemBackgroundSettings() {
        SetupChecks.open(this, SetupChecks.oemBackgroundIntents(this), guide.batteryExtra)
    }

    private fun openAccessibility() {
        Disclosures.accessibility(this) {
            SetupChecks.open(this, SetupChecks.accessibilityIntents(this), guide.accessibilityPath)
        }
    }

    private fun enableAccessibility() = Disclosures.accessibility(this) {
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = SetupChecks.enableOwnAccessibilityService(this@SetupWizardActivity)
            delay(1500L)
            withContext(Dispatchers.Main) {
                if (ok && SetupChecks.a11yState(this@SetupWizardActivity) == A11y.RUNNING) {
                    toast("Leitor de corridas ligado.")
                } else if (ok) {
                    toast("Ligado. Se não ficar verde em alguns segundos, toque em Abrir Acessibilidade.")
                } else {
                    toast("Não deu para ligar sozinho. Toque em Abrir Acessibilidade.")
                }
                refresh(force = true)
            }
        }
    }

    private fun restartAccessibility() {
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = SetupChecks.restartOwnAccessibilityService(this@SetupWizardActivity)
            delay(1500L)
            withContext(Dispatchers.Main) {
                toast(if (ok) "Leitor religado." else "Não deu para religar sozinho. Toque em Abrir Acessibilidade.")
                refresh(force = true)
            }
        }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            notifPermLaunchAtMs = System.currentTimeMillis()
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            SetupChecks.open(
                this,
                SetupChecks.notificationIntents(this),
                "Ative as notificações do Ligeirinho em Configurações > Notificações."
            )
        }
    }

    private fun requestLocation() = Disclosures.location(this) {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            fgLocPermLaunchAtMs = System.currentTimeMillis()
            locationLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        } else {
            askBackgroundLocation()
        }
    }

    private fun askBackgroundLocation() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Último passo")
            .setMessage("Na próxima tela, escolha “Permitir o tempo todo”.")
            .setPositiveButton("Abrir") { _, _ ->
                bgLocPermLaunchAtMs = System.currentTimeMillis()
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
            .setNegativeButton("Agora não", null)
            .show()
    }

    private fun pairNow(s: SetupChecks.Snapshot) {
        if (!s.notificationsOk) {
            pendingPairAfterNotif = true
            requestNotifications()
            toast("Libere as notificações para receber o campo do código.")
            return
        }
        startPairingFlow(s.wifi)
    }

    private fun startPairingFlow(wifiConnected: Boolean) {
        if (!wifiConnected) {
            toast("Conecte num Wi-Fi primeiro.")
            SetupChecks.open(this, SetupChecks.wifiIntents())
            return
        }
        StandaloneAdbBridge.startPairingDiscovery(this)
        AdbPairingReceiver.showPairingPromptNotification(this)
        SetupChecks.open(this, SetupChecks.developerOptionsIntents(highlightWireless = true), guide.devOptionsPath)
        toast("Ligue a “Depuração por Wi-Fi”, entre nela e toque em “Parear dispositivo com código”.")
    }

    private fun manualCodeDialog() {
        StandaloneAdbBridge.startPairingDiscovery(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val edtCode = EditText(this).apply {
            hint = "Código de 6 números"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val edtPort = EditText(this).apply {
            hint = "Porta (pode deixar vazio)"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        container.addView(caption("Abra a tela do código em cima (tela dividida) e digite aqui."))
        container.addView(edtCode)
        container.addView(edtPort)
        var submitted = false
        MaterialAlertDialogBuilder(this)
            .setTitle("Digitar o código")
            .setView(container)
            .setPositiveButton("Parear") { _, _ ->
                submitted = true
                val code = edtCode.text.toString().trim()
                val port = edtPort.text.toString().trim().toIntOrNull()
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = StandaloneAdbBridge.pairAndStart(this@SetupWizardActivity, code, port)
                    withContext(Dispatchers.Main) {
                        toast(res.detail)
                        refresh(force = true)
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .setOnDismissListener { if (!submitted) StandaloneAdbBridge.stopPairingDiscovery() }
            .show()
    }

    /** auto = o app liga a Depuração por Wi-Fi sozinho (precisa dos atalhos liberados). */
    private fun startEngine(auto: Boolean) {
        val appCtx = applicationContext
        if (!auto) {
            val ref = java.lang.ref.WeakReference(this)
            StandaloneAdbBridge.startConnectAutoMonitor(appCtx) { res ->
                ref.get()?.let { act ->
                    act.runOnUiThread {
                        if (!act.isFinishing && !act.isDestroyed) {
                            if (res.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED) act.toast(res.detail)
                            act.refresh(force = true)
                        }
                    }
                }
            }
            SetupChecks.open(this, SetupChecks.developerOptionsIntents(highlightWireless = true), guide.devOptionsPath)
            return
        }
        toast("Ligando o toque automático…")
        lifecycleScope.launch(Dispatchers.IO) {
            val enabled = SetupChecks.enableWirelessDebugging(appCtx, restoreAfter = true)
            if (!enabled) {
                withContext(Dispatchers.Main) {
                    toast("Não deu para ligar a Depuração por Wi-Fi sozinho. Ligue à mão e volte aqui.")
                    SetupChecks.open(this@SetupWizardActivity, SetupChecks.developerOptionsIntents(highlightWireless = true), guide.devOptionsPath)
                }
                return@launch
            }
            var res = StandaloneAdbBridge.ConnectResult(StandaloneAdbBridge.ConnectOutcome.FAILED, "")
            for (attempt in 0 until 4) {
                delay(1800L)
                res = StandaloneAdbBridge.connectAndStartDaemon(appCtx)
                if (res.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED ||
                    res.outcome == StandaloneAdbBridge.ConnectOutcome.PAIRING_REQUIRED
                ) break
            }
            if (res.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED) {
                SetupChecks.restoreWirelessDebuggingIfWeEnabled(appCtx)
            }
            withContext(Dispatchers.Main) {
                toast(
                    if (res.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED) "Toque automático ligado."
                    else res.detail.ifBlank { "Não conectou. Se o Android perguntou, toque em Permitir e tente de novo." }
                )
                refresh(force = true)
            }
        }
    }

    private fun connectNow() {
        lifecycleScope.launch(Dispatchers.IO) {
            val res = StandaloneAdbBridge.connectAndStartDaemon(applicationContext)
            withContext(Dispatchers.Main) {
                toast(res.detail)
                refresh(force = true)
            }
        }
    }

    private fun grantShortcuts() {
        lifecycleScope.launch(Dispatchers.IO) {
            val res = StandaloneAdbBridge.grantSetupPermissions(applicationContext)
            withContext(Dispatchers.Main) {
                toast(res.detail)
                if (res.outcome == StandaloneAdbBridge.ConnectOutcome.WIFI_DEBUG_OFF) {
                    SetupChecks.open(this@SetupWizardActivity, SetupChecks.developerOptionsIntents(highlightWireless = true), guide.devOptionsPath)
                }
                refresh(force = true)
            }
        }
    }

    // ------------------------------------------------------------------
    // Peças visuais
    // ------------------------------------------------------------------

    private fun stepCard(number: Int, step: Step): View {
        val card = MaterialCardView(this).apply {
            radius = dp(18).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = color(R.color.fi_outline_variant)
            setCardBackgroundColor(color(if (step.done) R.color.fi_surface_container else R.color.fi_surface_container_low))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(16), dp(16))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(this).apply {
            text = if (step.done) "✓" else number.toString()
            gravity = Gravity.CENTER
            textSize = 14f
            typeface = UiPolish.Fonts.bold(this@SetupWizardActivity)
            setTextColor(color(if (step.done) R.color.st_ok else R.color.fi_on_secondary_container))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color(if (step.done) R.color.st_ok_container else R.color.fi_secondary_container))
            }
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(12) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val title = TextView(this).apply {
            text = step.title
            setTextAppearance(R.style.TextAppearance_Filtro_ItemTitle)
            isAccessibilityHeading = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tag = TextView(this).apply {
            text = when {
                step.done -> "Pronto"
                step.kind == Kind.REQUIRED -> "Obrigatório"
                step.kind == Kind.RECOMMENDED -> "Recomendado"
                else -> "Opcional"
            }
            textSize = 12.5f
            typeface = UiPolish.Fonts.bold(this@SetupWizardActivity)
            val (fg, bg) = when {
                step.done -> R.color.st_ok to R.color.st_ok_container
                step.kind == Kind.REQUIRED -> R.color.st_bad to R.color.st_bad_container
                step.kind == Kind.RECOMMENDED -> R.color.st_warn to R.color.st_warn_container
                else -> R.color.fi_on_surface_variant to R.color.fi_surface_container_high
            }
            setTextColor(color(fg))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(color(bg))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        header.addView(badge)
        header.addView(title)
        header.addView(tag)
        inner.addView(header)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(44), dp(8), 0, 0)
        }
        if (step.done) {
            content.addView(caption(step.doneText))
            step.doneExtra?.invoke(content)
        } else {
            step.body(content)
        }
        inner.addView(content)
        card.addView(inner)
        return card
    }

    private fun para(text: String): TextView = TextView(this).apply {
        this.text = rich(text)
        setTextAppearance(R.style.TextAppearance_Filtro_Body)
        typeface = UiPolish.Fonts.medium(this@SetupWizardActivity)
        setTextColor(color(R.color.fi_on_surface))
        setLineSpacing(dp(3).toFloat(), 1f)
        setPadding(0, dp(2), 0, dp(8))
    }

    private fun caption(text: String): TextView = TextView(this).apply {
        this.text = rich(text)
        setTextAppearance(R.style.TextAppearance_Filtro_Caption)
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(0, dp(2), 0, dp(4))
    }

    /** Passos numerados com recuo (o número fica na margem, o texto alinha embaixo dele). */
    private fun numbered(items: List<String>): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, dp(6))
        }
        items.forEachIndexed { i, item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(3), 0, dp(3))
            }
            row.addView(TextView(this).apply {
                text = getString(R.string.config_passo_numero, i + 1)
                setTextAppearance(R.style.TextAppearance_Filtro_Body)
                setTextColor(color(R.color.fi_primary))
                typeface = UiPolish.Fonts.bold(this@SetupWizardActivity)
                layoutParams = LinearLayout.LayoutParams(dp(24), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            row.addView(TextView(this).apply {
                text = rich(item)
                setTextAppearance(R.style.TextAppearance_Filtro_Body)
                typeface = UiPolish.Fonts.medium(this@SetupWizardActivity)
                setTextColor(color(R.color.fi_on_surface))
                setLineSpacing(dp(3).toFloat(), 1f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            col.addView(row)
        }
        return col
    }

    private fun checkRow(ok: Boolean, text: String): TextView = TextView(this).apply {
        val sb = SpannableStringBuilder()
        sb.append(if (ok) "✓  " else "○  ")
        sb.setSpan(ForegroundColorSpan(color(if (ok) R.color.fi_primary else R.color.fi_on_surface_variant)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(text)
        this.text = sb
        setTextAppearance(R.style.TextAppearance_Filtro_Body)
        setTextColor(color(if (ok) R.color.fi_on_surface_variant else R.color.fi_on_surface))
        typeface = UiPolish.Fonts.bold(this@SetupWizardActivity)
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun note(text: String): View = boxed(para(text))

    private fun boxed(child: View): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(color(R.color.fi_surface_container_high))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4); bottomMargin = dp(8) }
            addView(child)
        }
    }

    private fun primary(text: String, onClick: () -> Unit): MaterialButton = MaterialButton(this).apply {
        this.text = text
        minHeight = dp(50)
        layoutParams = buttonParams()
        UiPolish.attachSpringTouch(this)
        setOnClickListener {
            UiPolish.tick(it)
            onClick()
        }
    }

    private fun tonal(text: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            this.text = text
            minHeight = dp(50)
            layoutParams = buttonParams()
            UiPolish.attachSpringTouch(this)
            setOnClickListener {
                UiPolish.tick(it)
                onClick()
            }
        }

    private fun secondary(text: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text
            minHeight = dp(50)
            layoutParams = buttonParams()
            UiPolish.attachSpringTouch(this)
            setOnClickListener {
                UiPolish.tick(it)
                onClick()
            }
        }

    private fun buttonParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(4); bottomMargin = dp(4) }

    /** "**negrito**" vira negrito; o resto fica como está. */
    private fun rich(text: String): CharSequence {
        val sb = SpannableStringBuilder()
        val parts = text.split("**")
        parts.forEachIndexed { i, part ->
            val start = sb.length
            sb.append(part)
            if (i % 2 == 1 && part.isNotEmpty()) {
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun color(res: Int): Int = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_FOCUS_UBER = "extra_focus_uber"
        private const val PREF_NOTIF_DENIED_ONCE = "wizard_notif_denied_once_v1"
        private const val PREF_FG_LOC_DENIED_ONCE = "wizard_fg_loc_denied_once_v1"
        private const val PREF_BG_LOC_DENIED_ONCE = "wizard_bg_loc_denied_once_v1"

        fun open(context: Context, focusUber: Boolean = false) {
            context.startActivity(
                Intent(context, SetupWizardActivity::class.java).putExtra(EXTRA_FOCUS_UBER, focusUber)
            )
        }
    }
}
