import { createSignal } from 'solid-js'
import { API_DEFAULTS } from '../api/defaults'
import { t } from '../lib/i18n'
import { clampQuotaMb } from '../lib/storageForecast'

/** A partial quota can delete captures on the next append. Commit only a finished, valid edit. */
export default function StorageQuotaInput(props: {
  value: number | undefined
  onCommit: (quota: number) => void
  disabled?: boolean
  class: string
  id?: string
}) {
  const [draft, setDraft] = createSignal<string>()
  const disabled = () => props.disabled || props.value == null
  return (
    <input
      type="number" id={props.id} class={props.class}
      aria-label={t('storage.quota')}
      min={API_DEFAULTS.storageQuotaMinMb} max={API_DEFAULTS.storageQuotaMaxMb} step={1}
      disabled={disabled()}
      value={draft() ?? String(props.value ?? API_DEFAULTS.storageQuotaMb)}
      onInput={(e) => setDraft(e.currentTarget.value)}
      onKeyDown={(e) => {
        if (e.key === 'Escape') setDraft(undefined)
        if (e.key === 'Enter' || e.key === 'Escape') e.currentTarget.blur()
      }}
      onBlur={() => {
        const raw = draft()
        setDraft(undefined)
        if (disabled() || !raw || !/^\d+$/.test(raw)) return
        const quota = Number(raw)
        if (clampQuotaMb(raw) === quota && quota !== props.value) {
          props.onCommit(quota)
        }
      }}
    />
  )
}
