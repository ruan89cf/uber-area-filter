package com.ligeirinho.filtrocorridas

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.PlatformId
import com.ligeirinho.filtrocorridas.platforms.PlatformRulesStore
import com.ligeirinho.filtrocorridas.setup.OemSettingsNavigator
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.ui.MainActivity
import com.ligeirinho.filtrocorridas.ui.SetupWizardActivity
import com.ligeirinho.filtrocorridas.vehicle.VehicleReaders
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceFarmSmokeTest {

    private companion object {
        const val TAG = "DeviceFarmSmokeTest"
    }

    @Test
    fun appLaunchesAndRendersWindowMetrics() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext as Application
        val resumedRef = AtomicReference<Activity?>(null)
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) {
                resumedRef.set(activity)
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                resumedRef.compareAndSet(activity, null)
            }
        }

        app.registerActivityLifecycleCallbacks(callbacks)
        try {
            val launchIntent = Intent(app, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            app.startActivity(launchIntent)
            instrumentation.waitForIdleSync()

            // MainActivity may immediately redirect to AccountActivity/OnboardingActivity when logged out.
            var active: Activity? = null
            var root: View? = null
            val deadline = SystemClock.uptimeMillis() + 8_000L
            while (SystemClock.uptimeMillis() < deadline) {
                val candidate = resumedRef.get()
                if (candidate != null && !candidate.isFinishing && !candidate.isDestroyed) {
                    instrumentation.runOnMainSync {
                        val decor = candidate.window?.decorView
                        if (decor != null && decor.width > 0 && decor.height > 0) {
                            active = candidate
                            root = decor
                        }
                    }
                    if (active != null && root != null) break
                }
                SystemClock.sleep(200L)
            }

            assertNotNull("Expected a resumed, non-finishing Activity after launching MainActivity", active)
            assertNotNull("Expected resumed Activity decorView with positive dimensions", root)

            val activity = active!!
            val wm = activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = wm.currentWindowMetrics.bounds
            val densityDpi = activity.resources.displayMetrics.densityDpi

            assertTrue("Window width must be > 0, got ${bounds.width()}", bounds.width() > 0)
            assertTrue("Window height must be > 0, got ${bounds.height()}", bounds.height() > 0)
            assertTrue("densityDpi must be > 0, got $densityDpi", densityDpi > 0)

            val summary = buildString {
                append("DEVICE=").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
                append(" | BRAND=").append(Build.BRAND)
                append(" | SDK=").append(Build.VERSION.SDK_INT)
                append(" (").append(Build.VERSION.RELEASE).append(")")
                append(" | WINDOW=").append(bounds.width()).append("x").append(bounds.height())
                append(" | DENSITY_DPI=").append(densityDpi)
                append(" | RESUMED=").append(activity.javaClass.simpleName)
                append(" | DECOR=").append(root!!.width).append("x").append(root!!.height)
            }
            Log.i(TAG, summary)
            println(summary)

            instrumentation.runOnMainSync {
                activity.finish()
            }
        } finally {
            app.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }

    @Test
    fun setupWizardRendersAndDisplaysBrandGuide() {
        val guide = SetupChecks.brandGuide()
        assertTrue("BrandGuide.brand must not be blank", guide.brand.isNotBlank())
        assertTrue("BrandGuide.accessibilityPath must not be blank", guide.accessibilityPath.isNotBlank())
        assertTrue("BrandGuide.restrictedPath must not be blank", guide.restrictedPath.isNotBlank())

        ActivityScenario.launch(SetupWizardActivity::class.java).use { scenario ->
            var decorHeight = 0
            var decorWidth = 0
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                decorWidth = decor.width
                decorHeight = decor.height
                assertNotNull(decor)
                assertTrue("SetupWizardActivity decorView.height must be > 0, got $decorHeight", decorHeight > 0)
                assertTrue("SetupWizardActivity decorView.width must be > 0, got $decorWidth", decorWidth > 0)
            }
            val msg = "SETUP_WIZARD_OK | BRAND=${guide.brand} | FAMILY=${guide.family} | DECOR=${decorWidth}x${decorHeight}"
            Log.i(TAG, msg)
            println(msg)
        }
    }

    @Test
    fun allPermissionIntentChainsResolveOnRealOs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager
        val device = OemSettingsNavigator.DeviceInfo.current()
        val family = OemSettingsNavigator.detectFamily(device)
        assertNotNull("OemSettingsNavigator.detectFamily must not return null", family)

        val chains = linkedMapOf<String, List<Intent>>(
            "accessibilityIntents" to SetupChecks.accessibilityIntents(context),
            "overlayIntents" to SetupChecks.overlayIntents(context),
            "batteryIntents" to SetupChecks.batteryIntents(context),
            "notificationIntents" to SetupChecks.notificationIntents(context),
            "appDetailsIntents" to SetupChecks.appDetailsIntents(context),
            "developerOptionsIntents" to SetupChecks.developerOptionsIntents(true),
            "aboutPhoneIntents" to SetupChecks.aboutPhoneIntents(),
            "wifiIntents" to SetupChecks.wifiIntents(),
            "oemBackgroundIntents" to SetupChecks.oemBackgroundIntents(context)
        )

        val unresolved = mutableListOf<String>()
        for ((name, intents) in chains) {
            assertTrue("Intent chain '$name' must not be empty", intents.isNotEmpty())
            val firstResolved = intents.firstOrNull { intent ->
                pm.queryIntentActivities(intent, 0).isNotEmpty() || intent.resolveActivity(pm) != null
            }
            if (firstResolved == null) {
                unresolved += name
            } else {
                Log.i(TAG, "INTENT_OK | $name -> ${firstResolved.action ?: firstResolved.component}")
            }
        }

        assertTrue(
            "All intent chains must have at least 1 resolvable Intent on real OS; unresolved=$unresolved",
            unresolved.isEmpty()
        )
        println("ALL_INTENTS_OK | OEM_FAMILY=$family | CHAINS=${chains.size}")
    }

    @Test
    fun vehicleSwitchAndMultiplatformRuntimeWork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = ConfigRepository(context)
        val originalProfile = repo.loadVehicleProfile()
        val rulesPrefs = context.applicationContext.getSharedPreferences(
            PlatformRulesStore.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        val originalRulesAll = LinkedHashMap(rulesPrefs.all)

        try {
            // 1. Troca real MOTO <-> CARRO via ConfigRepository
            repo.switchVehicleProfile(VehicleProfile.MOTO)
            assertEquals(VehicleProfile.MOTO, repo.loadVehicleProfile())
            assertEquals(VehicleProfile.MOTO, repo.load().vehicleProfile)

            repo.switchVehicleProfile(VehicleProfile.CARRO)
            assertEquals(VehicleProfile.CARRO, repo.loadVehicleProfile())
            assertEquals(VehicleProfile.CARRO, repo.load().vehicleProfile)

            repo.switchVehicleProfile(VehicleProfile.MOTO)
            assertEquals(VehicleProfile.MOTO, repo.loadVehicleProfile())

            // 2. VehicleReaders.create(MOTO/CARRO) com os 10 extratores cada
            val motoReaders = VehicleReaders.create(VehicleProfile.MOTO)
            val carroReaders = VehicleReaders.create(VehicleProfile.CARRO)
            assertEquals(10, motoReaders.extractors.size)
            assertEquals(10, carroReaders.extractors.size)
            assertEquals(PlatformId.entries.toSet(), motoReaders.extractors.keys)
            assertEquals(PlatformId.entries.toSet(), carroReaders.extractors.keys)

            // 3. MotoEnhancedLayout com NBSP ("Uber\u00A0Moto" / "R$\u00A014,90")
            val w = 1080
            val h = 2400
            fun line(text: String, y: Int, x: Int = 65, end: Int = 910, size: Int = 20) =
                text to Rect().apply {
                    left = w * x / 1000
                    right = w * end / 1000
                    top = h * y / 1000
                    bottom = h * (y + size) / 1000
                }
            val nbspLines = listOf(
                line("R$\u00A0127,50", 45, 320, 690),
                line("Uber\u00A0Moto", 460, 65, 380),
                line("Exclusivo", 460, 405, 690),
                line("R$\u00A014,90", 500, 65, 570, 38),
                line("Est. de R$\u00A02,48/km", 552),
                line("4,94 (211)", 610),
                line("4 min (1,5 km)", 660),
                line("Rua das Flores, 100 - Centro", 695),
                line("12 min (4,5 km)", 755),
                line("Rua das Palmeiras, 70 - Centro", 790),
                line("Aceitar", 895)
            )
            val motoCfg = FilterConfig(
                vehicleProfile = VehicleProfile.MOTO,
                uberModuleEnabled = true,
                nineNineModuleEnabled = true
            )
            val parsed = motoReaders.parseOrderedLines(nbspLines, null, w, h, motoCfg, "UBER")
            assertNotNull("Expected MotoEnhancedLayout to parse NBSP Uber Moto card", parsed)
            assertEquals("UBER", parsed!!.appSource)
            assertEquals(14.90, parsed.ridePrice!!, 0.01)

            // Guard: perfil diferente deve retornar null
            val mismatched = carroReaders.parseOrderedLines(nbspLines, null, w, h, motoCfg, "UBER")
            assertNull("Expected Carro readers to return null for MOTO config", mismatched)

            // 4. PlatformRulesStore no runtime Android real
            val testJson = """
                {
                  "version": 9,
                  "updatedAt": 1700000000000,
                  "overrides": {
                    "IFOOD": {
                      "extraPriceRegexes": ["valor:\\s*(\\d+,\\d{2})", "(a+)+"],
                      "extraPositiveMarkers": ["rota teste"]
                    }
                  }
                }
            """.trimIndent()
            rulesPrefs.edit().putString("rules_json", testJson).commit()
            val loaded = PlatformRulesStore.loadCached(context)
            assertEquals(9, loaded.version)
            val ifood = PlatformRulesStore.buildRegistry(context).findByPlatform(PlatformId.IFOOD)
            assertNotNull(ifood)
            assertEquals(listOf("""valor:\s*(\d+,\d{2})"""), ifood!!.extraPriceRegexes)
            assertTrue(ifood.positiveMarkers.contains("rota teste"))

            val msg = "VEHICLE_AND_RULES_OK | MOTO_PRICE=${parsed.ridePrice} | EXTRACTORS=${motoReaders.extractors.size} | RULES_V=${loaded.version}"
            Log.i(TAG, msg)
            println(msg)
        } finally {
            repo.switchVehicleProfile(originalProfile)
            rulesPrefs.edit().apply {
                clear()
                for ((k, v) in originalRulesAll) {
                    when (v) {
                        is String -> putString(k, v)
                        is Int -> putInt(k, v)
                        is Long -> putLong(k, v)
                        is Float -> putFloat(k, v)
                        is Boolean -> putBoolean(k, v)
                        is Set<*> -> @Suppress("UNCHECKED_CAST") putStringSet(k, v as Set<String>)
                    }
                }
                commit()
            }
        }
    }
}
