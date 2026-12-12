# Motion detection

How LensCast decides that something is moving — and where — what each
security setting does to that decision, and how to record a real scene from
the phone and replay it on the desk through the same detector code.

## How a motion event is made

Detection has two stages. The **motion detector** answers a cheap question
ten times a second on the phone: did enough of the picture change against
the recent past? When the answer is yes for long enough, an *episode* opens
and **one event fires**. The **ML object-detection gate**
(`mlDetectionEnabled`, off by default) then looks at the episode before it
alerts. The episode's frame is classified, and unless it shows an allowed
class — a person, an animal, a road vehicle — at or above the confidence
threshold, a second frame is taken about a second later. The event is
dropped only when **both** frames come back empty; an allowed class on
either one alerts at once. A dropped episode is not forgotten: while its
motion lasts, the gate looks again at most once per cooldown, and an allowed
class seen then alerts. A missing model or a failed classification never
holds an alert back.

An alert opens a **motion session**, and the session — not the episode — is
the event everything downstream sees. The episodes that follow inside it are
its own motion: someone walking around in view is one event, one webhook,
one notification, and one clip that runs on with every episode of theirs,
where before it was an alert and a clip per cooldown window. The session
closes once the **event cooldown** has run out without motion, and the next
motion after that opens a new one. With the gate on, the session trusts only
the gate's verdicts: an episode arriving inside it is held without a look
and keeps the clip running, but does not move the session's deadline. So a
session ends a cooldown after the last motion the gate passed — a tree
swaying after someone has walked through is not an hour-long event — and
when that deadline comes due on motion the gate never ruled on, the scene
gets one look: a pass keeps the session, a miss ends it, and a second
person arriving while the tree sways is still seen.

### What the detector sees

Every 100 ms, whatever the stream's frame rate, the newest analysis frame
is reduced to a **luma grid**: the upright picture cut into 160 × 90 cells
(16:9 and wider) or 120 × 90 (4:3), each the mean of a sparse 4×4 box of
pixels — 8 px cells at the 720p analysis size. Rotation is applied while
sampling, so no rotated copy of the frame is ever made and the grid already
is the picture the viewer sees. That is why a detection zone, drawn on that
picture in the web console, addresses the grid directly.

### What counts as changed

Every cell is tracked against two running backgrounds of itself: the
**slow** background (20 s time constant) is the scene, and the **fast**
background (2 s time constant) is the recent past. Each sample:

1. measures the frame-wide shift — the median of every cell's distance from
   the slow background — and removes it, so a passing cloud or the
   auto-exposure moving the whole picture together is not motion;
2. measures the frame's noise around that shift — the median absolute
   deviation — and sets the sample's **threshold** to the larger of 12 luma
   and four robust standard deviations of it (4 × 1.4826 × MAD), capped at
   40;
3. marks a cell **changed** when it stands at least that threshold away from
   *both* backgrounds, shift removed.

The pair is the detector's memory. Someone who walks in and stands still
stays changed against the slow background, and the fast background is what
forgets them — for a strongly contrasting figure that takes about five
seconds. When more than 60 % of the grid changes in one sample — a knocked
camera, a light switched on — both backgrounds are re-seeded on the spot
and nothing is reported from that sample.

### From changed cells to an event

