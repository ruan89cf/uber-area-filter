package com.ligeirinho.filtrocorridas.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.storage.EarningsStore
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.core.graphics.toColorInt
import androidx.core.content.edit

/**
 * Painel de Ganhos integrado ao visual Cockpit Turbo:
 * barra superior nativa identica ao resto do app (Voltar + titulo + "+ Lancar"),
 * fundo sincronizado sem flash branco, fonte Inter real servida direto dos recursos
 * e resposta haptica nativa ao tocar em abas e filtros.
 */
class EarningsActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var store: EarningsStore
    private lateinit var repo: ConfigRepository

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        repo = ConfigRepository(this)
        val dark = repo.load().darkThemeEnabled
        val mode = if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
        super.onCreate(savedInstanceState)
        store = EarningsStore.get(this)

        val ui = AccountUi(this)
        val pageBg = ContextCompat.getColor(this, R.color.fi_background)
        val lineCol = ContextCompat.getColor(this, R.color.fi_outline_variant)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(pageBg)
        }

        // Barra superior: voltar, titulo e o botao principal "+ Lancar" (pilula cheia, como "+ Nova" na referencia)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))

            // Botao voltar em pilula V4 com borda fina
            val backBtn = LinearLayout(this@EarningsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(12), ui.dp(9), ui.dp(16), ui.dp(9))
                background = GradientDrawable().apply {
                    cornerRadius = ui.dp(99).toFloat()
                    setColor(ui.cardBg)
                    setStroke(ui.dp(1), lineCol)
                }
                isClickable = true
                isFocusable = true
                UiPolish.attachSpringTouch(this, 0.94f)
                setOnClickListener {
                    UiPolish.tick(it)
                    onBackPressedDispatcher.onBackPressed()
                }
                addView(ImageView(this@EarningsActivity).apply {
                    setImageResource(R.drawable.ic_arrow_back)
                    imageTintList = ColorStateList.valueOf(ui.fg)
                    layoutParams = LinearLayout.LayoutParams(ui.dp(17), ui.dp(17)).apply { marginEnd = ui.dp(4) }
                })
                addView(TextView(this@EarningsActivity).apply {
                    text = getString(R.string.comum_voltar)
                    textSize = 14.5f
                    typeface = ui.fontBold
                    setTextColor(ui.fg)
                })
            }
            addView(backBtn)

            // Titulo central
            addView(LinearLayout(this@EarningsActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = ui.dp(8)
                    marginEnd = ui.dp(8)
                }
                addView(TextView(this@EarningsActivity).apply {
                    text = getString(R.string.ganhos_ganhos)
                    textSize = 18.5f
                    typeface = ui.fontBold
                    setTextColor(ui.fg)
                })
                addView(TextView(this@EarningsActivity).apply {
                    text = getString(R.string.ganhos_bruto_gasolina_liquido)
                    textSize = 12.5f
                    typeface = ui.fontMedium
                    setTextColor(ui.muted)
                })
            })

            // Acao principal "+ Lancar": pilula cheia na cor da marca
            val addBtn = LinearLayout(this@EarningsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(16), ui.dp(10), ui.dp(18), ui.dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = ui.dp(99).toFloat()
                    setColor(ui.primary)
                }
                foreground = ContextCompat.getDrawable(this@EarningsActivity, R.drawable.fg_pill_ripple)
                isClickable = true
                isFocusable = true
                UiPolish.attachSpringTouch(this, 0.93f)
                setOnClickListener {
                    UiPolish.tick(it)
                    web.evaluateJavascript("window.openAddChooser && openAddChooser()", null)
                }
                addView(TextView(this@EarningsActivity).apply {
                    text = getString(R.string.ganhos_lancar)
                    textSize = 14.5f
                    typeface = ui.fontBold
                    setTextColor(ui.onPrimary)
                })
            }
            addView(addBtn)
        }
        root.addView(topBar)

        root.addView(View(this).apply {
            setBackgroundColor(lineCol)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(1))
        })

        web = WebView(this).apply {
            setBackgroundColor(pageBg)
            overScrollMode = View.OVER_SCROLL_NEVER
            alpha = 0f
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url?.toString().orEmpty()
                    return !u.startsWith("file:///android_asset/")
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? =
                    UiPolish.webFont(this@EarningsActivity, request) ?: super.shouldInterceptRequest(view, request)

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.animate()?.alpha(1f)?.setDuration(180)?.setInterpolator(UiPolish.EASE)?.start()
                }
            }
            addJavascriptInterface(Bridge(), "Ledger")
        }
        root.addView(web)
        setContentView(root)

        val initialPeriod = intent.getIntExtra(EXTRA_PERIOD, 7).takeIf { it in setOf(1, 7, 15, 30, 90) } ?: 7
        val initialTab = intent.getStringExtra(EXTRA_TAB).orEmpty().ifBlank { "resumo" }
        web.loadUrl(
            "file:///android_asset/earnings.html?theme=${if (dark) "dark" else "light"}&period=$initialPeriod&tab=$initialTab&nativebar=1"
        )
        log("Painel de ganhos aberto")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("window.handleBack ? handleBack() : false") { r ->
                    if (r != "true") finish()
                }
            }
        })
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            web.removeJavascriptInterface("Ledger")
            web.destroy()
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        web.evaluateJavascript("if (window.reload && !document.querySelector('.sheet.on')) reload()", null)
    }

    private fun log(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        ConfigRepository.appendLog("[$time] [PAINEL] $msg", applicationContext)
    }

    inner class Bridge {
        @JavascriptInterface
        fun getData(): String {
            val now = System.currentTimeMillis()
            val from = now - 430L * 86_400_000L
            val data = store.toJson(from, EarningsStore.dayKey(from))
            val cfg = repo.load()
            val settingsJson = runCatching { JSONObject(prefs().getString(KEY_SETTINGS, "{}") ?: "{}") }
                .getOrElse { JSONObject() }
            data.put("settings", settingsJson)
            data.put("fuel", JSONObject().apply {
                put("enabled", cfg.fuelCostEnabled)
                put("price", cfg.fuelPricePerUnit)
                put("kmPerUnit", cfg.kmPerUnit)
                put("type", cfg.fuelType)
            })
            data.put("minHourly", cfg.minHourlyRate)
            data.put("now", now)
            return data.toString()
        }

        @JavascriptInterface
        fun saveEntry(json: String): String = runCatching {
            val o = JSONObject(json)
            val e = EarningsStore.Entry(
                id = o.optLong("id", 0L),
                ts = o.optLong("ts", System.currentTimeMillis()),
                kind = o.optString("kind", EarningsStore.KIND_EXPENSE),
                app = o.optString("app", ""),
                amount = o.optDouble("amount", 0.0),
                category = o.optString("category", ""),
                note = o.optString("note", ""),
                km = o.optDouble("km", 0.0),
                pickupKm = o.optDouble("pickupKm", 0.0),
                minutes = o.optDouble("minutes", 0.0),
                fuelCost = o.optDouble("fuelCost", 0.0),
                status = o.optString("status", EarningsStore.STATUS_DONE),
                source = o.optString("source", EarningsStore.SOURCE_USER),
                recurring = o.optBoolean("recurring", false),
                pickup = o.optString("pickup", ""),
                dropoff = o.optString("dropoff", "")
            )
            val id = if (e.id > 0L) {
                store.update(e); e.id
            } else {
                store.insert(e)
            }
            log("Lançamento ${if (e.id > 0L) "editado" else "novo"} #$id ${e.kind} ${e.category} R$ ${"%.2f".format(e.amount)} ${if (e.recurring) "(mensal)" else ""} ${e.note}".trim())
            id.toString()
        }.getOrElse {
            log("⚠ Falha ao salvar lançamento: ${it.message}")
            "0"
        }

        @JavascriptInterface
        fun deleteEntry(id: String) {
            val e = id.toLongOrNull()?.let { store.get(it) }
            store.delete(id.toLongOrNull() ?: return)
            log("Lançamento #$id apagado (${e?.kind} ${e?.category} R$ ${e?.amount})")
        }

        @JavascriptInterface
        fun setStatus(id: String, status: String) {
            store.setStatus(id.toLongOrNull() ?: return, status)
            log("Corrida #$id marcada como $status pelo motorista")
        }

        @JavascriptInterface
        fun setDayMinutes(day: String, minutes: Int) {
            store.setManualMinutes(day, minutes)
            log("Horas do dia $day ${if (minutes < 0) "voltaram para o medido" else "ajustadas para ${minutes / 60}h${minutes % 60}"}")
        }

        @JavascriptInterface
        fun saveSettings(json: String) {
            prefs().edit { putString(KEY_SETTINGS, json) }
            log("Ajustes do painel: $json")
        }

        @JavascriptInterface
        fun haptic() {
            runOnUiThread { UiPolish.tick(web) }
        }

        @JavascriptInterface
        fun share(text: String) {
            runOnUiThread {
                runCatching {
                    startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
                            "Compartilhar"
                        )
                    )
                }
            }
            log("Relatório compartilhado (${text.length} caracteres)")
        }

        @JavascriptInterface
        fun toast(msg: String) {
            runOnUiThread { Toast.makeText(this@EarningsActivity, msg, Toast.LENGTH_LONG).show() }
        }

        @JavascriptInterface
        fun log(msg: String) = this@EarningsActivity.log(msg)
    }

    private fun prefs() = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

    companion object {
        const val PREFS_NAME = "earnings_panel"
        const val KEY_SETTINGS = "settings_json"
        const val EXTRA_PERIOD = "period"
        const val EXTRA_TAB = "tab"

        fun open(context: Context, periodDays: Int = 7, tab: String = "resumo") {
            context.startActivity(
                Intent(context, EarningsActivity::class.java)
                    .putExtra(EXTRA_PERIOD, periodDays)
                    .putExtra(EXTRA_TAB, tab)
            )
        }

        fun savedFuelMode(context: Context): String = runCatching {
            val raw = context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(KEY_SETTINGS, "{}") ?: "{}"
            JSONObject(raw).optString("fuelMode", "estimate").ifBlank { "estimate" }
        }.getOrDefault("estimate")
    }
}
