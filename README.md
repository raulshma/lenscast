<div align="center">

<img src="media-resources/app_logo.svg" width="150" />

</div>

<div align="center">

# LensCast

</div>

<p align="center">
  <img alt="API" src="https://img.shields.io/badge/Api%2023+-50f270?logo=android&logoColor=black&style=for-the-badge"/>
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white&style=for-the-badge"/>
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white&style=for-the-badge"/>
  <img alt="Material 3" src="https://custom-icon-badges.demolab.com/badge/material%20you-lightblue?style=for-the-badge&logoColor=333&logo=material-you"/>
  <img alt="CameraX" src="https://img.shields.io/badge/CameraX-FF6F00?style=for-the-badge&logo=android&logoColor=white"/>
</p>

<p align="center">
  <a href="https://github.com/raulshma/lenscast/releases/latest">
    <img alt="Latest GitHub release" src="https://img.shields.io/github/v/release/raulshma/lenscast?style=for-the-badge&color=181717&logo=github&logoColor=white&label=GitHub"/>
  </a>
  <a href="https://f-droid.org/packages/com.raulshma.lenscast/">
    <img alt="Latest release on F-Droid" src="https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Ff-droid.org%2Fapi%2Fv1%2Fpackages%2Fcom.raulshma.lenscast&query=%24.packages%5B0%5D.versionName&prefix=v&label=F-Droid&style=for-the-badge&color=1976D2&logo=fdroid&logoColor=white"/>
  </a>
  <a href="https://github.com/raulshma/lenscast/releases">
    <img alt="Total downloads" src="https://img.shields.io/github/downloads/raulshma/lenscast/total?style=for-the-badge&color=181717&logo=github&logoColor=white&label=Downloads"/>
  </a>
</p>

</br>

<p align="middle">
    <img src="media-resources/screenshots/01_camera.png" width="18%" />
    <img src="media-resources/screenshots/02_settings.png" width="18%" />
    <img src="media-resources/screenshots/03_gallery.png" width="18%" />
    <img src="media-resources/screenshots/04_streaming.png" width="18%" />
    <img src="media-resources/screenshots/05_controls.png" width="18%" />
</p>

<div align="center">

# Project Overview

LensCast is an Android camera application with live video/audio streaming to web browsers over WiFi. It turns your Android device into a networked camera station with professional controls, remote web access, interval photography, and scheduled recording.

</div>

---

## Features

### Camera
- Live preview with professional quick settings bar
- Manual controls: exposure compensation, ISO, white balance, focus mode, zoom
- Multi-lens support (ultra-wide, wide, telephoto) with runtime lens switching
- HDR, image stabilization, resolution (up to 4K), and frame rate controls (15–60 fps)
- Photo capture and video recording
- Night vision / IR mode (Off, Auto, On) for low-light environments
- Scene modes (Face Detection, Night, HDR, Sunset, Fireworks, Action, Portrait, and more)
- Focus distance control for manual focus mode
- Color temperature adjustment (2000K–9000K) for manual white balance
- Viewfinder aids: composition grid lines (3×3 / 4×4 / golden ratio), a two-axis spirit level (green when near-level), a self-timer (3 s / 10 s, tap-to-cancel), and pro tools computed from the live analysis stream — luma histogram, over/under-exposure zebras, and focus peaking
- Photo capture quality: JPEG quality setting (60–100) with a maximize-quality capture mode, RAW+JPEG (DNG) capture on cameras that support it (per-shot toggle, fail-closed on capability check), and opt-in EXIF tagging — GPS geotag (runtime location permission requested only when the setting is first enabled) plus artist/comment metadata
- Localized UI: the app screens and the web dashboard ship in English, German, Spanish, French, Russian, Simplified Chinese, and Brazilian Portuguese

