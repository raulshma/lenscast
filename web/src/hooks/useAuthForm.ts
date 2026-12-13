import { createSignal, type Accessor } from 'solid-js'
import * as api from '../api/client'
import type { AuthSessionInfo } from '../api/client'
import { t } from '../lib/i18n'
import { runGuarded } from '../lib/runGuarded'
import { copyText } from '../lib/share'
import { createVisiblePoll } from './visiblePoll'

/**
 * Remote credential rotation + session management + the API-token surface,
 * one factory consumed by two thin skins: the classic
 * `components/AuthCard.tsx` and the next kit panel
 * `components/next/views/system/cards/AuthPanel.tsx` (the useCameraControls /
 * useSecurityForm precedent: one factory, skins keep only markup).
 *
 * Talks to /api/auth/config and /api/auth/sessions; an empty password keeps
 * the stored secret, and a rotated password revokes every session (this
 * browser included — you re-login immediately with the new one).
 *
 * Also the optional viewer-access section: a second credential pair whose
 * sessions are read-only (enforced server-side by RoleGatePolicy). The viewer
 * password field is write-only — "(unchanged)" keeps the stored hash — and a
 * viewer change revokes only viewer sessions.
 *
 * Also each account's expiry flag (issue #41): on, a sign-in runs out after
 * 24 hours; off, it lasts until it is revoked, the password changes, or the
 * browser forgets it. The admin save sends the admin's flag and the viewer
 * save the viewer's — a flag the PUT leaves out keeps its stored value, so
 * neither save speaks for the other's account.
 *
 * Also the forwarded-client-IP trust (issue #41 follow-up): on, a reverse
 * proxy's X-Forwarded-For / X-Real-IP headers name the caller in the
 * recorded addresses instead of the proxy's own. It is neither account's
 * flag, so it rides the admin save (the section its switch lives in) and
 * the viewer save leaves it out, keeping the stored value.
 *
 * Also the API-token surface: Generate mints a random token client-side
 * (crypto.getRandomValues, 32 bytes, base64url), PUTs it once as the
 * write-only `apiToken` field via `saveStreamingPatch` (a partial streaming
 * save — preserved exactly from both twins, never routed through a
 * whole-settings save), and shows it exactly once — the server keeps only
 * its SHA-256 hash. The token grants read-only GET/HEAD access for
 * programmatic clients (Home Assistant, curl) via `Authorization: Bearer`
 * or `X-Api-Token`.
 *
 * Where the twins had diverged, the CLASSIC behavior wins, with the next
 * panel's readOnly gate kept additive on top (classic passes no readOnly and
 * behaves exactly as before): every write verb (both saves, token
 * generate/toggle, session revoke, and the dirty-marking field mutators) is
 * gated here; `refresh` and the two copy verbs are NOT gated in either twin
 * (copying the once-shown token/pairing JSON is a read) and stay ungated.
 * Beyond that the twins were verbatim-identical logic; the next panel's
 * animated session list (prefix-keyed rows that survive their own removal
 * transition) is skin presentation and stays in the skin.
 */

export interface AuthFormDeps {
  /** Absent on the classic skin (never read-only); the next panel passes its inspector gate. */
  readOnly?: Accessor<boolean>
  /** API seams — production defaults are the api client; tests inject fakes. */
  getAuthSessions?: typeof api.getAuthSessions
  getAuthConfig?: typeof api.getAuthConfig
  getSettings?: typeof api.getSettings
  saveStreamingPatch?: typeof api.saveStreamingPatch
  updateAuthConfig?: typeof api.updateAuthConfig
  login?: typeof api.login
  revokeAuthSession?: typeof api.revokeAuthSession
  getVapidPublicKey?: typeof api.getVapidPublicKey
}

