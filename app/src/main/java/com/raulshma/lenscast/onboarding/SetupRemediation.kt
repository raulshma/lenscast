package com.raulshma.lenscast.onboarding

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log

/**
 * The Settings exits a denial leaves behind: the app's own details page
 * (every runtime grant) and the app's notification page (the switch no
 * runtime dialog reaches). The builders are pure so the targets can be
 * pinned; the launchers swallow the rare platform that ships neither
 * activity — the checklist's rows stay the way back in either case.
 */
object SetupRemediation {

    private const val TAG = "SetupRemediation"

    /** The app's details page in system Settings, where runtime grants are toggled. */
    fun appSettingsIntent(packageName: String): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))

    /** The app's notification page where one exists (API 26+), the details page below it. */
    fun notificationSettingsIntent(packageName: String): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        } else {
            appSettingsIntent(packageName)
        }

    fun openAppSettings(context: Context) {
        launch(context, appSettingsIntent(context.packageName))
    }

    fun openNotificationSettings(context: Context) {
        launch(context, notificationSettingsIntent(context.packageName))
    }

    private fun launch(context: Context, intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No settings activity for ${intent.action}", e)
        }
    }
}