### Live Streaming
- HTTPS mode with a self-signed on-device certificate (fingerprint shown for one-tap verification) — encrypts streams and enables in-browser microphone talkback
- Low-latency H.264 playback in the dashboard via WebRTC (WHEP, below) when the browser offers `RTCPeerConnection`, then WebCodecs over WebSocket, with an automatic fallback ladder to MJPEG and then HLS (muxed A/V for iOS) — the non-WHEP rungs are plain HTTP(S) requests (no WebSocket), so playback keeps working when WebSockets are blocked
- WebRTC viewing (WHEP, RFC 9725's egress twin): any browser or WHEP player POSTs an SDP offer to `POST /whep` on the web port and watches sub-second — `201` + answer SDP back, session teardown via `DELETE /whep/{id}`; each viewer gets its own libwebrtc encoder from the camera NV21 tap (the wire codec is whatever libwebrtc negotiates per viewer — VP8 or H.264, device-dependent, H.265 not offered — and independent of the RTSP codec setting; max 4 concurrent viewers), audio rides the same mic-arbitration rule as the WHIP push (16 kHz mono Opus only while the microphone is free), ICE is one-shot with the WHIP STUN setting and no TURN (LAN/VPN reachability), and the endpoint is protected like `/stream` (session cookie or the API token's read verdict for curl viewers), see [Remote access](docs/remote-access.md)
- Real-time M-JPEG video streaming to any web browser on the same WiFi network
- RTSP streaming with AAC audio and H.264 or H.265 video (H.264 is the default; under H.265 the HLS and WS playback paths carry the HEVC encode — Safari decodes HEVC HLS, the built-in web player still wants H.264 — while the RTMP/SRT pushes refuse the codec) at 480p/720p/1080p plus 4:3 720p/1080p tiers that analyze the full sensor width instead of cropping to 16:9, for use with VLC, OBS, NVRs, and other RTSP clients
- Mid-GOP RTSP joins: every PLAY re-arms a per-client keyframe wait and requests a sync frame, so a client that connects late starts decoding at the next IDR frame instead of choking on orphaned P-frames
- RTMP push publishing (off by default): pushes the same H.264/AAC encode to an RTMP or RTMP(S) server — YouTube, Twitch, nginx-rtmp, or any media server — configured with a `rtmp://[user:pass@]host[:port]/app/stream-key` URL, with a capped-backoff auto-reconnect while enabled, a status line (idle/connecting/connected/error) on the device status snapshot, `/api/stream/rtmp/start|stop` routes, and a clean FCUnpublish/DeleteStream close; H.264 only (H.265 has no standard RTMP mapping and the push refuses to start under it), see [RTMP push](docs/rtmp.md)
- WHIP push publishing (WebRTC, RFC 9725; off by default): pushes camera video over WebRTC to any WHIP ingest — MediaMTX, Cloudflare (SFU) mode, IVS, LiveKit — via an `http(s)://[user:pass@]host[:port]/endpoint` URL plus an optional bearer token and STUN server (blank STUN = LAN-only host candidates); video encodes from the camera NV21 tap with libwebrtc's hardware H.264 (independent of the RTSP codec setting), audio rides a dedicated 16 kHz mono Opus capture only while the microphone is free (video-only otherwise), ICE is one-shot with a ~3 s gather cap, teardown DELETEs the session resource, and the status line mirrors on the device snapshot with `/api/stream/whip/start|stop` routes
- SRT push publishing (off by default): pushes MPEG-TS over Secure Reliable Transport to any SRT listener (MediaMTX, OBS, NVR ingests) via an `srt://[user:pass@]host[:port][?streamid=…]` URL, hand-rolled caller handshake (induction + conclusion with HSREQ/HSREP extension blocks), a per-session MPEG-TS muxer (PAT/PMT before keyframes, 7 TS packets per datagram), keepalives, a 15 s idle timeout with capped-backoff auto-reconnect, RTT from full ACKs on the status snapshot, `/api/stream/srt/start|stop` routes, and a retained MQTT stream-state topic; H.264 only, and v1 counts NAKed packets without retransmitting them (honest limitation, documented), see [SRT push](docs/srt.md)
- ONVIF Profile S device service (off by default): WS-Discovery answers probes on UDP 239.255.255.250:3702 and a SOAP endpoint at `/onvif/device_service` serves the standard device/media queries, so ONVIF NVRs such as Home Assistant can discover the camera automatically — unauthenticated by design (LAN device metadata and stream URIs only; RTSP keeps its own auth), see [NVR integration](docs/nvr-integration.md)
- Live audio streaming with configurable bitrate (32–320 kbps), channels (mono/stereo), and echo cancellation
- **Video** groups resolution, aspect ratio and bitrate. Leave the stream on Auto or select 500–8,000 kbps. Adaptive encoding treats that target as a ceiling. Pre-roll shares the stream encoder. Normal recordings have their own Auto or 500–50,000 kbps target, applied to the next take.
- **Camera controls → Skin Smoothing** adjusts the same on-device effect as Camera Settings. Set it to zero to turn it off. Detection photos stay original.
- Adaptive bitrate control that dynamically adjusts JPEG quality and frame rate based on network quality and thermal state
- Stream overlays with configurable timestamp, branding text, and custom text — burned into both the web M-JPEG stream and the shared encode that feeds RTSP, HLS, WS video, RTMP, and SRT (the viewer-count line is web-stream-only)
- Privacy masking zones with blackout, pixelate, or blur effects on user-defined regions
- Optional password authentication for secure access (web session login, HTTP Basic on the media routes, and RTSP with Basic advertised by default and Digest also accepted)
- mDNS / NSD service discovery so clients can find the stream on the local network automatically
- Network quality monitoring with per-client throughput tracking and quality level classification (Excellent → Critical)
- Foreground service with persistent notification to keep streaming alive in the background
- Resume streams on boot (opt-in, off by default: with it off the app does not start at boot at all; with it on it starts in the background and resumes the streams that were running) and a Quick Settings tile for unattended camera operation — the tile is a manual request and always starts, restoring the outputs the on-device journal last recorded
- Optional API token (Bearer / X-Api-Token header) for programmatic clients like Home Assistant or curl: read-only GET/HEAD on the protected routes (except `/api/auth/*` and the browser push subscription list) plus POST on an explicit allow-list (stream/web/RTSP/RTMP/WHIP/SRT start and stop, photo capture, recording start and stop, siren, torch, the ML-model and audio-model downloads, the detection-test alert, and UnifiedPush receiver registration/removal) — auth and session-management routes are never token-readable or token-writable

### Web UI (Remote Control Dashboard)
- Full remote camera control dashboard built with SolidJS, Tailwind CSS v4, and DaisyUI
- The operator console is the default UI; the original dashboard stays available as **Classic UI** via the switch in either shell, and the choice persists in localStorage (`lenscast.ui`). The Classic UI is deprecated — it receives maintenance fixes only, no new features — and will be removed in a future release; it says so in a notice under its own navbar, with a one-tap switch back to the default UI
- Live stream preview with start/stop/resume controls for both web (M-JPEG) and RTSP streams, plus a full-screen mode (native Fullscreen API with a CSS-overlay fallback for iOS) that keeps the screen awake while live over HTTPS
- Floating camera controls strip on the preview: zoom (steppers, slider, one-tap wide reset), torch, lens picker, exposure-compensation steps, and focus/white-balance quick-selects — collapsible and reachable in fullscreen, with the same controls in both the default and the classic dashboard UI (the read-only viewer screen has none of them)
- Remote camera settings: exposure, focus, white balance, zoom, resolution, frame rate, HDR, stabilization, night vision, and scene mode
- Streaming settings: port, JPEG quality, adaptive bitrate toggle, web/RTSP enable/disable, audio configuration
- Stream overlay configuration: timestamp, branding, custom text, position, font size, colors
- Privacy masking editor: create, position, resize, and configure masking zones (blackout/pixelate/blur)
- Detection-zone editor in the default web UI: draw, move, resize, rename, enable, and remove motion detection zones on the live picture — the same editor as the privacy masks, opened from "Edit zones" or a zone's own key in the Security panel
- Interval capture controls: interval, total captures, quality, capture mode, flash mode
- Video recording controls with scheduled recording via time picker, quality presets, duration limits, and repeat intervals
- Connected-clients panel with true socket kick, per-session stats, and remote credential rotation + session revocation
- Connection quality indicator with real-time bandwidth, throughput, latency, and per-client stats
- Connection-lost banner: shows once the status poll has failed several times in a row with the live event stream down, and clears on the next success or stream reopen
- Remote media gallery with thumbnail grid, day-grouped sections with a date jump, full-resolution photo viewer, and file downloads
- Recording timeline: an NVR-style day timeline of recording sessions fed by `GET /api/recordings/sessions?day=YYYY-MM-DD`, with motion/sound triggers marked and each session linking to its clip in the gallery
- Detection statistics card: windowed counts (24 h / 7 d / all-time), a seven-day per-day bar chart, and the most-fired zones and ML labels, rendered from `GET /api/detection/stats` — lifetime counts kept by their own store since the last reset, so they are not capped by the event log; a reset button (`DELETE /api/detection/stats`) returns them to zero without touching the event log, and an optional statistics retention window ages old counts out
- Multi-camera panel: watch several LensCast phones side by side — manually added camera URLs persist in the browser and render as snapshot or live M-JPEG tiles (per-tile and one-tap "live all" toggles, with automatic snapshot fallback on stream errors)
- Installable PWA (web app manifest with theme colors and icons) and a light/dark theme toggle that follows the OS preference by default
- Storage forecast: a days-until-quota estimate computed from capture history growth against the configured storage quota, shown only when enough history exists
- Password login screen with session-cookie auth (the media routes also accept HTTP Basic for camera clients)
- Optional read-only viewer role: a second username/password pair (configured with the main credentials) logs family/guests into a dedicated monitoring screen — the live picture under six labelled keys (Preview, Stats, Full Screen, Snap, Share, Talk; a double tap toggles full screen), plus read-only Media and Detection tabs — while every write (settings, capture, recording, stream control) is refused; the only viewer-writable routes are their own logout and the talkback pair (`/api/audio/uplink` and its WebSocket twin `/ws/talkback` — the doorbell-intercom use), and each HTTP denial lands on the audit trail as `access.denied`
- Cinematic dark-themed glassmorphism design with micro-animations

