// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Setter } from 'solid-js'
import type { SettingsExport } from '../types'
import { createConfigBackup, exportFileName, type ConfigBackup, type ConfigBackupDeps } from './useConfigBackup'
import { t } from '../lib/i18n'

/**
 * The shared config-backup behavior (the useGalleryPager factory
 * pattern) against injected seams: the export file name, the download
 * choreography through lib/download's downloadJson, and the import
 * parse→import→clear-input flow — including the twins' exact error
 * semantics and the event-target input clearing that replaced the
 * getElementById lookup.
 */

const EXPORTED = { schemaVersion: 1, exportedAtMs: 1, app: 'lenscast', settings: null } as unknown as SettingsExport
// A fixed clock so the export file name is deterministic.
const FIXED_NOW = new Date('2026-09-09T12:34:56.789Z')

function fakeFile(body: string): File {
  return { text: async () => body } as unknown as File
}

function mountBackup(overrides: Partial<ConfigBackupDeps> = {}, initialReadOnly = false) {
  let backup!: ConfigBackup
  let setReadOnly!: Setter<boolean>
  const view = render(() => {
    const [readOnlySig, setReadOnlySig] = createSignal(initialReadOnly)
    setReadOnly = setReadOnlySig
    backup = createConfigBackup({ readOnly: readOnlySig, now: () => FIXED_NOW, ...overrides })
    return <div data-testid="config-backup" />
  })
  return { backup: () => backup, setReadOnly: (v: boolean) => setReadOnly(v), view }
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('exportFileName', () => {
  it('stamps lenscast-settings-<UTC seconds>.json with colons/dots dashed out', () => {
    expect(exportFileName(FIXED_NOW)).toBe('lenscast-settings-2026-09-09T12-34-56.json')
    expect(exportFileName(new Date('2026-01-02T03:04:05Z'))).toBe('lenscast-settings-2026-01-02T03-04-05.json')
  })
})

describe('createConfigBackup download', () => {
  it('exports, downloads through downloadJson under the stamped name, and messages', async () => {
    const exportSettings = vi.fn(async () => EXPORTED)
    const downloadJson = vi.fn()
    const { backup } = mountBackup({ exportSettings, downloadJson })

    await backup().download()

    expect(exportSettings).toHaveBeenCalledTimes(1)
    expect(downloadJson).toHaveBeenCalledWith(EXPORTED, 'lenscast-settings-2026-09-09T12-34-56.json')
    expect(backup().message()).toBe(t('config.exported'))
    expect(backup().error()).toBe('')
    expect(backup().busy()).toBe(false)
  })

  it('surfaces an export Error message and falls back for non-Error rejections', async () => {
    const boom = mountBackup({ exportSettings: vi.fn(async () => { throw new Error('offline') }), downloadJson: vi.fn() })
    await boom.backup().download()
    expect(boom.backup().error()).toBe('offline')
    expect(boom.backup().busy()).toBe(false)
    cleanup()

    const weird = mountBackup({ exportSettings: vi.fn(async () => { throw 'nope' }), downloadJson: vi.fn() })
    await weird.backup().download()
    expect(weird.backup().error()).toBe(t('config.exportFailed'))
  })

  it('a second download while busy is a no-op', async () => {
    let release!: (v: SettingsExport) => void
    const exportSettings = vi.fn(() => new Promise<SettingsExport>((resolve) => { release = resolve }))
    const { backup } = mountBackup({ exportSettings, downloadJson: vi.fn() })

    const first = backup().download()
    expect(backup().busy()).toBe(true)
    await backup().download()
    expect(exportSettings).toHaveBeenCalledTimes(1)

    release(EXPORTED)
    await first
    expect(backup().busy()).toBe(false)
  })
})

describe('createConfigBackup upload', () => {
  it('parses the file, imports the envelope, messages, and clears the input', async () => {
    const importSettings = vi.fn(async (_v: unknown) => ({ success: true }))
    const { backup } = mountBackup({ importSettings })
    const input = { value: 'C:\\fake\\settings.json', files: [fakeFile('{"a":1}')] } as unknown as HTMLInputElement

    await backup().upload({ currentTarget: input } as unknown as Event)

    expect(importSettings).toHaveBeenCalledWith({ a: 1 })
    expect(backup().message()).toBe(t('config.imported'))
    expect(backup().error()).toBe('')
    expect(backup().busy()).toBe(false)
    // Event-target clearing: the same element the change fired on.
    expect(input.value).toBe('')
  })

  it('a parse failure surfaces the SyntaxError message and still clears the input for a retry', async () => {
    const importSettings = vi.fn(async (_v: unknown) => ({ success: true }))
    const { backup } = mountBackup({ importSettings })
    const input = { value: 'chosen', files: [fakeFile('not json')] } as unknown as HTMLInputElement

    await backup().upload({ currentTarget: input } as unknown as Event)

    expect(importSettings).not.toHaveBeenCalled()
    // JSON.parse's own Error message, verbatim (twins semantics).
    expect(backup().error()).not.toBe('')
    expect(backup().error()).not.toBe(t('config.importFailed'))
    expect(backup().busy()).toBe(false)
    expect(input.value).toBe('')
  })

  it('an import failure surfaces its Error message (fallback for non-Errors)', async () => {
    const refused = mountBackup({ importSettings: vi.fn(async () => { throw new Error('schema 99 unsupported') }) })
    const refusedInput = { value: 'chosen', files: [fakeFile('{}')] } as unknown as HTMLInputElement
    await refused.backup().upload({ currentTarget: refusedInput } as unknown as Event)
    expect(refused.backup().error()).toBe('schema 99 unsupported')
    expect(refused.backup().busy()).toBe(false)
    cleanup()

    const weird = mountBackup({ importSettings: vi.fn(async () => { throw 42 }) })
    const weirdInput = { value: 'chosen', files: [fakeFile('{}')] } as unknown as HTMLInputElement
    await weird.backup().upload({ currentTarget: weirdInput } as unknown as Event)
    expect(weird.backup().error()).toBe(t('config.importFailed'))
  })

  it('readOnly gates the import (the next panel), download stays ungated in both skins', async () => {
    const importSettings = vi.fn(async (_v: unknown) => ({ success: true }))
    const exportSettings = vi.fn(async () => EXPORTED)
    const { backup } = mountBackup({ importSettings, exportSettings, downloadJson: vi.fn() }, true)

    const input = { value: 'chosen', files: [fakeFile('{}')] } as unknown as HTMLInputElement
    await backup().upload({ currentTarget: input } as unknown as Event)
    expect(importSettings).not.toHaveBeenCalled()
    // Twins semantics: the gated early-return happens before the try/finally,
    // so the input is NOT cleared on this path.
    expect(input.value).toBe('chosen')

    await backup().download()
    expect(exportSettings).toHaveBeenCalledTimes(1)
    expect(backup().message()).toBe(t('config.exported'))
  })

  it('an event with no selected file is a no-op', async () => {
    const importSettings = vi.fn(async (_v: unknown) => ({ success: true }))
    const { backup } = mountBackup({ importSettings })
    await backup().upload({ currentTarget: { value: '', files: [] } } as unknown as Event)
    expect(importSettings).not.toHaveBeenCalled()
    expect(backup().busy()).toBe(false)
    expect(backup().message()).toBe('')
  })

  it('upload while busy is a no-op and does not clear the input', async () => {
    let release!: (v: { success: boolean }) => void
    const importSettings = vi.fn(() => new Promise<{ success: boolean }>((resolve) => { release = resolve }))
    const { backup } = mountBackup({ importSettings })

    const firstInput = { value: 'chosen', files: [fakeFile('{}')] } as unknown as HTMLInputElement
    const first = backup().upload({ currentTarget: firstInput } as unknown as Event)
    expect(backup().busy()).toBe(true)

    const input = { value: 'chosen', files: [fakeFile('{}')] } as unknown as HTMLInputElement
    await backup().upload({ currentTarget: input } as unknown as Event)
    expect(importSettings).toHaveBeenCalledTimes(1)
    expect(input.value).toBe('chosen')

    release({ success: true })
    await first
    expect(backup().busy()).toBe(false)
    expect(backup().message()).toBe(t('config.imported'))
  })

  it('no readOnly dep means ungated import (the classic card)', async () => {
    const importSettings = vi.fn(async (_v: unknown) => ({ success: true }))
    let backup!: ConfigBackup
    render(() => {
      backup = createConfigBackup({ importSettings })
      return <div />
    })
    const input = { value: 'chosen', files: [fakeFile('{}')] } as unknown as HTMLInputElement
    await backup.upload({ currentTarget: input } as unknown as Event)
    expect(importSettings).toHaveBeenCalledTimes(1)
    expect(backup.message()).toBe(t('config.imported'))
  })
})
