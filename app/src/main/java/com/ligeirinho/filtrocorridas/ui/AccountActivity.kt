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
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.lifecycle.lifecycleScope
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.ligeirinho.filtrocorridas.BuildConfig
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.account.AccountState
import com.ligeirinho.filtrocorridas.account.AccountStore
import com.ligeirinho.filtrocorridas.account.BillingManager
import com.ligeirinho.filtrocorridas.account.PlanPaymentGateway
import com.ligeirinho.filtrocorridas.account.ServerConfig
import com.ligeirinho.filtrocorridas.account.SyncManager
import com.ligeirinho.filtrocorridas.account.UpdateManager
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import com.ligeirinho.filtrocorridas.ui.AccountUi.Kind
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import com.ligeirinho.filtrocorridas.util.PT_BR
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
    private var paymentGateway: PlanPaymentGateway? = null
    private var busy = false
    private var screen = Screen.LOGIN
    private val history = ArrayDeque<Screen>()

    private var pendingEmail = ""
    private var pendingEmailSent = true
    private var draft = Draft()
    private var downloading = false
    private var previewMode = false
    private var playPrices: Map<String, BillingManager.PlayPrice> = emptyMap()
    private var dashboardDays = 7
    private var displayedTrialDays = 7
    private var onTrialDaysUpdated: ((Int) -> Unit)? = null

    private data class Draft(
        var firstName: String = "", var lastName: String = "", var birthDate: String = "", var gender: String = "",
        var email: String = ""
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
        setContentView(scroller)
        paymentGateway = PlanPaymentGateway(this, lifecycleScope, ::toast) {
            if (!downloading) {
                if (intent.getBooleanExtra("locked", false) && AccountGate.isLicensed(this)) {
                    openMain()
                } else {
                    render(direction = 0)
                }
            }
        }
        screen = startScreen()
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

    override fun onResume() {
        super.onResume()
        if (previewMode || downloading) return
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
                render(direction = 0)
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
    private fun render(direction: Int = 0) {
        onTrialDaysUpdated = null
        root.removeAllViews()
        scroller.scrollTo(0, 0)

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
        root.addView(ui.text("Ligeirinho v${BuildConfig.VERSION_NAME}", 11f, ui.muted, center = true).apply {
            setPadding(0, ui.dp(22), 0, 0)
        })

        // Transicao direcional fluida com cascata nos elementos da nova tela
        val children = (0 until root.childCount).map { root.getChildAt(it) }
        UiPolish.animateDirectionalEntrance(children, direction)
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

        if (ServerConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
            root.addView(ui.googleButton { googleLogin() })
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
            draft.email = e
            act({ AccountGate.register(this, e, p, profile) }) { r ->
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
        val dailyTxt = playPrices[BillingManager.PRODUCT_DAILY]?.formatted ?: AccountUi.money(st?.priceDaily ?: 2.0)
        val monthlyTxt = playPrices[BillingManager.PRODUCT_MONTHLY]?.formatted ?: AccountUi.money(st?.priceMonthly ?: 14.9)
        val quarterlyMonthlyVal = playPrices[BillingManager.PRODUCT_QUARTERLY]?.let { it.amountMicros / 3_000_000.0 }
            ?: (st?.priceQuarterlyMonthly ?: 24.9)
        val quarterlyMonthlyTxt = AccountUi.money(quarterlyMonthlyVal)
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
            ui.text("Diário $dailyTxt por dia ou mensal $monthlyTxt por mês.", 14f, ui.fg),
            ui.text("Trimestral: $quarterlyMonthlyTxt por mês.", 14f, ui.fg),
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

    // ------------------------------------------------------------------ PERFIL E PAINEL (V4)
    private fun renderAccount() {
        val st = AccountGate.state(this)
        val licensed = AccountGate.isLicensed(this)
        val first = st?.firstName.orEmpty().trim()
        val last = st?.lastName.orEmpty().trim()
        val fullName = listOf(first, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Meu perfil" }
        val initials = listOf(first, last)
            .mapNotNull { it.firstOrNull()?.uppercaseChar()?.toString() }
            .joinToString("")
            .ifBlank { st?.email?.firstOrNull()?.uppercaseChar()?.toString() ?: "LG" }

        val br = PT_BR
        val store = runCatching { EarningsStore.get(this) }.getOrNull()
        val fuelMode = EarningsActivity.savedFuelMode(this)
        val summary = runCatching { store?.summarizePeriod(dashboardDays, fuelMode = fuelMode) }.getOrNull()
        val sparkSeries = buildSparklineSeries(store, dashboardDays)
        val repo = runCatching { ConfigRepository(this) }.getOrNull()
        val favCount = runCatching { repo?.getFavorites()?.size ?: 0 }.getOrDefault(0)
        val zonesCount = runCatching { repo?.load()?.mapZones?.count { it.mode == ZoneMode.ALLOWED } ?: 0 }.getOrDefault(0)
        val vehicle = runCatching { repo?.loadVehicleProfile() ?: VehicleProfile.MOTO }.getOrDefault(VehicleProfile.MOTO)

        if (licensed && !intent.getBooleanExtra("locked", false)) {
            root.addView(ui.topBackBar("Meu perfil", "v${BuildConfig.VERSION_NAME}") { finish() })
        }

        // 1) Cartao Hero do Motorista (avatar + nome/e-mail + pilula de plano + faixa Veiculo/Areas/Favoritos)
        val (statusBadgeText, statusBadgeFg, statusBadgeBg) = when {
            st == null -> Triple("Sem conexão", ui.muted, ui.tileBg)
            st.status == "blocked" -> Triple("Bloqueada", ui.red, ui.redBg)
            st.plan == "vitalicio" -> Triple("Vitalício", ui.green, ui.greenBg)
            st.status == "active" && licensed -> Triple("Plano ativo", ui.green, ui.greenBg)
            st.status == "trial" && licensed -> {
                val d = AccountUi.daysLeft(st.until)
                Triple("Teste grátis · ${AccountGate.trialDaysLabel(d.toInt())}", ui.primary, ContextCompat.getColor(this, R.color.fi_secondary_container))
            }
            st.status == "active" || st.status == "trial" -> Triple("Renovando acesso…", ui.blue, ui.blueBg)
            st.status == "expired" && st.trialNote.contains("celular", ignoreCase = true) ->
                Triple("Teste já usado neste celular", ContextCompat.getColor(this, R.color.st_warn), ContextCompat.getColor(this, R.color.st_warn_container))
            st.status == "expired" -> Triple("Plano vencido", ui.red, ui.redBg)
            else -> Triple("Sem conexão", ui.muted, ui.tileBg)
        }

        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = ui.dp(18).toFloat()
                setColor(ui.cardBg)
                setStroke(ui.dp(1), ui.line)
            }
            clipToOutline = true
        }

        val heroTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16))
            addView(ui.avatar(initials))
            addView(LinearLayout(this@AccountActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = ui.dp(14)
                }
                addView(TextView(this@AccountActivity).apply {
                    text = fullName
                    textSize = 19.5f
                    typeface = ui.fontBold
                    setTextColor(ui.fg)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                st?.email?.takeIf { it.isNotBlank() }?.let { mail ->
                    addView(TextView(this@AccountActivity).apply {
                        text = mail
                        textSize = 13.5f
                        typeface = ui.fontMedium
                        setTextColor(ui.muted)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, ui.dp(2), 0, 0)
                    })
                }
                addView(ui.pill(statusBadgeText, statusBadgeFg, statusBadgeBg).apply {
                    (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(8)
                })
            })
        }
        heroCard.addView(heroTop)
        heroCard.addView(View(this).apply {
            setBackgroundColor(ui.line)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(1))
        })

        fun heroStatCol(caption: String, value: String, @androidx.annotation.DrawableRes iconRes: Int = 0): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(ui.dp(8), ui.dp(12), ui.dp(8), ui.dp(12))
                addView(TextView(this@AccountActivity).apply {
                    text = caption
                    textSize = 11f
                    typeface = ui.fontBold
                    letterSpacing = 0.05f
                    setTextColor(ui.muted)
                    maxLines = 1
                })
                addView(LinearLayout(this@AccountActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, ui.dp(4), 0, 0)
                    if (iconRes != 0) {
                        addView(ImageView(this@AccountActivity).apply {
                            setImageResource(iconRes)
                            imageTintList = ColorStateList.valueOf(ui.primary)
                            layoutParams = LinearLayout.LayoutParams(ui.dp(15), ui.dp(15)).apply { marginEnd = ui.dp(5) }
                        })
                    }
                    addView(TextView(this@AccountActivity).apply {
                        text = value
                        textSize = 15.5f
                        typeface = ui.fontNumberBold
                        fontFeatureSettings = "tnum"
                        setTextColor(ui.fg)
                        maxLines = 1
                    })
                })
            }

        val statsStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                heroStatCol("VEÍCULO", vehicle.label, if (vehicle == VehicleProfile.CARRO) R.drawable.ic_car else R.drawable.ic_moto),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(View(this@AccountActivity).apply {
                setBackgroundColor(ui.line)
                layoutParams = LinearLayout.LayoutParams(ui.dp(1), ui.dp(34))
            })
            addView(
                heroStatCol("ÁREAS ATIVAS", zonesCount.toString()),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(View(this@AccountActivity).apply {
                setBackgroundColor(ui.line)
                layoutParams = LinearLayout.LayoutParams(ui.dp(1), ui.dp(34))
            })
            addView(
                heroStatCol("FAVORITOS", favCount.toString()),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
        }
        heroCard.addView(statsStrip)
        root.addView(heroCard)

        // 2) Atalhos rapidos V4
        fun quickDockBtn(
            @androidx.annotation.DrawableRes iconRes: Int,
            tint: Int,
            bg: Int,
            label: String,
            onClick: () -> Unit
        ): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(ui.dp(6), ui.dp(12), ui.dp(6), ui.dp(11))
            background = GradientDrawable().apply {
                cornerRadius = ui.dp(16).toFloat()
                setColor(ui.cardBg)
                setStroke(ui.dp(1), ui.line)
            }
            val ripple = android.util.TypedValue()
            if (theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                foreground = ContextCompat.getDrawable(this@AccountActivity, ripple.resourceId)
            }
            clipToOutline = true
            isClickable = true
            isFocusable = true
            UiPolish.attachSpringTouch(this, 0.94f)
            setOnClickListener {
                UiPolish.tick(it)
                onClick()
            }
            addView(ImageView(this@AccountActivity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(tint)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(bg)
                }
                layoutParams = LinearLayout.LayoutParams(ui.dp(36), ui.dp(36))
            })
            addView(TextView(this@AccountActivity).apply {
                text = label
                textSize = 12.5f
                typeface = ui.fontBold
                setTextColor(ui.fg)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(7), 0, 0)
            })
        }

        val cPrimarySoft = ContextCompat.getColor(this, R.color.fi_secondary_container)
        val quickDock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ui.dp(12)
            }
            val items = listOf(
                quickDockBtn(R.drawable.ic_wallet, ui.primary, cPrimarySoft, "Ganhos") {
                    EarningsActivity.open(this@AccountActivity, periodDays = dashboardDays)
                },
                quickDockBtn(R.drawable.ic_favorite, ui.primary, cPrimarySoft, if (favCount > 0) "Fixos ($favCount)" else "Favoritos") {
                    startActivity(Intent(this@AccountActivity, FavoritesActivity::class.java))
                },
                quickDockBtn(R.drawable.ic_save, ui.green, ui.greenBg, "Sincronizar") {
                    if (busy) return@quickDockBtn
                    busy = true
                    toast("Salvando cópia na conta…")
                    lifecycleScope.launch {
                        val msg = suspendRunCatching { SyncManager.syncNow(this@AccountActivity, force = true) }.getOrDefault("Sem conexão")
                        busy = false
                        toast(msg)
                    }
                },
                quickDockBtn(R.drawable.ic_share, ui.primary, cPrimarySoft, if (BuildConfig.IS_PLAY) "Indicar" else "Enviar") {
                    AccountDialogs.shareAppFile(this@AccountActivity)
                }
            )
            items.forEachIndexed { idx, v ->
                addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = ui.dp(8)
                })
            }
        }
        root.addView(quickDock)

        if (st?.hasUpdate == true) root.addView(updateCard(st, mandatory = false))

        // 3) Assinatura, Planos e Cupons
        root.addView(ui.section("Assinatura e acesso"))
        root.addView(statusCard(st, licensed))
        if (licensed && intent.getBooleanExtra("locked", false)) {
            root.addView(ui.button("Continuar para o app") { openMain() }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10)
            })
        }
        if (st?.status != "blocked") {
            val planRows = mutableListOf<AccountUi.MenuRow>()
            if (st?.plan != "vitalicio") {
                planRows += AccountUi.MenuRow(
                    iconRes = R.drawable.ic_calendar,
                    iconTint = ui.primary,
                    iconBg = cPrimarySoft,
                    title = "Planos e assinatura",
                    subtitle = paymentGateway?.menuSubtitle,
                    onClick = { go(Screen.PLANS) }
                )
            }
            planRows += AccountUi.MenuRow(
                iconRes = R.drawable.ic_money,
                iconTint = ui.primary,
                iconBg = cPrimarySoft,
                title = "Inserir cupom",
                subtitle = "Ganhe dias extras ou desconto",
                onClick = { AccountDialogs.showCoupon(this) { render(direction = 0) } }
            )
            root.addView(ui.menuCard(planRows).apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10)
            })
        }

        // 4) Resumo Financeiro V4 (Segmento + Liquido + Sparkline + Grade 2x2 Hairline)
        root.addView(ui.section("Resumo financeiro"))
        val dashCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = ui.dp(18).toFloat()
                setColor(ui.cardBg)
                setStroke(ui.dp(1), ui.line)
            }
            clipToOutline = true
        }

        val dashTop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(14))
        }

        val segTrack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
            background = GradientDrawable().apply {
                cornerRadius = ui.dp(12).toFloat()
                setColor(ui.tileBg)
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = ui.dp(14)
            }
            listOf(1 to "Hoje", 7 to "7 dias", 30 to "30 dias").forEach { (days, label) ->
                val selected = dashboardDays == days
                addView(TextView(this@AccountActivity).apply {
                    text = label
                    textSize = 13.5f
                    typeface = if (selected) ui.fontBold else ui.fontSemiBold
                    gravity = Gravity.CENTER
                    setTextColor(if (selected) ui.onPrimary else ui.muted)
                    setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
                    background = if (selected) GradientDrawable().apply {
                        cornerRadius = ui.dp(9).toFloat()
                        setColor(ui.primary)
                    } else null
                    layoutParams = LinearLayout.LayoutParams(0, ui.dp(38), 1f)
                    UiPolish.attachSpringTouch(this, 0.95f)
                    setOnClickListener {
                        if (dashboardDays != days) {
                            UiPolish.tick(it)
                            dashboardDays = days
                            render(direction = 0)
                        }
                    }
                })
            }
        }
        dashTop.addView(segTrack)

        val netVal = summary?.net ?: 0.0
        val grossVal = summary?.grossTotal ?: 0.0
        val fuelVal = summary?.fuel ?: 0.0
        val otherExpVal = summary?.expenses ?: 0.0
        val marginPct = if (grossVal > 0.0) ((netVal / grossVal) * 100).toInt().coerceIn(0, 100) else 0
        val fuelPct = if (grossVal > 0.0) ((fuelVal / grossVal) * 100).toInt().coerceIn(0, 100 - marginPct) else 0
        val otherPct = if (grossVal > 0.0) (100 - marginPct - fuelPct).coerceAtLeast(0) else 0

        val netHeroRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@AccountActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@AccountActivity).apply {
                    text = getString(R.string.conta_lucro_liquido).uppercase(PT_BR)
                    textSize = 11.5f
                    letterSpacing = 0.05f
                    typeface = ui.fontBold
                    setTextColor(ui.muted)
                })
                addView(TextView(this@AccountActivity).apply {
                    text = AccountUi.money(netVal)
                    textSize = 30f
                    typeface = ui.fontNumberBold
                    fontFeatureSettings = "tnum"
                    letterSpacing = -0.025f
                    setTextColor(if (netVal < 0) ui.red else if (netVal > 0) ui.green else ui.fg)
                    setPadding(0, ui.dp(2), 0, 0)
                })
            })
            if (grossVal > 0.0) {
                val badgeFg = if (netVal < 0) ui.red else ui.green
                val badgeBg = if (netVal < 0) ui.redBg else ui.greenBg
                addView(ui.pill("$marginPct% margem", badgeFg, badgeBg))
            }
        }
        dashTop.addView(netHeroRow)

        if (grossVal > 0.0) {
            val barTrack = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply {
                    cornerRadius = ui.dp(99).toFloat()
                    setColor(ui.tileBg)
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(8)).apply {
                    topMargin = ui.dp(10)
                    bottomMargin = ui.dp(8)
                }
                if (marginPct > 0) addView(View(this@AccountActivity).apply {
                    background = GradientDrawable().apply { cornerRadius = ui.dp(99).toFloat(); setColor(ui.green) }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, marginPct.toFloat())
                })
                if (fuelPct > 0) addView(View(this@AccountActivity).apply {
                    background = GradientDrawable().apply { cornerRadius = ui.dp(99).toFloat(); setColor(ui.muted) }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, fuelPct.toFloat()).apply { marginStart = ui.dp(2) }
                })
                if (otherPct > 0) addView(View(this@AccountActivity).apply {
                    background = GradientDrawable().apply { cornerRadius = ui.dp(99).toFloat(); setColor(ui.red) }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, otherPct.toFloat()).apply { marginStart = ui.dp(2) }
                })
            }
            dashTop.addView(barTrack)
        }

        dashTop.addView(TextView(this).apply {
            text = if (otherExpVal > 0.0) {
                getString(R.string.conta_bruto_gasolina_outros, AccountUi.money(grossVal), AccountUi.money(fuelVal), AccountUi.money(otherExpVal))
            } else {
                getString(R.string.conta_bruto_gasolina, AccountUi.money(grossVal), AccountUi.money(fuelVal))
            }
            textSize = 13f
            typeface = ui.fontMedium
            fontFeatureSettings = "tnum"
            setTextColor(ui.muted)
            setPadding(0, ui.dp(2), 0, ui.dp(10))
        })

        dashTop.addView(MiniEarningsSparklineView(this).apply {
            setSeries(sparkSeries)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(76))
        })
        dashCard.addView(dashTop)

        val ridesCount = summary?.ridesCount ?: 0
        val ridesHint = if (ridesCount > 0) "99: ${summary?.rides99 ?: 0} · Uber: ${summary?.ridesUber ?: 0}" else "Sem corridas no período"
        val hourlyTxt = summary?.hourlyNet?.let { String.format(br, "R$ %.0f/h", it) } ?: "—"
        val onlineMin = (summary?.onlineMinutes ?: 0.0).toInt()
        val timeHint = if (onlineMin >= 60) "${onlineMin / 60}h${"%02d".format(onlineMin % 60)} online"
            else if (onlineMin > 0) "$onlineMin min online"
            else "${String.format(br, "%.1f km", summary?.totalKm ?: 0.0)} rodados"
        val kmVal = summary?.totalKm ?: 0.0
        val fuelHint = if (kmVal > 0.1 && fuelVal > 0.0) "${AccountUi.money(fuelVal / kmVal)}/km · $fuelPct% bruto"
            else if (fuelMode == "logged") "Pelos abastecimentos" else "Estimado por km"

        fun dashCell(label: String, value: String, hint: String): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
            addView(TextView(this@AccountActivity).apply {
                text = label
                textSize = 11.5f
                letterSpacing = 0.04f
                typeface = ui.fontBold
                setTextColor(ui.muted)
                maxLines = 1
            })
            addView(TextView(this@AccountActivity).apply {
                text = value
                textSize = 20f
                typeface = ui.fontNumberBold
                fontFeatureSettings = "tnum"
                setTextColor(ui.fg)
                setPadding(0, ui.dp(4), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(TextView(this@AccountActivity).apply {
                text = hint
                textSize = 12f
                typeface = ui.fontMedium
                setTextColor(ui.muted)
                setPadding(0, ui.dp(2), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }

        dashCard.addView(View(this).apply {
            setBackgroundColor(ui.line)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(1))
        })
        dashCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                dashCell("BRUTO", AccountUi.money(grossVal), "$ridesCount corridas · ${String.format(br, "%.0f km", kmVal)}"),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(View(this@AccountActivity).apply {
                setBackgroundColor(ui.line)
                layoutParams = LinearLayout.LayoutParams(ui.dp(1), LinearLayout.LayoutParams.MATCH_PARENT)
            })
            addView(
                dashCell("COMBUSTÍVEL", AccountUi.money(fuelVal), fuelHint),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
        })
        dashCard.addView(View(this).apply {
            setBackgroundColor(ui.line)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(1))
        })
        dashCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                dashCell("POR HORA LÍQ.", hourlyTxt, timeHint),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(View(this@AccountActivity).apply {
                setBackgroundColor(ui.line)
                layoutParams = LinearLayout.LayoutParams(ui.dp(1), LinearLayout.LayoutParams.MATCH_PARENT)
            })
            addView(
                dashCell("CORRIDAS", "$ridesCount", ridesHint),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
        })
        dashCard.addView(View(this).apply {
            setBackgroundColor(ui.line)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(1))
        })
        dashCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(48)
            setPadding(ui.dp(16), ui.dp(12), ui.dp(14), ui.dp(12))
            isClickable = true
            isFocusable = true
            val ripple = android.util.TypedValue()
            if (theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                background = ContextCompat.getDrawable(this@AccountActivity, ripple.resourceId)
            }
            setOnClickListener {
                UiPolish.tick(it)
                EarningsActivity.open(this@AccountActivity, periodDays = dashboardDays)
            }
            addView(TextView(this@AccountActivity).apply {
                text = "Abrir painel completo de Ganhos"
                textSize = 14f
                typeface = ui.fontSemiBold
                setTextColor(ui.primary)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(ImageView(this@AccountActivity).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = ColorStateList.valueOf(ui.primary)
                layoutParams = LinearLayout.LayoutParams(ui.dp(18), ui.dp(18))
            })
        })
        root.addView(dashCard)

        // 5) App, novidades e ferramentas do dono
        root.addView(ui.section("App e atualizações"))
        val appRows = mutableListOf(
            AccountUi.MenuRow(
                iconRes = R.drawable.ic_history,
                iconTint = ui.primary,
                iconBg = cPrimarySoft,
                title = "Novidades desta versão",
                subtitle = "Veja o que mudou na v${BuildConfig.VERSION_NAME}",
                onClick = {
                    startActivity(Intent(this, WhatsNewActivity::class.java).putExtra(WhatsNewActivity.EXTRA_FROM_MAIN, true))
                }
            ),
            AccountUi.MenuRow(
                iconRes = R.drawable.ic_info,
                iconTint = ui.primary,
                iconBg = cPrimarySoft,
                title = "Como o Ligeirinho funciona",
                subtitle = "Rever a apresentação do app",
                onClick = { OnboardingActivity.openTour(this) }
            )
        )
        if (st?.hasUpdate == true) {
            appRows.add(
                0,
                AccountUi.MenuRow(
                    iconRes = R.drawable.ic_bolt,
                    iconTint = ui.green,
                    iconBg = ui.greenBg,
                    title = "Atualizar o app",
                    subtitle = "Nova versão ${st.latestVersionName} disponível",
                    badge = "Novo",
                    onClick = { go(Screen.UPDATE) }
                )
            )
        }
        if (st?.isAdmin == true) {
            appRows += AccountUi.MenuRow(
                iconRes = R.drawable.ic_shield,
                iconTint = ui.primary,
                iconBg = cPrimarySoft,
                title = "Painel do dono",
                subtitle = "Usuários, cupons, versões e logs",
                onClick = { startActivity(Intent(this, AdminPanelActivity::class.java)) }
            )
            appRows += AccountUi.MenuRow(
                iconRes = R.drawable.ic_eye,
                iconTint = ui.primary,
                iconBg = cPrimarySoft,
                title = "Testar telas de novo usuário",
                subtitle = "Prévia do onboarding, login e ${AccountGate.trialDaysFreeLabel(AccountGate.trialDays(this))}",
                onClick = { AccountDialogs.showNewUserPreviewChooser(this) }
            )
        }
        root.addView(ui.menuCard(appRows))

        if (!BuildConfig.IS_PLAY) root.addView(ui.plainCard(
            MaterialSwitch(this, null, com.google.android.material.R.attr.materialSwitchStyle).apply {
                text = getString(R.string.conta_enviar_registros_logs_para_ajudar)
                typeface = ui.fontMedium
                setTextColor(ui.fg)
                textSize = 14.5f
                minHeight = ui.dp(52)
                isChecked = SyncManager.isLogsSyncEnabled(this@AccountActivity)
                setOnCheckedChangeListener { _, checked ->
                    SyncManager.setLogsSyncEnabled(this@AccountActivity, checked)
                }
            }
        ))

        // 6) Privacidade, Sessao e Exclusao de Conta
        root.addView(ui.section("Privacidade e conta"))
        root.addView(ui.menuCard(listOf(
            AccountUi.MenuRow(
                iconRes = R.drawable.ic_info,
                iconTint = ui.primary,
                iconBg = cPrimarySoft,
                title = "Privacidade e segurança de dados",
                subtitle = "Como seus dados são usados e protegidos",
                onClick = { showPrivacyAndDataDialog() }
            ),
            AccountUi.MenuRow(
                iconRes = R.drawable.ic_lock,
                iconTint = ui.muted,
                iconBg = ui.tileBg,
                title = "Sair da conta",
                subtitle = "Salva suas zonas e ganhos antes de sair",
                onClick = { confirmLogout() }
            )
        )))

        root.addView(ui.card(
            ui.red,
            ui.text("Excluir conta", 16f, ui.red, bold = true),
            ui.text(
                "Você pode excluir permanentemente sua conta e todos os dados salvos no servidor (cadastro, zonas na nuvem, cópias e logs) a qualquer momento.",
                13.5f,
                ui.muted
            ),
            ui.button("Excluir minha conta", outline = true, color = ui.red, iconRes = R.drawable.ic_delete) {
                if (st?.isAdmin == true) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Conta de administrador protegida")
                        .setMessage("A conta do dono não pode ser excluída pelo app para evitar perda de acesso ao painel. Para usuários comuns, este botão executa a exclusão permanente exigida pela Play Store.")
                        .setPositiveButton("Entendi", null)
                        .show()
                } else {
                    confirmDeleteAccount()
                }
            }
        ))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** Agrupa lucro liquido em 7 pontos para desenhar o sparkline real no dashboard do perfil. */
    private fun buildSparklineSeries(store: EarningsStore?, daysCount: Int): List<Double> {
        if (store == null) return emptyList()
        return runCatching {
            val now = System.currentTimeMillis()
            val buckets = if (daysCount <= 1) 6 else 7
            val spanMs = if (daysCount <= 1) 24L * 3_600_000L else daysCount * 86_400_000L
            val fromTs = now - spanMs
            val bucketSize = (spanMs / buckets).coerceAtLeast(1L)
            val totals = DoubleArray(buckets)
            store.entriesSince(fromTs).forEach { e ->
                val idx = (((e.ts - fromTs) / bucketSize).toInt()).coerceIn(0, buckets - 1)
                when (e.kind) {
                    EarningsStore.KIND_RIDE -> if (e.status != EarningsStore.STATUS_CANCELLED) {
                        totals[idx] += (e.amount - e.fuelCost).coerceAtLeast(0.0)
                    }
                    EarningsStore.KIND_INCOME -> totals[idx] += e.amount
                }
            }
            totals.toList()
        }.getOrDefault(emptyList())
    }

    private fun confirmLogout() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Sair da conta?")
            .setMessage("O filtro para até você entrar de novo. Suas zonas e ganhos serão salvos na conta antes de sair.")
            .setPositiveButton("Sair") { _, _ ->
                if (busy) return@setPositiveButton
                busy = true
                toast("Salvando dados e saindo…")
                lifecycleScope.launch {
                    val synced = suspendRunCatching { SyncManager.syncNow(this@AccountActivity, force = true) }.isSuccess
                    if (!synced) toast("Não foi possível enviar a última cópia agora; saindo mesmo assim.")
                    AccountGate.logout(this@AccountActivity)
                    busy = false
                    reset(Screen.LOGIN)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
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
        MaterialAlertDialogBuilder(this)
            .setTitle("Apagar conta permanentemente?")
            .setMessage(paymentGateway?.deleteAccountHint ?: "Seu cadastro e seus dados saem do servidor.")
            .setPositiveButton("Continuar") { _, _ ->
                MaterialAlertDialogBuilder(this)
                    .setTitle("Confirmação final")
                    .setMessage("Tem certeza? Não dá para desfazer.")
                    .setPositiveButton("Sim, apagar conta") { _, _ ->
                        if (busy) return@setPositiveButton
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
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ------------------------------------------------------------------ PLANOS
    private fun renderPlans() {
        val st = AccountGate.state(this)
        root.addView(ui.topBackBar("Planos") { handleBack() })

        val daily = st?.priceDaily ?: 2.0
        val monthly = st?.priceMonthly ?: 14.9
        val proPlay = playPrices[BillingManager.PRODUCT_PRO]
        val proMonthly = proPlay?.let { it.amountMicros / 1_000_000.0 } ?: (st?.priceProMonthly ?: 29.9)
        val quarterlyPlay = playPrices[BillingManager.PRODUCT_QUARTERLY]
        val quarterlyMonthly = quarterlyPlay?.let { it.amountMicros / 3_000_000.0 }
            ?: (st?.priceQuarterlyMonthly ?: 24.9)
        val quarterlyTotalTxt = quarterlyPlay?.formatted ?: AccountUi.money(quarterlyMonthly * 3.0)
        val dailyTxt = playPrices[BillingManager.PRODUCT_DAILY]?.formatted ?: AccountUi.money(daily)
        val monthlyTxt = playPrices[BillingManager.PRODUCT_MONTHLY]?.formatted ?: AccountUi.money(monthly)
        val proTxt = proPlay?.formatted ?: AccountUi.money(proMonthly)
        val quarterlyMonthlyTxt = AccountUi.money(quarterlyMonthly)
        val trialLeft = if (st?.status == "trial") AccountUi.daysLeft(st.until) else if (previewMode) 7L else 0L

        root.addView(ui.title("Escolha seu plano"))
        root.addView(ui.text(
            paymentGateway?.plansSubtitle(trialLeft).orEmpty(),
            14f, ui.muted
        ).apply { setPadding(0, 0, 0, ui.dp(6)) })

        val savePct = if (proMonthly > 0 && quarterlyMonthly < proMonthly) (((1.0 - quarterlyMonthly / proMonthly) * 100).toInt()) else 0
        val saveQuarter = ((proMonthly - quarterlyMonthly) * 3.0).coerceAtLeast(0.0)

        val cardWidth = (resources.displayMetrics.widthPixels * 0.78f).toInt().coerceIn(ui.dp(258), ui.dp(320))

        fun buildPlanCard(
            title: String,
            badgeText: String?,
            featured: Boolean,
            priceText: String,
            periodSuffix: String,
            billingSub: String?,
            bullets: List<String>,
            ctaLabel: String,
            productId: String,
            isLast: Boolean = false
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
                    cardWidth,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = ui.dp(8)
                    bottomMargin = ui.dp(8)
                    if (!isLast) marginEnd = ui.dp(12)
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
                else paymentGateway?.buy(productId, title, "$priceText $periodSuffix")
            }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(12)
            })
            return card
        }

        root.addView(ui.text("Arraste para o lado para ver os outros planos →", 12.5f, ui.muted).apply {
            setPadding(0, ui.dp(4), 0, ui.dp(2))
        })

        val plansRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(ui.dp(2), 0, ui.dp(4), 0)
        }
        val plansScroller = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(plansRow)
        }
        root.addView(plansScroller)

        // 1) Plano Profissional (destaque)
        plansRow.addView(buildPlanCard(
            title = getString(R.string.conta_plano_profissional),
            badgeText = "Recomendado",
            featured = true,
            priceText = proTxt,
            periodSuffix = "/mês",
            billingSub = "Renovação mensal · ideal para quem roda todos os dias",
            bullets = listOf(
                "Filtro completo de áreas, valor, R$/h, R$/km e nota",
                "30 buscas avançadas/dia (ruas, BRT e estabelecimentos)",
                "25 consultas de trânsito real/dia",
                "Painel de ganhos, combustível e passageiros favoritos"
            ),
            ctaLabel = "Assinar Profissional",
            productId = BillingManager.PRODUCT_PRO
        ))

        // 2) Plano Trimestral (Profissional com desconto equilibrado)
        val qSub = if (saveQuarter >= 1.0) {
            "Cobrado $quarterlyTotalTxt a cada 3 meses · economize ${AccountUi.money(saveQuarter)}"
        } else {
            "Cobrado $quarterlyTotalTxt a cada 3 meses"
        }
        plansRow.addView(buildPlanCard(
            title = getString(R.string.conta_plano_trimestral),
            badgeText = if (savePct > 0) "Economize $savePct%" else "3 meses",
            featured = false,
            priceText = quarterlyMonthlyTxt,
            periodSuffix = "/mês",
            billingSub = qSub,
            bullets = listOf(
                "Mesma cota do Profissional (30 buscas + 25 trânsito/dia)",
                "Filtro completo para 99 e Uber, moto e carro",
                "Economia na assinatura a cada 3 meses",
                "Cópia automática de zonas e ganhos na conta"
            ),
            ctaLabel = "Assinar Trimestral",
            productId = BillingManager.PRODUCT_QUARTERLY
        ))

        // 3) Plano Essencial (R$ 14,90/mês)
        plansRow.addView(buildPlanCard(
            title = getString(R.string.conta_plano_mensal),
            badgeText = "Econômico",
            featured = false,
            priceText = monthlyTxt,
            periodSuffix = "/mês",
            billingSub = "Renovação mensal · ótimo custo-benefício",
            bullets = listOf(
                "Filtro completo de áreas, valor, R$/h, R$/km e nota",
                "10 buscas avançadas/dia (ruas, BRT e estabelecimentos)",
                "5 consultas de trânsito real/dia",
                "Painel de ganhos, combustível e passageiros favoritos"
            ),
            ctaLabel = "Assinar Essencial",
            productId = BillingManager.PRODUCT_MONTHLY
        ))

        // 4) Plano Diário (R$ 2,00/dia)
        plansRow.addView(buildPlanCard(
            title = getString(R.string.conta_plano_diario),
            badgeText = "24 horas",
            featured = false,
            priceText = dailyTxt,
            periodSuffix = "/dia",
            billingSub = "Pré-pago · pague só no dia em que for rodar",
            bullets = listOf(
                "Acesso completo por 24 horas sem renovação",
                "10 buscas avançadas + 5 consultas de trânsito",
                "Ideal para fins de semana ou dias extras",
                "Ativação imediata na sua conta"
            ),
            ctaLabel = "Assinar Diário",
            productId = BillingManager.PRODUCT_DAILY,
            isLast = true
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

    private fun statusCard(st: AccountState?, licensed: Boolean): View {
        data class StatusStyle(
            val title: String,
            val line: String,
            val fg: Int,
            val bg: Int,
            val icon: Int
        )
        val cSecondaryBg = ContextCompat.getColor(this, R.color.fi_secondary_container)
        val cWarnFg = ContextCompat.getColor(this, R.color.st_warn)
        val cWarnBg = ContextCompat.getColor(this, R.color.st_warn_container)
        val s = when (st?.status) {
            "trial" -> {
                val d = AccountUi.daysLeft(st.until)
                StatusStyle("Teste grátis", "Faltam $d ${if (d == 1L) "dia" else "dias"} · até ${AccountUi.date(st.until)}", ui.primary, cSecondaryBg, R.drawable.ic_calendar)
            }
            "active" -> if (st.until == null) {
                StatusStyle("Acesso vitalício", "Sem data para acabar", ui.green, ui.greenBg, R.drawable.ic_check_circle)
            } else {
                StatusStyle("Plano ativo", "${planName(st.plan)} até ${AccountUi.date(st.until)}", ui.green, ui.greenBg, R.drawable.ic_check_circle)
            }
            "expired" -> when {
                st.trialNote.contains("celular", ignoreCase = true) ->
                    StatusStyle("Teste grátis indisponível", "Este celular já usou o período grátis em outra conta. Assine ou use um cupom para liberar.", cWarnFg, cWarnBg, R.drawable.ic_warning)
                st.trialNote.contains("conta", ignoreCase = true) ->
                    StatusStyle("Plano vencido", "Esta conta já usou o período grátis. Assine ou use um cupom para continuar.", ui.red, ui.redBg, R.drawable.ic_warning)
                else ->
                    StatusStyle("Plano vencido", "Assine ou use um cupom para continuar", ui.red, ui.redBg, R.drawable.ic_warning)
            }
            "blocked" -> StatusStyle("Acesso bloqueado", st.message ?: "Fale com o suporte", ui.red, ui.redBg, R.drawable.ic_warning)
            else -> StatusStyle("Sem plano", st?.message ?: "Confira sua conexão", ui.muted, ui.tileBg, R.drawable.ic_info)
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(this@AccountActivity).apply {
                setImageResource(s.icon)
                imageTintList = ColorStateList.valueOf(s.fg)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(s.bg)
                }
                layoutParams = LinearLayout.LayoutParams(ui.dp(42), ui.dp(42))
            })
            addView(LinearLayout(this@AccountActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = ui.dp(14)
                }
                addView(TextView(this@AccountActivity).apply {
                    text = s.title
                    textSize = 17f
                    typeface = ui.fontBold
                    setTextColor(ui.fg)
                })
                addView(TextView(this@AccountActivity).apply {
                    text = s.line
                    textSize = 14f
                    typeface = ui.fontMedium
                    setTextColor(ui.muted)
                    setLineSpacing(ui.dp(2).toFloat(), 1f)
                    setPadding(0, ui.dp(2), 0, 0)
                })
            })
        }
        val card = ui.card(s.fg, headerRow)
        (card.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(4)
        if (!licensed && st?.status in setOf("trial", "active")) {
            card.addView(ui.text("Conectando ao servidor para renovar sua licença…", 13f, ui.muted).apply {
                setPadding(0, ui.dp(10), 0, 0)
            })
            card.addView(ui.button("Tentar novamente", outline = true) {
                lifecycleScope.launch {
                    toast("Atualizando licença…")
                    AccountGate.refresh(this@AccountActivity)
                    if (intent.getBooleanExtra("locked", false) && AccountGate.isLicensed(this@AccountActivity)) {
                        openMain()
                    } else {
                        render(direction = 0)
                    }
                }
            }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10)
            })
        }
        st?.message?.takeIf { st.status != "blocked" && it.isNotBlank() }?.let {
            card.addView(ui.text(it, 13.5f, ui.muted).apply { setPadding(0, ui.dp(8), 0, 0) })
        }
        return card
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
            val btn = ui.button("Atualizar na Google Play") { AccountDialogs.openStoreListing(this) }
            card.addView(btn)
        } else if (st.updateIsApk || st.updateUrl.isNotBlank()) {
            val btn = ui.button("Baixar e instalar") {}
            btn.setOnClickListener { startUpdate(st, btn) }
            card.addView(btn)
        }
        return card
    }

    // ------------------------------------------------------------------ acoes
    private fun act(action: suspend () -> AccountGate.Result, handle: (AccountGate.Result) -> Boolean) {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            val r = suspendRunCatching { action() }.getOrElse { AccountGate.Result(false, null, "Sem conexão com o servidor") }
            busy = false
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
        if (r.trialGranted || st?.status == "trial") {
            AccountStore(this).welcomePending = false
            reset(Screen.TRIAL_WELCOME)
            return
        }
        if (AccountGate.isLicensed(this)) openMain() else reset(Screen.ACCOUNT)
    }

    private fun startUpdate(st: AccountState, btn: android.widget.Button) {
        if (downloading) return
        if (BuildConfig.IS_PLAY) {
            AccountDialogs.openStoreListing(this)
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

    private fun googleLogin() {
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
            act({ AccountGate.loginWithGoogle(this@AccountActivity, token) }) { false }
        }
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun planName(p: String?) = when (p) {
        BillingManager.PRODUCT_DAILY -> "Diário"
        BillingManager.PRODUCT_MONTHLY -> "Essencial"
        BillingManager.PRODUCT_PRO -> "Profissional"
        BillingManager.PRODUCT_QUARTERLY -> "Trimestral"
        "plano_anual" -> "Anual"
        "cupom" -> "Cupom"
        "vitalicio" -> "Vitalício"
        else -> p ?: "Plano"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
