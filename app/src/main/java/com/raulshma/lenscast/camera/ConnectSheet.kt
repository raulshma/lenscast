package com.raulshma.lenscast.camera

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.raulshma.lenscast.R
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.StreamingManager

/**
 * T2 connect sheet: every URL a viewer can type, scan, or paste —
 * MJPEG for max-compat browsers, HLS for muxed A/V + iOS, the muxed TS
 * stream for one-URL HTTP(S) A/V, RTSP for VLC/OBS/NVR.
 * QR renders the HTTP URL for one-scan onboarding.
 */
@Composable
fun ConnectSheet(
    info: StreamingManager.ConnectInfo,
    currentPort: Int = StreamDefaults.WEB_PORT,
    onCopyHttp: () -> Unit,
    onCopyHls: () -> Unit,
    onCopyRtsp: () -> Unit,
    onCopyTs: () -> Unit,
    tlsFingerprint: String? = null,
    modifier: Modifier = Modifier,
) {
    val qr = androidx.compose.runtime.remember(info.httpUrl, tlsFingerprint) {
        // TLS payloads carry the fingerprint in the URL fragment so a scanning
        // device receives the trust anchor alongside the address — compare it
        // against the browser's certificate exception to rule out a MITM.
        val base = info.httpUrl.ifBlank { info.rtspUrl }
        val payload = if (base.startsWith("https://") && !tlsFingerprint.isNullOrBlank()) {
            "$base#fp=$tlsFingerprint"
        } else {
            base
        }
        QrCode.render(payload)
    }
    Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.camera_connect_title), style = MaterialTheme.typography.titleMedium)
        if (qr != null) {
            androidx.compose.foundation.Image(
                bitmap = qr.asImageBitmap(),
                contentDescription = stringResource(R.string.camera_qr_code_cd, info.httpUrl),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            )
        }
        ConnectRow(
            label = stringResource(R.string.camera_connect_browser_mjpeg),
            url = info.httpUrl,
            clients = info.mjpegClients,
            onCopy = onCopyHttp,
        )
        ConnectRow(
            label = stringResource(R.string.camera_connect_browser_hls),
            url = info.hlsUrl,
            clients = info.hlsClients,
            onCopy = onCopyHls,
        )
        ConnectRow(
            label = stringResource(R.string.camera_connect_vlc_obs),
            url = info.rtspUrl,
            clients = info.rtspClients,
            onCopy = onCopyRtsp,
        )
        ConnectRow(
            label = stringResource(R.string.camera_connect_muxed_ts),
            url = info.tsUrl,
            clients = info.tsClients,
            onCopy = onCopyTs,
        )
        // Remaining lanes (issue #38): preview rungs and push outputs carry
        // counts only here — their endpoints are negotiated, not pasted.
        CountRow(
            label = stringResource(R.string.camera_connect_browser_whep),
            clients = info.whepClients,
        )
        CountRow(
            label = stringResource(R.string.camera_connect_browser_h264),
            clients = info.wsVideoClients,
        )
        CountRow(
            label = stringResource(R.string.settings_section_rtmp),
            clients = info.rtmpClients,
            watching = false,
        )
        CountRow(
            label = stringResource(R.string.settings_section_whip),
            clients = info.whipClients,
            watching = false,
        )
        CountRow(
            label = stringResource(R.string.settings_section_srt),
            clients = info.srtClients,
            watching = false,
        )
        // HTTPS trust toe-print: the viewer compares this digest against the
        // browser's certificate exception to rule out a man-in-the-middle.
        if (info.httpUrl.startsWith("https://") && !tlsFingerprint.isNullOrBlank()) {
            Text(
                stringResource(R.string.camera_connect_cert_fingerprint, tlsFingerprint),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        // adb forward tunnels a host port to the device's server, so the
        // computer's browser can reach the camera over USB (reverse would
        // point the wrong way: device → host).
        Text(
            stringResource(
                R.string.camera_connect_usb_instructions,
                currentPort,
                StreamDefaults.MAX_HTTP_CLIENTS,
            ),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ConnectRow(label: String, url: String, clients: Int?, onCopy: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            if (clients != null) {
                Text(
                    pluralStringResource(R.plurals.camera_viewers_watching, clients, clients),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Text(url, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = onCopy) { Text(stringResource(R.string.camera_copy)) }
    }
}

/** A count-only lane row (issue #38): label left, count right, no URL. Push
 *  lanes show the bare number (the device is the client there); preview
 *  lanes show the watching plural. */
@Composable
private fun CountRow(label: String, clients: Int, watching: Boolean = true) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(
            if (watching) {
                pluralStringResource(R.plurals.camera_viewers_watching, clients, clients)
            } else {
                clients.toString()
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