A sample is a **hit** when the changed cells inside **one enabled main
zone** reach the sensitivity's **minimum area**; with no zone drawn, the
whole grid counts. A main zone may be several disconnected sub-regions
(issue #36) — its sub-regions sum as one unit, but main zones are judged
independently and never sum across each other, so motion spread thin over
two zones is not a hit even when the total would clear the minimum. Hits
become episodes: 2 hits in 3 samples open one, and 3 quiet samples in a row
close it. **An episode is reported once, as it opens**,
carrying:

- `value` — the episode's **peak**: how far the most-changed cell stood from
  the slow background, in luma units (0–255), in the sample that opened it;
- `zones` — every zone holding at least a quarter of the minimum area, in
  the order they are listed; when the change is spread thinner than that,
  the one zone holding the most.

The episode then belongs to the Detection Coordinator, which applies the arm
schedule, the motion session, the cooldown, and the ML gate before anything
is alerted or recorded. Inside an open session an episode only holds the
session and runs its clip on. With no session open, the cooldown is claimed
as the episode arrives: one inside the gap since the last event is dropped
and does not extend it; one outside it starts the next gap even if the ML
gate then drops it. A re-check that lets a dropped episode through opens a
session and starts the gap over from itself. Episodes arrive close together
when the cooldown is short; if one is admitted while the gate is still
looking at the last, it takes that look over rather than passing
unlooked-at — one alert, labelled by the frame, not a second one shipped
blind.

## What the settings do

| Setting | Effect |
|---|---|
| Motion detection | Arms the detector. Switching it on re-seeds the backgrounds, so the first sample after is a baseline and cannot fire. Changing the sensitivity or the zones while it is on disturbs nothing. |
| Sensitivity | The minimum area a hit needs — see the ladder below. Higher means smaller changes count. |
| Detection zones | Only changed cells inside an enabled main zone count toward that zone's minimum area, and only zones holding a share of it are named. A main zone is one or more disconnected sub-region polygons (rectangles included) sharing a label and colour in the editor. |
| Event cooldown | The **quiet time** that ends a motion session: the session closes when this long has passed without motion, and the motion after it is a new event. It is also the least gap between two events. |
| Pre-roll | How many seconds (`0..15`, default `0`) before a trigger are kept in memory via the shared stream encoder (`EncodedPreRollBuffer`) and prepended when a motion or sound clip starts; `0` uses CameraX `VideoCapture`. |
| Post-roll | How long a motion clip runs on after the last motion — within a session, the clip follows every episode and ends this long after the final one (5 s at the shortest; a clip that would pass 3 minutes is cut into segments). |
| Arm schedule | Outside the armed window the coordinator dispatches no motion event. |
| ML object detection | An episode alerts only if one of two frames, about a second apart, shows an allowed class. A dropped episode is looked at again once per cooldown while its motion lasts. A missing model or a failed classification never suppresses an alert. Inside an open session a pass holds it and a drop closes it, and at the session's quiet time the scene gets one look. The gate runs on motion detection — it only ever sees the detector's episodes — so switching it on with motion detection off turns motion detection on too, and turning motion detection off while it is on leaves it on but paused, which every settings surface (the phone, a paired camera's console, both dashboard UIs) says with a one-tap way to turn motion back on. |

Sensitivity is stored as a percentage and mapped to a number of changed
cells, in a straight line through three points:

| Slider | 0 | 10 | 20 | 30 | 40 | 50 | 70 | 90 | 100 |
|---|---|---|---|---|---|---|---|---|---|
| Cells a hit needs | 60 | 49 | 38 | 28 | 17 | 6 | 4 | 3 | 2 |

The default sits at the knee: the lower half of the slider runs from 60
cells down to 6, the upper half only from 6 to 2. At 160 × 90 one cell is
1/14 400 of the picture, so the default's six cells are a small, distant
object — the far-off animal in the fixtures below changes 14–16 cells per
sample and is seen — while a person crossing a room is caught even at the
deaf end.

## Where a clip records, and what it can carry

A clip that starts while the app is **not visible** — the whole point of a
mounted security phone — cannot promote a service of its own. On stock
Android a while-in-use `startForeground` is refused for a *newly started*
service when the app is in the background: the service start is allowed (the
UID is already in a foreground state) but its while-in-use allowance is not,
so `RecordingService`'s CAMERA promotion throws `SecurityException` and the
clip is lost. An **already-foreground** service may be re-typed freely.
Measured on Android 17 / SDK 37 (Galaxy S24 FE, `user` build): a new
service's CAMERA and CAMERA|MICROPHONE promotions were both refused from the
background, while the runtime host re-typed to CAMERA and then
CAMERA|MICROPHONE from the same state without trouble. "An FGS of that type
is already running" is *not* an exemption.

So an armed detector's clip runs **inside the host's own promotion** — no
Intent, no second `startForeground`, an ordinary notification on the
recording slot — whenever the host holds camera-typed standing, which
surveillance and streaming both do. The standing is read per start, so a
host that promotes mid-session routes the very next clip through it. Without
host standing (a recording started with no armed detector and no stream),
the service path is still what runs.

That leaves one thing the host decides: the microphone. A hosted clip can
only capture audio if the host's promotion carries the MICROPHONE type, so
the take claims the mic, asks the host to re-promote, and waits (2 s at most)
for the standing to land. Measured on the same device: the re-typing from
`CAMERA` to `CAMERA|MICROPHONE` is allowed from the background, so the clip
records with audio. When the standing cannot be gained the take **degrades to
a silent clip** rather than being lost — a silent clip still records the
event.

## What replaced what

The detector was replaced whole; there is no switch back to the old one. It
compared an 8 × 6 tile grid with the previous frame's and fired whenever a
single tile moved more than a threshold the slider scaled (24 luma at the
deaf end down to 4). Stored settings are untouched — same keys, ranges, and
defaults — but two of them feed a different decision now:

- **the slider** used to scale a threshold and now sets a minimum area. A
  camera tuned on the old slider deserves a fresh look.
- **the event `value`** used to be a frame-to-frame tile delta and is now the
  episode's peak. An automation that compares it against a number needs the
  new scale — see [NVR integration](nvr-integration.md).

A moving object is one event per visit now: the episodes a visit is made of
belong to one motion session, where it used to be an event per cooldown
window.

## Watching the gate on the phone

Every frame the gate classifies is one log line under the
`DetectionCoordinator` tag:

```text
ML gate look: person 0.91 [0.31,0.20,0.55,0.88] cat 0.44
Motion event suppressed by ML gate (two frames, no allowed class at/above threshold)
```

A look lists up to three detections, each with its label, its confidence,
and its box as `left, top, right, bottom` — fractions of the upright
picture, measured from its top-left corner. A look that missed lists
everything the detector saw, whatever its score, so `cat 0.44` is a miss at
the default 60 % floor. Two misses in a row log the suppression; the next
look, a cooldown later, is the re-check.

```sh
adb logcat -s DetectionCoordinator:D ObjectDetectionEngine:I
```

The boxes are how the picture is checked upright on a new mount. Someone
standing at the left of the streamed picture should report a box whose
`left` is near 0, with `top` well above `bottom`. A box that lies on its
side, or sits where the picture's opposite corner is, means the rotation
handed to the gate is wrong.

## Seeing what the detector sees

The log is not the only way in. Three surfaces show the same detector and
the same gate from outside the phone.

### The live overlay

The dashboard's **Live** stage has a **Motion** button in its bar. On, it
draws what the detector sees right now over the picture: every changed cell
of its latest sample, the gate's boxes when it has ruled on a frame, and a
readout of the sample's own numbers — the cells it counts, the minimum they
are judged by, and the threshold. It is the tuning panel's eye: whether a
zone takes the motion it was drawn for, where the minimum area is clearing,
how noisy the sensor is tonight. A **motion-zone** edit has the overlay on
by itself for as long as it runs, because the cells are what the zones are
drawn against — the zone editor needs no switch.

It reads `GET /api/detection/motion/live` five times a second, and only
while it is on: the read is a sample the detector already keeps, with no
work on its frame path. The changed cells come bit-packed and base64
(1,800 bytes for a 160 × 90 grid, row-major from the upright picture's
top-left). The overlay lines up with the picture only on the **MJPEG** rung
— the one player that paints the whole frame the detector's grid covers,
where WebRTC, HLS, and WebCodecs centre-crop it — and on another rung it
says so rather than drawing cells in the wrong place. A sample older than
two seconds (motion detection off, the camera stopped) is marked `stale`:
nothing of it is drawn and the overlay reports no recent sample, so it
never shows motion that is no longer there.

### The Security panel's diagnostics

On the dashboard's **Security** panel, under the object-detection settings,
**Motion Diagnostics** says what object detection has done with the motion
it saw since the app started. A banner leads with the one thing worth acting
on, worst first:

- **No verdict** — episodes went out as alerts with no verdict of the
  gate's (no model, a failed inference, no frame): unchecked. Check the
  model is ready.
- **Suppressed** — the gate kept episodes off the log: two frames in a row
  held nothing it alerts on at or above the minimum confidence. If one of
  them should have alerted, lower the minimum confidence or switch a class
  on.
- **Let through** — the gate ruled and passed episodes. Nothing to change.

The first two are independent and both are said when both happened; with
neither, a pass is good news; and until the gate has ruled on anything —
motion off, or a quiet scene — there is nothing to say.

Six counters stand under the banner, from the `motion` block of `GET
/api/detection/stats`. They count since the app process started, so they
include motion that never became an event:

| Counter | What it counts |
|---|---|
| Motion episodes | Episodes the detector reported |
| Let through | Episodes the gate passed on an allowed class at or above the floor |
| Suppressed | Episodes the gate kept back — two frames with nothing allowed |
| No verdict | Episodes that passed with no verdict from the gate |
| Sessions | Motion sessions that opened — one event each |
| Re-baselines | Samples that re-seeded both backgrounds because most of the grid changed at once |

**Suppressed by Object Detection** lists the record the phone keeps of
those episodes, newest first — up to 50, each with every label and score of
the gate's last frame, the zones, the changed cells and threshold at the
trigger, and a snapshot (`GET /api/detection/suppressed`). A suppressed
episode never alerts and never reaches the event log, so without the record
a deaf detector and a gate doing its job on the wrong things look the same.
Each entry is read against the settings **as they stand now**, so a miss the
form has since fixed says so instead of explaining one that is no longer
being made: nothing recognised, a label object detection does not alert on,
a class that is switched off, a score under the minimum confidence, or one
that would alert now. **Clear the Record** empties it, snapshots included.

### On the phone

Under **Object Detection (ML)** in the camera's own settings, one line
gives the banner's read over the same counters — a missing verdict in the
error colour. A paired camera's console shows the same line, read from the
stats route.

### What an event carries

A motion event carries its diagnosis with it, into the event log and the
webhook and MQTT payloads: `changedCells` and `threshold` at the trigger,
how the gate ruled (`gateOutcome`: `passed`, `no_verdict`, or `off`) and why
(`gateReason`), and the score of each label (`labelScores`). When its
session closes, the log's entry gains the session's `durationMs` and
`peakChangedCells` — see [NVR integration](nvr-integration.md).

## Capturing a scene from the phone

The capture route records what the detector sees — every sampled grid and,
by default, the raw Y plane under it — so a false alert or a miss can be
replayed off the phone through exactly the code that ran. It changes no
setting, fires no alert, and works with motion detection off; the camera
only has to be running. The step-by-step recipe is in
[Device testing](device-testing.md#capturing-what-the-detector-sees).

The file ("LCMO", version 1) is big-endian, and a reader takes it gzipped
or not:

```text
"LCMO"  u8 version=1  i64 startedAtWallMs
then, per sample:
  i64 timestampMs                 the detector's monotonic clock
  u16 sensorWidth  u16 sensorHeight  u8 rotation
  u8 cols  u8 rows
  u8 flags                        bit 0: the raw Y plane follows
                                  bit 1: the detector re-baselined
                                  bit 2: the detector opened an episode
  u8 peakDelta                    the sample's peak, rounded
  cols × rows                     the luma grid, rounded
  sensorWidth × sensorHeight      the Y plane, sensor orientation, when flagged
```

A capture with raw planes is about 9 MB per second on a 16:9 camera (7 on
4:3); the grids alone are 0.15 MB per second. The phone keeps the newest
five captures within 256 MiB, under `cache/motion-capture/`.

## Replaying

The replay harness lives with the unit tests and runs on their classes, so
it drives the same `MotionGridPipeline` the phone runs, on the timestamps
the phone recorded:

```bash
# every committed fixture against its sidecar, printing each verdict
./gradlew :app:replayMotionFixtures -Preport

# what the detector makes of a capture or a fixture, at a slider position
./gradlew :app:replayMotionCapture -PmotionCapture=night-door.lcmo -Psensitivity=0.7

# cut a device capture down to the grids of a stretch of it, as a fixture
./gradlew :app:deriveMotionFixture -PmotionCapture=night-door.lcmo \
    -Pfixture=app/src/test/resources/motion/night-door.lcmf -Pfrom=12 -Pto=25

# regenerate the ten synthetic scenes — in place, unless -Pdir says otherwise
./gradlew :app:writeMotionFixtures -Pdir=/tmp/motion
```

Relative paths are taken from the repository root.

A replay reports each episode's start and end, its peak, and its zones:

```text
$ ./gradlew -q :app:replayMotionCapture \
    -PmotionCapture=app/src/test/resources/motion/walker-pauses.lcmf
walker-pauses.lcmf: 150 samples over 14.90 s, 160×90, sensitivity 0.5
  re-baselines: 0
  episodes: 2
    1. 0.50 s → 7.70 (7.20 s), peak 85, zones []
    2. 8.50 s → 14.10 (5.60 s), peak 165, zones []
```

A capture's grids are replayed as recorded. A sample that carries its raw
plane is also sampled again on the desk, and must give back the grid
recorded over it — so a capture with raw planes doubles as a check of the
phone's own sampling.

### The committed fixtures

`app/src/test/resources/motion/` holds eleven scenes — ten synthetic, one
captured off a real phone — each a grid-only capture (`<name>.lcmf`) beside
a sidecar (`<name>.json`) stating what the detector must make of it.
`MotionFixtureReplayTest` replays all eleven on every unit-test run, so a
change to the detector that alters an answer fails until its sidecar is
amended — on purpose: the answer *is* the behaviour, and amending it
should be a deliberate act.

| Fixture | Scene | The sidecar demands | What it replays as |
|---|---|---|---|
| `day-walker` | A person walks across a sunlit room and out of the picture | 1 episode, opening within 2 s, lasting under 7.5 s, nothing from 8 s | 0.50 → 7.20 s, peak 85 |
| `walker-pauses` | Walks in, stands still for six seconds in front of a window, walks on out | 2 episodes, the first opening within 2 s, nothing from 14.5 s | 0.50 → 7.70 s (peak 85), then 8.50 → 14.10 s (peak 165) |
| `outside-zones` | A person walks across the left half of a room; the only zone watches the right half | 0 episodes | 0 — and 1 as soon as the zone is removed |
| `night-small-walker` | A small animal crosses an IR-lit yard, far from the camera | 1 episode, opening within 3 s, lasting under 21 s, nothing from 22 s; nothing at sensitivity 0.2 | 1.30 → 21.60 s, peak 50 |
| `brightness-step` | The room brightens by a step at two seconds | 0 episodes, no re-baseline | 0 episodes, 0 re-baselines |
| `cloud-pass` | A cloud takes a tenth of the light off over a second and a half | 0 episodes, no re-baseline | 0 episodes, 0 re-baselines |
| `headlight-flash` | Headlights wash over a dark wall — bright at one edge, fading across — then pass | 0 episodes, no re-baseline | 0 episodes, 0 re-baselines |
| `lamp-on` | A lamp is switched on in the corner of a room and stays on | 1 episode, opening within 3 s, lasting under 1.5 s, nothing from 4 s | 2.10 → 2.60 s, peak 53 |
| `camera-bump` | The camera is knocked on its mount: a detailed picture jumps by a few cells | 0 episodes, exactly 1 re-baseline | 0 episodes, 1 re-baseline |
| `camera-nudge` | The camera is nudged: the room's picture slides a few cells and stays there | 1 episode, opening within 3 s, lasting under 6 s, nothing from 8 s | 2.10 → 7.30 s, peak 150 |
| `torch-shelf` | A phone lies face-up in a dark room pointing at a shelf of bags and papers; its own torch switches on at two seconds and off at six — real sensor, portrait 90 × 120 | 1 episode, opening within 3 s, lasting under 5 s, nothing from 7 s | 2.30 → 6.53 s, peak 177 |

The synthetic scenes are painted in code (`SyntheticMotionScenes`), and a
second test regenerates them and checks every sample's grid against the
committed file. `torch-shelf` is the real one: recorded through the
capture route on a device pass (the torch flipped over HTTP is the scene
switch a script can drive) and cut with `:app:deriveMotionFixture`.

### Sidecars

A sidecar names its fixture and states the scene, the light, and exact
expectations. Here is the committed `night-small-walker.json`, whole; every
key is optional except the first three:

```json
{
  "name": "night-small-walker",
  "scene": "A small animal crosses an IR-lit yard, left to right, far from the camera.",
  "light": "night, IR",
  "sensitivity": 0.5,
  "episodes": 1,
  "detectWithinSec": 3.0,
  "maxEpisodeSec": 21.0,
  "quietFromSec": 22.0,
  "neverDetectAt": [0.2],
  "note": "Fourteen to sixteen changed cells a sample: seen at the default, under the 38 cells sensitivity 0.2 asks for."
}
```

| Key | Demands |
|---|---|
| `name`, `scene`, `light` | The fixture's name (its file name without `.lcmf`), and what a reader should know about the scene. |
| `sensitivity` | The slider position — 0 to 1 — the rest is judged at. Default 0.5. |
| `zones` | The zones drawn, in picture space: a `label` each, and either the legacy rectangle (`x`, `y`, `width`, `height` normalized from the top-left corner) or `polygons` — sub-region rings of `{x, y}` points sharing the label (issue #36). None by default; `outside-zones` is the committed sidecar that draws one. |
| `episodes` | Exactly this many episodes open. |
| `detectWithinSec` | An episode opens by this many seconds. |
| `maxEpisodeSec` | No episode lasts longer than this. |
| `quietFromSec` | No episode opens from this many seconds on. |
| `rebaselinesMin`, `rebaselinesMax` | How many re-baselines are allowed, inclusive. |
| `neverDetectAt` | Slider positions at which nothing may open, each replayed in addition to the main one. |
| `note` | Free text, for the next reader. |

An unknown key is refused, so a typo cannot silently drop an expectation.

### The tuning loop

1. Capture the scene on the phone and pull the file
   ([Device testing](device-testing.md#capturing-what-the-detector-sees)).
2. Replay it with `:app:replayMotionCapture` at the slider position in use.
   See what the detector made of it: episodes, their length, re-baselines.
3. Cut out the stretch that matters with `:app:deriveMotionFixture`. It
   prints what the detector makes of the stretch, as a first draft of the
   sidecar — but the scene, the light, and what the detector *should* do
   are yours to write.
4. Put the fixture and its sidecar under `app/src/test/resources/motion/`.
5. Change the constant — they all live in `MotionDetectorPolicy` — and run
   `:app:replayMotionFixtures -Preport`. The new fixture should meet its
   sidecar; every older one must still meet its own.

Keep fixtures small. A grid-only file is 2–3 KB per second of a detailed
scene and far less of a flat one, so a fixture of a few seconds costs
nothing; a raw-plane capture never belongs in the repository.

## Known limits

Three fixtures pin behaviour that is a limit rather than a goal — their
sidecars say so in `note`:

- **A lamp switched on is an episode.** `lamp-on`: one half-second episode,
  2.10 → 2.60 s. The lamp lights more cells than the minimum area, and the
  fast background learns it in half a second. With the ML gate off, that is
  an alert.
- **A small camera nudge is an episode.** `camera-nudge`: 2.10 → 7.30 s,
  peak 150. Only the edges change — fewer cells than a re-baseline needs,
  more than the minimum area — and the brightest edges stay changed until
  the fast background learns the new view, about five seconds.
- **A person who stands still is reported again when they move.**
  `walker-pauses` is two episodes: the first runs until 7.7 s although the
  person has stood still since 2.3 s, and the second opens when they walk
  on. Grouping one visit into one event is not something this stage does —
  the motion session in the coordinator does it, provided the two episodes
  fall inside one quiet time (default 10 s), which these do not.

The ML gate is what stands between the first two and an alert: with the
gate on, a lamp and a nudge show no allowed class, are looked at twice, and
are dropped. Their motion is over within a few seconds, sooner than a
re-check comes due, so nothing looks again.

## What the device pass measured

The synthetic fixtures say nothing about a real sensor; a device pass over
the running phone — an older mid-range one, portrait-locked, face-up in a
dark room — measured what they could not:

- **cost** — one sample costs about 10 ms of CPU on the sampler thread at
  the 100 ms beat, a tenth of one core, and the cost is flat: a
  full-frame episode (5,900 changed cells, mask packed, zones counted)
  costs the same as a still scene. The gate adds two inferences per look
  at about 10 ms each, during episodes only.
- **rotation on a real mount** — a portrait phone gives a 90 × 120 grid at
  rotation 90: the sampler sizes the grid to the frame, the overlay's
  cells land on the picture's objects, and the gate's boxes come back as
  sane upright fractions. The fixtures' 160 × 90 was an assumption of the
  synthetic scenes, not of the sampler.
- **sensor noise** — a dark room holds: the threshold sits at 12 and no
  episode opens from noise alone. What the dark does produce, after large
  illumination steps, is exposure hunting: for a few minutes the camera
  stepped the whole frame every sixteen seconds or so — six episodes,
  every one suppressed by the gate (a lit shelf of bags scores under the
  floor), then quiet. Without the gate that rhythm is a false alert every
  sixteen seconds; with it, six entries on the suppression record and
  nothing on the event log — the deaf-detector-from-the-working-gate case
  the diagnostics were built to tell apart.
- **the beat** — a 14-second capture held 121 samples, about 8.6 per
  second against the nominal 10, on a phone also serving the MJPEG lane.
- **light flicker** — the phone's own torch, a DC-driven LED, produced
  none. A mains-powered lamp or an IR illuminator is still untested.
