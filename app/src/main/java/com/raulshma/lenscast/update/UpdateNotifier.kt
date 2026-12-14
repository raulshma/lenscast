package com.raulshma.lenscast.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.raulshma.lenscast.MainActivity
import com.raulshma.lenscast.R
import com.raulshma.lenscast.core.ForegroundNotifications
import com.raulshma.lenscast.navigation.Routes

class UpdateNotifier(private val context: Context) {

    companion object {
        private const val CHANNEL_ID = "update_channel"

        /**
         * The deep-link destination extra; its value is a [Routes] string
         * (the one route vocabulary) and MainActivity re-emits it verbatim
         * as a navigation event — changing the value is a wire break.
         */
        const val EXTRA_NAVIGATE_TO = "navigate_to"
    }

    private val notificationManager = context.getSystemService(NotificationManager::class.java)

    fun showUpdateAvailable(version: String) {
        createChannel()
        val pendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                putExtra(EXTRA_NAVIGATE_TO, Routes.APP_SETTINGS)
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.notif_update_title))
            .setContentText(context.getString(R.string.notif_update_body, version))
            .setSmallIcon(android.R.drawable.ic_menu_upload)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(ForegroundNotifications.UPDATE_NOTIFICATION_ID, notification)
    }

    fun cancel() {
        notificationManager.cancel(ForegroundNotifications.UPDATE_NOTIFICATION_ID)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notif_channel_app_updates),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.notif_channel_app_updates_desc)
        }
        notificationManager.createNotificationChannel(channel)
    }
}
