package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.shizuku.ShizukuTapBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthChecksTest {

    private fun snap(
        a11y: SetupChecks.A11y = SetupChecks.A11y.RUNNING,
        enabled: Boolean = true,
        location: Boolean = true,
        battery: Boolean = true,
        notifications: Boolean = true,
        overlay: Boolean = true,
        uber: Boolean = false,
        daemon: Boolean = false,
        autoTaps: Boolean = true
    ) = SetupChecks.Snapshot(
        a11y = a11y, restrictedLikely = false, notificationsOk = notifications, batteryUnrestricted = battery,
        overlayOk = overlay, locationOk = location, devOptions = true, wifi = true, wirelessDebugOn = false,
        adbPaired = false, daemonAlive = daemon, lastTapRefused = false, writeSecureSettings = true,
        shizuku = ShizukuTapBridge.State.NOT_INSTALLED, filterEnabled = enabled, module99 = true,
        moduleUber = uber, uberAutoTaps = autoTaps
    )

    @Test
    fun everythingReadyIsAllGreen() {
        val checks = SetupChecks.healthChecks(snap(), hasArea = true)
        assertTrue(checks.all { it.level == SetupChecks.Level.OK })
    }

    @Test
    fun optionalPermissionsNeverPolluteHealthChecks() {
        val checks = SetupChecks.healthChecks(
            snap(battery = false, notifications = false, overlay = false, uber = false),
            hasArea = true
        )
        assertTrue(checks.all { it.level == SetupChecks.Level.OK })
        val titles = checks.map { it.title }
        assertFalse(titles.any { it.contains("Bateria", ignoreCase = true) })
        assertFalse(titles.any { it.contains("Notifica", ignoreCase = true) })
        assertFalse(titles.any { it.contains("Sobrepor", ignoreCase = true) || it.contains("outros apps", ignoreCase = true) })
        assertFalse(titles.any { it.contains("Uber", ignoreCase = true) })
    }

    @Test
    fun accessibilityOffIsRedWithFixAndPlainExplanation() {
        val first = SetupChecks.healthChecks(snap(a11y = SetupChecks.A11y.OFF), hasArea = true).first()
        assertEquals(SetupChecks.Level.BAD, first.level)
        assertEquals(SetupChecks.Fix.ACCESSIBILITY, first.fix)
        assertTrue(first.detail.startsWith("Falta isso:"))
    }

    @Test
    fun turnedOffByUserIsNeutralWithTurnOnButton() {
        val first = SetupChecks.healthChecks(snap(enabled = false), hasArea = true).first()
        assertEquals(SetupChecks.Level.OFF, first.level)
        assertEquals(SetupChecks.Fix.TURN_ON, first.fix)
    }

    @Test
    fun missingLocationAreaAndUberTapAreFlagged() {
        val checks = SetupChecks.healthChecks(snap(location = false, battery = false, uber = true), hasArea = false)
        val byTitle = checks.associateBy { it.title }
        assertEquals(SetupChecks.Level.BAD, byTitle["Localização"]?.level)
        assertEquals(SetupChecks.Fix.LOCATION, byTitle["Localização"]?.fix)
        assertEquals(SetupChecks.Fix.MAP, byTitle["Sua área no mapa"]?.fix)
        assertNull(byTitle["Bateria"])
        assertEquals(SetupChecks.Level.WARN, byTitle["Toque automático na Uber"]?.level)
    }
}
