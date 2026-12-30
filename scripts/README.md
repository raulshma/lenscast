# Verification tools

## release/ — Android version codes

Both release workflows run **`release/versions.py`** from the repository
root with the complete tag history. See [CONTRIBUTING.md](../CONTRIBUTING.md)
for local usage. CI runs `python3 -m unittest discover -s scripts/release`
against temporary Git repositories. The device and web tools below are
for local testing.

## device/ — stream verification on a device round

From the repository root, run `scripts/device/check-neon.sh "$serial"`
on an arm64 Android device after building the store debug APK. An optional
second argument selects another APK. The script extracts the packaged
rotation library, compares both turns against a scalar reference through
4K (including portrait and uneven worker splits), verifies 1080p to 1440p
enlargement, checks chroma packing with shared and independent planes, and rejects
invalid buffers. It uses the SDK's D8 and the device's
`app_process64` with synthetic data. It requires no camera permissions
or app installation.

**`device/check-timeline.py`** verifies event jumps against an unauthenticated
development camera with saved continuous footage. Forward the camera port
with `adb -s "$serial" forward tcp:18081 tcp:8080`, then run
`python3 scripts/device/check-timeline.py http://localhost:18081 --minimum 2`.
Use `--day YYYY-MM-DD` for a previous camera day. It checks marker identity,
day bounds and offsets, requests byte ranges and uses FFmpeg to decode one
frame per requested jump without saving images. Check the visible capture
time separately against a reference clock to measure real-world accuracy.

**`device/sps_dimensions.py`** decodes coded width/height out of an H.264
SPS NAL unit (hex, base64 from an RTSP `sprop-parameter-sets`, or Annex-B
file). Wire-level proof of what the encoder is emitting, next to the
hub's own dimension logcat lines. `--selftest` runs the built-in vectors.
See [docs/device-testing.md](../docs/device-testing.md) for the full
drive-and-observe recipe.

## web/ — console without a device

Debugging web-console CSS/layout doesn't need a phone: **`web/mock-api.cjs`**
is a zero-dependency mock of the API surface the UI boots against, and
**`web/web-e2e.cjs`** drives the real app from `vite dev` in headless
Chromium — measuring every inspector switch across a column-width sweep,
screenshotting, and exiting nonzero on any broken geometry.

```bash
cd scripts/web && npm install        # once (playwright-core)

# terminal 1
node scripts/web/mock-api.cjs        # :8099 (never :8080 — that's the device's port)

# terminal 2 — from web/
DEV_API_ORIGIN=http://localhost:8099 npm run dev

# terminal 3
node scripts/web/web-e2e.cjs                      # default width sweep
node scripts/web/web-e2e.cjs --widths=340,380     # or your own
```

For a different regression, keep the boot flow and width sweep in
`web-e2e.cjs` and replace the `measure` check. The exit code tracks
geometry only — console 404s from unmocked routes are expected noise.
The boot surface the mock serves (auth, settings, status, ui/layout,
lenses, SSE events) is what the app needs to reach the Live view with the
Streaming & Links preset; unknown routes 404 loudly, so extend it when the
app grows new boot reads.

The mock also serves the reads behind the Detection view's motion
diagnostics — the detector's live sample, the detection stats with the
gate's counters, the record of suppressed episodes (DELETE empties it) and
each entry's snapshot — straight from `web/contract/*.json`, the fixtures
the Kotlin, DTO and web tests pin, and with object detection switched on
in its settings so the Security form stands the diagnostics up.
