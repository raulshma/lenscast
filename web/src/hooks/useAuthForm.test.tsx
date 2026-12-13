// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { t } from '../lib/i18n'
import type { AllSettings, AuthConfig } from '../types'
import { createAuthForm, type AuthForm, type AuthFormDeps } from './useAuthForm'

/**
 * The shared auth form (the useCameraControls/useSecurityForm factory
 * pattern) against injected API seams: the refresh mirror respects each
 * group's dirty bit, both saves carry exactly the twins' payloads (the
 * viewer save always rides the admin section with an empty admin password),
 * and the token verbs keep their `saveStreamingPatch` partial saves — the
 * generated token shown once, the pairing JSON only in a secure context.
 * The readOnly gate is the next panel's, kept additive (classic passes
 * none); refresh and the copy verbs stay ungated in both twins.
 */

// The viewer account's sign-ins do not run out (issue #41): the roster fake
// below mirrors it, so the no-expiry row is the shape the form carries.
const CONFIG: AuthConfig = {
  enabled: true,
  username: 'admin',
  viewerEnabled: true,
  viewerUsername: 'viewer',
  viewerConfigured: true,
  sessionsExpire: true,
  viewerSessionsExpire: false,
  trustForwardedClientIp: true,
}

const SETTINGS = {
  streaming: { apiTokenEnabled: true, apiTokenConfigured: true },
} as unknown as AllSettings

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

type ApiFakes = Required<Omit<AuthFormDeps, 'readOnly'>>

function makeApi(): ApiFakes {
  return {
    getAuthSessions: vi.fn(async () => ({
      sessions: [
        { tokenPrefix: 'admintok', expiresAtMs: 4102444800000, role: 'admin' as const },
        { tokenPrefix: 'viewertok', role: 'viewer' as const },
      ],
    })),
    getAuthConfig: vi.fn(async () => CONFIG),
    getSettings: vi.fn(async () => SETTINGS),
    saveStreamingPatch: vi.fn(async (_patch: Partial<AllSettings['streaming']>) => {}),
    updateAuthConfig: vi.fn(async (_body: Parameters<NonNullable<AuthFormDeps['updateAuthConfig']>>[0]) => ({ success: true })),
    login: vi.fn(async (_username: string, _password: string) => ({ success: true })),
    revokeAuthSession: vi.fn(async (_prefix: string) => {}),
    getVapidPublicKey: vi.fn(async () => ({ publicKey: 'vapid-public-key' })),
  }
}

function mountForm(apiOverrides: Partial<ApiFakes> = {}, readOnly?: () => boolean) {
  const api = { ...makeApi(), ...apiOverrides }
  let form!: AuthForm
  const view = render(() => {
    form = createAuthForm({ readOnly, ...api })
    return <div data-testid="auth-form">{form.username()}</div>
  })
  return { form: () => form, api, view }
}

/** The mount poll's first refresh, landed. */
async function settled(form: () => AuthForm) {
  await vi.waitFor(() => expect(form().username()).toBe('admin'))
}

function stubSecureContext(value: boolean) {
  Object.defineProperty(window, 'isSecureContext', { value, configurable: true })
}

function stubDeterministicCrypto() {
  vi.stubGlobal('crypto', {
    getRandomValues: (bytes: Uint8Array) => {
      bytes.fill(7)
      return bytes
    },
  })
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  delete (window as unknown as Record<string, unknown>).isSecureContext
})