### Viewer mode

To watch another LensCast camera, install the same app on the viewing phone and choose **Use as viewer** on the welcome screen. On an existing install, open **Devices → Use as viewer**. The camera permission and camera error screens also offer this option.

1. On the camera phone, enable web streaming. For sound, grant microphone access on that phone and turn on **Include Audio in Live Stream**.
2. On the viewing phone, select **Add device**. Choose a discovered camera, enter its address manually, or scan its Connect QR code. Only QR scanning needs the viewing phone’s camera. For HTTPS, check the fingerprint against the camera’s Connect screen.
3. Open a camera and tap the speaker to listen. Tap the picture to hide or show the controls. The sliders icon opens the full remote dashboard.

Viewer mode reopens the last camera you watched on launch and reconnects after network interruptions. Press Back to choose another camera or select **Use this phone as a camera** to switch back. Changing modes leaves active broadcasts and configured automations alone.

Use **Devices → ⋮ → Edit device** to rename a camera or change playback. Test a changed connection before saving. Enter credentials again when changing the address or trust settings. Automatic playback combines video and audio over HTTP or HTTPS. WebRTC favors low latency. The optional RTSP sub-stream is a lower-bandwidth, video-only feed. Both RTSP choices require plain RTSP on a trusted network. Selecting H.264 or H.265 after a successful test changes the camera’s main stream for all viewers.

Tap **ⓘ** for connection and frame statistics. Swipe the bottom toolbar to reach all actions. Hold the microphone to talk, granting microphone access on first use. Camera controls depend on the paired account. Photos and recordings stay on the camera. Open **Gallery** to preview them and use **Save a copy** on individual items to download them. With multiple cameras, choose **Grid** and use the arrows or swipe to change pages.

**Export diagnostic logs** in Devices or local App Settings saves a report to Downloads on Android 10 and later. Older devices open a file picker. Review the report before sharing it. The audit log has a separate screen and CSV export under App Settings.

