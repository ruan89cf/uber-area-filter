package com.ligeirinho.filtrocorridas.account

import android.app.Activity
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * Atualizacao nativa dentro do app via Google Play In-App Updates (somente flavor play).
 * Tenta iniciar [AppUpdateType.IMMEDIATE]; se a Play Store estiver indisponivel, retornar erro
 * ou ainda nao listar update imediato pronto, faz fallback automatico para [onFallbackStore]
 * (listagem oficial do app na Google Play).
 */
object PlayInAppUpdater {

    const val REQUEST_CODE_IMMEDIATE = 9412

    fun startImmediateOrFallback(
        activity: Activity,
        onFallbackStore: () -> Unit
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return true
        val fallbackOnUi = {
            if (!activity.isFinishing && !activity.isDestroyed) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        runCatching { onFallbackStore() }
                    }
                }
            }
        }
        val manager = runCatching { AppUpdateManagerFactory.create(activity.applicationContext) }
            .getOrElse {
                fallbackOnUi()
                return true
            }
        runCatching {
            manager.appUpdateInfo
                .addOnSuccessListener { info ->
                    if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener
                    val avail = info.updateAvailability()
                    val canStart = (
                        avail == UpdateAvailability.UPDATE_AVAILABLE ||
                            avail == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
                        ) && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
                    if (!canStart) {
                        fallbackOnUi()
                        return@addOnSuccessListener
                    }
                    val started = runCatching {
                        manager.startUpdateFlowForResult(
                            info,
                            activity,
                            AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE),
                            REQUEST_CODE_IMMEDIATE
                        )
                    }.getOrDefault(false)
                    if (!started) {
                        fallbackOnUi()
                    }
                }
                .addOnFailureListener {
                    fallbackOnUi()
                }
        }.onFailure {
            fallbackOnUi()
        }
        return true
    }

    /**
     * Retoma uma atualizacao IMMEDIATE em andamento quando a Activity volta ao foco (onResume).
     */
    fun resumeIfInProgress(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        runCatching {
            val manager = AppUpdateManagerFactory.create(activity.applicationContext)
            manager.appUpdateInfo.addOnSuccessListener { info ->
                if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener
                if (
                    info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS &&
                    info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
                ) {
                    runCatching {
                        manager.startUpdateFlowForResult(
                            info,
                            activity,
                            AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE),
                            REQUEST_CODE_IMMEDIATE
                        )
                    }
                }
            }
        }
    }
}
