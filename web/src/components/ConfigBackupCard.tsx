import { Show } from 'solid-js'
import SettingsCard from './SettingsCard'
import { createConfigBackup } from '../hooks/useConfigBackup'
import { t } from '../lib/i18n'

/**
 * Settings export/import: download the device's configuration (secrets
 * already blanked server-side) as a versioned JSON envelope, and restore one
 * on this or another device. Import rides the exact save path a dashboard
 * edit uses, so every validation and clamp holds; applied values appear in
 * the dashboard on the next settings poll.
 */
export default function ConfigBackupCard() {
  // Export/import choreography is shared with the next ConfigBackupPanel
  // (createConfigBackup); the classic card has no readOnly gate.
  const { busy, message, error, download, upload } = createConfigBackup()
  // The hidden file input's ref, stable for the card's life: the import
  // button (a real button, so keyboard users can reach it — the old
  // <label for> could not be tabbed to) opens the picker by clicking it,
  // and the genuine change event still drives upload.
  let importInput: HTMLInputElement | undefined

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M21 15v4a2 2 0 01-2 2H5a2 2 0 01-2-2v-4" />
          <path d="M7 10l5 5 5-5" />
          <path d="M12 15V3" />
        </svg>
      }
      title={t('config.title')}
    >
      <div class="field-group">
        <div class="deterrence-row">
          <button type="button" class="action-btn action-btn-ghost" disabled={busy()} onClick={download}>
            {t('config.export')}
          </button>
          <button
            type="button"
            class="action-btn action-btn-ghost"
            disabled={busy()}
            onClick={() => importInput?.click()}
          >
            {busy() ? t('config.working') : t('config.import')}
          </button>
          <input
            ref={importInput}
            id="settings-import-input"
            type="file"
            accept="application/json,.json"
            style={{ display: 'none' }}
            onChange={(e) => void upload(e)}
          />
        </div>
        <Show when={message()}>
          <span class="clients-cap-row" role="status" aria-live="polite">
            {message()}
          </span>
        </Show>
        <Show when={error()}>
          <span class="clients-cap-row" role="alert">
            {error()}
          </span>
        </Show>
      </div>
    </SettingsCard>
  )
}
