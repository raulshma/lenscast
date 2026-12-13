import { For, Show } from 'solid-js'
import SettingsCard from './SettingsCard'
import { createAuthForm } from '../hooks/useAuthForm'
import { t } from '../lib/i18n'
import { sessionLabel } from '../lib/sessionPresentation'

/**
 * Remote credential rotation + session management. Talks to
 * /api/auth/config and /api/auth/sessions; an empty password keeps the
 * stored secret, and a rotated password revokes every session (this
 * browser included — you re-login immediately with the new one).
 *
 * Also the optional viewer-access section: a second credential pair whose
 * sessions are read-only (enforced server-side by RoleGatePolicy). The
 * viewer password field is write-only — "(unchanged)" keeps the stored
 * hash — and a viewer change revokes only viewer sessions.
 *
 * Also the API-token surface: Generate mints a random token client-side
 * (crypto.getRandomValues, 32 bytes, base64url), PUTs it once as the
 * write-only `apiToken` field, and shows it exactly once — the server keeps
 * only its SHA-256 hash. The token grants read-only GET/HEAD access for
 * programmatic clients (Home Assistant, curl) via `Authorization: Bearer`
 * or `X-Api-Token`.
 *
 * Behavior lives in hooks/useAuthForm (createAuthForm, the useCameraControls
 * factory pattern); this file is the classic thin skin — auth-card markup
 * only.
 */
