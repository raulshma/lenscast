# Contributing to LensCast

Thanks for your interest in improving LensCast. This guide covers the
practical parts: getting a build running, running the tests, finding your
way around the code, and shipping a release.

## Read CONTEXT.md first

Before touching code, read [CONTEXT.md](CONTEXT.md). It is the project's
domain glossary — the vocabulary (stream outputs, detection events, the
auth gate, contract fixtures, …) that code comments, commit messages, and
issue discussions all assume. It is far cheaper than reverse-engineering
the domain from source.

## Prerequisites

- **JDK 21** — the Gradle daemon toolchain is pinned to 21
  (`gradle/gradle-daemon-jvm.properties`); older JDKs will fail daemon
  criteria checks.
- **Node.js 20+ with npm** — the web UI is built from source during the
  Gradle build (Vite output lands in `app/src/main/assets/webui/`).
- Android SDK (Android Studio or command-line tools); `compileSdk = 36`.

## Build

```bash
# Web UI + Android app together (Gradle builds the web UI automatically)
./gradlew assembleDebug

# F-Droid flavor (no self-updater)
./gradlew assembleFdroidDebug

# Wear OS companion
./gradlew :wear:assembleDebug
```

## Install on a connected device

Devices connect over wireless adb (TLS pairing; `adb devices` lists them
as `adb-<id>-….adb-tls-connect._tcp`). The store flavor is the default
dev flavor (self-updater included), so one Gradle task builds the web UI
into assets and installs on every connected device:

```bash
./gradlew :app:installStoreDebug
```

Verify what landed with
`adb shell dumpsys package com.raulshma.lenscast | grep -E 'versionName|lastUpdate'`.

Mind the versionCode scheme when filtering ABIs: the code is
`major*10_000 + minor*1_000 + patch*10 + abiIndex` (armeabi-v7a 1,
arm64-v8a 2, x86_64 3), and the Gradle literal is the x86_64 code. A
plain build packages all three ABIs at that literal; passing
`-PabiFilter=arm64-v8a` without `-PversionCode` computes one **below**
it, so upgrading a device that already runs a plain local build is
refused as a downgrade. Either pass both properties (as CI and the
release workflows do), or install the built APK directly with the
downgrade allowed — both builds are debug-signed from this machine, so
app data survives:

```bash
adb install -r -d app/build/outputs/apk/store/debug/app-store-debug.apk
```

To then **drive and observe the device over HTTP** — launch, auth/CSRF,
the routes worth knowing, logcat observables — see
[docs/device-testing.md](docs/device-testing.md).

## Test

CI runs all of these on every PR and every push to `main`; a change is not
done until they pass locally. Run the suites your change touches **before
pushing**, not only at the end of a session: pushes to `main` land in
batches and CI sees only the batch's head, so a suite broken by one commit
stays invisible until some later push carries a fix. The JVM pair is the
one that drifts quietly after web-only work:

```bash
./gradlew :app:testStoreDebugUnitTest :app:testFdroidDebugUnitTest
```

Running the JVM pair together with `:app:lintStoreDebug` in one invocation
at default workers intermittently trips the 5-second wall-clock timeouts in
the companion-console tests (`SettingsApplierTest`, `RemoteSettingsSourceTest`,
the `Remote*SourceTest` family) — a false red under load, not a regression.
Run the combined check with `--max-workers=2`; CI never sees this shape
because it runs each suite as a separate Gradle invocation.

```bash
# Android JVM unit tests — both flavors
./gradlew :app:testStoreDebugUnitTest
./gradlew :app:testFdroidDebugUnitTest

# Wear companion
./gradlew :wear:testDebugUnitTest

# Web UI
cd web
npm ci
npm run typecheck   # tsc --noEmit
npm run test        # vitest run
npm run build       # production build (also runs as part of Gradle)
```

Web UI strings are typed: `web/src/i18n/en.ts` is the one declaration of
the key set (a const object; `MessageKey = keyof typeof en`), the six
other catalogs are complete `Record<MessageKey, string>`, and
`t()`/`tCount()` take `MessageKey`/`PluralBaseKey` (`web/src/lib/i18n.ts`).
Adding a string means one key in `en` plus its six translations — a
forgotten translation fails `npm run typecheck`, and a hand-edited hole
fails `npm test` (`web/src/i18n/catalogs.test.ts` mirrors key-set equality
and placeholder parity at runtime).

