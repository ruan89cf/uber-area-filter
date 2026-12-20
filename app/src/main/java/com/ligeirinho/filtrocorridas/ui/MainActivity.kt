package com.ligeirinho.filtrocorridas.ui

import com.ligeirinho.filtrocorridas.account.AccountGate

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Address
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.ligeirinho.filtrocorridas.adb.AdbPairingReceiver
import com.ligeirinho.filtrocorridas.adb.StandaloneAdbBridge
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.databinding.ActivityMainBinding
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.BlockedMatcher
import com.ligeirinho.filtrocorridas.engine.BlockedPlace
import com.ligeirinho.filtrocorridas.engine.FuelCalculator
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.overlay.OverlayManager
import com.ligeirinho.filtrocorridas.overlay.RideCardModel
import com.ligeirinho.filtrocorridas.model.DualConflictPolicy
import com.ligeirinho.filtrocorridas.model.FavoriteRideItem
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.map.StreetIndexRefresher
import com.ligeirinho.filtrocorridas.push.PushConfig
import com.ligeirinho.filtrocorridas.push.PushRegistrar
import com.ligeirinho.filtrocorridas.service.DriverLocationProvider
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService
import com.ligeirinho.filtrocorridas.shizuku.ShizukuTapBridge
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.ligeirinho.filtrocorridas.util.PT_BR
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import androidx.core.net.toUri
import androidx.core.content.edit
import androidx.core.view.isVisible

class MainActivity : AppCompatActivity() {

    internal lateinit var binding: ActivityMainBinding
    internal lateinit var repository: ConfigRepository

    internal fun isUiReady(): Boolean = ::binding.isInitialized

    private var currentPolygon: List<Pair<Double, Double>> = emptyList()
    private var currentMapZones: List<MapZone> = emptyList()
    internal var currentAutoAcceptInterZoneIds: Set<Long> = emptySet()
    internal var currentFuelType: String = FilterConfig.FUEL_GASOLINA
    internal var currentTrafficRouteAction: String = FilterConfig.TRAFFIC_ACTION_DECIDE
    internal var currentTrafficRouteMarginMeters: Int = FilterConfig.TRAFFIC_ROUTE_MARGIN_DEFAULT_METERS
    internal var currentTrafficTimeAction: String = FilterConfig.TRAFFIC_ACTION_DECIDE
    internal var currentTrafficTimeMarginMinutes: Int = FilterConfig.TRAFFIC_TIME_MARGIN_DEFAULT_MINUTES
    internal var currentAutoAcceptDelaySeconds: Int = FilterConfig.AUTO_ACTION_DELAY_MIN_SECONDS
    internal var currentAutoRejectDelaySeconds: Int = FilterConfig.AUTO_ACTION_DELAY_MIN_SECONDS

    /** Estado so da tela V7 (aba de Ganhos, diagnostico aberto, numeros do dia). */
    internal val v7 = V7State()

