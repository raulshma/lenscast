// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, within } from '@solidjs/testing-library'
import { createSignal, Show } from 'solid-js'
import settingsFixture from '../../../../../../contract/settings.json'
import { en } from '../../../../../i18n/en'
import { resetMaskEditStoreForTests } from '../../../../../lib/maskEditStore'
import type { AllSettings, MotionZone } from '../../../../../types'
import type { PlayerMode } from '../../../../../video/playerLadder'
import { InspectorSectionContext } from '../../../ui/SettingItem'
import { FIELD_COMMIT_DELAY_MS } from './zoneInspectorFields'
import { createMotionEditSession, type MotionEditState } from './motionEditSession'
import MotionZoneInspector from './MotionZoneInspector'

// The motion-zone editor's inspector over a real session, in jsdom: the
// list, the selected zone's settings, the motion-off warning — and how many
// saves each edit makes, since `updateZone` is one PUT per call. The clock is
// faked (timeouts only: Solid's effects are synchronous and must keep
// running), so the debounce is read off the dial, not waited on. The
// geometry fields are the masking inspector's, lifted to zoneInspectorFields
// and tested in full there (MaskZoneInspector.test.tsx); here they are read
// once, under their motion keys.

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
})

afterEach(() => {
  cleanup()
  resetMaskEditStoreForTests()
  vi.useRealTimers()
})

function zone(id: string, overrides: Partial<MotionZone> = {}): MotionZone {
  const base: MotionZone = { id, label: '', enabled: true, x: 0.25, y: 0.25, width: 0.25, height: 0.25, ...overrides }
  return {
    ...base,
    polygons: base.polygons ?? [{ id: `${base.id}#0`, points: [ { x: base.x, y: base.y }, { x: base.x + base.width, y: base.y }, { x: base.x + base.width, y: base.y + base.height }, { x: base.x, y: base.y + base.height } ] }],
  }
}

/** The commit spy's call count: one call is one PUT on the wire. */
type Commit = ReturnType<typeof vi.fn<(zones: MotionZone[]) => Promise<void>>>

/**
 * The inspector over a real session. Mounted bare by default, the way the
 * Live view mounts it — the editor's inspector column sits outside any
 * InspectorPanelFrame, so it finds no section context there. A test that
 * asks for a read-only or hidden-items host gets a context, as a framed
 * host would give it.
 */
function mountInspector(
  zones: MotionZone[],
  opts: { focus?: string | null; motionOn?: boolean; readOnly?: boolean; hidden?: readonly string[] } = {},
) {
  const commit = vi.fn((_zones: MotionZone[]): Promise<void> => Promise.resolve())
  const onError = vi.fn()
  const doc = (): AllSettings =>
    ({
      ...settingsFixture,
      streaming: { ...settingsFixture.streaming, motionZones: zones, motionDetectionEnabled: opts.motionOn ?? true },
    }) as unknown as AllSettings
  const [settings, setSettings] = createSignal<AllSettings | null>(doc())
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>('mjpeg')
  // The debounced mirror write as the app's really lands: the patch reaches
  // the mirror, so whatever reads it live (the motion-off warning) follows.
  const updateStreamingDebounced = vi.fn((patch: Partial<AllSettings['streaming']>) => {
    setSettings((prev) =>
      ({ ...prev!, streaming: { ...prev!.streaming, ...patch } }) as AllSettings,
    )
  })
  const state: MotionEditState = { settings, playerMode, setPlayerMode, updateStreamingDebounced }
  const session = createMotionEditSession(state, { focusZoneId: opts.focus === undefined ? null : opts.focus, commit, onError })
  const section = { hiddenItems: () => opts.hidden ?? [], readOnly: () => opts.readOnly ?? false }
  const framed = opts.readOnly !== undefined || opts.hidden !== undefined
  render(() => (
    <Show when={framed} fallback={<MotionZoneInspector session={session} />}>
      <InspectorSectionContext.Provider value={section}>
        <MotionZoneInspector session={session} />
      </InspectorSectionContext.Provider>
    </Show>
  ))
  return { session, commit, onError, updateStreamingDebounced }
}

