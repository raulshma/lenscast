import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createSignal, type Setter } from 'solid-js'
import settingsFixture from '../../../../../../contract/settings.json'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { saveStreamingPatch } from '../../../../../api/client'
import { clearToasts, toastList } from '../../../ui/toast'
import {
  endZoneEdit,
  isMaskingSession,
  isMotionSession,
  maskEditActive,
  maskEditSession,
  resetMaskEditStoreForTests,
  setZoneEditSession,
  startMaskEdit,
  startMotionEdit,
  zoneEditActive,
  zoneEditFocusZoneId,
  zoneEditKind,
  zoneEditKindIs,
  zoneEditSession,
} from '../../../../../lib/maskEditStore'
import { maskingZoneEditKind, motionZoneEditKind } from '../../../../../lib/zoneEditKind'
import type { ZonePoint, ZoneRect } from '../../../../../lib/maskingZonePolicy'
import { en } from '../../../../../i18n/en'
import type { AllSettings, MaskingZone, MotionZone } from '../../../../../types'
import type { PlayerMode } from '../../../../../video/playerLadder'
import { createMotionEditSession, type MotionEditState } from './motionEditSession'

// The session's defaults are the two effects the options inject. They are
// the only thing this file mocks: the API client, so the real
// saveStreamingPatch never sees a network.
vi.mock('../../../../../api/client', () => ({ saveStreamingPatch: vi.fn() }))

// The motion-zone editor over the generic zone editor (zoneEditSession.ts).
// Everything geometric — drawing, dragging, resizing, the frame rule, the
// commit queue — is the masking editor's and is tested there (maskEditSession
// .test.ts); this file is what the kind decides: which list is seeded and
// saved, what a drawn zone is called, which switch gates it, and that a
// motion edit and a masking edit can never read each other's request.

/** Four fields compared at 12 digits — float noise in the last ulps is not a finding. */
function expectRect(rect: ZoneRect, expected: ZoneRect): void {
  for (const field of ['x', 'y', 'width', 'height'] as const) {
    expect(rect[field], field).toBeCloseTo(expected[field], 12)
  }
}

function zone(id: string, overrides: Partial<MotionZone> = {}): MotionZone {
  const base: MotionZone = { id, label: `Zone ${id}`, enabled: true, x: 0.25, y: 0.25, width: 0.25, height: 0.25, ...overrides }
  return {
    ...base,
    polygons: base.polygons ?? [{ id: `${base.id}#0`, points: [ { x: base.x, y: base.y }, { x: base.x + base.width, y: base.y }, { x: base.x + base.width, y: base.y + base.height }, { x: base.x, y: base.y + base.height } ] }],
  }
}

function mask(id: string): MaskingZone {
  const base: MaskingZone = { id, label: 'Door', enabled: true, type: 'BLACKOUT', x: 0.25, y: 0.25, width: 0.25, height: 0.25, pixelateSize: 16, blurRadius: 10 }
  return { ...base, polygons: [{ id: `${base.id}#0`, points: [ { x: base.x, y: base.y }, { x: base.x + base.width, y: base.y }, { x: base.x + base.width, y: base.y + base.height }, { x: base.x, y: base.y + base.height } ] }] }
}

function rectOf(item: MotionZone): ZoneRect {
  return { x: item.x, y: item.y, width: item.width, height: item.height }
}

