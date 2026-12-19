package com.ligeirinho.filtrocorridas.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.location.Address
import android.location.Geocoder
import android.os.Build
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
import com.ligeirinho.filtrocorridas.R
import androidx.lifecycle.lifecycleScope
import com.ligeirinho.filtrocorridas.engine.AreaEvaluator
import com.ligeirinho.filtrocorridas.engine.TextNormalizer
import com.ligeirinho.filtrocorridas.map.OpenFreeMapStreetFetcher
import com.ligeirinho.filtrocorridas.map.StreetIndexRefresher
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import com.ligeirinho.filtrocorridas.service.DriverLocationProvider
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.cos
import com.ligeirinho.filtrocorridas.util.PT_BR
import com.ligeirinho.filtrocorridas.util.suspendRunCatching

class MapAreaActivity : AppCompatActivity() {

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

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            addJavascriptInterface(MapBridge(), "AndroidBridge")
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
                    UiPolish.webFont(this@MapAreaActivity, request) ?: super.shouldInterceptRequest(view, request)

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val config = repository.load()
                    val paletteJson = JSONArray().apply {
                        CardPalette.ZONE_COLORS.forEach { (name, hex) ->
                            put(org.json.JSONObject().put("name", name).put("hex", hex))
                        }
                    }.toString()
                    evaluateJavascript(
                        "setZoneColorConfig(${config.zoneCardColorsEnabled}, ${org.json.JSONObject.quote(paletteJson)}, ${org.json.JSONObject.quote(CardPalette.DEFAULT_ZONE_COLOR)});",
                        null
                    )
                    // Sem zonas ainda: ja abre o mapa onde o motorista esta
                    pushDriverLocation(center = config.mapZones.isEmpty() && config.polygonPoints.isEmpty(), silent = true)
                    if (config.mapZones.isNotEmpty()) {
                        val zonesJson = repository.serializeMapZones(config.mapZones).toString()
                        evaluateJavascript("loadExistingZones(${org.json.JSONObject.quote(zonesJson)});", null)
                    } else if (config.polygonPoints.isNotEmpty()) {
                        val arr = JSONArray()
                        config.polygonPoints.forEach { (lat, lng) ->
                            arr.put(JSONArray().put(lat).put(lng))
                        }
                        evaluateJavascript("loadExistingPolygon(${org.json.JSONObject.quote(arr.toString())});", null)
                    }
                }
            }
        }
        setContentView(buildFrame(webView))
        webView.loadUrl("file:///android_asset/map_picker.html?theme=${if (dark) "dark" else "light"}")

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("window.handleBack ? window.handleBack() : false") { handled ->
                    if (handled == "true") return@evaluateJavascript
                    webView.evaluateJavascript("window.hasUnsavedChanges ? window.hasUnsavedChanges() : false") { dirty ->
                        if (dirty == "true") {
                            com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MapAreaActivity)
                                .setTitle("Sair sem salvar?")
                                .setMessage("Você alterou as áreas no mapa. Se sair agora, essas mudanças serão perdidas.")
                                .setPositiveButton("Continuar editando", null)
                                .setNegativeButton("Sair sem salvar") { _, _ -> finish() }
                                .show()
                        } else {
                            finish()
                        }
                    }
                }
            }
        })
    }

    /**
     * Moldura igual a de Ganhos: barra do app com "Voltar" em cima e o mapa embaixo, tudo dentro das barras
     * do Android. (Desde o Android 15 a tela vai de borda a borda: o WebView sozinho ficava embaixo da barra
     * de status e da barra de navegacao, e o botao "Salvar a area" sumia atras dela.)
     */
    private fun buildFrame(content: View): View {
        val ui = AccountUi(this)
        val lineCol = ContextCompat.getColor(this, R.color.fi_outline_variant)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(ContextCompat.getColor(this@MapAreaActivity, R.color.fi_background))
        }
        val bar = FrameLayout(this).apply {
            setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
            setBackgroundColor(ui.cardBg)
        }
        val back = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(10), ui.dp(8), ui.dp(14), ui.dp(8))
            background = GradientDrawable().apply {
                cornerRadius = ui.dp(99).toFloat()
                setColor(ui.cardBg)
                setStroke(ui.dp(1), lineCol)
            }
            isClickable = true
            isFocusable = true
            contentDescription = "Voltar"
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
            addView(ImageView(this@MapAreaActivity).apply {
                setImageResource(R.drawable.ic_arrow_back)
                imageTintList = ColorStateList.valueOf(ui.fg)
                layoutParams = LinearLayout.LayoutParams(ui.dp(17), ui.dp(17)).apply { marginEnd = ui.dp(4) }
            })
            addView(TextView(this@MapAreaActivity).apply {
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
            addView(TextView(this@MapAreaActivity).apply {
                text = getString(R.string.mapa_suas_zonas)
                textSize = 17.5f
                typeface = ui.fontBold
                setTextColor(ui.fg)
            })
            addView(TextView(this@MapAreaActivity).apply {
                text = getString(R.string.mapa_onde_voce_aceita_corrida)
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

    private fun pushDriverLocation(center: Boolean, silent: Boolean) {
        val fix = DriverLocationProvider.current(applicationContext)
        if (fix == null) {
            if (!silent) {
                Toast.makeText(this, R.string.mapa_localizacao_indisponivel_ligue_o_gps, Toast.LENGTH_LONG).show()
            }
            return
        }
        webView.evaluateJavascript(
            String.format(Locale.US, "setDriverLocation(%.6f, %.6f, %b);", fix.lat, fix.lng, center),
            null
        )
    }

    private fun jsString(raw: String): String =
        org.json.JSONObject.quote(raw)

    inner class MapBridge {
        @JavascriptInterface
        fun requestDriverLocation() {
            runOnUiThread { pushDriverLocation(center = true, silent = false) }
        }

        /** Busca de endereco pelo Geocoder do proprio Android (mesmo usado no filtro), priorizando perto das zonas. */
        @JavascriptInterface
        fun searchAddress(query: String) {
            lifecycleScope.launch {
                val hit = withContext(Dispatchers.IO) {
                    runCatching {
                        @Suppress("DEPRECATION")
                        Geocoder(this@MapAreaActivity, PT_BR).getFromLocationName(query, 1)?.firstOrNull()
                    }.getOrNull()
                }
                if (hit == null) {
                    webView.evaluateJavascript("onSearchFailed('Nada encontrado para essa busca.');", null)
                } else {
                    val label = hit.getAddressLine(0) ?: query
                    webView.evaluateJavascript(
                        String.format(Locale.US, "onSearchResult(%.6f, %.6f, %s);", hit.latitude, hit.longitude, jsString(label)),
                        null
                    )
                }
            }
        }

        /** Chave "Usar a cor no card da corrida" no editor da zona (liga/desliga as cores no card). */
        @JavascriptInterface
        fun setZoneCardColors(enabled: Boolean) {
            runOnUiThread {
                repository.save(repository.load().copy(zoneCardColorsEnabled = enabled))
                Toast.makeText(
                    this@MapAreaActivity,
                    if (enabled) "O card da corrida vai usar a cor de cada zona" else "O card volta às cores normais",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        @JavascriptInterface
        fun onError(msg: String) {
            runOnUiThread {
                Toast.makeText(this@MapAreaActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun onZonesSelected(zonesJson: String) {
            runOnUiThread {
                processSelectedZones(zonesJson)
            }
        }

        @JavascriptInterface
        fun onPolygonSelected(pointsJson: String) {
            runOnUiThread {
                val pts = parsePolygonJson(pointsJson)
                if (pts.size >= 3) {
                    val zone = MapZone(
                        id = System.currentTimeMillis(),
                        name = "Área Permitida 1",
                        mode = ZoneMode.ALLOWED,
                        shape = ZoneShape.POLYGON,
                        points = pts
                    )
                    processZonesList(listOf(zone))
                }
            }
        }
    }

    private fun processSelectedZones(zonesJson: String) {
        val zones = repository.parseMapZones(zonesJson)
        if (zones.isEmpty()) {
            Toast.makeText(this, R.string.mapa_adicione_pelo_menos_uma_zona, Toast.LENGTH_SHORT).show()
            return
        }
        processZonesList(zones)
    }

    private fun processZonesList(rawZones: List<MapZone>) {
        val previous = repository.load()
        val previousById = previous.mapZones.associateBy { it.id }
        // Mantem a cor ja escolhida de cada zona (caso o mapa nao devolva o campo)
        val zones = rawZones.map { z ->
            if (z.cardColorHex.isBlank()) z.copy(cardColorHex = previousById[z.id]?.cardColorHex.orEmpty()) else z
        }
        val allowed = zones.filter { it.mode == ZoneMode.ALLOWED }
        // Zona ADICIONAL nova (a 1a zona permitida fica com a cor normal "dentro da area")
        // So pergunta pelas novas que ficaram sem cor (no mapa a cor ja pode ser escolhida no editor da zona)
        val newAdditional = allowed.drop(1).filter { it.id !in previousById && it.cardColorHex.isBlank() }.map { it.id }
        if (previous.zoneCardColorsEnabled && newAdditional.isNotEmpty()) {
            ZoneColorEditor.edit(this, zones, newAdditional) { colored -> saveZonesAndScan(colored) }
        } else {
            saveZonesAndScan(zones)
        }
    }

    private fun saveZonesAndScan(zones: List<MapZone>) {
        val primaryPolygon = zones
            .firstOrNull { it.mode == ZoneMode.ALLOWED && it.shape == ZoneShape.POLYGON && it.points.size >= 3 }
            ?.points
            .orEmpty()

        // 1. Salva as zonas imediatamente
        val initialConfig = repository.load().copy(
            mapZones = zones,
            polygonPoints = primaryPolygon
        )
        repository.save(initialConfig)

        val allowedZones = zones.filter { it.mode == ZoneMode.ALLOWED }
        val blockedZones = zones.filter { it.mode == ZoneMode.BLOCKED }

        Toast.makeText(
            this,
            resources.getQuantityString(R.plurals.mapa_varrendo_ruas, allowedZones.size, allowedZones.size),
            Toast.LENGTH_LONG
        ).show()

        lifecycleScope.launch {
            // 1) Indice de ruas INTERNAS x de DIVISA (base para aprovar so pelo nome com seguranca)
            // Zona por zona: cada uma e gravada assim que fica pronta (continua mesmo se sair desta tela)
            var progressToast: Toast? = null
            val indexOutcome = if (allowedZones.isNotEmpty()) {
                StreetIndexRefresher.launch(repository, force = true) { done, total ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            progressToast?.cancel()
                            progressToast = Toast.makeText(
                                this@MapAreaActivity, this@MapAreaActivity.getString(R.string.mapa_ruas_gravadas_zona_de, done, total), Toast.LENGTH_SHORT
                            ).also { it.show() }
                        }
                    }
                }.await()
            } else {
                null
            }
            val allowedIds = allowedZones.map { it.id }.toSet()
            val streetsPerZone: Map<Long, List<String>> = if (indexOutcome != null) {
                repository.loadStreetIndex()
                    .filterKeys { it in allowedIds }
                    .mapValues { it.value.touchingStreets }
                    .filterValues { it.isNotEmpty() }
            } else if (allowedZones.isNotEmpty()) {
                withTimeoutOrNull(18000L) {
                    OpenFreeMapStreetFetcher.fetchStreetsPerZone(allowedZones)
                }.orEmpty()
            } else {
                emptyMap()
            }
            if (indexOutcome != null) {
                val msg = if (indexOutcome.complete) {
                    (if (indexOutcome.totalZones == 1) "Ruas da zona gravadas: " else "Ruas das ${indexOutcome.totalZones} zonas gravadas: ") +
                        "${indexOutcome.internalStreets} dentro e ${indexOutcome.touchingStreets - indexOutcome.internalStreets} na divisa"
                } else {
                    "${indexOutcome.totalZones - indexOutcome.incompleteZones.size} de ${indexOutcome.totalZones} zonas gravadas. " +
                        "Faltou: ${indexOutcome.incompleteZones.joinToString()} (internet fraca). O app tenta de novo sozinho."
                }
                progressToast?.cancel()
                Toast.makeText(this@MapAreaActivity, msg, Toast.LENGTH_LONG).show()
            }

            val streets = if (streetsPerZone.isNotEmpty()) {
                streetsPerZone.values.flatten().distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)
            } else if (allowedZones.isNotEmpty()) {
                withTimeoutOrNull(18000L) {
                    fetchStreetsForAllowedZones(allowedZones)
                }.orEmpty()
            } else {
                emptyList()
            }

            val enrichedZones = zones.map { zone ->
                val zoneStreets = streetsPerZone[zone.id]
                if (!zoneStreets.isNullOrEmpty()) zone.copy(streetNames = zoneStreets) else zone
            }

            val latestConfig = repository.load()
            val cleanedExisting = latestConfig.allowedKeywords.filterNot {
                TextNormalizer.normalize(it).startsWith("estacao ")
            }
            // Ruas das zonas + as que o motorista digitou (antes as digitadas se perdiam ao salvar o mapa)
            val mergedStreets = if (streets.isNotEmpty()) {
                (streets + latestConfig.manualAllowedStreets).distinctBy { it.lowercase() }
            } else {
                cleanedExisting
            }

            repository.save(
                latestConfig.copy(
                    mapZones = enrichedZones,
                    polygonPoints = primaryPolygon,
                    allowedKeywords = mergedStreets
                )
            )

            val resultIntent = Intent().apply {
                putExtra(EXTRA_STREETS_COUNT, mergedStreets.size)
                putExtra(EXTRA_POINTS_COUNT, zones.size)
                putExtra(EXTRA_ALLOWED_ZONES_COUNT, allowedZones.size)
                putExtra(EXTRA_BLOCKED_ZONES_COUNT, blockedZones.size)
            }
            setResult(Activity.RESULT_OK, resultIntent)
            finish()
        }
    }

    private fun parsePolygonJson(json: String): List<Pair<Double, Double>> {
        return try {
            val arr = JSONArray(json)
            val list = mutableListOf<Pair<Double, Double>>()
            for (i in 0 until arr.length()) {
                val pt = arr.getJSONArray(i)
                list.add(pt.getDouble(0) to pt.getDouble(1))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Varre TODAS as Zonas Permitidas (Poligonos e Circulos) combinando:
     * 1) Tiles Vetoriais OpenFreeMap (.pbf z14) — responde em ~1s e extrai 100% das vias dentro das zonas
     * 2) Malha equilibrada do centro para as bordas no Geocoder do Android (lotes de 5 para evitar bloqueio)
     */
    private suspend fun fetchStreetsForAllowedZones(
        allowedZones: List<MapZone>
    ): List<String> = withContext(Dispatchers.IO) {
        if (allowedZones.isEmpty()) return@withContext emptyList()

        val names = sortedSetOf<String>(String.CASE_INSENSITIVE_ORDER)

        // 1. Consulta vetorial ultrarrapida via OpenFreeMap PBF (~1s)
        val vectorStreets = suspendRunCatching {
            OpenFreeMapStreetFetcher.fetchStreets(allowedZones)
        }.getOrDefault(emptyList())

        vectorStreets.forEach { s ->
            if (s.length >= 3 && !TextNormalizer.normalize(s).startsWith("estacao ")) {
                names.add(s)
            }
        }

        // 2. Fallback/complemento via Geocoder nativo: se OpenFreeMap nao retornou ruas (ex: offline),
        // varre malha completa; se ja retornou bastante ruas, faz varredura leve de garantia.
        if (Geocoder.isPresent() && names.size < 12) {
            val perZoneQuota = (220 / allowedZones.size.coerceAtLeast(1)).coerceIn(30, 160)
            val samplePoints = mutableListOf<Pair<Double, Double>>()

            for (zone in allowedZones) {
                val zonePoints = mutableListOf<Pair<Double, Double>>()
                when (zone.shape) {
                    ZoneShape.POLYGON -> {
                        val poly = zone.points
                        if (poly.size < 3) continue
                        val cLat = poly.map { it.first }.average()
                        val cLng = poly.map { it.second }.average()
                        zonePoints.add(cLat to cLng)

                        val minLat = poly.minOf { it.first }
                        val maxLat = poly.maxOf { it.first }
                        val minLng = poly.minOf { it.second }
                        val maxLng = poly.maxOf { it.second }

                        // Grade interna ordenada do centro para as bordas (nunca corta o miolo!)
                        val interior = mutableListOf<Pair<Double, Double>>()
                        val steps = 11
                        for (i in 0..steps) {
                            for (j in 0..steps) {
                                val lat = minLat + (maxLat - minLat) * (i.toDouble() / steps)
                                val lng = minLng + (maxLng - minLng) * (j.toDouble() / steps)
                                if (AreaEvaluator.isPointInOrNearPolygon(lat, lng, poly, toleranceMeters = 15.0)) {
                                    interior.add(lat to lng)
                                }
                            }
                        }
                        interior.sortBy { (la, ln) -> AreaEvaluator.haversineKm(cLat, cLng, la, ln) }
                        zonePoints.addAll(interior)
                        zonePoints.addAll(poly)
                    }

                    ZoneShape.CIRCLE -> {
                        val cLat = zone.centerLat
                        val cLng = zone.centerLng
                        val rMeters = zone.radiusMeters.coerceIn(60.0, 15000.0)
                        zonePoints.add(cLat to cLng)

                        val dLat = rMeters / 111320.0
                        val dLng = rMeters / (111320.0 * cos(Math.toRadians(cLat)).coerceAtLeast(0.2))
                        val interior = mutableListOf<Pair<Double, Double>>()
                        val steps = 6
                        for (i in -steps..steps) {
                            for (j in -steps..steps) {
                                val lat = cLat + dLat * (i.toDouble() / steps)
                                val lng = cLng + dLng * (j.toDouble() / steps)
                                if (AreaEvaluator.haversineKm(cLat, cLng, lat, lng) * 1000.0 <= rMeters + 15.0) {
                                    interior.add(lat to lng)
                                }
                            }
                        }
                        interior.sortBy { (la, ln) -> AreaEvaluator.haversineKm(cLat, cLng, la, ln) }
                        zonePoints.addAll(interior)
                    }
                }
                samplePoints.addAll(zonePoints.distinct().take(perZoneQuota))
            }

            val geocoder = Geocoder(this@MapAreaActivity, PT_BR)
            // Lotes de 5 (evita throttling/descarte de requisicoes simultaneas no Google Play Services)
            for (batch in samplePoints.distinct().chunked(5)) {
                coroutineScope {
                    batch.map { (lat, lng) ->
                        async {
                            reverseGeocodeStreetOnly(geocoder, lat, lng)
                        }
                    }.awaitAll().flatten().forEach { name ->
                        if (name.length >= 3) names.add(name)
                    }
                }
                delay(50L)
            }
        }

        names.toList()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("AndroidBridge")
            webView.destroy()
        }
        super.onDestroy()
    }

    private suspend fun reverseGeocodeStreetOnly(
        geocoder: Geocoder,
        lat: Double,
        lng: Double
    ): List<String> {
        val addresses: List<Address> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            kotlinx.coroutines.withTimeoutOrNull(3_000L) {
                suspendCancellableCoroutine<List<Address>> { cont ->
                    try {
                        geocoder.getFromLocation(lat, lng, 5, object : Geocoder.GeocodeListener {
                            override fun onGeocode(list: MutableList<Address>) {
                                if (cont.isActive) cont.resume(list)
                            }

                            override fun onError(errorMessage: String?) {
                                if (cont.isActive) cont.resume(emptyList())
                            }
                        })
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume(emptyList())
                    }
                }
            }.orEmpty()
        } else {
            try {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(lat, lng, 5).orEmpty()
            } catch (_: Exception) {
                emptyList()
            }
        }

        val found = mutableListOf<String>()
        for (addr in addresses) {
            // Apenas logradouros reais (Ruas, Avenidas, Estradas, Travessas, Pracas) — ignora Estacoes/POIs!
            val street = addr.thoroughfare?.trim()
            if (!street.isNullOrEmpty() && !TextNormalizer.normalize(street).startsWith("estacao ")) {
                found.add(street)
            }
        }
        return found
    }

    companion object {
        const val EXTRA_STREETS_COUNT = "extra_streets_count"
        const val EXTRA_POINTS_COUNT = "extra_points_count"
        const val EXTRA_ALLOWED_ZONES_COUNT = "extra_allowed_zones_count"
        const val EXTRA_BLOCKED_ZONES_COUNT = "extra_blocked_zones_count"
    }
}
