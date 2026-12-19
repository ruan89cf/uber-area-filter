package com.ligeirinho.filtrocorridas.ui

import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.engine.AddressParser
import com.ligeirinho.filtrocorridas.engine.BlockedMatcher
import com.ligeirinho.filtrocorridas.engine.BlockedPlace
import com.ligeirinho.filtrocorridas.model.FavoriteRideItem
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.coroutines.resume
import com.ligeirinho.filtrocorridas.util.PT_BR

// Parte do MainActivity (funcoes de extensao: mesmo comportamento, so em outro arquivo).

internal fun MainActivity.updateRideShotsStatsUi() {
    val (count, totalBytes) = ConfigRepository.getRideScreenshotsStats(this)
    val sizeText = when {
        totalBytes >= 1024L * 1024L -> String.format(PT_BR, "%.1f MB", totalBytes / (1024f * 1024f))
        totalBytes >= 1024L -> "${totalBytes / 1024L} KB"
        else -> "$totalBytes B"
    }
    binding.txtRideShotsInfo.text = if (count > 0) {
        (if (count == 1) "1 foto guardada" else "$count fotos guardadas") + " · $sizeText · só no seu celular"
    } else {
        getString(R.string.main_shots_info)
    }
    binding.btnClearRideScreenshots.isEnabled = count > 0 ||
        repository.getRideHistory().any { it.screenshotPath.isNotBlank() }
}

