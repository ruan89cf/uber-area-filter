package com.ligeirinho.filtrocorridas.account

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.ligeirinho.filtrocorridas.ui.AccountActivity

/**
 * Recebe o retorno do navegador apos pagamento no Checkout Pro (versao APK) e volta para a tela de planos.
 */
class MpReturnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(this, AccountActivity::class.java)
                .putExtra("locked", false)
                .putExtra("screen", AccountActivity.SCREEN_PLANS)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }
}
