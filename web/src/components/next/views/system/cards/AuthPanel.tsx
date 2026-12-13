import { createMemo, For, onCleanup, Show, type Accessor } from 'solid-js'
import type { AuthSessionInfo } from '../../../../../api/client'
import { createAuthForm } from '../../../../../hooks/useAuthForm'
import { t } from '../../../../../lib/i18n'
import { cachedByKey, withRowKeys, type KeyedRow } from '../../../../../lib/cachedByKey'
import { sessionLabel } from '../../../../../lib/sessionPresentation'
import { observeChildTransitions } from '../../../lib/animateList'
import { Panel, FieldRow, ToggleField, TextInput, Button, Empty } from '../../../ui'
import { SettingItem, useInspectorReadOnly } from '../../../ui/SettingItem'

/**
 * Remote credential rotation + session management, ported from the classic
 * AuthCard onto the kit. Talks to /api/auth/config and /api/auth/sessions;
 * an empty password keeps the stored secret, and a rotated password revokes
 * every session (this browser included — you re-login immediately with the
 * new one).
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
 * factory pattern); this file is the next thin skin — kit markup only, plus
 * the animated session list (rows keyed by prefix that survive their own
 * removal transition), which is presentation.
 */
export default function AuthPanel() {
  const inspectorReadOnly = useInspectorReadOnly()
  const form = createAuthForm({
    readOnly: inspectorReadOnly,
  })
  const readOnly = form.readOnly

  // Prefix-keyed, so a refresh keeps the rows; a prefix the device reports
  // twice (issue #41) gets a rank, so each row stays its own session.
  const sessionRows = createMemo(() => withRowKeys(form.sessions(), (session) => session.tokenPrefix))
  const sessionKeys = createMemo(() => sessionRows().map((row) => row.key))

  return (
    <Panel title={t('auth.title')} class="nx-panel-danger">
      <SettingItem id="auth.config">
      <ToggleField
        disabled={readOnly()}
        label={t('auth.require')}
        checked={form.enabled()}
        onChange={() => form.toggleEnabled()}
      />
      <Show when={form.enabled()}>
        <TextInput
          disabled={readOnly()}
          type="text"
          placeholder={t('auth.usernamePlaceholder')}
          value={form.username()}
          onInput={form.updateUsername}
          ariaLabel={t('auth.usernamePlaceholder')}
        />
        <TextInput
          disabled={readOnly()}
          type="password"
          placeholder={t('auth.passwordPlaceholder')}
          value={form.password()}
          onInput={form.updatePassword}
          ariaLabel={t('auth.passwordPlaceholder')}
        />
        <ToggleField
          disabled={readOnly()}
          label={t('auth.sessionsExpire')}
          checked={form.sessionsExpire()}
          onChange={() => form.toggleSessionsExpire()}
        />
      </Show>
      {/* The forwarding trust stands outside the credentials block: the
          recorded addresses matter with authentication off too, and its
          save is this section's (issue #41). */}
      <ToggleField
        disabled={readOnly()}
        label={t('auth.trustForwardedClientIp')}
        checked={form.trustForwardedClientIp()}
        onChange={() => form.toggleTrustForwardedClientIp()}
      />
      <div class="nx-banner nx-banner-neutral" role="note">
        <span>{t('auth.trustForwardedClientIpHint')}</span>
      </div>
      {/* The save control must survive the toggle: hiding it with the
          credentials form made "disable authentication" unsavable — the
          flip stayed local and a reload reverted it to the server's
          enabled=true. apply() sends enabled() as-is, blank password
          included, so this button also persists the OFF state. */}
      <Button size="sm" variant="primary" disabled={form.busy() || readOnly()} onClick={() => void form.apply()}>
        {form.busy() ? t('auth.saving') : t('auth.save')}
      </Button>
      <Show when={form.msg()}>
        <span class="nx-field-hint">{form.msg()}</span>
      </Show>

      {/* Viewer access (optional read-only role) */}
      <ToggleField
        disabled={readOnly()}
        label={t('auth.viewer')}
        checked={form.viewerEnabled()}
        onChange={() => form.toggleViewerEnabled()}
      />
      <Show when={form.viewerEnabled()}>
        <TextInput
          disabled={readOnly()}
          type="text"
          placeholder={t('auth.viewerUsername')}
          value={form.viewerUsername()}
          onInput={form.updateViewerUsername}
          ariaLabel={t('auth.viewerUsername')}
        />
        <TextInput
          disabled={readOnly()}
          type="password"
          placeholder={t('common.unchanged')}
          value={form.viewerPasswordDraft()}
          onInput={form.updateViewerPassword}
          ariaLabel={t('common.unchanged')}
        />
        <ToggleField
          disabled={readOnly()}
          label={t('auth.sessionsExpire')}
          checked={form.viewerSessionsExpire()}
          onChange={() => form.toggleViewerSessionsExpire()}
        />
        <Button size="sm" variant="secondary" disabled={form.viewerBusy() || readOnly()} onClick={() => void form.applyViewer()}>
          {form.viewerBusy() ? t('auth.saving') : t('auth.saveViewer')}
        </Button>
      </Show>
      <div class="nx-banner nx-banner-neutral" role="note">
        <span>{t('auth.viewerDesc')}</span>
      </div>
      <Show when={form.viewerMsg()}>
        <span class="nx-field-hint">{form.viewerMsg()}</span>
      </Show>

      {/* API token (read-only programmatic access) */}
      <ToggleField
        disabled={readOnly()}
        label={t('auth.token')}
        checked={form.tokenEnabled()}
        onChange={() => void form.toggleTokenEnabled()}
      />
      <FieldRow label={t('auth.configured')}>
        <span class="nx-mono nx-info-value">{form.tokenConfigured() ? t('auth.yes') : t('auth.no')}</span>
      </FieldRow>
      <Button size="sm" variant="secondary" disabled={form.tokenBusy() || readOnly()} onClick={() => void form.generateToken()}>
        {form.tokenBusy() ? t('auth.saving') : t('auth.generate')}
      </Button>
      <Show when={form.generatedToken()}>
        {/* Reveal-once token: a raw input (click selects all) — the kit
            TextInput has no readonly/select-on-focus surface. */}
        <input
          id="api-token-reveal"
          type="text"
          class="nx-input nx-mono"
          readonly
          value={form.generatedToken()}
          onClick={(e) => e.currentTarget.select()}
          aria-label={t('auth.generate')}
        />
        <div class="nx-deterrence">
          <Button size="sm" variant="ghost" onClick={() => void form.copyToken()}>
            {t('auth.copy')}
          </Button>
        </div>
        <div class="nx-banner nx-banner-neutral" role="note">
          <span>{t('auth.tokenWarning')}</span>
        </div>
        <Show when={!window.isSecureContext}>
          <div class="nx-banner nx-banner-warning" role="alert">
            <span>{t('auth.pairingInsecure')}</span>
          </div>
        </Show>
        <Show when={form.pairingJson()}>
          <span class="nx-subhead">{t('auth.pairing')}</span>
          <textarea
            class="nx-textarea"
            readonly
            rows={8}
            value={form.pairingJson()}
            onClick={(e) => e.currentTarget.select()}
            aria-label={t('auth.pairing')}
          />
          <div class="nx-deterrence">
            <Button size="sm" variant="ghost" onClick={() => void form.copyPairing()}>
              {t('auth.copyPairing')}
            </Button>
          </div>
          <div class="nx-banner nx-banner-neutral" role="note">
            <span>{t('auth.pairingHint')}</span>
          </div>
        </Show>
      </Show>
      <Show when={form.tokenMsg()}>
        <span class="nx-field-hint">{form.tokenMsg()}</span>
      </Show>

      <FieldRow label={t('auth.sessions', { count: form.sessions().length })} />
      {/* What a row's expiry means — and what "no expiry" and the two toggles
          above promise (issue #41). */}
      <div class="nx-banner nx-banner-neutral" role="note">
        <span>{t('auth.sessionsExpireHint')}</span>
      </div>
      <Show when={form.sessions().length === 0} fallback={
        <ul
          class="nx-clients"
          ref={(el: HTMLUListElement) => {
            const stop = observeChildTransitions(el, { animateHeight: true })
            onCleanup(stop)
          }}
        >
          <For each={sessionKeys()}>
            {(key) => {
              const row = cachedByKey(sessionRows, (entry) => entry.key, key) as Accessor<KeyedRow<AuthSessionInfo>>
              return (
                <li class="nx-clients-row">
                  <span class="nx-clients-id nx-mono" title={row().entry.tokenPrefix}>
                    {sessionLabel(row().entry)}
                  </span>
                  <Button
                    size="sm"
                    variant="danger-soft"
                    disabled={readOnly()}
                    onClick={() => void form.revoke(row().entry.tokenPrefix)}
                    ariaLabel={t('auth.revoke')}
                  >
                    {t('auth.revoke')}
                  </Button>
                </li>
              )
            }}
          </For>
        </ul>
      }>
        <Empty title={t('auth.noSessions')} />
      </Show>
      </SettingItem>
    </Panel>
  )
}
