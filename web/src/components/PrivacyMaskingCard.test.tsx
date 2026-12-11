// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, within } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../contract/settings.json'
import { en } from '../i18n/en'
import type { MaskingZone, StreamingSettings } from '../types'
import { pressEnter, pressSpace } from '../testing/keyboard'
import PrivacyMaskingCard from './PrivacyMaskingCard'

// The classic card's zone disclosure (the next PrivacyMaskingPanel twin's
// real-button precedent): the header is a native <button>, so keyboard
// users can expand any existing zone — not only the one Add Zone just
// opened — and the × beside it is its sibling, never a bubbled toggle.
// Keyboard presses go through the shared testing/keyboard helpers, which
// spell out the click a browser synthesizes and jsdom does not.

function zone(id: string, overrides: Partial<MaskingZone> = {}): MaskingZone {
  const base: MaskingZone = { id, label: '', enabled: true, type: 'BLACKOUT', x: 0.25, y: 0.25, width: 0.25, height: 0.25, pixelateSize: 16, blurRadius: 10, ...overrides }
  return {
    ...base,
    polygons: base.polygons ?? [{ id: `${base.id}#0`, points: [{ x: base.x, y: base.y }, { x: base.x + base.width, y: base.y }, { x: base.x + base.width, y: base.y + base.height }, { x: base.x, y: base.y + base.height }] }],
  }
}

function mountCard(zones: MaskingZone[]) {
  const [streaming, setStreaming] = createSignal<StreamingSettings>(
    { ...settingsFixture.streaming, maskingEnabled: true, maskingZones: zones } as unknown as StreamingSettings,
  )
  const onUpdate = vi.fn((_patch: Partial<StreamingSettings>) => {})
  const view = render(() => <PrivacyMaskingCard streaming={streaming} onUpdate={onUpdate} />)
  const root = () => view.container
  /** The disclosure button named for its zone label (plus its type chip). */
  const disclosure = (name: RegExp) => within(root()).getByRole('button', { name }) as HTMLButtonElement
  // The × keys carry no aria-label — their name is the title attribute —
  // so they are picked by title, in list order.
  const removeKey = (index = 0) => within(root()).getAllByTitle(en['privacy.removeZone'])[index] as HTMLButtonElement
  const labelInput = () => within(root()).queryByPlaceholderText(en['privacy.labelPlaceholder']) as HTMLInputElement | null
  /** Fold the last patch into the settings, as the parent does. */
  const apply = () => setStreaming({ ...streaming(), ...onUpdate.mock.calls[onUpdate.mock.calls.length - 1][0] })
  return { view, onUpdate, disclosure, removeKey, labelInput, apply }
}

afterEach(cleanup)

describe('PrivacyMaskingCard — the zone disclosure is a real button', () => {
  it('the header is a BUTTON with aria-expanded, holding chevron, label and type chip', () => {
    const card = mountCard([zone('a', { label: 'Front door' }), zone('b', { type: 'PIXELATE' })])
    const header = card.disclosure(/Front door/)
    expect(header.tagName).toBe('BUTTON')
    expect((header as HTMLButtonElement).type).toBe('button')
    expect(header.tabIndex).toBe(0)
    expect(header.getAttribute('aria-expanded')).toBe('false')
    expect(header.textContent).toContain('Front door')
    expect(header.textContent).toContain(en['option.mask.blackout'])
    // The second zone's header keeps its own type chip.
    expect(card.disclosure(/Pixelate/).textContent).toContain(en['option.mask.pixelate'])
    // Collapsed: no editor fields for any zone.
    expect(card.labelInput()).toBeNull()
  })

  it('Enter expands the zone editor, Space toggles it back', () => {
    const card = mountCard([zone('a', { label: 'Front door' }), zone('b', { label: 'Monitor' })])
    const headerA = () => card.disclosure(/Front door/)

    pressEnter(headerA())
    expect(headerA().getAttribute('aria-expanded')).toBe('true')
    expect(card.labelInput()).not.toBeNull()
    expect(card.labelInput()!.value).toBe('Front door')
    // The whole editor is behind the disclosure, sliders included.
    expect(within(card.view.container).getByText(en['privacy.maskType'])).toBeTruthy()

    pressSpace(headerA())
    expect(headerA().getAttribute('aria-expanded')).toBe('false')
    expect(card.labelInput()).toBeNull()

    // Pointer behaviour is unchanged: a plain click still toggles, and
    // opening one zone closes the other.
    fireEvent.click(headerA())
    expect(card.labelInput()!.value).toBe('Front door')
    pressEnter(card.disclosure(/Monitor/))
    expect(card.labelInput()!.value).toBe('Monitor')
    expect(headerA().getAttribute('aria-expanded')).toBe('false')
  })

  it('pressing × removes its zone and does not toggle expansion', () => {
    const a = zone('a', { label: 'Front door' })
    const b = zone('b', { label: 'Monitor' })
    const card = mountCard([a, b])

    // Collapsed zone: its × must not expand it on the way out
    // (stopPropagation preserved; the × is the disclosure's sibling now).
    fireEvent.click(card.removeKey())
    // The first × in DOM order is zone a's.
    expect(card.onUpdate).toHaveBeenCalledExactlyOnceWith({ maskingZones: [b] })
    expect(card.disclosure(/Front door/).getAttribute('aria-expanded')).toBe('false')
    expect(card.labelInput()).toBeNull()
    card.apply()
    expect(within(card.view.container).queryByRole('button', { name: /Front door/ })).toBeNull()

    // Expanded zone: removal itself clears the expanded id (removeZone),
    // and the × press must not toggle it back open on the way out.
    pressEnter(card.disclosure(/Monitor/))
    expect(card.labelInput()!.value).toBe('Monitor')
    fireEvent.click(card.removeKey())
    expect(card.onUpdate).toHaveBeenLastCalledWith({ maskingZones: [] })
    expect(card.disclosure(/Monitor/).getAttribute('aria-expanded')).toBe('false')
    expect(card.labelInput()).toBeNull()
  })
})