/** The zone as the last save sent it — or null if nothing was saved. */
function savedZone(commit: Commit, id: string): MotionZone | null {
  const last: MotionZone[] | undefined = commit.mock.lastCall?.[0]
  return last?.find((item) => item.id === id) ?? null
}

const zoneName = (n: number) => en['security.zone'].replace('{n}', String(n))
/** The inspector's panel titles in order: the list's, then the selected zone's (when there is one). */
const titles = () => [...document.querySelectorAll('.nx-mask-inspector .nx-panel-title')].map((el) => el.textContent)
const row = (id: string) => document.querySelector<HTMLElement>(`.nx-mask-zone-row[data-zone-id="${id}"]`)
const pick = (id: string) => within(row(id)!).getByRole('button')
const rowSwitch = (id: string) => within(row(id)!).getByRole('checkbox') as HTMLInputElement
const labelInput = () => screen.getByLabelText(en['security.label']) as HTMLInputElement
const enabledSwitch = () => screen.getByLabelText(en['security.enabled']) as HTMLInputElement
const percentInput = (key: 'x' | 'y' | 'width' | 'height') =>
  screen.getByLabelText(en[`security.${key}`]) as HTMLInputElement
/** The motion-off warning row, when the master switch is off. */
const warnRow = () => document.querySelector('.nx-banner-warning')

/** After the hand has gone quiet for longer than the commit delay. */
const settle = () => vi.advanceTimersByTime(FIELD_COMMIT_DELAY_MS + 1)

/**
 * After the commit queue has drained. Only one save is ever on the wire: a
 * second made before the first settles is held and sent a microtask later,
 * so a test that makes two must let that microtask run before it counts.
 */
async function drained(): Promise<void> {
  for (let tick = 0; tick < 5; tick++) await Promise.resolve()
}

