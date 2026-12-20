package com.ligeirinho.filtrocorridas.setup

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import com.ligeirinho.filtrocorridas.adb.StandaloneAdbBridge
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.service.DriverLocationProvider
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService
import com.ligeirinho.filtrocorridas.shizuku.ShizukuTapBridge
import androidx.core.content.edit

/**
 * Fonte unica da verdade sobre "o que esta ligado" no celular.
 *
 * Antes cada tela checava do seu jeito, e havia tres erros de status:
 *  - Acessibilidade "OK" mesmo quando o Android tinha parado o servico (ligada, mas sem rodar);
 *  - "Sobrepor tela" cobrado como obrigatorio, mas os cards em cima da 99/Uber sao desenhados
 *    pela propria Acessibilidade (so a previa do painel usa essa permissao);
 *  - Shizuku "Ativo" com a permissao dada, mas o servico de toque ainda desconectado.
 *
 * [snapshot] faz um PING no motor interno (socket local), entao deve rodar FORA da thread principal.
 */
object SetupChecks {

    enum class A11y { OFF, ON_NOT_RUNNING, RUNNING }

    enum class Level { OK, WARN, BAD, OFF }

    data class Line(val level: Level, val text: String)

    data class Snapshot(
        val a11y: A11y,
        val restrictedLikely: Boolean,
        val notificationsOk: Boolean,
        val batteryUnrestricted: Boolean,
        val overlayOk: Boolean,
        val locationOk: Boolean,
        val devOptions: Boolean,
        val wifi: Boolean,
        val wirelessDebugOn: Boolean,
        val adbPaired: Boolean,
        val daemonAlive: Boolean,
        val lastTapRefused: Boolean,
        val writeSecureSettings: Boolean,
        val shizuku: ShizukuTapBridge.State,
        val filterEnabled: Boolean,
        val module99: Boolean,
        val moduleUber: Boolean,
        val uberAutoTaps: Boolean
    ) {
        /** A Uber ignora o toque comum da Acessibilidade: precisa do motor interno ou do Shizuku. */
        val uberTapReady: Boolean get() = daemonAlive || shizuku == ShizukuTapBridge.State.ACTIVE

        /** So cobra o toque da Uber de quem usa a Uber com aceite ou recusa automatica. */
        val uberTapRequired: Boolean get() = moduleUber && uberAutoTaps

        val pendingRequired: Int
            get() {
                var n = 0
                if (a11y != A11y.RUNNING) n++
                if (!locationOk) n++
                if (uberTapRequired && !uberTapReady) n++
                return n
            }

        /** Mantido por compatibilidade; notificacoes, bateria e sobrepor agora ficam em Permissoes opcionais. */
        val pendingRecommended: Int get() = 0

        val pendingOptional: Int
            get() {
                var n = 0
                if (!notificationsOk) n++
                if (!batteryUnrestricted) n++
                if (!overlayOk) n++
                return n
            }
    }

    // ------------------------------------------------------------------
    // Leitura do estado
    // ------------------------------------------------------------------

    /** Chamar fora da thread principal (faz PING no motor interno). */
    fun snapshot(context: Context, cfg: FilterConfig): Snapshot {
        val app = context.applicationContext
        val wss = hasWriteSecureSettings(app)
        return Snapshot(
            a11y = a11yState(app),
            restrictedLikely = restrictedSettingsLikely(app),
            notificationsOk = notificationsOk(app),
            batteryUnrestricted = batteryUnrestricted(app),
            overlayOk = Settings.canDrawOverlays(app),
            locationOk = DriverLocationProvider.hasPermission(app),
            devOptions = StandaloneAdbBridge.isDeveloperOptionsEnabled(app),
            wifi = StandaloneAdbBridge.isWifiConnected(app),
            wirelessDebugOn = isWirelessDebuggingOn(app),
            adbPaired = StandaloneAdbBridge.isPaired(app),
            daemonAlive = StandaloneAdbBridge.isDaemonAlive(app),
            lastTapRefused = StandaloneAdbBridge.lastTapRefused,
            writeSecureSettings = wss,
            shizuku = ShizukuTapBridge.state(app),
            filterEnabled = cfg.isEnabled,
            module99 = cfg.nineNineModuleEnabled,
            moduleUber = cfg.uberModuleEnabled,
            uberAutoTaps = cfg.autoAcceptInsideArea || cfg.autoRejectEnabled
        )
    }

