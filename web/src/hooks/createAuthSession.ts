import { createMemo, createSignal, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import { sessionPhase as sessionPhaseVerdict, type SessionPhase } from '../lib/sessionPhase'
import { t } from '../lib/i18n'
import type { SessionRole } from '../types'

/**
 * The auth lifecycle lane extracted from useAppState: the auth signals, the
 * login form, checkAuth/login/logout, and the one session wipe.
 *
 * The wipe's non-auth resets (settings mirror, staged touched patches,
 * status feed, recording/interval pendings, the seen-failure seed) belong to
 * lanes owned by the composition root, so they arrive as the `onSignOut`
 * callback — invoked after the auth fields reset, in the exact order the
 * pre-extraction signOut wrote them (see useAppState's callback). Auth
 * turning on mid-session still lands here: a 401 demotes via demoteToLogin()
 * to the sign-in screen rather than only clearing `authenticated`.
 */
export interface AuthSessionDeps {
  /**
   * The non-auth half of the session wipe, run by signOut after authRequired
   * (when demoted), authenticated and sessionRole have reset. Owns: clearing
   * the settings mirror, pendingCamera/pendingStreaming, the status feed,
   * recording/interval pendings and the seenRecordingFailureAtMs seed.
   */
  onSignOut?: () => void
}

export interface AuthSession {
  authChecked: Accessor<boolean>
  authRequired: Accessor<boolean>
  authenticated: Accessor<boolean>
  sessionRole: Accessor<SessionRole>
  isViewer: Accessor<boolean>
  sessionPhase: Accessor<SessionPhase>
  loginUser: Accessor<string>
  setLoginUser: Setter<string>
  loginPass: Accessor<string>
  setLoginPass: Setter<string>
  loginError: Accessor<string>
  loginLoading: Accessor<boolean>
  /** Probe the device's auth state once. The composition root fires it from its mount effect, exactly where useAppState always did. */
  checkAuth: () => Promise<void>
  handleLogin: (e: Event) => Promise<void>
  handleLogout: () => Promise<void>
  isAuthError: (e: any) => boolean
  demoteToLogin: () => void
  signOut: (opts: { demoted: boolean }) => void
}

/** True when an api failure is the device's 401 (session gone / auth armed). */
export function isAuthError(e: any): boolean {
  if (e?.status === 401) return true
  const msg = e?.message ?? ''
  return msg.includes('401') || msg.includes('Authentication required')
}

export function createAuthSession(deps: AuthSessionDeps = {}): AuthSession {
  const [authChecked, setAuthChecked] = createSignal(false)
  const [authRequired, setAuthRequired] = createSignal(false)
  const [authenticated, setAuthenticated] = createSignal(false)
  // The signed-in session's role: admin by default (auth off, pre-role
  // servers), viewer for the read-only pair. Server-derived on every
  // load/login — auth state itself is never persisted client-side (the
  // httpOnly cookie is the store), so the role follows the same pattern.
  const [sessionRole, setSessionRole] = createSignal<SessionRole>('admin')
  const isViewer = createMemo(() => authenticated() && sessionRole() === 'viewer')
  // The auth lifecycle as one derived verdict (lib/sessionPhase): booting →
  // open/locked → signedIn. Demotion is a transition (signOut below), not a
  // resting variant — see the lib module's doc.
  const sessionPhaseMemo = createMemo(() => sessionPhaseVerdict(authChecked(), authRequired(), authenticated()))
  const [loginUser, setLoginUser] = createSignal('')
  const [loginPass, setLoginPass] = createSignal('')
  const [loginError, setLoginError] = createSignal('')
  const [loginLoading, setLoginLoading] = createSignal(false)

  // The one session wipe, shared by the deliberate logout and the 401
  // demotion: same resets either way, and `demoted` additionally arms
  // authRequired (the demotion's whole point). The recording/interval lanes
  // and their generation counters are deliberately NOT reset here — an
  // in-flight poll's guarded write landing after a sign-out is today's
  // behavior; the pending flags themselves are cleared by the callback.
  function signOut(opts: { demoted: boolean }) {
    if (opts.demoted) setAuthRequired(true)
    setAuthenticated(false)
    setSessionRole('admin')
    deps.onSignOut?.()
  }

  // Auth turning on mid-session (enabled from another device, a revoked or
  // expired session) lands every API call in the 401 path. Demote to the
  // sign-in screen, not just the authenticated flag: authRequired was set
  // false at load (auth was off then), and the login screen renders only
  // when authRequired && !authenticated.
  function demoteToLogin() {
    signOut({ demoted: true })
  }

  async function checkAuth() {
    try {
      const authStatus = await api.getAuthStatus()
      if (!authStatus.required) {
        setAuthRequired(false)
        setAuthenticated(true)
        setSessionRole('admin')
      } else {
        setAuthRequired(true)
        try {
          const session = await api.getSessionStatus()
          setAuthenticated(session.authenticated)
          setSessionRole(session.role ?? 'admin')
        } catch {
          setAuthenticated(false)
          setSessionRole('admin')
        }
      }
    } catch {
      // Fail-open, deliberate: a probe failure renders the admin-implied
      // dashboard instead of bricking it. If auth is actually armed, the
      // next authenticated fetch 401s and demoteToLogin() lands the login
      // screen — the wrong window is one round trip and self-heals. The
      // alternative (failing closed) would lock the owner out of the no-auth
      // LAN dashboard on any transient probe error.
      setAuthRequired(false)
      setAuthenticated(true)
      setSessionRole('admin')
    } finally {
      setAuthChecked(true)
    }
  }

  async function handleLogin(e: Event) {
    e.preventDefault()
    if (loginLoading()) return
    setLoginLoading(true)
    setLoginError('')
    try {
      const result = await api.login(loginUser(), loginPass())
      setAuthenticated(true)
      setSessionRole(result.role ?? 'admin')
    } catch (e: any) {
      setLoginError(e.message || t('error.loginFailed'))
    } finally {
      setLoginLoading(false)
    }
  }

  async function handleLogout() {
    try { await api.logout() } catch { }
    signOut({ demoted: false })
  }

  return {
    authChecked, authRequired, authenticated, sessionRole, isViewer,
    sessionPhase: sessionPhaseMemo,
    loginUser, setLoginUser, loginPass, setLoginPass,
    loginError, loginLoading,
    checkAuth, handleLogin, handleLogout,
    isAuthError, demoteToLogin, signOut,
  }
}
