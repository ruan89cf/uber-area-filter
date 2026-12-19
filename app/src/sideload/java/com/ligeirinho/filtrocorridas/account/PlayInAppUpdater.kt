package com.ligeirinho.filtrocorridas.account

import android.app.Activity

/**
 * Stub sem acao no flavor sideload: devolve `false` para que a variante APK use [UpdateManager].
 */
object PlayInAppUpdater {

    const val REQUEST_CODE_IMMEDIATE = 9412

    fun startImmediateOrFallback(
        activity: Activity,
        onFallbackStore: () -> Unit
    ): Boolean = false

    fun resumeIfInProgress(activity: Activity) = Unit
}