internal fun MainActivity.renderRideHistory(items: List<RideHistoryItem>) {
    updateRideShotsStatsUi()
    scheduleV7Render()
    val filterRow = binding.historyFilterRow
    filterRow.removeAllViews()
    val interMed = UiPolish.Fonts.number(this)
    val textBold = UiPolish.Fonts.bold(this)
    // Filtro escolhido: pilula azul clara (como as outras escolhas do app); os outros so com contorno
    val cSelBg = ContextCompat.getColor(this, R.color.fi_secondary_container)
    val cSelFg = ContextCompat.getColor(this, R.color.fi_on_secondary_container)
    val cChipLine = ContextCompat.getColor(this, R.color.fi_outline_variant)
    val cChipFg = ContextCompat.getColor(this, R.color.fi_on_surface_variant)

    val filters = listOf(
        "ALL" to "Todas (${items.size})",
        "OK" to "Aceitáveis",
        "BAD" to "Recusadas",
        "99" to "99",
        "UBER" to "Uber"
    )
    filters.forEach { (key, label) ->
        val on = historyFilter == key
        filterRow.addView(TextView(this).apply {
            text = label
            textSize = 13.5f
            typeface = textBold
            gravity = android.view.Gravity.CENTER
            minHeight = dp(36)
            setTextColor(if (on) cSelFg else cChipFg)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(if (on) cSelBg else Color.TRANSPARENT)
                setStroke(dp(1), if (on) cSelBg else cChipLine)
            }
            isSelected = on
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
            setOnClickListener {
                if (historyFilter != key) {
                    historyFilter = key
                    historyShown = 15
                    renderRideHistory(items)
                }
            }
        })
    }

    val filtered = items.filter { item ->
        when (historyFilter) {
            "OK" -> item.isInsideArea
            "BAD" -> !item.isInsideArea
            "99" -> item.pickupAddress.startsWith("99:", ignoreCase = true)
            "UBER" -> item.pickupAddress.startsWith("UBER:", ignoreCase = true)
            else -> true
        }
    }

    val container = binding.historyContainer
    container.removeAllViews()

    if (filtered.isEmpty()) {
        val emptyView = TextView(this).apply {
            text = if (items.isEmpty()) {
                "Nenhuma corrida ainda. Quando chegar a primeira, ela aparece aqui com a decisão e o motivo."
            } else {
                "Nenhuma corrida nesse filtro."
            }
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@renderRideHistory, com.ligeirinho.filtrocorridas.R.color.fi_on_surface_variant))
        }
        container.addView(emptyView)
        return
    }

    // Cores do tema (seguem claro/escuro sozinhas)
    val cSurface = ContextCompat.getColor(this, com.ligeirinho.filtrocorridas.R.color.fi_surface_container_low)
    val cOutline = ContextCompat.getColor(this, com.ligeirinho.filtrocorridas.R.color.fi_outline_variant)
    val cOnSurface = ContextCompat.getColor(this, com.ligeirinho.filtrocorridas.R.color.fi_on_surface)
    val cOnVariant = ContextCompat.getColor(this, com.ligeirinho.filtrocorridas.R.color.fi_on_surface_variant)
    val cOk = ContextCompat.getColor(this, com.ligeirinho.filtrocorridas.R.color.st_ok)
    val cBad = ContextCompat.getColor(this, com.ligeirinho.filtrocorridas.R.color.fi_error)
    val sansMedium = interMed

    filtered.take(historyShown).forEach { item ->
        val shotFile = item.screenshotPath
            .takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.exists() }

        val statusColor = if (item.isInsideArea) cOk else cBad
        val statusBg = ContextCompat.getColor(this, if (item.isInsideArea) R.color.st_ok_container else R.color.st_bad_container)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(14), dp(8))
            // Faixa colorida na esquerda + contorno fino 1dp (V4)
            val bg = android.graphics.drawable.LayerDrawable(arrayOf(
                GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(cSurface)
                    setStroke(dp(1), cOutline)
                },
                GradientDrawable().apply {
                    cornerRadii = floatArrayOf(dp(16).toFloat(), dp(16).toFloat(), 0f, 0f, 0f, 0f, dp(16).toFloat(), dp(16).toFloat())
                    setColor(statusColor)
                }
            )).apply {
                setLayerWidth(1, dp(4))
                setLayerGravity(1, android.view.Gravity.START or android.view.Gravity.FILL_VERTICAL)
            }
            background = bg
            foreground = ContextCompat.getDrawable(this@renderRideHistory, android.util.TypedValue().also {
                theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
            }.resourceId)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            isClickable = true
            setOnClickListener { showRideScreenshotDialog(item, shotFile) }
        }

        // Linha 1: selo (Aceitável / Recusada) + hora + valor em destaque
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(this).apply {
            text = if (item.isInsideArea) "Aceitável" else "Recusada"
            setTextColor(statusColor)
            textSize = 12.5f
            typeface = textBold
            background = GradientDrawable().apply { cornerRadius = dp(99).toFloat(); setColor(statusBg) }
            setPadding(dp(10), dp(3), dp(10), dp(3))
        })
        headerRow.addView(TextView(this).apply {
            text = item.timeFormatted
            setTextColor(cOnVariant)
            textSize = 13.5f
            fontFeatureSettings = "tnum"
            setPadding(dp(10), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (item.priceText.isNotEmpty()) headerRow.addView(TextView(this).apply {
            text = item.priceText
            setTextColor(cOnSurface)
            textSize = 18.5f
            typeface = sansMedium
            fontFeatureSettings = "tnum"
        })

        val metricsLine = TextView(this).apply {
            text = listOf(item.hourlyRateText, item.pricePerKmText, item.ratingText)
                .filter { it.isNotEmpty() }
                .joinToString("  ·  ")
            setTextColor(cOnVariant)
            textSize = 13.5f
            fontFeatureSettings = "tnum"
            visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
            setPadding(0, dp(4), 0, 0)
        }

        fun routeLine(iconRes: Int, tintRes: Int, label: String, value: String) = TextView(this).apply {
            val sb = android.text.SpannableStringBuilder()
            sb.append("$label  ")
            sb.setSpan(android.text.style.ForegroundColorSpan(cOnVariant), 0, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append(value.ifEmpty { "—" })
            text = sb
            setTextColor(cOnSurface)
            textSize = 14f
            setCompoundDrawablesRelative(
                UiPolish.icon(this@renderRideHistory, iconRes, tintRes)?.apply { setBounds(0, 0, dp(16), dp(16)) }, null, null, null
            )
            compoundDrawablePadding = dp(8)
            setPadding(0, dp(6), 0, 0)
        }
        val pickupLine = routeLine(R.drawable.ic_trip_origin, R.color.st_ok, "Busca", item.pickupAddress)
        val dropLine = routeLine(R.drawable.ic_flag, R.color.acc_blue_on, "Destino", item.dropoffAddress)
        val reasonLine = TextView(this).apply {
            text = item.reason
            setTextColor(if (item.isInsideArea) cOnVariant else cBad)
            textSize = 13.5f
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(24), dp(6), 0, dp(4))
        }

        val shotBadge = TextView(this).apply {
            text = if (shotFile != null) "Toque para ver a foto da corrida" else "Sem foto desta corrida"
            setTextColor(cOnVariant)
            textSize = 12.5f
            setCompoundDrawablesRelative(
                UiPolish.icon(this@renderRideHistory, R.drawable.ic_camera, R.color.fi_on_surface_variant)?.apply { setBounds(0, 0, dp(14), dp(14)) }, null, null, null
            )
            compoundDrawablePadding = dp(6)
            setPadding(dp(24), dp(2), 0, dp(6))
        }

        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        fun actionButton(label: String, iconRes: Int, onClick: () -> Unit) =
            com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                strokeWidth = 0
                backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                text = label
                textSize = 13f
                minHeight = dp(44)
                setIconResource(iconRes)
                iconSize = dp(16)
                iconPadding = dp(4)
                setPaddingRelative(dp(4), paddingTop, dp(4), paddingBottom)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { onClick() }
            }

        actionsRow.addView(actionButton("Liberar rua", R.drawable.ic_check_circle) { promptPickAddressForList(item, isAllow = true) })
        actionsRow.addView(actionButton("Bloquear", R.drawable.ic_lock) { promptPickAddressForList(item, isAllow = false) })
        actionsRow.addView(actionButton("Fixo", R.drawable.ic_favorite) { saveHistoryItemAsFavorite(item) })

        card.addView(headerRow)
        card.addView(metricsLine)
        card.addView(pickupLine)
        card.addView(dropLine)
        card.addView(reasonLine)
        card.addView(shotBadge)
        card.addView(actionsRow)
        container.addView(card)
    }

    // Ate 500 corridas guardadas (opcao de desenvolvedor): a lista abre aos poucos
    if (filtered.size > historyShown) {
        val more = minOf(HISTORY_PAGE, filtered.size - historyShown)
        container.addView(
            com.google.android.material.button.MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = resources.getQuantityString(R.plurals.painel_mostrar_mais_corridas, filtered.size, more, filtered.size)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
                setOnClickListener {
                    historyShown += HISTORY_PAGE
                    renderRideHistory(repository.getRideHistory())
                }
            }
        )
    }
}

