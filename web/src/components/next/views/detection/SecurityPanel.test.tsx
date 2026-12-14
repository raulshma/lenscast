// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import detectionStatsFixture from '../../../../../contract/detection-stats.json'
import settingsFixture from '../../../../../contract/settings.json'
import suppressedEpisodesFixture from '../../../../../contract/suppressed-episodes.json'
import { en } from '../../../../i18n/en'
/** String-keyed view of the catalog for the dynamic-key lookups below. */
const enTable: Readonly<Record<string, string>> = en
import { getDetectionStats, getSuppressedEpisodes, getSuppressedSnapshot } from '../../../../api/client'
import {
  maskEditActive,
  resetMaskEditStoreForTests,
  zoneEditActive,
  zoneEditFocusZoneId,
  zoneEditKindIs,
} from '../../../../lib/maskEditStore'
import { motionZoneEditKind } from '../../../../lib/zoneEditKind'
import { hashRouter } from '../../../../lib/router'
import type { AllSettings, DetectionStats, DeviceStatus, MotionZone, SuppressedEpisodesResponse } from '../../../../types'
import { describeAddZoneOverInsecureOrigin } from '../../../../testing/addZone'
import { InspectorSectionContext } from '../../ui/SettingItem'
import SecurityPanel from './SecurityPanel'

// The form's own calls go unmocked where they are never made; the motion
// diagnostics block polls the device on mount, so its three reads are the
// ones answered here.
vi.mock('../../../../api/client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../../../api/client')>()),
  getDetectionStats: vi.fn(),
  getSuppressedEpisodes: vi.fn(),
  getSuppressedSnapshot: vi.fn(),
}))

const readStats = vi.mocked(getDetectionStats)
const readRecord = vi.mocked(getSuppressedEpisodes)

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  resetMaskEditStoreForTests()
})

function settings(motionZones: MotionZone[] = [], streaming: Partial<AllSettings['streaming']> = {}): AllSettings {
  return {
    ...settingsFixture,
    streaming: {
      ...settingsFixture.streaming,
      motionDetectionEnabled: true,
      motionSensitivityPercent: 50,
      motionZones,
      ...streaming,
    },
  } as unknown as AllSettings
}

/** A detection zone as the device stores one; unnamed unless a label is given. */
function zone(id: string, label = ''): MotionZone {
  return {
    id, label, enabled: true, x: 0.1, y: 0.1, width: 0.25, height: 0.25,
    polygons: [{ id: `${id}#0`, points: [ { x: 0.1, y: 0.1 }, { x: 0.35, y: 0.1 }, { x: 0.35, y: 0.35 }, { x: 0.1, y: 0.35 } ] }],
  }
}

function mount(
  readOnly = false,
  hiddenItems: readonly string[] = [],
  status: DeviceStatus | null = null,
  motionZones: MotionZone[] = [],
  streaming: Partial<AllSettings['streaming']> = {},
) {
  const updateStreamingAndSave = vi.fn()
  const updateStreamingDebounced = vi.fn()
  // The form's settings live behind an accessor, as the app's do: a test
  // replaces them the way a saved change arrives.
  const [state, setState] = createSignal(settings(motionZones, streaming))
  render(() => (
    <InspectorSectionContext.Provider value={{ hiddenItems: () => hiddenItems, readOnly: () => readOnly }}>
      <SecurityPanel
        settings={state}
        status={() => status}
        updateStreamingAndSave={updateStreamingAndSave}
        updateStreamingDebounced={updateStreamingDebounced}
      />
    </InspectorSectionContext.Provider>
  ))
  return { updateStreamingAndSave, updateStreamingDebounced, setState }
}

