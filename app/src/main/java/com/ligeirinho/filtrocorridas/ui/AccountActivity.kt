package com.ligeirinho.filtrocorridas.ui

import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.lifecycle.lifecycleScope
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ligeirinho.filtrocorridas.BuildConfig
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.account.AccountState
import com.ligeirinho.filtrocorridas.account.AccountStore
import com.ligeirinho.filtrocorridas.account.PlanPaymentGateway
import com.ligeirinho.filtrocorridas.analytics.AppAnalytics
import com.ligeirinho.filtrocorridas.account.PlanProducts
import com.ligeirinho.filtrocorridas.account.PlayInAppUpdater
import com.ligeirinho.filtrocorridas.account.PlayPrice
import com.ligeirinho.filtrocorridas.account.ReferralInstallBridge
import com.ligeirinho.filtrocorridas.account.ReferralPrefs
import com.ligeirinho.filtrocorridas.account.ServerConfig
import com.ligeirinho.filtrocorridas.account.SyncManager
import com.ligeirinho.filtrocorridas.account.UpdateManager
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.ui.AccountUi.Kind
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import android.util.Log
import android.provider.Settings
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import androidx.core.net.toUri

/**
 * Conta Cockpit Turbo: login com banner animado de rotas GPS, criacao de conta com
 * cartao de motorista que atualiza em tempo real + medidor de senha + pilulas de genero,
 * verificacao com 6 caixas OTP iluminadas, passe VIP metalico 3D com shimmer dos 7 dias gratis,
 * dashboard de perfil com sparkline real de ganhos e transicoes direcionais suaves entre telas.
 */
class AccountActivity : AppCompatActivity() {

    companion object {
        const val SCREEN_LOGIN = "login"
        const val SCREEN_PLANS = "plans"
        const val SCREEN_UPDATE = "update"
        const val PRIVACY_URL = com.ligeirinho.filtrocorridas.account.ServerConfig.API + "/privacidade"
        const val SCREEN_REGISTER = "register"
        const val SCREEN_TRIAL_WELCOME = "trial_welcome"
        const val EXTRA_PREVIEW = "preview"

        fun open(context: Context, locked: Boolean, screen: String? = null) {
            context.startActivity(
                Intent(context, AccountActivity::class.java)
                    .putExtra("locked", locked)
                    .putExtra("screen", screen)
                    .addFlags(if (locked) Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK else 0)
            )
        }

        fun openPreview(context: Context, screen: String) {
            context.startActivity(
                Intent(context, AccountActivity::class.java)
                    .putExtra("locked", false)
                    .putExtra("screen", screen)
                    .putExtra(EXTRA_PREVIEW, true)
            )
        }
    }

    private enum class Screen { LOGIN, REGISTER, VERIFY, FORGOT, RESET, CODE, PROFILE, TRIAL_WELCOME, ACCOUNT, PLANS, UPDATE }

    private lateinit var ui: AccountUi
    private lateinit var scroller: ScrollView
    private lateinit var root: LinearLayout
    private lateinit var busyOverlay: android.widget.FrameLayout
    private var paymentGateway: PlanPaymentGateway? = null
    private var busy = false
    private var screen = Screen.LOGIN
    private val history = ArrayDeque<Screen>()

    private var pendingEmail = ""
    private var pendingEmailSent = true
    private var draft = Draft()
    private var downloading = false
    private var previewMode = false
    private var playPrices: Map<String, PlayPrice> = emptyMap()
    private var displayedTrialDays = 7
    private var onTrialDaysUpdated: ((Int) -> Unit)? = null