describe('MotionZoneInspector — the list', () => {
  it('no zones: the empty state says to draw — the editor is already open here — and nothing to select or remove', () => {
    mountInspector([])
    // The "No zones" wording is the Security panel's, where "Edit zones" is
    // a button to click; the inspector's empty state is shown with the editor
    // open, so it says how to draw.
    expect(screen.getByText(en['security.editor.drawHint'])).toBeTruthy()
    expect(screen.queryByText(en['security.noZones'])).toBeNull()
    expect(document.querySelector('.nx-mask-zone-row')).toBeNull()
    expect(screen.queryByText(en['security.editor.selectHint'])).toBeNull()
    expect(screen.queryByRole('button', { name: en['security.removeZone'] })).toBeNull()
    expect(screen.queryByLabelText(en['security.label'])).toBeNull()
  })

  it('zones but no selection: one row each — name and on/off — and the hint to pick one', () => {
    // The session opens on the first zone; "nothing picked" is asked for.
    const { session } = mountInspector([zone('a', { label: 'Doorway' }), zone('b', { enabled: false })])
    session.select(null)
    expect(session.selectedId()).toBeNull()
    expect(document.querySelectorAll('.nx-mask-zone-row')).toHaveLength(2)
    expect(screen.getByText('Doorway')).toBeTruthy()
    expect(screen.getByText(zoneName(2))).toBeTruthy()
    // A disabled zone is still a row, marked as off and switched off.
    expect(row('b')!.classList.contains('nx-mask-zone-row-disabled')).toBe(true)
    expect(rowSwitch('b').checked).toBe(false)
    expect(rowSwitch('a').checked).toBe(true)
    // No row is chosen yet.
    for (const el of document.querySelectorAll('.nx-mask-zone-pick')) expect(el.getAttribute('aria-pressed')).toBe('false')
    expect(screen.getByText(en['security.editor.selectHint'])).toBeTruthy()
    expect(screen.queryByLabelText(en['security.label'])).toBeNull()
  })

  it('the list is titled "Detection Zones", not with the privacy vocabulary', () => {
    mountInspector([zone('a')])
    expect(titles()[0]).toBe(en['security.zones'])
    expect(screen.queryByText(en['privacy.zones'].replace('{count}', '1'))).toBeNull()
  })

  it('a labelled zone is named by its label, in the list and as the details title', () => {
    const { session } = mountInspector([zone('a', { label: 'Front door' })])
    expect(session.selectedId()).toBe('a')
    expect(titles()).toEqual([en['security.zones'], 'Front door', en['security.editor.areas'].replace('{count}', '1')])
    // Once in the list, once as the selected zone's title.
    expect(screen.getAllByText('Front door').length).toBe(2)
  })

  it("an unnamed zone is \"Zone n\" by its place in the list", () => {
    mountInspector([zone('a', { label: 'Driveway' }), zone('b')])
    expect(row('a')!.querySelector('.nx-mask-zone-name')!.textContent).toBe('Driveway')
    expect(row('b')!.querySelector('.nx-mask-zone-name')!.textContent).toBe(zoneName(2))
  })

  it('clicking a row selects it, highlights it, and opens its settings', () => {
    const { session } = mountInspector([zone('a'), zone('b', { label: 'Gate' })])
    session.select(null)
    expect(screen.queryByLabelText(en['security.label'])).toBeNull()
    fireEvent.click(pick('b'))
    expect(session.selectedId()).toBe('b')
    expect(row('b')!.classList.contains('nx-mask-zone-row-selected')).toBe(true)
    expect(pick('b').getAttribute('aria-pressed')).toBe('true')
    expect(row('a')!.classList.contains('nx-mask-zone-row-selected')).toBe(false)
    expect(pick('a').getAttribute('aria-pressed')).toBe('false')
    expect(labelInput().value).toBe('Gate')

    // The row is the target, not only its name: a click on the row itself —
    // the strip its highlight covers, beside the switch — selects as well.
    session.select('a')
    fireEvent.click(row('b')!)
    expect(session.selectedId()).toBe('b')
  })

  it("the row's switch turns that zone off without moving the selection", () => {
    const { session, commit } = mountInspector([zone('a'), zone('b')], { focus: 'a' })
    fireEvent.click(rowSwitch('b'))
    // The selection stayed where it was: the details still belong to a.
    expect(session.selectedId()).toBe('a')
    expect(labelInput().placeholder).toBe(en['security.labelPlaceholder'])
    // b alone changed, in one save.
    expect(commit).toHaveBeenCalledTimes(1)
    expect(savedZone(commit, 'b')!.enabled).toBe(false)
    expect(savedZone(commit, 'a')).toEqual(zone('a'))
    expect(row('b')!.classList.contains('nx-mask-zone-row-disabled')).toBe(true)
    expect(rowSwitch('b').checked).toBe(false)
  })

  it("each row's switch is named for its zone", () => {
    mountInspector([zone('a', { label: 'Doorway' }), zone('b')])
    expect(rowSwitch('a').getAttribute('aria-label')).toBe(`Doorway · ${en['security.enabled']}`)
    expect(rowSwitch('b').getAttribute('aria-label')).toBe(`Zone 2 · ${en['security.enabled']}`)
  })
})

