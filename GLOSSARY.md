# Glossary

Domain vocabulary for LensCast. Most terms below crystallized during the
2026-11-19 architecture review and were then implemented in the 2026-11-20
reliability wave — each term names a real module or invariant in the code now.

- **Live fact** — a runtime fact measured at its source of truth (e.g. whether
  the torch LED is lit *right now*, `CameraService.torchState`), as opposed to
  the **stored intent** in settings. Commits e84b36d / 565a690 / 22fe040
  established "live LED fact" as the arbiter when the two disagree.

- **Disk-truth merge base** — reading the persisted settings document straight
  from disk (never a possibly-lagging in-memory flow `.value`) as the base a
  writer merges into or a decision reads. Introduced for automation actions in
  368515b; the settings store exposes it as `SettingsDataStore.disk(pref)` and
  the RTSP auth spec assembles from one untorn `readFresh` snapshot
  (`RtspAuthSpecAssembly`).

- **Section document** — one settings section (camera, streaming) treated as a
  single atomic document: one merge over a fresh disk read, one write. The
  streaming PUT persists via `SettingsDataStore.saveEntries` (one DataStore
  `edit {}`), so a crash mid-PUT leaves the previous whole document and a
  concurrent disk-truth reader sees old-or-new, never half.

- **Stream facts** — the small read-only set of live observations about the
  streaming server and camera that the reliability runtime consumes
  (`core/StreamFacts.kt`: server/RTSP running, frame counters, client count,
  camera state, RTSP health, live-streaming). Production adapter:
  `StreamingManager`; JVM fake: `StreamWatchdogTest`.

- **Recovery levers** — the actions the reliability runtime may pull when a
  verdict escalates: `recover(tier)`, soft restart, relaunch, plus the facts it
  needs (`isServerRunning`, `userStopped`). The *choice* of levers stays at the
  composition root (`MainApplication`); the *choreography* belongs to the
  reliability modules.

- **Live-output snapshot** — the opaque `LiveOutputSnapshot` /
  `OutputSet.snapshot` / `restore` (the manager's `snapshotLiveOutputs` /
  `restoreLiveOutputs` delegate): recovery snapshots the outputs' `isActive()`
  live facts (never stored intent), and restore reuses the gated starts only
  for outputs that were live, are enabled, and are dark now — so MEDIUM/HARD
  recovery never loses an enabled push nor force-starts a disabled one.

- **Reliability runtime** — the concept spanning "alarm fired" → "verdict
  executed": `HeartbeatController` + `StreamWatchdog` + the arming bridges.
  The Android side reaches it through the **reliability relay**
  (`core/ReliabilityRelay.kt`) — a 4-member interface `MainApplication`
  implements, so `StreamingService` casts once to a narrow seam instead of five
  times to the whole `AppGraph`.

- **Grace window** — the delay between "server stopped" and acting on the stop,
  because a restart bounces `isServerRunning` false→true inside one
  choreography. The **fire-time re-check** (re-read the fact when the delay
  elapses) is part of the definition; a grace window without it is the #14
  failure shape. One implementation: `core/GraceWindowedArming`, three
  consumers (heartbeat alarm, liveness watch, foreground service).

- **Miss counting** — the increment-then-decide convention (a miss count
  includes the current event: incremented before the policy is asked). Owned
  structurally by `core/MissCounter`; the policies receive the advanced count.

- **Bind choreography** — the camera bind decisions (observation identity
  guards, open-state transitions, post-bind controls rungs, the recording
  bind ladder) as pure data in `camera/model/BindChoreography.kt`;
  `CameraService` executes the returned plans. Commit 5ad333c is the recorded
  bug this extraction targets.

- **Camera bracket / lease** — the acquire → begin-exclusive → bind →
  teardown-in-order protocol a camera consumer runs around camera use. The
  bracket remains caller-owned prose (defended by `RecordingControllerTest`);
  a **lease** handle making it structural was reviewed and deliberately
  DEFERRED by the 2026-11-19 architecture review — revisit only when a new
  camera consumer lands.

- **Resume source** — boot vs relaunch, the only varying input to
  `streaming/ResumeController.resume()`, which owns the read → land-on-gates →
  execute ordering for both (the "land before execute" invariant carries the
  shipped soft-restart re-arm bug as history).