/** A hand-built state with the four members the session reads. */
function fakeState(
  opts: { zones?: MotionZone[]; masks?: MaskingZone[]; mode?: PlayerMode; loaded?: boolean; motionOn?: boolean } = {},
) {
  const doc = (zones: MotionZone[], motionOn: boolean): AllSettings =>
    ({
      ...settingsFixture,
      streaming: {
        ...settingsFixture.streaming,
        motionZones: zones,
        motionDetectionEnabled: motionOn,
        maskingZones: opts.masks ?? [],
      },
    }) as unknown as AllSettings
  const [settings, setSettings] = createSignal<AllSettings | null>(opts.loaded === false ? null : doc(opts.zones ?? [], opts.motionOn ?? false))
  const [playerMode, writeMode] = createSignal<PlayerMode>(opts.mode ?? 'whep')
  const modeWrites: PlayerMode[] = []
  const setPlayerMode: Setter<PlayerMode> = (<U extends PlayerMode>(value: Exclude<U, Function> | ((prev: PlayerMode) => U)) => {
    const next: PlayerMode = typeof value === 'function' ? value(playerMode()) : value
    modeWrites.push(next)
    return writeMode(next) as U
  })
  const updateStreamingDebounced = vi.fn((_patch: Partial<AllSettings['streaming']>) => {})
  const state: MotionEditState = { settings, playerMode, setPlayerMode, updateStreamingDebounced }
  return {
    state,
    updateStreamingDebounced,
    modeWrites,
    /** Moves the master switch the way a poll's fresh mirror would, zones untouched. */
    pollMotion(on: boolean): void {
      setSettings((prev) =>
        ({ ...prev!, streaming: { ...prev!.streaming, motionDetectionEnabled: on } }) as AllSettings,
      )
    },
  }
}

/** A commit spy with the values it was asked to save. */
function saver() {
  const calls: MotionZone[][] = []
  const onError = vi.fn()
  const commit = vi.fn((zones: MotionZone[]): Promise<void> => {
    calls.push(zones)
    return Promise.resolve()
  })
  return { calls, commit, onError }
}

/** Lets every microtask (and the commit queue's continuation) run. */
const settle = () => new Promise<void>((done) => setTimeout(done, 0))

beforeEach(() => {
  resetMaskEditStoreForTests()
  vi.mocked(saveStreamingPatch).mockReset()
  vi.mocked(saveStreamingPatch).mockResolvedValue(undefined)
})

afterEach(() => {
  resetMaskEditStoreForTests()
  clearToasts()
})

describe('the editor store hand-off — the motion kind', () => {
  it('startMotionEdit arms the edit and nothing else: no session, and not the masking editor', () => {
    startMotionEdit()
    expect(zoneEditActive()).toBe(true)
    expect(zoneEditKind()).toBe(motionZoneEditKind)
    expect(zoneEditKindIs(motionZoneEditKind)).toBe(true)
    expect(maskEditActive()).toBe(false)
    expect(zoneEditSession()).toBeNull()
    expect(maskEditSession()).toBeNull()
  })

  it('a focus zone rides along, and only the motion editor may read it', () => {
    startMotionEdit('b')
    expect(zoneEditFocusZoneId(motionZoneEditKind)).toBe('b')
    expect(zoneEditFocusZoneId(maskingZoneEditKind)).toBeNull()
    startMotionEdit()
    expect(zoneEditFocusZoneId(motionZoneEditKind)).toBeNull()
    expect(zoneEditActive()).toBe(true)
  })

  it('the published motion session is narrowed by its kind', () => {
    startMotionEdit('b')
    const session = createMotionEditSession(fakeState().state)
    setZoneEditSession(session)
    expect(zoneEditSession()).toBe(session)
    expect(isMotionSession(zoneEditSession())).toBe(true)
    expect(isMaskingSession(zoneEditSession())).toBe(false)
    expect(maskEditSession()).toBeNull()
  })

  it('endZoneEdit disarms the edit, leaving the published session to its owner', () => {
    startMotionEdit('b')
    const session = createMotionEditSession(fakeState().state)
    setZoneEditSession(session)
    endZoneEdit()
    expect(zoneEditActive()).toBe(false)
    expect(zoneEditFocusZoneId(motionZoneEditKind)).toBeNull()
    expect(zoneEditSession()).toBe(session)
    setZoneEditSession(null)
    expect(zoneEditSession()).toBeNull()
  })

  it('the store holds one edit: a request of the other kind replaces the armed one', () => {
    startMaskEdit('m')
    startMotionEdit('z')
    expect(zoneEditKindIs(motionZoneEditKind)).toBe(true)
    expect(maskEditActive()).toBe(false)
    startMaskEdit('m')
    expect(zoneEditKindIs(motionZoneEditKind)).toBe(false)
    expect(maskEditActive()).toBe(true)
  })
})