describe('SecurityPanel inspector bindings', () => {
  it('forwards toggles and debounced sliders to the shared settings handlers', () => {
    const { updateStreamingAndSave, updateStreamingDebounced } = mount()
    fireEvent.click(screen.getByRole('checkbox', { name: en['security.motion'] }))
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ motionDetectionEnabled: false })

    fireEvent.input(screen.getByRole('slider', { name: en['security.sensitivity'] }), { target: { value: '72' } })
    expect(updateStreamingDebounced).toHaveBeenCalledWith({ motionSensitivityPercent: 72 })
  })

  it('reveals and forwards motionPreRollSeconds when motion recording is enabled', () => {
    const { updateStreamingDebounced } = mount(false, [], null, [], {
      motionRecordingEnabled: true,
      motionPreRollSeconds: 3,
    })
    const slider = screen.getByRole('slider', { name: en['security.preRoll'] }) as HTMLInputElement
    expect(slider.value).toBe('3')
    fireEvent.input(slider, { target: { value: '10' } })
    expect(updateStreamingDebounced).toHaveBeenCalledWith({ motionPreRollSeconds: 10 })
  })

  it('disables and guards mutations in a read-only inspector', () => {
    const { updateStreamingAndSave, updateStreamingDebounced } = mount(true)
    const motion = screen.getByRole('checkbox', { name: en['security.motion'] }) as HTMLInputElement
    const sensitivity = screen.getByRole('slider', { name: en['security.sensitivity'] }) as HTMLInputElement
    expect(motion.disabled).toBe(true)
    expect(sensitivity.disabled).toBe(true)
    fireEvent.click(motion)
    fireEvent.input(sensitivity, { target: { value: '80' } })
    expect(updateStreamingAndSave).not.toHaveBeenCalled()
    expect(updateStreamingDebounced).not.toHaveBeenCalled()
  })

  it('suppresses hidden inspector items', () => {
    mount(false, ['security.motion', 'security.motionSensitivity'])
    expect(screen.queryByRole('checkbox', { name: en['security.motion'] })).toBeNull()
    expect(screen.queryByRole('slider', { name: en['security.sensitivity'] })).toBeNull()
  })
})

// The motion diagnostics stand under the object-detection controls and read
// the device while the form is open. The block's own wording, snapshots and
// clear are MotionDiagnostics's (MotionDiagnostics.test.tsx); what this file
// owns is when it stands, and that it reads against this form's settings.
describe('SecurityPanel — motion diagnostics', () => {
  const block = () => document.querySelector<HTMLElement>('.nx-motion-diag')
  const whyLines = () => [...document.querySelectorAll<HTMLElement>('.nx-diag-why')].map((line) => line.textContent)
  const gateOn: Partial<AllSettings['streaming']> = { mlDetectionEnabled: true }
  /** An en string with its placeholders filled, the way t() fills them. */
  const text = (key: string, params: Record<string, string | number> = {}): string =>
    Object.entries(params).reduce((out, [name, value]) => out.replace(`{${name}}`, String(value)), enTable[key])

  beforeEach(() => {
    readStats.mockReset().mockResolvedValue(detectionStatsFixture as DetectionStats)
    // The fixture's first entry: a cat at 44%.
    readRecord.mockReset().mockResolvedValue(suppressedEpisodesFixture as SuppressedEpisodesResponse)
    vi.mocked(getSuppressedSnapshot).mockReset().mockResolvedValue({ snapshotJpegBase64: null })
  })

  it('stands while object detection is on, and not with it off', async () => {
    const { setState } = mount()
    expect(block()).toBeNull()
    expect(readStats).not.toHaveBeenCalled()

    setState(settings([], gateOn))
    await waitFor(() => expect(block()).not.toBeNull())
    expect(readStats).toHaveBeenCalledTimes(1)
    expect(readRecord).toHaveBeenCalledTimes(1)
    // Its own section: under the object-detection controls, above continuous recording.
    const section = block()!.closest('.nx-security-section')!
    expect(section.previousElementSibling!.textContent).toContain(en['security.model'])
    expect(section.nextElementSibling!.textContent).toContain(en['security.continuous'])
  })

  it('reads the record against the form’s settings as they are saved', async () => {
    const { setState } = mount(false, [], null, [], gateOn)
    await waitFor(() => expect(whyLines()).toHaveLength(2))
    expect(whyLines()[0]).toBe(text('security.diag.whyBelowFloor', { label: 'cat', pct: 44, floor: 60 }))

    // The floor drops below the cat's score: it would alert now.
    const current = settings([], gateOn)
    setState({ ...current, streaming: { ...current.streaming, mlMinScorePercent: 40 } })
    expect(whyLines()[0]).toBe(text('security.diag.whyPassesNow', { label: 'cat', pct: 44, floor: 40 }))

    // Pets switched off instead.
    const lowered = settings([], gateOn)
    setState({ ...lowered, streaming: { ...lowered.streaming, mlIncludePets: false } })
    expect(whyLines()[0]).toBe(text('security.diag.whyClassOff', { label: 'cat', pct: 44 }))
  })

  it('hides with its inspector item', () => {
    mount(false, ['security.diag'], null, [], gateOn)
    expect(block()).toBeNull()
  })
})

