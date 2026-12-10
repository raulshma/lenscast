import { Show } from 'solid-js'
import SettingsCard from './SettingsCard'
import { dashboardUrl } from '../lib/share'
import { useCopyText } from '../hooks/useCopyText'
import { createShareQr } from '../hooks/useShareQr'
import { t } from '../lib/i18n'

function CopyButton(props: { text: () => string; label: string }) {
  const { copied, copy } = useCopyText()

  async function handleCopy() {
    await copy(props.text)
  }

  return (
    <button type="button" class="action-btn action-btn-ghost" onClick={() => void handleCopy()}>
      <Show when={copied()} fallback={
        <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
          <path d="M10 13a5 5 0 007.54.54l3-3a5 5 0 00-7.07-7.07l-1.72 1.71" />
          <path d="M14 11a5 5 0 00-7.54-.54l-3 3a5 5 0 007.07 7.07l1.71-1.71" />
        </svg>
      }>
        <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
          <path d="M20 6L9 17l-5-5" />
        </svg>
      </Show>
      <span>{copied() ? t('share.copied') : props.label}</span>
    </button>
  )
}

/**
 * Share the dashboard: a QR of the LAN URL (point another phone's camera at
 * it), the URL itself with a copy button, and the per-media deep-link hint.
 * URL building is pure lib/share logic; the QR renders onto a canvas via the
 * small `qrcode` dependency.
 */
export default function ShareCard() {
  const url = () => dashboardUrl({
    origin: typeof location !== 'undefined' ? location.origin : '',
    pathname: typeof location !== 'undefined' ? location.pathname : '/',
  })
  // The QR render chain is shared with the next SharePanel
  // (createShareQr); the classic wrap keeps the default margin: 1.
  const { qrError, bindCanvas } = createShareQr({ target: url })

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <rect x="3" y="3" width="7" height="7" rx="1" />
          <rect x="14" y="3" width="7" height="7" rx="1" />
          <rect x="3" y="14" width="7" height="7" rx="1" />
          <path d="M14 14h3v3h-3zM19.5 14H21v1.5h-1.5zM14 19.5h1.5V21H14zM17 17h2v2h-2zM19.5 19.5H21V21h-1.5z" />
        </svg>
      }
      title={t('share.title')}
    >
      <div class="field-group">
        <div class="share-card-body">
          <div class="share-qr-wrap" title={t('share.qrTitle')}>
            <Show when={!qrError()} fallback={
              <span class="share-qr-error">{t('share.qrError')}</span>
            }>
              <canvas ref={bindCanvas} class="share-qr-canvas" aria-label={t('share.qrAria')} />
            </Show>
          </div>
          <div class="share-card-copy">
            <code class="share-url">{url()}</code>
            <div class="flex items-center gap-2">
              <CopyButton text={url} label={t('share.copyUrl')} />
            </div>
            <p class="share-hint">
              {t('share.hint1')} {t('share.hint2')}
              {' '}<code>#/gallery/&lt;file&gt;</code>
            </p>
            <p class="share-hint">
              {t('share.usbHint')}
              {' '}<code>adb forward tcp:8080 tcp:8080</code>
            </p>
          </div>
        </div>
      </div>
    </SettingsCard>
  )
}
