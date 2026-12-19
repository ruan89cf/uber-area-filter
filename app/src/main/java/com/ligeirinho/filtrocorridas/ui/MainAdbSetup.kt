package com.ligeirinho.filtrocorridas.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ligeirinho.filtrocorridas.adb.AdbPairingReceiver
import com.ligeirinho.filtrocorridas.adb.StandaloneAdbBridge
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Parte do MainActivity (funcoes de extensao: mesmo comportamento, so em outro arquivo).

internal fun MainActivity.maybeStartAdbAutoConnectOnResume() {
    val cfg = repository.load()
    if (!cfg.uberModuleEnabled || !StandaloneAdbBridge.isPaired(this)) return
    val ref = java.lang.ref.WeakReference(this)
    val appCtx = applicationContext
    lifecycleScope.launch(Dispatchers.IO) {
        if (!StandaloneAdbBridge.isDaemonAlive(appCtx)) {
            StandaloneAdbBridge.startConnectAutoMonitor(appCtx) { res ->
                ref.get()?.let { act ->
                    act.runOnUiThread {
                        if (!act.isFinishing && !act.isDestroyed) {
                            act.updatePermissionStatus()
                            if (res.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED) {
                                Toast.makeText(act, res.detail, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun MainActivity.handleStandaloneAdbClick() {
    lifecycleScope.launch(Dispatchers.IO) {
        val status = StandaloneAdbBridge.getSetupEnvironmentStatus(this@handleStandaloneAdbClick)
        if (status.isDaemonAlive) {
            withContext(Dispatchers.Main) {
                MaterialAlertDialogBuilder(this@handleStandaloneAdbClick)
                    .setTitle("Toque automático na Uber ligado")
                    .setIcon(UiPolish.icon(this@handleStandaloneAdbClick, R.drawable.ic_touch, R.color.st_ok))
                    .setMessage(
                        "Tudo certo. Pode desligar o Wi-Fi: continua funcionando no 4G/5G.\n\n" +
                            "Reiniciou o celular? Ligue o Wi-Fi e a “Depuração por Wi-Fi” e ele volta sozinho, sem código."
                    )
                    .setPositiveButton("OK", null)
                    .setNeutralButton("Desligar") { _, _ ->
                        lifecycleScope.launch(Dispatchers.IO) {
                            StandaloneAdbBridge.stopDaemon(this@handleStandaloneAdbClick)
                            withContext(Dispatchers.Main) { updatePermissionStatus() }
                        }
                    }
                    .show()
            }
            return@launch
        }

        if (status.isPaired && status.wifiConnected) {
            withContext(Dispatchers.Main) {
                Toast.makeText(this@handleStandaloneAdbClick, R.string.painel_ja_pareado_conectando_sem_codigo, Toast.LENGTH_SHORT).show()
            }
            val result = StandaloneAdbBridge.connectAndStartDaemon(this@handleStandaloneAdbClick)
            val updatedStatus = StandaloneAdbBridge.getSetupEnvironmentStatus(this@handleStandaloneAdbClick)
            withContext(Dispatchers.Main) {
                updatePermissionStatus()
                if (result.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED) {
                    Toast.makeText(this@handleStandaloneAdbClick, result.detail, Toast.LENGTH_LONG).show()
                } else {
                    showStandaloneAdbDialog(result.detail, updatedStatus)
                }
            }
        } else {
            // Passo a passo guiado (modo desenvolvedor, Wi-Fi, pareamento), com o status de cada parte
            withContext(Dispatchers.Main) { SetupWizardActivity.open(this@handleStandaloneAdbClick, focusUber = true) }
        }
    }
}

internal fun MainActivity.showStandaloneAdbDialog(
    statusDetail: String,
    envStatus: StandaloneAdbBridge.SetupEnvironmentStatus = StandaloneAdbBridge.SetupEnvironmentStatus(
        wifiConnected = StandaloneAdbBridge.isWifiConnected(this),
        devOptionsEnabled = StandaloneAdbBridge.isDeveloperOptionsEnabled(this),
        wirelessDebugPort = null,
        isPaired = StandaloneAdbBridge.isPaired(this),
        isDaemonAlive = false
    )
) {
    val wifiLine = if (envStatus.wifiConnected) "✓ Wi-Fi conectado" else "○ Conecte num Wi-Fi"
    val devLine = if (envStatus.devOptionsEnabled) "✓ Modo desenvolvedor ligado" else "○ Ligue o modo desenvolvedor (toque 7 vezes em “Número da versão”)"
    val wirelessLine = if (envStatus.wirelessDebugPort != null) {
        "✓ Depuração por Wi-Fi ligada"
    } else {
        "○ Ligue a “Depuração por Wi-Fi”"
    }
    val pairLine = if (envStatus.isPaired) {
        "✓ Pareado (não precisa mais de código)"
    } else {
        "○ Parear com o código de 6 números (só na 1ª vez)"
    }

    val checklist = "$wifiLine\n$devLine\n$wirelessLine\n$pairLine"

    if (envStatus.isPaired) {
        val ref = java.lang.ref.WeakReference(this)
        StandaloneAdbBridge.startConnectAutoMonitor(applicationContext) { res ->
            ref.get()?.let { act ->
                act.runOnUiThread {
                    if (!act.isFinishing && !act.isDestroyed) {
                        act.updatePermissionStatus()
                        if (res.outcome == StandaloneAdbBridge.ConnectOutcome.CONNECTED) {
                            Toast.makeText(act, res.detail, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Ligar o toque automático na Uber")
            .setIcon(UiPolish.icon(this, R.drawable.ic_touch, R.color.acc_blue_on))
            .setMessage(
                "$checklist\n\n" +
                    "Já está pareado: não precisa de código. Ligue a “Depuração por Wi-Fi” e o app conecta sozinho em segundos.\n\n" +
                    statusDetail
            )
            .setPositiveButton(if (envStatus.devOptionsEnabled) "Abrir Opções do desenvolvedor" else "Abrir “Sobre o telefone”") { _, _ ->
                if (envStatus.devOptionsEnabled) openDeveloperOptions() else openAboutPhoneSettings()
            }
            .setNeutralButton("Conectar agora") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = StandaloneAdbBridge.connectAndStartDaemon(this@showStandaloneAdbDialog)
                    withContext(Dispatchers.Main) {
                        updatePermissionStatus()
                        Toast.makeText(this@showStandaloneAdbDialog, res.detail, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Parear de novo") { _, _ ->
                StandaloneAdbBridge.clearPairing(this)
                showStandaloneAdbDialog("Pareamento apagado. Siga os passos da 1ª vez.")
            }
            .show()
        return
    }

    MaterialAlertDialogBuilder(this)
        .setTitle("Liberar o toque na Uber")
            .setIcon(UiPolish.icon(this, R.drawable.ic_touch, R.color.acc_blue_on))
        .setMessage(
            "$checklist\n\n" +
                "Toque em Parear: vão abrir as Opções do desenvolvedor e chega um aviso para você digitar o código. " +
                "O código só é pedido desta vez."
        )
        .setPositiveButton(if (envStatus.devOptionsEnabled) "Parear" else "Ligar o modo desenvolvedor") { _, _ ->
            if (!envStatus.devOptionsEnabled) {
                Toast.makeText(this, R.string.painel_toque_7_vezes_em_numero,
                    Toast.LENGTH_LONG
                ).show()
                openAboutPhoneSettings()
                return@setPositiveButton
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9902)
                Toast.makeText(this, R.string.painel_permita_notificacoes_e_toque_em, Toast.LENGTH_LONG).show()
                return@setPositiveButton
            }
            StandaloneAdbBridge.startPairingDiscovery(this)
            AdbPairingReceiver.showPairingPromptNotification(this)
            openDeveloperOptions()
        }
        .setNeutralButton("Digitar o código") { _, _ ->
            showManualPairingCodeDialog()
        }
        .setNegativeButton("Já pareei") { _, _ ->
            lifecycleScope.launch(Dispatchers.IO) {
                val res = StandaloneAdbBridge.connectAndStartDaemon(this@showStandaloneAdbDialog)
                withContext(Dispatchers.Main) {
                    updatePermissionStatus()
                    Toast.makeText(this@showStandaloneAdbDialog, res.detail, Toast.LENGTH_LONG).show()
                }
            }
        }
        .show()
}

internal fun MainActivity.showManualPairingCodeDialog() {
    StandaloneAdbBridge.startPairingDiscovery(this)
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(10), dp(20), dp(4))
    }
    val edtCode = EditText(this).apply {
        hint = "Código de 6 números (ex.: 482910)"
        inputType = InputType.TYPE_CLASS_NUMBER
    }
    val edtPort = EditText(this).apply {
        hint = "Porta (pode deixar vazio)"
        inputType = InputType.TYPE_CLASS_NUMBER
    }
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
                val res = StandaloneAdbBridge.pairAndStart(this@showManualPairingCodeDialog, code, port)
                withContext(Dispatchers.Main) {
                    updatePermissionStatus()
                    Toast.makeText(this@showManualPairingCodeDialog, res.detail, Toast.LENGTH_LONG).show()
                }
            }
        }
        .setNegativeButton("Cancelar", null)
        .setOnDismissListener { if (!submitted) StandaloneAdbBridge.stopPairingDiscovery() }
        .show()
}

internal fun MainActivity.openDeveloperOptions() {
    SetupChecks.open(this, SetupChecks.developerOptionsIntents(highlightWireless = true))
}

internal fun MainActivity.openAboutPhoneSettings() {
    SetupChecks.open(this, SetupChecks.aboutPhoneIntents())
}