describe('MotionZoneInspector — the selected zone', () => {
  it('shows the zone as it is: label and switch — and nothing a motion zone does not have', () => {
    mountInspector([zone('a', { label: 'Door', enabled: false })])
    expect(titles()[1]).toBe('Door')
    expect(labelInput().value).toBe('Door')
    expect(labelInput().placeholder).toBe(en['security.labelPlaceholder'])
    expect(enabledSwitch().checked).toBe(false)
    // No mask type, no mask parameters: those are a masking zone's fields.
    expect(screen.queryByText(en['privacy.maskType'])).toBeNull()
    expect(screen.queryByText(en['privacy.pixelSize'])).toBeNull()
    expect(screen.queryByText(en['privacy.blurRadius'])).toBeNull()
    expect(document.querySelector('select')).toBeNull()
  })

  it('the enabled switch commits once, on the change', async () => {
    const { session, commit } = mountInspector([zone('a')])
    fireEvent.click(enabledSwitch())
    expect(commit).toHaveBeenCalledTimes(1)
    expect(savedZone(commit, 'a')!.enabled).toBe(false)
    expect(session.selectedZone()!.enabled).toBe(false)
    await drained()
    expect(rowSwitch('a').checked).toBe(false)
  })

  it('"Remove zone" removes the selected zone, and the selection moves to its neighbour', () => {
    const { session, commit } = mountInspector([zone('a'), zone('b'), zone('c')])
    fireEvent.click(screen.getByRole('button', { name: en['security.removeZone'] }))
    expect(session.zones().map((item) => item.id)).toEqual(['b', 'c'])
    expect(session.selectedId()).toBe('b')
    expect(commit).toHaveBeenCalledTimes(1)
    expect(commit.mock.calls[0][0].map((item) => item.id)).toEqual(['b', 'c'])
    expect(row('a')).toBeNull()
    expect(labelInput()).toBeTruthy()
    // Removing the last one leaves the empty state and nothing selected.
    fireEvent.click(screen.getByRole('button', { name: en['security.removeZone'] }))
    fireEvent.click(screen.getByRole('button', { name: en['security.removeZone'] }))
    expect(session.zones()).toEqual([])
    expect(session.selectedId()).toBeNull()
    expect(screen.getByText(en['security.editor.drawHint'])).toBeTruthy()
    expect(screen.queryByRole('button', { name: en['security.removeZone'] })).toBeNull()
  })
})

describe('MotionZoneInspector — save volume', () => {
  it('a label is typed as one save: nothing per keystroke, one once the hand settles', () => {
    const { session, commit } = mountInspector([zone('a')])
    const input = labelInput()
    for (const text of ['D', 'Dr', 'Dri', 'Driv', 'Driveway']) {
      fireEvent.input(input, { target: { value: text } })
      // The field follows the hand at once.
      expect(input.value).toBe(text)
    }
    expect(commit).not.toHaveBeenCalled()
    expect(session.selectedZone()!.label).toBe('')

    vi.advanceTimersByTime(FIELD_COMMIT_DELAY_MS - 1)
    expect(commit).not.toHaveBeenCalled()

    vi.advanceTimersByTime(1)
    expect(commit).toHaveBeenCalledTimes(1)
    expect(savedZone(commit, 'a')!.label).toBe('Driveway')
    expect(session.selectedZone()!.label).toBe('Driveway')
    // The details title took the name once it was the zone's.
    expect(screen.getAllByText('Driveway').length).toBe(2)

    // Settled: the clock running on adds nothing.
    vi.advanceTimersByTime(FIELD_COMMIT_DELAY_MS * 3)
    expect(commit).toHaveBeenCalledTimes(1)
  })

  it('leaving the label field saves what is on screen at once, and only once', () => {
    const { session, commit } = mountInspector([zone('a')])
    fireEvent.input(labelInput(), { target: { value: 'Gate' } })
    fireEvent.blur(labelInput())
    expect(commit).toHaveBeenCalledTimes(1)
    expect(session.selectedZone()!.label).toBe('Gate')
    settle()
    expect(commit).toHaveBeenCalledTimes(1)
  })

  it('a blur with nothing typed saves nothing', () => {
    const { commit } = mountInspector([zone('a')])
    fireEvent.blur(labelInput())
    settle()
    expect(commit).not.toHaveBeenCalled()
  })

  it('Enter in the label field is the commit', () => {
    const { session, commit } = mountInspector([zone('a')])
    const input = labelInput()
    input.focus()
    fireEvent.input(input, { target: { value: 'Gate' } })
    expect(commit).not.toHaveBeenCalled()
    fireEvent.keyDown(input, { key: 'Enter' })
    expect(commit).toHaveBeenCalledTimes(1)
    expect(session.selectedZone()!.label).toBe('Gate')
  })

  it('clearing the name is a save too: the zone goes back to being "Zone n"', () => {
    const { session, commit } = mountInspector([zone('a', { label: 'Gate' })])
    fireEvent.input(labelInput(), { target: { value: '' } })
    fireEvent.blur(labelInput())
    expect(commit).toHaveBeenCalledTimes(1)
    expect(savedZone(commit, 'a')!.label).toBe('')
    expect(session.selectedZone()!.label).toBe('')
    expect(row('a')!.querySelector('.nx-mask-zone-name')!.textContent).toBe(zoneName(1))
  })
})

