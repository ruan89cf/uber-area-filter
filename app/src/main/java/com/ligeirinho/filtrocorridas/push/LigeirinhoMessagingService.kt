package com.ligeirinho.filtrocorridas.push

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.ui.MainActivity

/**
 * Servico receptor de Firebase Cloud Messaging (FCM) para avisos oficiais e novidades.
 * Funciona identicamente nos flavors `play` e `sideload`, respeitando permissao POST_NOTIFICATIONS (Android 13+).
 */
class LigeirinhoMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        PushRegistrar.onNewToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val parsed = PushConfig.parsePushPayload(
            data = message.data,
            notifTitle = message.notification?.title,
            notifBody = message.notification?.body
        ) ?: return

        PushRegistrar.ensureNotificationChannel(applicationContext)

        if (!canPostNotifications()) return

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(PushConfig.EXTRA_PUSH_ACTION, parsed.action)
            putExtra(PushConfig.EXTRA_PUSH_ID, parsed.pushId)
        }

        val notifId = PushConfig.notificationId(parsed.pushId)
        val pendingIntent = PendingIntent.getActivity(
            this,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, PushConfig.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_ligeirinho)
            .setColor(ContextCompat.getColor(this, R.color.fi_primary))
            .setContentTitle(parsed.title)
            .setContentText(parsed.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(parsed.body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(notifId, notification)
        }.onFailure { e ->
            Log.e(TAG, "Erro ao exibir notificacao push", e)
        }
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return true
    }

    companion object {
        private const val TAG = "LigeirinhoPush"
    }
}
