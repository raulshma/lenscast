package com.raulshma.lenscast.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

/**
 * Typed port entry alongside a slider's range — a phone slider cannot
 * express 8080/8554 precisely. The draft lives here (seeded from [port],
 * folded back by [PortDraftPolicy.shouldSyncExternal] whenever the
 * external value changes under it), survives out-of-range prefixes while
 * typing, and live-applies every valid value via [onPort]. The bounds are
 * the caller's [range] (the `StreamDefaults` port pair); [invalidRes] is
 * the range-error string, formatted with the range's first/last ports.
 */
@Composable
fun PortTextField(
    port: Int,
    range: IntRange,
    onPort: (Int) -> Unit,
    @StringRes labelRes: Int,
    @StringRes invalidRes: Int,
    enabled: Boolean = true,
) {
    var portText by remember { mutableStateOf(port.toString()) }
    LaunchedEffect(port) {
        if (PortDraftPolicy.shouldSyncExternal(portText, port)) {
            portText = port.toString()
        }
    }
    val verdict = PortDraftPolicy.evaluate(portText, range)
    OutlinedTextField(
        value = portText,
        onValueChange = { text ->
            if (PortDraftPolicy.isAcceptedInput(text)) {
                portText = text
                PortDraftPolicy.evaluate(text, range).applicablePort?.let(onPort)
            }
        },
        label = { Text(stringResource(labelRes)) },
        isError = verdict.showsError,
        supportingText = {
            if (verdict.showsError) {
                Text(stringResource(invalidRes, range.first, range.last))
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = enabled,
    )
}
