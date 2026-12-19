package com.ligeirinho.filtrocorridas.ui

import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.account.AccountStore
import com.ligeirinho.filtrocorridas.account.ReferralApi
import com.ligeirinho.filtrocorridas.account.ReferralPrefs
import com.ligeirinho.filtrocorridas.account.SyncManager
import com.ligeirinho.filtrocorridas.account.UpdateManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import androidx.core.net.toUri
import androidx.core.content.edit

/** Avisos da conta na tela principal: boas-vindas (dias gratis), cupom, menu da conta e atualizacao. */
object AccountDialogs {

    /** Menu do botao de pessoa no topo. */
    fun showAccountMenu(activity: AppCompatActivity, anchor: View) {
        val menu = PopupMenu(activity, anchor)
        menu.menu.add(0, 1, 0, "Minha conta")
        menu.menu.add(0, 2, 1, "Inserir cupom")
        menu.menu.add(0, 3, 2, "Planos e pagamento")
        menu.menu.add(0, 4, 3, "Salvar cópia na conta")
        menu.menu.add(0, 8, 4, if (com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY) "Indicar o app" else "Enviar o app (arquivo)")
        if (AccountGate.state(activity)?.hasUpdate == true) menu.menu.add(0, 5, 4, "Atualizar o app")
        // So aparece para o dono (o servidor confere conta e celular de novo ao abrir)
        if (AccountGate.state(activity)?.isAdmin == true) {
            menu.menu.add(0, 6, 5, "Painel do dono")
            menu.menu.add(0, 7, 6, "Testar telas de novo usuário")
        }
        menu.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> AccountActivity.open(activity, locked = false)
                2 -> showCoupon(activity)
                3 -> AccountActivity.open(activity, locked = false, screen = AccountActivity.SCREEN_PLANS)
                4 -> activity.lifecycleScope.launch {
                    toast(activity, "Salvando…")
                    toast(activity, suspendRunCatching { SyncManager.syncNow(activity, force = true) }.getOrDefault("Sem conexão"))
                }
                5 -> AccountActivity.open(activity, locked = false, screen = AccountActivity.SCREEN_UPDATE)
                6 -> activity.startActivity(android.content.Intent(activity, AdminPanelActivity::class.java))
                7 -> showNewUserPreviewChooser(activity)
                8 -> shareAppFile(activity)
            }
            true
        }
        menu.show()
    }

    /**
     * Manda o proprio app (o arquivo de instalacao desta versao) pelo WhatsApp, Telegram etc.
     * Sem link: o link do servidor e do dominio amazonaws.com e alguns apps (ex.: Itau) "pegam" esse link no Android.
     */
    /** Pagina do app na Google Play (versao da loja). */
    fun openStoreListing(activity: AppCompatActivity) {
        val pkg = activity.packageName
        val market = android.content.Intent(android.content.Intent.ACTION_VIEW, "market://details?id=$pkg".toUri())
        val web = android.content.Intent(android.content.Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$pkg".toUri())
        runCatching { activity.startActivity(market) }.onFailure { runCatching { activity.startActivity(web) } }
    }

    /** Monta a mensagem de compartilhamento com link oficial da Play Store + codigo de indicacao. */
    fun buildReferralShareMessage(packageName: String, code: String?, playShareUrl: String? = null): String {
        val clean = ReferralPrefs.sanitizeCode(code)
        val link = playShareUrl?.takeIf { it.isNotBlank() && it.contains("play.google.com") }
            ?: ReferralPrefs.buildPlayShareUrl(packageName, clean)
        return if (clean.isNotEmpty()) {
            "Ligeirinho: $link\n\nCódigo: $clean — ganhe +3 dias extras no teste!"
        } else {
            "Ligeirinho: $link"
        }
    }

    /** Compartilha link de indicacao (por WhatsApp ou menu geral do Android). */
    fun shareReferralText(
        activity: AppCompatActivity,
        codeOverride: String? = null,
        playUrlOverride: String? = null,
        preferWhatsApp: Boolean = false
    ) {
        val cachedCode = codeOverride?.takeIf { it.isNotBlank() } ?: ReferralPrefs.cachedMyCode(activity)
        val cachedUrl = playUrlOverride?.takeIf { it.isNotBlank() } ?: ReferralPrefs.cachedPlayShareUrl(activity)
        if (!cachedCode.isNullOrBlank() || !AccountGate.hasSession(activity)) {
            launchShareText(activity, buildReferralShareMessage(activity.packageName, cachedCode, cachedUrl), preferWhatsApp)
            return
        }
        activity.lifecycleScope.launch {
            val fetched = withTimeoutOrNull(3_000L) {
                suspendRunCatching { ReferralApi.fetchReferralMe(activity) }.getOrNull()?.data
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val code = fetched?.code ?: ReferralPrefs.cachedMyCode(activity)
            val url = fetched?.playShareUrl ?: ReferralPrefs.cachedPlayShareUrl(activity)
            launchShareText(activity, buildReferralShareMessage(activity.packageName, code, url), preferWhatsApp)
        }
    }

    private fun launchShareText(activity: AppCompatActivity, text: String, preferWhatsApp: Boolean) {
        val base = android.content.Intent(android.content.Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_TEXT, text)
        if (preferWhatsApp) {
            val wa = android.content.Intent(base).setPackage("com.whatsapp")
            val waBiz = android.content.Intent(base).setPackage("com.whatsapp.w4b")
            val opened = runCatching { activity.startActivity(wa); true }.getOrDefault(false) ||
                runCatching { activity.startActivity(waBiz); true }.getOrDefault(false)
            if (opened) return
        }
        runCatching {
            activity.startActivity(android.content.Intent.createChooser(base, "Indicar o Ligeirinho"))
        }
    }

    fun shareAppFile(activity: AppCompatActivity) {
        // Versao da loja: manda o link oficial da Google Play com referrer + codigo de indicacao
        if (com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY) {
            shareReferralText(activity)
            return
        }
        toast(activity, "Preparando o arquivo…")
        activity.lifecycleScope.launch {
            val cachedCode = ReferralPrefs.cachedMyCode(activity) ?: if (AccountGate.hasSession(activity)) {
                withTimeoutOrNull(2_500L) {
                    suspendRunCatching { ReferralApi.fetchReferralMe(activity) }.getOrNull()?.data?.code
                }
            } else null
            val file = suspendRunCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val dir = java.io.File(activity.cacheDir, "compartilhar").apply { mkdirs() }
                    dir.listFiles()?.filter { it.name.endsWith(".apk") }?.forEach { it.delete() }
                    val out = java.io.File(dir, "Ligeirinho-${com.ligeirinho.filtrocorridas.BuildConfig.VERSION_NAME}.apk")
                    java.io.File(activity.applicationInfo.sourceDir).copyTo(out, overwrite = true)
                    out
                }
            }.getOrNull()
            if (file == null) {
                toast(activity, "Não consegui preparar o arquivo")
                return@launch
            }
            val cleanCode = ReferralPrefs.sanitizeCode(cachedCode)
            val playLink = ReferralPrefs.cachedPlayShareUrl(activity)
                ?: ReferralPrefs.buildPlayShareUrl(activity.packageName, cleanCode)
            val shareMsg = if (cleanCode.isNotEmpty()) {
                "Ligeirinho ${com.ligeirinho.filtrocorridas.BuildConfig.VERSION_NAME}: abra este arquivo e permita instalar " +
                    "(ou baixe na Google Play: $playLink).\n\nCódigo: $cleanCode — ganhe +3 dias extras no teste!"
            } else {
                "Ligeirinho ${com.ligeirinho.filtrocorridas.BuildConfig.VERSION_NAME}: abra este arquivo e permita instalar. " +
                    "Depois crie sua conta no app."
            }
            val uri = androidx.core.content.FileProvider.getUriForFile(activity, "${activity.packageName}.arquivos", file)
            val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                .setType("application/vnd.android.package-archive")
                .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                .putExtra(android.content.Intent.EXTRA_TEXT, shareMsg)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching {
                activity.startActivity(android.content.Intent.createChooser(send, "Enviar o Ligeirinho"))
            }.onFailure { toast(activity, "Nenhum app para enviar o arquivo") }
        }
    }

    /** Atalho exclusivo do dono para visualizar as telas que um motorista novo ve (sem sair da conta). */
    internal fun showNewUserPreviewChooser(activity: AppCompatActivity) {
        val items = arrayOf(
            "1. Apresentação inicial",
            "2. Entrar",
            "3. Criar conta",
            "4. Boas-vindas do teste grátis",
            "5. Planos"
        )
        MaterialAlertDialogBuilder(activity)
            .setTitle("Testar telas de usuário novo")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> OnboardingActivity.openPreview(activity)
                    1 -> AccountActivity.openPreview(activity, AccountActivity.SCREEN_LOGIN)
                    2 -> AccountActivity.openPreview(activity, AccountActivity.SCREEN_REGISTER)
                    3 -> AccountActivity.openPreview(activity, AccountActivity.SCREEN_TRIAL_WELCOME)
                    4 -> AccountActivity.openPreview(activity, AccountActivity.SCREEN_PLANS)
                }
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    /** Caixa para digitar o cupom. */
    fun showCoupon(activity: AppCompatActivity, onApplied: () -> Unit = {}) {
        val ui = AccountUi(activity)
        val box = ui.column(20)
        box.addView(ui.text("Digite o cupom que você recebeu.", 14f, ui.muted))
        val input = ui.input("Cupom", AccountUi.Kind.CODE)
        box.addView(input)
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Inserir cupom")
            .setView(box)
            .setPositiveButton("Aplicar", null)
            .setNegativeButton("Cancelar", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text.toString().trim()
                if (code.isEmpty()) return@setOnClickListener toast(activity, "Digite o cupom")
                activity.lifecycleScope.launch {
                    val r = AccountGate.redeemCoupon(activity, code)
                    if (r.ok) {
                        toast(activity, r.state?.message ?: "Cupom aplicado")
                        dialog.dismiss()
                        onApplied()
                    } else toast(activity, r.error ?: "Cupom inválido")
                }
            }
        }
        dialog.show()
    }

    /**
     * Logo depois de entrar: "Voce tem N dias gratis" + cupom + assinar (os dias que sobram continuam).
     * Mostra uma vez por login.
     */
    fun maybeShowWelcome(activity: AppCompatActivity): Boolean {
        val store = AccountStore(activity)
        if (!store.welcomePending) return false
        store.welcomePending = false
        val st = AccountGate.state(activity) ?: return false
        if (st.status != "trial") return false
        val days = AccountUi.daysLeft(st.until)
        val ui = AccountUi(activity)
        val box = ui.column(20)
        val name = st.firstName.ifBlank { "" }
        box.addView(ui.text(if (name.isNotBlank()) "Bem-vindo(a), $name!" else "Bem-vindo(a)!", 20f, bold = true))
        box.addView(ui.text("Você tem $days ${if (days == 1L) "dia grátis" else "dias grátis"} para usar tudo do app, até ${AccountUi.date(st.until)}.", 15f).apply {
            setPadding(0, ui.dp(6), 0, ui.dp(6))
        })
        box.addView(ui.card(ui.blue,
            ui.text("Vire assinante e ganhe os dias", 15f, ui.blue, bold = true),
            ui.text("Assinando durante o teste, os dias grátis que sobrarem são somados ao seu plano. Mensal: ${AccountUi.money(st.priceMonthly)}.", 13f)
        ))
        var dialog: AlertDialog? = null
        box.addView(ui.button("Ver planos", color = ui.blue) {
            dialog?.dismiss()
            AccountActivity.open(activity, locked = false, screen = AccountActivity.SCREEN_PLANS)
        })
        box.addView(ui.button("Tenho um cupom", outline = true) {
            dialog?.dismiss()
            showCoupon(activity)
        })
        box.addView(ui.button("Começar a usar") { dialog?.dismiss() })
        dialog = MaterialAlertDialogBuilder(activity).setView(android.widget.ScrollView(activity).apply { addView(box) }).create()
        dialog.show()
        return true
    }

    /** Aviso mandado pelo painel (para voce ou para todos): aparece uma vez. */
    fun maybeShowNotice(activity: AppCompatActivity) {
        val st = AccountGate.state(activity) ?: return
        if (st.noticeText.isBlank()) return
        val prefs = activity.getSharedPreferences("avisos", android.content.Context.MODE_PRIVATE)
        val key = "visto_" + st.noticeId.ifBlank { st.noticeText.hashCode().toString() }
        if (prefs.getBoolean(key, false)) return
        prefs.edit { putBoolean(key, true) }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Aviso do Ligeirinho")
            .setMessage(st.noticeText)
            .setPositiveButton("Entendi", null)
            .show()
    }

    /** Atualizacao opcional: lembra no maximo a cada 12 h. */
    fun maybeRemindUpdate(activity: AppCompatActivity) {
        val st = AccountGate.state(activity) ?: return
        if (!UpdateManager.shouldRemind(activity, st)) return
        UpdateManager.markReminded(activity, st)
        val name = st.latestVersionName.ifBlank { st.latestVersionCode.toString() }
        val isPlay = com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY
        MaterialAlertDialogBuilder(activity)
            .setTitle("Nova versão $name")
            .setMessage(st.updateMessage.ifBlank { "Tem uma versão nova do Ligeirinho com melhorias." })
            .setPositiveButton(if (isPlay) "Atualizar na Play Store" else "Atualizar") { _, _ ->
                if (isPlay) openStoreListing(activity)
                else AccountActivity.open(activity, locked = false, screen = AccountActivity.SCREEN_UPDATE)
            }
            .setNegativeButton("Depois", null)
            .show()
    }

    private fun toast(activity: AppCompatActivity, msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
}
