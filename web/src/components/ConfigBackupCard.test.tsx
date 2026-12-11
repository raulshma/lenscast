// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { en } from '../i18n/en'
import { exportSettings } from '../api/client'
import type { SettingsExport } from '../types'
import ConfigBackupCard from './ConfigBackupCard'

vi.mock('../api/client', () => ({
  exportSettings: vi.fn(),
  importSettings: vi.fn(),
}))
vi.mock('../lib/download', () => ({
  downloadJson: vi.fn(),
}))

const mockedExportSettings = vi.mocked(exportSettings)

// The classic config-backup card's import verb: a real <button> (tabbable,
// Enter/Space native) that clicks the hidden file input via ref — the old
// <label for> trigger could not be reached by keyboard at all. The
// export/import choreography itself is pinned in hooks/useConfigBackup.test;
// here only the trigger's semantics are pinned, with the input's click
// stubbed (jsdom would otherwise try to open a picker). While an
// export/import is in flight (busy) the picker must not open: the verb is
// disabled outright, not merely guard-rejected after the click.

beforeEach(() => {
  mockedExportSettings.mockReset()
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

function mountCard() {
  const view = render(() => <ConfigBackupCard />)
  const importButton = () => view.getByRole('button', { name: en['config.import'] }) as HTMLButtonElement
  const input = () => view.container.querySelector<HTMLInputElement>('#settings-import-input')!
  return { view, importButton, input }
}

describe('ConfigBackupCard — the import verb is a real button', () => {
  it('is a BUTTON, not a label for the hidden input', () => {
    const card = mountCard()
    const button = card.importButton()
    expect(button.tagName).toBe('BUTTON')
    expect(button.type).toBe('button')
    expect(button.tabIndex).toBe(0)
    expect(button.disabled).toBe(false)
    expect(button.classList.contains('action-btn')).toBe(true)
    expect(card.view.container.querySelector('label[for="settings-import-input"]')).toBeNull()
    // The hidden input itself is unchanged: still present, still display:none.
    expect(card.input().type).toBe('file')
    expect(card.input().style.display).toBe('none')
  })

  it('clicking the button clicks the hidden input (which then fires its genuine change)', () => {
    const card = mountCard()
    const inputClick = vi.fn()
    card.input().click = inputClick

    fireEvent.click(card.importButton())
    expect(inputClick).toHaveBeenCalledTimes(1)
  })

  it('while busy the import button is disabled and a click does not open the picker', async () => {
    // A pending export holds the shared busy latch (the factory's own
    // runGuarded latch still guards the upload itself).
    let release!: (v: SettingsExport) => void
    mockedExportSettings.mockImplementation(
      () => new Promise<SettingsExport>((resolve) => { release = resolve }),
    )
    const card = mountCard()
    const button = card.importButton()
    const inputClick = vi.fn()
    card.input().click = inputClick

    fireEvent.click(card.view.getByRole('button', { name: en['config.export'] }))
    expect(button.disabled).toBe(true)
    expect(button.textContent).toContain(en['config.working'])

    fireEvent.click(button)
    expect(inputClick).not.toHaveBeenCalled()

    release({} as SettingsExport)
    await vi.waitFor(() => expect(button.disabled).toBe(false))
    fireEvent.click(button)
    expect(inputClick).toHaveBeenCalledTimes(1)
  })
})
