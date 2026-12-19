package com.ligeirinho.filtrocorridas.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import org.json.JSONArray
import org.json.JSONObject
import androidx.core.net.toUri
import com.ligeirinho.filtrocorridas.R

class FavoritesActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var repository: ConfigRepository

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        repository = ConfigRepository(this)
        val dark = repository.load().darkThemeEnabled
        val mode = if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        if (AppCompatDelegate.getDefaultNightMode() != mode) {
            AppCompatDelegate.setDefaultNightMode(mode)
        }
        super.onCreate(savedInstanceState)
        // Voltar (botao e gesto): o Android 16+ nao chama mais onBackPressed(), so este callback
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            addJavascriptInterface(FavBridge(), "AndroidFavBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?
                ): Boolean {
                    val u = request?.url?.toString().orEmpty()
                    return !u.startsWith("file:///android_asset/")
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?
                ): android.webkit.WebResourceResponse? =
                    UiPolish.webFont(this@FavoritesActivity, request) ?: super.shouldInterceptRequest(view, request)

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pushFavoritesToWeb()
                }
            }
        }
        setContentView(buildFrame(webView))
        webView.loadUrl("file:///android_asset/favorites_map.html?theme=${if (dark) "dark" else "light"}")
    }

    /** Moldura V4 com barra superior nativa ("Voltar" + titulo) e respeito as barras do sistema. */
    private fun buildFrame(content: View): View {
        val ui = AccountUi(this)
        val lineCol = ContextCompat.getColor(this, R.color.fi_outline_variant)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(ContextCompat.getColor(this@FavoritesActivity, R.color.fi_background))
        }
        val bar = FrameLayout(this).apply {
            setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
            setBackgroundColor(ui.cardBg)
        }
        val back = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(12), ui.dp(8), ui.dp(14), ui.dp(8))
            background = GradientDrawable().apply {
                cornerRadius = ui.dp(99).toFloat()
                setColor(ui.cardBg)
                setStroke(ui.dp(1), lineCol)
            }
            isClickable = true
            isFocusable = true
            contentDescription = getString(R.string.comum_voltar)
            setOnClickListener {
                UiPolish.tick(it)
                onBackPressedDispatcher.onBackPressed()
            }
            addView(ImageView(this@FavoritesActivity).apply {
                setImageResource(R.drawable.ic_arrow_back)
                imageTintList = ColorStateList.valueOf(ui.fg)
                layoutParams = LinearLayout.LayoutParams(ui.dp(17), ui.dp(17)).apply { marginEnd = ui.dp(4) }
            })
            addView(TextView(this@FavoritesActivity).apply {
                text = getString(R.string.comum_voltar)
                textSize = 14.5f
                typeface = ui.fontSemiBold
                setTextColor(ui.fg)
            })
        }
        bar.addView(back, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL
        ))
        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(TextView(this@FavoritesActivity).apply {
                text = "Passageiros fixos"
                textSize = 17.5f
                typeface = ui.fontBold
                setTextColor(ui.fg)
            })
            addView(TextView(this@FavoritesActivity).apply {
                text = "Avisos 30, 20 e 10 min antes"
                textSize = 12.5f
                typeface = ui.fontMedium
                setTextColor(ui.muted)
            })
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(bar)
        root.addView(View(this).apply { setBackgroundColor(lineCol) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(1)))
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    /**
     * Voltar sempre leva para a tela principal do app. Aberto pelo aviso (notificacao), o Favoritos
     * fica sozinho numa tarefa nova: o voltar padrao fechava o app.
     */
    private fun handleBack() {
        if (webView.canGoBack()) {
            webView.goBack()
            return
        }
        if (isTaskRoot) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        finish()
    }

    private fun pushFavoritesToWeb() {
        val list = repository.getFavorites()
        val arr = JSONArray()
        list.forEach { f ->
            arr.put(
                JSONObject()
                    .put("id", f.id)
                    .put("passengerName", f.passengerName)
                    .put("rideTime", f.rideTimeFormatted)
                    .put("date", f.dateFormatted)
                    .put("pickup", f.pickupAddress)
                    .put("dropoff", f.dropoffAddress)
                    .put("pLat", f.pickupLat)
                    .put("pLng", f.pickupLng)
                    .put("dLat", f.dropoffLat)
                    .put("dLng", f.dropoffLng)
                    .put("price", f.priceText)
                    .put("rating", f.ratingText)
            )
        }
        webView.evaluateJavascript("renderFavorites(${JSONObject.quote(arr.toString())});", null)
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("AndroidFavBridge")
            webView.destroy()
        }
        super.onDestroy()
    }

    inner class FavBridge {
        @JavascriptInterface
        fun onDeleteFavorite(idStr: String) {
            val id = idStr.toLongOrNull() ?: return
            runOnUiThread {
                // A lixeira fica ao lado de "Ir p/ Destino": confirma antes (um favorito sumiu por toque sem querer)
                val fav = repository.getFavorites().firstOrNull { it.id == id } ?: return@runOnUiThread
                val who = fav.passengerName.ifBlank { "sem nome" }
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this@FavoritesActivity)
                    .setTitle("Apagar o favorito de $who?")
                    .setMessage("${fav.rideTimeFormatted} · ${com.ligeirinho.filtrocorridas.engine.FavoriteAddress.clean(fav.pickupAddress)}")
                    .setPositiveButton("Apagar") { _, _ ->
                        repository.deleteFavorite(id)
                        pushFavoritesToWeb()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }

        @JavascriptInterface
        fun onNavigateTo(lat: Double, lng: Double, address: String) {
            runOnUiThread {
                try {
                    val query = if (address.isNotBlank()) {
                        Uri.encode(com.ligeirinho.filtrocorridas.engine.FavoriteAddress.mapsQuery(address))
                    } else {
                        "$lat,$lng"
                    }
                    val navUri = "google.navigation:q=$query".toUri()
                    val mapIntent = Intent(Intent.ACTION_VIEW, navUri).apply {
                        setPackage("com.google.android.apps.maps")
                    }
                    if (mapIntent.resolveActivity(packageManager) != null) {
                        startActivity(mapIntent)
                    } else {
                        val fallback = Intent(
                            Intent.ACTION_VIEW,
                            "https://www.google.com/maps/dir/?api=1&destination=$query".toUri()
                        )
                        startActivity(fallback)
                    }
                } catch (e: Exception) {
                    Toast.makeText(this@FavoritesActivity, R.string.favoritos_erro_ao_abrir_gps, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