describe('createAuthForm refresh mirror', () => {
  it('mirrors sessions, both config groups, and the token flags from the mount refresh', async () => {
    const { form } = mountForm()
    await settled(form)
    await vi.waitFor(() => expect(form().sessions()).toHaveLength(2))
    expect(form().sessions()[1]).toMatchObject({ tokenPrefix: 'viewertok', role: 'viewer' })
    expect(form().enabled()).toBe(true)
    expect(form().sessionsExpire()).toBe(true)
    expect(form().trustForwardedClientIp()).toBe(true)
    expect(form().viewerEnabled()).toBe(true)
    expect(form().viewerUsername()).toBe('viewer')
    expect(form().viewerSessionsExpire()).toBe(false)
    expect(form().tokenEnabled()).toBe(true)
    expect(form().tokenConfigured()).toBe(true)
    expect(form().adminDirty()).toBe(false)
    expect(form().viewerDirty()).toBe(false)
  })

  it("an older device's wire, with no expiry flags or trust, reads as expiring and untrusting", async () => {
    const { form } = mountForm({
      getAuthConfig: vi.fn(async () => ({
        ...CONFIG,
        sessionsExpire: undefined,
        viewerSessionsExpire: undefined,
        trustForwardedClientIp: undefined,
      })),
    })
    await settled(form)
    expect(form().sessionsExpire()).toBe(true)
    expect(form().viewerSessionsExpire()).toBe(true)
    expect(form().trustForwardedClientIp()).toBe(false)
  })

  it('each expiry toggle dirties its own group, survives the poll, and rides its own save alone', async () => {
    const { form, api } = mountForm()
    await settled(form)

    form().toggleSessionsExpire()
    form().toggleViewerSessionsExpire()
    expect(form().sessionsExpire()).toBe(false)
    expect(form().viewerSessionsExpire()).toBe(true)
    expect(form().adminDirty()).toBe(true)
    expect(form().viewerDirty()).toBe(true)
    // The poll must not snap an unsaved toggle back.
    await form().refresh()
    expect(form().sessionsExpire()).toBe(false)
    expect(form().viewerSessionsExpire()).toBe(true)

    // The admin save sends the admin's flag and says nothing of the
    // viewer's (left out, the device keeps it)…
    await form().apply()
    expect(api.updateAuthConfig).toHaveBeenLastCalledWith({
      enabled: true,
      username: 'admin',
      password: '',
      sessionsExpire: false,
      trustForwardedClientIp: true,
    })
    // …and the viewer save the viewer's.
    await form().applyViewer()
    expect(api.updateAuthConfig).toHaveBeenLastCalledWith({
      enabled: true,
      username: 'admin',
      password: '',
      viewerEnabled: true,
      viewerUsername: 'viewer',
      viewerPassword: '',
      viewerSessionsExpire: true,
    })
    // Both groups are synced again, re-based on what the device answers.
    expect(form().adminDirty()).toBe(false)
    expect(form().viewerDirty()).toBe(false)
    expect(form().sessionsExpire()).toBe(true)
    expect(form().viewerSessionsExpire()).toBe(false)
  })

  it('the forwarding-trust toggle dirties the admin group, survives the poll, and rides the admin save alone', async () => {
    const { form, api } = mountForm()
    await settled(form)
    expect(form().trustForwardedClientIp()).toBe(true)

    form().toggleTrustForwardedClientIp()
    expect(form().trustForwardedClientIp()).toBe(false)
    expect(form().adminDirty()).toBe(true)
    expect(form().viewerDirty()).toBe(false)
    // The poll must not snap an unsaved toggle back.
    await form().refresh()
    expect(form().trustForwardedClientIp()).toBe(false)

    // The admin save carries the trust…
    await form().apply()
    expect(api.updateAuthConfig).toHaveBeenLastCalledWith(expect.objectContaining({
      trustForwardedClientIp: false,
    }))
    // …and the viewer save says nothing of it: left out, the device keeps
    // the stored value, so a viewer edit cannot clear the trust.
    await form().applyViewer()
    expect(api.updateAuthConfig).toHaveBeenLastCalledWith({
      enabled: true,
      username: 'admin',
      password: '',
      viewerEnabled: true,
      viewerUsername: 'viewer',
      viewerPassword: '',
      viewerSessionsExpire: false,
    })
  })

  it('a dirty group survives refresh; the synced group still re-bases', async () => {
    const { form } = mountForm()
    await settled(form)

    form().updateUsername('typed-over-admin')
    expect(form().adminDirty()).toBe(true)
    form().updatePassword('draft-secret')
    expect(form().adminDirty()).toBe(true)

    await form().refresh()
    // Admin group dirty: the poll must not revert the mid-keystroke edit…
    expect(form().username()).toBe('typed-over-admin')
    // …while the untouched viewer group re-bases on server truth.
    expect(form().viewerEnabled()).toBe(true)
    expect(form().viewerUsername()).toBe('viewer')

    form().toggleViewerEnabled()
    form().updateViewerUsername('typed-viewer')
    expect(form().viewerDirty()).toBe(true)
    await form().refresh()
    expect(form().viewerUsername()).toBe('typed-viewer')
    expect(form().viewerEnabled()).toBe(false)
  })

  it('password drafts never dirty their group (the poll never touches them)', async () => {
    const { form } = mountForm()
    await settled(form)
    form().updatePassword('draft-secret')
    form().updateViewerPassword('viewer-draft')
    expect(form().adminDirty()).toBe(false)
    expect(form().viewerDirty()).toBe(false)
    await form().refresh()
    expect(form().username()).toBe('admin')
    expect(form().password()).toBe('draft-secret')
    expect(form().viewerPasswordDraft()).toBe('viewer-draft')
  })
})

