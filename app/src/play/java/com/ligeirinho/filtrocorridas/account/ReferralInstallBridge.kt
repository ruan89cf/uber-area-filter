package com.ligeirinho.filtrocorridas.account

import android.content.Context
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Captura unica do Play Install Referrer na primeira execucao do app (flavor play).
 * Nunca lanca excecao nem trava a inicializacao se a Google Play estiver indisponivel ou der timeout.
 */
object ReferralInstallBridge {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun captureOnceAsync(context: Context) {
        val app = context.applicationContext
        if (ReferralPrefs.isReferrerChecked(app)) return
        if (!started.compareAndSet(false, true)) return

        scope.launch {
            runCatching {
                val client = InstallReferrerClient.newBuilder(app).build()
                try {
                    val code = withTimeoutOrNull(8_000L) {
                        suspendCancellableCoroutine<Int?> { cont ->
                            runCatching {
                                client.startConnection(object : InstallReferrerStateListener {
                                    override fun onInstallReferrerSetupFinished(responseCode: Int) {
                                        if (cont.isActive) cont.resume(responseCode)
                                    }

                                    override fun onInstallReferrerServiceDisconnected() {
                                        if (cont.isActive) cont.resume(null)
                                    }
                                })
                            }.onFailure {
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    }
                    when (code) {
                        InstallReferrerClient.InstallReferrerResponse.OK -> {
                            val raw = runCatching { client.installReferrer?.installReferrer }.getOrNull()
                            val refCode = ReferralPrefs.parseInstallReferrer(raw)
                            if (!refCode.isNullOrEmpty() && ReferralPrefs.pendingCode(app) == null) {
                                ReferralPrefs.savePending(app, refCode, "play_referrer")
                            }
                            ReferralPrefs.markReferrerChecked(app)
                        }
                        InstallReferrerClient.InstallReferrerResponse.FEATURE_NOT_SUPPORTED,
                        InstallReferrerClient.InstallReferrerResponse.DEVELOPER_ERROR -> {
                            ReferralPrefs.markReferrerChecked(app)
                        }
                        else -> {
                            // Falha transitoria ou timeout: permite tentar de novo numa proxima abertura
                            started.set(false)
                        }
                    }
                } finally {
                    runCatching { client.endConnection() }
                }
            }.onFailure {
                started.set(false)
            }
        }
    }
}
