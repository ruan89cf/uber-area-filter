package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.setup.OemSettingsNavigator
import com.ligeirinho.filtrocorridas.setup.OemSettingsNavigator.DeviceInfo
import com.ligeirinho.filtrocorridas.setup.OemSettingsNavigator.OemFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OemSettingsNavigatorTest {

    private val pkg = "com.ligeirinho.filtrocorridas"
    private val label = "Ligeirinho"
    private val serviceCmp = "$pkg/$pkg.service.UberAccessibilityService"

    private val xiaomiMiui = DeviceInfo(manufacturer = "Xiaomi", brand = "Xiaomi", display = "TKQ1.221114.001", miuiVersion = "V14")
    private val redmi = DeviceInfo(manufacturer = "Xiaomi", brand = "Redmi", display = "UKQ1.230804.001", miuiVersion = "V140")
    private val poco = DeviceInfo(manufacturer = "Google", brand = "POCO", display = "UKQ1.230804.001")
    private val hyperOs = DeviceInfo(manufacturer = "Xiaomi", brand = "Redmi", display = "HyperOS 1.0", miuiVersion = "V816", hyperOsVersion = "OS1.0.5.0")
    private val hyperOsPropOnly = DeviceInfo(manufacturer = "GenericOEM", brand = "GenericOEM", display = "BUILD123", hyperOsVersion = "OS2.0.1.0")
    private val samsung = DeviceInfo(manufacturer = "samsung", brand = "samsung")
    private val motorola = DeviceInfo(manufacturer = "motorola", brand = "motorola")
    private val oppo = DeviceInfo(manufacturer = "OPPO", brand = "OPPO")
    private val realme = DeviceInfo(manufacturer = "realme", brand = "realme")
    private val onePlus = DeviceInfo(manufacturer = "OnePlus", brand = "OnePlus")
    private val huawei = DeviceInfo(manufacturer = "HUAWEI", brand = "HUAWEI")
    private val honor = DeviceInfo(manufacturer = "HONOR", brand = "HONOR")
    private val vivo = DeviceInfo(manufacturer = "vivo", brand = "vivo")
    private val iqoo = DeviceInfo(manufacturer = "vivo", brand = "iQOO")
    private val pixel = DeviceInfo(manufacturer = "Google", brand = "google")
    private val generic = DeviceInfo(manufacturer = "Positivo", brand = "Twist")

    @Test
    fun detectFamilyCoversAllBrandsAndSystemProperties() {
        assertEquals(OemFamily.XIAOMI_MIUI_HYPEROS, OemSettingsNavigator.detectFamily(xiaomiMiui))
        assertEquals(OemFamily.XIAOMI_MIUI_HYPEROS, OemSettingsNavigator.detectFamily(redmi))
        assertEquals(OemFamily.XIAOMI_MIUI_HYPEROS, OemSettingsNavigator.detectFamily(poco))
        assertEquals(OemFamily.XIAOMI_MIUI_HYPEROS, OemSettingsNavigator.detectFamily(hyperOs))
        assertEquals(OemFamily.XIAOMI_MIUI_HYPEROS, OemSettingsNavigator.detectFamily(hyperOsPropOnly))
        assertEquals(OemFamily.SAMSUNG, OemSettingsNavigator.detectFamily(samsung))
        assertEquals(OemFamily.MOTOROLA, OemSettingsNavigator.detectFamily(motorola))
        assertEquals(OemFamily.OPPO_REALME_ONEPLUS, OemSettingsNavigator.detectFamily(oppo))
        assertEquals(OemFamily.OPPO_REALME_ONEPLUS, OemSettingsNavigator.detectFamily(realme))
        assertEquals(OemFamily.OPPO_REALME_ONEPLUS, OemSettingsNavigator.detectFamily(onePlus))
        assertEquals(OemFamily.HUAWEI_HONOR, OemSettingsNavigator.detectFamily(huawei))
        assertEquals(OemFamily.HUAWEI_HONOR, OemSettingsNavigator.detectFamily(honor))
        assertEquals(OemFamily.VIVO_IQOO, OemSettingsNavigator.detectFamily(vivo))
        assertEquals(OemFamily.VIVO_IQOO, OemSettingsNavigator.detectFamily(iqoo))
        assertEquals(OemFamily.PIXEL_AOSP, OemSettingsNavigator.detectFamily(pixel))
        assertEquals(OemFamily.OTHER, OemSettingsNavigator.detectFamily(generic))
    }

    @Test
    fun isHyperOsDetectsPropertyDisplayAndV816() {
        assertTrue(OemSettingsNavigator.isHyperOs(hyperOs))
        assertTrue(OemSettingsNavigator.isHyperOs(hyperOsPropOnly))
        assertTrue(OemSettingsNavigator.isHyperOs(DeviceInfo("Xiaomi", "Redmi", miuiVersion = "V816")))
        assertFalse(OemSettingsNavigator.isHyperOs(xiaomiMiui))
        assertFalse(OemSettingsNavigator.isHyperOs(samsung))
    }

    @Test
    fun accessibilityChainIncludesFragmentArgPlainFallbackAndSettings() {
        val specs = OemSettingsNavigator.accessibilityIntents(serviceCmp, redmi)
        assertEquals(3, specs.size)
        assertEquals(OemSettingsNavigator.ACTION_ACCESSIBILITY_SETTINGS, specs[0].action)
        assertEquals(serviceCmp, specs[0].fragmentArgKey)
        assertEquals(OemSettingsNavigator.ACTION_ACCESSIBILITY_SETTINGS, specs[1].action)
        assertNull(specs[1].fragmentArgKey)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, specs[2].action)
    }

    @Test
    fun xiaomiAndRedmiBatteryAvoidsRequestIgnoreBatteryOptimizations() {
        for (device in listOf(xiaomiMiui, redmi, poco, hyperOs)) {
            for (isPlay in listOf(false, true)) {
                val specs = OemSettingsNavigator.batteryIntents(pkg, label, isPlay, device)
                assertTrue(
                    "Xiaomi nao deve usar ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
                    specs.none { it.action == OemSettingsNavigator.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS }
                )
                assertEquals(OemSettingsNavigator.PKG_MIUI_POWERKEEPER, specs[0].componentPkg)
                assertEquals(OemSettingsNavigator.CLS_MIUI_HIDDEN_APPS, specs[0].componentCls)
                assertEquals(pkg, specs[0].stringExtras["package_name"])
                assertEquals(label, specs[0].stringExtras["package_label"])
                assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, specs[1].action)
                assertEquals("package:$pkg", specs[1].dataUri)
                assertEquals(OemSettingsNavigator.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, specs[2].action)
                assertEquals(OemSettingsNavigator.PKG_MIUI_SECURITY_CENTER, specs[3].componentPkg)
                assertEquals(OemSettingsNavigator.CLS_MIUI_AUTOSTART, specs[3].componentCls)
                assertEquals(OemSettingsNavigator.ACTION_SETTINGS, specs.last().action)
            }
        }
    }

    @Test
    fun samsungBatteryRespectsSideloadVsPlay() {
        val sideload = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = false, samsung)
        assertEquals(OemSettingsNavigator.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, sideload[0].action)
        assertEquals("package:$pkg", sideload[0].dataUri)
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, sideload[1].action)
        assertEquals(OemSettingsNavigator.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, sideload[2].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, sideload.last().action)

        val play = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = true, samsung)
        assertTrue(play.none { it.action == OemSettingsNavigator.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, play[0].action)
        assertEquals(OemSettingsNavigator.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, play[1].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, play.last().action)
    }

    @Test
    fun motorolaBatteryIncludesTopLevelBatterySettingsFallback() {
        val sideload = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = false, motorola)
        assertEquals(OemSettingsNavigator.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, sideload[0].action)
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, sideload[1].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, sideload[2].action)
        assertEquals(OemSettingsNavigator.FRAGMENT_KEY_TOP_LEVEL_BATTERY, sideload[2].fragmentArgKey)
        assertEquals(OemSettingsNavigator.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, sideload[3].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, sideload.last().action)

        val play = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = true, motorola)
        assertTrue(play.none { it.action == OemSettingsNavigator.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, play[0].action)
        assertEquals(OemSettingsNavigator.FRAGMENT_KEY_TOP_LEVEL_BATTERY, play[1].fragmentArgKey)
    }

    @Test
    fun otherOemBatteryChainsStartWithAppDetailsAndIncludeOemComponent() {
        val oppoSpecs = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = false, oppo)
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, oppoSpecs[0].action)
        assertTrue(oppoSpecs.any { it.componentPkg == OemSettingsNavigator.PKG_OPLUS_BATTERY })
        assertTrue(oppoSpecs.any { it.componentPkg == OemSettingsNavigator.PKG_COLOROS_SAFECENTER })
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, oppoSpecs.last().action)

        val huaweiSpecs = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = false, huawei)
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, huaweiSpecs[0].action)
        assertTrue(huaweiSpecs.any { it.componentPkg == OemSettingsNavigator.PKG_HUAWEI_SYSTEMMANAGER })
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, huaweiSpecs.last().action)

        val vivoSpecs = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = false, vivo)
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, vivoSpecs[0].action)
        assertTrue(vivoSpecs.any { it.componentPkg == OemSettingsNavigator.PKG_IQOO_SECURE })
        assertTrue(vivoSpecs.any { it.componentPkg == OemSettingsNavigator.PKG_VIVO_PERMMANAGER })
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, vivoSpecs.last().action)
    }

    @Test
    fun pixelAndGenericBatteryRespectsSideloadVsPlay() {
        for (device in listOf(pixel, generic)) {
            val sideload = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = false, device)
            assertEquals(OemSettingsNavigator.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, sideload[0].action)
            assertEquals(OemSettingsNavigator.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, sideload[1].action)
            assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, sideload[2].action)
            assertEquals(OemSettingsNavigator.ACTION_SETTINGS, sideload.last().action)

            val play = OemSettingsNavigator.batteryIntents(pkg, label, isPlay = true, device)
            assertTrue(play.none { it.action == OemSettingsNavigator.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS })
            assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, play[0].action)
            assertEquals(OemSettingsNavigator.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, play[1].action)
            assertEquals(OemSettingsNavigator.ACTION_SETTINGS, play.last().action)
        }
    }

    @Test
    fun oemBackgroundIntentsIncludeManufacturerSpecificShortcuts() {
        val miSpecs = OemSettingsNavigator.oemBackgroundIntents(pkg, hyperOs)
        assertEquals(OemSettingsNavigator.ACTION_MIUI_APP_PERM_EDITOR, miSpecs[0].action)
        assertEquals(OemSettingsNavigator.PKG_MIUI_SECURITY_CENTER, miSpecs[0].componentPkg)
        assertEquals(OemSettingsNavigator.CLS_MIUI_PERM_EDITOR, miSpecs[0].componentCls)
        assertEquals(pkg, miSpecs[0].stringExtras["extra_pkgname"])
        assertEquals(OemSettingsNavigator.CLS_MIUI_AUTOSTART, miSpecs[1].componentCls)
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, miSpecs[2].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, miSpecs.last().action)

        val oppoSpecs = OemSettingsNavigator.oemBackgroundIntents(pkg, realme)
        assertEquals(OemSettingsNavigator.PKG_COLOROS_SAFECENTER, oppoSpecs[0].componentPkg)
        assertEquals(OemSettingsNavigator.PKG_OPLUS_BATTERY, oppoSpecs[1].componentPkg)

        val huaweiSpecs = OemSettingsNavigator.oemBackgroundIntents(pkg, honor)
        assertEquals(OemSettingsNavigator.PKG_HUAWEI_SYSTEMMANAGER, huaweiSpecs[0].componentPkg)

        val vivoSpecs = OemSettingsNavigator.oemBackgroundIntents(pkg, iqoo)
        assertEquals(OemSettingsNavigator.PKG_IQOO_SECURE, vivoSpecs[0].componentPkg)
        assertEquals(OemSettingsNavigator.PKG_VIVO_PERMMANAGER, vivoSpecs[1].componentPkg)

        val pixelSpecs = OemSettingsNavigator.oemBackgroundIntents(pkg, pixel)
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, pixelSpecs[0].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, pixelSpecs[1].action)
    }

    @Test
    fun overlayIntentsIncludeDataUriBareActionAndXiaomiPermEditor() {
        val xiaomiSpecs = OemSettingsNavigator.overlayIntents(pkg, redmi)
        assertEquals(OemSettingsNavigator.ACTION_MANAGE_OVERLAY_PERMISSION, xiaomiSpecs[0].action)
        assertEquals("package:$pkg", xiaomiSpecs[0].dataUri)
        assertEquals(OemSettingsNavigator.ACTION_MANAGE_OVERLAY_PERMISSION, xiaomiSpecs[1].action)
        assertNull(xiaomiSpecs[1].dataUri)
        assertEquals(OemSettingsNavigator.ACTION_MIUI_APP_PERM_EDITOR, xiaomiSpecs[2].action)
        assertEquals(pkg, xiaomiSpecs[2].stringExtras["extra_pkgname"])
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, xiaomiSpecs[3].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, xiaomiSpecs[4].action)

        val samsungSpecs = OemSettingsNavigator.overlayIntents(pkg, samsung)
        assertTrue(samsungSpecs.none { it.action == OemSettingsNavigator.ACTION_MIUI_APP_PERM_EDITOR })
        assertEquals(4, samsungSpecs.size)
    }

    @Test
    fun notificationAndAppDetailsAndSettingsChainsHaveExpectedExtrasAndFallbacks() {
        val notifWithUid = OemSettingsNavigator.notificationIntents(pkg, uid = 10234)
        assertEquals(OemSettingsNavigator.ACTION_APP_NOTIFICATION_SETTINGS, notifWithUid[0].action)
        assertEquals(pkg, notifWithUid[0].stringExtras[OemSettingsNavigator.EXTRA_APP_PACKAGE])
        assertEquals(pkg, notifWithUid[0].stringExtras["app_package"])
        assertEquals(10234, notifWithUid[0].intExtras["app_uid"])
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, notifWithUid[1].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, notifWithUid[2].action)

        val notifNoUid = OemSettingsNavigator.notificationIntents(pkg, uid = -1)
        assertTrue(notifNoUid[0].intExtras.isEmpty())

        val details = OemSettingsNavigator.appDetailsIntents(pkg)
        assertEquals(OemSettingsNavigator.ACTION_APPLICATION_DETAILS_SETTINGS, details[0].action)
        assertEquals("package:$pkg", details[0].dataUri)
        assertEquals(OemSettingsNavigator.ACTION_MANAGE_APPLICATIONS_SETTINGS, details[1].action)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, details[2].action)

        val devHighlight = OemSettingsNavigator.developerOptionsIntents(highlightWireless = true)
        assertEquals(3, devHighlight.size)
        assertEquals(OemSettingsNavigator.FRAGMENT_KEY_WIRELESS_DEBUG, devHighlight[0].fragmentArgKey)
        assertNull(devHighlight[1].fragmentArgKey)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, devHighlight[2].action)

        val devPlain = OemSettingsNavigator.developerOptionsIntents(highlightWireless = false)
        assertEquals(2, devPlain.size)
        assertNull(devPlain[0].fragmentArgKey)

        val about = OemSettingsNavigator.aboutPhoneIntents()
        assertEquals(3, about.size)
        assertEquals(OemSettingsNavigator.ACTION_DEVICE_INFO_SETTINGS, about[0].action)
        assertEquals(OemSettingsNavigator.FRAGMENT_KEY_BUILD_NUMBER, about[0].fragmentArgKey)
        assertEquals(OemSettingsNavigator.ACTION_DEVICE_INFO_SETTINGS, about[1].action)
        assertNull(about[1].fragmentArgKey)
        assertEquals(OemSettingsNavigator.ACTION_SETTINGS, about[2].action)
    }

    @Test
    fun brandGuidePopulatesOemPathsAndHyperOsRestrictedGuidance() {
        val hyperGuide = OemSettingsNavigator.brandGuide(hyperOs)
        assertEquals(OemFamily.XIAOMI_MIUI_HYPEROS, hyperGuide.family)
        assertTrue(hyperGuide.needsOemBackgroundButton)
        assertTrue(hyperGuide.accessibilityPath.contains("Apps transferidos por download"))
        assertTrue(hyperGuide.restrictedPath.contains("fim da tela"))
        assertNotNull(hyperGuide.batteryExtra)
        assertNotNull(hyperGuide.tapExtra)

        val miuiGuide = OemSettingsNavigator.brandGuide(redmi)
        assertEquals(OemFamily.XIAOMI_MIUI_HYPEROS, miuiGuide.family)
        assertTrue(miuiGuide.needsOemBackgroundButton)
        assertTrue(miuiGuide.accessibilityPath.contains("Apps transferidos por download"))

        val samsungGuide = OemSettingsNavigator.brandGuide(samsung)
        assertEquals(OemFamily.SAMSUNG, samsungGuide.family)
        assertFalse(samsungGuide.needsOemBackgroundButton)
        assertTrue(samsungGuide.restrictedPath.contains("3 pontinhos"))

        val motoGuide = OemSettingsNavigator.brandGuide(motorola)
        assertEquals(OemFamily.MOTOROLA, motoGuide.family)
        assertFalse(motoGuide.needsOemBackgroundButton)
        assertNotNull(motoGuide.batteryExtra)

        for (device in listOf(oppo, realme, onePlus, huawei, honor, vivo, iqoo)) {
            val guide = OemSettingsNavigator.brandGuide(device)
            assertTrue("${device.brand} deve exibir botao OEM", guide.needsOemBackgroundButton)
            assertNotNull(guide.batteryExtra)
        }

        val onePlusGuide = OemSettingsNavigator.brandGuide(onePlus)
        assertEquals("OnePlus", onePlusGuide.brand)
        val honorGuide = OemSettingsNavigator.brandGuide(honor)
        assertEquals("Honor", honorGuide.brand)
        val iqooGuide = OemSettingsNavigator.brandGuide(iqoo)
        assertEquals("iQOO", iqooGuide.brand)

        val pixelGuide = OemSettingsNavigator.brandGuide(pixel)
        assertEquals(OemFamily.PIXEL_AOSP, pixelGuide.family)
        assertFalse(pixelGuide.needsOemBackgroundButton)

        val genericGuide = OemSettingsNavigator.brandGuide(generic)
        assertEquals(OemFamily.OTHER, genericGuide.family)
        assertFalse(genericGuide.needsOemBackgroundButton)
        assertEquals("Positivo", genericGuide.brand)
    }
}
