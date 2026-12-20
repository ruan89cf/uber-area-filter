package com.ligeirinho.filtrocorridas.setup

import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.net.toUri

/**
 * Montador puro (testavel em JVM) das cadeias de intents de Configuracoes por fabricante OEM.
 *
 * Cada tela do Android recebe uma lista ordenada de [IntentSpec]: tenta primeiro o atalho direto
 * (ou componente OEM quando mais confiavel), seguido de fallbacks padrao sem extras e por fim
 * `ACTION_SETTINGS`. Assim nenhum botao fica "morto" em Xiaomi/Redmi/POCO (MIUI/HyperOS),
 * Samsung, Motorola, Oppo/Realme/OnePlus, Huawei/Honor, Vivo/iQOO ou Pixel/AOSP.
 */
object OemSettingsNavigator {

    const val ACTION_SETTINGS = "android.settings.SETTINGS"
    const val ACTION_ACCESSIBILITY_SETTINGS = "android.settings.ACCESSIBILITY_SETTINGS"
    const val ACTION_APPLICATION_DETAILS_SETTINGS = "android.settings.APPLICATION_DETAILS_SETTINGS"
    const val ACTION_MANAGE_APPLICATIONS_SETTINGS = "android.settings.MANAGE_APPLICATIONS_SETTINGS"
    const val ACTION_APP_NOTIFICATION_SETTINGS = "android.settings.APP_NOTIFICATION_SETTINGS"
    const val ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS = "android.settings.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"
    const val ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS = "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"
    const val ACTION_MANAGE_OVERLAY_PERMISSION = "android.settings.action.MANAGE_OVERLAY_PERMISSION"
    const val ACTION_DEVICE_INFO_SETTINGS = "android.settings.DEVICE_INFO_SETTINGS"
    const val ACTION_APPLICATION_DEVELOPMENT_SETTINGS = "android.settings.APPLICATION_DEVELOPMENT_SETTINGS"
    const val ACTION_WIFI_PANEL = "android.settings.panel.action.WIFI"
    const val ACTION_WIFI_SETTINGS = "android.settings.WIFI_SETTINGS"
    const val ACTION_MIUI_APP_PERM_EDITOR = "miui.intent.action.APP_PERM_EDITOR"

    const val EXTRA_APP_PACKAGE = "android.provider.extra.APP_PACKAGE"
    const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    const val FRAGMENT_KEY_TOP_LEVEL_BATTERY = "top_level_battery"
    const val FRAGMENT_KEY_BUILD_NUMBER = "build_number"
    const val FRAGMENT_KEY_WIRELESS_DEBUG = "toggle_adb_wireless"

    const val PKG_MIUI_SECURITY_CENTER = "com.miui.securitycenter"
    const val CLS_MIUI_PERM_EDITOR = "com.miui.permcenter.permissions.PermissionsEditorActivity"
    const val CLS_MIUI_AUTOSTART = "com.miui.permcenter.autostart.AutoStartManagementActivity"
    const val PKG_MIUI_POWERKEEPER = "com.miui.powerkeeper"
    const val CLS_MIUI_HIDDEN_APPS = "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"

    const val PKG_COLOROS_SAFECENTER = "com.coloros.safecenter"
    const val CLS_COLOROS_STARTUP = "com.coloros.safecenter.permission.startup.StartupAppListActivity"
    const val PKG_OPLUS_BATTERY = "com.oplus.battery"
    const val CLS_OPLUS_POWER_CONSUMPTION = "com.oplus.powermanager.fuelgaue.PowerConsumptionActivity"

    const val PKG_HUAWEI_SYSTEMMANAGER = "com.huawei.systemmanager"
    const val CLS_HUAWEI_PROTECT = "com.huawei.systemmanager.optimize.process.ProtectActivity"
    const val CLS_HUAWEI_STARTUP = "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"

    const val PKG_IQOO_SECURE = "com.iqoo.secure"
    const val CLS_IQOO_BG_STARTUP = "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
    const val PKG_VIVO_PERMMANAGER = "com.vivo.permissionmanager"
    const val CLS_VIVO_BG_STARTUP = "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"