// Object detection is a filter on motion (lib/mlMotionPolicy, issue #42): the
// gate's switch on with motion off brings motion on in the same write, and
// motion off under it leaves it on but inactive. The rule is the form's
// (useSecurityForm.test); what this file owns is the panel around the shared
// switch field — its write, the banner that says inactive with the way out,
// and what stands under the switch while the gate cannot run.
describe('SecurityPanel — object detection and motion (issue #42)', () => {
  const gateOn: Partial<AllSettings['streaming']> = { mlDetectionEnabled: true }
  const motionOff: Partial<AllSettings['streaming']> = { motionDetectionEnabled: false }
  const mlSwitch = () => screen.getByRole('checkbox', { name: en['security.ml'] }) as HTMLInputElement
  const wayOut = () => screen.getByRole('button', { name: en['security.turnMotionOn'] }) as HTMLButtonElement
  const inactiveBanner = () => document.querySelector<HTMLElement>('.nx-banner-with-action')
  /** The gate's own settings: what it alerts on, and how surely. */
  const gateSettings = () =>
    [
      screen.getByRole('slider', { name: en['security.minConfidence'] }),
      screen.getByRole('checkbox', { name: en['security.people'] }),
      screen.getByRole('checkbox', { name: en['security.animals'] }),
      screen.getByRole('checkbox', { name: en['security.vehicles'] }),
    ] as HTMLInputElement[]

  beforeEach(() => {
    readStats.mockReset().mockResolvedValue(detectionStatsFixture as DetectionStats)
    readRecord.mockReset().mockResolvedValue(suppressedEpisodesFixture as SuppressedEpisodesResponse)
    vi.mocked(getSuppressedSnapshot).mockReset().mockResolvedValue({ snapshotJpegBase64: null })
  })

  it('switching object detection on with motion off brings motion on in the same write', () => {
    const { updateStreamingAndSave } = mount(false, [], null, [], { ...motionOff, mlDetectionEnabled: false })

    fireEvent.click(mlSwitch())
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ mlDetectionEnabled: true, motionDetectionEnabled: true })
  })

  it('switching it on with motion already on writes the switch alone', () => {
    const { updateStreamingAndSave } = mount(false, [], null, [], { motionDetectionEnabled: true, mlDetectionEnabled: false })

    fireEvent.click(mlSwitch())
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ mlDetectionEnabled: true })
  })

  it('switching it off writes the switch alone — motion stays as it stands', () => {
    const { updateStreamingAndSave } = mount(false, [], null, [], { ...motionOff, ...gateOn })

    fireEvent.click(mlSwitch())
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ mlDetectionEnabled: false })
  })

  it('motion’s switch writes motion alone — under the gate, the preference stands through the pause', () => {
    const { updateStreamingAndSave } = mount(false, [], null, [], { motionDetectionEnabled: true, ...gateOn })

    fireEvent.click(screen.getByRole('checkbox', { name: en['security.motion'] }))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ motionDetectionEnabled: false })
  })

  it('motion off under the gate says "on but inactive" — once, under the switch — with the way out', () => {
    const { updateStreamingAndSave } = mount(false, [], null, [], { ...motionOff, ...gateOn })

    const banner = inactiveBanner()
    expect(banner).not.toBeNull()
    expect(banner!.classList.contains('nx-banner-warning')).toBe(true)
    expect(banner!.getAttribute('role')).toBe('status')
    // Said once: the switch's own hint steps aside where the banner follows.
    expect(screen.getAllByText(en['security.mlInactive'])).toHaveLength(1)
    expect(screen.queryByText(en['security.mlDesc'])).toBeNull()
    // Under the switch, in the switch's own section.
    const section = banner!.closest('.nx-security-section')!
    expect(section.firstElementChild!.textContent).toContain(en['security.ml'])
    expect(section.firstElementChild).toBe(banner!.previousElementSibling)

    fireEvent.click(wayOut())
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ motionDetectionEnabled: true })
  })

  it('with the gate running the description stands, nothing warns, and the gate’s settings are live', () => {
    mount(false, [], null, [], { motionDetectionEnabled: true, ...gateOn })

    expect(screen.getByText(en['security.mlDesc'])).toBeTruthy()
    expect(inactiveBanner()).toBeNull()
    expect(screen.queryByText(en['security.mlInactive'])).toBeNull()
    for (const control of gateSettings()) expect(control.disabled).toBe(false)
  })

  it('with the gate off the description still explains the switch, and its settings stand disabled', () => {
    mount(false, [], null, [], { ...motionOff, mlDetectionEnabled: false })

    expect(screen.getByText(en['security.mlDesc'])).toBeTruthy()
    expect(inactiveBanner()).toBeNull()
    for (const control of gateSettings()) expect(control.disabled).toBe(true)
  })

  it('while the gate is on but inactive: its settings stand disabled, the diagnostics stand down, the model download stays open', () => {
    mount(false, [], null, [], { ...motionOff, ...gateOn })

    for (const control of gateSettings()) expect(control.disabled).toBe(true)
    expect(document.querySelector('.nx-motion-diag')).toBeNull()
    expect(readStats).not.toHaveBeenCalled()
    expect((screen.getByRole('button', { name: en['security.modelDownload'] }) as HTMLButtonElement).disabled).toBe(false)
  })

  it('the warning hides with the switch’s inspector item', () => {
    mount(false, ['security.ml'], null, [], { ...motionOff, ...gateOn })
    expect(inactiveBanner()).toBeNull()
    expect(screen.queryByText(en['security.mlInactive'])).toBeNull()
  })

  it('a read-only inspector disables the way out too, and it writes nothing', () => {
    const { updateStreamingAndSave } = mount(true, [], null, [], { ...motionOff, ...gateOn })

    expect(wayOut().disabled).toBe(true)
    fireEvent.click(wayOut())
    expect(updateStreamingAndSave).not.toHaveBeenCalled()
  })
})

