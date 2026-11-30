package com.ligeirinho.filtrocorridas.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.account.ServerConfig
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import kotlinx.coroutines.launch
import androidx.core.net.toUri

/**
 * Painel do dono dentro do app (o mesmo do site), so para a conta e o celular do dono:
 * o servidor confere os dois antes de liberar. Cupons, usuarios, atualizacoes, avisos...
 */
class AdminPanelActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            when {
                data?.clipData != null -> (0 until data.clipData!!.itemCount).map { data.clipData!!.getItemAt(it).uri }.toTypedArray()
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else null
        fileChooserCallback?.onReceiveValue(uris)
        fileChooserCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        val mode = if (ConfigRepository(this).load().darkThemeEnabled) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_NO
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
        super.onCreate(savedInstanceState)
        // Voltar (botao e gesto): o Android 16+ nao chama mais onBackPressed(), so este callback
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })
        val ui = AccountUi(this)
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            setBackgroundColor(ui.pageBg)
            webViewClient = object : WebViewClient() {
                // Links de fora (baixar APK, registros) abrem no navegador; o painel fica aqui
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    if (url.host == ServerConfig.API.toUri().host && url.path?.startsWith("/admin") == true) return false
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, url)) }
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    MaterialAlertDialogBuilder(this@AdminPanelActivity)
                        .setTitle("Painel")
                        .setMessage(message.orEmpty())
                        .setPositiveButton("OK") { _, _ -> result?.confirm() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }

                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    MaterialAlertDialogBuilder(this@AdminPanelActivity)
                        .setTitle("Confirmar")
                        .setMessage(message.orEmpty())
                        .setPositiveButton("Confirmar") { _, _ -> result?.confirm() }
                        .setNegativeButton("Cancelar") { _, _ -> result?.cancel() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }

                override fun onJsPrompt(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    defaultValue: String?,
                    result: JsPromptResult?
                ): Boolean {
                    val input = EditText(this@AdminPanelActivity).apply {
                        setText(defaultValue.orEmpty())
                        setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
                    }
                    MaterialAlertDialogBuilder(this@AdminPanelActivity)
                        .setTitle("Painel")
                        .setMessage(message.orEmpty())
                        .setView(input)
                        .setPositiveButton("OK") { _, _ -> result?.confirm(input.text.toString()) }
                        .setNegativeButton("Cancelar") { _, _ -> result?.cancel() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = filePathCallback
                    val intent = runCatching { fileChooserParams?.createIntent() }.getOrNull()
                        ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                    return runCatching {
                        fileChooserLauncher.launch(intent)
                        true
                    }.getOrElse {
                        fileChooserCallback?.onReceiveValue(null)
                        fileChooserCallback = null
                        false
                    }
                }
            }
        }
        val spinner = ProgressBar(this)
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(ui.pageBg)
            fitsSystemWindows = true // Android 15+: nao desenha embaixo da barra de status/navegacao
            addView(web)
            addView(spinner, FrameLayout.LayoutParams(ui.dp(48), ui.dp(48), android.view.Gravity.CENTER))
        })
        lifecycleScope.launch {
            val (session, err) = AccountGate.adminSession(this@AdminPanelActivity)
            spinner.visibility = View.GONE
            if (session == null) {
                Toast.makeText(this@AdminPanelActivity, err ?: "Painel indisponível", Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            // A sessao vai no "#": o navegador nao manda essa parte pela internet, so o painel le
            web.loadUrl("${ServerConfig.API}/admin#s=${Uri.encode(session)}")
        }
    }

    private fun handleBack() {
        // Voltar fecha modal ou ficha aberta no painel; se nao tiver, sai do painel
        web.evaluateJavascript(
            "(function(){var m=document.getElementById('modalBg');if(m&&m.classList.contains('on')){m.classList.remove('on');return 1}var s=document.getElementById('sheet');if(s&&s.classList.contains('on')){s.classList.remove('on');return 1}return 0})()"
        ) { r ->
            if (r != "1") finish()
        }
    }

    override fun onDestroy() {
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        web.destroy()
        super.onDestroy()
    }
}