describe('seeding', () => {
  it('runs on the motion kind', () => {
    const session = createMotionEditSession(fakeState().state)
    expect(session.kind).toBe(motionZoneEditKind)
  })

  it('copies the settings mirror into a draft of its own', () => {
    const mirror = [zone('a'), zone('b')]
    const { state } = fakeState({ zones: mirror })
    const session = createMotionEditSession(state)
    expect(session.zones()).toEqual(mirror)
    // Equal, not shared: the mirror's zone objects are not the draft's.
    expect(session.zones()[0]).not.toBe(mirror[0])
  })

  it('seeds from motionZones, never from the masking list', () => {
    // Masks on the device and no detection zones: an empty draft with drawing
    // armed — the masks are not offered up as detection zones.
    const session = createMotionEditSession(fakeState({ masks: [mask('m')] }).state)
    expect(session.zones()).toEqual([])
    expect(session.drawing()).toBe(true)
    expect(session.selectedId()).toBeNull()
  })

  it('selects the first zone when no focus is requested', () => {
    const session = createMotionEditSession(fakeState({ zones: [zone('a'), zone('b')] }).state)
    expect(session.selectedId()).toBe('a')
    expect(session.selectedZone()).toEqual(zone('a'))
  })

  it('selects the focus the motion request names', () => {
    startMotionEdit('b')
    const session = createMotionEditSession(fakeState({ zones: [zone('a'), zone('b')] }).state)
    expect(session.selectedId()).toBe('b')
  })

  it('a masking request names a zone for the masking editor only', () => {
    startMaskEdit('b')
    const session = createMotionEditSession(fakeState({ zones: [zone('a'), zone('b')] }).state)
    expect(session.selectedId()).toBe('a')
  })

  it('arms drawing and selects nothing when there are no zones', () => {
    const session = createMotionEditSession(fakeState().state)
    expect(session.zones()).toEqual([])
    expect(session.selectedZone()).toBeNull()
    expect(session.drawing()).toBe(true)
  })

  it('starts from an empty list while the settings are not loaded', () => {
    const session = createMotionEditSession(fakeState({ loaded: false }).state)
    expect(session.zones()).toEqual([])
    expect(session.drawing()).toBe(true)
  })

  it('opens clean: no gesture, no rubber band, nothing saved, nothing published', () => {
    const save = saver()
    const fake = fakeState({ zones: [zone('a')] })
    const session = createMotionEditSession(fake.state, { commit: save.commit })
    expect(session.gesture()).toBeNull()
    expect(session.rubberBand()).toBeNull()
    expect(save.commit).not.toHaveBeenCalled()
    expect(fake.updateStreamingDebounced).not.toHaveBeenCalled()
  })
})

describe('the feed switch', () => {
  it('switches the stage to MJPEG while the edit runs, and puts the rung back on Done', () => {
    const fake = fakeState({ zones: [zone('a')], mode: 'whep' })
    const session = createMotionEditSession(fake.state)
    expect(fake.state.playerMode()).toBe('mjpeg')
    session.finish()
    expect(fake.state.playerMode()).toBe('whep')
    expect(fake.modeWrites).toEqual(['mjpeg', 'whep'])
  })

  it('puts the previous rung back when the editor is disposed', () => {
    const fake = fakeState({ zones: [zone('a')], mode: 'hls' })
    const session = createMotionEditSession(fake.state)
    session.dispose()
    expect(fake.state.playerMode()).toBe('hls')
  })
})

describe('drawing', () => {
  const draw = (session: ReturnType<typeof createMotionEditSession>, from: ZonePoint, to: ZonePoint): void => {
    session.beginDraw(from)
    session.dragTo(to)
    session.endGesture()
  }

  it('a drawn zone is enabled, carries its rectangle, is named one past the list, and is saved once', () => {
    const save = saver()
    const session = createMotionEditSession(fakeState().state, { commit: save.commit })
    draw(session, { x: 0.25, y: 0.25 }, { x: 0.75, y: 0.5 })
    const drawn = session.zones()
    expect(drawn).toHaveLength(1)
    expect(drawn[0]).toEqual({ id: expect.any(String), label: 'Zone 1', enabled: true, x: 0.25, y: 0.25, width: 0.5, height: 0.25, polygons: expect.any(Array), color: expect.any(String) })
    expect(session.selectedId()).toBe(drawn[0].id)
    expect(session.drawing()).toBe(false)
    expect(save.calls).toHaveLength(1)
    expect(save.calls[0]).toEqual(drawn)
  })

  it('a zone drawn beside an existing one takes the next number', () => {
    const session = createMotionEditSession(fakeState({ zones: [zone('a', { label: 'Doorway' })] }).state)
    session.toggleDrawing()
    draw(session, { x: 0.1, y: 0.1 }, { x: 0.4, y: 0.4 })
    expect(session.zones().map((item) => item.label)).toEqual(['Doorway', 'Zone 2'])
  })

  it('a drag too small to be a zone creates nothing and saves nothing', () => {
    const save = saver()
    const session = createMotionEditSession(fakeState().state, { commit: save.commit })
    draw(session, { x: 0.5, y: 0.5 }, { x: 0.6, y: 0.51 })
    expect(session.zones()).toEqual([])
    expect(session.drawing()).toBe(true)
    expect(save.commit).not.toHaveBeenCalled()
  })
})