    fun serviceComponent(context: Context): ComponentName =
        ComponentName(context.packageName, UberAccessibilityService::class.java.name)

    /** O Filtro aparece ligado em Configuracoes > Acessibilidade? */
    fun isListedInAccessibility(context: Context): Boolean {
        val raw = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull() ?: return false
        val me = serviceComponent(context)
        return raw.split(':').any { ComponentName.unflattenFromString(it.trim()) == me }
    }

    /** Diferencia "desligada", "ligada mas parada pelo Android" e "funcionando". */
    fun a11yState(context: Context): A11y = when {
        UberAccessibilityService.running -> A11y.RUNNING
        isListedInAccessibility(context) -> A11y.ON_NOT_RUNNING
        else -> A11y.OFF
    }

    /**
     * Android 13+ bloqueia a Acessibilidade de apps instalados por arquivo (WhatsApp, Drive, navegador).
     * Instalacao pelo PC (USB) nao tem esse bloqueio, e o pareamento do motor interno ja libera sozinho.
     */
    fun restrictedSettingsLikely(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (hasWriteSecureSettings(context)) return false
        return runCatching {
            val src = context.packageManager.getInstallSourceInfo(context.packageName).packageSource
            src == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE || src == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE
        }.getOrDefault(false)
    }

    fun notificationsOk(context: Context): Boolean =
        runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(true)

    fun batteryUnrestricted(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    /** Liberada pelo pareamento do motor interno (pm grant), uma unica vez. */
    fun hasWriteSecureSettings(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun isWirelessDebuggingOn(context: Context): Boolean = runCatching {
        Settings.Global.getInt(context.contentResolver, ADB_WIFI_ENABLED, 0) == 1
    }.getOrDefault(false)

    // ------------------------------------------------------------------
    // Acoes que dispensam o motorista de navegar nas Configuracoes
    // (so funcionam depois do pareamento, que concede WRITE_SECURE_SETTINGS)
    // ------------------------------------------------------------------

    /** Liga a Acessibilidade do Filtro mantendo os outros servicos que ja estavam ligados. */
    fun enableOwnAccessibilityService(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        // Nunca liga sem a pessoa ter concordado com o aviso da Acessibilidade
        if (!com.ligeirinho.filtrocorridas.ui.Disclosures.hasAccessibilityConsent(context)) return false
        return runCatching {
            val cr = context.contentResolver
            val me = serviceComponent(context)
            val current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val others = current.split(':')
                .map { it.trim() }
                .filter { it.isNotEmpty() && ComponentName.unflattenFromString(it) != me }
            Settings.Secure.putString(
                cr,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                (others + me.flattenToString()).joinToString(":")
            )
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        }.getOrDefault(false)
    }

    /** Desliga e liga de novo (resolve o "ligado, mas nao esta funcionando"). Chamar fora da thread principal. */
    fun restartOwnAccessibilityService(context: Context): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        val removed = runCatching {
            val cr = context.contentResolver
            val me = serviceComponent(context)
            val current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val others = current.split(':')
                .map { it.trim() }
                .filter { it.isNotEmpty() && ComponentName.unflattenFromString(it) != me }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
            true
        }.getOrDefault(false)
        if (!removed) return false
        Thread.sleep(700L)
        return enableOwnAccessibilityService(context)
    }

    /**
     * Liga a Depuracao por Wi-Fi sozinho (precisa estar num Wi-Fi).
     * @param restoreAfter desligar de novo quando o motor subir (ver [restoreWirelessDebuggingIfWeEnabled])
     */
    fun enableWirelessDebugging(context: Context, restoreAfter: Boolean = false): Boolean {
        if (!hasWriteSecureSettings(context)) return false
        if (!StandaloneAdbBridge.isWifiConnected(context)) return false
        if (isWirelessDebuggingOn(context)) return true
        val ok = runCatching {
            Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED, 1)
            true
        }.getOrDefault(false)
        if (ok && restoreAfter) weEnabledWirelessDebugging = true
        return ok
    }

