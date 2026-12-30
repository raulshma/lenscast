# Device testing: drive and observe over HTTP

The connected device is a test rig. Install a build (see the
[install walkthrough](../CONTRIBUTING.md#install-on-a-connected-device)),
launch it, then drive the camera and streams through its web server and
watch the results from the host — no manual tapping. This page is the
drive-and-observe recipe: the facts every on-device validation session
needs before its first `curl`.

## Check Viewer mode

Use a second Android device with camera and microphone access denied. On
a fresh install choose **Use as viewer**. The Devices screen should open
without either permission dialog, and the viewing phone should have no
local camera listener on port 8080. On a phone already set up as a camera,
switch modes from **Devices**. An existing broadcast should continue.

1. On the camera enable HTTPS, web streaming and live audio. Pair from the
   viewing phone by discovery or manual address. Leave the fingerprint
   field empty to exercise automatic detection. Compare the displayed
   fingerprint with Connect on the camera before accepting. Tap **Save**.
   Check that **Certificate pinned** and the role fit on the device card.
   Repeat with a pasted HTTPS URL that has no fingerprint. Both entries
   should still show **Certificate pinned** after restarting the app.
2. Open the device. Check for one `/stream.ts` connection on the camera,
   no separate `/audio`, and muted playback. Tap the speaker and clap in
   frame. Check sync on a fresh join, after more than 12 seconds and after
   a reconnect. Tap the picture twice to hide and show controls. With a
   camera version that returns 404 for `/stream.ts`, check that the viewer
   loads `/hls/playlist.m3u8` and the speaker still controls the audio.
3. Interrupt Wi-Fi, restore it, and confirm playback resumes. A credential
   refusal or changed certificate should stop automatic retries. Press
   Back to reach Devices. Open the camera again, stop the viewing app and
   relaunch it. The same picture should open muted. Remove the camera
   and relaunch again to verify that Devices stays open.
4. Switch back with **Use this phone as a camera**. Check that the camera
   setup or dashboard opens and the web server starts.

## Viewer recovery and editing (issue #48)

Use a trusted LAN for plain RTSP. Record the original mode, resolution,
audio and running outputs first. Keep the paired camera and restore those
settings after the checks.

1. From Devices → Edit, change only the playback mode to RTSP and save.
   Try a connection test with an unreachable address. Cancel during the
   probe, then verify the draft stays editable. Restore the original address
   before saving. Changed connection details should require a successful
   test. A failed test of an unchanged address still allows local edits.
2. Open the dashboard as an admin. Drag a remote slider, release, reopen
   settings and check the value on the camera. Expect one submitted edit.
   Simulate a failed write and check that the notice is dismissible and the
   next successful change persists. Verify a viewer-role pairing remains
   read-only for device settings.
3. On the camera, switch the RTSP tier from 720p to 1080p and back ten
   times. Wait for a rendered frame after each switch. Repeat with audio
   off. Check the viewer info dimensions and the main SDP SPS, allowing
   for portrait rotation. Try joining during restart and once fully settled.
   A short interruption should heal automatically. Leaving RTSP off should
   give a manual Retry option. Check /sub separately.
4. In both Auto and RTSP, compare first connection, Home and resume, Back
   and reselect, and a cold relaunch. Check the viewer logs below, look for
   one media session per feed, and check for orphan clients after exit.
   Export diagnostics from Devices immediately after a failure. Attempt
   numbers restart with the viewer process.

## Reach the server

```bash
adb shell monkey -p com.raulshma.lenscast 1     # launch the app
adb shell ip -f inet addr show wlan0            # the device's LAN IP
curl -s http://<device-ip>:8080/api/auth/status # {"required":false} on a dev device
```

The server listens on **:8080** by default (port changes, auth modes, and
remote tunnels are [remote-access](remote-access.md)'s territory). With
auth off, reads are open. With auth on, log in once and reuse the session
cookie, or arm the API token and send `Authorization: Bearer <token>`
(coverage in [remote-access](remote-access.md)).

## Writes: the CSRF gate

State-changing POSTs/PUTs must prove same-origin: a matching `Origin`
header, the `X-Requested-With: <any>` marker (accepted from any value), or
an API token (token requests skip the check entirely). A bare curl fails
the gate even when auth is off — always send the header from scripts:

```bash
curl -s -X POST -H "X-Requested-With: curl" \
    http://<device-ip>:8080/api/stream/start
```

The mechanism's full story lives in
[usb-streaming](usb-streaming.md) ("Scripting the API through a forward").

## The surface you'll actually use

| Route | Notes |
|---|---|
| `GET /api/status` | the read-everything snapshot (`torchOn`, streaming lanes, fps, …). Field names are pinned by `web/contract/status.json` |
| `GET` / `PUT /api/settings` | **section-level merge**: send only the section you're changing (`{"camera": {…}}`); fields the section omits keep their stored values. The settings DTO carries **no torch fields** by contract — torch writes ride `/api/camera/torch` so the convergence policy sees explicit intent |
| `POST /api/stream/start` / `…/stop` | all lanes at once; `/api/stream/web/start`, `/api/stream/rtsp/start`, … drive one lane |
| `POST /api/camera/torch` | body `{"enabled": <bool>}` — the live torch lever |
| `POST /api/system/reset-camera` | unbind + rebind; the lever for "what does a fresh session bake" questions |
| `POST /api/system/restart?mode=soft` | in-process soft-restart ladder, keeps the foreground camera standing; no/other `mode` is the deep restart (Android 11+ blocks background camera until the app is foregrounded) |
| `POST /api/detection/capture?seconds=20` / `…/capture/stop` | record what the motion detector sees, for an off-phone replay — [Capturing what the detector sees](#capturing-what-the-detector-sees) |
| `GET /api/detection/motion/live` | the detector's latest sample, for the live overlay: the changed-cell mask (bit-packed, base64), the counts and the threshold it was judged by — `stale` when no sample landed within two seconds |
| `GET /api/detection/stats` | the lifetime detection statistics (kept by their own store since the last reset — the event log's retention and size cap do not reach them) plus the motion pipeline's own counters (`motion`): episodes, the gate's three outcomes, sessions and re-baselines since the app started |
| `DELETE /api/detection/stats` | reset the statistics to zero; the event log keeps its events (admin) |
| `GET /api/detection/events` | the on-device event log, newest first (`?type=`, `?limit=`): each event's snapshot, dispatched actions, linked clips, and — once its auto-photo saved — `photoId` / `photoFileName`; `DELETE` clears it |
| `GET /api/detection/suppressed` | the rolling record of episodes the ML gate suppressed, newest first — what each one's last frame saw, and a snapshot at `/{id}/snapshot`; `DELETE` clears it |

Streams to watch on the wire:

| URL | What it is |
|---|---|
| `http://<ip>:8080/stream` | MJPEG live stream — endless multipart, so always curl with `--max-time` |
| `http://<ip>:8080/stream.ts` | Muxed MPEG-TS live stream (video + AAC) — endless chunked body, same `--max-time` rule |
| `http://<ip>:8080/snapshot` | one JPEG frame |
| `http://<ip>:8080/hls/playlist.m3u8` | HLS playlist + `/hls/seg*.ts` segments |
| `rtsp://<ip>:8554/stream` | RTSP — `DESCRIBE` returns SDP carrying the SPS in `sprop-parameter-sets` |
| `ws://<ip>:8080/ws/video` | WebCodecs video route (cookie-auth gated; open when auth is off) |

## Observing results

**logcat is the primary observable** — the components narrate their own
decisions, and the hub's dimension lines are the dimension truth:

```bash
adb logcat -c && adb logcat | grep -E 'EncodedStreamHub|CameraService|StreamingManager'
#   EncodedStreamHub: "Encoded stream started (h264 1080x1920; …)"
#                     "Encoder reconfigured to 1920x1080 (h264)"
adb logcat -d | grep -E 'AndroidRuntime|FATAL'   # crash sweep at the end
```

- **Dimensions / orientation flip**: the `Encoded stream started` /
  `Encoder reconfigured to W×H` logcat lines; for wire-level proof, decode
  the SPS from an RTSP `DESCRIBE` with `scripts/device/sps_dimensions.py`.
- **HLS reconfigures**: poll the playlist for `#EXT-X-DISCONTINUITY` — it
  lands at the first keyframe after an encoder reconfigure.
- **Input vs output** — compare `camera.frameRate` in settings with
  `sessionMaxFps` in status (the bound target range ceiling) and measured
  `encodedStream.fps`. Compare `analysisSize` with the encoded dimensions,
  allowing for rotation. A 2160p encoder can upscale a smaller camera input.
  Check `encodedStream.targetBitrateKbps` with encoded adaptation off.
  Expect 8000 for 2160p, 4000 for 1440p and 2000 on returning to 1080p
  or lower. Compare `measuredBitrateKbps` after startup. The network
  rating measures delivery and cannot establish visual fidelity.
  Use UHD capture for 1440p and 2160p tests. Check rendered FPS and drops
  in Viewer details as well, since the decoder may have a lower limit.
  On the POCO F1, native UHD required `camera.resolution=UHD_4K` with
  `streaming.rtspResolution=2160p`, `streaming.photoResolution=MATCH_STREAM`
  and `streaming.photoAspectRatio=R16_9`. Verify `analysisSize=3840x2160`
  during playback. The 1440p tier still used 1920×1080 input on this phone.
  Restore the original photo settings afterward, since Match Stream also
  limits still photo resolution.
- **MJPEG fps**: count frames over a timed window:
  `curl -s --max-time 10 http://<ip>:8080/stream | grep -c 'Content-Length'`
- **Torch**: `torchOn` in `/api/status`; hardware flips surface in logcat
  (framework `onTorchStatusChanged` lines).
- **Motion episodes**: `adb logcat -s MotionDetector` — one line when an
  episode opens (changed cells against the minimum area, the threshold, the
  peak, the zones) and one when it closes.
- **The ML gate**: `adb logcat -s DetectionCoordinator` — one
  `ML gate look: person 0.91 [0.31,0.20,0.55,0.88]` line per classified
  frame (label, confidence, and the box in upright picture fractions — how
  the boxes are checked upright), and `Motion event suppressed by ML gate`
  when a look ends in a suppression. The verdicts are counted in
  `GET /api/detection/stats` and each suppression is on
  `GET /api/detection/suppressed` — see
  [Seeing what the detector sees](motion-detection.md#seeing-what-the-detector-sees).
- **An event's thumbnail and photo**: an event recorded with no snapshot
  says why — `adb logcat -s DetectionCoordinator` shows `Event recorded
  without a snapshot: no camera frame retained` (or `no streaming manager`,
  or `the retained frame could not be encoded`). Once the event's
  auto-photo saves, its row on `GET /api/detection/events` carries
  `photoId` / `photoFileName`, and `snapshotJpegBase64` filled from that
  photo when no frame was retained; the SSE stream
  (`/api/detection/events/stream`) pushes the updated event.
- **Restore state when done**: snapshot `/api/settings` before mutating,
  PUT it back, and stop lanes you started — device-testing sessions share
  the phone with its owner.

## Background recording and event linkage (issue #30)

Use a camera with a working live stream and a second device as the viewer.
Save the initial settings and running outputs. Use a scene without private
content and keep any external alert destinations disabled during the test.

1. Arm motion recording while LensCast is visible, press Home and trigger
   motion. Check that the viewer continues receiving frames. In
   `GET /api/detection/events`, the event should have no recording action
   until the file is saved. Check the final clip name and media ID against
   the playable file. Repeat with pre-roll enabled.
2. Start a bounded recording with detection off while streaming, then stop
   the stream mid-clip. Inspect `adb shell dumpsys activity services
   com.raulshma.lenscast`. The runtime service should retain the camera
   foreground type until finalization. With only the server left running,
   it should return to server-only mode afterward.
3. Repeat with camera-only foreground access. If Android refuses the
   microphone request, verify that the clip still plays without audio.
   A failed video start must leave the live stream running and the event
   unlinked even if another video is saved immediately afterward.
4. Restore settings and running outputs. Remove only the test captures.

## Capturing what the detector sees

The motion-capture route records every sample the motion detector takes —
the luma grid and, by default, the raw Y plane under it — so a scene can be
replayed through the detector off the phone
([Motion detection](motion-detection.md)). It changes no setting, fires no
alert, and needs only a running camera: motion detection itself can be off.

```bash
# start a 20 s capture — seconds 1–30, 10 by default; rawPlanes true by default
curl -s -X POST -H "X-Requested-With: curl" \
    "http://<device-ip>:8080/api/detection/capture?seconds=20"
# {"success":true,"state":"started","seconds":20,"rawPlanes":true}   — at once

# … stage the scene …

curl -s -X POST -H "X-Requested-With: curl" \
    "http://<device-ip>:8080/api/detection/capture/stop"
```

The stop answers how the capture landed on disk:

```json
{
  "success": true,
  "state": "stopped",
  "rawPlanes": true,
  "cols": 160,
  "rows": 90,
  "rotation": 90,
  "fileName": "motion-capture-20261204-101500.lcmo",
  "samples": 100,
  "bytes": 93601713,
  "droppedSamples": 0
}
```

- A start replaces any capture still running. A capture also ends by itself
  at its length limit, or two seconds after its frames stop — when the
  camera stops. `stop` then reports the last capture instead, and a capture
  that recorded nothing answers `success: false` with the reason (a camera
  that never ran gives `no frames arrived`).
- `droppedSamples` counts frames the writer could not keep up with; the
  file has a gap there.
- `rawPlanes=false` records the grids alone — 0.15 MB per second instead of
  about 9. That is enough to replay the detector as it is; keep the raw
  planes to re-sample the frames, after a grid or sampler change.
- A viewer session cannot call either route; an admin session or an API
  token can. The cache directory keeps the newest five captures within
  256 MiB.

The file is in the app's private cache, so pull it through `run-as` — which
Android allows on a debug build only:

```bash
adb exec-out run-as com.raulshma.lenscast \
    cat cache/motion-capture/motion-capture-20261204-101500.lcmo > night-door.lcmo
```

Then replay it on the desk, and cut the stretch that matters into a
fixture with its sidecar:

```bash
./gradlew -q :app:replayMotionCapture -PmotionCapture=night-door.lcmo
./gradlew -q :app:deriveMotionFixture -PmotionCapture=night-door.lcmo \
    -Pfixture=app/src/test/resources/motion/night-door.lcmf -Pfrom=12 -Pto=25
```

## Measure viewer performance

Use the same camera, scene, network, frame rate and output tier for each
run. Test an idle camera and a second join to a running encoder separately.
For TS, HLS and RTSP, collect debug viewer logs from before opening the
feed until after closing it.

```bash
adb -s "$viewer" logcat -v time LiveViewerPlayer:D '*:S'
```

`firstFrameMs` measures one player attempt through Media3's first rendered
frame callback. A fallback starts a new attempt. Each rebuffer log gives
elapsed time since the attempt started. Pair it with the next `recoveredMs`
in that attempt for time spent buffering before READY. Both lines include
Media3's `bufferedMs` estimate. A failed or closed attempt can lack a
recovery line. Decoder shutdown reports rendered,
dropped and skipped buffers for that decoder. A decoder change starts
another set of counters. UI redraws can differ from decoded video frames.

For an idle stream, distinguish an open local camera preview from a
headless start. With the camera screen visible, wait for the new camera
settings to bind before joining. Check the camera's CameraService logs
for `Streaming retained open preview session` between viewer demand and
first frame. After playback starts, background the camera app and verify
that encoded FPS and viewer frames continue. Return to the camera screen
while playback continues. Check the local preview for moving video and
look for `onActivityResume: reattached streaming preview surface` without
a new `sessionBound`. Check Viewer for rebuffer events around the return.
Also navigate away from the camera screen during playback, then return.
Check for `stopPreview: kept streaming session without a view` followed by
`startPreview: reattached streaming preview surface` or the resume variant.
Verify that `analysisSize` stays constant across the transition. The encoded
dimensions alone can hide a lower-resolution camera feed being upscaled.
A closed camera still needs a full bind. Record these cases separately.

For glass-to-glass delay, open [the local clock](../scripts/device/latency-clock.html)
on a display facing the camera. Place the viewer next to that display,
outside the camera's view. Read both clocks at the same instant using a
third camera in slow motion, framing only the digits. Subtract the delayed
reading from the live one. Repeat at least ten times and report the median
and range. Refresh, exposure and rolling shutter limit precision. Avoid
comparing independently started clocks on separate devices.

For a thermal run, sample both devices before, during and after playback.
Record the camera's `/api/status` thermal field, encoded FPS and bitrate
alongside the viewer counters. Android versions that support thermalservice
also report the device thermal status. Battery temperature is in tenths of
a degree Celsius and is a separate measurement from processor temperature.

```bash
for phone in "$camera" "$viewer"; do
  adb -s "$phone" shell 'date; dumpsys thermalservice | grep "Thermal Status"; dumpsys battery | grep temperature'
done
```

Keep power and charging conditions consistent. Stop the stream after the
run and verify idle status. Short samples establish a baseline only.

## Profile the camera frame path

On a debug camera build, run this in Bash before starting playback.
Press Ctrl+C after closing the feed. The subshell restores the log setting.

```bash
(
  previous=$(adb -s "$camera" shell getprop log.tag.LensFrameTime) || exit 1
  trap 'adb -s "$camera" shell "setprop log.tag.LensFrameTime \"$previous\""' EXIT
  adb -s "$camera" shell setprop log.tag.LensFrameTime DEBUG || exit 1
  adb -s "$camera" logcat -T 1 -v threadtime LensFrameTime:D '*:S'
)
```

Use a single main stream with the sub-stream off. Keep the input size,
rotation and encoded tier fixed during each sample. Each stage reports its
own sample count, window length in milliseconds, and mean and maximum
wall time in microseconds. Ignore windows spanning startup or a rebind.
Weight means by sample count when combining windows.

- `camera.copy` times successful plane copies into the pending slot.
  This includes direct chroma packing on compatible arm64 cameras.
  `camera.nv21` times remaining conversion on the separate worker and
  should be near zero when the slot already contains a complete frame.
- `encoded.wait` measures time from offer to consumption for surviving
  frames. The queue replaces older pending frames under load.
- `encoded.transform` covers rotation and scaling. `encoded.overlay`
  appears only when compositing runs.
- `encoded.submit` includes `codec.dequeue`, `codec.copy` (including
  input format conversion) and `codec.queue`. Hardware output arrives
  asynchronously.
- `encoded.output gapMs` flags pauses of at least 150 ms between encoded
  video callbacks before fan-out. Compare with preview events on the
  camera phone. Allow for clock skew when matching Viewer logs.

Compare the serial transform, overlay and submit times with the frame
budget (33.3 ms at 30 fps). Camera work can overlap them. Use viewer
counters separately to check playback.