- **Catalog-carried action** — an automation action's merge/restore/dispatch
  behavior declared on its `AutomationActionCatalog` entry, so a new action is
  one catalog entry + locale strings, not a wave of `when` ladders. Web id
  lists derive from the contract fixture (device truth).

- **Streaming field catalog** — the streaming section's wire↔pref mapping
  declared once per field in `streaming/web/StreamingFieldCatalog.kt`: each
  entry's sealed convention descriptor owns decode and encode both directions,
  so a new field is one catalog entry. The completeness and round-trip gates
  (`StreamingFieldCatalogTest`) derive the wire key set from the DTO adapter,
  making drift a structural test failure; secrets decode blank. Sibling of the
  **catalog-carried action**.

- **Live projection** — `SettingsDataStore.live { … }`: a deduplicated
  projection of one `SettingsDocument` over DataStore's `data` flow. It
  suspends until the first disk read lands, so its first emission is the
  persisted truth — the flow every acting rule collects, distinct from the
  shared StateFlows, which replay the descriptor default until that read and
  are for rendering only.

- **Camera applier seam** — `settings.CameraApplier`
  (`AppGraph.cameraApplier`): the automation executor's intent-honored camera
  apply and the Automation Test's flush/direct apply ride it, so automation
  depends on the seam, not on the host class that owns the concrete
  `SettingsApplier` (whose push landing stays host-only).

- **Settings lane** — where a pref lives for a SettingsSource adapter:
  viewer-local (local store even in companion), streaming (catalog entry),
  camera document, auth, phone-only.

- **Settings handle** — `SettingsSource.rememberSetting(pref)`: a Compose
  State over `flow(pref)` with its `set`; one line binds one setting.

- **Bind executor** — the one interpretation of a `SessionBindPlan`
  (`camera/SessionBindExecutor.kt`): the rung order and the
  standard-vs-recording differences are data, the executor runs them over
  `CameraBinding`, and `CameraService` supplies the effects. Sibling of bind
  choreography; not a lease.

- **Output addressing** — naming a live output by `OutputId` and asking
  `OutputSet` for its lifecycle (`start`/`stop`), liveness, enabled bit and
  roster count; transport-typed facts (status type, stats, URLs) stay typed
  reads on the manager.

- **Wire shape / route table** — `WireShape` samples derive OpenAPI schemas
  from wire bytes; `ROUTE_TABLE` rows declare dispatch and document once.
  Regenerate the golden `openapi.json` plus `npm run gen` per field/route.

- **Acknowledged event / unread** — a detection event's triage stamp: it
  stands *unread* until a reader marks it read (`acknowledgedAtMs`, server-
  persisted so web, on-device, and companion agree). Acknowledging is a
  reader's act, never a detection — it publishes on the mutations flow
  only, so it can never re-fire the automation the event itself fired.
  Severity stays derived (tamper is the fault), never stored.

- **Actor kind** — the credential lane an audit entry came from
  (`session` | `basic` | `token` | `local`), with the caller's role beside
  it. `local` is the phone's own user acting on-device; the API token and
  the on-device user both record role `admin`. The session lane also
  carries the session token's public prefix — a name, never a credential.

- **Sensitive read** — one of the five GET route classes that land in the
  audit trail like a write (`/api/audit`, `/api/audit/export`,
  `/api/detection/events/export`, `/api/settings/export`,
  `/api/auth/sessions`): reads that disclose configuration, the trail
  itself, or who is signed in. Ordinary reads, media, and SSE connects
  stay unaudited.

- **Cursor page** — the list paging contract both logs share: items
  strictly after a `beforeId` anchor in the current order, `total`
  counted over the filtered set, `nextBeforeId` absent at the end. An
  unknown anchor is an error, never a silent restart.

- **Logs** — the single review view housing detection events, the audit
  log, and suppressed episodes as separate tabs. *Logs* names the
  container only: the tabbed records keep their own models, queries, and
  read permissions, and nothing in Logs is a merged stream.
  _Avoid_: Events (the detection tab alone), Activity.

- **MessageKey** — the literal union of the web console's message keys,
  derived from the English catalog (`keyof typeof en` in
  `web/src/i18n/en.ts`, a const object). `t()` takes a `MessageKey` and the
  six other catalogs are complete `Record<MessageKey, string>`, so a missing
  or mistyped translation is a compile error; `catalogs.test.ts` mirrors
  key-set equality and interpolation-placeholder parity at runtime for
  hand-edited catalogs.
