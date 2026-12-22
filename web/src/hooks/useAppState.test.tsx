// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, renderHook } from '@solidjs/testing-library'
import { useAppState } from './useAppState'
import { t } from '../lib/i18n'
import ExposureCard from '../components/ExposureCard'
import type { SettingsPatch } from '../api/client'
import type { AllSettings, CameraSettings, MaskingZone } from '../types'
import { PLAYER_MODE_STORAGE_KEY, bestPlayerMode, resetPlayerModeStoreForTests } from '../lib/playerModeStore'
import { hlsSupported, whepSupported } from '../video/playerLadder'
import { h264Supported } from '../video/h264Player'

// The REAL useAppState is mounted — no module is mocked; only fetch is
// stubbed, behind a scriptable fake server below. The poll lanes are the
// hook's own createPollLadder under fake timers, so every scenario walks to
// the real tick that fires the lane it names.
//
// Issue #25: updateCamera debounces a camera edit by 400 ms, and every
// settings GET (the 30 s poll, the 3 s model-download lane, the visibility
// refresh) replaces the settings mirror wholesale. The flush used to read the
// values to PUT from that mirror at flush time, so a GET response landing
// inside the window sent the pre-edit value — or an empty body, where the
// server omits null keys. These tests pin the wire bodies instead: the flush
// sends the values the user set.

const DEBOUNCE_MS = 400 // createSectionedDebouncer's default

// ── wire fixtures ──
// Key set of a real device GET /api/settings while iso / exposureTime /
// focusDistance / colorTemperature / sceneMode are unset. The server
// serializes with Moshi (SettingsWebHandler.get → responseAdapter.toJson),
// which drops null fields: those keys are ABSENT on the wire, not null.
function wireCamera(extra: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    exposureCompensation: 0, focusMode: 'AUTO', whiteBalance: 'AUTO', zoomRatio: 1.0,
    frameRate: 30, resolution: 'FHD_1080P', stabilization: true, hdrMode: 'OFF',
    nightVisionMode: 'OFF', outputRotation: 0, orientationLocked: false,
    ...extra,
  }
}

function doc(camera: Record<string, unknown>, mlModelState = 'not_downloaded'): AllSettings {
  return { camera, streaming: { mlModelState, recordingAudioEnabled: true } } as unknown as AllSettings
}

const BASE = () => doc(wireCamera())
const WITH_NULL_ISO = () => doc(wireCamera({ iso: null }))

/** A device document whose streaming section carries the keys the streaming scenarios toggle. */
function streamingDoc(extra: Record<string, unknown> = {}): AllSettings {
  return {
    camera: wireCamera(),
    streaming: {
      mlModelState: 'not_downloaded', recordingAudioEnabled: true,
      webhookEnabled: false, watchdogEnabled: false, maskingZones: [],
      ...extra,
    },
  } as unknown as AllSettings
}

/** The camera document handleResetDefaults writes — whole, explicit nulls included. */
const RESET_CAMERA: CameraSettings = {
  exposureCompensation: 0, iso: null, exposureTime: null,
  focusMode: 'AUTO', focusDistance: null, whiteBalance: 'AUTO',
  colorTemperature: null, zoomRatio: 1.0, frameRate: 30,
  resolution: 'FHD_1080P', stabilization: true, hdrMode: 'OFF', sceneMode: null,
  nightVisionMode: 'OFF', outputRotation: 0, orientationLocked: false,
}

// ── fake server + fetch ──
function jsonResponse(body: unknown): Response {
  const text = JSON.stringify(body)
  return { ok: true, status: 200, text: async () => text } as unknown as Response
}

const clone = <T,>(v: T): T => JSON.parse(JSON.stringify(v))

interface Held {
  startedAt: number
  released: boolean
  /** Answers the held request; a GET may answer with a substitute body. */
  release: (body?: unknown) => void
}

let server: AllSettings
let holdSettingsGets = false
let holdSettingsPuts = false
let heldGets: Held[] = []
let heldPuts: Held[] = []
let puts: Array<{ at: number; body: SettingsPatch }> = []
let calls: Array<{ at: number; method: string; url: string }> = []
let unexpected: string[] = []

// ── recording-start wire fixtures (issue #31) ──
// What RecordingWebHandler.start answers: the byte-identical success, or a
// refusal carrying a typed reason and an English device hint.
const RECORDING_STATUS_IDLE = { isRecording: false, elapsedSeconds: 0, isScheduled: false, scheduledStartTimeMs: null }
const REFUSED_ACTIVE = {
  success: false,
  reason: 'recording_active',
  hint: 'A recording is already in progress. Stop it before starting another.',
}
/** Answers POST /api/recording/start in order, then `{ success: true }`. */
let recordingStartAnswers: unknown[] = []
let recordingStopAnswers: unknown[] = []
let recordingStatus: unknown = RECORDING_STATUS_IDLE
let intervalStartAnswers: unknown[] = []
let intervalStopAnswers: unknown[] = []
let intervalStatus: unknown = { isRunning: false, completedCaptures: 0 }

/** A response the test holds back until `release()`, so it can land at a chosen moment. */
function holdResponse(held: Held[], answer: (body?: unknown) => Response): Promise<Response> {
  return new Promise<Response>((resolve) => {
    const entry: Held = {
      startedAt: Date.now(), released: false,
      release: (body) => { entry.released = true; resolve(answer(body)) },
    }
    held.push(entry)
  })
}