export interface AuthForm {
  readOnly: Accessor<boolean>
  enabled: Accessor<boolean>
  username: Accessor<string>
  password: Accessor<string>
  /** Whether the admin account's sign-ins run out (issue #41). */
  sessionsExpire: Accessor<boolean>
  /** Whether proxy forwarding headers may name the caller (issue #41). */
  trustForwardedClientIp: Accessor<boolean>
  viewerEnabled: Accessor<boolean>
  viewerUsername: Accessor<string>
  viewerPasswordDraft: Accessor<string>
  /** Whether viewer sign-ins run out (issue #41). */
  viewerSessionsExpire: Accessor<boolean>
  sessions: Accessor<AuthSessionInfo[]>
  msg: Accessor<string>
  busy: Accessor<boolean>
  viewerBusy: Accessor<boolean>
  viewerMsg: Accessor<string>
  tokenEnabled: Accessor<boolean>
  tokenConfigured: Accessor<boolean>
  generatedToken: Accessor<string>
  pairingJson: Accessor<string>
  tokenBusy: Accessor<boolean>
  tokenMsg: Accessor<string>
  /** Dirty bits: the 10 s poll overwrites a group only while it is synced. */
  adminDirty: Accessor<boolean>
  viewerDirty: Accessor<boolean>
  // Field mutators — the dirty-tracked ones mark their group dirty in the
  // same call, so a skin cannot forget the bit and let the poll revert a
  // mid-keystroke edit. The password mutators never dirty (write-only drafts
  // the poll never touches).
  toggleEnabled: () => void
  updateUsername: (value: string) => void
  updatePassword: (value: string) => void
  toggleSessionsExpire: () => void
  toggleTrustForwardedClientIp: () => void
  toggleViewerEnabled: () => void
  updateViewerUsername: (value: string) => void
  updateViewerPassword: (value: string) => void
  toggleViewerSessionsExpire: () => void
  refresh: () => Promise<void>
  apply: () => Promise<void>
  applyViewer: () => Promise<void>
  revoke: (prefix: string) => Promise<void>
  generateToken: () => Promise<void>
  toggleTokenEnabled: () => Promise<void>
  copyToken: () => Promise<void>
  copyPairing: () => Promise<void>
}

