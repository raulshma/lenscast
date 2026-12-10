import { Show } from 'solid-js'
import type { AllSettings } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import SettingsCard from './SettingsCard'
import ToggleRow from './ToggleRow'
import { createPushSubscription, localizedPermissionLabel, SUPPORT_HINTS } from '../hooks/usePushSubscription'
import { t } from '../lib/i18n'

interface Props {
  settings: () => AllSettings | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
}

/**
 * Web Push alerting: the phone encrypts each detection event (RFC 8291) and
 * publishes it to this browser's push service, whose service worker
 * (/push-sw.js) shows the notification even with the tab closed. The card
 * manages this browser's subscription (browser-session state through the
 * /api/push routes) and the phone-side master toggle (pushEnabled); the two
 * are independent — a stored subscription only delivers while the device
 * toggle is on.
 */
export default function PushCard(props: Props) {
  const s = () => props.settings()
  const pushOn = () => s()?.streaming.pushEnabled ?? API_DEFAULTS.pushEnabled
  // Thin skin over hooks/usePushSubscription (the useClientsList precedent):
  // the factory owns the service-worker/VAPID lifecycle; this card keeps
  // only markup and the device master toggle.
  const { support, supported, permission, subscribed, busy, message, enable, disable } =
    createPushSubscription()

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M18 8a6 6 0 00-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
          <path d="M13.73 21a2 2 0 01-3.46 0" />
        </svg>
      }
      title={t('push.title')}
    >
      <div class="field-group">
        <ToggleRow
          id="push-enabled-toggle"
          label={t('push.deviceToggle')}
          checked={pushOn()}
          onToggle={() => props.updateStreamingAndSave({ pushEnabled: !pushOn() })}
        />
        <div class="status-banner status-banner-info stream-mode-hint" role="note" aria-live="polite">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('push.desc')}</span>
        </div>
      </div>

      <Show
        when={supported}
        fallback={
          <div class="field-group">
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{SUPPORT_HINTS[support]()}</span>
            </div>
          </div>
        }
      >
        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('push.thisBrowser')}</span>
            <span class="field-value">
              {subscribed() === undefined ? t('push.checking') : subscribed() ? t('push.subscribed') : t('push.notSubscribed')}
            </span>
          </div>
          <div class="field-row">
            <span class="field-label">{t('push.notifications')}</span>
            <span class="field-value">{localizedPermissionLabel(permission())}</span>
          </div>
          <Show when={subscribed() === true}>
            <button type="button" class="action-btn action-btn-ghost" disabled={busy()} onClick={disable}>
              {busy() ? t('push.working') : t('push.disable')}
            </button>
          </Show>
          <Show when={subscribed() === false}>
            <button type="button" class="action-btn action-btn-ghost" disabled={busy()} onClick={enable}>
              {busy() ? t('push.working') : t('push.enable')}
            </button>
          </Show>
          <Show when={message()}>
            <span class="clients-cap-row" role="status" aria-live="polite">
              {message()}
            </span>
          </Show>
        </div>
      </Show>
    </SettingsCard>
  )
}