const fetchMock = async (input: RequestInfo | URL, init: RequestInit = {}): Promise<Response> => {
  const url = typeof input === 'string' ? input : String(input)
  const method = (init.method ?? 'GET').toUpperCase()
  calls.push({ at: Date.now(), method, url })
  if (url === '/api/settings') {
    if (method === 'GET') {
      // A response can only carry what the server holds when the request is
      // handled — snapshotted at request time.
      const snapshot = clone(server)
      if (!holdSettingsGets) return jsonResponse(snapshot)
      return holdResponse(heldGets, (body) => jsonResponse(body ?? snapshot))
    }
    if (method === 'PUT') {
      const body = JSON.parse(String(init.body)) as SettingsPatch
      puts.push({ at: Date.now(), body })
      // SettingsWebHandler.put → mergeSection: sent keys overlay the stored
      // section, omitted keys keep their stored value. The write lands when
      // the request is handled; holding a PUT holds only its answer.
      for (const section of ['camera', 'streaming'] as const) {
        if (body[section] && typeof body[section] === 'object') {
          Object.assign(server[section] as object, body[section])
        }
      }
      if (!holdSettingsPuts) return jsonResponse({ success: true })
      return holdResponse(heldPuts, () => jsonResponse({ success: true }))
    }
  }
  switch (`${method} ${url}`) {
    case 'GET /api/auth/status': return jsonResponse({ required: false })
    case 'POST /api/auth/login': return jsonResponse({ success: true, role: 'admin' })
    case 'POST /api/auth/logout': return jsonResponse({ success: true })
    case 'GET /api/status':
      return jsonResponse({
        streaming: {
          isActive: false, url: '', webStreamingEnabled: false, webStreamingActive: false,
          clientCount: 0, audioEnabled: false, audioUrl: '', rtspEnabled: false,
          rtspStreamingActive: false, rtspUrl: '',
        },
      })
    case 'GET /api/camera/lenses': return jsonResponse({ lenses: [] })
    case 'POST /api/capture/interval/start':
      return jsonResponse(intervalStartAnswers.shift() ?? { success: true })
    case 'POST /api/capture/interval/stop':
      return jsonResponse(intervalStopAnswers.shift() ?? { success: true })
    case 'GET /api/capture/interval/status': return jsonResponse(intervalStatus)
    case 'POST /api/recording/start':
      return jsonResponse(recordingStartAnswers.shift() ?? { success: true })
    case 'POST /api/recording/stop':
      return jsonResponse(recordingStopAnswers.shift() ?? { success: true })
    case 'GET /api/recording/status': return jsonResponse(recordingStatus)
    default:
      unexpected.push(`${method} ${url}`)
      return jsonResponse({ success: true })
  }
}

// jsdom ships no EventSource; the hook's sseHealthChecker dereferences
// EventSource.OPEN on the status lane's gate. The stub is never OPEN, which
// only means the status lane polls too — it does not touch the settings
// mirror. Every lane below that CAN touch it runs for real.
class FakeEventSource {
  static readonly CONNECTING = 0
  static readonly OPEN = 1
  static readonly CLOSED = 2
  readonly readyState = 0
  onopen: ((ev: Event) => void) | null = null
  onerror: ((ev: Event) => void) | null = null
  addEventListener(): void {}
  close(): void {}
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.stubGlobal('EventSource', FakeEventSource)
  vi.stubGlobal('fetch', fetchMock)
  server = BASE()
  holdSettingsGets = false
  holdSettingsPuts = false
  heldGets = []
  heldPuts = []
  puts = []
  calls = []
  unexpected = []
  recordingStartAnswers = []
  recordingStopAnswers = []
  recordingStatus = RECORDING_STATUS_IDLE
  intervalStartAnswers = []
  intervalStopAnswers = []
  intervalStatus = { isRunning: false, completedCaptures: 0 }
})

