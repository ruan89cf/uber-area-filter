package com.ligeirinho.filtrocorridas.ui

import android.app.Activity
import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import androidx.core.content.edit

/**
 * Avisos claros antes de ligar a Acessibilidade e antes de pedir a localizacao (exigencia da Google Play:
 * "divulgacao em destaque" com o que o app faz e o botao de concordar). Textos genericos (sem nomes de
 * empresas), mas verdadeiros: dizem que o app le as ofertas e toca nos botoes quando voce liga o automatico.
 *
 * O aceite fica guardado no celular; quem ja tinha a Acessibilidade ligada antes conta como aceito.
 */
object Disclosures {

    private const val PREFS = "consentimentos"
    private const val KEY_A11Y = "acessibilidade_v1"
    private const val KEY_LOCATION = "localizacao_v1"

    const val ACCESSIBILITY_TEXT =
        "O Ligeirinho usa o serviço de Acessibilidade do Android para:\n\n" +
            "• ler as ofertas de corrida que aparecem na tela dos apps de corrida que você escolher no Ligeirinho " +
            "(valor, distâncias, tempo, endereços de embarque e destino e nota do passageiro);\n\n" +
            "• quando você ligar o aceite ou a recusa automática, tocar nos botões dessas ofertas de acordo com os filtros " +
            "que você configurou. Com o automático desligado, ele só mostra o resultado na tela e você decide;\n\n" +
            "• exibir cartões informativos em modo BETA somente leitura, com as opções ligadas por padrão. Você pode desmarcar apps em Ajustes. A leitura " +
            "dessas plataformas não aceita nem recusa ofertas.\n\n" +
            "A tela só é analisada quando um dos apps escolhidos está aberto, e a leitura é feita no seu celular. " +
            "Para conferir endereços e calcular a rota, os endereços da oferta são enviados ao nosso servidor, " +
            "que não guarda esses dados. Para melhorar a estabilidade do app, são enviados apenas contadores diários " +
            "agregados de uso vinculados à conta e ao dispositivo, sem endereços, GPS ou texto da tela. " +
            "As corridas que você registra ficam no seu histórico, na sua conta.\n\n" +
            "O app não lê senhas nem mensagens. Você pode desligar a Acessibilidade quando quiser, nas configurações do Android."

    const val LOCATION_TEXT =
        "O Ligeirinho coleta a sua localização, inclusive quando o app está fechado ou em segundo plano, enquanto o filtro " +
            "estiver ligado. Ela é usada para:\n\n" +
            "• calcular a distância e o tempo até o embarque das ofertas;\n" +
            "• conferir se o embarque está dentro das áreas que você marcou.\n\n" +
            "Para calcular a rota com o trânsito, a sua posição é enviada ao nosso servidor, que não a guarda. " +
            "Você pode tirar a permissão quando quiser, nas configurações do Android."

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasAccessibilityConsent(context: Context): Boolean =
        prefs(context).getBoolean(KEY_A11Y, false) || SetupChecks.a11yState(context) != SetupChecks.A11y.OFF

    fun hasLocationConsent(context: Context): Boolean = prefs(context).getBoolean(KEY_LOCATION, false)

    /** Mostra o aviso da Acessibilidade (se ainda nao aceito) e so entao segue. */
    fun accessibility(activity: Activity, then: () -> Unit) {
        if (hasAccessibilityConsent(activity)) { then(); return }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Como o Ligeirinho usa a Acessibilidade")
            .setMessage(ACCESSIBILITY_TEXT)
            .setCancelable(false)
            .setPositiveButton("Concordo") { _, _ ->
                prefs(activity).edit { putBoolean(KEY_A11Y, true) }
                then()
            }
            .setNegativeButton("Agora não", null)
            .show()
    }

    /** Mostra o aviso da localizacao (se ainda nao aceito) e so entao segue. */
    fun location(activity: Activity, then: () -> Unit) {
        if (hasLocationConsent(activity)) { then(); return }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Uso da sua localização")
            .setMessage(LOCATION_TEXT)
            .setCancelable(false)
            .setPositiveButton("Concordo") { _, _ ->
                prefs(activity).edit { putBoolean(KEY_LOCATION, true) }
                then()
            }
            .setNegativeButton("Agora não", null)
            .show()
    }
}