### Companion mode
- Turn any second Android phone into a remote control for this camera: a roster of paired LensCast devices (network discovery first, or manual entry / the device's QR code), and a row tap opens the paired device in the SAME dashboard the phone's own camera uses — one interface, two backends, so the companion experience is the main app (live viewfinder, capture tools, gallery, event log, interval/scheduled capture, automation editor, camera + app settings) talking to the device's HTTP API instead of the local pipeline
- The dashboard renders over a `CameraConsole` seam with capability verdicts (`ConsoleCapabilities`): what the paired backend can't honor simply doesn't render — and each companion screen rides its own source seam (gallery/events/capture/automation/settings) with local and remote implementations, so no screen carries an `if (remote)` branch; the remote App-settings screen folds in the device's diagnostics (system info, connected clients with kick, audit trail, restart/reset-camera maintenance, settings export/import)
- The paired device's stream plays through a transport ladder — WebRTC (WHEP) first, falling back to HLS, then MJPEG — with its controls on the dashboard chrome (torch, zoom, capture, manual recording, web/RTSP toggles, client kick), live audio listening, push-to-talk, and picture-in-picture (API 26+); the roster header still fires a capture on every online device at once (web-console parity: offline devices are skipped silently)
- Roles carry over: a device paired as viewer gets a read-only console — every write affordance is hidden by the capability/source verdicts, and the device enforces the role server-side regardless
- Pairing is trust-on-first-use: pick the device from the network discovery list (or scan its Connect QR code / add host and port manually); over HTTPS the first connection pins the self-signed certificate's SHA-256 fingerprint and asks you to confirm it — a later mismatch (a different device at that address) fails the connection loudly; a fingerprint pasted at pair time pins it before the first dial
- Credentials are stored only in app-private storage encrypted with an AES-GCM key held in the Android Keystore; there is no plaintext fallback (a Keystore failure is surfaced, never worked around by writing secrets in the clear), they never appear in logs or exports, and only the certificate-fingerprint probe path ever intentionally trusts an unverified certificate — once, at pairing, with explicit user confirmation

### Detection & Alerts
- Motion detection with configurable sensitivity, detection zones, an arm schedule (time-of-day window, midnight-wrapping, plus a day-of-week mask — clear days to disarm them), and an event cooldown in seconds
- Per-zone motion attribution: each event, webhook, and MQTT alert carries the labels of the zones that fired
- Motion sessions: recurring motion is one event — one webhook, one notification, one MQTT ON, and one log entry per visit, however many episodes of motion it is made of. The session closes after the event cooldown has run out without motion, so the cooldown is the quiet time that ends an event; with object detection on, motion the gate has not verified keeps the clip running without extending the session, and the scene gets one look when its quiet time runs out (a second person arriving during lasting nuisance motion is still an alert)
- Motion-triggered recording with post-roll — one clip per session, running while motion recurs and ending a post-roll after the last of it, cut into segments at three minutes and each listed on the event — or the legacy auto-photo mode
- Object detection (ML): an on-device EfficientDet-Lite0 model (LiteRT task library, ~4.4 MB int8 model — not bundled in the APK; downloaded once on first use from the TensorFlow Hub source and SHA-256-verified into app storage) can gate motion events — when enabled, the episode's frame is classified (a second frame, about a second later, if the first shows nothing allowed) and the event is suppressed unless a person, a common pet/livestock animal, or a road vehicle is detected at or above the confidence threshold, with per-group toggles to narrow the gate to people, animals, and/or vehicles (fail-open: a missing model or a failed classification never suppresses an alert; a suppressed episode is looked at again once per cooldown while its motion lasts); detected labels ride the webhook/MQTT payloads, the event log, and the dashboard feed. The gate runs on motion detection: switching it on with motion detection off turns motion detection on with it, and turning motion detection off while it is on leaves it on but paused — which every settings surface says, with a one-tap way to turn motion back on
- Continuous recording: an NVR-style loop of chained segments (5–60 minutes) riding the existing bounded-recording machinery; segments land in the gallery like any recording and age out via the capture retention window, a manual stop pauses the loop for 60 s, and motion-triggered clips are skipped while the loop is live (the events still fire and log, without a clip link)
- Sound detection with an RMS threshold and its own per-event cooldown, plus an optional adaptive noise floor: the trigger rides above a slow moving average of the ambient level, so constant background noise (HVAC, traffic) neither masks real events nor trips the detector on its own — and an optional Record on Sound toggle starts a bounded clip (riding the motion post-roll duration) on each sound event
- Sound classification (YAMNet, opt-in): an on-device audio classifier (MediaPipe tasks-audio, ~3.9 MB model — not bundled in the APK; downloaded once on first use from the TensorFlow Hub source and SHA-256-verified into app storage) labels the audio around each sound event (smoke alarm, siren, dog bark, breaking glass, gunshot, speech…) and the class labels ride the webhook/MQTT payloads, the event log, and the dashboard feed like the ML object labels do — annotate-only by design (classification never suppresses or delays the RMS event; a missing model, an API-24- device, or a failed window just ships the event unlabeled), with a confidence threshold and a user-narrowable allow-list of security-relevant classes, plus label-stability and cooldown logic so a chirping smoke alarm retriggers sanely; requires Android 7.0+ (API 24), like the ML object gate
- Tamper detection: a power cut while streaming (a charging camera losing power) raises a tamper event — opt-in via the Tamper Detection toggle in Detection settings (off by default); the tamper response also preserves evidence — the detection-event log is flushed to disk immediately and, when backup is armed, every pending un-uploaded capture's backup is re-queued as an expedited WorkManager request that bypasses the Wi-Fi or Ethernet restriction
- Local heads-up alerts per detection event with the trigger snapshot as the big picture (opt-out; the runtime notification permission is requested when you set alerts up — the first-run guide or Settings › Setup & permissions — never unprompted), with optional quiet hours — notifications are held inside a scheduled window (webhooks, MQTT, recordings, and the event log keep firing)
- Webhook alerts (ntfy/Home Assistant/any JSON endpoint) with the trigger snapshot, triggered zone and ML class labels, and battery level embedded in the JSON payload, custom headers, and automatic retries
- MQTT alert publishing to any broker with Home Assistant discovery: motion/sound/tamper appear as `binary_sensor` entities automatically, with retained availability and a last will (offline on ungraceful loss); a motion session reads ON until it closes — the state is refreshed every 20 s while motion recurs and an explicit OFF ends it a quiet time after the last motion — see [NVR integration](docs/nvr-integration.md)
- Web Push notifications to subscribed browser dashboards: the phone encrypts each detection event per RFC 8291 (aes128gcm, ephemeral ECDH + HKDF-SHA256) and publishes it — authenticated per RFC 8292 (VAPID, ES256, key generated once on-device) — straight to the browser's push service (FCM/Mozilla autopush; no account), where the dashboard's service worker shows the notification even with the tab closed, with a notification tap focusing the dashboard; the dashboard's Web Push card subscribes the browser and carries the `pushEnabled` master toggle (detection settings on the phone carry it too), and 404/410 answers prune expired subscriptions automatically — requires the HTTPS dashboard mode (a self-signed certificate is fine, accepted once): browsers only allow push from a secure context, so plain `http://` LAN addresses hide the feature gracefully
- UnifiedPush alerts to Android receivers (publisher only, no FCM account and no extra Android dependency): the camera exposes a token-writable registration API for any UnifiedPush distributor endpoint and publishes the same RFC 8291-encrypted payload used by browser Web Push, so a paired receiver app shows detection alerts through its distributor (ntfy, NextPush, …); independent `unifiedPushEnabled` gate, per-camera VAPID, endpoint rotation via `replacedEndpoint`, 404/410 pruning, a 16-target cap, and a copyable pairing JSON in the Authentication card — see [UnifiedPush](docs/unifiedpush.md)
- On-device detection event log with a live dashboard event feed (thumbnail — the stream's frame at the trigger, or the event's own photo when no frame was retained, as on a sound event with the camera off — type, dispatched actions, zone/ML labels, and links to the event's recorded clips and its photo, each opening in the viewer and from there in the gallery) — pushed over server-sent events with an automatic polling fallback, filterable by type in the API (`?type=`), and downloadable as CSV or JSON (`GET /api/detection/events/export?format=csv|json&type=`); CSV cells that begin with a formula trigger (`=`, `+`, `-`, `@`, tab) carry an apostrophe guard so spreadsheet apps never execute exported labels; the phone app gains its own Detection Events screen (tap a detection alert to open it)
- Detection statistics at `GET /api/detection/stats`: per-type counts over 24 h / 7 d / all-time windows, a seven-day per-day series, and the most-fired zones and ML labels — lifetime counts kept since the last reset (`DELETE /api/detection/stats`), independent of the event log's retention and size cap — plus the motion pipeline's own counters since the app process started (episodes, the gate's passes, suppressions and no-verdicts, sessions, re-baselines)
- Motion diagnostics — three reads on the same detector and gate: a live overlay on the dashboard's Live stage (every changed cell of the detector's latest sample, the gate's boxes, and a cells/minimum/threshold readout, from `GET /api/detection/motion/live` polled five times a second only while shown), a Motion Diagnostics panel on the Security form (what object detection did with the motion it saw: the counters above, and a 50-entry record of suppressed episodes with a snapshot each at `GET /api/detection/suppressed`, every entry read against the settings as they stand now), and the same one-line verdict under the object-detection settings on the phone — see [Motion detection](docs/motion-detection.md)
- Recording-session timeline at `GET /api/recordings/sessions?day=YYYY-MM-DD`: the requested local day's video captures as NVR sessions with an inferred end (known duration, else the next capture's gap, else a 60 s bar) and a reconstructed trigger — `motion`/`sound` when a detection event overlaps the capture window, `manual` otherwise (continuous/scheduled origins are not recoverable historically); a missing or invalid day answers today
- Read-only diagnostics at `GET /api/system`: app version, device model, Android version, OS and process uptimes, battery detail (temperature, voltage, health), and storage usage against the configured quota
- Automatic deterrence: optional siren and torch auto-trigger on detection, with a configurable cooldown — the siren auto-stops after its duration, while the torch stays on until turned off

### Automation
- Broadcast intents for automation apps, adb, and scripts: start/stop streaming, capture a photo, start/stop recording, set torch, set siren — `com.raulshma.lenscast.action.*`, see `automation/AutomationReceiver.kt`. Optional extras: `enabled` (boolean) makes SET_TORCH/SET_SIREN set an explicit on/off state instead of toggling, and `durationSeconds` (integer) bounds a START_RECORDING clip (0–3600) or auto-stops a SET_SIREN start (a new duration command re-arms the timer, extending a running siren)
- The receiver is exported but permission-guarded: a sending app must declare `<uses-permission android:name="com.raulshma.lenscast.permission.AUTOMATION" />` — a `dangerous`-level permission, so a helper app must also request it at runtime (like camera access); it is not granted automatically at install. Senders that cannot hold permissions — Tasker/MacroDroid intent actions — can still reach it over adb: grant the permission to the shell package first (`adb shell pm grant com.android.shell com.raulshma.lenscast.permission.AUTOMATION` — the shell uid is **not** exempt from custom permissions; verified on-device) and then `adb shell am broadcast -a com.raulshma.lenscast.action.SET_TORCH --ez enabled true`. On HyperOS/MIUI devices, also enable Autostart for LensCast in the system battery settings — their background-delivery policy blocks manifest receivers even while the app is foreground without it, which would silently drop automation rules and broadcasts
- Scheduled automation rules (off by default): fully-featured if/then rules — **WHEN** a trigger, **ONLY WHEN** optional preconditions, **THEN** actions — configured in-app under **App settings → Automation** (master switch, rule cards with WHEN / ONLY WHEN / THEN summaries, and a full-screen editor with a trigger picker, catalog-driven trigger/condition/action editors whose lists reorder in place, an ALL/ANY condition toggle, a per-rule cooldown, a live rule preview, and a rotation-proof draft that asks before discarding unsaved edits; up to 16 rules with 8 conditions and 8 actions each). Ten trigger kinds: `time_of_day` (a local wall-clock minute 0–1439 plus a day mask — bit 0 = Monday … bit 6 = Sunday, 127 = every day, the arm schedule's convention), detection events (`motion_detected` / `sound_detected` / `tamper_detected`), power and light edges (`charging_changed`, `battery_level` and `illuminance` threshold crossings), streaming lifecycle (`streaming_changed`, `viewers_changed` 0↔≥1), and `app_started` (once per process). Twelve condition kinds gate any rule on live state — time window (midnight-wrapping, day-masked), charging, battery range, ambient-light range, power save, Wi-Fi, streaming, viewer range, torch, recording, thermal, motion detection — combined ALL or ANY, evaluated against a fresh sensor snapshot at fire time. The engine is an app-scoped 30 s poll for time rules plus pushed events (serialized behind one mutex, no boot receiver, no exact alarms): time rules keep their boot catch-up semantics, tunable per rule — the missed-run policy (`catch_up` = the default, stateful actions (setting convergence) catch up within 6 hours of their scheduled minute, the one moment-effect action (photo capture) only within a 10-minute grace; `skip` = at the scheduled time or not at all; `window` = fire within a per-rule window (1–1440 min, presets 5/15/30/60/180) with every action riding; deferred fires — conditions met past the scheduled minute — obey the same policy) — while event rules run immediately with all actions (no catch-up filter), gated by a per-rule persisted cooldown (0–86400 s, default 60). A persisted fire journal (`filesDir/automation/fire_journal.json`) keeps restarts and rule edits from double-firing — time rules store per-day occurrence keys, event rules store epoch-ms timestamps, and the magnitude split means switching a rule's trigger kind never wedges it. Everything is sanitized on every save path: unknown trigger kinds degrade to `time_of_day` (so old payloads decode unchanged), invalid params fold to documented defaults
- Twelve catalog-typed action types, sanitized and clamped on every save path: `camera_exposure` (ISO/exposure time, "0" = auto), `camera_ev`, `camera_zoom`, `camera_fps`, `camera_lens`, `night_vision` (`mode`: off/auto/on — the camera section's night-vision setting), `torch`, `stream`, `capture_photo`, `recording` (optional bounded duration), `siren`, and `detection` (motion/sound toggles). Camera-valued actions merge into the persisted camera settings and are applied in place with no stream interruption — only a lens switch rebinds, briefly restarting the preview/stream (flagged in the editor) — and the torch action takes an optional strength level on Android 13+ (API 33) devices with a multi-level flash (1–8; the device's real maximum wins at apply time; below that the torch is plain on/off)
- The headline recipe (the Day/Night security cam): a **Night** rule at 18:00 every day — `camera_exposure` ISO 4000 + exposure 175 ms, `torch` on at strength 1; a **Day** rule at 07:00 — `camera_exposure` ISO auto (0) + exposure auto (0), `torch` off. And an if/then rule the time-only engine could not express: **Night deterrent** — WHEN `motion_detected`, ONLY WHEN the 22:00–06:00 time window AND streaming (ALL), THEN `siren` 10 s + photo, re-fire cooldown 120 s. (The catalog bounds ISO at 0–10000 as a sanity ceiling — the reporter's 4000 fits — and the device's live sensor range always wins at apply; strength needs the API 33+ multi-level-flash hardware above.) Manual LED control and the detection coordinator's auto-siren/auto-torch deterrence are unchanged, as is the broadcast surface
- Web control: `GET/PUT /api/automation` (session-auth like `/api/settings` — viewers read-only, API tokens read-only). GET publishes the state plus three read-only catalogs — actions (ids, param kinds/bounds/defaults, catch-up class, stream-interruption flag), triggers, and conditions — so a client can render rule editors entirely from device truth; PUT takes `{enabled, rules}` wholesale, sanitizes server-side, and answers the sanitized truth. The built-in dashboard ships this today as an Automation card on its settings page — the same rule list and editor as the in-app screen, rendered generically from the published catalogs — see [Automation: If/Then Rules](docs/automation.md)
- Home-screen widget with one-tap stream start/stop and photo capture, kept honest across tile and web toggles

### Backup
- Auto-upload new captures to any WebDAV collection (Nextcloud/self-hosted) or Telegram chat (Bot API), with a Wi-Fi or Ethernet restriction and WorkManager-backed retries
- OS-level cloud backup / device transfer never carries the auth session tokens (`auth/sessions.json`) or the detection-event log (`detection_events.json` — its entries embed base64 camera snapshots); both are excluded via `backup_rules.xml` / `data_extraction_rules.xml` and stay device-only

### Self-Update
- In-app update check against GitHub releases with a SHA-256 digest + APK size integrity gate before install — verification is skipped (the update proceeds unverified) when a release omits the digest. Stable releases only by default; an opt-in **Include Beta Releases** switch in App Settings → Updates also offers GitHub pre-releases (store builds only — the F-Droid flavor has no self-updater)

### Capture
- One-tap quick photo and video capture
- Interval/time-lapse photography with configurable interval (1–3600s), total captures, JPEG quality, capture mode, and flash mode
- Scheduled video recording with quality presets (High/Medium/Low), duration limits, repeat intervals, and optional audio
- Capture history tracking persisted via DataStore
- Time-based retention: optional capture and detection-event windows in days (0 = keep forever, else the oldest entries beyond the window are deleted) swept on startup, on every media refresh, and after every append
- Storage quota: a configurable cap in MiB (100 MiB–256 GiB, default 2 GiB) on LensCast's media — the oldest captures are deleted automatically once the quota is exceeded, alongside a low-disk safety floor
- Media encryption at rest (opt-in, off by default): new photos and videos are encrypted per file with AES-256-GCM under a single hardware-backed Android Keystore key (random nonce per file, `LCE1` magic header, real `.jpg`/`.mp4` names kept). Migration-free by design — flipping the toggle never re-encrypts or decrypts existing media, because every reader sniffs the per-file header, so plaintext and encrypted captures coexist and decrypt transparently in the app gallery, the web dashboard, and `/api/media`. Documented trade-offs: while enabled, video thumbnails show a placeholder (the thumbnail decoder needs real mp4 bytes at rest — playback still works through the decrypting stream, in-app and over the web API), photos are served from a decrypted cache file for Coil, and backups upload the *decrypted* capture so the remote copy is readable evidence
- Video recording as a foreground service for reliability

### Gallery
- Grid layout with chronological sections
- Filter by media type (All, Photos, Videos)
- Selection mode for batch operations
- Full-screen media viewer with horizontal pager navigation and shared element transitions
- Video thumbnail extraction via Coil video decoder
- Share and delete capabilities
- Also accessible remotely from the Web UI with thumbnail grid and download support

### Monitoring & Power Management
- Device thermal state monitoring (Normal → Critical) with automatic quality and frame rate adaptation
- Battery level monitoring with tiered optimization: auto-reduces quality, bitrate, and resolution as battery drops
- Eco idle-fps mode (opt-in, `ecoIdleFpsEnabled`): while on battery, thermal is normal, and no stream consumer is connected, the frame rate drops to a low idle floor and live-audio encoding pauses — the first viewer, charger, or thermal event restores the full rate (with a cooldown so flapping clients can't thrash)
- Charge diagnostics for 24/7 devices: `GET /api/system` battery detail also carries the charge counter (mAh), the signed instant current (µA), and — on Android 14+ — the charge-cycle count, when the hardware reports them
- Power save mode detection and Doze mode awareness
- Wake lock management for long-duration streaming and recording sessions: the live session's partial wake lock is renewed by its 30-second poll well before its 60-minute budget lapses, so a locked device streams (and automates) indefinitely
- Keep awake (on by default, `keepAwakeEnabled`): a process-lifetime partial wake lock so the security-phone posture survives the screen locking — automation rules fire on schedule and event rules fire in the present while the app runs, no streaming required; quitting the app releases the hold, and deep doze (unplugged + stationary) still calls for the battery-optimization exemption below
- Battery optimization exemption request for uninterrupted background operation
- Stream watchdog (on by default, `watchdogEnabled`): a 5-second health loop over the live session — camera errors, a stopped server, and frame stalls — with escalating recovery (rebind use cases → restart server → full camera re-initialization, which also cures CameraX's empty "Cams:0" list after a denied-open storm) and post-recovery verification. The stall check is viewer-independent (it reads the camera-frame counter, not the viewer-fed pipeline), so an unattended mount streaming to zero clients is watched as closely as one with an audience, and a session whose camera stays policy-denied is re-armed by the session's 30-second poll instead of dying quietly in the FAILED state
- Start-from-background camera limits (platform while-in-use policy, stricter under MIUI/HyperOS): a stream started while the app is not visible — QS tile, boot resume, automation — cannot take the CAMERA/MICROPHONE foreground promotion; the promotion is denied and the camera stays dark until the app is visible again. The service falls back to its server-only promotion (keeping the process foreground and the server reachable) instead of tearing itself down, and the moment the app is opened the resume seam re-asserts the streaming promotion and the watchdog rebinds the camera — the stream heals itself within seconds. The reliable recipe for a mounted phone: start streaming once from the app, then lock; the session (and its camera) survive the lock
- Background motion/sound clips record inside the host's promotion: a *newly started* service cannot take a while-in-use foreground promotion from the background even when a camera-typed FGS is already live (measured on Android 17 / SDK 37 — "an FGS of that type is already running" is not an exemption), so an armed detector's clip runs in-process inside the surveillance/streaming promotion instead of promoting `RecordingService`. Audio rides along only when that promotion carries the MICROPHONE type; otherwise the clip degrades to silent rather than being lost

### Networking
- Network change monitoring with real-time connectivity state tracking (WiFi, Cellular, Ethernet, Bluetooth, VPN)
- Automatic stream URL generation based on device local IP
- Per-client connection statistics with throughput, latency, and frames-per-second tracking
- HTTP Range request support for video file streaming in the web gallery

---

## Beta builds

Between stable releases, signed **beta APKs** are published on the
[GitHub Releases](https://github.com/raulshma/lenscast/releases) page as
*pre-releases* (tags like `v0.2.2-beta.1`, one APK per ABI — most phones
want `arm64-v8a`). They are cut from `main` whenever something is worth
early testing, and install on your existing LensCast:

- **Same app, same signature** — a beta installs straight over stable and
  keeps your settings.
- **Beta updates are opt-in**: in App Settings → Updates, enable *Include
  Beta Releases* (GitHub/store builds only — the F-Droid flavor ships
  without the self-updater). With it on, the in-app updater also offers
  newer GitHub pre-releases; off (the default), it only sees stable
  releases.
- **You cannot return to the current stable** after installing a beta
  (Android blocks version downgrades); the next stable release upgrades
  over it cleanly and the in-app updater will offer it as usual.
- **Feedback**: open a [GitHub issue](https://github.com/raulshma/lenscast/issues)
  and mention the beta version you were on.

---

## Documentation

- [Remote access](docs/remote-access.md) — viewing the stream outside your LAN (Tailscale, WireGuard, and why port forwarding is discouraged)
- [USB streaming](docs/usb-streaming.md) — watching the stream over the phone's USB cable with one `adb forward`: no Wi-Fi network, radio-free latency
- [NVR integration](docs/nvr-integration.md) — Home Assistant (generic camera + ONVIF), VLC/ffmpeg, Frigate, and detection webhook recipes
- [RTMP push](docs/rtmp.md) — push-publishing the stream to YouTube, Twitch, nginx-rtmp, and other RTMP(S) servers
- [SRT push](docs/srt.md) — push-publishing the stream over Secure Reliable Transport (UDP) to SRT listeners
- [Automation: If/Then Rules](docs/automation.md) — WHEN / ONLY WHEN / THEN rules over time-of-day, detection, power, and streaming triggers: the Day/Night recipe, condition combinations, missed-run (catch-up) semantics, the action catalog, torch-strength requirements, and the `/api/automation` web API
- [Motion detection](docs/motion-detection.md) — how the motion detector decides (episodes, the sensitivity ladder, zones), and how to record a scene from the phone and replay it on the desk: the fixtures, their sidecars, and the tuning loop
- [UnifiedPush](docs/unifiedpush.md) — alerting an Android receiver through a UnifiedPush distributor: pairing, registration API, payload, and the `android-connector` recipe
- [High frame rate / slow motion](docs/high-frame-rate.md) — a feasibility note: why the frame-rate ceiling stays at 60 fps and what a real slow-motion implementation would take
- [Wear companion](wear/README.md) — the Wear OS module: watch-side stream toggle, photo capture, and snapshot view over the LAN API
- [F-Droid distribution](docs/fdroid.md) — how the `fdroid` flavor builds (no self-updater), the per-release auto-update flow, and the one-time fdroiddata submission
- [Contributing](CONTRIBUTING.md) — build prerequisites, test commands, architecture onboarding, and the release checklist
- [Security](SECURITY.md) — threat model, known risk envelope, and how to report vulnerabilities
- [Privacy](PRIVACY.md) — what LensCast does (and never does) with your data

---

## Tech Stack

**Android**
- Kotlin, Jetpack Compose, Material 3
- CameraX (camera2 backend), WorkManager, DataStore Preferences, NanoHTTPD
- MVVM architecture with Kotlin Coroutines and StateFlow
- Moshi for JSON serialization, Coil for image/video loading
- Custom RTSP server with H.264/H.265/AAC RTP packetization, plus a hand-rolled RTMP push publisher
- LiteRT (TensorFlow Lite task-vision) for on-device object detection; MediaPipe tasks-audio for YAMNet sound classification
- Wear OS companion module (:wear, Compose for Wear OS) talking to the same LAN HTTP API

**Web UI**
- SolidJS, Tailwind CSS v4, DaisyUI v5, Vite, TypeScript
- Built output embedded directly into Android assets at build time
- Self-hosted fonts (Inter, JetBrains Mono via Fontsource; OFL — license texts bundled at `web/public/licenses/`) so the dashboard makes no third-party font requests

---

## Requirements

- Android 6.0 (API 23) or later (ML object detection and sound classification require Android 7.0 / API 24+; the Wear companion requires Android 8.0 / API 26+)
- WiFi connection for streaming
- Camera access for local capture or QR scanning, microphone access for transmitting audio. Watching and listening require neither.
- Node.js 22+ and npm (for building the web UI)
- JDK 21 (for building the Android app — matches the Gradle daemon toolchain in `gradle/gradle-daemon-jvm.properties`)

---

## Building

<details>
<summary><strong>Prerequisites</strong></summary>

  - Android Studio or Gradle CLI
  - JDK 21
  - Node.js 22+ with npm
</details>

### Build Commands

```bash
# Build the web UI and Android app together (Gradle builds the web UI automatically)
./gradlew assembleDebug

# Or build them separately:

# 1. Build the web UI (outputs to app/src/main/assets/webui/)
cd web && npm install && npm run build

# 2. Build the Android APK
./gradlew assembleDebug

# F-Droid flavor (no self-updater, no REQUEST_INSTALL_PACKAGES)
./gradlew assembleFdroidDebug

# Build a signed release APK (requires keystore environment variables)
# KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD must be set
./gradlew assembleRelease
```

### Web UI Development

```bash
cd web
npm install
npm run dev    # Starts dev server on port 3000 with proxy to Android device
```

The Vite dev server proxies `/api`, `/stream`, `/audio`, `/snapshot`, and the `/ws` WebSocket routes to `localhost:8080` for local development against a running LensCast instance.

---

## CI/CD

The [CI workflow](.github/workflows/ci.yml) runs on pushes to main and release branches (`v*`, `release/**`) and on every pull request. It checks release numbering, runs the web UI typecheck and Vitest suite, runs JVM tests for both app flavors and Wear, runs store lint, and builds the store and Wear debug apps.

A GitHub Actions workflow (`.github/workflows/release.yml`) automates release builds:
- Triggers on pushes to `v*` or `release/**` branches, or via manual dispatch
- Runs the full test suite (web, app, wear) before any signed build
- Builds one signed **store flavor** APK per ABI (`armeabi-v7a`, `arm64-v8a`, `x86_64`). Their version codes are the x86_64 code minus 2, 1 and 0 respectively. [F-Droid](https://f-droid.org/packages/com.raulshma.lenscast/) builds and distributes the `fdroid` flavor using its [own recipe](docs/fdroid.md).
- Publishes them to a **draft** GitHub Release with automatic semantic version tagging — verify the assets, then publish
- The `versionCode`/`versionName` literals in `app/build.gradle.kts` (which F-Droid's update checker reads) must be bumped in the same release — the workflow overrides them per build via `-PversionCode`/`-PversionName` but does not rewrite the tag's literals

The [beta workflow](.github/workflows/beta.yml) publishes up to **32 betas** between stable releases. It builds the same per-ABI store APKs and publishes GitHub pre-releases tagged `v<version>-beta.<n>`. Users can opt into [beta builds](#beta-builds) in the app. F-Droid sees the previous stable version on beta tags. See [Contributing](CONTRIBUTING.md#cutting-a-beta) for branch and manual triggers.

---

## Permissions

| Permission | Purpose |
|---|---|
| `CAMERA` | Camera preview, capture and optional QR pairing |
| `RECORD_AUDIO` | Live audio streaming and video recording with audio |
| `INTERNET` | Serving the HTTP/RTSP streams |
| `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` | Detecting network connectivity and IP address |
| `CHANGE_WIFI_MULTICAST_STATE` | mDNS service discovery |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_CAMERA` / `FOREGROUND_SERVICE_MICROPHONE` | Background streaming and recording |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Keeping the camera web server and its outbound alert delivery alive between streams |
| `RECEIVE_BOOT_COMPLETED` | Starting the app and resuming streams after boot (opt-in via "Resume Streams on Boot"; the boot receiver is disabled unless that setting is on) |
| `BIND_QUICK_SETTINGS_TILE` | The stream Quick Settings tile |
| `WAKE_LOCK` | Keeping the device awake during long sessions |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Requesting Doze mode exemption |
| `SCHEDULE_EXACT_ALARM` | The dashboard App-Restart's relaunch — the exact alarm is the only foreground-service start that survives the restart's process death; Android 13+ requires the one-time "Alarms & reminders" Settings grant |
| `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` | Accessing captured media in gallery |
| `POST_NOTIFICATIONS` | Foreground service notifications and local detection alerts |
| `ACCESS_COARSE_LOCATION` | Optional EXIF GPS geotagging of photos (runtime-requested only when the setting is first enabled) |
| `REQUEST_INSTALL_PACKAGES` | Installing self-update APKs — declared only in the store flavor (the F-Droid flavor omits it) |
| `com.raulshma.lenscast.permission.AUTOMATION` | Custom permission guarding the broadcast-receiver automation API — senders must declare it and be granted it at runtime |

---

## Project Structure

```
app/src/main/java/com/raulshma/lenscast/
├── automation/      Broadcast-receiver commands, the time-of-day rule scheduler, and the in-app rule editor
├── camera/          Camera preview, controls, CameraX integration, and lens management
│   └── model/       Camera settings, state, overlay/pro-tools/self-timer policies, and lens info models
├── capture/         Photo/video capture, interval scheduling, recording service
│   ├── ml/          On-device ML object detection (LiteRT) and YAMNet sound classification
│   └── model/       Capture history and recording/detection policy models
├── gallery/         Media gallery grid, viewer with pager, and media management
├── streaming/       HTTP server, MJPEG/audio/RTSP streaming, web API controller
│   ├── model/       Web API DTOs
│   ├── web/         Web API router and per-route handlers (auth, automation, detection events, …)
│   ├── hls/         HLS playlist generation and MPEG-TS packetization (the iOS playback rung)
│   ├── ws/          WebSocket media routes (WebCodecs video, talkback)
│   ├── onvif/       ONVIF Profile S device service and WS-Discovery responder
│   ├── rtsp/        RTSP server, H.264/H.265 encoders, AAC encoder, RTP packetizers
│   ├── rtmp/        RTMP push publisher (AMF0, chunk protocol, FLV media tags)
│   ├── srt/         SRT push publisher (caller handshake, MPEG-TS muxer, ACK/NAK stats)
│   ├── webrtc/      Shared libwebrtc plumbing behind the WHEP and WHIP endpoints
│   ├── whep/        WebRTC viewer endpoint (WHEP: SDP offer/answer, session registry)
│   └── whip/        WHIP push publisher (libwebrtc offer/answer, signaling)
├── settings/        Camera settings and app settings screens with ViewModels
├── navigation/      Compose navigation graph with shared element transitions
├── core/            Power management, thermal monitoring, network monitoring, media crypto, MQTT and alert-push publishers
├── data/            DataStore settings persistence, capture history store
├── update/          In-app self-update: GitHub release check, SHA-256 integrity gate, APK install
└── ui/              Theme, shared components, and animation utilities

wear/                Wear OS companion module (watch-side remote control)
web/                 SolidJS web UI for remote control
├── src/
│   ├── components/  Dashboard components (stream, settings, overlay, gallery, etc.)
│   ├── lib/         Pure dashboard logic (timeline math, stats mapping, forecasts)
│   ├── api/         HTTP API client
│   ├── hooks/       Application state management and utilities
│   ├── i18n/        Dashboard translation catalogs (en, de, es, fr, pt-BR, ru, zh)
│   └── types.ts     TypeScript type definitions and constants
└── vite.config.ts   Build config (outputs to Android assets)
```

---

## Star History

<a href="https://www.star-history.com/#raulshma/lenscast&type=timeline&legend=top-left">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=raulshma/lenscast&type=timeline&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=raulshma/lenscast&type=timeline&legend=top-left" />
   <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=raulshma/lenscast&type=timeline&legend=top-left" />
 </picture>
</a>

---

## License

This project is licensed under the GNU General Public License v3.0 or later — see the [LICENSE](LICENSE) file for details.
