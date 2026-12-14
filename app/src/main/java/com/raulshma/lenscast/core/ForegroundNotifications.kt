package com.raulshma.lenscast.core

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.raulshma.lenscast.R

/**
 * The one foreground-notification registry: the notification IDs for every
 * foreground producer (the runtime service's server/streaming modes,
 * recording, interval capture, update) plus the shared notification
 * scaffolding - channel creation, the standard builder, the camera and
 * connected-device promotion variants (Service.startForeground and
 * WorkManager's ForegroundInfo), and the localized body-line decisions. The IDs
 * live here so two producers can never claim the same slot (streaming and
 * interval capture previously both used 1002 and replaced each other's
 * notification when they ran concurrently).
 */
object ForegroundNotifications {

    // One distinct notification slot per foreground producer. 1002 belongs to
    // the runtime service, whose server-only and streaming modes share it so a
    // mode handoff updates one notification instead of racing two.
    const val RECORDING_NOTIFICATION_ID = 1001
    const val RUNTIME_NOTIFICATION_ID = 1002
    const val UPDATE_NOTIFICATION_ID = 1003
    const val INTERVAL_CAPTURE_NOTIFICATION_ID = 1004

    /**
     * The locked-mount camera wake ([com.raulshma.lenscast.core.LockBypassController]):
     * a transient full-screen-intent notification, not a foreground slot —
     * the ID is registered here so a producer can never collide with the
     * foreground producers above.
     */
    const val LOCK_BYPASS_NOTIFICATION_ID = 1005
    const val LOCK_BYPASS_CHANNEL_ID = "lock_bypass_channel"

    /**
     * The post-death camera bring-up prompt
     * ([com.raulshma.lenscast.core.FsiResumeController]): another transient
     * high-priority notification (full-screen when the FSI permission is
     * held, heads-up + content tap otherwise), registered here like the lock
     * bypass slot so it can never claim a foreground producer's ID.
     */
    const val FSI_RESUME_NOTIFICATION_ID = 1006
    const val FSI_RESUME_CHANNEL_ID = "fsi_resume_channel"

    /**
     * Detection-alert notifications live above every foreground slot and are
     * sub-numbered per event type (motion/sound/tamper), so a burst of one
     * kind replaces itself and never collides with a producer slot.
     */
    const val DETECTION_NOTIFICATION_BASE = 2000
    const val DETECTION_MOTION_NOTIFICATION_ID = DETECTION_NOTIFICATION_BASE + 1
    const val DETECTION_SOUND_NOTIFICATION_ID = DETECTION_NOTIFICATION_BASE + 2
    const val DETECTION_TAMPER_NOTIFICATION_ID = DETECTION_NOTIFICATION_BASE + 3
    const val DETECTION_TEST_NOTIFICATION_ID = DETECTION_NOTIFICATION_BASE + 4

    fun createChannel(
        context: Context,
        channelId: String,
        channelName: String,
        importance: Int = NotificationManager.IMPORTANCE_LOW,
        description: String? = null,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, channelName, importance)
            description?.let { channel.description = it }
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    fun build(
        context: Context,
        channelId: String,
        title: String,
        message: String,
        ongoing: Boolean = false,
    ): Notification {
        val pendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, com.raulshma.lenscast.MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        )