describe('createAuthForm admin save', () => {
  it('apply sends enabled/username/password, clears the draft, re-logins on rotation, and re-syncs', async () => {
    const { form, api } = mountForm()
    await settled(form)

    form().updateUsername('root')
    form().updatePassword('new-horse-battery')
    await form().apply()

    expect(api.updateAuthConfig).toHaveBeenCalledWith({
      enabled: true,
      username: 'root',
      password: 'new-horse-battery',
      sessionsExpire: true,
      trustForwardedClientIp: true,
    })
    expect(form().msg()).toBe(t('auth.updated'))
    expect(form().password()).toBe('')
    // Rotation revoked every session including this one: re-login at once.
    expect(api.login).toHaveBeenCalledWith('root', 'new-horse-battery')
    expect(form().busy()).toBe(false)
    expect(form().adminDirty()).toBe(false)
    // The refresh that follows re-bases the mirror on server truth.
    await vi.waitFor(() => expect(form().username()).toBe('admin'))
  })

  it('apply with a blank password keeps the stored secret and skips the re-login', async () => {
    const { form, api } = mountForm()
    await settled(form)
    form().toggleEnabled()
    expect(form().enabled()).toBe(false)
    await form().apply()
    expect(api.updateAuthConfig).toHaveBeenCalledWith({ enabled: false, username: 'admin', password: '', sessionsExpire: true, trustForwardedClientIp: true })
    expect(api.login).not.toHaveBeenCalled()
    expect(form().msg()).toBe(t('auth.updated'))
  })

  it('a failed save surfaces the server message and keeps the draft', async () => {
    const { form } = mountForm({
      updateAuthConfig: vi.fn(async () => { throw new Error('weak password') }),
    })
    await settled(form)
    form().updatePassword('x')
    await form().apply()
    expect(form().msg()).toBe('weak password')
    expect(form().password()).toBe('x')
    expect(form().busy()).toBe(false)
  })

  it('apply is busy-guarded: a second press while in flight never re-sends', async () => {
    const call = deferred<unknown>()
    const updateAuthConfig = vi.fn(() => call.promise)
    const { form } = mountForm({ updateAuthConfig })
    await settled(form)
    const first = form().apply()
    const second = form().apply()
    expect(updateAuthConfig).toHaveBeenCalledTimes(1)
    call.resolve({ success: true })
    await Promise.all([first, second])
    expect(form().busy()).toBe(false)
  })
})

