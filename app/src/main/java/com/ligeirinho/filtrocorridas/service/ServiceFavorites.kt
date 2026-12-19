package com.ligeirinho.filtrocorridas.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Address
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.ligeirinho.filtrocorridas.engine.Decision
import com.ligeirinho.filtrocorridas.model.FavoriteRideItem
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.RideHistoryItem
import com.ligeirinho.filtrocorridas.ui.FavoritesActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import com.ligeirinho.filtrocorridas.util.PT_BR
import com.ligeirinho.filtrocorridas.util.suspendRunCatching
import com.ligeirinho.filtrocorridas.util.AppLog
import com.ligeirinho.filtrocorridas.util.logFailure
import androidx.core.net.toUri
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService.Companion.TAG
import com.ligeirinho.filtrocorridas.service.UberAccessibilityService.Companion.FAV_CHANNEL_ID

// Parte do UberAccessibilityService (funcoes de extensao: mesmo comportamento, so em outro arquivo).

internal suspend fun UberAccessibilityService.saveCandidateToFavorites(candidate: RideHistoryItem?, passengerName: String?) {
    val now = Date()
    val nowTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
    val dayAndDate = SimpleDateFormat("EEE, dd/MM/yyyy", PT_BR).format(now)
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(PT_BR) else it.toString() }

    val pickupAddr = candidate?.pickupAddress?.ifBlank { "Embarque registrado às $nowTime" }
        ?: "Embarque registrado às $nowTime"
    val dropoffAddr = candidate?.dropoffAddress?.ifBlank { "Destino registrado" }
        ?: "Destino registrado"

    val cfgNow = configRepository.load()
    val pCoords = favoritePoint(pickupAddr, cfgNow)
    val dCoords = favoritePoint(dropoffAddr, cfgNow)

    val fav = FavoriteRideItem(
        id = System.currentTimeMillis(),
        passengerName = passengerName?.trim().orEmpty(),
        rideTimeFormatted = candidate?.timeFormatted?.ifBlank { nowTime } ?: nowTime,
        dateFormatted = dayAndDate,
        pickupAddress = pickupAddr,
        dropoffAddress = dropoffAddr,
        // Sem ponto achado = sem pino (antes ia um ponto fixo em Olaria, que parecia endereco errado)
        pickupLat = pCoords?.first ?: 0.0,
        pickupLng = pCoords?.second ?: 0.0,
        dropoffLat = dCoords?.first ?: 0.0,
        dropoffLng = dCoords?.second ?: 0.0,
        priceText = candidate?.priceText ?: "",
        ratingText = candidate?.ratingText ?: "★ 5,00"
    )
    configRepository.addFavorite(fav)
    if (!com.ligeirinho.filtrocorridas.setup.SetupChecks.notificationsOk(this)) {
        com.ligeirinho.filtrocorridas.setup.SetupChecks.markFavoriteNotifPrompt(this)
    }
    val who = if (fav.passengerName.isNotEmpty()) "${fav.passengerName} " else ""
    log("❤️ Corrida ${who}salva nos Favoritos (${fav.rideTimeFormatted} - ${fav.pickupAddress})")
}

internal fun UberAccessibilityService.checkUpcomingFavoriteAlerts() {
    val favorites = configRepository.getFavorites()
    if (favorites.isEmpty()) return

    val cal = Calendar.getInstance()
    val nowMinutesOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)

    for (fav in favorites) {
        val parts = fav.rideTimeFormatted.trim().split(":")
        if (parts.size != 2) continue
        val h = parts[0].toIntOrNull() ?: continue
        val m = parts[1].toIntOrNull() ?: continue
        val favMinutesOfDay = h * 60 + m

        val diff = (favMinutesOfDay - nowMinutesOfDay + 1440) % 1440
        val bucket = when (diff) {
            in 28..31 -> 30
            in 18..21 -> 20
            in 8..11 -> 10
            else -> null
        } ?: continue

        val alertKey = "$todayKey|${fav.id}|$bucket"
        if (sentFavoriteAlerts.contains(alertKey)) continue
        sentFavoriteAlerts.add(alertKey)

        sendFavoriteUpcomingNotification(fav, diff, bucket)
    }
}

