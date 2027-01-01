# NVR & Smart-Home Integration

To a consumer, LensCast is a standard network camera: an HTTP server
(dashboard, M-JPEG, snapshot, HLS), an RTSP server (H.264 or H.265 video,
AAC audio), and an optional ONVIF Profile S device service. This page
collects tested recipes for pointing other systems at it.

## Endpoints (defaults)

Defaults from `core/StreamDefaults.kt`; the web and RTSP ports are
configurable (1024–65535). See [remote access](remote-access.md) for
tunneling these URLs outside your LAN.

| Endpoint | Default URL |
|---|---|
| Snapshot (JPEG frame) | `http://PHONE_IP:8080/snapshot` |
| M-JPEG stream | `http://PHONE_IP:8080/stream` |
| HLS playlist | `http://PHONE_IP:8080/hls/playlist.m3u8` |
| RTSP (H.264/H.265 + AAC) | `rtsp://PHONE_IP:8554/stream` |
| ONVIF device service | `http://PHONE_IP:8080/onvif/device_service` |
| WS-Discovery | UDP `239.255.255.250:3702` (Probe/ProbeMatch) |

The HLS playlist (and the dashboard's WebCodecs video) is produced by the
shared encoded H.264/AAC pipeline, not the M-JPEG pump: it is available
while the RTSP output is streaming or an HLS/WebSocket video client has
kept that pipeline recently active — no M-JPEG consumer needs to be
connected. HLS and WebCodecs are H.264-only: with the RTSP codec set to
H.265 those two sinks go dark until the codec returns to H.264 (the RTSP
stream itself keeps flowing).

## Start RTSP

Open **App Settings → RTSP Stream** or the web console’s RTSP card.
Turn on **Allow RTSP streaming**. If the status reads **Enabled, stopped**,
press **Start RTSP**. Once it reads **Listening**, use the displayed URL.
Stopping the listener leaves your settings in place.

**Video** sets resolution and the main encoder’s bitrate even when web
streaming is off. Auto selects 2 Mbps through 1080p, 4 Mbps at 1440p
and 8 Mbps at 2160p. Use a manual target to limit bandwidth. The adaptive
encoder may lower it further. JPEG quality affects the JPEG stream.

On a PoE tablet, Ethernet counts as a LAN connection. Restricted backups
require a Wi-Fi or Ethernet default route. A connected Ethernet adapter
alone does not allow uploads over a cellular default route.

## Home Assistant (generic camera)

```yaml
camera:
  - platform: generic
    name: LensCast
    still_image_url: http://PHONE_IP:8080/snapshot
    stream_source: rtsp://PHONE_IP:8554/stream
    rtsp_transport: tcp
    # required only when stream auth is enabled:
    username: youruser
    password: yourpassword
    # required only when the HTTPS toggle is on:
    verify_ssl: false
```

Notes:

- `rtsp_transport: tcp` matters: the RTSP server negotiates RTP/AVP/TCP
  (interleaved) only — a UDP SETUP is rejected with 461 Unsupported Transport.
- RTSP authentication advertises Basic by default when stream auth is enabled
  (Digest is accepted either way). Turn **RTSP Basic Auth Compatibility** off
  to advertise Digest (MD5, qop=auth) instead — e.g. on plaintext `rtsp://`
  links where the password shouldn't ride in base64.
- The HTTP side (including `/snapshot`) also accepts HTTP Basic against the
  stream-auth credentials. The media routes (`/stream`, `/audio`,
  `/snapshot`, `/hls/*`) answer unauthenticated requests with a
  `WWW-Authenticate: Basic` challenge, so both preemptive clients (curl `-u`,
  Home Assistant's `still_image_url` with `http://user:pass@PHONE_IP:8080/…`
  URLs) and challenge-driven clients (ffmpeg, Agent DVR, tinyCam) authenticate
  with URL credentials. The `/api/*` surface itself stays session-cookie /
  API-token only — use the token below for programmatic reads and writes:

  ```bash
  curl -H "Authorization: Bearer YOUR_TOKEN" http://PHONE_IP:8080/snapshot -o snap.jpg
  curl -u youruser:yourpassword http://PHONE_IP:8080/snapshot -o snap.jpg
  ```

## Home Assistant (ONVIF)

LensCast ships an ONVIF Profile S device service, so Home Assistant can
discover and set it up without any YAML. Enable the **ONVIF (Profile S)**
toggle in the dashboard's settings panel (off by default; `onvifEnabled`),
then in Home Assistant run **Settings → Devices & Services → Add
Integration → ONVIF** — the device is found automatically via WS-Discovery
(LensCast answers Probe datagrams on UDP 239.255.255.250:3702), or you can
enter the IP manually. The integration only needs the host; it picks up the
stream URI (`rtsp://PHONE_IP:8554/stream`) and the snapshot URI
(`http://PHONE_IP:8080/snapshot`) from `GetStreamUri` / `GetSnapshotUri`.

Notes:

- The SOAP endpoint lives on the web port at
  `http://PHONE_IP:8080/onvif/device_service` and answers the standard
  device/media queries: `GetSystemDateAndTime`, `GetCapabilities`,
  `GetServices`, `GetDeviceInformation`, `GetVideoSources`, `GetProfiles`,
  `GetStreamUri`, and `GetSnapshotUri` (unknown operations get an
  `ActionNotSupported` fault). While the toggle is off, the endpoint answers
  a fault instead — nothing is advertised.
- The endpoint is **unauthenticated by design**: ONVIF clients cannot hold
  the web session cookie, so gating it would disable ONVIF entirely. It
  answers only static device metadata plus the two URIs — the RTSP stream
  itself keeps its own Digest/Basic auth, and the snapshot route stays
  behind the web gate. `GetDeviceInformation` reports the manufacturer,
  model, firmware, and a serial number derived from the device's Android ID;
  none of this leaves the LAN except through the toggle above. Run it on a
  trusted LAN segment.
- Profiles advertise the RTSP video configuration — codec, resolution,
  bitrate, fps — so H.264 (the default) is what every ONVIF consumer
  expects, and the profile flips to an H.265 encoding when the setting does.
  Switching `rtspVideoCodec` to H.265
  changes the wire codec of the same URI — useful when the NVR or the
  network prefers HEVC (lower bitrate at the same resolution, and the only
  way to carry 1080p comfortably on constrained links), but only point an
  H.265-capable consumer at it: VLC/ffmpeg handle it, older clients may
  not. LensCast's own HLS/WebCodecs paths stay H.264-only either way.
- With the HTTPS toggle on, every web-port URL ONVIF advertises (the device
  service XAddrs and the snapshot URI) uses `https://` to match.

## API token (programmatic writes)

When stream auth is enabled, the API token (Bearer / `X-Api-Token` header)
authorizes read-only GET and HEAD requests on the protected routes except
`/api/auth/*` and the browser push subscription list — and POSTs on an
explicit allow-list, so scripts can drive the camera without holding a
session cookie:

```bash
TOKEN="Authorization: Bearer YOUR_TOKEN"

# Stream lifecycle
curl -X POST -H "$TOKEN" http://PHONE_IP:8080/api/stream/rtsp/start
curl -X POST -H "$TOKEN" http://PHONE_IP:8080/api/stream/stop

# Photo capture
curl -X POST -H "$TOKEN" http://PHONE_IP:8080/api/capture

# Recording lifecycle
curl -X POST -H "$TOKEN" -H "Content-Type: application/json" \
  -d '{"durationSeconds":30,"repeatIntervalSeconds":0,"quality":"HIGH","includeAudio":true}' \
  http://PHONE_IP:8080/api/recording/start
curl -X POST -H "$TOKEN" http://PHONE_IP:8080/api/recording/stop

# Deterrence
curl -X POST -H "$TOKEN" -H "Content-Type: application/json" \
  -d '{"siren":true}' http://PHONE_IP:8080/api/deterrence/siren
curl -X POST -H "$TOKEN" -H "Content-Type: application/json" \
  -d '{"enabled":true}' http://PHONE_IP:8080/api/camera/torch

# Motion capture — what the detector sees, for an off-phone replay
curl -X POST -H "$TOKEN" "http://PHONE_IP:8080/api/detection/capture?seconds=10"
curl -X POST -H "$TOKEN" http://PHONE_IP:8080/api/detection/capture/stop
```

The writable set is exactly: `/api/stream/start`, `/api/stream/resume`,
`/api/stream/stop`, `/api/stream/web/start`, `/api/stream/web/stop`,
`/api/stream/rtsp/start`, `/api/stream/rtsp/stop`,
`/api/stream/rtmp/start`, `/api/stream/rtmp/stop`,
`/api/stream/whip/start`, `/api/stream/whip/stop`, `/api/capture`,
`/api/recording/start`, `/api/recording/stop`, `/api/deterrence/siren`,
`/api/camera/torch`, `/api/settings/ml-model/download`,
`/api/settings/audio-model/download`, `/api/detection/test`,
`/api/detection/capture`, `/api/detection/capture/stop` (the model
downloads, the test alert, and the motion capture are device-maintenance
actions that persist no setting — the capture only writes a file to the
cache, see [Motion detection](motion-detection.md); see
[RTMP push](rtmp.md) for the stream-push routes), and
`/api/push/unifiedpush` / `/api/push/unifiedpush/remove` (the one
persisted-target exception: pairing a receiver routes future alerts to it —
see [UnifiedPush](unifiedpush.md)).
Everything else stays read-only for tokens, and the browser Web Push
subscription routes are session-cookie-only (neither token-readable nor
token-writable) — they are browser-session state and kind-scoped to browser
rows. No `/api/auth/` route is ever token-readable or token-writable.

A recording start the device does not take synchronously is refused in the body of the
`200` — `success:false` with a machine-readable `reason` and an English
`hint` — and it never touches a recording that is already running, so a
retry is always safe. An answer of `{"success":true}` means the start intent was
accepted and queued for `RecordingService` (not yet confirmed live): follow-up
reads of `GET /api/recording/status` report when `isRecording` flips true, and
if the start or recording fails asynchronously (or a scheduled/repeat launch is
refused), `GET /api/recording/status` carries `lastFailure` with the latest
`reason`, optional `detail`, and monotonic `atMs` timestamp (retained until a
newer failure replaces it — compare `atMs` to detect new failures):

| `reason`                 | When                                                                        | For a script                                        |
| ------------------------ | --------------------------------------------------------------------------- | --------------------------------------------------- |
| `recording_active`       | a recording is already live, or another start is already on its way         | read `GET /api/recording/status`; stop it, or leave it |
| `recording_finalizing`   | the previous recording is still being saved                                 | wait a moment, then retry                           |
| `start_denied`           | Android refused to start the recording service (typically a start issued while the app is in the background) | open LensCast on the phone, then retry |

```json
{"success":false,"reason":"recording_active","hint":"A recording is already in progress. Stop it before starting another."}
```

When `POST /api/recording/start` returned `{"success":true}` and the failure
occurred after launch (or during recording), `GET /api/recording/status` surfaces
it in `lastFailure`:

| `lastFailure.reason` | Common `detail` values | Meaning |
| --- | --- | --- |
| `start_failed` | `foreground_start_refused`, `camera_bind_refused`, `launch_refused` | Service failed before recording started (or Android refused a scheduled/repeat launch) |
| `recording_error` | CameraX finalize error name (e.g. `encoding_failed`, `insufficient_storage`) | CameraX finalized the clip with an error or produced no output |
| `start_dropped` | *(none)* | The service was still busy when the start arrived and dropped it |

```json
{"isRecording":false,"elapsedSeconds":0,"isScheduled":false,"lastFailure":{"reason":"start_failed","detail":"foreground_start_refused","atMs":1788825590000}}
```

## Recording timeline (NVR day view)

`GET /api/recordings/sessions?day=YYYY-MM-DD` returns the requested local
day's video captures and detection markers. Add `&type=motion&label=person,car`
to request only motion markers labelled person or car. These optional
filters leave the recording sessions and their trigger attribution intact.
Continuous recording accepts segments of 5 to 60 minutes. Values outside
that range are clamped when saved.

```json
{
  "dayStartMs": 1788825600000,
  "dayEndMs": 1788912000000,
  "zoneId": "UTC",
  "sessions": [
    {
      "id": "camera-7",
      "startMs": 1788825600000,
      "endMs": 1788825900000,
      "trigger": "continuous",
      "mediaId": "camera-7",
      "playbackStartMs": 1788825600000,
      "hasAudio": true,
      "timingQuality": "verified"
    }
  ],
  "markers": [
    {
      "id": "event-9",
      "type": "motion",
      "labels": ["person"],
      "timestampMs": 1788825720000,
      "status": "ready",
      "mediaId": "camera-7",
      "offsetMs": 120000
    }
  ]
}
```

In this example the person marker opens `/api/media/camera-7` at 120 seconds.
The event did not start the recording. Multiple events can reference the same
file. Filter by event `type` (motion, sound, tamper) and optional `labels`.
The camera can only return detections it logged. Recording audio can suspend
sound detection, and some devices cannot run image analysis during recording.

- `day` uses the camera timezone. A missing or invalid value selects today.
  Plot against `[dayStartMs, dayEndMs)` so daylight-saving days keep their
  real length. Clip overlapping bars visually at midnight and keep the
  original file origin for seeks.
- Seek only when `status` is `ready` and both the media ID and offset exist.
  Files become available after saving. Gaps, ambiguous coverage and old
  files without reliable timing cannot support precise jumps. Handle a
  media 404 if a file expires after the timeline loads.
- Render the playback clock from `playbackStartMs + playerPositionMs` in
  `zoneId`. This is an estimate based on recording callbacks. It does
  not modify exported video. Older servers can omit all timeline metadata
  except `sessions`. Keep their bars browsable.
- The camera retains up to 5,000 compact markers across days independently
  of the 200 detailed events. Explicit deletion, clearing and retention
  still apply. Events already evicted before upgrade cannot be recovered.
- `trigger` is one of `manual`, `motion`, `sound`, `continuous`,
  `scheduled`, `interval`. Captures created since the provenance stamp
  existed carry it directly (`RecordingConfig.trigger`, set at creation by
  the recording chain: the coordinator's clips stamp `motion`/`sound`, the
  continuous loop stamps `continuous`, the controller folds a scheduled
  start to `scheduled`, and assembled timelapses stamp `interval`). Legacy
  entries without a stamp reconstruct the old way: `motion`/`sound` when a
  persisted detection event overlaps the capture window (a small lead
  tolerance before the start is allowed), `manual` otherwise.
- `endMs` is inferred: the capture's own duration when known, else the start
  of the next capture (capped at one hour), else start + 60 s.
- `mediaId` is the capture-history id; the clip itself is downloadable
  through the media routes (`/api/media/…`).

## VLC / ffmpeg

```bash
# RTSP (H.264 video, AAC audio by default; H.265 when the codec setting is switched) — force TCP to match the server
ffplay -rtsp_transport tcp rtsp://PHONE_IP:8554/stream
vlc rtsp://PHONE_IP:8554/stream

# Record without re-encoding
ffmpeg -rtsp_transport tcp -i rtsp://PHONE_IP:8554/stream -c copy out.mp4

# M-JPEG over HTTP (universal fallback)
ffplay http://PHONE_IP:8080/stream
vlc http://PHONE_IP:8080/stream
```

With stream auth enabled, VLC and ffmpeg answer the RTSP challenge (Basic by
default; Digest when **RTSP Basic Auth Compatibility** is off) from their
normal credential prompts / `-rtsp_transport` + URL credentials
(`rtsp://user:pass@PHONE_IP:8554/stream`), and the HTTP Basic challenge on
`/stream` when the URL carries credentials (`http://user:pass@PHONE_IP:8080/stream`).

## Agent DVR / tinyCam

For sound, turn on **Include Audio in Live Stream**, grant microphone
access, and choose a URL that carries audio. Enter the LensCast username
and password in the camera's login fields when authentication is enabled.

| Camera URL | What the client receives |
|---|---|
| `http://PHONE_IP:8080/stream` or HTTPS | MJPEG video only. The dashboard opens audio separately. |
| `http://PHONE_IP:8080/hls/playlist.m3u8` or HTTPS | Video and AAC in one playlist, with segment buffering. Use H.264 for compatibility. (tinyCam's *HTTP (H264/H265)* mode also fails on the HTTPS variant — see below.) |
| `http://PHONE_IP:8080/stream.ts` or HTTPS | Video and AAC muxed as continuous MPEG-TS in one HTTP stream, low latency. Use H.264 for widest client support. (tinyCam's *HTTP (H264/H265)* mode fails on the HTTPS variant — see the tinyCam note below.) |
| `rtsp://PHONE_IP:8554/stream` or RTSPS | Video and AAC over interleaved TCP. Use the main stream for audio. |

- **Agent DVR** — choose Network Camera and use the main RTSP or RTSPS URL
  for Live/Record. For a video-only feed, use the HTTP or HTTPS MJPEG URL.
- **tinyCam Monitor Pro** — choose *(Generic) → Generic URL*, enter the main
  RTSP URL, then explicitly select *RTSP over TCP (H264/H265)* after editing
  the URL. Tap the speaker in live view. HTTP HLS also supports sound in
  version 18.1.2. For MJPEG choose *Server push (MJPEG)* (the HTTPS MJPEG
  URL plays video-only too). The muxed TS URL works too over plain HTTP:
  enter `http://PHONE_IP:8080/stream.ts` and select *HTTP (H264/H265)* —
  live video, speaker button, and AAC playback confirmed on 18.1.2
  (Nokia 6.1 Plus); audio can trail the picture by about a second in
  tinyCam's playback even though the muxed timestamps measure aligned
  (≤30 ms) — tinyCam opens two independent parallel `GET /stream.ts`
  connections (one per audio/video thread), which can join the live
  stream up to ~1 GOP apart, so treat that lag as client-side buffering
  and connection skew. The HTTPS variant of `/stream.ts` fails in that
  mode (0 fps, "Video failed (Timeout…)") — reproduced on a Nokia 6.1
  Plus and a Redmi K40S with tinyCam 18.1.2 while LensCast's HTTPS
  served the same TS bytes verified to curl/ffmpeg. tinyCam's bundled
  FFmpeg (`Lavf/62.3.100`, `transport 3`) never opens a TCP connection
  for `https://` — failing in ~1–6 ms and retrying every 5 s, even when
  handed `https://` via an HTTP `302` redirect (while following an
  HTTP→HTTP `302` and playing cleanly) — and `https://…/hls/playlist.m3u8`
  hits the same pre-connect failure in that mode.
- **Missing speaker on RTSPS** ([#48](https://github.com/raulshma/lenscast/issues/48)) —
  tinyCam 18.1.2 can display live RTSPS video and detect AAC while hiding
  its speaker control. Check `/api/stream/clients` for a playing RTSP session
  with both `video` and `audio` in `media`. This confirms track setup only.
  There is currently no encrypted URL that carries sound in tinyCam: the
  HTTPS `/stream.ts` and `/hls/playlist.m3u8` URLs fail before dialing
  in its *HTTP (H264/H265)* mode (above), and HTTPS MJPEG is video-only. For sound in tinyCam use plain RTSP or
  plain-HTTP `/stream.ts` on a trusted network or through a VPN; for
  encrypted playback use an RTSPS client with AAC support or the HTTPS
  dashboard.

Match the URL scheme to the RTSP TLS toggle: `rtsp://…:8554/…` needs the
toggle **off** and `rtsps://…:8554/…` needs it **on** (the listener is
plaintext or TLS on the same port — its own setting, independent of the
HTTPS dashboard toggle). A mismatched pair fails the handshake before
authentication even starts, which looks identical to an auth refusal in
most clients' logs.

If Agent DVR still refuses an RTSP connection with auth on, read the
**tcp** line of its transport ladder first — the udp `461` (this server
is TCP-interleaved only) and http-tunneling lines are fallback noise
after the tcp attempt fails. LensCast logs every RTSP auth verdict on
the phone (`adb logcat -s RtspServer`): `RTSP auth rejected: DESCRIBE
/stream scheme=Digest reason=digest-bad-response` names the exact rung
that refused, and the `RTSP server started … auth=Basic|Digest` line
shows which scheme the server is actually advertising — check it
against the **RTSP Basic Auth Compatibility** toggle, re-enter the
password in Agent DVR and save, and try a plain alphanumeric password
once to rule credential encoding in or out before reporting.

## Frigate

An optional low-resolution sub-stream dedicated to detection is available:
enable **RTSP Sub-Stream** (in the RTSP settings, off by default) and the
device serves a 640×480 H.264 stream (480×640 in portrait) (500 kbps cap) at
`rtsp://PHONE_IP:8554/sub` — a separate RTSP URL with its own SDP, running
only while the RTSP output is live. It carries video only (no audio track),
which is exactly what a detect role wants:

```yaml
cameras:
  lenscast:
    ffmpeg:
      inputs:
        - path: rtsp://PHONE_IP:8554/stream
          input_args: preset-rtsp-tcp
          roles:
            - record
        - path: rtsp://PHONE_IP:8554/sub
          input_args: preset-rtsp-tcp
          roles:
            - detect
    detect:
      enabled: true
```

The sub-stream encodes from the same camera frames as the main output (the
frame is aspect-filled onto 640x480), so its content matches the recording —
but it is a second encode: expect extra CPU/heat while it runs, and keep the
main output's own resolution/bitrate in mind on thermally constrained
devices.

Without the sub-stream the main output serves both roles:

```yaml
cameras:
  lenscast:
    ffmpeg:
      inputs:
        - path: rtsp://PHONE_IP:8554/stream
          input_args: preset-rtsp-tcp
          roles:
            - detect
            - record
    detect:
      enabled: true
```

For 24/7 detect duty, keep the stream modest: the RTSP output defaults to
1280x720 at 2 Mbps H.264 (the resolution setting can drop it to 480p),
which is already a sensible detect resolution —
resist raising it, and prefer a lower frame rate over long-running high
output. On a phone, sustained encoding is thermal-bound; see
[Monitoring & Power Management](../README.md#monitoring--power-management)
in the README for how LensCast adapts quality and frame rate as the device
heats up.

## ntfy / webhooks

When a detection event fires, LensCast POSTs JSON to the configured webhook
URL (`webhookEnabled` / `webhookUrl` in streaming settings). Motion and
sound events are gated by the arm schedule; tamper (power disconnected
while a stream is live) dispatches immediately, outside the schedule. When
the ML object-detection gate is on (`mlDetectionEnabled`), a motion event
additionally needs an allowed class at or above the confidence threshold
before it dispatches anywhere — webhook, MQTT, log, and deterrence
alike. Delivery retries up
to three attempts with a linear backoff (2 s, then 4 s). The event feed's
`webhook` badge records that a dispatch went out for the event; a delivery
that exhausts the retry ladder surfaces as a device-log warning, not a feed
correction. Dispatch is
single-flight: while one event is on that retry ladder (worst case on the
order of a minute — each attempt can spend both its connect and its read
timeout, 10 s each, plus the two backoff waits), later events are
coalesced — the newest one waits in a single slot
and follows the live dispatch, anything older than that is dropped, so a
burst costs the intermediate detections but never the latest one. A
custom-header map
(`webhookHeaders`, a JSON `{"Name": "value"}` object — e.g. an
`Authorization` header) is applied after the built-ins. Headers:
`Content-Type: application/json` and `Title: LensCast detection event`.

Payload shape (current fields):

```json
{
  "type": "motion",
  "value": 12.34,
  "timestampMs": 1725800000000,
  "source": "lenscast",
  "zones": ["Doorway"],
  "labels": ["person"],
  "batteryPercent": 87,
  "changedCells": 31,
  "threshold": 13.5,
  "gateOutcome": "passed",
  "gateReason": "second_frame",
  "labelScores": {"person": 0.91, "cat": 0.44},
  "snapshotJpeg": "<base64 JPEG, when the base64 text fits the 40,000-character cap (~30 KB of JPEG)>"
}
```

- `type` — `"motion"`, `"sound"`, or `"tamper"` (power disconnected while a
  stream is live).
- `value` — the detector metric: for motion, the episode's peak — how far
  the most-changed cell stood from the scene, in luma units, when the
  episode opened; one event per episode
  ([Motion detection](motion-detection.md)). RMS percent for sound, battery
  percent for tamper (`0` when the level is unknown — the field is always
  present; `batteryPercent` below is the one that omits).
- `timestampMs` — epoch milliseconds at the event.
- `source` — always `"lenscast"`.
- `zones` — labels of the motion zones the episode started in — every zone
  holding at least a quarter of the sensitivity's minimum area; `[]` for
  whole-frame or non-motion events, so automations can attribute motion to
  a named region.
- `labels` — ML class labels attached by the object-detection gate
  (`person`, `dog`, `car`, …) when `mlDetectionEnabled` is on and the motion
  event passed the gate; `[]` when the gate is off, unavailable, or the
  event never went through it (sound and tamper are never classified).
- `changedCells`, `threshold`, `gateOutcome`, `gateReason`, `labelScores` —
  motion diagnostics, on motion events only, and each omitted when there is
  nothing to report (always, on sound and tamper). `changedCells` and
  `threshold` are the detector's verdict at the trigger: the cells that
  changed inside the zones in that sample, and the luma distance a cell had
  to move to count — what a `value` is read against.
  `gateOutcome` is how the object-detection gate ruled — `passed`,
  `no_verdict`, or `off` — and `gateReason` which frame passed
  (`first_frame`, `second_frame`, `recheck`) or why there was no verdict
  (`model_unavailable`, `inference_failed`, `no_frame`, `busy`). A
  `no_verdict` motion event went out as an alert unchecked.
  `labelScores` is the score each label was seen at, by label
  ([Motion detection](motion-detection.md)).
- `batteryPercent` — device battery level at trigger time (omitted when
  unknown).
- `snapshotJpeg` — base64-encoded downscaled JPEG (long edge ~640 px, quality 60)
  grabbed from the live stream at trigger time. When the base64 text exceeds
  the 40,000-character cap (~30 KB of JPEG), it is re-encoded at
  progressively halved decode sizes until it
  fits (a busy scene ships a smaller thumbnail, never a truncated one);
  omitted when no frame is available or even the smallest decode exceeds the
  cap. Detection events
  are also kept in an on-device log served by `GET /api/detection/events`
  (clearable with `DELETE`), so the dashboard's event feed can show them
  even without a webhook endpoint. That log's `snapshotJpegBase64` is this
  same frame — and, on an event the stream had no frame for, the photo the
  event's auto-capture took, filled in once it saves. The webhook and MQTT
  payloads go out at dispatch and carry the frame or nothing.

Recipe — ntfy: point `webhookUrl` at a topic URL, e.g.
`https://ntfy.example.com/lenscast`. The JSON body arrives as the message
body and the `Title` header becomes the notification title.

Recipe — Home Assistant: create a webhook-triggered automation:

```yaml
automation:
  - alias: "LensCast detection"
    triggers:
      - trigger: webhook
        allowed_methods:
          - POST
        webhook_id: lenscast
    actions:
      - action: notify.persistent_notification
        data:
          title: "LensCast {{ trigger.json.type }}"
          message: "value={{ trigger.json.value }}"
```

## MQTT (Home Assistant discovery)

When MQTT is enabled (`mqttEnabled` plus `mqttBrokerHost`/`mqttBrokerPort`,
optionally `mqttUsername`, `mqttTls`, `mqttPassword` — write-only like the
backup credentials; the credentials travel as a pair, since MQTT 3.1.1
forbids a password without a username — and `mqttDiscoveryPrefix`, the HA
discovery root, default `homeassistant`), LensCast connects to the broker
(QoS 1 publishes, 60 s keepalive) and turns its detection events into Home
Assistant `binary_sensor` entities via MQTT discovery:

- Discovery configs (retained) are published under
  `<discoveryPrefix>/binary_sensor/lenscast_<deviceId>_{motion,sound,tamper}/config`
  — one sensor per kind, each with an `off_delay` that auto-resets a missed
  OFF (30 s motion, 5 s sound, 60 s tamper).
- Per event, the event topic `<discoveryPrefix>/lenscast/<deviceId>/event`
  receives the same JSON payload as the webhook (zones, ML labels, and
  snapshot included), and the sensor's state topic receives its `ON`. Sound
  and tamper events are one pulse each, which the `off_delay` turns off.
- A motion event is a *session*, not a pulse: recurring motion — someone
  walking around in view — is one event and one payload, however many
  episodes of motion it is made of. The sensor reads `ON` from the moment
  the session opens, the state is published again every 20 s while it stays
  open (so the `off_delay` never resets a visit still under way), and an
  explicit `OFF` ends it when the session closes: a quiet time — the motion
  event cooldown, 10 s by default — after the last motion. A session that
  opens while the previous one's sensor has not timed out yet reads as one
  long event. The state publishes are not retained.
- Motion clips follow the same shape: one clip per session, running while
  motion recurs and ending a post-roll after the last of it, cut into
  segments at three minutes. Every segment of a session is listed on its
  event (`clips` in the feed's JSON; the CSV export joins them in its
  `clipFileName` cell).
- The photo an event's auto-capture takes is linked on its event too, once
  it saves: `photoId` — the photo's gallery entry id, which
  `/api/media/<id>` serves — and `photoFileName` travel together in the
  feed's JSON, absent until the save lands and on events that took no
  photo. The CSV export carries neither.
- Availability `<discoveryPrefix>/lenscast/<deviceId>/status` is retained
  (`online`), with a retained `offline` last will — so a device that dies
  without a goodbye shows unavailable in HA, and a broker restart replays
  the true state. Turning MQTT off also publishes a retained `offline` and
  clears the retained discovery configs (empty retained payloads) before
  disconnecting, so the entities never outlive the setting; changing the
  discovery prefix or broker clears the old configs the same way before
  re-announcing under the new ones.

`<deviceId>` is the install-scoped Android ID (a persisted random id on
the rare install where ANDROID_ID is unreadable, so two such devices
never share one MQTT client id). Enabling MQTT requires no
extra apps: point it at any broker (Mosquitto, Home Assistant's built-in
broker, a cloud broker) and the entities appear automatically.