// jsdom lays nothing out, so where the way out sits is pinned where it is
// written: the detection view's stylesheet.
describe('the warning’s layout, as written in detection.css', () => {
  const css = readFileSync(
    resolve(process.cwd(), 'src/styles/next/views/detection.css'),
    'utf8',
  ).replace(/\/\*[\s\S]*?\*\//g, '')
  const body = (selector: string): string => {
    const found = [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].find((match) => match[1].trim() === selector)
    expect(found, `no rule for ${selector} in detection.css`).toBeDefined()
    return found![2]
  }

  it('the verb sits at the right, and the banner wraps under it when there is no room', () => {
    expect(body("[data-ui='next'] .nx-banner-with-action")).toMatch(/flex-wrap:\s*wrap/)
    const verb = body("[data-ui='next'] .nx-banner-with-action > .nx-btn")
    expect(verb).toMatch(/margin-left:\s*auto/)
    expect(verb).toMatch(/flex-shrink:\s*0/)
  })
})

// The issue-#28 regression (Add zone over plain http) is stated once for both
// Detection surfaces in testing/addZone; this file wires it to the beta panel.
describeAddZoneOverInsecureOrigin('SecurityPanel', (props) =>
  render(() => (
    <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: () => false }}>
      <SecurityPanel {...props} />
    </InspectorSectionContext.Provider>
  )),
)