describe('saves', () => {
  it('the default save is a targeted patch of motionZones alone', async () => {
    // Masks sit on the same device: the save must not carry, or touch, them.
    const fake = fakeState({ zones: [zone('a', { label: 'Zone 1' })], masks: [mask('m')] })
    const session = createMotionEditSession(fake.state)
    session.updateZone({ label: 'Doorway' })
    await settle()
    expect(saveStreamingPatch).toHaveBeenCalledTimes(1)
    expect(saveStreamingPatch).toHaveBeenCalledWith({ motionZones: [zone('a', { label: 'Doorway' })] })
  })

  it('a label edit leaves the rectangle exactly as the device has it', () => {
    const save = saver()
    const stored = zone('a', { x: 0.123456789, y: 0.7, width: 0.2, height: 0.3 })
    const session = createMotionEditSession(fakeState({ zones: [stored] }).state, { commit: save.commit })
    session.updateZone({ label: 'Door' })
    expect(save.calls).toHaveLength(1)
    expect(save.calls[0]).toEqual([{ ...stored, label: 'Door' }])
  })

  it('a move saves the moved rectangle, and only that zone', () => {
    const save = saver()
    const other = zone('b', { x: 0.6, y: 0.6 })
    const session = createMotionEditSession(fakeState({ zones: [zone('a'), other] }).state, { commit: save.commit })
    session.beginMove('a', { x: 0.375, y: 0.375 })
    session.dragTo({ x: 0.5, y: 0.625 })
    // Live in the draft, nothing on the wire yet.
    expectRect(rectOf(session.zones()[0]), { x: 0.375, y: 0.5, width: 0.25, height: 0.25 })
    expect(save.commit).not.toHaveBeenCalled()
    session.endGesture()
    expect(save.calls).toHaveLength(1)
    expectRect(rectOf(save.calls[0][0]), { x: 0.375, y: 0.5, width: 0.25, height: 0.25 })
    expect(save.calls[0][1]).toEqual(other)
  })

  it('an enabled flip saves once, on the change', () => {
    const save = saver()
    const session = createMotionEditSession(fakeState({ zones: [zone('a')] }).state, { commit: save.commit })
    session.updateZone({ enabled: false })
    expect(save.calls).toHaveLength(1)
    expect(save.calls[0]).toEqual([zone('a', { enabled: false })])
  })

  it('the same value typed again saves nothing', () => {
    const save = saver()
    const session = createMotionEditSession(fakeState({ zones: [zone('a', { label: 'Door' })] }).state, { commit: save.commit })
    session.updateZone({ label: 'Door' })
    expect(save.commit).not.toHaveBeenCalled()
  })

  it('a failed save reports it in the motion editor\'s own words', async () => {
    vi.mocked(saveStreamingPatch).mockRejectedValueOnce(new Error('device said no'))
    const session = createMotionEditSession(fakeState({ zones: [zone('a')] }).state)
    session.updateZone({ label: 'Doorway' })
    await settle()
    expect(toastList().map((entry) => [entry.tone, entry.message])).toEqual([
      ['danger', en['security.editor.saveFailed']],
    ])
    expect(en['security.editor.saveFailed']).toBe('Could not save detection zones')
    session.dispose()
  })
})