export default function AuthCard() {
  const form = createAuthForm()

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" />
          <path d="M9 12l2 2 4-4" />
        </svg>
      }
      title={t('auth.title')}
    >
      <div class="field-group">
        <div class="field-row field-row-toggle">
          <span class="field-label">{t('auth.require')}</span>
          <label class="toggle-switch" for="auth-enabled-toggle">
            <input
              id="auth-enabled-toggle"
              type="checkbox"
              checked={form.enabled()}
              onChange={() => form.toggleEnabled()}
            />
            <span class="toggle-slider" />
          </label>
        </div>
        <Show when={form.enabled()}>
          <input
            id="auth-username"
            type="text"
            class="field-input field-input-full"
            placeholder={t('auth.usernamePlaceholder')}
            autocomplete="off"
            value={form.username()}
            onInput={(e) => form.updateUsername(e.currentTarget.value)}
          />
          <input
            id="auth-password"
            type="password"
            class="field-input field-input-full"
            placeholder={t('auth.passwordPlaceholder')}
            autocomplete="new-password"
            value={form.password()}
            onInput={(e) => form.updatePassword(e.currentTarget.value)}
          />
          <div class="field-row field-row-toggle">
            <span class="field-label">{t('auth.sessionsExpire')}</span>
            <label class="toggle-switch" for="admin-sessions-expire-toggle">
              <input
                id="admin-sessions-expire-toggle"
                type="checkbox"
                checked={form.sessionsExpire()}
                onChange={() => form.toggleSessionsExpire()}
              />
              <span class="toggle-slider" />
            </label>
          </div>
        </Show>
        {/* The forwarding trust stands outside the credentials block: the
            recorded addresses matter with authentication off too, and its
            save is this section's (issue #41). */}
        <div class="field-row field-row-toggle">
          <span class="field-label">{t('auth.trustForwardedClientIp')}</span>
          <label class="toggle-switch" for="trust-forwarded-ip-toggle">
            <input
              id="trust-forwarded-ip-toggle"
              type="checkbox"
              checked={form.trustForwardedClientIp()}
              onChange={() => form.toggleTrustForwardedClientIp()}
            />
            <span class="toggle-slider" />
          </label>
        </div>
        <div class="status-banner status-banner-info stream-mode-hint" role="note">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('auth.trustForwardedClientIpHint')}</span>
        </div>
        {/* The save control must survive the toggle: hiding it with the
            credentials form made "disable authentication" unsavable — the
            flip stayed local and a reload reverted it to the server's
            enabled=true. apply() sends enabled() as-is, blank password
            included, so this button also persists the OFF state. */}
        <button type="button" class="action-btn action-btn-primary" disabled={form.busy()} onClick={() => void form.apply()}>
          <span>{form.busy() ? t('auth.saving') : t('auth.save')}</span>
        </button>
        <Show when={form.msg()}>
          <span class="clients-cap-row">{form.msg()}</span>
        </Show>
      </div>

      {/* Viewer access (optional read-only role) */}
      <div class="field-group">
        <div class="field-row field-row-toggle">
          <span class="field-label">{t('auth.viewer')}</span>
          <label class="toggle-switch" for="viewer-enabled-toggle">
            <input
              id="viewer-enabled-toggle"
              type="checkbox"
              checked={form.viewerEnabled()}
              onChange={() => form.toggleViewerEnabled()}
            />
            <span class="toggle-slider" />
          </label>
        </div>
        <Show when={form.viewerEnabled()}>
          <input
            id="viewer-username"
            type="text"
            class="field-input field-input-full"
            placeholder={t('auth.viewerUsername')}
            autocomplete="off"
            value={form.viewerUsername()}
            onInput={(e) => form.updateViewerUsername(e.currentTarget.value)}
          />
          <input
            id="viewer-password"
            type="password"
            class="field-input field-input-full"
            placeholder={t('common.unchanged')}
            autocomplete="new-password"
            value={form.viewerPasswordDraft()}
            onInput={(e) => form.updateViewerPassword(e.currentTarget.value)}
          />
          <div class="field-row field-row-toggle">
            <span class="field-label">{t('auth.sessionsExpire')}</span>
            <label class="toggle-switch" for="viewer-sessions-expire-toggle">
              <input
                id="viewer-sessions-expire-toggle"
                type="checkbox"
                checked={form.viewerSessionsExpire()}
                onChange={() => form.toggleViewerSessionsExpire()}
              />
              <span class="toggle-slider" />
            </label>
          </div>
          <button type="button" class="action-btn action-btn-primary" disabled={form.viewerBusy()} onClick={() => void form.applyViewer()}>
            <span>{form.viewerBusy() ? t('auth.saving') : t('auth.saveViewer')}</span>
          </button>
        </Show>
        <div class="status-banner status-banner-info stream-mode-hint" role="note">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('auth.viewerDesc')}</span>
        </div>
        <Show when={form.viewerMsg()}>
          <span class="clients-cap-row">{form.viewerMsg()}</span>
        </Show>
      </div>

      {/* API token (read-only programmatic access) */}
      <div class="field-group">
        <div class="field-row field-row-toggle">
          <span class="field-label">{t('auth.token')}</span>
          <label class="toggle-switch" for="api-token-toggle">
            <input
              id="api-token-toggle"
              type="checkbox"
              checked={form.tokenEnabled()}
              onChange={() => void form.toggleTokenEnabled()}
            />
            <span class="toggle-slider" />
          </label>
        </div>
        <div class="field-row">
          <span class="field-label">{t('auth.configured')}</span>
          <span class="field-value">{form.tokenConfigured() ? t('auth.yes') : t('auth.no')}</span>
        </div>
        <button type="button" class="action-btn action-btn-primary" disabled={form.tokenBusy()} onClick={() => void form.generateToken()}>
          <span>{form.tokenBusy() ? t('auth.saving') : t('auth.generate')}</span>
        </button>
        <Show when={form.generatedToken()}>
          <input
            id="api-token-reveal"
            type="text"
            class="field-input field-input-full"
            readonly
            value={form.generatedToken()}
            onClick={(e) => e.currentTarget.select()}
          />
          <div class="deterrence-row">
            <button type="button" class="action-btn action-btn-ghost" onClick={() => void form.copyToken()}>
              <span>{t('auth.copy')}</span>
            </button>
          </div>
          <div class="status-banner status-banner-info stream-mode-hint" role="note">
            <span class="status-banner-dot" aria-hidden="true" />
            <span>{t('auth.tokenWarning')}</span>
          </div>
          <Show when={!window.isSecureContext}>
            <div class="status-banner status-banner-warning" role="alert">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('auth.pairingInsecure')}</span>
            </div>
          </Show>
          <Show when={form.pairingJson()}>
            <div class="field-row">
              <span class="field-label">{t('auth.pairing')}</span>
            </div>
            <textarea
              class="field-input field-input-full"
              readonly
              rows={8}
              value={form.pairingJson()}
              onClick={(e) => e.currentTarget.select()}
            />
            <div class="deterrence-row">
              <button type="button" class="action-btn action-btn-ghost" onClick={() => void form.copyPairing()}>
                <span>{t('auth.copyPairing')}</span>
              </button>
            </div>
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('auth.pairingHint')}</span>
            </div>
          </Show>
        </Show>
        <Show when={form.tokenMsg()}>
          <span class="clients-cap-row">{form.tokenMsg()}</span>
        </Show>
      </div>

      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('auth.sessions', { count: form.sessions().length })}</span>
        </div>
        {/* What a row's expiry means — and what "no expiry" and the two
            toggles above promise (issue #41). */}
        <div class="status-banner status-banner-info stream-mode-hint" role="note">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('auth.sessionsExpireHint')}</span>
        </div>
        <ul class="clients-list">
          <For each={form.sessions()} fallback={<li class="clients-empty">{t('auth.noSessions')}</li>}>
            {(session) => (
              <li class="client-row">
                <span class="client-id" title={session.tokenPrefix}>
                  {sessionLabel(session)}
                </span>
                <button type="button" class="client-kick-btn" onClick={() => void form.revoke(session.tokenPrefix)}>
                  {t('auth.revoke')}
                </button>
              </li>
            )}
          </For>
        </ul>
      </div>
    </SettingsCard>
  )
}
