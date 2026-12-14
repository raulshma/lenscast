package com.raulshma.lenscast.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.raulshma.lenscast.R
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.ServerBindPolicy

/**
 * The bind-address row shared by the web and RTSP sections (issue #44): the
 * preset chips ("all" / "loopback" / a custom IP literal) over the one
 * persisted string setting, with the grammar owned by [ServerBindPolicy].
 *
 * The mode derives from [setting]'s canonical form, so a stored custom
 * literal opens on Custom with its text in the field. Selecting Custom
 * seeds the field with the current literal when there is one, else
 * [seedSuggestion] (this phone's primary LAN address on the local backend;
 * null remotely, where this phone's addresses would be the wrong device's
 * — the loopback placeholder applies). The custom text commits on Done or
 * blur and only when it parses as a literal: an invalid draft saves
 * nothing and explains itself instead of folding to "all" silently.
 *
 * Non-default binds carry their consequence in plain sight: the
 * reachability warning, the remote-backend warning (narrowing a paired
 * device's bind can disconnect this app from it mid-edit — editable, but
 * never silently), and [error] — the manager's live start-failure detail,
 * shown only on the local backend whose listener it describes.
 */
@Composable
internal fun BindAddressSetting(
    title: String,
    setting: String,
    onSetting: (String) -> Unit,
    enabled: Boolean = true,
    seedSuggestion: String? = null,
    error: String? = null,
    isRemote: Boolean = false,
) {
    val canonical = ServerBindPolicy.canonicalSetting(setting)
    val mode = when (canonical) {
        StreamDefaults.BIND_ALL -> "all"
        StreamDefaults.BIND_LOOPBACK -> "loopback"
        else -> "custom"
    }
    val seed = seedSuggestion ?: ServerBindPolicy.LOOPBACK_HOST
    val literalText = if (ServerBindPolicy.isCustomLiteral(setting)) canonical else seed

    // The draft re-seeds whenever the persisted setting moves under it
    // (a remote edit, a reset) — remember keyed on the setting itself.
    var draft by remember(setting) { mutableStateOf(literalText) }
    var hadFocus by remember(setting) { mutableStateOf(false) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val commit = {
        if (ServerBindPolicy.isCustomLiteral(draft)) {
            onSetting(ServerBindPolicy.canonicalSetting(draft))
        }
    }
    val draftInvalid = draft.isNotBlank() && !ServerBindPolicy.isCustomLiteral(draft)

    Column(modifier = Modifier.fillMaxWidth()) {
        DropdownSetting(
            title = title,
            options = listOf("all", "loopback", "custom"),
            selected = mode,
            onSelect = { option ->
                when (option) {
                    "all" -> onSetting(StreamDefaults.BIND_ALL)
                    "loopback" -> onSetting(StreamDefaults.BIND_LOOPBACK)
                    "custom" -> if (!ServerBindPolicy.isCustomLiteral(setting)) onSetting(seed)
                }
            },
            enabled = enabled,
        )
        if (mode == "custom") {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text(stringResource(R.string.settings_bind_custom_address)) },
                placeholder = { Text(seed) },
                isError = draftInvalid,
                supportingText = {
                    Text(
                        stringResource(
                            if (draftInvalid) R.string.settings_bind_address_invalid
                            else R.string.settings_bind_custom_hint,
                        ),
                    )
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        commit()
                        keyboardController?.hide()
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { state ->
                        if (state.isFocused) {
                            hadFocus = true
                        } else if (hadFocus) {
                            hadFocus = false
                            commit()
                        }
                    },
                singleLine = true,
                enabled = enabled,
            )
        }
        if (mode != "all") {
            Text(
                text = stringResource(R.string.settings_bind_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (isRemote && mode != "all") {
            Text(
                text = stringResource(R.string.settings_bind_warning_remote),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (error != null) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