describe('createAuthForm viewer save', () => {
  it('always carries the admin section with an empty admin password, and never re-logins', async () => {
    const { form, api } = mountForm()
    await settled(form)

    form().updateViewerUsername('watcher')
    form().updateViewerPassword('viewer-secret')
    await form().applyViewer()

    expect(api.updateAuthConfig).toHaveBeenCalledWith({
      enabled: true,
      username: 'admin',
      password: '',
      viewerEnabled: true,
      viewerUsername: 'watcher',
      viewerPassword: 'viewer-secret',
      viewerSessionsExpire: false,
    })
    expect(form().viewerMsg()).toBe(t('auth.viewerUpdated'))
    expect(form().viewerPasswordDraft()).toBe('')
    expect(form().viewerDirty()).toBe(false)
    // A viewer change revokes only viewer sessions — this admin session
    // survives, so no re-login is owed (contrast apply()).
    expect(api.login).not.toHaveBeenCalled()
  })

  it('a failed viewer save surfaces the server message', async () => {
    const { form } = mountForm({
      updateAuthConfig: vi.fn(async () => { throw new Error('viewer name taken') }),
    })
    await settled(form)
    await form().applyViewer()
    expect(form().viewerMsg()).toBe('viewer name taken')
    expect(form().viewerBusy()).toBe(false)
  })
})

describe('createAuthForm API token (saveStreamingPatch partial saves, preserved exactly)', () => {
  it('generateToken mints once, PUTs it as the write-only apiToken field, and shows it exactly once', async () => {
    stubDeterministicCrypto()
    stubSecureContext(true)
    const { form, api } = mountForm()
    await settled(form)

    await form().generateToken()

    const patch = (api.saveStreamingPatch as ReturnType<typeof vi.fn>).mock.calls[0][0] as Partial<AllSettings['streaming']>
    expect(patch.apiTokenEnabled).toBe(true)
    expect(patch.apiToken).toMatch(/^[A-Za-z0-9_-]{43}$/)
    expect(Object.keys(patch).sort()).toEqual(['apiToken', 'apiTokenEnabled'])
    expect(form().generatedToken()).toBe(patch.apiToken)
    expect(form().tokenEnabled()).toBe(true)
    expect(form().tokenConfigured()).toBe(true)
    expect(form().tokenBusy()).toBe(false)

    // The pairing bridge exists only here, while the plaintext token does.
    const pairing = JSON.parse(form().pairingJson())
    expect(pairing).toEqual({
      type: 'lenscast-pairing',
      version: 1,
      camera: location.host,
      baseUrl: location.origin,
      apiToken: patch.apiToken,
      vapidPublicKey: 'vapid-public-key',
    })
  })

  it('over plain http the pairing JSON is omitted entirely, but the token still shows', async () => {
    stubDeterministicCrypto()
    stubSecureContext(false)
    const { form, api } = mountForm()
    await settled(form)
    await form().generateToken()
    expect(form().generatedToken()).not.toBe('')
    expect(form().pairingJson()).toBe('')
    expect(api.getVapidPublicKey).not.toHaveBeenCalled()
  })

  it('a failed VAPID read must not cost the token', async () => {
    stubDeterministicCrypto()
    stubSecureContext(true)
    const { form } = mountForm({
      getVapidPublicKey: vi.fn(async () => { throw new Error('no vapid') }),
    })
    await settled(form)
    await form().generateToken()
    expect(form().generatedToken()).not.toBe('')
    expect(form().pairingJson()).toBe('')
    expect(form().tokenMsg()).toBe('')
  })

  it('a failed token PUT surfaces the message and shows nothing', async () => {
    stubDeterministicCrypto()
    const { form } = mountForm({
      saveStreamingPatch: vi.fn(async () => { throw new Error('read-only role') }),
    })
    await settled(form)
    await form().generateToken()
    expect(form().tokenMsg()).toBe('read-only role')
    expect(form().generatedToken()).toBe('')
    expect(form().tokenBusy()).toBe(false)
  })

  it('toggleTokenEnabled partial-saves only the flag, and settles on the device answer', async () => {
    const { form, api } = mountForm()
    await settled(form)
    expect(form().tokenEnabled()).toBe(true)

    await form().toggleTokenEnabled()
    expect(api.saveStreamingPatch).toHaveBeenCalledWith({ apiTokenEnabled: false })
    expect(form().tokenEnabled()).toBe(false)

    await form().toggleTokenEnabled()
    expect(api.saveStreamingPatch).toHaveBeenLastCalledWith({ apiTokenEnabled: true })
    expect(form().tokenEnabled()).toBe(true)
  })

  it('copyToken/copyPairing write to the clipboard and report copied/failed', async () => {
    stubDeterministicCrypto()
    stubSecureContext(true)
    const { form } = mountForm()
    await settled(form)
    await form().generateToken()

    const writeText = vi.fn(async (_text: string) => {})
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })

    await form().copyToken()
    expect(writeText).toHaveBeenCalledWith(form().generatedToken())
    expect(form().tokenMsg()).toBe(t('auth.copied'))

    await form().copyPairing()
    expect(writeText).toHaveBeenLastCalledWith(form().pairingJson())
    expect(form().tokenMsg()).toBe(t('auth.pairingCopied'))

    writeText.mockRejectedValue(new Error('denied'))
    await form().copyToken()
    expect(form().tokenMsg()).toBe(t('auth.copyFailed'))
    await form().copyPairing()
    expect(form().tokenMsg()).toBe(t('auth.pairingCopyFailed'))

    delete (navigator as unknown as Record<string, unknown>).clipboard
  })
})