    private data class Draft(
        var firstName: String = "", var lastName: String = "", var birthDate: String = "", var gender: String = "",
        var email: String = "", var refCode: String = ""
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        val mode = if (ConfigRepository(this).load().darkThemeEnabled) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_NO
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
        super.onCreate(savedInstanceState)
        ReferralInstallBridge.captureOnceAsync(applicationContext)
        // Voltar (botao e gesto): o Android 16+ nao chama mais onBackPressed(), so este callback
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })
        previewMode = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        if (!previewMode && !AccountGate.hasSession(this) && !OnboardingActivity.seen(this)) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        ui = AccountUi(this)
        root = ui.column().apply { setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(28)) }
        scroller = ScrollView(this).apply {
            setBackgroundColor(ui.pageBg)
            fitsSystemWindows = true
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_ALWAYS
            addView(root)
        }
        busyOverlay = android.widget.FrameLayout(this).apply {
            setBackgroundColor(0x66000000)
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            val pill = LinearLayout(this@AccountActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(20), ui.dp(14), ui.dp(22), ui.dp(14))
                background = GradientDrawable().apply {
                    cornerRadius = ui.dp(16).toFloat()
                    setColor(ui.cardBg)
                }
                elevation = ui.dp(8).toFloat()
                addView(android.widget.ProgressBar(this@AccountActivity).apply {
                    isIndeterminate = true
                    layoutParams = LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)).apply { marginEnd = ui.dp(12) }
                })
                addView(ui.text("Aguarde…", 14.5f, ui.fg, bold = true))
            }
            addView(pill, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ))
        }
        val container = android.widget.FrameLayout(this).apply {
            addView(scroller, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            ))
            addView(busyOverlay, android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        setContentView(container)
        paymentGateway = PlanPaymentGateway(this, lifecycleScope, ::toast) {
            if (!downloading) {
                if (intent.getBooleanExtra("locked", false) && AccountGate.isLicensed(this)) {
                    openMain()
                } else {
                    render(direction = 0, preserveScroll = true, animate = false)
                }
            }
        }
        if (savedInstanceState != null) {
            pendingEmail = savedInstanceState.getString("acc_pending_email", "")
            pendingEmailSent = savedInstanceState.getBoolean("acc_pending_sent", true)
            draft = Draft(
                firstName = savedInstanceState.getString("acc_draft_first", ""),
                lastName = savedInstanceState.getString("acc_draft_last", ""),
                birthDate = savedInstanceState.getString("acc_draft_birth", ""),
                gender = savedInstanceState.getString("acc_draft_gender", ""),
                email = savedInstanceState.getString("acc_draft_email", ""),
                refCode = savedInstanceState.getString("acc_draft_ref", "")
            )
            history.clear()
            savedInstanceState.getStringArrayList("acc_history")?.forEach { name ->
                runCatching { Screen.valueOf(name) }.getOrNull()?.let { history.addLast(it) }
            }
            screen = savedInstanceState.getString("acc_screen")
                ?.let { runCatching { Screen.valueOf(it) }.getOrNull() }
                ?: startScreen()
        } else {
            screen = startScreen()
        }
        render(direction = 0)
        lifecycleScope.launch {
            val fresh = AccountGate.fetchPublicTrialDays(this@AccountActivity)
            if (fresh != displayedTrialDays) {
                displayedTrialDays = fresh
                onTrialDaysUpdated?.invoke(fresh)
            }
        }
        if (!previewMode) {
            lifecycleScope.launch {
                val p = suspendRunCatching { paymentGateway?.queryFormattedPrices() }.getOrNull().orEmpty()
                if (p.isNotEmpty()) {
                    playPrices = p
                    if (screen == Screen.PLANS || screen == Screen.TRIAL_WELCOME) render(direction = 0)
                }
            }
        }
    }

    private fun startScreen(): Screen {
        val req = intent.getStringExtra("screen")
        if (previewMode) {
            return when (req) {
                SCREEN_REGISTER -> Screen.REGISTER
                SCREEN_TRIAL_WELCOME -> Screen.TRIAL_WELCOME
                SCREEN_PLANS -> Screen.PLANS
                else -> Screen.LOGIN
            }
        }
        val st = AccountGate.state(this)
        if (st?.mustUpdate == true) return Screen.UPDATE
        if (!AccountGate.hasSession(this)) {
            return if (req == SCREEN_REGISTER) { history.addLast(Screen.LOGIN); Screen.REGISTER } else Screen.LOGIN
        }
        if (st != null && !st.profileComplete) return Screen.PROFILE
        return when (req) {
            SCREEN_TRIAL_WELCOME -> Screen.TRIAL_WELCOME
            SCREEN_PLANS -> Screen.PLANS
            SCREEN_REGISTER -> Screen.REGISTER
            SCREEN_UPDATE -> Screen.UPDATE
            else -> Screen.ACCOUNT
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("acc_screen", screen.name)
        outState.putStringArrayList("acc_history", ArrayList(history.map { it.name }))
        outState.putString("acc_pending_email", pendingEmail)
        outState.putBoolean("acc_pending_sent", pendingEmailSent)
        outState.putString("acc_draft_first", draft.firstName)
        outState.putString("acc_draft_last", draft.lastName)
        outState.putString("acc_draft_birth", draft.birthDate)
        outState.putString("acc_draft_gender", draft.gender)
        outState.putString("acc_draft_email", draft.email)
        outState.putString("acc_draft_ref", draft.refCode)
    }

    override fun onResume() {
        super.onResume()
        if (previewMode || downloading) return
        PlayInAppUpdater.resumeIfInProgress(this)
        if (AccountGate.hasSession(this)) {
            paymentGateway?.syncExistingPurchases()
        }
        if (AccountGate.hasSession(this) && screen in setOf(Screen.ACCOUNT, Screen.PLANS, Screen.UPDATE, Screen.TRIAL_WELCOME)) {
            lifecycleScope.launch {
                AccountGate.refresh(this@AccountActivity)
                if (downloading) return@launch
                val st = AccountGate.state(this@AccountActivity)
                if (st?.mustUpdate == true) {
                    screen = Screen.UPDATE
                    render(direction = 0)
                    return@launch
                }
                if (!AccountGate.hasSession(this@AccountActivity)) {
                    screen = Screen.LOGIN
                    render(direction = 0)
                    return@launch
                }
                if (st != null && !st.profileComplete) {
                    screen = Screen.PROFILE
                    render(direction = 0)
                    return@launch
                }
                // Se entrou travado porque a licenca de 6 h venceu, volta direto para o app assim que renovar
                if (screen == Screen.ACCOUNT && intent.getBooleanExtra("locked", false) && AccountGate.isLicensed(this@AccountActivity)) {
                    openMain()
                    return@launch
                }
                render(direction = 0, preserveScroll = true, animate = false)
            }
        }
    }

    override fun onDestroy() {
        paymentGateway?.close()
        super.onDestroy()
    }

    private fun handleBack() {
        if (history.isNotEmpty()) {
            screen = history.removeLast()
            render(direction = -1)
            return
        }
        if (previewMode) {
            finish()
            return
        }
        if (!AccountGate.isLicensed(this) || AccountGate.state(this)?.mustUpdate == true) finishAffinity() else finish()
    }

    private fun go(next: Screen) {
        history.addLast(screen)
        screen = next
        render(direction = 1)
    }

    private fun reset(to: Screen) {
        history.clear()
        screen = to
        render(direction = 1)
    }

    // ------------------------------------------------------------------ render + transicao coreografada
    private fun render(direction: Int = 0, preserveScroll: Boolean = false, animate: Boolean = true) {
        val prevScrollY = if (preserveScroll) scroller.scrollY else 0
        onTrialDaysUpdated = null
        root.removeAllViews()
        if (!preserveScroll) scroller.scrollTo(0, 0)
        // "Meu perfil" (V7) tem as proprias margens; as outras telas da conta seguem com 20dp
        if (screen == Screen.ACCOUNT) root.setPadding(0, 0, 0, 0)
        else root.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(28))

        if (previewMode) {
            val previewChip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = ui.dp(12).toFloat()
                    setColor(ui.blueBg)
                    setStroke(ui.dp(1), ColorUtils.setAlphaComponent(ui.blue, 80))
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ui.dp(14)
                }
                addView(ImageView(this@AccountActivity).apply {
                    setImageResource(R.drawable.ic_eye)
                    imageTintList = ColorStateList.valueOf(ui.blue)
                    layoutParams = LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)).apply { marginEnd = ui.dp(8) }
                })
                addView(TextView(this@AccountActivity).apply {
                    text = getString(R.string.conta_modo_previa_testando_fluxo_de)
                    textSize = 11.5f
                    typeface = ui.fontBold
                    setTextColor(ui.blue)
                })
            }
            root.addView(previewChip)
        }

        when (screen) {
            Screen.LOGIN -> renderLogin()
            Screen.REGISTER -> renderRegister()
            Screen.VERIFY -> renderVerify()
            Screen.FORGOT -> renderForgot()
            Screen.RESET -> renderReset()
            Screen.CODE -> renderCode()
            Screen.PROFILE -> renderProfile()
            Screen.TRIAL_WELCOME -> renderTrialWelcome()
            Screen.ACCOUNT -> renderAccount()
            Screen.PLANS -> renderPlans()
            Screen.UPDATE -> renderUpdate(mandatory = AccountGate.state(this)?.mustUpdate == true)
        }
        if (screen != Screen.ACCOUNT) {
            root.addView(ui.text("Ligeirinho v${BuildConfig.VERSION_NAME}", 11f, ui.muted, center = true).apply {
                setPadding(0, ui.dp(22), 0, 0)
            })
        }

        if (preserveScroll && prevScrollY > 0) {
            scroller.post { scroller.scrollTo(0, prevScrollY) }
        }
        // Transicao direcional fluida com cascata nos elementos da nova tela
        if (animate) {
            val children = (0 until root.childCount).map { root.getChildAt(it) }
            UiPolish.animateDirectionalEntrance(children, direction)
        }
    }

    // ------------------------------------------------------------------ LOGIN
    private fun renderLogin() {
        root.addView(ui.brandHeader(
            if (BuildConfig.IS_PLAY) "Filtro de ofertas de corrida" else "Filtro de corridas para 99 e Uber"
        ))

        if (!previewMode) {
            AccountGate.state(this)?.message?.takeIf { it.isNotBlank() }?.let {
                root.addView(ui.text(it, 13.5f, ui.red, bold = true, center = true).apply { setPadding(0, ui.dp(8), 0, ui.dp(2)) })
            }
        }

        val email = ui.input("E-mail", Kind.EMAIL, draft.email)
        val pass = ui.input("Senha", Kind.PASSWORD)
        root.addView(email)
        root.addView(pass)

        root.addView(ui.button("Entrar") {
            if (previewMode) {
                go(Screen.TRIAL_WELCOME)
                return@button
            }
            val e = email.text.toString().trim()
            val p = pass.text.toString()
            if (e.isEmpty() || p.isEmpty()) return@button toast("Digite e-mail e senha")
            draft.email = e
            act({ AccountGate.loginWithPassword(this, e, p) }) { r ->
                if (r.code == "EMAIL_NOT_VERIFIED") {
                    pendingEmail = r.email.ifBlank { e }
                    pendingEmailSent = r.emailSent
                    go(Screen.VERIFY)
                    true
                } else false
            }
        })

        root.addView(ui.link("Esqueci minha senha") { draft.email = email.text.toString().trim(); go(Screen.FORGOT) })
        root.addView(ui.orDivider())

        if (ServerConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
            root.addView(ui.googleButton { googleLogin() })
        }
        val trialDays = AccountGate.trialDays(this)
        displayedTrialDays = trialDays
        val registerBtn = ui.button("Criar conta (${AccountGate.trialDaysFreeLabel(trialDays)})", outline = true) {
            draft.email = email.text.toString().trim()
            go(Screen.REGISTER)
        }
        onTrialDaysUpdated = { d -> registerBtn.text = "Criar conta (${AccountGate.trialDaysFreeLabel(d)})" }
        root.addView(registerBtn)
        root.addView(ui.link("Tenho um código de acesso") { go(Screen.CODE) })
    }

    // ------------------------------------------------------------------ CAMPOS DO PERFIL COM FEEDBACK AO VIVO
    private inner class ProfileFields(initial: Draft, private val onChange: () -> Unit = {}) {
        val first: AccountUi.Field = ui.input("Nome", Kind.NAME, initial.firstName)
        val last: AccountUi.Field = ui.input("Sobrenome", Kind.NAME, initial.lastName)
        var birth = initial.birthDate
        var selectedGender = initial.gender
        private val genders = listOf(
            "masculino" to "Masculino",
            "feminino" to "Feminino",
            "outro" to "Outro",
            "nao_informar" to "Não informar"
        )
        private var dateRow: LinearLayout? = null

        init {
            val watcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = onChange()
            }
            first.edit.addTextChangedListener(watcher)
            last.edit.addTextChangedListener(watcher)
        }

        private fun birthLabel(): String {
            if (birth.isBlank()) return "Data de nascimento"
            val parts = birth.split("-")
            return if (parts.size == 3) "Nascimento: ${parts[2]}/${parts[1]}/${parts[0]}" else "Data de nascimento"
        }

        private fun pickBirth() {
            // Esconde o teclado antes de abrir o seletor para nao cobrir a data nem interceptar o botao Voltar
            currentFocus?.let { focused ->
                focused.clearFocus()
                val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.hideSoftInputFromWindow(focused.windowToken, 0)
            }
            val c = Calendar.getInstance()
            val parts = birth.split("-").mapNotNull { it.toIntOrNull() }
            val (y, m, d) = if (parts.size == 3) Triple(parts[0], parts[1] - 1, parts[2]) else Triple(c.get(Calendar.YEAR) - 30, 0, 1)
            val view = layoutInflater.inflate(R.layout.dialog_birth_date_picker, null)
            val picker = view.findViewById<android.widget.DatePicker>(R.id.birthDatePicker).apply {
                maxDate = System.currentTimeMillis()
                init(y, m, d, null)
            }
            val dialog = MaterialAlertDialogBuilder(this@AccountActivity)
                .setTitle("Data de nascimento")
                .setView(view)
                .setPositiveButton("Confirmar") { _, _ ->
                    birth = "%04d-%02d-%02d".format(picker.year, picker.month + 1, picker.dayOfMonth)
                    dateRow?.let { row ->
                        row.findViewWithTag<TextView>("date_label")?.apply {
                            text = birthLabel()
                            typeface = ui.fontSemiBold
                            setTextColor(ui.fg)
                        }
                        (row.background as? GradientDrawable)?.setStroke(ui.dp(1), ui.green)
                        (row.getChildAt(0) as? ImageView)?.imageTintList = ColorStateList.valueOf(ui.green)
                    }
                    onChange()
                }
                .setNegativeButton("Cancelar", null)
                .create()
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            dialog.show()
        }

        fun addTo(parent: LinearLayout) {
            // Nome e Sobrenome lado a lado (layout limpo estilo Fintech)
            val nameRow = LinearLayout(this@AccountActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            first.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                topMargin = ui.dp(6); marginEnd = ui.dp(5)
            }
            last.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                topMargin = ui.dp(6); marginStart = ui.dp(5)
            }
            nameRow.addView(first)
            nameRow.addView(last)
            parent.addView(nameRow)

            val dr = ui.datePickerRow(birthLabel(), birth.isNotBlank()) { pickBirth() }
            dateRow = dr
            parent.addView(dr)

            parent.addView(ui.text("Gênero", 12.5f, ui.muted, bold = true).apply { setPadding(ui.dp(2), ui.dp(14), 0, ui.dp(2)) })
            parent.addView(ui.genderPillSelector(genders, selectedGender) { key ->
                selectedGender = key
                onChange()
            })
        }

        fun filledCount(): Int {
            var n = 0
            if (!first.text.isNullOrBlank()) n++
            if (!last.text.isNullOrBlank()) n++
            if (birth.isNotBlank()) n++
            if (selectedGender.isNotBlank()) n++
            return n
        }

        fun read(): AccountGate.Profile? {
            val p = AccountGate.Profile(first.text.toString().trim(), last.text.toString().trim(), birth, selectedGender)
            val err = when {
                p.firstName.isEmpty() -> "Digite seu nome"
                p.lastName.isEmpty() -> "Digite seu sobrenome"
                p.birthDate.isEmpty() -> "Escolha a data de nascimento"
                p.gender.isEmpty() -> "Escolha o gênero"
                else -> null
            }
            if (err != null) { toast(err); return null }
            draft = draft.copy(firstName = p.firstName, lastName = p.lastName, birthDate = p.birthDate, gender = p.gender)
            return p
        }
    }

    // ------------------------------------------------------------------ CRIAR CONTA
    private fun renderRegister() {
        val trialDays = AccountGate.trialDays(this)
        displayedTrialDays = trialDays
        val topBar = ui.topBackBar("Criar conta", AccountGate.trialDaysFreeLabel(trialDays)) { handleBack() }
        root.addView(topBar)

        root.addView(ui.title("Criar conta"))
        val subtitle = ui.text("Use o app completo por ${AccountGate.trialDaysLabel(trialDays)} sem pagar nada.", 14.5f, ui.muted)
        root.addView(subtitle)
        onTrialDaysUpdated = { d ->
            topBar.findViewWithTag<TextView>("top_right_pill")?.text = AccountGate.trialDaysFreeLabel(d)
            subtitle.text = "Use o app completo por ${AccountGate.trialDaysLabel(d)} sem pagar nada."
        }

        val prefilledRef = ReferralPrefs.pendingCode(this).orEmpty()
        val initialRef = draft.refCode.ifBlank { prefilledRef }
        val refInput = ui.input("Código de indicação (opcional)", Kind.CODE, initialRef)

        if (ServerConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
            root.addView(ui.googleButton {
                val typed = refInput.text?.toString().orEmpty().trim()
                draft.refCode = typed
                val src = if (typed.isNotEmpty() && !typed.equals(prefilledRef, ignoreCase = true)) {
                    "manual"
                } else {
                    ReferralPrefs.pendingSource(this)
                }
                googleLogin(refCode = typed.ifBlank { null }, refSource = src)
            })
            root.addView(ui.orDivider("ou crie com e-mail e senha"))
        }

        val email = ui.input("E-mail", Kind.EMAIL, draft.email)
        val pass = ui.input("Senha (8 ou mais caracteres)", Kind.PASSWORD)
        val pass2 = ui.input("Repita a senha", Kind.PASSWORD)
        val (strengthView, updateStrength) = ui.passwordStrengthMeter()

        val fields = ProfileFields(draft)
        pass.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateStrength(s?.toString().orEmpty())
        })

        val profileCard = ui.plainCard()
        profileCard.addView(ui.text("Seus dados", 15f, ui.fg, bold = true))
        fields.addTo(profileCard)
        root.addView(profileCard)

        val accessCard = ui.plainCard()
        accessCard.addView(ui.text("Acesso", 15f, ui.fg, bold = true))
        accessCard.addView(email)
        accessCard.addView(pass)
        accessCard.addView(strengthView)
        accessCard.addView(pass2)
        accessCard.addView(refInput)
        accessCard.addView(ui.text("Recebeu código de um amigo? Ganhe +3 dias extras no teste grátis.", 12f, ui.muted).apply {
            setPadding(ui.dp(2), ui.dp(4), 0, 0)
        })
        root.addView(accessCard)

        root.addView(ui.button("Criar conta") {
            if (previewMode) {
                go(Screen.TRIAL_WELCOME)
                return@button
            }
            val profile = fields.read() ?: return@button
            val e = email.text.toString().trim()
            val p = pass.text.toString()
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(e).matches()) return@button toast("E-mail inválido")
            if (p.length < 8) return@button toast("A senha precisa ter 8 caracteres ou mais")
            if (p != pass2.text.toString()) return@button toast("As senhas não são iguais")
            val typedRef = refInput.text?.toString().orEmpty().trim()
            draft.email = e
            draft.refCode = typedRef
            val refSrc = if (typedRef.isNotEmpty() && !typedRef.equals(prefilledRef, ignoreCase = true)) {
                "manual"
            } else {
                ReferralPrefs.pendingSource(this)
            }
            act({ AccountGate.register(this, e, p, profile, refCode = typedRef.ifBlank { null }, refSource = refSrc) }) { r ->
                if (r.ok && r.needVerify) {
                    pendingEmail = r.email.ifBlank { e }
                    pendingEmailSent = r.emailSent
                    go(Screen.VERIFY)
                    true
                } else {
                    false
                }
            }
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(14)
        })
        root.addView(ui.link("Já tenho conta") { handleBack() })
    }

    // ------------------------------------------------------------------ CONFIRMAR E-MAIL
    private fun renderVerify() {
        root.addView(ui.topBackBar("Verificação") { handleBack() })

        root.addView(ui.title("Confirme seu e-mail"))
        root.addView(ui.text("Mandamos um código de 6 números para $pendingEmail.", 14.5f, ui.muted))
        if (!pendingEmailSent) {
            root.addView(ui.text("Confira a caixa de spam ou peça o código ao suporte.", 12.5f, ui.muted).apply {
                setPadding(0, ui.dp(6), 0, 0)
            })
        }

        val otp = OtpPinBoxesView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ui.dp(22)
                bottomMargin = ui.dp(10)
            }
        }
        root.addView(otp)
        otp.post { otp.focusInput() }

        root.addView(ui.button("Confirmar") {
            val c = otp.code
            if (c.length != 6) return@button toast("Digite os 6 números do código")
            act({ AccountGate.verifyEmail(this, pendingEmail, c) }) { false }
        })
        root.addView(ui.link("Reenviar código") {
            act({ AccountGate.resendCode(this, pendingEmail, reset = false) }) { r ->
                if (r.ok) toast("Código reenviado")
                r.ok
            }
        })
    }

    // ------------------------------------------------------------------ BOAS-VINDAS TESTE GRATIS
    private fun renderTrialWelcome() {
        val st = AccountGate.state(this)
        val publicDays = AccountGate.trialDays(this)
        displayedTrialDays = publicDays
        val days = if (previewMode || st?.status != "trial") publicDays.toLong() else AccountUi.daysLeft(st.until).coerceAtLeast(1L)
        val untilDate = if (!previewMode && st?.status == "trial" && st.until != null) {
            AccountUi.date(st.until)
        } else {
            AccountUi.date(System.currentTimeMillis() + days * 86_400_000L)
        }
        val monthlyTxt = playPrices[PlanProducts.PRODUCT_MONTHLY]?.formatted ?: AccountUi.money(st?.priceMonthly ?: 14.9)
        val proTxt = playPrices[PlanProducts.PRODUCT_PRO]?.formatted ?: AccountUi.money(st?.priceProMonthly ?: 29.9)
        val firstName = if (previewMode) "Motorista" else st?.firstName.orEmpty()

        root.addView(ui.title(if (firstName.isNotBlank()) "Olá, $firstName" else "Conta criada"))
        val welcomeSub = ui.text(
            "Seu teste grátis começou. Você pode usar tudo por ${AccountGate.trialDaysLabel(days.toInt())}, até $untilDate.",
            14.5f,
            ui.muted
        )
        root.addView(welcomeSub)
        if (previewMode || st?.status != "trial") {
            onTrialDaysUpdated = { d ->
                val newUntil = AccountUi.date(System.currentTimeMillis() + d.toLong() * 86_400_000L)
                welcomeSub.text = "Seu teste grátis começou. Você pode usar tudo por ${AccountGate.trialDaysLabel(d)}, até $newUntil."
            }
        }

        root.addView(ui.plainCard(
            ui.text("O que vem no app", 15f, ui.fg, bold = true),
            ui.featureRow(
                R.drawable.ic_tune, 0, 0,
                "Filtro das ofertas",
                if (BuildConfig.IS_PLAY) "Valor, distância e nota, nos apps de corrida que você escolher"
                else "Valor, distância e nota, na 99 e na Uber"
            ),
            ui.featureRow(R.drawable.ic_map, 0, 0, "Áreas no mapa", "Onde você aceita corrida e onde quer evitar"),
            ui.featureRow(R.drawable.ic_route, 0, 0, "Rota e trânsito", "Conferidos antes do aceite automático"),
            ui.featureRow(R.drawable.ic_wallet, 0, 0, "Ganhos", "R$ por hora e por km já sem o combustível"),
            ui.featureRow(R.drawable.ic_save, 0, 0, "Cópia na conta", "Áreas, favoritos e ganhos voltam se trocar de celular")
        ))

        root.addView(ui.plainCard(
            ui.text("Depois do teste", 15f, ui.fg, bold = true),
            ui.text("Essencial $monthlyTxt por mês ou Profissional $proTxt por mês.", 14f, ui.fg),
            ui.text(paymentGateway?.trialWelcomeFooter.orEmpty(), 12.5f, ui.muted)
        ))

        root.addView(ui.button("Começar a usar") {
            if (previewMode) {
                toast("Prévia concluída. Na conta real, isso abre o app.")
                finish()
                return@button
            }
            AccountStore(this).welcomePending = false
            openMain()
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(14) })

        root.addView(ui.button("Ver planos", outline = true) {
            go(Screen.PLANS)
        })
        root.addView(ui.link("Tenho um cupom") {
            if (previewMode) {
                toast("Na conta real, abre a caixa para aplicar cupom.")
            } else {
                AccountDialogs.showCoupon(this) {
                    AccountStore(this).welcomePending = false
                    openMain()
                }
            }
        })
    }

    // ------------------------------------------------------------------ ESQUECI SENHA / RESET / CODIGO / COMPLETAR PERFIL
    private fun renderForgot() {
        root.addView(ui.topBackBar("Recuperar senha") { handleBack() })
        root.addView(ui.title("Esqueci a senha"))
        root.addView(ui.text("Digite o e-mail da conta. Vamos mandar um código de 6 números para você criar uma senha nova.", 14.5f, ui.muted))
        val email = ui.input("E-mail", Kind.EMAIL, draft.email)
        root.addView(email)
        root.addView(ui.button("Enviar código") {
            val e = email.text.toString().trim()
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(e).matches()) return@button toast("E-mail inválido")
            draft.email = e
            act({ AccountGate.forgotPassword(this, e) }) { r ->
                if (r.ok) {
                    pendingEmail = e
                    pendingEmailSent = r.emailSent
                    go(Screen.RESET)
                }
                r.ok
            }
        })
    }

    private fun renderReset() {
        root.addView(ui.topBackBar("Nova senha") { handleBack() })
        root.addView(ui.title("Crie sua nova senha"))
        root.addView(ui.text("Mandamos um código de 6 números para $pendingEmail.", 14.5f, ui.muted))
        if (!pendingEmailSent) root.addView(ui.text("Não chegou em alguns minutos? Olhe o spam ou peça ao suporte.", 12.5f, ui.muted))
        val otp = OtpPinBoxesView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ui.dp(14); bottomMargin = ui.dp(4)
            }
        }
        val pass = ui.input("Nova senha (8 ou mais caracteres)", Kind.PASSWORD)
        val pass2 = ui.input("Repita a nova senha", Kind.PASSWORD)
        val (strengthView, updateStrength) = ui.passwordStrengthMeter()
        pass.edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateStrength(s?.toString().orEmpty())
        })
        root.addView(otp)
        root.addView(pass)
        root.addView(strengthView)
        root.addView(pass2)
        root.addView(ui.button("Trocar senha e entrar") {
            val c = otp.code
            val p = pass.text.toString()
            if (c.length != 6) return@button toast("Digite os 6 números do código")
            if (p.length < 8) return@button toast("A senha precisa ter 8 caracteres ou mais")
            if (p != pass2.text.toString()) return@button toast("As senhas não são iguais")
            act({ AccountGate.resetPassword(this, pendingEmail, c, p) }) { false }
        })
        root.addView(ui.link("Reenviar código") {
            act({ AccountGate.resendCode(this, pendingEmail, reset = true) }) { r -> if (r.ok) toast("Código reenviado"); r.ok }
        })
    }

    private fun renderCode() {
        root.addView(ui.topBackBar("Código de acesso") { handleBack() })
        root.addView(ui.title("Entrar com código"))
        root.addView(ui.text("Recebeu um código do suporte? Digite abaixo para liberar seu acesso.", 14.5f, ui.muted))
        val code = ui.input("Código recebido", Kind.CODE)
        root.addView(code)
        root.addView(ui.button("Entrar com código", iconRes = R.drawable.ic_key) {
            val c = code.text.toString().trim()
            if (c.isEmpty()) return@button toast("Digite o código")
            act({ AccountGate.loginWithCode(this, c) }) { false }
        })
    }

    private fun renderProfile() {
        val st = AccountGate.state(this)
        root.addView(ui.title("Complete seu cadastro"))
        root.addView(ui.text("Preencha seus dados para continuar.", 14.5f, ui.muted))

        val fields = ProfileFields(Draft(st?.firstName.orEmpty(), st?.lastName.orEmpty(), st?.birthDate.orEmpty(), st?.gender.orEmpty()))
        val card = ui.plainCard()
        fields.addTo(card)
        root.addView(card)

        root.addView(ui.button("Salvar e continuar") {
            val p = fields.read() ?: return@button
            act({ AccountGate.updateProfile(this, p) }) { false }
        }.apply { (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(12) })
        root.addView(ui.link("Sair da conta") { AccountGate.logout(this); reset(Screen.LOGIN) })
    }

    // ------------------------------------------------------------------ MEU PERFIL (V7)
    /** Texto do quadro "Sincronizar" (muda para o resultado depois de tocar). */
    private var v7SyncText = "Salva uma cópia na conta"

    private fun v7toast(msg: String) {
        findViewById<android.widget.FrameLayout>(android.R.id.content)?.let { V7Toast.show(it, msg, bottomDp = 24f) }
    }

    /**
     * "Meu perfil" igual ao prototipo V7: cartao com avatar, plano e numeros; Sincronizar e Indicar;
     * Assinatura e acesso; Sair e Excluir. Ganhos, Fixos e Novidades ficam nas abas do app (cada coisa num lugar so).
     * Para o dono aparece tambem o painel administrativo.
     */
    private fun renderAccount() {
        val st = AccountGate.state(this)
        val licensed = AccountGate.isLicensed(this)
        val locked = intent.getBooleanExtra("locked", false)
        val v = V7(this)
        val WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        val first = st?.firstName.orEmpty().trim()
        val last = st?.lastName.orEmpty().trim()
        val fullName = listOf(first, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Motorista" }
        // Mesma letra do atalho em Ajustes > Sistema (uma letra, como no prototipo)
        val initials = v7Initial()
        val repo = runCatching { ConfigRepository(this) }.getOrNull()
        val cfg = runCatching { repo?.load() }.getOrNull()
        val favCount = runCatching { repo?.getFavorites()?.size ?: 0 }.getOrDefault(0)
        val areas = cfg?.mapZones?.size ?: 0
        val vehicle = runCatching { repo?.loadVehicleProfile() ?: VehicleProfile.MOTO }.getOrDefault(VehicleProfile.MOTO)
        val unit = com.ligeirinho.filtrocorridas.model.FilterConfig.fuelUnit(cfg?.fuelType ?: com.ligeirinho.filtrocorridas.model.FilterConfig.FUEL_GASOLINA)
        val kmL = cfg?.kmPerUnit ?: vehicle.defaultKmPerL
        val (planText, planTone) = v7PlanBadge()

        // Topo: Voltar | Meu perfil (centralizado)
        val hdr = v.hbox().apply {
            minimumHeight = v.dp(52)
            setPadding(v.dp(16), v.dp(4), v.dp(16), v.dp(6))
            val left = v.hbox()
            if (licensed && !locked) {
                left.addView(v.hbox().apply {
                    minimumHeight = v.dp(44)
                    setPadding(v.dp(14), 0, v.dp(14), 0)
                    background = v.shape(v.cCard, 22f, v.cBorder)
                    addView(v.icon(R.drawable.v7_ic_chevron_left, 18f, v.cText))
                    addView(v.tv("Voltar", 14f, 700, v.cText), v.lp(WRAP, WRAP, start = v.dp(6)))
                    contentDescription = "Voltar"
                    v.pressable(this, 22f) { finish() }
                })
            }
            addView(left, v.lp(0, WRAP, 1f))
            addView(v.tv("Meu perfil", 16f, 800, v.cText, gravity = Gravity.CENTER).apply { isAccessibilityHeading = true })
            addView(View(this@AccountActivity), v.lp(0, 1, 1f))
        }
        root.addView(hdr)

        val parts = mutableListOf<View?>()

        // Versao nova: faixa igual a das abas do app
        if (st?.hasUpdate == true && st.latestVersionCode > BuildConfig.VERSION_CODE) {
            parts += v.hbox().apply {
                setPadding(v.dp(14), v.dp(12), v.dp(12), v.dp(12))
                background = v.shape(v.cPrimarySoft, 16f, v.cPrimaryBorder)
                val t = v.vbox()
                t.addView(v.tv("Versão ${st.latestVersionName.ifBlank { st.latestVersionCode.toString() }} disponível", 14f, 800, v.cText))
                t.addView(v.tv("Atualize para ter as melhorias.", 12.5f, 400, v.cMuted, line = 1.35f), v.lp(top = v.dp(1)))
                addView(t, v.lp(0, WRAP, 1f))
                addView(v.button("Atualizar", V7.Btn.PRIMARY, small = true) { go(Screen.UPDATE) }, v.lp(WRAP, WRAP, start = v.dp(10)))
            }
        }

        // 1) Cartao: avatar, nome, e-mail, plano + Veiculo / Areas / Fixos
        val card = v.card().apply {
            addView(v.hbox().apply {
                setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
                addView(android.widget.FrameLayout(this@AccountActivity).apply {
                    background = v.shape(v.cPrimaryFill, 18f)
                    addView(v.tv(initials.take(2), 22f, 800, android.graphics.Color.WHITE, gravity = Gravity.CENTER),
                        android.widget.FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
                }, v.lp(v.dp(58), v.dp(58)))
                val t = v.vbox()
                t.addView(v.tv(fullName, 17f, 800, v.cText, maxLines = 2))
                if (!st?.email.isNullOrBlank()) t.addView(v.tv(st.email, 12.5f, 400, v.cMuted, line = 1.4f, maxLines = 1), v.lp(top = v.dp(2)))
                t.addView(v.badge(planText, planTone, if (planTone == V7.Tone.WARN) R.drawable.v7_ic_clock else R.drawable.v7_ic_crown, 14f),
                    v.lp(WRAP, WRAP, top = v.dp(8)))
                addView(t, v.lp(0, WRAP, 1f, start = v.dp(14)))
            })
            addView(v.divider())
            val stats = v.hbox(center = false).apply { setBackgroundColor(v.cElev) }
            listOf(
                "VEÍCULO" to "${vehicle.label} · ${com.ligeirinho.filtrocorridas.ui.numBr(kmL)} km/$unit",
                "ÁREAS" to areas.toString(),
                "FIXOS" to favCount.toString()
            ).forEachIndexed { i, (label, value) ->
                if (i > 0) stats.addView(View(this@AccountActivity).apply { setBackgroundColor(v.cBorder) }, v.lp(v.dp(1), android.view.ViewGroup.LayoutParams.MATCH_PARENT))
                stats.addView(v.vbox().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(v.dp(6), v.dp(10), v.dp(6), v.dp(10))
                    addView(v.tv(label, 11.5f, 800, v.cMuted, letter = 0.05f, gravity = Gravity.CENTER))
                    addView(v.tv(value, 13.5f, 800, v.cText, tnum = true, gravity = Gravity.CENTER, maxLines = 1), v.lp(WRAP, WRAP, top = v.dp(3)))
                }, v.lp(0, WRAP, 1f))
            }
            addView(stats)
        }
        parts += card

        // 2) Sincronizar e Indicar
        fun tile(iconRes: Int, title: String, sub: String, onClick: () -> Unit) = v.vbox().apply {
            minimumHeight = v.dp(96)
            setPadding(v.dp(14), v.dp(14), v.dp(14), v.dp(14))
            background = v.shape(v.cCard, 18f, v.cBorder)
            addView(v.icon(iconRes, 22f, v.cPrimary))
            addView(v.tv(title, 14.5f, 700, v.cText), v.lp(top = v.dp(4)))
            addView(v.tv(sub, 12.5f, 400, v.cMuted, line = 1.35f), v.lp(top = v.dp(4)))
            contentDescription = title
            v.pressable(this, 18f, onClick)
        }
        parts += v.hbox(center = false).apply {
            addView(tile(R.drawable.v7_ic_refresh, "Sincronizar", v7SyncText) {
                if (busy) return@tile
                busy = true
                v7SyncText = "Salvando cópia na conta…"
                render(direction = 0)
                lifecycleScope.launch {
                    val msg = suspendRunCatching { SyncManager.syncNow(this@AccountActivity, force = true) }.getOrDefault("Sem conexão")
                    busy = false
                    v7SyncText = msg
                    if (screen == Screen.ACCOUNT) render(direction = 0)
                    v7toast(msg)
                }
            }, v.lp(0, android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(tile(R.drawable.v7_ic_gift, "Indicar", "Mande o app para um amigo") {
                AccountDialogs.shareAppFile(this@AccountActivity)
            }, v.lp(0, android.view.ViewGroup.LayoutParams.MATCH_PARENT, 1f, start = v.dp(10)))
        }

        // 3) Assinatura e acesso
        val accessCard = v.card()
        with(v) {
            // Avisos que o antigo cartao de status dava: licenca renovando (com "Tentar novamente"),
            // sem resposta do servidor, por que o teste gratis acabou e o recado do servidor
            val status = st?.status
            val trialNote = st?.trialNote.orEmpty()
            val renewing = !licensed && (status == "trial" || status == "active")
            val serverMsg = st?.message?.takeIf { it.isNotBlank() && status != "blocked" }
            val notice = when {
                renewing -> "Conectando ao servidor para renovar sua licença…"
                st == null -> "Sem resposta do servidor. Confira a internet e tente de novo."
                status == "expired" && trialNote.contains("celular", ignoreCase = true) ->
                    "Este celular já usou o período grátis em outra conta. Assine ou use um cupom para liberar."
                status == "expired" && trialNote.contains("conta", ignoreCase = true) ->
                    "Esta conta já usou o período grátis. Assine ou use um cupom para continuar."
                status == "expired" -> "Plano vencido. Assine ou use um cupom para continuar."
                status == "none" && serverMsg == null -> "Sem plano ativo. Assine ou use um cupom para continuar."
                else -> null
            }
            if (notice != null) {
                val retry = renewing || st == null
                accessCard.rows(v.vbox().apply {
                    setBackgroundColor(v.cElev)
                    addView(v.noteIn(notice, if (retry) R.drawable.v7_ic_refresh else R.drawable.v7_ic_alert))
                    if (retry) {
                        addView(v.button("Tentar novamente", V7.Btn.TONAL, small = true) { retryLicense() },
                            v.lp(WRAP, WRAP, start = v.dp(40), bottom = v.dp(12)))
                    }
                })
            }
            if (serverMsg != null && serverMsg != notice) accessCard.rows(v.noteIn(serverMsg))
            if (st?.status == "blocked") {
                accessCard.rows(v.noteIn(st.message ?: "Conta bloqueada. Fale com o suporte.", R.drawable.v7_ic_alert))
            } else {
                val dateVerb = if (paymentGateway?.supportsPlayManagement == true) "renova em" else "vence em"
                val planSub = when {
                    st?.status == "trial" -> "Assine e os dias que faltam somam no plano"
                    st?.status == "active" && st.until != null -> "${planName(st.plan)} · $dateVerb ${AccountUi.date(st.until)}"
                    else -> paymentGateway?.menuSubtitle ?: "Essencial ou Profissional, por mês"
                }
                accessCard.rows(
                    if (st?.plan != "vitalicio") v.navRow("Planos e assinatura", planSub, v.leadIcon(R.drawable.v7_ic_crown)) { go(Screen.PLANS) } else null,
                    v.navRow(
                        "Inserir cupom",
                        if (BuildConfig.IS_PLAY) "Ganhe dias extras" else "Ganhe dias extras ou desconto",
                        v.leadIcon(R.drawable.v7_ic_ticket)
                    ) {
                        AccountDialogs.showCoupon(this@AccountActivity) { render(direction = 0) }
                    }
                )
            }
        }
        parts += v.section("Assinatura e acesso", null, accessCard)
        if (licensed && locked) {
            parts += v.button("Continuar para o app", V7.Btn.PRIMARY) { openMain() }
        }

        // So para o dono (nao aparece para os motoristas)
        if (st?.isAdmin == true) {
            parts += v.section("Dono", null, v.cardOf(
                v.navRow("Painel do dono", "Usuários, cupons, versões e logs", v.leadIcon(R.drawable.v7_ic_shield)) {
                    startActivity(Intent(this, AdminPanelActivity::class.java))
                },
                v.navRow("Testar telas de novo usuário", "Prévia do onboarding, login e teste grátis", v.leadIcon(R.drawable.v7_ic_eye)) {
                    AccountDialogs.showNewUserPreviewChooser(this)
                }
            ))
        }

        // 4) Sair e excluir
        parts += v.stack(
            8f,
            v.button("Sair da conta", V7.Btn.GHOST, iconRes = R.drawable.v7_ic_logout) { confirmLogout() },
            v.button("Excluir minha conta", V7.Btn.TEXT_DANGER) {
                if (st?.isAdmin == true) {
                    v7Confirm(
                        "Conta de administrador protegida",
                        "A conta do dono não pode ser excluída pelo app, para não perder o acesso ao painel. Para os motoristas, este botão apaga a conta de verdade (exigência da Play Store).",
                        "Entendi",
                        danger = false
                    ) {}
                } else {
                    confirmDeleteAccount()
                }
            },
            v.tv("Privacidade e dados", 12.5f, 700, v.cMuted, gravity = Gravity.CENTER).apply {
                minHeight = v.dp(40)
                v.pressable(this, 10f) { showPrivacyAndDataDialog() }
            }
        )
        root.addView(v.pad(*parts.toTypedArray()))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** "Tentar novamente": pede a licenca ao servidor de novo (o que o cartao antigo de status fazia). */
    private fun retryLicense() {
        lifecycleScope.launch {
            v7toast("Atualizando licença…")
            AccountGate.refresh(this@AccountActivity)
            if (intent.getBooleanExtra("locked", false) && AccountGate.isLicensed(this@AccountActivity)) openMain()
            else render(direction = 0)
        }
    }

    private fun confirmLogout() {
        v7Confirm(
            "Sair da conta?",
            "O filtro para até você entrar de novo. Suas zonas e ganhos serão salvos na conta antes de sair.",
            "Sair",
            danger = false
        ) {
            if (busy) return@v7Confirm
            busy = true
            v7toast("Salvando dados e saindo…")
            lifecycleScope.launch {
                val synced = suspendRunCatching { SyncManager.syncNow(this@AccountActivity, force = true) }.isSuccess
                if (!synced) toast("Não foi possível enviar a última cópia agora; saindo mesmo assim.")
                AccountGate.logout(this@AccountActivity)
                busy = false
                reset(Screen.LOGIN)
            }
        }
    }

    private fun showPrivacyAndDataDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Privacidade e dados")
            .setMessage(
                "• Leitura de tela (Acessibilidade): usada apenas para ler as ofertas dos apps de corrida que você escolher e tocar nos botões quando você liga o automático.\n\n" +
                    "• Fotos de corridas: ficam somente na memória privada do seu celular (nunca são enviadas ao servidor).\n\n" +
                    "• Dados na conta: cadastro, status do plano e cópias das suas áreas, ajustes, favoritos e ganhos para restaurar se trocar de aparelho.\n\n" +
                    "• Exclusão: ao usar \"Excluir minha conta\", apagamos seus dados na hora e as cópias guardadas em até 1 dia.\n\n" +
                    "• O Ligeirinho é um app independente e não tem vínculo com os aplicativos de corrida em que é usado."
            )
            .setPositiveButton("Entendi", null)
            .setNeutralButton("Política completa") { _, _ ->
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, PRIVACY_URL.toUri())) }
            }
            .show()
    }

    private fun confirmDeleteAccount() {
        v7Confirm(
            "Apagar conta permanentemente?",
            paymentGateway?.deleteAccountHint ?: "Seu cadastro e seus dados saem do servidor.",
            "Continuar",
            danger = true
        ) {
            v7Confirm("Confirmação final", "Tem certeza? Não dá para desfazer.", "Sim, apagar conta", danger = true) {
                if (busy) return@v7Confirm
                busy = true
                lifecycleScope.launch {
                    val r = AccountGate.deleteAccount(this@AccountActivity)
                    busy = false
                    if (r.ok) {
                        toast("Conta excluída.")
                        reset(Screen.LOGIN)
                    } else {
                        toast(r.error ?: "Não foi possível excluir a conta agora")
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ PLANOS
    private fun renderPlans() {
        if (!previewMode) AppAnalytics.logOnce(this, AppAnalytics.Milestone.PLANS_VIEWED)
        val st = AccountGate.state(this)
        root.addView(ui.topBackBar("Planos") { handleBack() })

        // So os dois planos mensais (pedido do dono, 30/11/2026): Profissional e Essencial. O Diario e o
        // Trimestral sairam da tela; quem ja tem um deles continua vendo o nome do plano na conta (planName).
        val monthlyTxt = playPrices[PlanProducts.PRODUCT_MONTHLY]?.formatted ?: AccountUi.money(st?.priceMonthly ?: 14.9)
        val proTxt = playPrices[PlanProducts.PRODUCT_PRO]?.formatted ?: AccountUi.money(st?.priceProMonthly ?: 29.9)
        val trialLeft = if (st?.status == "trial") AccountUi.daysLeft(st.until) else if (previewMode) 7L else 0L

        root.addView(ui.title("Escolha seu plano"))
        root.addView(ui.text(
            paymentGateway?.plansSubtitle(trialLeft).orEmpty(),
            14f, ui.muted
        ).apply { setPadding(0, 0, 0, ui.dp(6)) })

        fun buildPlanCard(
            title: String,
            badgeText: String?,
            featured: Boolean,
            priceText: String,
            periodSuffix: String,
            billingSub: String?,
            bullets: List<String>,
            ctaLabel: String,
            productId: String
        ): LinearLayout {
            val card = ui.plainCard().apply {
                setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16))
                // Plano em destaque: borda cobalt 2dp; os outros: borda hairline 1dp V4
                background = GradientDrawable().apply {
                    cornerRadius = ui.dp(20).toFloat()
                    setColor(ui.cardBg)
                    setStroke(ui.dp(if (featured) 2 else 1), if (featured) ui.primary else ui.line)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = ui.dp(8)
                    bottomMargin = ui.dp(8)
                }
            }

            // Linha do topo: título à esquerda + badge alinhado à direita
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                addView(TextView(this@AccountActivity).apply {
                    text = title
                    textSize = 17.5f
                    typeface = ui.fontBold
                    setTextColor(ui.fg)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (!badgeText.isNullOrBlank()) {
                    addView(
                        if (featured) ui.pill(badgeText, ui.onPrimary, ui.primary)
                        else ui.pill(badgeText, ui.fg, ui.tileBg)
                    )
                }
            }
            card.addView(headerRow)

            // Linha de preço: valor grande + "/mês" ou "/dia" alinhado pela base
            val priceRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                setPadding(0, ui.dp(10), 0, ui.dp(2))
                addView(TextView(this@AccountActivity).apply {
                    text = priceText
                    textSize = 26f
                    typeface = ui.fontNumberBold
                    fontFeatureSettings = "tnum"
                    setTextColor(ui.fg)
                })
                addView(TextView(this@AccountActivity).apply {
                    text = " $periodSuffix"
                    textSize = 13.5f
                    typeface = ui.fontMedium
                    setTextColor(ui.muted)
                    setPadding(0, 0, 0, ui.dp(3))
                })
            }
            card.addView(priceRow)

            if (!billingSub.isNullOrBlank()) {
                card.addView(ui.text(billingSub, 13.5f, ui.muted).apply {
                    setPadding(0, 0, 0, ui.dp(6))
                })
            }

            // Divisor sutil entre preço e benefícios
            card.addView(View(this).apply {
                setBackgroundColor(ui.line)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    ui.dp(1)
                ).apply { topMargin = ui.dp(8); bottomMargin = ui.dp(10) }
            })

            // Lista alinhada de benefícios com ícone "✓"
            for (b in bullets) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    setPadding(0, ui.dp(2), 0, ui.dp(4))
                    addView(TextView(this@AccountActivity).apply {
                        text = "✓"
                        textSize = 13.5f
                        typeface = ui.fontBold
                        setTextColor(ui.green)
                        setPadding(0, 0, ui.dp(8), 0)
                    })
                    addView(TextView(this@AccountActivity).apply {
                        text = b
                        textSize = 14f
                        typeface = ui.fontMedium
                        setTextColor(ui.fg)
                        setLineSpacing(0f, 1.15f)
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    })
                }
                card.addView(row)
            }

            card.addView(ui.button(ctaLabel, outline = !featured) {
                if (previewMode) toast(paymentGateway?.previewBuyHint ?: "Na conta real, abre o pagamento.")
                else paymentGateway?.let { gateway ->
                    AppAnalytics.logOnce(this@AccountActivity, AppAnalytics.Milestone.SUBSCRIBE_TAPPED)
                    gateway.buy(productId, title, "$priceText $periodSuffix")
                }
            }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(12)
            })
            return card
        }

        // Os dois planos um embaixo do outro (com dois, nao precisa arrastar para o lado)
        val isRecurringPlay = paymentGateway?.supportsPlayManagement == true
        // 1) Plano Profissional (destaque)
        root.addView(buildPlanCard(
            title = getString(R.string.conta_plano_profissional),
            badgeText = "Recomendado",
            featured = true,
            priceText = proTxt,
            periodSuffix = "/mês",
            billingSub = if (isRecurringPlay) "Renovação mensal · ideal para quem roda todos os dias" else "30 dias de acesso · sem cobrança automática",
            bullets = listOf(
                "Filtro completo de áreas, valor, R$/h, R$/km e nota",
                "Comando por voz offline (aceitar/recusar falando)",
                "30 buscas avançadas/dia (ruas, BRT e estabelecimentos)",
                "25 consultas de trânsito real/dia",
                "Painel de ganhos, combustível e passageiros favoritos"
            ),
            ctaLabel = if (isRecurringPlay) "Assinar Profissional" else "Ativar Profissional",
            productId = PlanProducts.PRODUCT_PRO
        ))

        // 2) Plano Essencial (R$ 14,90/mês)
        root.addView(buildPlanCard(
            title = getString(R.string.conta_plano_mensal),
            badgeText = "Econômico",
            featured = false,
            priceText = monthlyTxt,
            periodSuffix = "/mês",
            billingSub = if (isRecurringPlay) "Renovação mensal · ótimo custo-benefício" else "30 dias de acesso · sem cobrança automática",
            bullets = listOf(
                "Filtro completo de áreas, valor, R$/h, R$/km e nota",
                "10 buscas avançadas/dia (ruas, BRT e estabelecimentos)",
                "5 consultas de trânsito real/dia",
                "Painel de ganhos, combustível e passageiros favoritos"
            ),
            ctaLabel = if (isRecurringPlay) "Assinar Essencial" else "Ativar Essencial",
            productId = PlanProducts.PRODUCT_MONTHLY
        ))

        root.addView(ui.text(paymentGateway?.plansFooter.orEmpty(), 12.5f, ui.muted, center = true).apply {
            setPadding(0, ui.dp(16), 0, ui.dp(4))
        })
        if (st?.status == "active" && !previewMode && paymentGateway?.supportsPlayManagement == true) {
            root.addView(ui.link("Gerenciar ou cancelar assinatura na Google Play") {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, "https://play.google.com/store/account/subscriptions".toUri()))
                }
            })
        }
    }

    private fun renderUpdate(mandatory: Boolean) {
        val st = AccountGate.state(this) ?: return renderAccount()
        if (!mandatory) root.addView(ui.topBackBar("Atualização") { handleBack() })
        root.addView(ui.title(if (mandatory) "Atualize o app" else "Nova versão disponível"))
        root.addView(updateCard(st, mandatory))
        if (mandatory) {
            root.addView(ui.text("Esta atualização é obrigatória: o filtro fica parado até atualizar. Suas zonas e configurações continuam.", 14f, ui.muted))
        }
    }

    private fun updateCard(st: AccountState, mandatory: Boolean): View {
        val name = st.latestVersionName.ifBlank { st.latestVersionCode.takeIf { it > 0 }?.toString().orEmpty() }
        val card = ui.card(
            if (mandatory) ui.red else ui.primary,
            ui.text(if (mandatory) "Atualização obrigatória" else "Nova versão disponível", 17f, ui.fg, bold = true),
            ui.text(if (name.isNotBlank()) "Versão $name (você tem ${BuildConfig.VERSION_NAME})" else "Você tem a versão ${BuildConfig.VERSION_NAME}", 13.5f, ui.muted),
            ui.text(st.updateMessage.ifBlank { if (mandatory) "Atualize para continuar usando." else "Atualize quando puder." }, 14.5f)
        )
        if (BuildConfig.IS_PLAY) {
            val btn = ui.button("Atualizar na Google Play") {
                PlayInAppUpdater.startImmediateOrFallback(this) {
                    AccountDialogs.openStoreListing(this)
                }
            }
            card.addView(btn)
        } else if (st.updateIsApk || st.updateUrl.isNotBlank()) {
            val btn = ui.button("Baixar e instalar") {}
            btn.setOnClickListener { startUpdate(st, btn) }
            card.addView(btn)
        }
        return card
    }

    // ------------------------------------------------------------------ acoes
    private fun setBusy(on: Boolean) {
        busy = on
        if (::busyOverlay.isInitialized) busyOverlay.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun act(action: suspend () -> AccountGate.Result, handle: (AccountGate.Result) -> Boolean) {
        if (busy) return
        setBusy(true)
        lifecycleScope.launch {
            val r = try {
                suspendRunCatching { action() }.getOrElse { AccountGate.Result(false, null, "Sem conexão com o servidor") }
            } finally {
                setBusy(false)
            }
            if (handle(r)) return@launch
            if (!r.ok) {
                toast(r.error ?: "Não deu certo, tente de novo")
                if (!AccountGate.hasSession(this@AccountActivity) && screen in setOf(Screen.ACCOUNT, Screen.PROFILE)) reset(Screen.LOGIN)
                return@launch
            }
            afterLogin(r)
        }
    }

    private suspend fun afterLogin(r: AccountGate.Result) {
        val st = r.state ?: AccountGate.state(this)
        if (st?.mustUpdate == true) return reset(Screen.UPDATE)
        if (st != null && !st.profileComplete) return reset(Screen.PROFILE)
        suspendRunCatching { SyncManager.restoreIfEmpty(this) }.getOrNull()?.let { toast(it) }
        if (r.trialGranted) {
            AccountStore(this).welcomePending = false
            reset(Screen.TRIAL_WELCOME)
            return
        }
        if (AccountGate.isLicensed(this)) openMain() else reset(Screen.ACCOUNT)
    }

    private fun startUpdate(st: AccountState, btn: android.widget.Button) {
        if (downloading) return
        if (BuildConfig.IS_PLAY) {
            PlayInAppUpdater.startImmediateOrFallback(this) {
                AccountDialogs.openStoreListing(this)
            }
            return
        }
        if (!st.updateIsApk) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, st.updateUrl.toUri())) }
            return
        }
        if (!UpdateManager.canInstall(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Permitir a atualização")
                .setMessage("O Android vai pedir para permitir que o Ligeirinho instale a versão nova. Ative a opção e volte aqui.")
                .setPositiveButton("Abrir") { _, _ -> UpdateManager.openInstallPermission(this) }
                .setNegativeButton("Cancelar", null)
                .show()
            return
        }
        downloading = true
        btn.text = getString(R.string.conta_baixando)
        lifecycleScope.launch {
            val (file, err) = UpdateManager.download(this@AccountActivity) { pct -> btn.text = getString(R.string.conta_baixando_2, pct) }
            downloading = false
            if (file == null) {
                btn.text = getString(R.string.conta_baixar_e_instalar)
                toast(err ?: "Não deu para baixar. Tente de novo.")
                return@launch
            }
            btn.text = getString(R.string.conta_instalar)
            UpdateManager.lastSavedLocation?.let { toast("Arquivo de instalação salvo em $it (app Arquivos > Downloads)") }
            btn.setOnClickListener { UpdateManager.install(this@AccountActivity, file) }
            UpdateManager.install(this@AccountActivity, file)
        }
    }

    private fun googleLogin(refCode: String? = null, refSource: String? = null) {
        if (previewMode) {
            go(Screen.TRIAL_WELCOME)
            return
        }
        if (busy) return
        lifecycleScope.launch {
            val token = try {
                val request = GetCredentialRequest.Builder()
                    .addCredentialOption(GetSignInWithGoogleOption.Builder(ServerConfig.GOOGLE_WEB_CLIENT_ID).build())
                    .build()
                val cred = CredentialManager.create(this@AccountActivity).getCredential(this@AccountActivity, request).credential
                if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    GoogleIdTokenCredential.createFrom(cred.data).idToken
                } else null
            } catch (_: GetCredentialCancellationException) {
                return@launch // a pessoa fechou a janela do Google: nada a avisar
            } catch (_: NoCredentialException) {
                // Nenhuma conta Google no celular: leva direto para adicionar uma
                toast("Nenhuma conta Google neste celular. Adicione uma ou entre com o código.")
                runCatching {
                    startActivity(Intent(Settings.ACTION_ADD_ACCOUNT).putExtra(Settings.EXTRA_ACCOUNT_TYPES, arrayOf("com.google")))
                }
                return@launch
            } catch (e: GetCredentialException) {
                Log.w("Conta", "Login Google falhou: ${e.type}")
                toast("O login com Google não abriu agora. Tente de novo ou entre com o código.")
                return@launch
            } catch (e: GoogleIdTokenParsingException) {
                Log.w("Conta", "Resposta do Google invalida", e)
                null
            }
            if (token == null) {
                toast("Login com Google indisponível. Tente de novo ou entre com o código.")
                return@launch
            }
            act({ AccountGate.loginWithGoogle(this@AccountActivity, token, refCode = refCode, refSource = refSource) }) { false }
        }
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun planName(p: String?) = when (p) {
        PlanProducts.PRODUCT_DAILY -> "Diário"
        PlanProducts.PRODUCT_MONTHLY -> "Essencial"
        PlanProducts.PRODUCT_PRO -> "Profissional"
        PlanProducts.PRODUCT_QUARTERLY -> "Trimestral"
        "plano_anual" -> "Anual"
        "cupom" -> "Cupom"
        "vitalicio" -> "Vitalício"
        else -> p ?: "Plano"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
