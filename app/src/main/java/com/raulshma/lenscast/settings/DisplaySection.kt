package com.raulshma.lenscast.settings

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.raulshma.lenscast.R

/**
 * The Display section shared by the camera settings screen and the app
 * settings screen — the preview-visibility toggle both rendered as verbatim
 * copies. One home for the section; both screens bind their toggles with
 * [rememberSetting] handles and pass them straight in, so the section
 * reads/writes the handle and carries no value/callback pair of its own.
 * The dynamic-color row is null-gated: it is an app-appearance setting, so
 * only the app screen passes it, and it is Android 12+-gated to match the
 * theme (below S the dynamic scheme never applies, so the switch would be
 * dead).
 */
@Composable
fun DisplaySettingsSection(
    showPreview: SettingHandle<Boolean>,
    dynamicTheming: SettingHandle<Boolean>? = null,
    previewDescription: String? = null,
) {
    SettingsSection(title = stringResource(R.string.settings_section_display)) {
        SwitchSetting(
            title = stringResource(R.string.settings_show_preview),
            description = previewDescription,
            checked = showPreview.value,
            onCheckedChange = showPreview::set,
        )
        if (dynamicTheming != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SwitchSetting(
                title = stringResource(R.string.settings_dynamic_color),
                description = stringResource(R.string.settings_dynamic_color_description),
                checked = dynamicTheming.value,
                onCheckedChange = dynamicTheming::set,
            )
        }
    }
}