Android UI strings are resources: every user-visible string (Compose UI,
notifications and their channel names, the home widget, QS tiles, Wear)
resolves from `res/values*/strings.xml` — Wear's catalogs live in
`wear/src/main/res/values*/strings.xml`. A new key lands in all six
locales (`values-de/-es/-fr/-ru/-zh/-pt-rBR`) or lint's
MissingTranslation gate fails the build; pure catalogs carry `@StringRes`
ids and the UI layer resolves them. Literal-bypass tripwires:
`HardcodedStringGuardTest` (Android unit tests) and
`noHardcodedStrings.test.ts` (web) scan the sink shapes, and
`pushSw.test.ts` pins the push service worker's by-type title
localization (the worker alone knows the browser's language, so it
re-renders the phone's English alert titles itself).

For web-console debugging **without a device**, `scripts/web/` holds a
mock-API + headless-Chromium rig that drives the real app — see
`scripts/README.md`.

## Lint

CI also runs `./gradlew :app:lintStoreDebug` on every PR. Lint is
baseline-gated: the findings the tree already carries live in the checked-in
`app/lint-baseline.xml`, and any **new** finding fails the build
(`abortOnError`). When you add or change code, regenerate the baseline with
`./gradlew :app:updateLintBaseline` and commit the refreshed file alongside
your change — never hand-edit it, and never delete it to make the build pass.

## Code conventions

**Pure policies.** Decision logic that doesn't need Android framework
objects belongs in a pure `object …Policy` (see
`app/src/main/java/com/raulshma/lenscast/core/BatteryQualityPolicy.kt` for
the reference shape): plain constants for the thresholds, a pure `resolve`
function, no `Context`, no `Log`. The Android-facing class
(`PowerManager`, `ThermalMonitor`, …) keeps only the receivers and sensor
reads and delegates every decision. This is what makes the logic
JVM-testable.

**One session producer, one state writer.** Both camera binds run one
`BindChoreography.sessionBindPlan` through `SessionBindExecutor` — never
hand-roll a bind ladder in `CameraService`; a new rung is plan data plus one
executor arm plus one `BindEffects` method, pinned in `BindChoreographyTest`
and `SessionBindExecutorTest`. Arbiter verdicts funnel through `runVerdict`
(or `runVerdictMainRechecked` off-main); camera state is written only via
`publishCameraState(state, claim)`. JVM bind tests run over the injected
`CameraBinding` fake and internal seams — no reflective reach-ins into
`CameraService` (CameraX's `mUseCaseConfig` in the read-back suite is the
one documented exception).

**Test conventions.** Every pure policy gets a mirroring JVM unit test
(`app/src/test/...`, JUnit 4, backtick method names — see
`BatteryQualityPolicyTest.kt`): cover each tier, then the boundary pairs
between tiers. Parser/responder code gets a `…FuzzTest` with randomized
inputs. Web logic is tested by vitest under `web/src/`.

**Store reads: act on `live`, render on shared flows.** Code that acts on a
setting collects `settingsDataStore.live { … }` (or takes one untorn
`read { … }` / `disk(pref)` pass); its first value is the persisted one
because it suspends on DataStore's first disk read. Never gate an act on a
shared flow's first value or `.value`, and never add a skip, a
seed-and-confirm, or a content heuristic — the disk read is the one
hydration signal (`*FromDisk()` twins included). Tests hand the store a
private DataStore file via its constructor and park the share-in scope
(`ParkedDispatcher`) to hold the default-first race open deterministically;
see `SettingsDataStoreLiveTest` and the day-one section of
`SettingsApplierTest`.

**Screens bind descriptors, never members.** Use one
`source.rememberSetting(xPref)` handle per control (camera leaves via
`edit(cameraSettingsPref) { … }`); add no per-field SettingsSource members.
New streaming prefs need a catalog entry + `SettingsLanes` verdict (both
gates iterate automatically).

**Defaults and bounds live in `StreamDefaults`.** Never re-copy a default
literal or a `(min, max)` bound — reference
`app/src/main/java/com/raulshma/lenscast/core/StreamDefaults.kt` so a
change lands everywhere at once. Policy-internal tier constants are the
one exception: they live inside their policy object.

**The wire contract is generated.** Derived, not hand-mirrored: schemas
from `WireShape`, routes from `ROUTE_TABLE`, defaults from `StreamDefaults`.
Change one declaration, regenerate `openapi.json` (one-off JVM dump), then
`npm --prefix web run gen`. `types.ts` re-exports generated types;
`defaults.ts` reads `WIRE`/`WIRE_BOUNDS` (`WEB_OVERRIDES` for web-only
divergences).

## Commit / PR hygiene

- Explain *why*, not just what — the codebase leans on comments that
  record reasoning and trade-offs; match that in commit messages.
- Keep PRs scoped; feature work and mechanical churn don't mix well here.
- Don't commit `local.properties`, keystores, or `lenscast-release.jks`
  changes.

## Release checklist

Releases are cut from `v<version>` branches; `release.yml` builds one
signed store-flavor APK per ABI and publishes a draft GitHub Release.
Before pushing the branch:

1. Bump the `versionCode` and `versionName` **literals** in
   `app/build.gradle.kts` (`defaultConfig`). The literal is the x86_64
   code (`major*10_000 + minor*1_000 + patch*10 + 3`); F-Droid's
   update checker parses it, so it must be the real value for the tag.
2. Add the changelog at
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`, where
   `<versionCode>` is the x86_64 code (`base + 3`). The workflow **fails**
   if this file is missing — an empty release body is never published
   silently.
3. Commit, then push the `v<major>.<minor>.<patch>` branch. CI runs the
   full test suite on it; `release.yml` then tags and publishes the draft.
4. Verify the draft release's assets, then publish it.
5. For F-Droid: update `fdroid/com.raulshma.lenscast.yml` (see
   [docs/fdroid.md](docs/fdroid.md) for the full procedure).

## Cutting a beta

Between stable releases, the beta channel (`.github/workflows/beta.yml`)
publishes signed store-flavor APKs from `main` as GitHub **pre-releases**
(tag `v<version>-beta.<n>`). To cut one:

1. Make sure `main` is green and contains what you want tested.
2. Push a `beta/<version>` branch (e.g. `beta/0.2.2`) or dispatch the
   workflow with an explicit `version_name` (e.g. `0.3.0-beta.1`). With no
   input the target is the Gradle literal's patch + 1, and the counter is
   one past the highest existing `v<target>-beta.*` tag.
3. Skim the published pre-release — its body carries the tester-facing
   install notes.

Betas need no literal bump and no fastlane changelog: they ride the
workflow's `-PversionName`/`-PversionCode` overrides. Their versionCodes
occupy the free slots between the last stable (x86_64 literal `L`) and the
next patch release's codes (`L+1`..`L+3`): beta cut *n* takes
`L+3n-2`..`L+3n`, one code per ABI — exactly **three** betas fit per
patch cycle. A fourth would collide with the next stable's codes (Android
blocks downgrades, so that ABI's testers would be stranded until the
release after), and the workflow refuses to cut it — ship the stable or
bump the literals first.

Beta tags stay invisible to the default update channel and to F-Droid with
no fdroid-side change: store builds only see pre-releases when the user
opts into **Include Beta Releases** in App Settings → Updates (off by
default), and F-Droid's Tags-mode checker parses the Gradle literals at the
tagged commit, where beta commits carry the last shipped stable's literals —
so every beta tag reads back as "up to date" and generates no F-Droid
build. That relies on each release's literal bump landing on `main` (see
`release.yml`'s literal gate); cut betas from an up-to-date `main`.
One guard is still needed in-repo: `release.yml` filters its "next patch"
tag glob to stable-shaped tags, so `sort -V` cannot rank a beta tag above
the last stable and skew the next release's version.

## Licensing

By contributing, you agree your contributions are licensed under the
project's [GPL-3.0-or-later license](LICENSE).
