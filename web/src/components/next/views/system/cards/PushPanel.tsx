import { Show } from 'solid-js'
import type { AllSettings } from '../../../../../types'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { createPushSubscription, localizedPermissionLabel, SUPPORT_HINTS } from '../../../../../hooks/usePushSubscription'
import { t } from '../../../../../lib/i18n'
import { Panel, FieldRow, ToggleField, Button } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'

interface Props {
  settings: () => AllSettings | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
}

/**
 * Web Push alerting, ported from the classic PushCard onto the kit with
 * every binding unchanged: the phone encrypts each detection event
 * (RFC 8291) and publishes it to this browser's push service, whose service
 * worker (/push-sw.js) shows the notification even with the tab closed. The
 * panel manages this browser's subscription (browser-session state through
 * the /api/push routes) and the phone-side master toggle (pushEnabled); the
 * two are independent — a stored subscription only delivers while the
 * device toggle is on.
 */
export default function PushPanel(props: Props) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const s = () => props.settings()
  const pushOn = () => s()?.streaming.pushEnabled ?? API_DEFAULTS.pushEnabled
  // Thin skin over hooks/usePushSubscription (the useClientsList precedent):
  // the factory owns the service-worker/VAPID lifecycle (with the readOnly
  // gate); this panel keeps only markup and the device master toggle.
  const { support, supported, permission, subscribed, busy, message, enable, disable } =
    createPushSubscription({ readOnly })

  return (
    <Panel title={t('push.title')}>
      <SettingItem id="push.enabled">
        <ToggleField
          disabled={readOnly()}
          label={t('push.deviceToggle')}
          checked={pushOn()}
          onChange={() => {
            if (!readOnly()) props.updateStreamingAndSave({ pushEnabled: !pushOn() })
          }}
        />
        <div class="nx-banner nx-banner-neutral" role="note" aria-live="polite">
          <span>{t('push.desc')}</span>
        </div>
      </SettingItem>
      <SettingItem id="push.subscription">
      <Show
        when={supported}
        fallback={
          <div class="nx-banner nx-banner-neutral" role="note">
            <span>{SUPPORT_HINTS[support]()}</span>
          </div>
        }
      >
        <FieldRow label={t('push.thisBrowser')}>
          {/* State words, not measurements: Golos, not the mono face. */}
          <span class="nx-info-value">
            {subscribed() === undefined ? t('push.checking') : subscribed() ? t('push.subscribed') : t('push.notSubscribed')}
          </span>
        </FieldRow>
        <FieldRow label={t('push.notifications')}>
          <span class="nx-info-value">{localizedPermissionLabel(permission())}</span>
        </FieldRow>
        <Show when={subscribed() === true}>
          <Button size="sm" variant="ghost" disabled={busy() || readOnly()} onClick={disable}>
            {busy() ? t('push.working') : t('push.disable')}
          </Button>
        </Show>
        <Show when={subscribed() === false}>
          <Button size="sm" variant="ghost" disabled={busy() || readOnly()} onClick={enable}>
            {busy() ? t('push.working') : t('push.enable')}
          </Button>
        </Show>
        <Show when={message()}>
          <span class="nx-field-hint" role="status" aria-live="polite">
            {message()}
          </span>
        </Show>
      </Show>
    </SettingItem>
    </Panel>
  )
}