afterEach(async () => {
  cleanup()
  // Never leave a held request behind: its promise stays in the client's
  // request-dedupe map, and the next mount's request would coalesce onto it.
  for (const h of [...heldGets, ...heldPuts]) h.release()
  await settle()
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

/** Lets the pending promise continuations and Solid effects run out. */
async function settle(): Promise<void> {
  for (let i = 0; i < 40; i++) await Promise.resolve()
}

type App = ReturnType<typeof useAppState>

async function mount(serverDoc: AllSettings = BASE()): Promise<App> {
  server = clone(serverDoc)
  const { result } = renderHook(() => useAppState())
  await settle()
  expect(result.authenticated()).toBe(true)
  expect(result.settings()).not.toBeNull()
  expect(heldGets).toEqual([])
  expect(puts).toEqual([])
  return result
}

const settingsGets = () => calls.filter((c) => c.method === 'GET' && c.url === '/api/settings').length
const putBodies = () => puts.map((p) => p.body)
const serverCamera = () => server.camera as unknown as Record<string, unknown>
const serverStreaming = () => server.streaming as unknown as Record<string, unknown>

/**
 * What the user is entitled to: the edit reaches the device AND the mirror
 * keeps showing it once the flush is done. `mirrorIso` is required — a
 * mirror left WITHOUT the key (the stale GET's real wire shape) is exactly
 * the state this must catch, so it can never be mistaken for "not checked".
 */
function expectEditSurvives(putList: SettingsPatch[], expectedIso: unknown, mirrorIso: unknown) {
  expect(putList).toEqual([{ camera: { iso: expectedIso } }])
  expect(serverCamera().iso).toBe(expectedIso)
  expect(mirrorIso, 'the settings mirror after the flush').toBe(expectedIso)
  expect(unexpected, 'unexpected fetch').toEqual([])
}

// ── the race, lane by lane ──
type Lane = 'none' | '30s' | '3s' | 'visibility'
type Ordering = 'get-first' | 'edit-first'

interface Drive {
  serverDoc?: AllSettings
  lane: Lane
  ordering?: Ordering
  /** No hold: fake ms of real ladder time to walk before the edit. */
  prewaitMs?: number
  /** edit-first: fake ms from the GET starting until its response lands. */
  rttMs?: number
  /** What the held GET answers (default: the server's document at request time). */
  response?: AllSettings
  /** get-first: a second edit applied after the GET response landed, same debounce window. */
  afterGet?: Partial<CameraSettings>
}

interface DriveResult {
  putList: SettingsPatch[]
  mirrorAfterFlush: unknown
}

/**
 * Where each lane sits on the ladder's fake clock, in ms after the mount:
 * the tick its GET fires on, and for edit-first runs the point 200 ms
 * earlier where the edit goes. The visibility refresh fires on demand.
 */
const LANE_CLOCK: Record<Lane, { editAtMs: number; firesAtMs: number | null }> = {
  'none': { editAtMs: 0, firesAtMs: null },
  '30s': { editAtMs: 29_800, firesAtMs: 30_000 },
  '3s': { editAtMs: 2_800, firesAtMs: 3_000 },
  'visibility': { editAtMs: 0, firesAtMs: null },
}

/**
 * Mounts the hook, sets iso to 800, and lands a stale settings GET inside
 * the 400 ms window through the lane named by `drive` — then walks to the
 * flush. `get-first` starts and holds the GET before the edit; `edit-first`
 * edits first and starts the GET 200 ms later. Either way the response
 * lands `rttMs` (default 50) after the GET started.
 */
async function drive(d: Drive): Promise<DriveResult> {
  const app = await mount(d.serverDoc ?? BASE())
  const clock = LANE_CLOCK[d.lane]
  const t0 = Date.now()
  let lastEditAt = 0
  const edit = (patch: Partial<CameraSettings>) => { app.updateCamera(patch); lastEditAt = Date.now() }
  const onlyTheMountGetSoFar = () => expect(settingsGets(), 'only the mount GET so far').toBe(1)
  /** Walks the real ladder to `ms` after the mount. */
  const walkTo = (ms: number) => vi.advanceTimersByTimeAsync(Math.max(0, t0 + ms - Date.now()))
  /** Fires the lane for real and leaves its GET held. */
  const startHeldGet = async () => {
    holdSettingsGets = true
    if (clock.firesAtMs === null) document.dispatchEvent(new Event('visibilitychange'))
    else await walkTo(clock.firesAtMs)
    expect(heldGets, 'the lane really started a settings GET').toHaveLength(1)
  }
  /** Lands the held GET and checks the premise: inside the window, nothing flushed yet. */
  const landStaleGet = async (rttMs: number) => {
    await vi.advanceTimersByTimeAsync(rttMs)
    heldGets[0].release(d.response)
    await settle()
    expect(Date.now(), 'the stale response landed inside the debounce window').toBeLessThan(lastEditAt + DEBOUNCE_MS)
    expect(puts, 'nothing was flushed before the stale response landed').toEqual([])
  }

  if (d.lane === 'none' || d.prewaitMs != null) {
    await walkTo(d.prewaitMs ?? 0)
    edit({ iso: 800 })
  } else if (d.ordering === 'get-first') {
    // Walk the real ladder to one tick before the lane fires.
    await walkTo((clock.firesAtMs ?? 0) - 1_000)
    onlyTheMountGetSoFar()
    await startHeldGet()
    edit({ iso: 800 })
    await landStaleGet(0)
    if (d.afterGet) edit(d.afterGet)
  } else {
    await walkTo(clock.editAtMs)
    onlyTheMountGetSoFar()
    edit({ iso: 800 })
    await startHeldGet()
    await landStaleGet(d.rttMs ?? 50)
  }

  await vi.advanceTimersByTimeAsync(Math.max(0, lastEditAt + DEBOUNCE_MS - Date.now()))
  await settle()
  return { putList: putBodies(), mirrorAfterFlush: app.settings()?.camera?.iso }
}

describe('useAppState.updateCamera — a settings GET response landing inside the debounce window', () => {
  it('C1 control: no settings GET after load — the flush PUTs the edited key', async () => {
    const r = await drive({ lane: 'none', prewaitMs: 0 })
    expectEditSurvives(r.putList, 800, r.mirrorAfterFlush)
  })

  it('C2 control: the 30 s lane GET answered 200 ms before the edit — untouched', async () => {
    const r = await drive({ lane: 'none', prewaitMs: 30_200 })
    expectEditSurvives(r.putList, 800, r.mirrorAfterFlush)
  })

  it('R1: GET first and held (30 s lane), edit, then the old response lands carrying iso:null', async () => {
    const r = await drive({ lane: '30s', ordering: 'get-first', response: WITH_NULL_ISO() })
    expectEditSurvives(r.putList, 800, r.mirrorAfterFlush)
  })

  it('R2: GET first and held (30 s lane), edit, then the old response lands in the real wire shape (iso key absent)', async () => {
    const r = await drive({ lane: '30s', ordering: 'get-first' })
    expectEditSurvives(r.putList, 800, r.mirrorAfterFlush)
  })

  it('R3: edit first, the 30 s lane GET starts 200 ms later and lands 50 ms after that', async () => {
    const r = await drive({ lane: '30s', ordering: 'edit-first' })
    expectEditSurvives(r.putList, 800, r.mirrorAfterFlush)
  })

  it('R4: edit first, the 3 s model-download lane (mlModelState=downloading) GET lands inside the window', async () => {
    const r = await drive({
      lane: '3s', ordering: 'edit-first', serverDoc: doc(wireCamera(), 'downloading'),
    })
    expectEditSurvives(r.putList, 800, r.mirrorAfterFlush)
  })

  it('R5: edit first, the visibilitychange refresh GET lands inside the window', async () => {
    const r = await drive({ lane: 'visibility', ordering: 'edit-first' })
    expectEditSurvives(r.putList, 800, r.mirrorAfterFlush)
  })

  it('R6: the server already had iso 1600, the user sets 800, the 30 s lane GET lands inside the window', async () => {
    const r = await drive({ lane: '30s', ordering: 'edit-first', serverDoc: doc(wireCamera({ iso: 1600 })) })
    expectEditSurvives(r.putList, 800, r.mirrorAfterFlush)
  })

  it('Q1: iso, then the GET lands, then exposureCompensation in the same window — one PUT carries both keys', async () => {
    const r = await drive({
      lane: '30s', ordering: 'get-first', afterGet: { exposureCompensation: 2 },
    })
    expect(r.putList).toEqual([{ camera: { iso: 800, exposureCompensation: 2 } }])
    expect(r.mirrorAfterFlush).toBe(800)
    expect(serverCamera()).toMatchObject({ iso: 800, exposureCompensation: 2 })
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('V1: the classic ISO control — the real ExposureCard on the real hook, real 30 s lane', async () => {
    const app = await mount(BASE())
    render(() => <ExposureCard settings={app.settings} updateCamera={app.updateCamera} />)
    await settle()
    const select = () => document.getElementById('iso-mode-select') as HTMLSelectElement
    const input = () => document.getElementById('iso-value-input') as HTMLInputElement | null
    expect(select().value).toBe('auto')
    expect(input()).toBeNull()

    // 29.9 s: the user picks Manual (the number field opens on the manual
    // default), then types 1600 — distinct from that default.
    await vi.advanceTimersByTimeAsync(29_900)
    fireEvent.change(select(), { target: { value: 'manual' } })
    await vi.advanceTimersByTimeAsync(50)
    expect(select().value).toBe('manual')
    expect(input()!.value).toBe('800')
    fireEvent.change(input()!, { target: { value: '1600' } })
    await settle()
    const editAt = Date.now()

    // Tick 30: the settings lane's GET was answered before the edit existed
    // and lands inside the window.
    holdSettingsGets = true
    await vi.advanceTimersByTimeAsync(50)
    expect(heldGets).toHaveLength(1)
    heldGets[0].release()
    holdSettingsGets = false // later GETs (the next poll) are answered at once
    await vi.advanceTimersByTimeAsync(50)
    await settle()
    expect(Date.now()).toBeLessThan(editAt + DEBOUNCE_MS)
    expect(puts).toEqual([])

    await vi.advanceTimersByTimeAsync(Math.max(0, editAt + DEBOUNCE_MS - Date.now()))
    await settle()
    expectEditSurvives(putBodies(), 1600, app.settings()?.camera?.iso)
    expect(select().value, 'ISO mode after the flush').toBe('manual')
    expect(input()?.value, 'ISO value after the flush').toBe('1600')

    const getsBeforePoll = settingsGets()
    await vi.advanceTimersByTimeAsync(30_000) // the next 30 s-lane poll answers with the server's document
    await settle()
    // The poll must really have happened, otherwise this reading is meaningless.
    expect(settingsGets()).toBe(getsBeforePoll + 1)
    expect(select().value, 'ISO mode after the next poll').toBe('manual')
    expect(input()?.value, 'ISO value after the next poll').toBe('1600')
  })
})

/** Signs the just-signed-out hook back in and waits out the new session's first settings GET. */
async function signInAgain(app: App) {
  app.setLoginUser('admin')
  app.setLoginPass('secret')
  await app.handleLogin(new Event('submit'))
  await settle()
  expect(app.authenticated()).toBe(true)
  expect(app.settings()).not.toBeNull()
}

describe('useAppState camera save — what the staged patch must and must not carry', () => {
  it('I1: a key touched while a camera PUT is in flight is sent by the next flush, and the late answer of the older PUT changes nothing', async () => {
    const app = await mount(BASE())
    holdSettingsPuts = true
    app.updateCamera({ iso: 800 })
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([{ camera: { iso: 800 } }])
    expect(heldPuts, 'the first PUT is still in flight').toHaveLength(1)

    // The same key again, plus a new one, while that PUT hangs.
    app.updateCamera({ iso: 1600 })
    app.updateCamera({ frameRate: 15 })
    expect(puts, 'nothing leaves before the window closes').toHaveLength(1)
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([
      { camera: { iso: 800 } },
      { camera: { iso: 1600, frameRate: 15 } },
    ])

    // The older PUT answers last: its values are stale and must not pull the
    // control back off the newer edit.
    heldPuts[1].release()
    await settle()
    expect(app.settings()?.camera?.iso).toBe(1600)
    heldPuts[0].release()
    await settle()
    expect(app.settings()?.camera?.iso).toBe(1600)
    expect(app.settings()?.camera?.frameRate).toBe(15)
    expect(serverCamera()).toMatchObject({ iso: 1600, frameRate: 15 })
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('S1: a flush that finds the session gone sends nothing — its keys never reach the next session\'s first PUT', async () => {
    const app = await mount(BASE())
    app.updateCamera({ iso: 800, exposureCompensation: 3 })
    expect(app.settings()?.camera?.iso).toBe(800)
    await app.handleLogout()
    await settle()
    expect(app.authenticated()).toBe(false)
    // The window closes while signed out: this is the abandoned flush.
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(puts, 'the abandoned flush sent nothing').toEqual([])

    await signInAgain(app)
    app.updateCamera({ frameRate: 24 })
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([{ camera: { frameRate: 24 } }])
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('S2: the staged patch dies with the session even when the next session edits before the abandoned window closes', async () => {
    const app = await mount(BASE())
    app.updateCamera({ iso: 800, exposureCompensation: 3 })
    await app.handleLogout()
    await settle()
    expect(app.authenticated()).toBe(false)
    // No timer has run: the abandoned window is still open, and the next
    // session's edit re-arms that very timer instead of opening a new one.
    await signInAgain(app)
    app.updateCamera({ frameRate: 24 })
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([{ camera: { frameRate: 24 } }])
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('D1: Reset defaults supersedes an edit still inside its window — the reset stays the one whole-document PUT', async () => {
    const app = await mount(BASE())
    app.updateCamera({ iso: 800 })
    await app.handleResetDefaults()
    await settle()
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([{ camera: RESET_CAMERA }])
    expect(app.settings()?.camera?.iso).toBeNull()
    expect(unexpected, 'unexpected fetch').toEqual([])
  })
})

// ── streaming save: the same touched-key discipline as camera ──
// updateStreamingAndSave / updateStreamingDebounced used to PUT the whole
// streaming mirror; they now stage the caller's patch (lib/touchedPatch)
// and PUT exactly it, with the same settle/sign-out rules camera has. The
// exact-body assertions below are the point: the old code would have sent
// the fixture's untouched mlModelState/recordingAudioEnabled along too.
describe('useAppState streaming save — touched keys only', () => {
  it('T1: a toggle while an immediate PUT is in flight is not reverted when the older PUT answers last', async () => {
    const app = await mount(streamingDoc())
    holdSettingsPuts = true
    app.updateStreamingAndSave({ webhookEnabled: true })
    await settle()
    expect(putBodies()).toEqual([{ streaming: { webhookEnabled: true } }])
    expect(heldPuts, 'the first PUT is still in flight').toHaveLength(1)

    // The same key again (immediate), plus a debounced key, while it hangs.
    app.updateStreamingAndSave({ webhookEnabled: false })
    app.updateStreamingDebounced({ watchdogEnabled: true })
    await settle()
    expect(putBodies()).toEqual([
      { streaming: { webhookEnabled: true } },
      { streaming: { webhookEnabled: false } },
    ])
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([
      { streaming: { webhookEnabled: true } },
      { streaming: { webhookEnabled: false } },
      { streaming: { watchdogEnabled: true } },
    ])
    expect(heldPuts).toHaveLength(3)

    // Newest answers first, the oldest last: its settle must not pull the
    // mirror back off the newer edits.
    heldPuts[2].release()
    await settle()
    expect(app.settings()?.streaming?.webhookEnabled).toBe(false)
    expect(app.settings()?.streaming?.watchdogEnabled).toBe(true)
    heldPuts[1].release()
    await settle()
    expect(app.settings()?.streaming?.webhookEnabled).toBe(false)
    heldPuts[0].release()
    await settle()
    expect(app.settings()?.streaming?.webhookEnabled).toBe(false)
    expect(app.settings()?.streaming?.watchdogEnabled).toBe(true)
    expect(serverStreaming()).toMatchObject({ webhookEnabled: false, watchdogEnabled: true })
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('T2: a settings GET landing inside the debounce window does not overwrite the staged patch — scalars and a nested zone list alike', async () => {
    const zone: MaskingZone = {
      id: 'z1', label: 'Gate', enabled: true, type: 'BLACKOUT',
      x: 0.1, y: 0.1, width: 0.2, height: 0.2, pixelateSize: 10, blurRadius: 10,
    }
    const app = await mount(streamingDoc())
    const zones = [zone]
    app.updateStreamingDebounced({ webhookEnabled: true, maskingZones: zones })
    expect(app.settings()?.streaming?.maskingZones).toBe(zones)

    // The visibility refresh's GET starts now (its snapshot predates the PUT)
    // and is held until it lands inside the window, replacing the mirror.
    holdSettingsGets = true
    document.dispatchEvent(new Event('visibilitychange'))
    await settle()
    expect(heldGets, 'the lane really started a settings GET').toHaveLength(1)
    heldGets[0].release()
    holdSettingsGets = false
    await settle()
    // Premise: the stale GET really did put the pre-edit values back, and
    // nothing has flushed yet.
    expect(app.settings()?.streaming?.webhookEnabled).toBe(false)
    expect(app.settings()?.streaming?.maskingZones).toEqual([])
    expect(puts).toEqual([])

    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([{ streaming: { webhookEnabled: true, maskingZones: [zone] } }])
    expect(serverStreaming()).toMatchObject({ webhookEnabled: true })
    expect(serverStreaming().maskingZones).toEqual([zone])
    // Settle put the sent values back over the stale GET.
    expect(app.settings()?.streaming?.webhookEnabled).toBe(true)
    expect(app.settings()?.streaming?.maskingZones).toEqual([zone])
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('S1: a debounced flush that finds the session gone sends nothing — its keys never reach the next session', async () => {
    const app = await mount(streamingDoc())
    app.updateStreamingDebounced({ webhookEnabled: true })
    expect(app.settings()?.streaming?.webhookEnabled).toBe(true)
    await app.handleLogout()
    await settle()
    expect(app.authenticated()).toBe(false)
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(puts, 'the abandoned flush sent nothing').toEqual([])

    await signInAgain(app)
    app.updateStreamingDebounced({ watchdogEnabled: true })
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([{ streaming: { watchdogEnabled: true } }])
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('S2: the staged streaming patch dies with the session even when the next session edits before the abandoned window closes', async () => {
    const app = await mount(streamingDoc())
    app.updateStreamingDebounced({ webhookEnabled: true })
    await app.handleLogout()
    await settle()
    expect(app.authenticated()).toBe(false)
    // No timer has run: the abandoned window is still open, and the next
    // session's edit re-arms that very timer instead of opening a new one.
    await signInAgain(app)
    app.updateStreamingDebounced({ watchdogEnabled: true })
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([{ streaming: { watchdogEnabled: true } }])
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('E1: an empty patch sends nothing — immediate and debounced alike', async () => {
    const app = await mount(streamingDoc())
    app.updateStreamingAndSave({})
    app.updateStreamingDebounced({})
    await settle()
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS * 2)
    await settle()
    expect(puts).toEqual([])
    expect(app.settings()?.streaming?.webhookEnabled).toBe(false)
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('W1: a whole-object patch still sends every key it carries — touched keys are the patch\'s keys', async () => {
    const app = await mount(streamingDoc())
    const whole = { ...app.settings()!.streaming, watchdogEnabled: true }
    app.updateStreamingDebounced(whole)
    await vi.advanceTimersByTimeAsync(DEBOUNCE_MS)
    await settle()
    expect(putBodies()).toEqual([{ streaming: whole }])
    expect(serverStreaming().watchdogEnabled).toBe(true)
    expect(unexpected, 'unexpected fetch').toEqual([])
  })
})

// ── a start the device did not take (issue #31) ──
// POST /api/recording/start used to answer `success:true` for a start the
// service then dropped; the dashboard flipped to "recording" over nothing.
// The device now refuses with a typed reason, and the hook must show it —
// in the user's language — and take the verb from the device, not from the
// optimistic verdict a refusal never earned.
describe('useAppState.handleStartRecording — a refused start', () => {
  const sentAfter = (from: number) => calls.slice(from).map((c) => `${c.method} ${c.url}`)

  it('C1 control: an accepted start sets pending without flipping flags until the device confirms', async () => {
    const app = await mount(BASE())
    const before = calls.length
    await app.handleStartRecording()
    await settle()
    expect(sentAfter(before)).toEqual(['POST /api/recording/start'])
    expect(app.error()).toBe('')
    expect(app.errorReport()).toBeNull()
    expect(app.recordingPending()).toBe('start')
    expect(app.isRecording()).toBe(false)

    // Device confirms on the 500 ms pending poll.
    recordingStatus = { isRecording: true, elapsedSeconds: 1, isScheduled: false, scheduledStartTimeMs: null }
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.recordingPending()).toBeNull()
    expect(app.isRecording()).toBe(true)
    expect(app.recordingElapsed()).toBe(1)
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('R1: a start over a live recording is refused in the user\'s language, and the verb follows the device', async () => {
    const app = await mount(BASE())
    // The device is recording (a motion clip, say); the dashboard was not.
    recordingStatus = { isRecording: true, elapsedSeconds: 42, isScheduled: false, scheduledStartTimeMs: null }
    recordingStartAnswers = [REFUSED_ACTIVE]
    const before = calls.length
    await app.handleStartRecording()
    await settle()
    // The refusal's own sentence from the catalog — not the generic start
    // error. (In en it reads the same as the device's hint by design; R3
    // shows a hint only reaches the user for a reason without a key.)
    expect(app.error()).toBe(t('recording.startDenied.active'))
    expect(app.error()).not.toBe(t('error.startRecording'))
    expect(app.errorReport()).toEqual({ message: t('recording.startDenied.active') })
    // The status re-read follows the POST: the recording the dashboard did
    // not know about now shows, so the verb reads Stop, not Record.
    expect(sentAfter(before)).toEqual(['POST /api/recording/start', 'GET /api/recording/status'])
    expect(app.isRecording()).toBe(true)
    expect(app.recordingElapsed()).toBe(42)
    expect(unexpected, 'unexpected fetch').toEqual([])
  })

  it('R2: a refused start leaves an idle device idle — no optimistic recording, no false timer', async () => {
    const app = await mount(BASE())
    recordingStartAnswers = [{ success: false, reason: 'start_denied', hint: 'The device did not allow the recording service to start.' }]
    await app.handleStartRecording()
    await settle()
    expect(app.error()).toBe(t('recording.startDenied.blocked'))
    expect(app.isRecording()).toBe(false)
    expect(app.recordingElapsed()).toBe(0)
  })

  it('R3: a reason this dashboard does not know shows the device\'s own hint', async () => {
    const app = await mount(BASE())
    recordingStartAnswers = [{ success: false, reason: 'some_future_reason', hint: 'Explained by the device.' }]
    await app.handleStartRecording()
    await settle()
    expect(app.error()).toBe('Explained by the device.')
  })

  it('R4: two identical refusals in a row are two reports — a retried start is never silent', async () => {
    const app = await mount(BASE())
    const denied = { success: false, reason: 'start_denied', hint: 'The device did not allow the recording service to start.' }
    recordingStartAnswers = [denied, denied]
    await app.handleStartRecording()
    await settle()
    const first = app.errorReport()
    expect(first).toEqual({ message: t('recording.startDenied.blocked') })
    // The user follows the hint, comes back, and presses Start again.
    await app.handleStartRecording()
    await settle()
    expect(app.error(), 'the text is unchanged').toBe(t('recording.startDenied.blocked'))
    expect(app.errorReport(), 'but it was reported again').not.toBe(first)
    expect(app.errorReport()).toEqual(first)
  })
})

describe('useAppState recording and interval pending settlement', () => {
  it('holds non-confirming reads while pending, then clears on confirm and stops fast polling', async () => {
    const app = await mount(BASE())
    await app.handleStartRecording()
    await settle()
    expect(app.recordingPending()).toBe('start')
    expect(app.isRecording()).toBe(false)

    // A second start while pending is a no-op (double-click safety).
    const beforeDoubleClick = calls.length
    await app.handleStartRecording()
    expect(calls.slice(beforeDoubleClick)).toEqual([])

    // 500 ms: device still reports Idle -> held, pending stays 'start'.
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.recordingPending()).toBe('start')
    expect(app.isRecording()).toBe(false)

    // 1000 ms: device confirms live -> pending clears and flags update.
    recordingStatus = { isRecording: true, elapsedSeconds: 2, isScheduled: false, scheduledStartTimeMs: null }
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.recordingPending()).toBeNull()
    expect(app.isRecording()).toBe(true)
    expect(app.recordingElapsed()).toBe(2)

    // Fast 500 ms polling stopped once settled (no recording GET at +500 ms).
    const afterSettle = calls.filter((c) => c.url === '/api/recording/status').length
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(calls.filter((c) => c.url === '/api/recording/status').length).toBe(afterSettle)

    // Stop also waits for confirmation instead of clearing flags optimistically.
    await app.handleStopRecording()
    await settle()
    expect(app.recordingPending()).toBe('stop')
    expect(app.isRecording()).toBe(true)

    // Still live at 500 ms -> held.
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.recordingPending()).toBe('stop')
    expect(app.isRecording()).toBe(true)

    // Idle at 1000 ms -> clears pending and flips isRecording false.
    recordingStatus = RECORDING_STATUS_IDLE
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.recordingPending()).toBeNull()
    expect(app.isRecording()).toBe(false)
  })

  it('surfaces a new late failure once per atMs and clears pending', async () => {
    const app = await mount(BASE())
    await app.handleStartRecording()
    await settle()
    expect(app.recordingPending()).toBe('start')

    recordingStatus = {
      ...RECORDING_STATUS_IDLE,
      lastFailure: { reason: 'start_failed', detail: 'foreground_start_refused', atMs: 1_000 },
    }
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.recordingPending()).toBeNull()
    expect(app.error()).toBe(t('recording.startDenied.blocked'))
    const firstReport = app.errorReport()
    expect(firstReport).toEqual({ message: t('recording.startDenied.blocked') })

    // Later status reads with the same atMs do not re-toast.
    await vi.advanceTimersByTimeAsync(3_000)
    await settle()
    expect(app.errorReport()).toBe(firstReport)
  })

  it('seeds an existing failure on load without toasting it', async () => {
    recordingStatus = {
      ...RECORDING_STATUS_IDLE,
      lastFailure: { reason: 'recording_error', detail: 'encoding_failed', atMs: 500 },
    }
    const app = await mount(BASE())
    expect(app.error()).toBe('')
    expect(app.errorReport()).toBeNull()

    // Only a newer atMs triggers a toast.
    recordingStatus = {
      ...RECORDING_STATUS_IDLE,
      lastFailure: { reason: 'recording_error', detail: 'insufficient_storage', atMs: 600 },
    }
    await vi.advanceTimersByTimeAsync(3_000)
    await settle()
    expect(app.error()).toBe(t('recording.failed.recording'))
  })

  it('times out a pending start after 15 s and stops the 500 ms poll', async () => {
    const app = await mount(BASE())
    await app.handleStartRecording()
    await settle()
    expect(app.recordingPending()).toBe('start')

    // 14.5 s of held Idle reads: still pending.
    await vi.advanceTimersByTimeAsync(14_500)
    await settle()
    expect(app.recordingPending()).toBe('start')

    // 15 s timeout clears pending and stops the 500 ms interval.
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.recordingPending()).toBeNull()
    const countAtTimeout = calls.filter((c) => c.url === '/api/recording/status').length
    await vi.advanceTimersByTimeAsync(1_000)
    await settle()
    expect(calls.filter((c) => c.url === '/api/recording/status').length).toBe(countAtTimeout)
  })

  it('waits for device confirmation on interval capture start and stop too', async () => {
    const app = await mount(BASE())
    await app.handleStartIntervalCapture()
    await settle()
    expect(app.intervalPending()).toBe('start')
    expect(app.intervalRunning()).toBe(false)

    intervalStatus = { isRunning: true, completedCaptures: 1 }
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.intervalPending()).toBeNull()
    expect(app.intervalRunning()).toBe(true)
    expect(app.intervalCompleted()).toBe(1)

    await app.handleStopIntervalCapture()
    await settle()
    expect(app.intervalPending()).toBe('stop')
    expect(app.intervalRunning()).toBe(true)

    intervalStatus = { isRunning: false, completedCaptures: 1 }
    await vi.advanceTimersByTimeAsync(500)
    await settle()
    expect(app.intervalPending()).toBeNull()
    expect(app.intervalRunning()).toBe(false)
  })
})

// ── the remembered preview stream (issue #41) ──
// The rung a visit starts on is read once, when the hook is created; the
// choice is written through choosePlayerMode alone.
describe('useAppState player mode — the remembered preview stream', () => {
  const support = () => ({ whep: whepSupported(), h264: h264Supported(), hls: hlsSupported() })

  it('starts on the best rung when nothing is remembered', async () => {
    localStorage.removeItem(PLAYER_MODE_STORAGE_KEY)
    resetPlayerModeStoreForTests()
    const app = await mount()
    expect(app.playerMode()).toBe(bestPlayerMode(support()))
    expect(localStorage.getItem(PLAYER_MODE_STORAGE_KEY)).toBeNull()
  })

  it('a choice is remembered, and the next visit starts on it', async () => {
    localStorage.removeItem(PLAYER_MODE_STORAGE_KEY)
    resetPlayerModeStoreForTests()
    const app = await mount()
    app.choosePlayerMode('mjpeg')
    expect(app.playerMode()).toBe('mjpeg')
    expect(localStorage.getItem(PLAYER_MODE_STORAGE_KEY)).toBe('mjpeg')

    cleanup()
    resetPlayerModeStoreForTests()
    const nextVisit = await mount()
    expect(nextVisit.playerMode()).toBe('mjpeg')
  })

  it("the ladder's own move is not remembered", async () => {
    localStorage.setItem(PLAYER_MODE_STORAGE_KEY, 'mjpeg')
    resetPlayerModeStoreForTests()
    const app = await mount()
    expect(app.playerMode()).toBe('mjpeg')
    // A rung giving up, the zone editor's switch: this session's business.
    app.setPlayerMode('hls')
    expect(app.playerMode()).toBe('hls')
    expect(localStorage.getItem(PLAYER_MODE_STORAGE_KEY)).toBe('mjpeg')
  })

  it.each([false, true])('explains H.264 fallback without remembering MJPEG (secure=%s)', async (secure) => {
    vi.stubGlobal('VideoDecoder', undefined)
    vi.stubGlobal('isSecureContext', secure)
    localStorage.setItem(PLAYER_MODE_STORAGE_KEY, 'whep')
    resetPlayerModeStoreForTests()
    const app = await mount()
    app.choosePlayerMode('h264')
    expect(app.playerMode()).toBe('mjpeg')
    expect(app.playerNotice()).toBe(t(secure ? 'preview.h264Unsupported' : 'preview.h264Https'))
    expect(localStorage.getItem(PLAYER_MODE_STORAGE_KEY)).toBe('whep')
    app.choosePlayerMode('hls')
    expect(app.playerNotice()).toBe('')
  })

  it('a remembered rung this browser cannot run gives way to the best one it can', async () => {
    // jsdom has neither Media Source nor native HLS: the choice cannot be honoured.
    localStorage.setItem(PLAYER_MODE_STORAGE_KEY, 'hls')
    resetPlayerModeStoreForTests()
    expect(hlsSupported()).toBe(false)
    const app = await mount()
    expect(app.playerMode()).toBe(bestPlayerMode(support()))
    // The choice itself is left standing for a browser that can run it.
    expect(localStorage.getItem(PLAYER_MODE_STORAGE_KEY)).toBe('hls')
  })
})