    enum class OemFamily {
        XIAOMI_MIUI_HYPEROS,
        SAMSUNG,
        MOTOROLA,
        OPPO_REALME_ONEPLUS,
        HUAWEI_HONOR,
        VIVO_IQOO,
        PIXEL_AOSP,
        OTHER
    }

    data class DeviceInfo(
        val manufacturer: String,
        val brand: String,
        val display: String = "",
        val miuiVersion: String = "",
        val hyperOsVersion: String = "",
        val sdkInt: Int = 34
    ) {
        companion object {
            fun current(): DeviceInfo = DeviceInfo(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                brand = Build.BRAND.orEmpty(),
                display = Build.DISPLAY.orEmpty(),
                miuiVersion = readSystemProperty("ro.miui.ui.version.name"),
                hyperOsVersion = readSystemProperty("ro.mi.os.version.name"),
                sdkInt = Build.VERSION.SDK_INT
            )
        }
    }

    data class IntentSpec(
        val action: String?,
        val dataUri: String? = null,
        val componentPkg: String? = null,
        val componentCls: String? = null,
        val stringExtras: Map<String, String> = emptyMap(),
        val intExtras: Map<String, Int> = emptyMap(),
        val fragmentArgKey: String? = null
    ) {
        fun toIntent(): Intent {
            val intent = if (action != null) Intent(action) else Intent()
            if (dataUri != null) intent.data = dataUri.toUri()
            if (componentPkg != null && componentCls != null) {
                intent.component = ComponentName(componentPkg, componentCls)
            }
            for ((k, v) in stringExtras) intent.putExtra(k, v)
            for ((k, v) in intExtras) intent.putExtra(k, v)
            if (fragmentArgKey != null) {
                // Ambos os extras sao exigidos para destaque em Settings (Pixel, Motorola, Samsung etc.)
                intent.putExtra(EXTRA_FRAGMENT_ARG_KEY, fragmentArgKey)
                intent.putExtra(
                    EXTRA_SHOW_FRAGMENT_ARGS,
                    Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, fragmentArgKey) }
                )
            }
            return intent
        }
    }

    data class BrandGuide(
        val family: OemFamily,
        val brand: String,
        val aboutPath: String,
        val buildLabel: String,
        val devOptionsPath: String,
        val accessibilityPath: String,
        val restrictedPath: String,
        val needsOemBackgroundButton: Boolean,
        val batteryExtra: String?,
        val tapExtra: String?
    )

    fun readSystemProperty(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val method = cls.getMethod("get", String::class.java, String::class.java)
        (method.invoke(null, key, "") as? String).orEmpty()
    }.getOrDefault("")

    fun isHyperOs(device: DeviceInfo): Boolean =
        device.hyperOsVersion.isNotBlank() ||
            device.display.contains("hyperos", ignoreCase = true) ||
            device.miuiVersion.startsWith("V816", ignoreCase = true)

    fun detectFamily(device: DeviceInfo): OemFamily {
        val m = device.manufacturer.lowercase()
        val b = device.brand.lowercase()
        val d = device.display.lowercase()
        val combined = "$m $b"
        return when {
            device.miuiVersion.isNotBlank() ||
                device.hyperOsVersion.isNotBlank() ||
                combined.contains("xiaomi") ||
                combined.contains("redmi") ||
                combined.contains("poco") ||
                combined.contains("blackshark") ||
                d.contains("miui") ||
                d.contains("hyperos") -> OemFamily.XIAOMI_MIUI_HYPEROS
            combined.contains("samsung") -> OemFamily.SAMSUNG
            combined.contains("motorola") || combined.contains("lenovo") -> OemFamily.MOTOROLA
            combined.contains("oppo") ||
                combined.contains("realme") ||
                combined.contains("oneplus") ||
                combined.contains("oplus") -> OemFamily.OPPO_REALME_ONEPLUS
            combined.contains("huawei") || combined.contains("honor") -> OemFamily.HUAWEI_HONOR
            combined.contains("vivo") || combined.contains("iqoo") -> OemFamily.VIVO_IQOO
            combined.contains("google") -> OemFamily.PIXEL_AOSP
            else -> OemFamily.OTHER
        }
    }

    fun accessibilityIntents(
        serviceComponent: String,
        @Suppress("UNUSED_PARAMETER") device: DeviceInfo = DeviceInfo.current()
    ): List<IntentSpec> = listOf(
        IntentSpec(ACTION_ACCESSIBILITY_SETTINGS, fragmentArgKey = serviceComponent),
        IntentSpec(ACTION_ACCESSIBILITY_SETTINGS),
        IntentSpec(ACTION_SETTINGS)
    )

    fun batteryIntents(
        packageName: String,
        appLabel: String,
        isPlay: Boolean,
        device: DeviceInfo = DeviceInfo.current()
    ): List<IntentSpec> {
        val pkgUri = "package:$packageName"
        return when (detectFamily(device)) {
            OemFamily.XIAOMI_MIUI_HYPEROS -> listOf(
                // PowerKeeper costuma engolir ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS sem abrir nada.
                IntentSpec(
                    action = null,
                    componentPkg = PKG_MIUI_POWERKEEPER,
                    componentCls = CLS_MIUI_HIDDEN_APPS,
                    stringExtras = mapOf("package_name" to packageName, "package_label" to appLabel)
                ),
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                IntentSpec(action = null, componentPkg = PKG_MIUI_SECURITY_CENTER, componentCls = CLS_MIUI_AUTOSTART),
                IntentSpec(ACTION_SETTINGS)
            )
            OemFamily.SAMSUNG -> buildList {
                if (!isPlay) add(IntentSpec(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, dataUri = pkgUri))
                add(IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri))
                add(IntentSpec(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                add(IntentSpec(ACTION_SETTINGS))
            }
            OemFamily.MOTOROLA -> buildList {
                if (!isPlay) add(IntentSpec(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, dataUri = pkgUri))
                add(IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri))
                add(IntentSpec(ACTION_SETTINGS, fragmentArgKey = FRAGMENT_KEY_TOP_LEVEL_BATTERY))
                add(IntentSpec(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                add(IntentSpec(ACTION_SETTINGS))
            }
            OemFamily.OPPO_REALME_ONEPLUS -> listOf(
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(action = null, componentPkg = PKG_OPLUS_BATTERY, componentCls = CLS_OPLUS_POWER_CONSUMPTION),
                IntentSpec(action = null, componentPkg = PKG_COLOROS_SAFECENTER, componentCls = CLS_COLOROS_STARTUP),
                IntentSpec(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                IntentSpec(ACTION_SETTINGS)
            )
            OemFamily.HUAWEI_HONOR -> listOf(
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(action = null, componentPkg = PKG_HUAWEI_SYSTEMMANAGER, componentCls = CLS_HUAWEI_PROTECT),
                IntentSpec(action = null, componentPkg = PKG_HUAWEI_SYSTEMMANAGER, componentCls = CLS_HUAWEI_STARTUP),
                IntentSpec(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                IntentSpec(ACTION_SETTINGS)
            )
            OemFamily.VIVO_IQOO -> listOf(
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(action = null, componentPkg = PKG_IQOO_SECURE, componentCls = CLS_IQOO_BG_STARTUP),
                IntentSpec(action = null, componentPkg = PKG_VIVO_PERMMANAGER, componentCls = CLS_VIVO_BG_STARTUP),
                IntentSpec(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                IntentSpec(ACTION_SETTINGS)
            )
            OemFamily.PIXEL_AOSP, OemFamily.OTHER -> if (isPlay) {
                listOf(
                    IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                    IntentSpec(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                    IntentSpec(ACTION_SETTINGS)
                )
            } else {
                listOf(
                    IntentSpec(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, dataUri = pkgUri),
                    IntentSpec(ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                    IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                    IntentSpec(ACTION_SETTINGS)
                )
            }
        }
    }

    fun oemBackgroundIntents(
        packageName: String,
        device: DeviceInfo = DeviceInfo.current()
    ): List<IntentSpec> {
        val pkgUri = "package:$packageName"
        return when (detectFamily(device)) {
            OemFamily.XIAOMI_MIUI_HYPEROS -> listOf(
                IntentSpec(
                    action = ACTION_MIUI_APP_PERM_EDITOR,
                    componentPkg = PKG_MIUI_SECURITY_CENTER,
                    componentCls = CLS_MIUI_PERM_EDITOR,
                    stringExtras = mapOf("extra_pkgname" to packageName)
                ),
                IntentSpec(action = null, componentPkg = PKG_MIUI_SECURITY_CENTER, componentCls = CLS_MIUI_AUTOSTART),
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(ACTION_SETTINGS)
            )
            OemFamily.OPPO_REALME_ONEPLUS -> listOf(
                IntentSpec(action = null, componentPkg = PKG_COLOROS_SAFECENTER, componentCls = CLS_COLOROS_STARTUP),
                IntentSpec(action = null, componentPkg = PKG_OPLUS_BATTERY, componentCls = CLS_OPLUS_POWER_CONSUMPTION),
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(ACTION_SETTINGS)
            )
            OemFamily.HUAWEI_HONOR -> listOf(
                IntentSpec(action = null, componentPkg = PKG_HUAWEI_SYSTEMMANAGER, componentCls = CLS_HUAWEI_STARTUP),
                IntentSpec(action = null, componentPkg = PKG_HUAWEI_SYSTEMMANAGER, componentCls = CLS_HUAWEI_PROTECT),
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(ACTION_SETTINGS)
            )
            OemFamily.VIVO_IQOO -> listOf(
                IntentSpec(action = null, componentPkg = PKG_IQOO_SECURE, componentCls = CLS_IQOO_BG_STARTUP),
                IntentSpec(action = null, componentPkg = PKG_VIVO_PERMMANAGER, componentCls = CLS_VIVO_BG_STARTUP),
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(ACTION_SETTINGS)
            )
            OemFamily.SAMSUNG, OemFamily.MOTOROLA, OemFamily.PIXEL_AOSP, OemFamily.OTHER -> listOf(
                IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri),
                IntentSpec(ACTION_SETTINGS)
            )
        }
    }

    fun overlayIntents(
        packageName: String,
        device: DeviceInfo = DeviceInfo.current()
    ): List<IntentSpec> = buildList {
        val pkgUri = "package:$packageName"
        add(IntentSpec(ACTION_MANAGE_OVERLAY_PERMISSION, dataUri = pkgUri))
        add(IntentSpec(ACTION_MANAGE_OVERLAY_PERMISSION))
        if (detectFamily(device) == OemFamily.XIAOMI_MIUI_HYPEROS) {
            add(
                IntentSpec(
                    action = ACTION_MIUI_APP_PERM_EDITOR,
                    componentPkg = PKG_MIUI_SECURITY_CENTER,
                    componentCls = CLS_MIUI_PERM_EDITOR,
                    stringExtras = mapOf("extra_pkgname" to packageName)
                )
            )
        }
        add(IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = pkgUri))
        add(IntentSpec(ACTION_SETTINGS))
    }

    fun notificationIntents(packageName: String, uid: Int = -1): List<IntentSpec> = listOf(
        IntentSpec(
            action = ACTION_APP_NOTIFICATION_SETTINGS,
            stringExtras = mapOf(
                EXTRA_APP_PACKAGE to packageName,
                "app_package" to packageName
            ),
            intExtras = if (uid >= 0) mapOf("app_uid" to uid) else emptyMap()
        ),
        IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = "package:$packageName"),
        IntentSpec(ACTION_SETTINGS)
    )

    fun appDetailsIntents(packageName: String): List<IntentSpec> = listOf(
        IntentSpec(ACTION_APPLICATION_DETAILS_SETTINGS, dataUri = "package:$packageName"),
        IntentSpec(ACTION_MANAGE_APPLICATIONS_SETTINGS),
        IntentSpec(ACTION_SETTINGS)
    )

    fun developerOptionsIntents(highlightWireless: Boolean): List<IntentSpec> = buildList {
        if (highlightWireless) {
            add(IntentSpec(ACTION_APPLICATION_DEVELOPMENT_SETTINGS, fragmentArgKey = FRAGMENT_KEY_WIRELESS_DEBUG))
        }
        add(IntentSpec(ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        add(IntentSpec(ACTION_SETTINGS))
    }

    fun aboutPhoneIntents(): List<IntentSpec> = listOf(
        IntentSpec(ACTION_DEVICE_INFO_SETTINGS, fragmentArgKey = FRAGMENT_KEY_BUILD_NUMBER),
        IntentSpec(ACTION_DEVICE_INFO_SETTINGS),
        IntentSpec(ACTION_SETTINGS)
    )

    fun wifiIntents(): List<IntentSpec> = listOf(
        IntentSpec(ACTION_WIFI_PANEL),
        IntentSpec(ACTION_WIFI_SETTINGS),
        IntentSpec(ACTION_SETTINGS)
    )

    fun brandGuide(device: DeviceInfo = DeviceInfo.current()): BrandGuide {
        val family = detectFamily(device)
        val combined = "${device.manufacturer} ${device.brand}".lowercase()
        return when (family) {
            OemFamily.XIAOMI_MIUI_HYPEROS -> {
                val hyper = isHyperOs(device)
                BrandGuide(
                    family = family,
                    brand = if (hyper) "Xiaomi / Redmi / POCO (HyperOS)" else "Xiaomi / Redmi / POCO",
                    aboutPath = "Configurações > Sobre o telefone",
                    buildLabel = "Versão do HyperOS (ou Versão da MIUI)",
                    devOptionsPath = "Configurações > Configurações adicionais > Opções do desenvolvedor",
                    accessibilityPath = "Configurações > Configurações adicionais > Acessibilidade > Apps transferidos por download > Ligeirinho",
                    restrictedPath = if (hyper) {
                        "No HyperOS, abra Informações do app, role até o fim da tela e toque em “Permitir configurações restritas”."
                    } else {
                        "Em Informações do app, toque nos 3 pontinhos (⋮) no canto superior ou role até o fim da tela e toque em “Permitir configurações restritas”."
                    },
                    needsOemBackgroundButton = true,
                    batteryExtra = "Na Xiaomi/Redmi/POCO, confira também: Configurações > Apps > Gerenciar apps > Ligeirinho > " +
                        "Economia de bateria > Sem restrições, e ligue “Inicialização automática” e “Exibir janelas pop-up em segundo plano”.",
                    tapExtra = "Na Xiaomi, ligue também “Depuração USB (configurações de segurança)” nas Opções do " +
                        "desenvolvedor. Sem ela o Android recusa os toques automáticos."
                )
            }
            OemFamily.SAMSUNG -> BrandGuide(
                family = family,
                brand = "Samsung",
                aboutPath = "Configurações > Sobre o telefone > Informações do software",
                buildLabel = "Número de compilação",
                devOptionsPath = "Configurações > Opções do desenvolvedor (no fim da lista)",
                accessibilityPath = "Configurações > Acessibilidade > Apps instalados > Ligeirinho",
                restrictedPath = "Em Informações do app, toque nos 3 pontinhos (⋮) no canto superior direito e em “Permitir configurações restritas”.",
                needsOemBackgroundButton = false,
                batteryExtra = "Na Samsung, confira também: Configurações > Bateria > Limites de uso em segundo plano, " +
                    "e tire o Ligeirinho de “Apps em suspensão”.",
                tapExtra = null
            )
            OemFamily.MOTOROLA -> BrandGuide(
                family = family,
                brand = "Motorola",
                aboutPath = "Configurações > Sobre o telefone",
                buildLabel = "Número da versão (último item da tela)",
                devOptionsPath = "Configurações > Sistema > Opções do desenvolvedor",
                accessibilityPath = "Configurações > Acessibilidade > Ligeirinho (em “Apps baixados”)",
                restrictedPath = "Em Informações do app, toque nos 3 pontinhos (⋮) no canto superior direito e em “Permitir configurações restritas”.",
                needsOemBackgroundButton = false,
                batteryExtra = "Na Motorola, confira em Configurações > Bateria > Uso da bateria do app e marque “Irrestrito”.",
                tapExtra = null
            )
            OemFamily.PIXEL_AOSP -> BrandGuide(
                family = family,
                brand = "Google Pixel",
                aboutPath = "Configurações > Sobre o telefone",
                buildLabel = "Número da versão (último item da tela)",
                devOptionsPath = "Configurações > Sistema > Opções do desenvolvedor",
                accessibilityPath = "Configurações > Acessibilidade > Ligeirinho (em “Apps baixados”)",
                restrictedPath = "Em Informações do app, toque nos 3 pontinhos (⋮) no canto superior direito e em “Permitir configurações restritas”.",
                needsOemBackgroundButton = false,
                batteryExtra = null,
                tapExtra = null
            )
            OemFamily.OPPO_REALME_ONEPLUS -> {
                val label = when {
                    combined.contains("oneplus") -> "OnePlus"
                    combined.contains("realme") -> "Realme"
                    else -> "Oppo"
                }
                BrandGuide(
                    family = family,
                    brand = label,
                    aboutPath = "Configurações > Sobre o dispositivo > Versão",
                    buildLabel = "Número da versão",
                    devOptionsPath = "Configurações > Configurações adicionais > Opções do desenvolvedor",
                    accessibilityPath = "Configurações > Configurações adicionais > Acessibilidade > Apps baixados > Ligeirinho",
                    restrictedPath = "Em Informações do app, toque nos 3 pontinhos (⋮) no canto superior direito e em “Permitir configurações restritas”.",
                    needsOemBackgroundButton = true,
                    batteryExtra = "Confira também: Configurações > Bateria > permita a atividade em segundo plano e a inicialização automática do Ligeirinho.",
                    tapExtra = "Se os toques não funcionarem, ligue também “Desativar monitoramento de permissões” " +
                        "nas Opções do desenvolvedor."
                )
            }
            OemFamily.HUAWEI_HONOR -> {
                val label = if (combined.contains("honor")) "Honor" else "Huawei"
                BrandGuide(
                    family = family,
                    brand = label,
                    aboutPath = "Configurações > Sobre o telefone",
                    buildLabel = "Número da versão",
                    devOptionsPath = "Configurações > Sistema e atualizações > Opções do desenvolvedor",
                    accessibilityPath = "Configurações > Recursos de acessibilidade > Acessibilidade > Serviços instalados > Ligeirinho",
                    restrictedPath = "Em Informações do app, toque nos 3 pontinhos (⋮) no canto superior e em “Permitir configurações restritas”.",
                    needsOemBackgroundButton = true,
                    batteryExtra = "Em $label, abra Gerenciador do telefone > Inicialização de apps, desative “Gerenciar automaticamente” no Ligeirinho e ative Execução em segundo plano.",
                    tapExtra = null
                )
            }
            OemFamily.VIVO_IQOO -> {
                val label = if (combined.contains("iqoo")) "iQOO" else "Vivo"
                BrandGuide(
                    family = family,
                    brand = label,
                    aboutPath = "Configurações > Sobre o telefone > Informações do software",
                    buildLabel = "Número da compilação",
                    devOptionsPath = "Configurações > Sistema > Opções do desenvolvedor",
                    accessibilityPath = "Configurações > Atalhos e acessibilidade > Acessibilidade > Ligeirinho",
                    restrictedPath = "Em Informações do app, toque nos 3 pontinhos (⋮) no canto superior direito e em “Permitir configurações restritas”.",
                    needsOemBackgroundButton = true,
                    batteryExtra = "Em $label, abra Configurações > Bateria > Consumo em segundo plano e permita o Ligeirinho rodar em segundo plano e iniciar automaticamente.",
                    tapExtra = null
                )
            }
            OemFamily.OTHER -> {
                val label = device.manufacturer.ifBlank { device.brand }.ifBlank { "Android" }
                    .replaceFirstChar { it.uppercase() }
                BrandGuide(
                    family = family,
                    brand = label,
                    aboutPath = "Configurações > Sobre o telefone (às vezes dentro de “Informações do software”)",
                    buildLabel = "Número da versão (ou “Número de compilação”)",
                    devOptionsPath = "Configurações > Sistema > Opções do desenvolvedor",
                    accessibilityPath = "Configurações > Acessibilidade > Ligeirinho (em “Apps baixados” ou “Apps instalados”)",
                    restrictedPath = "Em Informações do app, toque nos 3 pontinhos (⋮) no canto superior direito (ou no fim da tela) e em “Permitir configurações restritas”.",
                    needsOemBackgroundButton = false,
                    batteryExtra = null,
                    tapExtra = null
                )
            }
        }
    }
}