// "Edit zones" arms the Live stage's motion-zone editor and routes there. The
// editor itself is LiveView's (LiveView.test.tsx); what this file owns is the
// button: when it may arm, what it says when it may not, and that it never
// saves anything itself.
describe('SecurityPanel — "Edit zones"', () => {
  const streamStatus = (on: boolean): DeviceStatus =>
    ({ streaming: { webStreamingActive: on, isActive: on } }) as unknown as DeviceStatus
  const editZones = () => screen.getByRole('button', { name: en['security.editZones'] }) as HTMLButtonElement

  beforeEach(() => {
    resetMaskEditStoreForTests()
    hashRouter().navigate({ name: 'detection' })
    expect(zoneEditActive()).toBe(false)
  })

  it('arms the motion-zone editor and routes to Live, where the zones are drawn', () => {
    const { updateStreamingAndSave } = mount(false, [], streamStatus(true))
    expect(hashRouter().route().name).toBe('detection')

    fireEvent.click(editZones())
    expect(zoneEditActive()).toBe(true)
    expect(zoneEditKindIs(motionZoneEditKind)).toBe(true)
    // Not the masking editor's request.
    expect(maskEditActive()).toBe(false)
    // The Security panel names no zone: the editor opens on the first.
    expect(zoneEditFocusZoneId(motionZoneEditKind)).toBeNull()
    expect(hashRouter().route().name).toBe('live')
    // Arming is free — the list is the editor's to save, on its own terms.
    expect(updateStreamingAndSave).not.toHaveBeenCalled()
  })

  it('is an enabled button with nothing to explain while the stream is on', () => {
    mount(false, [], streamStatus(true))
    expect(editZones().disabled).toBe(false)
    expect(editZones().hasAttribute('data-tooltip')).toBe(false)
  })

  it('is disabled while the web stream is off, says why as its tooltip, and arms nothing', () => {
    const { updateStreamingAndSave } = mount(false, [], streamStatus(false))
    const edit = editZones()
    expect(edit.disabled).toBe(true)
    // The reason reaches the button: the kit's Button forwards only its own
    // props, so a stray data-tooltip spread would be dropped in silence.
    expect(edit.getAttribute('data-tooltip')).toBe(en['security.streamOffHint'])

    fireEvent.click(edit)
    expect(zoneEditActive()).toBe(false)
    expect(hashRouter().route().name).toBe('detection')
    expect(updateStreamingAndSave).not.toHaveBeenCalled()
  })

  it('a status that has not loaded counts as no stream', () => {
    mount()
    expect(editZones().disabled).toBe(true)
    expect(editZones().getAttribute('data-tooltip')).toBe(en['security.streamOffHint'])
  })

  it('prints the reason on the row while the stream is off: a disabled button is not one a keyboard can reach', () => {
    mount(false, [], streamStatus(false))
    expect(screen.getByText(en['security.streamOffHint'])).toBeTruthy()
  })

  it('prints nothing on the row while the stream is on', () => {
    mount(false, [], streamStatus(true))
    expect(screen.queryByText(en['security.streamOffHint'])).toBeNull()
  })

  it('is disabled for a read-only inspector even with the stream on, and arms nothing', () => {
    mount(true, [], streamStatus(true))
    expect(editZones().disabled).toBe(true)
    fireEvent.click(editZones())
    expect(zoneEditActive()).toBe(false)
    expect(hashRouter().route().name).toBe('detection')
  })

  it('leaves "Add zone" the quick list it was: it adds its own zone and stays put', () => {
    const { updateStreamingAndSave } = mount(false, [], streamStatus(true))
    const before = document.querySelectorAll('.nx-zone-row').length
    fireEvent.click(screen.getByRole('button', { name: en['security.addZone'] }))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    const patch = updateStreamingAndSave.mock.calls[0][0]
    expect(patch!.motionZones).toHaveLength(before + 1)
    // The added zone is the kind's own — what a drawn zone starts life as.
    const added = patch!.motionZones![before]
    expect(added.label).toBe(`Zone ${before + 1}`)
    expect(added.enabled).toBe(true)
    expect(Object.keys(added).sort()).toEqual(['color', 'enabled', 'height', 'id', 'label', 'polygons', 'width', 'x', 'y'])
    expect(zoneEditActive()).toBe(false)
    expect(hashRouter().route().name).toBe('detection')
  })

  it('"Add zone" needs no stream: it works with the web stream off', () => {
    const { updateStreamingAndSave } = mount(false, [], streamStatus(false))
    expect(editZones().disabled).toBe(true)
    fireEvent.click(screen.getByRole('button', { name: en['security.addZone'] }))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
  })
})