describe('the motion master switch', () => {
  it('reads the streaming mirror, and follows a poll that replaces it', () => {
    const fake = fakeState({ zones: [zone('a')], motionOn: true })
    const session = createMotionEditSession(fake.state)
    expect(session.masterEnabled()).toBe(true)
    fake.pollMotion(false)
    expect(session.masterEnabled()).toBe(false)
    fake.pollMotion(true)
    expect(session.masterEnabled()).toBe(true)
  })

  it('an unloaded status leaves the API default: off', () => {
    const session = createMotionEditSession(fakeState({ loaded: false }).state)
    expect(session.masterEnabled()).toBe(API_DEFAULTS.motionDetectionEnabled)
    expect(API_DEFAULTS.motionDetectionEnabled).toBe(false)
  })

  it('the masking switch is not this editor\'s gate', () => {
    const fake = fakeState({ masks: [mask('m')], motionOn: false })
    const session = createMotionEditSession(fake.state)
    expect(fake.state.settings()?.streaming.maskingEnabled).toBe(false)
    expect(session.masterEnabled()).toBe(false)
  })

  it('turning it on goes through the streaming mirror as motionDetectionEnabled, and never touches the draft', () => {
    const save = saver()
    const fake = fakeState({ zones: [zone('a')], motionOn: false })
    const session = createMotionEditSession(fake.state, { commit: save.commit })

    session.setMasterEnabled(true)
    expect(fake.updateStreamingDebounced).toHaveBeenCalledTimes(1)
    expect(fake.updateStreamingDebounced).toHaveBeenCalledWith({ motionDetectionEnabled: true })
    session.setMasterEnabled(false)
    expect(fake.updateStreamingDebounced).toHaveBeenLastCalledWith({ motionDetectionEnabled: false })

    // The draft and its saves are untouched: the master switch is not part
    // of the zone draft.
    expect(session.zones()).toEqual([zone('a')])
    expect(save.commit).not.toHaveBeenCalled()
    // Only the mirror answers, and it has not yet.
    expect(session.masterEnabled()).toBe(false)
  })
})

describe('Done', () => {
  it('publishes the final list to the mirror under motionZones when it still differs', () => {
    const save = saver()
    const fake = fakeState({ zones: [zone('a')] })
    const session = createMotionEditSession(fake.state, { commit: save.commit, onError: save.onError })
    session.updateZone({ label: 'Door' })
    expect(fake.updateStreamingDebounced).not.toHaveBeenCalled()
    session.finish()
    expect(fake.updateStreamingDebounced).toHaveBeenCalledTimes(1)
    expect(fake.updateStreamingDebounced).toHaveBeenCalledWith({ motionZones: [zone('a', { label: 'Door' })] })
  })

  it('a mirror that already agrees is left alone', () => {
    const save = saver()
    const fake = fakeState({ zones: [zone('a')] })
    const session = createMotionEditSession(fake.state, { commit: save.commit })
    session.finish()
    expect(fake.updateStreamingDebounced).not.toHaveBeenCalled()
  })

  it('ends the armed edit', () => {
    startMotionEdit()
    const session = createMotionEditSession(fakeState({ zones: [zone('a')] }).state)
    expect(zoneEditActive()).toBe(true)
    session.finish()
    expect(zoneEditActive()).toBe(false)
    expect(zoneEditKind()).toBeNull()
  })

  it('happens once: finish after finish publishes nothing more', () => {
    const save = saver()
    const fake = fakeState({ zones: [zone('a')] })
    const session = createMotionEditSession(fake.state, { commit: save.commit })
    session.updateZone({ label: 'Door' })
    session.finish()
    session.finish()
    expect(fake.updateStreamingDebounced).toHaveBeenCalledTimes(1)
  })
})

