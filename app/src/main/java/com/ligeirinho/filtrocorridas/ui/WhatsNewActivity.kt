package com.ligeirinho.filtrocorridas.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.MaterialColors
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.databinding.ActivityWhatsNewBinding
import com.ligeirinho.filtrocorridas.storage.ConfigRepository

/**
 * Novidades: abre sozinha uma vez a cada atualizacao (versionCode novo), mostra a lista do que mudou
 * e some ao tocar em Continuar. Pelo botao "Novidades" do painel mostra o historico inteiro.
 */
class WhatsNewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWhatsNewBinding
    private lateinit var repository: ConfigRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        repository = ConfigRepository(this)
        val darkTheme = repository.load().darkThemeEnabled
        val mode = if (darkTheme) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
        super.onCreate(savedInstanceState)
        binding = ActivityWhatsNewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val fromMain = intent.getBooleanExtra(EXTRA_FROM_MAIN, false)
        val current = currentVersionCode(this)
        val lastSeen = repository.whatsNewSeenVersion()
        val releases = if (fromMain) Changelog.releases
        else Changelog.newerThan(lastSeen).ifEmpty { Changelog.releases.take(1) }

        val top = Changelog.releases.firstOrNull()
        binding.txtVersionPill.text = if (fromMain) "Histórico de atualizações"
        else "Atualizado para a versão ${top?.versionName ?: ""}"
        addUpdateCardIfAny()
        releases.forEachIndexed { i, r -> addRelease(r, first = i == 0) }
        UiPolish.animateEntrance((0 until binding.releasesContainer.childCount).map { binding.releasesContainer.getChildAt(it) })
        UiPolish.attachSpringTouch(binding.btnProceedToMain)

        if (fromMain) binding.btnProceedToMain.text = getString(R.string.comum_voltar)
        binding.btnProceedToMain.setOnClickListener {
            repository.markWhatsNewSeen(current)
            if (!fromMain && isTaskRoot) startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Tem versao nova no servidor? Mostra no topo com o botao para baixar e instalar. */
    private fun addUpdateCardIfAny() {
        val st = com.ligeirinho.filtrocorridas.account.AccountGate.state(this)
        val ui = AccountUi(this)
        val hasServerUpdate = st != null && st.hasUpdate &&
            st.latestVersionCode > com.ligeirinho.filtrocorridas.BuildConfig.VERSION_CODE
        // 21/11: no app ANTIGO (pacote velho) sempre oferece o botao para ir para o Ligeirinho novo
        if (packageName == OLD_PACKAGE) {
            binding.releasesContainer.addView(ui.card(
                ui.amber,
                ui.text("Você está no app antigo", 17f, bold = true),
                ui.text(
                    "O Ligeirinho agora é um app novo. Toque em Atualizar: ele baixa e instala o app novo. " +
                        "Depois entre na sua conta: zonas, filtros, favoritos e ganhos voltam sozinhos.", 14f, ui.muted
                ),
                ui.button("Atualizar para o Ligeirinho novo") {
                    val now = com.ligeirinho.filtrocorridas.account.AccountGate.state(this)
                    if (now != null && now.hasUpdate && now.latestVersionCode > com.ligeirinho.filtrocorridas.BuildConfig.VERSION_CODE) {
                        AccountActivity.open(this, locked = false, screen = AccountActivity.SCREEN_UPDATE)
                    } else {
                        android.widget.Toast.makeText(this, R.string.novidades_o_app_novo_ainda_nao, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            ))
            return
        }
        if (st == null || !hasServerUpdate) return
        val name = st.latestVersionName.ifBlank { st.latestVersionCode.toString() }
        binding.releasesContainer.addView(ui.card(
            if (st.mustUpdate) ui.red else ui.amber,
            ui.text(if (st.mustUpdate) "Atualização obrigatória: versão $name" else "Nova versão $name disponível", 17f, bold = true),
            ui.text(st.updateMessage.ifBlank { "Toque para baixar e instalar." }, 14f, ui.muted),
            ui.text(
                if (com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY) "A atualização é feita pela Google Play."
                else "O arquivo de instalação fica salvo na pasta Download do celular.", 12f, ui.muted
            ),
            ui.button(if (com.ligeirinho.filtrocorridas.BuildConfig.IS_PLAY) "Atualizar na Play Store" else "Baixar e instalar") {
                AccountActivity.open(this, locked = false, screen = AccountActivity.SCREEN_UPDATE)
            }
        ))
    }

    private fun addRelease(r: Changelog.Release, first: Boolean) {
        val container = binding.releasesContainer
        val onSurface = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVar = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val surface = MaterialColors.getColor(container, com.google.android.material.R.attr.colorSurfaceContainerLow, MaterialColors.getColor(container, com.google.android.material.R.attr.colorSurface))
        val outline = MaterialColors.getColor(container, com.google.android.material.R.attr.colorOutlineVariant)
        val primary = MaterialColors.getColor(container, androidx.appcompat.R.attr.colorPrimary)

        container.addView(TextView(this).apply {
            text = if (r.date.isNotBlank()) getString(R.string.novidades_versao_data, r.versionName, r.date)
            else getString(R.string.novidades_versao, r.versionName)
            setTextColor(onSurface)
            textSize = 17f
            typeface = UiPolish.Fonts.bold(this@WhatsNewActivity)
            isAccessibilityHeading = true
            setPadding(dp(4), dp(if (first) 22 else 30), 0, dp(10))
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(surface)
                setStroke(dp(1), outline)
            }
        }
        r.items.forEachIndexed { idx, item ->
            if (idx > 0) card.addView(android.view.View(this).apply {
                setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(outline, 170))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    marginStart = dp(68)
                    marginEnd = dp(16)
                }
            })
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            val (iconRes, accent) = iconFor(item.emoji)
            row.addView(android.widget.ImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(UiPolish.color(this@WhatsNewActivity, accent.on))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(UiPolish.color(this@WhatsNewActivity, accent.container))
                }
                setPadding(dp(9), dp(9), dp(9), dp(9))
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
            }
            texts.addView(TextView(this).apply {
                text = item.title
                setTextColor(onSurface)
                textSize = 16f
                typeface = UiPolish.Fonts.bold(this@WhatsNewActivity)
            })
            texts.addView(TextView(this).apply {
                text = item.body
                setTextColor(onSurfaceVar)
                textSize = 14.5f
                typeface = UiPolish.Fonts.medium(this@WhatsNewActivity)
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(3), 0, 0)
            })
            row.addView(texts)
            card.addView(row)
        }
        container.addView(card)
    }

    /** Cada novidade ganha um icone de verdade com a cor do assunto (o Changelog guarda so a "etiqueta"). */
    private fun iconFor(tag: String): Pair<Int, HelpCatalog.Accent> = when (tag) {
        "💰" -> R.drawable.ic_wallet to HelpCatalog.Accent.AMBER
        "🧾" -> R.drawable.ic_money to HelpCatalog.Accent.ORANGE
        "✅" -> R.drawable.ic_check_circle to HelpCatalog.Accent.TEAL
        "🚗" -> R.drawable.ic_route to HelpCatalog.Accent.BLUE
        "⏯️" -> R.drawable.ic_pause_circle to HelpCatalog.Accent.CYAN
        "⏱️" -> R.drawable.ic_power to HelpCatalog.Accent.RED
        "🧩" -> R.drawable.ic_layers to HelpCatalog.Accent.SLATE
        "🗺️" -> R.drawable.ic_map to HelpCatalog.Accent.BLUE
        "🎨" -> R.drawable.ic_palette to HelpCatalog.Accent.ROSE
        "📏" -> R.drawable.ic_route to HelpCatalog.Accent.AMBER
        "🔁" -> R.drawable.ic_touch to HelpCatalog.Accent.CYAN
        "⛽" -> R.drawable.ic_fuel to HelpCatalog.Accent.ORANGE
        "🛠️" -> R.drawable.ic_settings to HelpCatalog.Accent.SLATE
        "📋" -> R.drawable.ic_code to HelpCatalog.Accent.SLATE
        "🧭" -> R.drawable.ic_place to HelpCatalog.Accent.VIOLET
        "📱" -> R.drawable.ic_phone to HelpCatalog.Accent.BLUE
        "🔒" -> R.drawable.ic_lock to HelpCatalog.Accent.VIOLET
        "📸" -> R.drawable.ic_camera to HelpCatalog.Accent.CYAN
        "❤️" -> R.drawable.ic_favorite to HelpCatalog.Accent.ROSE
        "🧲" -> R.drawable.ic_place to HelpCatalog.Accent.VIOLET
        "🏠" -> R.drawable.ic_home to HelpCatalog.Accent.TEAL
        "🟣" -> R.drawable.ic_swap to HelpCatalog.Accent.VIOLET
        "🃏" -> R.drawable.ic_layers to HelpCatalog.Accent.ROSE
        "❓" -> R.drawable.ic_help to HelpCatalog.Accent.TEAL
        "✨" -> R.drawable.ic_info to HelpCatalog.Accent.VIOLET
        "🚦" -> R.drawable.ic_check_circle to HelpCatalog.Accent.TEAL
        "🔤" -> R.drawable.ic_chat to HelpCatalog.Accent.BLUE
        "🎬" -> R.drawable.ic_play_circle to HelpCatalog.Accent.CYAN
        else -> R.drawable.ic_info to HelpCatalog.Accent.TEAL
    }

    companion object {
        /** Pacote do app antigo (antes do Ligeirinho ter pacote proprio). */
        private const val OLD_PACKAGE = "com.ruan.uberareafilter"
        const val EXTRA_FROM_MAIN = "extra_from_main"

        fun currentVersionCode(context: Context): Int = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        }.getOrDefault(0)

        /** Abre uma vez por atualizacao (somente quando ja havia versao anterior vista; em 1o acesso abre o assistente). */
        fun shouldShowWhatsNew(context: Context): Boolean {
            val repo = ConfigRepository(context)
            val current = currentVersionCode(context)
            val seen = repo.whatsNewSeenVersion()
            if (seen <= 0 && current > 0) {
                repo.markWhatsNewSeen(current)
                return false
            }
            return seen < current
        }
    }
}