    fun disableWirelessDebugging(context: Context) {
        if (!hasWriteSecureSettings(context)) return
        runCatching { Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED, 0) }
    }

    // ---- Religar o motor sozinho depois de reiniciar o celular ----

    private const val PREFS = "setup_prefs"
    private const val KEY_AUTO_RESTART = "auto_restart_engine"
    private const val KEY_WIZARD_SHOWN = "wizard_auto_shown_v1"
    private const val KEY_FAV_NOTIF_PROMPT = "pending_fav_notif_prompt_v1"
    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"

    @Volatile
    private var lastAutoEnableAt = 0L

    @Volatile
    var weEnabledWirelessDebugging = false
        private set

    fun isAutoRestartEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_RESTART, true)

    fun setAutoRestartEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_AUTO_RESTART, enabled) }
    }

    fun shouldAutoOpenWizard(context: Context): Boolean =
        !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WIZARD_SHOWN, false)

    fun markWizardAutoOpened(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_WIZARD_SHOWN, true) }
    }

    /** Marca que um passageiro favorito foi salvo fora do painel (ex.: botao coracao na corrida) com notificacoes desligadas. */
    fun markFavoriteNotifPrompt(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_FAV_NOTIF_PROMPT, true) }
    }

    /** Consome a flag pendente de aviso de notificacao para favorito salvo durante a corrida. */
    fun consumeFavoriteNotifPrompt(context: Context): Boolean {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!sp.getBoolean(KEY_FAV_NOTIF_PROMPT, false)) return false
        sp.edit { putBoolean(KEY_FAV_NOTIF_PROMPT, false) }
        return true
    }

    /**
     * Depois de reiniciar, o motor interno morre e a Depuracao por Wi-Fi volta desligada.
     * Se o motorista ja pareou (WRITE_SECURE_SETTINGS) e esta num Wi-Fi, o proprio app liga a depuracao;
     * o monitor mDNS conecta e sobe o motor. No maximo uma tentativa a cada 10 minutos.
     */
    fun maybeAutoEnableWirelessDebugging(context: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastAutoEnableAt < 10 * 60_000L) return false
        if (!isAutoRestartEnabled(context)) return false
        if (!StandaloneAdbBridge.isPaired(context)) return false
        if (!StandaloneAdbBridge.isDeveloperOptionsEnabled(context)) return false
        if (isWirelessDebuggingOn(context)) return false
        lastAutoEnableAt = now
        return enableWirelessDebugging(context, restoreAfter = true)
    }

    /** Depois que o motor subiu, devolve a Depuracao por Wi-Fi ao estado anterior (desligada). */
    fun restoreWirelessDebuggingIfWeEnabled(context: Context) {
        if (!weEnabledWirelessDebugging) return
        weEnabledWirelessDebugging = false
        disableWirelessDebugging(context)
    }

    // ------------------------------------------------------------------
    // Resumo para o painel
    // ------------------------------------------------------------------

    /** O que o botao "Resolver" de um item da verificacao abre. */
    enum class Fix { TURN_ON, ACCESSIBILITY, RESTRICTED, UBER_TAP, BATTERY, NOTIFICATIONS, OVERLAY, LOCATION, MAP }

    /** Item da verificacao do app: titulo curto, o que esta acontecendo e (se faltar) como resolver. */
    data class Check(
        val level: Level,
        val title: String,
        val detail: String,
        val fix: Fix? = null,
        val fixLabel: String = "Resolver"
    )

    /**
     * Lista completa para o cartao "Verificacao do app". Ordem: o que impede de funcionar primeiro.
     * [hasArea] = existe zona no mapa ou lista de ruas (vem da config, fora do snapshot).
     */
    fun healthChecks(s: Snapshot, hasArea: Boolean, zonesOff: Boolean = false): List<Check> {
        val out = mutableListOf<Check>()
        out += when {
            !s.filterEnabled -> Check(
                Level.OFF, "Leitura das corridas",
                "Desligada por você. Toque em Ligar quando for rodar.",
                Fix.TURN_ON, "Ligar"
            )
            s.a11y == A11y.RUNNING -> Check(
                Level.OK, "Leitura das corridas",
                "Funcionando."
            )
            s.a11y == A11y.ON_NOT_RUNNING -> Check(
                Level.BAD, "Leitura das corridas",
                "Falta isso: o Android parou o leitor. Toque em Resolver e ligue o Ligeirinho de novo na Acessibilidade.",
                Fix.ACCESSIBILITY
            )
            s.restrictedLikely -> Check(
                Level.BAD, "Leitura das corridas",
                "Falta isso: o Android bloqueou a Acessibilidade. Toque em Resolver, depois nos 3 pontinhos e em “Permitir configurações restritas”.",
                Fix.RESTRICTED
            )
            else -> Check(
                Level.BAD, "Leitura das corridas",
                "Falta isso: ligar o Ligeirinho na Acessibilidade. Sem isso, nada funciona.",
                Fix.ACCESSIBILITY
            )
        }
        out += if (s.locationOk) {
            Check(Level.OK, "Localização", "Liberada.")
        } else {
            Check(
                Level.BAD, "Localização",
                "Falta isso: liberar a localização. Ajuda a confirmar o embarque e as ruas na divisa da sua área.",
                Fix.LOCATION, "Liberar"
            )
        }
        out += if (zonesOff) {
            Check(Level.OK, "Sua área no mapa", "Zonas desligadas: vale qualquer lugar.")
        } else if (hasArea) {
            Check(Level.OK, "Sua área no mapa", "Desenhada.")
        } else {
            Check(
                Level.WARN, "Sua área no mapa",
                "Falta isso: desenhar no mapa onde você quer rodar.",
                Fix.MAP, "Desenhar"
            )
        }
        if (s.moduleUber) {
            out += when {
                s.daemonAlive && s.lastTapRefused -> Check(
                    Level.WARN, "Toque automático na Uber",
                    "O Android recusou o último toque. Toque em Resolver para religar.",
                    Fix.UBER_TAP
                )
                s.uberTapReady -> Check(Level.OK, "Toque automático na Uber", "Liberado.")
                s.uberTapRequired -> Check(
                    Level.WARN, "Toque automático na Uber",
                    if (s.adbPaired) "Falta isso: conectar num Wi-Fi por uns 10 segundos (serve o roteador de outro celular). Depois funciona no 4G/5G."
                    else "Falta isso: liberar o toque na Uber (uma vez só). Até lá, na Uber o app só mostra o card.",
                    Fix.UBER_TAP, "Liberar"
                )
                else -> Check(Level.OFF, "Toque automático na Uber", "Não precisa: o aceite e a recusa automáticos estão desligados.")
            }
        }
        return out
    }

    fun summaryLines(s: Snapshot): List<Line> {
        val lines = mutableListOf<Line>()
        lines += when (s.a11y) {
            A11y.RUNNING -> Line(Level.OK, "Leitor de corridas: funcionando")
            A11y.ON_NOT_RUNNING -> Line(Level.BAD, "Leitor de corridas: ligado, mas parado pelo Android")
            A11y.OFF -> Line(Level.BAD, "Leitor de corridas: desligado na Acessibilidade")
        }
        lines += if (s.locationOk) {
            Line(Level.OK, "Localização: liberada")
        } else {
            Line(Level.BAD, "Localização: falta liberar")
        }
        if (s.moduleUber) {
            lines += when {
                s.daemonAlive && s.lastTapRefused ->
                    Line(Level.WARN, "Toque na Uber: motor ligado, mas o Android recusou o último toque")
                s.daemonAlive -> Line(Level.OK, "Toque na Uber: motor interno ligado")
                s.shizuku == ShizukuTapBridge.State.ACTIVE -> Line(Level.OK, "Toque na Uber: Shizuku ligado")
                s.adbPaired -> Line(
                    if (s.uberTapRequired) Level.WARN else Level.OFF,
                    "Toque na Uber: falta ligar o motor (precisa de Wi-Fi)"
                )
                s.uberTapRequired -> Line(Level.WARN, "Toque na Uber: não configurado (só mostra o card)")
                else -> Line(Level.OFF, "Toque na Uber: não precisa (aceite e recusa automáticos desligados)")
            }
        }
        return lines
    }

    // ------------------------------------------------------------------
    // Telas do Android (cada uma com plano B se o fabricante mudou o caminho)
    // ------------------------------------------------------------------

    fun accessibilityIntents(context: Context): List<Intent> =
        OemSettingsNavigator.accessibilityIntents(
            serviceComponent = serviceComponent(context).flattenToString(),
            device = OemSettingsNavigator.DeviceInfo.current()
        ).map { it.toIntent() }

    fun appDetailsIntents(context: Context): List<Intent> =
        OemSettingsNavigator.appDetailsIntents(context.packageName).map { it.toIntent() }

    fun notificationIntents(context: Context): List<Intent> {
        val uid = runCatching { context.applicationInfo.uid }.getOrDefault(-1)
        return OemSettingsNavigator.notificationIntents(context.packageName, uid).map { it.toIntent() }
    }

    @SuppressLint("BatteryLife")
    fun batteryIntents(context: Context): List<Intent> {
        val appLabel = runCatching {
            context.applicationInfo.loadLabel(context.packageManager).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: context.packageName
        return OemSettingsNavigator.batteryIntents(
            packageName = context.packageName,
            appLabel = appLabel,
            isPlay = com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY,
            device = OemSettingsNavigator.DeviceInfo.current()
        ).map { it.toIntent() }
    }

    fun oemBackgroundIntents(context: Context): List<Intent> {
        val device = OemSettingsNavigator.DeviceInfo.current()
        val intents = OemSettingsNavigator.oemBackgroundIntents(context.packageName, device)
            .map { it.toIntent() }
            .toMutableList()
        if (OemSettingsNavigator.detectFamily(device) == OemSettingsNavigator.OemFamily.XIAOMI_MIUI_HYPEROS) {
            val launch = runCatching {
                context.packageManager.getLaunchIntentForPackage(OemSettingsNavigator.PKG_MIUI_SECURITY_CENTER)
            }.getOrNull()
            if (launch != null) {
                val fallbackIdx = intents.indexOfFirst { it.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS }
                if (fallbackIdx >= 0) intents.add(fallbackIdx, launch) else intents.add(launch)
            }
        }
        return intents
    }

    fun overlayIntents(context: Context): List<Intent> =
        OemSettingsNavigator.overlayIntents(
            packageName = context.packageName,
            device = OemSettingsNavigator.DeviceInfo.current()
        ).map { it.toIntent() }

    fun aboutPhoneIntents(): List<Intent> =
        OemSettingsNavigator.aboutPhoneIntents().map { it.toIntent() }

    /** Abre as Opcoes do desenvolvedor ja com "Depuracao por Wi-Fi" destacada (quando o Android aceita). */
    fun developerOptionsIntents(highlightWireless: Boolean): List<Intent> =
        OemSettingsNavigator.developerOptionsIntents(highlightWireless).map { it.toIntent() }

    fun wifiIntents(): List<Intent> =
        OemSettingsNavigator.wifiIntents().map { it.toIntent() }

    /**
     * Tenta cada tela em ordem; nunca descarta intents padrao por resolveActivity nulo (Android 11+).
     * Se cair no fallback generico ACTION_SETTINGS ou nada abrir, exibe Toast com [fallbackHint].
     */
    fun open(activity: Activity, intents: List<Intent>, fallbackHint: String? = null): Boolean {
        for (intent in intents) {
            val ok = runCatching { activity.startActivity(intent) }.isSuccess
            if (ok) {
                val isGenericSettings = intent.action == Settings.ACTION_SETTINGS &&
                    !intent.hasExtra(OemSettingsNavigator.EXTRA_FRAGMENT_ARG_KEY)
                if (isGenericSettings && !fallbackHint.isNullOrBlank()) {
                    Toast.makeText(activity, fallbackHint, Toast.LENGTH_LONG).show()
                }
                return true
            }
        }
        val msg = fallbackHint?.takeIf { it.isNotBlank() }
            ?: "Não foi possível abrir esta tela automaticamente. Abra as Configurações do celular."
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
        return false
    }

    // ------------------------------------------------------------------
    // Caminhos por fabricante (o nome das telas muda de marca para marca)
    // ------------------------------------------------------------------

    fun brandGuide(): OemSettingsNavigator.BrandGuide =
        OemSettingsNavigator.brandGuide(OemSettingsNavigator.DeviceInfo.current())
}