describe('MotionZoneInspector — fine-tune', () => {
  function openFineTune() {
    const button = screen.getByRole('button', { name: en['security.editor.fineTune'] })
    expect(button.getAttribute('aria-expanded')).toBe('false')
    expect(screen.queryByLabelText(en['security.x'])).toBeNull()
    fireEvent.click(button)
    expect(button.getAttribute('aria-expanded')).toBe('true')
    expect(document.getElementById(button.getAttribute('aria-controls')!)).toBe(document.querySelector('.nx-mask-grid'))
    return button
  }

  it('stays collapsed until asked for', () => {
    mountInspector([zone('a')])
    openFineTune()
  })

  it('holds the four fields in whole percent under their own keys, each with its bounds', () => {
    mountInspector([zone('a', { x: 0.1, y: 0.2, width: 0.3, height: 0.4 })])
    openFineTune()
    const expected: Array<['x' | 'y' | 'width' | 'height', string, number, number]> = [
      ['x', '10', 0, 100],
      ['y', '20', 0, 100],
      ['width', '30', 1, 100],
      ['height', '40', 1, 100],
    ]
    for (const [key, value, min, max] of expected) {
      const input = percentInput(key)
      expect(input.value, key).toBe(value)
      expect(input.getAttribute('min'), key).toBe(String(min))
      expect(input.getAttribute('max'), key).toBe(String(max))
      expect(input.getAttribute('step'), key).toBe('1')
      expect(input.type, key).toBe('number')
    }
  })

  it('Enter commits the number; no keystroke is a save', () => {
    const { session, commit } = mountInspector([zone('a')])
    openFineTune()
    const x = percentInput('x')
    x.focus()
    for (const value of ['6', '60']) {
      fireEvent.input(x, { target: { value } })
      expect(commit).not.toHaveBeenCalled()
    }
    expect(session.selectedZone()!.x).toBe(0.25)
    fireEvent.keyDown(x, { key: 'Enter' })
    expect(commit).toHaveBeenCalledTimes(1)
    expect(session.selectedZone()!.x).toBe(0.6)
    expect(savedZone(commit, 'a')!.x).toBe(0.6)
  })

  it("a width past the frame is cut to the room its origin has — the frame rule is the session's", () => {
    const { session, commit } = mountInspector([zone('a', { x: 0.8, width: 0.1 })])
    openFineTune()
    fireEvent.input(percentInput('width'), { target: { value: '60' } })
    fireEvent.blur(percentInput('width'))
    expect(commit).toHaveBeenCalledTimes(1)
    expect(session.selectedZone()!.x).toBe(0.8)
    expect(session.selectedZone()!.width).toBe(0.2)
    expect(percentInput('width').value).toBe('20')
  })

  it("a number that is not one puts the zone's value back and saves nothing", () => {
    const { commit } = mountInspector([zone('a')])
    openFineTune()
    const height = percentInput('height')
    fireEvent.input(height, { target: { value: '' } })
    fireEvent.blur(height)
    expect(height.value).toBe('25')
    expect(commit).not.toHaveBeenCalled()
  })

  it('a stored fraction the whole-percent display rounds is settable by typing what it shows', () => {
    // 0.315 sits on the editor's four-decimal grid but shows as 32; typing
    // the displayed 32 used to be dropped as a no-op, leaving 31.5% forever
    // un-typable. Found driving the real device (ft round-trip).
    const { session, commit } = mountInspector([zone('a', { y: 0.315 })])
    openFineTune()
    const y = percentInput('y')
    expect(y.value).toBe('32')
    fireEvent.input(y, { target: { value: '32' } })
    fireEvent.blur(y)
    expect(commit).toHaveBeenCalledTimes(1)
    expect(session.selectedZone()!.y).toBe(0.32)
    // The display stays the whole percent the session now holds.
    expect(y.value).toBe('32')
  })

  it('the same entry over a zone that already holds it saves nothing', () => {
    const { commit } = mountInspector([zone('a', { y: 0.32 })])
    openFineTune()
    const y = percentInput('y')
    fireEvent.input(y, { target: { value: '32' } })
    fireEvent.blur(y)
    expect(commit).not.toHaveBeenCalled()
  })

  it('a blur without keystrokes commits nothing', () => {
    const { commit } = mountInspector([zone('a', { y: 0.315 })])
    openFineTune()
    const y = percentInput('y')
    y.focus()
    fireEvent.blur(y)
    expect(commit).not.toHaveBeenCalled()
  })
})

