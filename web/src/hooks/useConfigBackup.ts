import { createSignal, type Accessor } from 'solid-js'
import * as api from '../api/client'
import { downloadJson } from '../lib/download'
import { t } from '../lib/i18n'
import { runGuarded } from '../lib/runGuarded'

/**
 * Settings export/import behavior, one factory consumed by two thin
 * skins: the classic `components/ConfigBackupCard.tsx` and the next kit
 * panel `components/next/views/system/cards/ConfigBackupPanel.tsx` (the
 * useGalleryPager precedent: the factory owns the busy/message/error
 * choreography; the skins keep only markup).
 *
 * Download the device's configuration (secrets already blanked
 * server-side) as a versioned JSON envelope, and restore one on this or
 * another device. Import rides the exact save path a dashboard edit
 * uses, so every validation and clamp holds; applied values appear in
 * the dashboard on the next settings poll.
 *
 * Divergence resolved: the upload verb is readOnly-gated in the next
 * panel (viewer-role sessions) but ungated in the classic card, which
 * has no readOnly concept. The gate is a factory dep — classic passes
 * none (its behavior is unchanged) and the next panel passes its
 * inspector readOnly. The download verb stays ungated in both, exactly
 * as the twins had it. Parse/import error semantics are preserved
 * verbatim from the twins, including clearing the file input in the
 * finally so the same file can be re-selected after a failed attempt.
 * Clearing goes through the change event's own input element
 * (captured synchronously, before any await) instead of the twins'
 * `document.getElementById('settings-import-input')` lookup.
 */

/** `lenscast-settings-<UTC timestamp>.json` for the export download. */
export function exportFileName(date: Date = new Date()): string {
  const stamp = date.toISOString().replace(/[:.]/g, '-').slice(0, 19)
  return `lenscast-settings-${stamp}.json`
}

export interface ConfigBackupDeps {
  /** True for a viewer-role session (next panel only): the import verb is gated off. */
  readOnly?: Accessor<boolean>
  /** Fetch/download seams — production defaults are the api client / download ladder; tests inject fakes. */
  exportSettings?: typeof api.exportSettings
  importSettings?: typeof api.importSettings
  downloadJson?: typeof downloadJson
  /** Clock seam for the export file name; tests pin it for a deterministic stamp. */
  now?: () => Date
}

export interface ConfigBackup {
  busy: Accessor<boolean>
  message: Accessor<string>
  error: Accessor<string>
  download: () => Promise<void>
  /**
   * The file input's change handler: takes the selected file off the
   * event's input element and clears that element when the attempt
   * settles (success or failure), so re-selecting the same file
   * re-fires change. A busy/readOnly early-return clears nothing,
   * matching the twins.
   */
  upload: (event: Event) => Promise<void>
}

export function createConfigBackup(deps: ConfigBackupDeps = {}): ConfigBackup {
  const exportSettingsApi = deps.exportSettings ?? api.exportSettings
  const importSettingsApi = deps.importSettings ?? api.importSettings
  const downloadJsonApi = deps.downloadJson ?? downloadJson
  const nowFn = deps.now ?? (() => new Date())

  const readOnly: Accessor<boolean> = () => deps.readOnly?.() ?? false

  const [busy, setBusy] = createSignal(false)
  const [message, setMessage] = createSignal('')
  const [error, setError] = createSignal('')

  function download() {
    return runGuarded(
      {
        busy,
        setBusy,
        onStart: () => {
          setError('')
          setMessage('')
        },
        onError: (e: unknown) => setError(e instanceof Error ? e.message : t('config.exportFailed')),
      },
      async () => {
        const exported = await exportSettingsApi()
        downloadJsonApi(exported, exportFileName(nowFn()))
        setMessage(t('config.exported'))
      },
    )
  }

  async function uploadFile(file: File, input?: HTMLInputElement | null) {
    await runGuarded(
      {
        busy,
        setBusy,
        readOnly,
        onStart: () => {
          setError('')
          setMessage('')
        },
        onError: (e: unknown) => setError(e instanceof Error ? e.message : t('config.importFailed')),
      },
      async () => {
        // The input clear rides this action-internal finally, not the
        // guard's: a refused call never runs the action, so it clears
        // nothing (the twins' early-return contract).
        try {
          const parsed: unknown = JSON.parse(await file.text())
          await importSettingsApi(parsed)
          setMessage(t('config.imported'))
        } finally {
          // Allow re-selecting the same file after a failed attempt.
          if (input) input.value = ''
        }
      },
    )
  }

  async function upload(event: Event) {
    // Captured synchronously: the input element (and its files) must be
    // read off the event before any await, not after the dispatch ends.
    const input = event.currentTarget as HTMLInputElement | null
    const file = input?.files?.[0]
    if (!file) return
    await uploadFile(file, input)
  }

  return {
    busy,
    message,
    error,
    download,
    upload,
  }
}