// Each zone row carries a key — the zone's name — that opens the editor on
// that zone, the way a Privacy Masking row's key does. It is the "Edit zones"
// call sequence with the zone named, and stands down under the same terms.
describe("SecurityPanel — a zone row's key", () => {
  const streamStatus = (on: boolean): DeviceStatus =>
    ({ streaming: { webStreamingActive: on, isActive: on } }) as unknown as DeviceStatus
  /** The key of the row whose zone reads `name` on screen. */
  const zoneKey = (name: string) =>
    screen.getByRole('button', { name: `${name} · ${en['security.editZoneTitle']}` }) as HTMLButtonElement

  beforeEach(() => {
    resetMaskEditStoreForTests()
    hashRouter().navigate({ name: 'detection' })
    expect(zoneEditActive()).toBe(false)
  })

  it('opens the editor on that zone: arms the motion edit naming it, and routes to Live', () => {
    const { updateStreamingAndSave } = mount(false, [], streamStatus(true), [zone('door'), zone('window')])

    fireEvent.click(zoneKey('Zone 2'))
    expect(zoneEditKindIs(motionZoneEditKind)).toBe(true)
    expect(zoneEditFocusZoneId(motionZoneEditKind)).toBe('window')
    expect(hashRouter().route().name).toBe('live')
    // Arming is free — the list is the editor's to save, on its own terms.
    expect(updateStreamingAndSave).not.toHaveBeenCalled()
  })

  it('is named for its zone: the label when it has one, its number when it does not', () => {
    mount(false, [], streamStatus(true), [zone('a', 'Doorway'), zone('b')])
    expect(zoneKey('Doorway')).toBeTruthy()
    expect(zoneKey('Zone 2')).toBeTruthy()
  })

  it('explains itself while it works', () => {
    mount(false, [], streamStatus(true), [zone('a', 'Doorway')])
    const key = zoneKey('Doorway')
    expect(key.disabled).toBe(false)
    expect(key.getAttribute('data-tooltip')).toBe(en['security.editZoneTitle'])
  })

  it('stands down while the web stream is off, says why, and arms nothing', () => {
    mount(false, [], streamStatus(false), [zone('a', 'Doorway')])
    const key = zoneKey('Doorway')
    expect(key.disabled).toBe(true)
    expect(key.getAttribute('data-tooltip')).toBe(en['security.streamOffHint'])

    fireEvent.click(key)
    expect(zoneEditActive()).toBe(false)
    expect(hashRouter().route().name).toBe('detection')
  })

  it('stands down for a read-only inspector even with the stream on, and arms nothing', () => {
    mount(true, [], streamStatus(true), [zone('a', 'Doorway')])
    const key = zoneKey('Doorway')
    expect(key.disabled).toBe(true)
    fireEvent.click(key)
    expect(zoneEditActive()).toBe(false)
    expect(hashRouter().route().name).toBe('detection')
  })

  it('is the editor\'s way in under the same item as "Edit zones": hiding that item hides both, and leaves "Add zone"', () => {
    mount(false, ['security.edit'], streamStatus(true), [zone('a', 'Doorway')])
    expect(screen.queryByRole('button', { name: en['security.editZones'] })).toBeNull()
    expect(screen.queryByRole('button', { name: `Doorway · ${en['security.editZoneTitle']}` })).toBeNull()
    expect(screen.getByRole('button', { name: en['security.addZone'] })).toBeTruthy()
  })
})
