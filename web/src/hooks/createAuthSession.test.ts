// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createRoot } from 'solid-js'
import { createAuthSession, isAuthError } from './createAuthSession'

// The auth lane in isolation (createRoot, no component render): the demotion
// transition and the sign-out wipe callback are the composition contract
// useAppState relies on — the wire-level scenarios stay in
// useAppState.test.tsx against its fake server.

function jsonResponse(body: unknown, status = 200): Response {
  return {
    ok: status < 300, status,
    text: async () => (body === undefined ? '' : JSON.stringify(body)),
  } as unknown as Response
}

beforeEach(() => {
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
    const url = String(input)
    if (url === '/api/auth/status') return jsonResponse({ required: false })
    if (url === '/api/auth/session') return jsonResponse({ authenticated: true, role: 'viewer' })
    if (url === '/api/auth/logout') return jsonResponse({ success: true })
    if (url === '/api/auth/login') return jsonResponse({ success: true, role: 'viewer' })
    return jsonResponse({ success: true })
  }))
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('isAuthError', () => {
  it('recognizes a typed 401 and the legacy message shapes', () => {
    expect(isAuthError(Object.assign(new Error('Authentication required'), { status: 401 }))).toBe(true)
    expect(isAuthError(new Error('Request failed: 401'))).toBe(true)
    expect(isAuthError(new Error('Authentication required'))).toBe(true)
  })

  it('leaves ordinary failures alone', () => {
    expect(isAuthError(new Error('Network down'))).toBe(false)
    expect(isAuthError(Object.assign(new Error('boom'), { status: 500 }))).toBe(false)
    expect(isAuthError(undefined)).toBe(false)
    expect(isAuthError(null)).toBe(false)
  })
})

describe('createAuthSession', () => {
  it('checkAuth with auth off lands open/admin and checked', async () => {
    await createRoot(async (dispose) => {
      const onSignOut = vi.fn()
      const auth = createAuthSession({ onSignOut })
      expect(auth.sessionPhase()).toBe('booting')
      await auth.checkAuth()
      expect(auth.authChecked()).toBe(true)
      expect(auth.authRequired()).toBe(false)
      expect(auth.authenticated()).toBe(true)
      expect(auth.sessionRole()).toBe('admin')
      expect(auth.isViewer()).toBe(false)
      expect(auth.sessionPhase()).toBe('open')
      expect(onSignOut).not.toHaveBeenCalled()
      dispose()
    })
  })

  it('demoteToLogin arms authRequired, drops the session and runs the wipe once', async () => {
    await createRoot(async (dispose) => {
      const onSignOut = vi.fn()
      const auth = createAuthSession({ onSignOut })
      await auth.checkAuth()
      auth.demoteToLogin()
      expect(auth.authRequired()).toBe(true)
      expect(auth.authenticated()).toBe(false)
      expect(auth.sessionRole()).toBe('admin')
      expect(auth.sessionPhase()).toBe('locked')
      expect(onSignOut).toHaveBeenCalledTimes(1)
      dispose()
    })
  })

  it('handleLogout wipes without arming authRequired (deliberate sign-out, not a demotion)', async () => {
    await createRoot(async (dispose) => {
      const onSignOut = vi.fn()
      const auth = createAuthSession({ onSignOut })
      await auth.checkAuth()
      await auth.handleLogout()
      expect(auth.authenticated()).toBe(false)
      expect(auth.authRequired()).toBe(false)
      expect(onSignOut).toHaveBeenCalledTimes(1)
      dispose()
    })
  })

  it('handleLogin sets the server-reported role', async () => {
    await createRoot(async (dispose) => {
      const auth = createAuthSession()
      auth.setLoginUser('viewer')
      auth.setLoginPass('secret')
      await auth.handleLogin(new Event('submit'))
      expect(auth.authenticated()).toBe(true)
      expect(auth.sessionRole()).toBe('viewer')
      expect(auth.isViewer()).toBe(true)
      expect(auth.loginError()).toBe('')
      dispose()
    })
  })
})