describe('sub-region polygons (issue #36)', () => {
  it('clicks out a polygon zone with the polygon tool and saves it once', () => {
    const save = saver()
    const session = createMotionEditSession(fakeState().state, { commit: save.commit })
    session.setDrawTool('polygon')
    session.addPolygonPoint({ x: 0.2, y: 0.2 })
    session.addPolygonPoint({ x: 0.6, y: 0.2 })
    session.addPolygonPoint({ x: 0.2, y: 0.6 })
    expect(save.calls).toHaveLength(0)
    session.addPolygonPoint({ x: 0.21, y: 0.21 }) // close to the first point: closes
    const drawn = session.zones()
    expect(drawn).toHaveLength(1)
    expect(drawn[0].label).toBe('Zone 1')
    expect(drawn[0].polygons).toHaveLength(1)
    expect(drawn[0].polygons![0].points).toEqual([
      { x: 0.2, y: 0.2 },
      { x: 0.6, y: 0.2 },
      { x: 0.2, y: 0.6 },
    ])
    expect(save.calls).toHaveLength(1)
    expect(session.polygonDraft()).toEqual([])
  })

  it('an invalid polygon stays open until cancelled', () => {
    const session = createMotionEditSession(fakeState().state)
    session.setDrawTool('polygon')
    // A bowtie: the close click must not save it.
    session.addPolygonPoint({ x: 0.2, y: 0.2 })
    session.addPolygonPoint({ x: 0.6, y: 0.6 })
    session.addPolygonPoint({ x: 0.6, y: 0.2 })
    session.addPolygonPoint({ x: 0.2, y: 0.6 })
    session.finishPolygon()
    expect(session.zones()).toHaveLength(0)
    expect(session.polygonDraft()).toHaveLength(4)
    session.cancelPolygon()
    expect(session.polygonDraft()).toEqual([])
  })

  it('addArea draws another sub-region into the selected zone', () => {
    const save = saver()
    const session = createMotionEditSession(fakeState({ zones: [zone('a')] }).state, { commit: save.commit })
    session.addArea()
    session.beginDraw({ x: 0.6, y: 0.6 })
    session.dragTo({ x: 0.8, y: 0.8 })
    session.endGesture()
    const zonesNow = session.zones()
    expect(zonesNow).toHaveLength(1)
    expect(zonesNow[0].polygons).toHaveLength(2)
    // The legacy rectangle still mirrors the FIRST sub-region.
    expect(rectOf(zonesNow[0])).toEqual({ x: 0.25, y: 0.25, width: 0.25, height: 0.25 })
    expect(save.calls).toHaveLength(1)
  })

  it('a vertex drag moves one point and saves once', () => {
    const save = saver()
    const session = createMotionEditSession(fakeState({ zones: [zone('a')] }).state, { commit: save.commit })
    const polygonId = session.selectedPolygonId()!
    session.beginVertex(polygonId, 0, { x: 0.25, y: 0.25 })
    session.dragTo({ x: 0.1, y: 0.1 })
    session.endGesture()
    expect(session.zones()[0].polygons![0].points[0]).toEqual({ x: 0.1, y: 0.1 })
    expect(save.calls).toHaveLength(1)
  })

  it('a vertex dragged into a fold sticks where it was', () => {
    const save = saver()
    const tri = zone('a', {
      polygons: [
        {
          id: 'tri',
          points: [
            { x: 0.1, y: 0.1 },
            { x: 0.5, y: 0.1 },
            { x: 0.1, y: 0.5 },
          ],
        },
      ],
    })
    const session = createMotionEditSession(fakeState({ zones: [tri] }).state, { commit: save.commit })
    // Dragging the apex onto the opposite vertex would collapse the ring.
    session.beginVertex('tri', 1, { x: 0.5, y: 0.1 })
    session.dragTo({ x: 0.1, y: 0.5 })
    session.endGesture()
    expect(session.zones()[0].polygons![0].points[1]).toEqual({ x: 0.5, y: 0.1 })
    expect(save.calls).toHaveLength(0)
  })

  it('removePolygon drops one sub-region, and the last one takes its zone', () => {
    const save = saver()
    const session = createMotionEditSession(fakeState({ zones: [zone('a')] }).state, { commit: save.commit })
    session.addArea()
    session.beginDraw({ x: 0.6, y: 0.6 })
    session.dragTo({ x: 0.8, y: 0.8 })
    session.endGesture()
    const [first, second] = session.zones()[0].polygons!
    session.removePolygon(second.id)
    expect(session.zones()[0].polygons).toHaveLength(1)
    expect(session.zones()[0].polygons![0].id).toBe(first.id)
    session.removePolygon(first.id)
    expect(session.zones()).toHaveLength(0)
  })
})