describe('createAuthForm sessions + readOnly', () => {
  it('revoke deletes the session then refreshes the list', async () => {
    const { form, api } = mountForm()
    await settled(form)
    const readsBefore = (api.getAuthSessions as ReturnType<typeof vi.fn>).mock.calls.length
    await form().revoke('viewertok')
    expect(api.revokeAuthSession).toHaveBeenCalledWith('viewertok')
    expect((api.getAuthSessions as ReturnType<typeof vi.fn>).mock.calls.length).toBeGreaterThan(readsBefore)
  })

  it('readOnly freezes every write verb and field mutator — but copy stays available', async () => {
    stubDeterministicCrypto()
    stubSecureContext(true)
    const [readOnlySignal, setReadOnlySignal] = createSignal(false)
    const { form, api } = mountForm({}, readOnlySignal)
    await settled(form)
    await form().generateToken()
    const token = form().generatedToken()
    expect(token).not.toBe('')

    setReadOnlySignal(true)
    form().toggleEnabled()
    form().updateUsername('nope')
    form().updatePassword('nope')
    form().toggleSessionsExpire()
    form().toggleViewerEnabled()
    form().updateViewerUsername('nope')
    form().updateViewerPassword('nope')
    form().toggleViewerSessionsExpire()
    await form().apply()
    await form().applyViewer()
    await form().generateToken()
    await form().toggleTokenEnabled()
    await form().revoke('admintok')

    expect(form().enabled()).toBe(true)
    expect(form().username()).toBe('admin')
    expect(form().password()).toBe('')
    expect(form().sessionsExpire()).toBe(true)
    expect(form().viewerUsername()).toBe('viewer')
    expect(form().viewerSessionsExpire()).toBe(false)
    expect(api.updateAuthConfig).not.toHaveBeenCalled()
    expect(api.login).not.toHaveBeenCalled()
    expect(api.revokeAuthSession).not.toHaveBeenCalled()
    // Only the one pre-gate generate reached the partial-save seam.
    expect(api.saveStreamingPatch).toHaveBeenCalledTimes(1)

    // Copying the once-shown token is a read: ungated in both twins.
    const writeText = vi.fn(async (_text: string) => {})
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
    await form().copyToken()
    expect(writeText).toHaveBeenCalledWith(token)
    expect(form().tokenMsg()).toBe(t('auth.copied'))
    delete (navigator as unknown as Record<string, unknown>).clipboard
  })
})
