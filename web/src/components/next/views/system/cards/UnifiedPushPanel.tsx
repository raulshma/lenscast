import { For, Show } from 'solid-js'
import type { AllSettings } from '../../../../../types'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { createUnifiedPushTargets } from '../../../../../hooks/useUnifiedPushTargets'
import { t } from '../../../../../lib/i18n'
import { Panel, FieldRow, ToggleField, Button, Empty } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'

interface Props {
  settings: () => AllSettings | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
}

/**
 * UnifiedPush alerting, ported from the classic UnifiedPushCard onto the
 * kit: paired receiver apps (Android distributors or any UnifiedPush
 * client) register an RFC 8030 endpoint with this camera through
 * /api/push/unifiedpush, and the camera publishes the same RFC 8291-encrypted
 * detection payload it sends to browsers. This panel owns the independent
 * device gate and the target readout; pairing a receiver itself is done by
 * the receiver with the camera's VAPID key (or the pairing JSON from the
 * Auth card).
 */
export default function UnifiedPushPanel(props: Props) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const s = () => props.settings()
  const enabled = () => s()?.streaming.unifiedPushEnabled ?? API_DEFAULTS.unifiedPushEnabled

  // Thin skin over hooks/useUnifiedPushTargets (the useClientsList
  // precedent): the factory owns the target list (with the readOnly gate
  // on remove); this panel keeps only markup and the device gate toggle.
  const { targets, maxTargets, vapid, loading, message, refresh, remove, copyVapid } =
    createUnifiedPushTargets({ readOnly })

  return (
    <Panel title={t('unifiedPush.title')}>
      <SettingItem id="unifiedpush.enabled">
      <ToggleField
        disabled={readOnly()}
        label={t('unifiedPush.deviceToggle')}
        checked={enabled()}
        onChange={() => {
          if (!readOnly()) props.updateStreamingAndSave({ unifiedPushEnabled: !enabled() })
        }}
      />
      <div class="nx-banner nx-banner-neutral" role="note" aria-live="polite">
        <span>{t('unifiedPush.desc')}</span>
      </div>
      </SettingItem>
      <SettingItem id="unifiedpush.subscription">
      <FieldRow label={t('unifiedPush.vapidKey')}>
        <span class="nx-mono nx-info-value">{vapid() || t('unifiedPush.loading')}</span>
      </FieldRow>
      <Button size="sm" variant="ghost" disabled={!vapid()} onClick={() => void copyVapid()}>
        {t('unifiedPush.copyKey')}
      </Button>
      <div class="nx-banner nx-banner-neutral" role="note">
        <span>{t('unifiedPush.pairingHint')}</span>
      </div>

      <FieldRow label={t('unifiedPush.targets', { count: targets().length, max: maxTargets() ?? '—' })}>
        <Button size="sm" variant="ghost" disabled={loading()} onClick={() => void refresh()}>
          {loading() ? t('unifiedPush.loading') : t('unifiedPush.refresh')}
        </Button>
      </FieldRow>
      <Show when={targets().length === 0} fallback={
        <ul class="nx-clients">
          <For each={targets()}>
            {(target) => (
              <li class="nx-clients-row">
                <span class="nx-clients-id nx-mono" title={target.endpoint}>
                  {target.label || target.instance}
                  {target.distributor ? ` — ${target.distributor}` : ''}
                </span>
                <Button
                  size="sm"
                  variant="danger-soft"
                  disabled={loading() || readOnly()}
                  onClick={() => void remove(target.endpoint)}
                  ariaLabel={t('unifiedPush.remove')}
                >
                  {t('unifiedPush.remove')}
                </Button>
              </li>
            )}
          </For>
        </ul>
      }>
        <Empty title={t('unifiedPush.noTargets')} />
      </Show>
      <Show when={message()}>
        <span class="nx-field-hint" role="status" aria-live="polite">
          {message()}
        </span>
      </Show>
      </SettingItem>
    </Panel>
  )
}