export function createAuthForm(deps: AuthFormDeps = {}): AuthForm {
  const getAuthSessions = deps.getAuthSessions ?? api.getAuthSessions
  const getAuthConfig = deps.getAuthConfig ?? api.getAuthConfig
  const getSettings = deps.getSettings ?? api.getSettings
  const saveStreamingPatch = deps.saveStreamingPatch ?? api.saveStreamingPatch
  const updateAuthConfig = deps.updateAuthConfig ?? api.updateAuthConfig
  const login = deps.login ?? api.login
  const revokeAuthSession = deps.revokeAuthSession ?? api.revokeAuthSession
  const getVapidPublicKey = deps.getVapidPublicKey ?? api.getVapidPublicKey

  const isReadOnly = () => deps.readOnly?.() ?? false

  const [enabled, setEnabled] = createSignal(false)
  const [username, setUsername] = createSignal('')
  const [password, setPassword] = createSignal('')
  // Both accounts' sign-ins run out unless the device says otherwise.
  const [sessionsExpire, setSessionsExpire] = createSignal(true)
  // Forwarding headers stay untrusted until the device says otherwise.
  const [trustForwardedClientIp, setTrustForwardedClientIp] = createSignal(false)
  const [viewerEnabled, setViewerEnabled] = createSignal(false)
  const [viewerUsername, setViewerUsername] = createSignal('')
  // Write-only draft, exactly like the MQTT password field: the server keeps
  // the stored hash until a non-empty value is sent, so the field binds to a
  // local draft only and never to the secret.
  const [viewerPasswordDraft, setViewerPasswordDraft] = createSignal('')
  const [viewerSessionsExpire, setViewerSessionsExpire] = createSignal(true)
  const [sessions, setSessions] = createSignal<AuthSessionInfo[]>([])
  const [msg, setMsg] = createSignal('')
  const [busy, setBusy] = createSignal(false)
  const [viewerBusy, setViewerBusy] = createSignal(false)
  const [viewerMsg, setViewerMsg] = createSignal('')
  const [tokenEnabled, setTokenEnabled] = createSignal(false)
  const [tokenConfigured, setTokenConfigured] = createSignal(false)
  const [generatedToken, setGeneratedToken] = createSignal('')
  const [pairingJson, setPairingJson] = createSignal('')
  const [tokenBusy, setTokenBusy] = createSignal(false)
  const [tokenMsg, setTokenMsg] = createSignal('')
  // The config mirror's two-phase machine per editable group (admin /
  // viewer): Synced-with-server vs Locally-dirty-unsaved. The 10 s poll
  // overwrites a group only while it is synced — the dirty bit is what
  // stops the poll from reverting mid-keystroke typing or snapping an
  // unsaved toggle back. Save clears it (the refresh that follows re-bases
  // the mirror on server truth); the password fields need no bit — they are
  // write-only drafts the poll never touches.
  const [adminDirty, setAdminDirty] = createSignal(false)
  const [viewerDirty, setViewerDirty] = createSignal(false)

  function toggleEnabled() {
    if (isReadOnly()) return
    setEnabled(!enabled())
    setAdminDirty(true)
  }

  function updateUsername(value: string) {
    if (isReadOnly()) return
    setUsername(value)
    setAdminDirty(true)
  }

  function updatePassword(value: string) {
    if (isReadOnly()) return
    setPassword(value)
  }

  function toggleSessionsExpire() {
    if (isReadOnly()) return
    setSessionsExpire(!sessionsExpire())
    setAdminDirty(true)
  }

  function toggleTrustForwardedClientIp() {
    if (isReadOnly()) return
    setTrustForwardedClientIp(!trustForwardedClientIp())
    setAdminDirty(true)
  }

  function toggleViewerEnabled() {
    if (isReadOnly()) return
    setViewerEnabled(!viewerEnabled())
    setViewerDirty(true)
  }

  function updateViewerUsername(value: string) {
    if (isReadOnly()) return
    setViewerUsername(value)
    setViewerDirty(true)
  }

  function updateViewerPassword(value: string) {
    if (isReadOnly()) return
    setViewerPasswordDraft(value)
  }

  function toggleViewerSessionsExpire() {
    if (isReadOnly()) return
    setViewerSessionsExpire(!viewerSessionsExpire())
    setViewerDirty(true)
  }

  async function refresh() {
    try {
      const sessionsBody = await getAuthSessions()
      setSessions(sessionsBody.sessions ?? [])
      const config = await getAuthConfig()
      if (!adminDirty()) {
        setEnabled(config.enabled ?? false)
        setUsername(config.username ?? '')
        // An older device's wire carries no expiry flags; its sign-ins run out.
        setSessionsExpire(config.sessionsExpire ?? true)
        // …and no forwarding trust; its headers are not believed.
        setTrustForwardedClientIp(config.trustForwardedClientIp ?? false)
      }
      if (!viewerDirty()) {
        setViewerEnabled(config.viewerEnabled ?? false)
        setViewerUsername(config.viewerUsername ?? '')
        setViewerSessionsExpire(config.viewerSessionsExpire ?? true)
      }
      const settings = await getSettings()
      setTokenEnabled(settings.streaming?.apiTokenEnabled ?? false)
      setTokenConfigured(settings.streaming?.apiTokenConfigured ?? false)
    } catch {
      // Auth endpoints may themselves 401 when auth is required but session
      // expired — the global auth flow handles that case.
    }
  }

  function generateApiToken(): string {
    const bytes = new Uint8Array(32)
    crypto.getRandomValues(bytes)
    let binary = ''
    bytes.forEach((b) => {
      binary += String.fromCharCode(b)
    })
    return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
  }

  function generateToken() {
    return runGuarded(
      {
        busy: tokenBusy,
        setBusy: setTokenBusy,
        readOnly: isReadOnly,
        onStart: () => {
          setTokenMsg('')
          setGeneratedToken('')
          setPairingJson('')
        },
        onError: (e: any) => setTokenMsg(e?.message || t('auth.tokenFailed')),
      },
      async () => {
        const token = generateApiToken()
        await saveStreamingPatch({ apiToken: token, apiTokenEnabled: true })
        // Shown exactly once — only the hash left the wire afterwards.
        setGeneratedToken(token)
        setTokenEnabled(true)
        setTokenConfigured(true)
        // The pairing bridge: a UnifiedPush receiver needs the camera base URL,
        // the token, and the VAPID key, and this is the only moment the
        // plaintext token exists client-side. A failed VAPID read must not cost
        // the token, so the JSON is best-effort. A plain-HTTP dashboard omits it
        // entirely: the pairing document is a credential bundle, and the docs
        // require the HTTPS dashboard mode before it leaves the browser.
        if (!window.isSecureContext) return
        try {
          const { publicKey } = await getVapidPublicKey()
          setPairingJson(
            JSON.stringify(
              {
                type: 'lenscast-pairing',
                version: 1,
                camera: location.host,
                baseUrl: location.origin,
                apiToken: token,
                vapidPublicKey: publicKey,
              },
              null,
              2,
            ),
          )
        } catch {
          // The token is still valid; the receiver can read the key from
          // GET /api/push/unifiedpush instead.
        }
      },
    )
  }

  function toggleTokenEnabled() {
    return runGuarded(
      {
        busy: tokenBusy,
        setBusy: setTokenBusy,
        readOnly: isReadOnly,
        onStart: () => setTokenMsg(''),
        onError: (e: any) => setTokenMsg(e?.message || t('auth.tokenFailed')),
      },
      async () => {
        // Post-latch capture, as before: read after onStart, before the save.
        const next = !tokenEnabled()
        await saveStreamingPatch({ apiTokenEnabled: next })
        setTokenEnabled(next)
      },
    )
  }

  // The shared copyText ladder (Clipboard API → execCommand): on a
  // plain-HTTP origin navigator.clipboard is undefined and these used to
  // always report copyFailed; now they gain the exec fallback.
  async function copyToken() {
    setTokenMsg((await copyText(generatedToken())) ? t('auth.copied') : t('auth.copyFailed'))
  }

  async function copyPairing() {
    setTokenMsg((await copyText(pairingJson())) ? t('auth.pairingCopied') : t('auth.pairingCopyFailed'))
  }

  function apply() {
    return runGuarded(
      {
        busy,
        setBusy,
        readOnly: isReadOnly,
        onStart: () => setMsg(''),
        onError: (e: any) => setMsg(e?.message || t('auth.updateFailed')),
      },
      async () => {
        // Post-latch capture, as before: read after onStart, before the save,
        // so the rotation re-login below still sends the entered password
        // even after the draft is cleared.
        const enteredPassword = password()
        // The admin's own expiry flag rides the admin save; the viewer's is
        // left out, which keeps its stored value.
        await updateAuthConfig({
          enabled: enabled(),
          username: username(),
          password: enteredPassword,
          sessionsExpire: sessionsExpire(),
          // The forwarding trust rides the admin save; the viewer save
          // leaves it out, which keeps its stored value.
          trustForwardedClientIp: trustForwardedClientIp(),
        })
        setMsg(t('auth.updated'))
        setPassword('')
        if (enteredPassword) {
          // Password rotation revoked all sessions, including this one.
          await login(username(), enteredPassword).catch(() => {})
        }
        // The edits are server truth now: back to synced, and the refresh
        // re-bases the mirror.
        setAdminDirty(false)
        await refresh()
      },
    )
  }

  async function revoke(prefix: string) {
    if (isReadOnly()) return
    try {
      await revokeAuthSession(prefix)
      await refresh()
    } catch { }
  }

  // The viewer save always carries the admin section too (the PUT replaces
  // the whole config): the admin password stays empty (= unchanged), and the
  // admin fields are whatever the form currently shows — except its expiry
  // flag, which the admin save alone sends. A viewer change — username edit,
  // password set/rotate, enable/disable — revokes only the viewer sessions,
  // so this admin session survives and no re-login is owed.
  function applyViewer() {
    return runGuarded(
      {
        busy: viewerBusy,
        setBusy: setViewerBusy,
        readOnly: isReadOnly,
        onStart: () => setViewerMsg(''),
        onError: (e: any) => setViewerMsg(e?.message || t('auth.updateFailed')),
      },
      async () => {
        // Post-latch capture, as before: read after onStart, before the save.
        const enteredPassword = viewerPasswordDraft()
        await updateAuthConfig({
          enabled: enabled(),
          username: username(),
          password: '',
          viewerEnabled: viewerEnabled(),
          viewerUsername: viewerUsername(),
          viewerPassword: enteredPassword,
          viewerSessionsExpire: viewerSessionsExpire(),
        })
        setViewerMsg(t('auth.viewerUpdated'))
        setViewerPasswordDraft('')
        // The viewer group is server truth now: back to synced.
        setViewerDirty(false)
        await refresh()
      },
    )
  }

  createVisiblePoll(refresh, 10_000)

  return {
    readOnly: isReadOnly,
    enabled,
    username,
    password,
    sessionsExpire,
    trustForwardedClientIp,
    viewerEnabled,
    viewerUsername,
    viewerPasswordDraft,
    viewerSessionsExpire,
    sessions,
    msg,
    busy,
    viewerBusy,
    viewerMsg,
    tokenEnabled,
    tokenConfigured,
    generatedToken,
    pairingJson,
    tokenBusy,
    tokenMsg,
    adminDirty,
    viewerDirty,
    toggleEnabled,
    updateUsername,
    updatePassword,
    toggleSessionsExpire,
    toggleTrustForwardedClientIp,
    toggleViewerEnabled,
    updateViewerUsername,
    updateViewerPassword,
    toggleViewerSessionsExpire,
    refresh,
    apply,
    applyViewer,
    revoke,
    generateToken,
    toggleTokenEnabled,
    copyToken,
    copyPairing,
  }
}