    private val mapLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val streetsCount = result.data?.getIntExtra(MapAreaActivity.EXTRA_STREETS_COUNT, 0) ?: 0
            val allowedZones = result.data?.getIntExtra(MapAreaActivity.EXTRA_ALLOWED_ZONES_COUNT, 0) ?: 0
            val blockedZones = result.data?.getIntExtra(MapAreaActivity.EXTRA_BLOCKED_ZONES_COUNT, 0) ?: 0
            syncActiveZonePresetFromConfig(repository.load())
            loadConfigIntoUi()
            validateInterZoneDistanceOrWarn()
            Toast.makeText(
                this,
                getString(
                    R.string.painel_area_salva,
                    resources.getQuantityString(R.plurals.painel_area_zonas_liberadas, allowedZones, allowedZones),
                    resources.getQuantityString(R.plurals.painel_area_zonas_proibidas, blockedZones, blockedZones),
                    resources.getQuantityString(R.plurals.painel_area_ruas, streetsCount, streetsCount)
                ),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        repository = ConfigRepository(this)
        applyThemeMode(repository.load().darkThemeEnabled)
        super.onCreate(savedInstanceState)
        com.ligeirinho.filtrocorridas.account.ReferralInstallBridge.captureOnceAsync(applicationContext)
        // Sem login/plano valido ou cadastro incompleto o app nao abre: vai para a tela da conta
        val initialState = AccountGate.state(this)
        if (!AccountGate.isLicensed(this) || initialState?.profileComplete == false || initialState?.mustUpdate == true) {
            if (AccountGate.hasSession(this)) {
                PushRegistrar.syncIfNeeded(applicationContext)
            }
            val pushAction = PushConfig.resolveIntentAction(
                extraPushAction = intent?.getStringExtra(PushConfig.EXTRA_PUSH_ACTION),
                rawDataAction = intent?.getStringExtra("action")
            )
            val targetScreen = if (
                pushAction == PushConfig.ACTION_PLANS &&
                AccountGate.hasSession(this) &&
                initialState?.profileComplete != false &&
                initialState?.mustUpdate != true
            ) {
                AccountActivity.SCREEN_PLANS
            } else {
                null
            }
            AccountActivity.open(this, locked = true, screen = targetScreen)
            finish()
            return
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.trialBanner.setOnClickListener {
            AccountActivity.open(this, locked = false, screen = AccountActivity.SCREEN_PLANS)
        }
        updateTrialBanner()

        ConfigRepository.ensureDiskLogsLoaded(this)
        ShizukuTapBridge.init(this) {
            runOnUiThread { updatePermissionStatus() }
        }
        loadConfigIntoUi()
        setupListeners()
        setupVisualCustomization()
        observeLogsAndHistory()
        setupPolish()
        setupV4Cockpit()
        setupV7()
        restoreUiState(savedInstanceState)
        if (AccountGate.hasSession(this)) {
            PushRegistrar.syncIfNeeded(applicationContext)
        }

        if (savedInstanceState == null) {
            // Garante download antecipado do modulo de OCR no Google Play Services (sideload)
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching {
                    val recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
                        com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS
                    )
                    val bmp = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
                    val img = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)
                    recognizer.process(img).addOnCompleteListener { runCatching { recognizer.close() } }
                }
            }
            val handledPushAction = handlePushActionIntent(intent)
            if (handledPushAction) {
                deferFirstRunDialogsOnce = true
            } else if (AccountDialogs.maybeShowWelcome(this)) {
                // Acabou de entrar na conta: aviso dos dias gratis primeiro
                deferFirstRunDialogsOnce = true
            } else if (WhatsNewActivity.shouldShowWhatsNew(this)) {
                deferFirstRunDialogsOnce = true
                startActivity(Intent(this, WhatsNewActivity::class.java))
            } else if (SetupChecks.shouldAutoOpenWizard(this) &&
                SetupChecks.a11yState(this) != SetupChecks.A11y.RUNNING
            ) {
                // Primeira vez: abre o assistente em vez de deixar a pessoa procurar o que ligar
                deferFirstRunDialogsOnce = true
                SetupChecks.markWizardAutoOpened(this)
                SetupWizardActivity.open(this)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isUiReady()) {
            handlePushActionIntent(intent)
        }
    }

    private fun handlePushActionIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val action = PushConfig.resolveIntentAction(
            extraPushAction = intent.getStringExtra(PushConfig.EXTRA_PUSH_ACTION),
            rawDataAction = intent.getStringExtra("action")
        ) ?: return false
        intent.removeExtra(PushConfig.EXTRA_PUSH_ACTION)
        intent.removeExtra("action")
        return when (action) {
            PushConfig.ACTION_COMMUNITY -> {
                v7OpenAjustes(AjustesPage.COMMUNITY)
                refreshV7Community(force = true)
                true
            }
            PushConfig.ACTION_REFERRAL -> {
                v7OpenAjustes(AjustesPage.REFERRAL)
                refreshV7Referral(force = true)
                true
            }
            PushConfig.ACTION_PLANS -> {
                AccountActivity.open(this, locked = false, screen = AccountActivity.SCREEN_PLANS)
                true
            }
            else -> false
        }
    }

    private var deferFirstRunDialogsOnce = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::binding.isInitialized) return
        outState.putInt(STATE_SELECTED_TAB, binding.bottomNav.selectedItemId)
        outState.putBoolean(STATE_VISUAL_EXPANDED, binding.layoutVisualCustomizationContent.isVisible)
        outState.putBoolean(STATE_STREETS_EXPANDED, binding.layoutStreetListsContent.isVisible)
        outState.putBoolean(STATE_LOGS_EXPANDED, binding.layoutLogsDiagnosticContent.isVisible)
        outState.putInt(STATE_SCROLL_Y, binding.rootScrollView.scrollY)
        outState.putInt(STATE_GANHOS_SEGMENT, ganhosActiveSegment)
        outState.putInt(STATE_AJUSTES_SUB_TAB, ajustesSubTab)
        outState.putInt(STATE_AJUSTES_PRESET_TAB, ajustesPresetGuideTab)
        outState.putString(STATE_AJUSTES_PAGE, v7.ajustesPage.name)
    }

    private fun restoreUiState(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        ganhosActiveSegment = savedInstanceState.getInt(STATE_GANHOS_SEGMENT, 0)
        ajustesSubTab = savedInstanceState.getInt(STATE_AJUSTES_SUB_TAB, 0)
        ajustesPresetGuideTab = savedInstanceState.getInt(STATE_AJUSTES_PRESET_TAB, -1)
        v7.ajustesPage = savedInstanceState.getString(STATE_AJUSTES_PAGE)
            ?.let { runCatching { AjustesPage.valueOf(it) }.getOrNull() }
            ?: AjustesPage.HUB
        v7.ajustesKeepPageOnce = v7.ajustesPage != AjustesPage.HUB
        applyGanhosSegmentUi()
        applyAjustesSubTabUi()
        if (::binding.isInitialized) refreshV4Cockpit()
        val tabId = savedInstanceState.getInt(STATE_SELECTED_TAB, 0)
        if (tabId != 0) {
            binding.root.selectTabSilently(tabId)
        }
        syncV7BackHandler()
        val visualExpanded = savedInstanceState.getBoolean(STATE_VISUAL_EXPANDED, true)
        binding.layoutVisualCustomizationContent.visibility = if (visualExpanded) View.VISIBLE else View.GONE
        UiPolish.rotateArrow(binding.txtVisualToggleArrow, expanded = visualExpanded)
        if (savedInstanceState.getBoolean(STATE_STREETS_EXPANDED, false)) {
            binding.layoutStreetListsContent.visibility = View.VISIBLE
            UiPolish.rotateArrow(binding.txtStreetListsToggleArrow, expanded = true)
        }
        if (savedInstanceState.getBoolean(STATE_LOGS_EXPANDED, false)) {
            binding.layoutLogsDiagnosticContent.visibility = View.VISIBLE
            UiPolish.rotateArrow(binding.txtLogsDiagnosticToggleArrow, expanded = true)
        }
        val scrollY = savedInstanceState.getInt(STATE_SCROLL_Y, 0)
        if (scrollY > 0) {
            binding.rootScrollView.post { binding.rootScrollView.scrollTo(0, scrollY) }
        }
    }

    override fun onStop() {
        super.onStop()
        // Saiu da tela: manda para a conta o que mudou (zonas, ganhos, registros)
        com.ligeirinho.filtrocorridas.account.SyncManager.syncInBackground(this)
    }

    override fun onPause() {
        super.onPause()
        previewOverlay?.hideBanner()
        stopVoiceTestIfRunning()
        StandaloneAdbBridge.stopConnectAutoMonitor()
    }

    override fun onDestroy() {
        ShizukuTapBridge.clearStatusCallback()
        voiceTestListener?.release()
        voiceTestListener = null
        heroPulseAnims.forEach { it.cancel() }
        heroPulseAnims.clear()
        super.onDestroy()
    }

    internal var previewOverlay: OverlayManager? = null
    internal var voiceTestListener: com.ligeirinho.filtrocorridas.voice.OfflineVoiceListener? = null
    internal var pendingVoiceAutoEnable: Boolean = false

    private fun updateTrialBanner() {
        if (!::binding.isInitialized) return
        val st = AccountGate.state(this)
        if (st?.status == "trial") {
            val days = AccountUi.daysLeft(st.until)
            binding.txtTrialBannerTitle.text = getString(R.string.painel_teste_gratis_faltam_ate, days, if (days == 1L) "dia" else "dias", AccountUi.date(st.until))
            binding.txtTrialBannerSub.text = getString(R.string.painel_recursos_liberados_assine_agora_e)
            binding.trialBanner.visibility = View.GONE
        } else {
            binding.trialBanner.visibility = View.GONE
        }
        val hasNew = st != null && st.hasUpdate && st.latestVersionCode > com.ligeirinho.filtrocorridas.BuildConfig.VERSION_CODE
        if (hasNew && st != null) {
            val verName = st.latestVersionName.ifBlank { st.latestVersionCode.toString() }
            val isPlay = com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY
            binding.txtUpdateBannerTitle.text = "Versão $verName disponível"
            binding.txtUpdateBannerSub.text = st.updateMessage.ifBlank {
                if (isPlay) "Atualize na Google Play para ter as melhorias." else "Toque para baixar e instalar."
            }
            binding.btnUpdateBannerCta.text = getString(R.string.painel_atualizar)
            val openUpdate = View.OnClickListener {
                if (isPlay) AccountDialogs.openStoreListing(this)
                else AccountActivity.open(this, locked = false, screen = AccountActivity.SCREEN_UPDATE)
            }
            binding.updateBanner.setOnClickListener(openUpdate)
            binding.btnUpdateBannerCta.setOnClickListener(openUpdate)
            binding.updateBanner.visibility = View.GONE
        } else {
            binding.updateBanner.visibility = View.GONE
        }
        scheduleV7Render()
    }

    internal fun applyThemeMode(dark: Boolean) {
        val mode = if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        // Confere a licenca no servidor; se a conta foi bloqueada/vencida/outro celular/perfil incompleto, trava o app
        if (AccountGate.needsRefresh(this)) {
            lifecycleScope.launch {
                AccountGate.refresh(this@MainActivity)
                val st = AccountGate.state(this@MainActivity)
                if (!AccountGate.isLicensed(this@MainActivity) || st?.mustUpdate == true || st?.profileComplete == false) {
                    AccountActivity.open(this@MainActivity, locked = true)
                    finish()
                } else {
                    updateTrialBanner()
                    AccountDialogs.maybeRemindUpdate(this@MainActivity)
                    AccountDialogs.maybeShowNotice(this@MainActivity)
                }
            }
        }
        updateTrialBanner()
        statusRechecks = 0
        loadConfigIntoUi()
        renderRideHistory(repository.getRideHistory())
        refreshV7Stats()
        updatePermissionStatus()
        maybeStartAdbAutoConnectOnResume()
        maybeRefreshStreetIndex()
        var showedResumeDialog = false
        if (deferFirstRunDialogsOnce) {
            deferFirstRunDialogsOnce = false
            showedResumeDialog = true
        } else {
            val showedVehiclePrompt = maybePromptFirstLaunchVehicle()
            val showedLocationPrompt = if (!showedVehiclePrompt) {
                maybeAskDriverLocationPermission()
            } else {
                false
            }
            showedResumeDialog = showedVehiclePrompt || showedLocationPrompt
        }
        maybeRecoverFavorites()
        maybeAskRemoveOldApp()
        val showedFavNotifPrompt = if (SetupChecks.consumeFavoriteNotifPrompt(this) && !SetupChecks.notificationsOk(this)) {
            binding.root.post { maybePromptNotificationsForFavorite() }
            true
        } else {
            false
        }
        if (!showedResumeDialog && !showedFavNotifPrompt) {
            maybePromptPushNotificationsOnce()
        }
    }

    private fun maybePromptFirstLaunchVehicle(): Boolean {
        if (repository.isVehiclePicked() || vehicleWizardPrompted) return false
        vehicleWizardPrompted = true
        binding.root.post {
            if (!isFinishing && !isDestroyed && !repository.isVehiclePicked()) {
                showVehiclePickerSheet(isFirstLaunch = true)
            }
        }
        return true
    }

    /** Favoritos recuperados na conta (copia separada no servidor): junta uma vez por abertura do app, so acrescenta. */
    /**
     * App novo (pacote com.ligeirinho.filtrocorridas): se o app antigo (com.ligeirinho.filtrocorridas) ainda estiver
     * instalado, pede para desinstalar. Os dois com a Acessibilidade ligada tocariam na mesma corrida.
     */
    private fun maybeAskRemoveOldApp() {
        if (com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY || packageName == OLD_PACKAGE || oldAppAskedThisSession) return
        val installed = runCatching { packageManager.getPackageInfo(OLD_PACKAGE, 0); true }.getOrDefault(false)
        if (!installed) return
        oldAppAskedThisSession = true
        MaterialAlertDialogBuilder(this)
            .setTitle("Desinstale o app antigo")
            .setMessage(
                "O app antigo ainda está no celular e pode tocar nas corridas junto com este.\n\n" +
                    "Seus dados já estão aqui. Toque em Desinstalar e confirme."
            )
            .setPositiveButton("Desinstalar") { _, _ ->
                runCatching {
                    startActivity(Intent(Intent.ACTION_DELETE, "package:$OLD_PACKAGE".toUri()))
                }
            }
            .setNegativeButton("Depois", null)
            .show()
    }

    private fun maybeRecoverFavorites() {
        if (favoritesRecoveryChecked) return
        favoritesRecoveryChecked = true
        lifecycleScope.launch {
            val n = suspendRunCatching { com.ligeirinho.filtrocorridas.account.SyncManager.mergeRecoveredFavorites(this@MainActivity) }
                .getOrDefault(0)
            if (n > 0) {
                Toast.makeText(this@MainActivity, resources.getQuantityString(R.plurals.painel_favoritos_recuperados, n, n), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Zonas antigas (ou redesenhadas) ganham o indice de ruas internas/divisa em segundo plano. */
    private fun maybeRefreshStreetIndex() {
        if (!StreetIndexRefresher.isStale(repository)) return
        lifecycleScope.launch {
            // Roda fora desta tela (zona por zona); aqui so espera para mostrar o resultado
            val outcome = StreetIndexRefresher.launch(repository).await() ?: return@launch
            val borderCount = (outcome.touchingStreets - outcome.internalStreets).coerceAtLeast(0)
            Toast.makeText(
                this@MainActivity,
                this@MainActivity.getString(R.string.painel_ruas_da_area_conferidas_dentro, outcome.internalStreets, borderCount),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Pede (uma unica vez) a localizacao "o tempo todo", usada so como prova extra do embarque. */
    private fun maybeAskDriverLocationPermission(): Boolean {
        if (DriverLocationProvider.hasPermission(this)) return false
        val prefs = getPreferences(Context.MODE_PRIVATE)
        if (prefs.getBoolean(PREF_DRIVER_LOC_ASKED, false)) return false
        prefs.edit { putBoolean(PREF_DRIVER_LOC_ASKED, true) }
        MaterialAlertDialogBuilder(this)
            .setTitle("Permitir a localização?")
            .setIcon(UiPolish.icon(this, R.drawable.ic_place, R.color.acc_blue_on))
            .setMessage(
                "Com ela, o app confirma melhor os embarques sem número quando você está dentro da sua área.\n\n" +
                    "Na tela seguinte, escolha “Permitir o tempo todo”."
            )
            .setPositiveButton("Permitir") { _, _ -> requestDriverLocationPermission() }
            .setNegativeButton("Agora não", null)
            .show()
        return true
    }

    /** "Receber zonas": escolhe o arquivo .json (ex.: baixado do WhatsApp) e pergunta se junta ou substitui. */
    private val zoneFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        ZoneShareUi.importFromUri(this, repository, uri) { imported ->
            if (imported) {
                loadConfigIntoUi()
                maybeRefreshStreetIndex()
            }
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        val autoEnable = pendingVoiceAutoEnable
        pendingVoiceAutoEnable = false
        if (ok) {
            if (autoEnable) {
                if (com.ligeirinho.filtrocorridas.voice.VoiceModelManager.isInstalled(this)) {
                    updateVoiceConfig { it.copy(voiceCommandsEnabled = true) }
                    v7Toast("Comando por voz ativado!")
                } else {
                    startVoiceModelDownload(autoEnableAfter = true)
                }
            } else {
                scheduleV7Render()
                v7Toast("Microfone liberado!")
            }
        } else {
            scheduleV7Render()
            if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                openAppMicSettings()
            } else {
                v7Toast("Microfone não liberado.")
            }
        }
    }

    internal fun requestMicPermissionNow() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private val pushNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        if (ok) {
            PushRegistrar.ensureNotificationChannel(applicationContext)
            PushRegistrar.syncIfNeeded(applicationContext, force = true)
        }
        // Pedido leve (padrao Play Store): se o motorista recusar, NAO abre Configuracoes a forca.
        updatePermissionStatus()
    }

    /**
     * Pedido discreto (uma unica vez, Android 13+) de POST_NOTIFICATIONS para avisos oficiais/novidades.
     * Nunca empilha com o setup inicial, oferece "Agora nao" e persiste dispensa sem jogar nas Configuracoes.
     */
    private fun maybePromptPushNotificationsOnce() {
        if (isFinishing || isDestroyed) return
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val prefs = getPreferences(Context.MODE_PRIVATE)
        val alreadyPrompted = prefs.getBoolean(PREF_PUSH_NOTIF_PROMPTED, false)
        if (!PushRegistrar.shouldShowNotificationPrompt(
                sdkInt = Build.VERSION.SDK_INT,
                alreadyGranted = granted,
                alreadyPrompted = alreadyPrompted,
                vehiclePicked = repository.isVehiclePicked(),
                otherDialogShown = false
            )
        ) {
            return
        }
        prefs.edit { putBoolean(PREF_PUSH_NOTIF_PROMPTED, true) }
        binding.root.post {
            if (isFinishing || isDestroyed) return@post
            MaterialAlertDialogBuilder(this)
                .setTitle("Receber avisos do Ligeirinho?")
                .setMessage(
                    "Ative as notificações para receber comunicados importantes, novidades do app e alertas de atualização."
                )
                .setPositiveButton("Ativar avisos") { _, _ ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pushNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                .setNegativeButton("Agora não", null)
                .show()
        }
    }

    private var notifPermLaunchAtMs = 0L
    private var fgLocPermLaunchAtMs = 0L
    private var bgLocPermLaunchAtMs = 0L

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        if (ok) {
            PushRegistrar.ensureNotificationChannel(applicationContext)
            PushRegistrar.syncIfNeeded(applicationContext)
        } else {
            val prefs = getPreferences(Context.MODE_PRIVATE)
            val elapsed = System.currentTimeMillis() - notifPermLaunchAtMs
            val askedBefore = prefs.getBoolean(PREF_NOTIF_DENIED_ONCE, false)
            val rationale = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
            when {
                rationale -> {
                    prefs.edit { putBoolean(PREF_NOTIF_DENIED_ONCE, true) }
                    Toast.makeText(
                        this,
                        "Notificações não liberadas. Você pode ativar quando quiser.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && (askedBefore || elapsed < 400L) -> {
                    val hint = "As notificações foram bloqueadas pelo Android. Ative em Configurações > Notificações."
                    Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
                    SetupChecks.open(this, SetupChecks.notificationIntents(this), hint)
                }
                else -> {
                    Toast.makeText(this, "Notificações não liberadas.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        updatePermissionStatus()
    }

    internal fun requestOptionalNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLaunchAtMs = System.currentTimeMillis()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            SetupChecks.open(
                this,
                SetupChecks.notificationIntents(this),
                "Ative as notificações do Ligeirinho em Configurações > Notificações."
            )
        }
    }

    internal fun maybePromptNotificationsForFavorite() {
        if (SetupChecks.notificationsOk(this) || isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Ligar avisos dos favoritos?")
            .setMessage(
                "Para o Ligeirinho avisar 30, 20 e 10 minutos antes do horário desse passageiro fixo, libere as notificações."
            )
            .setPositiveButton("Liberar notificações") { _, _ -> requestOptionalNotifications() }
            .setNegativeButton("Agora não", null)
            .show()
    }

    private fun maybePromptUberSetupOnEnable() {
        val cached = lastSnapshot
        if (cached != null) {
            if (!cached.uberTapReady || cached.lastTapRefused) showUberSetupPromptDialog()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val ready = StandaloneAdbBridge.isDaemonAlive(applicationContext) ||
                ShizukuTapBridge.state(applicationContext) == ShizukuTapBridge.State.ACTIVE
            withContext(Dispatchers.Main) {
                if (!ready && !isFinishing && !isDestroyed) showUberSetupPromptDialog()
            }
        }
    }

    private fun showUberSetupPromptDialog() {
        if (isFinishing || isDestroyed) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Configurar a Uber")
            .setMessage(
                "Para aceitar e recusar corridas sozinho na Uber, faça uma configuração rápida (uma vez só). " +
                    "Sem ela, o app apenas mostra o card na Uber."
            )
            .setPositiveButton("Configurar agora") { _, _ ->
                SetupWizardActivity.open(this, focusUber = true)
            }
            .setNegativeButton("Depois", null)
            .show()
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
                    Toast.makeText(
                        this,
                        "Para confirmar embarques em segundo plano, escolha “Permitir o tempo todo”.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                askedBefore || elapsed < 400L -> {
                    val hint = "Abra Permissões > Localização > Permitir o tempo todo."
                    Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
                    SetupChecks.open(this, SetupChecks.appDetailsIntents(this), hint)
                }
                else -> {
                    Toast.makeText(this, "Localização em segundo plano não liberada.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        updatePermissionStatus()
    }

    private fun launchBackgroundLocationPermission() {
        bgLocPermLaunchAtMs = System.currentTimeMillis()
        backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    private val foregroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionStatus()
        val fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val backgroundGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (fineGranted && !backgroundGranted) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Último passo")
                .setMessage("Na próxima tela, escolha “Permitir o tempo todo”.")
                .setPositiveButton("Abrir") { _, _ -> launchBackgroundLocationPermission() }
                .setNegativeButton("Agora não", null)
                .show()
        } else if (!fineGranted) {
            val prefs = getPreferences(Context.MODE_PRIVATE)
            val elapsed = System.currentTimeMillis() - fgLocPermLaunchAtMs
            val askedBefore = prefs.getBoolean(PREF_FG_LOC_DENIED_ONCE, false)
            val rationaleFine = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
            val rationaleCoarse = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
            when {
                coarseGranted -> {
                    if (rationaleFine) {
                        prefs.edit { putBoolean(PREF_FG_LOC_DENIED_ONCE, true) }
                        Toast.makeText(
                            this,
                            "Ative a localização precisa para confirmar ruas na divisa.",
                            Toast.LENGTH_LONG
                        ).show()
                    } else if (askedBefore || elapsed < 400L) {
                        val hint = "Abra Permissões > Localização > Permitir o tempo todo (com localização precisa)."
                        Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
                        SetupChecks.open(this, SetupChecks.appDetailsIntents(this), hint)
                    } else {
                        Toast.makeText(
                            this,
                            "Ative a localização precisa para confirmar ruas na divisa.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                rationaleFine || rationaleCoarse -> {
                    prefs.edit { putBoolean(PREF_FG_LOC_DENIED_ONCE, true) }
                    Toast.makeText(
                        this,
                        "Localização não liberada. Ela ajuda a confirmar embarques e ruas na divisa.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                askedBefore || elapsed < 400L -> {
                    val hint = "A localização foi bloqueada pelo Android. Abra Permissões > Localização > Permitir o tempo todo."
                    Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
                    SetupChecks.open(this, SetupChecks.appDetailsIntents(this), hint)
                }
                else -> {
                    Toast.makeText(this, "Localização não liberada.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    internal fun requestDriverLocationPermission() = Disclosures.location(this) { requestDriverLocationPermissionNow() }

    private fun requestDriverLocationPermissionNow() {
        val fineGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fineGranted) {
            fgLocPermLaunchAtMs = System.currentTimeMillis()
            foregroundLocationLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        } else {
            launchBackgroundLocationPermission()
        }
    }

    internal var isUpdatingUi = false
    internal var ganhosActiveSegment = 0
    internal var ajustesSubTab = 0
    internal var ajustesPresetGuideTab = -1
    internal var vehicleWizardPrompted = false
    // Quantas corridas do historico aparecem na tela (abre de 30 em 30 no "Mostrar mais")
    internal var historyShown = 15
    internal var historyFilter = "ALL"
    internal val HISTORY_PAGE = 30

    internal fun loadConfigIntoUi() {
        isUpdatingUi = true
        val config = repository.load()
        currentPolygon = config.polygonPoints
        currentMapZones = config.mapZones
        currentAutoAcceptInterZoneIds = config.autoAcceptInterZoneIds

        binding.switchEnabled.isChecked = config.isEnabled
        binding.switchFloatingBtn.isChecked = config.floatingButtonEnabled
        binding.groupFloatingSize.check(
            when (config.floatingButtonSize) { 0 -> R.id.btnFloatingSizeP; 2 -> R.id.btnFloatingSizeG; else -> R.id.btnFloatingSizeM }
        )
        binding.groupFloatingMode.check(
            if (config.floatingButtonAlwaysOnTop) R.id.btnFloatingModeAlways else R.id.btnFloatingModeDriver
        )
        binding.switchFavAlerts.isChecked = config.favoriteAlertsEnabled
        binding.switchAutoReject.isChecked = config.autoRejectEnabled
        binding.switchAutoAccept.isChecked = config.autoAcceptInsideArea
        currentAutoAcceptDelaySeconds = config.effectiveAutoAcceptDelaySeconds()
        currentAutoRejectDelaySeconds = config.effectiveAutoRejectDelaySeconds()
        binding.switchAutoContinue.isChecked = config.autoClickContinueEnabled
        binding.switchHumanDelay.isChecked = config.humanDelayEnabled

        binding.switchZonesEnabled.isChecked = config.zonesEnabled
        binding.switchRequireBoth.isChecked = config.requireBothPickupAndDropoff
        binding.switchRequireSameZone.isChecked = config.allowInterZoneRides
        binding.switchAutoAcceptInterZone.isChecked = config.autoAcceptInterZone
        refreshInterZoneAutoAcceptUi()
        binding.switchYellowOutside.isChecked = config.yellowCardOutsideAreaEnabled
        binding.switchIntoArea.isChecked = config.acceptRidesIntoArea
        binding.switchAvBrasilOdd.isChecked = config.avBrasilOddSideOnly
        binding.switchRejectRiskBadge.isChecked = config.reject99RiskAreaBadge
        binding.switchRejectUncertain.isChecked = config.rejectUncertainLocation

        // Só as ruas que você digitou; as ruas tiradas do mapa das zonas não aparecem aqui
        binding.edtAllowed.setText(config.manualAllowedStreets.joinToString("\n"))
        binding.edtBlocked.setText(config.blockedKeywords.joinToString("\n"))

        binding.switchFilterTotalDist.isChecked = config.filterByTotalDistEnabled
        binding.edtMaxTotalDist.setNumber(config.maxTotalDistanceKm)
        binding.switchFilterMinPrice.isChecked = config.filterByMinPriceEnabled
        binding.edtMinRidePrice.setNumber(config.minRidePrice)

        binding.switchFilterPickupDist.isChecked = config.filterByPickupDistEnabled
        binding.edtMaxPickupDist.setNumber(config.maxPickupDistanceKm)

        binding.switchFilterRating.isChecked = config.filterByRatingEnabled
        binding.edtMinRating.setNumber(config.minRating)
        binding.switchRejectNewPassenger.isChecked = config.rejectNewPassenger

        binding.switchFilterHourly.isChecked = config.filterByHourlyRateEnabled
        binding.edtMinHourly.setNumber(config.minHourlyRate)
        binding.switchFilterPricePerKm.isChecked = config.filterByPricePerKmEnabled
        binding.edtMinPricePerKm.setText(String.format(java.util.Locale.US, "%.2f", config.minPricePerKm))
        binding.switchZoneCardColors.isChecked = config.zoneCardColorsEnabled
        binding.btnEditZoneColors.visibility = if (config.zoneCardColorsEnabled) View.VISIBLE else View.GONE
        binding.edtOffButtonMinutes.setNumber(config.offButtonMinutes)
        binding.switchUberCustomHourly.isChecked = config.uberCustomHourlyEnabled
        binding.edtUberMinHourly.setNumber(config.uberMinHourlyRate)
        binding.switchNegociaHourly.isChecked = config.negociaHourlyEnabled
        binding.edtNegociaMinHourly.setNumber(config.negociaMinHourlyRate)
        val effRouteAction = config.effectiveTrafficRouteAction()
        val effTimeAction = config.effectiveTrafficTimeAction()
        currentTrafficRouteAction = effRouteAction
        currentTrafficRouteMarginMeters = config.effectiveTrafficRouteMarginMeters()
        currentTrafficTimeAction = effTimeAction
        currentTrafficTimeMarginMinutes = config.effectiveTrafficTimeMarginMinutes()
        binding.switchTrafficCheck.isChecked = effRouteAction != FilterConfig.TRAFFIC_ACTION_ACCEPT
        binding.switchTrafficTimeCheck.isChecked = effTimeAction != FilterConfig.TRAFFIC_ACTION_ACCEPT
        binding.edtTrafficMinKm.setNumber(config.trafficMinTotalKm)
        binding.groupTrafficVehicle.check(if (config.trafficVehicle == "car") R.id.btnVehicleCar else R.id.btnVehicleMoto)
        binding.switchUseNetHourlyRate.isChecked = config.useNetHourlyRate

        currentFuelType = config.fuelType
        binding.switchFuelEnabled.isChecked = config.fuelCostEnabled
        binding.edtFuelPrice.setText(String.format(Locale.US, "%.2f", config.fuelPricePerUnit))
        binding.edtKmPerUnit.setText(String.format(Locale.US, "%.1f", config.kmPerUnit))
        updateFuelUiLabels(config)

        binding.switchDebug.isChecked = config.debugMode
        binding.switchXrayDiagnostic.isChecked = config.xrayDiagnosticEnabled
        binding.switchXrayDiagnostic.isEnabled = config.debugMode
        binding.switchSaveRideScreenshots.isChecked = config.saveRideScreenshotsEnabled
        binding.edtMaxRideHistory.setNumber(config.maxRideHistory)
        updateRideShotsStatsUi()

        binding.switchModule99.isChecked = config.nineNineModuleEnabled
        binding.switchModuleUber.isChecked = config.uberModuleEnabled
        binding.switchDualConflictGuard.isChecked = config.dualConflictGuardEnabled
        binding.switchChainApps.isChecked = config.chainAcrossAppsEnabled
        binding.edtChainMaxWait.setNumber(config.chainMaxWaitMin)
        if (config.dualConflictPolicy == DualConflictPolicy.AUTO_REJECT_OTHER_APP) {
            binding.rbDualAutoRejectOther.isChecked = true
        } else {
            binding.rbDualBlockAutoAccept.isChecked = true
        }
        refreshDualConflictUiState()
        binding.switchRejectUberStops.isChecked = config.rejectUberMultiStopRides
        binding.switchShowRideBanner.isChecked = config.showRideInfoBannerEnabled
        binding.edtBannerDurationSec.setNumber(config.bannerAutoHideSeconds)
        binding.switchDarkTheme.isChecked = config.darkThemeEnabled
        refreshVisualControls(config)
        val favCount = repository.getFavorites().size
        binding.btnOpenFavorites.text = if (favCount > 0) "Ver passageiros fixos ($favCount)" else getString(R.string.main_btn_favorites)

        updateZoneStatusText(config.mapZones, config.allowedKeywords.size)
        refreshV4Cockpit()
        isUpdatingUi = false
        scheduleV7Render()
    }

    /** Desligar as zonas muda muito o que o app aceita sozinho: confirma antes. */
    private fun confirmZonesOff() {
        var confirmed = false
        val revert = {
            if (!confirmed) {
                isUpdatingUi = true
                binding.switchZonesEnabled.isChecked = true
                isUpdatingUi = false
                scheduleV7Render()
            }
        }
        lateinit var sheet: V7Sheet
        sheet = V7Sheet(this) { c ->
            title(
                c,
                "Desligar as zonas?",
                "O app deixa de aceitar sozinho e só recusa o que foge dos seus filtros de preço, distância e nota. " +
                    "Você decide o resto.\n\nSuas zonas ficam guardadas: é só ligar de novo."
            )
            twoButtons(
                c,
                v.button("Cancelar", V7.Btn.GHOST) { sheet.close() },
                v.button("Desligar zonas", V7.Btn.DANGER_FILL) {
                    confirmed = true
                    sheet.close()
                    saveConfigFromUi(silent = true)
                    updateZoneStatusText(currentMapZones, repository.load().allowedKeywords.size)
                    v7Toast(getString(R.string.painel_zonas_desligadas_o_app_so))
                },
                topDp = 18f
            )
        }
        sheet.onClosed = { revert() }
        sheet.show()
    }

    private fun updateZoneStatusText(zones: List<MapZone>, streetsCount: Int) {
        val allowedCount = zones.count { it.mode == ZoneMode.ALLOWED }
        val blockedCount = zones.count { it.mode == ZoneMode.BLOCKED }
        val zonesOff = !binding.switchZonesEnabled.isChecked

        binding.txtPolygonStatus.text = if (zonesOff) {
            if (zones.size == 1) "Zonas desligadas. Sua zona fica guardada para quando você ligar de novo."
            else "Zonas desligadas. Suas ${zones.size} zonas ficam guardadas para quando você ligar de novo."
        } else if (zones.isNotEmpty()) {
            "Área pronta: " + resources.getQuantityString(R.plurals.painel_area_zonas_liberadas, allowedCount, allowedCount) +
                " e " + resources.getQuantityString(R.plurals.painel_area_zonas_proibidas, blockedCount, blockedCount) + "."
        } else if (streetsCount > 0) {
            "Usando a sua lista de $streetsCount ruas. Desenhe no mapa para o app acertar mais."
        } else {
            "Você ainda não desenhou sua área. Toque em “Abrir o mapa” para começar."
        }
        binding.txtPolygonStatus.setCompoundDrawablesRelative(
            UiPolish.icon(this, if (zones.isNotEmpty() && !zonesOff) R.drawable.ic_check_circle else R.drawable.ic_info,
                if (zones.isNotEmpty() && !zonesOff) R.color.st_ok else R.color.st_warn)?.apply { setBounds(0, 0, dp(18), dp(18)) },
            null, null, null
        )
        binding.txtPolygonStatus.compoundDrawablePadding = dp(8)
    }

    private fun setupListeners() {
        // Botao flutuante: tamanho e quando aparece (salvam na hora; o servico redesenha no proximo ciclo)
        binding.groupFloatingSize.addOnButtonCheckedListener { _, id, checked ->
            if (!checked || isUpdatingUi) return@addOnButtonCheckedListener
            val size = when (id) { R.id.btnFloatingSizeP -> 0; R.id.btnFloatingSizeG -> 2; else -> 1 }
            repository.save(repository.load().copy(floatingButtonSize = size))
        }
        binding.groupFloatingMode.addOnButtonCheckedListener { _, id, checked ->
            if (!checked || isUpdatingUi) return@addOnButtonCheckedListener
            repository.save(repository.load().copy(floatingButtonAlwaysOnTop = id == R.id.btnFloatingModeAlways))
        }
        binding.btnEarnings.setOnClickListener {
            startActivity(Intent(this, EarningsActivity::class.java))
        }

        binding.btnAccount.setOnClickListener {
            AccountActivity.open(this, locked = false)
        }
        binding.btnWhatsNew.setOnClickListener {
            val intent = Intent(this, WhatsNewActivity::class.java).apply {
                putExtra(WhatsNewActivity.EXTRA_FROM_MAIN, true)
            }
            startActivity(intent)
        }

        binding.headerStreetLists.setOnClickListener {
            val isVisible = binding.layoutStreetListsContent.isVisible
            binding.layoutStreetListsContent.visibility = if (isVisible) View.GONE else View.VISIBLE
            UiPolish.rotateArrow(binding.txtStreetListsToggleArrow, expanded = !isVisible)
        }

        binding.headerVisualCustomization.setOnClickListener {
            val isVisible = binding.layoutVisualCustomizationContent.isVisible
            binding.layoutVisualCustomizationContent.visibility = if (isVisible) View.GONE else View.VISIBLE
            UiPolish.rotateArrow(binding.txtVisualToggleArrow, expanded = !isVisible)
        }

        binding.headerLogsDiagnostic.setOnClickListener {
            val isVisible = binding.layoutLogsDiagnosticContent.isVisible
            binding.layoutLogsDiagnosticContent.visibility = if (isVisible) View.GONE else View.VISIBLE
            UiPolish.rotateArrow(binding.txtLogsDiagnosticToggleArrow, expanded = !isVisible)
        }

        binding.btnSetupWizard.setOnClickListener {
            SetupWizardActivity.open(this)
        }

        binding.btnAccessibilitySettings.setOnClickListener {
            Disclosures.accessibility(this) {
                SetupChecks.open(this, SetupChecks.accessibilityIntents(this), SetupChecks.brandGuide().accessibilityPath)
            }
        }

        binding.btnOverlaySettings.setOnClickListener {
            SetupChecks.open(
                this,
                SetupChecks.overlayIntents(this),
                "Ative “Sobrepor a outros apps” para o Ligeirinho."
            )
        }

        binding.btnStandaloneAdb.setOnClickListener {
            handleStandaloneAdbClick()
        }

        binding.btnShizukuSettings.setOnClickListener {
            when {
                !ShizukuTapBridge.isInstalled(this) -> {
                    val marketIntent = Intent(
                        Intent.ACTION_VIEW,
                        "market://details?id=${ShizukuTapBridge.SHIZUKU_PACKAGE}".toUri()
                    )
                    runCatching { startActivity(marketIntent) }.onFailure {
                        startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                "https://play.google.com/store/apps/details?id=${ShizukuTapBridge.SHIZUKU_PACKAGE}".toUri()
                            )
                        )
                    }
                }
                !ShizukuTapBridge.isBinderAlive() -> {
                    val launchIntent = packageManager.getLaunchIntentForPackage(ShizukuTapBridge.SHIZUKU_PACKAGE)
                    if (launchIntent != null) {
                        startActivity(launchIntent)
                        Toast.makeText(this, R.string.painel_toque_em_iniciar_no_shizuku,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                !ShizukuTapBridge.hasPermission() -> {
                    if (ShizukuTapBridge.isPermissionDenied()) {
                        // Negado com "nao perguntar de novo": o pedido nao aparece mais, so dentro do Shizuku
                        packageManager.getLaunchIntentForPackage(ShizukuTapBridge.SHIZUKU_PACKAGE)?.let { startActivity(it) }
                        Toast.makeText(this, R.string.painel_no_shizuku_abra_apps_autorizados,
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        ShizukuTapBridge.requestPermission()
                    }
                }
                else -> {
                    ShizukuTapBridge.ensureBound(this)
                    updatePermissionStatus()
                    val msg = if (ShizukuTapBridge.isServiceConnected()) "Shizuku ligado para a Uber." else "Shizuku autorizado. Conectando…"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnOpenFavorites.setOnClickListener {
            startActivity(Intent(this, FavoritesActivity::class.java))
        }

        binding.btnOpenMap.setOnClickListener {
            if (!repository.isGoHomeActive() && repository.loadActiveZonePresetId() == com.ligeirinho.filtrocorridas.model.PresetDefaults.FREE_CITY_ZONE_ID) {
                val target = repository.loadZonePresets().firstOrNull { !it.isFreeCity }
                if (target != null) {
                    applyZonePreset(target.copy(zonesEnabled = true), showToast = false)
                }
            }
            saveConfigFromUi(silent = true)
            mapLauncher.launch(Intent(this, MapAreaActivity::class.java))
        }

        // Trocar zonas com outro motorista (WhatsApp)
        binding.btnShareZones.setOnClickListener {
            saveConfigFromUi(silent = true)
            ZoneShareUi.shareMyZones(this, repository)
        }
        binding.btnImportZones.setOnClickListener {
            saveConfigFromUi(silent = true)
            zoneFileLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*"))
        }

        binding.btnSave.setOnClickListener {
            saveConfigFromUi(silent = false)
            binding.saveBar.visibility = View.GONE
        }

        // V7: os campos digitados ficam escondidos; cada valor e escolhido no teclado numerico do V7 e salvo
        // na hora (v7SetNumber). A barra antiga "Salvar alterações" nao aparece mais (antes ela surgia sozinha
        // quando o Android devolvia o texto dos campos ao trocar o tema).
        val dirtyWatcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        }
        listOf(
            binding.edtAllowed,
            binding.edtBlocked,
            binding.edtMaxTotalDist,
            binding.edtMinRidePrice,
            binding.edtMaxPickupDist,
            binding.edtMinRating,
            binding.edtMinHourly,
            binding.edtMinPricePerKm,
            binding.edtUberMinHourly,
            binding.edtNegociaMinHourly,
            binding.edtTrafficMinKm,
            binding.edtFuelPrice,
            binding.edtKmPerUnit,
            binding.edtOffButtonMinutes,
            binding.edtChainMaxWait,
            binding.edtBannerDurationSec,
            binding.edtMaxRideHistory
        ).forEach { it.addTextChangedListener(dirtyWatcher) }

        binding.btnClearRideScreenshots.setOnClickListener {
            val (count, _) = ConfigRepository.getRideScreenshotsStats(this)
            MaterialAlertDialogBuilder(this)
                .setTitle("Apagar as fotos salvas?")
                .setIcon(UiPolish.icon(this, R.drawable.ic_delete, R.color.st_bad))
                .setMessage(
                    if (count > 0) {
                        if (count == 1) "Apaga a foto guardada no celular. Não dá para desfazer."
                        else "Apaga as $count fotos guardadas no celular. Não dá para desfazer."
                    } else {
                        "Não há fotos guardadas. Quer limpar as fotos da lista do histórico?"
                    }
                )
                .setPositiveButton("Apagar") { _, _ ->
                    val removed = repository.clearAllRideScreenshots()
                    renderRideHistory(repository.getRideHistory())
                    updateRideShotsStatsUi()
                    Toast.makeText(
                        this,
                        when {
                            removed == 1 -> "1 foto apagada."
                            removed > 1 -> "$removed fotos apagadas."
                            else -> "Fotos apagadas."
                        },
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        binding.btnClearLogs.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Apagar os registros?")
                .setIcon(UiPolish.icon(this, R.drawable.ic_delete, R.color.st_bad))
                .setMessage("Apaga os registros da tela e do celular.")
                .setPositiveButton("Apagar") { _, _ ->
                    ConfigRepository.clearLogs(this)
                    Toast.makeText(this, R.string.painel_logs_apagados, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        binding.btnExportLogs.setOnClickListener {
            exportAndShareLogs()
        }

        val allSwitches = listOf(
            binding.switchEnabled,
            binding.switchFloatingBtn,
            binding.switchFavAlerts,
            binding.switchAutoReject,
            binding.switchAutoAccept,
            binding.switchAutoContinue,
            binding.switchHumanDelay,
            binding.switchModule99,
            binding.switchModuleUber,
            binding.switchDualConflictGuard,
            binding.switchChainApps,
            binding.switchRejectUberStops,
            binding.switchUberCustomHourly,
            binding.switchNegociaHourly,
            binding.switchTrafficCheck,
            binding.switchTrafficTimeCheck,
            binding.switchShowRideBanner,
            binding.switchZonesEnabled,
            binding.switchRequireBoth,
            binding.switchYellowOutside,
            binding.switchIntoArea,
            binding.switchAvBrasilOdd,
            binding.switchRejectRiskBadge,
            binding.switchRejectUncertain,
            binding.switchFilterTotalDist,
            binding.switchFilterMinPrice,
            binding.switchFilterPickupDist,
            binding.switchFilterRating,
            binding.switchRejectNewPassenger,
            binding.switchFilterHourly,
            binding.switchFilterPricePerKm,
            binding.switchUseNetHourlyRate,
            binding.switchFuelEnabled,
            binding.switchSaveRideScreenshots,
            binding.switchDebug,
            binding.switchXrayDiagnostic
        )
        allSwitches.forEach { sw ->
            sw.setOnCheckedChangeListener { _, _ ->
                if (!isUpdatingUi) {
                    UiPolish.tick(sw)
                    if (sw == binding.switchFilterTotalDist && binding.switchFilterTotalDist.isChecked) {
                        if (!validateInterZoneDistanceOrWarn()) return@setOnCheckedChangeListener
                    }
                    if (sw == binding.switchModule99 ||
                        sw == binding.switchModuleUber ||
                        sw == binding.switchDualConflictGuard ||
                        sw == binding.switchChainApps
                    ) {
                        refreshDualConflictUiState()
                    }
                    if (sw == binding.switchDebug) {
                        binding.switchXrayDiagnostic.isEnabled = binding.switchDebug.isChecked
                    }
                    if (sw == binding.switchTrafficCheck) {
                        currentTrafficRouteAction = if (binding.switchTrafficCheck.isChecked) {
                            if (currentTrafficRouteAction == FilterConfig.TRAFFIC_ACTION_REJECT) FilterConfig.TRAFFIC_ACTION_REJECT
                            else FilterConfig.TRAFFIC_ACTION_DECIDE
                        } else {
                            FilterConfig.TRAFFIC_ACTION_ACCEPT
                        }
                    }
                    if (sw == binding.switchTrafficTimeCheck) {
                        currentTrafficTimeAction = if (binding.switchTrafficTimeCheck.isChecked) {
                            if (currentTrafficTimeAction == FilterConfig.TRAFFIC_ACTION_REJECT) FilterConfig.TRAFFIC_ACTION_REJECT
                            else FilterConfig.TRAFFIC_ACTION_DECIDE
                        } else {
                            FilterConfig.TRAFFIC_ACTION_ACCEPT
                        }
                    }
                    if (sw == binding.switchZonesEnabled) {
                        if (!binding.switchZonesEnabled.isChecked) {
                            confirmZonesOff()
                            return@setOnCheckedChangeListener
                        }
                        if (!repository.isGoHomeActive() && repository.loadActiveZonePresetId() == com.ligeirinho.filtrocorridas.model.PresetDefaults.FREE_CITY_ZONE_ID) {
                            val target = repository.loadZonePresets().firstOrNull { !it.isFreeCity }
                            if (target != null) {
                                applyZonePreset(target.copy(zonesEnabled = true), showToast = false)
                                Toast.makeText(this, "Zonas ligadas: região ${target.name} ativa.", Toast.LENGTH_SHORT).show()
                                return@setOnCheckedChangeListener
                            }
                        }
                        saveConfigFromUi(silent = true)
                        updateZoneStatusText(currentMapZones, repository.load().allowedKeywords.size)
                        Toast.makeText(this, R.string.painel_zonas_ligadas_o_app_volta, Toast.LENGTH_SHORT).show()
                        return@setOnCheckedChangeListener
                    }
                    saveConfigFromUi(silent = true)
                    if (sw == binding.switchModule99 || sw == binding.switchModuleUber) {
                        updatePermissionStatus()
                        scheduleV7Render()
                    }
                    if (sw == binding.switchModuleUber && binding.switchModuleUber.isChecked) {
                        maybePromptUberSetupOnEnable()
                    }
                    if (sw == binding.switchFavAlerts && binding.switchFavAlerts.isChecked) {
                        maybePromptNotificationsForFavorite()
                    }
                    if (sw == binding.switchEnabled) {
                        if (binding.switchEnabled.isChecked) {
                            // Saindo do OFF: ON de verdade (sem pausa) e religa a leitura de tela
                            repository.setRunStateQuick(com.ligeirinho.filtrocorridas.model.RunState.ON)
                            if (!com.ligeirinho.filtrocorridas.service.UberAccessibilityService.running) {
                                Disclosures.accessibility(this) {
                                    if (com.ligeirinho.filtrocorridas.setup.SetupChecks.enableOwnAccessibilityService(this)) {
                                        Toast.makeText(this, R.string.comum_filtro_ligado, Toast.LENGTH_SHORT).show()
                                    } else {
                                        SetupChecks.open(
                                            this,
                                            SetupChecks.accessibilityIntents(this),
                                            SetupChecks.brandGuide().accessibilityPath
                                        )
                                    }
                                }
                            }
                        } else {
                            Toast.makeText(this, R.string.painel_leitura_de_tela_desligada_pode, Toast.LENGTH_LONG).show()
                        }
                        refreshHero()
                    }
                    if (sw == binding.switchFuelEnabled ||
                        sw == binding.switchUseNetHourlyRate
                    ) {
                        updateFuelUiLabels(repository.load())
                    }
                }
            }
        }

        binding.btnFuelType.setOnClickListener {
            val types = FilterConfig.FUEL_TYPES.toTypedArray()
            val curIdx = types.indexOf(currentFuelType).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle("Tipo de combustível")
                .setIcon(UiPolish.icon(this, R.drawable.ic_fuel, R.color.acc_orange_on))
                .setSingleChoiceItems(types, curIdx) { dialog, which ->
                    currentFuelType = types[which]
                    saveConfigFromUi(silent = true)
                    updateFuelUiLabels(repository.load())
                    dialog.dismiss()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        fun openZoneColorPicker(onlyAdditional: Boolean) {
            val cfg = repository.load()
            val allowed = cfg.mapZones.filter { it.mode == ZoneMode.ALLOWED }
            val targets = if (onlyAdditional) allowed.drop(1) else allowed
            if (targets.isEmpty()) {
                Toast.makeText(this, R.string.painel_desenhe_pelo_menos_uma_zona, Toast.LENGTH_LONG).show()
                return
            }
            ZoneColorEditor.edit(this, cfg.mapZones, targets.map { it.id }) { colored ->
                currentMapZones = colored
                repository.save(repository.load().copy(mapZones = colored))
                Toast.makeText(this, R.string.painel_cores_das_zonas_salvas, Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnEditZoneColors.setOnClickListener {
            openZoneColorPicker(onlyAdditional = false)
        }

        binding.switchZoneCardColors.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            binding.btnEditZoneColors.visibility = if (isChecked) View.VISIBLE else View.GONE
            saveConfigFromUi(silent = true)
            scheduleV7Render()
            if (!isChecked) return@setOnCheckedChangeListener
            if (repository.load().mapZones.none { it.mode == ZoneMode.ALLOWED }) {
                openZoneColorPicker(onlyAdditional = false)
            } else {
                v7ZoneColors()
            }
        }

        binding.btnSelectInterZoneAutoAccept.setOnClickListener {
            openInterZoneAutoAcceptPicker(revertSwitchIfEmpty = false)
        }

        binding.switchAutoAcceptInterZone.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            UiPolish.tick(binding.switchAutoAcceptInterZone)
            refreshInterZoneAutoAcceptUi()
            saveConfigFromUi(silent = true)
            if (isChecked) {
                if (currentMapZones.none { it.mode == ZoneMode.ALLOWED }) {
                    openInterZoneAutoAcceptPicker(revertSwitchIfEmpty = true)
                } else {
                    v7InterZones()
                }
            }
            scheduleV7Render()
        }

        binding.switchRequireSameZone.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUi) {
                if (isChecked && !validateInterZoneDistanceOrWarn()) {
                    refreshInterZoneAutoAcceptUi()
                    return@setOnCheckedChangeListener
                }
                refreshInterZoneAutoAcceptUi()
                saveConfigFromUi(silent = true)
            }
        }

        binding.rgDualConflictPolicy.setOnCheckedChangeListener { _, _ ->
            if (!isUpdatingUi) {
                saveConfigFromUi(silent = true)
            }
        }
    }

    private fun refreshDualConflictUiState() {
        val dualActive = binding.switchModule99.isChecked && binding.switchModuleUber.isChecked
        binding.switchDualConflictGuard.isEnabled = dualActive
        val policyEnabled = dualActive && binding.switchDualConflictGuard.isChecked
        binding.rbDualBlockAutoAccept.isEnabled = policyEnabled
        binding.rbDualAutoRejectOther.isEnabled = policyEnabled
        binding.switchChainApps.isEnabled = policyEnabled
        val chainOn = policyEnabled && binding.switchChainApps.isChecked
        binding.edtChainMaxWait.isEnabled = chainOn
        binding.rowChainMaxWait.alpha = if (chainOn) 1.0f else 0.5f
        binding.txtDualConflictHint.alpha = if (dualActive) 1.0f else 0.5f
    }

    private fun refreshInterZoneAutoAcceptUi() {
        val allowInter = binding.switchRequireSameZone.isChecked
        binding.switchAutoAcceptInterZone.isEnabled = allowInter
        val showPicker = allowInter && binding.switchAutoAcceptInterZone.isChecked
        binding.btnSelectInterZoneAutoAccept.visibility = if (showPicker) View.VISIBLE else View.GONE
        if (!showPicker) return
        val allowed = currentMapZones.filter { it.mode == ZoneMode.ALLOWED }
        val chosen = allowed.filter { it.id in currentAutoAcceptInterZoneIds }
        binding.btnSelectInterZoneAutoAccept.text = when {
            allowed.isEmpty() -> "Desenhe zonas verdes no mapa primeiro"
            chosen.isEmpty() -> "Escolher as zonas (nenhuma marcada)"
            else -> "Aceita sozinho: ${chosen.joinToString(", ") { it.name }}"
        }
    }

    private fun openInterZoneAutoAcceptPicker(revertSwitchIfEmpty: Boolean) {
        val allowed = currentMapZones.filter { it.mode == ZoneMode.ALLOWED }
        if (allowed.isEmpty()) {
            Toast.makeText(this, R.string.painel_desenhe_pelo_menos_uma_zona_2, Toast.LENGTH_LONG).show()
            if (revertSwitchIfEmpty) {
                isUpdatingUi = true
                binding.switchAutoAcceptInterZone.isChecked = false
                isUpdatingUi = false
                refreshInterZoneAutoAcceptUi()
                saveConfigFromUi(silent = true)
            }
            return
        }
        val labels: Array<CharSequence> = allowed.mapIndexed { index, z ->
            val title = if (index == 0) "${z.name} (principal)" else z.name
            val color = com.ligeirinho.filtrocorridas.overlay.CardPalette.parseHex(z.cardColorHex)
            if (color != null) {
                android.text.SpannableStringBuilder("●  $title").apply {
                    setSpan(android.text.style.ForegroundColorSpan(color), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(android.text.style.RelativeSizeSpan(1.3f), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } else {
                title
            }
        }.toTypedArray()
        val checked = BooleanArray(allowed.size) { allowed[it].id in currentAutoAcceptInterZoneIds }

        fun maybeRevertOnCancel() {
            if (revertSwitchIfEmpty && allowed.none { it.id in currentAutoAcceptInterZoneIds }) {
                isUpdatingUi = true
                binding.switchAutoAcceptInterZone.isChecked = false
                isUpdatingUi = false
                refreshInterZoneAutoAcceptUi()
                saveConfigFromUi(silent = true)
            }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Aceitar sozinho para quais zonas?")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Salvar") { _, _ ->
                val picked = allowed.filterIndexed { idx, _ -> checked[idx] }.map { it.id }.toSet()
                currentAutoAcceptInterZoneIds = picked
                if (picked.isEmpty()) {
                    isUpdatingUi = true
                    binding.switchAutoAcceptInterZone.isChecked = false
                    isUpdatingUi = false
                    Toast.makeText(this, R.string.painel_nenhuma_zona_marcada_aceite_entre, Toast.LENGTH_SHORT).show()
                } else {
                    val names = allowed.filter { it.id in picked }.joinToString(", ") { it.name }
                    Toast.makeText(this, getString(R.string.painel_aceite_entre_zonas, names), Toast.LENGTH_SHORT).show()
                }
                refreshInterZoneAutoAcceptUi()
                saveConfigFromUi(silent = true)
            }
            .setNegativeButton("Cancelar") { _, _ -> maybeRevertOnCancel() }
            .setOnCancelListener { maybeRevertOnCancel() }
            .show()
    }

    /**
     * Verifica se o KM Total Maximo ativo comporta a distancia entre as Zonas Permitidas.
     * Se as zonas forem mais distantes do que o KM Maximo ativo, bloqueia a ativacao e exibe alerta!
     */
    internal fun validateInterZoneDistanceOrWarn(): Boolean {
        if (!binding.switchRequireSameZone.isChecked) return true
        if (!binding.switchFilterTotalDist.isChecked) return true

        val maxTotalKm = binding.edtMaxTotalDist.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 8.0
        val minZonesDistKm = AreaEvaluator.calculateMinDistanceBetweenAllowedZonesKm(currentMapZones) ?: return true

        // Considera margem minima de 0.5 km para rota viaria alem da linha reta entre as bordas das zonas
        if (maxTotalKm < minZonesDistKm + 0.5) {
            val suggestedKm = kotlin.math.ceil(minZonesDistKm + 4.0).toInt()
            val minFmt = String.format(PT_BR, "%.1f km", minZonesDistKm)
            val curFmt = String.format(PT_BR, "%.1f km", maxTotalKm)

            isUpdatingUi = true
            binding.switchRequireSameZone.isChecked = false
            isUpdatingUi = false
            saveConfigFromUi(silent = true)

            MaterialAlertDialogBuilder(this)
                .setTitle("A distância máxima está baixa")
                .setIcon(UiPolish.icon(this, R.drawable.ic_warning, R.color.st_warn))
                .setMessage(
                    "Suas zonas ficam a uns $minFmt uma da outra, mas a distância total máxima está em $curFmt. " +
                        "Assim, nenhuma corrida entre zonas passa.\n\n" +
                        "Aumentar para $suggestedKm km e permitir corridas entre zonas?"
                )
                .setPositiveButton("Aumentar para $suggestedKm km") { _, _ ->
                    isUpdatingUi = true
                    binding.edtMaxTotalDist.setNumber(suggestedKm)
                    binding.switchRequireSameZone.isChecked = true
                    isUpdatingUi = false
                    saveConfigFromUi(silent = false)
                }
                .setNegativeButton("Agora não", null)
                .show()
            return false
        }
        return true
    }

    internal fun saveConfigFromUi(silent: Boolean) {
        if (!silent && binding.switchRequireSameZone.isChecked && !validateInterZoneDistanceOrWarn()) {
            return
        }

        val allowed = binding.edtAllowed.text?.toString().orEmpty()
            .split("\n", ",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val blocked = binding.edtBlocked.text?.toString().orEmpty()
            .split("\n", ",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val maxTotalKm = binding.edtMaxTotalDist.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 15.0
        val minRidePrice = binding.edtMinRidePrice.text?.toString()?.replace(",", ".")?.toDoubleOrNull()?.coerceIn(0.0, 500.0) ?: 10.0
        val maxPickupKm = binding.edtMaxPickupDist.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 2.5
        val minRating = binding.edtMinRating.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 4.75
        val minHourly = binding.edtMinHourly.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 30.0
        val minPricePerKm = binding.edtMinPricePerKm.text?.toString()?.replace(",", ".")?.toDoubleOrNull()
            ?.takeIf { it in 0.01..50.0 } ?: 1.10
        val uberMinHourly = binding.edtUberMinHourly.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: minHourly
        val negociaMinHourly = binding.edtNegociaMinHourly.text?.toString()?.replace(",", ".")?.toDoubleOrNull()
            ?.takeIf { it in 1.0..500.0 } ?: 30.0
        val activeVehicle = repository.loadVehicleProfile()
        val fuelPrice = binding.edtFuelPrice.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: activeVehicle.defaultFuelPrice
        val kmPerUnit = binding.edtKmPerUnit.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: activeVehicle.defaultKmPerL
        val bannerDurationSec = (binding.edtBannerDurationSec.text?.toString()?.toIntOrNull() ?: 5).coerceIn(1, 30)

        val latest = repository.load()
        currentMapZones = latest.mapZones
        currentPolygon = latest.polygonPoints
        val config = latest.copy(
            isEnabled = binding.switchEnabled.isChecked,
            floatingButtonEnabled = binding.switchFloatingBtn.isChecked,
            favoriteAlertsEnabled = binding.switchFavAlerts.isChecked,
            autoRejectEnabled = binding.switchAutoReject.isChecked,
            autoAcceptInsideArea = binding.switchAutoAccept.isChecked,
            autoAcceptDelaySeconds = FilterConfig.clampAutoActionDelaySeconds(currentAutoAcceptDelaySeconds),
            autoRejectDelaySeconds = FilterConfig.clampAutoActionDelaySeconds(currentAutoRejectDelaySeconds),
            autoClickContinueEnabled = binding.switchAutoContinue.isChecked,
            humanDelayEnabled = binding.switchHumanDelay.isChecked,
            nineNineModuleEnabled = binding.switchModule99.isChecked,
            uberModuleEnabled = binding.switchModuleUber.isChecked,
            dualConflictGuardEnabled = binding.switchDualConflictGuard.isChecked,
            chainAcrossAppsEnabled = binding.switchChainApps.isChecked,
            chainMaxWaitMin = (binding.edtChainMaxWait.text?.toString()?.trim()?.toIntOrNull() ?: 3).coerceIn(1, 30),
            dualConflictPolicy = if (binding.rbDualAutoRejectOther.isChecked) {
                DualConflictPolicy.AUTO_REJECT_OTHER_APP
            } else {
                DualConflictPolicy.BLOCK_AUTO_ACCEPT_ONLY
            },
            rejectUberMultiStopRides = binding.switchRejectUberStops.isChecked,
            batterySaverInRide = false,
            zonesEnabled = binding.switchZonesEnabled.isChecked,
            requireBothPickupAndDropoff = binding.switchRequireBoth.isChecked,
            allowInterZoneRides = binding.switchRequireSameZone.isChecked,
            autoAcceptInterZone = binding.switchAutoAcceptInterZone.isChecked,
            autoAcceptInterZoneIds = currentAutoAcceptInterZoneIds,
            yellowCardOutsideAreaEnabled = binding.switchYellowOutside.isChecked,
            acceptRidesIntoArea = binding.switchIntoArea.isChecked,
            avBrasilOddSideOnly = binding.switchAvBrasilOdd.isChecked,
            reject99RiskAreaBadge = binding.switchRejectRiskBadge.isChecked,
            rejectUncertainLocation = binding.switchRejectUncertain.isChecked,
            // Lista da decisão = ruas tiradas das zonas (escondidas) + as que você digitou
            allowedKeywords = run {
                val mine = latest.manualAllowedStreets.map { it.lowercase() }.toSet()
                (latest.allowedKeywords.filter { it.lowercase() !in mine } + allowed).distinctBy { it.lowercase() }
            },
            manualAllowedStreets = allowed,
            blockedKeywords = blocked,
            filterByTotalDistEnabled = binding.switchFilterTotalDist.isChecked,
            maxTotalDistanceKm = maxTotalKm,
            filterByMinPriceEnabled = binding.switchFilterMinPrice.isChecked,
            minRidePrice = minRidePrice,
            filterByPickupDistEnabled = binding.switchFilterPickupDist.isChecked,
            maxPickupDistanceKm = maxPickupKm,
            filterByRatingEnabled = binding.switchFilterRating.isChecked,
            minRating = minRating,
            rejectNewPassenger = binding.switchRejectNewPassenger.isChecked,
            filterByHourlyRateEnabled = binding.switchFilterHourly.isChecked,
            minHourlyRate = minHourly,
            filterByPricePerKmEnabled = binding.switchFilterPricePerKm.isChecked,
            minPricePerKm = minPricePerKm,
            zoneCardColorsEnabled = binding.switchZoneCardColors.isChecked,
            offButtonMinutes = (binding.edtOffButtonMinutes.text?.toString()?.trim()?.toIntOrNull() ?: 10).coerceIn(0, 240),
            uberCustomHourlyEnabled = binding.switchUberCustomHourly.isChecked,
            uberMinHourlyRate = uberMinHourly,
            negociaHourlyEnabled = binding.switchNegociaHourly.isChecked,
            negociaMinHourlyRate = negociaMinHourly,
            trafficRouteAction = FilterConfig.normalizeTrafficAction(currentTrafficRouteAction),
            trafficRouteMarginMeters = FilterConfig.clampTrafficRouteMarginMeters(currentTrafficRouteMarginMeters),
            trafficTimeAction = FilterConfig.normalizeTrafficAction(currentTrafficTimeAction),
            trafficTimeMarginMinutes = FilterConfig.clampTrafficTimeMarginMinutes(currentTrafficTimeMarginMinutes),
            trafficCheckEnabled = FilterConfig.normalizeTrafficAction(currentTrafficRouteAction) != FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficTimeCheckEnabled = FilterConfig.normalizeTrafficAction(currentTrafficTimeAction) != FilterConfig.TRAFFIC_ACTION_ACCEPT,
            trafficMinTotalKm = binding.edtTrafficMinKm.text?.toString()?.replace(",", ".")?.toDoubleOrNull()?.coerceIn(0.0, 50.0) ?: 0.0,
            trafficVehicle = "car",
            useNetHourlyRate = binding.switchUseNetHourlyRate.isChecked,
            showRideInfoBannerEnabled = binding.switchShowRideBanner.isChecked,
            bannerAutoHideSeconds = bannerDurationSec,
            fuelCostEnabled = binding.switchFuelEnabled.isChecked,
            fuelType = currentFuelType,
            fuelPricePerUnit = fuelPrice,
            kmPerUnit = kmPerUnit,
            debugMode = binding.switchDebug.isChecked,
            xrayDiagnosticEnabled = binding.switchXrayDiagnostic.isChecked,
            saveRideScreenshotsEnabled = binding.switchSaveRideScreenshots.isChecked,
            maxRideHistory = (binding.edtMaxRideHistory.text?.toString()?.trim()?.toIntOrNull() ?: ConfigRepository.MAX_HISTORY_ITEMS)
                .coerceIn(ConfigRepository.MIN_HISTORY_ITEMS, ConfigRepository.MAX_HISTORY_ITEMS)
        )

        repository.save(config)
        syncV4PresetsFromUiSave(config)
        binding.saveBar.visibility = View.GONE
        updateFuelUiLabels(config)
        updateZoneStatusText(currentMapZones, allowed.size)
        if (!silent) {
            Toast.makeText(this, R.string.painel_configuracoes_salvas, Toast.LENGTH_SHORT).show()
        }
    }

    private var statusRechecks = 0

    /**
     * Status real de cada recurso (SetupChecks.snapshot): a Acessibilidade separa "ligada" de "rodando",
     * o motor interno e checado fora da thread principal e "Sobrepor tela" deixou de ser cobrado
     * (os cards em cima da 99/Uber sao desenhados pela propria Acessibilidade).
     */
    internal fun updatePermissionStatus() {
        val cfg = repository.load()
        lifecycleScope.launch(Dispatchers.IO) {
            val snap = runCatching { SetupChecks.snapshot(this@MainActivity, cfg) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed) renderSetupStatus(snap)
            }
        }
    }

    private fun renderSetupStatus(snap: SetupChecks.Snapshot) {
        lastSnapshot = snap
        renderHealth(snap)
        refreshHero()

        val recommended = snap.pendingRecommended
        binding.btnSetupWizard.text = when {
            snap.pendingRequired == 1 -> "Configurar agora · falta 1 passo"
            snap.pendingRequired > 1 -> "Configurar agora · faltam ${snap.pendingRequired} passos"
            else -> "Ver o que falta"
        }

        binding.btnStandaloneAdb.text = when {
            snap.daemonAlive && snap.lastTapRefused -> "Toque na Uber recusado: resolver"
            snap.daemonAlive -> "Toque automático na Uber: ligado"
            snap.adbPaired -> "Ligar o toque automático na Uber"
            else -> "Liberar o toque automático na Uber"
        }

        // Shizuku continua escondido para quem nao instalou (o motor interno faz o mesmo sem outro app)
        val sz = snap.shizuku
        binding.btnShizukuSettings.visibility =
            if (sz == ShizukuTapBridge.State.NOT_INSTALLED) View.GONE else View.VISIBLE
        binding.btnShizukuSettings.text = when (sz) {
            ShizukuTapBridge.State.NOT_INSTALLED -> getString(com.ligeirinho.filtrocorridas.R.string.main_btn_shizuku)
            ShizukuTapBridge.State.NOT_RUNNING -> "Shizuku (alternativa): abrir e iniciar"
            ShizukuTapBridge.State.NO_PERMISSION -> "Shizuku (alternativa): autorizar o Filtro"
            ShizukuTapBridge.State.DENIED -> "Shizuku negado: libere dentro do app Shizuku"
            ShizukuTapBridge.State.CONNECTING -> "Shizuku: conectando..."
            ShizukuTapBridge.State.ACTIVE -> "Shizuku ligado"
        }
        if (sz == ShizukuTapBridge.State.CONNECTING) ShizukuTapBridge.ensureBound(this)

        // O Android leva ~1 s para subir o servico depois de ligar a chave: confere de novo (no maximo 2x)
        if (snap.a11y == SetupChecks.A11y.ON_NOT_RUNNING && statusRechecks < 2) {
            statusRechecks++
            binding.root.postDelayed({ if (!isFinishing) updatePermissionStatus() }, 2000L)
        }
    }

    internal var lastSnapshot: SetupChecks.Snapshot? = null
    internal var healthRenderedOnce = false

    /** Liga o acabamento visual Cockpit Turbo: ajuda "?", fisica tatil nos botoes, pulso de radar no Hero. */
    private fun setupPolish() {
        UiPolish.attachHelpButtons(this, binding.root as android.view.ViewGroup)
        UiPolish.styleHeroSwitch(binding.switchEnabled)
        listOf(
            binding.btnAccount,
            binding.btnResume,
            binding.btnSetupWizard,
            binding.btnOpenMap,
            binding.btnSave,
            binding.trialBanner
        ).forEach { UiPolish.attachSpringTouch(it) }
        // Versao do app (secao "Sobre o app", em Ajustes)
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        binding.txtTopVersion.text = version ?: getString(R.string.main_subtitle)
        binding.rootScrollView.setOnScrollChangeListener { _, _, y, _, _ ->
            binding.topBarDivider.alpha = (y / dp(24).toFloat()).coerceIn(0f, 1f)
        }
        listOf(binding.layoutStreetListsContent, binding.layoutVisualCustomizationContent, binding.layoutLogsDiagnosticContent)
            .forEach { (it.parent as? android.view.ViewGroup)?.let(UiPolish::smoothExpand) }
        binding.btnResume.setOnClickListener { setHeroMode(com.ligeirinho.filtrocorridas.model.RunState.ON) }
        // Cartao principal: botao redondo (liga/desliga) e a escolha Ligado / Pausa / Desligado
        binding.heroModeOn.setOnClickListener { setHeroMode(com.ligeirinho.filtrocorridas.model.RunState.ON) }
        binding.heroModePause.setOnClickListener { setHeroMode(com.ligeirinho.filtrocorridas.model.RunState.PAUSED) }
        binding.heroModeOff.setOnClickListener { setHeroMode(com.ligeirinho.filtrocorridas.model.RunState.OFF) }
        binding.imgHeroState.setOnClickListener {
            val cfg = repository.load()
            setHeroMode(
                if (cfg.isEnabled && !cfg.actionsPaused) com.ligeirinho.filtrocorridas.model.RunState.OFF
                else com.ligeirinho.filtrocorridas.model.RunState.ON
            )
        }
        refreshHero()
    }

    internal val heroPulseAnims = mutableListOf<android.animation.ValueAnimator>()

    private fun isAccessibilityEnabled(): Boolean =
        SetupChecks.a11yState(this) == SetupChecks.A11y.RUNNING

    private fun observeLogsAndHistory() {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                launch {
                    ConfigRepository.debugLogs.collect { lines ->
                        binding.txtLogs.text = if (lines.isEmpty()) {
                            "Sem registros ainda."
                        } else {
                            lines.joinToString("\n")
                        }
                    }
                }
                launch {
                    ConfigRepository.historyFlow.collect { list ->
                        if (list.isNotEmpty()) {
                            renderRideHistory(list)
                        }
                    }
                }
            }
        }
    }

    // ============================================================
    // 4. Personalizacao Visual (Tema, Tamanho e Cores dos Cards)
    // ============================================================

    internal enum class CardColorSlot(val label: String, val defaultHex: String) {
        INSIDE("Cor da corrida aceita", "#0A2E1D"),
        OUTSIDE("Cor da corrida recusada", "#330A0A"),
        INTER_ZONE("Cor da corrida entre zonas", "#271252"),
        YELLOW("Cor da volta à área", "#3B2806")
    }

    internal val colorPresets = listOf(
        "Verde Escuro" to "#0A2E1D",
        "Verde Vivo" to "#1B5E20",
        "Vermelho Escuro" to "#330A0A",
        "Vermelho Vivo" to "#B71C1C",
        "Roxo" to "#271252",
        "Roxo Vivo" to "#6A1B9A",
        "Amarelo Ouro" to "#FACC15",
        "Amarelo/Âmbar" to "#3B2806",
        "Laranja" to "#E65100",
        "Azul Escuro" to "#0D2A4A",
        "Azul Vivo" to "#1565C0",
        "Rosa" to "#880E4F",
        "Ciano Claro" to "#22D3EE",
        "Ciano" to "#006064",
        "Branco Gelo" to "#F8FAFC",
        "Cinza Grafite" to "#263238",
        "Preto" to "#111111"
    )

    private fun updateFuelUiLabels(config: FilterConfig) {
        val unit = FilterConfig.fuelUnit(config.fuelType)
        binding.btnFuelType.text = getString(R.string.painel_combustivel_botao, config.fuelType)
        binding.tilFuelPrice.hint = getString(R.string.painel_combustivel_preco_hint, unit)
        binding.tilKmPerUnit.hint = getString(R.string.painel_combustivel_km_hint, unit)

        val est = FuelCalculator.estimate(6.7, 18.90, 42.0, config, requireFuelDisplayEnabled = false)
        binding.txtFuelSummaryHint.text = if (est != null && (config.fuelCostEnabled || config.useNetHourlyRate)) {
            val baseStr = "Exemplo 6,7 km (R$ 18,90 • R$ 42/h): ${est.costText} • ${est.profitText}"
            val netStr = est.netHourlyText?.let { " • $it" }.orEmpty()
            "$baseStr$netStr"
        } else {
            "Ligue a opção acima para ver o gasto de cada corrida."
        }
    }

    // ============================================================
    // Logs: Exportar para Downloads + Compartilhar
    // ============================================================

    private fun exportAndShareLogs() {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ConfigRepository.exportLogsToDownloadsWithUri(this@MainActivity)
            }
            if (result == null) {
                Toast.makeText(this@MainActivity, R.string.painel_falha_ao_exportar_logs, Toast.LENGTH_LONG).show()
                return@launch
            }
            val (path, uri) = result
            Toast.makeText(this@MainActivity, this@MainActivity.getString(R.string.painel_registros_salvos_em, path), Toast.LENGTH_LONG).show()

            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Registros do Ligeirinho")
                if (uri != null) {
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else {
                    val text = withContext(Dispatchers.IO) {
                        ConfigRepository.getFullLogsText(this@MainActivity)
                    }.takeLast(90_000)
                    putExtra(Intent.EXTRA_TEXT, text)
                }
            }
            try {
                startActivity(Intent.createChooser(share, "Enviar registros por…"))
            } catch (_: Exception) {
                Toast.makeText(this@MainActivity, R.string.painel_nenhum_app_disponivel_para_compartilhar, Toast.LENGTH_LONG).show()
            }
        }
    }

    internal fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    companion object {
        private const val PREF_DRIVER_LOC_ASKED = "driver_location_asked_v1"
        private const val PREF_PUSH_NOTIF_PROMPTED = "push_notif_prompted_v1"
        private const val PREF_NOTIF_DENIED_ONCE = "notif_perm_denied_once_v1"
        private const val PREF_FG_LOC_DENIED_ONCE = "fg_loc_perm_denied_once_v1"
        private const val PREF_BG_LOC_DENIED_ONCE = "bg_loc_perm_denied_once_v1"

        /** Confere os favoritos recuperados uma vez por processo do app. */
        @Volatile
        private var favoritesRecoveryChecked = false
        private var oldAppAskedThisSession = false
        private const val OLD_PACKAGE = "com.ruan.uberareafilter"
        private const val STATE_SELECTED_TAB = "main_selected_tab"
        private const val STATE_VISUAL_EXPANDED = "main_visual_expanded"
        private const val STATE_STREETS_EXPANDED = "main_streets_expanded"
        private const val STATE_LOGS_EXPANDED = "main_logs_expanded"
        private const val STATE_SCROLL_Y = "main_scroll_y"
        private const val STATE_GANHOS_SEGMENT = "main_ganhos_segment"
        private const val STATE_AJUSTES_SUB_TAB = "main_ajustes_sub_tab"
        private const val STATE_AJUSTES_PRESET_TAB = "main_ajustes_preset_tab"
        private const val STATE_AJUSTES_PAGE = "main_ajustes_page"
    }
}

/**
 * Numero no campo de ajuste com PONTO ("30.0"), de proposito sem o formato do Brasil: o campo e lido de
 * volta com ponto (toDoubleOrNull) e o teclado numerico aceita o ponto.
 */
@android.annotation.SuppressLint("SetTextI18n")
private fun android.widget.EditText.setNumber(value: Number) = setText(value.toString())