internal fun UberAccessibilityService.sendFavoriteUpcomingNotification(fav: FavoriteRideItem, exactMinutesLeft: Int, bucket: Int) {
    val passengerLabel = fav.passengerName.ifBlank { "Passageiro Favorito" }
    val title = "⏰ Alerta de Favorito: faltam ~$exactMinutesLeft min (${fav.rideTimeFormatted})!"
    val body = "👤 $passengerLabel pediu corrida às ${fav.rideTimeFormatted}.\n🟢 Embarque: ${fav.pickupAddress}\n🏁 Destino: ${fav.dropoffAddress}"

    log("⏰ Alerta de Favorito ($bucket min): $passengerLabel às ${fav.rideTimeFormatted} em ${fav.pickupAddress}")

    overlayManager.showRideStatus(
        decision = Decision.INSIDE_AREA,
        headline = "⏰ FAVORITO EM ~$exactMinutesLeft MIN (${fav.rideTimeFormatted})",
        metricsLine = "👤 $passengerLabel • Posicione-se no embarque!",
        detailLine = "🟢 ${fav.pickupAddress.take(42)}",
        autoHideMs = 8000L
    )

    try {
        val openFavIntent = Intent(this, FavoritesActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            fav.id.toInt(),
            openFavIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val query = Uri.encode(com.ligeirinho.filtrocorridas.engine.FavoriteAddress.mapsQuery(fav.pickupAddress))
        val navIntent = Intent(Intent.ACTION_VIEW, "google.navigation:q=$query".toUri()).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val navPendingIntent = PendingIntent.getActivity(
            this,
            (fav.id + 1000).toInt(),
            navIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, FAV_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle(title)
            .setContentText("🟢 Embarque: ${fav.pickupAddress}")
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(android.R.drawable.ic_menu_directions, "📍 Ir p/ Embarque", navPendingIntent)
            .addAction(android.R.drawable.ic_menu_mapmode, "🗺️ Ver no Mapa", contentPendingIntent)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify((fav.id % 100000).toInt() + bucket, notification)
    } catch (e: Exception) {
        Log.e(TAG, "Erro ao enviar notificacao de favorito", e)
    }
}

internal fun UberAccessibilityService.ensureNotificationChannel() {
    val channel = NotificationChannel(
        FAV_CHANNEL_ID,
        "Alertas de Passageiros Favoritos (30/20/10 min)",
        NotificationManager.IMPORTANCE_HIGH
    ).apply {
        description = "Avisa 30, 20 e 10 minutos antes do horário de corridas favoritas para você se posicionar"
    }
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    nm.createNotificationChannel(channel)
}

/** Ponto do favorito: numero exato do IBGE (servidor) > mapa do celular > Geocoder com o texto limpo. */
internal suspend fun UberAccessibilityService.favoritePoint(address: String, cfg: FilterConfig): Pair<Double, Double>? {
    if (com.ligeirinho.filtrocorridas.engine.FavoriteAddress.isPlaceholder(address)) return null
    return suspendRunCatching { evaluator.favoritePointOf(address, cfg) }
        .logFailure("motor:favorito", "Achar o ponto do favorito").getOrNull()
        ?: geocodeForFavorite(com.ligeirinho.filtrocorridas.engine.FavoriteAddress.mapsQuery(address))
}

internal suspend fun UberAccessibilityService.geocodeForFavorite(query: String): Pair<Double, Double>? = withContext(Dispatchers.IO) {
    if (!Geocoder.isPresent()) return@withContext null
    try {
        val geocoder = Geocoder(applicationContext, PT_BR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                suspendCancellableCoroutine<Pair<Double, Double>?> { cont ->
                    geocoder.getFromLocationName(query, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(list: MutableList<Address>) {
                            val first: Address? = list.firstOrNull()
                            if (cont.isActive) cont.resume(first?.let { it.latitude to it.longitude })
                        }

                        override fun onError(errorMessage: String?) {
                            if (cont.isActive) cont.resume(null)
                        }
                    })
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val first = geocoder.getFromLocationName(query, 1)?.firstOrNull()
            first?.let { it.latitude to it.longitude }
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLog.failure("geocoder", "Mapa do celular (Geocoder) não respondeu", e, everyMs = 10 * 60_000L)
        null
    }
}
