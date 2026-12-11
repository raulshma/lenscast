import { Show } from 'solid-js'
import { t } from '../../../../../lib/i18n'
import { createConfigBackup } from '../../../../../hooks/useConfigBackup'
import { Panel, Button } from '../../../ui'
import { SettingItem, useInspectorReadOnly } from '../../../ui/SettingItem'

/**
 * Settings export/import, ported from the classic ConfigBackupCard onto the
 * kit Panel: download the device's configuration (secrets already blanked
 * server-side) as a versioned JSON envelope, and restore one on this or
 * another device. Import rides the exact save path a dashboard edit uses,
 * so every validation and clamp holds; applied values appear in the
 * dashboard on the next settings poll. The import trigger is a kit Button
 * (a real <button>, so keyboard users can reach it — the old raw
 * `<label for>` could not be tabbed to) that clicks the hidden input via
 * ref, the InspectorConfigurator portability precedent; the hidden input
 * keeps its id — the shared factory's upload clears the event's own input
 * so a failed import can be retried with the same file. Export/import
 * choreography is shared with the classic ConfigBackupCard
 * (createConfigBackup); this panel's readOnly disables the import verb
 * (and gates it again in the factory; download stays ungated, as in both
 * twins).
 */
export default function ConfigBackupPanel() {
  const readOnly = useInspectorReadOnly()
  const { busy, message, error, download, upload } = createConfigBackup({ readOnly })
  let importInput: HTMLInputElement | undefined

  return (
    <Panel title={t('config.title')} class="nx-panel-danger">
      <SettingItem id="configBackup.actions">
      <div class="nx-deterrence">
        <Button size="sm" variant="ghost" disabled={busy()} onClick={download}>
          {t('config.export')}
        </Button>
        <Button
          size="sm"
          variant="danger-soft"
          disabled={readOnly() || busy()}
          onClick={() => importInput?.click()}
        >
          {busy() ? t('config.working') : t('config.import')}
        </Button>
        <input
          ref={importInput}
          id="settings-import-input"
          type="file"
          accept="application/json,.json"
          style={{ display: 'none' }}
          disabled={readOnly()}
          onChange={(e) => void upload(e)}
        />
      </div>
      <Show when={message()}>
        <span class="nx-field-hint" role="status" aria-live="polite">
          {message()}
        </span>
      </Show>
      <Show when={error()}>
        <span class="nx-field-hint" role="alert">
          {error()}
        </span>
      </Show>
      </SettingItem>
    </Panel>
  )
}