        return NotificationCompat.Builder(context, channelId)
            .setContentTitle(title)
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(ongoing)
            .setContentIntent(pendingIntent)
            .build()
    }

    /**
     * The streaming notification's body line, resolved from resources: names
     * the stream URL when one was given, falls back to the generic feed line
     * otherwise, and each variant gains the audio clause when the microphone
     * is live.
     */
    fun streamingMessage(context: Context, url: String?, includeAudio: Boolean): String =
        if (!url.isNullOrEmpty()) {
            context.getString(
                if (includeAudio) R.string.notif_streaming_to_audio else R.string.notif_streaming_to,
                url,
            )
        } else {
            context.getString(
                if (includeAudio) R.string.notif_streaming_generic_audio else R.string.notif_streaming_generic,
            )
        }

    /**
     * The surveillance notification's body line: armed detection holds the
     * camera with no live output, so the line names the server's address (the
     * same URL the stream and server variants carry) and gains the audio
     * clause when the microphone is live.
     */
    fun surveillanceMessage(context: Context, url: String?, includeAudio: Boolean): String =
        if (!url.isNullOrEmpty()) {
            context.getString(
                if (includeAudio) R.string.notif_monitoring_at_audio else R.string.notif_monitoring_at,
                url,
            )
        } else {
            context.getString(
                if (includeAudio) R.string.notif_monitoring_generic_audio else R.string.notif_monitoring_generic,
            )
        }

    /**
     * The server-only notification's body line. It names the same stream URL
     * the stream notification would use, so one URL is the service's public
     * address in both modes.
     */
    fun serverMessage(context: Context, url: String?): String =
        if (!url.isNullOrEmpty()) context.getString(R.string.notif_server_at, url)
        else context.getString(R.string.notif_server_generic)

    /**
     * The interval-capture progress line: which photo of the series is being
     * taken this tick ([completedCaptures] is the count already done, the
     * notification shows the one in flight). Without a known total it stays
     * generic.
     */
    fun intervalCaptureMessage(context: Context, completedCaptures: Int, totalCaptures: Int): String =
        if (totalCaptures > 0) {
            context.getString(R.string.notif_interval_capture_of, completedCaptures + 1, totalCaptures)
        } else {
            context.getString(R.string.notif_interval_capture_generic)
        }

    /**
     * Promote to foreground with the CAMERA type, plus MICROPHONE when the
     * service captures audio (API 30+; typed startForeground needs API 29+).
     */
    fun startCameraForeground(
        service: Service,
        notificationId: Int,
        notification: Notification,
        includeAudio: Boolean,
    ) = startTypedForeground(
        service = service,
        notificationId = notificationId,
        notification = notification,
        includeAudio = includeAudio,
        baseType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
    )

    /**
     * Promote the runtime service's server-only mode. CONNECTED_DEVICE covers
     * the local HTTP/RTSP server's network interactions with external clients
     * and has no while-in-use prerequisite; MICROPHONE is added only when the
     * sound-detection hold is actually capturing (the permission gate keeps a
     * stale extra from turning into a startForeground SecurityException).
     *
     * The manifest declares `camera|microphone|connectedDevice`; the app
     * already holds CHANGE_WIFI_MULTICAST_STATE, one of the platform's
     * connected-device prerequisites.
     */
    fun startConnectedDeviceForeground(
        service: Service,
        notificationId: Int,
        notification: Notification,
        includeAudio: Boolean,
    ) = startTypedForeground(
        service = service,
        notificationId = notificationId,
        notification = notification,
        includeAudio = includeAudio,
        baseType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
    )

    /**
     * The shared typed startForeground: [baseType] plus MICROPHONE when this
     * process may actually capture audio. The permission gate keeps a stale
     * `includeAudio` from turning into a startForeground SecurityException.
     */
    private fun startTypedForeground(
        service: Service,
        notificationId: Int,
        notification: Notification,
        includeAudio: Boolean,
        baseType: Int,
    ) {
        val microphoneAllowed = includeAudio && canUseMicrophone(service)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var serviceTypes = baseType
            if (microphoneAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                serviceTypes = serviceTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            service.startForeground(notificationId, notification, serviceTypes)
        } else {
            service.startForeground(notificationId, notification)
        }
    }

    private fun canUseMicrophone(service: Service): Boolean =
        ContextCompat.checkSelfPermission(service, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * The WorkManager twin of [startCameraForeground]: a camera-typed
     * [ForegroundInfo] for Worker.setForeground on Q+, plain on older APIs.
     * Workers here never capture audio, so no microphone type.
     */
    fun buildCameraForegroundInfo(
        notificationId: Int,
        notification: Notification,
    ): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
}