describe('MotionZoneInspector — the motion master switch', () => {
  it('motion detection on: no warning row', () => {
    mountInspector([zone('a')], { motionOn: true })
    expect(warnRow()).toBeNull()
    expect(screen.queryByText(en['security.editor.motionOff'])).toBeNull()
    expect(screen.queryByRole('button', { name: en['security.editor.motionOffAction'] })).toBeNull()
  })

  it('motion detection off: the warning leads the inspector, saying why, with the compact action', () => {
    mountInspector([zone('a')], { motionOn: false })
    const row = warnRow()
    expect(row).not.toBeNull()
    expect(row!.getAttribute('role')).toBe('status')
    expect(row!.querySelector('.nx-mask-warn-text')?.textContent).toBe(en['security.editor.motionOff'])
    expect(screen.getByRole('button', { name: en['security.editor.motionOffAction'] })).toBeTruthy()
    // First thing in the column, above the zone list.
    expect(document.querySelector('.nx-mask-inspector')!.firstElementChild).toBe(row)
  })

  it('the action turns motion detection on through the streaming mirror, and the row goes', () => {
    const { commit, updateStreamingDebounced } = mountInspector([zone('a')], { motionOn: false })
    fireEvent.click(screen.getByRole('button', { name: en['security.editor.motionOffAction'] }))
    expect(updateStreamingDebounced).toHaveBeenCalledTimes(1)
    // The motion switch — never the masking one, which gates the other editor.
    expect(updateStreamingDebounced).toHaveBeenCalledWith({ motionDetectionEnabled: true })
    // The mirror took the patch: the row reads the switch live, and is gone.
    expect(warnRow()).toBeNull()
    // The zone list and its saves are untouched by the flip.
    expect(document.querySelectorAll('.nx-mask-zone-row')).toHaveLength(1)
    expect(commit).not.toHaveBeenCalled()
  })
})

describe('MotionZoneInspector — a read-only host', () => {
  it('disables every control, and no click reaches the session', () => {
    const { session, commit, updateStreamingDebounced } = mountInspector([zone('a'), zone('b')], { motionOn: false, readOnly: true })
    expect(labelInput().disabled).toBe(true)
    expect(enabledSwitch().disabled).toBe(true)
    expect(rowSwitch('a').disabled).toBe(true)
    expect(rowSwitch('b').disabled).toBe(true)
    expect((screen.getByRole('button', { name: en['security.removeZone'] }) as HTMLButtonElement).disabled).toBe(true)
    expect((screen.getByRole('button', { name: en['security.editor.motionOffAction'] }) as HTMLButtonElement).disabled).toBe(true)

    fireEvent.click(enabledSwitch())
    fireEvent.click(rowSwitch('b'))
    fireEvent.click(screen.getByRole('button', { name: en['security.removeZone'] }))
    fireEvent.click(screen.getByRole('button', { name: en['security.editor.motionOffAction'] }))
    fireEvent.input(labelInput(), { target: { value: 'Renamed' } })
    fireEvent.blur(labelInput())
    settle()
    expect(commit).not.toHaveBeenCalled()
    expect(updateStreamingDebounced).not.toHaveBeenCalled()
    expect(session.zones()).toEqual([zone('a'), zone('b')])
    expect(warnRow()).not.toBeNull()
  })

  it('honours a hidden-items list where a host supplies one', () => {
    mountInspector([zone('a')], { hidden: ['security.zones'] })
    expect(document.querySelector('.nx-mask-zone-row')).toBeNull()
    expect(document.querySelector('.nx-mask-inspector')!.textContent!.trim()).toBe('')
  })
})
