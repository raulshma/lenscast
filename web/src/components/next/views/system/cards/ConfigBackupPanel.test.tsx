// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { en } from '../../../../../i18n/en'
import { exportSettings } from '../../../../../api/client'
import type { SettingsExport } from '../../../../../types'
import { InspectorSectionContext } from '../../../ui/SettingItem'
import ConfigBackupPanel from './ConfigBackupPanel'

vi.mock('../../../../../api/client', () => ({
  exportSettings: vi.fn(),
  importSettings: vi.fn(),
}))
vi.mock('../../../../../lib/download', () => ({
  downloadJson: vi.fn(),
}))

const mockedExportSettings = vi.mocked(exportSettings)

// The next config-backup panel's import verb: a kit Button (a real
// <button>, the InspectorConfigurator portability precedent) that clicks
// the hidden file input via ref, replacing the raw <label for> that
// keyboard users could not tab to. readOnly now lands as a real disabled
// button instead of aria-disabled + a preventDefault on the label. The
// choreography behind the input's change event is pinned in
// hooks/useConfigBackup.test; here only the trigger's semantics are
// pinned, with the input's click stubbed. While an export/import is in
// flight (busy) the verb is disabled too, so the picker cannot open —
// the factory's runGuarded latch still guards the upload itself.

beforeEach(() => {
  mockedExportSettings.mockReset()
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

function mountPanel(readOnlyInitial = false) {
  const [readOnly, setReadOnly] = createSignal(readOnlyInitial)
  const view = render(() => (
    <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly }}>
      <ConfigBackupPanel />
    </InspectorSectionContext.Provider>
  ))
  const importButton = () => view.getByRole('button', { name: en['config.import'] }) as HTMLButtonElement
  const input = () => view.container.querySelector<HTMLInputElement>('#settings-import-input')!
  return { view, setReadOnly, importButton, input }
}

describe('ConfigBackupPanel — the import verb is a real button', () => {
  it('is a BUTTON (the kit danger-soft recipe), not a label for the hidden input', () => {
    const panel = mountPanel()
    const button = panel.importButton()
    expect(button.tagName).toBe('BUTTON')
    expect(button.type).toBe('button')
    expect(button.tabIndex).toBe(0)
    expect(button.disabled).toBe(false)
    expect(button.classList.contains('nx-btn-danger-soft')).toBe(true)
    expect(button.classList.contains('nx-btn-sm')).toBe(true)
    expect(button.hasAttribute('aria-disabled')).toBe(false)
    expect(panel.view.container.querySelector('label[for="settings-import-input"]')).toBeNull()
    // The hidden input itself is unchanged: still present, still display:none.
    expect(panel.input().type).toBe('file')
    expect(panel.input().style.display).toBe('none')
    expect(panel.input().disabled).toBe(false)
  })

  it('clicking the button clicks the hidden input (which then fires its genuine change)', () => {
    const panel = mountPanel()
    const inputClick = vi.fn()
    panel.input().click = inputClick

    fireEvent.click(panel.importButton())
    expect(inputClick).toHaveBeenCalledTimes(1)
  })

  it('readOnly disables the import button for real — no aria-disabled stand-in', () => {
    const panel = mountPanel(true)
    const button = panel.importButton()
    expect(button.disabled).toBe(true)
    expect(button.hasAttribute('aria-disabled')).toBe(false)
    // The hidden input stays gated too, as before.
    expect(panel.input().disabled).toBe(true)

    // The verdict is reactive: writable again, the verb wakes back up.
    panel.setReadOnly(false)
    expect(panel.importButton().disabled).toBe(false)
    expect(panel.input().disabled).toBe(false)
    const inputClick = vi.fn()
    panel.input().click = inputClick
    fireEvent.click(panel.importButton())
    expect(inputClick).toHaveBeenCalledTimes(1)
  })

  it('while busy the import button is disabled and a click does not open the picker', async () => {
    // A pending export holds the shared busy latch.
    let release!: (v: SettingsExport) => void
    mockedExportSettings.mockImplementation(
      () => new Promise<SettingsExport>((resolve) => { release = resolve }),
    )
    const panel = mountPanel()
    const button = panel.importButton()
    const inputClick = vi.fn()
    panel.input().click = inputClick

    fireEvent.click(panel.view.getByRole('button', { name: en['config.export'] }))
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