internal fun MainActivity.showRideScreenshotDialog(item: RideHistoryItem, shotFile: File?) {
    if (shotFile == null || !shotFile.exists()) {
        Toast.makeText(this, R.string.painel_sem_print_salvo_para_esta,
            Toast.LENGTH_SHORT
        ).show()
        return
    }
    val bitmap = BitmapFactory.decodeFile(shotFile.absolutePath)
    if (bitmap == null) {
        Toast.makeText(this, R.string.painel_nao_foi_possivel_abrir_o, Toast.LENGTH_SHORT).show()
        return
    }

    val wrapper = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }

    val infoView = TextView(this).apply {
        val metrics = listOf(item.priceText, item.pricePerKmText, item.hourlyRateText)
            .filter { it.isNotBlank() }
            .joinToString(" • ")
        text = buildString {
            append(item.timeFormatted)
            if (metrics.isNotEmpty()) append(" · $metrics")
            append("\nBusca: ${item.pickupAddress.ifBlank { "—" }}")
            append("\nDestino: ${item.dropoffAddress.ifBlank { "—" }}")
            append("\nMotivo: ${item.reason}")
        }
        textSize = 13f
        setPadding(0, 0, 0, dp(8))
    }

    val imageView = ImageView(this).apply {
        setImageBitmap(bitmap)
        adjustViewBounds = true
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    wrapper.addView(infoView)
    wrapper.addView(imageView)

    val scroll = ScrollView(this).apply {
        addView(wrapper)
    }

    MaterialAlertDialogBuilder(this)
        .setTitle("Foto da corrida")
        .setIcon(UiPolish.icon(this, R.drawable.ic_camera, R.color.acc_cyan_on))
        .setView(scroll)
        .setPositiveButton("Fechar", null)
        .setOnDismissListener {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
        .show()
}

internal fun MainActivity.promptPickAddressForList(item: RideHistoryItem, isAllow: Boolean) {
    if (!isAllow) {
        promptBlockOptions(item)
        return
    }
    val options = buildList {
        if (item.pickupAddress.isNotBlank()) add(extractStreetOrPlaceName(item.pickupAddress))
        if (item.dropoffAddress.isNotBlank()) add(extractStreetOrPlaceName(item.dropoffAddress))
    }.distinct()

    if (options.isEmpty()) return

    val title = if (isAllow) "Liberar qual endereço?" else "Bloquear qual endereço?"
    MaterialAlertDialogBuilder(this)
        .setTitle(title)
        .setItems(options.toTypedArray()) { _, which ->
            val chosen = options[which]
            if (isAllow) {
                repository.addAllowedKeyword(chosen)
                Toast.makeText(this, getString(R.string.painel_adicionado_aos_permitidos, chosen), Toast.LENGTH_SHORT).show()
            } else {
                repository.addBlockedKeyword(chosen)
                Toast.makeText(this, getString(R.string.painel_bloqueado, chosen), Toast.LENGTH_SHORT).show()
            }
            loadConfigIntoUi()
        }
        .show()
}

/**
 * "Bloquear" no historico: o que exatamente bloquear. Antes so dava para bloquear a RUA inteira
 * (ex.: "Rodovia Washington Luiz" bloqueava a rodovia toda so por causa do shopping).
 */
internal fun MainActivity.promptBlockOptions(item: RideHistoryItem) {
    data class Opt(val label: String, val keyword: String, val place: BlockedPlace?)
    val opts = mutableListOf<Opt>()
    listOf(item.pickupAddress, item.dropoffAddress).forEach { raw ->
        val addr = raw.replace(Regex("""^\s*(uber|99)\s*:\s*""", RegexOption.IGNORE_CASE), "").trim()
        if (addr.isBlank()) return@forEach
        val p = AddressParser.parse(addr)
        val street = p.streetRaw?.trim()
        val number = p.number?.trim()
        // A lista de bloqueados e separada por virgula: o nome do local vai sem virgula
        p.poi?.substringBefore(",")?.trim()?.takeIf { it.length >= 3 }?.let { poi ->
            val place = BlockedMatcher.learn(poi, addr)
            val where = place?.let { " (${it.label})" }.orEmpty()
            opts += Opt("Só este local: $poi$where", poi, place)
        }
        if (street != null && !number.isNullOrBlank()) {
            opts += Opt("Só este endereço: $street, $number", "$street nº $number", null)
        }
        if (street != null) {
            opts += Opt("A rua inteira: $street", street, null)
        }
        p.bairroRaw?.replace(",", " ")?.trim()?.takeIf { it.length >= 3 }?.let { b ->
            opts += Opt("O bairro inteiro: $b", b, null)
        }
    }
    val unique = opts.distinctBy { it.keyword.lowercase() }
    if (unique.isEmpty()) return
    MaterialAlertDialogBuilder(this)
        .setTitle("O que bloquear?")
        .setIcon(UiPolish.icon(this, R.drawable.ic_lock, R.color.acc_red_on))
        .setItems(unique.map { it.label }.toTypedArray()) { _, which ->
            val chosen = unique[which]
            repository.addBlockedKeyword(chosen.keyword)
            chosen.place?.let { repository.addBlockedPlaces(listOf(it)) }
            Toast.makeText(this, getString(R.string.painel_bloqueado, chosen.keyword), Toast.LENGTH_SHORT).show()
            loadConfigIntoUi()
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun MainActivity.extractStreetOrPlaceName(rawAddress: String): String {
    // Historico guarda "UBER: Rua X, Bairro" / "99: ..." -> remove o prefixo do app
    val stripped = rawAddress.replace(Regex("""^\s*(uber|99)\s*:\s*""", RegexOption.IGNORE_CASE), "").trim()
    AddressParser.parse(stripped).streetRaw?.trim()?.takeIf { it.length >= 4 }?.let { return it }
    val firstPart = stripped.split(",").firstOrNull()?.trim().orEmpty()
    return if (firstPart.length >= 4) firstPart else stripped.take(35)
}

internal fun MainActivity.saveHistoryItemAsFavorite(item: RideHistoryItem) {
    lifecycleScope.launch {
        val todayDate = SimpleDateFormat("EEE, dd/MM/yyyy", PT_BR).format(Date())
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(PT_BR) else it.toString() }
        val pCoords = if (com.ligeirinho.filtrocorridas.engine.FavoriteAddress.isPlaceholder(item.pickupAddress)) null
            else geocodeQuick(com.ligeirinho.filtrocorridas.engine.FavoriteAddress.mapsQuery(item.pickupAddress))
        val dCoords = if (com.ligeirinho.filtrocorridas.engine.FavoriteAddress.isPlaceholder(item.dropoffAddress)) null
            else geocodeQuick(com.ligeirinho.filtrocorridas.engine.FavoriteAddress.mapsQuery(item.dropoffAddress))

        val fav = FavoriteRideItem(
            id = System.currentTimeMillis(),
            passengerName = "",
            rideTimeFormatted = item.timeFormatted,
            dateFormatted = todayDate,
            pickupAddress = item.pickupAddress.ifBlank { "Embarque" },
            dropoffAddress = item.dropoffAddress.ifBlank { "Destino" },
            pickupLat = pCoords?.first ?: 0.0,
            pickupLng = pCoords?.second ?: 0.0,
            dropoffLat = dCoords?.first ?: 0.0,
            dropoffLng = dCoords?.second ?: 0.0,
            priceText = item.priceText,
            ratingText = item.ratingText.ifBlank { "★ Favorito" }
        )
        repository.addFavorite(fav)
        loadConfigIntoUi()
        validateInterZoneDistanceOrWarn()
        Toast.makeText(
            this@saveHistoryItemAsFavorite,
            this@saveHistoryItemAsFavorite.getString(R.string.painel_salvo_nos_passageiros_fixos, item.timeFormatted),
            Toast.LENGTH_SHORT
        ).show()
        maybePromptNotificationsForFavorite()
    }
}

internal suspend fun MainActivity.geocodeQuick(query: String): Pair<Double, Double>? = withContext(Dispatchers.IO) {
    if (!Geocoder.isPresent()) return@withContext null
    try {
        val geocoder = Geocoder(this@geocodeQuick, PT_BR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                suspendCancellableCoroutine<Pair<Double, Double>?> { cont ->
                    try {
                        geocoder.getFromLocationName(query, 1, object : Geocoder.GeocodeListener {
                            override fun onGeocode(list: MutableList<Address>) {
                                val first: Address? = list.firstOrNull()
                                if (cont.isActive) {
                                    cont.resume(first?.let { it.latitude to it.longitude })
                                }
                            }

                            override fun onError(errorMessage: String?) {
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val first = geocoder.getFromLocationName(query, 1)?.firstOrNull()
            first?.let { it.latitude to it.longitude }
        }
    } catch (_: Exception) {
        null
    }
}
