import { Show } from 'solid-js'
import type { AllSettings } from '../../../../types'
import { API_DEFAULTS } from '../../../../api/defaults'
import { clampQuotaMb, clampRetentionDays } from '../../../../lib/storageForecast'
import { createStorageForecast } from '../../../../hooks/useStorageForecast'
import { formatBytes } from '../../../../format'
import { t, tCount } from '../../../../lib/i18n'
import { Panel, FieldRow, TextInput } from '../../ui'
import { SettingItem, useGuardedStreamingSave } from '../../ui/SettingItem'

interface Props {
  settings: () => AllSettings | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
}

/**
 * Retention (captures, events, statistics) and quota, ported from the
 * classic StorageCard onto the kit with bindings unchanged: number inputs
 * debounce-save while typing, only when the text parses as an integer, and
 * clamp explicitly (min/max stop the spinners but not free-typed text). The
 * forecast line hides itself when the data is too thin to be honest. The
 * clamps and the forecast fetch/memo are shared with the classic card
 * (lib/storageForecast + createStorageForecast).
 */

export default function StoragePanel(props: Props) {
  const { readOnly, saveDebounced } = useGuardedStreamingSave(props)
  const s = () => props.settings()
  const stream = () => s()?.streaming

  const { forecast } = createStorageForecast()

  return (
    <Panel title={t('storage.title')}>
      <SettingItem id="storage.retention">
      <FieldRow label={t('storage.keepCaptures')}>
        <TextInput
          disabled={readOnly()}
          class="nx-input-num"
          type="number"
          small
          mono
          value={String(stream()?.captureRetentionDays ?? API_DEFAULTS.captureRetentionDays)}
          onInput={(raw) => {
            const v = clampRetentionDays(raw)
            if (v !== null) saveDebounced({ captureRetentionDays: v })
          }}
          ariaLabel={t('storage.keepCaptures')}
        />
      </FieldRow>

      <FieldRow label={t('storage.keepEvents')}>
        <TextInput
          disabled={readOnly()}
          class="nx-input-num"
          type="number"
          small
          mono
          value={String(stream()?.eventRetentionDays ?? API_DEFAULTS.eventRetentionDays)}
          onInput={(raw) => {
            const v = clampRetentionDays(raw)
            if (v !== null) saveDebounced({ eventRetentionDays: v })
          }}
          ariaLabel={t('storage.keepEvents')}
        />
      </FieldRow>

      <FieldRow label={t('storage.keepStats')}>
        <TextInput
          disabled={readOnly()}
          class="nx-input-num"
          type="number"
          small
          mono
          value={String(stream()?.statsRetentionDays ?? API_DEFAULTS.statsRetentionDays)}
          onInput={(raw) => {
            const v = clampRetentionDays(raw)
            if (v !== null) saveDebounced({ statsRetentionDays: v })
          }}
          ariaLabel={t('storage.keepStats')}
        />
      </FieldRow>
      </SettingItem>

      <SettingItem id="storage.quota">
      <FieldRow label={t('storage.quota')}>
        <TextInput
          disabled={readOnly()}
          class="nx-input-num"
          type="number"
          small
          mono
          value={String(stream()?.storageQuotaMb ?? API_DEFAULTS.storageQuotaMb)}
          onInput={(raw) => {
            const v = clampQuotaMb(raw)
            if (v !== null) saveDebounced({ storageQuotaMb: v })
          }}
          ariaLabel={t('storage.quota')}
        />
      </FieldRow>
      </SettingItem>

      <SettingItem id="storage.summary">
      <Show when={forecast()}>
        {(f) => (
          <div class="nx-banner nx-banner-info" role="note">
            <span>
              {tCount('storage.untilQuota', f().daysRemaining)}. {t('storage.forecastDesc', { perDay: formatBytes(f().bytesPerDay), days: tCount('storage.daysSpanned', Math.round(f().daysSpanned)) })}
            </span>
          </div>
        )}
      </Show>

      <div class="nx-banner nx-banner-neutral" role="note" aria-live="polite">
        <span>{t('storage.retentionDesc')}</span>
      </div>
      </SettingItem>
    </Panel>
  )
}
